package com.jayveerraj.walkietalkie.audio

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 16 kHz mono, sent in 40 ms frames: clear speech, and few enough packets for a busy hotspot. */
object Voice {
    const val SAMPLE_RATE = 16_000
    const val FRAME_SAMPLES = 640
    const val FRAME_MS = 40

    /** 0 to 1, for the level ring around the talk button. */
    fun level(frame: ShortArray): Float {
        if (frame.isEmpty()) return 0f
        var sum = 0.0
        for (s in frame) sum += s.toDouble() * s
        val rms = sqrt(sum / frame.size) / Short.MAX_VALUE
        return min(1.0, rms * 5).toFloat()
    }

    /** Two short rising tones, like a radio's "roger beep" at the end of a message. */
    val rogerBeep: ShortArray by lazy {
        tone(1000.0, 70) + ShortArray(SAMPLE_RATE * 25 / 1000) + tone(1500.0, 70) + ShortArray(SAMPLE_RATE * 60 / 1000)
    }

    private fun tone(frequency: Double, ms: Int): ShortArray {
        val count = SAMPLE_RATE * ms / 1000
        val fade = SAMPLE_RATE * 5 / 1000
        return ShortArray(count) { i ->
            val envelope = min(1.0, min(i, count - 1 - i).toDouble() / fade)
            (sin(2 * PI * frequency * i / SAMPLE_RATE) * 7000 * envelope).toInt().toShort()
        }
    }
}

/** G.711 μ-law: 8 bits per sample, simple and needs no native code. */
object MuLaw {
    private const val BIAS = 0x84
    private const val CLIP = 32635
    private val table = ShortArray(256) { decodeSlow(it.toByte()) }

    fun encode(samples: ShortArray): ByteArray = ByteArray(samples.size) { encode(samples[it]) }

    fun decode(data: ByteArray): ShortArray = ShortArray(data.size) { table[data[it].toInt() and 0xFF] }

    fun encode(sample: Short): Byte {
        var s = sample.toInt()
        val sign = if (s < 0) 0x80 else 0
        if (s < 0) s = -s
        if (s > CLIP) s = CLIP
        s += BIAS
        var exponent = 7
        var mask = 0x4000
        while (exponent > 0 && s and mask == 0) {
            exponent--
            mask = mask shr 1
        }
        val mantissa = (s shr (exponent + 3)) and 0x0F
        return (sign or (exponent shl 4) or mantissa).inv().toByte()
    }

    private fun decodeSlow(byte: Byte): Short {
        val u = byte.toInt().inv() and 0xFF
        val exponent = (u shr 4) and 0x07
        val mantissa = u and 0x0F
        val magnitude = (((mantissa shl 3) + BIAS) shl exponent) - BIAS
        return (if (u and 0x80 != 0) -magnitude else magnitude).toShort()
    }
}
