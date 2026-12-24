import Foundation

public enum APIClientError: Error, LocalizedError {
    case invalidURL
    case httpError(Int, String, String?)
    case decodingError(String)

    public var errorDescription: String? {
        switch self {
        case .invalidURL: return "Invalid backend URL"
        case .httpError(let status, _, let msg):
            return msg ?? "HTTP error \(status)"
        case .decodingError(let msg):
            return "Failed to decode server response: \(msg)"
        }
    }

    public var errorCode: String? {
        if case .httpError(_, let code, _) = self { return code }
        return nil
    }
}

public struct APIErrorEnvelope: Decodable {
    public struct Body: Decodable {
        public let code: String
        public let message: String
    }
    public let error: Body
}

public struct ClipboardListResponse: Decodable, Sendable {
    public struct Pagination: Decodable, Sendable {
        public let total: Int
        public let limit: Int
        public let offset: Int
    }
    public let items: [ClipboardItemDTO]
    public let pagination: Pagination
}

public struct ClipboardCreateResponse: Decodable, Sendable {
    public let item: ClipboardItemDTO
    public let deduplicated: Bool
}

public struct ImageUploadChunkInitResponse: Decodable, Sendable {
    public struct Session: Decodable, Sendable {
        public let id: String
        public let clipboardItemId: String
        public let chunkSize: Int
        public let totalChunks: Int
    }
    public let session: Session
}

public final class APIClient: @unchecked Sendable {
    public var baseURL: String
    private let session: URLSession
    private let decoder: JSONDecoder

    public init(
        baseURL: String = "https://universal-sync-backend.onrender.com",
        session: URLSession = .shared
    ) {
        self.baseURL = baseURL.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        self.session = session
        self.decoder = JSONDecoder()
    }

    public func health() async throws -> Bool {
        let url = try makeURL("/health")
        var req = URLRequest(url: url)
        req.timeoutInterval = 5
        let (_, resp) = try await session.data(for: req)
        return (resp as? HTTPURLResponse)?.statusCode == 200
    }

    public func getMe(token: String) async throws -> AuthMeResponse {
        try await request(path: "/api/v1/auth/me", method: "GET", token: token)
    }

    public func deleteAccount(token: String) async throws {
        let _: [String: Bool] = try await request(path: "/api/v1/auth/account", method: "DELETE", token: token)
    }

    public func registerDevice(
        token: String,
        deviceName: String,
        platform: PlatformKind = .macos,
        devicePublicKey: String,
        appVersion: String,
        deviceFingerprint: String
    ) async throws -> DeviceInfo {
        struct Body: Encodable {
            let deviceName: String
            let platform: PlatformKind
            let devicePublicKey: String
            let appVersion: String
            let deviceFingerprint: String
        }
        struct Resp: Decodable { let device: DeviceInfo }
        let resp: Resp = try await request(
            path: "/api/v1/devices/register",
            method: "POST",
            token: token,
            body: Body(
                deviceName: deviceName,
                platform: platform,
                devicePublicKey: devicePublicKey,
                appVersion: appVersion,
                deviceFingerprint: deviceFingerprint
            )
        )
        return resp.device
    }

    public func listDevices(token: String) async throws -> [DeviceInfo] {
        struct Resp: Decodable { let devices: [DeviceInfo] }
        let resp: Resp = try await request(path: "/api/v1/devices", method: "GET", token: token)
        return resp.devices
    }

    public func updateDevice(
        token: String,
        deviceId: String,
        deviceName: String? = nil,
        connectionStatus: ConnectionStatus? = nil
    ) async throws -> DeviceInfo {
        struct Body: Encodable {
            let deviceName: String?
            let connectionStatus: ConnectionStatus?
        }
        struct Resp: Decodable { let device: DeviceInfo }
        let resp: Resp = try await request(
            path: "/api/v1/devices/\(deviceId)",
            method: "PATCH",
            token: token,
            body: Body(deviceName: deviceName, connectionStatus: connectionStatus)
        )
        return resp.device
    }

    public func revokeDevice(token: String, deviceId: String) async throws {
        struct Resp: Decodable { let revoked: Bool }
        let _: Resp = try await request(path: "/api/v1/devices/\(deviceId)", method: "DELETE", token: token)
    }

