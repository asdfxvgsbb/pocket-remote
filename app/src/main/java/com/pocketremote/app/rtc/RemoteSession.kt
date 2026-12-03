package com.pocketremote.app.rtc

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.pocketremote.app.ctl.RemoteControlService
import com.pocketremote.app.data.Settings
import com.pocketremote.app.net.LanRelayServer
import com.pocketremote.app.net.NetUtils
import com.pocketremote.app.net.Proto
import com.pocketremote.app.net.SignalingClient
import com.pocketremote.app.service.SharingService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import org.webrtc.EglBase
import org.webrtc.PeerConnection
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/**
 * 一次远程协助会话的状态机，界面只跟它打交道。
 *
 * 被控端：录屏只授权一次 -> 生成一次性连接码 -> 有人请求 -> 你点允许 -> 建连。
 * 断线后不重新授权录屏，只重建 PeerConnection。
 */
object RemoteSession {

    enum class Phase { IDLE, CONNECTING, WAITING, CONNECTED, ERROR }

    /** 被控端的三种起法 */
    enum class HostMode { CLOUD, LAN, MANUAL }

    /** 手动配对（无服务器）走到哪一步 */
    enum class ManualStage { NONE, HOST_OFFER, GUEST_ANSWER }

    data class UiState(
        val phase: Phase = Phase.IDLE,
        val isHost: Boolean = false,
        val code: String = "",
        val lanAddress: String? = null,
        val message: String = "",
        val videoReady: Boolean = false,
        val requestPending: Boolean = false,
        val muted: Boolean = false,
        val manual: Boolean = false,
        val manualStage: ManualStage = ManualStage.NONE,
        val manualCode: String = "",
    )

    private const val TAG = "RemoteSession"

    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var appContext: Context? = null
    private var signaling: SignalingClient? = null
    private var lanServer: LanRelayServer? = null
    private var engine: WebRtcEngine? = null
    private var remoteTrack: VideoTrack? = null
    private var renderer: SurfaceViewRenderer? = null
    private val renderEgl: EglBase by lazy { EglBase.create() }

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun rendererEgl(): EglBase = renderEgl

    // ---------------------------------------------------------------- 被控端

    fun startHosting(context: Context, projectionData: Intent, mode: HostMode) {
        teardown(stopService = false)
        appContext = context.applicationContext
        _state.value = UiState(
            phase = Phase.CONNECTING,
            isHost = true,
            manual = mode == HostMode.MANUAL,
            manualStage = if (mode == HostMode.MANUAL) ManualStage.HOST_OFFER else ManualStage.NONE,
            message = if (mode == HostMode.MANUAL) "正在生成邀请码…" else "正在准备…"
        )

        val newEngine = WebRtcEngine(context, listener)
        if (!newEngine.startCapture(projectionData, Settings.quality)) {
            newEngine.dispose()
            fail("屏幕采集启动失败，请重新授权")
            return
        }
        engine = newEngine

        when (mode) {
            HostMode.MANUAL -> {
                if (!newEngine.startManualHost(iceServers())) fail("无法创建连接")
            }

            HostMode.LAN -> {
                val server = LanRelayServer(Settings.LAN_PORT)
                if (!server.startServer()) {
                    fail("端口 ${Settings.LAN_PORT} 被占用，局域网模式不可用")
                    return
                }
                lanServer = server
                val ip = NetUtils.localIpv4() ?: "127.0.0.1"
                _state.update { it.copy(lanAddress = "$ip:${Settings.LAN_PORT}") }
                openSignaling("ws://127.0.0.1:${Settings.LAN_PORT}", host = true, guestCode = "")
            }

            HostMode.CLOUD -> {
                val url = Settings.relayUrl.ifBlank {
                    fail("还没配置信令服务器地址，请到设置里填写")
                    return
                }
                openSignaling(url, host = true, guestCode = "")
            }
        }
    }

    /** 被控端点了「允许 / 拒绝」 */
    fun approve(accept: Boolean) {
        signaling?.send(Proto.approve(accept))
        _state.update { it.copy(requestPending = false) }
    }

