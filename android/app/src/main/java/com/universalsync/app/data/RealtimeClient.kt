package com.universalsync.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.pow

class RealtimeClient(
    private val scope: CoroutineScope,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .pingInterval(60, TimeUnit.SECONDS)
        .build(),
) {
    @Volatile
    private var interactive: Boolean = true

    fun setInteractive(active: Boolean) {
        interactive = active
        if (!active) {
            reconnectJob?.cancel()
            reconnectJob = null
        } else {
            attempt = 0
        }
    }
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    @Volatile private var stopped = true
    private var attempt = 0

    private var baseUrl = ""
    private var token = ""
    private var deviceId = ""

    var onEvent: ((event: String, rootJson: JSONObject) -> Unit)? = null
    var onConnectionChanged: ((Boolean) -> Unit)? = null

    fun connect(baseUrl: String, token: String, deviceId: String) {
        this.baseUrl = baseUrl.trimEnd('/')
        this.token = token
        this.deviceId = deviceId
        this.stopped = false
        this.attempt = 0
        openSocket()
    }

    fun disconnect() {
        stopped = true
        reconnectJob?.cancel()
        reconnectJob = null
        webSocket?.close(1000, "Client disconnect")
        webSocket = null
        onConnectionChanged?.invoke(false)
    }

    fun sendSyncAck(eventId: String?, status: ConnectionStatus) {
        val obj = JSONObject().apply {
            put("type", "sync.ack")
            put("connectionStatus", status.wireValue)
            if (eventId != null) put("lastReceivedEventId", eventId)
        }
        webSocket?.send(obj.toString())
    }

    private fun openSocket() {
        if (stopped || baseUrl.isBlank() || token.isBlank() || deviceId.isBlank()) return
        val wsUrl = baseUrl
            .replace("https://", "wss://")
            .replace("http://", "ws://") + "/ws"

        val req = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $token")
            .header("X-Device-Id", deviceId)
            .build()

        webSocket = client.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    attempt = 0
                    onConnectionChanged?.invoke(true)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val json = runCatching { JSONObject(text) }.getOrNull() ?: return
                    val event = json.optString("event")
                    if (event.isNotBlank()) {
                        onEvent?.invoke(event, json)
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    onConnectionChanged?.invoke(false)
                    if (code != 4003 && !stopped && interactive) {
                        scheduleReconnect()
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    onConnectionChanged?.invoke(false)
                    if (!stopped && interactive) {
                        scheduleReconnect()
                    }
                }
            },
        )
    }

    private fun scheduleReconnect() {
        if (!interactive || stopped) return
        reconnectJob?.cancel()
        attempt = min(attempt + 1, 8)
        val delayMs = min((2.0.pow(attempt.toDouble()) * 1000.0).toLong(), 300_000L)
        reconnectJob = scope.launch(Dispatchers.IO) {
            delay(delayMs)
            if (!stopped && interactive) openSocket()
        }
    }
}
