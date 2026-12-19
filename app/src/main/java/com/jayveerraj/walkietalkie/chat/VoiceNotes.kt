package com.jayveerraj.walkietalkie.chat

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.File

/** Records voice messages (AAC, small enough to pass between phones) and plays them back. */
class VoiceNotes(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var startedAt = 0L
    private var player: MediaPlayer? = null
    private var playingId: Long? = null

    /** The caller has checked the microphone permission. False if the microphone can't be used. */
    @Synchronized
    fun startRecording(): Boolean {
        cancelRecording()
        val file = File(context.cacheDir, "voice-recording.m4a")
        val created = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            created.apply {
                setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioChannels(1)
                setAudioSamplingRate(16_000)
                setAudioEncodingBitRate(24_000)
                setMaxDuration(MAX_MS)
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            recorder = created
            recordingFile = file
            startedAt = SystemClock.elapsedRealtime()
            true
        } catch (e: Exception) {
            created.release()
            false
        }
    }

    /** The recording and its length, or null if it was too short or failed. */
    @Synchronized
    fun stopRecording(): Pair<ByteArray, Int>? {
        val active = recorder ?: return null
        recorder = null
        val duration = (SystemClock.elapsedRealtime() - startedAt).toInt().coerceAtMost(MAX_MS)
        val ok = runCatching { active.stop() }.isSuccess
        active.release()
        val file = recordingFile ?: return null
        recordingFile = null
        val bytes = if (ok && duration >= MIN_MS) runCatching { file.readBytes() }.getOrNull() else null
        file.delete()
        return bytes?.takeIf { it.size in 1..ChatEntry.MAX_AUDIO }?.let { it to duration }
    }

    @Synchronized
    fun cancelRecording() {
        recorder?.let {
            runCatching { it.stop() }
            it.release()
        }
        recorder = null
        recordingFile?.delete()
        recordingFile = null
    }

    val recording: Boolean @Synchronized get() = recorder != null

    /** Plays [audio]; [onDone] runs when it ends or is stopped. Playing another message stops this one. */
    @Synchronized
    fun play(id: Long, audio: ByteArray, onDone: () -> Unit): Boolean {
        stopPlaying()
        val file = File(context.cacheDir, "voice-play.m4a")
        return try {
            file.writeBytes(audio)
            val created = MediaPlayer()
            created.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            created.setDataSource(file.absolutePath)
            created.setOnCompletionListener {
                synchronized(this) {
                    if (player === created) {
                        player = null
                        playingId = null
                    }
                }
                created.release()
                onDone()
            }
            created.prepare()
            created.start()
            player = created
            playingId = id
            true
        } catch (e: Exception) {
            false
        }
    }

    @Synchronized
    fun stopPlaying() {
        player?.let {
            runCatching { it.stop() }
            it.release()
        }
        player = null
        playingId = null
    }

    fun release() {
        cancelRecording()
        stopPlaying()
    }

    companion object {
        const val MAX_MS = 120_000
        private const val MIN_MS = 500
    }
}
