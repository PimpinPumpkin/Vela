package app.vela.core.data

import app.vela.core.model.LatLng
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TreeMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sinh

/**
 * The street paint's ways and nodes by fixed squares (the web map's zoom 16 tiles, 480 m at 38 degrees), so a place read once is held
 * from any angle. A square holds what a box query for it answers, whole ways with their OpenStreetMap ids; [cut] then gives, for any
 * box, exactly what one query for that box would have: a way two squares share is one way, in the same (id) order, so the generator
 * builds the same marks. Checked on five saved cities in `PaintSquaresTest`.
 */
object PaintSquares {
    private const val ZOOM = 16
    private const val N = 1 shl ZOOM

    class RawWay(val id: Long, val way: PaintedRoads.Way) {
        internal val south = way.points.minOf { it.lat }
        internal val north = way.points.maxOf { it.lat }
        internal val west = way.points.minOf { it.lng }
        internal val east = way.points.maxOf { it.lng }
    }
    class RawNode(val id: Long, val node: PaintedRoads.Node)
    /** [sure] false: an empty answer nobody confirmed. */
    class Reply(val ways: List<RawWay>, val nodes: List<RawNode>, val sure: Boolean = true)

    private fun edgeLng(x: Int) = x * 360.0 / N - 180.0
    private fun edgeLat(y: Int) = Math.toDegrees(atan(sinh(PI - 2.0 * PI * y / N)))
    private fun xOf(lng: Double) = ((lng + 180.0) / 360.0 * N).toInt().coerceIn(0, N - 1)
    private fun yOf(lat: Double): Int {
        val r = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        return ((1.0 - Math.log(Math.tan(r) + 1.0 / cos(r)) / PI) / 2.0 * N).toInt().coerceIn(0, N - 1)
    }

    fun id(x: Int, y: Int): Long = x.toLong() * N + y
    fun x(id: Long): Int = (id / N).toInt()
    fun y(id: Long): Int = (id % N).toInt()

    /** The south, west, north, east of the squares [x0]..[x1], [y0]..[y1]. */
    private fun rect(x0: Int, y0: Int, x1: Int, y1: Int) = doubleArrayOf(edgeLat(y1 + 1), edgeLng(x0), edgeLat(y0), edgeLng(x1 + 1))
    fun box(id: Long): DoubleArray = rect(x(id), y(id), x(id), y(id))

    /** The squares [box] (south, west, north, east) touches, from its middle outward. */
    fun of(box: DoubleArray): List<Long> {
        val x0 = xOf(box[1]); val x1 = xOf(box[3]); val y0 = yOf(box[2]); val y1 = yOf(box[0])
        val out = ArrayList<Long>()
        for (x in x0..x1) for (y in y0..y1) out += id(x, y)
        fun off(id: Long): Int { val dx = 2 * x(id) - x0 - x1; val dy = 2 * y(id) - y0 - y1; return dx * dx + dy * dy }
        return out.sortedBy(::off)
    }

    /** [box] moved on by [by] times its size, the way it came from the box [from]; null when it did not move or jumped more than two sizes. */
    fun ahead(box: DoubleArray, from: DoubleArray?, by: Double): DoubleArray? {
        if (from == null) return null
        val h = box[2] - box[0]; val w = box[3] - box[1]
        val dy = (box[0] - from[0]) / h; val dx = (box[1] - from[1]) / w
        val m = maxOf(abs(dy), abs(dx))
        if (m < 1e-6 || m > 2.0) return null
        val up = dy / m * by * h; val right = dx / m * by * w
        return doubleArrayOf(box[0] + up, box[1] + right, box[2] + up, box[3] + right)
    }

    /** [ids] as few rectangles, each square in one of them, so one request asks for all of them and for nothing else. */
    fun boxes(ids: Collection<Long>): List<DoubleArray> {
        // Runs along a row (x0, x1, y0, y1), then equal runs of rows below each other joined.
        val out = ArrayList<IntArray>()
        for ((y, row) in ids.distinct().groupBy(::y).toSortedMap()) {
            val xs = row.map(::x).sorted()
            var i = 0
            while (i < xs.size) {
                var j = i
                while (j + 1 < xs.size && xs[j + 1] == xs[j] + 1) j++
                val above = out.firstOrNull { it[0] == xs[i] && it[1] == xs[j] && it[3] == y - 1 }
                if (above != null) above[3] = y else out += intArrayOf(xs[i], xs[j], y, y)
                i = j + 1
            }
        }
        return out.map { rect(it[0], it[2], it[1], it[3]) }
    }

