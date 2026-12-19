package com.jayveerraj.walkietalkie.net

import com.jayveerraj.walkietalkie.chat.ChatEntry
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** The fixed part at the start of every packet. On private channels it is authenticated, but not encrypted. */
data class Header(val type: Int, val room: Int, val sender: Long, val seq: Int)

/** Where a phone is, from its GPS: [accuracy] in metres, [ageSeconds] since the fix. */
data class Position(val lat: Double, val lon: Double, val accuracy: Int, val ageSeconds: Int)

/** A short summary of the chat messages a phone has on this channel; different summaries mean one phone is missing some. */
data class ChatDigest(val count: Int, val hash: Int)

sealed interface Message {
    /**
     * "I'm here": sent every few seconds, with the addresses of the other phones this one knows.
     * [flags]: [Packets.FLAG_IN_CALL], [Packets.FLAG_VIDEO], [Packets.FLAG_HAS_MAP]. [person] stays the
     * same across restarts. [battery] is 0 to 100, or -1 when unknown.
     */
    data class Hello(
        val name: String,
        val peers: List<Inet4Address>,
        val flags: Int = 0,
        val person: Long = 0,
        val position: Position? = null,
        val digest: ChatDigest? = null,
        val battery: Int = -1,
    ) : Message

    /** [index] counts the frames of one transmission ([burst]), so the receiver can put them in order. */
    class Audio(val burst: Int, val index: Int, val codec: Int, val data: ByteArray) : Message

    /** The talk button was released. */
    data class End(val burst: Int) : Message

    /** The radio was turned off. */
    data object Bye : Message

    /** Setting up a call with [target]: an offer or answer (a WebRTC session description), or hanging up. Sent over TCP, as it is large. */
    data class Signal(val target: Long, val kind: Int, val payload: String) : Message

    /** Makes the phone of [target] (a person ID) ring loudly, to find each other in a crowd. */
    data class Ring(val target: Long) : Message

    /** Chat messages, new or missing on the receiving phone. Sent over TCP. */
    class Chat(val entries: List<ChatEntry>) : Message

    /** The chat messages a phone has, so the other sends the ones it is missing. Sent over TCP. */
    class Have(val ids: LongArray) : Message
}

/**
 * The packet format, for UDP (and TCP for calls and chat). All numbers are big-endian.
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
    const val RING = 6
    const val CHAT = 7
    const val HAVE = 8
    const val SIGNAL_OFFER = 1
    const val SIGNAL_ANSWER = 2
    const val SIGNAL_HANGUP = 3
    const val FLAG_IN_CALL = 1
    const val FLAG_VIDEO = 2
    const val FLAG_HAS_MAP = 4
    const val CODEC_ULAW_16K = 1
    const val MAX_NAME_BYTES = 60
    const val MAX_GOSSIP = 16
    private const val VERSION = 1
    private const val MAGIC_0 = 'W'.code.toByte()
    private const val MAGIC_1 = 'T'.code.toByte()
    private const val PRIVATE_BIT = 0x40000000

    // Optional parts at the end of a hello: type, length, data. Older versions skip them.
    private const val EXTRA_PERSON = 1
    private const val EXTRA_POSITION = 2
    private const val EXTRA_DIGEST = 3
    private const val EXTRA_BATTERY = 4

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
        if (type !in HELLO..HAVE) return null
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
        is Message.Ring -> RING
        is Message.Chat -> CHAT
        is Message.Have -> HAVE
    }

    private fun body(message: Message): ByteArray = when (message) {
        is Message.Hello -> hello(message)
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
        is Message.Ring -> ByteBuffer.allocate(8).putLong(message.target).array()
        is Message.Chat -> ChatEntry.encode(message.entries)
        is Message.Have -> ByteBuffer.allocate(4 + 8 * message.ids.size).putInt(message.ids.size).apply { message.ids.forEach { putLong(it) } }.array()
    }

    private fun hello(message: Message.Hello): ByteArray {
        val name = truncateUtf8(message.name, MAX_NAME_BYTES)
        val peers = message.peers.take(MAX_GOSSIP)
        val buffer = ByteBuffer.allocate(3 + name.size + 4 * peers.size + 64)
            .put(message.flags.toByte())
            .put(name.size.toByte()).put(name)
            .put(peers.size.toByte())
        peers.forEach { buffer.put(it.address) }
        if (message.person != 0L) buffer.put(EXTRA_PERSON.toByte()).put(8).putLong(message.person)
        message.position?.let {
            buffer.put(EXTRA_POSITION.toByte()).put(12)
                .putInt((it.lat * 1e7).roundToInt()).putInt((it.lon * 1e7).roundToInt())
                .putShort(it.accuracy.coerceIn(0, 65535).toShort()).putShort(it.ageSeconds.coerceIn(0, 65535).toShort())
        }
        message.digest?.let { buffer.put(EXTRA_DIGEST.toByte()).put(6).putShort(it.count.coerceIn(0, 65535).toShort()).putInt(it.hash) }
        if (message.battery in 0..100) buffer.put(EXTRA_BATTERY.toByte()).put(1).put(message.battery.toByte())
        return buffer.array().copyOf(buffer.position())
    }

    private fun parse(type: Int, buffer: ByteBuffer): Message? = when (type) {
        HELLO -> parseHello(buffer)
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
        RING -> Message.Ring(buffer.getLong())
        CHAT -> Message.Chat(ChatEntry.decode(buffer))
        HAVE -> {
            val count = buffer.getInt()
            require(count in 0..buffer.remaining() / 8)
            Message.Have(LongArray(count) { buffer.getLong() })
        }
        else -> null
    }

    private fun parseHello(buffer: ByteBuffer): Message.Hello {
        val flags = buffer.get().toInt() and 0xFF
        val name = ByteArray(buffer.get().toInt() and 0xFF).also { buffer.get(it) }
        val count = buffer.get().toInt() and 0xFF
        val peers = (0 until count.coerceAtMost(MAX_GOSSIP)).map {
            InetAddress.getByAddress(ByteArray(4).also { ip -> buffer.get(ip) }) as Inet4Address
        }
        var person = 0L
        var position: Position? = null
        var digest: ChatDigest? = null
        var battery = -1
        while (buffer.remaining() >= 2) {
            val extra = buffer.get().toInt() and 0xFF
            val size = buffer.get().toInt() and 0xFF
            if (buffer.remaining() < size) break
            val data = ByteBuffer.wrap(ByteArray(size).also { buffer.get(it) })
            when {
                extra == EXTRA_PERSON && size >= 8 -> person = data.getLong()
                extra == EXTRA_POSITION && size >= 12 -> {
                    val lat = data.getInt() / 1e7
                    val lon = data.getInt() / 1e7
                    val accuracy = data.getShort().toInt() and 0xFFFF
                    val age = data.getShort().toInt() and 0xFFFF
                    if (lat in -90.0..90.0 && lon in -180.0..180.0) position = Position(lat, lon, accuracy, age)
                }
                extra == EXTRA_DIGEST && size >= 6 -> digest = ChatDigest(data.getShort().toInt() and 0xFFFF, data.getInt())
                extra == EXTRA_BATTERY && size >= 1 -> battery = (data.get().toInt() and 0xFF).takeIf { it <= 100 } ?: -1
            }
        }
        return Message.Hello(String(name, Charsets.UTF_8), peers, flags, person, position, digest, battery)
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
