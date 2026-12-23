import AppKit
import Testing
@testable import UniversalSyncCore

@Suite("Universal Sync macOS Core Tests")
struct UniversalSyncCoreTests {
    @Test("X25519 key agreement + HKDF-SHA256 + AES-256-GCM clipboard roundtrip and tamper rejection")
    func x25519AndAesGcmRoundtrip() throws {
        let deviceA = CryptoEngine.generateX25519KeyPair()
        let deviceB = CryptoEngine.generateX25519KeyPair()
        let vaultKey = CryptoEngine.generateRandomVaultKey()

        let pairingId = "01950000-0000-7000-8000-000000000001"
        let devAId = "22222222-2222-4222-8222-222222222222"
        let devBId = "33333333-3333-4333-8333-333333333333"
        let userId = "11111111-1111-4111-8111-111111111111"

        let wrapped = try CryptoEngine.wrapVaultKey(
            vaultKey: vaultKey,
            myPrivateKeyData: deviceA.privateKeyData,
            peerPublicKeyBase64: deviceB.publicKeyBase64,
            pairingId: pairingId,
            senderDeviceId: devAId,
            targetDeviceId: devBId,
            keyVersion: 1
        )

        let unwrapped = try CryptoEngine.unwrapVaultKey(
            wrappedVaultKeyBase64: wrapped.wrappedVaultKeyBase64,
            wrapNonceBase64: wrapped.wrapNonceBase64,
            myPrivateKeyData: deviceB.privateKeyData,
            senderPublicKeyBase64: deviceA.publicKeyBase64,
            pairingId: pairingId,
            senderDeviceId: devAId,
            targetDeviceId: devBId,
            keyVersion: 1
        )
        #expect(unwrapped == vaultKey)

        let itemId = UUID().uuidString.lowercased()
        let message = "Hello from macOS Universal Sync 🔐"
        let encrypted = try CryptoEngine.encryptClipboardData(
            vaultKey: vaultKey,
            plaintext: Data(message.utf8),
            itemId: itemId,
            userId: userId,
            sourceDeviceId: devBId,
            contentType: .text,
            keyVersion: 1
        )

        let decrypted = try CryptoEngine.decryptClipboardData(
            vaultKey: unwrapped,
            combinedCipherAndTag: encrypted.ciphertextAndTag,
            nonceBase64: encrypted.nonceBase64,
            itemId: itemId,
            userId: userId,
            sourceDeviceId: devBId,
            contentType: .text,
            keyVersion: 1
        )
        #expect(String(data: decrypted, encoding: .utf8) == message)

        // Tampered AAD must fail authentication
        #expect(throws: Error.self) {
            try CryptoEngine.decryptClipboardData(
                vaultKey: unwrapped,
                combinedCipherAndTag: encrypted.ciphertextAndTag,
                nonceBase64: encrypted.nonceBase64,
                itemId: itemId,
                userId: userId,
                sourceDeviceId: "99999999-9999-4999-8999-999999999999",
                contentType: .text,
                keyVersion: 1
            )
        }
    }

    @Test("Keyed HMAC-SHA256 dedup hash is deterministic and domain-separated")
    func dedupHashDeterminism() throws {
        let key = CryptoEngine.generateRandomVaultKey()
        let h1 = try CryptoEngine.computeDedupHash(vaultKey: key, contentType: .url, plaintext: Data("https://example.com".utf8))
        let h2 = try CryptoEngine.computeDedupHash(vaultKey: key, contentType: .url, plaintext: Data("https://example.com".utf8))
        let h3 = try CryptoEngine.computeDedupHash(vaultKey: key, contentType: .text, plaintext: Data("https://example.com".utf8))
        #expect(h1 == h2)
        #expect(h1.count == 64)
        #expect(h1 != h3)
    }

    @Test("NSPasteboard monitoring, native paste writing, concealed type filtering, and loop prevention")
    func pasteboardMonitoringAndLoopPrevention() {
        let pb = NSPasteboard(name: NSPasteboard.Name("com.universalsync.test.\(UUID().uuidString)"))
        let monitor = ClipboardMonitor(pasteboard: pb)

        var capturedPayloads: [CapturedClipboardPayload] = []
        monitor.onCaptured = { payload in
            capturedPayloads.append(payload)
        }

        // 1. Local URL copy is captured
        pb.clearContents()
        pb.setString("https://universalsync.app/docs", forType: .string)
        monitor.pollOnce()
        #expect(capturedPayloads.count == 1)
        if case .text(let content, let type) = capturedPayloads[0] {
            #expect(content == "https://universalsync.app/docs")
            #expect(type == .url)
        } else {
            Issue.record("Expected text/url payload")
        }

        // 2. Remote clipboard received -> native write preserves string and prevents sync loop
        monitor.writeTextToClipboard("From Android Phone", originTag: "evt-123")
        #expect(pb.string(forType: .string) == "From Android Phone")
        #expect(pb.string(forType: ClipboardMonitor.originMarkerType) == "evt-123")
        monitor.pollOnce()
        #expect(capturedPayloads.count == 1)

        // 3. Concealed password-manager pasteboard entry is skipped
        pb.clearContents()
        pb.declareTypes([.string, NSPasteboard.PasteboardType("org.nspasteboard.ConcealedType")], owner: nil)
        pb.setString("SuperSecretPassword123!", forType: .string)
        pb.setString("", forType: NSPasteboard.PasteboardType("org.nspasteboard.ConcealedType"))
        monitor.pollOnce()
        #expect(capturedPayloads.count == 1)
    }

    @Test("NSPasteboard image handling preserves PNG + TIFF for Cmd+V and generates thumbnails")
    func imagePasteboardAndThumbnailGeneration() throws {
        let rep = NSBitmapImageRep(
            bitmapDataPlanes: nil,
            pixelsWide: 32,
            pixelsHigh: 24,
            bitsPerSample: 8,
            samplesPerPixel: 4,
            hasAlpha: true,
            isPlanar: false,
            colorSpaceName: .deviceRGB,
            bytesPerRow: 0,
            bitsPerPixel: 0
        )!
        let pngData = try #require(rep.representation(using: .png, properties: [:]))

        let pb = NSPasteboard(name: NSPasteboard.Name("com.universalsync.imgtest.\(UUID().uuidString)"))
        let monitor = ClipboardMonitor(pasteboard: pb)

        var capturedImages: [ProcessedClipboardImage] = []
        monitor.onCaptured = { payload in
            if case .image(let img) = payload {
                capturedImages.append(img)
            }
        }

        // Remote image written to NSPasteboard sets PNG + TIFF without triggering loop
        monitor.writeImageToClipboard(pngData, mimeType: "image/png", originTag: "img-evt-1")
        #expect(pb.data(forType: .png) != nil)
        #expect(pb.data(forType: .tiff) != nil)
        monitor.pollOnce()
        #expect(capturedImages.isEmpty)

        // Local screenshot copy (distinct image bytes) is detected with dimensions and JPEG thumbnail
        let localRep = NSBitmapImageRep(
            bitmapDataPlanes: nil,
            pixelsWide: 40,
            pixelsHigh: 30,
            bitsPerSample: 8,
            samplesPerPixel: 4,
            hasAlpha: true,
            isPlanar: false,
            colorSpaceName: .deviceRGB,
            bytesPerRow: 0,
            bitsPerPixel: 0
        )!
        let localPngData = try #require(localRep.representation(using: .png, properties: [:]))
        pb.clearContents()
        pb.setData(localPngData, forType: .png)
        monitor.pollOnce()
        try #require(capturedImages.count == 1)
        #expect(capturedImages[0].mimeType == "image/png")
        #expect(capturedImages[0].width == 40)
        #expect(capturedImages[0].height == 30)
        #expect(!capturedImages[0].thumbnailJpegData.isEmpty)
    }

    @Test("Offline queue persistence and exponential retry scheduling")
    func offlineQueuePersistenceAndBackoff() throws {
        let tmpDir = FileManager.default.temporaryDirectory.appendingPathComponent("usync-qtest-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: tmpDir) }

        let store = OfflineQueueStore(baseDirectory: tmpDir)
        let item = PendingClipboardUpload(
            id: "evt-offline-1",
            contentType: .text,
            text: "Copied offline",
            imageFilePath: nil,
            thumbnailFilePath: nil,
            mimeType: "text/plain",
            imageWidth: nil,
            imageHeight: nil,
            isPinned: false,
            attemptCount: 0,
            nextRetryAt: Date(),
            createdAt: Date()
        )
        store.enqueue(item)
        #expect(store.loadPendingQueue().count == 1)

        store.markRetry(id: "evt-offline-1")
        let retried = try #require(store.loadPendingQueue().first)
        #expect(retried.attemptCount == 1)
        #expect(retried.nextRetryAt > Date())

        store.removePending(id: "evt-offline-1")
        #expect(store.loadPendingQueue().isEmpty)
    }

    @MainActor
    @Test("Paused sync does not queue or upload, and offline capture queues safely")
    func syncCoordinatorPauseAndOfflineQueue() async throws {
        let tmpDir = FileManager.default.temporaryDirectory.appendingPathComponent("usync-coord-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: tmpDir) }

        let store = OfflineQueueStore(baseDirectory: tmpDir)
        let pb = NSPasteboard(name: NSPasteboard.Name("com.universalsync.coord.\(UUID().uuidString)"))
        let coordinator = SyncCoordinator(
            secureStore: InMemorySecureStore(),
            offlineStore: store,
            pasteboard: pb
        )
        coordinator.saveVaultKey(CryptoEngine.generateRandomVaultKey(), version: 1)
        coordinator.userProfile = UserProfile(
            id: "11111111-1111-4111-8111-111111111111",
            email: "test@universalsync.app",
            displayName: "Test",
            avatarUrl: nil,
            createdAt: "2026-12-23T00:00:00Z",
            updatedAt: "2026-12-23T00:00:00Z"
        )
        coordinator.currentDevice = DeviceInfo(
            id: "22222222-2222-4222-8222-222222222222",
            userId: "11111111-1111-4111-8111-111111111111",
            deviceName: "Test Mac",
            platform: .macos,
            devicePublicKey: CryptoEngine.generateX25519KeyPair().publicKeyBase64,
            appVersion: "1.0.0",
            deviceFingerprint: "fp-test",
            keyVersion: 1,
            lastSeenAt: "2026-12-23T00:00:00Z",
            isActive: true,
            revokedAt: nil,
            createdAt: "2026-12-23T00:00:00Z",
            syncState: nil
        )

        // TEST 7: Pause synchronization -> capture must NOT queue or upload
        coordinator.settings.autoSyncEnabled = false
        await coordinator.handleLocalClipboardCapture(.text(content: "Paused Secret", contentType: .text))
        #expect(coordinator.clipboardItems.isEmpty)
        #expect(coordinator.pendingUploadCount == 0)

        // TEST 5: Active sync while offline -> queues locally for recovery
        coordinator.settings.autoSyncEnabled = true
        await coordinator.handleLocalClipboardCapture(.text(content: "Offline Text", contentType: .text))
        #expect(coordinator.clipboardItems.count == 1)
        #expect(coordinator.pendingUploadCount == 1)
        #expect(store.loadPendingQueue().first?.text == "Offline Text")
    }

    @Test("Swift CryptoKit matches canonical cross-platform Node/Kotlin E2EE vector")
    func crossPlatformCryptoInteropVector() throws {
        func hexData(_ hex: String) -> Data {
            var bytes: [UInt8] = []
            var idx = hex.startIndex
            while idx < hex.endIndex {
                let next = hex.index(idx, offsetBy: 2)
                bytes.append(UInt8(hex[idx..<next], radix: 16)!)
                idx = next
            }
            return Data(bytes)
        }

        let alicePriv = hexData("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        let bobPubB64 = hexData("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f").base64EncodedString()
        let pairingId = "01950000-0000-7000-8000-000000000001"
        let wrapKey = try CryptoEngine.deriveWrapKey(privateKeyData: alicePriv, peerPublicKeyBase64: bobPubB64, pairingId: pairingId)
        let wrapHex = wrapKey.withUnsafeBytes { Data($0).map { String(format: "%02x", $0) }.joined() }
        #expect(wrapHex == "2c4a58a3b6e9f0a70277ce07792bd068efc0f8b38aeb667c927f278d985d5a3f")

        let vaultKey = hexData("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
        let itemId = "44444444-4444-4444-8444-444444444444"
        let userId = "11111111-1111-4111-8111-111111111111"
        let devId = "22222222-2222-4222-8222-222222222222"

        let itemKey = try CryptoEngine.deriveItemKey(vaultKey: vaultKey, itemId: itemId)
        let itemKeyHex = itemKey.withUnsafeBytes { Data($0).map { String(format: "%02x", $0) }.joined() }
        #expect(itemKeyHex == "dfc00411003dd3dacfd4cd4eb3f0a5aab31e5b3fe475a5ead72667a1e5ed9b9f")

        let cipherData = try #require(Data(base64Encoded: "XLIwlj34185r4YbRC2mcz/8UVeL+f0ppXBF5P2aQBnt63pxxTwqzb5/uLKrO6d9kmuJjkRk="))
        let plain = try CryptoEngine.decryptClipboardData(
            vaultKey: vaultKey,
            combinedCipherAndTag: cipherData,
            nonceBase64: "AQIDBAUGBwgJCgsM",
            itemId: itemId,
            userId: userId,
            sourceDeviceId: devId,
            contentType: .text,
            keyVersion: 1
        )
        #expect(String(data: plain, encoding: .utf8) == "Universal Sync Cross-Platform Vector!")
        let hash = try CryptoEngine.computeDedupHash(vaultKey: vaultKey, contentType: .text, plaintext: plain)
        #expect(hash == "0d64a7780f44ba89e8edaa861a14cf6cf578bd41cb37888420da3ca335d368bd")
    }
}
