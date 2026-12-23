package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.vela.core.VelaConfig
import app.vela.core.config.CalibrationStore
import app.vela.core.data.LowDataMode
import app.vela.core.data.naming.RoadNameTiles
import app.vela.core.tiles.BingTraffic
import app.vela.core.source.SourceHealth
import app.vela.core.tiles.ColorField
import app.vela.core.tiles.HongKongSpeeds
import app.vela.core.tiles.TrafficElsewhere
import app.vela.core.tiles.TrafficRoads
import app.vela.core.tiles.TrafficRun
import app.vela.core.tiles.TrafficSampler
import app.vela.core.tiles.TrafficSmooth
import app.vela.ui.AppTune
import app.vela.ui.AppVisibility
import app.vela.ui.MemoryPressure
import app.vela.ui.Traffic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import kotlin.math.floor

/**
 * The Traffic layer as lines Vela draws itself. A traffic picture ties the width of its lines and the
 * set of roads to the picture's zoom, so it is thin at one zoom and a fat blurred band at the next.
 * Here the roads come from the basemap's vector tiles (class by zoom, [TrafficRoads.maxRank]) and only
 * the COLOR is read off the traffic picture (Google's, or Bing's without Google), sampled along each
 * road ([TrafficSampler]) and smoothed into long runs ([TrafficSmooth]). Four line layers: a casing and
 * the color line for the main roads (motorway, trunk, primary) and again for the smaller ones
 * (secondary, tertiary), widths in dp by zoom ([TrafficRoads.lineWidthDp]), one GeoJSON upload per
 * camera rest and only when the lines changed.
 *
 * Nothing runs while the layer is off, in the background, on a data-saving link or in a drive. Kept at
 * most: [MAX_TILES] classified pictures (64 KB each) for [MAX_AGE_MS] and [MAX_VECTOR] basemap tiles,
 * both dropped when memory is short. When pictures arrive but no lines come of them for [FALLBACK_MS],
 * the pictures themselves are drawn (`ensureTraffic`), as they are with the dial `trafficLines` at 0.
 */
internal object TrafficVectorLayer {
    private const val SRC = "vela-trafficvec-src"
    /** Bottom to top: both casings, then both color lines, so the two directions of a road stay apart
     *  and a main road's color is never clipped by a side road's casing. */
    private val LAYERS = MapLayerOrder.TRAFFIC_LINES
    private val CASE_MINOR = LAYERS[0]
    private val CASE_MAJOR = LAYERS[1]
    private val MINOR = LAYERS[2]
    private val MAJOR = LAYERS[3]
    private const val TAG = "VelaTrafficVec"
    private const val MAX_TILES = 48
    private const val MAX_VECTOR = 16
    private const val MAX_AGE_MS = 4 * 60_000L
    private const val FALLBACK_MS = 10_000L
    private const val MAX_PASS_TILES = 30
    private const val SETTLE_MS = 450L
    private val REFUSALS = setOf("401", "402", "403", "407", "429", "451", "503")
    private const val EMPTY = "{\"type\":\"FeatureCollection\",\"features\":[]}"

    /** Set by the picture layer's owner, so the fallback can build that layer. */
    var rerun: ((Style, Boolean) -> Unit)? = null