    /**
     * What an Overpass box query answers: the ways that have a vertex inside the box or a segment crossing it, whole, and the nodes inside it.
     */
    fun clipToBox(ways: List<PaintedRoads.Way>, nodes: List<PaintedRoads.Node>, south: Double, west: Double, north: Double, east: Double): Pair<List<PaintedRoads.Way>, List<PaintedRoads.Node>> {
        fun inside(p: LatLng) = p.lat in south..north && p.lng in west..east
        fun crosses(a: LatLng, b: LatLng): Boolean {
            // Liang-Barsky on the segment a to b against the box, in degrees.
            var t0 = 0.0; var t1 = 1.0
            val dx = b.lng - a.lng; val dy = b.lat - a.lat
            val ps = doubleArrayOf(-dx, dx, -dy, dy)
            val qs = doubleArrayOf(a.lng - west, east - a.lng, a.lat - south, north - a.lat)
            for (i in 0..3) {
                if (ps[i] == 0.0) { if (qs[i] < 0.0) return false } else {
                    val r = qs[i] / ps[i]
                    if (ps[i] < 0.0) { if (r > t1) return false; if (r > t0) t0 = r } else { if (r < t0) return false; if (r < t1) t1 = r }
                }
            }
            return true
        }
        val w = ways.filter { way -> way.points.any(::inside) || (1 until way.points.size).any { crosses(way.points[it - 1], way.points[it]) } }
        return w to nodes.filter { inside(it.point) }
    }

    /** What a query for the box alone answers, taken from [r], a reply for a larger area or squares put together: side roads only where a marked crossing in the box touches them. */
    fun cut(r: Reply, south: Double, west: Double, north: Double, east: Double): Reply {
        fun side(w: RawWay) = PaintedRoads.isSideRoad(w.way.tags)
        val near = r.ways.filter { side(it) || (it.south <= north && it.north >= south && it.west <= east && it.east >= west) }
        val clip = clipToBox(near.mapNotNull { if (side(it)) null else it.way }, r.nodes.map { it.node }, south, west, north, east)
        val here: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())
        here.addAll(clip.first); here.addAll(clip.second)
        val ways = near.filter { side(it) || it.way in here }
        val marked = PaintedRoads.markedCrossingPoints(ways.map { it.way }, clip.second)
        return Reply(ways.mapNotNull { w -> PaintedRoads.crossedSideRoad(w.way, marked)?.let { if (it === w.way) w else RawWay(w.id, it) } }, r.nodes.filter { it.node in here }, r.sure)
    }

    /** Squares of the same reading, or of different days (a way or node in two of them comes from the newest), as one reply in id order. */
    internal fun join(squares: List<PaintSquareStore.Square>): Reply {
        val ways = TreeMap<Long, RawWay>(); val nodes = TreeMap<Long, RawNode>()
        for (s in squares.sortedByDescending { it.at }) {
            for (w in s.ways) if (w.id !in ways) ways[w.id] = w
            for (n in s.nodes) if (n.id !in nodes) nodes[n.id] = n
        }
        return Reply(ways.values.toList(), nodes.values.toList())
    }
}

/**
 * The squares on the phone, one gzipped file each in [dir] (3 to 9 KB in a city). A file's time stamp is its last use; over [maxBytes]
 * the least recently used go until a tenth is free. A file that cannot be read is deleted and the square counts as not held.
 */
class PaintSquareStore(private val dir: File, private val maxBytes: Long = 80L * 1024 * 1024, private val now: () -> Long = System::currentTimeMillis) {
    class Square(val at: Long, val ways: List<PaintSquares.RawWay>, val nodes: List<PaintSquares.RawNode>)

    // Coordinates in 1e-7 degrees, OpenStreetMap's own precision, so they come back as the same doubles; each point as the step from the last one.
    @Serializable private class W(val i: Long, val t: Map<String, String>, val g: IntArray)
    @Serializable private class P(val i: Long, val t: Map<String, String>, val a: Int, val o: Int)
    @Serializable private class Saved(val v: Int, val at: Long, val w: List<W>, val n: List<P>)

