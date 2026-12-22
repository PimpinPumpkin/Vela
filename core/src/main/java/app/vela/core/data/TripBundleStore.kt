package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TripBundle
import app.vela.core.model.TripPiece
import app.vela.core.model.TripPieceKind
import app.vela.core.model.TripPieceStatus
import app.vela.core.model.distanceTo
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlinx.serialization.json.Json

/**
 * Trip-bundle library: one directory per trip under `<root>/<id>/` holding `bundle.json` plus the
 * copied place records (`places/`) and panoramas (`sv/`), see [TripBundle]. The tile region lives
 * in MapLibre's store under [TripBundle.regionName] and is created and deleted by the caller; this
 * store only moves JSON and bytes. A write goes to a temp file renamed over the old one, so a save
 * killed midway never leaves a half-written `bundle.json`.
 */
object TripBundleStore {
    /** The saved-trips folder may hold this much (tiles not counted, they live in MapLibre's store). */
    const val MAX_TOTAL_BYTES = 400L * 1024 * 1024

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun bundleDir(root: File, id: String): File = File(root, id)

    fun save(root: File, bundle: TripBundle): Boolean = runCatching {
        val dir = bundleDir(root, bundle.id)
        if (!dir.exists()) dir.mkdirs()
        val tmp = File(dir, "bundle.json.tmp")
        tmp.writeText(json.encodeToString(TripBundle.serializer(), bundle))
        val dst = File(dir, "bundle.json")
        if (!tmp.renameTo(dst)) {
            dst.delete()
            if (!tmp.renameTo(dst)) error("rename failed")
        }
        true
    }.getOrDefault(false)

    fun load(root: File, id: String): TripBundle? = runCatching {
        val f = File(bundleDir(root, id), "bundle.json")
        if (!f.exists()) return null
        json.decodeFromString(TripBundle.serializer(), f.readText())
    }.getOrNull()

    fun list(root: File): List<TripBundle> = runCatching {
        (root.listFiles { f -> f.isDirectory } ?: emptyArray())
            .mapNotNull { d ->
                val f = File(d, "bundle.json")
                if (!f.exists()) null
                else runCatching { json.decodeFromString(TripBundle.serializer(), f.readText()) }.getOrNull()
            }
            .sortedByDescending { it.createdAtMs }
    }.getOrDefault(emptyList())

    fun delete(root: File, id: String) {
        runCatching { bundleDir(root, id).deleteRecursively() }
    }

    fun dirSizeBytes(root: File, id: String): Long = runCatching {
        bundleDir(root, id).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }.getOrDefault(0L)

    fun totalSizeBytes(root: File): Long = runCatching {
        root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }.getOrDefault(0L)
}

/** The pure decisions behind saving and opening a trip, kept out of the view model so they are tested. */
object TripBundles {
    /** A saved trip serves a destination within this distance of its own. */
    const val DEST_MATCH_M = 200.0

    /** A saved drive or walk route serves a trip starting within this distance of its start. */
    const val ORIGIN_MATCH_M = 2_000.0

    /** At most this many panoramas per trip (each is about 1 MB). */
    const val MAX_PANOS = 4

    /** Walking routes are saved for trips up to this straight-line distance. */
    const val MAX_WALK_M = 15_000.0

    /** Tiles one trip may download (corridor plus the overview of the whole trip). */
    const val MAX_TILES = 6_000

    /** On a metered connection, a corridor estimated over this many MB waits for Wi-Fi. */
    const val METERED_MAX_MB = 40.0

    /**
     * The saved trip that serves a directions request to [dest] (and from [origin], when known).
     * Newest first; a trip whose destination is the same place id wins over a nearby one.
     */
    fun matchFor(bundles: List<TripBundle>, dest: LatLng, destId: String?, origin: LatLng?, requireOrigin: Boolean): TripBundle? {
        val near = bundles.filter { b ->
            (destId != null && b.destPlace.id == destId) || b.destPlace.location.distanceTo(dest) <= DEST_MATCH_M
        }.filter { b ->
            if (!requireOrigin) true
            else {
                val o = b.origin
                origin != null && o != null && o.distanceTo(origin) <= ORIGIN_MATCH_M
            }
        }
        return near.sortedWith(compareByDescending<TripBundle> { destId != null && it.destPlace.id == destId }.thenByDescending { it.createdAtMs })
            .firstOrNull()
    }

