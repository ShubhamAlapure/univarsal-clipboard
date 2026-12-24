import AppKit
import Foundation

@MainActor
public final class SyncCoordinator: ObservableObject {
    @Published public var isAuthenticated = false
    @Published public var hasCompletedOnboarding = false
    @Published public var userProfile: UserProfile?
    @Published public var currentDevice: DeviceInfo?
    @Published public var devices: [DeviceInfo] = []
    @Published public var clipboardItems: [LocalClipboardItem] = []
    @Published public var settings: UserSettings = .defaults
    @Published public var configuration: AppConfiguration = .defaults
    @Published public var connectionStatus: ConnectionStatus = .offline
    @Published public var lastSyncAt: Date?
    @Published public var storageUsageBytes: Int = 0
    @Published public var pendingUploadCount: Int = 0
    @Published public var activeError: String?
    @Published public var isBusy = false
    @Published public var activePairingSession: PairingCreateResponse?
    @Published public var hasVaultKey = false

    public let secureStore: SecureStoreProtocol
    public let apiClient: APIClient
    public let authClient: SupabaseAuthClient
    public let realtimeClient: RealtimeClient
    public let clipboardMonitor: ClipboardMonitor
    public let offlineStore: OfflineQueueStore
    public let notifications: NotificationManager

    private var authSession: AuthSession?
    private var vaultKeysByVersion: [Int: Data] = [:]
    private var currentKeyVersion: Int = 1
    private var retryTimer: Timer?
    private var pairingPollTask: Task<Void, Never>?
    private var inFlightPairingCompletions: Set<String> = []
    private var knownRemoteHashes: Set<String> = []
    private let isoFormatter = ISO8601DateFormatter()

    public init(
        secureStore: SecureStoreProtocol = KeychainStore(),
        offlineStore: OfflineQueueStore = OfflineQueueStore(),
        pasteboard: NSPasteboard = .general,
        urlSession: URLSession = .shared
    ) {
        self.secureStore = secureStore
        self.offlineStore = offlineStore
        let loadedConfig = offlineStore.loadConfiguration()
        self.configuration = loadedConfig
        self.apiClient = APIClient(baseURL: loadedConfig.backendBaseURL, session: urlSession)
        self.authClient = SupabaseAuthClient(
            supabaseURL: loadedConfig.supabaseURL,
            publishableKey: loadedConfig.supabasePublishableKey,
            session: urlSession
        )
        self.realtimeClient = RealtimeClient(session: urlSession)
        self.clipboardMonitor = ClipboardMonitor(pasteboard: pasteboard)
        self.notifications = NotificationManager.shared
        self.isoFormatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]

        self.hasCompletedOnboarding = UserDefaults.standard.bool(forKey: "universalsync.onboarding.done")
        self.clipboardItems = offlineStore.loadHistoryCache()
        self.pendingUploadCount = offlineStore.loadPendingQueue().count

