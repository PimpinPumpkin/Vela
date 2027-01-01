package app.vela.offline

import android.content.Context
import android.os.SystemClock
import app.vela.core.model.LatLng
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The open-data places layer (Overture Places baked to PMTiles by `tools/build-places-region.sh`,
 * one archive per region, hosted on the `places-overlays` release with a manifest). Two ways it
 * reaches the map: an archive downloaded into `files/places/` (offline, indexed by bbox like the
 * building overlays), else the manifest's regions covering the view, streamed by HTTP range
 * requests. Business POIs with a prominence baked in, so the map draws them the way it draws
 * Google's ambient dots and Google is asked only when one is tapped.
 */
@Singleton
class PlacesTileStore @Inject constructor(
    @ApplicationContext context: Context,
    http: OkHttpClient,
) : PmtilesRegionStore(context, http, "places")

/**
 * The offline basemap: the same OpenMapTiles-schema vector tiles OpenFreeMap serves online, baked
 * per region by planetiler from the Geofabrik extract (`.github/workflows/basemap-tiles.yml`) and
 * hosted on the `basemap-tiles` release. Never streamed (online, OpenFreeMap is the same data,
 * fresher); an installed archive covering the view replaces the style's tile source, so a region
 * download shows the map itself with no signal, not just routes and places.
 */
