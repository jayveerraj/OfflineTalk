package com.jayveerraj.walkietalkie.people

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import androidx.core.location.GnssStatusCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.Executors

/**
 * This phone's position from its GPS, which needs no internet or mobile network. Without internet
 * the first position can take a minute or more outdoors; after that it updates every couple of seconds.
 */
class LocationTracker(private val context: Context) {
    val fix = MutableStateFlow<Fix?>(null)
    /** Satellites used for the position, or null while not tracking. */
    val satellites = MutableStateFlow<Int?>(null)

    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "location").apply { isDaemon = true } }
    private var running = false
    private var best: Location? = null

    private val listener = LocationListenerCompat { location -> accept(location) }

    private val gnss = object : GnssStatusCompat.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatusCompat) {
            satellites.value = (0 until status.satelliteCount).count { status.usedInFix(it) }
        }
    }

    val permitted: Boolean
        get() = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Location is turned on in the phone's settings. */
    val enabled: Boolean get() = LocationManagerCompat.isLocationEnabled(manager)

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start() {
        if (running || !permitted) return
        running = true
        satellites.value = 0
        val request = LocationRequestCompat.Builder(INTERVAL_MS)
            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(INTERVAL_MS / 2)
            .build()
        // GPS works anywhere outdoors; the network provider helps indoors where it has data.
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (runCatching { manager.allProviders.contains(provider) }.getOrDefault(false)) {
                runCatching { LocationManagerCompat.requestLocationUpdates(manager, provider, request, executor, listener) }
            }
        }
        runCatching { LocationManagerCompat.registerGnssStatusCallback(manager, executor, gnss) }
        runCatching { manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()?.let(::accept)
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        runCatching { LocationManagerCompat.removeUpdates(manager, listener) }
        runCatching { LocationManagerCompat.unregisterGnssStatusCallback(manager, gnss) }
        satellites.value = null
    }

    private fun accept(location: Location) {
        val current = best
        // A newer position wins unless it is much less accurate than a recent one.
        val newer = current == null || location.time > current.time + STALE_MS ||
            (location.time >= current.time && location.accuracy <= current.accuracy * 2 + 10)
        if (!newer) return
        best = location
        fix.value = Fix(location.latitude, location.longitude, location.accuracy.toInt().coerceAtLeast(1), location.time)
    }

    private companion object {
        const val INTERVAL_MS = 2000L
        const val STALE_MS = 10_000L
    }
}
