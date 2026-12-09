package com.weenas.castbay.service

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.audio.AudioDeviceModule
import org.webrtc.audio.JavaAudioDeviceModule
import org.webrtc.DataChannel
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaStream
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.util.concurrent.TimeUnit
import com.weenas.castbay.util.Log

/**
 * Receives one desktop-browser screen share. The Cloudflare Durable Object only forwards SDP and
 * ICE; encoded screen and audio tracks travel over WebRTC directly between the browser and TV.
 */
class BrowserCastReceiver(
    context: Context,
    private val canStart: () -> Boolean,
    private val onStarted: (VideoTrack) -> Unit,
    private val onStopped: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onSignalingReady: () -> Unit,
    private val onPairingCode: (String?) -> Unit,
    private val onVideoSizeChanged: (Int, Int) -> Unit,
    private val onApprovalRequested: (Boolean) -> Unit
) {
    private val appContext = context.applicationContext
    private val remoteCastBase = appContext.getString(com.weenas.castbay.R.string.remote_cast_url).trimEnd('/')
    private val remoteCastWsBase = remoteCastBase
        .replaceFirst(Regex("^https:"), "wss:")
        .replaceFirst(Regex("^http:"), "ws:")
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val _pairingCode = MutableStateFlow<String?>(null)
    val pairingCode: StateFlow<String?> = _pairingCode
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile private var activeCall: okhttp3.Call? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var peer: PeerConnection? = null
    @Volatile private var videoTrack: VideoTrack? = null
    @Volatile private var sink: VideoSink? = null
    @Volatile private var remoteScreenRotation = 0
    @Volatile private var lastVideoSize = 0 to 0
    private val trackSink = VideoSink { frame ->
        val currentSink = sink ?: return@VideoSink
        val rotation = normalizedRotation(frame.rotation + effectiveScreenRotation(frame))
        val width = if (rotation % 180 == 0) frame.buffer.width else frame.buffer.height
        val height = if (rotation % 180 == 0) frame.buffer.height else frame.buffer.width
        if (lastVideoSize != (width to height)) {
            lastVideoSize = width to height
            Log.i(TAG, "Browser video geometry: buffer=${frame.buffer.width}x${frame.buffer.height}, frameRotation=${frame.rotation}, screenRotation=${remoteScreenRotation}, rendered=${width}x${height}")
            mainHandler.post { onVideoSizeChanged(width, height) }
        }
        if (rotation == frame.rotation) {
            currentSink.onFrame(frame)
        } else {
            frame.retain()
            val rotatedFrame = org.webrtc.VideoFrame(frame.buffer, rotation, frame.timestampNs)
            try { currentSink.onFrame(rotatedFrame) } finally { rotatedFrame.release() }
        }
    }
    @Volatile private var webRtcPlaybackStats: PlaybackStats? = null
    @Volatile private var previousVideoBytesReceived: Long? = null
    @Volatile private var previousVideoBytesAtMs: Long = 0L
    @Volatile private var closed = false
    private var remoteDescriptionReady = false
    private val pendingCandidates = mutableListOf<IceCandidate>()
    private val lock = Any()
    private val keepalive = object : Runnable {
        override fun run() {
            val activeSocket = socket
            if (closed || activeSocket == null || activeSocket !== socket) return
            if (!activeSocket.send(KEEPALIVE_MESSAGE)) {
                Log.w(TAG, "Could not send browser-cast signaling keepalive")
            }
            mainHandler.postDelayed(this, KEEPALIVE_INTERVAL_MS)
        }
    }
    private var reconnectAttempt = 0
    private val reconnectSignaling = Runnable {
        if (!closed) {
            Log.i(TAG, "Restarting browser-cast signaling with a new pairing code")
            endSession()
            socket?.cancel()
            socket = null
            start()
        }
    }
    private val restartAfterReject = Runnable {
        if (!closed) {
            Log.i(TAG, "Rotating browser-cast pairing code after rejection")
            socket?.close(1000, "rejected")
            socket = null
            start()
        }
    }
    private val approvalGate = BrowserCastApprovalGate(
        scheduleTimeout = { delayMs, action ->
            val runnable = Runnable { action() }
            mainHandler.postDelayed(runnable, delayMs)
            val cancel: () -> Unit = { mainHandler.removeCallbacks(runnable) }
            cancel
        },
        sendSignal = { type ->
            val sent = send(JSONObject().put("type", type))
            Log.i(TAG, "Sent browser-cast approval signal type=$type, sent=$sent")
        },
        onPendingChanged = { pending ->
            mainHandler.post { if (!closed) onApprovalRequested(pending) }
        },
        onRejected = {
            mainHandler.removeCallbacks(restartAfterReject)
            mainHandler.postDelayed(restartAfterReject, REJECT_RESTART_DELAY_MS)
        }
    )
    private var factory: PeerConnectionFactory? = null
    private var audioDeviceModule: AudioDeviceModule? = null
    private var eglBase: EglBase? = null

    fun start() {
        closed = false
        activeCall?.cancel()
        activeCall = null
        mainHandler.removeCallbacks(reconnectSignaling)
        mainHandler.removeCallbacks(restartAfterReject)
        remoteScreenRotation = 0
        lastVideoSize = 0 to 0
        webRtcPlaybackStats = null
        previousVideoBytesReceived = null
        previousVideoBytesAtMs = 0L
        _pairingCode.value = null
        onPairingCode(null)
        Log.i(TAG, "Registering browser-cast pairing")
        val request = Request.Builder()
            .url("$remoteCastBase/api/remote-cast/pairing")
            .post("{}".toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(request).also { activeCall = it }.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                if (activeCall === call) activeCall = null
                if (closed || call.isCanceled()) return
                Log.w(TAG, "Could not register browser-cast pairing: ${e.javaClass.simpleName}: ${e.message}")
                postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_signal_failed))
                scheduleSignalingReconnect()
            }

            override fun onResponse(call: okhttp3.Call, response: Response) {
                if (activeCall === call) activeCall = null
                response.use {
                    if (closed || call.isCanceled()) return
                    val payload = if (it.isSuccessful) runCatching { JSONObject(it.body?.string().orEmpty()) }.getOrNull() else null
                    val code = payload?.optString("code")?.takeIf { value -> value.matches(Regex("\\d{6}")) }
                    val token = payload?.optString("receiverToken")?.takeIf { value -> value.matches(Regex("[a-f0-9]{64}")) }
                    if (code == null || token == null) {
                        Log.w(TAG, "Browser-cast pairing registration failed with HTTP ${it.code}")
                        postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_signal_failed))
                        scheduleSignalingReconnect()
                        return
                    }
                    _pairingCode.value = code
                    onPairingCode(code)
                    Log.i(TAG, "Browser-cast pairing registered successfully")
                    connectSignaling(code, token)
                }
            }
        })
    }

    private fun connectSignaling(code: String, token: String) {
        if (closed) return
        val request = Request.Builder()
            .url("$remoteCastWsBase/api/remote-cast/socket?code=$code&role=receiver&token=$token&approval=1")
            .build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== socket || closed) return
                reconnectAttempt = 0
                mainHandler.removeCallbacks(keepalive)
                mainHandler.postDelayed(keepalive, KEEPALIVE_INTERVAL_MS)
                Log.i(TAG, "Browser-cast signaling connected; pairing code is active")
                postSignalingReady()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== socket || closed) return
                handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== socket || closed) return
                mainHandler.removeCallbacks(keepalive)
                Log.w(TAG, "Browser-cast signaling failed: ${t.javaClass.simpleName}: ${t.message}; http=${response?.code}")
                postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_signal_failed))
                scheduleSignalingReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== socket || closed) return
                mainHandler.removeCallbacks(keepalive)
                postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_signal_failed))
                scheduleSignalingReconnect()
            }
        })
    }

    fun setVideoSink(value: VideoSink?) {
        synchronized(lock) {
            val previous = sink
            sink = value
            videoTrack?.let { track ->
                if (previous != null) track.removeSink(trackSink)
                if (value != null) track.addSink(trackSink)
            }
        }
    }

    private fun effectiveScreenRotation(frame: org.webrtc.VideoFrame): Int {
        // Some mobile browsers keep encoded frames in portrait-native dimensions after the
        // display rotates instead of carrying orientation in the WebRTC video frame.
        return if (frame.rotation % 180 == 0 && frame.buffer.height > frame.buffer.width && remoteScreenRotation % 180 != 0) {
            remoteScreenRotation
        } else if (frame.rotation == 0 && remoteScreenRotation == 180) {
            180
        } else 0
    }

    private fun normalizedRotation(rotation: Int) = ((rotation % 360) + 360) % 360

    fun attachRenderer(renderer: SurfaceViewRenderer) {
        val context = eglBase?.eglBaseContext ?: return
        renderer.init(context, null)
        // Fixed-size Surface scaling derives a landscape buffer from the TV layout even when
        // a phone sends portrait frames (for example 496x1080 -> 496x279 on a 16:9 TV).
        // Keep the Surface at its layout size and let WebRTC's renderer apply FIT scaling.
        renderer.setEnableHardwareScaler(false)
        renderer.setScalingType(org.webrtc.RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        setVideoSink(renderer)
    }

    fun detachRenderer(renderer: SurfaceViewRenderer) {
        if (sink === renderer) setVideoSink(null)
        renderer.release()
    }

    /** WebRTC exposes its decoder and receive pipeline separately from CastBay's AirPlay renderer. */
    fun playbackStats(): PlaybackStats? {
        val connection = peer ?: return webRtcPlaybackStats
        connection.getStats { report ->
            if (peer !== connection) return@getStats
            val stats = report.statsMap.values
            val video = stats.firstOrNull {
                it.type == "inbound-rtp" &&
                    (it.getString("kind") == "video" || it.getString("mediaType") == "video")
            } ?: return@getStats
            val codec = stats.firstOrNull { it.id == video.getString("codecId") }
            val audio = stats.firstOrNull {
                it.type == "inbound-rtp" &&
                    (it.getString("kind") == "audio" || it.getString("mediaType") == "audio")
            }
            val audioCodec = audio?.let { inbound -> stats.firstOrNull { it.id == inbound.getString("codecId") } }
            val now = android.os.SystemClock.elapsedRealtime()
            val bytes = video.getLong("bytesReceived")
            val previousBytes = previousVideoBytesReceived
            val previousAt = previousVideoBytesAtMs
            val bitrate = if (bytes != null && previousBytes != null && now > previousAt) {
                ((bytes - previousBytes).coerceAtLeast(0L) * 8_000L / (now - previousAt)).takeIf { it > 0 }
            } else null
            if (bytes != null) {
                previousVideoBytesReceived = bytes
                previousVideoBytesAtMs = now
            }
            val candidatePair = stats.firstOrNull {
                it.type == "candidate-pair" && it.getString("state") == "succeeded" &&
                    (it.getBoolean("selected") == true || it.getBoolean("nominated") == true)
            }
            val extra = buildList {
                candidatePair?.getDouble("currentRoundTripTime")?.let { add("RTT" to "${(it * 1000).toInt()} ms") }
                video.getLong("packetsLost")?.let { add("Lost packets" to it.coerceAtLeast(0L).toString()) }
                audio?.getLong("packetsReceived")?.let { add("Audio packets" to it.toString()) }
            }
            val decoder = video.getString("decoderImplementation")
            webRtcPlaybackStats = PlaybackStats(
                source = "Browser screen mirroring · WebRTC",
                video = VideoStats(
                    codec = StatsFormat.codecName(codec?.getString("mimeType")),
                    width = video.getLong("frameWidth")?.toInt() ?: 0,
                    height = video.getLong("frameHeight")?.toInt() ?: 0,
                    fps = video.getDouble("framesPerSecond"),
                    bitrateBps = bitrate,
                    decoder = decoder,
                    droppedFrames = video.getLong("framesDropped") ?: 0L
                ),
                audio = audio?.let {
                    AudioStats(
                        codec = StatsFormat.codecName(audioCodec?.getString("mimeType")),
                        decoder = it.getString("decoderImplementation")
                    )
                },
                extra = extra
            )
        }
        return webRtcPlaybackStats
    }

    fun endSession() {
        send(JSONObject().put("type", "leave").put("reason", "receiver-ended"))
        remoteScreenRotation = 0
        lastVideoSize = 0 to 0
        webRtcPlaybackStats = null
        previousVideoBytesReceived = null
        previousVideoBytesAtMs = 0L
        synchronized(lock) { releasePeerLocked() }
        if (!closed) postStopped()
    }

    fun answerApproval(allow: Boolean) {
        approvalGate.answer(allow)
    }

    fun stop() {
        closed = true
        activeCall?.cancel()
        activeCall = null
        mainHandler.removeCallbacks(reconnectSignaling)
        mainHandler.removeCallbacks(restartAfterReject)
        mainHandler.removeCallbacks(keepalive)
        approvalGate.reset()
        _pairingCode.value = null
        onPairingCode(null)
        socket?.close(1000, "receiver stopped")
        socket = null
        synchronized(lock) { releasePeerLocked() }
        audioDeviceModule?.release()
        audioDeviceModule = null
        factory?.dispose()
        factory = null
        eglBase?.release()
        eglBase = null
        client.dispatcher.executorService.execute { client.connectionPool.evictAll() }
    }

    private fun releasePeerLocked() {
        videoTrack?.let { track ->
            if (sink != null) track.removeSink(trackSink)
            track.setEnabled(false)
        }
        videoTrack = null
        remoteDescriptionReady = false
        peer?.close()
        peer?.dispose()
        peer = null
        pendingCandidates.clear()
    }

    private fun handleMessage(raw: String) {
        if (raw.length > MAX_SIGNALING_MESSAGE_CHARS) {
            Log.w(TAG, "Ignoring oversized signaling message (${raw.length} chars)")
            return
        }
        val message = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (message.optString("type")) {
            "joined" -> Log.d(TAG, "Browser-cast receiver joined signaling room")
            "keepalive" -> Unit
            "peer-joined" -> {
                Log.i(TAG, "A browser requested to cast to this TV")
                approvalGate.onPeerJoined(canStart())
            }
            "offer" -> {
                if (approvalGate.isPending()) {
                    Log.w(TAG, "Ignoring browser-cast offer before user approval")
                    return
                }
                val sdp = message.optString("sdp").takeIf(String::isNotBlank) ?: return
                Log.i(TAG, "Received browser-cast offer (${sdp.length} chars)")
                if (!canStart()) {
                    send(JSONObject().put("type", "leave").put("reason", "busy"))
                    postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_busy))
                    return
                }
                acceptOffer(sdp)
            }
            "candidate" -> {
                val candidate = message.optString("candidate").takeIf(String::isNotBlank) ?: return
                val ice = IceCandidate(
                    message.optString("sdpMid").takeIf { it != "null" },
                    message.optInt("sdpMLineIndex", 0), candidate
                )
                val (connection, queued) = synchronized(lock) {
                    val current = peer
                    if (current == null || !remoteDescriptionReady) {
                        if (pendingCandidates.size < MAX_PENDING_CANDIDATES) pendingCandidates += ice
                        current to true
                    } else current to false
                }
                if (queued) {
                    Log.d(TAG, "Queued remote ICE candidate; pending=${synchronized(lock) { pendingCandidates.size }}")
                } else {
                    // PeerConnection calls may wait for WebRTC's signaling thread. Never invoke
                    // them while holding this lock: setRemoteDescription's callback needs it too.
                    Log.d(TAG, "Applied remote ICE candidate: ${connection?.addIceCandidate(ice)}")
                }
            }
            "peer-left" -> {
                val hadPeer = synchronized(lock) { peer != null }
                approvalGate.onPeerLeft()
                endSession()
                if (hadPeer && !closed) {
                    mainHandler.removeCallbacks(restartAfterReject)
                    mainHandler.postDelayed(restartAfterReject, REJECT_RESTART_DELAY_MS)
                }
            }
            "expired" -> {
                endSession()
                stop()
                start()
            }
        }
    }

    private fun acceptOffer(sdp: String) {
        val connection = synchronized(lock) { peer ?: createPeerLocked() ?: return }
        synchronized(lock) { remoteDescriptionReady = false }
        Log.i(TAG, "Applying offer: audio=${Regex("(?m)^m=audio ").findAll(sdp).count()}, video=${Regex("(?m)^m=video ").findAll(sdp).count()}, candidates=${Regex("(?m)^a=candidate:").findAll(sdp).count()}")
        Log.i(TAG, "Calling setRemoteDescription; signaling=${connection.signalingState()}, ice=${connection.iceConnectionState()}")
        mainHandler.postDelayed({
            if (peer === connection && connection.connectionState() != PeerConnection.PeerConnectionState.CONNECTED) {
                Log.w(TAG, "Negotiation still pending after 15s; signaling=${connection.signalingState()}, ice=${connection.iceConnectionState()}, remoteDescription=${connection.remoteDescription?.type}")
            }
        }, 15_000L)
        connection.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() {
                Log.i(TAG, "Remote offer applied; signaling=${connection.signalingState()}")
                Log.d(TAG, "Taking ICE queue lock after remote offer")
                val queuedCandidates = synchronized(lock) {
                    remoteDescriptionReady = true
                    pendingCandidates.toList().also { pendingCandidates.clear() }
                }
                Log.i(TAG, "Remote ICE queue drained; queued=${queuedCandidates.size}")
                queuedCandidates.forEach { candidate ->
                    Log.i(TAG, "Applied queued remote ICE candidate: ${connection.addIceCandidate(candidate)}")
                }
                if (peer !== connection) {
                    Log.w(TAG, "Skipping answer creation because the peer connection was replaced")
                    return
                }
                Log.i(TAG, "Requesting WebRTC answer; signaling=${connection.signalingState()}, thread=${Thread.currentThread().name}")
                try {
                    connection.createAnswer(object : SdpObserver {
                        override fun onCreateSuccess(answer: SessionDescription) {
                            Log.i(TAG, "Created answer (${answer.description.length} chars)")
                            connection.setLocalDescription(object : SdpObserver {
                                override fun onSetSuccess() {
                                    val sent = send(JSONObject().put("type", "answer").put("sdp", answer.description))
                                    Log.i(TAG, "Local answer applied; signalingSend=$sent")
                                }
                                override fun onCreateSuccess(description: SessionDescription) = Unit
                                override fun onCreateFailure(error: String) { Log.e(TAG, "Setting local answer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
                                override fun onSetFailure(error: String) { Log.e(TAG, "Setting local answer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
                            }, answer)
                        }
                        override fun onCreateFailure(error: String) { Log.e(TAG, "Creating answer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
                        override fun onSetSuccess() = Unit
                        override fun onSetFailure(error: String) { Log.e(TAG, "Creating answer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
                    }, MediaConstraints())
                    Log.i(TAG, "WebRTC answer request returned; signaling=${connection.signalingState()}")
                } catch (error: Exception) {
                    Log.e(TAG, "Requesting WebRTC answer threw ${error.javaClass.simpleName}: ${error.message}", error)
                    postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed))
                }
            }
            override fun onCreateSuccess(description: SessionDescription) = Unit
            override fun onCreateFailure(error: String) { Log.e(TAG, "Applying remote offer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
            override fun onSetFailure(error: String) { Log.e(TAG, "Applying remote offer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun createPeerLocked(): PeerConnection? {
        val peerFactory = factory ?: runCatching {
            if (!factoryInitialized) synchronized(FACTORY_LOCK) {
                if (!factoryInitialized) {
                    PeerConnectionFactory.initialize(
                        PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions()
                    )
                    factoryInitialized = true
                }
            }
            eglBase = EglBase.create()
            val module = JavaAudioDeviceModule.builder(appContext).createAudioDeviceModule()
            audioDeviceModule = module
            PeerConnectionFactory.builder()
                .setAudioDeviceModule(module)
                .setVideoDecoderFactory(org.webrtc.DefaultVideoDecoderFactory(eglBase!!.eglBaseContext))
                .createPeerConnectionFactory()
        }.onFailure { error ->
            Log.e(TAG, "Could not initialize WebRTC", error)
            postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed))
        }.getOrNull()?.also { factory = it } ?: return null

        // STUN provides server-reflexive candidates so a browser outside the TV's LAN can try
        // a direct WebRTC path. Signaling is relayed by cast.weenas.com; media is not.
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer()
        )
        val config = PeerConnection.RTCConfiguration(iceServers)
            .apply { sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN }
        return peerFactory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) {
                Log.i(TAG, "Signaling state: $state")
            }
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                Log.i(TAG, "ICE connection state: $state")
                if (state == PeerConnection.IceConnectionState.FAILED) {
                    postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_direct_failed))
                    endSession()
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                Log.i(TAG, "ICE gathering state: $state")
            }
            override fun onIceCandidate(candidate: IceCandidate) {
                val sent = send(JSONObject().put("type", "candidate").put("candidate", candidate.sdp)
                    .put("sdpMid", candidate.sdpMid).put("sdpMLineIndex", candidate.sdpMLineIndex))
                Log.d(TAG, "Sent local ICE candidate; signalingSend=$sent")
            }
            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit
            override fun onAddStream(stream: MediaStream) = Unit
            override fun onRemoveStream(stream: MediaStream) = Unit
            override fun onDataChannel(channel: DataChannel) {
                if (channel.label() != SCREEN_METADATA_CHANNEL) return
                Log.i(TAG, "Screen orientation data channel opened")
                channel.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(previousAmount: Long) = Unit
                    override fun onStateChange() = Unit
                    override fun onMessage(buffer: DataChannel.Buffer) {
                        if (buffer.binary || buffer.data.remaining() > 256) return
                        val text = Charsets.UTF_8.decode(buffer.data.duplicate()).toString()
                        val angle = runCatching { JSONObject(text).optInt("angle", -1) }.getOrDefault(-1)
                        if (angle !in listOf(0, 90, 180, 270)) return
                        if (remoteScreenRotation != angle) {
                            remoteScreenRotation = angle
                            lastVideoSize = 0 to 0
                            Log.i(TAG, "Browser reported screen orientation: ${angle}deg")
                        }
                    }
                })
            }
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<MediaStream>) {
                (receiver.track() as? AudioTrack)?.setEnabled(true)
            }
            override fun onTrack(transceiver: org.webrtc.RtpTransceiver) {
                when (val track = transceiver.receiver.track()) {
                    is VideoTrack -> {
                        Log.i(TAG, "Received video track: id=${track.id()}, enabled=${track.enabled()}")
                        videoTrack?.let { old -> if (sink != null) old.removeSink(trackSink); old.setEnabled(false) }
                        videoTrack = track.apply { setEnabled(true); if (sink != null) addSink(trackSink) }
                        postStarted(track)
                    }
                    is AudioTrack -> { Log.i(TAG, "Received audio track: id=${track.id()}"); track.setEnabled(true) }
                }
            }
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
                Log.i(TAG, "Peer connection state: $state")
                if (state == PeerConnection.PeerConnectionState.CONNECTED) {
                    peer?.setAudioPlayout(true)
                    peer?.setAudioRecording(false)
                    send(JSONObject().put("type", "connected"))
                }
                if (state == PeerConnection.PeerConnectionState.FAILED) {
                    postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_direct_failed))
                    endSession()
                } else if (state == PeerConnection.PeerConnectionState.CLOSED) {
                    postStopped()
                }
            }
        })?.also {
            peer = it
            remoteDescriptionReady = false
        } ?: run {
            postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed))
            null
        }
    }

    private fun send(message: JSONObject): Boolean {
        return socket?.send(message.toString()) == true
    }

    private fun org.webrtc.RTCStats.getString(key: String): String? = getMembers()[key] as? String
    private fun org.webrtc.RTCStats.getLong(key: String): Long? = (getMembers()[key] as? Number)?.toLong()
    private fun org.webrtc.RTCStats.getDouble(key: String): Double? = (getMembers()[key] as? Number)?.toDouble()
    private fun org.webrtc.RTCStats.getBoolean(key: String): Boolean? = getMembers()[key] as? Boolean

    private fun scheduleSignalingReconnect() {
        val delayMs = (1_000L shl reconnectAttempt.coerceAtMost(5)).coerceAtMost(30_000L)
        reconnectAttempt++
        mainHandler.removeCallbacks(reconnectSignaling)
        mainHandler.postDelayed(reconnectSignaling, delayMs)
    }

    private fun postStarted(track: VideoTrack) = mainHandler.post { onStarted(track) }
    private fun postStopped() = mainHandler.post { if (!closed) onStopped() }
    private fun postFailure(message: String) = mainHandler.post { if (!closed) onFailure(message) }
    private fun postSignalingReady() = mainHandler.post { if (!closed) onSignalingReady() }

    companion object {
        private const val TAG = "BrowserCast"
        const val SCREEN_METADATA_CHANNEL = "castbay-screen-metadata"
        private const val KEEPALIVE_INTERVAL_MS = 25_000L
        private const val REJECT_RESTART_DELAY_MS = 250L
        private const val MAX_SIGNALING_MESSAGE_CHARS = 65_536
        private const val MAX_PENDING_CANDIDATES = 64
        private val KEEPALIVE_MESSAGE = JSONObject().put("type", "keepalive").toString()
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val FACTORY_LOCK = Any()
        @Volatile private var factoryInitialized = false
    }
}
