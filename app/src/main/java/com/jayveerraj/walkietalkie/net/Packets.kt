package com.jayveerraj.walkietalkie.net

import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer

/** The fixed part at the start of every packet. On private channels it is authenticated, but not encrypted. */
data class Header(val type: Int, val room: Int, val sender: Long, val seq: Int)

sealed interface Message {
    /**
     * "I'm here": sent every few seconds, with the addresses of the other phones this one knows.
     * [flags]: [Packets.FLAG_IN_CALL], [Packets.FLAG_VIDEO].
     */
    data class Hello(val name: String, val peers: List<Inet4Address>, val flags: Int = 0) : Message

    /** [index] counts the frames of one transmission ([burst]), so the receiver can put them in order. */
    class Audio(val burst: Int, val index: Int, val codec: Int, val data: ByteArray) : Message

    /** The talk button was released. */
    data class End(val burst: Int) : Message

    /** The radio was turned off. */
    data object Bye : Message

    /** Setting up a call with [target]: an offer or answer (a WebRTC session description), or hanging up. Sent over TCP, as it is large. */
    data class Signal(val target: Long, val kind: Int, val payload: String) : Message
}

/**
 * The packet format, for UDP (and TCP for setting up calls). All numbers are big-endian.
 *
 * Header (20 bytes): "WT", version, type, room (4), sender (8), sequence number (4).
 * Room 1 to 16 are the public channels; private channels have bit 30 set and a room derived from
 * their code. On a private channel everything after the header is AES-GCM encrypted, with the header
 * as additional data.
 */
object Packets {
    const val PORT = 47474
    const val HEADER_SIZE = 20
    const val MAX_SIZE = 1400
    const val HELLO = 1
    const val AUDIO = 2
    const val END = 3
    const val BYE = 4
    const val SIGNAL = 5
    const val SIGNAL_OFFER = 1
    const val SIGNAL_ANSWER = 2
    const val SIGNAL_HANGUP = 3
    const val FLAG_IN_CALL = 1
    const val FLAG_VIDEO = 2
    const val CODEC_ULAW_16K = 1
    const val MAX_NAME_BYTES = 60
    const val MAX_GOSSIP = 16
    private const val VERSION = 1
    private const val MAGIC_0 = 'W'.code.toByte()
    private const val MAGIC_1 = 'T'.code.toByte()
    private const val PRIVATE_BIT = 0x40000000

    fun isPrivate(room: Int) = room and PRIVATE_BIT != 0

    fun privateRoom(tag: Int) = (tag and 0x3FFFFFFF) or PRIVATE_BIT

    fun encode(room: Int, sender: Long, seq: Int, message: Message, key: ChannelKey?): ByteArray {
        val header = ByteBuffer.allocate(HEADER_SIZE)
            .put(MAGIC_0).put(MAGIC_1).put(VERSION.toByte()).put(typeOf(message).toByte())
            .putInt(room).putLong(sender).putInt(seq)
            .array()
        val body = body(message)
        val payload = key?.seal(header, body, sender, seq) ?: body
        return header + payload
    }

    fun readHeader(bytes: ByteArray, length: Int): Header? {
        if (length < HEADER_SIZE || bytes[0] != MAGIC_0 || bytes[1] != MAGIC_1 || bytes[2] != VERSION.toByte()) return null
        val buffer = ByteBuffer.wrap(bytes, 3, HEADER_SIZE - 3)
        val type = buffer.get().toInt()
        if (type !in HELLO..SIGNAL) return null
        val room = buffer.getInt()
        if (room == 0) return null
        return Header(type, room, buffer.getLong(), buffer.getInt())
    }

    /** Null when the packet is damaged, or on a private channel was made without [key]. */
    fun decodeBody(header: Header, bytes: ByteArray, length: Int, key: ChannelKey?): Message? {
        if (isPrivate(header.room) != (key != null)) return null
        val body = if (key == null) {
            bytes.copyOfRange(HEADER_SIZE, length)
        } else {
            key.open(bytes.copyOfRange(0, HEADER_SIZE), bytes, HEADER_SIZE, length - HEADER_SIZE, header.sender, header.seq)
                ?: return null
        }
        return runCatching { parse(header.type, ByteBuffer.wrap(body)) }.getOrNull()
    }

    private fun typeOf(message: Message) = when (message) {
        is Message.Hello -> HELLO
        is Message.Audio -> AUDIO
        is Message.End -> END
        Message.Bye -> BYE
        is Message.Signal -> SIGNAL
    }

    private fun body(message: Message): ByteArray = when (message) {
        is Message.Hello -> {
            val name = truncateUtf8(message.name, MAX_NAME_BYTES)
            val peers = message.peers.take(MAX_GOSSIP)
            ByteBuffer.allocate(3 + name.size + 4 * peers.size)
                .put(message.flags.toByte())
                .put(name.size.toByte()).put(name)
                .put(peers.size.toByte())
                .apply { peers.forEach { put(it.address) } }
                .array()
        }
        is Message.Audio -> ByteBuffer.allocate(5 + message.data.size)
            .putShort(message.burst.toShort()).putShort(message.index.toShort()).put(message.codec.toByte())
            .put(message.data)
            .array()
        is Message.End -> ByteBuffer.allocate(2).putShort(message.burst.toShort()).array()
        Message.Bye -> ByteArray(0)
        is Message.Signal -> {
            val payload = message.payload.toByteArray(Charsets.UTF_8)
            ByteBuffer.allocate(9 + payload.size).putLong(message.target).put(message.kind.toByte()).put(payload).array()
        }
    }

    private fun parse(type: Int, buffer: ByteBuffer): Message? = when (type) {
        HELLO -> {
            val flags = buffer.get().toInt() and 0xFF
            val name = ByteArray(buffer.get().toInt() and 0xFF).also { buffer.get(it) }
            val count = buffer.get().toInt() and 0xFF
            val peers = (0 until count.coerceAtMost(MAX_GOSSIP)).map {
                InetAddress.getByAddress(ByteArray(4).also { ip -> buffer.get(ip) }) as Inet4Address
            }
            Message.Hello(String(name, Charsets.UTF_8), peers, flags)
        }
        AUDIO -> {
            val burst = buffer.getShort().toInt() and 0xFFFF
            val index = buffer.getShort().toInt() and 0xFFFF
            val codec = buffer.get().toInt() and 0xFF
            Message.Audio(burst, index, codec, ByteArray(buffer.remaining()).also { buffer.get(it) })
        }
        END -> Message.End(buffer.getShort().toInt() and 0xFFFF)
        BYE -> Message.Bye
        SIGNAL -> {
            val target = buffer.getLong()
            val kind = buffer.get().toInt() and 0xFF
            Message.Signal(target, kind, String(ByteArray(buffer.remaining()).also { buffer.get(it) }, Charsets.UTF_8))
        }
        else -> null
    }

    /** At most [max] bytes of UTF-8, without cutting a character in half. */
    internal fun truncateUtf8(text: String, max: Int): ByteArray {
        var end = text.length
        var bytes = text.toByteArray(Charsets.UTF_8)
        while (bytes.size > max && end > 0) {
            end--
            if (end > 0 && Character.isLowSurrogate(text[end])) end--
            bytes = text.substring(0, end).toByteArray(Charsets.UTF_8)
        }
        return bytes
    }
}
