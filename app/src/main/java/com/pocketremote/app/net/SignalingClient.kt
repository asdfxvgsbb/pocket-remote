package com.pocketremote.app.net

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 信令通道：云端 wss://... 或局域网 ws://192.168.x.x:8686 都用它。
 */
class SignalingClient(
    private val url: String,
    private val onOpen: () -> Unit,
    private val onMessage: (JSONObject) -> Unit,
    private val onClosed: (String) -> Unit,
) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var ws: WebSocket? = null
    @Volatile private var closed = false

    fun connect() {
        val request = Request.Builder().url(url).build()
        ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!closed) onOpen()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
                if (!closed) onMessage(obj)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "signaling failure: $url", t)
                if (!closed) {
                    closed = true
                    onClosed(t.message ?: "信令服务器连接失败")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!closed) {
                    closed = true
                    onClosed(reason.ifBlank { "信令连接已关闭" })
                }
            }
        })
    }

    fun send(obj: JSONObject) {
        ws?.send(obj.toString())
    }

    fun close() {
        closed = true
        runCatching { ws?.close(1000, "bye") }
        ws = null
        client.dispatcher.executorService.shutdown()
    }

    private companion object {
        const val TAG = "Signaling"
    }
}
