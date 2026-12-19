package com.jayveerraj.walkietalkie.call

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import com.jayveerraj.walkietalkie.net.Packets
import com.jayveerraj.walkietalkie.net.Radio
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraEnumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SoftwareVideoDecoderFactory
import org.webrtc.SoftwareVideoEncoderFactory
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

data class CallMember(val id: Long, val name: String, val feed: VideoFeed?, val cameraOn: Boolean, val connected: Boolean)

data class CallState(
    val active: Boolean = false,
    val members: List<CallMember> = emptyList(),
    /** This phone's camera, when it has one in the call. */
    val local: VideoFeed? = null,
    val mirror: Boolean = true,
    val micOn: Boolean = true,
    val cameraOn: Boolean = false,
    val speakerOn: Boolean = true,
)

/**
 * A video picture the screen can show. The call hands frames to it, and the screen attaches and
 * detaches its view, so ending the call can never touch a view that is gone, or the reverse.
 */
class VideoFeed : VideoSink {
    @Volatile private var target: VideoSink? = null

    fun attach(sink: VideoSink) {
        target = sink
    }

    fun detach(sink: VideoSink) {
        if (target === sink) target = null
    }

    override fun onFrame(frame: VideoFrame) {
        target?.onFrame(frame)
    }
}

/**
 * A group call with everyone on this channel who joined it, over WebRTC: every two phones are
 * connected directly (the one with the lower ID calls the other), with echo cancellation, and
 * video that gets smaller as more people join. All work runs on one thread, in order.
 */
