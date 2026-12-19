package com.jayveerraj.walkietalkie.map

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import org.maplibre.android.storage.FileSource
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/** [progress] 0 to 1 while downloading or receiving a map; [error] the last problem, if any. */
data class MapState(
    val hasMap: Boolean = false,
    val progress: Float? = null,
    val receivingFrom: String? = null,
    val error: String? = null,
)

/**
 * Offline maps: an area downloaded once with internet (OpenStreetMap data, via OpenFreeMap), kept on
 * the phone, and passed to the other phones over the hotspot so only one person needs internet.
 * MapLibre must be used from the main thread.
 */
class OfflineMaps(private val context: Context) {
    val state = MutableStateFlow(MapState())

    private val main = Handler(Looper.getMainLooper())
    private var server: ServerSocket? = null
    @Volatile private var serving = false

    private val manager: OfflineManager by lazy {
        MapLibre.getInstance(context)
        OfflineManager.getInstance(context).also { it.setOfflineMapboxTileCountLimit(TILE_LIMIT) }
    }

    fun init() = main.post {
        runCatching {
            manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) {
                    state.value = state.value.copy(hasMap = !offlineRegions.isNullOrEmpty())
                }

                override fun onError(error: String) = Unit
            })
        }
    }

    /**
     * Downloads the area on screen, from zoom 10 down to street level (17 for areas up to a few km,
     * 15 for a whole city), so the map works with no internet. Returns false if the area is too large.
     */
    fun download(bounds: LatLngBounds, name: String): Boolean {
        val maxZoom = if (tiles(bounds, 17) <= SMALL_AREA_TILES) 17.0 else 15.0
        if (tiles(bounds, maxZoom.toInt()) > TILE_LIMIT) return false
        state.value = state.value.copy(progress = 0f, error = null)
        main.post {
            val definition = OfflineTilePyramidRegionDefinition(STYLE, bounds, 10.0, maxZoom, context.resources.displayMetrics.density)
            manager.createOfflineRegion(definition, name.toByteArray(), object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            if (status.isComplete) {
                                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                offlineRegion.setObserver(null)
                                state.value = state.value.copy(hasMap = true, progress = null)
                            } else if (status.requiredResourceCount > 0) {
                                state.value = state.value.copy(progress = status.completedResourceCount.toFloat() / status.requiredResourceCount)
                            }
                        }

                        override fun onError(error: OfflineRegionError) {
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            state.value = state.value.copy(progress = null, error = error.message)
                        }

                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            state.value = state.value.copy(progress = null, error = "too large")
                        }
                    })
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }

                override fun onError(error: String) {
                    state.value = state.value.copy(progress = null, error = error)
                }
            })
        }
        return true
    }

    // ---- Passing the map to other phones ----

    /** Lets phones on this network copy this phone's maps. */
    @Synchronized
    fun startServing() {
        if (serving) return
        serving = true
        Thread({
            while (serving) {
                val socket = try {
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(PORT), 4)
                    }
                } catch (e: IOException) {
                    Thread.sleep(5000)
                    continue
                }
                server = socket
                while (serving) {
                    val client = try {
                        socket.accept()
                    } catch (e: IOException) {
                        break
                    }
                    Thread({ serve(client) }, "map-send").apply { isDaemon = true }.start()
                }
                runCatching { socket.close() }
            }
        }, "map-server").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun stopServing() {
        serving = false
        runCatching { server?.close() }
        server = null
    }

    private fun serve(client: Socket) {
        val snapshot = File(context.cacheDir, "map-send-${System.nanoTime()}.db")
        try {
            client.use {
                it.soTimeout = TIMEOUT_MS
                if (!snapshot(snapshot)) return
                val output = DataOutputStream(it.getOutputStream().buffered())
                output.writeLong(snapshot.length())
                snapshot.inputStream().use { input -> input.copyTo(output, 64 * 1024) }
                output.flush()
            }
        } catch (e: IOException) {
        } finally {
            snapshot.delete()
        }
    }

    /** A consistent copy of MapLibre's database, while MapLibre may still be using it. */
    private fun snapshot(target: File): Boolean {
        val source = File(FileSource.getResourcesCachePath(context), "mbgl-offline.db")
        if (!source.exists()) return false
        target.delete()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ok = runCatching {
                SQLiteDatabase.openDatabase(source.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    db.execSQL("VACUUM INTO '${target.path.replace("'", "''")}'")
                }
            }.isSuccess
            if (ok && target.exists()) return true
        }
        return runCatching { source.copyTo(target, overwrite = true) }.isSuccess
    }

    /** Copies the maps of the phone at [address] and adds them to this phone's. */
    fun fetch(address: InetAddress, from: String, network: Network?) {
        if (state.value.receivingFrom != null) return
        state.value = state.value.copy(receivingFrom = from, progress = 0f, error = null)
        Thread({
            val file = File(context.cacheDir, "map-receive.db")
            try {
                (network?.socketFactory?.createSocket() ?: Socket()).use { socket ->
                    socket.soTimeout = TIMEOUT_MS
                    socket.connect(InetSocketAddress(address, PORT), TIMEOUT_MS)
                    val input = DataInputStream(socket.getInputStream().buffered())
                    val size = input.readLong()
                    if (size !in 1..MAX_MAP_BYTES) throw IOException("size")
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        while (done < size) {
                            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), size - done).toInt())
                            if (read < 0) throw IOException("closed")
                            output.write(buffer, 0, read)
                            done += read
                            state.value = state.value.copy(progress = done.toFloat() / size)
                        }
                    }
                }
                main.post { merge(file) }
            } catch (e: IOException) {
                file.delete()
                state.value = state.value.copy(receivingFrom = null, progress = null, error = e.message ?: "failed")
            }
        }, "map-receive").apply { isDaemon = true }.start()
    }

    private fun merge(file: File) {
        manager.mergeOfflineRegions(file.path, object : OfflineManager.MergeOfflineRegionsCallback {
            override fun onMerge(offlineRegions: Array<OfflineRegion>?) {
                file.delete()
                state.value = state.value.copy(hasMap = true, receivingFrom = null, progress = null)
            }

            override fun onError(error: String) {
                file.delete()
                state.value = state.value.copy(receivingFrom = null, progress = null, error = error)
            }
        })
    }

    companion object {
        /** OpenStreetMap data, free, without a key. */
        const val STYLE = "https://tiles.openfreemap.org/styles/liberty"
        const val PORT = 47475
        private const val TILE_LIMIT = 60_000L
        private const val SMALL_AREA_TILES = 4_000L
        private const val TIMEOUT_MS = 15_000
        private const val MAX_MAP_BYTES = 2L * 1024 * 1024 * 1024

        /** Roughly how many map tiles cover [bounds] from zoom 10 to [maxZoom]. */
        fun tiles(bounds: LatLngBounds, maxZoom: Int): Long =
            (10..maxZoom).sumOf { zoom -> tiles(bounds.latitudeSouth, bounds.longitudeWest, bounds.latitudeNorth, bounds.longitudeEast, zoom) }

        internal fun tiles(south: Double, west: Double, north: Double, east: Double, zoom: Int): Long {
            val n = 2.0.pow(zoom)
            fun x(lon: Double) = ((lon + 180) / 360 * n).toLong()
            fun y(lat: Double): Long {
                val rad = Math.toRadians(lat.coerceIn(-85.0, 85.0))
                return ((1 - ln(tan(rad) + 1 / cos(rad)) / Math.PI) / 2 * n).toLong()
            }
            return (x(east) - x(west) + 1) * (y(south) - y(north) + 1)
        }
    }
}
