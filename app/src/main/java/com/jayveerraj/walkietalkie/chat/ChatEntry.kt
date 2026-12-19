package com.jayveerraj.walkietalkie.chat

import java.nio.ByteBuffer

/**
 * One chat message. [id] is random and the same on every phone, so copies are recognised. [sender]
 * is the person ID of whoever wrote it, [time] their clock in milliseconds. A voice message has
 * [kind] [VOICE] and its sound in [audio] (AAC); [audio] is null in lists, where only [durationMs] is needed.
 */
class ChatEntry(
    val id: Long,
    val sender: Long,
    val name: String,
    val time: Long,
    val kind: Int,
    val text: String,
    val audio: ByteArray?,
    val durationMs: Int,
) {
    val isVoice: Boolean get() = kind == VOICE

    fun withoutAudio() = ChatEntry(id, sender, name, time, kind, text, null, durationMs)

    override fun equals(other: Any?) = other is ChatEntry && other.id == id && other.sender == sender && other.name == name &&
        other.time == time && other.kind == kind && other.text == text && other.durationMs == durationMs &&
        (other.audio?.contentEquals(audio ?: ByteArray(0)) ?: (audio == null))

    override fun hashCode() = id.hashCode()

    companion object {
        const val TEXT = 1
        const val VOICE = 2
        const val MAX_TEXT = 4000
        const val MAX_AUDIO = 1024 * 1024

        fun encode(entries: List<ChatEntry>): ByteArray {
            val parts = entries.map { entry ->
                val name = entry.name.take(60).toByteArray(Charsets.UTF_8)
                val text = entry.text.take(MAX_TEXT).toByteArray(Charsets.UTF_8)
                val audio = entry.audio ?: ByteArray(0)
                ByteBuffer.allocate(29 + 1 + name.size + 4 + text.size + 4 + audio.size)
                    .putLong(entry.id).putLong(entry.sender).putLong(entry.time).put(entry.kind.toByte()).putInt(entry.durationMs)
                    .put(name.size.toByte()).put(name)
                    .putInt(text.size).put(text)
                    .putInt(audio.size).put(audio)
                    .array()
            }
            val buffer = ByteBuffer.allocate(2 + parts.sumOf { it.size }).putShort(parts.size.toShort())
            parts.forEach { buffer.put(it) }
            return buffer.array()
        }

        fun decode(buffer: ByteBuffer): List<ChatEntry> {
            val count = buffer.getShort().toInt() and 0xFFFF
            return List(count) {
                val id = buffer.getLong()
                val sender = buffer.getLong()
                val time = buffer.getLong()
                val kind = buffer.get().toInt() and 0xFF
                val duration = buffer.getInt()
                val name = String(ByteArray(buffer.get().toInt() and 0xFF).also { buffer.get(it) }, Charsets.UTF_8)
                val textSize = buffer.getInt()
                require(textSize in 0..buffer.remaining())
                val text = String(ByteArray(textSize).also { buffer.get(it) }, Charsets.UTF_8)
                val audioSize = buffer.getInt()
                require(audioSize in 0..minOf(MAX_AUDIO, buffer.remaining()))
                val audio = if (audioSize == 0) null else ByteArray(audioSize).also { buffer.get(it) }
                require(kind == TEXT || kind == VOICE)
                ChatEntry(id, sender, name, time, kind, text, audio, duration)
            }
        }

        /** Same count and hash on two phones means they (almost certainly) have the same messages. */
        fun digest(ids: Collection<Long>): Pair<Int, Int> {
            var hash = 0L
            for (id in ids) hash = hash xor (id * -0x61c8864680b583ebL)
            return ids.size to (hash xor (hash ushr 32)).toInt()
        }
    }
}
