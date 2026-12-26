package app.vela.core.transit

import app.vela.core.model.LatLng
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tram with no route shape (the live Helsinki feed names a route but no trip) glides from one fix to the next. Replays four real polls of that feed
 * (resources/helsinki, public GTFS-RT and GTFS data of the transit agency, 2026-12-04) against the agency's tram track lines and measures where the drawn
 * tram stands between two fixes: the old straight glide against `VehiclePlacement.railGlide` (dial `tramTrack`).
 */
class HelsinkiTramGlideTest {
    private class Fix(val snap: Int, val vid: String, val lat: Double, val lng: Double, val bearing: Double)

    private fun res(name: String) = javaClass.getResourceAsStream("/app/vela/core/transit/helsinki/$name")!!

    private val fixes: List<Fix> by lazy {
        res("tram_fixes.tsv").bufferedReader().readLines().filter { !it.startsWith("#") && it.isNotBlank() }.map {
            val c = it.split('\t'); Fix(c[0].toInt(), c[1], c[2].toDouble(), c[3].toDouble(), c[4].toDouble())
        }
    }

    private val tracks: List<List<LatLng>> by lazy {
        GZIPInputStream(res("tram_tracks.tsv.gz")).bufferedReader().readLines().filter { !it.startsWith("#") && it.isNotBlank() }.map { line ->
            line.split(' ').map { p -> val q = p.split(','); LatLng(q[0].toDouble(), q[1].toDouble()) }
        }
    }

    private fun dist(a: LatLng, b: LatLng): Double {
        val kx = 111_320.0 * Math.cos(Math.toRadians((a.lat + b.lat) / 2))
        return Math.hypot((a.lng - b.lng) * kx, (a.lat - b.lat) * 111_320.0)
    }

    private fun bearing(a: LatLng, b: LatLng): Double {
        val kx = 111_320.0 * Math.cos(Math.toRadians((a.lat + b.lat) / 2))
        var d = Math.toDegrees(Math.atan2((b.lng - a.lng) * kx, (b.lat - a.lat) * 111_320.0)); if (d < 0) d += 360.0
        return d
    }

    /** Point and heading at [d] meters along [pts]. */
    private fun at(pts: List<LatLng>, d: Double): Pair<LatLng, Double> {
        var left = d
        for (i in 1 until pts.size) {
            val l = dist(pts[i - 1], pts[i])
            if (left <= l || i == pts.size - 1) {
                val t = if (l > 0) (left / l).coerceIn(0.0, 1.0) else 0.0
                return LatLng(pts[i - 1].lat + (pts[i].lat - pts[i - 1].lat) * t, pts[i - 1].lng + (pts[i].lng - pts[i - 1].lng) * t) to bearing(pts[i - 1], pts[i])
            }
            left -= l
        }
        return pts[0] to 0.0
    }

    private fun fold(a: Double, b: Double): Double { var d = Math.abs(a - b) % 360.0; if (d > 180.0) d = 360.0 - d; return if (d > 90.0) 180.0 - d else d }

    private class Stats(val name: String) {
        val off = ArrayList<Double>(); val hd = ArrayList<Double>()
        fun add(o: Double, h: Double) { off += o; hd += h }
        fun pct(l: List<Double>, q: Double) = l.sorted()[((l.size - 1) * q).toInt()]
        fun share(m: Double) = off.count { it <= m }.toDouble() / off.size
        fun line() = "%s n=%d median=%.2f p90=%.2f worst=%.1f within3m=%.3f within15deg=%.3f headingMedian=%.1f headingWorst=%.0f".format(
            name, off.size, pct(off, 0.5), pct(off, 0.9), off.max(), share(3.0), hd.count { it <= 15.0 }.toDouble() / hd.size, pct(hd, 0.5), hd.max())
    }

    @Test fun glideFollowsTheTrackBetweenFixes() {
        val matcher = TrackMatch.Matcher(tracks, 60.17)
        val before = Stats("straight"); val after = Stats("railGlide")
        var pairs = 0; var pathed = 0
        for (s in 0 until 3) {
            val now = fixes.filter { it.snap == s }.associateBy { it.vid }
            for (b in fixes.filter { it.snap == s + 1 }) {
                val a = now[b.vid] ?: continue
                val from = LatLng(a.lat, a.lng); val to = LatLng(b.lat, b.lng)
                val chord = dist(from, to)
                if (chord < 40.0) continue // under the matcher's chord floor the straight glide is already as good as the map
                pairs++
                val path = VehiclePlacement.railGlide(matcher, from, to)
                if (path != null) pathed++
                val straight = listOf(from, to)
                val drawn = path ?: straight
                var total = 0.0; for (i in 1 until drawn.size) total += dist(drawn[i - 1], drawn[i])
                for (k in 1..9) {
                    val t = k / 10.0
                    val (ps, hs) = at(straight, chord * t)
                    VehiclePlacement.snap(ps.lat, ps.lng, tracks, 500.0)!!.let { before.add(it.distM, fold(hs, it.bearing)) }
                    val (pp, hp) = at(drawn, total * t)
                    VehiclePlacement.snap(pp.lat, pp.lng, tracks, 500.0)!!.let { after.add(it.distM, fold(hp, it.bearing)) }
                }
            }
        }
        println("HelsinkiTram pairs=$pairs pathed=$pathed")
        println("HelsinkiTram " + before.line())
        println("HelsinkiTram " + after.line())
        assertTrue("some glides to measure", pairs >= 20)
        assertTrue("the matcher finds a way for most long glides", pathed >= pairs * 0.8)
        assertTrue("worst distance to track falls", after.off.max() < before.off.max())
        assertTrue("share within 3 m rises", after.share(3.0) > before.share(3.0))
        assertTrue("median distance to track under 1.5 m", after.pct(after.off, 0.5) < 1.5)
    }

    @Test fun rawFixesStandOnTheTrack() {
        val s = Stats("fix")
        for (f in fixes) VehiclePlacement.snap(f.lat, f.lng, tracks, 500.0)!!.let { s.add(it.distM, fold(f.bearing, it.bearing)) }
        println("HelsinkiTram " + s.line())
        assertTrue("the feed's own fixes are on the track: the cut corner is the glide, not the GPS", s.share(15.0) > 0.95)
    }

    @Test fun pinTakesTheNearestTrackAlongTravelWithinTheWideRadius() {
        // A point 30 m off a straight track with a crossing track 8 m away: the aligned one within 10 m wins, else the nearest within 40 m.
        val m = 111_320.0
        val east = listOf(LatLng(60.0, 24.9), LatLng(60.0, 24.9 + 200 / (m * Math.cos(Math.toRadians(60.0)))))
        val p = LatLng(60.0 + 30 / m, 24.9005)
        val s = VehiclePlacement.snapAligned(p.lat, p.lng, listOf(east), VehiclePlacement.PIN_RAIL_M, 90.0, 10.0, 25.0)!!
        assertTrue(s.distM in 29.0..31.0)
        assertTrue(Math.abs(VehiclePlacement.alongTravel(s.bearing, 270.0) - 270.0) < 1.0)
        assertTrue(VehiclePlacement.snapAligned(p.lat, p.lng, listOf(east), 20.0, 90.0) == null)
    }
}