    fun refreshCode() {
        signaling?.send(Proto.refresh())
    }

    // ---------------------------------------------------------------- 控制端

    fun join(context: Context, rawInput: String) {
        teardown()
        appContext = context.applicationContext
        val input = rawInput.trim().replace(" ", "").replace("-", "")
        if (input.isEmpty()) {
            fail("请输入对方的连接码")
            return
        }
        val lan = NetUtils.looksLikeAddress(input)
        val url = if (lan) {
            "ws://${NetUtils.normalizeAddress(input)}"
        } else {
            Settings.relayUrl.ifBlank {
                fail("还没配置信令服务器地址，请到设置里填写")
                return
            }
        }
        _state.value = UiState(
            phase = Phase.CONNECTING,
            isHost = false,
            code = input,
            message = "正在连接…"
        )
        openSignaling(url, host = false, guestCode = if (lan) LanRelayServer.LAN_CODE else input)
    }

    /** 控制端：拿对方的邀请码生成应答码 */
    fun joinManual(context: Context, offerCode: String) {
        teardown()
        appContext = context.applicationContext
        val sdp = PairCode.decode(offerCode)
        if (sdp == null) {
            fail("邀请码无效或已损坏，请让对方重新生成")
            return
        }
        _state.value = UiState(
            phase = Phase.CONNECTING,
            isHost = false,
            manual = true,
            manualStage = ManualStage.GUEST_ANSWER,
            message = "正在生成应答码…"
        )
        val newEngine = WebRtcEngine(context, listener)
        engine = newEngine
        if (!newEngine.startManualGuest(sdp, iceServers())) {
            fail("邀请码无法使用")
        }
    }

    /** 被控端：粘贴对方回传的应答码 */
    fun submitAnswerCode(code: String) {
        val sdp = PairCode.decode(code)
        if (sdp == null) {
            _state.update { it.copy(message = "应答码无效，请让对方重新复制") }
            return
        }
        val current = engine
        if (current == null) {
            _state.update { it.copy(message = "会话已结束，请重新开始") }
            return
        }
        current.applyRemoteAnswer(sdp)
        _state.update { it.copy(message = "正在建立连接…") }
    }

    // ---------------------------------------------------------------- 通用

    fun sendControl(payload: JSONObject) {
        engine?.sendControl(payload)
    }

    fun setAudioMuted(muted: Boolean) {
        engine?.setAudioMuted(muted)
        _state.update { it.copy(muted = muted) }
    }

    fun stop() {
        teardown()
        _state.value = UiState()
    }

    fun notifyError(message: String) {
        _state.update { it.copy(phase = Phase.ERROR, message = message) }
    }

    fun attachRenderer(view: SurfaceViewRenderer?) {
        val old = renderer
        if (old != null && old !== view) {
            runCatching { remoteTrack?.removeSink(old) }
        }
        renderer = view
        val track = remoteTrack
        if (view != null && track != null) {
            runCatching { track.addSink(view) }
        }
    }

    // ---------------------------------------------------------------- 内部

    private val listener = object : WebRtcEngine.Listener {
        override fun onLocalSignal(payload: JSONObject) {
            signaling?.send(Proto.signal(payload))
        }

        override fun onPeerState(state: String) {
            Log.d(TAG, "peer state: $state")
            when (state) {
                "CONTROL_OPEN" -> _state.update {
                    it.copy(phase = Phase.CONNECTED, message = "已连接", requestPending = false)
                }
                "CAPTURE_STOPPED" -> fail("屏幕共享已停止")
                "AUDIO_DENIED" -> _state.update { it.copy(message = "没有录音权限，声音未共享") }
                "AUDIO_UNAVAILABLE" -> _state.update { it.copy(message = "这台设备不支持共享声音") }
            }
        }

        override fun onRemoteTrack(track: VideoTrack) {
            remoteTrack = track
            main.post {
                renderer?.let { runCatching { track.addSink(it) } }
                _state.update { it.copy(videoReady = true) }
            }
        }

        override fun onControl(payload: JSONObject) {
            // 被控端：交给无障碍服务执行
            RemoteControlService.instance?.handle(payload)
        }

        override fun onManualCode(sdp: String) {
            val code = PairCode.encode(sdp)
            main.post {
                _state.update {
                    it.copy(
                        manualCode = code,
                        phase = Phase.WAITING,
                        message = if (it.manualStage == ManualStage.HOST_OFFER) {
                            "把邀请码发给对方"
                        } else {
                            "把应答码发回给对方"
                        }
                    )
                }
            }
        }
    }

