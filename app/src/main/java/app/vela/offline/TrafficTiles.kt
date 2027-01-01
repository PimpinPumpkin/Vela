package app.vela.offline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Process
import android.util.Log
import app.vela.core.VelaConfig
import app.vela.core.config.CalibrationStore
import app.vela.core.data.LowRamMode
import app.vela.core.data.NoGoogle
import app.vela.core.data.google.BrowserHeaders
import app.vela.core.net.GoogleUsage
import app.vela.core.traffic.TrafficIncidents
import app.vela.core.traffic.TrafficLines
import app.vela.core.traffic.TrafficMask
import app.vela.core.traffic.TrafficPicture
import app.vela.core.util.MvtLines
import app.vela.core.util.MvtWriter
import app.vela.core.util.Together
import app.vela.ui.AppTune
import app.vela.ui.MemoryPressure
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

// Combine four traffic pictures, incidents and a road tile into one local vector tile.
object TrafficTiles : Interceptor {
    const val HOST = "traffic.vela.invalid"
    const val TILES = "https://$HOST/1/{z}/{x}/{y}.pbf"
    const val MIN_ZOOM = 5
    const val MAX_ZOOM = 15
    private const val ROAD_ZOOM = 14
    private const val PICTURE = 512
    private const val TAG = "VelaTraffic"

    private const val MAKE_NICE = Process.THREAD_PRIORITY_BACKGROUND + Process.THREAD_PRIORITY_MORE_FAVORABLE

    private val PATH = Regex("""^/\d+/(\d+)/(\d+)/(\d+)\.pbf$""")
    private val PBF = "application/x-protobuf".toMediaType()

    @Volatile private var google: OkHttpClient? = null
    @Volatile private var roads: OkHttpClient? = null
    // Limit simultaneous 1024 px decodes on small devices.
    private val desk = Semaphore(if (LowRamMode.enabled) 2 else (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4))

    // Keep at most two idle pictures (1.25 MiB each). All four quarters are overwritten before use.
    private val idle = ArrayBlockingQueue<TrafficPicture>(2)

