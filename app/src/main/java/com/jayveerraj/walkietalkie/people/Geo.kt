package com.jayveerraj.walkietalkie.people

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A GPS position: [accuracy] in metres, [time] when it was measured (wall clock, milliseconds). */
data class Fix(val lat: Double, val lon: Double, val accuracy: Int, val time: Long)

object Geo {
    private const val EARTH_RADIUS_M = 6_371_008.8

    /** Metres between two points, along the earth's surface. */
    fun distance(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Double {
        val dLat = Math.toRadians(toLat - fromLat)
        val dLon = Math.toRadians(toLon - fromLon)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(fromLat)) * cos(Math.toRadians(toLat)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(1 - a))
    }

    /** The direction to walk, in degrees from north (0 to 360, clockwise). */
    fun bearing(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Double {
        val phi1 = Math.toRadians(fromLat)
        val phi2 = Math.toRadians(toLat)
        val dLon = Math.toRadians(toLon - fromLon)
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    /** "8 m", "120 m", "1.2 km". */
    fun formatDistance(metres: Double): String = when {
        metres < 1000 -> "${metres.roundToInt()} m"
        metres < 10_000 -> "%.1f km".format(java.util.Locale.ROOT, metres / 1000)
        else -> "${(metres / 1000).roundToInt()} km"
    }

    /** N, NE, E, … for a bearing in degrees. */
    fun compassPoint(degrees: Double): String {
        val points = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return points[(((degrees % 360) + 360) % 360 / 45 + 0.5).toInt() % 8]
    }

    /** Wall-clock seconds, folded into 16 bits for the tiny Bluetooth messages (repeats every 18 hours). */
    fun time16(millis: Long): Int = ((millis / 1000) and 0xFFFF).toInt()

    /** Turns a 16-bit time back into wall-clock milliseconds, assuming it is within 9 hours of [now]. */
    fun fromTime16(value: Int, now: Long): Long {
        val nowSeconds = now / 1000
        val diff = ((nowSeconds - value) and 0xFFFF).toInt().let { if (it >= 0x8000) it - 0x10000 else it }
        return (nowSeconds - diff) * 1000
    }
}