    private val memory = object : LinkedHashMap<Long, Square>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Square>?) = size > MEMORY
    }
    /** When each square looked at so far was read; 0 = not held. */
    private val times = HashMap<Long, Long>()
    private var used = -1L

    private fun file(id: Long) = File(dir, "${PaintSquares.x(id)}_${PaintSquares.y(id)}.gz")

    @Synchronized fun get(id: Long): Square? {
        memory[id]?.let { return it }
        if (times[id] == 0L) return null
        val f = file(id)
        val s = if (!f.isFile) null else runCatching { decode(f.readBytes()) }.getOrElse { f.delete(); null }
        times[id] = s?.at ?: 0L
        if (s != null) { memory[id] = s; f.setLastModified(maxOf(now(), f.lastModified())) }
        return s
    }

    fun held(id: Long): Boolean = at(id) > 0L
    /** Held and younger than [KEEP_MS]: not asked for again. */
    fun fresh(id: Long): Boolean = now() - at(id) in 0 until KEEP_MS
    @Synchronized private fun at(id: Long): Long = times[id] ?: get(id)?.at ?: 0L

    /** An answer nobody confirmed ([PaintSquares.Reply.sure] false) is held for [UNSURE_MS] in memory, never saved, and never takes the place of a square held. */
    @Synchronized fun put(id: Long, r: PaintSquares.Reply) {
        val s = Square(if (r.sure) now() else now() - KEEP_MS + UNSURE_MS, r.ways, r.nodes)
        if (r.sure || !held(id)) memory[id] = s
        times[id] = s.at
        if (!r.sure) return
        runCatching {
            dir.mkdirs()
            val f = file(id); val tmp = File(dir, f.name + ".tmp")
            val old = size(f); val kept = f.lastModified()
            tmp.writeBytes(encode(s))
            if (!tmp.renameTo(f)) { f.delete(); check(tmp.renameTo(f)) }
            f.setLastModified(maxOf(now(), kept))
            trim(size(f) - old)
        }
    }

    /** A held square becomes part of an area saved offline: the last to go. */
    @Synchronized fun keep(id: Long) { file(id).takeIf { it.isFile }?.setLastModified(now() + AREA_MS) }

    private fun size(f: File) = (f.length() + 4095) / 4096 * 4096 // what it takes on the disk

    private fun trim(added: Long) {
        used = if (used < 0) dir.listFiles().orEmpty().sumOf(::size) else used + added
        if (used <= maxBytes) return
        for (f in dir.listFiles().orEmpty().map { it to it.lastModified() }.sortedBy { it.second }) {
            if (used <= maxBytes * 9 / 10) break
            val s = size(f.first)
            if (!f.first.delete()) continue
            used -= s
            val xy = f.first.name.removeSuffix(".gz").split('_').mapNotNull { it.toIntOrNull() }
            if (xy.size == 2) PaintSquares.id(xy[0], xy[1]).let { times -= it; memory -= it }
        }
    }

    private fun e7(v: Double) = Math.round(v * 1e7).toInt()

    internal fun encode(s: Square): ByteArray {
        val saved = Saved(VERSION, s.at, s.ways.map { r ->
            val g = IntArray(r.way.points.size * 2)
            var a = 0; var o = 0
            r.way.points.forEachIndexed { k, p -> val la = e7(p.lat); val lo = e7(p.lng); g[2 * k] = la - a; g[2 * k + 1] = lo - o; a = la; o = lo }
            W(r.id, r.way.tags, g)
        }, s.nodes.map { P(it.id, it.node.tags, e7(it.node.point.lat), e7(it.node.point.lng)) })
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(json.encodeToString(Saved.serializer(), saved).toByteArray()) }
        return out.toByteArray()
    }

    internal fun decode(bytes: ByteArray): Square {
        val saved = json.decodeFromString(Saved.serializer(), GZIPInputStream(ByteArrayInputStream(bytes)).use { String(it.readBytes()) })
        check(saved.v == VERSION && saved.at > 0)
        return Square(saved.at, saved.w.map { w ->
            var a = 0; var o = 0
            PaintSquares.RawWay(w.i, PaintedRoads.Way(w.t, List(w.g.size / 2) { k -> a += w.g[2 * k]; o += w.g[2 * k + 1]; LatLng(a / 1e7, o / 1e7) }))
        }, saved.n.map { PaintSquares.RawNode(it.i, PaintedRoads.Node(it.t, LatLng(it.a / 1e7, it.o / 1e7))) })
    }

    companion object {
        const val KEEP_MS = 30 * 24 * 3_600_000L
        const val UNSURE_MS = 2 * 60_000L
        private const val AREA_MS = 365 * 24 * 3_600_000L
        private const val MEMORY = 128
        private const val VERSION = 1
        private val json = Json { ignoreUnknownKeys = true }
    }
}

/**
 * The street paint's one source: squares from [store], and the missing ones asked for with [ask] (a request for all of them; null when
 * it failed) in [scope], which outlives the map that wanted them. A square is never in two requests at once, and a new request waits
 * out the pause after a failed one.
 */