    private var pictures = false // the fallback took over, for the rest of this turn of the switch
    private var enabled = false
    private var dark = false
    private var bing = false
    private var enabledAt = 0L
    private var firstLinesMs = -1L
    @Volatile private var gotPicture = false // since the layer was switched on
    private var mapRef: WeakReference<MapLibreMap>? = null
    private var styleRef: WeakReference<Style>? = null
    private var lastKey: String? = null
    private var lastDoneAt = 0L
    private var lastHash = 0
    private var lastLook: String? = null
    private var job: Job? = null
    private var releaser: AutoCloseable? = null
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Semaphore(4)
    private val siteGate = Semaphore(6)
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS)
        // As on the map's own client, which fetched these pictures before.
        .addInterceptor(app.vela.core.net.NetHealth.interceptor)
        .addInterceptor(app.vela.diag.NetCount)
        .build()

    private class Tile(val w: Int, val cls: ByteArray?, val at: Long)
    private val tiles = object : LinkedHashMap<String, Tile>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Tile>?) = size > MAX_TILES
    }
    /** Pictures of the sites in [TrafficElsewhere], being fetched or here: one of ours is cut out of up to four of theirs, and its neighbors need the same ones. */
    private class Piece(val at: Long, val tile: Deferred<Tile?>)
    private val pieces = object : LinkedHashMap<String, Piece>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Piece>?) = size > MAX_TILES
    }
    private val vectors = object : LinkedHashMap<String, ByteArray>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ByteArray>?) = size > MAX_VECTOR
    }

    private fun linesOn() = AppTune.on("trafficLines", true) && !pictures

    /**
     * Called by `ensureTraffic` with the [source] to read, null while the layer is off. True when the
     * lines own the Traffic layer, and the caller then removes any picture layer; false when the
     * pictures are to be drawn.
     */
    fun own(style: Style, source: Traffic.Source?, isDark: Boolean): Boolean {
        if (source == null) pictures = false
        val lines = linesOn()
        if (!lines || source == null) {
            if (enabled) { enabled = false; stop(style) }
            return lines
        }
        dark = isDark
        val b = source == Traffic.Source.BING
        if (!enabled || b != bing) {
            if (enabled) lastKey = null
            bing = b
            if (!enabled) { enabledAt = SystemClock.elapsedRealtime(); firstLinesMs = -1L; gotPicture = false }
            enabled = true
            if (releaser == null) releaser = MemoryPressure.register { level -> if (MemoryPressure.isSevere(level)) release() }
            waitForLines()
        }
        styleRef = WeakReference(style)
        ensureLayers(style)
        look(style)
        if (lastKey == null) main.post { mapRef?.get()?.let { sync(it) } }
        return true
    }

    /** Every map update pass: no map query unless a pass has never run or the data is old (camera idle does the rest). */
    fun onState(map: MapLibreMap) {
        mapRef = WeakReference(map)
        if (!enabled) return
        if (lastKey == null || SystemClock.elapsedRealtime() - lastDoneAt > MAX_AGE_MS - 30_000L) sync(map)
    }

    /** Camera idle: starts a pass only when the view, source or data age changed. Cheap otherwise. */
    fun sync(map: MapLibreMap) {
        mapRef = WeakReference(map)
        if (!enabled || !AppVisibility.foreground.value) return
        val style = map.style ?: return
        if (LowDataMode.enabled) { clearLines(style); return }
        val zoom = map.cameraPosition.zoom
        val b = map.projection.visibleRegion.latLngBounds
        var zw = (floor(zoom + 0.5).toInt() + (if (zoom >= 11.0) 1 else 0)).coerceIn(6, 16)
        val padLat = (b.latitudeNorth - b.latitudeSouth) * 0.1
        val padLng = (b.longitudeEast - b.longitudeWest) * 0.1
        var x0: Int; var x1: Int; var y0: Int; var y1: Int
        while (true) {
            x0 = tileX(b.longitudeWest - padLng, zw); x1 = tileX(b.longitudeEast + padLng, zw)
            y0 = tileY(b.latitudeNorth + padLat, zw); y1 = tileY(b.latitudeSouth - padLat, zw)
            if ((x1 - x0 + 1) * (y1 - y0 + 1) <= MAX_PASS_TILES || zw <= 6) break
            zw--
        }
        val rank = TrafficRoads.maxRank(zoom)
        val stale = SystemClock.elapsedRealtime() - lastDoneAt > MAX_AGE_MS - 30_000L
        val key = "$zw/$x0/$x1/$y0/$y1/$rank/$bing"
        // Old data asks again, but not while the pass for this very view is still under way.
        if (key == lastKey && (!stale || pending != null || job?.isActive == true)) return
        lastKey = key
        job?.cancel()
        // The pass waits for the camera to stay still: a pan or zoom in progress keeps its frames, the lines follow at rest.
        pending?.let { main.removeCallbacks(it) }
        val go = Runnable { pending = null; start(map, zw, x0, x1, y0, y1, rank) }
        pending = go
        main.postDelayed(go, SETTLE_MS)
    }

    private var pending: Runnable? = null

    private fun start(map: MapLibreMap, zw: Int, x0: Int, x1: Int, y0: Int, y1: Int, rank: Int) {
        if (!enabled) return
        val bingNow = bing
        val t0 = SystemClock.elapsedRealtime()
        job = scope.launch {
            val prio = android.os.Process.getThreadPriority(android.os.Process.myTid())
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            val result = try { runCatching { build(zw, x0, x1, y0, y1, rank, bingNow) }.getOrNull() } finally { android.os.Process.setThreadPriority(prio) }
            withContext(Dispatchers.Main) {
                if (!enabled || bingNow != bing) return@withContext
                if (result == null) { lastKey = null; return@withContext }
                lastDoneAt = SystemClock.elapsedRealtime()
                val st = map.style ?: return@withContext
                val json = result.json
                if (result.hash != lastHash) {
                    lastHash = result.hash
                    st.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(json)
                }
                setLayersVisible(st, result.runs > 0)
                if (firstLinesMs < 0 && result.runs > 0) firstLinesMs = SystemClock.elapsedRealtime() - enabledAt
                android.util.Log.i(TAG, "pass zw=$zw tiles=${result.tiles} vec=${result.vec} runs=${result.runs} rank<=$rank bytes=${json.length} build=${lastDoneAt - t0}ms sinceOn=${lastDoneAt - enabledAt}ms firstLines=${firstLinesMs}ms")
            }
        }
    }

    private class Built(val json: String, val hash: Int, val runs: Int, val tiles: Int, val vec: Int)

    /** Off the main thread: fetch what is missing, sample, serialize. Null when nothing could be read (the caller retries and the 10 s fallback counts). */
    private suspend fun build(zw: Int, x0: Int, x1: Int, y0: Int, y1: Int, rank: Int, isBing: Boolean): Built? {
        val n = 1 shl zw
        val coords = ArrayList<Pair<Int, Int>>()
        for (y in y0.coerceAtLeast(0)..y1.coerceAtMost(n - 1)) for (x in x0..x1) coords += x.mod(n) to y
        val zg = minOf(zw, 14)
        val d = 1 shl (zw - zg)
        val vcoords = coords.map { (x, y) -> Triple(zg, x / d, y / d) }.distinct()
        val got = coroutineScope {
            val a = coords.map { (x, y) -> async { gate.withPermit { trafficTile(zw, x, y, isBing) } } }
            val v = vcoords.map { (z, x, y) -> async { gate.withPermit { vectorTile(z, x, y) } } }
            a.awaitAll() to v.awaitAll()
        }
        val traffic = HashMap<Long, Tile>()
        var okTraffic = 0
        coords.forEachIndexed { i, (x, y) -> got.first[i]?.let { traffic[x.toLong() shl 32 or y.toLong()] = it; if (it.cls != null) okTraffic++ } }
        val vecOk = got.second.count { it != null }
        if (okTraffic == 0 || vecOk == 0) return null
        val field = ColorField { wx, wy ->
            val tx = Math.floorDiv(wx, 256); val ty = Math.floorDiv(wy, 256)
            val t = traffic[(tx.mod(n)).toLong() shl 32 or ty.toLong()]
            val c = t?.cls
            if (c == null) 0 else {
                val s = t.w / 256.0
                val lx = ((wx - tx * 256) * s).toInt().coerceIn(0, t.w - 1); val ly = ((wy - ty * 256) * s).toInt().coerceIn(0, t.w - 1)
                c[ly * t.w + lx].toInt()
            }
        }
        val runs = ArrayList<TrafficRun>()
        val minRun = TrafficSmooth.minRunMeters(if (zw >= 12) zw - 1.0 else zw.toDouble()) // zw is the map zoom rounded, plus one from zoom 11
        vcoords.forEachIndexed { i, (z, x, y) ->
            got.second[i]?.let { bytes -> TrafficSampler.segments(bytes, z, x, y, zw, rank, field, minRunM = minRun)?.let { runs.addAll(it) } }
        }
        // one MultiLineString per (color, major or minor): few features, the sort key orders the colors on screen
        val sb = StringBuilder(runs.size * 60 + 64).append("{\"type\":\"FeatureCollection\",\"features\":[")
        var first = true; var hash = runs.size
        for (c in 1..4) for (major in 0..1) {
            val sel = runs.filter { it.color == c && (if (TrafficRoads.isMajor(it.rank)) 1 else 0) == major }
            if (sel.isEmpty()) continue
            if (!first) sb.append(','); first = false
            sb.append("{\"type\":\"Feature\",\"properties\":{\"c\":").append(c).append(",\"m\":").append(major)
                .append("},\"geometry\":{\"type\":\"MultiLineString\",\"coordinates\":[")
            sel.forEachIndexed { si, r ->
                if (si > 0) sb.append(',')
                sb.append('[')
                var k = 0
                while (k < r.lngLat.size) {
                    if (k > 0) sb.append(',')
                    val lng = Math.round(r.lngLat[k] * 1e6) / 1e6; val lat = Math.round(r.lngLat[k + 1] * 1e6) / 1e6
                    sb.append('[').append(lng).append(',').append(lat).append(']')
                    hash = hash * 31 + lng.hashCode() * 7 + lat.hashCode()
                    k += 2
                }
                sb.append(']')
            }
            sb.append("]}}")
        }
        sb.append("]}")
        return Built(sb.toString(), hash * 31 + c(runs), runs.size, okTraffic, vecOk)
    }

    private fun c(r: List<TrafficRun>) = r.fold(0) { a, x -> a * 17 + x.color }

    private suspend fun trafficTile(z: Int, x: Int, y: Int, isBing: Boolean): Tile? {
        val key = "${if (isBing) 'b' else 'g'}/$z/$x/$y"
        val now = SystemClock.elapsedRealtime()
        synchronized(tiles) { tiles[key] }?.let { if (now - it.at < (if (it.cls == null) 30_000L else MAX_AGE_MS)) return it }
        return withContext(Dispatchers.IO) {
            val url = CalibrationStore.latest.let {
                if (isBing) BingTraffic.url(it.bingTrafficPath, z, x, y)
                else it.trafficTileUrl.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")
            }
            val own = runCatching {
                http.newCall(Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { r ->
                    val body = if (r.isSuccessful) r.body?.bytes() else null
                    if (body == null || body.size > 1_000_000) Tile(0, null, SystemClock.elapsedRealtime()) else decode(body, if (isBing) TrafficSampler.BING else TrafficSampler.GOOGLE)
                }
            }.getOrElse { Tile(0, null, SystemClock.elapsedRealtime()) }
            if (own.cls != null) gotPicture = true
            val t = if (own.cls?.any { it.toInt() != 0 } == true) own else elsewhere(z, x, y) ?: own
            synchronized(tiles) { tiles[key] = t }
            t
        }
    }

    private var hkSpeeds: Pair<Long, Map<String, Double>>? = null

    /** Hong Kong's official speeds, one download for all tiles of two minutes. */
    @Synchronized
    private fun hongKong(): Map<String, Double>? {
        hkSpeeds?.takeIf { SystemClock.elapsedRealtime() - it.first < 120_000L }?.let { return it.second }
        val source = SourceHealth.Site.HKSPEEDS
        if (!app.vela.data.OtherSiteSwitches.on("hkspeeds") || !SourceHealth.canTry(source, System.currentTimeMillis())) return null
        return try {
            val got = http.newCall(Request.Builder().url(HongKongSpeeds.URL).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { r -> if (r.isSuccessful) r.body?.string()?.let { HongKongSpeeds.speeds(it, System.currentTimeMillis()) } else null }
            if (got == null) SourceHealth.recordFailure(source, System.currentTimeMillis()) else { SourceHealth.recordSuccess(source); hkSpeeds = SystemClock.elapsedRealtime() to got }
            got
        } catch (e: java.io.IOException) {
            if (e !is java.net.UnknownHostException && e !is java.net.ConnectException) SourceHealth.recordFailure(source, System.currentTimeMillis())
            null
        }
    }

    /** The same tile from Amap (China) or Yandex (Russia, Kazakhstan) when the usual source has no color in it; cut out of up to four of theirs. */
    private suspend fun elsewhere(z: Int, x: Int, y: Int): Tile? {
        if (HongKongSpeeds.covers(z, x, y)) return hongKong()?.let { Tile(256, HongKongSpeeds.paint(z, x, y, it), SystemClock.elapsedRealtime()) }
        val site = TrafficElsewhere.siteFor(z, x, y)?.takeIf { app.vela.data.OtherSiteSwitches.on(it.switch) && SourceHealth.canTry(it.breaker, System.currentTimeMillis()) } ?: return null
        val (px, py) = site.corner(z, x, y)
        val out = ByteArray(256 * 256)
        val theirs = (Math.floorDiv(py, 256)..Math.floorDiv(py + 255, 256)).flatMap { ty -> (Math.floorDiv(px, 256)..Math.floorDiv(px + 255, 256)).map { tx -> tx to ty } }
        val asked = theirs.map { (tx, ty) -> piece(site, z, tx, ty) } // all at once
        for ((k, at) in theirs.withIndex()) {
            val (tx, ty) = at
            val part = (asked[k].await() ?: return null).cls ?: continue
            for (j in 0 until 256) for (i in 0 until 256) {
                val sx = px + i - tx * 256; val sy = py + j - ty * 256
                if (sx in 0..255 && sy in 0..255) out[j * 256 + i] = part[sy * 256 + sx]
            }
        }
        return Tile(256, out, SystemClock.elapsedRealtime())
    }

    /** One picture of [site], asked for once however many of ours it is part of. A tile without classes = nothing driven there, null = no answer. It outlives the pass, so a pan keeps it. */
    private fun piece(site: TrafficElsewhere.Site, z: Int, x: Int, y: Int): Deferred<Tile?> {
        val key = "${site.switch}/$z/$x/$y"; val now = SystemClock.elapsedRealtime()
        return synchronized(pieces) {
            pieces[key]?.takeIf { now - it.at < MAX_AGE_MS }?.tile ?: scope.async<Tile?> {
                val got = siteGate.withPermit { if (SourceHealth.canTry(site.breaker, System.currentTimeMillis())) fetchPiece(site, z, x, y) else null }
                if (got == null) synchronized(pieces) { pieces.remove(key) } // no answer is not kept
                got
            }.also { pieces[key] = Piece(now, it) }
        }
    }

    private fun fetchPiece(site: TrafficElsewhere.Site, z: Int, x: Int, y: Int): Tile? = try {
        http.newCall(Request.Builder().url(site.tile(z, x, y)).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { r ->
            if (r.code == 204 || r.code == 404) Tile(256, null, SystemClock.elapsedRealtime()) // nothing driven there
            else {
                val body = r.body?.bytes()?.takeIf { r.isSuccessful && it.size in 1..1_000_000 }
                decode(body ?: throw java.io.IOException("traffic ${r.code}"), site.palette).takeIf { it.w == 256 && it.cls != null } ?: throw java.io.IOException("traffic: no picture")
            }
        }.also { SourceHealth.recordSuccess(site.breaker) }
    } catch (e: Exception) {
        android.util.Log.i(TAG, "${site.switch} z=$z failed ${e.message?.takeIf { it.startsWith("traffic") } ?: e.javaClass.simpleName}")
        // A phone without a network says nothing about the site.
        if (e !is java.net.UnknownHostException && e !is java.net.ConnectException) SourceHealth.recordFailure(site.breaker, System.currentTimeMillis(), hardBlock = e.message?.let { it.startsWith("traffic ") && it.takeLast(3) in REFUSALS } == true)
        null
    }

    /** Decoded at full size (the lines are 3 to 6 px wide, a reduced sample size would lose them) into one class byte per pixel. */
    private fun decode(body: ByteArray, pal: TrafficSampler.Palette): Tile {
        val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val bmp = BitmapFactory.decodeByteArray(body, 0, body.size, o) ?: return Tile(0, null, SystemClock.elapsedRealtime())
        try {
            val w = bmp.width
            if (w != bmp.height || w !in 64..1024) return Tile(0, null, SystemClock.elapsedRealtime())
            val px = IntArray(w * w); bmp.getPixels(px, 0, w, 0, 0, w, w)
            return Tile(w, ByteArray(w * w) { TrafficSampler.classify(px[it], pal).toByte() }, SystemClock.elapsedRealtime())
        } finally { bmp.recycle() }
    }

    private suspend fun vectorTile(z: Int, x: Int, y: Int): ByteArray? {
        val key = "$z/$x/$y"
        synchronized(vectors) { vectors[key] }?.let { return it }
        val f = RoadNameTiles.fetch ?: return null
        val b = runCatching { f(z, x, y) }.getOrNull() ?: return null
        synchronized(vectors) { vectors[key] = b }
        return b
    }

    private fun ensureLayers(style: Style) {
        if (style.getSource(SRC) == null) {
            // A new style (another look): the lines it lost are drawn again, not held for unchanged.
            lastKey = null; lastHash = 0
            style.addSource(GeoJsonSource(SRC, GeoJsonOptions().withMaxZoom(15).withTolerance(0.2f)))
        }
        if (style.getLayer(MINOR) != null) return
        lastKey = null // new layers start hidden: a pass shows them
        var below: String? = null
        for (id in LAYERS) {
            val major = if (id == CASE_MAJOR || id == MAJOR) 1 else 0
            val color = id == MINOR || id == MAJOR
            val layer = LineLayer(id, SRC).withProperties(
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.visibility(Property.NONE),
            )
            if (color) layer.setProperties(PropertyFactory.lineSortKey(Expression.get("c"))) // worst color on top; four values, four draw segments
            layer.setFilter(Expression.eq(Expression.get("m"), Expression.literal(major)))
            if (major == 0) layer.setMinZoom(TrafficRoads.MINOR_GROUP_MIN_ZOOM) // set once; the data pass adds tertiary from 14.5
            // The lowest goes where the picture layer goes, each next one on the one before.
            style.place(layer, below?.let { MapLayerOrder.Slot.Above(it) } ?: MapLayerOrder.traffic(StyleStack(style)))
            below = id
        }
        lastLook = null
    }

    /** dp width by zoom ([TrafficRoads.lineWidthDp]); the casing is 1 dp wider on each side. */
    private fun width(k: Float, extra: Float): Expression = Expression.interpolate(
        Expression.linear(), Expression.zoom(),
        *listOf(11.0, 14.0, 17.0).map { Expression.stop(it.toFloat(), (TrafficRoads.lineWidthDp(it) * k).toFloat() + extra) }.toTypedArray(),
    )

    /** Written once per theme or dial change, not per pass. On the dark map the colors of Google's own
     *  traffic pictures, on the light map the same hues one step darker. */
    private fun look(style: Style) {
        val k = AppTune.value("trafficLineScale", 1.0).coerceIn(0.5, 3.0).toFloat()
        val key = "$dark/$k"
        if (key == lastLook) return
        lastLook = key
        val c = if (dark) intArrayOf(0xFF11E198.toInt(), 0xFFFACB43.toInt(), 0xFFF04E42.toInt(), 0xFFA92727.toInt())
        else intArrayOf(0xFF0DB070.toInt(), 0xFFEFAE00.toInt(), 0xFFD93C30.toInt(), 0xFF8E1F1F.toInt())
        val col = Expression.match(
            Expression.get("c"),
            Expression.literal(1.0), Expression.color(c[0]),
            Expression.literal(2.0), Expression.color(c[1]),
            Expression.literal(3.0), Expression.color(c[2]),
            Expression.color(c[3]),
        )
        val casing = if (dark) 0xFF0B0F18.toInt() else 0xFFFFFFFF.toInt()
        for (id in listOf(MAJOR, MINOR)) (style.getLayer(id) as? LineLayer)?.setProperties(PropertyFactory.lineColor(col), PropertyFactory.lineWidth(width(k, 0f)))
        for (id in listOf(CASE_MAJOR, CASE_MINOR)) (style.getLayer(id) as? LineLayer)?.setProperties(
            PropertyFactory.lineColor(Expression.color(casing)), PropertyFactory.lineWidth(width(k, 2f)),
        )
    }

    private fun setLayersVisible(style: Style, show: Boolean) {
        val vis = if (show) Property.VISIBLE else Property.NONE
        for (id in LAYERS) {
            style.getLayer(id)?.setProperties(PropertyFactory.visibility(vis))
        }
    }

    private fun clearLines(style: Style) {
        if (lastHash == 0) return
        lastHash = 0; lastKey = null
        setLayersVisible(style, false)
        style.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(EMPTY)
    }

    private fun stop(style: Style) {
        job?.cancel(); job = null
        pending?.let { main.removeCallbacks(it) }; pending = null
        lastKey = null; lastHash = 0
        for (id in LAYERS) runCatching { style.removeLayer(id) }
        lastLook = null
        // Emptied, not removed: an upload may still be on its way to it. ensureLayers takes it as it is.
        style.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(EMPTY)
        release()
    }

    private fun release() {
        synchronized(tiles) { tiles.clear() }
        synchronized(pieces) { pieces.clear() }
        synchronized(vectors) { vectors.clear() }
    }

    private val fallback = Runnable { checkFallback() }

    private fun waitForLines() {
        main.removeCallbacks(fallback)
        main.postDelayed(fallback, FALLBACK_MS)
    }

    /** Pictures but no lines after [FALLBACK_MS]: the pictures take over until the layer is next
     *  switched on. With no picture either (no signal, a constrained link, in the background) there is
     *  nothing to take over with, so the lines are tried again. */
    private fun checkFallback() {
        if (!enabled || firstLinesMs >= 0 || lastDoneAt > 0 && lastDoneAt >= enabledAt) return
        if (!gotPicture || LowDataMode.enabled || !AppVisibility.foreground.value) {
            mapRef?.get()?.let { sync(it) }
            return waitForLines()
        }
        val style = styleRef?.get() ?: return
        android.util.Log.w(TAG, "no traffic lines after ${FALLBACK_MS}ms: drawing the pictures")
        pictures = true
        enabled = false
        stop(style)
        rerun?.invoke(style, dark)
    }

    private fun tileX(lng: Double, z: Int) = floor((lng + 180.0) / 360.0 * (1 shl z)).toInt()
    private fun tileY(lat: Double, z: Int): Int {
        val r = Math.toRadians(lat.coerceIn(-85.05, 85.05))
        return floor((1.0 - Math.log(Math.tan(r) + 1.0 / Math.cos(r)) / Math.PI) / 2.0 * (1 shl z)).toInt()
    }
}

// ---- The pictures themselves, drawn when the lines cannot be ----

/** Google's lines are about 1.8% of a picture's side (a freeway 11 px of 256), so the size a picture is
 *  drawn at sets their width: at 100 dp a freeway is near 3 dp, about the lines' own width. */
private const val GOOGLE_PICTURE_DP = 100

/** The size a traffic picture is drawn at, in dp. Bing's lines are about 7 px wide at every zoom, meant
 *  for a density-1 screen: one picture pixel per screen pixel keeps them thin. */
internal fun trafficPictureDp(bing: Boolean, density: Float): Int =
    if (bing) (256f / density.coerceIn(1f, 4f)).toInt().coerceIn(64, 256) else GOOGLE_PICTURE_DP

/** The deepest picture asked for. Google's stop at 16 (issue #800): closer in, MapLibre scales the z16
 *  one. Asking for z17 and z18 meant up to 16 requests per z16 tile, Google throttled them per
 *  connection, and the ones that never came left z13 pictures stretched into fat bands. */
internal fun trafficPictureMaxZoom(bing: Boolean): Float = if (bing) BingTraffic.MAX_ZOOM.toFloat() else 16f

/** Zoom and value stops of a paint property: [base] to z14, [street] from z16, where the lines in the
 *  picture are only 2 to 4 px wide and need color, not width. */
internal fun trafficPictureStops(base: Float, street: Float): FloatArray = floatArrayOf(14f, base, 16f, street)

private fun ramp(base: Float, street: Float): Expression = trafficPictureStops(base, street).let {
    Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(it[0], it[1]), Expression.stop(it[2], it[3]))
}

/** The picture layer's paint, by source and theme: Bing's pictures are pale mint and Google's teal, so
 *  the dark map turns both to the lines' green. */
internal fun trafficPictureLook(layer: RasterLayer, bing: Boolean, dark: Boolean) {
    class Look(val opacity: Float, val hue: Float, val brightest: Float, val saturation: Float)
    val l = when {
        bing && dark -> Look(0.6f, -40f, 0.65f, 0.4f)
        bing -> Look(0.95f, 0f, 0.9f, 0.5f)
        dark -> Look(1f, -38f, 0.64f, -0.2f)
        else -> Look(0.95f, 0f, 1f, 0f)
    }
    layer.setProperties(
        PropertyFactory.rasterOpacity(ramp(l.opacity, 1f)),
        PropertyFactory.rasterHueRotate(l.hue),
        PropertyFactory.rasterBrightnessMax(l.brightest),
        PropertyFactory.rasterSaturation(ramp(l.saturation, (l.saturation + 0.35f).coerceAtMost(1f))),
        PropertyFactory.rasterContrast(ramp(0f, 0.25f)),
    )
}
