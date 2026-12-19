package com.jayveerraj.walkietalkie

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.jayveerraj.walkietalkie.chat.ChatEntry
import com.jayveerraj.walkietalkie.chat.ChatHub
import com.jayveerraj.walkietalkie.chat.ChatStore
import com.jayveerraj.walkietalkie.chat.VoiceNotes
import com.jayveerraj.walkietalkie.map.OfflineMaps
import com.jayveerraj.walkietalkie.net.ChannelKey
import com.jayveerraj.walkietalkie.net.Packets
import com.jayveerraj.walkietalkie.net.Peer
import com.jayveerraj.walkietalkie.net.Position
import com.jayveerraj.walkietalkie.net.Radio
import com.jayveerraj.walkietalkie.people.AwareRanging
import com.jayveerraj.walkietalkie.people.Compass
import com.jayveerraj.walkietalkie.people.LocationTracker
import com.jayveerraj.walkietalkie.people.PeopleBook
import com.jayveerraj.walkietalkie.people.Person
import com.jayveerraj.walkietalkie.people.Ringer
import com.jayveerraj.walkietalkie.relay.BleRelay
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.security.SecureRandom

/**
 * Finding each other and the group chat: GPS positions shared in the hellos, passed on over
 * Bluetooth, precise distance where phones support it, ringing a phone, offline maps, and chat
 * messages kept in step between phones. Driven by [WalkieTalkie].
 */
