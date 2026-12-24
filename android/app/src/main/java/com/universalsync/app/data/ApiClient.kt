package com.universalsync.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class ApiException(
    val statusCode: Int,
    val errorCode: String,
    message: String,
) : Exception(message)

data class AuthMePayload(
    val profile: UserProfile,
    val settings: UserSettings,
    val devices: List<DeviceInfo>,
    val storageUsageBytes: Long,
)

data class DownloadedEncryptedImage(
    val data: ByteArray,
    val nonceBase64: String,
    val keyVersion: Int,
    val mimeType: String,
)

class ApiClient(
    @Volatile var baseUrl: String = "https://universal-sync-backend.onrender.com",
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val octetMedia = "application/octet-stream".toMediaType()

    suspend fun health(): Boolean = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("${baseUrl.trimEnd('/')}/health").get().build()
        runCatching {
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun getMe(token: String): AuthMePayload = withContext(Dispatchers.IO) {
        val json = execJson("GET", "/api/v1/auth/me", token)
        val profJson = json.getJSONObject("profile")
        val settingsJson = json.getJSONObject("settings")
        val devicesArr = json.getJSONArray("devices")
        AuthMePayload(
            profile = UserProfile(
                id = profJson.getString("id"),
                email = profJson.getString("email"),
                displayName = profJson.optString("displayName").takeIf { it.isNotBlank() && it != "null" },
            ),
            settings = parseSettings(settingsJson),
            devices = (0 until devicesArr.length()).map { parseDevice(devicesArr.getJSONObject(it)) },
            storageUsageBytes = json.optLong("storageUsageBytes", 0L),
        )
    }

    suspend fun deleteAccount(token: String) = withContext(Dispatchers.IO) {
        execJson("DELETE", "/api/v1/auth/account", token)
        Unit
    }

    suspend fun registerDevice(
        token: String,
        deviceName: String,
        devicePublicKey: String,
        appVersion: String,
        deviceFingerprint: String,
    ): DeviceInfo = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("deviceName", deviceName)
            put("platform", "android")
            put("devicePublicKey", devicePublicKey)
            put("appVersion", appVersion)
            put("deviceFingerprint", deviceFingerprint)
        }
        val resp = execJson("POST", "/api/v1/devices/register", token, body = body)
        parseDevice(resp.getJSONObject("device"))
    }

    suspend fun listDevices(token: String): List<DeviceInfo> = withContext(Dispatchers.IO) {
        val resp = execJson("GET", "/api/v1/devices", token)
        val arr = resp.getJSONArray("devices")
        (0 until arr.length()).map { parseDevice(arr.getJSONObject(it)) }
    }

    suspend fun updateDevice(
        token: String,
        deviceId: String,
        deviceName: String? = null,
        connectionStatus: ConnectionStatus? = null,
    ): DeviceInfo = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            if (deviceName != null) put("deviceName", deviceName)
            if (connectionStatus != null) put("connectionStatus", connectionStatus.wireValue)
        }
        val resp = execJson("PATCH", "/api/v1/devices/$deviceId", token, body = body)
        parseDevice(resp.getJSONObject("device"))
    }

    suspend fun revokeDevice(token: String, deviceId: String) = withContext(Dispatchers.IO) {
        execJson("DELETE", "/api/v1/devices/$deviceId", token)
        Unit
    }

    suspend fun getKeyEnvelopes(token: String, deviceId: String): List<DeviceKeyEnvelope> =
        withContext(Dispatchers.IO) {
            val resp = execJson("GET", "/api/v1/devices/$deviceId/key-envelopes", token)
            val arr = resp.getJSONArray("envelopes")
            (0 until arr.length()).map { idx ->
                val o = arr.getJSONObject(idx)
                DeviceKeyEnvelope(
                    id = o.getString("id"),
                    targetDeviceId = o.getString("targetDeviceId"),
                    senderDeviceId = o.getString("senderDeviceId"),
                    senderPublicKey = o.getString("senderPublicKey"),
                    wrappedVaultKey = o.getString("wrappedVaultKey"),
                    wrapNonce = o.getString("wrapNonce"),
                    contextSalt = o.optString("contextSalt").takeIf { it.isNotBlank() && it != "null" } ?: "rotate",
                    keyVersion = o.getInt("keyVersion"),
                )
            }
        }

    suspend fun rotateKeys(
        token: String,
        deviceId: String,
        keyVersion: Int,
        envelopes: List<Triple<String, String, String>>,
    ) = withContext(Dispatchers.IO) {
        val arr = JSONArray()
        for ((targetId, wrapped, nonce) in envelopes) {
            arr.put(
                JSONObject().apply {
                    put("targetDeviceId", targetId)
                    put("wrappedVaultKey", wrapped)
                    put("wrapNonce", nonce)
                },
            )
        }
        val body = JSONObject().apply {
            put("keyVersion", keyVersion)
            put("senderDeviceId", deviceId)
            put("envelopes", arr)
        }
        execJson("POST", "/api/v1/devices/keys/rotate", token, deviceId = deviceId, body = body)
        Unit
    }

    suspend fun createPairing(
        token: String,
        deviceId: String,
        keyVersion: Int,
    ): PairingCreateResult = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("sourceDeviceId", deviceId)
            put("keyVersion", keyVersion)
        }
        val o = execJson("POST", "/api/v1/pairing/create", token, deviceId = deviceId, body = body)
        PairingCreateResult(
            pairingId = o.getString("pairingId"),
            pairingToken = o.getString("pairingToken"),
            shortCode = o.getString("shortCode"),
            qrPayload = o.getString("qrPayload"),
            sourceDeviceId = o.getString("sourceDeviceId"),
            sourcePublicKey = o.getString("sourcePublicKey"),
            expiresAt = o.getString("expiresAt"),
        )
    }

    suspend fun consumePairing(
        token: String,
        pairingToken: String?,
        shortCode: String?,
        targetDeviceId: String,
        targetPublicKey: String,
    ): PairingStatusRecord = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            if (!pairingToken.isNullOrBlank()) put("pairingToken", pairingToken)
            if (!shortCode.isNullOrBlank()) put("shortCode", shortCode)
            put("targetDeviceId", targetDeviceId)
            put("targetPublicKey", targetPublicKey)
        }
        val resp = execJson("POST", "/api/v1/pairing/consume", token, body = body)
        parsePairing(resp.getJSONObject("pairing"))
    }

    suspend fun completePairing(
        token: String,
        deviceId: String,
        pairingId: String,
        wrappedVaultKey: String,
        wrapNonce: String,
        keyVersion: Int,
    ): PairingStatusRecord = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("pairingId", pairingId)
            put("wrappedVaultKey", wrappedVaultKey)
            put("wrapNonce", wrapNonce)
            put("keyVersion", keyVersion)
        }
        val resp = execJson("POST", "/api/v1/pairing/complete", token, deviceId = deviceId, body = body)
        parsePairing(resp.getJSONObject("pairing"))
    }

    suspend fun getPairingStatus(token: String, pairingId: String): PairingStatusRecord =
        withContext(Dispatchers.IO) {
            val resp = execJson("GET", "/api/v1/pairing/status?pairingId=$pairingId", token)
            parsePairing(resp.getJSONObject("pairing"))
        }

    suspend fun createClipboardItem(
        token: String,
        deviceId: String,
        id: String,
        contentType: ClipboardContentType,
        encryptedContent: String,
        encryptionNonce: String,
        keyVersion: Int,
        contentHash: String,
        isPinned: Boolean = false,
    ): ClipboardItemDto = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("id", id)
            put("sourceDeviceId", deviceId)
            put("contentType", contentType.wireValue)
            put("encryptedContent", encryptedContent)
            put("encryptionNonce", encryptionNonce)
            put("keyVersion", keyVersion)
            put("contentHash", contentHash)
            put("mimeType", "text/plain")
            put("isPinned", isPinned)
        }
        val resp = execJson("POST", "/api/v1/clipboard", token, deviceId = deviceId, body = body)
        parseClipboardItem(resp.getJSONObject("item"))
    }

    suspend fun listClipboardItems(
        token: String,
        deviceId: String,
        since: String? = null,
        limit: Int = 50,
    ): List<ClipboardItemDto> = withContext(Dispatchers.IO) {
        var path = "/api/v1/clipboard?limit=$limit&offset=0"
        if (!since.isNullOrBlank()) {
            path += "&since=${URLEncoder.encode(since, "UTF-8")}"
        }
        val resp = execJson("GET", path, token, deviceId = deviceId)
        val arr = resp.getJSONArray("items")
        (0 until arr.length()).map { parseClipboardItem(arr.getJSONObject(it)) }
    }

    suspend fun updateClipboardItem(
        token: String,
        deviceId: String,
        itemId: String,
        isPinned: Boolean? = null,
        isFavorite: Boolean? = null,
    ): ClipboardItemDto = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            if (isPinned != null) put("isPinned", isPinned)
            if (isFavorite != null) put("isFavorite", isFavorite)
        }
        val resp = execJson("PATCH", "/api/v1/clipboard/$itemId", token, deviceId = deviceId, body = body)
        parseClipboardItem(resp.getJSONObject("item"))
    }

    suspend fun deleteClipboardItem(token: String, deviceId: String, itemId: String) =
        withContext(Dispatchers.IO) {
            execJson("DELETE", "/api/v1/clipboard/$itemId", token, deviceId = deviceId)
            Unit
        }

    suspend fun bulkDeleteClipboardItems(token: String, deviceId: String, ids: List<String>) =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("ids", JSONArray(ids))
            execJson("POST", "/api/v1/clipboard/bulk-delete", token, deviceId = deviceId, body = body)
            Unit
        }

    suspend fun clearClipboardHistory(token: String, deviceId: String, includePinned: Boolean) =
        withContext(Dispatchers.IO) {
            execJson(
                "DELETE",
                "/api/v1/clipboard?includePinned=${if (includePinned) "true" else "false"}",
                token,
                deviceId = deviceId,
            )
            Unit
        }

    suspend fun clearStoredImages(
        token: String,
        deviceId: String,
        includePinned: Boolean,
    ): ClearImagesResult = withContext(Dispatchers.IO) {
        val resp = execJson(
            "DELETE",
            "/api/v1/images?includePinned=${if (includePinned) "true" else "false"}",
            token,
            deviceId = deviceId,
        )
        ClearImagesResult(
            deletedCount = resp.optInt("deletedCount", 0),
            deletedStorageObjects = resp.optInt("deletedStorageObjects", 0),
            storageUsageBytes = resp.optLong("storageUsageBytes", 0L),
        )
    }

    suspend fun uploadEncryptedImage(
        token: String,
        deviceId: String,
        clipboardItemId: String,
        encryptedImage: ByteArray,
        encryptedThumbnail: ByteArray?,
        encryptionNonce: String,
        thumbnailNonce: String?,
        keyVersion: Int,
        contentHash: String,
        mimeType: String,
        width: Int?,
        height: Int?,
        isPinned: Boolean = false,
        onProgress: ((Float) -> Unit)? = null,
    ): ClipboardItemDto = withContext(Dispatchers.IO) {
        if (encryptedImage.size > 1_500_000) {
            return@withContext uploadChunkedImage(
                token = token,
                deviceId = deviceId,
                clipboardItemId = clipboardItemId,
                encryptedImage = encryptedImage,
                encryptedThumbnail = encryptedThumbnail,
                encryptionNonce = encryptionNonce,
                thumbnailNonce = thumbnailNonce,
                keyVersion = keyVersion,
                contentHash = contentHash,
                mimeType = mimeType,
                width = width,
                height = height,
                isPinned = isPinned,
                onProgress = onProgress,
            )
        }

        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("clipboardItemId", clipboardItemId)
            .addFormDataPart("encryptionNonce", encryptionNonce)
            .addFormDataPart("keyVersion", keyVersion.toString())
            .addFormDataPart("contentHash", contentHash)
            .addFormDataPart("mimeType", mimeType)
            .addFormDataPart("isPinned", isPinned.toString())
            .apply {
                if (width != null) addFormDataPart("imageWidth", width.toString())
                if (height != null) addFormDataPart("imageHeight", height.toString())
                if (thumbnailNonce != null) addFormDataPart("thumbnailNonce", thumbnailNonce)
                addFormDataPart("image", "$clipboardItemId.enc", encryptedImage.toRequestBody(octetMedia))
                if (encryptedThumbnail != null) {
                    addFormDataPart(
                        "thumbnail",
                        "$clipboardItemId.thumb.enc",
                        encryptedThumbnail.toRequestBody(octetMedia),
                    )
                }
            }
            .build()

        onProgress?.invoke(0.5f)
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/v1/images/upload")
            .post(multipart)
            .header("Authorization", "Bearer $token")
            .header("X-Device-Id", deviceId)
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val json = parseResponseOrThrow(resp.code, resp.body?.string().orEmpty(), resp.isSuccessful)
            onProgress?.invoke(1.0f)
            parseClipboardItem(json.getJSONObject("item"))
        }
    }

    private suspend fun uploadChunkedImage(
        token: String,
        deviceId: String,
        clipboardItemId: String,
        encryptedImage: ByteArray,
        encryptedThumbnail: ByteArray?,
        encryptionNonce: String,
        thumbnailNonce: String?,
        keyVersion: Int,
        contentHash: String,
        mimeType: String,
        width: Int?,
        height: Int?,
        isPinned: Boolean,
        onProgress: ((Float) -> Unit)?,
    ): ClipboardItemDto {
        val chunkSize = 1_048_576
        val initBody = JSONObject().apply {
            put("clipboardItemId", clipboardItemId)
            put("mimeType", mimeType)
            put("totalSize", encryptedImage.size)
            put("chunkSize", chunkSize)
        }
        val initJson = execJson("POST", "/api/v1/images/upload/init", token, deviceId = deviceId, body = initBody)
        val session = initJson.getJSONObject("session")
        val uploadId = session.getString("id")
        val totalChunks = session.getInt("totalChunks")

        for (i in 0 until totalChunks) {
            val start = i * chunkSize
            val end = minOf(start + chunkSize, encryptedImage.size)
            val chunk = encryptedImage.copyOfRange(start, end)
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/v1/images/upload/$uploadId/chunk/$i")
                .put(chunk.toRequestBody(octetMedia))
                .header("Authorization", "Bearer $token")
                .header("X-Device-Id", deviceId)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                parseResponseOrThrow(resp.code, resp.body?.string().orEmpty(), resp.isSuccessful)
            }
            onProgress?.invoke((i + 1).toFloat() / (totalChunks + 1).toFloat())
        }

        val completeBody = JSONObject().apply {
            put("encryptionNonce", encryptionNonce)
            put("keyVersion", keyVersion)
            put("contentHash", contentHash)
            put("isPinned", isPinned)
            if (width != null) put("imageWidth", width)
            if (height != null) put("imageHeight", height)
            if (encryptedThumbnail != null && thumbnailNonce != null) {
                put("encryptedThumbnailBase64", java.util.Base64.getEncoder().encodeToString(encryptedThumbnail))
                put("thumbnailNonce", thumbnailNonce)
            }
        }
        val completeJson = execJson(
            "POST",
            "/api/v1/images/upload/$uploadId/complete",
            token,
            deviceId = deviceId,
            body = completeBody,
        )
        onProgress?.invoke(1.0f)
        return parseClipboardItem(completeJson.getJSONObject("item"))
    }

    suspend fun downloadEncryptedImage(
        token: String,
        deviceId: String,
        itemId: String,
        variant: String = "full",
    ): DownloadedEncryptedImage = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/v1/images/$itemId?variant=$variant")
            .get()
            .header("Authorization", "Bearer $token")
            .header("X-Device-Id", deviceId)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            if (!resp.isSuccessful) {
                parseResponseOrThrow(resp.code, bytes.toString(Charsets.UTF_8), false)
            }
            DownloadedEncryptedImage(
                data = bytes,
                nonceBase64 = resp.header("X-Encryption-Nonce").orEmpty(),
                keyVersion = resp.header("X-Key-Version")?.toIntOrNull() ?: 1,
                mimeType = resp.header("X-Mime-Type") ?: "image/png",
            )
        }
    }

    suspend fun updateSettings(token: String, deviceId: String?, settings: UserSettings): UserSettings =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("autoSyncEnabled", settings.autoSyncEnabled)
                put("textSyncEnabled", settings.textSyncEnabled)
                put("imageSyncEnabled", settings.imageSyncEnabled)
                put("wifiOnlyImages", settings.wifiOnlyImages)
                put("historyRetentionDays", settings.historyRetentionDays)
                put("notificationsEnabled", settings.notificationsEnabled)
                put("theme", settings.theme.wireValue)
                put("sensitiveContentFilter", settings.sensitiveContentFilter)
            }
            val resp = execJson("PATCH", "/api/v1/settings", token, deviceId = deviceId, body = body)
            parseSettings(resp.getJSONObject("settings"))
        }

    private fun execJson(
        method: String,
        path: String,
        token: String,
        deviceId: String? = null,
        body: JSONObject? = null,
    ): JSONObject {
        val url = "${baseUrl.trimEnd('/')}$path"
        val reqBody = body?.toString()?.toRequestBody(jsonMedia)
            ?: if (method == "POST" || method == "PATCH" || method == "PUT") {
                "{}".toRequestBody(jsonMedia)
            } else null

        val builder = Request.Builder()
            .url(url)
            .method(method, reqBody)
            .header("Authorization", "Bearer $token")
        if (deviceId != null) {
            builder.header("X-Device-Id", deviceId)
        }
        httpClient.newCall(builder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            return parseResponseOrThrow(resp.code, raw, resp.isSuccessful)
        }
    }

    private fun parseResponseOrThrow(status: Int, rawBody: String, isSuccessful: Boolean): JSONObject {
        val json = runCatching { JSONObject(rawBody) }.getOrNull()
        if (!isSuccessful) {
            val errObj = json?.optJSONObject("error")
            val code = errObj?.optString("code")?.takeIf { it.isNotBlank() } ?: "HTTP_$status"
            val msg = errObj?.optString("message")?.takeIf { it.isNotBlank() } ?: "Request failed ($status)"
            throw ApiException(status, code, msg)
        }
        return json ?: JSONObject()
    }

    fun parseClipboardItem(o: JSONObject): ClipboardItemDto = ClipboardItemDto(
        id = o.getString("id"),
        userId = o.getString("userId"),
        sourceDeviceId = o.optString("sourceDeviceId").takeIf { it.isNotBlank() && it != "null" },
        sourceDeviceName = o.optString("sourceDeviceName").takeIf { it.isNotBlank() && it != "null" },
        contentType = ClipboardContentType.fromWire(o.optString("contentType")),
        encryptedContent = o.optString("encryptedContent").takeIf { it.isNotBlank() && it != "null" },
        encryptionNonce = o.getString("encryptionNonce"),
        keyVersion = o.optInt("keyVersion", 1),
        contentHash = o.getString("contentHash"),
        storagePath = o.optString("storagePath").takeIf { it.isNotBlank() && it != "null" },
        thumbnailPath = o.optString("thumbnailPath").takeIf { it.isNotBlank() && it != "null" },
        thumbnailNonce = o.optString("thumbnailNonce").takeIf { it.isNotBlank() && it != "null" },
        mimeType = o.optString("mimeType").takeIf { it.isNotBlank() && it != "null" },
        fileSize = if (o.has("fileSize") && !o.isNull("fileSize")) o.getLong("fileSize") else null,
        imageWidth = if (o.has("imageWidth") && !o.isNull("imageWidth")) o.getInt("imageWidth") else null,
        imageHeight = if (o.has("imageHeight") && !o.isNull("imageHeight")) o.getInt("imageHeight") else null,
        isPinned = o.optBoolean("isPinned", false),
        isFavorite = o.optBoolean("isFavorite", false),
        createdAt = o.optString("createdAt"),
    )

    private fun parseDevice(o: JSONObject): DeviceInfo {
        val syncState = o.optJSONObject("syncState")
        return DeviceInfo(
            id = o.getString("id"),
            userId = o.getString("userId"),
            deviceName = o.getString("deviceName"),
            platform = o.getString("platform"),
            devicePublicKey = o.getString("devicePublicKey"),
            keyVersion = o.optInt("keyVersion", 1),
            lastSeenAt = o.optString("lastSeenAt"),
            isActive = o.optBoolean("isActive", true),
            connectionStatus = ConnectionStatus.fromWire(syncState?.optString("connectionStatus")),
            lastSyncAt = syncState?.optString("lastSyncAt")?.takeIf { it.isNotBlank() && it != "null" },
        )
    }

    private fun parsePairing(o: JSONObject): PairingStatusRecord = PairingStatusRecord(
        id = o.getString("id"),
        sourceDeviceId = o.getString("sourceDeviceId"),
        targetDeviceId = o.optString("targetDeviceId").takeIf { it.isNotBlank() && it != "null" },
        sourcePublicKey = o.getString("sourcePublicKey"),
        targetPublicKey = o.optString("targetPublicKey").takeIf { it.isNotBlank() && it != "null" },
        wrappedVaultKey = o.optString("wrappedVaultKey").takeIf { it.isNotBlank() && it != "null" },
        wrapNonce = o.optString("wrapNonce").takeIf { it.isNotBlank() && it != "null" },
        keyVersion = o.optInt("keyVersion", 1),
        status = o.getString("status"),
    )

    fun parseSettings(o: JSONObject): UserSettings = UserSettings(
        autoSyncEnabled = o.optBoolean("autoSyncEnabled", true),
        textSyncEnabled = o.optBoolean("textSyncEnabled", true),
        imageSyncEnabled = o.optBoolean("imageSyncEnabled", true),
        wifiOnlyImages = o.optBoolean("wifiOnlyImages", false),
        historyRetentionDays = o.optInt("historyRetentionDays", 7),
        notificationsEnabled = o.optBoolean("notificationsEnabled", true),
        theme = ThemePreference.fromWire(o.optString("theme")),
        sensitiveContentFilter = o.optBoolean("sensitiveContentFilter", true),
    )
}
