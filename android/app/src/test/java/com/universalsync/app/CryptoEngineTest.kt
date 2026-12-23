package com.universalsync.app

import com.universalsync.app.crypto.CryptoEngine
import com.universalsync.app.crypto.X25519
import com.universalsync.app.data.ClipboardContentType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.crypto.AEADBadTagException

class CryptoEngineTest {
    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.replace(" ", "")
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `X25519 matches RFC 7748 Section 6_1 test vector`() {
        val alicePriv = hexToBytes("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val expectedAlicePub = "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a"
        val actualAlicePub = bytesToHex(X25519.publicFromPrivate(alicePriv))
        assertEquals(expectedAlicePub, actualAlicePub)

        val bobPriv = hexToBytes("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
        val expectedBobPub = "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f"
        val actualBobPub = bytesToHex(X25519.publicFromPrivate(bobPriv))
        assertEquals(expectedBobPub, actualBobPub)

        val expectedShared = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"
        val sharedAB = bytesToHex(X25519.scalarMult(alicePriv, hexToBytes(expectedBobPub)))
        val sharedBA = bytesToHex(X25519.scalarMult(bobPriv, hexToBytes(expectedAlicePub)))
        assertEquals(expectedShared, sharedAB)
        assertEquals(expectedShared, sharedBA)
    }

    @Test
    fun `E2EE vault key wrapping and clipboard encryption roundtrip with AAD tamper rejection`() {
        val (androidPriv, androidPub) = CryptoEngine.generateX25519KeyPair()
        val (macPriv, macPub) = CryptoEngine.generateX25519KeyPair()
        val vaultKey = CryptoEngine.generateRandomVaultKey()

        val pairingId = "01950000-0000-7000-8000-000000000001"
        val androidId = "22222222-2222-4222-8222-222222222222"
        val macId = "33333333-3333-4333-8333-333333333333"
        val userId = "11111111-1111-4111-8111-111111111111"

        val (wrapped, wrapNonce) = CryptoEngine.wrapVaultKey(
            vaultKey = vaultKey,
            myPrivateKey = androidPriv,
            peerPublicKeyBase64 = macPub,
            pairingId = pairingId,
            senderDeviceId = androidId,
            targetDeviceId = macId,
            keyVersion = 1,
        )

        val unwrapped = CryptoEngine.unwrapVaultKey(
            wrappedVaultKeyBase64 = wrapped,
            wrapNonceBase64 = wrapNonce,
            myPrivateKey = macPriv,
            senderPublicKeyBase64 = androidPub,
            pairingId = pairingId,
            senderDeviceId = androidId,
            targetDeviceId = macId,
            keyVersion = 1,
        )
        assertArrayEquals(vaultKey, unwrapped)

        val itemId = "44444444-4444-4444-8444-444444444444"
        val secretText = "Copied on Pixel -> Pasted on Mac!"
        val encrypted = CryptoEngine.encryptClipboardData(
            vaultKey = vaultKey,
            plaintext = secretText.toByteArray(Charsets.UTF_8),
            itemId = itemId,
            userId = userId,
            sourceDeviceId = androidId,
            contentType = ClipboardContentType.TEXT,
            keyVersion = 1,
        )

        val decrypted = CryptoEngine.decryptClipboardData(
            vaultKey = unwrapped,
            combinedCipherAndTag = encrypted.ciphertextAndTag,
            nonceBase64 = encrypted.nonceBase64,
            itemId = itemId,
            userId = userId,
            sourceDeviceId = androidId,
            contentType = ClipboardContentType.TEXT,
            keyVersion = 1,
        )
        assertEquals(secretText, decrypted.toString(Charsets.UTF_8))

        // Tampering with sourceDeviceId in AAD must reject decryption
        assertThrows(AEADBadTagException::class.java) {
            CryptoEngine.decryptClipboardData(
                vaultKey = unwrapped,
                combinedCipherAndTag = encrypted.ciphertextAndTag,
                nonceBase64 = encrypted.nonceBase64,
                itemId = itemId,
                userId = userId,
                sourceDeviceId = "99999999-9999-4999-8999-999999999999",
                contentType = ClipboardContentType.TEXT,
                keyVersion = 1,
            )
        }
    }

    @Test
    fun `dedup hash is deterministic and domain-separated`() {
        val key = CryptoEngine.generateRandomVaultKey()
        val h1 = CryptoEngine.computeDedupHash(key, ClipboardContentType.URL, "https://a.com".toByteArray())
        val h2 = CryptoEngine.computeDedupHash(key, ClipboardContentType.URL, "https://a.com".toByteArray())
        val h3 = CryptoEngine.computeDedupHash(key, ClipboardContentType.TEXT, "https://a.com".toByteArray())
        assertEquals(h1, h2)
        assertEquals(64, h1.length)
        assertNotEquals(h1, h3)
    }

    @Test
    fun `Android CryptoEngine matches canonical cross-platform Node and Swift E2EE vector`() {
        val alicePriv = hexToBytes("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val bobPubB64 = java.util.Base64.getEncoder().encodeToString(
            hexToBytes("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f"),
        )
        val pairingId = "01950000-0000-7000-8000-000000000001"
        val wrapKey = CryptoEngine.deriveWrapKey(alicePriv, bobPubB64, pairingId)
        assertEquals("2c4a58a3b6e9f0a70277ce07792bd068efc0f8b38aeb667c927f278d985d5a3f", bytesToHex(wrapKey))

        val vaultKey = hexToBytes("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
        val itemId = "44444444-4444-4444-8444-444444444444"
        val userId = "11111111-1111-4111-8111-111111111111"
        val devId = "22222222-2222-4222-8222-222222222222"

        val itemKey = CryptoEngine.deriveItemKey(vaultKey, itemId)
        assertEquals("dfc00411003dd3dacfd4cd4eb3f0a5aab31e5b3fe475a5ead72667a1e5ed9b9f", bytesToHex(itemKey))

        val cipherBytes = java.util.Base64.getDecoder().decode("XLIwlj34185r4YbRC2mcz/8UVeL+f0ppXBF5P2aQBnt63pxxTwqzb5/uLKrO6d9kmuJjkRk=")
        val plain = CryptoEngine.decryptClipboardData(
            vaultKey = vaultKey,
            combinedCipherAndTag = cipherBytes,
            nonceBase64 = "AQIDBAUGBwgJCgsM",
            itemId = itemId,
            userId = userId,
            sourceDeviceId = devId,
            contentType = ClipboardContentType.TEXT,
            keyVersion = 1,
        )
        assertEquals("Universal Sync Cross-Platform Vector!", plain.toString(Charsets.UTF_8))
        assertEquals(
            "0d64a7780f44ba89e8edaa861a14cf6cf578bd41cb37888420da3ca335d368bd",
            CryptoEngine.computeDedupHash(vaultKey, ClipboardContentType.TEXT, plain),
        )
    }
}
