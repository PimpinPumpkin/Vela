package app.vela.ui.map

import android.content.Context
import android.util.Log
import app.vela.core.data.DrivingConvention
import app.vela.core.data.OverpassEndpoints
import app.vela.core.data.PaintSquareStore
import app.vela.core.data.PaintSquares
import app.vela.core.data.PaintSupply
import app.vela.core.data.PaintedRoads
import app.vela.core.model.LatLng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.maplibre.android.camera.CameraPosition
import java.io.File
import kotlin.math.abs

/**
 * The street paint of one box at a time, for the browse map or the drive: from the squares kept on the phone, what there is of them, while the
 * missing ones are asked for, with the crosswalks only Google's street tiles have ([StreetTiles]). The feed lives as long as the process, so a new style finds the paint of the old one ready made.
 * The browse map's
 * box is 7 by 3 squares, long the way the map goes, and gives way to the next one only when its edge comes near or the map rests.
 */
internal class StreetPaintFeed private constructor(private val supply: PaintSupply, private val drive: Boolean) {
    /** [missing]: squares of the box not on the phone yet. */
    class Shown(val box: DoubleArray, val ways: List<PaintedRoads.Way>, val nodes: List<PaintedRoads.Node>, val marks: List<PaintedRoads.Mark>, val missing: Int,
        internal val walks: List<List<LatLng>> = emptyList())

    /** The last paint made; the one of an earlier box while there is none for the new one. Its lists stay the same objects while nothing in them changed. */
    @Volatile var shown: Shown? = null
        private set
    private var seen = -1

    /** Counts up when squares or Google's street tiles came, or the map stands where nothing was laid out yet ([looked]). */
    val arrivals: Int get() = supply.arrivals.value + StreetTiles.came.value + moves.value

    /** Waits until that changed since [since], [ms] at most. */
    suspend fun await(since: Int, ms: Long) {
        withTimeoutOrNull(ms) { combine(supply.arrivals, StreetTiles.came, moves) { a, b, c -> a + b + c }.first { it != since } }
    }

    /** Paint ready made, newest first: the last start's, the ones of the places just left, and the one the map is moving to ([readyNext]). */
    @Volatile private var kept: List<Shown> = emptyList()
    private fun keep(s: Shown) { kept = (listOf(s) + kept.filter { it.box !== s.box && it !== s }).take(KEPT) }

    /** The paint already made that serves from this point on, or null. */
    fun ready(lat: Double, lng: Double): Shown? = (listOfNotNull(shown) + kept).let { all -> all.firstOrNull { inside(it.box, lat, lng) && !due(it.box, lat, lng) } ?: all.firstOrNull { inside(it.box, lat, lng) } }

    private val moves = MutableStateFlow(0)
    @Volatile private var at: DoubleArray? = null
    private var away = false

    /** Half the screen's height and width at the last step, degrees. Main thread. */
    private var viewLat = 0.004
    private var viewLng = 0.002

    /** Whether the paint of [box] fills the screen around the point (a little over half a square from its middle always counts). */
    fun inside(box: DoubleArray?, lat: Double, lng: Double): Boolean =
        box != null && abs(lat - (box[0] + box[2]) / 2) <= room((box[2] - box[0]) / 2, viewLat) && abs(lng - (box[1] + box[3]) / 2) <= room((box[3] - box[1]) / 2, viewLng)

    /** Whether the edge of [box] would come on the screen before another box can be on the map, at the speed the map has now. Then the next one goes up, whatever the finger does. */
    fun due(box: DoubleArray?, lat: Double, lng: Double): Boolean {
        if (box == null) return true
        val still = resting()
        return left(roomLat(box), lat - midLat(box), if (still) 0.0 else north, SPARE) < 0 ||
            left(roomLng(box), lng - midLng(box), if (still) 0.0 else east, SPARE / Math.cos(Math.toRadians(lat))) < 0
    }
    private fun midLat(b: DoubleArray) = (b[0] + b[2]) / 2
    private fun midLng(b: DoubleArray) = (b[1] + b[3]) / 2
    private fun roomLat(b: DoubleArray) = (b[2] - b[0]) / 2 - viewLat
    private fun roomLng(b: DoubleArray) = (b[3] - b[1]) / 2 - viewLng