    private fun openSignaling(url: String, host: Boolean, guestCode: String) {
        signaling = SignalingClient(
            url = url,
            onOpen = {
                signaling?.send(if (host) Proto.register() else Proto.helloGuest(guestCode))
            },
            onMessage = { obj -> main.post { onRelayMessage(obj) } },
            onClosed = { reason ->
                main.post {
                    if (_state.value.phase != Phase.IDLE) fail(reason)
                }
            }
        ).also { it.connect() }
    }

    private fun onRelayMessage(obj: JSONObject) {
        when (obj.optString("type")) {
            "code" -> {
                val code = obj.optString("code")
                _state.update {
                    it.copy(
                        phase = Phase.WAITING,
                        code = code,
                        requestPending = false,
                        message = if (it.isHost) "等待对方输入连接码" else it.message
                    )
                }
            }

            "peer" -> when (obj.optString("state")) {
                "requesting" -> _state.update { it.copy(requestPending = true) }

                "joined" -> {
                    _state.update {
                        it.copy(
                            phase = Phase.CONNECTING,
                            requestPending = false,
                            message = "正在建立画面通道…"
                        )
                    }
                    if (_state.value.isHost) engine?.openPeerAsHost(iceServers())
                }

                "left" -> {
                    if (_state.value.isHost) {
                        RemoteControlService.instance?.releaseTouches()
                        engine?.closePeer()
                        _state.update {
                            it.copy(
                                phase = Phase.WAITING,
                                message = "对方已断开，等待重新连接",
                                videoReady = false
                            )
                        }
                    } else {
                        fail("对方已断开连接")
                    }
                }
            }

            "waiting" -> _state.update {
                it.copy(phase = Phase.CONNECTING, message = "等待对方确认…")
            }

            "signal" -> {
                val data = obj.optJSONObject("data") ?: return
                if (data.optString("kind") == "offer" && !_state.value.isHost) ensureGuestEngine()
                engine?.handleSignal(data)
            }

            "error" -> fail(obj.optString("message").ifBlank { "连接失败" })
        }
    }

    private fun ensureGuestEngine() {
        if (engine != null) return
        val context = appContext ?: return
        engine = WebRtcEngine(context, listener).also { it.openPeerAsGuest(iceServers()) }
    }

    private fun iceServers(): List<PeerConnection.IceServer> {
        val list = mutableListOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun.qq.com:3478").createIceServer()
        )
        val turn = Settings.turnUrl
        if (turn.isNotBlank()) {
            runCatching {
                list.add(
                    PeerConnection.IceServer.builder(turn)
                        .setUsername(Settings.turnUser)
                        .setPassword(Settings.turnPass)
                        .createIceServer()
                )
            }
        }
        return list
    }

    private fun fail(message: String) {
        val ctx = appContext
        val wasHost = _state.value.isHost
        teardown()
        _state.update {
            UiState(phase = Phase.ERROR, message = message, isHost = wasHost)
        }
        if (ctx != null) runCatching { ctx.stopService(Intent(ctx, SharingService::class.java)) }
    }

    private fun teardown(stopService: Boolean = true) {
        runCatching { RemoteControlService.instance?.releaseTouches() }
        runCatching { engine?.dispose() }
        engine = null
        runCatching { signaling?.close() }
        signaling = null
        runCatching { lanServer?.stop() }
        lanServer = null
        renderer?.let { view -> remoteTrack?.let { runCatching { it.removeSink(view) } } }
        remoteTrack = null
        if (stopService) {
            appContext?.let { ctx ->
                runCatching { ctx.stopService(Intent(ctx, SharingService::class.java)) }
            }
        }
    }
}
