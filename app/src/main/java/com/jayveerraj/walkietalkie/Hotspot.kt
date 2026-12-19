package com.jayveerraj.walkietalkie

import android.content.Context
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi

/**
 * This phone's own Wi-Fi network, for when there is no Wi-Fi around. Android's "local-only
 * hotspot": no internet, just a network the other phones can join. Name and password are random.
 */
@RequiresApi(Build.VERSION_CODES.O)
class Hotspot(
    private val context: Context,
    private val onChange: (WifiCredentials?) -> Unit,
    private val onError: (Int) -> Unit,
) {
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    /** The caller has checked the location (Android 12 and older) or nearby devices permission. */
    @Suppress("MissingPermission")
    fun start() {
        if (reservation != null) return
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val callback = object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(started: WifiManager.LocalOnlyHotspotReservation) {
                reservation = started
                onChange(credentials(started))
            }

            override fun onStopped() {
                reservation = null
                onChange(null)
            }

            override fun onFailed(reason: Int) {
                reservation = null
                onChange(null)
                onError(reason)
            }
        }
        try {
            wifi.startLocalOnlyHotspot(callback, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            // Missing permission, or Wi-Fi is off and can't be used.
            onError(ERROR_PERMISSION)
        }
    }

    fun stop() {
        reservation?.close()
        reservation = null
        onChange(null)
    }

    @Suppress("DEPRECATION")
    private fun credentials(started: WifiManager.LocalOnlyHotspotReservation): WifiCredentials {
        var security = WifiSecurity.WPA
        val (ssid, password) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val config = started.softApConfiguration
            // WPA3-only hotspots need WPA3 on the joining phone; the transition mode accepts WPA2 too.
            if (config.securityType == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE) security = WifiSecurity.SAE
            val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) config.wifiSsid?.toString() else config.ssid
            name to config.passphrase
        } else {
            started.wifiConfiguration?.SSID to started.wifiConfiguration?.preSharedKey
        }
        val pass = password?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() }
        return WifiCredentials(ssid?.removeSurrounding("\"") ?: "", pass, if (pass == null) WifiSecurity.OPEN else security)
    }

    companion object {
        const val ERROR_PERMISSION = -1
    }
}
