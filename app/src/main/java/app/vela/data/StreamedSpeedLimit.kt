package app.vela.data

import app.vela.core.data.OsmMaxspeed
import app.vela.core.util.MvtLines
import app.vela.offline.PmtilesReader
import okhttp3.OkHttpClient
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.tan

/**
 * The posted limit under the car, read from the speed-limit archive itself: the one tile the car
 * is in, kept until it leaves it. The limits used to be mounted on the map as an invisible layer
 * and read back with a rendered-features query, which made the map load every tile of the archive
 * the tilted view covered, hundreds of range requests every ten seconds of a drive, for one number.
 */
object StreamedSpeedLimit {
    /** Set once at start (the shared client); null = no lookups. */
    @Volatile var http: OkHttpClient? = null

    /** Reads through [shared], the app's client, counted with the map's own requests. The map's
     *  view model sets it at start; a car session whose process never opened the map sets it too. */
    fun useClient(shared: OkHttpClient) {
        http = shared.newBuilder().addInterceptor(app.vela.diag.NetCount).addInterceptor(app.vela.offline.ReleaseRedirects).build()
    }

    private const val SNAP_M = 20.0
    internal const val COURSE_DEG = 45.0
    private const val MISS_RETRY_MS = 60_000L
    private val archives = HashMap<String, PmtilesReader.Archive>()
    private class Held(val lines: List<MvtLines.Line>, val at: Long)
    private val tiles = object : LinkedHashMap<String, Held>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Held>?) = size > 12
    }

    /** km/h at the point from the first of [uris] (`pmtiles://https://..` or `pmtiles://file://..`)
     *  that has a road there, or null when that road has no known limit. [course] is the way the car
     *  is going, in degrees, or null when that is not known: roads across it are left out.
     *  Blocking: call off the main thread. */
    @Synchronized
    fun limitAt(uris: List<String>, lat: Double, lng: Double, course: Double? = null): Double? {
        val maxOff = app.vela.ui.AppTune.value("limitCourseDeg", COURSE_DEG).coerceIn(0.0, 90.0)
        val way = course?.takeIf { maxOff > 0.0 }
        for (uri in uris) {
            val a = archive(uri) ?: continue
            // A header that could not be read (no signal on the first lookup) is held by the
            // archive for good: let it go, and the lookup after next asks again.
            val h = a.header ?: run { archives.remove(uri)?.let { runCatching { it.close() } }; continue }
            val z = h.maxZoom
            val n = 1 shl z
            val x = floor((lng + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
            val r = Math.toRadians(lat)
            val y = floor((1.0 - ln(tan(r) + 1.0 / cos(r)) / Math.PI) / 2.0 * n).toInt().coerceIn(0, n - 1)
            val key = "$uri|$z|$x|$y"
            val now = android.os.SystemClock.elapsedRealtime()
            var held = tiles[key]
            // An empty answer may be a failed read, so it is asked again after a while.
            if (held == null || (held.lines.isEmpty() && now - held.at > MISS_RETRY_MS)) {
                val raw = a.tile(z, x, y)
                held = Held(if (raw == null) emptyList() else runCatching { MvtLines.decode(raw, z, x, y, "maxspeed") }.getOrDefault(emptyList()), now)
                tiles[key] = held
            }
            nearest(held.lines, lat, lng, way, maxOff)?.let { return it.kmh }
        }
        return null
    }

    /** A road under the car, and its limit when that is known. */
    internal class Road(val kmh: Double?)

    /** The road nearest the point within [SNAP_M], or null. It answers whatever its tag says: a road
     *  with no limit (`none`) is not given the number of the bridge over it. Roads with no tag are not
     *  in the archive, so with a [course], one that runs more than [maxOff] degrees off it (a cross
     *  street) is no answer either. */
    internal fun nearest(lines: List<MvtLines.Line>, lat: Double, lng: Double, course: Double?, maxOff: Double): Road? {
        val k = 111_320.0 * cos(Math.toRadians(lat))
        // Local time on the phone: a timed limit ("130 @ (19:00-06:00)") is read at each lookup,
        // so the badge changes at 19:00 without the tile being read again.
        val now = java.time.LocalDateTime.now()
        var best: MvtLines.Line? = null
        var bestD = SNAP_M
        for (l in lines) {
            val pts = l.points
            for (i in 0 until pts.size - 1) {
                val ax = (pts[i].lng - lng) * k; val ay = (pts[i].lat - lat) * 111_320.0
                val bx = (pts[i + 1].lng - lng) * k; val by = (pts[i + 1].lat - lat) * 111_320.0
                val dx = bx - ax; val dy = by - ay
                val len = dx * dx + dy * dy
                val t = if (len == 0.0) 0.0 else (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0)
                val d = hypot(ax + t * dx, ay + t * dy)
                if (d >= bestD) continue
                if (course != null && len > 0.0 && offCourse(Math.toDegrees(atan2(dx, dy)), course) > maxOff) continue
                bestD = d; best = l
            }
        }
        val p = best?.props ?: return null
        return Road(OsmMaxspeed.fromTags(p["maxspeed"], p["maxspeed:forward"], p["maxspeed:backward"], p["maxspeed:conditional"], now))
    }

    /** Degrees between a line and a course, whichever way the line was drawn: 0 to 90. */
    private fun offCourse(line: Double, course: Double): Double {
        val d = abs(line - course) % 180.0
        return if (d > 90.0) 180.0 - d else d
    }

    private fun archive(uri: String): PmtilesReader.Archive? {
        // A rebake replaced the file behind a streamed address: open it again (PmtilesReader.HttpRangeReader).
        archives[uri]?.let { if (!it.replaced) return it; archives.remove(uri); runCatching { it.close() } }
        val target = uri.removePrefix("pmtiles://")
        val a = when {
            target.startsWith("file://") -> File(target.removePrefix("file://")).takeIf { it.exists() }?.let { PmtilesReader.Archive.file(it) }
            target.startsWith("http") -> http?.let { PmtilesReader.Archive.http(it, target) }
            else -> null
        } ?: return null
        if (archives.size > 6) { archives.values.forEach { runCatching { it.close() } }; archives.clear() }
        archives[uri] = a
        return a
    }
}
