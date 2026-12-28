package app.vela.core.data

import android.graphics.BitmapFactory
import android.util.LruCache
import app.vela.core.VelaConfig
import app.vela.core.model.LatLng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import java.util.concurrent.TimeUnit

/**
 * Fetches and caches the terrarium tiles behind [Terrarium] and turns a walk or ride line into an
 * [ElevationProfile]. Asked only while the panel of a walk or bike route is open. Tiles are cached in memory
 * (decoded) and on disk (the PNGs, [DISK_CAP_BYTES]), profiles per route, so reopening the panel
 * costs nothing. Any failure (offline, a tile 404, a decode error) answers null and the chart is
 * simply not drawn. Not a Google request. [LowDataMode] turns it off.
 */
object ElevationLoader {
    const val DISK_CAP_BYTES = 6L * 1024 * 1024
    private const val MEM_TILES = 12
    private const val MAX_BYTES = 400L * 1024

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    // Decoded tiles as meters, 256 x 256 floats (256 KB each).
    private val tiles = object : LruCache<Terrarium.TileKey, FloatArray>(MEM_TILES) {}
    private val profiles = object : LruCache<String, ElevationProfile>(8) {}

    /** The profile of [line] only when it is already in memory: no tile read, no request. A caller
     *  that only wants the climb of a line it has already loaded asks this. */
    fun peek(line: List<LatLng>): ElevationProfile? =
        if (line.size < 2) null else profiles.get(Terrarium.routeKey(line))

    /** The profile of [line] ([cacheDir] holds the PNGs), or null when it cannot be had. */
    suspend fun load(cacheDir: File, line: List<LatLng>): ElevationProfile? {
        if (line.size < 2 || LowDataMode.enabled || FarRoute.far(line.first(), line.last())) return null
        val farStart = FarRouteTiming.start()
        val key = Terrarium.routeKey(line)
        profiles.get(key)?.let { return it }
        val out: ElevationProfile? = withContext(Dispatchers.IO) {
            val made: ElevationProfile? = try {
                val (pts, _) = Terrarium.sample(line)
                val keys = Terrarium.tilesFor(pts)
                val got = coroutineScope { keys.map { k -> async { k to tile(cacheDir, k) } }.awaitAll() }.toMap()
                Terrarium.profile(line) { gx, gy ->
                    val z = Terrarium.ZOOM
                    val t = Terrarium.TILE_PX
                    got[Terrarium.TileKey(z, gx / t, gy / t)]?.get((gy % t) * t + gx % t)?.toDouble()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                null
            }
            made?.also { profiles.put(key, it) }
        }
        FarRouteTiming.log("elevation", farStart, "pts=${line.size}")
        return out
    }

    private suspend fun tile(cacheDir: File, k: Terrarium.TileKey): FloatArray? {
        tiles.get(k)?.let { return it }
        val dir = File(cacheDir, "elevation")
        val f = File(dir, "${k.z}_${k.x}_${k.y}.png")
        val cached = if (f.isFile) runCatching { f.readBytes() }.getOrNull() else null
        cached?.let { decode(it) }?.let { tiles.put(k, it); return it }
        // A cached file that does not decode (a write cut short) is dropped and fetched again.
        if (cached != null) f.delete()
        val bytes = download(k) ?: return null
        val out = decode(bytes) ?: return null
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "${f.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) tmp.delete()
            trim(dir)
        }
        tiles.put(k, out)
        return out
    }

    private fun decode(bytes: ByteArray): FloatArray? {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        if (bmp.width != Terrarium.TILE_PX || bmp.height != Terrarium.TILE_PX) { bmp.recycle(); return null }
        val px = IntArray(Terrarium.TILE_PX * Terrarium.TILE_PX)
        bmp.getPixels(px, 0, Terrarium.TILE_PX, 0, 0, Terrarium.TILE_PX, Terrarium.TILE_PX)
        bmp.recycle()
        val out = FloatArray(px.size) { i ->
            val c = px[i]
            Terrarium.decode((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF).toFloat()
        }
        return out
    }

    /** The tile bytes, or null on any failure; cancelling the coroutine cancels the HTTP call. A body over [MAX_BYTES] is refused as it streams (no Content-Length needed). */
    private suspend fun download(k: Terrarium.TileKey): ByteArray? = suspendCancellableCoroutine { cont ->
        val call = http.newCall(Request.Builder().url(k.url()).header("User-Agent", VelaConfig.VELA_UA).build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { cont.resume(null) }
            override fun onResponse(call: Call, response: Response) {
                val bytes = runCatching {
                    response.use { r ->
                        val src = r.body?.source()
                        if (!r.isSuccessful || src == null || src.request(MAX_BYTES + 1)) null else src.readByteArray()
                    }
                }.getOrNull()
                cont.resume(bytes)
            }
        })
    }

    /** Keeps the PNG folder under [DISK_CAP_BYTES] by deleting the oldest files first. One at a time, on a snapshot of the dates. */
    @Synchronized
    private fun trim(dir: File) {
        val files = dir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        for ((f, _) in files.map { it to it.lastModified() }.sortedBy { it.second }) {
            if (total <= DISK_CAP_BYTES) break
            val size = f.length()
            if (f.delete()) total -= size
        }
    }
}