class PaintSupply(
    private val store: PaintSquareStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val now: () -> Long = System::currentTimeMillis,
    private val ask: (List<DoubleArray>) -> PaintSquares.Reply?,
) {
    /** What is on the phone for a box, [missing] squares of it not yet. */
    class View(val ways: List<PaintedRoads.Way>, val nodes: List<PaintedRoads.Node>, val missing: Int)

    private val lock = Any()
    private val flying = HashSet<Long>()
    private var running = 0
    private var failures = 0
    private var retryAt = 0L
    private val _arrivals = MutableStateFlow(0)
    /** Counts up when squares came or a request failed: time to look again. */
    val arrivals: StateFlow<Int> = _arrivals

    /** The paint input for [box] from the squares held, or null while there is none. Reads files: not on the main thread. */
    fun view(box: DoubleArray): View? {
        val ids = PaintSquares.of(box)
        val held = ids.mapNotNull(store::get)
        if (held.isEmpty()) return null
        val r = PaintSquares.cut(PaintSquares.join(held), box[0], box[1], box[2], box[3])
        return View(r.ways.map { it.way }, r.nodes.map { it.node }, ids.size - held.size)
    }

    /**
     * Asks for the squares of [box] that are missing or old, in one request with those of [soon] and [later]. A missing square of
     * [soon] (the view after this one) starts a request too, when none is running; [later] only fills one up. Returns at once.
     */
    fun want(box: DoubleArray, soon: List<DoubleArray> = emptyList(), later: List<DoubleArray> = emptyList()) {
        val (ids, must) = synchronized(lock) {
            if (now() < retryAt || running >= MAX_RUNNING) return
            val need = due(PaintSquares.of(box))
            val next = due(soon.flatMap(PaintSquares::of))
            if (need.isEmpty() && (next.isEmpty() || running > 0)) return
            // After a failure only what the view needs, half as much each time: a place too dense for one answer still comes.
            val cap = (squaresPerRequest(box[0]) shr failures.coerceAtMost(4)).coerceAtLeast(4)
            val ids = (if (failures > 0 && need.isNotEmpty()) need else (need + next + due(later.flatMap(PaintSquares::of))).distinct()).take(cap)
            flying.addAll(ids); running++
            ids to minOf(need.size, ids.size)
        }
        scope.launch { request(ids, must) }
    }

    private fun due(ids: List<Long>) = ids.filter { it !in flying && !store.fresh(it) }

    private fun request(ids: List<Long>, must: Int): Boolean {
        var ok = false
        try {
            val got = runCatching { ask(PaintSquares.boxes(ids)) }.getOrNull()
            if (got != null) ids.forEachIndexed { i, id ->
                val b = PaintSquares.box(id)
                store.put(id, PaintSquares.cut(got, b[0], b[1], b[2], b[3]))
                if (i == must - 1 && i < ids.lastIndex) _arrivals.update { it + 1 } // the view first, what lies ahead while it is drawn
            }
            ok = got != null
        } finally {
            synchronized(lock) {
                running--; flying.removeAll(ids.toSet())
                if (ok) { failures = 0; retryAt = 0L } else { retryAt = now() + PAUSES[failures.coerceAtMost(PAUSES.lastIndex)]; failures++ }
            }
            _arrivals.update { it + 1 }
        }
        return ok
    }

    /** The squares of an area saved offline, at most [AREA_KM2] around its middle, block by block, one request at a time and after the map's own. True when all of them are on the phone. */
    suspend fun saveArea(box: DoubleArray): Boolean {
        val lat = (box[0] + box[2]) / 2; val lng = (box[1] + box[3]) / 2
        val up = AREA_HALF_DEG; val side = up / cos(Math.toRadians(lat)).coerceAtLeast(0.1)
        val all = PaintSquares.of(doubleArrayOf(maxOf(box[0], lat - up), maxOf(box[1], lng - side), minOf(box[2], lat + up), minOf(box[3], lng + side)))
            .take((AREA_KM2 / squareKm2(lat)).toInt())
        var whole = true
        for (block in all.filter { !store.fresh(it) }.groupBy { PaintSquares.x(it) / 8 to PaintSquares.y(it) / 8 }.values) {
            var left = block; var tries = 0
            while (left.isNotEmpty() && tries < 4) {
                val go = synchronized(lock) {
                    left = left.filter { !store.fresh(it) }
                    (running == 0 && now() >= retryAt && left.isNotEmpty()).also { if (it) { flying.addAll(left); running++ } }
                }
                if (go) { tries++; if (request(left, 0)) left = emptyList() }
                if (go || left.isNotEmpty()) delay(AREA_PAUSE_MS)
            }
            if (left.isNotEmpty()) whole = false
        }
        all.forEach(store::keep)
        return whole
    }

    private fun squareKm2(lat: Double) = 0.374 * cos(Math.toRadians(lat)).let { it * it }.coerceAtLeast(0.02)
    private fun squaresPerRequest(lat: Double) = (REQUEST_KM2 / squareKm2(lat)).toInt()

    private companion object {
        const val MAX_RUNNING = 2
        /** 15.8 km2 of central Tokyo came in 2.0 s. */
        const val REQUEST_KM2 = 16.0
        const val AREA_KM2 = 250.0
        const val AREA_HALF_DEG = 0.15
        const val AREA_PAUSE_MS = 3_000L
        val PAUSES = longArrayOf(1_500L, 4_000L, 10_000L, 20_000L)
    }
}