        wireCallbacks()
    }

    private func wireCallbacks() {
        clipboardMonitor.onCaptured = { [weak self] payload in
            Task { @MainActor [weak self] in
                await self?.handleLocalClipboardCapture(payload)
            }
        }

        realtimeClient.onStateChanged = { [weak self] connected in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if !self.settings.autoSyncEnabled {
                    self.connectionStatus = .paused
                } else {
                    self.connectionStatus = connected ? .online : .offline
                }
                if connected {
                    await self.flushPendingQueue()
                    await self.refreshHistoryFromServer()
                }
            }
        }

        realtimeClient.onEvent = { [weak self] msg in
            Task { @MainActor [weak self] in
                await self?.handleRealtimeEvent(msg)
            }
        }
    }

    public func bootstrap() async {
        if let savedSession = try? secureStore.loadCodable(AuthSession.self, forKey: "auth.session") {
            self.authSession = savedSession
            loadKeysFromSecureStore(userId: savedSession.userId)
            self.isAuthenticated = true
            await initializeAfterAuth()
        }
        startRetryTimer()
    }

    public func completeOnboarding() {
        hasCompletedOnboarding = true
        UserDefaults.standard.set(true, forKey: "universalsync.onboarding.done")
    }

    public func saveConfiguration(_ updated: AppConfiguration) {
        self.configuration = updated
        offlineStore.saveConfiguration(updated)
        apiClient.baseURL = updated.backendBaseURL.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        authClient.supabaseURL = updated.supabaseURL.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        authClient.publishableKey = updated.supabasePublishableKey.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public func signIn(email: String, password: String) async {
        isBusy = true
        activeError = nil
        defer { isBusy = false }
        do {
            let session = try await authClient.signIn(email: email, password: password)
            loadKeysFromSecureStore(userId: session.userId)
            try persistSession(session)
            await initializeAfterAuth()
        } catch {
            activeError = error.localizedDescription
        }
    }

    public func signUp(email: String, password: String, displayName: String) async {
        isBusy = true
        activeError = nil
        defer { isBusy = false }
        do {
            if let session = try await authClient.signUp(email: email, password: password, displayName: displayName) {
                loadKeysFromSecureStore(userId: session.userId)
                try persistSession(session)
                await initializeAfterAuth()
            } else {
                activeError = "Account created. Please verify your email and sign in."
            }
        } catch {
            activeError = error.localizedDescription
        }
    }

    public func resetPassword(email: String) async -> Bool {
        isBusy = true
        activeError = nil
        defer { isBusy = false }
        do {
            try await authClient.resetPassword(email: email)
            return true
        } catch {
            activeError = error.localizedDescription
            return false
        }
    }

    /// Supports injecting an already-issued JWT session (useful for dev/local testing or custom OAuth callback).
    public func attachExternalSession(_ session: AuthSession) async {
        do {
            loadKeysFromSecureStore(userId: session.userId)
            try persistSession(session)
            await initializeAfterAuth()
        } catch {
            activeError = error.localizedDescription
        }
    }

    public func signOut() async {
        pairingPollTask?.cancel()
        pairingPollTask = nil
        inFlightPairingCompletions.removeAll()
        realtimeClient.disconnect()
        clipboardMonitor.stopMonitoring()
        if let token = authSession?.accessToken {
            await authClient.signOut(accessToken: token)
        }
        try? secureStore.delete(forKey: "auth.session")
        authSession = nil
        vaultKeysByVersion.removeAll()
        currentKeyVersion = 1
        hasVaultKey = false
        activePairingSession = nil
        isAuthenticated = false
        currentDevice = nil
        userProfile = nil
        devices = []
        connectionStatus = .offline
    }

    public func deleteAccount() async {
        guard let token = await validAccessToken() else { return }
        isBusy = true
        defer { isBusy = false }
        do {
            try await apiClient.deleteAccount(token: token)
            if let keyName = vaultStorageKey() {
                try? secureStore.delete(forKey: keyName)
            }
            try? secureStore.delete(forKey: "vault.keys")
            try? secureStore.delete(forKey: "device.privateKey")
            try? secureStore.delete(forKey: "device.id")
            offlineStore.clearAllCachedImages()
            offlineStore.saveHistoryCache([])
            clipboardItems = []
            await signOut()
        } catch {
            activeError = error.localizedDescription
        }
    }

    private func persistSession(_ session: AuthSession) throws {
        self.authSession = session
        self.isAuthenticated = true
        try secureStore.saveCodable(session, forKey: "auth.session")
    }

    private func initializeAfterAuth() async {
        guard let token = await validAccessToken() else { return }
        do {
            let me = try await apiClient.getMe(token: token)
            self.userProfile = me.profile
            self.settings = me.settings
            self.devices = me.devices
            self.storageUsageBytes = me.storageUsageBytes
            self.clipboardMonitor.sensitiveFilterEnabled = me.settings.sensitiveContentFilter

            try await ensureRegisteredDevice(token: token, existingDevices: me.devices)
            await syncKeyEnvelopesIfNeeded(token: token)

            if let deviceId = currentDevice?.id {
                if settings.autoSyncEnabled {
                    connectionStatus = .online
                    clipboardMonitor.startMonitoring()
                } else {
                    connectionStatus = .paused
                    clipboardMonitor.stopMonitoring()
                }
                realtimeClient.connect(baseURL: apiClient.baseURL, token: token, deviceId: deviceId)
                await refreshHistoryFromServer()
                await flushPendingQueue()
            }
            notifications.requestAuthorizationIfPossible()
        } catch {
            activeError = error.localizedDescription
            connectionStatus = .offline
        }
    }

    private func ensureRegisteredDevice(token: String, existingDevices: [DeviceInfo]) async throws {
        let privData: Data
        let pubBase64: String
        if let savedPriv = try secureStore.loadData(forKey: "device.privateKey"),
           let savedPub = try secureStore.loadString(forKey: "device.publicKey"),
           savedPriv.count == 32 {
            privData = savedPriv
            pubBase64 = savedPub
        } else {
            let generated = CryptoEngine.generateX25519KeyPair()
            privData = generated.privateKeyData
            pubBase64 = generated.publicKeyBase64
            try secureStore.saveData(privData, forKey: "device.privateKey")
            try secureStore.saveString(pubBase64, forKey: "device.publicKey")
        }

        let fingerprint: String
        if let savedFp = try secureStore.loadString(forKey: "device.fingerprint") {
            fingerprint = savedFp
        } else {
            fingerprint = "mac-\(UUID().uuidString.lowercased())"
            try secureStore.saveString(fingerprint, forKey: "device.fingerprint")
        }

        let hostName = Host.current().localizedName ?? "Mac"
        let appVersion = (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "1.0.0"

        let device = try await apiClient.registerDevice(
            token: token,
            deviceName: hostName,
            platform: .macos,
            devicePublicKey: pubBase64,
            appVersion: appVersion,
            deviceFingerprint: fingerprint
        )
        self.currentDevice = device
        try secureStore.saveString(device.id, forKey: "device.id")
        self.devices = try await apiClient.listDevices(token: token)

        // If this is the user's first device and we don't have a vault key yet, bootstrap one locally
        if vaultKeysByVersion.isEmpty && existingDevices.filter({ $0.id != device.id }).isEmpty {
            let newKey = CryptoEngine.generateRandomVaultKey()
            saveVaultKey(newKey, version: 1)
        }
    }

    private func syncKeyEnvelopesIfNeeded(token: String) async {
        guard let device = currentDevice,
              let privData = try? secureStore.loadData(forKey: "device.privateKey") else { return }
        do {
            let envelopes = try await apiClient.getKeyEnvelopes(token: token, deviceId: device.id)
            for env in envelopes {
                if vaultKeysByVersion[env.keyVersion] != nil { continue }
                let salts = Array(Set([env.contextSalt ?? "rotate", "rotate", env.id]))
                for salt in salts {
                    let aad = "\(salt)|\(env.senderDeviceId)|\(env.targetDeviceId)|\(env.keyVersion)"
                    if let cipherData = Data(base64Encoded: env.wrappedVaultKey),
                       let wrapKey = try? CryptoEngine.deriveWrapKey(
                           privateKeyData: privData,
                           peerPublicKeyBase64: env.senderPublicKey,
                           pairingId: salt
                       ),
                       let unwrapped = try? CryptoEngine.decryptAesGcm(
                           key: wrapKey,
                           combinedCipherAndTag: cipherData,
                           nonceBase64: env.wrapNonce,
                           aad: Data(aad.utf8)
                       ) {
                        saveVaultKey(unwrapped, version: env.keyVersion)
                        break
                    }
                }
            }
        } catch {
            // Non-fatal if device not yet paired
        }
    }

    public func togglePauseResume() async {
        var next = settings
        next.autoSyncEnabled.toggle()
        await updateSettings(next)
    }

    public func updateSettings(_ updated: UserSettings) async {
        self.settings = updated
        self.clipboardMonitor.sensitiveFilterEnabled = updated.sensitiveContentFilter
        if updated.autoSyncEnabled {
            clipboardMonitor.startMonitoring()
            connectionStatus = .online
        } else {
            clipboardMonitor.stopMonitoring()
            connectionStatus = .paused
        }

        guard let token = await validAccessToken() else { return }
        do {
            self.settings = try await apiClient.updateSettings(
                token: token,
                deviceId: currentDevice?.id,
                settings: updated
            )
        } catch {
            activeError = error.localizedDescription
        }
    }

    public func clearActivePairingSession() {
        pairingPollTask?.cancel()
        pairingPollTask = nil
        activePairingSession = nil
    }

    public func startPairingSession() async {
        activePairingSession = nil
        pairingPollTask?.cancel()
        pairingPollTask = nil
        activeError = nil
        isBusy = true
        defer { isBusy = false }
        guard let token = await validAccessToken() else {
            activeError = "Please sign in first."
            return
        }
        if currentDevice == nil {
            await initializeAfterAuth()
        }
        guard let device = currentDevice else {
            activeError = activeError ?? "Device registration not complete yet."
            return
        }
        if vaultKeysByVersion[currentKeyVersion] == nil {
            saveVaultKey(CryptoEngine.generateRandomVaultKey(), version: 1, makeActive: true)
        }
        do {
            let session = try await apiClient.createPairing(
                token: token,
                deviceId: device.id,
                keyVersion: currentKeyVersion
            )
            activePairingSession = session
            pairingPollTask?.cancel()
            pairingPollTask = Task { @MainActor [weak self] in
                guard let self else { return }
                for _ in 0..<150 {
                    try? await Task.sleep(nanoseconds: 1_200_000_000)
                    if Task.isCancelled || self.activePairingSession?.pairingId != session.pairingId {
                        return
                    }
                    guard let freshToken = await self.validAccessToken() else { return }
                    if let status = try? await self.apiClient.getPairingStatus(token: freshToken, pairingId: session.pairingId) {
                        if status.status == "consumed",
                           let targetId = status.targetDeviceId,
                           let targetPub = status.targetPublicKey {
                            await self.handlePairingConsumed([
                                "pairingId": status.id,
                                "targetDeviceId": targetId,
                                "targetPublicKey": targetPub
                            ])
                            return
                        }
                        if status.status == "completed" || status.status == "expired" {
                            return
                        }
                    }
                }
            }
        } catch {
            activeError = error.localizedDescription
        }
    }

    public func joinPairing(qrOrCode: String) async -> Bool {
        guard let token = await validAccessToken(),
              let device = currentDevice,
              let privData = try? secureStore.loadData(forKey: "device.privateKey") else { return false }

        isBusy = true
        activeError = nil
        defer { isBusy = false }

        let trimmed = qrOrCode.trimmingCharacters(in: .whitespacesAndNewlines)
        var pairingToken: String?
        var shortCode: String?

        if trimmed.hasPrefix("universalsync://"), let url = URL(string: trimmed),
           let comps = URLComponents(url: url, resolvingAgainstBaseURL: false) {
            pairingToken = comps.queryItems?.first(where: { $0.name == "token" })?.value
        } else if trimmed.uppercased().hasPrefix("USYNC-") {
            shortCode = trimmed.uppercased()
        } else {
            pairingToken = trimmed
        }

        do {
            let consumed = try await apiClient.consumePairing(
                token: token,
                pairingToken: pairingToken,
                shortCode: shortCode,
                targetDeviceId: device.id,
                targetPublicKey: device.devicePublicKey
            )

            // Wait up to 15 seconds for source device to complete key exchange
            for _ in 0..<30 {
                let status = try await apiClient.getPairingStatus(token: token, pairingId: consumed.id)
                if status.status == "completed",
                   let wrapped = status.wrappedVaultKey,
                   let nonce = status.wrapNonce {
                    let unwrapped = try CryptoEngine.unwrapVaultKey(
                        wrappedVaultKeyBase64: wrapped,
                        wrapNonceBase64: nonce,
                        myPrivateKeyData: privData,
                        senderPublicKeyBase64: status.sourcePublicKey,
                        pairingId: status.id,
                        senderDeviceId: status.sourceDeviceId,
                        targetDeviceId: device.id,
                        keyVersion: status.keyVersion
                    )
                    saveVaultKey(unwrapped, version: status.keyVersion, makeActive: true)
                    self.devices = try await apiClient.listDevices(token: token)
                    notifications.notify(
                        title: "Device Paired",
                        body: "Universal Sync encryption key established.",
                        enabled: settings.notificationsEnabled
                    )
                    await refreshHistoryFromServer()
                    return true
                }
                try await Task.sleep(nanoseconds: 500_000_000)
            }
            activeError = "Timed out waiting for paired device to confirm encryption key."
            return false
        } catch {
            activeError = error.localizedDescription
            return false
        }
    }

    public func refreshDevices() async {
        guard let token = await validAccessToken() else { return }
        if let list = try? await apiClient.listDevices(token: token) {
            self.devices = list
        }
    }

    public func renameDevice(_ deviceId: String, newName: String) async {
        guard let token = await validAccessToken() else { return }
        do {
            let updated = try await apiClient.updateDevice(token: token, deviceId: deviceId, deviceName: newName)
            if let idx = devices.firstIndex(where: { $0.id == deviceId }) {
                devices[idx] = updated
            }
            if currentDevice?.id == deviceId {
                currentDevice = updated
            }
        } catch {
            activeError = error.localizedDescription
        }
    }

    public func revokeDevice(_ deviceId: String) async {
        guard let token = await validAccessToken() else { return }
        do {
            try await apiClient.revokeDevice(token: token, deviceId: deviceId)
            devices.removeAll { $0.id == deviceId }
            await rotateVaultKeyForActiveDevices(token: token)
        } catch {
            activeError = error.localizedDescription
        }
    }

    private func rotateVaultKeyForActiveDevices(token: String) async {
        guard let me = currentDevice,
              let privData = try? secureStore.loadData(forKey: "device.privateKey") else { return }
        let nextVersion = currentKeyVersion + 1
        let newVaultKey = CryptoEngine.generateRandomVaultKey()
        var envelopes: [(targetDeviceId: String, wrappedVaultKey: String, wrapNonce: String)] = []

        for target in devices where target.isActive {
            if let wrapped = try? CryptoEngine.wrapVaultKey(
                vaultKey: newVaultKey,
                myPrivateKeyData: privData,
                peerPublicKeyBase64: target.devicePublicKey,
                pairingId: "rotate",
                senderDeviceId: me.id,
                targetDeviceId: target.id,
                keyVersion: nextVersion
            ) {
                envelopes.append((target.id, wrapped.wrappedVaultKeyBase64, wrapped.wrapNonceBase64))
            }
        }
        guard !envelopes.isEmpty else { return }
        if (try? await apiClient.rotateKeys(token: token, deviceId: me.id, keyVersion: nextVersion, envelopes: envelopes)) != nil {
            saveVaultKey(newVaultKey, version: nextVersion)
        }
    }

    public func handleLocalClipboardCapture(_ payload: CapturedClipboardPayload) async {
        guard settings.autoSyncEnabled else { return }
        guard let device = currentDevice,
              let userId = userProfile?.id,
              let vaultKey = vaultKeysByVersion[currentKeyVersion] else { return }

        switch payload {
        case .text(let content, let contentType):
            guard settings.textSyncEnabled else { return }
            let rawData = Data(content.utf8)
            guard let contentHash = try? CryptoEngine.computeDedupHash(
                vaultKey: vaultKey,
                contentType: contentType,
                plaintext: rawData
            ) else { return }

            if knownRemoteHashes.contains(contentHash) { return }

            let itemId = UUID().uuidString.lowercased()
            let preview = String(content.prefix(240))
            let localItem = LocalClipboardItem(
                id: itemId,
                sourceDeviceId: device.id,
                sourceDeviceName: device.deviceName,
                contentType: contentType,
                textPreview: preview,
                fullText: content,
                mimeType: "text/plain",
                fileSize: rawData.count,
                imageWidth: nil,
                imageHeight: nil,
                localImagePath: nil,
                localThumbnailPath: nil,
                contentHash: contentHash,
                isPinned: false,
                isFavorite: false,
                createdAt: Date(),
                syncState: "syncing"
            )
            prependLocalItem(localItem)

            if let token = await validAccessToken(),
               let encrypted = try? CryptoEngine.encryptClipboardData(
                   vaultKey: vaultKey,
                   plaintext: rawData,
                   itemId: itemId,
                   userId: userId,
                   sourceDeviceId: device.id,
                   contentType: contentType,
                   keyVersion: currentKeyVersion
               ) {
                do {
                    _ = try await apiClient.createClipboardItem(
                        token: token,
                        deviceId: device.id,
                        id: itemId,
                        contentType: contentType,
                        encryptedContent: encrypted.ciphertextBase64,
                        encryptionNonce: encrypted.nonceBase64,
                        keyVersion: currentKeyVersion,
                        contentHash: contentHash
                    )
                    updateItemSyncState(id: itemId, state: "synced")
                    lastSyncAt = Date()
                    return
                } catch {
                    updateItemSyncState(id: itemId, state: "queued")
                }
            }

            offlineStore.enqueue(PendingClipboardUpload(
                id: itemId,
                contentType: contentType,
                text: content,
                imageFilePath: nil,
                thumbnailFilePath: nil,
                mimeType: "text/plain",
                imageWidth: nil,
                imageHeight: nil,
                isPinned: false,
                attemptCount: 0,
                nextRetryAt: Date().addingTimeInterval(2),
                createdAt: Date()
            ))
            pendingUploadCount = offlineStore.loadPendingQueue().count

        case .image(let img):
            guard settings.imageSyncEnabled else { return }
            guard let contentHash = try? CryptoEngine.computeDedupHash(
                vaultKey: vaultKey,
                contentType: .image,
                plaintext: img.data
            ) else { return }

            if knownRemoteHashes.contains(contentHash) { return }

            let itemId = UUID().uuidString.lowercased()
            let savedFull = offlineStore.saveCachedImage(itemId: itemId, suffix: "img", data: img.data)
            let savedThumb = img.thumbnailJpegData.isEmpty
                ? nil
                : offlineStore.saveCachedImage(itemId: itemId, suffix: "thumb.jpg", data: img.thumbnailJpegData)

            let localItem = LocalClipboardItem(
                id: itemId,
                sourceDeviceId: device.id,
                sourceDeviceName: device.deviceName,
                contentType: .image,
                textPreview: "Image (\(img.width)×\(img.height))",
                fullText: nil,
                mimeType: img.mimeType,
                fileSize: img.data.count,
                imageWidth: img.width,
                imageHeight: img.height,
                localImagePath: savedFull,
                localThumbnailPath: savedThumb,
                contentHash: contentHash,
                isPinned: false,
                isFavorite: false,
                createdAt: Date(),
                syncState: "syncing"
            )
            prependLocalItem(localItem)

            if let token = await validAccessToken(),
               let encImg = try? CryptoEngine.encryptClipboardData(
                   vaultKey: vaultKey,
                   plaintext: img.data,
                   itemId: itemId,
                   userId: userId,
                   sourceDeviceId: device.id,
                   contentType: .image,
                   keyVersion: currentKeyVersion
               ) {
                let encThumb = img.thumbnailJpegData.isEmpty ? nil : try? CryptoEngine.encryptClipboardData(
                    vaultKey: vaultKey,
                    plaintext: img.thumbnailJpegData,
                    itemId: itemId,
                    userId: userId,
                    sourceDeviceId: device.id,
                    contentType: .image,
                    keyVersion: currentKeyVersion
                )
                do {
                    _ = try await apiClient.uploadEncryptedImage(
                        token: token,
                        deviceId: device.id,
                        clipboardItemId: itemId,
                        encryptedImageData: encImg.ciphertextAndTag,
                        encryptedThumbnailData: encThumb?.ciphertextAndTag,
                        encryptionNonce: encImg.nonceBase64,
                        thumbnailNonce: encThumb?.nonceBase64,
                        keyVersion: currentKeyVersion,
                        contentHash: contentHash,
                        mimeType: img.mimeType,
                        width: img.width,
                        height: img.height,
                        isPinned: false
                    )
                    updateItemSyncState(id: itemId, state: "synced")
                    lastSyncAt = Date()
                    return
                } catch {
                    updateItemSyncState(id: itemId, state: "queued")
                }
            }

            offlineStore.enqueue(PendingClipboardUpload(
                id: itemId,
                contentType: .image,
                text: nil,
                imageFilePath: savedFull,
                thumbnailFilePath: savedThumb,
                mimeType: img.mimeType,
                imageWidth: img.width,
                imageHeight: img.height,
                isPinned: false,
                attemptCount: 0,
                nextRetryAt: Date().addingTimeInterval(3),
                createdAt: Date()
            ))
            pendingUploadCount = offlineStore.loadPendingQueue().count
        }
    }

    public func flushPendingQueue() async {
        let pending = offlineStore.loadPendingQueue()
        pendingUploadCount = pending.count
        guard !pending.isEmpty,
              let token = await validAccessToken(),
              let device = currentDevice,
              let userId = userProfile?.id,
              let vaultKey = vaultKeysByVersion[currentKeyVersion] else { return }

        let now = Date()
        for item in pending where item.nextRetryAt <= now {
            do {
                if item.contentType == .image, let imgPath = item.imageFilePath,
                   let imgData = try? Data(contentsOf: URL(fileURLWithPath: imgPath)) {
                    let hash = try CryptoEngine.computeDedupHash(vaultKey: vaultKey, contentType: .image, plaintext: imgData)
                    let encImg = try CryptoEngine.encryptClipboardData(
                        vaultKey: vaultKey,
                        plaintext: imgData,
                        itemId: item.id,
                        userId: userId,
                        sourceDeviceId: device.id,
                        contentType: .image,
                        keyVersion: currentKeyVersion
                    )
                    var encThumb: EncryptedPayload?
                    if let tPath = item.thumbnailFilePath,
                       let tData = try? Data(contentsOf: URL(fileURLWithPath: tPath)) {
                        encThumb = try CryptoEngine.encryptClipboardData(
                            vaultKey: vaultKey,
                            plaintext: tData,
                            itemId: item.id,
                            userId: userId,
                            sourceDeviceId: device.id,
                            contentType: .image,
                            keyVersion: currentKeyVersion
                        )
                    }
                    _ = try await apiClient.uploadEncryptedImage(
                        token: token,
                        deviceId: device.id,
                        clipboardItemId: item.id,
                        encryptedImageData: encImg.ciphertextAndTag,
                        encryptedThumbnailData: encThumb?.ciphertextAndTag,
                        encryptionNonce: encImg.nonceBase64,
                        thumbnailNonce: encThumb?.nonceBase64,
                        keyVersion: currentKeyVersion,
                        contentHash: hash,
                        mimeType: item.mimeType ?? "image/png",
                        width: item.imageWidth,
                        height: item.imageHeight,
                        isPinned: item.isPinned
                    )
                } else if let text = item.text {
                    let raw = Data(text.utf8)
                    let hash = try CryptoEngine.computeDedupHash(vaultKey: vaultKey, contentType: item.contentType, plaintext: raw)
                    let enc = try CryptoEngine.encryptClipboardData(
                        vaultKey: vaultKey,
                        plaintext: raw,
                        itemId: item.id,
                        userId: userId,
                        sourceDeviceId: device.id,
                        contentType: item.contentType,
                        keyVersion: currentKeyVersion
                    )
                    _ = try await apiClient.createClipboardItem(
                        token: token,
                        deviceId: device.id,
                        id: item.id,
                        contentType: item.contentType,
                        encryptedContent: enc.ciphertextBase64,
                        encryptionNonce: enc.nonceBase64,
                        keyVersion: currentKeyVersion,
                        contentHash: hash
                    )
                }
                offlineStore.removePending(id: item.id)
                updateItemSyncState(id: item.id, state: "synced")
                lastSyncAt = Date()
            } catch {
                offlineStore.markRetry(id: item.id)
            }
        }
        pendingUploadCount = offlineStore.loadPendingQueue().count
    }

    public func refreshHistoryFromServer() async {
        guard let token = await validAccessToken(), let device = currentDevice else { return }
        do {
            let list = try await apiClient.listClipboardItems(token: token, deviceId: device.id, limit: 100)
            var merged: [LocalClipboardItem] = []
            for dto in list.items {
                if let local = await decryptAndMaterializeItem(dto, token: token, deviceId: device.id, writeToPasteboard: false) {
                    merged.append(local)
                }
            }
            // Keep any unsent offline queued items at top
            let queuedIds = Set(offlineStore.loadPendingQueue().map { $0.id })
            let unsentLocal = clipboardItems.filter { queuedIds.contains($0.id) }
            let serverIds = Set(merged.map { $0.id })
            let combined = unsentLocal.filter { !serverIds.contains($0.id) } + merged
            self.clipboardItems = combined
            offlineStore.saveHistoryCache(combined)
            lastSyncAt = Date()
        } catch let err as APIClientError where err.errorCode == "DEVICE_REVOKED" {
            activeError = "This device was revoked from your account."
            await signOut()
        } catch {
            // Keep cached history when offline
        }
    }

    private func handleRealtimeEvent(_ msg: RealtimeIncomingMessage) async {
        guard let json = try? JSONSerialization.jsonObject(with: msg.payloadData) as? [String: Any],
              let payload = json["payload"] as? [String: Any] else { return }

        switch msg.event {
        case "pairing.consumed":
            await handlePairingConsumed(payload)

        case "clipboard.created":
            guard let itemDict = payload["item"],
                  let itemData = try? JSONSerialization.data(withJSONObject: itemDict),
                  let dto = try? JSONDecoder().decode(ClipboardItemDTO.self, from: itemData),
                  let token = await validAccessToken(),
                  let device = currentDevice else { return }

            let isFromOtherDevice = dto.sourceDeviceId != device.id
            if let local = await decryptAndMaterializeItem(
                dto,
                token: token,
                deviceId: device.id,
                writeToPasteboard: isFromOtherDevice && settings.autoSyncEnabled
            ) {
                prependLocalItem(local)
                lastSyncAt = Date()
                realtimeClient.sendSyncAck(eventId: dto.id, status: connectionStatus)
                if isFromOtherDevice && dto.contentType == .image {
                    notifications.notify(
                        title: "Image Synced",
                        body: "Received encrypted image from \(local.sourceDeviceName).",
                        enabled: settings.notificationsEnabled
                    )
                }
            } else if isFromOtherDevice && vaultKeysByVersion[dto.keyVersion] == nil {
                activeError = "Missing encryption key v\(dto.keyVersion) from \(dto.sourceDeviceName ?? "paired device"). Re-pair both devices to sync keys."
            }

        case "clipboard.updated":
            guard let itemDict = payload["item"],
                  let itemData = try? JSONSerialization.data(withJSONObject: itemDict),
                  let dto = try? JSONDecoder().decode(ClipboardItemDTO.self, from: itemData) else { return }
            if let idx = clipboardItems.firstIndex(where: { $0.id == dto.id }) {
                clipboardItems[idx].isPinned = dto.isPinned
                clipboardItems[idx].isFavorite = dto.isFavorite
                offlineStore.saveHistoryCache(clipboardItems)
            }

        case "clipboard.deleted":
            if let itemId = payload["itemId"] as? String {
                clipboardItems.removeAll { $0.id == itemId }
                offlineStore.removeCachedImages(itemId: itemId)
                offlineStore.saveHistoryCache(clipboardItems)
            }

        case "clipboard.cleared":
            let includePinned = (payload["includePinned"] as? Bool) ?? false
            if includePinned {
                clipboardItems.removeAll()
                offlineStore.clearAllCachedImages()
            } else {
                let removed = clipboardItems.filter { !$0.isPinned }
                for r in removed { offlineStore.removeCachedImages(itemId: r.id) }
                clipboardItems.removeAll { !$0.isPinned }
            }
            offlineStore.saveHistoryCache(clipboardItems)

        case "images.cleared":
            let includePinned = (payload["includePinned"] as? Bool) ?? false
            removeLocalImageItems(includePinned: includePinned)
            if let usage = payload["storageUsageBytes"] as? Int {
                self.storageUsageBytes = usage
            }

        case "device.registered", "device.updated":
            await refreshDevices()

        case "device.revoked":
            if let revokedId = payload["deviceId"] as? String {
                if revokedId == currentDevice?.id {
                    activeError = "This device has been revoked."
                    if let keyName = vaultStorageKey() {
                        try? secureStore.delete(forKey: keyName)
                    }
                    try? secureStore.delete(forKey: "vault.keys")
                    try? secureStore.delete(forKey: "device.privateKey")
                    try? secureStore.delete(forKey: "device.publicKey")
                    try? secureStore.delete(forKey: "device.id")
                    await signOut()
                } else {
                    devices.removeAll { $0.id == revokedId }
                }
            }

        case "settings.updated":
            if let settingsDict = payload["settings"],
               let data = try? JSONSerialization.data(withJSONObject: settingsDict),
               let updated = try? JSONDecoder().decode(UserSettings.self, from: data) {
                self.settings = updated
                self.clipboardMonitor.sensitiveFilterEnabled = updated.sensitiveContentFilter
            }

        case "keys.rotated":
            if let token = await validAccessToken() {
                await syncKeyEnvelopesIfNeeded(token: token)
            }

        default:
            break
        }
    }

    private func handlePairingConsumed(_ payload: [String: Any]) async {
        guard let pairingId = payload["pairingId"] as? String,
              let targetDeviceId = payload["targetDeviceId"] as? String,
              let targetPublicKey = payload["targetPublicKey"] as? String,
              !inFlightPairingCompletions.contains(pairingId),
              let device = currentDevice,
              let privData = try? secureStore.loadData(forKey: "device.privateKey"),
              let vaultKey = vaultKeysByVersion[currentKeyVersion],
              let token = await validAccessToken() else { return }

        inFlightPairingCompletions.insert(pairingId)
        defer { inFlightPairingCompletions.remove(pairingId) }

        do {
            let wrapped = try CryptoEngine.wrapVaultKey(
                vaultKey: vaultKey,
                myPrivateKeyData: privData,
                peerPublicKeyBase64: targetPublicKey,
                pairingId: pairingId,
                senderDeviceId: device.id,
                targetDeviceId: targetDeviceId,
                keyVersion: currentKeyVersion
            )
            _ = try await apiClient.completePairing(
                token: token,
                deviceId: device.id,
                pairingId: pairingId,
                wrappedVaultKey: wrapped.wrappedVaultKeyBase64,
                wrapNonce: wrapped.wrapNonceBase64,
                keyVersion: currentKeyVersion
            )
            pairingPollTask?.cancel()
            pairingPollTask = nil
            activePairingSession = nil
            devices = try await apiClient.listDevices(token: token)
            notifications.notify(
                title: "Device Paired",
                body: "New device successfully linked to Universal Sync.",
                enabled: settings.notificationsEnabled
            )
        } catch {
            activeError = error.localizedDescription
        }
    }

    private func decryptAndMaterializeItem(
        _ dto: ClipboardItemDTO,
        token: String,
        deviceId: String,
        writeToPasteboard: Bool
    ) async -> LocalClipboardItem? {
        if vaultKeysByVersion[dto.keyVersion] == nil {
            await syncKeyEnvelopesIfNeeded(token: token)
        }
        guard let vaultKey = vaultKeysByVersion[dto.keyVersion] else { return nil }
        let sourceDev = dto.sourceDeviceId ?? ""
        let createdDate = isoFormatter.date(from: dto.createdAt) ?? Date()
        knownRemoteHashes.insert(dto.contentHash)

        if dto.contentType == .image {
            var localThumbPath: String?
            var localFullPath: String?

            if let thumbResp = try? await apiClient.downloadEncryptedImage(
                token: token,
                deviceId: deviceId,
                itemId: dto.id,
                variant: "thumbnail"
            ),
               let thumbPlain = try? CryptoEngine.decryptClipboardData(
                   vaultKey: vaultKey,
                   combinedCipherAndTag: thumbResp.data,
                   nonceBase64: thumbResp.nonce,
                   itemId: dto.id,
                   userId: dto.userId,
                   sourceDeviceId: sourceDev,
                   contentType: .image,
                   keyVersion: dto.keyVersion
               ) {
                localThumbPath = offlineStore.saveCachedImage(itemId: dto.id, suffix: "thumb.jpg", data: thumbPlain)
            }

            if writeToPasteboard {
                if let fullResp = try? await apiClient.downloadEncryptedImage(
                    token: token,
                    deviceId: deviceId,
                    itemId: dto.id,
                    variant: "full"
                ),
                   let fullPlain = try? CryptoEngine.decryptClipboardData(
                       vaultKey: vaultKey,
                       combinedCipherAndTag: fullResp.data,
                       nonceBase64: fullResp.nonce,
                       itemId: dto.id,
                       userId: dto.userId,
                       sourceDeviceId: sourceDev,
                       contentType: .image,
                       keyVersion: dto.keyVersion
                   ) {
                    localFullPath = offlineStore.saveCachedImage(itemId: dto.id, suffix: "img", data: fullPlain)
                    clipboardMonitor.writeImageToClipboard(
                        fullPlain,
                        mimeType: dto.mimeType ?? "image/png",
                        originTag: dto.id
                    )
                }
            }

            let dims = (dto.imageWidth != nil && dto.imageHeight != nil)
                ? "Image (\(dto.imageWidth!)×\(dto.imageHeight!))"
                : "Image"

            return LocalClipboardItem(
                id: dto.id,
                sourceDeviceId: dto.sourceDeviceId,
                sourceDeviceName: dto.sourceDeviceName ?? "Paired Device",
                contentType: .image,
                textPreview: dims,
                fullText: nil,
                mimeType: dto.mimeType,
                fileSize: dto.fileSize,
                imageWidth: dto.imageWidth,
                imageHeight: dto.imageHeight,
                localImagePath: localFullPath,
                localThumbnailPath: localThumbPath,
                contentHash: dto.contentHash,
                isPinned: dto.isPinned,
                isFavorite: dto.isFavorite,
                createdAt: createdDate,
                syncState: "synced"
            )
        }

        guard let encBase64 = dto.encryptedContent,
              let cipherData = Data(base64Encoded: encBase64),
              let plainData = try? CryptoEngine.decryptClipboardData(
                  vaultKey: vaultKey,
                  combinedCipherAndTag: cipherData,
                  nonceBase64: dto.encryptionNonce,
                  itemId: dto.id,
                  userId: dto.userId,
                  sourceDeviceId: sourceDev,
                  contentType: dto.contentType,
                  keyVersion: dto.keyVersion
              ),
              let text = String(data: plainData, encoding: .utf8) else {
            return nil
        }

        if writeToPasteboard {
            clipboardMonitor.writeTextToClipboard(text, originTag: dto.id)
        }

        return LocalClipboardItem(
            id: dto.id,
            sourceDeviceId: dto.sourceDeviceId,
            sourceDeviceName: dto.sourceDeviceName ?? "Paired Device",
            contentType: dto.contentType,
            textPreview: String(text.prefix(240)),
            fullText: text,
            mimeType: dto.mimeType,
            fileSize: dto.fileSize,
            imageWidth: nil,
            imageHeight: nil,
            localImagePath: nil,
            localThumbnailPath: nil,
            contentHash: dto.contentHash,
            isPinned: dto.isPinned,
            isFavorite: dto.isFavorite,
            createdAt: createdDate,
            syncState: "synced"
        )
    }

    public func ensureFullImageDownloaded(_ item: LocalClipboardItem) async -> String? {
        if let path = item.localImagePath, FileManager.default.fileExists(atPath: path) {
            return path
        }
        guard let token = await validAccessToken(),
              let device = currentDevice,
              let userId = userProfile?.id,
              let resp = try? await apiClient.downloadEncryptedImage(token: token, deviceId: device.id, itemId: item.id, variant: "full"),
              let vaultKey = vaultKeysByVersion[resp.keyVersion],
              let plain = try? CryptoEngine.decryptClipboardData(
                  vaultKey: vaultKey,
                  combinedCipherAndTag: resp.data,
                  nonceBase64: resp.nonce,
                  itemId: item.id,
                  userId: userId,
                  sourceDeviceId: item.sourceDeviceId ?? "",
                  contentType: .image,
                  keyVersion: resp.keyVersion
              ) else {
            return nil
        }
        let path = offlineStore.saveCachedImage(itemId: item.id, suffix: "img", data: plain)
        if let path, let idx = clipboardItems.firstIndex(where: { $0.id == item.id }) {
            let old = clipboardItems[idx]
            clipboardItems[idx] = LocalClipboardItem(
                id: old.id,
                sourceDeviceId: old.sourceDeviceId,
                sourceDeviceName: old.sourceDeviceName,
                contentType: old.contentType,
                textPreview: old.textPreview,
                fullText: old.fullText,
                mimeType: old.mimeType,
                fileSize: old.fileSize,
                imageWidth: old.imageWidth,
                imageHeight: old.imageHeight,
                localImagePath: path,
                localThumbnailPath: old.localThumbnailPath,
                contentHash: old.contentHash,
                isPinned: old.isPinned,
                isFavorite: old.isFavorite,
                createdAt: old.createdAt,
                syncState: old.syncState
            )
            offlineStore.saveHistoryCache(clipboardItems)
        }
        return path
    }

    public func copyItemAgain(_ item: LocalClipboardItem) async {
        if item.contentType == .image {
            if let path = await ensureFullImageDownloaded(item),
               let data = try? Data(contentsOf: URL(fileURLWithPath: path)) {
                clipboardMonitor.writeImageToClipboard(data, mimeType: item.mimeType ?? "image/png", originTag: item.id)
            }
        } else if let text = item.fullText ?? item.textPreview {
            clipboardMonitor.writeTextToClipboard(text, originTag: item.id)
        }
    }

    public func togglePin(_ item: LocalClipboardItem) async {
        guard let token = await validAccessToken(), let device = currentDevice else { return }
        let nextPin = !item.isPinned
        if let idx = clipboardItems.firstIndex(where: { $0.id == item.id }) {
            clipboardItems[idx].isPinned = nextPin
            offlineStore.saveHistoryCache(clipboardItems)
        }
        _ = try? await apiClient.updateClipboardItem(
            token: token,
            deviceId: device.id,
            itemId: item.id,
            isPinned: nextPin
        )
    }

    public func toggleFavorite(_ item: LocalClipboardItem) async {
        guard let token = await validAccessToken(), let device = currentDevice else { return }
        let nextFav = !item.isFavorite
        if let idx = clipboardItems.firstIndex(where: { $0.id == item.id }) {
            clipboardItems[idx].isFavorite = nextFav
            offlineStore.saveHistoryCache(clipboardItems)
        }
        _ = try? await apiClient.updateClipboardItem(
            token: token,
            deviceId: device.id,
            itemId: item.id,
            isFavorite: nextFav
        )
    }

    public func deleteItem(_ item: LocalClipboardItem) async {
        clipboardItems.removeAll { $0.id == item.id }
        offlineStore.removeCachedImages(itemId: item.id)
        offlineStore.removePending(id: item.id)
        offlineStore.saveHistoryCache(clipboardItems)

        guard let token = await validAccessToken(), let device = currentDevice else { return }
        try? await apiClient.deleteClipboardItem(token: token, deviceId: device.id, itemId: item.id)
    }

    public func bulkDeleteItems(_ ids: Set<String>) async {
        guard !ids.isEmpty else { return }
        clipboardItems.removeAll { ids.contains($0.id) }
        for id in ids {
            offlineStore.removeCachedImages(itemId: id)
            offlineStore.removePending(id: id)
        }
        offlineStore.saveHistoryCache(clipboardItems)

        guard let token = await validAccessToken(), let device = currentDevice else { return }
        try? await apiClient.bulkDeleteClipboardItems(token: token, deviceId: device.id, ids: Array(ids))
    }

    public func clearHistory(includePinned: Bool = false) async {
        if includePinned {
            clipboardItems.removeAll()
            offlineStore.clearAllCachedImages()
        } else {
            let toRemove = clipboardItems.filter { !$0.isPinned }
            for r in toRemove { offlineStore.removeCachedImages(itemId: r.id) }
            clipboardItems.removeAll { !$0.isPinned }
        }
        offlineStore.saveHistoryCache(clipboardItems)

        guard let token = await validAccessToken(), let device = currentDevice else { return }
        try? await apiClient.clearClipboardHistory(token: token, deviceId: device.id, includePinned: includePinned)
    }

    @discardableResult
    public func clearStoredImages(includePinned: Bool = true) async -> ClearImagesResponse? {
        activeError = nil
        guard let token = await validAccessToken() else {
            activeError = "Please sign in first."
            return nil
        }
        if currentDevice == nil {
            await initializeAfterAuth()
        }
        guard let device = currentDevice else {
            activeError = activeError ?? "Device registration not complete yet."
            return nil
        }

        do {
            let result = try await apiClient.clearStoredImages(
                token: token,
                deviceId: device.id,
                includePinned: includePinned
            )
            removeLocalImageItems(includePinned: includePinned)
            self.storageUsageBytes = result.storageUsageBytes
            return result
        } catch {
            activeError = error.localizedDescription
            return nil
        }
    }

    private func removeLocalImageItems(includePinned: Bool) {
        if includePinned {
            offlineStore.clearAllCachedImages()
            clipboardItems.removeAll { $0.contentType == .image }
        } else {
            let removed = clipboardItems.filter { $0.contentType == .image && !$0.isPinned }
            for item in removed {
                offlineStore.removeCachedImages(itemId: item.id)
            }
            clipboardItems.removeAll { $0.contentType == .image && !$0.isPinned }
        }

        var pending = offlineStore.loadPendingQueue()
        pending.removeAll { $0.contentType == .image && (includePinned || !$0.isPinned) }
        offlineStore.savePendingQueue(pending)
        pendingUploadCount = pending.count

        offlineStore.saveHistoryCache(clipboardItems)
    }

    public func keyFingerprint() -> String {
        guard let key = vaultKeysByVersion[currentKeyVersion] else { return "Not initialized" }
        let hex = CryptoEngine.sha256Hex(key).prefix(16).uppercased()
        return stride(from: 0, to: hex.count, by: 4).map { idx -> String in
            let start = hex.index(hex.startIndex, offsetBy: idx)
            let end = hex.index(start, offsetBy: 4)
            return String(hex[start..<end])
        }.joined(separator: " ")
    }

    private func validAccessToken() async -> String? {
        guard var session = authSession else { return nil }
        if session.expiresAt.timeIntervalSinceNow < 60 && !session.refreshToken.isEmpty && authClient.isConfigured {
            if let refreshed = try? await authClient.refresh(refreshToken: session.refreshToken) {
                session = refreshed
                try? persistSession(refreshed)
            }
        }
        return session.accessToken
    }

    private func prependLocalItem(_ item: LocalClipboardItem) {
        clipboardItems.removeAll { $0.id == item.id }
        clipboardItems.insert(item, at: 0)
        clipboardItems.sort {
            if $0.isPinned != $1.isPinned { return $0.isPinned && !$1.isPinned }
            return $0.createdAt > $1.createdAt
        }
        offlineStore.saveHistoryCache(clipboardItems)
    }

    private func updateItemSyncState(id: String, state: String) {
        if let idx = clipboardItems.firstIndex(where: { $0.id == id }) {
            let old = clipboardItems[idx]
            clipboardItems[idx] = LocalClipboardItem(
                id: old.id,
                sourceDeviceId: old.sourceDeviceId,
                sourceDeviceName: old.sourceDeviceName,
                contentType: old.contentType,
                textPreview: old.textPreview,
                fullText: old.fullText,
                mimeType: old.mimeType,
                fileSize: old.fileSize,
                imageWidth: old.imageWidth,
                imageHeight: old.imageHeight,
                localImagePath: old.localImagePath,
                localThumbnailPath: old.localThumbnailPath,
                contentHash: old.contentHash,
                isPinned: old.isPinned,
                isFavorite: old.isFavorite,
                createdAt: old.createdAt,
                syncState: state
            )
            offlineStore.saveHistoryCache(clipboardItems)
        }
    }

    private func startRetryTimer() {
        retryTimer?.invalidate()
        retryTimer = Timer.scheduledTimer(withTimeInterval: 8.0, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                await self.flushPendingQueue()
                if self.isAuthenticated {
                    await self.refreshDevices()
                }
            }
        }
    }

    private func vaultStorageKey(userId: String? = nil) -> String? {
        let uid = (userId ?? authSession?.userId)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return uid.isEmpty ? nil : "vault.keys.\(uid)"
    }

    public func saveVaultKey(_ key: Data, version: Int, makeActive: Bool = false) {
        vaultKeysByVersion[version] = key
        if makeActive || version >= currentKeyVersion {
            currentKeyVersion = version
        }
        hasVaultKey = vaultKeysByVersion[currentKeyVersion] != nil
        guard let storageKey = vaultStorageKey() else { return }
        let encoded = vaultKeysByVersion.reduce(into: [String: String]()) { acc, pair in
            acc["\(pair.key)"] = pair.value.base64EncodedString()
        }
        try? secureStore.saveCodable(encoded, forKey: storageKey)
    }

    private func loadKeysFromSecureStore(userId: String? = nil) {
        vaultKeysByVersion.removeAll()
        currentKeyVersion = 1
        hasVaultKey = false
        guard let storageKey = vaultStorageKey(userId: userId),
              let encoded = try? secureStore.loadCodable([String: String].self, forKey: storageKey) else { return }
        for (k, v) in encoded {
            if let ver = Int(k), let data = Data(base64Encoded: v) {
                vaultKeysByVersion[ver] = data
                currentKeyVersion = max(currentKeyVersion, ver)
            }
        }
        hasVaultKey = vaultKeysByVersion[currentKeyVersion] != nil
    }
}
