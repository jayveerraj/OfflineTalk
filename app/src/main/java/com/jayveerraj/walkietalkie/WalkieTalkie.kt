package com.jayveerraj.walkietalkie

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network as AndroidNetwork
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.jayveerraj.walkietalkie.audio.MuLaw
import com.jayveerraj.walkietalkie.audio.Player
import com.jayveerraj.walkietalkie.audio.Recorder
import com.jayveerraj.walkietalkie.audio.Voice
import com.jayveerraj.walkietalkie.call.CallManager
import com.jayveerraj.walkietalkie.call.CallState
import com.jayveerraj.walkietalkie.net.ChannelKey
import com.jayveerraj.walkietalkie.net.LocalNetwork
import com.jayveerraj.walkietalkie.net.Message
import com.jayveerraj.walkietalkie.net.Peer
import com.jayveerraj.walkietalkie.net.Radio
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.webrtc.EglBase

data class Settings(val name: String, val beeps: Boolean, val volumeKeys: Boolean)

/** Whoever is heard right now on this channel. */
data class Speaker(val id: Long, val name: String)

/** [room] is what the packets carry: the channel number, or for a private channel a number from its code (0 while it is made). */
data class ChannelState(val number: Int, val privateCode: String?, val room: Int) {
    val isPrivate: Boolean get() = privateCode != null
    val ready: Boolean get() = room != 0
}

enum class NetMode { OFFLINE, WIFI, HOTSPOT }

/** [vpn]: this app's traffic goes through a VPN, which may block what other phones send. */
data class NetStatus(val mode: NetMode = NetMode.OFFLINE, val ip: String? = null, val vpn: Boolean = false)

/** The app's state and logic, shared by the activity and [RadioService]. */
object WalkieTalkie {
    private lateinit var app: Context
    // A failure in background work must never crash the app.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })

    val running = MutableStateFlow(false)
    val settings = MutableStateFlow(Settings("", beeps = true, volumeKeys = false))
    val channel = MutableStateFlow(ChannelState(1, null, 1))
    /** Everyone found, on any channel. */
    val peers = MutableStateFlow<List<Peer>>(emptyList())
    val speaker = MutableStateFlow<Speaker?>(null)
    val transmitting = MutableStateFlow(false)
    /** The loudness of what is sent or heard, 0 to 1. */
    val level = MutableStateFlow(0f)
    val net = MutableStateFlow(NetStatus())
    val hotspot = MutableStateFlow<WifiCredentials?>(null)
    /** The Wi-Fi being joined from a QR code. */
    val joining = MutableStateFlow<String?>(null)
    val call = MutableStateFlow(CallState())
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Shared by the call's video and the screen that shows it. Null if the phone's graphics can't do it. */
    val eglBase: EglBase? by lazy { runCatching { EglBase.create() }.getOrNull() }

    @Volatile private var radio: Radio? = null
    @Volatile private var player: Player? = null
    @Volatile private var callManager: CallManager? = null
    @Volatile private var visible = false
    private var recorder: Recorder? = null
    private var tones: ToneGenerator? = null
    private var burst = 0
    private var key: ChannelKey? = null

