package com.jayveerraj.walkietalkie.net

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor

/**
 * The key of a private channel, made from its code. Everyone with the same code gets the same key,
 * so they can hear each other; without the code, packets can't be read or faked.
 */
class ChannelKey private constructor(
    val code: String,
    private val key: SecretKeySpec,
    val room: Int,
    private val relayKey: SecretKeySpec,
    private val relayMacKey: ByteArray,
) {

    /** AES-256-GCM. The nonce is the sender's random ID and its packet counter, so it is never reused. */
    fun seal(header: ByteArray, plain: ByteArray, sender: Long, seq: Int): ByteArray {
        val cipher = ciphers.get()!!
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(sender, seq)))
        cipher.updateAAD(header)
        return cipher.doFinal(plain)
    }

    fun open(header: ByteArray, data: ByteArray, offset: Int, length: Int, sender: Long, seq: Int): ByteArray? = runCatching {
        val cipher = ciphers.get()!!
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(sender, seq)))
        cipher.updateAAD(header)
        cipher.doFinal(data, offset, length)
    }.getOrNull()

    /**
     * For the tiny Bluetooth relay messages, where GCM's 16-byte tag doesn't fit: AES-CTR with the
     * (unique per person and second) header as counter start, and a 4-byte HMAC over header and data.
     */
    fun relaySeal(header: ByteArray, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.ENCRYPT_MODE, relayKey, IvParameterSpec(relayIv(header))) }
        val encrypted = cipher.doFinal(plain)
        return encrypted + relayMac(header, encrypted)
    }

    fun relayOpen(header: ByteArray, data: ByteArray): ByteArray? {
        if (data.size < RELAY_MAC) return null
        val encrypted = data.copyOfRange(0, data.size - RELAY_MAC)
        if (!MessageDigest.isEqual(relayMac(header, encrypted), data.copyOfRange(data.size - RELAY_MAC, data.size))) return null
        return Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.DECRYPT_MODE, relayKey, IvParameterSpec(relayIv(header))) }.doFinal(encrypted)
    }

    private fun relayIv(header: ByteArray) = header.copyOf(16)

    private fun relayMac(header: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(relayMacKey, "HmacSHA256")) }.run {
            update(header)
            doFinal(data)
        }.copyOf(RELAY_MAC)

    companion object {
        const val MIN_LENGTH = 6
        const val MAX_LENGTH = 40
        const val RELAY_MAC = 4
        private const val ITERATIONS = 100_000
        private const val TAG_BITS = 128
        private val SALT = "WalkieTalkie private channel v1".toByteArray()
        // No 0/O or 1/I, so a code read out loud or typed is not mistaken.
        private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        private const val GENERATED_LENGTH = 12

        // Cipher objects aren't thread-safe; sending and receiving run on different threads.
        private val ciphers = object : ThreadLocal<Cipher>() {
            override fun initialValue(): Cipher = Cipher.getInstance("AES/GCM/NoPadding")
        }

        /** Slow on purpose (about a second on an old phone), so a short code can't be guessed quickly. */
        fun derive(code: String): ChannelKey {
            val normalized = normalize(code)
            require(normalized.length >= MIN_LENGTH)
            val master = pbkdf2(normalized.toByteArray(Charsets.UTF_8), SALT, ITERATIONS, 32)
            val encryption = hmac(master, "encryption")
            val room = ByteBuffer.wrap(hmac(master, "room")).getInt()
            return ChannelKey(
                normalized,
                SecretKeySpec(encryption, "AES"),
                Packets.privateRoom(room),
                SecretKeySpec(hmac(master, "relay-encryption").copyOf(16), "AES"),
                hmac(master, "relay-authentication"),
            )
        }

        /** Codes are compared without case, spaces or dashes, as people type them differently. */
        fun normalize(code: String): String = code.uppercase(Locale.ROOT).filter { it.isLetterOrDigit() }.take(MAX_LENGTH)

        /** A random code like K7QM-4XHT-PR9W: 60 bits. */
        fun generate(random: SecureRandom = SecureRandom()): String =
            String(CharArray(GENERATED_LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })

        /** Groups of four for reading out loud. */
        fun format(code: String): String = code.chunked(4).joinToString("-")

        internal fun pbkdf2(password: ByteArray, salt: ByteArray, iterations: Int, length: Int): ByteArray {
            // Written out because PBKDF2WithHmacSHA256 is missing on Android 7.
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password, "HmacSHA256")) }
            val out = ByteArray(length)
            var block = 1
            var position = 0
            while (position < length) {
                mac.update(salt)
                var u = mac.doFinal(ByteBuffer.allocate(4).putInt(block).array())
                val t = u.copyOf()
                repeat(iterations - 1) {
                    u = mac.doFinal(u)
                    for (i in t.indices) t[i] = t[i] xor u[i]
                }
                val count = minOf(t.size, length - position)
                System.arraycopy(t, 0, out, position, count)
                position += count
                block++
            }
            return out
        }

        private fun hmac(key: ByteArray, label: String): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(label.toByteArray())

        private fun nonce(sender: Long, seq: Int) = ByteBuffer.allocate(12).putLong(sender).putInt(seq).array()
    }
}

/** Drops copies of packets already received, so recorded packets can't be played back into a private channel. */
class ReplayWindow {
    private var highest = -1L
    private var seen = 0L

    fun accept(seq: Int): Boolean {
        val value = seq.toLong() and 0xFFFFFFFFL
        if (highest < 0 || value > highest) {
            val shift = if (highest < 0) 64 else value - highest
            seen = if (shift >= 64) 1L else (seen shl shift.toInt()) or 1L
            highest = value
            return true
        }
        val age = highest - value
        if (age >= 64) return false
        val bit = 1L shl age.toInt()
        if (seen and bit != 0L) return false
        seen = seen or bit
        return true
    }
}