@Singleton
class BasemapTileStore @Inject constructor(
    @ApplicationContext context: Context,
    http: OkHttpClient,
) : PmtilesRegionStore(context, http, "basemap") {
    /** The archive to draw [center] from: the smallest installed one whose box covers the point AND
     *  that actually holds a tile there, else the smallest covering one, else null.
     *
     *  The coverage test is what keeps the map from going blank (issue #552). A bounding box is a
     *  rectangle and a region is not, so a neighbor's box routinely covers a point its tiles do not
     *  reach - a small state next door can even have the SMALLER box and win the old pick outright.
     *  The result was no vector basemap at all over that strip, with the traffic raster and the
     *  place pins still drawing on top of bare land. [PmtilesReader.hasRoads] asks the file instead:
     *  not "is there a tile here" (a bake emits tiles across its whole box from global base data,
     *  so that answers yes over the neighbor and out to sea) but "does the tile here carry the road
     *  network", which only the OSM-derived part of the bake does.
     *  A probe that cannot answer (an unreadable file, a format this reader does not know, a zoom
     *  outside the archive) leaves the old rule in charge, so this can only ever improve the pick. */
    fun installedFor(center: LatLng?, mounted: File? = null, view: List<LatLng> = emptyList(), keepMounted: Boolean = false): File? {
        val c = center ?: return null
        val index = readIndexPublic()
        // OFFLINE THE MOUNTED ARCHIVE STAYS WHILE ANY OF THE VIEW IS IN IT (issue #552, fourth
        // round, 2026-09-22). The eager unmount below is right online, where the streamed tiles
        // take over the moment the center leaves the data; offline nothing takes over, so on a
        // recorded pan from Scranton across the New York line the whole screen went blank for
        // twelve seconds, the Pennsylvania half included, until the pan back remounted the file.
        // With [keepMounted] the archive in use is kept as long as its roads still reach the
        // center, the ring around it or any corner of the viewport; only a view entirely outside
        // its data lets go of it.
        if (keepMounted && mounted != null && idOf(mounted) != WORLD_ID && mounted.exists()) {
            val (mx, my) = PmtilesReader.tileOf(c.lat, c.lng, COVERAGE_PROBE_Z)
            if (viewTouches(mounted, mx, my, view)) {
                // Unless the center is in another downloaded region's roads and in none of this
                // one's (#902): that region is the one being looked at, and it stayed blank until
                // every corner of the view had left this archive.
                if (coverage(mounted, mx, my) != false) return mounted
                return installed().entries
                    .filter { (id, f) -> id != WORLD_ID && f != mounted && (index[id]?.let { b -> c.lat in b[0]..b[2] && c.lng in b[1]..b[3] } ?: true) }
                    .sortedBy { (id, _) -> index[id]?.let { b -> (b[2] - b[0]) * (b[3] - b[1]) } ?: Double.MAX_VALUE }
                    .firstOrNull { (_, f) -> coverage(f, mx, my) == true }?.value ?: mounted
            }
        }
        // The WORLD archive is never a normal candidate: it covers every point on earth, so the
        // area sort would rank it last anyway, and the roads probe below would reject it outright
        // (it carries no transportation layer at any zoom). It is the explicit last resort instead.
        val boxArea = { id: String -> index[id]?.let { b -> (b[2] - b[0]) * (b[3] - b[1]) } ?: Double.MAX_VALUE }
        val (tx, ty) = PmtilesReader.tileOf(c.lat, c.lng, COVERAGE_PROBE_Z)
        // OFFLINE A FRESH MOUNT NEEDS ONLY ROADS SOMEWHERE IN VIEW (2026-09-26, a head unit with a
        // whole state downloaded: roads for a moment at start, then the world archive's bare
        // states and nothing else). The online rule below wants roads at the center, in the whole
        // ring and under every viewport corner; one corner over a lake, a forest or the sea is a
        // definite no, and offline that no fell through to the world archive. Worse, the mounted
        // archive was then the world one, which the keep rule above skips, so the strict test ran
        // again on every idle and the state never came back. With nothing to stream, any
        // downloaded archive whose roads reach the view beats the world archive, and its box only
        // has to hold the center or a corner (a wide car screen centered just over a state line
        // still shows the state it can).
        if (keepMounted) {
            val points = listOf(c) + view
            val inView = installed().entries
                .filter { (id, _) -> id != WORLD_ID }
                .filter { (id, _) -> index[id]?.let { b -> points.any { p -> p.lat in b[0]..b[2] && p.lng in b[1]..b[3] } } ?: true }
                .sortedBy { (id, _) -> boxArea(id) }
            var unreadable: File? = null
            for ((_, f) in inView) {
                if (viewTouches(f, tx, ty, view)) return f
                if (unreadable == null && coverage(f, tx, ty) == null) unreadable = f
            }
            // A region on screen that none of those points reach (it fills the top of the screen
            // while the center is past its edge, or sits whole inside a wide view), found by the
            // tile in the middle of the part of its box on screen (#902).
            onScreen(points, index, except = null).firstOrNull()?.let { return it }
            return unreadable ?: worldArchive()
        }
        val covering = installed().entries
            .filter { (id, _) -> id != WORLD_ID }
            .filter { (id, _) -> index[id]?.let { b -> c.lat in b[0]..b[2] && c.lng in b[1]..b[3] } ?: true }
            .sortedBy { (id, _) -> boxArea(id) }
        if (covering.isEmpty()) return worldArchive()
        // "Cannot tell" and "definitely no roads here" are NOT the same answer, and collapsing them
        // was the second half of issue #552: past a region's real data but still inside its
        // bounding box, every probe said a definite no and the pick mounted the archive regardless,
        // painting an empty map over streamed tiles that were about to arrive. Crossing the box
        // edge then unmounted it, so panning along a download's border alternated gray and network
        // (HirschBerge). A definite no from everything that could cover the point means NOTHING
        // here is worth mounting; only an archive we could not READ leaves the old rule in charge,
        // because that is the case where asking told us nothing.
        // HYSTERESIS AT THE EDGE (issue #552, third round). A swap reloads the whole style, so
        // it must not happen on every camera idle while the view wanders along a download's
        // border. Unmounting stays eager (the center tile has no roads: stream, never draw gray
        // over tiles the network can supply), but MOUNTING a candidate that is not already the one
        // in use needs the whole VISIBLE VIEW to hold roads: the corners of the viewport ([view])
        // and the ring of z12 tiles around the center. The reporter's video was at a 200 km wide
        // zoom, where a fixed ring is a rounding error; keying on the corners means an archive is
        // mounted only once the border has left the screen, and once the border shows the view
        // keeps streaming instead of flipping the style every couple of seconds.
        // ONLINE THE ARCHIVE IS MOUNTED ONLY WHILE THE WHOLE VIEW IS INSIDE IT (issue #552, fourth
        // round, the online half). The mounted archive used to be kept until the CENTER tile left
        // its data, so with a border on screen the far side drew nothing while the center was
        // still inside, and a pan along the border, with the center wobbling across it, reloaded
        // the style at every crossing (the reporter's video: gray, then network, then gray). Now
        // the archive is in use exactly when the ring and the corners are all inside it: the
        // moment a border comes on screen the view streams, and it keeps streaming, one reload
        // each way, none while the border stays in view. Offline is the [keepMounted] rule above.
        var unreadable = false
        for ((_, f) in covering) {
            when (coverage(f, tx, ty)) {
                true -> if (ringCovered(f, tx, ty) && cornersCovered(f, view)) return f
                null -> unreadable = true
                false -> Unit
            }
        }
        // Nothing here holds the map. Online that means stream it; the caller's shallow rule turns
        // the world archive down while there is a connection, so this only ever draws when there
        // is nothing else at all.
        return if (unreadable) covering.first().value else worldArchive()
    }

    /**
     * The other installed regions on screen beside [mounted], smallest box first, at most
     * [MAX_JOINED] - 1 (#902): see [onScreen].
     */
    fun othersInView(mounted: File, center: LatLng?, view: List<LatLng>): List<File> {
        val c = center ?: return emptyList()
        return onScreen(listOf(c) + view, readIndexPublic(), except = mounted).take(MAX_JOINED - 1)
    }

    /** Installed regions, not the world file nor [except], whose box meets the box of [points]
     *  (the center first, then the viewport corners) and whose roads reach the center tile, the
     *  ring around it, a corner, or the tile in the middle of the part of the region's box on
     *  screen; smallest box first. */
    private fun onScreen(points: List<LatLng>, index: Map<String, DoubleArray>, except: File?): List<File> {
        if (points.isEmpty()) return emptyList()
        val c = points[0]
        val view = points.drop(1)
        val s = points.minOf { it.lat }; val n = points.maxOf { it.lat }
        val w = points.minOf { it.lng }; val e = points.maxOf { it.lng }
        val (tx, ty) = PmtilesReader.tileOf(c.lat, c.lng, COVERAGE_PROBE_Z)
        return installed().entries
            .filter { (id, f) -> id != WORLD_ID && f != except && f.exists() }
            .mapNotNull { (id, f) -> index[id]?.let { b -> f to b } }
            .filter { (_, b) -> b[0] <= n && b[2] >= s && b[1] <= e && b[3] >= w }
            .sortedBy { (_, b) -> (b[2] - b[0]) * (b[3] - b[1]) }
            .filter { (f, b) ->
                if (viewTouches(f, tx, ty, view)) return@filter true
                // The middle of the part of its box on screen: inside a small region shown whole,
                // and on the visible side of a big one only partly in view.
                val mid = LatLng((maxOf(b[0], s) + minOf(b[2], n)) / 2, (maxOf(b[1], w) + minOf(b[3], e)) / 2)
                val (bx, by) = PmtilesReader.tileOf(mid.lat, mid.lng, COVERAGE_PROBE_Z)
                coverage(f, bx, by) == true
            }
            .map { it.first }
    }

    /** The whole planet at low zoom (`WORLD_ID`), the floor under everything else: coastlines,
     *  water, boundaries and place labels, so losing the network away from a downloaded region is
     *  a coarse map rather than an empty screen. Baked by `world-lowzoom.yml`; it holds no roads,
     *  which is why it bypasses the coverage probe, and its shallow max zoom is what keeps it
     *  offline-only without a rule of its own. */
    fun worldArchive(): File? = installed()[WORLD_ID]

    /** Pull the world archive once, if it is not already here. Best effort and quiet: it is a
     *  floor under the map, so failing to get it leaves everything exactly as it was. */
    suspend fun ensureWorld(url: String, onProgress: (Int) -> Unit = {}): Boolean {
        if (worldArchive() != null) return true
        // The bbox is the whole planet on purpose; nothing sorts against it because the pick
        // filters it out of the candidate list by id.
        return download(
            Region(WORLD_ID, "World", url, 0.0, -85.0, -180.0, 85.0, 180.0),
            onProgress = onProgress,
        )
    }

    private fun probeKey(f: File, x: Int, y: Int) = "${f.name}|$x|$y"

    /** True with roads, false definitely without, null when the file could not answer. */
    /** Every z12 tile around (x, y) holds roads in [f], "cannot tell" counted as yes so an
     *  unreadable neighbor never blocks a mount the center tile earned. */
    private fun ringCovered(f: File, x: Int, y: Int): Boolean {
        for (dx in -1..1) for (dy in -1..1) {
            if (dx == 0 && dy == 0) continue
            if (coverage(f, x + dx, y + dy) == false) return false
        }
        return true
    }

    /** Roads of [f] reach the center tile, one of the eight around it, or a viewport corner. */
    private fun viewTouches(f: File, x: Int, y: Int, view: List<LatLng>): Boolean {
        if (coverage(f, x, y) == true) return true
        for (dx in -1..1) for (dy in -1..1) if (coverage(f, x + dx, y + dy) == true) return true
        return view.any { p ->
            val (cx, cy) = PmtilesReader.tileOf(p.lat, p.lng, COVERAGE_PROBE_Z)
            coverage(f, cx, cy) == true
        }
    }

    /** Every viewport corner's z12 tile holds roads in [f]; "cannot tell" counts as yes. */
    private fun cornersCovered(f: File, view: List<LatLng>): Boolean = view.none { p ->
        val (x, y) = PmtilesReader.tileOf(p.lat, p.lng, COVERAGE_PROBE_Z)
        coverage(f, x, y) == false
    }

    private fun coverage(f: File, x: Int, y: Int): Boolean? {
        coverageCache.get(probeKey(f, x, y))?.let { return it }
        val answer = PmtilesReader.hasRoads(f, COVERAGE_PROBE_Z, x, y)
        // Only a definite answer is remembered: "cannot tell" must not harden into "no".
        if (answer != null) coverageCache.put(probeKey(f, x, y), answer)
        return answer
    }

    /** Probes are memoized per archive and tile: this runs on every camera idle, and the answer for
     *  a tile cannot change while the file is installed. */
    private val coverageCache = android.util.LruCache<String, Boolean>(256)

    /** The archive's own max zoom, read from the PMTiles v3 header (byte 101). A region baked
     *  shallower than [FULL_MAP_ZOOM] - the workflow drops a level when a bake would pass GitHub's
     *  2 GiB asset limit - draws as a blurred, detail-less version of the same map at street zoom,
     *  which is worse than the tiles we can stream (issue #552). Null when it cannot be read. */
    fun maxZoomOf(file: File): Int? = runCatching {
        file.inputStream().use { s ->
            val head = ByteArray(102)
            if (s.read(head) < 102) return@runCatching null
            if (String(head, 0, 7) != "PMTiles") return@runCatching null
            head[101].toInt() and 0xFF
        }
    }.getOrNull()

    companion object {
        /** What the online tiles carry; an archive at least this deep is as good as streaming. */
        const val FULL_MAP_ZOOM = 14

        /** The zoom the coverage probe asks about. A tile here is about ten kilometers across:
         *  fine enough to tell a neighboring state's archive from the right one, coarse enough
         *  that a lake or a stretch of farmland inside the right region still has a tile. */
        const val COVERAGE_PROBE_Z = 12
        /** Regions drawn together offline when several are on screen (#902). */
        const val MAX_JOINED = 3

        /** The id of the global low-zoom archive, kept out of the per-region candidate list. */
        const val WORLD_ID = "world"
    }
}

