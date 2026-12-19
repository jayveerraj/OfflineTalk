package com.jayveerraj.walkietalkie.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

/**
 * Records while the talk button is held and hands over 40 ms frames. The microphone is only open
 * between [start] and [stop]. [onDone] runs on the recording thread after the last frame.
 */
class Recorder(
    private val onFrame: (ShortArray) -> Unit,
    private val onDone: () -> Unit,
    private val onError: () -> Unit,
) {
    @Volatile private var active = false

    fun start() {
        active = true
        Thread(::record, "recorder").start()
    }

    fun stop() {
        active = false
    }

    /** The caller has checked the microphone permission. */
    @SuppressLint("MissingPermission")
    private fun record() {
        val record = open(MediaRecorder.AudioSource.VOICE_COMMUNICATION) ?: open(MediaRecorder.AudioSource.MIC)
        if (record == null) {
            active = false
            onError()
            onDone()
            return
        }
        try {
            record.startRecording()
            val frame = ShortArray(Voice.FRAME_SAMPLES)
            while (active) {
                var filled = 0
                while (filled < frame.size && active) {
                    val read = record.read(frame, filled, frame.size - filled)
                    if (read <= 0) {
                        active = false
                        onError()
                        break
                    }
                    filled += read
                }
                if (filled == frame.size) onFrame(frame.copyOf())
            }
        } catch (e: RuntimeException) {
            onError()
        } finally {
            runCatching { record.stop() }
            record.release()
            onDone()
        }
    }

    @SuppressLint("MissingPermission")
    private fun open(source: Int): AudioRecord? {
        val minimum = AudioRecord.getMinBufferSize(Voice.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) return null
        val record = runCatching {
            AudioRecord(
                source,
                Voice.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minimum, Voice.FRAME_SAMPLES * 2 * 4),
            )
        }.getOrNull() ?: return null
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        return record
    }
}