    public func getKeyEnvelopes(token: String, deviceId: String) async throws -> [DeviceKeyEnvelope] {
        struct Resp: Decodable { let envelopes: [DeviceKeyEnvelope] }
        let resp: Resp = try await request(path: "/api/v1/devices/\(deviceId)/key-envelopes", method: "GET", token: token)
        return resp.envelopes
    }

    public func rotateKeys(
        token: String,
        deviceId: String,
        keyVersion: Int,
        envelopes: [(targetDeviceId: String, wrappedVaultKey: String, wrapNonce: String)]
    ) async throws -> [DeviceKeyEnvelope] {
        struct EnvItem: Encodable {
            let targetDeviceId: String
            let wrappedVaultKey: String
            let wrapNonce: String
        }
        struct Body: Encodable {
            let keyVersion: Int
            let senderDeviceId: String
            let envelopes: [EnvItem]
        }
        struct Resp: Decodable { let envelopes: [DeviceKeyEnvelope] }
        let resp: Resp = try await request(
            path: "/api/v1/devices/keys/rotate",
            method: "POST",
            token: token,
            deviceId: deviceId,
            body: Body(
                keyVersion: keyVersion,
                senderDeviceId: deviceId,
                envelopes: envelopes.map {
                    EnvItem(targetDeviceId: $0.targetDeviceId, wrappedVaultKey: $0.wrappedVaultKey, wrapNonce: $0.wrapNonce)
                }
            )
        )
        return resp.envelopes
    }

    public func createPairing(token: String, deviceId: String, keyVersion: Int) async throws -> PairingCreateResponse {
        struct Body: Encodable {
            let sourceDeviceId: String
            let keyVersion: Int
        }
        return try await request(
            path: "/api/v1/pairing/create",
            method: "POST",
            token: token,
            deviceId: deviceId,
            body: Body(sourceDeviceId: deviceId, keyVersion: keyVersion)
        )
    }

    public func consumePairing(
        token: String,
        pairingToken: String?,
        shortCode: String?,
        targetDeviceId: String,
        targetPublicKey: String
    ) async throws -> PairingRecord {
        struct Body: Encodable {
            let pairingToken: String?
            let shortCode: String?
            let targetDeviceId: String
            let targetPublicKey: String
        }
        struct Resp: Decodable { let pairing: PairingRecord }
        let resp: Resp = try await request(
            path: "/api/v1/pairing/consume",
            method: "POST",
            token: token,
            body: Body(
                pairingToken: pairingToken,
                shortCode: shortCode,
                targetDeviceId: targetDeviceId,
                targetPublicKey: targetPublicKey
            )
        )
        return resp.pairing
    }

    public func completePairing(
        token: String,
        deviceId: String,
        pairingId: String,
        wrappedVaultKey: String,
        wrapNonce: String,
        keyVersion: Int
    ) async throws -> PairingRecord {
        struct Body: Encodable {
            let pairingId: String
            let wrappedVaultKey: String
            let wrapNonce: String
            let keyVersion: Int
        }
        struct Resp: Decodable { let pairing: PairingRecord }
        let resp: Resp = try await request(
            path: "/api/v1/pairing/complete",
            method: "POST",
            token: token,
            deviceId: deviceId,
            body: Body(
                pairingId: pairingId,
                wrappedVaultKey: wrappedVaultKey,
                wrapNonce: wrapNonce,
                keyVersion: keyVersion
            )
        )
        return resp.pairing
    }

    public func getPairingStatus(token: String, pairingId: String) async throws -> PairingRecord {
        struct Resp: Decodable { let pairing: PairingRecord }
        let resp: Resp = try await request(
            path: "/api/v1/pairing/status?pairingId=\(pairingId)",
            method: "GET",
            token: token
        )
        return resp.pairing
    }

    public func createClipboardItem(
        token: String,
        deviceId: String,
        id: String,
        contentType: ClipboardContentType,
        encryptedContent: String,
        encryptionNonce: String,
        keyVersion: Int,
        contentHash: String,
        mimeType: String = "text/plain",
        isPinned: Bool = false
    ) async throws -> ClipboardCreateResponse {
        struct Body: Encodable {
            let id: String
            let sourceDeviceId: String
            let contentType: ClipboardContentType
            let encryptedContent: String
            let encryptionNonce: String
            let keyVersion: Int
            let contentHash: String
            let mimeType: String
            let isPinned: Bool
        }
        return try await request(
            path: "/api/v1/clipboard",
            method: "POST",
            token: token,
            deviceId: deviceId,
            body: Body(
                id: id,
                sourceDeviceId: deviceId,
                contentType: contentType,
                encryptedContent: encryptedContent,
                encryptionNonce: encryptionNonce,
                keyVersion: keyVersion,
                contentHash: contentHash,
                mimeType: mimeType,
                isPinned: isPinned
            )
        )
    }

