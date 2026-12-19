package com.jayveerraj.walkietalkie.relay

import com.jayveerraj.walkietalkie.net.ChannelKey
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * The tiny messages passed from phone to phone over Bluetooth (at most 24 bytes, to fit an ordinary
 * advertisement). Header (9 bytes): type and hop count, channel (low 16 bits), person, time (16-bit
 * seconds). Then a position or the person to ring. On a private channel the rest is encrypted and
 * followed by a 4-byte check; the hop count is left out of it, as relaying phones raise it.
 */
sealed interface RelayPacket {
    val person: Int
    val time16: Int
    val hops: Int

    data class Location(
        override val person: Int,
        override val time16: Int,
        override val hops: Int,
        val lat: Double,
        val lon: Double,
        val accuracy: Int,
    ) : RelayPacket

    /** [person] asks the phone of [target] to ring. */
    data class Ring(override val person: Int, override val time16: Int, override val hops: Int, val target: Int) : RelayPacket

    companion object {
        const val MAX_HOPS = 3
        private const val LOCATION = 1
        private const val RING = 2
        private const val HEADER = 9

        fun encode(packet: RelayPacket, room: Int, key: ChannelKey?): ByteArray {
            val type = if (packet is Location) LOCATION else RING
            val header = ByteBuffer.allocate(HEADER)
                .put(((type shl 4) or packet.hops.coerceIn(0, 15)).toByte())
                .putShort(room.toShort())
                .putInt(packet.person)
                .putShort(packet.time16.toShort())
                .array()
            val body = when (packet) {
                is Location -> ByteBuffer.allocate(9)
                    .putInt((packet.lat * 1e7).roundToInt()).putInt((packet.lon * 1e7).roundToInt())
                    .put((packet.accuracy / 2).coerceIn(0, 255).toByte())
                    .array()
                is Ring -> ByteBuffer.allocate(4).putInt(packet.target).array()
            }
            return header + (key?.relaySeal(authenticated(header), body) ?: body)
        }

        /** Null for other channels, damaged data, or (on a private channel) a wrong check. */
        fun decode(bytes: ByteArray, room: Int, key: ChannelKey?): RelayPacket? {
            if (bytes.size < HEADER) return null
            val header = ByteBuffer.wrap(bytes, 0, HEADER)
            val first = header.get().toInt() and 0xFF
            if ((header.getShort().toInt() and 0xFFFF) != (room and 0xFFFF)) return null
            val person = header.getInt()
            val time16 = header.getShort().toInt() and 0xFFFF
            val rest = bytes.copyOfRange(HEADER, bytes.size)
            val body = if (key == null) rest else key.relayOpen(authenticated(bytes.copyOf(HEADER)), rest) ?: return null
            val buffer = ByteBuffer.wrap(body)
            val hops = first and 0x0F
            return runCatching {
                when (first shr 4) {
                    LOCATION -> {
                        val lat = buffer.getInt() / 1e7
                        val lon = buffer.getInt() / 1e7
                        val accuracy = (buffer.get().toInt() and 0xFF) * 2
                        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) null else Location(person, time16, hops, lat, lon, accuracy)
                    }
                    RING -> Ring(person, time16, hops, buffer.getInt())
                    else -> null
                }
            }.getOrNull()
        }

        /** The same bytes with one more hop, for passing on. The check stays valid, as it leaves the hop count out. */
        fun relayed(bytes: ByteArray): ByteArray? {
            val hops = bytes[0].toInt() and 0x0F
            if (hops >= MAX_HOPS) return null
            return bytes.copyOf().also { it[0] = ((bytes[0].toInt() and 0xF0) or (hops + 1)).toByte() }
        }

        private fun authenticated(header: ByteArray) = header.copyOf().also { it[0] = (it[0].toInt() and 0xF0).toByte() }
    }
}