object Group {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> })

    /** Everyone on this channel heard from recently, with their last position. */
    val people = MutableStateFlow<List<Person>>(emptyList())
    val sharing = MutableStateFlow(true)
    val relayOn = MutableStateFlow(true)

    lateinit var tracker: LocationTracker
        private set
    lateinit var compass: Compass
        private set
    lateinit var ringer: Ringer
        private set
    lateinit var maps: OfflineMaps
        private set
    lateinit var chat: ChatHub
        private set
    lateinit var voice: VoiceNotes
        private set
    lateinit var ranging: AwareRanging
        private set
    lateinit var relay: BleRelay
        private set

    /** This phone's person ID: random, kept, and positive 32-bit so it fits the Bluetooth messages. */
    var person = 0L
        private set

    private val book = PeopleBook()
    @Volatile private var radio: Radio? = null
    @Volatile private var room = 0
    @Volatile private var peopleVisible = false
    @Volatile private var chatVisible = false
    private var publishJob: Job? = null

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        val prefs = prefs()
        person = prefs.getLong(KEY_PERSON, 0L).takeIf { it > 0 } ?: (SecureRandom().nextInt(Int.MAX_VALUE - 1) + 1L).also {
            prefs.edit { putLong(KEY_PERSON, it) }
        }
        sharing.value = prefs.getBoolean(KEY_SHARING, true)
        relayOn.value = prefs.getBoolean(KEY_RELAY, true)
        tracker = LocationTracker(app)
        compass = Compass(app) { tracker.fix.value }
        ringer = Ringer(app)
        maps = OfflineMaps(app)
        voice = VoiceNotes(app)
        ranging = AwareRanging(app) { who, metres ->
            book.distance(who, metres, System.currentTimeMillis())
            publish()
        }
        relay = BleRelay(
            app,
            onLocation = { who, fix, hops -> if (book.fromRelay(who, fix, hops, System.currentTimeMillis())) publish() },
            onSignal = { who, rssi ->
                book.signal(who, rssi, System.currentTimeMillis())
                publish()
            },
            onRing = { _, from -> ring(book.find(from)?.name) },
        )
        chat = ChatHub(ChatStore(app), me = { person to WalkieTalkie.settings.value.name }, onIncoming = ::notifyMessage)
        createChannels()
        maps.init()
    }

    // ---- Lifecycle (from WalkieTalkie) ----

    fun start(newRadio: Radio) {
        radio = newRadio
        chat.radio = newRadio
        newRadio.info = ::helloInfo
        maps.startServing()
        permissionsChanged()
        publishJob?.cancel()
        publishJob = scope.launch {
            // Ages and "last seen" times move on even when nothing new arrives.
            while (isActive) {
                delay(PUBLISH_MS)
                publish()
                relay.setOwn(if (sharing.value) tracker.fix.value else null)
            }
        }
    }

    fun stop() {
        publishJob?.cancel()
        radio = null
        chat.radio = null
        tracker.stop()
        relay.stop()
        ranging.stop()
        maps.stopServing()
        voice.release()
    }

    /** Called when permissions or settings may have changed: starts what is now allowed. */
    fun permissionsChanged() {
        if (radio == null) return
        if (sharing.value && tracker.permitted) tracker.start() else tracker.stop()
        if (relayOn.value && relay.supported) relay.start(person) else relay.stop()
        if (peopleVisible) ranging.start(person)
    }

    fun tune(room: Int, key: ChannelKey?) {
        if (this.room != room) book.clear()
        this.room = room
        chat.setRoom(room)
        relay.setChannel(room, key)
        publish()
    }

    fun onPeers(peers: List<Peer>) {
        val now = System.currentTimeMillis()
        book.fromWifi(peers, room, person, now)
        chat.onPeers(peers)
        relay.setKnown(peers.filter { it.room == room && it.person != 0L }.mapNotNull { peer ->
            peer.position?.let { peer.person to com.jayveerraj.walkietalkie.people.Fix(it.lat, it.lon, it.accuracy, now - it.ageSeconds * 1000L) }
        }.toMap())
        publish()
    }

    // ---- Settings and screens ----

    fun setSharing(on: Boolean) {
        prefs().edit { putBoolean(KEY_SHARING, on) }
        sharing.value = on
        permissionsChanged()
    }

    fun setRelay(on: Boolean) {
        prefs().edit { putBoolean(KEY_RELAY, on) }
        relayOn.value = on
        permissionsChanged()
    }

    /** The people screen is open: compass, faster Bluetooth scans and precise distance run only then. */
    fun setPeopleVisible(on: Boolean) {
        peopleVisible = on
        relay.setFast(on)
        if (on) {
            compass.acquire()
            if (radio != null) ranging.start(person)
        } else {
            compass.release()
            ranging.stop()
        }
    }

    fun setChatVisible(on: Boolean) {
        chatVisible = on
        chat.setViewing(on)
        if (on) NotificationManagerCompat.from(app).cancel(MESSAGE_NOTIFICATION)
    }

    // ---- Ringing ----

    /** Makes [who]'s phone ring, over Wi-Fi and passed along over Bluetooth. */
    fun ringPerson(who: Long) {
        radio?.sendRing(who)
        relay.ring(who)
    }

    /** Someone asked this phone to ring. */
    fun onRing(fromPeer: Long) {
        ring(radio?.findPeer(fromPeer)?.name)
    }

    private fun ring(from: String?) {
        val name = from?.takeIf { it.isNotBlank() } ?: app.getString(R.string.someone)
        ringer.start(name)
        val stop = PendingIntent.getService(
            app, 3,
            Intent(app, RadioService::class.java).setAction(RadioService.ACTION_STOP_RING),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        notify(
            RING_NOTIFICATION,
            NotificationCompat.Builder(app, CHANNEL_FIND)
                .setSmallIcon(R.drawable.ic_stat_radio)
                .setContentTitle(app.getString(R.string.ring_title, name))
                .setContentText(app.getString(R.string.ring_text))
                .setContentIntent(openApp())
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setTimeoutAfter(RING_TIMEOUT_MS)
                .setAutoCancel(true)
                .setDeleteIntent(stop)
                .addAction(0, app.getString(R.string.ring_stop), stop)
                .build(),
        )
    }

    fun stopRing() {
        ringer.stop()
        NotificationManagerCompat.from(app).cancel(RING_NOTIFICATION)
    }

    // ---- Helpers ----

    private fun helloInfo(): Radio.HelloInfo {
        val fix = tracker.fix.value?.takeIf { sharing.value }
        val position = fix?.let {
            Position(it.lat, it.lon, it.accuracy, ((System.currentTimeMillis() - it.time) / 1000).toInt().coerceAtLeast(0))
        }
        return Radio.HelloInfo(
            person = person,
            position = position,
            digest = chat.digest,
            battery = battery(),
            flags = if (maps.state.value.hasMap) Packets.FLAG_HAS_MAP else 0,
        )
    }

    private fun publish() {
        people.value = book.list(System.currentTimeMillis())
    }

    private fun battery(): Int =
        runCatching { (app.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }
            .getOrDefault(-1).takeIf { it in 0..100 } ?: -1

    private fun notifyMessage(entry: ChatEntry) {
        if (chatVisible) return
        val text = if (entry.isVoice) app.getString(R.string.chat_voice_message) else entry.text
        notify(
            MESSAGE_NOTIFICATION,
            NotificationCompat.Builder(app, CHANNEL_MESSAGES)
                .setSmallIcon(R.drawable.ic_stat_radio)
                .setContentTitle(entry.name)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openApp(chat = true))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .build(),
        )
    }

    private fun notify(id: Int, notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        runCatching { NotificationManagerCompat.from(app).notify(id, notification) }
    }

    private fun openApp(chat: Boolean = false) = PendingIntent.getActivity(
        app, if (chat) 5 else 4,
        Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).apply { if (chat) putExtra(MainActivity.EXTRA_CHAT, true) },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_MESSAGES, app.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_DEFAULT))
        // The ringing sound is played by the app itself (as an alarm), so the notification is silent.
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_FIND, app.getString(R.string.channel_find), NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) },
        )
    }

    private fun prefs() = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private const val KEY_PERSON = "person"
    private const val KEY_SHARING = "share_location"
    private const val KEY_RELAY = "bluetooth_relay"
    private const val CHANNEL_MESSAGES = "messages"
    private const val CHANNEL_FIND = "find"
    private const val MESSAGE_NOTIFICATION = 10
    private const val RING_NOTIFICATION = 11
    private const val PUBLISH_MS = 2000L
    private const val RING_TIMEOUT_MS = 30_000L
}