/** One folder of per-region PMTiles archives under `files/<folder>/` with an `index.json` of bboxes,
 *  a hosted manifest of regions, downloads, deletes and the covering-archive lookups. */
abstract class PmtilesRegionStore(
    private val context: Context,
    private val http: OkHttpClient,
    private val folder: String,
) {
    /** A delta the bake published against an earlier revision: applicable only to an archive
     *  installed at exactly [fromRev]. Absent until the bake publishes one. */
    data class Delta(val fromRev: Int, val url: String, val sizeMb: Double)

    data class Region(val id: String, val name: String, val url: String, val sizeMb: Double, val s: Double, val w: Double, val n: Double, val e: Double, val rev: Int = 0, val delta: Delta? = null) {
        /** The region's real boundary where [RegionPolys] has one (the places and basemap catalogs
         *  share the routing catalog's ids), else the box (issue #599). */
        fun covers(lat: Double, lng: Double): Boolean =
            RegionPolys.covers(id, lat, lng) ?: RegionPolys.boxCovers(s, w, n, e, lat, lng)
        fun covers(p: LatLng) = covers(p.lat, p.lng)
        fun area() = (n - s) * (e - w)
        fun boxArea() = area()
    }

    private val root: File get() = File(app.vela.offline.StorageLocation.root(context), folder)
    private val indexFile: File get() = File(root, "index.json")
    private val indexLock = Any()
    private val downloadMutex = Mutex()

    // Large archives must not die on the shared client's short call timeout (the overlay stores' rule).
    private val downloadHttp: OkHttpClient = http.newBuilder()
        .callTimeout(0, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /** The memo came from the server and not from the copy an earlier run kept. */
    @Volatile private var cachedChecked = false
    @Volatile private var cached: List<Region>? = null
    @Volatile private var cachedAtMs = 0L
    @Volatile private var lastMissMs = 0L

    /** The installed file of [id], or where a first copy goes. */
    private fun fileFor(id: String) = installed()[id] ?: File(root, "$id.pmtiles")

    /**
     * Where a new copy of [id] goes: `<id>.pmtiles` when none is installed, else the next
     * `<id>@<n>.pmtiles`. MapLibre keeps an archive's header and directories in memory by its path
     * for the life of the process, so a new file at the old path was read at the old offsets and
     * every tile it had not drawn yet failed until the app restarted. Under a new name the map
     * mounts it as a new source.
     */
    private fun nextFileFor(id: String): File {
        val current = installed()[id] ?: return File(root, "$id.pmtiles")
        return File(root, "$id@${generationOf(current) + 1}.pmtiles")
    }

    /** Every copy of [id] but [keep] removed: the copies an update replaced. */
    private fun dropOtherCopies(id: String, keep: File) {
        root.listFiles { f -> f.extension == "pmtiles" && idOf(f) == id && f.name != keep.name }.orEmpty().forEach { it.delete() }
    }

    /** Installed archives: id -> file. Anything in the folder counts, indexed or not (a dropped-in
     *  test archive still renders); the index only adds the bbox. Of two copies of one id (an update
     *  cut off before it removed the old one) the newer counts. */
    fun installed(): Map<String, File> =
        root.listFiles { f -> f.extension == "pmtiles" }.orEmpty()
            .groupBy { idOf(it) }
            .mapValues { (_, copies) -> copies.maxBy { generationOf(it) } }

    fun installedIds(): Set<String> = installed().keys

    /** The manifest, or an empty list when it cannot be read. For the map's own lookups, which
     *  run on camera idle: a download asks [manifestOrNull], which can tell the two apart. */
    suspend fun manifest(manifestUrl: String): List<Region> {
        // The memo EXPIRES. A bake publishes a new revision while the app is running, and a process
        // that lives for days would otherwise never see it: no Update offered, no delta taken.
        cached?.let { if (SystemClock.elapsedRealtime() - cachedAtMs < MANIFEST_TTL_MS) return it }
        // A missing or unreachable manifest is remembered for a while: this runs on every camera
        // idle, and without the memo each pan retried the fetch.
        if (SystemClock.elapsedRealtime() - lastMissMs < MISS_MEMO_MS) return emptyList()
        val fetched = fetchManifest(manifestUrl, http, mayBeOld = true)
        if (!fetched?.regions.isNullOrEmpty()) remember(fetched) else lastMissMs = SystemClock.elapsedRealtime()
        return fetched?.regions.orEmpty()
    }

    /**
     * The manifest for a download: the memo while it is fresh, else fetched now, and null when it
     * cannot be read. A recent miss does not count here, and the read gets [MANIFEST_TIMEOUT_S]
     * and a second try. An empty list from [manifest] can also mean unreachable, which a region
     * download must not take for nothing published: it would call the region ready with no map.
     */
    suspend fun manifestOrNull(manifestUrl: String): List<Region>? {
        cached?.let { if (cachedChecked && SystemClock.elapsedRealtime() - cachedAtMs < MANIFEST_TTL_MS) return it }
        val fetched = fetchManifest(manifestUrl, manifestHttp, mayBeOld = false)
            ?: run { kotlinx.coroutines.delay(MANIFEST_RETRY_MS); fetchManifest(manifestUrl, manifestHttp, mayBeOld = false) }
        if (!fetched?.regions.isNullOrEmpty()) remember(fetched)
        return fetched?.regions
    }

    private fun remember(read: Catalog) {
        cached = read.regions
        cachedChecked = read.checked
        cachedAtMs = SystemClock.elapsedRealtime()
        lastMissMs = 0L
    }

    private class Catalog(val regions: List<Region>, val checked: Boolean)

    private suspend fun fetchManifest(url: String, client: OkHttpClient, mayBeOld: Boolean): Catalog? = withContext(Dispatchers.IO) {
        runCatching {
            val read = app.vela.core.net.Manifests.read(client, url, mayBeOld)
            Catalog(parseManifest(read.text), read.checked)
        }.getOrNull()
    }

    // The manifests are a few hundred KB: past the shared client's 12 s on a slow link.
    private val manifestHttp: OkHttpClient = http.newBuilder()
        .callTimeout(MANIFEST_TIMEOUT_S, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /** The ONE source URI for [center]: the smallest installed archive covering it, else the smallest
     *  manifest region covering it. One, not every match: regions nest (a city test box inside its
     *  state), and two archives on the style drew every business in the overlap twice. An installed
     *  archive with no index entry (a dropped-in test file) counts as covering everything. */
    /** What [sourcesFor] picked: the source URIs and the picked archive's bake date (`rev`, YYYYMMDD,
     *  0 when unknown). The app hides the basemap's own points only over an archive baked with the
     *  one-set bake. Returned together because two camera-idle lookups can overlap, and a shared
     *  "last picked" field let one lookup read the other's answer. */
    data class Pick(val uris: List<String>, val rev: Int)

    /**
     * The archives to draw for a view centered on [center] with the visible box [view] (`[S,W,N,E]`,
     * null for the center alone). Installed archives win: every one whose box touches the view is
     * mounted together (grid cells, SPEC 7.6: a view over a cell edge used to show one cell and
     * nothing past the edge), minus any archive nested inside another mounted one (a whole region
     * beside its own cells draws the region alone, or the overlap drew twice), nearest to the center
     * first and at most [MAX_MOUNTED]. Local archives are used only while one of them holds the
     * center; a view centered outside every installed archive streams the smallest manifest region
     * covering the center, which fills the whole screen online. `rev` is the OLDEST mounted rev, so
     * one pre-landmark archive keeps the basemap's own points.
     */
    suspend fun sourcesFor(center: LatLng?, manifestUrl: String, view: DoubleArray? = null): Pick {
        val local = installed()
        val c = center ?: return local.entries.firstOrNull()
            ?.let { (id, f) -> Pick(listOf("pmtiles://file://${f.absolutePath}"), installedRev(id)) } ?: Pick(emptyList(), 0)
        val index = readIndex()
        fun holdsCenter(id: String) = index[id]?.let { b -> c.lat in b[0]..b[2] && c.lng in b[1]..b[3] } ?: true
        fun touchesView(id: String): Boolean {
            val b = index[id] ?: return true
            val v = view ?: return holdsCenter(id)
            return b[0] < v[2] && b[2] > v[0] && b[1] < v[3] && b[3] > v[1]
        }
        if (local.keys.any { holdsCenter(it) }) {
            val hits = local.keys.filter { touchesView(it) }
            fun nested(id: String): Boolean {
                val i = index[id] ?: return false
                return hits.any { o ->
                    val ob = index[o] ?: return@any false
                    o != id && ob[0] <= i[0] && ob[2] >= i[2] && ob[1] <= i[1] && ob[3] >= i[3] &&
                        (!ob.contentEquals(i) || o < id)
                }
            }
            val kept = hits.filter { !nested(it) }
                .sortedBy { id -> index[id]?.let { b -> Math.hypot((b[0] + b[2]) / 2 - c.lat, (b[1] + b[3]) / 2 - c.lng) } ?: 0.0 }
                .take(MAX_MOUNTED)
            return Pick(kept.map { "pmtiles://file://${local.getValue(it).absolutePath}" }, kept.minOf { installedRev(it) })
        }
        val streamed = runCatching { manifest(manifestUrl) }.getOrDefault(emptyList())
            .filter { it.covers(c) }
            .minByOrNull { it.area() } ?: return Pick(emptyList(), 0)
        return Pick(listOf("pmtiles://${streamed.url}"), streamed.rev)
    }

    /** Download [region]'s archive for offline use. True when installed (or already was). */
    /** [replace] downloads a fresh copy over an installed archive: the new file lands in `.tmp` and
     *  is renamed over the old one only when complete and verified, so a failed or canceled update
     *  leaves the region as it was (the Update button used to delete first, 2026-09-22). */
    suspend fun download(region: Region, replace: Boolean = false, active: () -> Boolean = { true }, onProgress: (Int) -> Unit): Boolean = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            if (!replace && installed()[region.id] != null) { onProgress(100); return@withLock true }
            root.mkdirs()
            val file = nextFileFor(region.id)
            val tmp = File(root, "${region.id}.pmtiles.tmp")
            runCatching {
                downloadHttp.newCall(Request.Builder().url(region.url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val total = resp.body!!.contentLength()
                    var read = 0L
                    var lastPct = -1
                    resp.body!!.byteStream().use { input ->
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                if (!active()) error("canceled")
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                read += n
                                if (total > 0) (100 * read / total).toInt().let { p -> if (p != lastPct) { lastPct = p; onProgress(p) } }
                            }
                        }
                    }
                }
                check(tmp.length() > 127 && tmp.inputStream().use { s -> ByteArray(7).let { s.read(it); String(it) } } == "PMTiles") { "not a PMTiles archive" }
                check(tmp.renameTo(file)) { "rename failed" }
                dropOtherCopies(region.id, file)
                synchronized(indexLock) {
                    writeIndex(readIndex() + (region.id to doubleArrayOf(region.s, region.w, region.n, region.e)))
                    writeRev(region.id, region.rev)
                    writeDead(region.id, 0)
                }
                onProgress(100)
                true
            }.getOrElse { e ->
                android.util.Log.w("VelaRegion", "${region.id}: $folder download failed (${e.javaClass.simpleName})")
                tmp.delete()
                false
            }
        }
    }

    /**
     * Update an installed archive with the manifest's delta instead of downloading it whole.
     *
     * Only when the patch is FOR the installed revision, and only when the archive is actually
     * installed. Everything else (no delta published, a revision gap, a patch that does not apply,
     * a fingerprint that does not match) answers false and the caller downloads the region, which
     * is what it would have done anyway. The patch is applied in place, so this needs the patch's
     * own size in free space rather than a second copy of the region.
     *
     * [log] gets one line per attempt, for the diagnostics ring: a region that quietly falls back
     * to a full download every week is the failure mode worth being able to see.
     */
    suspend fun updateWithDelta(
        region: Region,
        onProgress: (Int) -> Unit,
        log: (String) -> Unit = {},
        onApply: () -> Unit = {}, // the patch is down; checking and writing it shows no percent
    ): Boolean = withContext(Dispatchers.IO) {
        val delta = region.delta ?: run { log("${region.id}: no delta published for rev ${region.rev}"); return@withContext false }
        val file = fileFor(region.id)
        if (!file.exists()) { log("${region.id}: not installed"); return@withContext false }
        val have = installedRev(region.id)
        if (have != delta.fromRev) {
            log("${region.id}: installed rev $have, patch is from ${delta.fromRev}")
            return@withContext false
        }
        // A patch appends and leaves the tiles it replaced behind, so without something to reclaim
        // them a file updated this way forever would drift from what a fresh download holds: the
        // same tiles, more bytes. `PmtilesCompact` reclaims them locally after the patch lands, so
        // this only has to catch the case where that has been failing - no free space, say - and
        // fall back to the download of last resort rather than let the file grow without end.
        val dead = deadBytes(region.id)
        if (dead > file.length() / 2) {
            log("${region.id}: ${dead / 1024} KB dead in a ${file.length() / 1024} KB archive and compaction is not keeping up, taking it whole")
            return@withContext false
        }
        downloadMutex.withLock {
            val tmp = File(root, "${region.id}.vpatch.tmp")
            val ok = runCatching {
                downloadHttp.newCall(Request.Builder().url(delta.url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val total = resp.body!!.contentLength()
                    var read = 0L
                    var lastPct = -1
                    resp.body!!.byteStream().use { input ->
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                read += n
                                if (total > 0) (100 * read / total).toInt().let { p -> if (p != lastPct) { lastPct = p; onProgress(p) } }
                            }
                        }
                    }
                }
                onApply()
                when (val outcome = PmtilesPatch.apply(file, tmp)) {
                    is PmtilesPatch.Outcome.Applied -> {
                        log("${region.id}: patched ${delta.fromRev} -> ${region.rev}, " +
                            "${tmp.length() / 1024} KB down, ${outcome.tiles} tiles, " +
                            "${outcome.deadBytes / 1024} KB dead")
                        var carried = dead + outcome.deadBytes
                        // Past a fifth of the file, rewrite it without the dead bytes. This is
                        // local: every live tile is already here, so it costs a pass over the file
                        // and nothing on the network, and the result is the layout the bake
                        // publishes. A refusal is fine - the archive is correct either way.
                        // The patched file keeps its name: the map goes on reading the old
                        // directory it holds in memory, whose tiles are all still in the file, until
                        // the app restarts. A compaction is a new file and takes a new name.
                        if (carried > file.length() / DEAD_LIMIT_DIVISOR || compactAlways()) {
                            val into = nextFileFor(region.id)
                            when (val c = PmtilesCompact.compact(file, into)) {
                                is PmtilesCompact.Outcome.Done -> {
                                    carried = 0
                                    dropOtherCopies(region.id, into)
                                    log("${region.id}: compacted ${c.beforeBytes / 1024} KB to ${c.afterBytes / 1024} KB")
                                }
                                is PmtilesCompact.Outcome.Refused ->
                                    log("${region.id}: not compacted, ${c.why}")
                            }
                        }
                        synchronized(indexLock) {
                            writeRev(region.id, region.rev)
                            writeDead(region.id, carried)
                        }
                        true
                    }
                    is PmtilesPatch.Outcome.Refused -> {
                        log("${region.id}: patch refused, ${outcome.why}")
                        false
                    }
                }
            }.getOrElse { log("${region.id}: patch download failed, ${it.javaClass.simpleName}"); false }
            tmp.delete()
            onProgress(100)
            ok
        }
    }

    /** Install an archive already on disk (a grid cell's places slice) as [id] over [box]
     *  (`[s, w, n, e]`): the same magic check, rename, index and rev a download ends with. */
    suspend fun installFile(id: String, tmp: File, box: DoubleArray, rev: Int): Boolean = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            runCatching {
                root.mkdirs()
                check(tmp.length() > 127 && tmp.inputStream().use { s -> ByteArray(7).let { s.read(it); String(it) } } == "PMTiles") { "not a PMTiles archive" }
                val file = nextFileFor(id)
                if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
                dropOtherCopies(id, file)
                synchronized(indexLock) {
                    writeIndex(readIndex() + (id to box))
                    writeRev(id, rev)
                    writeDead(id, 0)
                }
                true
            }.getOrElse { tmp.delete(); false }
        }
    }

    fun delete(id: String) {
        root.listFiles { f -> f.extension == "pmtiles" && idOf(f) == id }.orEmpty().forEach { it.delete() }
        synchronized(indexLock) { writeIndex(readIndex() - id); writeRev(id, 0); writeDead(id, 0) }
    }

    /** Bytes in the installed archive that patches have superseded: the only way a patched file
     *  differs from a freshly downloaded one. */
    fun deadBytes(id: String): Long = synchronized(indexLock) { readDead().optLong(id, 0L) }

    /** The manifest rev the installed archive came from (0 for archives older than revs). */
    fun installedRev(id: String): Int = synchronized(indexLock) { readRevs().optInt(id, 0) }

    /** The newest manifest rev among the installed archives that belong to routing region
     *  [region]: the one with its id and every one whose box center it covers, the rule its Update
     *  refreshes by. [skip] leaves out grid cells' slices, which have their own row; the world
     *  basemap never counts. 0 when none is installed. */
    fun newestRevFor(region: RoutingRegion, skip: Set<String> = emptySet()): Int {
        val index = readIndex()
        return installedIds()
            .filter { id -> id !in skip && id != BasemapTileStore.WORLD_ID }
            .filter { id -> id == region.id || index[id]?.let { b -> region.covers((b[0] + b[2]) / 2, (b[1] + b[3]) / 2) } == true }
            .maxOfOrNull { installedRev(it) } ?: 0
    }

    /** Installed archives whose manifest rev is newer than the installed one. */
    fun updatable(manifest: List<Region>): List<Region> {
        val ids = installedIds()
        return manifest.filter { it.id in ids && it.rev > installedRev(it.id) }
    }

    private fun readRevs(): JSONObject =
        runCatching { JSONObject(File(root, "revs.json").readText()) }.getOrDefault(JSONObject())

    private fun readDead(): JSONObject =
        runCatching { JSONObject(File(root, "dead.json").readText()) }.getOrDefault(JSONObject())

    private fun writeDead(id: String, bytes: Long) {
        root.mkdirs()
        app.vela.core.util.AtomicFiles.writeText(File(root, "dead.json"), readDead().put(id, bytes).toString())
    }

    private fun writeRev(id: String, rev: Int) {
        root.mkdirs()
        app.vela.core.util.AtomicFiles.writeText(File(root, "revs.json"), readRevs().put(id, rev).toString())
    }

    /** Installed archives whose bbox center falls inside [s],[w],[n],[e]: the ones that belong to
     *  a region being removed. */
    fun idsInside(s: Double, w: Double, n: Double, e: Double): List<String> =
        readIndex().filter { (_, b) -> (b[0] + b[2]) / 2 in s..n && (b[1] + b[3]) / 2 in w..e }.keys.toList()

    /** The installed region archives whose box holds [p] (not a "world" one: low zooms only),
     *  smallest first. What offline search reads beside the packs. */
    fun archivesAt(p: LatLng): List<File> {
        val index = readIndexPublic()
        return installed().filterKeys { it != "world" }.mapNotNull { (id, f) ->
            val b = index[id] ?: return@mapNotNull null
            if (p.lat in b[0]..b[2] && p.lng in b[1]..b[3]) ((b[2] - b[0]) * (b[3] - b[1])) to f else null
        }.sortedBy { it.first }.map { it.second }
    }

    protected fun readIndexPublic(): Map<String, DoubleArray> = readIndex()

    private fun readIndex(): Map<String, DoubleArray> = runCatching {
        if (!indexFile.exists()) return emptyMap()
        val arr = JSONArray(indexFile.readText())
        (0 until arr.length()).associate { i ->
            val o = arr.getJSONObject(i); val b = o.getJSONArray("bbox")
            o.getString("id") to doubleArrayOf(b.getDouble(0), b.getDouble(1), b.getDouble(2), b.getDouble(3))
        }
    }.getOrDefault(emptyMap())

    private fun writeIndex(index: Map<String, DoubleArray>) {
        root.mkdirs()
        val arr = JSONArray()
        index.forEach { (id, b) -> arr.put(JSONObject().put("id", id).put("bbox", JSONArray(b.toList()))) }
        app.vela.core.util.AtomicFiles.writeText(indexFile, arr.toString())
    }

    companion object {
        /** The region id of an archive file: `<id>.pmtiles` or a later copy, `<id>@<n>.pmtiles`. */
        fun idOf(f: File): String = f.nameWithoutExtension.substringBefore('@')

        /** Which copy of its id [f] is: 0 for `<id>.pmtiles`, n for `<id>@<n>.pmtiles`. */
        internal fun generationOf(f: File): Long = f.nameWithoutExtension.substringAfter('@', "0").toLongOrNull() ?: 0L

        /** A `{regions:[...]}` manifest's rows. Throws on anything that is not one. */
        internal fun parseManifest(json: String): List<Region> {
            val arr = JSONObject(json).getJSONArray("regions")
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val b = o.getJSONArray("bbox") // [S, W, N, E]
                val d = o.optJSONObject("delta")
                Region(
                    o.getString("id"), o.optString("name", o.getString("id")), o.getString("url"), o.optDouble("sizeMb", 0.0),
                    b.getDouble(0), b.getDouble(1), b.getDouble(2), b.getDouble(3), o.optInt("rev"),
                    d?.let { Delta(it.optInt("fromRev"), it.getString("url"), it.optDouble("sizeMb", 0.0)) },
                )
            }
        }

        /** Installed archives mounted at once by [sourcesFor]: each is three layers, and a
         *  state-wide view over small cells would otherwise mount dozens. */
        private const val MAX_MOUNTED = 8
        private const val MISS_MEMO_MS = 10 * 60 * 1000L
        /** A download's manifest read, per try, and the pause before the second try. */
        private const val MANIFEST_TIMEOUT_S = 30L
        private const val MANIFEST_RETRY_MS = 2_000L
        /** Dead space a patched archive may carry before it is rewritten without it. */
        private const val DEAD_LIMIT_DIVISOR = 5

        /** `adb shell setprop debug.vela.compact true` rewrites after EVERY patch, so the rewrite
         *  can be watched on a device without waiting for a tenth update. The same escape hatch as
         *  debug.vela.fps: it touches nothing the user can see. */
        private fun compactAlways(): Boolean = runCatching {
            @Suppress("PrivateApi")
            val m = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
            (m.invoke(null, "debug.vela.compact") as? String).orEmpty()
        }.getOrDefault("") == "true"
        /** How long a fetched catalog is reused. Bakes are daily at most, so an hour is plenty and
         *  still cheap: this runs on camera idle, not per frame. */
        private const val MANIFEST_TTL_MS = 60 * 60 * 1000L
    }
}
