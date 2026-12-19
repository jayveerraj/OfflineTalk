package com.jayveerraj.walkietalkie

import com.jayveerraj.walkietalkie.net.ChannelKey
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

enum class WifiSecurity { OPEN, WPA, SAE }

data class WifiCredentials(val ssid: String, val password: String?, val security: WifiSecurity)

/**
 * What the invite QR code holds: the channel (or private channel code), the hotspot to join when
 * this phone hosts one, and this phone's addresses for networks that block discovery.
 */
data class JoinCode(
    val channel: Int? = null,
    val privateCode: String? = null,
    val wifi: WifiCredentials? = null,
    val hosts: List<String> = emptyList(),
) {
    fun encode(): String = buildList {
        privateCode?.let { add("k=${enc(it)}") } ?: channel?.let { add("c=$it") }
        wifi?.let {
            add("s=${enc(it.ssid)}")
            it.password?.let { password -> add("p=${enc(password)}") }
            add("t=${it.security.name.lowercase()}")
        }
        if (hosts.isNotEmpty()) add("h=${hosts.joinToString(",")}")
    }.joinToString("&", prefix = "$SCHEME://join?")

    companion object {
        const val SCHEME = "walkietalkie"
        const val CHANNELS = 16
        private val ipv4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

        /** An invite from this app, or a standard Wi-Fi QR code (as shown by a phone's hotspot settings). */
        fun parse(text: String): JoinCode? {
            val trimmed = text.trim()
            WifiQr.parse(trimmed)?.let { return JoinCode(wifi = it) }
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            if (uri.scheme != SCHEME || uri.host != "join") return null
            val query = uri.rawQuery?.split('&')?.associate {
                val eq = it.indexOf('=')
                if (eq < 0) it to "" else it.substring(0, eq) to runCatching { URLDecoder.decode(it.substring(eq + 1), "UTF-8") }.getOrDefault("")
            } ?: return null
            val channel = query["c"]?.toIntOrNull()?.takeIf { it in 1..CHANNELS }
            val code = query["k"]?.let(ChannelKey::normalize)?.takeIf { it.length >= ChannelKey.MIN_LENGTH }
            val wifi = query["s"]?.takeIf { it.isNotEmpty() }?.let { ssid ->
                val password = query["p"]?.takeIf { it.isNotEmpty() }
                val security = if (password == null) WifiSecurity.OPEN else if (query["t"] == "sae") WifiSecurity.SAE else WifiSecurity.WPA
                WifiCredentials(ssid, password, security)
            }
            val hosts = query["h"]?.split(',')?.filter { ipv4.matches(it) && it.split('.').all { part -> part.toInt() <= 255 } }.orEmpty()
            if (channel == null && code == null && wifi == null) return null
            return JoinCode(channel, code, wifi, hosts)
        }

        private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
    }
}

/** The standard Wi-Fi QR code ("WIFI:T:WPA;S:name;P:password;;"), which phone cameras can join too. */
object WifiQr {
    fun encode(wifi: WifiCredentials): String {
        val type = when (wifi.security) {
            WifiSecurity.OPEN -> "nopass"
            WifiSecurity.WPA -> "WPA"
            WifiSecurity.SAE -> "SAE"
        }
        val password = wifi.password?.let { "P:${escape(it)};" } ?: ""
        return "WIFI:T:$type;S:${escape(wifi.ssid)};$password;"
    }

    fun parse(text: String): WifiCredentials? {
        if (!text.startsWith("WIFI:", ignoreCase = true)) return null
        val fields = HashMap<String, String>()
        val current = StringBuilder()
        var key: String? = null
        var i = 5
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\\' && i + 1 < text.length -> {
                    current.append(text[i + 1])
                    i++
                }
                c == ':' && key == null -> {
                    key = current.toString().uppercase()
                    current.clear()
                }
                c == ';' -> {
                    key?.let { fields[it] = current.toString() }
                    key = null
                    current.clear()
                }
                else -> current.append(c)
            }
            i++
        }
        key?.let { fields[it] = current.toString() }
        val ssid = fields["S"]?.takeIf { it.isNotEmpty() } ?: return null
        val password = fields["P"]?.takeIf { it.isNotEmpty() }
        val security = when {
            password == null -> WifiSecurity.OPEN
            fields["T"].equals("SAE", ignoreCase = true) || fields["T"].equals("WPA3", ignoreCase = true) -> WifiSecurity.SAE
            else -> WifiSecurity.WPA
        }
        return WifiCredentials(ssid, password, security)
    }

    private fun escape(value: String) = buildString {
        for (c in value) {
            if (c in "\\;,:\"") append('\\')
            append(c)
        }
    }
}
