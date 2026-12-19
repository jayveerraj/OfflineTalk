package com.jayveerraj.walkietalkie.people

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Makes this phone easy to find when someone rings it: alarm sound, vibration and a flashing torch, for half a minute. */
class Ringer(private val context: Context) {
    /** Who is ringing this phone right now. */
    val ringing = MutableStateFlow<String?>(null)

    private val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "ringer").apply { isDaemon = true } }
    private var player: MediaPlayer? = null
    private var flasher: ScheduledFuture<*>? = null
    private var timeout: ScheduledFuture<*>? = null
    private var torchOn = false

    fun start(from: String) = executor.execute {
        ringing.value = from
        timeout?.cancel(false)
        timeout = executor.schedule({ stopNow() }, RING_MS, TimeUnit.MILLISECONDS)
        if (player != null) return@execute
        player = runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
        }.getOrNull()
        vibrate(true)
        flasher = executor.scheduleWithFixedDelay({ torch(!torchOn) }, 0, FLASH_MS, TimeUnit.MILLISECONDS)
    }

    fun stop() = executor.execute { stopNow() }

    private fun stopNow() {
        timeout?.cancel(false)
        flasher?.cancel(false)
        flasher = null
        player?.let {
            runCatching { it.stop() }
            it.release()
        }
        player = null
        vibrate(false)
        if (torchOn) torch(false)
        ringing.value = null
    }

    private fun vibrate(on: Boolean) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (!on) {
                vibrator.cancel()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(longArrayOf(0, 600, 400), 0)
            }
        }
    }

    private fun torch(on: Boolean) {
        runCatching {
            val cameras = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cameras.cameraIdList.firstOrNull {
                cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return
            cameras.setTorchMode(id, on)
            torchOn = on
        }
    }

    private companion object {
        const val RING_MS = 30_000L
        const val FLASH_MS = 400L
    }
}
