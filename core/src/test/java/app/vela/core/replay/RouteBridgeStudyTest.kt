package app.vela.core.replay

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.distanceTo
import app.vela.core.nav.NavEngine
import app.vela.core.nav.RouteBridge
import app.vela.core.nav.RouteProjection
import app.vela.core.data.google.PolylineCodec
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Test
import java.io.File

/**
 * Every recorded reroute's open-router answer through the bridge ([RouteBridge]), on demand:
 *
 *   ./gradlew :core:testDebugUnitTest --tests '*RouteBridgeStudyTest' --rerun \
 *     -DvelaDrives=<folder of trip files> -DvelaDrivesOut=<folder>
 *
 * Both folders stay outside the repository. For each reroute block (`RD` reason `reroute` or
 * `start-replan`) whose fetch wrote the open router's routes (`RC` lines), it takes the route the
 * car left, the fix the reroute was asked from, its heading from the `off-route` note, the car's
 * track, and the open router's best route (its line only: an `RC` line has no steps), and says
 * what the bridge would do; when it bridges, how much of the route the drive adopted lies on the
 * bridged one, and the roads of both from the join, as tags. Numbers and tags only, into
 * `<out>/bridge-study.txt`.
 */
class RouteBridgeStudyTest {

    @Test fun study() {
        val drives = System.getProperty("velaDrives")
        Assume.assumeTrue("set -DvelaDrives=<folder of trip files>", !drives.isNullOrBlank())
        val outPath = System.getProperty("velaDrivesOut")
        if (outPath.isNullOrBlank()) fail("set -DvelaDrivesOut=<folder> outside the repository")
        val root = File(drives!!).canonicalFile
        val out = File(outPath!!).canonicalFile
        val trips = DriveReplay.read(root, out, sortedMapOf())
        val lines = ArrayList<String>()
        var reroutes = 0; var withOpen = 0; var slow = 0; var bridged = 0
        lines += "trip            t(s)  m/s why   | decision"
        for (trip in trips) {
            val parsed = TripLog.parse(trip.text)
            val raw = trip.text.split('\n')
            // Per route block: the RC open lines of the last reroute fetch made while it was driven,
            // the fix count and the heading when that reroute was asked.
            var seg = -1
            var fixes = 0
            var heading: Double? = null
            var askedAt = -1
            var opens = ArrayList<String>()
            val askOf = HashMap<Int, Triple<Int, Double?, List<String>>>()
            for (l in raw) {
                when {
                    l.startsWith("RP,") -> {
                        if (seg >= 0 && askedAt >= 0) askOf[seg + 1] = Triple(askedAt, heading, opens)
                        seg++; askedAt = -1; opens = ArrayList(); heading = null
                    }
                    l.startsWith("K,") -> {
                        val text = l.split(',', limit = 3).getOrNull(2).orEmpty()
                        if (text.startsWith("off-route -> rerouting")) {
                            askedAt = fixes - 1; opens = ArrayList()
                            heading = Regex("heading (-?\\d+)").find(text)?.groupValues?.get(1)?.toDoubleOrNull()
                        }
                    }
                    l.startsWith("RC,") -> {
                        val p = l.split(',')
                        if (p.getOrNull(2) == "reroute" && p.getOrNull(3) == "open") opens += (p.getOrNull(6).orEmpty() + "," + p.getOrNull(7).orEmpty())
                        if (p.getOrNull(2) == "reroute" && p.getOrNull(3) == "open" && opens.size == 1 && askedAt < 0) askedAt = fixes - 1
                    }
                    l.isNotEmpty() && (l[0].isDigit() || l[0] == '-') -> fixes++
                }
            }
            for ((i, s) in parsed.segments.withIndex()) {
                if (i == 0 || (s.reason != "reroute" && s.reason != "start-replan")) continue
                reroutes++
                val ask = askOf[i] ?: continue
                val (fixAt, head, openLines) = ask
                val first = openLines.firstOrNull() ?: continue
                val openFullM = first.substringBefore(',').toDoubleOrNull() ?: 0.0
                val polyText = first.substringAfter(',').takeIf { it.isNotEmpty() } ?: continue
                if (fixAt !in parsed.points.indices) continue
                withOpen++
                val old = parsed.segments[i - 1].route
                val fix = parsed.points[fixAt]
                val car = LatLng(fix.lat, fix.lng)
                val speed = fix.speed.toDouble()
                val t = ((fix.t - parsed.points.first().t) / 1000)
                val tag = "%-15s %5d %5.1f %-5s | ".format(trip.id, t, speed, if (s.reason == "reroute") "drive" else "start")
                if (speed >= RouteBridge.MAX_SPEED_MPS) { lines += tag + "full reroute: not under ${RouteBridge.MAX_SPEED_MPS.toInt()} m/s"; continue }
                slow++
                val open = lineRoute(PolylineCodec.decode(polyText)).let { r -> if (openFullM > 0.0) r.copy(distanceMeters = openFullM) else r }
                val leftAtM = leftAt(old, parsed.points.subList(parsed.segments[i - 1].fromPoint.coerceAtMost(fixAt), fixAt + 1))
                val behind = track(parsed.points.subList(0, fixAt + 1))
                val plan = RouteBridge.plan(old, open, leftAtM, head ?: RouteBridge.trackCourse(behind), behind, emptyList(), emptyList(), RouteBridge.REJOIN_M)
                val r = plan.route
                if (r == null) { lines += tag + "full reroute: ${plan.why}"; continue }
                bridged++
                val adopted = s.route
                val j = plan.join!!
                val names = LinkedHashMap<String, String>()
                fun mask(m: Maneuver) = (m.road ?: m.ref)?.takeIf { it.isNotBlank() }?.let { n -> names.getOrPut(n) { "R${names.size + 1}" } } ?: "-"
                val keptRoads = r.maneuvers.drop(plan.bridgeSteps).filter { it.type != ManeuverType.ARRIVE }.map(::mask)
                val adoptedRoads = adopted.maneuvers.filter { it.type != ManeuverType.ARRIVE }.map(::mask)
                lines += tag + "bridged: ${plan.bridgeM.toInt()} m to the join, ${(j.oldM - leftAtM).toInt()} m past where the car left; " +
                    "adopted line on the bridged one ${share(adopted.polyline, r.polyline)}%, bridged on adopted ${share(r.polyline, adopted.polyline)}%; " +
                    "past its first km ${share(tail(adopted.polyline, 1_000.0), r.polyline)}%; " +
                    "lengths ${r.distanceMeters.toInt()} m vs ${adopted.distanceMeters.toInt()} m (open router's own ${openFullM.toInt()} m); times ${r.durationSeconds.toInt()} s vs ${adopted.durationSeconds.toInt()} s"
                lines += " ".repeat(tag.length) + "kept roads ${keptRoads.joinToString(" > ")} | adopted ${adoptedRoads.joinToString(" > ")}"
            }
        }
        lines += ""
        lines += "reroutes $reroutes, with the open router's answer $withOpen, under ${RouteBridge.MAX_SPEED_MPS.toInt()} m/s $slow, bridged $bridged"
        out.mkdirs()
        File(out, "bridge-study.txt").writeText(lines.joinToString("\n", postfix = "\n"))
        println(lines.joinToString("\n"))
    }

