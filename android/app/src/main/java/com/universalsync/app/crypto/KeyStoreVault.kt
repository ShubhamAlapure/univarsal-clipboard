package com.universalsync.app.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecureStorage {
    fun saveString(key: String, value: String)
    fun loadString(key: String): String?
    fun saveBytes(key: String, value: ByteArray)
    fun loadBytes(key: String): ByteArray?
    fun delete(key: String)
}

/**
 * Hardware/AndroidKeyStore-backed secure storage.
 * All private keys, vault keys, and auth tokens are encrypted via an AndroidKeyStore AES-256-GCM
 * wrapping key before being persisted in MODE_PRIVATE preferences.
 */
class AndroidKeyStoreVault(context: Context) : SecureStorage {
    private val prefs = context.applicationContext.getSharedPreferences(
        "universalsync_secure_vault",
        Context.MODE_PRIVATE,
    )

    private val keyAlias = "universalsync_master_wrap_v1"

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    override fun saveString(key: String, value: String) {
        saveBytes(key, value.toByteArray(Charsets.UTF_8))
    }

    override fun loadString(key: String): String? {
        return loadBytes(key)?.toString(Charsets.UTF_8)
    }

    override fun saveBytes(key: String, value: ByteArray) {
        val masterKey = getOrCreateMasterKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
        val sealed = cipher.doFinal(value)
        val ivB64 = Base64.getEncoder().encodeToString(cipher.iv)
        val ctB64 = Base64.getEncoder().encodeToString(sealed)
        prefs.edit().putString(key, "$ivB64:$ctB64").apply()
    }

    override fun loadBytes(key: String): ByteArray? {
        val raw = prefs.getString(key, null) ?: return null
        val parts = raw.split(":", limit = 2)
        if (parts.size != 2) return null
        return runCatching {
            val iv = Base64.getDecoder().decode(parts[0])
            val ct = Base64.getDecoder().decode(parts[1])
            val masterKey = getOrCreateMasterKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
            cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
            cipher.doFinal(ct)
        }.getOrNull()
    }

    override fun delete(key: String) {
        prefs.edit().remove(key).apply()
    }
}

class InMemorySecureStorage : SecureStorage {
    private val map = LinkedHashMap<String, ByteArray>()

    @Synchronized
    override fun saveString(key: String, value: String) {
        map[key] = value.toByteArray(Charsets.UTF_8)
    }

    @Synchronized
    override fun loadString(key: String): String? = map[key]?.toString(Charsets.UTF_8)

    @Synchronized
    override fun saveBytes(key: String, value: ByteArray) {
        map[key] = value.copyOf()
    }

    @Synchronized
    override fun loadBytes(key: String): ByteArray? = map[key]?.copyOf()

    @Synchronized
    override fun delete(key: String) {
        map.remove(key)
    }
}
