package com.universalsync.app.sync

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.os.PowerManager
import com.universalsync.app.BuildConfig
import com.universalsync.app.crypto.AndroidKeyStoreVault
import com.universalsync.app.crypto.CryptoEngine
import com.universalsync.app.crypto.SecureStorage
import com.universalsync.app.data.ApiClient
import com.universalsync.app.data.ApiException
import com.universalsync.app.data.AppConfiguration
import com.universalsync.app.data.AuthSession
import com.universalsync.app.data.ClearImagesResult
import com.universalsync.app.data.ClipboardContentType
import com.universalsync.app.data.ClipboardItemDto
import com.universalsync.app.data.ConnectionStatus
import com.universalsync.app.data.DeviceInfo
import com.universalsync.app.data.LocalClipboardItem
import com.universalsync.app.data.LocalSyncDatabase
import com.universalsync.app.data.PairingCreateResult
import com.universalsync.app.data.PendingUpload
import com.universalsync.app.data.RealtimeClient
import com.universalsync.app.data.SettingsRepository
import com.universalsync.app.data.SupabaseAuthClient
import com.universalsync.app.data.UserProfile
import com.universalsync.app.data.UserSettings
import com.universalsync.app.notifications.NotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.Base64
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.math.pow

class ClipboardSyncManager(
    private val context: Context,
    private val secureStorage: SecureStorage = AndroidKeyStoreVault(context),
    private val localDb: LocalSyncDatabase = LocalSyncDatabase(context),
    val settingsRepo: SettingsRepository = SettingsRepository(context),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val apiClient = ApiClient(settingsRepo.loadConfiguration().backendBaseUrl)
    val authClient = SupabaseAuthClient(
        supabaseUrl = settingsRepo.loadConfiguration().supabaseUrl,
        publishableKey = settingsRepo.loadConfiguration().supabasePublishableKey,
    )
    private val realtimeClient = RealtimeClient(scope)
    private val clipboardManager =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private val _isAuthenticated = MutableStateFlow(false)
    val isAuthenticated: StateFlow<Boolean> = _isAuthenticated.asStateFlow()

    private val _hasCompletedOnboarding = MutableStateFlow(settingsRepo.hasCompletedOnboarding())
    val hasCompletedOnboarding: StateFlow<Boolean> = _hasCompletedOnboarding.asStateFlow()

    private val _hasConsentedSync = MutableStateFlow(settingsRepo.hasConsentedClipboardSync())
    val hasConsentedSync: StateFlow<Boolean> = _hasConsentedSync.asStateFlow()

    private val _userProfile = MutableStateFlow<UserProfile?>(null)
    val userProfile: StateFlow<UserProfile?> = _userProfile.asStateFlow()

    private val _currentDevice = MutableStateFlow<DeviceInfo?>(null)
    val currentDevice: StateFlow<DeviceInfo?> = _currentDevice.asStateFlow()

    private val _devices = MutableStateFlow<List<DeviceInfo>>(emptyList())
    val devices: StateFlow<List<DeviceInfo>> = _devices.asStateFlow()

    private val _clipboardItems = MutableStateFlow<List<LocalClipboardItem>>(localDb.loadHistory())
    val clipboardItems: StateFlow<List<LocalClipboardItem>> = _clipboardItems.asStateFlow()

    private val _settings = MutableStateFlow(settingsRepo.loadLocalSettings())
    val settings: StateFlow<UserSettings> = _settings.asStateFlow()

    private val _configuration = MutableStateFlow(settingsRepo.loadConfiguration())
    val configuration: StateFlow<AppConfiguration> = _configuration.asStateFlow()

    private val _connectionStatus = MutableStateFlow(ConnectionStatus.OFFLINE)
    val connectionStatus: StateFlow<ConnectionStatus> = _connectionStatus.asStateFlow()

    private val _lastSyncAtMs = MutableStateFlow<Long?>(null)
    val lastSyncAtMs: StateFlow<Long?> = _lastSyncAtMs.asStateFlow()

    private val _storageUsageBytes = MutableStateFlow(0L)
    val storageUsageBytes: StateFlow<Long> = _storageUsageBytes.asStateFlow()

    private val _pendingUploadCount = MutableStateFlow(localDb.loadPendingUploads().size)
    val pendingUploadCount: StateFlow<Int> = _pendingUploadCount.asStateFlow()

    private val _activeError = MutableStateFlow<String?>(null)
    val activeError: StateFlow<String?> = _activeError.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _activePairing = MutableStateFlow<PairingCreateResult?>(null)
    val activePairing: StateFlow<PairingCreateResult?> = _activePairing.asStateFlow()

    private val _hasVaultKey = MutableStateFlow(false)
    val hasVaultKey: StateFlow<Boolean> = _hasVaultKey.asStateFlow()

    private var authSession: AuthSession? = null
    private val vaultKeys = ConcurrentHashMap<Int, ByteArray>()
    private var currentKeyVersion = 1
    private val remoteHashes = ConcurrentHashMap<String, Long>()
    private val inFlightPairingCompletions = Collections.synchronizedSet(mutableSetOf<String>())
    private var pairingPollJob: Job? = null
    private var listenerRegistered = false
    @Volatile
    private var isRealtimeConnected = false
    @Volatile
    private var isScreenInteractive = true
    @Volatile
    private var realtimeDisconnectedForIdle = false
    @Volatile
    private var lastRealtimeConnectAttemptMs = 0L
    @Volatile
    private var lastHistoryRefreshAtMs = 0L
    @Volatile
    private var historyRefreshInFlight = false
    @Volatile
    private var lastCapturedClipSignature: String? = null
    private var screenOffDisconnectJob: Job? = null

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        scope.launch { captureCurrentClipboard(explicitUserTrigger = false) }
    }

    init {
        realtimeClient.onConnectionChanged = { connected ->
            scope.launch {
                isRealtimeConnected = connected
                if (connected) {
                    realtimeDisconnectedForIdle = false
                }
                _connectionStatus.value = when {
                    !_settings.value.autoSyncEnabled -> ConnectionStatus.PAUSED
                    connected -> ConnectionStatus.ONLINE
                    else -> ConnectionStatus.OFFLINE
                }
                if (connected) {
                    flushPendingQueue()
                    refreshHistoryFromServer(force = false)
                }
            }
        }
        realtimeClient.onEvent = { event, json ->
            scope.launch { handleRealtimeEvent(event, json) }
        }
    }

    fun bootstrap() {
        loadSessionFromVault()
        loadKeysFromVault()
        if (_isAuthenticated.value) {
            scope.launch { initializeAfterAuth() }
        }
    }

    fun completeOnboarding(consented: Boolean) {
        settingsRepo.setOnboardingCompleted(true)
        settingsRepo.setClipboardConsent(consented)
        _hasCompletedOnboarding.value = true
        _hasConsentedSync.value = consented
    }

    fun setClipboardConsent(consented: Boolean) {
        settingsRepo.setClipboardConsent(consented)
        _hasConsentedSync.value = consented
        if (!consented) {
            stopClipboardMonitoring()
        } else if (_isAuthenticated.value && _settings.value.autoSyncEnabled) {
            startClipboardMonitoring()
        }
    }

    fun saveConfiguration(config: AppConfiguration) {
        settingsRepo.saveConfiguration(config)
        _configuration.value = config
        apiClient.baseUrl = config.backendBaseUrl.trimEnd('/')
        authClient.supabaseUrl = config.supabaseUrl.trimEnd('/')
        authClient.publishableKey = config.supabasePublishableKey.trim()
    }

    suspend fun signIn(email: String, password: String): Boolean {
        _isBusy.value = true
        _activeError.value = null
        return try {
            scope.async {
                val session = authClient.signIn(email, password)
                saveSessionToStore(session)
                loadKeysFromVault(session.userId)
                initializeAfterAuth()
                _isAuthenticated.value = true
                true
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _activeError.value = e.message ?: "Login failed"
            false
        } finally {
            _isBusy.value = false
        }
    }

    suspend fun signUp(email: String, password: String, displayName: String): Boolean {
        _isBusy.value = true
        _activeError.value = null
        return try {
            scope.async {
                val session = authClient.signUp(email, password, displayName)
                if (session != null) {
                    saveSessionToStore(session)
                    loadKeysFromVault(session.userId)
                    initializeAfterAuth()
                    _isAuthenticated.value = true
                    true
                } else {
                    _activeError.value = "Account created. Check your email to confirm before signing in."
                    false
                }
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _activeError.value = e.message ?: "Registration failed"
            false
        } finally {
            _isBusy.value = false
        }
    }

    suspend fun resetPassword(email: String): Boolean {
        _isBusy.value = true
        _activeError.value = null
        return try {
            scope.async {
                authClient.resetPassword(email)
                true
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _activeError.value = e.message ?: "Password reset failed"
            false
        } finally {
            _isBusy.value = false
        }
    }

    suspend fun attachExternalSession(session: AuthSession) {
        scope.async {
            saveSessionToStore(session)
            loadKeysFromVault(session.userId)
            initializeAfterAuth()
            _isAuthenticated.value = true
        }.await()
    }

    suspend fun signOut() {
        pairingPollJob?.cancel()
        pairingPollJob = null
        screenOffDisconnectJob?.cancel()
        screenOffDisconnectJob = null
        inFlightPairingCompletions.clear()
        isRealtimeConnected = false
        realtimeDisconnectedForIdle = false
        lastCapturedClipSignature = null
        lastHistoryRefreshAtMs = 0L
        realtimeClient.disconnect()
        stopClipboardMonitoring()
        stopForegroundSyncService()
        authSession?.accessToken?.let { authClient.signOut(it) }
        secureStorage.delete("auth.session")
        authSession = null
        vaultKeys.clear()
        currentKeyVersion = 1
        _hasVaultKey.value = false
        _activePairing.value = null
        _isAuthenticated.value = false
        _currentDevice.value = null
        _userProfile.value = null
        _devices.value = emptyList()
        _connectionStatus.value = ConnectionStatus.OFFLINE
    }

    suspend fun deleteAccount() {
        val token = validAccessToken() ?: return
        _isBusy.value = true
        try {
            apiClient.deleteAccount(token)
            vaultStorageKey()?.let { secureStorage.delete(it) }
            secureStorage.delete("vault.keys")
            secureStorage.delete("device.privateKey")
            secureStorage.delete("device.publicKey")
            secureStorage.delete("device.id")
            localDb.clearHistory(includePinned = true)
            _clipboardItems.value = emptyList()
            signOut()
        } catch (e: Exception) {
            _activeError.value = e.message
        } finally {
            _isBusy.value = false
        }
    }

    private suspend fun initializeAfterAuth() {
        val token = validAccessToken() ?: return
        try {
            val me = apiClient.getMe(token)
            _userProfile.value = me.profile
            val mergedSettings = me.settings.copy(
                foregroundServiceEnabled = _settings.value.foregroundServiceEnabled,
                mobileDataAllowed = _settings.value.mobileDataAllowed,
                keyboardHeightScale = _settings.value.keyboardHeightScale,
            )
            _settings.value = mergedSettings
            settingsRepo.saveLocalSettings(mergedSettings)
            _devices.value = me.devices
            _storageUsageBytes.value = me.storageUsageBytes

            ensureRegisteredDevice(token, me.devices)
            syncKeyEnvelopesIfNeeded(token)

            val devId = _currentDevice.value?.id
            if (devId != null) {
                val interactiveNow = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
                isScreenInteractive = interactiveNow
                realtimeClient.setInteractive(interactiveNow)

                if (mergedSettings.autoSyncEnabled && _hasConsentedSync.value) {
                    _connectionStatus.value = ConnectionStatus.ONLINE
                    startClipboardMonitoring()
                    if (mergedSettings.foregroundServiceEnabled) startForegroundSyncService()
                    if (interactiveNow) {
                        lastRealtimeConnectAttemptMs = System.currentTimeMillis()
                        realtimeDisconnectedForIdle = false
                        realtimeClient.connect(apiClient.baseUrl, token, devId)
                    } else {
                        realtimeDisconnectedForIdle = true
                    }
                } else {
                    _connectionStatus.value = ConnectionStatus.PAUSED
                    stopClipboardMonitoring()
                    stopForegroundSyncService()
                    realtimeClient.disconnect()
                    realtimeDisconnectedForIdle = false
                }
                refreshHistoryFromServer(force = false)
                flushPendingQueue()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _activeError.value = e.message
            _connectionStatus.value = ConnectionStatus.OFFLINE
        }
    }

    private suspend fun ensureRegisteredDevice(token: String, existingDevices: List<DeviceInfo>) {
        var priv = secureStorage.loadBytes("device.privateKey")
        var pub = secureStorage.loadString("device.publicKey")
        if (priv == null || priv.size != 32 || pub.isNullOrBlank()) {
            val (newPriv, newPub) = CryptoEngine.generateX25519KeyPair()
            priv = newPriv
            pub = newPub
            secureStorage.saveBytes("device.privateKey", priv)
            secureStorage.saveString("device.publicKey", pub)
        }

        val fingerprint = secureStorage.loadString("device.fingerprint") ?: run {
            val fp = "android-${UUID.randomUUID()}"
            secureStorage.saveString("device.fingerprint", fp)
            fp
        }

        val deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
        val registered = apiClient.registerDevice(
            token = token,
            deviceName = deviceName,
            devicePublicKey = pub,
            appVersion = BuildConfig.VERSION_NAME,
            deviceFingerprint = fingerprint,
        )
        _currentDevice.value = registered
        secureStorage.saveString("device.id", registered.id)
        _devices.value = apiClient.listDevices(token)

        if (vaultKeys.isEmpty() && existingDevices.none { it.id != registered.id }) {
            saveVaultKey(CryptoEngine.generateRandomVaultKey(), 1)
        }
    }

    private suspend fun syncKeyEnvelopesIfNeeded(token: String) {
        val dev = _currentDevice.value ?: return
        val priv = secureStorage.loadBytes("device.privateKey") ?: return
        runCatching {
            val envelopes = apiClient.getKeyEnvelopes(token, dev.id)
            for (env in envelopes) {
                if (vaultKeys.containsKey(env.keyVersion)) continue
                val saltCandidates = listOf(env.contextSalt, "rotate", env.id).distinct()
                for (salt in saltCandidates) {
                    val aad = "$salt|${env.senderDeviceId}|${env.targetDeviceId}|${env.keyVersion}"
                    val wrapped = Base64.getDecoder().decode(env.wrappedVaultKey)
                    val unwrapped = runCatching {
                        val wrapKey = CryptoEngine.deriveWrapKey(priv, env.senderPublicKey, salt)
                        CryptoEngine.decryptAesGcm(wrapKey, wrapped, env.wrapNonce, aad.toByteArray())
                    }.getOrNull()
                    if (unwrapped != null) {
                        saveVaultKey(unwrapped, env.keyVersion)
                        break
                    }
                }
            }
        }
    }

    fun startClipboardMonitoring() {
        if (!listenerRegistered) {
            clipboardManager.addPrimaryClipChangedListener(clipListener)
            listenerRegistered = true
        }
    }

    fun stopClipboardMonitoring() {
        if (listenerRegistered) {
            clipboardManager.removePrimaryClipChangedListener(clipListener)
            listenerRegistered = false
        }
    }

    fun startForegroundSyncService() {
        if (!_settings.value.foregroundServiceEnabled || !_settings.value.autoSyncEnabled) return
        val intent = Intent(context, ClipboardForegroundService::class.java)
        runCatching { context.startForegroundService(intent) }
    }

    fun stopForegroundSyncService() {
        runCatching { context.stopService(Intent(context, ClipboardForegroundService::class.java)) }
    }

    fun setScreenInteractive(active: Boolean) {
        isScreenInteractive = active
        realtimeClient.setInteractive(active)
        if (active) {
            screenOffDisconnectJob?.cancel()
            screenOffDisconnectJob = null
            ensureRealtimeConnected()
        } else {
            if (screenOffDisconnectJob?.isActive == true) return
            screenOffDisconnectJob = scope.launch {
                delay(15_000L)
                if (!isScreenInteractive) {
                    realtimeDisconnectedForIdle = true
                    isRealtimeConnected = false
                    lastHistoryRefreshAtMs = 0L
                    realtimeClient.disconnect()
                }
            }
        }
    }

    fun ensureRealtimeConnected() {
        if (!_isAuthenticated.value || !_settings.value.autoSyncEnabled || !_hasConsentedSync.value) return
        if (!isScreenInteractive || isRealtimeConnected) return
        val now = System.currentTimeMillis()
        if (!realtimeDisconnectedForIdle && now - lastRealtimeConnectAttemptMs < 10_000L) return
        lastRealtimeConnectAttemptMs = now
        scope.launch {
            val token = validAccessToken() ?: return@launch
            val devId = _currentDevice.value?.id ?: return@launch
            if (!_isAuthenticated.value || !_settings.value.autoSyncEnabled || !_hasConsentedSync.value) return@launch
            if (!isScreenInteractive || isRealtimeConnected) return@launch
            realtimeDisconnectedForIdle = false
            realtimeClient.connect(apiClient.baseUrl, token, devId)
        }
    }

    suspend fun updateSettings(updated: UserSettings) {
        _settings.value = updated
        settingsRepo.saveLocalSettings(updated)

        if (updated.autoSyncEnabled && _hasConsentedSync.value) {
            startClipboardMonitoring()
            _connectionStatus.value = if (isRealtimeConnected) ConnectionStatus.ONLINE else ConnectionStatus.OFFLINE
            if (updated.foregroundServiceEnabled) startForegroundSyncService()
            else stopForegroundSyncService()
            ensureRealtimeConnected()
        } else {
            screenOffDisconnectJob?.cancel()
            screenOffDisconnectJob = null
            stopClipboardMonitoring()
            stopForegroundSyncService()
            isRealtimeConnected = false
            realtimeDisconnectedForIdle = false
            realtimeClient.disconnect()
            _connectionStatus.value = ConnectionStatus.PAUSED
        }

        val token = validAccessToken() ?: return
        runCatching {
            val remote = apiClient.updateSettings(token, _currentDevice.value?.id, updated)
            val merged = remote.copy(
                foregroundServiceEnabled = updated.foregroundServiceEnabled,
                mobileDataAllowed = updated.mobileDataAllowed,
                keyboardHeightScale = updated.keyboardHeightScale,
            )
            _settings.value = merged
            settingsRepo.saveLocalSettings(merged)
        }.onFailure { _activeError.value = it.message }
    }

    suspend fun captureCurrentClipboard(explicitUserTrigger: Boolean = false) {
        val currentSettings = _settings.value
        if (!currentSettings.autoSyncEnabled && !explicitUserTrigger) return
        if (!_hasConsentedSync.value && !explicitUserTrigger) return

        val clip = runCatching { clipboardManager.primaryClip }.getOrNull() ?: return
        if (clip.itemCount == 0) return

        val desc = clip.description
        if (desc?.label == REMOTE_CLIP_LABEL) return
        if (desc?.extras?.getBoolean(EXTRA_REMOTE_ORIGIN, false) == true) return
        if (currentSettings.sensitiveContentFilter && SensitiveContentDetector.isClipMarkedSensitive(desc)) return

        val clipTimestamp = desc?.timestamp ?: 0L
        val item = clip.getItemAt(0)
        val uri = item.uri
        if (uri != null && (desc?.hasMimeType("image/*") == true || context.contentResolver.getType(uri)?.startsWith("image/") == true)) {
            if (!currentSettings.imageSyncEnabled && !explicitUserTrigger) return
            val signature = "img:$clipTimestamp:$uri"
            if (!explicitUserTrigger && signature == lastCapturedClipSignature) return
            val processed = ImagePipeline.readImageFromUri(context, uri) ?: return
            lastCapturedClipSignature = signature
            handleLocalImageCapture(processed, force = explicitUserTrigger)
            return
        }

        val text = item.coerceToText(context)?.toString()?.takeIf { it.isNotEmpty() } ?: return
        if (!currentSettings.textSyncEnabled && !explicitUserTrigger) return
        val signature = "txt:$clipTimestamp:${text.length}:${text.hashCode()}"
        if (!explicitUserTrigger && signature == lastCapturedClipSignature) return
        if (currentSettings.sensitiveContentFilter && SensitiveContentDetector.looksLikeSensitiveText(text)) return
        lastCapturedClipSignature = signature
        handleLocalTextCapture(text, force = explicitUserTrigger)
    }

    suspend fun handleLocalTextCapture(text: String, force: Boolean = false) {
        val device = _currentDevice.value ?: return
        val userId = _userProfile.value?.id ?: return
        val vaultKey = vaultKeys[currentKeyVersion] ?: return

        val contentType = classifyText(text)
        val raw = text.toByteArray(Charsets.UTF_8)
        val hash = CryptoEngine.computeDedupHash(vaultKey, contentType, raw)
        if (!force && (isRemoteHash(hash) || _clipboardItems.value.firstOrNull()?.contentHash == hash)) return

        val itemId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val localItem = LocalClipboardItem(
            id = itemId,
            sourceDeviceId = device.id,
            sourceDeviceName = device.deviceName,
            contentType = contentType,
            textPreview = text.take(240),
            fullText = text,
            mimeType = "text/plain",
            fileSize = raw.size.toLong(),
            imageWidth = null,
            imageHeight = null,
            localImagePath = null,
            localThumbnailPath = null,
            contentHash = hash,
            isPinned = false,
            isFavorite = false,
            createdAtEpochMs = now,
            syncState = "syncing",
        )
        upsertLocalItem(localItem)

        val canUseNetwork = isNetworkPermitted(isImage = false)
        val token = if (canUseNetwork) validAccessToken() else null
        if (token != null) {
            val enc = CryptoEngine.encryptClipboardData(
                vaultKey, raw, itemId, userId, device.id, contentType, currentKeyVersion,
            )
            val uploaded = runCatching {
                apiClient.createClipboardItem(
                    token = token,
                    deviceId = device.id,
                    id = itemId,
                    contentType = contentType,
                    encryptedContent = enc.ciphertextBase64,
                    encryptionNonce = enc.nonceBase64,
                    keyVersion = currentKeyVersion,
                    contentHash = hash,
                )
            }
            if (uploaded.isSuccess) {
                localDb.updateSyncState(itemId, "synced")
                _clipboardItems.value = localDb.loadHistory()
                _lastSyncAtMs.value = System.currentTimeMillis()
                return
            }
        }

        localDb.updateSyncState(itemId, "queued")
        localDb.enqueuePending(
            PendingUpload(
                id = itemId,
                contentType = contentType,
                text = text,
                imagePath = null,
                thumbnailPath = null,
                mimeType = "text/plain",
                imageWidth = null,
                imageHeight = null,
                isPinned = false,
                attemptCount = 0,
                nextRetryAtEpochMs = now + 2000L,
                createdAtEpochMs = now,
            ),
        )
        _clipboardItems.value = localDb.loadHistory()
        _pendingUploadCount.value = localDb.loadPendingUploads().size
        SyncWorker.scheduleFlush(context, requireUnmetered = false)
    }

    suspend fun handleLocalImageCapture(img: ProcessedAndroidImage, force: Boolean = false) {
        val device = _currentDevice.value ?: return
        val userId = _userProfile.value?.id ?: return
        val vaultKey = vaultKeys[currentKeyVersion] ?: return

        val hash = CryptoEngine.computeDedupHash(vaultKey, ClipboardContentType.IMAGE, img.bytes)
        if (!force && (isRemoteHash(hash) || _clipboardItems.value.firstOrNull()?.contentHash == hash)) return

        val itemId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val savedImgPath = localDb.saveCachedImage(itemId, "img", img.bytes)
        val savedThumbPath = if (img.thumbnailJpegBytes.isNotEmpty()) {
            localDb.saveCachedImage(itemId, "thumb.jpg", img.thumbnailJpegBytes)
        } else null

        val localItem = LocalClipboardItem(
            id = itemId,
            sourceDeviceId = device.id,
            sourceDeviceName = device.deviceName,
            contentType = ClipboardContentType.IMAGE,
            textPreview = "Image (${img.width}×${img.height})",
            fullText = null,
            mimeType = img.mimeType,
            fileSize = img.bytes.size.toLong(),
            imageWidth = img.width,
            imageHeight = img.height,
            localImagePath = savedImgPath,
            localThumbnailPath = savedThumbPath,
            contentHash = hash,
            isPinned = false,
            isFavorite = false,
            createdAtEpochMs = now,
            syncState = "syncing",
        )
        upsertLocalItem(localItem)

        val canUseNetwork = isNetworkPermitted(isImage = true)
        val token = if (canUseNetwork) validAccessToken() else null
        if (token != null) {
            val encImg = CryptoEngine.encryptClipboardData(
                vaultKey, img.bytes, itemId, userId, device.id, ClipboardContentType.IMAGE, currentKeyVersion,
            )
            val encThumb = if (img.thumbnailJpegBytes.isNotEmpty()) {
                CryptoEngine.encryptClipboardData(
                    vaultKey, img.thumbnailJpegBytes, itemId, userId, device.id, ClipboardContentType.IMAGE, currentKeyVersion,
                )
            } else null

            val uploaded = runCatching {
                apiClient.uploadEncryptedImage(
                    token = token,
                    deviceId = device.id,
                    clipboardItemId = itemId,
                    encryptedImage = encImg.ciphertextAndTag,
                    encryptedThumbnail = encThumb?.ciphertextAndTag,
                    encryptionNonce = encImg.nonceBase64,
                    thumbnailNonce = encThumb?.nonceBase64,
                    keyVersion = currentKeyVersion,
                    contentHash = hash,
                    mimeType = img.mimeType,
                    width = img.width,
                    height = img.height,
                )
            }
            if (uploaded.isSuccess) {
                localDb.updateSyncState(itemId, "synced")
                _clipboardItems.value = localDb.loadHistory()
                _lastSyncAtMs.value = System.currentTimeMillis()
                return
            }
        }

        localDb.updateSyncState(itemId, "queued")
        localDb.enqueuePending(
            PendingUpload(
                id = itemId,
                contentType = ClipboardContentType.IMAGE,
                text = null,
                imagePath = savedImgPath,
                thumbnailPath = savedThumbPath,
                mimeType = img.mimeType,
                imageWidth = img.width,
                imageHeight = img.height,
                isPinned = false,
                attemptCount = 0,
                nextRetryAtEpochMs = now + 3000L,
                createdAtEpochMs = now,
            ),
        )
        _clipboardItems.value = localDb.loadHistory()
        _pendingUploadCount.value = localDb.loadPendingUploads().size
        SyncWorker.scheduleFlush(context, requireUnmetered = _settings.value.wifiOnlyImages)
    }

    suspend fun flushPendingQueue() {
        val pending = localDb.loadPendingUploads()
        _pendingUploadCount.value = pending.size
        if (pending.isEmpty()) return
        val token = validAccessToken() ?: return
        val device = _currentDevice.value ?: return
        val userId = _userProfile.value?.id ?: return
        val vaultKey = vaultKeys[currentKeyVersion] ?: return

        val now = System.currentTimeMillis()
        for (item in pending) {
            if (item.nextRetryAtEpochMs > now) continue
            val isImage = item.contentType == ClipboardContentType.IMAGE
            if (!isNetworkPermitted(isImage = isImage)) continue

            val ok = runCatching {
                if (isImage && item.imagePath != null) {
                    val bytes = File(item.imagePath).readBytes()
                    val hash = CryptoEngine.computeDedupHash(vaultKey, ClipboardContentType.IMAGE, bytes)
                    val encImg = CryptoEngine.encryptClipboardData(
                        vaultKey, bytes, item.id, userId, device.id, ClipboardContentType.IMAGE, currentKeyVersion,
                    )
                    val thumbBytes = item.thumbnailPath?.let { File(it).takeIf(File::exists)?.readBytes() }
                    val encThumb = thumbBytes?.let {
                        CryptoEngine.encryptClipboardData(
                            vaultKey, it, item.id, userId, device.id, ClipboardContentType.IMAGE, currentKeyVersion,
                        )
                    }
                    apiClient.uploadEncryptedImage(
                        token = token,
                        deviceId = device.id,
                        clipboardItemId = item.id,
                        encryptedImage = encImg.ciphertextAndTag,
                        encryptedThumbnail = encThumb?.ciphertextAndTag,
                        encryptionNonce = encImg.nonceBase64,
                        thumbnailNonce = encThumb?.nonceBase64,
                        keyVersion = currentKeyVersion,
                        contentHash = hash,
                        mimeType = item.mimeType ?: "image/png",
                        width = item.imageWidth,
                        height = item.imageHeight,
                        isPinned = item.isPinned,
                    )
                } else if (item.text != null) {
                    val raw = item.text.toByteArray(Charsets.UTF_8)
                    val hash = CryptoEngine.computeDedupHash(vaultKey, item.contentType, raw)
                    val enc = CryptoEngine.encryptClipboardData(
                        vaultKey, raw, item.id, userId, device.id, item.contentType, currentKeyVersion,
                    )
                    apiClient.createClipboardItem(
                        token = token,
                        deviceId = device.id,
                        id = item.id,
                        contentType = item.contentType,
                        encryptedContent = enc.ciphertextBase64,
                        encryptionNonce = enc.nonceBase64,
                        keyVersion = currentKeyVersion,
                        contentHash = hash,
                    )
                }
            }.isSuccess

            if (ok) {
                localDb.removePendingUpload(item.id)
                localDb.updateSyncState(item.id, "synced")
                _lastSyncAtMs.value = System.currentTimeMillis()
            } else {
                val nextAttempt = item.attemptCount + 1
                val backoffMs = min(2.0.pow(nextAttempt.toDouble()).toLong() * 1000L, 300_000L)
                localDb.markPendingRetry(item.id, nextAttempt, now + backoffMs)
            }
        }
        _clipboardItems.value = localDb.loadHistory()
        _pendingUploadCount.value = localDb.loadPendingUploads().size
    }

    suspend fun refreshHistoryFromServer(force: Boolean = true) {
        if (historyRefreshInFlight) return
        val now = System.currentTimeMillis()
        if (!force && now - lastHistoryRefreshAtMs < 30_000L) return
        val token = validAccessToken() ?: return
        val device = _currentDevice.value ?: return
        historyRefreshInFlight = true
        try {
            val remote = apiClient.listClipboardItems(token, device.id, limit = 50)
            val materialized = mutableListOf<LocalClipboardItem>()
            for (dto in remote) {
                materializeDto(dto, token, device.id, writeToSystem = false)?.let { materialized.add(it) }
            }
            localDb.replaceSyncedItems(materialized)
            _clipboardItems.value = localDb.loadHistory()
            val finishedAt = System.currentTimeMillis()
            _lastSyncAtMs.value = finishedAt
            lastHistoryRefreshAtMs = finishedAt
        } catch (e: ApiException) {
            if (e.errorCode == "DEVICE_REVOKED") {
                _activeError.value = "This device was revoked from your account."
                signOut()
            }
        } catch (_: Exception) {
            // Keep cached SQLite history when offline
        } finally {
            historyRefreshInFlight = false
        }
    }

    fun clearActivePairing() {
        pairingPollJob?.cancel()
        pairingPollJob = null
        _activePairing.value = null
    }

    suspend fun startPairing() {
        _activeError.value = null
        _activePairing.value = null
        pairingPollJob?.cancel()
        pairingPollJob = null
        _isBusy.value = true
        try {
            scope.async {
                val token = validAccessToken() ?: run {
                    _activeError.value = "Please sign in first."
                    return@async
                }
                if (_currentDevice.value == null) {
                    initializeAfterAuth()
                }
                val device = _currentDevice.value ?: run {
                    _activeError.value = _activeError.value ?: "Device registration is not complete yet."
                    return@async
                }
                if (!vaultKeys.containsKey(currentKeyVersion)) {
                    saveVaultKey(CryptoEngine.generateRandomVaultKey(), 1, makeActive = true)
                }
                val created = apiClient.createPairing(token, device.id, currentKeyVersion)
                _activePairing.value = created

                pairingPollJob?.cancel()
                pairingPollJob = scope.launch {
                    repeat(150) {
                        if (_activePairing.value?.pairingId != created.pairingId) return@launch
                        delay(1200L)
                        val latestToken = validAccessToken() ?: return@launch
                        val status = runCatching { apiClient.getPairingStatus(latestToken, created.pairingId) }.getOrNull()
                        if (status != null && status.status == "consumed" &&
                            !status.targetDeviceId.isNullOrBlank() &&
                            !status.targetPublicKey.isNullOrBlank()
                        ) {
                            completePairingSafely(status.id, status.targetDeviceId, status.targetPublicKey)
                            return@launch
                        }
                        if (status != null && (status.status == "completed" || status.status == "expired")) {
                            return@launch
                        }
                    }
                }
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _activeError.value = e.message ?: "Failed to create pairing code"
        } finally {
            _isBusy.value = false
        }
    }

    suspend fun joinPairing(qrOrCode: String): Boolean {
        _isBusy.value = true
        _activeError.value = null
        return try {
            scope.async {
                val token = validAccessToken() ?: run {
                    _activeError.value = "Your session expired. Please sign in again."
                    return@async false
                }
                if (_currentDevice.value == null) {
                    initializeAfterAuth()
                }
                val device = _currentDevice.value ?: run {
                    _activeError.value = _activeError.value ?: "Could not register this phone with the backend. Check network & server settings."
                    return@async false
                }
                val priv = secureStorage.loadBytes("device.privateKey") ?: run {
                    _activeError.value = "Device encryption key is missing. Try signing out and back in."
                    return@async false
                }

                val trimmed = qrOrCode.trim()
                var pairingToken: String? = null
                var shortCode: String? = null
                if (trimmed.startsWith("universalsync://")) {
                    pairingToken = Uri.parse(trimmed).getQueryParameter("token")
                } else if (trimmed.uppercase().startsWith("USYNC-")) {
                    shortCode = trimmed.uppercase()
                } else {
                    pairingToken = trimmed
                }

                val consumed = apiClient.consumePairing(
                    token = token,
                    pairingToken = pairingToken,
                    shortCode = shortCode,
                    targetDeviceId = device.id,
                    targetPublicKey = device.devicePublicKey,
                )

                repeat(30) {
                    val status = apiClient.getPairingStatus(token, consumed.id)
                    if (status.status == "completed" &&
                        status.wrappedVaultKey != null &&
                        status.wrapNonce != null
                    ) {
                        val unwrapped = CryptoEngine.unwrapVaultKey(
                            wrappedVaultKeyBase64 = status.wrappedVaultKey,
                            wrapNonceBase64 = status.wrapNonce,
                            myPrivateKey = priv,
                            senderPublicKeyBase64 = status.sourcePublicKey,
                            pairingId = status.id,
                            senderDeviceId = status.sourceDeviceId,
                            targetDeviceId = device.id,
                            keyVersion = status.keyVersion,
                        )
                        saveVaultKey(unwrapped, status.keyVersion, makeActive = true)
                        _devices.value = apiClient.listDevices(token)
                        NotificationHelper.notifyEvent(
                            context,
                            "Device Paired",
                            "Encrypted clipboard vault established.",
                            _settings.value.notificationsEnabled,
                        )
                        refreshHistoryFromServer()
                        return@async true
                    }
                    delay(500L)
                }
                _activeError.value = "Timed out waiting for key confirmation from the source device. Ensure the other device is open and online."
                false
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _activeError.value = e.message ?: "Pairing failed"
            false
        } finally {
            _isBusy.value = false
        }
    }

    suspend fun refreshDevices() {
        val token = validAccessToken() ?: return
        runCatching {
            _devices.value = apiClient.listDevices(token)
        }
    }

    suspend fun renameDevice(deviceId: String, newName: String) {
        val token = validAccessToken() ?: return
        runCatching {
            apiClient.updateDevice(token, deviceId, deviceName = newName)
            _devices.value = apiClient.listDevices(token)
        }.onFailure { _activeError.value = it.message }
    }

    suspend fun revokeDevice(deviceId: String) {
        val token = validAccessToken() ?: return
        runCatching {
            apiClient.revokeDevice(token, deviceId)
            _devices.value = apiClient.listDevices(token)
            rotateVaultKeyForActiveDevices(token)
        }.onFailure { _activeError.value = it.message }
    }

    private suspend fun rotateVaultKeyForActiveDevices(token: String) {
        val me = _currentDevice.value ?: return
        val priv = secureStorage.loadBytes("device.privateKey") ?: return
        val nextVersion = currentKeyVersion + 1
        val newVault = CryptoEngine.generateRandomVaultKey()
        val envelopes = _devices.value.filter { it.isActive }.map { target ->
            val (wrapped, nonce) = CryptoEngine.wrapVaultKey(
                vaultKey = newVault,
                myPrivateKey = priv,
                peerPublicKeyBase64 = target.devicePublicKey,
                pairingId = "rotate",
                senderDeviceId = me.id,
                targetDeviceId = target.id,
                keyVersion = nextVersion,
            )
            Triple(target.id, wrapped, nonce)
        }
        if (envelopes.isNotEmpty()) {
            apiClient.rotateKeys(token, me.id, nextVersion, envelopes)
            saveVaultKey(newVault, nextVersion)
        }
    }

    suspend fun copyItemToSystemClipboard(item: LocalClipboardItem) {
        if (item.contentType == ClipboardContentType.IMAGE) {
            val localPath = item.localImagePath ?: ensureFullImageDownloaded(item)
            if (localPath != null) {
                val uri = ImagePipeline.getShareableUriForFile(context, localPath, item.mimeType)
                if (uri != null) {
                    writeImageUriToSystemClipboard(uri, item.id)
                }
            }
        } else {
            val text = item.fullText ?: item.textPreview ?: return
            writeTextToSystemClipboard(text, item.id)
        }
    }

    suspend fun ensureFullImageDownloaded(item: LocalClipboardItem): String? {
        if (item.localImagePath != null && File(item.localImagePath).exists()) {
            return item.localImagePath
        }
        val token = validAccessToken() ?: return null
        val device = _currentDevice.value ?: return null
        val userId = _userProfile.value?.id ?: return null
        return runCatching {
            val resp = apiClient.downloadEncryptedImage(token, device.id, item.id, variant = "full")
            val vaultKey = vaultKeys[resp.keyVersion] ?: return null
            val plain = CryptoEngine.decryptClipboardData(
                vaultKey = vaultKey,
                combinedCipherAndTag = resp.data,
                nonceBase64 = resp.nonceBase64,
                itemId = item.id,
                userId = userId,
                sourceDeviceId = item.sourceDeviceId.orEmpty(),
                contentType = ClipboardContentType.IMAGE,
                keyVersion = resp.keyVersion,
            )
            val saved = localDb.saveCachedImage(item.id, "img", plain)
            localDb.upsertHistoryItem(item.copy(localImagePath = saved))
            _clipboardItems.value = localDb.loadHistory()
            saved
        }.getOrNull()
    }

    fun writeTextToSystemClipboard(text: String, originTag: String) {
        val extras = PersistableBundle().apply { putBoolean(EXTRA_REMOTE_ORIGIN, true) }
        val desc = ClipDescription(REMOTE_CLIP_LABEL, arrayOf("text/plain")).apply {
            this.extras = extras
        }
        val clip = ClipData(desc, ClipData.Item(text))
        clipboardManager.setPrimaryClip(clip)
    }

    fun writeImageUriToSystemClipboard(uri: Uri, originTag: String) {
        val clip = ClipData.newUri(context.contentResolver, REMOTE_CLIP_LABEL, uri).apply {
            description.extras = PersistableBundle().apply {
                putBoolean(EXTRA_REMOTE_ORIGIN, true)
            }
        }
        clipboardManager.setPrimaryClip(clip)
    }

    suspend fun togglePin(item: LocalClipboardItem) {
        val next = !item.isPinned
        localDb.upsertHistoryItem(item.copy(isPinned = next))
        _clipboardItems.value = localDb.loadHistory()
        val token = validAccessToken() ?: return
        val device = _currentDevice.value ?: return
        runCatching { apiClient.updateClipboardItem(token, device.id, item.id, isPinned = next) }
    }

    suspend fun toggleFavorite(item: LocalClipboardItem) {
        val next = !item.isFavorite
        localDb.upsertHistoryItem(item.copy(isFavorite = next))
        _clipboardItems.value = localDb.loadHistory()
        val token = validAccessToken() ?: return
        val device = _currentDevice.value ?: return
        runCatching { apiClient.updateClipboardItem(token, device.id, item.id, isFavorite = next) }
    }

    suspend fun deleteItem(item: LocalClipboardItem) {
        localDb.deleteHistoryItem(item.id)
        localDb.removePendingUpload(item.id)
        _clipboardItems.value = localDb.loadHistory()
        _pendingUploadCount.value = localDb.loadPendingUploads().size
        val token = validAccessToken() ?: return
        val device = _currentDevice.value ?: return
        runCatching { apiClient.deleteClipboardItem(token, device.id, item.id) }
    }

    suspend fun bulkDeleteItems(ids: Set<String>) {
        if (ids.isEmpty()) return
        for (id in ids) {
            localDb.deleteHistoryItem(id)
            localDb.removePendingUpload(id)
        }
        _clipboardItems.value = localDb.loadHistory()
        _pendingUploadCount.value = localDb.loadPendingUploads().size
        val token = validAccessToken() ?: return
        val device = _currentDevice.value ?: return
        runCatching { apiClient.bulkDeleteClipboardItems(token, device.id, ids.toList()) }
    }

    suspend fun clearHistory(includePinned: Boolean = false) {
        localDb.clearHistory(includePinned)
        _clipboardItems.value = localDb.loadHistory()
        val token = validAccessToken() ?: return
        val device = _currentDevice.value ?: return
        runCatching { apiClient.clearClipboardHistory(token, device.id, includePinned) }
    }

    suspend fun clearStoredImages(includePinned: Boolean = true): ClearImagesResult? {
        _activeError.value = null
        val token = validAccessToken() ?: run {
            _activeError.value = "Please sign in first."
            return null
        }
        if (_currentDevice.value == null) {
            initializeAfterAuth()
        }
        val device = _currentDevice.value ?: run {
            _activeError.value = _activeError.value ?: "Device registration is not complete yet."
            return null
        }

        return try {
            val result = apiClient.clearStoredImages(token, device.id, includePinned)
            localDb.clearImages(includePinned)
            _clipboardItems.value = localDb.loadHistory()
            _pendingUploadCount.value = localDb.loadPendingUploads().size
            _storageUsageBytes.value = result.storageUsageBytes
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _activeError.value = e.message ?: "Failed to empty stored screenshots"
            null
        }
    }

    fun keyFingerprint(): String {
        val key = vaultKeys[currentKeyVersion] ?: return "Not initialized"
        return CryptoEngine.sha256Hex(key).take(16).uppercase().chunked(4).joinToString(" ")
    }

    private suspend fun handleRealtimeEvent(event: String, rootJson: JSONObject) {
        val payload = rootJson.optJSONObject("payload") ?: return
        when (event) {
            "pairing.consumed" -> handlePairingConsumed(payload)

            "clipboard.created" -> {
                val itemJson = payload.optJSONObject("item") ?: return
                val dto = apiClient.parseClipboardItem(itemJson)
                val token = validAccessToken() ?: return
                val dev = _currentDevice.value ?: return
                val fromOther = dto.sourceDeviceId != dev.id
                val local = materializeDto(
                    dto,
                    token,
                    dev.id,
                    writeToSystem = fromOther && _settings.value.autoSyncEnabled,
                )
                if (local == null) {
                    if (fromOther && !vaultKeys.containsKey(dto.keyVersion)) {
                        _activeError.value =
                            "Missing encryption key v${dto.keyVersion} from ${dto.sourceDeviceName ?: "paired device"}. Re-pair both devices to sync keys."
                    }
                    return
                }
                upsertLocalItem(local)
                _lastSyncAtMs.value = System.currentTimeMillis()
                realtimeClient.sendSyncAck(dto.id, _connectionStatus.value)
                if (fromOther && dto.contentType == ClipboardContentType.IMAGE) {
                    NotificationHelper.notifyEvent(
                        context,
                        "Image Synced",
                        "Encrypted image received from ${local.sourceDeviceName}.",
                        _settings.value.notificationsEnabled,
                    )
                }
            }

            "clipboard.updated" -> {
                val itemJson = payload.optJSONObject("item") ?: return
                val dto = apiClient.parseClipboardItem(itemJson)
                val existing = _clipboardItems.value.firstOrNull { it.id == dto.id } ?: return
                localDb.upsertHistoryItem(existing.copy(isPinned = dto.isPinned, isFavorite = dto.isFavorite))
                _clipboardItems.value = localDb.loadHistory()
            }

            "clipboard.deleted" -> {
                val itemId = payload.optString("itemId")
                if (itemId.isNotBlank()) {
                    localDb.deleteHistoryItem(itemId)
                    _clipboardItems.value = localDb.loadHistory()
                }
            }

            "clipboard.cleared" -> {
                val includePinned = payload.optBoolean("includePinned", false)
                localDb.clearHistory(includePinned)
                _clipboardItems.value = localDb.loadHistory()
            }

            "images.cleared" -> {
                val includePinned = payload.optBoolean("includePinned", false)
                localDb.clearImages(includePinned)
                _clipboardItems.value = localDb.loadHistory()
                _pendingUploadCount.value = localDb.loadPendingUploads().size
                if (payload.has("storageUsageBytes")) {
                    _storageUsageBytes.value = payload.optLong("storageUsageBytes", _storageUsageBytes.value)
                }
            }

            "device.registered", "device.updated" -> {
                refreshDevices()
            }

            "device.revoked" -> {
                val revokedId = payload.optString("deviceId")
                if (revokedId == _currentDevice.value?.id) {
                    _activeError.value = "This device was revoked."
                    vaultStorageKey()?.let { secureStorage.delete(it) }
                    secureStorage.delete("vault.keys")
                    secureStorage.delete("device.privateKey")
                    secureStorage.delete("device.publicKey")
                    secureStorage.delete("device.id")
                    signOut()
                } else {
                    _devices.value = _devices.value.filterNot { it.id == revokedId }
                }
            }

            "settings.updated" -> {
                val sJson = payload.optJSONObject("settings") ?: return
                val remote = apiClient.parseSettings(sJson)
                val merged = remote.copy(
                    foregroundServiceEnabled = _settings.value.foregroundServiceEnabled,
                    mobileDataAllowed = _settings.value.mobileDataAllowed,
                    keyboardHeightScale = _settings.value.keyboardHeightScale,
                )
                _settings.value = merged
                settingsRepo.saveLocalSettings(merged)
            }

            "keys.rotated" -> {
                validAccessToken()?.let { syncKeyEnvelopesIfNeeded(it) }
            }
        }
    }

    private suspend fun handlePairingConsumed(payload: JSONObject) {
        val pairingId = payload.optString("pairingId")
        val targetDeviceId = payload.optString("targetDeviceId")
        val targetPublicKey = payload.optString("targetPublicKey")
        completePairingSafely(pairingId, targetDeviceId, targetPublicKey)
    }

    private suspend fun completePairingSafely(
        pairingId: String,
        targetDeviceId: String,
        targetPublicKey: String,
    ) {
        if (pairingId.isBlank() || targetDeviceId.isBlank() || targetPublicKey.isBlank()) return
        if (!inFlightPairingCompletions.add(pairingId)) return
        val me = _currentDevice.value ?: run {
            inFlightPairingCompletions.remove(pairingId)
            return
        }
        val priv = secureStorage.loadBytes("device.privateKey") ?: run {
            inFlightPairingCompletions.remove(pairingId)
            return
        }
        val vaultKey = vaultKeys[currentKeyVersion] ?: run {
            inFlightPairingCompletions.remove(pairingId)
            return
        }
        val token = validAccessToken() ?: run {
            inFlightPairingCompletions.remove(pairingId)
            return
        }

        try {
            val (wrapped, nonce) = CryptoEngine.wrapVaultKey(
                vaultKey = vaultKey,
                myPrivateKey = priv,
                peerPublicKeyBase64 = targetPublicKey,
                pairingId = pairingId,
                senderDeviceId = me.id,
                targetDeviceId = targetDeviceId,
                keyVersion = currentKeyVersion,
            )
            apiClient.completePairing(token, me.id, pairingId, wrapped, nonce, currentKeyVersion)
            pairingPollJob?.cancel()
            pairingPollJob = null
            _activePairing.value = null
            _devices.value = apiClient.listDevices(token)
            NotificationHelper.notifyEvent(
                context,
                "Device Paired",
                "Paired device connected to your encrypted clipboard.",
                _settings.value.notificationsEnabled,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _activeError.value = e.message
        } finally {
            inFlightPairingCompletions.remove(pairingId)
        }
    }

    private suspend fun materializeDto(
        dto: ClipboardItemDto,
        token: String,
        deviceId: String,
        writeToSystem: Boolean,
    ): LocalClipboardItem? {
        if (!vaultKeys.containsKey(dto.keyVersion)) {
            syncKeyEnvelopesIfNeeded(token)
        }
        val vaultKey = vaultKeys[dto.keyVersion] ?: return null
        val sourceDev = dto.sourceDeviceId.orEmpty()
        val createdMs = runCatching { Instant.parse(dto.createdAt).toEpochMilli() }
            .getOrDefault(System.currentTimeMillis())
        recordRemoteHash(dto.contentHash)

        if (dto.contentType == ClipboardContentType.IMAGE) {
            var thumbPath: String? = localDb.existingCachedImagePath(dto.id, "thumb.jpg")
            var fullPath: String? = localDb.existingCachedImagePath(dto.id, "img")
            if (thumbPath == null) {
                runCatching {
                    val resp = apiClient.downloadEncryptedImage(token, deviceId, dto.id, variant = "thumbnail")
                    val plainThumb = CryptoEngine.decryptClipboardData(
                        vaultKey, resp.data, resp.nonceBase64, dto.id, dto.userId, sourceDev, ClipboardContentType.IMAGE, dto.keyVersion,
                    )
                    thumbPath = localDb.saveCachedImage(dto.id, "thumb.jpg", plainThumb)
                }
            }
            if (writeToSystem) {
                if (fullPath == null) {
                    runCatching {
                        val resp = apiClient.downloadEncryptedImage(token, deviceId, dto.id, variant = "full")
                        val plain = CryptoEngine.decryptClipboardData(
                            vaultKey, resp.data, resp.nonceBase64, dto.id, dto.userId, sourceDev, ClipboardContentType.IMAGE, dto.keyVersion,
                        )
                        fullPath = localDb.saveCachedImage(dto.id, "img", plain)
                    }
                }
                fullPath?.let { path ->
                    ImagePipeline.getShareableUriForFile(context, path, dto.mimeType)?.let { uri ->
                        writeImageUriToSystemClipboard(uri, dto.id)
                    }
                }
            }
            val label = if (dto.imageWidth != null && dto.imageHeight != null) {
                "Image (${dto.imageWidth}×${dto.imageHeight})"
            } else "Image"

            return LocalClipboardItem(
                id = dto.id,
                sourceDeviceId = dto.sourceDeviceId,
                sourceDeviceName = dto.sourceDeviceName ?: "Paired Device",
                contentType = ClipboardContentType.IMAGE,
                textPreview = label,
                fullText = null,
                mimeType = dto.mimeType,
                fileSize = dto.fileSize,
                imageWidth = dto.imageWidth,
                imageHeight = dto.imageHeight,
                localImagePath = fullPath,
                localThumbnailPath = thumbPath,
                contentHash = dto.contentHash,
                isPinned = dto.isPinned,
                isFavorite = dto.isFavorite,
                createdAtEpochMs = createdMs,
                syncState = "synced",
            )
        }

        val encB64 = dto.encryptedContent ?: return null
        val cipherBytes = runCatching { Base64.getDecoder().decode(encB64) }.getOrNull() ?: return null
        val plainBytes = runCatching {
            CryptoEngine.decryptClipboardData(
                vaultKey, cipherBytes, dto.encryptionNonce, dto.id, dto.userId, sourceDev, dto.contentType, dto.keyVersion,
            )
        }.getOrNull() ?: return null
        val text = plainBytes.toString(Charsets.UTF_8)

        if (writeToSystem) {
            writeTextToSystemClipboard(text, dto.id)
        }

        return LocalClipboardItem(
            id = dto.id,
            sourceDeviceId = dto.sourceDeviceId,
            sourceDeviceName = dto.sourceDeviceName ?: "Paired Device",
            contentType = dto.contentType,
            textPreview = text.take(240),
            fullText = text,
            mimeType = dto.mimeType,
            fileSize = dto.fileSize,
            imageWidth = null,
            imageHeight = null,
            localImagePath = null,
            localThumbnailPath = null,
            contentHash = dto.contentHash,
            isPinned = dto.isPinned,
            isFavorite = dto.isFavorite,
            createdAtEpochMs = createdMs,
            syncState = "synced",
        )
    }

    private fun isNetworkPermitted(isImage: Boolean): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        val isUnmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        if (!isUnmetered && !_settings.value.mobileDataAllowed) return false
        if (isImage && _settings.value.wifiOnlyImages && !isUnmetered) return false
        return true
    }

    private fun upsertLocalItem(item: LocalClipboardItem) {
        localDb.upsertHistoryItem(item)
        _clipboardItems.value = localDb.loadHistory()
    }

    private fun classifyText(text: String): ClipboardContentType {
        val t = text.trim()
        if ((t.startsWith("https://") || t.startsWith("http://")) && !t.contains(" ") && !t.contains("\n")) {
            return ClipboardContentType.URL
        }
        if (t.contains("\n") && (t.contains("{") || t.contains("fun ") || t.contains("class ") || t.contains("const "))) {
            return ClipboardContentType.CODE
        }
        return ClipboardContentType.TEXT
    }

    private fun recordRemoteHash(hash: String) {
        val now = System.currentTimeMillis()
        remoteHashes[hash] = now + 30_000L
        remoteHashes.entries.removeIf { it.value < now }
    }

    private fun isRemoteHash(hash: String): Boolean {
        val now = System.currentTimeMillis()
        remoteHashes.entries.removeIf { it.value < now }
        return remoteHashes.containsKey(hash)
    }

    private suspend fun validAccessToken(): String? {
        var session = authSession ?: return null
        if (session.expiresAtEpochMs - System.currentTimeMillis() < 60_000L &&
            session.refreshToken.isNotBlank() &&
            authClient.isConfigured
        ) {
            runCatching {
                session = authClient.refresh(session.refreshToken)
                persistSession(session)
            }
        }
        return session.accessToken
    }

    private fun saveSessionToStore(session: AuthSession) {
        authSession = session
        val json = JSONObject().apply {
            put("accessToken", session.accessToken)
            put("refreshToken", session.refreshToken)
            put("userId", session.userId)
            put("email", session.email)
            put("expiresAtEpochMs", session.expiresAtEpochMs)
        }
        secureStorage.saveString("auth.session", json.toString())
    }

    private fun persistSession(session: AuthSession) {
        saveSessionToStore(session)
        _isAuthenticated.value = true
    }

    private fun loadSessionFromVault() {
        val raw = secureStorage.loadString("auth.session") ?: return
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val access = json.optString("accessToken")
        val userId = json.optString("userId")
        if (access.isBlank() || userId.isBlank()) return
        authSession = AuthSession(
            accessToken = access,
            refreshToken = json.optString("refreshToken"),
            userId = userId,
            email = json.optString("email"),
            expiresAtEpochMs = json.optLong("expiresAtEpochMs", System.currentTimeMillis() + 3600_000L),
        )
        _isAuthenticated.value = true
    }

    private fun vaultStorageKey(userId: String? = authSession?.userId): String? =
        userId?.takeIf { it.isNotBlank() }?.let { "vault.keys.$it" }

    fun saveVaultKey(key: ByteArray, version: Int, makeActive: Boolean = false) {
        vaultKeys[version] = key.copyOf()
        if (makeActive || version >= currentKeyVersion) currentKeyVersion = version
        _hasVaultKey.value = vaultKeys.containsKey(currentKeyVersion)
        val storageKey = vaultStorageKey() ?: return
        val json = JSONObject()
        for ((ver, bytes) in vaultKeys) {
            json.put(ver.toString(), Base64.getEncoder().encodeToString(bytes))
        }
        secureStorage.saveString(storageKey, json.toString())
    }

    private fun loadKeysFromVault(userId: String? = authSession?.userId) {
        vaultKeys.clear()
        currentKeyVersion = 1
        val storageKey = vaultStorageKey(userId)
        val raw = storageKey?.let { secureStorage.loadString(it) }
        if (raw == null) {
            _hasVaultKey.value = false
            return
        }
        val json = runCatching { JSONObject(raw) }.getOrNull()
        if (json == null) {
            _hasVaultKey.value = false
            return
        }
        for (key in json.keys()) {
            val ver = key.toIntOrNull() ?: continue
            val b64 = json.optString(key)
            val bytes = runCatching { Base64.getDecoder().decode(b64) }.getOrNull() ?: continue
            vaultKeys[ver] = bytes
            if (ver > currentKeyVersion) currentKeyVersion = ver
        }
        _hasVaultKey.value = vaultKeys.containsKey(currentKeyVersion)
    }

    companion object {
        const val REMOTE_CLIP_LABEL = "universalsync_remote"
        const val EXTRA_REMOTE_ORIGIN = "org.universalsync.remote_origin"
    }
}