    /** A route on [line] with one step: an `RC` line has the line only. */
    private fun lineRoute(line: List<LatLng>): Route {
        val len = RouteProjection.cumulative(line).last()
        val steps = listOf(
            Maneuver(ManeuverType.DEPART, "Depart", line.first(), len, len / 10.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive", line.last(), 0.0, 0.0),
        )
        return Route(line, listOf(RouteLeg(len, len / 10.0, null, steps)), len, len / 10.0, null, source = RouteSource.OSRM)
    }

    /** Where the car last was on [old], from its fixes on it in order: the engine's progress. */
    private fun leftAt(old: Route, fixes: List<TripLog.Point>): Double {
        val cum = RouteProjection.cumulative(old.polyline)
        var at = 0.0
        for (f in fixes) {
            val (m, d) = NavEngine.projectAlong(old.polyline, cum, LatLng(f.lat, f.lng), (at - 50.0).coerceAtLeast(0.0), at + 500.0, anchorM = at)
            if (d <= 30.0 && m > at) at = m
        }
        return at
    }

    /** The last 300 m of the car's track, oldest first. */
    private fun track(fixes: List<TripLog.Point>): List<LatLng> {
        val out = ArrayList<LatLng>()
        var m = 0.0
        for (f in fixes.asReversed()) {
            val p = LatLng(f.lat, f.lng)
            if (out.isNotEmpty()) m += out.last().distanceTo(p)
            if (out.isEmpty() || out.last().distanceTo(p) >= 1.0) out += p
            if (m > 300.0) break
        }
        return out.asReversed()
    }

    /** [a] past its first [m] meters. */
    private fun tail(a: List<LatLng>, m: Double): List<LatLng> {
        val c = RouteProjection.cumulative(a)
        if (c.last() <= m) return a.takeLast(2)
        return listOf(RouteProjection.pointAt(a, c, m)) + a.filterIndexed { i, _ -> c[i] > m }
    }

    /** The share of [a], every 20 m, within 15 m of [b], percent. */
    private fun share(a: List<LatLng>, b: List<LatLng>): Int {
        val ca = RouteProjection.cumulative(a)
        val cb = RouteProjection.cumulative(b)
        var n = 0; var on = 0
        var m = 0.0
        while (m <= ca.last()) {
            val p = RouteProjection.pointAt(a, ca, m)
            if (RouteProjection.alongMeters(b, cb, p, 15.0) != null) on++
            n++; m += 20.0
        }
        return if (n == 0) 0 else on * 100 / n
    }
}
