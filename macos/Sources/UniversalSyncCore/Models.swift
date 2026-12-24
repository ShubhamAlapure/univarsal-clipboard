import Foundation

public enum PlatformKind: String, Codable, Sendable {
    case android
    case macos
    case ios
    case windows
    case linux
    case web
}

public enum ClipboardContentType: String, Codable, CaseIterable, Sendable {
    case text
    case url
    case code
    case image
}

public enum ThemePreference: String, Codable, CaseIterable, Sendable {
    case system
    case light
    case dark
}

public enum ConnectionStatus: String, Codable, Sendable {
    case online
    case syncing
    case paused
    case offline
    case revoked
}

public struct UserProfile: Codable, Equatable, Sendable {
    public let id: String
    public let email: String
    public let displayName: String?
    public let avatarUrl: String?
    public let createdAt: String
    public let updatedAt: String
}

public struct DeviceSyncState: Codable, Equatable, Sendable {
    public let id: String
    public let deviceId: String
    public let userId: String
    public let lastReceivedEventId: String?
    public let lastSyncAt: String?
    public let connectionStatus: ConnectionStatus
    public let updatedAt: String
}

public struct DeviceInfo: Codable, Identifiable, Equatable, Sendable {
    public let id: String
    public let userId: String
    public let deviceName: String
    public let platform: PlatformKind
    public let devicePublicKey: String
    public let appVersion: String
    public let deviceFingerprint: String?
    public let keyVersion: Int
    public let lastSeenAt: String
    public let isActive: Bool
    public let revokedAt: String?
    public let createdAt: String
    public let syncState: DeviceSyncState?
}

public struct DeviceKeyEnvelope: Codable, Equatable, Sendable {
    public let id: String
    public let userId: String
    public let targetDeviceId: String
    public let senderDeviceId: String
    public let senderPublicKey: String
    public let wrappedVaultKey: String
    public let wrapNonce: String
    public let contextSalt: String?
    public let keyVersion: Int
    public let createdAt: String
}

public struct ClipboardItemDTO: Codable, Identifiable, Equatable, Sendable {
    public let id: String
    public let userId: String
    public let sourceDeviceId: String?
    public let sourceDeviceName: String?
    public let contentType: ClipboardContentType
    public let encryptedContent: String?
    public let encryptionNonce: String
    public let keyVersion: Int
    public let contentHash: String
    public let storagePath: String?
    public let thumbnailPath: String?
    public let thumbnailNonce: String?
    public let mimeType: String?
    public let fileSize: Int?
    public let imageWidth: Int?
    public let imageHeight: Int?
    public let isPinned: Bool
    public let isFavorite: Bool
    public let createdAt: String
    public let updatedAt: String
    public let expiresAt: String?
}

public struct LocalClipboardItem: Codable, Identifiable, Equatable, Hashable, Sendable {
    public let id: String
    public let sourceDeviceId: String?
    public let sourceDeviceName: String
    public let contentType: ClipboardContentType
    public let textPreview: String?
    public let fullText: String?
    public let mimeType: String?
    public let fileSize: Int?
    public let imageWidth: Int?
    public let imageHeight: Int?
    public let localImagePath: String?
    public let localThumbnailPath: String?
    public let contentHash: String
    public var isPinned: Bool
    public var isFavorite: Bool
    public let createdAt: Date
    public let syncState: String

    public init(
        id: String,
        sourceDeviceId: String?,
        sourceDeviceName: String,
        contentType: ClipboardContentType,
        textPreview: String?,
        fullText: String?,
        mimeType: String?,
        fileSize: Int?,
        imageWidth: Int?,
        imageHeight: Int?,
        localImagePath: String?,
        localThumbnailPath: String?,
        contentHash: String,
        isPinned: Bool,
        isFavorite: Bool,
        createdAt: Date,
        syncState: String
    ) {
        self.id = id
        self.sourceDeviceId = sourceDeviceId
        self.sourceDeviceName = sourceDeviceName
        self.contentType = contentType
        self.textPreview = textPreview
        self.fullText = fullText
        self.mimeType = mimeType
        self.fileSize = fileSize
        self.imageWidth = imageWidth
        self.imageHeight = imageHeight
        self.localImagePath = localImagePath
        self.localThumbnailPath = localThumbnailPath
        self.contentHash = contentHash
        self.isPinned = isPinned
        self.isFavorite = isFavorite
        self.createdAt = createdAt
        self.syncState = syncState
    }
}

public struct UserSettings: Codable, Equatable, Sendable {
    public var autoSyncEnabled: Bool
    public var textSyncEnabled: Bool
    public var imageSyncEnabled: Bool
    public var wifiOnlyImages: Bool
    public var historyRetentionDays: Int
    public var notificationsEnabled: Bool
    public var theme: ThemePreference
    public var sensitiveContentFilter: Bool

    public static let defaults = UserSettings(
        autoSyncEnabled: true,
        textSyncEnabled: true,
        imageSyncEnabled: true,
        wifiOnlyImages: false,
        historyRetentionDays: 7,
        notificationsEnabled: true,
        theme: .system,
        sensitiveContentFilter: true
    )
}

public struct PairingCreateResponse: Codable, Equatable, Sendable {
    public let pairingId: String
    public let pairingToken: String
    public let shortCode: String
    public let qrPayload: String
    public let sourceDeviceId: String
    public let sourcePublicKey: String
    public let expiresAt: String
}

public struct PairingRecord: Codable, Equatable, Sendable {
    public let id: String
    public let userId: String
    public let sourceDeviceId: String
    public let targetDeviceId: String?
    public let sourcePublicKey: String
    public let targetPublicKey: String?
    public let wrappedVaultKey: String?
    public let wrapNonce: String?
    public let keyVersion: Int
    public let status: String
    public let expiresAt: String
}

public struct AuthSession: Codable, Equatable, Sendable {
    public let accessToken: String
    public let refreshToken: String
    public let userId: String
    public let email: String
    public let expiresAt: Date
}

public struct AppConfiguration: Codable, Equatable, Sendable {
    public var backendBaseURL: String
    public var supabaseURL: String
    public var supabasePublishableKey: String
    public var globalShortcutsEnabled: Bool

    public static let defaults = AppConfiguration(
        backendBaseURL: "https://universal-sync-backend.onrender.com",
        supabaseURL: "https://gloldvljxvuvhqjvmlau.supabase.co",
        supabasePublishableKey: "sb_publishable_9w7FtuaGfsoRL93CDRZcpg_J04NRCjy",
        globalShortcutsEnabled: true
    )
}

public struct PendingClipboardUpload: Codable, Identifiable, Equatable, Sendable {
    public let id: String
    public let contentType: ClipboardContentType
    public let text: String?
    public let imageFilePath: String?
    public let thumbnailFilePath: String?
    public let mimeType: String?
    public let imageWidth: Int?
    public let imageHeight: Int?
    public let isPinned: Bool
    public var attemptCount: Int
    public var nextRetryAt: Date
    public let createdAt: Date
}

public struct AuthMeResponse: Codable, Sendable {
    public let profile: UserProfile
    public let settings: UserSettings
    public let devices: [DeviceInfo]
    public let storageUsageBytes: Int
}

public struct ClearImagesResponse: Codable, Equatable, Sendable {
    public let deletedCount: Int
    public let deletedStorageObjects: Int
    public let storageUsageBytes: Int
}
