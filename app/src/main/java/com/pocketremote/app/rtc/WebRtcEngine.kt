package com.pocketremote.app.rtc

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.pocketremote.app.net.Proto
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.nio.ByteBuffer

/**
 * WebRTC 封装。
 *
 * 屏幕采集在整个「被控会话」里只创建一次（Android 14 的录屏令牌只能用一次），
 * 每个控制端进来只重建 PeerConnection，所以断线后不用重新授权录屏。
 *
 * 数据通道：
 *  - ctl    可靠有序，走控制指令
 *  - audio  不可靠无序，走 20ms 一帧的 PCM，丢了就丢了
 */
class WebRtcEngine(
    private val context: Context,
    private val listener: Listener,
) {

    interface Listener {
        fun onLocalSignal(payload: JSONObject)
        fun onPeerState(state: String)
        fun onRemoteTrack(track: VideoTrack)
        fun onControl(payload: JSONObject)

        /** 手动配对模式：本地 SDP 已收集完候选，可以拿去给对方了 */
        fun onManualCode(sdp: String)
    }

    private val eglBase: EglBase = EglBase.create()
    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var screenCapturer: ScreenCapturerAndroid? = null
    private var surfaceHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var ctlChannel: DataChannel? = null
    private var audioChannel: DataChannel? = null
    private var audioCapture: AudioCapture? = null
    private var projection: MediaProjection? = null
    private val audioPlayer = AudioPlayer()
    private var isHost = false
    private var disposed = false

    // 手动配对（不走信令服务器）
    private var manual = false
    private var pendingEmit: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    // ---------------------------------------------------------------- 采集

    /** 只做一次：启动屏幕采集（+ 记住 MediaProjection 给音频用） */
    fun startCapture(projectionData: Intent, quality: Int): Boolean {
        ensureFactory()
        val factory = this.factory ?: return false
        val metrics = context.resources.displayMetrics

        val targetWidth = when (quality) {
            0 -> 540
            2 -> 1080
            else -> 720
        }.coerceAtMost(metrics.widthPixels)

        val width = targetWidth / 2 * 2
        val height = ((metrics.heightPixels.toFloat() * targetWidth / metrics.widthPixels).toInt()) / 2 * 2

        return runCatching {
            val helper = SurfaceTextureHelper.create("ScreenCapture", eglBase.eglBaseContext)
            surfaceHelper = helper

            val capturer = ScreenCapturerAndroid(
                projectionData,
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        listener.onPeerState("CAPTURE_STOPPED")
                    }
                }
            )
            val source = factory.createVideoSource(capturer.isScreencast)
            capturer.initialize(helper, context, source.capturerObserver)
            capturer.startCapture(width, height, 24)

            screenCapturer = capturer
            videoSource = source
            videoTrack = factory.createVideoTrack("screen", source)
            projection = capturer.mediaProjection
            true
        }.getOrElse {
            Log.w(TAG, "startCapture failed", it)
            false
        }
    }

    // ---------------------------------------------------------------- 连接

    /** 被控端：新建 PeerConnection，把已有的屏幕轨挂上去，然后发 offer */
    fun openPeerAsHost(iceServers: List<PeerConnection.IceServer>): Boolean {
        val factory = this.factory ?: return false
        val track = videoTrack ?: return false
        isHost = true
        closePeer()

        val pc = factory.createPeerConnection(buildConfig(iceServers), observer) ?: return false
        peerConnection = pc
        pc.addTrack(track, listOf("screen"))

        pc.createDataChannel("ctl", DataChannel.Init())?.let { setupChannel(it, audio = false) }

        val audioInit = DataChannel.Init().apply {
            ordered = false
            maxRetransmits = 0
        }
        pc.createDataChannel("audio", audioInit)?.let { setupChannel(it, audio = true) }

        createOffer(pc)
        return true
    }

    /** 控制端：新建 PeerConnection，只收视频 */
    fun openPeerAsGuest(iceServers: List<PeerConnection.IceServer>): Boolean {
        val factory = this.factory ?: return false
        isHost = false
        closePeer()
        val pc = factory.createPeerConnection(buildConfig(iceServers), observer) ?: return false
        peerConnection = pc
        pc.addTransceiver(
            MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
        )
        return true
    }

    /** 关掉本次 PeerConnection，但保留屏幕采集（可以再被连） */
    fun closePeer() {
        pendingEmit?.let { mainHandler.removeCallbacks(it) }
        pendingEmit = null
        manual = false
        runCatching { audioCapture?.stop() }
        audioCapture = null
        runCatching { ctlChannel?.unregisterObserver() }
        runCatching { ctlChannel?.close() }
        runCatching { audioChannel?.unregisterObserver() }
        runCatching { audioChannel?.close() }
        ctlChannel = null
        audioChannel = null
        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null
    }

    // ---------------------------------------------------------------- 信令

    fun handleSignal(payload: JSONObject) {
        val pc = peerConnection ?: return
        when (payload.optString("kind")) {
            "offer" -> {
                val sdp = payload.optString("sdp")
                setRemote(pc, SessionDescription(SessionDescription.Type.OFFER, sdp))
                pc.createAnswer(object : SdpObserver {
                    override fun onCreateSuccess(desc: SessionDescription) {
                        pc.setLocalDescription(SimpleSdpObserver(), desc)
                        listener.onLocalSignal(Proto.answer(desc.description))
                    }

                    override fun onSetSuccess() {}
                    override fun onCreateFailure(error: String?) {
                        Log.w(TAG, "createAnswer failed: $error")
                    }

                    override fun onSetFailure(error: String?) {}
                }, answerConstraints())
            }

            "answer" -> {
                val sdp = payload.optString("sdp")
                setRemote(pc, SessionDescription(SessionDescription.Type.ANSWER, sdp))
            }

            "ice" -> {
                runCatching {
                    pc.addIceCandidate(
                        IceCandidate(
                            payload.optString("mid"),
                            payload.optInt("index"),
                            payload.optString("candidate")
                        )
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------- 手动配对（无服务器）

    /** 被控端：建好连接并生成 offer，等候选收集完后回调 onManualCode */
    fun startManualHost(iceServers: List<PeerConnection.IceServer>): Boolean {
        val factory = this.factory ?: return false
        val track = videoTrack ?: return false
        isHost = true
        closePeer()
        manual = true

        val pc = factory.createPeerConnection(buildConfig(iceServers), observer) ?: return false
        peerConnection = pc
        pc.addTrack(track, listOf("screen"))
        pc.createDataChannel("ctl", DataChannel.Init())?.let { setupChannel(it, audio = false) }
        pc.createDataChannel(
            "audio",
            DataChannel.Init().apply { ordered = false; maxRetransmits = 0 }
        )?.let { setupChannel(it, audio = true) }

        createOffer(pc)
        scheduleManualEmit(pc)
        return true
    }

    /** 控制端：拿对方的 offer 建应答，等候选收集完后回调 onManualCode */
    fun startManualGuest(offerSdp: String, iceServers: List<PeerConnection.IceServer>): Boolean {
        val factory = this.factory ?: return false
        isHost = false
        closePeer()
        manual = true

        val pc = factory.createPeerConnection(buildConfig(iceServers), observer) ?: return false
        peerConnection = pc
        pc.addTransceiver(
            MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
        )
        setRemote(pc, SessionDescription(SessionDescription.Type.OFFER, offerSdp))
        pc.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) {
                pc.setLocalDescription(SimpleSdpObserver(), desc)
                scheduleManualEmit(pc)
            }

            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) {
                Log.w(TAG, "manual createAnswer failed: $error")
            }

            override fun onSetFailure(error: String?) {}
        }, answerConstraints())
        return true
    }

    fun applyRemoteAnswer(answerSdp: String) {
        val pc = peerConnection ?: return
        setRemote(pc, SessionDescription(SessionDescription.Type.ANSWER, answerSdp))
    }

    private fun scheduleManualEmit(pc: PeerConnection) {
        val emit = Runnable {
            pendingEmit = null
            val sdp = pc.localDescription?.description ?: return@Runnable
            listener.onManualCode(sdp)
        }
        pendingEmit = emit
        mainHandler.postDelayed(emit, ICE_TIMEOUT_MS)
    }

    private fun emitManualNow() {
        pendingEmit?.let { mainHandler.removeCallbacks(it) }
        pendingEmit = null
        val sdp = peerConnection?.localDescription?.description ?: return
        listener.onManualCode(sdp)
    }

    // ---------------------------------------------------------------- 数据

    fun sendControl(payload: JSONObject) {
        val channel = ctlChannel ?: return
        if (channel.state() != DataChannel.State.OPEN) return
        runCatching {
            channel.send(DataChannel.Buffer(ByteBuffer.wrap(payload.toString().toByteArray()), false))
        }
    }

    fun setAudioMuted(muted: Boolean) {
        audioPlayer.setMuted(muted)
    }

    // ---------------------------------------------------------------- 内部

    private fun ensureFactory() {
        if (factory != null) return
        val encoder = DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
        val decoder = DefaultVideoDecoderFactory(eglBase.eglBaseContext)
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoder)
            .setVideoDecoderFactory(decoder)
            .createPeerConnectionFactory()
    }

    private fun buildConfig(iceServers: List<PeerConnection.IceServer>): PeerConnection.RTCConfiguration =
        PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
        }

    private val observer = object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
            listener.onLocalSignal(Proto.ice(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp))
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
            listener.onPeerState(state?.name ?: "")
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
            if (manual && state == PeerConnection.IceGatheringState.COMPLETE) emitManualNow()
        }
        override fun onAddStream(stream: org.webrtc.MediaStream?) {}
        override fun onRemoveStream(stream: org.webrtc.MediaStream?) {}
        override fun onDataChannel(channel: DataChannel) {
            setupChannel(channel, audio = channel.label() == "audio")
        }

        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: org.webrtc.RtpReceiver?, streams: Array<out org.webrtc.MediaStream>?) {}

        override fun onTrack(transceiver: RtpTransceiver?) {
            val track = transceiver?.receiver?.track()
            if (track is VideoTrack) listener.onRemoteTrack(track)
        }
    }

    private fun setupChannel(channel: DataChannel, audio: Boolean) {
        if (audio) audioChannel = channel else ctlChannel = channel
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}

            override fun onStateChange() {
                if (channel.state() != DataChannel.State.OPEN) return
                if (audio) {
                    if (isHost) startAudioCapture()
                } else {
                    listener.onPeerState("CONTROL_OPEN")
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                if (audio) {
                    if (!isHost) audioPlayer.write(bytes, bytes.size)
                    return
                }
                val obj = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull() ?: return
                listener.onControl(obj)
            }
        })
    }

    private fun startAudioCapture() {
        if (audioCapture != null) return
        val mediaProjection = projection
        if (mediaProjection == null) {
            listener.onPeerState("AUDIO_UNAVAILABLE")
            return
        }
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            listener.onPeerState("AUDIO_DENIED")
            return
        }
        val capture = AudioCapture(mediaProjection) { data, length ->
            val channel = audioChannel
            if (channel != null && channel.state() == DataChannel.State.OPEN) {
                runCatching {
                    channel.send(DataChannel.Buffer(ByteBuffer.wrap(data, 0, length), true))
                }
            }
        }
        if (capture.start()) {
            audioCapture = capture
            listener.onPeerState("AUDIO_ON")
        } else {
            listener.onPeerState("AUDIO_UNAVAILABLE")
        }
    }

    private fun createOffer(pc: PeerConnection) {
        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) {
                pc.setLocalDescription(SimpleSdpObserver(), desc)
                listener.onLocalSignal(Proto.offer(desc.description))
            }

            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) {
                Log.w(TAG, "createOffer failed: $error")
            }

            override fun onSetFailure(error: String?) {}
        }, offerConstraints())
    }

    /** 设置远端描述，成功后兜底扫一遍接收轨（部分版本不会回调 onTrack） */
    private fun setRemote(pc: PeerConnection, desc: SessionDescription) {
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {}
            override fun onSetSuccess() {
                scanForRemoteTrack(pc)
            }

            override fun onCreateFailure(error: String?) {}
            override fun onSetFailure(error: String?) {}
        }, desc)
    }

    private fun scanForRemoteTrack(pc: PeerConnection) {
        runCatching {
            for (transceiver in pc.transceivers) {
                val track = transceiver.receiver?.track()
                if (track is VideoTrack) {
                    listener.onRemoteTrack(track)
                    return
                }
            }
        }
    }

    private fun offerConstraints() = MediaConstraints().apply {
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
    }

    private fun answerConstraints() = MediaConstraints().apply {
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
    }

    private class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        closePeer()
        audioPlayer.release()
        runCatching { screenCapturer?.stopCapture() }
        runCatching { screenCapturer?.dispose() }
        runCatching { surfaceHelper?.dispose() }
        runCatching { videoSource?.dispose() }
        runCatching { videoTrack?.dispose() }
        runCatching { factory?.dispose() }
        runCatching { eglBase.release() }
        screenCapturer = null
        surfaceHelper = null
        videoSource = null
        videoTrack = null
        factory = null
        projection = null
    }

    private companion object {
        const val TAG = "WebRtcEngine"

        /** 候选收集最长等这么久，超时就把已有的 SDP 先给出去 */
        const val ICE_TIMEOUT_MS = 8000L
    }
}
