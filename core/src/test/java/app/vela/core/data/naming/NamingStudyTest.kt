package app.vela.core.data.naming

import app.vela.core.data.RouteGeometry
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume
import org.junit.Test
import java.util.Random
import java.util.concurrent.TimeUnit

/**
 * How often strict naming puts the WRONG street on a turn, and how often it leaves one bare, for a
 * sweep of its thresholds. On demand only:
 *
 *   ./gradlew :core:testDebugUnitTest --tests '*NamingStudyTest' -DvelaStudy=12 --rerun-tasks
 *
 * (the number is routes per area). The open router's own routes are the ground truth: every turn
 * on them carries the name of the street entered, from the same OpenStreetMap data the tiles are
 * cut from. Each route's line is named from the tiles alone and compared turn by turn. Reads the
 * report from the test results XML (system-out).
 */
class NamingStudyTest {
    private data class Area(val name: String, val s: Double, val w: Double, val n: Double, val e: Double)

    private val areas = listOf(
        Area("Davis grid", 38.535, -121.765, 38.565, -121.720),
        Area("Portland short blocks", 45.512, -122.690, 45.532, -122.660),
        Area("Boston old streets", 42.350, -71.075, 42.368, -71.050),
        Area("Prague old town", 50.078, 14.410, 50.094, 14.435),
        Area("Los Angeles freeways", 34.020, -118.330, 34.090, -118.220),
        Area("Houston suburbs", 29.700, -95.560, 29.760, -95.470),
    )

    /** Google's exits kept beside a captured line ([f]'s `<name>.exits`: lat,lng|number|signs|L or R). */
    private fun exitsBeside(f: java.io.File): List<app.vela.core.model.ExitSign> =
        java.io.File(f.parentFile, f.name.removeSuffix(".txt") + ".exits").takeIf { it.exists() }?.readLines().orEmpty().mapNotNull { row ->
            val c = row.split("|").takeIf { it.size == 4 } ?: return@mapNotNull null
            val (la, lo) = c[0].split(",").map { it.toDouble() }
            app.vela.core.model.ExitSign(LatLng(la, lo), c[1].ifBlank { null }, c[2].ifBlank { null }, when (c[3]) { "L" -> true; "R" -> false; else -> null })
        }

    /** Google's step names kept beside a captured line ([f]'s `<name>.names`, rows read by [stepNameRow]). */
    private fun namesBeside(f: java.io.File): List<app.vela.core.model.StepName> =
        java.io.File(f.parentFile, f.name.removeSuffix(".txt") + ".names").takeIf { it.exists() }?.readLines().orEmpty().mapNotNull(::stepNameRow)

    /** Google's steps for a captured line as it words them, from the `google.steps` beside it
     *  ([f]'s block, written by `WorldLinesTest`): each step's point and words. Empty for a line
     *  without one. */
    private fun textsBeside(f: java.io.File): List<Pair<LatLng, String>> {
        val tag = f.name.removeSuffix(".txt")
        return java.io.File(f.parentFile, "google.steps").takeIf { it.exists() }?.readLines().orEmpty().mapNotNull { row ->
            val c = row.split('|', limit = 4).takeIf { it.size == 4 && it[0] == tag && it[1] != "meta" } ?: return@mapNotNull null
            val (la, lo) = c[1].split(',').map { it.toDouble() }
            LatLng(la, lo) to c[3]
        }
    }

    /** Google's departures for a captured line ([textsBeside], `DirectionsParser.headOf`). */
    private fun headsBeside(f: java.io.File): List<app.vela.core.model.StepHead> =
        textsBeside(f).mapNotNull { (at, text) -> app.vela.core.data.google.parse.DirectionsParser.headOf(at, text) }

    /** One row of a `.names` file: lat,lng|road|L or R, then optionally |keep, slight or ramp (what
     *  the step's words say it does) and |stay (its words stay on the road). Lines captured before
     *  the last two were written have three columns. */
    private fun stepNameRow(row: String): app.vela.core.model.StepName? {
        val c = row.split("|").takeIf { it.size in 3..5 } ?: return null
        val (la, lo) = c[0].split(",").map { it.toDouble() }
        val kind = app.vela.core.model.StepKind.entries.firstOrNull { it.name.equals(c.getOrNull(3), ignoreCase = true) }
        return app.vela.core.model.StepName(LatLng(la, lo), c[1].ifBlank { null }, when (c[2]) { "L" -> true; "R" -> false; else -> null }, kind, stays = c.getOrNull(4) == "stay")
    }

    private fun stepNameRowOf(n: app.vela.core.model.StepName) =
        "${n.at.lat},${n.at.lng}|${n.road.orEmpty()}|${when (n.left) { true -> "L"; false -> "R"; null -> "" }}|${n.kind?.name?.lowercase().orEmpty()}|${if (n.stays) "stay" else ""}"