    public func listClipboardItems(
        token: String,
        deviceId: String,
        since: String? = nil,
        limit: Int = 50,
        offset: Int = 0
    ) async throws -> ClipboardListResponse {
        var query = "/api/v1/clipboard?limit=\(limit)&offset=\(offset)"
        if let since, let encoded = since.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) {
            query += "&since=\(encoded)"
        }
        return try await request(path: query, method: "GET", token: token, deviceId: deviceId)
    }

    public func updateClipboardItem(
        token: String,
        deviceId: String,
        itemId: String,
        isPinned: Bool? = nil,
        isFavorite: Bool? = nil
    ) async throws -> ClipboardItemDTO {
        struct Body: Encodable {
            let isPinned: Bool?
            let isFavorite: Bool?
        }
        struct Resp: Decodable { let item: ClipboardItemDTO }
        let resp: Resp = try await request(
            path: "/api/v1/clipboard/\(itemId)",
            method: "PATCH",
            token: token,
            deviceId: deviceId,
            body: Body(isPinned: isPinned, isFavorite: isFavorite)
        )
        return resp.item
    }

    public func deleteClipboardItem(token: String, deviceId: String, itemId: String) async throws {
        struct Resp: Decodable { let deleted: Bool }
        let _: Resp = try await request(
            path: "/api/v1/clipboard/\(itemId)",
            method: "DELETE",
            token: token,
            deviceId: deviceId
        )
    }

    public func bulkDeleteClipboardItems(token: String, deviceId: String, ids: [String]) async throws {
        struct Body: Encodable { let ids: [String] }
        struct Resp: Decodable { let deletedCount: Int }
        let _: Resp = try await request(
            path: "/api/v1/clipboard/bulk-delete",
            method: "POST",
            token: token,
            deviceId: deviceId,
            body: Body(ids: ids)
        )
    }

    public func clearClipboardHistory(token: String, deviceId: String, includePinned: Bool) async throws {
        struct Resp: Decodable { let deletedCount: Int }
        let _: Resp = try await request(
            path: "/api/v1/clipboard?includePinned=\(includePinned ? "true" : "false")",
            method: "DELETE",
            token: token,
            deviceId: deviceId
        )
    }

    public func clearStoredImages(
        token: String,
        deviceId: String,
        includePinned: Bool
    ) async throws -> ClearImagesResponse {
        try await request(
            path: "/api/v1/images?includePinned=\(includePinned ? "true" : "false")",
            method: "DELETE",
            token: token,
            deviceId: deviceId
        )
    }

    public func ackSync(
        token: String,
        deviceId: String,
        lastReceivedEventId: String?,
        connectionStatus: ConnectionStatus
    ) async throws {
        struct Body: Encodable {
            let lastReceivedEventId: String?
            let connectionStatus: ConnectionStatus
        }
        struct Resp: Decodable { let syncState: DeviceSyncState }
        let _: Resp = try await request(
            path: "/api/v1/clipboard/sync/ack",
            method: "POST",
            token: token,
            deviceId: deviceId,
            body: Body(lastReceivedEventId: lastReceivedEventId, connectionStatus: connectionStatus)
        )
    }

    public func uploadEncryptedImage(
        token: String,
        deviceId: String,
        clipboardItemId: String,
        encryptedImageData: Data,
        encryptedThumbnailData: Data?,
        encryptionNonce: String,
        thumbnailNonce: String?,
        keyVersion: Int,
        contentHash: String,
        mimeType: String,
        width: Int?,
        height: Int?,
        isPinned: Bool,
        onProgress: (@Sendable (Double) -> Void)? = nil
    ) async throws -> ClipboardCreateResponse {
        // Use chunked resumable upload for larger payloads (> 1.5 MB)
        if encryptedImageData.count > 1_500_000 {
            return try await uploadEncryptedImageChunked(
                token: token,
                deviceId: deviceId,
                clipboardItemId: clipboardItemId,
                encryptedImageData: encryptedImageData,
                encryptedThumbnailData: encryptedThumbnailData,
                encryptionNonce: encryptionNonce,
                thumbnailNonce: thumbnailNonce,
                keyVersion: keyVersion,
                contentHash: contentHash,
                mimeType: mimeType,
                width: width,
                height: height,
                isPinned: isPinned,
                onProgress: onProgress
            )
        }

        let boundary = "Boundary-\(UUID().uuidString)"
        let url = try makeURL("/api/v1/images/upload")
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.setValue(deviceId, forHTTPHeaderField: "X-Device-Id")
        req.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")

        var body = Data()
        func addField(_ name: String, _ value: String) {
            body.append(Data("--\(boundary)\r\n".utf8))
            body.append(Data("Content-Disposition: form-data; name=\"\(name)\"\r\n\r\n".utf8))
            body.append(Data("\(value)\r\n".utf8))
        }
        func addFile(_ name: String, _ filename: String, _ fileData: Data) {
            body.append(Data("--\(boundary)\r\n".utf8))
            body.append(Data("Content-Disposition: form-data; name=\"\(name)\"; filename=\"\(filename)\"\r\n".utf8))
            body.append(Data("Content-Type: application/octet-stream\r\n\r\n".utf8))
            body.append(fileData)
            body.append(Data("\r\n".utf8))
        }

        addField("clipboardItemId", clipboardItemId)
        addField("encryptionNonce", encryptionNonce)
        addField("keyVersion", "\(keyVersion)")
        addField("contentHash", contentHash)
        addField("mimeType", mimeType)
        addField("isPinned", isPinned ? "true" : "false")
        if let width { addField("imageWidth", "\(width)") }
        if let height { addField("imageHeight", "\(height)") }
        if let thumbnailNonce { addField("thumbnailNonce", thumbnailNonce) }
        addFile("image", "\(clipboardItemId).enc", encryptedImageData)
        if let encryptedThumbnailData {
            addFile("thumbnail", "\(clipboardItemId).thumb.enc", encryptedThumbnailData)
        }
        body.append(Data("--\(boundary)--\r\n".utf8))
        req.httpBody = body

        onProgress?(0.5)
        let (data, response) = try await session.data(for: req)
        onProgress?(1.0)
        return try decodeResponse(ClipboardCreateResponse.self, data: data, response: response)
    }

    private func uploadEncryptedImageChunked(
        token: String,
        deviceId: String,
        clipboardItemId: String,
        encryptedImageData: Data,
        encryptedThumbnailData: Data?,
        encryptionNonce: String,
        thumbnailNonce: String?,
        keyVersion: Int,
        contentHash: String,
        mimeType: String,
        width: Int?,
        height: Int?,
        isPinned: Bool,
        onProgress: (@Sendable (Double) -> Void)?
    ) async throws -> ClipboardCreateResponse {
        struct InitBody: Encodable {
            let clipboardItemId: String
            let mimeType: String
            let totalSize: Int
            let chunkSize: Int
        }
        let chunkSize = 1_048_576
        let initResp: ImageUploadChunkInitResponse = try await request(
            path: "/api/v1/images/upload/init",
            method: "POST",
            token: token,
            deviceId: deviceId,
            body: InitBody(
                clipboardItemId: clipboardItemId,
                mimeType: mimeType,
                totalSize: encryptedImageData.count,
                chunkSize: chunkSize
            )
        )

        let uploadId = initResp.session.id
        let totalChunks = initResp.session.totalChunks

        for idx in 0..<totalChunks {
            let start = idx * chunkSize
            let end = min(start + chunkSize, encryptedImageData.count)
            let chunk = encryptedImageData.subdata(in: start..<end)

            let url = try makeURL("/api/v1/images/upload/\(uploadId)/chunk/\(idx)")
            var req = URLRequest(url: url)
            req.httpMethod = "PUT"
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            req.setValue(deviceId, forHTTPHeaderField: "X-Device-Id")
            req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
            req.httpBody = chunk

            let (data, resp) = try await session.data(for: req)
            if let http = resp as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                throw parseHttpError(http.statusCode, data: data)
            }
            onProgress?(Double(idx + 1) / Double(totalChunks + 1))
        }

        struct CompleteBody: Encodable {
            let encryptionNonce: String
            let keyVersion: Int
            let contentHash: String
            let imageWidth: Int?
            let imageHeight: Int?
            let encryptedThumbnailBase64: String?
            let thumbnailNonce: String?
            let isPinned: Bool
        }
        let result: ClipboardCreateResponse = try await request(
            path: "/api/v1/images/upload/\(uploadId)/complete",
            method: "POST",
            token: token,
            deviceId: deviceId,
            body: CompleteBody(
                encryptionNonce: encryptionNonce,
                keyVersion: keyVersion,
                contentHash: contentHash,
                imageWidth: width,
                imageHeight: height,
                encryptedThumbnailBase64: encryptedThumbnailData?.base64EncodedString(),
                thumbnailNonce: thumbnailNonce,
                isPinned: isPinned
            )
        )
        onProgress?(1.0)
        return result
    }

    public func downloadEncryptedImage(
        token: String,
        deviceId: String,
        itemId: String,
        variant: String = "full"
    ) async throws -> (data: Data, nonce: String, keyVersion: Int, mimeType: String) {
        let url = try makeURL("/api/v1/images/\(itemId)?variant=\(variant)")
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.setValue(deviceId, forHTTPHeaderField: "X-Device-Id")

        let (data, response) = try await session.data(for: req)
        guard let http = response as? HTTPURLResponse else {
            throw APIClientError.decodingError("Invalid HTTP response")
        }
        guard (200...299).contains(http.statusCode) else {
            throw parseHttpError(http.statusCode, data: data)
        }
        let nonce = http.value(forHTTPHeaderField: "X-Encryption-Nonce") ?? ""
        let keyVersion = Int(http.value(forHTTPHeaderField: "X-Key-Version") ?? "1") ?? 1
        let mimeType = http.value(forHTTPHeaderField: "X-Mime-Type") ?? "image/png"
        return (data, nonce, keyVersion, mimeType)
    }

    public func getSettings(token: String) async throws -> UserSettings {
        struct Resp: Decodable { let settings: UserSettings }
        let resp: Resp = try await request(path: "/api/v1/settings", method: "GET", token: token)
        return resp.settings
    }

    public func updateSettings(token: String, deviceId: String?, settings: UserSettings) async throws -> UserSettings {
        struct Resp: Decodable { let settings: UserSettings }
        let resp: Resp = try await request(
            path: "/api/v1/settings",
            method: "PATCH",
            token: token,
            deviceId: deviceId,
            body: settings
        )
        return resp.settings
    }

    private func makeURL(_ path: String) throws -> URL {
        guard let url = URL(string: "\(baseURL)\(path)") else {
            throw APIClientError.invalidURL
        }
        return url
    }

    private func request<T: Decodable>(
        path: String,
        method: String,
        token: String,
        deviceId: String? = nil
    ) async throws -> T {
        let url = try makeURL(path)
        var req = URLRequest(url: url)
        req.httpMethod = method
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        if let deviceId { req.setValue(deviceId, forHTTPHeaderField: "X-Device-Id") }

        let (data, response) = try await session.data(for: req)
        return try decodeResponse(T.self, data: data, response: response)
    }

    private func request<T: Decodable, B: Encodable>(
        path: String,
        method: String,
        token: String,
        deviceId: String? = nil,
        body: B
    ) async throws -> T {
        let url = try makeURL(path)
        var req = URLRequest(url: url)
        req.httpMethod = method
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        if let deviceId { req.setValue(deviceId, forHTTPHeaderField: "X-Device-Id") }
        req.httpBody = try JSONEncoder().encode(body)

        let (data, response) = try await session.data(for: req)
        return try decodeResponse(T.self, data: data, response: response)
    }

    private func decodeResponse<T: Decodable>(_ type: T.Type, data: Data, response: URLResponse) throws -> T {
        guard let http = response as? HTTPURLResponse else {
            throw APIClientError.decodingError("Non-HTTP response")
        }
        guard (200...299).contains(http.statusCode) else {
            throw parseHttpError(http.statusCode, data: data)
        }
        do {
            return try decoder.decode(T.self, from: data)
        } catch {
            throw APIClientError.decodingError(error.localizedDescription)
        }
    }

    private func parseHttpError(_ status: Int, data: Data) -> APIClientError {
        if let envelope = try? decoder.decode(APIErrorEnvelope.self, from: data) {
            return .httpError(status, envelope.error.code, envelope.error.message)
        }
        return .httpError(status, "HTTP_\(status)", String(data: data, encoding: .utf8))
    }
}
