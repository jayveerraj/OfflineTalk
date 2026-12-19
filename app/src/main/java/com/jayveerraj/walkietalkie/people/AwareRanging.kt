package com.jayveerraj.walkietalkie.people

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.net.wifi.rtt.RangingRequest
import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import android.net.wifi.rtt.WifiRttManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer

/**
 * Precise distance (about 1 to 2 m) to nearby phones, measured by the Wi-Fi chips themselves (Wi-Fi
 * Aware with round-trip timing). Only some phones can do it, and only both phones together; the
 * others fall back to GPS and Bluetooth signal strength. Runs only while the people screen is open.
 */
class AwareRanging(private val context: Context, private val onDistance: (person: Long, metres: Double) -> Unit) {
    private var session: Any? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val peers = HashMap<Long, Any>()
    private var person = 0L

    val supported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE) &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT)

    @Synchronized
    fun start(me: Long) {
        if (!supported || thread != null || !permitted()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        person = me
        val worker = HandlerThread("aware").apply { start() }
        thread = worker
        val workerHandler = Handler(worker.looper)
        handler = workerHandler
        workerHandler.post { attach() }
    }

    @Synchronized
    fun stop() {
        val worker = thread ?: return
        handler?.post {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) (session as? WifiAwareSession)?.close()
            session = null
            peers.clear()
            worker.quitSafely()
        }
        thread = null
        handler = null
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @SuppressLint("MissingPermission")
    private fun attach() {
        val aware = context.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager ?: return
        val current = handler ?: return
        if (!aware.isAvailable) {
            // Not available right now (for example while this phone hosts a hotspot); try again later.
            current.postDelayed({ attach() }, RETRY_MS)
            return
        }
        try {
            aware.attach(object : AttachCallback() {
                override fun onAttached(attached: WifiAwareSession) {
                    session = attached
                    discover(attached)
                    current.postDelayed(object : Runnable {
                        override fun run() {
                            if (session !== attached) return
                            range()
                            current.postDelayed(this, RANGE_MS)
                        }
                    }, RANGE_MS)
                }

                override fun onAttachFailed() {
                    current.postDelayed({ attach() }, RETRY_MS)
                }
            }, current)
        } catch (e: SecurityException) {
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @SuppressLint("MissingPermission")
    private fun discover(attached: WifiAwareSession) {
        val current = handler ?: return
        val info = ByteBuffer.allocate(8).putLong(person).array()
        try {
            attached.publish(
                PublishConfig.Builder().setServiceName(SERVICE).setServiceSpecificInfo(info).setRangingEnabled(true).build(),
                object : DiscoverySessionCallback() {},
                current,
            )
            attached.subscribe(
                SubscribeConfig.Builder().setServiceName(SERVICE).build(),
                object : DiscoverySessionCallback() {
                    override fun onSubscribeStarted(session: SubscribeDiscoverySession) = Unit

                    override fun onServiceDiscovered(peerHandle: PeerHandle, serviceSpecificInfo: ByteArray?, matchFilter: MutableList<ByteArray>?) {
                        val other = serviceSpecificInfo?.takeIf { it.size >= 8 }?.let { ByteBuffer.wrap(it).getLong() } ?: return
                        if (other != person) peers[other] = peerHandle
                    }
                },
                current,
            )
        } catch (e: RuntimeException) {
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @SuppressLint("MissingPermission")
    private fun range() {
        if (peers.isEmpty()) return
        val rtt = context.getSystemService(Context.WIFI_RTT_RANGING_SERVICE) as? WifiRttManager ?: return
        if (!rtt.isAvailable) return
        val chosen = peers.entries.take(RangingRequest.getMaxPeers())
        val byHandle = chosen.associate { (it.value as PeerHandle) to it.key }
        val request = RangingRequest.Builder().apply { chosen.forEach { addWifiAwarePeer(it.value as PeerHandle) } }.build()
        try {
            rtt.startRanging(request, context.mainExecutor, object : RangingResultCallback() {
                override fun onRangingResults(results: MutableList<RangingResult>) {
                    for (result in results) {
                        if (result.status != RangingResult.STATUS_SUCCESS) continue
                        val who = byHandle[result.peerHandle] ?: continue
                        onDistance(who, result.distanceMm.coerceAtLeast(0) / 1000.0)
                    }
                }

                override fun onRangingFailure(code: Int) = Unit
            })
        } catch (e: RuntimeException) {
        }
    }

    private fun permitted(): Boolean {
        val needed = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        return needed.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }

    private companion object {
        const val SERVICE = "walkietalkie-find"
        const val RANGE_MS = 2000L
        const val RETRY_MS = 30_000L
    }
}
