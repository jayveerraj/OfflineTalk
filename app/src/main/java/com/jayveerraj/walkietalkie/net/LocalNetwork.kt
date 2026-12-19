package com.jayveerraj.walkietalkie.net

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** An IPv4 address of this phone on a local network. */
data class LocalAddress(val address: Inet4Address, val prefixLength: Int, val interfaceName: String, val broadcast: Inet4Address?) {
    val ip: String get() = address.hostAddress ?: ""
}

object LocalNetwork {
    // VPN, mobile data and virtual interfaces can't reach phones on the same Wi-Fi.
    private val skipped = listOf("tun", "ppp", "rmnet", "ccmni", "dummy", "lo", "v4-", "clat", "ipsec", "veth", "docker")
    private val everyone: InetAddress = InetAddress.getByAddress(byteArrayOf(-1, -1, -1, -1))

    /** Local network addresses, Wi-Fi first. */
    fun addresses(): List<LocalAddress> {
        val result = ArrayList<LocalAddress>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
        for (iface in interfaces) {
            val up = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
            if (!up || skipped.any { iface.name.startsWith(it) }) continue
            for (address in iface.interfaceAddresses) {
                val ip = address.address as? Inet4Address ?: continue
                if (ip.isLoopbackAddress || ip.isLinkLocalAddress) continue
                result.add(LocalAddress(ip, address.networkPrefixLength.toInt(), iface.name, address.broadcast as? Inet4Address))
            }
        }
        return result.sortedBy { if (it.interfaceName.startsWith("wlan")) 0 else 1 }
    }

    /** Where a broadcast reaches every phone: each network's broadcast address, and 255.255.255.255. */
    fun broadcastTargets(addresses: List<LocalAddress> = addresses()): List<InetAddress> =
        (addresses.mapNotNull { it.broadcast ?: directedBroadcast(it) } + everyone).distinct()

    /** The other addresses of the /24 around [address] (or the smaller subnet, if it is smaller). */
    fun subnetHosts(address: LocalAddress): List<InetAddress> {
        val bytes = address.address.address
        val own = bytes[3].toInt() and 0xFF
        val prefix = address.prefixLength.coerceIn(24, 30)
        val size = 1 shl (32 - prefix)
        val start = own and (size - 1).inv()
        return (start + 1 until start + size - 1)
            .filter { it != own }
            .map { InetAddress.getByAddress(byteArrayOf(bytes[0], bytes[1], bytes[2], it.toByte())) }
    }

    internal fun directedBroadcast(address: LocalAddress): InetAddress? {
        if (address.prefixLength !in 8..30) return null
        val ip = address.address.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        val hostBits = (1L shl (32 - address.prefixLength)) - 1
        val value = ip or hostBits
        return InetAddress.getByAddress(ByteArray(4) { ((value shr (24 - 8 * it)) and 0xFF).toByte() })
    }
}
