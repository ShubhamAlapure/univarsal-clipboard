package com.universalsync.app

import com.universalsync.app.crypto.CryptoEngine
import com.universalsync.app.data.ApiClient
import com.universalsync.app.data.ApiException
import com.universalsync.app.data.ClipboardContentType
import com.universalsync.app.sync.SensitiveContentDetector
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SensitiveAndApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ApiClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = ApiClient(server.url("/").toString().trimEnd('/'))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `sensitive content filter flags private keys and secret prefixes`() {
        assertTrue(SensitiveContentDetector.looksLikeSensitiveText("-----BEGIN RSA PRIVATE KEY-----\nABC\n-----END RSA PRIVATE KEY-----"))
        assertTrue(SensitiveContentDetector.looksLikeSensitiveText("sb_secret_abcdef12345"))
        assertFalse(SensitiveContentDetector.looksLikeSensitiveText("Meet me at 5pm for coffee"))
    }

    @Test
    fun `apiClient registers device, creates encrypted clipboard item, and surfaces DEVICE_REVOKED`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """
                {
                  "device": {
                    "id": "dev-111",
                    "userId": "user-111",
                    "deviceName": "Pixel 9",
                    "platform": "android",
                    "devicePublicKey": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                    "keyVersion": 1,
                    "lastSeenAt": "2026-12-23T10:00:00Z",
                    "isActive": true
                  }
                }
                """.trimIndent(),
            ),
        )
        val (_, pub) = CryptoEngine.generateX25519KeyPair()
        val dev = api.registerDevice("jwt", "Pixel 9", pub, "1.0.0", "fp-1")
        assertEquals("dev-111", dev.id)
        assertEquals("android", dev.platform)

        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """
                {
                  "item": {
                    "id": "item-111",
                    "userId": "user-111",
                    "sourceDeviceId": "dev-111",
                    "sourceDeviceName": "Pixel 9",
                    "contentType": "text",
                    "encryptedContent": "AQIDBA==",
                    "encryptionNonce": "AAAAAAAAAAAAAAAA",
                    "keyVersion": 1,
                    "contentHash": "${"ab".repeat(32)}",
                    "isPinned": false,
                    "isFavorite": false,
                    "createdAt": "2026-12-23T10:01:00Z"
                  },
                  "deduplicated": false
                }
                """.trimIndent(),
            ),
        )
        val item = api.createClipboardItem(
            token = "jwt",
            deviceId = "dev-111",
            id = "item-111",
            contentType = ClipboardContentType.TEXT,
            encryptedContent = "AQIDBA==",
            encryptionNonce = "AAAAAAAAAAAAAAAA",
            keyVersion = 1,
            contentHash = "ab".repeat(32),
        )
        assertEquals("item-111", item.id)

        server.enqueue(
            MockResponse().setResponseCode(403).setBody(
                """{"error":{"code":"DEVICE_REVOKED","message":"Device access has been revoked"}}""",
            ),
        )
        var capturedCode: String? = null
        try {
            api.listClipboardItems("jwt", "dev-111")
        } catch (e: ApiException) {
            capturedCode = e.errorCode
        }
        assertEquals("DEVICE_REVOKED", capturedCode)
    }

    @Test
    fun `apiClient clearStoredImages sends DELETE images request and parses counts`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"deletedCount":3,"deletedStorageObjects":6,"storageUsageBytes":128}""",
            ),
        )
        val clearResult = api.clearStoredImages("jwt", "dev-111", includePinned = false)
        assertEquals(3, clearResult.deletedCount)
        assertEquals(6, clearResult.deletedStorageObjects)
        assertEquals(128L, clearResult.storageUsageBytes)
        val clearReq = server.takeRequest()
        assertEquals("DELETE", clearReq.method)
        assertEquals("/api/v1/images?includePinned=false", clearReq.path)
        assertEquals("dev-111", clearReq.getHeader("X-Device-Id"))
    }
}
