package com.pocketremote.app.net

import android.util.Log
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoWSD
import org.json.JSONObject
import java.io.IOException

/**
 * 局域网直连用的迷你信令（被控端自己开，端口 8686）。
 * 协议与云端 server.js 一致：register / code / hello / waiting / approve / peer / signal。
 */
class LanRelayServer(private val port: Int = 8686) : NanoWSD(port) {

    private val lock = Any()
    private var host: WebSocket? = null
    private var guest: WebSocket? = null
    private var pending: WebSocket? = null

    fun startServer(): Boolean = try {
        start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        true
    } catch (e: IOException) {
        Log.w(TAG, "LAN relay start failed", e)
        false
    }

    override fun openWebSocket(handshake: IHTTPSession): WebSocket {
        return object : WebSocket(handshake) {
            override fun onOpen() {}

            override fun onClose(
                code: WebSocketFrame.CloseCode?,
                reason: String?,
                initiatedByRemote: Boolean,
            ) {
                drop(this)
            }

            override fun onMessage(message: WebSocketFrame) {
                val text = message.textPayload ?: return
                handle(this, text)
            }

            override fun onPong(pong: WebSocketFrame) {}

            override fun onException(e: IOException) {
                drop(this)
            }
        }
    }

    private fun handle(ws: WebSocket, text: String) {
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
        synchronized(lock) {
            when (obj.optString("type")) {
                "register" -> {
                    host = ws
                    send(ws, codeMessage())
                }

                "refresh" -> {
                    if (host === ws) {
                        send(ws, codeMessage())
                    }
                }

                "hello" -> {
                    if (obj.optString("role") != "guest") return
                    val currentHost = host
                    if (currentHost == null) {
                        send(ws, error("对方不在线"))
                        return
                    }
                    if (guest != null) {
                        send(ws, error("对方正在被连接"))
                        return
                    }
                    if (pending != null) {
                        send(ws, error("对方正在处理其他请求"))
                        return
                    }
                    pending = ws
                    send(currentHost, peer("requesting"))
                    send(ws, JSONObject().put("type", "waiting"))
                }

                "approve" -> {
                    if (host !== ws) return
                    val waiting = pending ?: return
                    pending = null
                    if (obj.optBoolean("accept")) {
                        guest = waiting
                        send(ws, peer("joined"))
                        send(waiting, peer("joined"))
                    } else {
                        send(waiting, error("对方拒绝了连接"))
                    }
                }

                "signal" -> {
                    peerOf(ws)?.let { it.send(text) }
                }

                "bye" -> drop(ws)
                else -> {}
            }
            Unit
        }
    }

    private fun peerOf(ws: WebSocket): WebSocket? = when (ws) {
        host -> guest
        guest -> host
        else -> null
    }

    private fun drop(ws: WebSocket) {
        synchronized(lock) {
            if (ws === pending) {
                pending = null
                return
            }
            if (ws === guest) {
                guest = null
                host?.let {
                    send(it, peer("left"))
                    send(it, codeMessage())
                }
                return
            }
            if (ws === host) {
                host = null
                pending?.let {
                    send(it, error("对方已离线"))
                    pending = null
                }
                guest?.let {
                    send(it, peer("left"))
                    guest = null
                }
            }
        }
    }

    private fun send(ws: WebSocket, obj: JSONObject) {
        runCatching { ws.send(obj.toString()) }
    }

    private fun codeMessage() = JSONObject()
        .put("type", "code")
        .put("code", LAN_CODE)
        .put("expiresIn", 0)

    private fun peer(state: String) = JSONObject().put("type", "peer").put("state", state)

    private fun error(message: String) = JSONObject().put("type", "error").put("message", message)

    companion object {
        private const val TAG = "LanRelay"

        /** 局域网模式两端约定的固定码，真正的"凭证"是 IP 地址本身 */
        const val LAN_CODE = "lan"
    }
}