    /**
     * The saved trip whose WAY BACK serves a drive from [origin] to [dest]: it has saved return
     * routes, [origin] is near its destination and [dest] near its origin. Newest first.
     */
    fun matchReturn(bundles: List<TripBundle>, origin: LatLng, dest: LatLng): TripBundle? =
        bundles.filter { b ->
            val o = b.origin
            b.returnRoutes.isNotEmpty() && o != null &&
                b.destPlace.location.distanceTo(origin) <= ORIGIN_MATCH_M && o.distanceTo(dest) <= ORIGIN_MATCH_M
        }.maxByOrNull { it.createdAtMs }

    /** Return routes saved per trip (each one costs a directions request, and naming a provisional one another). */
    const val MAX_RETURNS = 2

    /** Gap between the saved departure slices of a transit trip. */
    const val DAY_STEP_SEC = 2 * 3600L

    /** Most departure slices after "now" (so a trip costs at most this + 2 transit requests at save). */
    const val DAY_MAX_LATER = 5

    /**
     * The "depart at" times (epoch seconds) that cover the rest of the day: every [DAY_STEP_SEC]
     * after [baseSec] while before [dayEndSec], at most [DAY_MAX_LATER]. Empty when the day is
     * nearly over.
     */
    fun daySlices(baseSec: Long, dayEndSec: Long): List<Long> =
        generateSequence(baseSec + DAY_STEP_SEC) { it + DAY_STEP_SEC }
            .takeWhile { it < dayEndSec }.take(DAY_MAX_LATER).toList()

    /** The next local midnight after [baseMs] in [zone] (the phone's own zone when null): where "the rest of the day" ends. */
    fun dayEndSec(baseMs: Long, zone: app.vela.core.util.PlaceZone?): Long {
        val z = zone ?: app.vela.core.util.PlaceZone(java.util.TimeZone.getDefault().id, null)
        val next = z.localDateTime(baseMs).toLocalDate().plusDays(1).atStartOfDay()
        return z.epochSec(next)
    }

    /** Merge transit slices: one row per departure (same time, same lines), ordered by departure. */
    fun mergeTransit(slices: List<List<TransitItinerary>>): List<TransitItinerary> =
        slices.flatten()
            .distinctBy { "${it.departureEpochSec}|${it.departureText}|${it.lines.joinToString(",") { l -> l.name }}" }
            .sortedWith(compareBy(nullsLast()) { it.departureEpochSec })

    /**
     * The saved itineraries to show at [nowSec]: the timed ones still ahead (a minute of grace)
     * plus the untimed ones (a walk-only suggestion). When every timed one has left, all of them
     * show (the board keeps the pattern instead of nothing) and the second value is true, so the
     * caller can say the times have passed.
     */
    fun transitToShow(saved: List<TransitItinerary>, nowSec: Long): Pair<List<TransitItinerary>, Boolean> {
        val timed = saved.filter { it.departureEpochSec != null }
        val ahead = timed.filter { it.departureEpochSec!! >= nowSec - 60 }
        if (ahead.isNotEmpty() || timed.isEmpty()) return saved.filter { it.departureEpochSec == null || it.departureEpochSec >= nowSec - 60 } to false
        return saved to true
    }

    /** How many departures (ridden legs) a set of itineraries holds. */
    fun departures(saved: List<TransitItinerary>): Int = saved.count { it.departureEpochSec != null || it.departureText != null }

