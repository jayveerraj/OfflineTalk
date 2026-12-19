package com.jayveerraj.walkietalkie

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build

/**
 * Joins the Wi-Fi from a scanned QR code. Android 10 and newer ask the user to confirm and give the
 * app a private connection to it, which ends when the radio is turned off. Older versions add it
 * like a network joined in Settings.
 */
class WifiJoin(
    private val context: Context,
    private val onNetwork: (Network?) -> Unit,
    private val onFailed: () -> Unit,
) {
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun join(wifi: WifiCredentials) {
        release()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) joinModern(wifi) else joinLegacy(wifi)
        } catch (e: Exception) {
            // Invalid password length, missing permission or Wi-Fi turned off.
            release()
            onFailed()
        }
    }

    fun release() {
        callback?.let { runCatching { connectivity().unregisterNetworkCallback(it) } }
        if (callback != null) onNetwork(null)
        callback = null
    }

    private fun joinModern(wifi: WifiCredentials) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val specifier = WifiNetworkSpecifier.Builder().setSsid(wifi.ssid).apply {
            when (wifi.security) {
                WifiSecurity.OPEN -> Unit
                WifiSecurity.WPA -> setWpa2Passphrase(wifi.password ?: "")
                WifiSecurity.SAE -> setWpa3Passphrase(wifi.password ?: "")
            }
        }.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onNetwork(network)
            override fun onLost(network: Network) = onNetwork(null)
            override fun onUnavailable() {
                callback = null
                onFailed()
            }
        }
        callback = networkCallback
        connectivity().requestNetwork(request, networkCallback)
    }

    @Suppress("DEPRECATION", "MissingPermission")
    private fun joinLegacy(wifi: WifiCredentials) {
        val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        if (!manager.isWifiEnabled) manager.isWifiEnabled = true
        val config = WifiConfiguration().apply {
            SSID = "\"${wifi.ssid}\""
            if (wifi.password == null) allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE) else preSharedKey = "\"${wifi.password}\""
        }
        val id = manager.addNetwork(config)
        if (id == -1 || !manager.enableNetwork(id, true)) {
            onFailed()
            return
        }
        manager.reconnect()
    }

    private fun connectivity() = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
}