    /** Whether it is time to lay out the next box: the way to the edge of [box] is made in 1.5 s at this speed, and is at most [AHEAD]. A stroke of the finger is fast
     *  but short, so its speed alone says little. */
    private fun soon(box: DoubleArray, lat: Double, lng: Double): Boolean = !resting() &&
        (comes(roomLat(box), lat - midLat(box), north, 1.0) || comes(roomLng(box), lng - midLng(box), east, Math.cos(Math.toRadians(lat))))

    /** While a hand moves the map: nothing to do for this place, the loop sleeps on. */
    fun quiet(box: DoubleArray, lat: Double, lng: Double): Boolean = seen == news() && !due(box, lat, lng) && !nextDue &&
        asked?.let { abs(lat - midLat(it)) <= (it[2] - it[0]) / 6 && abs(lng - midLng(it)) <= SQUARE / 2 } == true

    private fun news() = supply.arrivals.value + StreetTiles.came.value

    /** 3 by 3 squares around the point: what is asked for, and what a place with no paint yet gets first. */
    fun small(lat: Double, lng: Double) = boxAt(lat, lng, 3, 3)
    /** 7 by 3, long the way the map goes, or at rest the long way of the screen: a pan there and back stays inside. Only squares the phone holds are drawn in it, none is asked for because of it. */
    fun wide(lat: Double, lng: Double): DoubleArray = if (!resting()) ahead(lat, lng, north, east, viewLat, viewLng, 5) // not ready in time: the shorter one is there sooner
        else if (viewLat / Math.cos(Math.toRadians(lat)) > viewLng) boxAt(lat, lng, LONG, 3) else boxAt(lat, lng, 3, LONG)
    fun isSmall(b: DoubleArray) = maxOf((b[2] - b[0]) / Math.cos(Math.toRadians(b[0])), b[3] - b[1]) < 4 * SQUARE
    /** The box to ask for from here; it moves on when the map has left its middle square. */
    fun near(lat: Double, lng: Double): DoubleArray = asked?.takeIf { abs(lat - (it[0] + it[2]) / 2) <= (it[2] - it[0]) / 6 && abs(lng - (it[1] + it[3]) / 2) <= SQUARE / 2 } ?: small(lat, lng).also { asked = it }
    private var asked: DoubleArray? = null
    /** [near] moved on by [by] times its size the way the map last went. */
    fun onward(lat: Double, lng: Double, by: Double): DoubleArray? {
        val most = maxOf(abs(courseNorth), abs(courseEast))
        if (most == 0.0) return null
        val n = near(lat, lng); val k = SQUARE / 2 / most; val up = courseNorth * k; val right = courseEast * k
        return PaintSquares.ahead(n, doubleArrayOf(n[0] - up, n[1] - right, n[2] - up, n[3] - right), by)
    }

    /** A step of the camera, by a [hand] or not: the paint of a new place is laid out at once, not at the loop's next look, up to 0.8 s later. */
    fun looked(zoom: Double, lat: Double, lng: Double, turned: Boolean, hand: Boolean) {
        val dm = android.content.res.Resources.getSystem().displayMetrics
        val deg = 360.0 / 512.0 / Math.pow(2.0, zoom) / dm.density / 2
        val slant = Math.hypot(dm.widthPixels.toDouble(), dm.heightPixels.toDouble())
        viewLng = deg * if (turned) slant else dm.widthPixels.toDouble()
        viewLat = deg * Math.cos(Math.toRadians(lat)) * if (turned) slant else dm.heightPixels.toDouble()
        val box = at
        val close = zoom >= PaintedRoadsLayer.ZEBRA_MIN_ZOOM
        // How fast the map goes and where, over 80 ms. Nothing here makes an object: it runs at every step of the camera.
        val t = android.os.SystemClock.uptimeMillis()
        val ms = t - trackAt
        flown = !hand
        if (trackAt > 0 && flown && (abs(lat - trackLat) > 3 * viewLat || abs(lng - trackLng) > 3 * viewLng)) { jumped = true; wake() }
        if (ms > 300) { north = 0.0; east = 0.0 }
        if (ms > 80) {
            if (ms <= 300) {
                north = (lat - trackLat) * 1000 / ms; east = (lng - trackLng) * 1000 / ms
                if (maxOf(abs(north), abs(east)) < SLOW) { north = 0.0; east = 0.0 } else { courseNorth = north; courseEast = east }
            }
            trackAt = t; trackLat = lat; trackLng = lng
        }
        // The loop is woken twice for a box at most: to lay out the next one, and when the edge is near. For the rest it looks by itself.
        val now = close && due(box, lat, lng)
        if (now && !away) { hurry(); wake() }
        away = now
        if (close && !now && box != null && soon(box, lat, lng)) {
            val side = if (abs(north) > abs(east)) (if (north > 0) 1 else 2) else if (east > 0) 4 else 8
            if (nearBox !== box) { nearBox = box; nearSides = 0 }
            if (nearSides and side == 0) { nearSides = nearSides or side; nextDue = true; wake() }
        }
    }
    private fun wake() { moves.value++ }

