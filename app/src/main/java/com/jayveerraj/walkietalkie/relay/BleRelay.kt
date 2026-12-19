package com.jayveerraj.walkietalkie.relay

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.jayveerraj.walkietalkie.net.ChannelKey
import com.jayveerraj.walkietalkie.people.Fix
import com.jayveerraj.walkietalkie.people.Geo
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Passes positions and "ring" requests from phone to phone over Bluetooth, so people beyond the
 * Wi-Fi's reach are still found: every phone takes turns advertising its own position, the positions
 * it knows from Wi-Fi, and those it heard from other phones (up to [RelayPacket.MAX_HOPS] steps).
 * Hearing someone's own advertisement directly also gives a rough "how close" from the signal strength.
 */
class BleRelay(
    private val context: Context,
    private val onLocation: (person: Long, fix: Fix, hops: Int) -> Unit,
    private val onSignal: (person: Long, rssi: Int) -> Unit,
    private val onRing: (target: Long, from: Long) -> Unit,
) {
    private class Entry(val bytes: ByteArray, val time: Long)

    private val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "relay").apply { isDaemon = true } }
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    // Only used on the relay thread.
    private val entries = LinkedHashMap<Int, Entry>()
    private val rings = LinkedHashMap<Int, Entry>()
    private val seenRings = HashMap<Long, Long>()
    private var own: ByteArray? = null
    private var turn = 0
    private var room = 0
    private var key: ChannelKey? = null
    private var me = 0
    private var running = false
    private var advertisingSet: Any? = null
    private var startingSet = false
    private var legacyCallback: AdvertiseCallback? = null
    private var scanning = false
    private var fastScan = false

    val supported: Boolean get() = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) && manager?.adapter != null

    val enabled: Boolean get() = runCatching { manager?.adapter?.isEnabled == true }.getOrDefault(false)

    fun start(person: Long) = post {
        me = person.toInt()
        if (running) return@post
        running = true
        executor.scheduleWithFixedDelay({ post(::rotate) }, 0, TURN_MS, TimeUnit.MILLISECONDS)
    }

    fun stop() = post {
        running = false
        stopRadio()
        entries.clear()
        rings.clear()
    }

    fun shutdown() {
        stop()
        executor.shutdown()
    }

    /** The channel: positions from other channels are ignored, and on a private one they are encrypted. */
    fun setChannel(room: Int, key: ChannelKey?) = post {
        this.room = room
        this.key = key
        entries.clear()
        rings.clear()
        own = null
    }

    /** Scans more often while the people screen is open. */
    fun setFast(value: Boolean) = post {
        if (fastScan == value) return@post
        fastScan = value
        if (scanning) {
            stopScan()
            startScan()
        }
    }

    fun setOwn(fix: Fix?) = post {
        own = fix?.let { encode(RelayPacket.Location(me, Geo.time16(it.time), 0, it.lat, it.lon, it.accuracy)) }
    }

    /** Positions of people on this Wi-Fi, passed on to those beyond it. */
    fun setKnown(people: Map<Long, Fix>) = post {
        val now = System.currentTimeMillis()
        for ((person, fix) in people) {
            val id = person.toInt()
            if (id == me) continue
            val bytes = encode(RelayPacket.Location(id, Geo.time16(fix.time), 1, fix.lat, fix.lon, fix.accuracy)) ?: continue
            val old = entries[id]
            if (old == null || old.time < fix.time) entries[id] = Entry(bytes, fix.time)
        }
        entries.values.removeAll { now - it.time > KEEP_MS }
    }

    fun ring(target: Long) = post {
        val now = System.currentTimeMillis()
        encode(RelayPacket.Ring(me, Geo.time16(now), 0, target.toInt()))?.let { rings[target.toInt()] = Entry(it, now) }
    }

    private fun encode(packet: RelayPacket): ByteArray? = if (room == 0) null else RelayPacket.encode(packet, room, key)

    /** Every turn, the next message is advertised: own position, then rings, then others' positions. */
    private fun rotate() {
        if (!running) return
        if (!permitted() || !enabled) {
            stopRadio()
            return
        }
        if (!scanning) startScan()
        val now = System.currentTimeMillis()
        rings.values.removeAll { now - it.time > RING_MS }
        val queue = buildList {
            own?.let(::add)
            addAll(rings.values.map { it.bytes })
            addAll(entries.values.sortedByDescending { it.time }.take(MAX_ENTRIES).map { it.bytes })
        }
        if (queue.isEmpty()) return
        advertise(queue[turn++ % queue.size])
    }

    @SuppressLint("MissingPermission")
    private fun advertise(bytes: ByteArray) {
        val adapter = manager?.adapter ?: return
        val advertiser = adapter.bluetoothLeAdvertiser ?: return
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceData(SERVICE, bytes)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val set = advertisingSet as? AdvertisingSet
                if (set != null) {
                    set.setAdvertisingData(data)
                } else if (!startingSet) {
                    startingSet = true
                    val parameters = AdvertisingSetParameters.Builder()
                        .setLegacyMode(true)
                        .setConnectable(false)
                        .setScannable(false)
                        .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
                        .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
                        .build()
                    advertiser.startAdvertisingSet(parameters, data, null, null, null, setCallback as AdvertisingSetCallback)
                }
            } else {
                legacyCallback?.let { advertiser.stopAdvertising(it) }
                val callback = object : AdvertiseCallback() {}
                legacyCallback = callback
                val settings = AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                    .setConnectable(false)
                    .build()
                advertiser.startAdvertising(settings, data, callback)
            }
        } catch (e: RuntimeException) {
            // Bluetooth turned off or busy; the next turn tries again.
        }
    }

    // Android 8 and newer; typed loosely so older versions never load the class.
    private val setCallback: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) newSetCallback() else null

    @RequiresApi(Build.VERSION_CODES.O)
    private fun newSetCallback() = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(advertisingSet: AdvertisingSet?, txPower: Int, status: Int) {
            post {
                startingSet = false
                if (status == ADVERTISE_SUCCESS && running) this@BleRelay.advertisingSet = advertisingSet
            }
        }

        override fun onAdvertisingSetStopped(advertisingSet: AdvertisingSet?) {
            post { if (this@BleRelay.advertisingSet === advertisingSet) this@BleRelay.advertisingSet = null }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        val scanner = manager?.adapter?.bluetoothLeScanner ?: return
        // A filter is required for scanning to go on with the screen off.
        val filter = ScanFilter.Builder().setServiceData(SERVICE, ByteArray(0), ByteArray(0)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(if (fastScan) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_BALANCED)
            .build()
        try {
            scanner.startScan(listOf(filter), settings, scanCallback)
            scanning = true
        } catch (e: RuntimeException) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        scanning = false
        runCatching { manager?.adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    @SuppressLint("MissingPermission")
    private fun stopRadio() {
        stopScan()
        runCatching {
            val advertiser = manager?.adapter?.bluetoothLeAdvertiser
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (advertisingSet != null || startingSet) (setCallback as? AdvertisingSetCallback)?.let { advertiser?.stopAdvertisingSet(it) }
                advertisingSet = null
                startingSet = false
            } else {
                legacyCallback?.let { advertiser?.stopAdvertising(it) }
                legacyCallback = null
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            val bytes = result?.scanRecord?.getServiceData(SERVICE) ?: return
            val rssi = result.rssi
            post { received(bytes, rssi) }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>?) {
            results?.forEach { onScanResult(0, it) }
        }

        override fun onScanFailed(errorCode: Int) {
            post { scanning = false }
        }
    }

    private fun received(bytes: ByteArray, rssi: Int) {
        if (room == 0) return
        val packet = RelayPacket.decode(bytes, room, key) ?: return
        if (packet.person == me) return
        val now = System.currentTimeMillis()
        val time = Geo.fromTime16(packet.time16, now)
        when (packet) {
            is RelayPacket.Location -> {
                if (packet.hops == 0) onSignal(packet.person.toLong(), rssi)
                val old = entries[packet.person]
                if (old != null && old.time >= time) return
                RelayPacket.relayed(bytes)?.let { entries[packet.person] = Entry(it, time) }
                onLocation(packet.person.toLong(), Fix(packet.lat, packet.lon, packet.accuracy, time), packet.hops + 1)
            }
            is RelayPacket.Ring -> {
                if (now - time > RING_MS) return
                val ringKey = (packet.person.toLong() shl 32) or (packet.target.toLong() and 0xFFFFFFFFL)
                if ((seenRings[ringKey] ?: 0L) >= time) return
                seenRings[ringKey] = time
                seenRings.values.removeAll { now - it > RING_MS }
                if (packet.target == me) {
                    onRing(packet.target.toLong(), packet.person.toLong())
                } else {
                    RelayPacket.relayed(bytes)?.let { rings[packet.target] = Entry(it, time) }
                }
            }
        }
    }

    private fun permitted(): Boolean {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return needed.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun post(task: () -> Unit) {
        try {
            executor.execute {
                try {
                    task()
                } catch (e: RuntimeException) {
                }
            }
        } catch (e: RejectedExecutionException) {
        }
    }

    companion object {
        private val SERVICE: ParcelUuid = ParcelUuid.fromString("0000fe7a-0000-1000-8000-00805f9b34fb")
        private const val TURN_MS = 700L
        private const val KEEP_MS = 10 * 60 * 1000L
        private const val RING_MS = 30_000L
        private const val MAX_ENTRIES = 30
    }
}