    /**
     * Google's own exits, turns and keeps on [line] that [route] has no step for, as the app counts
     * them after the stitch ([HybridRoute.googleStepsWithout]). Meters along the line, for a study
     * note.
     */
    private fun googleStepsMissing(
        route: app.vela.core.model.Route, line: List<LatLng>, exits: List<app.vela.core.model.ExitSign>, names: List<app.vela.core.model.StepName>,
    ): List<String> {
        var at = 0.0
        val steps = route.maneuvers.map { m -> HybridRoute.StepAt(at, m.type, app.vela.core.nav.ExitLabel.of(m.instruction)).also { at += m.distanceMeters } }
        return HybridRoute.googleStepsWithout(steps, line, exits, names).map { g ->
            "${if (g.exit) "exit" else if (g.keep) "keep" else "turn"} ${g.atM.toInt()} m ${when (g.left) { true -> "L"; false -> "R"; null -> "?" }}"
        }
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    private fun same(a: String, b: String): Boolean {
        val x = norm(a); val y = norm(b)
        return x == y || x.contains(y) || y.contains(x)
    }

    @Test fun sweepStrictNamingThresholds() = runBlocking {
        val per = System.getProperty("velaStudy")?.toIntOrNull()
        Assume.assumeTrue("set -DvelaStudy=<routes per area>", per != null)
        val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
        val ua = "VelaMaps-naming-study (github.com/PimpinPumpkin/Vela)"
        fun get(url: String): ByteArray? = runCatching {
            http.newCall(Request.Builder().url(url).header("User-Agent", ua).build()).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
        }.getOrNull()
        // The live tile path, the way the app finds it: style -> TileJSON -> tiles template.
        val style = String(get("https://tiles.openfreemap.org/styles/liberty")!!)
        val tileJson = Regex("\"openmaptiles\"\\s*:\\s*\\{[^}]*\"url\"\\s*:\\s*\"([^\"]+)\"").find(style)!!.groupValues[1]
        val template = Regex("\"tiles\"\\s*:\\s*\\[\\s*\"([^\"]+)\"").find(String(get(tileJson)!!))!!.groupValues[1]
        RoadNameTiles.fetch = { z, x, y -> get(template.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")) }

        val runs = listOf(30.0, 45.0, 60.0, 90.0)
        val offs = listOf(15.0, 20.0, 30.0)
        // [config] -> counts: right, wrong, bare (truth named, ours unnamed), missed (no turn of ours near a named truth turn)
        val tally = HashMap<String, IntArray>()
        val wrongExamples = HashMap<String, MutableList<String>>()
        val byArea = HashMap<String, IntArray>() // at the shipped setting
        var routes = 0
        val rnd = Random(20261002)
        for (a in areas) {
            var got = 0; var tries = 0
            while (got < per!! && tries < per * 3) {
                tries++
                fun pt() = LatLng(a.s + rnd.nextDouble() * (a.n - a.s), a.w + rnd.nextDouble() * (a.e - a.w))
                val o = pt(); val d = pt()
                if (o.distanceTo(d) < 800.0) continue
                Thread.sleep(1100) // one request a second to the community router
                val r = RouteGeometry.route(http, o, d, TravelMode.DRIVE).firstOrNull() ?: continue
                val lines = RoadNameTiles.linesAlong(r.polyline) ?: continue
                got++; routes++
                val truth = r.maneuvers.filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }
                for (run in runs) for (off in offs) {
                    LineNamer.STRICT_RUN_M = run; LineNamer.STRICT_FAR_RUN_M = run * 100.0 / 60.0; LineNamer.STRICT_MAX_OFF_M = off
                    val key = "run ${run.toInt()} m, match ${off.toInt()} m"
                    val t = tally.getOrPut(key) { IntArray(4) }
                    val ours = LineNamer.name(r.copy(legs = emptyList()), lines, TravelMode.DRIVE, strict = true)
                        ?.maneuvers?.filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE } ?: continue
                    val shipped = run == 60.0 && off == 30.0
                    val at = if (shipped) byArea.getOrPut(a.name) { IntArray(4) } else null
                    for (tm in truth) {
                        val name = tm.road?.takeIf { it.isNotBlank() } ?: continue
                        val near = ours.minByOrNull { it.location.distanceTo(tm.location) }?.takeIf { it.location.distanceTo(tm.location) <= 40.0 }
                        val slot = when {
                            near == null -> 3
                            near.road == null -> 2
                            same(near.road!!, name) -> 0
                            else -> 1
                        }
                        t[slot]++; at?.let { it[slot]++ }
                        if (slot == 1) wrongExamples.getOrPut(key) { ArrayList() }.let { if (it.size < 6) it += "${a.name}: said '${near!!.road}', truth '$name' (${tm.type})" }
                    }
                }
            }
            println("STUDY area ${a.name}: $got routes")
        }
        println("STUDY routes=$routes")
        println("STUDY config | right | WRONG | bare | missed | wrong% of named | named% of truth")
        for (run in runs) for (off in offs) {
            val key = "run ${run.toInt()} m, match ${off.toInt()} m"
            val t = tally[key] ?: continue
            val named = t[0] + t[1]; val all = t.sum()
            println("STUDY $key | ${t[0]} | ${t[1]} | ${t[2]} | ${t[3]} | ${"%.1f".format(if (named > 0) 100.0 * t[1] / named else 0.0)} | ${"%.0f".format(if (all > 0) 100.0 * t[0] / all else 0.0)}")
        }
        for ((k, v) in byArea) println("STUDY shipped (60/30) in $k: right ${v[0]} wrong ${v[1]} bare ${v[2]} missed ${v[3]}")
        for ((k, v) in wrongExamples) v.forEach { println("STUDY wrong @ $k: $it") }
        LineNamer.STRICT_RUN_M = 60.0; LineNamer.STRICT_FAR_RUN_M = 100.0; LineNamer.STRICT_MAX_OFF_M = 30.0
    }

    /** The same comparison for the MAP MATCH: each open-router line is matched by
     *  ValhallaRouter.match and its steps compared with the router's own names. */
    @Test fun mapMatchAgainstTheRoutersNames() = runBlocking {
        val per = System.getProperty("velaStudy")?.toIntOrNull()
        Assume.assumeTrue("set -DvelaStudy=<routes per area>", per != null)
        val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
        val t = IntArray(4); var routes = 0; var refused = 0
        val wrong = ArrayList<String>()
        val rnd = Random(20261002)
        for (a in areas) {
            var got = 0; var tries = 0
            while (got < per!! && tries < per * 3) {
                tries++
                fun pt() = LatLng(a.s + rnd.nextDouble() * (a.n - a.s), a.w + rnd.nextDouble() * (a.e - a.w))
                val o = pt(); val d = pt()
                if (o.distanceTo(d) < 800.0) continue
                Thread.sleep(1100)
                val r = RouteGeometry.route(http, o, d, TravelMode.DRIVE).firstOrNull() ?: continue
                Thread.sleep(600)
                val m = app.vela.core.data.ValhallaRouter.match(http, r.polyline, timeoutMs = 20_000)
                got++; routes++
                if (m == null) { refused++; continue }
                val ours = m.maneuvers.filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }
                for (tm in r.maneuvers.filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }) {
                    val name = tm.road?.takeIf { it.isNotBlank() } ?: continue
                    val near = ours.minByOrNull { it.location.distanceTo(tm.location) }?.takeIf { it.location.distanceTo(tm.location) <= 40.0 }
                    // The two routers cut a junction into steps differently (one says "left onto
                    // B" where the other says "left onto A" for 30 m, then "right onto B"): the
                    // name counts as given when any matcher step within 60 m carries it.
                    val around = ours.filter { it.location.distanceTo(tm.location) <= 60.0 }
                    val slot = when {
                        near == null -> 3
                        around.any { it.road != null && same(it.road!!, name) } -> 0
                        near.road == null -> 2
                        same(near.road!!, name) || (near.ref != null && same(near.ref!!, name)) -> 0
                        // The same road under its number: the router calls it "Hollywood Freeway"
                        // (ref US 101), the matcher "US 101 South". Not a wrong name.
                        tm.ref != null && (same(near.road!!, tm.ref!!) || (near.ref != null && same(near.ref!!, tm.ref!!))) -> 0
                        else -> 1
                    }
                    t[slot]++
                    if (slot == 1 && wrong.size < 25) wrong += "${a.name}: said '${near!!.road}' (ref ${near.ref}), truth '$name' (${tm.type})"
                    if (slot == 1 && wrong.size <= 25) {
                        fun ctx(ms: List<app.vela.core.model.Maneuver>) = ms.filter { it.location.distanceTo(tm.location) <= 250.0 }
                            .joinToString(" | ") { "${it.type} '${it.road}' ref=${it.ref} ${it.location.distanceTo(tm.location).toInt()}m len=${it.distanceMeters.toInt()}" }
                        wrong += "   at ${"%.5f,%.5f".format(tm.location.lat, tm.location.lng)} trip ${"%.5f,%.5f".format(o.lat, o.lng)} -> ${"%.5f,%.5f".format(d.lat, d.lng)}\n   router:  ${ctx(r.maneuvers)}\n   matcher: ${ctx(m.maneuvers)}"
                    }
                }
            }
            println("MATCH area ${a.name}: $got routes")
        }
        val named = t[0] + t[1]
        println("MATCH routes=$routes refused=$refused | right ${t[0]} | WRONG ${t[1]} | bare ${t[2]} | missed ${t[3]} | wrong% of named ${"%.1f".format(if (named > 0) 100.0 * t[1] / named else 0.0)}")
        wrong.forEach { println("MATCH wrong: $it") }
    }

    /** What the edge check does to the open router's OWN turn names: how many it keeps, renames
     *  or strips, with every rename and strip printed for reading by hand. */
    @Test fun checkTheOpenRoutersNames() = runBlocking {
        val per = System.getProperty("velaStudy")?.toIntOrNull()
        Assume.assumeTrue("set -DvelaStudy=<routes per area>", per != null)
        val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
        val t = IntArray(4); var routes = 0; var noEdges = 0
        val changed = ArrayList<String>()
        val rnd = Random(20261002)
        for (a in areas) {
            var got = 0; var tries = 0
            while (got < per!! && tries < per * 3) {
                tries++
                fun pt() = LatLng(a.s + rnd.nextDouble() * (a.n - a.s), a.w + rnd.nextDouble() * (a.e - a.w))
                val o = pt(); val d = pt()
                if (o.distanceTo(d) < 800.0) continue
                Thread.sleep(1100)
                val r = RouteGeometry.route(http, o, d, TravelMode.DRIVE).firstOrNull() ?: continue
                Thread.sleep(600)
                got++; routes++
                val edges = app.vela.core.data.ValhallaRouter.edges(http, r.polyline, timeoutMs = 20_000)
                if (edges == null) { noEdges++; continue }
                val after = app.vela.core.data.ValhallaRouter.recheck(r.maneuvers, edges, keepUnplaced = true, tally = t)
                r.maneuvers.zip(after).forEach { (x, y) ->
                    if (x.road != y.road && changed.size < 60) {
                        val i = edges.indices.minByOrNull { edges[it].begin.distanceTo(x.location) }!!
                        var acc = 0.0
                        val path = edges.drop(i).takeWhile { e -> (acc < 160.0).also { acc += e.lengthM } }
                            .joinToString(" > ") { "${it.names.joinToString("/").ifEmpty { "-" }}${if (it.soft) "*" else ""} ${it.lengthM.toInt()}" }
                        changed += "${a.name}: ${x.type} '${x.road}' (step ${x.distanceMeters.toInt()} m) -> '${y.road}' | path: $path"
                    }
                }
            }
        }
        println("OPENCHECK routes=$routes noEdges=$noEdges | kept ${t[0]} | renamed ${t[1]} | bare ${t[2]} | unplaced ${t[3]}")
        changed.forEach { println("OPENCHECK $it") }
    }

    /**
     * THE WHOLE HYBRID, END TO END. A stand-in for Google's line: the open router's route through
     * a third random point, so it leaves the direct route and comes back like a route around a
     * closure does. Its own steps are the truth. The hybrid is built as the app builds it
     * (stretches, map match with the name check, tiles strict, bare; the open route's names
     * checked; no lane detail) and then (1) every truth turn is looked up in it, (2) every turn it
     * says is looked up in the truth, (3) StepAudit checks its steps against the line.
     */
    @Test fun theHybridEndToEnd() = runBlocking {
        val per = System.getProperty("velaStudy")?.toIntOrNull()
        Assume.assumeTrue("set -DvelaStudy=<routes per area>", per != null)
        val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
        val t = IntArray(4); var routes = 0; var same = 0; var notPlaced = 0; var extra = 0; var said = 0
        val src = IntArray(3)
        var auditTurns = 0; var auditAgree = 0; var otherWay = 0; var noBend = 0; var unsaid = 0
        val notes = ArrayList<String>()
        val rnd = Random(20261003)
        // -DvelaOne="lat,lng;lat,lng;lat,lng" (start; via; end) runs that one trip and prints every piece.
        val one = System.getProperty("velaOne")?.split(";")?.map { it.split(",").let { c -> LatLng(c[0].trim().toDouble(), c[1].trim().toDouble()) } }
        fun dump(tag: String, ms: List<app.vela.core.model.Maneuver>) { var at = 0.0; ms.forEach { println("ONE $tag at=${at.toInt()} ${it.type} '${it.road}' len=${it.distanceMeters.toInt()} @${"%.5f,%.5f".format(it.location.lat, it.location.lng)} | ${it.instruction}"); at += it.distanceMeters } }
        val turnTypes = setOf(ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT, ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT)
        val hardTurns = setOf(ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT)
        for (a in areas) {
            var got = 0; var tries = 0
            while (got < per!! && tries < per * 4) {
                tries++
                fun pt() = LatLng(a.s + rnd.nextDouble() * (a.n - a.s), a.w + rnd.nextDouble() * (a.e - a.w))
                val o = one?.get(0) ?: pt(); val d = one?.get(2) ?: pt(); val v = one?.get(1) ?: pt()
                if (one != null && (a != areas.first() || got > 0)) break
                if (o.distanceTo(d) < 800.0) continue
                Thread.sleep(1100)
                val open = RouteGeometry.route(http, o, d, TravelMode.DRIVE).firstOrNull() ?: continue
                Thread.sleep(1100)
                val google = RouteGeometry.routeVia(http, listOf(o, v, d), TravelMode.DRIVE).firstOrNull() ?: continue
                if (one != null) { dump("truth", google.maneuvers); dump("open", open.maneuvers) }
                // A via that makes the route double back on itself is not a route anyone is given.
                if (google.maneuvers.any { it.type == ManeuverType.UTURN } || google.distanceMeters > open.distanceMeters * 2.5) continue
                // ...nor one that runs back along a road it has just driven (out to the via and back).
                run {
                    val gc = app.vela.core.nav.RouteProjection.cumulative(google.polyline)
                    val pts = (0..(gc.last() / 25).toInt()).map { app.vela.core.nav.RouteProjection.pointAt(google.polyline, gc, it * 25.0) }
                    pts.indices.any { i -> (i + 4 until pts.size).any { j -> pts[i].distanceTo(pts[j]) < 9.0 } }
                }.let { if (it) continue }
                val st = HybridRoute.stretchesFor(google.polyline, open)
                got++; routes++
                if (st.isEmpty()) { same++; continue }
                Thread.sleep(600)
                val openChecked = app.vela.core.data.ValhallaRouter.edges(http, open.polyline, timeoutMs = 20_000)
                    ?.let { app.vela.core.data.ValhallaRouter.recheck(open, it, keepUnplaced = true) } ?: open
                val named = st.map { s ->
                    Thread.sleep(600)
                    val piece = HybridRoute.slice(google.polyline, s.fromM, s.toM)
                    val (startSlack, endSlack) = HybridRoute.tripEndSlack(s, HybridRoute.lengthOf(google.polyline), 150.0)
                    val m = app.vela.core.data.ValhallaRouter.matchWithEdges(http, piece, timeoutMs = 20_000, startSlackM = startSlack, endSlackM = endSlack)
                    if (one != null) { println("ONE stretch ${s.fromM.toInt()}..${s.toM.toInt()} matched=${m != null}"); m?.let { dump("match", it.route.maneuvers) } }
                    if (m != null) { src[0]++; return@map s to m.route.maneuvers }
                    val sub = google.copy(polyline = piece, distanceMeters = s.toM - s.fromM, legs = emptyList(), trafficSpans = emptyList())
                    val lines = RoadNameTiles.linesAlong(piece).orEmpty()
                    src[if (lines.isEmpty()) 2 else 1]++
                    s to LineNamer.name(sub, lines, TravelMode.DRIVE, strict = true)?.maneuvers
                }
                val hybrid = if (named.any { it.second == null }) null else
                    HybridRoute.stitch(google.copy(legs = emptyList()), openChecked, named.map { it.first to it.second!! })
                if (hybrid == null) { notPlaced++; continue }
                if (one != null) dump("hybrid", hybrid.maneuvers)
                val ours = hybrid.maneuvers.filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }
                val truth = google.maneuvers.filter { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }
                fun ctx(ms: List<app.vela.core.model.Maneuver>, at: LatLng) = ms.filter { it.location.distanceTo(at) <= 200.0 }
                    .joinToString(" | ") { "${it.type} '${it.road}' ${it.location.distanceTo(at).toInt()}m len=${it.distanceMeters.toInt()}" }
                for (tm in truth.filter { it.type in turnTypes }) {
                    val name = tm.road?.takeIf { it.isNotBlank() } ?: continue
                    val near = ours.minByOrNull { it.location.distanceTo(tm.location) }?.takeIf { it.location.distanceTo(tm.location) <= 40.0 }
                    val around = ours.filter { it.location.distanceTo(tm.location) <= 60.0 }
                    val slot = when {
                        around.any { it.road != null && same(it.road!!, name) } -> 0
                        near == null -> 3
                        near.road == null -> 2
                        else -> 1
                    }
                    t[slot]++
                    if ((slot == 1 || slot == 3) && notes.size < 60) notes += "${a.name}: ${if (slot == 1) "NAME" else "MISSED"} truth ${tm.type} '$name' at ${"%.5f,%.5f".format(tm.location.lat, tm.location.lng)} trip ${"%.5f,%.5f".format(o.lat, o.lng)} via ${"%.5f,%.5f".format(v.lat, v.lng)} to ${"%.5f,%.5f".format(d.lat, d.lng)}\n     truth:  ${ctx(google.maneuvers, tm.location)}\n     hybrid: ${ctx(hybrid.maneuvers, tm.location)}"
                }
                for (hm in ours.filter { it.type in hardTurns }) {
                    said++
                    if (google.maneuvers.none { it.location.distanceTo(hm.location) <= 60.0 }) {
                        extra++
                        if (notes.size < 60) notes += "${a.name}: EXTRA hybrid ${hm.type} '${hm.road}' at ${"%.5f,%.5f".format(hm.location.lat, hm.location.lng)} trip ${"%.5f,%.5f".format(o.lat, o.lng)} via ${"%.5f,%.5f".format(v.lat, v.lng)} to ${"%.5f,%.5f".format(d.lat, d.lng)}\n     truth:  ${ctx(google.maneuvers, hm.location)}\n     hybrid: ${ctx(hybrid.maneuvers, hm.location)}"
                    }
                }
                val audit = app.vela.core.nav.StepAudit.check(hybrid)
                auditTurns += audit.turns; auditAgree += audit.agree; otherWay += audit.otherWay; noBend += audit.noBend; unsaid += audit.unsaid
                audit.findings.forEach { f ->
                    if (notes.size < 60) {
                        val cum = app.vela.core.nav.RouteProjection.cumulative(hybrid.polyline)
                        val at = app.vela.core.nav.RouteProjection.pointAt(hybrid.polyline, cum, f.atM)
                        notes += "${a.name}: AUDIT ${f.what} at ${"%.5f,%.5f".format(at.lat, at.lng)} trip ${"%.5f,%.5f".format(o.lat, o.lng)} via ${"%.5f,%.5f".format(v.lat, v.lng)} to ${"%.5f,%.5f".format(d.lat, d.lng)}\n     truth:  ${ctx(google.maneuvers, at)}\n     hybrid: ${ctx(hybrid.maneuvers, at)}"
                    }
                }
            }
            println("E2E area ${a.name}: $got routes")
        }
        println("E2E routes=$routes sameWay=$same notPlaced=$notPlaced | stretches matched ${src[0]} tiles ${src[1]} bare ${src[2]}")
        println("E2E truth turns: named right ${t[0]} | WRONG NAME ${t[1]} | bare ${t[2]} | MISSED ${t[3]}")
        println("E2E hybrid hard turns said $said, with no truth step within 60 m: $extra")
        println("E2E audit: $auditTurns turns, $auditAgree agree, $otherWay other way, $noBend no bend, $unsaid bends unsaid")
        notes.forEach { println("E2E $it") }
    }

    /**
     * REAL GOOGLE LINES, replayed. Lines are captured on a phone (adb shell setprop
     * log.tag.VelaCapture DEBUG, plan a trip, read the VelaCapture lines), or from a desk Google
     * answers with WorldLinesTest, and kept in src/test/resources/google_lines/<name>.txt as an encoded
     * polyline. Each is built into the hybrid the way the app does (the open router's route between
     * the line's ends, stretches, match with its checks, tiles, bare) and checked three ways:
     * StepAudit (steps against the line), the name check against the road pieces under the WHOLE
     * line, and NavReplay over a simulated drive (every turn announced, in time, with a turn-now
     * cue). -DvelaLines=<dir> reads another folder; -DvelaStudy=1 turns it on.
     */
    /**
     * One captured line's freeway junctions ([RouteGeometry.freewayDiverges]): [open] as the open
     * router gave it, [checked] once the road pieces under its line marked them, and [driven], the
     * route a drive follows (the hybrid, or the open route itself). Prints a `DIVERGE` line, and the
     * spoken lines a simulated drive of [driven] says with and without them where they differ.
     * Totals go into [dv]: routes with any by the router's classes, routes with any after, junctions
     * marked, junctions on the driven line, drives with a line changed, lines gone.
     */
    private fun divergeReport(tag: String, open: app.vela.core.model.Route, checked: app.vela.core.model.Route, driven: app.vela.core.model.Route, dv: IntArray) {
        val classed = open.diverges.count { it.freeway }
        val marked = checked.diverges.count { it.freeway }
        val grid = RouteGeometry.SegmentGrid(driven.polyline, app.vela.core.nav.RouteProjection.cumulative(driven.polyline))
        val onLine = driven.diverges.filter { it.freeway }
            .mapNotNull { d -> grid.along(d.at, app.vela.core.nav.NavEngine.DIVERGE_ON_LINE_M)?.let { it to d.left } }.sortedBy { it.first }
        if (classed > 0) dv[0]++
        if (marked > 0) dv[1]++
        dv[2] += marked; dv[3] += onLine.size
        fun said(r: app.vela.core.model.Route): List<String> {
            var st = app.vela.core.nav.NavState()
            val out = ArrayList<String>()
            for (f in app.vela.core.location.DemoTrace.fromRoute(r)) {
                val (nx, ev) = app.vela.core.nav.NavEngine.update(
                    r, st, LatLng(f.lat, f.lng), imperial = true, speedMps = f.speed.toDouble(), bearingDeg = f.bearing.toDouble(), cornerQuiet = true,
                )
                st = nx
                ev.filterIsInstance<app.vela.core.nav.NavEvent.Speak>().forEach { out += "${st.traveledM.toInt()} m | ${it.text}" }
                if (st.arrived) break
            }
            return out
        }
        val now = if (onLine.isEmpty()) emptyList() else said(driven)
        val before = if (onLine.isEmpty()) emptyList() else said(driven.copy(diverges = emptyList()))
        val gone = before - now.toSet(); val added = now - before.toSet()
        if (gone.isNotEmpty() || added.isNotEmpty()) { dv[4]++; dv[5] += gone.size }
        println("DIVERGE $tag candidates=${open.diverges.size} classed=$classed marked=$marked onLine=${onLine.size} " +
            "at=${onLine.joinToString(",") { "${it.first.toInt()}${if (it.second) "L" else "R"}" }} changed=${gone.size}")
        gone.forEach { println("DIVERGE $tag   - $it") }
        added.forEach { println("DIVERGE $tag   + $it") }
    }

    @Test fun replayCapturedLines() = runBlocking {
        Assume.assumeTrue("set -DvelaStudy=1", System.getProperty("velaStudy") != null)
        val dir = System.getProperty("velaLines")?.let { java.io.File(it) }
            ?: java.io.File(javaClass.getResource("/google_lines")!!.toURI())
        val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
        var trips = 0; var notPlaced = 0; var noStretch = 0; var baseline = 0
        val changed = java.util.Collections.synchronizedList(ArrayList<String>())
        app.vela.core.data.ValhallaRouter.onChanged = { stated, len, runs, out -> if (stated.isNotEmpty()) changed += "'$stated' (step ${len.toInt()} m) -> '$out' | $runs" }
        RouteGeometry.onTurnLane = { a, b, peel, whole, fold -> if (fold) changed += "turn lane folded: ${a.distanceMeters.toInt()} m bend ${peel.toInt()} whole ${whole.toInt()} | ${a.instruction} | ${b.instruction} @${"%.5f,%.5f".format(a.location.lat, a.location.lng)}" }
        RouteGeometry.onExitToward = { a, b, out -> changed += "exit toward next: '${a.instruction}' -> '$out' (from '${b.instruction}', ${a.distanceMeters.toInt()} m) @${"%.5f,%.5f".format(a.location.lat, a.location.lng)}" }
        RouteGeometry.onCurve = { road, mod, at, said -> changed += "continue $mod onto '$road': ${said?.let { "said, $it" } ?: "quiet"} @${"%.5f,%.5f".format(at.lat, at.lng)}" }
        fun laneMask(ls: List<app.vela.core.model.Lane>) = ls.joinToString("") { if (it.valid) "X" else "." }
        RouteGeometry.onLanesToNext = { a, b, kept -> changed += "lanes to next fork: ${a.type} ${laneMask(a.lanes)} -> ${laneMask(kept)} '${a.instruction}' (then ${b.type} ${laneMask(b.lanes)} '${b.instruction}', ${a.distanceMeters.toInt()} m)" }
        RouteGeometry.onStayOn = { a, b -> changed += "stay on: ${a.type} '${a.instruction}' -> ${b.type} '${b.instruction}' @${"%.5f,%.5f".format(a.location.lat, a.location.lng)}" }
        RouteGeometry.onPassedFork = { a, b -> changed += "passed fork: ${b.type} lanes=${laneMask(b.lanes)} straight on=${b.runsOn} '${b.instruction}' into '${a.instruction}' (${a.distanceMeters.toInt()} m on) @${"%.5f,%.5f".format(b.location.lat, b.location.lng)}" }
        RouteGeometry.onSignedFork = { a, b -> changed += "fork folded into the exit: '${a.instruction}' <- ${b.type} '${b.instruction}' (${a.distanceMeters.toInt()} m on) @${"%.5f,%.5f".format(b.location.lat, b.location.lng)}" }
        val src = IntArray(3); val audit = IntArray(5); val fitTotals = IntArray(3); val names = IntArray(3); var suspects = 0; var steps = 0; var lanes = 0; var turnsOnStretch = 0
        var googleSteps = 0; var googleMissed = 0; var googleMissedBefore = 0; var keepRoutes = 0; var keepsAdded = 0
        // The freeway junctions the lane advice waits for (RouteGeometry.freewayDiverges), counted
        // by divergeReport.
        val dv = IntArray(6)
        val notes = ArrayList<String>()
        for (f in dir.listFiles { x -> x.name.endsWith(".txt") }!!.sortedBy { it.name }) {
            val line = app.vela.core.data.google.PolylineCodec.decode(f.readText().trim())
            if (line.size < 5) continue
            val len = app.vela.core.nav.RouteProjection.cumulative(line).last()
            // Google's exits and step names from the same reply, where they were kept beside the line.
            val google = app.vela.core.model.Route(
                polyline = line, legs = emptyList(), distanceMeters = len, durationSeconds = len / 13.0, durationInTrafficSeconds = null,
                exitSigns = exitsBeside(f), stepNames = namesBeside(f), stepHeads = headsBeside(f), stepPoints = textsBeside(f).map { it.first },
            )
            Thread.sleep(1100)
            val open = RouteGeometry.route(http, line.first(), line.last(), TravelMode.DRIVE).firstOrNull() ?: continue
            trips++
            // Baseline: the open router's own route down its own line, through the same replay.
            baseline += app.vela.core.nav.NavReplay.analyze(open, app.vela.core.location.DemoTrace.fromRoute(open.polyline).map { LatLng(it.lat, it.lng) })
                .suspects.count { it.type != ManeuverType.STRAIGHT }
            val st = HybridRoute.stretchesFor(line, open, google.exitSigns, google.stepNames)
            val tag = f.name.removeSuffix(".txt")
            if (st.isEmpty()) {
                noStretch++
                open.maneuvers.fold(0.0) { m0, m -> println("STEP $tag open ${m0.toInt()} ${m.type} lanes=${laneMask(m.lanes)} | ${m.instruction}"); m0 + m.distanceMeters }
                Thread.sleep(600)
                val checkedOpen = app.vela.core.data.ValhallaRouter.edges(http, open.polyline, timeoutMs = 20_000)
                    ?.let { app.vela.core.data.ValhallaRouter.recheck(open, it, keepUnplaced = true) } ?: open
                divergeReport(tag, open, checkedOpen, checkedOpen, dv)
                // The forks the final pass drops (RouteGeometry.foldPassedForks), as on a stitched line.
                RouteGeometry.foldPassedForks(open.copy(stepPoints = google.stepPoints))
                continue
            }
            Thread.sleep(600)
            val openChecked = app.vela.core.data.ValhallaRouter.edges(http, open.polyline, timeoutMs = 20_000)
                ?.let { app.vela.core.data.ValhallaRouter.recheck(open, it, keepUnplaced = true) } ?: open
            val untrusted = ArrayList<HybridRoute.Stretch>()
            val named = st.map { s ->
                Thread.sleep(600)
                val piece = HybridRoute.slice(line, s.fromM, s.toM)
                var why = ""
                app.vela.core.data.ValhallaRouter.onMatchFail = { why = it }
                val m = app.vela.core.data.ValhallaRouter.matchWithEdges(
                    http, piece, timeoutMs = 20_000,
                    startSlackM = if (s.fromM <= 0.0) 150.0 else 0.0, endSlackM = if (s.toM >= len - 1.0) 150.0 else 0.0,
                    departSaid = s.fromM <= 0.0,
                )
                app.vela.core.data.ValhallaRouter.onMatchFail = null
                if (m != null) { src[0]++; for (k in 0..2) names[k] += m.names[k]; m.off.forEach { untrusted += HybridRoute.Stretch(s.fromM + it.first, s.fromM + it.second) }; return@map s to m.route.maneuvers }
                notes += "$tag: NO MATCH for stretch ${s.fromM.toInt()}..${s.toM.toInt()} m: $why"
                val sub = google.copy(polyline = piece, distanceMeters = s.toM - s.fromM)
                val lines = RoadNameTiles.linesAlong(piece).orEmpty()
                src[if (lines.isEmpty()) 2 else 1]++
                s to LineNamer.name(sub, lines, TravelMode.DRIVE, strict = true)?.maneuvers
            }
            val stitched = if (named.any { it.second == null }) null else HybridRoute.stitch(google, openChecked, named.map { it.first to it.second!! }, untrusted)
            if (stitched == null) { notPlaced++; notes += "$tag: NOT PLACED (${st.size} stretches)"; continue }
            // Google's keeps with no step put in, as hybridOn does (GoogleKeepFill).
            val filled = GoogleKeepFill.fill(stitched, google)
            val hybrid = filled.route
            divergeReport(tag, open, openChecked, hybrid, dv)
            steps += hybrid.maneuvers.size; lanes += hybrid.maneuvers.count { it.lanes.isNotEmpty() }
            googleSteps += google.exitSigns.size + google.stepNames.size
            googleMissedBefore += googleStepsMissing(stitched, line, google.exitSigns, google.stepNames).size
            googleStepsMissing(hybrid, line, google.exitSigns, google.stepNames).forEach { googleMissed++; notes += "$tag: GOOGLE STEP UNSAID $it" }
            if (filled.added > 0) {
                keepRoutes++; keepsAdded += filled.added
                var kAt = 0.0
                hybrid.maneuvers.forEach { m ->
                    if ((m.type == ManeuverType.KEEP_LEFT || m.type == ManeuverType.KEEP_RIGHT) && stitched.maneuvers.none { it == m }) notes +="$tag: KEEP FILLED ${kAt.toInt()} m ${m.type} lanes=${laneMask(m.lanes)} | ${m.instruction}"
                    kAt += m.distanceMeters
                }
            }
            // A sign still naming both directions of one route (RouteGeometry.exitTowardNext leaves
            // it when no fork past it picks one).
            val nav = app.vela.core.i18n.NavStringsRegistry.current()
            hybrid.maneuvers.forEach { m ->
                val ways = nav.signParts(m.instruction).mapNotNull { p -> app.vela.core.nav.routeKey(p)?.let { it to p } }
                if (ways.groupBy({ it.first }, { it.second }).values.any { it.toSet().size >= 2 }) notes += "$tag: BOTH WAYS left ${m.type} '${m.instruction}'"
            }
            val a = app.vela.core.nav.StepAudit.check(hybrid)
            audit[0] += a.turns; audit[1] += a.agree; audit[2] += a.otherWay; audit[3] += a.noBend; audit[4] += a.unsaid
            // What the final pass on a driving route (StepFit, in directions) would change here.
            val fit = app.vela.core.nav.StepFit.fit(hybrid)
            val offBefore = app.vela.core.nav.StepFit.turnsOffBend(hybrid); val offAfter = app.vela.core.nav.StepFit.turnsOffBend(fit.route)
            fitTotals[0] += offBefore; fitTotals[1] += offAfter; if (fit.changed) { fitTotals[2]++; notes += "$tag: steps on the line ${fit.note}, off their bend $offBefore -> $offAfter" }
            if (fit.changed && System.getProperty("velaOne") != null) {
                val gc = app.vela.core.nav.RouteProjection.cumulative(hybrid.polyline)
                val pb = app.vela.core.nav.NavEngine.placeSteps(hybrid, gc); val pa = app.vela.core.nav.NavEngine.placeSteps(fit.route, gc)
                hybrid.maneuvers.forEachIndexed { i, m -> println("LINES    FIT before ${pb[i].toInt()} ${m.type} | ${m.instruction}") }
                fit.route.maneuvers.forEachIndexed { i, m -> println("LINES    FIT after  ${pa[i].toInt()} ${m.type} | ${m.instruction}") }
            }
            a.findings.forEach { notes += "$tag: AUDIT ${it.atM.toInt()} m ${it.what}" }
            // The exits that leave on the unusual side (RouteGeometry.farSideExits), on the lines in
            // the Americas: the app reads the side from its country borders, which :core has not.
            app.vela.core.nav.DrivingSide.leftAt = { if (it.lng < -30) false else null }
            fit.route.maneuvers.zip(RouteGeometry.farSideExits(fit.route).maneuvers).forEach { (x, y) -> if (x != y) notes += "$tag: EXIT SIDE lanes=${laneMask(x.lanes)} '${x.instruction}' -> '${y.instruction}'" }
            app.vela.core.nav.DrivingSide.leftAt = null
            // The forks the car only drives on through (RouteGeometry.foldPassedForks), the last pass but one.
            RouteGeometry.foldPassedForks(fit.route)
            // Names, against the road pieces under the whole line.
            if (len <= 180_000.0) {
                Thread.sleep(600)
                app.vela.core.data.ValhallaRouter.edges(http, line, timeoutMs = 25_000)?.let { edges ->
                    val tally = IntArray(4)
                    val re = app.vela.core.data.ValhallaRouter.recheck(hybrid.maneuvers, edges, keepUnplaced = true, tally = tally)
                    hybrid.maneuvers.zip(re).forEach { (x, y) -> if (x.road != y.road) notes += "$tag: NAME '${x.road}' fails the whole-line check (would be '${y.road}') | ${x.instruction}" }
                }
            }
            // A simulated drive down the line.
            val fixes = app.vela.core.location.DemoTrace.fromRoute(line).map { LatLng(it.lat, it.lng) }
            val rep = app.vela.core.nav.NavReplay.analyze(hybrid, fixes)
            suspects += rep.suspects.count { it.type != ManeuverType.STRAIGHT }
            rep.suspects.forEach { notes += "$tag: DRIVE [${it.index}] ${it.type} \"${it.instruction.take(50)}\" ${it.flags.joinToString("; ")}" }
            var at = 0.0
            println("LINES $tag ${len.toInt()} m, ${st.size} stretch(es), ${hybrid.maneuvers.size} steps | ${a.summary()} | drive suspects ${rep.suspects.size}")
            // Every step, for diffing two runs.
            hybrid.maneuvers.fold(0.0) { m0, m -> println("STEP $tag ${m0.toInt()} ${m.type} lanes=${laneMask(m.lanes)} | ${m.instruction}"); m0 + m.distanceMeters }
            // Google's Latin names for the streets in another script (GoogleLatinNames), as hybridOn adds them.
            GoogleLatinNames.pairs(hybrid, google.stepNames, google.stepHeads, textsBeside(f).map { it.first })
                .forEach { (local, latin) -> println("STEP $tag latin | $local -> $latin") }
            if (System.getProperty("velaOne") != null) rep.summary().lines().forEach { println("LINES    $it") }
            if (System.getProperty("velaOne") != null) {
                var stN = app.vela.core.nav.NavState()
                fixes.forEachIndexed { i, p -> val (nx, _) = app.vela.core.nav.NavEngine.update(hybrid, stN, p, true); stN = nx
                    if (i in 245..290) println("LINES    FIX $i ${"%.5f,%.5f".format(p.lat, p.lng)} traveled=${nx.traveledM.toInt()} step=${nx.stepIndex} next=${nx.distanceToNextManeuver.toInt()}") }
            }
            if (System.getProperty("velaOne") != null) hybrid.maneuvers.forEach { println("LINES    ${at.toInt()} ${it.type} lanes=${it.lanes.size} | ${it.instruction}"); at += it.distanceMeters }
        }
        println("LINES trips=$trips sameWay=$noStretch notPlaced=$notPlaced | stretches matched ${src[0]} tiles ${src[1]} bare ${src[2]} | matched turn names kept ${names[0]} renamed ${names[1]} bare ${names[2]}")
        println("LINES steps on the line: ${fitTotals[2]} routes changed, turns off their bend ${fitTotals[0]} -> ${fitTotals[1]}")
        println("LINES audit: ${audit[0]} turns, ${audit[1]} agree, ${audit[2]} other way, ${audit[3]} no bend, ${audit[4]} bends unsaid | drive suspects $suspects (the open router's own routes: $baseline) | steps $steps, with lanes $lanes")
        println("LINES google steps on stitched lines: $googleSteps, exits or turns with no step: $googleMissed (before the keeps went in: $googleMissedBefore; $keepsAdded keep(s) put in on $keepRoutes route(s))")
        println("LINES diverges: routes with freeway junctions from the router's classes ${dv[0]}, after the road pieces ${dv[1]} of $trips " +
            "(${dv[2]} junctions marked, ${dv[3]} on the driven line); simulated drives with a line changed ${dv[4]}, lines gone ${dv[5]}")
        notes.filterNot { " STRAIGHT " in it && "DRIVE" in it }.forEach { println("LINES $it") }
        app.vela.core.data.ValhallaRouter.onChanged = null
        RouteGeometry.onTurnLane = null
        RouteGeometry.onCurve = null
        RouteGeometry.onLanesToNext = null
        RouteGeometry.onStayOn = null
        RouteGeometry.onSignedFork = null
        RouteGeometry.onPassedFork = null

        changed.distinct().forEach { println("LINES CHANGED $it") }
    }

    /**
     * TURN LANES ON THE CAPTURED LINES: the open router's route between each line's ends, with
     * every pair [RouteGeometry.foldTurnLanes] measures printed (a short unnamed slight turn, then
     * a turn the same way onto a road): the lane's bend, the turn across both, folded or not.
     * -DvelaStudy=1 turns it on.
     */
    @Test fun turnLanesOnCapturedLines() = runBlocking {
        Assume.assumeTrue("set -DvelaStudy=1", System.getProperty("velaStudy") != null)
        val dir = System.getProperty("velaLines")?.let { java.io.File(it) }
            ?: java.io.File(javaClass.getResource("/google_lines")!!.toURI())
        val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
        var trips = 0; var steps = 0; var folded = 0; var looked = 0
        for (f in dir.listFiles { x -> x.name.endsWith(".txt") }!!.sortedBy { it.name }) {
            val line = app.vela.core.data.google.PolylineCodec.decode(f.readText().trim())
            if (line.size < 5) continue
            val tag = f.name.removeSuffix(".txt")
            val seen = ArrayList<String>()
            RouteGeometry.onTurnLane = { a, b, peel, whole, fold ->
                seen += "TURNLANE $tag ${if (fold) "FOLD" else "keep"} lane ${a.distanceMeters.toInt()} m bend ${peel.toInt()} whole ${whole.toInt()} | ${a.instruction} | ${b.instruction} @${"%.5f,%.5f".format(a.location.lat, a.location.lng)}"
            }
            Thread.sleep(1100)
            val open = RouteGeometry.route(http, line.first(), line.last(), TravelMode.DRIVE).firstOrNull()
            RouteGeometry.onTurnLane = null
            if (open == null) continue
            trips++; steps += open.maneuvers.size
            looked += seen.size; folded += seen.count { " FOLD " in it }
            seen.forEach { println(it) }
        }
        println("TURNLANE trips=$trips steps after=$steps pairs looked at=$looked folded=$folded")
    }

    /**
     * HOW MANY LANE ARROWS COULD THERE BE? For every step on a matched stretch of the captured
     * lines, the open router is asked for 150 m either side of that one junction along Google's
     * line and its step there is read: lanes or none. That is the ceiling for lane arrows on the
     * stretches, to hold against what the app carries (logged per step by VelaSteps on a phone).
     */
    @Test fun laneCeilingOnCapturedLines() = runBlocking {
        Assume.assumeTrue("set -DvelaStudy=1", System.getProperty("velaStudy") != null)
        val dir = System.getProperty("velaLines")?.let { java.io.File(it) }
            ?: java.io.File(javaClass.getResource("/google_lines")!!.toURI())
        val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
        var steps = 0; var withLanes = 0; var none = 0; var cannotTell = 0; var openSteps = 0; var openLanes = 0
        val byType = HashMap<String, IntArray>()
        for (f in dir.listFiles { x -> x.name.endsWith(".txt") }!!.sortedBy { it.name }) {
            val line = app.vela.core.data.google.PolylineCodec.decode(f.readText().trim())
            if (line.size < 5) continue
            val cum = app.vela.core.nav.RouteProjection.cumulative(line)
            val len = cum.last()
            val google = app.vela.core.model.Route(polyline = line, legs = emptyList(), distanceMeters = len, durationSeconds = len / 13.0, durationInTrafficSeconds = null)
            Thread.sleep(1100)
            val open = RouteGeometry.route(http, line.first(), line.last(), TravelMode.DRIVE).firstOrNull() ?: continue
            openSteps += open.maneuvers.size - 2; openLanes += open.maneuvers.count { it.lanes.isNotEmpty() }
            val st = HybridRoute.stretchesFor(line, open)
            if (st.isEmpty()) continue
            val untrusted = ArrayList<HybridRoute.Stretch>()
            val named = st.mapNotNull { s ->
                Thread.sleep(600)
                val m = app.vela.core.data.ValhallaRouter.matchWithEdges(
                    http, HybridRoute.slice(line, s.fromM, s.toM), timeoutMs = 20_000,
                    startSlackM = if (s.fromM <= 0.0) 150.0 else 0.0, endSlackM = if (s.toM >= len - 1.0) 150.0 else 0.0,
                ) ?: return@mapNotNull null
                m.off.forEach { untrusted += HybridRoute.Stretch(s.fromM + it.first, s.fromM + it.second) }
                s to m.route.maneuvers
            }
            if (named.size != st.size) continue
            val hybrid = HybridRoute.stitch(google, open, named, untrusted) ?: continue
            val grid = RouteGeometry.SegmentGrid(line, cum)
            var at = 0.0
            for (m in hybrid.maneuvers) {
                val here = at; at += m.distanceMeters
                if (m.type == ManeuverType.DEPART || m.type == ManeuverType.ARRIVE) continue
                if (st.none { here >= it.fromM && here <= it.toM }) continue
                if (here < 160.0 || here > len - 160.0) continue
                steps++
                val a = app.vela.core.nav.RouteProjection.pointAt(line, cum, here - 150.0)
                val b = app.vela.core.nav.RouteProjection.pointAt(line, cum, here + 150.0)
                Thread.sleep(1100)
                val r = RouteGeometry.routeVia(http, listOf(a, b), TravelMode.DRIVE, tries = 1, waypointBearings = listOf(RouteGeometry.headingOnLine(line, a), null)).firstOrNull()
                val rc = r?.let { app.vela.core.nav.RouteProjection.cumulative(it.polyline) }
                val same = r != null && rc != null && rc.last() < 400.0 &&
                    (0..(rc.last() / 30).toInt()).all { grid.along(app.vela.core.nav.RouteProjection.pointAt(r.polyline, rc, it * 30.0), 15.0) != null }
                val key = m.type.name
                val row = byType.getOrPut(key) { IntArray(3) }
                if (!same) { cannotTell++; row[2]++; continue }
                val laned = r!!.maneuvers.any { it.lanes.isNotEmpty() && it.location.distanceTo(m.location) <= 25.0 }
                if (laned) { withLanes++; row[0]++ } else { none++; row[1]++ }
            }
            println("LANES ${f.name}: so far $steps steps, $withLanes with lane data, $none without, $cannotTell not told")
        }
        println("LANES stretch steps $steps | the open router has lanes at $withLanes | none at $none | could not tell at $cannotTell (its path there is not the line)")
        println("LANES for scale, the open router's own routes: $openLanes of $openSteps steps carry lanes")
        byType.toSortedMap().forEach { (k, v) -> println("LANES   $k: lanes ${v[0]}, none ${v[1]}, not told ${v[2]}") }
    }

    /**
     * The tile-named steps of every captured line, written to a file so two builds can be
     * diffed: `-DvelaCensus=<out file>`. Each line is named whole, in both modes, from the live
     * tiles, which are kept beside the file (`<out>.tiles`) so a second run reads the same bytes.
     * One row per step: `<file> s=<strict> <meters> <type> | <instruction>`. `-DvelaLines=<folder>`
     * names the `.txt` lines in that folder instead (a trip's `RP` line; mask what it prints). With
     * `-DvelaOne=<file name>` only that line is named, and each bend's inputs are written too. A
     * `<name>.exits` beside a line holds Google's exits from the same reply, which the steps take,
     * and a `<name>.names` Google's step names, which bare turns take (written from a `<name>.raw`
     * reply kept beside the line; `-DvelaNoSteps` leaves them out). A `google.steps` beside it
     * (the world lines) gives Google's departures, which the first street takes its Latin name from.
     */
    @Test fun tileStepCensus() = runBlocking {
        val out = System.getProperty("velaCensus")
        Assume.assumeTrue("set -DvelaCensus=<out file>", !out.isNullOrBlank())
        val dir = System.getProperty("velaLines")?.let { java.io.File(it) } ?: java.io.File(javaClass.getResource("/google_lines")!!.toURI())
        val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
        fun get(url: String): ByteArray? = runCatching {
            http.newCall(Request.Builder().url(url).header("User-Agent", "VelaMaps-naming-study (github.com/PimpinPumpkin/Vela)").build())
                .execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
        }.getOrNull()
        val keep = java.io.File("$out.tiles").apply { mkdirs() }
        val template by lazy { Regex("\"tiles\"\\s*:\\s*\\[\\s*\"([^\"]+)\"").find(String(get("https://tiles.openfreemap.org/planet")!!))!!.groupValues[1] }
        val before = RoadNameTiles.fetch
        val sb = StringBuilder()
        try {
            RoadNameTiles.clearCache()
            RoadNameTiles.fetch = { z, x, y ->
                val f = java.io.File(keep, "$z-$x-$y.pbf")
                if (f.exists()) f.readBytes() else get(template.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y"))?.also { f.writeBytes(it) }
            }
            val one = System.getProperty("velaOne")
            if (one != null) LineNamer.onBend = { sb.append("  $it\n") }
            for (f in dir.listFiles { x -> x.name.endsWith(".txt") && (one == null || x.name == one) }!!.sortedBy { it.name }) {
                val text = f.readText().trim()
                // A trip's RP line can be at 6 decimals.
                val line = app.vela.core.data.google.PolylineCodec.decode(text).takeIf { l -> l.all { kotlin.math.abs(it.lat) <= 90.0 && kotlin.math.abs(it.lng) <= 180.0 } }
                    ?: app.vela.core.data.google.PolylineCodec.decode(text, 6)
                if (line.size < 5) continue
                val len = app.vela.core.nav.RouteProjection.cumulative(line).last()
                // Google's exits for the line, where its reply was kept (`<name>.exits`: lat,lng|number|signs|L or R).
                val exits = java.io.File(f.parentFile, f.name.removeSuffix(".txt") + ".exits").takeIf { it.exists() }?.readLines().orEmpty().mapNotNull { row ->
                    val c = row.split("|").takeIf { it.size == 4 } ?: return@mapNotNull null
                    val (la, lo) = c[0].split(",").map { it.toDouble() }
                    app.vela.core.model.ExitSign(LatLng(la, lo), c[1].ifBlank { null }, c[2].ifBlank { null }, when (c[3]) { "L" -> true; "R" -> false; else -> null })
                }
                // Google's step names for the line (`<name>.names`, [stepNameRow]), else read
                // from the reply itself (`<name>.raw`, its top route), which writes the `.names`
                // file beside it; -DvelaNoSteps leaves them out, for the before side of a diff.
                val base = f.name.removeSuffix(".txt")
                val stepsFile = java.io.File(f.parentFile, "$base.names")
                val raw = java.io.File(f.parentFile, "$base.raw")
                val steps = when {
                    System.getProperty("velaNoSteps") != null -> emptyList()
                    stepsFile.exists() -> stepsFile.readLines().mapNotNull(::stepNameRow)
                    raw.exists() -> raw.readText().let { t ->
                        val d = kotlinx.serialization.json.Json.parseToJsonElement(if (t.trimStart().startsWith(")]}'")) t.substringAfter('\n') else t)
                        app.vela.core.data.google.parse.DirectionsParser.stepNames((((d as kotlinx.serialization.json.JsonArray)[0] as kotlinx.serialization.json.JsonArray)[1] as kotlinx.serialization.json.JsonArray)[0])
                    }.also { list ->
                        stepsFile.writeText(list.joinToString("\n", postfix = "\n", transform = ::stepNameRowOf))
                    }
                    else -> emptyList()
                }
                // (Read before the tiles, so a line too long for them still gets its `.names`.)
                val lines = RoadNameTiles.linesAlong(line) ?: run { sb.append("${f.name} no tiles\n"); null } ?: continue
                val r = app.vela.core.model.Route(
                    polyline = line, legs = emptyList(), distanceMeters = len, durationSeconds = len / 13.0, durationInTrafficSeconds = null,
                    exitSigns = exits, stepNames = steps, stepHeads = if (System.getProperty("velaNoSteps") != null) emptyList() else headsBeside(f),
                )
                for (strict in listOf(false, true)) {
                    val named = LineNamer.name(r, lines, TravelMode.DRIVE, strict = strict) ?: run { sb.append("${f.name} s=$strict null\n"); null } ?: continue
                    var at = 0.0
                    for (m in named.maneuvers) { sb.append("${f.name} s=$strict ${at.toInt()} ${m.type} | ${m.instruction}\n"); at += m.distanceMeters }
                    // Google's Latin names for the streets the tiles name in another script (GoogleLatinNames).
                    for ((local, latin) in named.roadNamesLatin.entries.sortedBy { it.key }) sb.append("${f.name} s=$strict latin | $local -> $latin\n")
                }
            }
        } finally {
            LineNamer.onBend = null
            RoadNameTiles.fetch = before
            RoadNameTiles.clearCache()
        }
        java.io.File(out!!).writeText(sb.toString())
        println("CENSUS ${sb.lines().size - 1} steps written to $out")
    }
}
