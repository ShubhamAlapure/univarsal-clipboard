package com.universalsync.app.crypto

import com.universalsync.app.data.ClipboardContentType
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.ceil

data class EncryptedPayload(
    val ciphertextAndTag: ByteArray,
    val nonceBase64: String,
) {
    val ciphertextBase64: String
        get() = Base64.getEncoder().encodeToString(ciphertextAndTag)
}

object CryptoEngine {
    private val random = SecureRandom()

    fun generateX25519KeyPair(): Pair<ByteArray, String> {
        val priv = X25519.generatePrivateKey(random)
        val pub = X25519.publicFromPrivate(priv)
        return priv to Base64.getEncoder().encodeToString(pub)
    }

    fun generateRandomVaultKey(): ByteArray {
        val key = ByteArray(32)
        random.nextBytes(key)
        return key
    }

    fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        outputLength: Int = 32,
    ): ByteArray {
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(actualSalt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)

        val blocks = ceil(outputLength / 32.0).toInt()
        var t = ByteArray(0)
        val okm = ByteArray(outputLength)
        var offset = 0

        for (i in 1..blocks) {
            val expandMac = Mac.getInstance("HmacSHA256")
            expandMac.init(SecretKeySpec(prk, "HmacSHA256"))
            expandMac.update(t)
            expandMac.update(info)
            expandMac.update(i.toByte())
            t = expandMac.doFinal()
            val toCopy = minOf(t.size, outputLength - offset)
            System.arraycopy(t, 0, okm, offset, toCopy)
            offset += toCopy
        }
        return okm
    }

    fun deriveWrapKey(
        myPrivateKey: ByteArray,
        peerPublicKeyBase64: String,
        pairingId: String,
    ): ByteArray {
        val peerRaw = Base64.getDecoder().decode(peerPublicKeyBase64)
        require(peerRaw.size == 32) { "Peer X25519 public key must be 32 bytes" }
        val shared = X25519.scalarMult(myPrivateKey, peerRaw)
        return hkdfSha256(
            ikm = shared,
            salt = pairingId.toByteArray(Charsets.UTF_8),
            info = "universalsync-key-wrap-v1".toByteArray(Charsets.UTF_8),
            outputLength = 32,
        )
    }

    fun wrapVaultKey(
        vaultKey: ByteArray,
        myPrivateKey: ByteArray,
        peerPublicKeyBase64: String,
        pairingId: String,
        senderDeviceId: String,
        targetDeviceId: String,
        keyVersion: Int,
    ): Pair<String, String> {
        val wrapKey = deriveWrapKey(myPrivateKey, peerPublicKeyBase64, pairingId)
        val aad = "$pairingId|$senderDeviceId|$targetDeviceId|$keyVersion".toByteArray(Charsets.UTF_8)
        val encrypted = encryptAesGcm(wrapKey, vaultKey, aad)
        return encrypted.ciphertextBase64 to encrypted.nonceBase64
    }

    fun unwrapVaultKey(
        wrappedVaultKeyBase64: String,
        wrapNonceBase64: String,
        myPrivateKey: ByteArray,
        senderPublicKeyBase64: String,
        pairingId: String,
        senderDeviceId: String,
        targetDeviceId: String,
        keyVersion: Int,
    ): ByteArray {
        val cipherBytes = Base64.getDecoder().decode(wrappedVaultKeyBase64)
        val wrapKey = deriveWrapKey(myPrivateKey, senderPublicKeyBase64, pairingId)
        val aad = "$pairingId|$senderDeviceId|$targetDeviceId|$keyVersion".toByteArray(Charsets.UTF_8)
        return decryptAesGcm(wrapKey, cipherBytes, wrapNonceBase64, aad)
    }

    fun deriveItemKey(vaultKey: ByteArray, itemId: String): ByteArray {
        require(vaultKey.size == 32) { "Vault key must be 32 bytes" }
        return hkdfSha256(
            ikm = vaultKey,
            salt = itemId.toByteArray(Charsets.UTF_8),
            info = "universalsync-item-v1".toByteArray(Charsets.UTF_8),
            outputLength = 32,
        )
    }

    fun computeDedupHash(
        vaultKey: ByteArray,
        contentType: ClipboardContentType,
        plaintext: ByteArray,
    ): String {
        val dedupKey = hkdfSha256(
            ikm = vaultKey,
            salt = ByteArray(0),
            info = "universalsync-dedup-v1".toByteArray(Charsets.UTF_8),
            outputLength = 32,
        )
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(dedupKey, "HmacSHA256"))
        mac.update("${contentType.wireValue}:".toByteArray(Charsets.UTF_8))
        mac.update(plaintext)
        return mac.doFinal().joinToString("") { "%02x".format(it) }
    }

    fun buildClipboardAad(
        itemId: String,
        userId: String,
        sourceDeviceId: String,
        contentType: ClipboardContentType,
        keyVersion: Int,
    ): ByteArray = "$itemId|$userId|$sourceDeviceId|${contentType.wireValue}|$keyVersion".toByteArray(Charsets.UTF_8)

    fun encryptClipboardData(
        vaultKey: ByteArray,
        plaintext: ByteArray,
        itemId: String,
        userId: String,
        sourceDeviceId: String,
        contentType: ClipboardContentType,
        keyVersion: Int,
    ): EncryptedPayload {
        val itemKey = deriveItemKey(vaultKey, itemId)
        val aad = buildClipboardAad(itemId, userId, sourceDeviceId, contentType, keyVersion)
        return encryptAesGcm(itemKey, plaintext, aad)
    }

    fun decryptClipboardData(
        vaultKey: ByteArray,
        combinedCipherAndTag: ByteArray,
        nonceBase64: String,
        itemId: String,
        userId: String,
        sourceDeviceId: String,
        contentType: ClipboardContentType,
        keyVersion: Int,
    ): ByteArray {
        val itemKey = deriveItemKey(vaultKey, itemId)
        val aad = buildClipboardAad(itemId, userId, sourceDeviceId, contentType, keyVersion)
        return decryptAesGcm(itemKey, combinedCipherAndTag, nonceBase64, aad)
    }

    fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun encryptAesGcm(key: ByteArray, plaintext: ByteArray, aad: ByteArray): EncryptedPayload {
        val nonce = ByteArray(12)
        random.nextBytes(nonce)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        val out = cipher.doFinal(plaintext)
        return EncryptedPayload(
            ciphertextAndTag = out,
            nonceBase64 = Base64.getEncoder().encodeToString(nonce),
        )
    }

    fun decryptAesGcm(
        key: ByteArray,
        combinedCipherAndTag: ByteArray,
        nonceBase64: String,
        aad: ByteArray,
    ): ByteArray {
        val nonce = Base64.getDecoder().decode(nonceBase64)
        require(nonce.size == 12) { "AES-GCM nonce must be 12 bytes" }
        require(combinedCipherAndTag.size >= 16) { "Ciphertext missing auth tag" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(combinedCipherAndTag)
    }
}