    /**
     * The corridor around [lines] as small boxes (south, west, north, east): a box of
     * [halfWidthM] around a point every [stepM] meters along each line, so a diagonal trip
     * downloads a band along the road instead of the whole bounding rectangle. The step grows
     * on long trips so there are never more than [maxBoxes].
     */
    fun corridorBoxes(lines: List<List<LatLng>>, halfWidthM: Double, stepM: Double, maxBoxes: Int = 400): List<DoubleArray> {
        val total = lines.sumOf { pathLength(it) }
        val step = maxOf(stepM, total / maxBoxes)
        val out = ArrayList<DoubleArray>()
        for (line in lines) {
            if (line.isEmpty()) continue
            var carried = step // place a box at the first point
            var prev = line.first()
            for ((i, p) in line.withIndex()) {
                if (i > 0) carried += prev.distanceTo(p)
                if (carried >= step || i == line.lastIndex) {
                    out += boxAround(p, halfWidthM)
                    carried = 0.0
                }
                prev = p
            }
        }
        return out
    }

    fun boxAround(p: LatLng, halfM: Double): DoubleArray {
        val dLat = halfM / 111_320.0
        val dLng = halfM / (111_320.0 * cos(Math.toRadians(p.lat)).coerceAtLeast(0.01))
        return doubleArrayOf(p.lat - dLat, p.lng - dLng, p.lat + dLat, p.lng + dLng)
    }

    /** The tiles at zoom [z] that [boxes] touch, deduplicated (boxes overlap along a line). */
    fun tilesAt(boxes: List<DoubleArray>, z: Int): Int {
        val seen = HashSet<Long>()
        val n = 1 shl z
        for (b in boxes) {
            val x0 = tileX(b[1], n); val x1 = tileX(b[3], n)
            val y0 = tileY(b[2], n); val y1 = tileY(b[0], n)
            for (x in x0..x1) for (y in y0..y1) seen += x.toLong() * n + y
        }
        return seen.size
    }

    fun tiles(boxes: List<DoubleArray>, minZ: Int, maxZ: Int): Int = (minZ..maxZ).sumOf { tilesAt(boxes, it) }

    /** The deepest zoom (from [maxZ] down to [minZ]) at which [boxes] stay under [cap] tiles. */
    fun fitMaxZoom(boxes: List<DoubleArray>, minZ: Int, maxZ: Int, cap: Int): Int {
        var z = maxZ
        while (z > minZ && tiles(boxes, minZ, z) > cap) z--
        return z
    }

    private fun tileX(lng: Double, n: Int): Int = floor((lng + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
    private fun tileY(lat: Double, n: Int): Int {
        val r = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        return floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * n).toInt().coerceIn(0, n - 1)
    }

    fun pathLength(line: List<LatLng>): Double {
        var d = 0.0
        for (i in 1 until line.size) d += line[i - 1].distanceTo(line[i])
        return d
    }

    /** A file-safe id: the save time, then a slug of the trip's name. */
    fun idFor(nowMs: Long, originName: String, destName: String): String {
        val slug = (originName + "-to-" + destName).lowercase(java.util.Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifBlank { "trip" }
        return java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date(nowMs)) + "-" + slug
    }

    /** Replace the [kind] row of [pieces] (or add it), keeping the fixed kind order. */
    fun withPiece(pieces: List<TripPiece>, piece: TripPiece): List<TripPiece> =
        (pieces.filter { it.kind != piece.kind } + piece).sortedBy { it.kind.ordinal }

    /** The starting rows: every kind waiting. */
    fun initialPieces(): List<TripPiece> = TripPieceKind.entries.map { TripPiece(it) }

    /** Overall progress 0..100: finished pieces count whole, a running one by its own percent. */
    fun overallPct(pieces: List<TripPiece>): Int {
        if (pieces.isEmpty()) return 0
        val sum = pieces.sumOf { p ->
            when (p.status) {
                TripPieceStatus.WAITING -> 0.0
                TripPieceStatus.RUNNING -> (p.pct ?: 0) / 100.0
                else -> 1.0
            }
        }
        return (100 * sum / pieces.size).toInt().coerceIn(0, 100)
    }

    fun finished(pieces: List<TripPiece>): Boolean =
        pieces.none { it.status == TripPieceStatus.WAITING || it.status == TripPieceStatus.RUNNING }
}