    private var hotspotControl: Any? = null
    @Volatile private var hotspotIp: String? = null
    @Volatile private var addressesBeforeHotspot: Set<String> = emptySet()
    private var joiner: WifiJoin? = null
    @Volatile private var joinedNetwork: AndroidNetwork? = null
    private val wifiNetworks = LinkedHashSet<AndroidNetwork>()
    private var boundNetwork: AndroidNetwork? = null
    private val networkCallbacks = ArrayList<ConnectivityManager.NetworkCallback>()
    private var networkJob: Job? = null
    private var joinTimeout: Job? = null

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        Group.init(app)
        val prefs = prefs()
        settings.value = Settings(
            name = prefs.getString(KEY_NAME, null) ?: defaultName(),
            beeps = prefs.getBoolean(KEY_BEEPS, true),
            volumeKeys = prefs.getBoolean(KEY_VOLUME_KEYS, false),
        )
        val number = prefs.getInt(KEY_CHANNEL, 1).coerceIn(1, JoinCode.CHANNELS)
        val code = prefs.getString(KEY_PRIVATE, null)
        channel.value = ChannelState(number, code, if (code == null) number else 0)
    }

    // ---- Lifecycle (called by RadioService) ----

    @Synchronized
    fun start() {
        if (radio != null) return
        val newRadio = Radio(radioListener)
        radio = newRadio
        player = Player(app.getSystemService(Context.AUDIO_SERVICE) as AudioManager, { settings.value.beeps }, playerListener)
            .also { it.start() }
        newRadio.rename(settings.value.name)
        Group.start(newRadio)
        tune()
        watchNetwork()
        boundNetwork = chooseNetwork()
        if (!newRadio.start(boundNetwork)) message(R.string.error_start)
        running.value = true
        scope.launch { updateNet() }
    }

    @Synchronized
    fun stop() {
        pttUp()
        leaveCall()
        Group.stop()
        radio?.stop()
        radio = null
        player?.stop()
        player = null
        tones?.release()
        tones = null
        networkCallbacks.forEach { runCatching { connectivity().unregisterNetworkCallback(it) } }
        networkCallbacks.clear()
        synchronized(wifiNetworks) { wifiNetworks.clear() }
        stopHotspot()
        joiner?.release()
        joiner = null
        joinedNetwork = null
        joining.value = null
        boundNetwork = null
        bindProcess(null)
        peers.value = emptyList()
        speaker.value = null
        level.value = 0f
        running.value = false
    }

    // ---- Talking ----

    /** Starts sending while the talk button is held. The caller has checked the microphone permission. */
    @Synchronized
    fun pttDown() {
        if (recorder != null) return
        val currentRadio = radio ?: return message(R.string.radio_is_off)
        // In a call everyone talks freely; the talk button isn't used.
        if (callManager != null) return
        if (!channel.value.ready) return message(R.string.channel_not_ready)
        speaker.value?.let { return message(R.string.wait_busy, it.name) }
        burst = (burst + 1) and 0xFFFF
        val thisBurst = burst
        player?.setMuted(true)
        transmitting.value = true
        if (settings.value.beeps) beep()
        val startedAt = SystemClock.elapsedRealtime()
        var index = 0
        lateinit var rec: Recorder
        rec = Recorder(
            onFrame = { pcm ->
                currentRadio.sendAudio(thisBurst, index++, MuLaw.encode(pcm))
                level.value = Voice.level(pcm)
                if (SystemClock.elapsedRealtime() - startedAt > MAX_TALK_MS) {
                    // Like a radio's time-out timer: a button stuck in a pocket can't block the channel.
                    message(R.string.talk_timeout)
                    release(rec)
                }
            },
            onDone = {
                // Twice, in case one is lost.
                currentRadio.sendEnd(thisBurst)
                currentRadio.sendEnd(thisBurst)
            },
            onError = {
                message(R.string.error_microphone)
                release(rec)
            },
        )
        recorder = rec
        rec.start()
    }

    fun pttUp() = release(recorder)

    @Synchronized
    private fun release(rec: Recorder?) {
        if (rec == null || rec !== recorder) return
        recorder = null
        rec.stop()
        transmitting.value = false
        level.value = 0f
        player?.setMuted(false)
    }

    private fun beep() {
        runCatching {
            val generator = tones ?: ToneGenerator(AudioManager.STREAM_MUSIC, 60).also { tones = it }
            generator.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
        }
    }

    private val radioListener = object : Radio.Listener {
        override fun onPeers(peers: List<Peer>) {
            this@WalkieTalkie.peers.value = peers.sortedBy { it.name?.lowercase() }
            callManager?.peersChanged()
            Group.onPeers(peers)
        }

        override fun onAudio(sender: Long, burst: Int, index: Int, ulaw: ByteArray) {
            player?.feed(sender, burst, index, MuLaw.decode(ulaw))
        }

        override fun onEnd(sender: Long, burst: Int) {
            player?.end(sender, burst)
        }

        override fun onRing(sender: Long, target: Long) {
            if (target == Group.person) Group.onRing(sender)
        }

        override fun onChat(sender: Long, message: Message.Chat) {
            Group.chat.onChat(message.entries)
        }

        override fun onHave(sender: Long, ids: LongArray) {
            Group.chat.onHave(sender, ids)
        }

        override fun onSignal(sender: Long, kind: Int, payload: String) {
            callManager?.onSignal(sender, kind, payload)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onSpeaker(id: Long?) {
            speaker.value = id?.let { Speaker(it, radio?.findPeer(it)?.name?.takeIf(String::isNotBlank) ?: app.getString(R.string.someone)) }
        }

        override fun onLevel(level: Float) {
            if (!transmitting.value) this@WalkieTalkie.level.value = level
        }
    }

    // ---- Group call ----

    /**
     * Joins (or starts) the call on this channel. The caller has checked the microphone permission,
     * and [video] says whether the camera may be used.
     */
    @Synchronized
    fun joinCall(video: Boolean) {
        if (callManager != null) return
        val currentRadio = radio ?: return message(R.string.radio_is_off)
        val state = channel.value
        if (!state.ready) return message(R.string.channel_not_ready)
        if (peers.value.count { it.room == state.room && it.inCall } >= CallManager.MAX_PEERS) return message(R.string.call_full)
        pttUp()
        // Walkie-talkie messages aren't played during a call.
        player?.setMuted(true)
        lateinit var manager: CallManager
        manager = CallManager(
            context = app,
            radio = currentRadio,
            room = state.room,
            egl = eglBase,
            wantVideo = video,
            someone = app.getString(R.string.someone),
            onState = { value -> if (callManager === manager) call.value = value },
            onFailed = {
                if (callManager === manager) {
                    message(R.string.error_call)
                    leaveCall()
                }
            },
        )
        callManager = manager
        bindProcess(boundNetwork)
        call.value = CallState(active = true)
        manager.start()
        manager.setForeground(visible)
    }

    @Synchronized
    fun leaveCall() {
        val manager = callManager ?: return
        callManager = null
        manager.stop()
        bindProcess(null)
        call.value = CallState()
        player?.setMuted(false)
    }

    fun toggleMic() = callManager?.toggleMic()

    fun toggleCamera() = callManager?.toggleCamera()

    fun switchCamera() = callManager?.switchCamera()

    fun toggleSpeaker() = callManager?.toggleSpeaker()

    /** The app's screen is shown or hidden: the camera is only used while it is shown. */
    fun setVisible(value: Boolean) {
        visible = value
        callManager?.setForeground(value)
    }

    // ---- Channels ----

    @Synchronized
    fun setChannel(number: Int) {
        pttUp()
        leaveCall()
        val value = number.coerceIn(1, JoinCode.CHANNELS)
        prefs().edit { putInt(KEY_CHANNEL, value).remove(KEY_PRIVATE) }
        channel.value = ChannelState(value, null, value)
        tune()
    }

    /** False if the code is too short. */
    @Synchronized
    fun joinPrivate(input: String): Boolean {
        val code = ChannelKey.normalize(input)
        if (code.length < ChannelKey.MIN_LENGTH) return false
        pttUp()
        leaveCall()
        prefs().edit { putString(KEY_PRIVATE, code) }
        channel.value = ChannelState(channel.value.number, code, 0)
        tune()
        return true
    }

    fun leavePrivate() = setChannel(channel.value.number)

    /** Points the radio at the current channel. A private channel's key is made first, in the background. */
    @Synchronized
    private fun tune() {
        val state = channel.value
        val code = state.privateCode
        if (code == null) {
            radio?.tune(state.number, null)
            Group.tune(state.number, null)
            return
        }
        val cached = key?.takeIf { it.code == code }
        if (cached != null) {
            channel.value = state.copy(room = cached.room)
            radio?.tune(cached.room, cached)
            Group.tune(cached.room, cached)
            return
        }
        radio?.tune(0, null)
        Group.tune(0, null)
        scope.launch(Dispatchers.Default) {
            val derived = ChannelKey.derive(code)
            synchronized(this@WalkieTalkie) {
                key = derived
                if (channel.value.privateCode == code) {
                    channel.value = channel.value.copy(room = derived.room)
                    radio?.tune(derived.room, derived)
                    Group.tune(derived.room, derived)
                }
            }
        }
    }

    // ---- Settings ----

    fun rename(name: String) {
        val clean = name.trim().take(MAX_NAME).ifEmpty { defaultName() }
        prefs().edit { putString(KEY_NAME, clean) }
        settings.update { it.copy(name = clean) }
        radio?.rename(clean)
    }

    fun setBeeps(on: Boolean) {
        prefs().edit { putBoolean(KEY_BEEPS, on) }
        settings.update { it.copy(beeps = on) }
    }

    fun setVolumeKeys(on: Boolean) {
        prefs().edit { putBoolean(KEY_VOLUME_KEYS, on) }
        settings.update { it.copy(volumeKeys = on) }
    }

    // ---- Invites and joining ----

    /** What this phone's QR code holds: the channel, its hotspot if it hosts one, and its addresses. */
    fun inviteCode(): JoinCode {
        val state = channel.value
        return JoinCode(
            channel = state.number.takeUnless { state.isPrivate },
            privateCode = state.privateCode,
            wifi = hotspot.value,
            hosts = LocalNetwork.addresses().map { it.ip }.take(MAX_HOSTS),
        )
    }

    /** From a scanned QR code. The activity has asked for the Wi-Fi permission when the code has a network. */
    fun join(code: JoinCode) {
        when {
            code.privateCode != null -> joinPrivate(code.privateCode)
            code.channel != null -> setChannel(code.channel)
        }
        radio?.addHints(code.hosts)
        val wifi = code.wifi
        if (wifi != null && hotspot.value == null) {
            joinWifi(wifi)
        } else if (code.privateCode != null || code.channel != null) {
            message(R.string.joined_channel)
        }
    }

    @Synchronized
    private fun joinWifi(wifi: WifiCredentials) {
        val control = joiner ?: WifiJoin(
            app,
            onNetwork = { network ->
                joinedNetwork = network
                if (network != null) joined()
                networkChanged()
            },
            onFailed = {
                joining.value?.let { message(R.string.error_join_wifi, it) }
                joining.value = null
            },
        ).also { joiner = it }
        joining.value = wifi.ssid
        control.join(wifi)
        joinTimeout?.cancel()
        joinTimeout = scope.launch {
            delay(JOIN_TIMEOUT_MS)
            joining.value?.let { message(R.string.error_join_wifi, it) }
            joining.value = null
        }
    }

    private fun joined() {
        joinTimeout?.cancel()
        joining.value?.let { message(R.string.joined_wifi, it) }
        joining.value = null
    }

    // ---- Hotspot ----

    /** The activity has checked permissions and, on Android 12 and older, that Location is on. */
    @Synchronized
    fun startHotspot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return message(R.string.error_hotspot_version)
        // A phone can't host and join a hotspot at the same time.
        joiner?.release()
        val control = (hotspotControl as? Hotspot) ?: Hotspot(app, ::hotspotChanged) { reason ->
            // 3 and 4: ERROR_INCOMPATIBLE_MODE and ERROR_TETHERING_DISALLOWED, i.e. the normal hotspot is on.
            message(if (reason == 3 || reason == 4) R.string.error_hotspot_tethering else R.string.error_hotspot)
        }.also { hotspotControl = it }
        addressesBeforeHotspot = LocalNetwork.addresses().map { it.ip }.toSet()
        control.start()
    }

    fun stopHotspot() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) (hotspotControl as? Hotspot)?.stop()
    }

    private fun hotspotChanged(value: WifiCredentials?) {
        val before = addressesBeforeHotspot
        hotspot.value = value
        hotspotIp = null
        networkChanged()
        if (value == null) return
        scope.launch {
            // The hotspot's interface comes up shortly after it starts.
            repeat(20) {
                delay(500)
                hotspotIp = LocalNetwork.addresses().map { it.ip }.firstOrNull { it !in before }
                if (hotspotIp != null) {
                    networkChanged()
                    return@launch
                }
            }
        }
    }

    // ---- Network ----

    private fun watchNetwork() {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: AndroidNetwork) {
                synchronized(wifiNetworks) { wifiNetworks.add(network) }
                // Android 9 and older join without a callback of their own.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && joining.value != null) joined()
                networkChanged()
            }

            override fun onLost(network: AndroidNetwork) {
                synchronized(wifiNetworks) { wifiNetworks.remove(network) }
                networkChanged()
            }

            override fun onLinkPropertiesChanged(network: AndroidNetwork, linkProperties: LinkProperties) = networkChanged()
        }
        // Hotspots without internet count too.
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            connectivity().registerNetworkCallback(request, callback)
            networkCallbacks += callback
        }
        // The default network changes when a VPN starts or stops.
        val defaultCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: AndroidNetwork) = networkChanged()
            override fun onCapabilitiesChanged(network: AndroidNetwork, capabilities: NetworkCapabilities) = networkChanged()
        }
        runCatching {
            connectivity().registerDefaultNetworkCallback(defaultCallback)
            networkCallbacks += defaultCallback
        }
    }

    @Synchronized
    private fun networkChanged() {
        networkJob?.cancel()
        networkJob = scope.launch {
            delay(NETWORK_SETTLE_MS)
            synchronized(this@WalkieTalkie) {
                val chosen = chooseNetwork()
                val current = radio
                if (current != null && chosen != boundNetwork) {
                    boundNetwork = chosen
                    if (callManager != null) bindProcess(chosen)
                    current.rebind(chosen)
                }
            }
            updateNet()
        }
    }

    /**
     * During a call, ties everything the app opens to the chosen Wi-Fi, including WebRTC's own
     * connections, which Android would otherwise send through mobile data when the Wi-Fi has no
     * internet. Not otherwise, so map downloads can still use mobile data.
     */
    private fun bindProcess(network: AndroidNetwork?) {
        runCatching { connectivity().bindProcessToNetwork(network) }
    }

    /**
     * The network the radio's socket is tied to. None while hosting (the hotspot isn't a network
     * apps can bind to, and is reached anyway); otherwise the Wi-Fi, which Android would skip for
     * mobile data when it has no internet.
     */
    private fun chooseNetwork(): AndroidNetwork? {
        if (hotspot.value != null) return null
        joinedNetwork?.let { return it }
        val wifi = synchronized(wifiNetworks) { wifiNetworks.toList() }
        val active = runCatching { connectivity().activeNetwork }.getOrNull()
        return active?.takeIf { it in wifi } ?: wifi.lastOrNull()
    }

    /** The Wi-Fi the radio is tied to, for other connections to the phones on it. */
    fun network(): AndroidNetwork? = boundNetwork

    /** Called when the screen is shown, as the network may have changed meanwhile. */
    fun recheckNetwork() {
        scope.launch { updateNet() }
    }

    private fun updateNet() {
        val addresses = LocalNetwork.addresses()
        val hosting = hotspot.value != null
        val mode = when {
            hosting -> NetMode.HOTSPOT
            addresses.isNotEmpty() -> NetMode.WIFI
            else -> NetMode.OFFLINE
        }
        val ip = (if (hosting) hotspotIp else null) ?: addresses.firstOrNull()?.ip
        net.value = NetStatus(mode, ip, vpnActive())
    }

    private fun vpnActive(): Boolean = runCatching {
        val cm = connectivity()
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }.getOrDefault(false)

    // ---- Helpers ----

    private fun message(@StringRes id: Int, vararg args: Any) {
        messages.tryEmit(app.getString(id, *args))
    }

    private fun defaultName(): String {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            runCatching { AndroidSettings.Global.getString(app.contentResolver, AndroidSettings.Global.DEVICE_NAME) }.getOrNull()
        } else {
            null
        }
        return (name?.takeIf { it.isNotBlank() } ?: Build.MODEL).take(MAX_NAME)
    }

    private fun prefs() = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun connectivity() = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    const val MAX_NAME = 40
    private const val MAX_HOSTS = 3
    private const val MAX_TALK_MS = 120_000L
    private const val JOIN_TIMEOUT_MS = 60_000L
    private const val NETWORK_SETTLE_MS = 700L
    private const val KEY_NAME = "name"
    private const val KEY_BEEPS = "beeps"
    private const val KEY_VOLUME_KEYS = "volume_keys"
    private const val KEY_CHANNEL = "channel"
    private const val KEY_PRIVATE = "private_code"
}