    /** The map was put somewhere else, not by a hand; read once. */
    fun jump(): Boolean = jumped.also { jumped = false }
    private var jumped = false
    /** The last step of the camera was no hand's. A hand brings the streets with it, so what it reaches may be painted at once. */
    var flown = true
        private set
    private var trackAt = 0L
    private var trackLat = 0.0
    private var trackLng = 0.0
    /** Degrees a second, 0 at rest, and the last ones that were not. */
    private var north = 0.0
    private var east = 0.0
    private var courseNorth = 0.0
    private var courseEast = 0.0
    private fun resting() = (north == 0.0 && east == 0.0) || android.os.SystemClock.uptimeMillis() - trackAt > 300
    /** The box whose next one was called for, and in which directions: once for each is enough. */
    private var nearBox: DoubleArray? = null
    private var nearSides = 0
    private var nextDue = false

    /** Whether the box [readyNext] made last is needed within a second. */
    private var hurried = false

    /** Lays out the paint of the box the map is about to enter, with what squares the phone holds, when none that covers it is ready. Asks for nothing. Null: nothing done. */
    suspend fun readyNext(lat: Double, lng: Double): Shown? {
        if (drive) return null
        val from = at ?: return null
        if (!nextDue || resting()) return null
        nextDue = false
        val n = next(from, lat, lng, north, east, viewLat, viewLng)
        val box = n.box
        if (kept.any { !isSmall(it.box) && inside(it.box, n.lat, n.lng) && !due(it.box, n.lat, n.lng) }) return null
        hurried = n.seconds < 1.0
        return withContext(Dispatchers.Default) {
            aside(hurried) {
                supply.view(box)?.takeIf { it.ways.isNotEmpty() }?.let { v ->
                    val walks = walks(box)
                    Shown(box, v.ways, v.nodes, marks(box, v, walks), v.missing, walks)
                }
            }
        }?.also { keep(it) }
    }

    /**
     * The paint of [box] with the squares on the phone now, laid out again only when it changed. [soon] and [later]: what comes into
     * view next. [want]: the box to ask for, when it is not [box] itself. [url]: a saved reply read instead (`debug.vela.paintUrl`). [ask] false:
     * only what the phone holds.
     */
    suspend fun step(box: DoubleArray, soon: List<DoubleArray> = emptyList(), later: List<DoubleArray> = emptyList(), url: String = "", ask: Boolean = true, want: DoubleArray = box): Shown? {
        if (ask) at = box
        kept.firstOrNull { it.box === box }?.takeIf { url.isEmpty() }?.let { k -> // ready made; looked through for news at the loop's next step
            kept = kept.filter { it !== k }
            shown?.takeIf { it.marks.isNotEmpty() }?.let(::keep)
            shown = k
            seen = -1
            return k
        }
        val old = shown
        if (!drive && old != null && old.box !== box && old.marks.isNotEmpty()) keep(old) // the way back finds it
        val n = news() // a move alone changes nothing in the squares
        if (old == null || old.box !== box || n != seen) {
            val v = withContext(Dispatchers.IO) {
                if (url.isEmpty()) supply.view(box)
                else runCatching { PaintedRoads.fetchFrom(http, url) }.getOrNull()?.let { PaintSupply.View(it.first, it.second, 0) }
            }
            val walks = if (v == null) emptyList() else withContext(Dispatchers.IO) { walks(box) }
            if (v != null) {
                shown = if (old != null && v.ways == old.ways && v.nodes == old.nodes && walks == old.walks) Shown(box, old.ways, old.nodes, old.marks, v.missing, old.walks)
                else {
                    val marks = withContext(Dispatchers.Default) { marks(box, v, walks) }
                    Log.i(TAG, "${if (drive) "drive: " else ""}${v.ways.size} ways, ${v.nodes.size} nodes, ${marks.size} marks (${marks.count { it.source == "tile" }} of ${walks.size} crosswalks from tiles), ${v.missing} squares missing")
                    if (!drive && ask && marks.isNotEmpty()) last?.edit()?.putString(LAST, want.joinToString(","))?.apply() // the next start makes the small box, not the long one
                    Shown(box, v.ways, v.nodes, marks, v.missing, walks)
                }
            }
            seen = n
        }
        if (ask && url.isEmpty()) withContext(Dispatchers.IO) { supply.want(want, soon, later) }
        return shown?.takeIf { it.box[0] <= box[2] && it.box[2] >= box[0] && it.box[1] <= box[3] && it.box[3] >= box[1] } // not the paint of a place left behind
    }

