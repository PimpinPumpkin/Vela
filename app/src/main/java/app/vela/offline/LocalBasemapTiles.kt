package app.vela.offline

import java.io.File
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Online, the map's basemap tiles come from a DOWNLOADED region file wherever one covers the tile,
 * and from the network everywhere else, with no change to the map's style (user 2026-10-02).
 *
 * Mounting a downloaded file as the map's source swapped the whole style at every edge of the
 * downloaded data, a full reload and a visible flicker (zooming far out from inside a region did it
 * twice), and streaming instead spent data on a map the phone already holds. This hook sits in
 * MapLibre's own HTTP client: a request for a streamed basemap tile (OpenFreeMap, OpenMapTiles
 * schema, the same schema the region files are baked in) is answered from the file when the tile
 * lies wholly inside the region's boundary, padded by [EDGE_PAD_DEG] (the files are cut to the
 * boundary, and the shipped boundaries are simplified to about 5 km), and the file is a full-depth
 * bake. Everything else goes to the network as before. Offline the phone mounts the file as the
 * map's source (MapViewModel.pickBasemapArchive).
 *
 * The car map draws from the files offline through this hook too ([fileTiles]): its snapshotter
 * cannot mount a file the way the phone does (SPEC 7.5), so its style asks for tiles at an address
 * no network serves, and every such request is answered here, from a file or empty. While its
 * snapshots draw the streamed map held offline, the streamed requests that reach this hook are
 * answered here too ([cacheOnly]).
 */
object LocalBasemapTiles : Interceptor {
    private val TILE_URL = Regex("""^https://tiles\.openfreemap\.org/planet/[^/]+/(\d+)/(\d+)/(\d+)\.pbf""")
    /** The streamed basemap's tile index (TileJSON), which the styles name as the source's `url`. */
    private val INDEX_URL = Regex("""^https://tiles\.openfreemap\.org/planet/?(\?.*)?$""")
    /** The car's file tiles: `<preferred file key>/<installed set>/z/x/y`. The host never resolves. */
    private const val FILE_HOST = "vela-basemap.invalid"
    private val FILE_URL = Regex("""^https://vela-basemap\.invalid/([0-9a-f]+)/[0-9a-f]+/(\d+)/(\d+)/(\d+)\.pbf""")
    private const val EDGE_PAD_DEG = 0.05

    private class Archive(val id: String, val file: File, val maxZoom: Int, val box: DoubleArray? = null)

    @Volatile private var installed = false

