package com.universalsync.app.data

enum class ClipboardContentType(val wireValue: String) {
    TEXT("text"),
    URL("url"),
    CODE("code"),
    IMAGE("image");

    companion object {
        fun fromWire(value: String?): ClipboardContentType =
            entries.firstOrNull { it.wireValue == value } ?: TEXT
    }
}

enum class ConnectionStatus(val wireValue: String) {
    ONLINE("online"),
    SYNCING("syncing"),
    PAUSED("paused"),
    OFFLINE("offline"),
    REVOKED("revoked");

    companion object {
        fun fromWire(value: String?): ConnectionStatus =
            entries.firstOrNull { it.wireValue == value } ?: OFFLINE
    }
}

enum class ThemePreference(val wireValue: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromWire(value: String?): ThemePreference =
            entries.firstOrNull { it.wireValue == value } ?: SYSTEM
    }
}

data class AuthSession(
    val accessToken: String,
    val refreshToken: String,
    val userId: String,
    val email: String,
    val expiresAtEpochMs: Long,
)

data class UserProfile(
    val id: String,
    val email: String,
    val displayName: String?,
)

data class DeviceInfo(
    val id: String,
    val userId: String,
    val deviceName: String,
    val platform: String,
    val devicePublicKey: String,
    val keyVersion: Int,
    val lastSeenAt: String,
    val isActive: Boolean,
    val connectionStatus: ConnectionStatus,
    val lastSyncAt: String?,
)

data class DeviceKeyEnvelope(
    val id: String,
    val targetDeviceId: String,
    val senderDeviceId: String,
    val senderPublicKey: String,
    val wrappedVaultKey: String,
    val wrapNonce: String,
    val contextSalt: String = "rotate",
    val keyVersion: Int,
)

data class ClipboardItemDto(
    val id: String,
    val userId: String,
    val sourceDeviceId: String?,
    val sourceDeviceName: String?,
    val contentType: ClipboardContentType,
    val encryptedContent: String?,
    val encryptionNonce: String,
    val keyVersion: Int,
    val contentHash: String,
    val storagePath: String?,
    val thumbnailPath: String?,
    val thumbnailNonce: String?,
    val mimeType: String?,
    val fileSize: Long?,
    val imageWidth: Int?,
    val imageHeight: Int?,
    val isPinned: Boolean,
    val isFavorite: Boolean,
    val createdAt: String,
)

data class LocalClipboardItem(
    val id: String,
    val sourceDeviceId: String?,
    val sourceDeviceName: String,
    val contentType: ClipboardContentType,
    val textPreview: String?,
    val fullText: String?,
    val mimeType: String?,
    val fileSize: Long?,
    val imageWidth: Int?,
    val imageHeight: Int?,
    val localImagePath: String?,
    val localThumbnailPath: String?,
    val contentHash: String,
    val isPinned: Boolean,
    val isFavorite: Boolean,
    val createdAtEpochMs: Long,
    val syncState: String,
)

data class UserSettings(
    val autoSyncEnabled: Boolean = true,
    val textSyncEnabled: Boolean = true,
    val imageSyncEnabled: Boolean = true,
    val wifiOnlyImages: Boolean = false,
    val historyRetentionDays: Int = 7,
    val notificationsEnabled: Boolean = true,
    val theme: ThemePreference = ThemePreference.SYSTEM,
    val sensitiveContentFilter: Boolean = true,
    val foregroundServiceEnabled: Boolean = true,
    val mobileDataAllowed: Boolean = true,
    val keyboardHeightScale: Float = 1.0f,
)

data class AppConfiguration(
    val backendBaseUrl: String = "https://universal-sync-backend.onrender.com",
    val supabaseUrl: String = "https://gloldvljxvuvhqjvmlau.supabase.co",
    val supabasePublishableKey: String = "sb_publishable_9w7FtuaGfsoRL93CDRZcpg_J04NRCjy",
)

data class PairingCreateResult(
    val pairingId: String,
    val pairingToken: String,
    val shortCode: String,
    val qrPayload: String,
    val sourceDeviceId: String,
    val sourcePublicKey: String,
    val expiresAt: String,
)

data class PairingStatusRecord(
    val id: String,
    val sourceDeviceId: String,
    val targetDeviceId: String?,
    val sourcePublicKey: String,
    val targetPublicKey: String?,
    val wrappedVaultKey: String?,
    val wrapNonce: String?,
    val keyVersion: Int,
    val status: String,
)

data class PendingUpload(
    val id: String,
    val contentType: ClipboardContentType,
    val text: String?,
    val imagePath: String?,
    val thumbnailPath: String?,
    val mimeType: String?,
    val imageWidth: Int?,
    val imageHeight: Int?,
    val isPinned: Boolean,
    val attemptCount: Int,
    val nextRetryAtEpochMs: Long,
    val createdAtEpochMs: Long,
)

data class ClearImagesResult(
    val deletedCount: Int,
    val deletedStorageObjects: Int,
    val storageUsageBytes: Long,
)
