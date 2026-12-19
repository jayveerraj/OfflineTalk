package com.jayveerraj.walkietalkie

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the radio on with the screen off or another app open, like a real walkie-talkie, until
 * it is turned off from the notification or the app's menu.
 */
class RadioService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLocks = emptyList<WifiManager.WifiLock>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var status = Status()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        WalkieTalkie.init(this)
        createChannel()
        goForeground(notification(Status()))
        holdLocks()
        WalkieTalkie.start()

        scope.launch {
            combine(WalkieTalkie.channel, WalkieTalkie.peers, WalkieTalkie.speaker, WalkieTalkie.hotspot, WalkieTalkie.call) { channel, peers, speaker, hotspot, call ->
                Status(channel, peers.count { it.room == channel.room }, speaker?.name, hotspot != null, call.members.takeIf { call.active }?.count { it.connected })
            }.collectLatest { current ->
                status = current
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(current))
                delay(1000) // At most one notification update per second.
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TURN_OFF -> stopSelf()
            // The microphone permission was just granted: the service may now record in the background too.
            ACTION_UPDATE_TYPE -> {
                goForeground(notification(status))
                Group.permissionsChanged()
            }
            ACTION_STOP_RING -> Group.stopRing()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        WalkieTalkie.stop()
        multicastLock?.let { if (it.isHeld) it.release() }
        wifiLocks.forEach { if (it.isHeld) it.release() }
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    /**
     * Without these, Android drops broadcasts and lets Wi-Fi doze with the screen off, so messages
     * would arrive late or not at all.
     */
    @Suppress("DEPRECATION")
    private fun holdLocks() {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifi.createMulticastLock("WalkieTalkie:discovery").apply {
            setReferenceCounted(false)
            acquire()
        }
        val modes = buildList {
            add(WifiManager.WIFI_MODE_FULL_HIGH_PERF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(WifiManager.WIFI_MODE_FULL_LOW_LATENCY)
        }
        wifiLocks = modes.mapNotNull { mode ->
            runCatching {
                wifi.createWifiLock(mode, "WalkieTalkie:radio").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        }
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WalkieTalkie:radio").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_MS)
        }
    }

    private fun goForeground(notification: Notification) {
        var type = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && granted(Manifest.permission.RECORD_AUDIO)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        // Sharing the position with the screen off.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && granted(Manifest.permission.ACCESS_FINE_LOCATION)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (e: RuntimeException) {
            // The microphone type is refused while the app is in the background; listening still works.
            val fallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
            // Android ends the app if a started foreground service never shows its notification.
            runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fallback) }.onFailure { stopSelf() }
        }
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private data class Status(
        val channel: ChannelState? = null,
        val people: Int = 0,
        val speaker: String? = null,
        val hosting: Boolean = false,
        /** Others connected in the call, when this phone is in one. */
        val inCall: Int? = null,
    )

    private fun notification(status: Status): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val turnOff = PendingIntent.getService(
            this, 1,
            Intent(this, RadioService::class.java).setAction(ACTION_TURN_OFF),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val channel = status.channel
        val title = when {
            channel == null -> getString(R.string.notification_starting)
            channel.isPrivate -> getString(R.string.private_channel)
            else -> getString(R.string.channel_number, channel.number)
        }
        val text = when {
            status.inCall == 0 -> getString(R.string.call_waiting)
            status.inCall != null -> resources.getQuantityString(R.plurals.notification_in_call, status.inCall, status.inCall)
            status.speaker != null -> getString(R.string.is_talking, status.speaker)
            status.people == 0 -> getString(R.string.notification_alone)
            else -> resources.getQuantityString(R.plurals.people_here, status.people, status.people)
        }.let { if (status.hosting) "$it · ${getString(R.string.hotspot_on)}" else it }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_radio)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, getString(R.string.turn_off), turnOff)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "radio"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TURN_OFF = "com.jayveerraj.walkietalkie.TURN_OFF"
        private const val ACTION_UPDATE_TYPE = "com.jayveerraj.walkietalkie.UPDATE_TYPE"
        const val ACTION_STOP_RING = "com.jayveerraj.walkietalkie.STOP_RING"
        private const val WAKE_LOCK_MS = 12 * 60 * 60 * 1000L

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, RadioService::class.java)) }
        }

        /** Permissions were granted: the service may now record and share the position in the background too. */
        fun permissionsGranted(context: Context) {
            if (!WalkieTalkie.running.value) return
            runCatching { context.startService(Intent(context, RadioService::class.java).setAction(ACTION_UPDATE_TYPE)) }
        }

        fun turnOff(context: Context) {
            context.stopService(Intent(context, RadioService::class.java))
        }
    }
}