class CallManager(
    private val context: Context,
    private val radio: Radio,
    private val room: Int,
    private val egl: EglBase?,
    private val wantVideo: Boolean,
    private val someone: String,
    private val onState: (CallState) -> Unit,
    private val onFailed: () -> Unit,
) {
    private class Link(val peer: Long, val offerer: Boolean, val createdAt: Long) {
        lateinit var pc: PeerConnection
        val feed = VideoFeed()
        var remoteVideo: VideoTrack? = null
        var connected = false
        var failed = false
        var downSince = createdAt
        var pendingKind = 0
        var sent = false
        var bitrate = 0
    }

    private val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "call").apply { isDaemon = true } }
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val links = HashMap<Long, Link>()
    private val localFeed = VideoFeed()
    private var factory: PeerConnectionFactory? = null
    private var audioModule: JavaAudioDeviceModule? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var capturer: CameraVideoCapturer? = null
    private var textures: SurfaceTextureHelper? = null
    private var capturing = false
    private var micOn = true
    private var cameraOn = false
    private var speakerOn = true
    private var frontCamera = true
    private var foreground = true
    private var stopped = false
    private var previousMode = AudioManager.MODE_NORMAL

    fun start() = post {
        try {
            setUp()
        } catch (e: RuntimeException) {
            onFailed()
        } catch (e: LinkageError) {
            // WebRTC's native library couldn't be loaded on this phone.
            onFailed()
        }
    }

    fun stop() {
        post(::tearDown)
        executor.shutdown()
    }

    fun peersChanged() = post(::reconcile)

    fun onSignal(sender: Long, kind: Int, payload: String) = post { handleSignal(sender, kind, payload) }

    fun toggleMic() = post {
        micOn = !micOn
        audioTrack?.setEnabled(micOn)
        publish()
    }

    fun toggleCamera() = post {
        if (videoTrack == null) return@post
        cameraOn = !cameraOn
        updateVideo()
    }

    fun switchCamera() = post {
        capturer?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) = post {
                frontCamera = isFrontCamera
                publish()
            }

            override fun onCameraSwitchError(error: String?) = Unit
        })
    }

    fun toggleSpeaker() = post {
        speakerOn = !speakerOn
        setSpeaker(speakerOn)
        publish()
    }

    /** The camera is only used while the app is on screen; in the background the call goes on with sound. */
    fun setForeground(value: Boolean) = post {
        foreground = value
        updateVideo()
    }

    // ---- Set-up and tear-down ----

    private fun setUp() {
        initialize(context)
        val module = JavaAudioDeviceModule.builder(context)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
        audioModule = module
        val options = PeerConnectionFactory.Options().apply {
            // Only the Wi-Fi or hotspot: mobile data and VPNs can't reach the other phones directly.
            networkIgnoreMask = PeerConnectionFactory.Options.ADAPTER_TYPE_CELLULAR or
                PeerConnectionFactory.Options.ADAPTER_TYPE_VPN or
                PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK
        }
        val builder = PeerConnectionFactory.builder().setOptions(options).setAudioDeviceModule(module)
        if (egl != null) {
            builder.setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
        } else {
            builder.setVideoEncoderFactory(SoftwareVideoEncoderFactory()).setVideoDecoderFactory(SoftwareVideoDecoderFactory())
        }
        val created = builder.createPeerConnectionFactory()
        factory = created
        val source = created.createAudioSource(MediaConstraints())
        audioSource = source
        audioTrack = created.createAudioTrack("audio", source)
        if (wantVideo && egl != null) openCamera(created, egl)
        previousMode = audio.mode
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        setSpeaker(speakerOn)
        updateVideo()
        executor.scheduleWithFixedDelay({ post(::reconcile) }, 0, RECONCILE_MS, TimeUnit.MILLISECONDS)
    }

    private fun openCamera(created: PeerConnectionFactory, egl: EglBase) {
        try {
            val enumerator: CameraEnumerator = if (Camera2Enumerator.isSupported(context)) Camera2Enumerator(context) else Camera1Enumerator(true)
            val names = enumerator.deviceNames
            val name = names.firstOrNull { enumerator.isFrontFacing(it) } ?: names.firstOrNull() ?: return
            val camera = enumerator.createCapturer(name, null) ?: return
            val helper = SurfaceTextureHelper.create("camera", egl.eglBaseContext)
            val source = created.createVideoSource(false)
            camera.initialize(helper, context, source.capturerObserver)
            val track = created.createVideoTrack("video", source)
            track.addSink(localFeed)
            capturer = camera
            textures = helper
            videoSource = source
            videoTrack = track
            frontCamera = enumerator.isFrontFacing(name)
            cameraOn = true
        } catch (e: RuntimeException) {
            // No usable camera: the call goes on with sound only.
        }
    }

    private fun tearDown() {
        stopped = true
        links.keys.toList().forEach { close(it, hangUp = true) }
        radio.setFlags(0)
        if (capturing) runCatching { capturer?.stopCapture() }
        capturing = false
        runCatching {
            capturer?.dispose()
            videoTrack?.removeSink(localFeed)
            videoTrack?.dispose()
            videoSource?.dispose()
            textures?.dispose()
            audioTrack?.dispose()
            audioSource?.dispose()
            factory?.dispose()
            audioModule?.release()
        }
        setSpeaker(false)
        audio.mode = previousMode
        onState(CallState())
    }

    // ---- Connections ----

    /** Connects to everyone in the call on this channel, and drops connections nobody needs any more. */
    private fun reconcile() {
        if (stopped) return
        val now = now()
        val inCall = radio.peers().filter { it.room == room && it.inCall }.map { it.id }.sorted().take(MAX_PEERS).toSet()
        val gone = links.values.filter {
            (it.peer !in inCall && now - it.createdAt > JOIN_GRACE_MS) || it.failed || (!it.connected && now - it.downSince > CONNECT_TIMEOUT_MS)
        }
        gone.forEach { close(it.peer, hangUp = false) }
        for (peer in inCall) if (peer !in links && radio.id < peer) offer(peer)
        applyBitrate()
        publish()
    }

    private fun createLink(peer: Long, offerer: Boolean): Link? {
        val created = factory ?: return null
        val link = Link(peer, offerer, now())
        val config = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            keyType = PeerConnection.KeyType.ECDSA
        }
        link.pc = created.createPeerConnection(config, observer(link)) ?: return null
        links[peer] = link
        return link
    }

    private fun offer(peer: Long) {
        val link = createLink(peer, offerer = true) ?: return
        val pc = link.pc
        audioTrack?.let { pc.addTrack(it, listOf(STREAM)) }
        val video = videoTrack
        if (video != null) {
            pc.addTrack(video, listOf(STREAM))
        } else {
            // No camera here, but the others' video is still wanted.
            pc.addTransceiver(
                MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY),
            )
        }
        pc.createOffer(created(link) { offer ->
            pc.setLocalDescription(done(link) { awaitGathering(link, Packets.SIGNAL_OFFER) }, offer)
        }, MediaConstraints())
    }

    private fun handleSignal(sender: Long, kind: Int, payload: String) {
        if (stopped) return
        when (kind) {
            Packets.SIGNAL_OFFER -> {
                if (sender !in links && links.size >= MAX_PEERS) return
                close(sender, hangUp = false)
                val link = createLink(sender, offerer = false) ?: return
                val pc = link.pc
                pc.setRemoteDescription(done(link) {
                    // Reuses the offered audio and video slots for sending too.
                    audioTrack?.let { pc.addTrack(it, listOf(STREAM)) }
                    videoTrack?.let { pc.addTrack(it, listOf(STREAM)) }
                    pc.createAnswer(created(link) { answer ->
                        pc.setLocalDescription(done(link) { awaitGathering(link, Packets.SIGNAL_ANSWER) }, answer)
                    }, MediaConstraints())
                }, SessionDescription(SessionDescription.Type.OFFER, payload))
            }
            Packets.SIGNAL_ANSWER -> {
                val link = links[sender]?.takeIf { it.offerer } ?: return
                link.pc.setRemoteDescription(done(link) {}, SessionDescription(SessionDescription.Type.ANSWER, payload))
            }
            Packets.SIGNAL_HANGUP -> close(sender, hangUp = false)
        }
        publish()
    }

    /**
     * Sends the offer or answer once this phone's addresses are all in it, so no further messages
     * are needed. On a local network that takes well under a second.
     */
    private fun awaitGathering(link: Link, kind: Int) {
        link.pendingKind = kind
        if (link.pc.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE) {
            sendDescription(link)
        } else {
            try {
                executor.schedule({ post { sendDescription(link) } }, GATHER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (e: RejectedExecutionException) {
            }
        }
    }

    private fun sendDescription(link: Link) {
        if (stopped || link.sent || link.pendingKind == 0 || links[link.peer] !== link) return
        val description = link.pc.localDescription ?: return
        link.sent = true
        radio.sendSignal(link.peer, link.pendingKind, description.description)
    }

    private fun close(peer: Long, hangUp: Boolean) {
        val link = links.remove(peer) ?: return
        link.remoteVideo?.let { runCatching { it.removeSink(link.feed) } }
        link.remoteVideo = null
        runCatching { link.pc.close() }
        runCatching { link.pc.dispose() }
        if (hangUp) radio.sendSignal(peer, Packets.SIGNAL_HANGUP, "")
    }

    /** Less video per person as the call grows, so the hotspot isn't overloaded. */
    private fun applyBitrate() {
        val target = when (links.size) {
            0, 1 -> 900_000
            2 -> 600_000
            3 -> 450_000
            else -> 300_000
        }
        for (link in links.values) {
            if (!link.connected || link.bitrate == target) continue
            runCatching {
                link.pc.senders.filter { it.track()?.kind() == MediaStreamTrack.VIDEO_TRACK_KIND }.forEach { sender ->
                    val parameters = sender.parameters
                    parameters.encodings.forEach {
                        it.maxBitrateBps = target
                        it.maxFramerate = FPS
                    }
                    sender.parameters = parameters
                }
                link.bitrate = target
            }
        }
    }

    private fun observer(link: Link) = object : PeerConnection.Observer {
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) post { sendDescription(link) }
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) = post {
            if (links[link.peer] !== link) return@post
            val up = newState == PeerConnection.PeerConnectionState.CONNECTED
            if (up != link.connected) {
                link.connected = up
                if (!up) link.downSince = now()
            }
            if (newState == PeerConnection.PeerConnectionState.FAILED) link.failed = true
            applyBitrate()
            publish()
        }

        override fun onTrack(transceiver: RtpTransceiver?) {
            val track = transceiver?.receiver?.track() as? VideoTrack ?: return
            post {
                if (links[link.peer] !== link) return@post
                link.remoteVideo = track
                track.addSink(link.feed)
                publish()
            }
        }

        override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceCandidate(candidate: IceCandidate?) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
        override fun onAddStream(stream: MediaStream?) = Unit
        override fun onRemoveStream(stream: MediaStream?) = Unit
        override fun onDataChannel(channel: DataChannel?) = Unit
        override fun onRenegotiationNeeded() = Unit
    }

    private fun created(link: Link, then: (SessionDescription) -> Unit) = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription?) = post {
            if (description != null && links[link.peer] === link) then(description)
        }

        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) = post { link.failed = true }
        override fun onSetFailure(error: String?) = Unit
    }

    private fun done(link: Link, then: () -> Unit) = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription?) = Unit
        override fun onSetSuccess() = post { if (links[link.peer] === link) then() }
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetFailure(error: String?) = post { link.failed = true }
    }

    // ---- Camera, sound and state ----

    private fun updateVideo() {
        if (stopped) return
        val track = videoTrack
        val on = cameraOn && foreground && track != null
        track?.setEnabled(cameraOn)
        if (on && !capturing) {
            runCatching { capturer?.startCapture(WIDTH, HEIGHT, FPS) }
            capturing = true
        } else if (!on && capturing) {
            runCatching { capturer?.stopCapture() }
            capturing = false
        }
        radio.setFlags(Packets.FLAG_IN_CALL or if (on) Packets.FLAG_VIDEO else 0)
        publish()
    }

    @Suppress("DEPRECATION")
    private fun setSpeaker(on: Boolean) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val speaker = audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (on && speaker != null) audio.setCommunicationDevice(speaker) else audio.clearCommunicationDevice()
            } else {
                audio.isSpeakerphoneOn = on
            }
        }
    }

    private fun publish() {
        if (stopped) return
        val members = radio.peers()
            .filter { it.room == room && (it.inCall || it.id in links) }
            .sortedBy { it.name?.lowercase() }
            .take(MAX_PEERS)
            .map { peer ->
                val link = links[peer.id]
                CallMember(
                    id = peer.id,
                    name = peer.name?.takeIf { it.isNotBlank() } ?: someone,
                    feed = link?.feed,
                    cameraOn = peer.video && link?.remoteVideo != null,
                    connected = link?.connected == true,
                )
            }
        val hasCamera = videoTrack != null
        onState(
            CallState(
                active = true,
                members = members,
                local = localFeed.takeIf { hasCamera },
                mirror = frontCamera,
                micOn = micOn,
                cameraOn = cameraOn && hasCamera,
                speakerOn = speakerOn,
            ),
        )
    }

    private fun post(task: () -> Unit) {
        try {
            executor.execute {
                try {
                    task()
                } catch (e: RuntimeException) {
                    // A WebRTC error must never crash the app; the next check repairs the call.
                }
            }
        } catch (e: RejectedExecutionException) {
            // The call has ended.
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    companion object {
        /** Other phones in a call; with this phone, six people. More would overload a phone's hotspot. */
        const val MAX_PEERS = 5
        private const val STREAM = "call"
        private const val WIDTH = 640
        private const val HEIGHT = 480
        private const val FPS = 15
        private const val RECONCILE_MS = 2000L
        private const val GATHER_TIMEOUT_MS = 2000L
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val JOIN_GRACE_MS = 6000L

        @Volatile private var initialized = false

        private fun initialize(context: Context) {
            if (initialized) return
            synchronized(this) {
                if (initialized) return
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions(),
                )
                initialized = true
            }
        }
    }
}