    private fun walks(box: DoubleArray) = runCatching { StreetTiles.crossings(box, far = drive) }.getOrDefault(emptyList())
    private fun marks(box: DoubleArray, v: PaintSupply.View, walks: List<List<LatLng>>): List<PaintedRoads.Mark> =
        PaintedRoads.build(v.ways, v.nodes, mainlineArrows = drive, country = DrivingConvention.countryAt((box[0] + box[2]) / 2, (box[1] + box[3]) / 2), mapRoads = true, walks = walks)

    companion object {
        private const val TAG = "VelaPaint"
        internal fun room(half: Double, view: Double) = maxOf(half - view, half * 0.37)
        private const val KEPT = 3
        /** One of the store's squares (zoom 16), degrees of longitude; of latitude times the cosine. */
        internal const val SQUARE = 360.0 / 65536
        private const val LONG = 7
        /** 100 m in degrees of latitude: so much is left over at the edge, besides the way made in [LEAD_S], the time for a new box to be drawn. */
        private const val SPARE = 100.0 / 111_320
        private const val LEAD_S = 0.35
        /** The next box is laid out when the edge is this near, 900 m, or nearer when the map goes slowly ([AHEAD_S]). */
        private const val AHEAD = 900.0 / 111_320
        private const val AHEAD_S = 1.5
        /** Under 600 m/s five squares ahead are enough. */
        private const val FAST = 600.0 / 111_320
        /** Slower than 25 m/s across the ground is as good as still. */
        private const val SLOW = 25.0 / 111_320

        /** What is left, on one axis, until a box with [room] around the screen is due: the screen stands [off] from its middle and moves at [v]. At rest: to the nearer edge. */
        internal fun left(room: Double, off: Double, v: Double, spare: Double) = room - spare - abs(v) * LEAD_S - (if (v > 0) off else if (v < 0) -off else abs(off))

        /** Whether the edge comes near on one axis; [scale]: degrees of latitude in one of it. */
        internal fun comes(room: Double, off: Double, v: Double, scale: Double): Boolean =
            v != 0.0 && (room - if (v > 0) off else -off) * scale < minOf(AHEAD, abs(v) * scale * AHEAD_S)

        /** A box put up at this point while the map goes at this speed: the screen in its rear part, all of the rest ahead. */
        internal fun ahead(lat: Double, lng: Double, north: Double, east: Double, viewLat: Double, viewLng: Double, atMost: Int = LONG): DoubleArray {
            val c = Math.cos(Math.toRadians(lat)); val up = north / c
            val most = maxOf(abs(up), abs(east)); val long = if (most * c > FAST) atMost else 5
            val rows = if (abs(up) >= abs(east)) long else 3; val columns = if (rows == long) 3 else long
            val high = 0.8 * maxOf(0.0, rows * SQUARE * c / 2 - viewLat - SPARE); val wide = 0.8 * maxOf(0.0, columns * SQUARE / 2 - viewLng - SPARE / c)
            return boxAt(lat + up / most * high, lng + east / most * wide, rows, columns)
        }

        /** A box, the point where it goes up, and in how long at this speed. */
        internal class Next(val box: DoubleArray, val lat: Double, val lng: Double, val seconds: Double)
        internal fun next(box: DoubleArray, lat: Double, lng: Double, north: Double, east: Double, viewLat: Double, viewLng: Double): Next {
            val c = Math.cos(Math.toRadians(lat))
            fun seconds(left: Double, v: Double) = if (v == 0.0) Double.MAX_VALUE else maxOf(0.0, left) / abs(v)
            val s = minOf(seconds(left((box[2] - box[0]) / 2 - viewLat, lat - (box[0] + box[2]) / 2, north, SPARE), north),
                seconds(left((box[3] - box[1]) / 2 - viewLng, lng - (box[1] + box[3]) / 2, east, SPARE / c), east), AHEAD_S)
            val upLat = lat + north * s; val upLng = lng + east * s
            return Next(ahead(upLat, upLng, north, east, viewLat, viewLng), upLat, upLng, s)
        }
        internal fun boxAt(lat: Double, lng: Double, rows: Int, columns: Int): DoubleArray {
            val h = rows * SQUARE * Math.cos(Math.toRadians(lat)) / 2; val w = columns * SQUARE / 2
            return doubleArrayOf(lat - h, lng - w, lat + h, lng + w)
        }

        private val http by lazy { OkHttpClient() }
        private var supply: PaintSupply? = null
        private var last: android.content.SharedPreferences? = null
        private const val LAST = "box"

        /** Once, while the map opens: the paint that stood last is made again from the phone, so it is there with the first streets. Not on the main thread. */
        fun prepare(context: Context) {
            val p = context.applicationContext.getSharedPreferences("vela_street_paint", Context.MODE_PRIVATE)
            last = p
            val box = p.getString(LAST, null)?.split(',')?.mapNotNull { it.toDoubleOrNull() }?.toDoubleArray()?.takeIf { it.size == 4 } ?: return
            val feed = browse(context)
            val v = supply(context).view(box) ?: return
            val walks = feed.walks(box)
            if (feed.shown == null) feed.keep(Shown(box, v.ways, v.nodes, feed.marks(box, v, walks), v.missing, walks))
        }

        /** Work ahead of need, behind everything that draws. */
        inline fun <T> aside(soon: Boolean = false, block: () -> T): T {
            val tid = android.os.Process.myTid()
            val was = android.os.Process.getThreadPriority(tid)
            android.os.Process.setThreadPriority(tid, if (soon) android.os.Process.THREAD_PRIORITY_DEFAULT else android.os.Process.THREAD_PRIORITY_BACKGROUND)
            asideTid = tid
            try { return block() } finally { asideTid = 0; android.os.Process.setThreadPriority(tid, was) }
        }
        @Volatile var asideTid = 0
        /** What is made ahead is needed now. */
        fun hurry() { asideTid.let { if (it != 0) runCatching { android.os.Process.setThreadPriority(it, android.os.Process.THREAD_PRIORITY_DEFAULT) } } }
        private var browse: StreetPaintFeed? = null
        private var drive: StreetPaintFeed? = null

        /** The app's one supply. Kept out of the phone's backup: it can be read again. */
        @Synchronized fun supply(context: Context): PaintSupply = supply ?: run {
            val dir = File(context.applicationContext.noBackupFilesDir, "street-paint")
            PaintSupply(PaintSquareStore(dir)) { boxes ->
                OverpassEndpoints.rememberIn(File(dir.path + "-server"))
                val t0 = System.currentTimeMillis()
                val r = runCatching { PaintedRoads.fetch(http, boxes) }.getOrNull()
                Log.i(TAG, "${if (r == null) "fetch failed" else "fetched ${r.ways.size} ways${if (r.sure) "" else ", unsure"}"} boxes=${boxes.size} ms=${System.currentTimeMillis() - t0}")
                r
            }.also { supply = it }
        }
        /** Every step of the camera ([looked]). */
        fun moved(cam: CameraPosition, hand: Boolean) { cam.target?.let { browse?.looked(cam.zoom, it.latitude, it.longitude, cam.bearing in 1.0..359.0, hand) } }
        @Synchronized fun browse(context: Context): StreetPaintFeed = browse ?: StreetPaintFeed(supply(context), false).also { browse = it }
        @Synchronized fun drive(context: Context): StreetPaintFeed = drive ?: StreetPaintFeed(supply(context), true).also { drive = it }
    }
}
