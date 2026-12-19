package com.jayveerraj.walkietalkie.people

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.WindowManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Which way the top of the phone points, in degrees from true north. Only runs while someone is looking. */
class Compass(private val context: Context, private val position: () -> Fix?) : SensorEventListener {
    val heading = MutableStateFlow<Float?>(null)

    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var users = 0
    private var smoothX = 0.0
    private var smoothY = 0.0
    private val rotation = FloatArray(9)
    private val orientation = FloatArray(3)

    @Synchronized
    fun acquire() {
        if (users++ > 0) return
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: sensors.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR) ?: return
        sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    @Synchronized
    fun release() {
        if (users == 0 || --users > 0) return
        sensors.unregisterListener(this)
        heading.value = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotation, event.values)
        SensorManager.getOrientation(rotation, orientation)
        var degrees = Math.toDegrees(orientation[0].toDouble()) + displayRotation()
        position()?.let {
            degrees += GeomagneticField(it.lat.toFloat(), it.lon.toFloat(), 0f, it.time).declination
        }
        // Smoothed as a direction, so it doesn't jump between 359° and 0°.
        val radians = Math.toRadians(degrees)
        smoothX = smoothX * 0.85 + cos(radians) * 0.15
        smoothY = smoothY * 0.85 + sin(radians) * 0.15
        heading.value = ((Math.toDegrees(atan2(smoothY, smoothX)) + 360) % 360).toFloat()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int {
        val display = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        return when (display.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }
}
