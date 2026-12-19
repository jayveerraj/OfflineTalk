package com.jayveerraj.walkietalkie.audio

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Plays what others say, one at a time like a real radio: whoever starts first is heard until
 * they stop. Uses the loudspeaker (or headphones) at media volume, and lowers music meanwhile.
 */
class Player(
    private val audio: AudioManager,
    private val beeps: () -> Boolean,
    private val listener: Listener,
) {
    interface Listener {
        /** Who is heard now, or null when nobody is. */
        fun onSpeaker(id: Long?)

        fun onLevel(level: Float)
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val buffer = JitterBuffer(PREFILL_FRAMES, MAX_DEPTH_FRAMES)
    private var speaker = 0L
    private var burst = -1
    private var session = 0
    private var ended = false
    private var muted = false
    private var firstPacketAt = 0L
    private var lastPacketAt = 0L
    @Volatile private var running = false
    private var thread: Thread? = null
    private var focus: Any? = null
    private val silence = ShortArray(Voice.FRAME_SAMPLES)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    fun start() {
        running = true
        thread = Thread(::loop, "player").apply { start() }
    }

    fun stop() {
        running = false
        lock.withLock { changed.signalAll() }
        thread?.join(1000)
        thread = null
    }

    /** While this phone talks, nothing is played (half duplex, like a radio), and a playing message is cut. */
    fun setMuted(value: Boolean) = lock.withLock {
        muted = value
        if (value) {
            buffer.reset()
            ended = true
        }
        changed.signalAll()
    }

    fun feed(sender: Long, burstId: Int, index: Int, pcm: ShortArray) {
        var started = false
        lock.withLock {
            if (muted || !running) return
            val now = now()
            when {
                speaker == 0L -> {
                    speaker = sender
                    started = true
                    newBurst(burstId, now)
                }
                speaker != sender -> return
                burst != burstId -> newBurst(burstId, now)
            }
            buffer.offer(index, pcm)
            lastPacketAt = now
            changed.signalAll()
        }
        if (started) listener.onSpeaker(sender)
    }

    fun end(sender: Long, burstId: Int) = lock.withLock {
        if (speaker == sender && burst == burstId) {
            ended = true
            changed.signalAll()
        }
    }

    private fun newBurst(burstId: Int, now: Long) {
        burst = burstId
        session++
        buffer.reset()
        ended = false
        firstPacketAt = now
    }

    private fun loop() {
        while (running) {
            val current = awaitBurst() ?: break
            try {
                play()
            } catch (e: RuntimeException) {
                // Audio output failed; drop this message and wait for the next.
                lock.withLock { buffer.reset() }
            }
            finishBurst(current)
        }
    }

    /** Waits until someone talks and a little audio is buffered. Returns the session to play. */
    private fun awaitBurst(): Int? = lock.withLock {
        while (running) {
            if (speaker != 0L && (buffer.primed || ended || now() - firstPacketAt >= PREFILL_WAIT_MS)) return session
            changed.await(PREFILL_WAIT_MS, TimeUnit.MILLISECONDS)
        }
        null
    }

    private fun play() {
        val track = createTrack() ?: run {
            // No audio output right now: drop this message instead of trying again for every frame.
            lock.withLock {
                buffer.reset()
                ended = true
            }
            return
        }
        requestFocus()
        var written = 0L
        try {
            track.play()
            while (running) {
                var frame: ShortArray?
                var done: Boolean
                lock.withLock {
                    frame = buffer.poll()
                    done = frame == null && buffer.isEmpty && (ended || now() - lastPacketAt > END_TIMEOUT_MS)
                }
                if (done) break
                val out = frame ?: run {
                    // Nothing has arrived: only fill with silence when the speaker is about to run dry.
                    if (written - track.playbackHeadPosition > Voice.FRAME_SAMPLES / 2) {
                        lock.withLock { changed.await(WAIT_STEP_MS, TimeUnit.MILLISECONDS) }
                        null
                    } else {
                        silence
                    }
                } ?: continue
                listener.onLevel(if (out === silence) 0f else Voice.level(out))
                written += track.write(out, 0, out.size).coerceAtLeast(0)
            }
            listener.onLevel(0f)
            val cut = lock.withLock { muted }
            if (running && !cut && beeps()) written += track.write(Voice.rogerBeep, 0, Voice.rogerBeep.size).coerceAtLeast(0)
            // Streaming playback only starts once the buffer is full, so pad with silence, then let it play out.
            val end = written
            val padding = ShortArray(track.bufferSizeInFrames)
            track.write(padding, 0, padding.size)
            val deadline = now() + (end - track.playbackHeadPosition) * 1000 / Voice.SAMPLE_RATE + 500
            while (running && track.playbackHeadPosition < end && now() < deadline) Thread.sleep(WAIT_STEP_MS)
        } catch (e: InterruptedException) {
            // Stopping.
        } finally {
            runCatching {
                track.pause()
                track.flush()
            }
            track.release()
            abandonFocus()
        }
    }

    private fun finishBurst(current: Int) {
        val cleared = lock.withLock {
            // The same person may have started again meanwhile; then keep going.
            if (session == current && (buffer.isEmpty || muted)) {
                speaker = 0L
                burst = -1
                buffer.reset()
                true
            } else {
                false
            }
        }
        if (cleared) listener.onSpeaker(null)
    }

    private fun createTrack(): AudioTrack? = runCatching {
        val minimum = AudioTrack.getMinBufferSize(Voice.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(Voice.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minimum, Voice.FRAME_SAMPLES * 2 * PREFILL_FRAMES))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .takeIf { it.state == AudioTrack.STATE_INITIALIZED }
    }.getOrNull()

    private fun requestFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes)
                .build()
            focus = request
            audio.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audio.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        }
    }

    private fun abandonFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            (focus as? AudioFocusRequest)?.let(audio::abandonAudioFocusRequest)
            focus = null
        } else {
            @Suppress("DEPRECATION")
            audio.abandonAudioFocus(null)
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    private companion object {
        const val PREFILL_FRAMES = 2
        const val MAX_DEPTH_FRAMES = 8
        const val PREFILL_WAIT_MS = 120L
        const val END_TIMEOUT_MS = 600L
        const val WAIT_STEP_MS = 10L
    }
}