    /** Hands MapLibre an HTTP client carrying this hook (same dispatcher limits as its default).
     *  Must run AFTER MapLibre.getInstance: the HTTP class refuses to load before it. Once. */
    fun installIntoMapLibre() {
        if (installed) return
        installed = true
        runCatching {
            org.maplibre.android.module.http.HttpRequestUtil.setOkHttpClient(
                okhttp3.OkHttpClient.Builder()
                    .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 20 })
                    .addInterceptor(this)
                    .addInterceptor(StreamedPmtiles) // a streamed archive's tiles, read by Vela, not by MapLibre's PMTiles path
                    // After the local hooks: a tile answered from a file or an archive is not proof of a network.
                    .addInterceptor(app.vela.core.net.NetHealth.interceptor)
                    .addInterceptor(app.vela.diag.NetCount) // after the local hook too: only what reaches the network
                    .addInterceptor(ReleaseRedirects) // a release file's signed address, kept between range reads
                    .build(),
            )
        }.onFailure { installed = false; android.util.Log.w("VelaLocalTiles", "could not install the tile hook: ${it.message}") }
        growCache()
    }

    /** What MapLibre keeps of the tiles it fetched, on a phone with [freeBytes] free: its own 50 MB holds the streets, satellite pictures and
     *  archive ranges together, so a day of browsing pushed the streets round home out and the next start fetched them again. */
    internal fun cacheBytes(freeBytes: Long): Long = (freeBytes / 20).coerceIn(CACHE_MIN_BYTES, CACHE_MAX_BYTES)

    /** MapLibre forgets the size with the process, so it is set at each start. */
    private fun growCache() = runCatching {
        val context = org.maplibre.android.MapLibre.getApplicationContext()
        org.maplibre.android.offline.OfflineManager.getInstance(context).setMaximumAmbientCacheSize(
            cacheBytes(context.filesDir.usableSpace),
            object : org.maplibre.android.offline.OfflineManager.FileSourceCallback {
                override fun onSuccess() = Unit
                override fun onError(message: String) { android.util.Log.w("VelaLocalTiles", "map cache size: $message") }
            },
        )
    }.onFailure { android.util.Log.w("VelaLocalTiles", "map cache size: ${it.message}") }

    private const val CACHE_MIN_BYTES = 50L * 1024 * 1024
    private const val CACHE_MAX_BYTES = 256L * 1024 * 1024

    @Volatile private var archives: List<Archive> = emptyList()
    private val coveredCache = object : LinkedHashMap<String, String?>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>?) = size > 4096
    }

    @Volatile var served = 0L
        private set

    /** The installed region files, re-read after every download or delete (cheap: a folder listing
     *  and one header read per file). The world file and shallow bakes are left out. */
    @Volatile private var signature = ""

    // Every installed file, the world file and shallow bakes included, for the car's file tiles.
    @Volatile private var files: Map<String, File> = emptyMap()
    @Volatile private var worldFile: File? = null

    @Synchronized
    fun refresh(installed: Map<String, File>, worldId: String, fullZoom: Int) {
        val sig = installed.entries.sortedBy { it.key }.joinToString("|") { (id, f) -> "$id:${f.length()}:${f.lastModified()}" }
        if (sig == signature) return
        signature = sig
        files = installed.filterValues { it.exists() }
        worldFile = files[worldId]
        archives = installed.filter { (id, f) -> id != worldId && f.exists() }
            .mapNotNull { (id, f) ->
                val h = PmtilesReader.header(f) ?: return@mapNotNull null
                if (h.maxZoom < fullZoom) null else Archive(id, f, h.maxZoom, h.bounds)
            }
        synchronized(coveredCache) { coveredCache.clear() }
        synchronized(touchingCache) { touchingCache.clear() }
        android.util.Log.i("VelaLocalTiles", "downloaded basemaps usable online: ${archives.joinToString { it.id }.ifEmpty { "none" }} (of ${installed.size} installed)")
    }

    /** A key for an installed file's id: a place name has no business in an address MapLibre logs. */
    private fun keyOf(id: String): String = Integer.toHexString(id.hashCode())

    /**
     * The tile template a car style draws from the downloaded files with, [preferredId] first
     * (the file picked for the view, as the phone mounts one). Its middle part changes with the
     * installed set, so a tile cached by the engine from an older file is never asked for again.
     */
    fun fileTiles(preferredId: String): String =
        "https://$FILE_HOST/${keyOf(preferredId)}/${Integer.toHexString(signature.hashCode())}/{z}/{x}/{y}.pbf"

    /**
     * Set while the car's snapshots draw the streamed map held offline ([BasemapPick.CACHED], SPEC
     * 7.5 rule 7). MapLibre reads its cache before the network, so a streamed request that reaches
     * this hook is one the cache could not settle, and a failed one would fail the snapshot: a
     * tile the cache lacks is answered empty ([emptyMiss]), and the tile index, asked again once
     * its cached copy has expired, is answered as not modified ([indexKept]). A failed index
     * request fails every later snapshot of that style.
     */
    @Volatile var cacheOnly = false

    @Volatile var emptied = 0L
        private set

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url.toString()
        FILE_URL.find(url)?.let { return fileTile(req, it) }
        if (cacheOnly && INDEX_URL.matches(url)) return indexKept(req)
        val m = TILE_URL.find(url) ?: return chain.proceed(req)
        val list = archives
        if (list.isNotEmpty()) {
            val z = m.groupValues[1].toInt(); val x = m.groupValues[2].toInt(); val y = m.groupValues[3].toInt()
            tile(list, z, x, y)?.let { return ok(req, it) }
        }
        if (cacheOnly) return emptyMiss(req)
        return chain.proceed(req)
    }

    /**
     * The tile index as not modified ([cacheOnly]): MapLibre has already drawn from its expired
     * cached copy, and a 304 keeps it with no error. With no copy in the cache the source never
     * loads, and the car's watch hands the map to the files (`CarCacheWatch`).
     */
    private fun indexKept(req: okhttp3.Request): Response {
        android.util.Log.i("VelaLocalTiles", "streamed tile index kept from the map cache")
        return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(304).message("Not Modified")
            .body(ByteArray(0).toResponseBody(null)).build()
    }

    /**
     * An empty tile for a streamed tile the cache lacks ([cacheOnly]). `must-revalidate` with no
     * age stores it as unusable, so the cache never answers with it later and an online request
     * still goes to the network.
     */
    private fun emptyMiss(req: okhttp3.Request): Response {
        emptied++
        if (emptied == 1L || emptied % 50 == 0L) android.util.Log.i("VelaLocalTiles", "streamed tiles not in the map cache, drawn empty: $emptied")
        return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(204).message("No Content")
            .header("Cache-Control", "must-revalidate")
            .body(ByteArray(0).toResponseBody(null)).build()
    }

    /**
     * A car file tile: from the full-depth region whose boundary holds the tile, else from the
     * preferred file, else from the world file, else empty (204, which the engine draws as a tile
     * with nothing in it). Never the network: there is none behind this address.
     */
    private fun fileTile(req: okhttp3.Request, m: MatchResult): Response {
        val z = m.groupValues[2].toInt(); val x = m.groupValues[3].toInt(); val y = m.groupValues[4].toInt()
        val want = m.groupValues[1]
        val preferred = files.entries.firstOrNull { keyOf(it.key) == want }?.value
        val bytes = archives.takeIf { it.isNotEmpty() }?.let { tile(it, z, x, y) }
            ?: archives.takeIf { it.isNotEmpty() }?.let { joinedTile(it, z, x, y) }
            ?: preferred?.let { PmtilesReader.tileBytes(it, z, x, y) }
            ?: worldFile?.takeIf { it != preferred }?.let { PmtilesReader.tileBytes(it, z, x, y) }
            ?: return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(204).message("No Content")
                .body(ByteArray(0).toResponseBody(null)).build()
        return ok(req, bytes)
    }

    private fun ok(req: okhttp3.Request, bytes: ByteArray): Response {
        served++
        if (served == 1L || served % 50 == 0L) android.util.Log.i("VelaLocalTiles", "basemap tiles from downloaded files: $served")
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "application/x-protobuf")
            .body(bytes.toResponseBody("application/x-protobuf".toMediaType()))
            .build()
    }

    private fun tile(list: List<Archive>, z: Int, x: Int, y: Int): ByteArray? {
        val key = "$z/$x/$y"
        val id = synchronized(coveredCache) {
            if (coveredCache.containsKey(key)) coveredCache[key]
            else coveringId(list, z, x, y).also { coveredCache[key] = it }
        } ?: return null
        val a = list.firstOrNull { it.id == id } ?: return null
        if (z > a.maxZoom) return null
        return PmtilesReader.tileBytes(a.file, z, x, y)
    }

    /**
     * A tile no single region holds whole, from every full-depth region whose boundary reaches it,
     * joined into one ([MvtMerge]) so a border tile draws both sides (#902). The one region's tile
     * when only one reaches it; null when none does.
     */
    private fun joinedTile(list: List<Archive>, z: Int, x: Int, y: Int): ByteArray? {
        val ids = touchingIds(list, z, x, y)
        if (ids.isEmpty()) return null
        val tiles = list.filter { it.id in ids && z <= it.maxZoom }.mapNotNull { PmtilesReader.tileBytes(it.file, z, x, y) }
        return MvtMerge.merge(tiles)
    }

    private val touchingCache = object : LinkedHashMap<String, Set<String>>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Set<String>>?) = size > 4096
    }

    /** The regions whose file's bounds meet the tile; without bounds in its header, a region
     *  whose boundary, padded, holds the tile's center or one of its corners. A low-zoom tile can
     *  hold a whole region and none of its corners. */
    private fun touchingIds(list: List<Archive>, z: Int, x: Int, y: Int): Set<String> {
        val key = "$z/$x/$y"
        synchronized(touchingCache) { touchingCache[key] }?.let { return it }
        val n = 1 shl z
        val w = x.toDouble() / n * 360.0 - 180.0
        val e = (x + 1).toDouble() / n * 360.0 - 180.0
        fun lat(ty: Double) = Math.toDegrees(kotlin.math.atan(kotlin.math.sinh(Math.PI * (1 - 2.0 * ty / n))))
        val north = lat(y.toDouble()); val south = lat(y + 1.0); val mid = lat(y + 0.5)
        val pts = listOf(
            mid to (w + e) / 2,
            north + EDGE_PAD_DEG to w - EDGE_PAD_DEG, north + EDGE_PAD_DEG to e + EDGE_PAD_DEG,
            south - EDGE_PAD_DEG to w - EDGE_PAD_DEG, south - EDGE_PAD_DEG to e + EDGE_PAD_DEG,
        )
        val ids = list.filter { a ->
            a.box?.let { b -> b[0] <= north && b[2] >= south && b[1] <= e && b[3] >= w }
                ?: pts.any { (la, lo) -> RegionPolys.covers(a.id, la, lo) == true }
        }.mapTo(HashSet()) { it.id }
        synchronized(touchingCache) { touchingCache[key] = ids }
        return ids
    }

    /** The region whose boundary holds the whole tile with a margin, or null. */
    private fun coveringId(list: List<Archive>, z: Int, x: Int, y: Int): String? {
        val n = 1 shl z
        val w = x.toDouble() / n * 360.0 - 180.0
        val e = (x + 1).toDouble() / n * 360.0 - 180.0
        fun lat(ty: Int) = Math.toDegrees(kotlin.math.atan(kotlin.math.sinh(Math.PI * (1 - 2.0 * ty / n))))
        val north = lat(y); val south = lat(y + 1)
        val pts = listOf(
            north + EDGE_PAD_DEG to w - EDGE_PAD_DEG, north + EDGE_PAD_DEG to e + EDGE_PAD_DEG,
            south - EDGE_PAD_DEG to w - EDGE_PAD_DEG, south - EDGE_PAD_DEG to e + EDGE_PAD_DEG,
        )
        return list.firstOrNull { a -> pts.all { (la, lo) -> RegionPolys.covers(a.id, la, lo) == true } }?.id
    }
}