    @Volatile var onNewLevel: ((z: Int) -> Unit)? = null
    private data class Key(val z: Int, val x: Int, val y: Int)
    private class Made(val mask: TrafficMask, val atNs: Long)
    private val made = object : LinkedHashMap<Key, Made>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Made>) = size > MADE_KEPT
    }
    private const val MADE_KEPT = 48

    private val ways = Roads { z, x, y -> roadTile(z, x, y)?.let(TrafficLines::ways) }
    init {
        MemoryPressure.register { level ->
            idle.clear()
            if (MemoryPressure.isSevere(level)) clearRoads()
        }
    }
    private val together = Together<Key>({ AppTune.value("trafficTogetherMs", 400.0).coerceIn(0.0, 2000.0).toLong() }) { z, tiles, beganNs ->
        // A level already on the map near here is being filled in or refreshed, not coming in.
        val there = synchronized(made) {
            made.any { (k, m) -> k.z == z && m.atNs < beganNs && tiles.any { abs(it.x - k.x) <= 2 && abs(it.y - k.y) <= 2 } }
        }
        if (!there) onNewLevel?.invoke(z)
    }

    fun install(context: Context, http: OkHttpClient) {
        // Check again at dispatch. Pictures and incidents can still be queued when Google is switched off.
        google = http.newBuilder().apply { interceptors().add(0, TrafficTiles) }.build()
        // A road tile's address changes with every new map, so one kept is good for as long as it
        // is asked for.
        roads = OkHttpClient.Builder()
            .cache(okhttp3.Cache(cacheDir(context), 24L shl 20))
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    fun cacheDir(context: Context) = File(context.cacheDir, "traffic-roads")

    private fun clearRoads() {
        ways.clear()
        synchronized(made) { made.clear() }
    }

    fun clearCache() {
        clearRoads()
        runCatching { roads?.cache?.evictAll() }
    }

    private fun fresh() = AppTune.value("trafficFreshSec", 120.0).coerceIn(60.0, 900.0).toInt()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        if (NoGoogle.enabled && GoogleUsage.isGoogle(req.url.host)) throw IOException("Google disabled")
        if (req.url.host != HOST) return chain.proceed(req)
        val m = PATH.find(req.url.encodedPath)
        val bytes = if (m == null || NoGoogle.enabled) null else {
            val (_, z, x, y) = m.groupValues
            val key = Key(z.toInt(), x.toInt(), y.toInt())
            together.make(key.z, key) { tile(chain.call(), key) }
        }
        return Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
            .code(if (bytes == null || bytes.isEmpty()) 204 else 200).message("OK")
            .header("Content-Type", PBF.toString())
            .header("Cache-Control", "max-age=${fresh()}")
            .body((bytes ?: ByteArray(0)).toResponseBody(PBF))
            .build()
    }

    // MapLibre retries interrupted requests but treats a plain IOException as final.
    private fun again(what: String) = InterruptedIOException("traffic: $what")

    private fun tile(call: Call, key: Key): ByteArray {
        val (z, x, y) = key
        val http = google ?: throw again("not ready")
        val cal = CalibrationStore.latest
        val from = System.nanoTime()
        val quarters = List(4) { 2 * x + (it and 1) to 2 * y + (it shr 1) }
        val pictures = quarters.map { (a, b) -> cal.trafficLineTile(z + 1, a, b) }
        val parts = Parts(http, (pictures + cal.trafficIncidentTiles(z + 1, quarters)).map(::request))
        val ways = ways.get(z, x, y)
        val roadsIn = System.nanoTime()
        val got = parts.await(call)
        val allIn = System.nanoTime()
        if (ways == null) throw again("no roads")
        for (i in 0..3) if (got[i] == null) throw again("no picture")
        desk.acquire()
        val start = System.nanoTime()
        // The map's own threads go first: a tile a little later is not seen, a late picture is.
        val me = Process.myTid()
        val priority = runCatching { Process.getThreadPriority(me) }.getOrDefault(Process.THREAD_PRIORITY_DEFAULT)
        runCatching { Process.setThreadPriority(MAKE_NICE) }
        try {
            if (call.isCanceled()) throw IOException("Canceled")
            val pic = idle.poll() ?: TrafficPicture(2 * PICTURE)
            for (i in 0 until 4) {
                val left = (i and 1) * PICTURE; val top = (i shr 1) * PICTURE
                if (!pic.putPng(got[i]!!, left, top, PICTURE)) paint(got[i]!!, pic, left, top)
            }
            val out = MvtWriter()
            val list = TrafficLines.roads(ways, z, x, y, minOf(z, ROAD_ZOOM), pic.width)
            val mask = pic.mask()
            val grown = mask.grown(1)
            val above = synchronized(made) {
                made[key] = Made(grown, System.nanoTime())
                made[Key(z - 1, x shr 1, y shr 1)]?.mask
            }
            TrafficLines.write(TrafficLines.match(list, pic, z, y, mask), pic.width, out) { q ->
                if (above != null && TrafficLines.isNew(q, above, x and 1, y and 1, pic.width)) 1 + (z and 1) else 0
            }
            if (!LowRamMode.enabled) idle.offer(pic)
            val incidents = got[4]?.let { runCatching { TrafficIncidents.parse(String(it)) }.getOrNull() }.orEmpty()
            TrafficIncidents.write(incidents.distinct(), z, x, y, out)
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                fun ms(a: Long, b: Long) = (b - a) / 1_000_000
                Log.d(TAG, "z$z roads ${ms(from, roadsIn)} ms, all in ${ms(from, allIn)}, waited ${ms(allIn, start)}, made in ${ms(start, System.nanoTime())}, ${list.size} roads")
            }
            return out.bytes()
        } finally {
            runCatching { Process.setThreadPriority(priority) }
            desk.release()
        }
    }

    private fun paint(png: ByteArray, to: TrafficPicture, x: Int, y: Int) {
        val bmp = BitmapFactory.decodeByteArray(png, 0, png.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false })
            ?: throw again("not a picture")
        try {
            if (bmp.width != PICTURE || bmp.height != PICTURE) throw IOException("traffic: a picture ${bmp.width} wide")
            val row = IntArray(PICTURE)
            for (r in 0 until PICTURE) {
                bmp.getPixels(row, 0, PICTURE, 0, r, PICTURE, 1)
                to.put(row, x, y + r, PICTURE)
            }
        } finally {
            bmp.recycle()
        }
    }

    private fun request(url: String): Request {
        val cal = CalibrationStore.latest
        return with(BrowserHeaders) {
            Request.Builder().url(url).browserHeaders(
                ua = cal.userAgent, secChUa = cal.secChUa, referer = "https://www.google.com/",
                accept = "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8",
                fetchDest = "image", fetchMode = "no-cors", fetchSite = "same-origin",
            )
        }.tag(GoogleUsage.Kind::class.java, GoogleUsage.Kind("traffic")).build()
    }

    // Four z15 tiles can arrive together. Share their z14 read and decode without locking other tiles.
    internal class Roads(private val load: (Int, Int, Int) -> List<MvtLines.Raw>?) {
        // Evict only completed tiles. A slow read stays shared even if its neighbors fill the cache.
        private val pending = HashMap<Key, Lazy<List<MvtLines.Raw>?>>()
        private val tiles = object : LinkedHashMap<Key, List<MvtLines.Raw>>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, List<MvtLines.Raw>>) =
                size > (if (LowRamMode.enabled) 2 else 6)
        }

        fun get(z: Int, x: Int, y: Int): List<MvtLines.Raw>? {
            val up = z - minOf(z, ROAD_ZOOM)
            val key = Key(z - up, x shr up, y shr up)
            val tile = synchronized(this) {
                tiles[key]?.let { return it }
                pending.getOrPut(key) { lazy { load(key.z, key.x, key.y) } }
            }
            try {
                return tile.value
            } finally {
                synchronized(this) {
                    if (pending.remove(key, tile) && tile.isInitialized()) tile.value?.let { tiles[key] = it }
                }
            }
        }

        @Synchronized fun clear() {
            pending.clear()
            tiles.clear()
        }
    }

    private fun roadTile(rz: Int, rx: Int, ry: Int): ByteArray? {
        LocalBasemapTiles.local(rz, rx, ry)?.let { return it }
        val template = runBlocking { RoadNameTileSource.template() } ?: return null
        val url = template.replace("{z}", "$rz").replace("{x}", "$rx").replace("{y}", "$ry")
        TileKeeper.peek(url, 6_000)?.let { return it }
        val client = roads ?: return null
        return try {
            client.newCall(Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { r ->
                if (r.isSuccessful) r.body?.bytes() else null
            }
        } catch (e: IOException) {
            null
        }
    }

    private class Parts(http: OkHttpClient, requests: List<Request>) {
        private val bodies = arrayOfNulls<ByteArray>(requests.size)
        private val left = CountDownLatch(requests.size)
        private val calls = requests.map(http::newCall)

        init {
            calls.forEachIndexed { i, c ->
                c.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) = left.countDown()
                    override fun onResponse(call: Call, response: Response) {
                        runCatching { response.use { r -> if (r.isSuccessful) bodies[i] = r.body?.bytes() } }
                        left.countDown()
                    }
                })
            }
        }

        fun await(owner: Call): Array<ByteArray?> {
            while (!left.await(100, TimeUnit.MILLISECONDS)) {
                if (owner.isCanceled()) {
                    calls.forEach { it.cancel() }
                    throw IOException("Canceled")
                }
            }
            return bodies
        }
    }
}
