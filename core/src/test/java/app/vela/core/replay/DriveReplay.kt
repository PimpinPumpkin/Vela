package app.vela.core.replay

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.data.MapDataSource
import app.vela.core.data.RouteGeometry
import app.vela.core.diag.DiagLog
import app.vela.core.feedback.Haptics
import app.vela.core.location.PositionFilter
import app.vela.core.location.Stillness
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import app.vela.core.nav.NavEngine
import app.vela.core.nav.NavEvent
import app.vela.core.nav.NavSession
import app.vela.core.nav.NavState
import app.vela.core.nav.StepAudit
import app.vela.core.nav.StepFit
import app.vela.core.voice.VoiceGuide
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Recorded drives through today's code, offline, for DriveReplayTest. Each trip comes out as a
 * masked summary ([DriveMask]): per route block, the steps after the passes that can run on the
 * recorded steps, then what the nav engine says and decides on the drive's own inputs, beside what
 * the drive said and decided. Nothing is fetched.
 */
object DriveReplay {

    /** One trip file's text and the id its summary is filed under. */
    class Trip(val id: String, val text: String)

    /** Totals over a run. */
    class Stats {
        var blocks = 0; var inputs = 0; var derivedBlocks = 0; var spoken = 0; var recorded = 0; var same = 0
        var lanesNow = 0; var lanesRecorded = 0; var reroutes = 0; var reroutesRecorded = 0; var reroutesMatched = 0
        var stepsTouched = 0; var blocksTouched = 0; var arrivalSideChanged = 0
        fun add(o: Stats) {
            blocks += o.blocks; inputs += o.inputs; derivedBlocks += o.derivedBlocks; spoken += o.spoken; recorded += o.recorded
            same += o.same; lanesNow += o.lanesNow; lanesRecorded += o.lanesRecorded; reroutes += o.reroutes
            reroutesRecorded += o.reroutesRecorded; reroutesMatched += o.reroutesMatched; stepsTouched += o.stepsTouched
            blocksTouched += o.blocksTouched; arrivalSideChanged += o.arrivalSideChanged
        }
    }

    class Result(val lines: List<String>, val stats: Stats, val error: String? = null)

    /** A recorded reroute note and a replayed reroute count as the same decision this close in time. */
    private const val REROUTE_MATCH_MS = 10_000L

    // ---- Reading ----

    /**
     * Every trip under [root] (`.csv` files and the `.csv` entries of `.zip` bundles, read in
     * memory), leaving out [skip] and anything that is not a trip (no `META` line). A trip found
     * more than once (a bundle and a copy of it) is read once: the longest copy of each start time.
     * [skipped] counts what was left out, by reason.
     */
    fun read(root: File, skip: File, skipped: MutableMap<String, Int>): List<Trip> {
        val found = ArrayList<Pair<String, String>>() // file or entry name, text
        val skipPath = skip.canonicalPath
        root.walkTopDown().onEnter { it.canonicalPath != skipPath }.filter { it.isFile }.sortedBy { it.path }.forEach { f ->
            when {
                f.name.endsWith(".csv") -> found += f.name to f.readText()
                f.name.endsWith(".zip") -> runCatching {
                    ZipFile(f).use { z ->
                        z.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".csv") }.sortedBy { it.name }.forEach { e ->
                            found += e.name.substringAfterLast('/') to z.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
                        }
                    }
                }.onFailure { skipped.merge("a bundle that does not open", 1, Int::plus) }
            }
        }
        val byKey = LinkedHashMap<String, Pair<String, String>>()
        for ((name, text) in found) {
            if (!text.startsWith("META,")) { skipped.merge("a file with no META line (not a trip)", 1, Int::plus); continue }
            val started = text.substringBefore('\n').split(',').getOrNull(2)?.toLongOrNull() ?: 0L
            val key = if (started > 0L) "t$started" else "h" + sha(text)
            val had = byKey[key]
            if (had != null) skipped.merge("a second copy of a trip", 1, Int::plus)
            if (had == null || text.length > had.second.length) byKey[key] = name to text
        }
        val used = HashMap<String, Int>()
        return byKey.values.map { (name, text) ->
            // Filed by the date and time in its file name; never the name itself, which can hold the label.
            val stamp = STAMP.find(name)?.value ?: ("trip-" + sha(text).take(8))
            val n = used.merge(stamp, 1, Int::plus)!!
            Trip(if (n == 1) stamp else "$stamp-$n", text)
        }.sortedBy { it.id }
    }

    private val STAMP = Regex("\\d{4}-\\d{2}-\\d{2}-\\d{4}")

    private fun sha(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    // ---- The step passes ----

    private class Pass(val name: String, val run: (List<LatLng>, List<Maneuver>) -> List<Maneuver>)

    private val BENT = Pass("bentRenames") { p, l -> RouteGeometry.bentRenames(p, l) }
    private val EXITS = Pass("consolidateExits") { _, l -> RouteGeometry.consolidateExits(l) }
    private val RENAMES = Pass("foldRenames") { _, l -> RouteGeometry.foldRenames(l) }
    private val MERGES = Pass("foldSameRoadMerges") { _, l -> RouteGeometry.foldSameRoadMerges(l) }
    private val RAMPS = Pass("rampTurns") { _, l -> RouteGeometry.rampTurns(l) }
    private val LANES = Pass("foldTurnLanes") { p, l -> RouteGeometry.foldTurnLanes(p, l) }
    private val STAY = Pass("stayOnForks") { _, l -> RouteGeometry.stayOnForks(l) }
    private val TOWARD = Pass("exitTowardNext") { _, l -> RouteGeometry.exitTowardNext(l) }
    private val NEXT = Pass("lanesToNextFork") { _, l -> RouteGeometry.lanesToNextFork(l) }

    /** The passes the router that made a route runs on its steps after it answers, in its order
     *  (RouteGeometry.parseOsrmRoute, ValhallaRouter, ObfRouteEngine, HybridRoute.stitch). Google's
     *  own steps and the line named from tiles run none of them. */
    private fun chain(source: RouteSource): List<Pass> = when (source) {
        RouteSource.OSRM, RouteSource.OSRM_VIA_SNAP -> listOf(BENT, EXITS, RENAMES, MERGES, RAMPS, LANES, STAY, TOWARD, NEXT)
        RouteSource.VALHALLA -> listOf(EXITS, RENAMES, MERGES, RAMPS, LANES, STAY, TOWARD)
        RouteSource.OBF, RouteSource.GRAPHHOPPER -> listOf(RENAMES, MERGES, RAMPS, LANES, STAY, TOWARD)
        RouteSource.GOOGLE_HYBRID -> listOf(MERGES, LANES, STAY, TOWARD, NEXT)
        else -> emptyList()
    }

    /** Steps [b] has that [a] does not, and the other way: by what a step says and where it is. */
    private fun delta(a: List<Maneuver>, b: List<Maneuver>): Pair<Int, Int> {
        val left = a.map { placeKey(it) }.toMutableList()
        var added = 0
        for (m in b) if (!left.remove(placeKey(m))) added++
        return added to left.size
    }

    private fun placeKey(m: Maneuver) = stepKey(m) + "|" +
        String.format(java.util.Locale.ROOT, "%.6f|%.6f|%.1f", m.location.lat, m.location.lng, m.distanceMeters)

    private fun Route.withSteps(steps: List<Maneuver>) =
        copy(legs = listOf(RouteLeg(distanceMeters, durationSeconds, durationInTrafficSeconds, steps)))

    // ---- One trip ----

    private class Feed(val loc: LatLng, val speed: Double?, val acc: Double?, val bearing: Double?, val t: Long)

    /** The summary of one trip, or why it could not be read. */
    fun run(trip: Trip): Result = try {
        summarize(trip)
    } catch (e: Throwable) {
        Result(emptyList(), Stats(), "${e.javaClass.simpleName}: ${DriveMask.NONE.text(e.message.orEmpty()).take(120)}")
    }

    private fun summarize(trip: Trip): Result {
        val parsed = TripLog.parse(trip.text)
        if (parsed.segments.isEmpty()) {
            val test = parsed.events.any { it.tag == "K" && it.text.startsWith("location test") }
            return Result(emptyList(), Stats(), if (test) "a location test, no route" else "no route block")
        }
        val mask = DriveMask.of(parsed.segments.flatMap { it.route.maneuvers })
        val imperial = TripLog.recordedImperial(parsed.events) ?: true
        val mode = parsed.events.firstOrNull { it.tag == "K" && it.text.startsWith("routing: ") }?.text
            ?.substringAfter("mode ", "")?.trim()?.uppercase()?.let { m -> TravelMode.entries.firstOrNull { it.name == m } } ?: TravelMode.DRIVE
        val pts = parsed.points
        val exact = parsed.inputs.isNotEmpty()
        val feeds = feedsByBlock(parsed, exact)
        val starts = parsed.segments.indices.map { i -> feeds[i].firstOrNull()?.t ?: pts.getOrNull(parsed.segments[i].fromPoint)?.t ?: Long.MAX_VALUE }
        fun blockAt(t: Long): Int = (starts.indices.lastOrNull { i -> i == 0 || t >= starts[i] }) ?: 0
        val rerouting = app.vela.core.i18n.NavStringsRegistry.current().rerouting()
        val recSpoken = parsed.events.filter { it.tag == "S" }.map { blockAt(it.t) to it.text.removePrefix("(muted) ").trim() }
        val recReroutes = parsed.events.filter { it.tag == "K" && (it.text.startsWith("off-route -> rerouting") || it.text.startsWith("resumed off the route -> rerouting")) }
            .map { blockAt(it.t) to it.t }

        val out = ArrayList<String>()
        val stats = Stats()
        out += "trip ${trip.id}"
        out += "engine inputs ${if (exact) "recorded (N lines)" else "derived from the fixes"}, units ${if (imperial) "imperial" else "metric"}, mode $mode, blocks ${parsed.segments.size}, roads ${mask.roads}"
        var prev: Triple<Route, NavState, LatLng?>? = null
        parsed.segments.forEachIndexed { i, seg ->
            val r = seg.route
            val flags = seg.flags?.split(';').orEmpty()
            fun flag(k: String) = flags.firstOrNull { it.startsWith("$k=") }?.substringAfter('=')?.substringBefore(' ')
            stats.blocks++
            out += ""
            out += "block ${i + 1}/${parsed.segments.size} ${seg.reason ?: "(no reason)"} source=${r.source} named=${flag("named") ?: "?"} lanes=${flag("lanes") ?: "?"}"

            // The steps: the router's own passes again, then StepFit and the arrival's side.
            val recorded = r.maneuvers
            var steps = recorded
            val touched = ArrayList<String>()
            for (p in chain(r.source)) {
                val next = p.run(r.polyline, steps)
                val (a, d) = delta(steps, next)
                if (a + d > 0) touched += "${p.name} +$a -$d"
                steps = next
            }
            var now = r.withSteps(steps)
            var fitNote = "none"
            if (mode == TravelMode.DRIVE && now.drivable && now.hasRealSteps) {
                val fit = StepFit.fit(now)
                if (fit.changed) { fitNote = fit.note; now = fit.route }
            }
            now = NavEngine.withArrivalSide(now, parsed.dest)
            val sideNow = now.maneuvers.lastOrNull()?.takeIf { it.type == ManeuverType.ARRIVE }?.side ?: "none"
            val sideRec = recorded.lastOrNull()?.takeIf { it.type == ManeuverType.ARRIVE }?.instruction?.let {
                when { "on the left" in it -> "left"; "on the right" in it -> "right"; else -> "none" }
            } ?: "none"
            if (sideNow != sideRec) stats.arrivalSideChanged++
            val (sa, sd) = delta(recorded, now.maneuvers)
            stats.stepsTouched += sa + sd
            if (sa + sd > 0) stats.blocksTouched++
            out += "  passes: ${touched.joinToString(", ").ifEmpty { "none changed" }} | fit $fitNote | arrival side $sideNow, recorded $sideRec"
            val checks = listOf("lane" to LANES, "stay-on" to STAY, "rename" to RENAMES).joinToString(", ") { (n, p) ->
                val (a, d) = delta(recorded, p.run(r.polyline, recorded)); "$n +$a -$d"
            }
            out += "  checks on the recorded steps: $checks"
            out += "  audit: ${StepAudit.check(now).summary()}"
            out += "  steps ${recorded.size} recorded, ${now.maneuvers.size} now"
            val left = recorded.map { stepKey(it) }.toMutableList()
            now.maneuvers.forEachIndexed { k, m ->
                val mark = if (left.remove(stepKey(m))) " " else "+"
                out += "  $mark s$k ${m.type} \"${mask.text(m.instruction)}\" ${mask.road(m.road) ?: "-"} ${mask.ref(m.ref) ?: "-"} ${bucket(m.distanceMeters)}"
            }
            recorded.filter { stepKey(it) in left }.forEach { m -> if (left.remove(stepKey(m))) out += "  - ${m.type} \"${mask.text(m.instruction)}\" (recorded, not now)" }

            // The drive: today's engine on this block's inputs.
            val fs = feeds[i]
            stats.inputs += fs.size
            if (!exact) stats.derivedBlocks++
            out += "  drive: ${fs.size} inputs"
            val (said, ended) = replay(now, fs, seg.reason, i, imperial, mode, prev)
            prev = Triple(now, ended, fs.lastOrNull()?.loc)
            val pool = recSpoken.filter { it.first == i && it.second != rerouting }.map { mask.text(it.second) }.toMutableList()
            val recLines = pool.size
            var same = 0
            var lanes = 0
            val recRe = recReroutes.filter { it.first == i }.map { it.second }.toMutableList()
            val recReCount = recRe.size
            var matched = 0
            for (s in said) when (s) {
                is Said.Line -> {
                    val text = mask.text(s.text)
                    val hit = pool.remove(text)
                    if (hit) same++
                    if (LANE.containsMatchIn(s.text)) lanes++
                    out += "    ${s.what} s${s.step} ${bucket(s.aheadM)} \"$text\" ${if (hit) "=" else "+"}"
                }
                is Said.Reroute -> {
                    val near = recRe.minByOrNull { kotlin.math.abs(it - s.t) }?.takeIf { kotlin.math.abs(it - s.t) <= REROUTE_MATCH_MS }
                    if (near != null) { recRe.remove(near); matched++ }
                    out += "    reroute asked at s${s.step}: " + (near?.let { "recorded ${kotlin.math.abs(it - s.t) / 1000} s away" } ?: "none recorded within ${REROUTE_MATCH_MS / 1000} s")
                }
                is Said.Arrived -> out += "    arrived"
            }
            for (t in recRe) out += "    recorded reroute not asked now (at s${said.lastOrNull { it.t <= t }?.step ?: 0})"
            if (i == parsed.segments.lastIndex && said.none { it is Said.Arrived }) out += "    not arrived"
            pool.groupingBy { it }.eachCount().forEach { (text, n) -> out += "    recorded only \"$text\"${if (n > 1) " x$n" else ""}" }
            val recLanes = recSpoken.count { it.first == i && LANE.containsMatchIn(it.second) }
            val recRerouteLines = recSpoken.count { it.first == i && it.second == rerouting }
            val lines = said.count { it is Said.Line }
            out += "  totals: spoken $lines now, $recLines recorded ($recRerouteLines more said $rerouting), $same the same | lane lines $lanes now, $recLanes recorded | reroutes ${said.count { it is Said.Reroute }} now, $recReCount recorded, $matched matched"
            stats.spoken += lines; stats.recorded += recLines; stats.same += same; stats.lanesNow += lanes; stats.lanesRecorded += recLanes
            stats.reroutes += said.count { it is Said.Reroute }; stats.reroutesRecorded += recReCount; stats.reroutesMatched += matched
        }
        return Result(out, stats)
    }

    private val LANE = Regex("\\blanes?\\b", RegexOption.IGNORE_CASE)

    private fun stepKey(m: Maneuver) = "${m.type}|${m.instruction}|${m.road}|${m.ref}"

    /** A length as a band, so a printed summary carries no measured distance. */
    private fun bucket(m: Double): String = when {
        m < 30.0 -> "<30m"
        m < 100.0 -> "<0.1km"
        m < 200.0 -> "<0.2km"
        m < 400.0 -> "<0.4km"
        m < 800.0 -> "<0.8km"
        m < 1600.0 -> "<1.6km"
        m < 3200.0 -> "<3.2km"
        m < 6400.0 -> "<6.4km"
        else -> "far"
    }

    /**
     * What the engine was handed on each block. A file with `N` lines gives them as they were. An
     * older one is read as the replay reads it (NavController): GPS fixes of 50 m or better, steered
     * by the position filter, with the fix's heading only while moving.
     */
    private fun feedsByBlock(parsed: TripLog.Parsed, exact: Boolean): List<List<Feed>> {
        val pts = parsed.points
        if (exact) {
            val t0 = pts.firstOrNull()?.t ?: 0L
            return parsed.segments.indices.map { i ->
                parsed.inputs.filter { it.segment == i }.map { inp ->
                    Feed(inp.latLng, inp.speed, inp.accuracyM, inp.bearing, (pts.getOrNull(inp.afterFix)?.t ?: t0) + inp.msSinceFix)
                }
            }
        }
        val filter = PositionFilter()
        return parsed.segments.indices.map { i ->
            val from = parsed.segments[i].fromPoint.coerceIn(0, pts.size)
            val to = (parsed.segments.getOrNull(i + 1)?.fromPoint ?: pts.size).coerceIn(from, pts.size)
            pts.subList(from, to).mapNotNull { p ->
                val acc = p.accuracyM?.toDouble()
                if (!(p.provider == null || p.provider == "gps") || (acc != null && acc > 50.0)) return@mapNotNull null
                val sp = p.speed
                val wide = (acc ?: 0.0) > Stillness.ACC_TRUST_M
                val course = p.bearing.takeIf { b -> b != 0f && sp > 0.5f && (!wide || sp >= Stillness.SLOW_MPS) }
                val fused = filter.update(
                    p.latLng, p.t / 1000.0, acc, sp.toDouble(), p.speedAccuracy?.toDouble(),
                    if (sp > 0.5f) p.bearing.toDouble() else null, p.bearingAccuracy?.toDouble(), still = p.still == true,
                )
                Feed(fused.position, sp.toDouble(), acc, course?.toDouble(), p.t)
            }
        }
    }

    // ---- The engine ----

    private sealed interface Said {
        val step: Int
        val t: Long
        class Line(override val step: Int, override val t: Long, val what: String, val aheadM: Double, val text: String) : Said
        class Reroute(override val step: Int, override val t: Long) : Said
        class Arrived(override val step: Int, override val t: Long) : Said
    }

    /**
     * [route] driven on [feeds] through [NavEngine.update] with what NavSession passes it: the
     * mode's moving floor, the accuracy-scaled corridor, the course only from a fix that can tell it.
     * A block that starts a drive says the opener first (NavSession.openerFor), or with none, the
     * first step with its distance on the first input that says nothing (openingStepLine). A block a
     * drive started or a reroute gave may say "Continue on" its first road ([NavState.startContinue]).
     * A block a re-check or a faster route swapped in starts from what the block before it ([prev]:
     * its route, its last state and where the car last was) said, as NavSession's swap does
     * ([NavEngine.carrySaid]). Returns the lines and the state the block ended in.
     */
    private fun replay(
        route: Route, feeds: List<Feed>, reason: String?, block: Int, imperial: Boolean, mode: TravelMode,
        prev: Triple<Route, NavState, LatLng?>? = null,
    ): Pair<List<Said>, NavState> {
        val ms = route.maneuvers
        if (ms.isEmpty()) return emptyList<Said>() to NavState()
        val manAlong = NavEngine.placeSteps(route, NavEngine.cumulative(route.polyline))
        val drive = mode == TravelMode.DRIVE
        // NavSession.start runs for a drive's start and its resume; a start planned again says the opener when the new route lands.
        val starts = reason == "start" || reason == "resume" || reason == "start-replan" || (block == 0 && reason == null)
        var st = NavState(
            distanceToNextManeuver = ms.first().distanceMeters,
            remainingDistance = route.distanceMeters,
            remainingDuration = route.durationInTrafficSeconds ?: route.durationSeconds,
            startContinue = starts || reason == "reroute",
        )
        val car = prev?.third ?: feeds.firstOrNull()?.loc
        if (prev != null && car != null && (reason == "heal" || reason == "stand-in" || reason == "faster")) {
            st = NavEngine.carrySaid(prev.first, prev.second, route, car, st)
        }
        val said = ArrayList<Said>()
        var openPending = false
        if (starts) {
            val opener = session.openerFor(route, imperial)
            if (opener != null) said += Said.Line(0, feeds.firstOrNull()?.t ?: 0L, "opener", ms.first().distanceMeters, opener)
            else openPending = drive
        }
        val movingFloor = when (mode) { TravelMode.WALK -> 0.6; TravelMode.BICYCLE -> 1.0; else -> 2.0 }
        val headingMin = when (mode) { TravelMode.WALK -> 0.6; TravelMode.BICYCLE -> 1.0; else -> NavEngine.HEADING_MIN_MPS }
        for (f in feeds) {
            val idx = st.stepIndex.coerceIn(0, ms.lastIndex)
            val offRoute = NavEngine.offRouteCorridor(mode, f.acc)
            val farOff = NavEngine.farOffDistance(mode, offRoute)
            val course = f.bearing.takeIf { f.acc == null || f.acc <= NavEngine.HEADING_MAX_ACC_M }
            val (engineNext, engineEvents) = NavEngine.update(
                route, st, f.loc, imperial, f.speed, movingFloor, offRoute, farOff, course, null, headingMin,
                trackRide = false, cornerQuiet = drive,
            )
            var next = engineNext
            var events: List<NavEvent> = engineEvents
            if (openPending) {
                openPending = false
                if (engineEvents.none { it is NavEvent.Speak }) {
                    NavEngine.openingStepLine(route, next.traveledM, f.speed ?: 0.0, imperial)?.let { (line, k) ->
                        events = listOf(NavEvent.Speak(line)) + engineEvents
                        next = if (k == next.stepIndex) next.copy(spoken = next.spoken + 0) else next.copy(chainedStep = k, chainedBands = setOf(0))
                    }
                }
            }
            for (ev in events) when (ev) {
                is NavEvent.Speak -> said += Said.Line(idx, f.t, if (ev.interrupt) "at" else "say", (manAlong[idx] - next.traveledM).coerceAtLeast(0.0), ev.text)
                NavEvent.RerouteNeeded -> said += Said.Reroute(idx, f.t)
                NavEvent.Arrived -> said += Said.Arrived(idx, f.t)
                else -> Unit
            }
            st = next
            if (next.arrived) break
        }
        return said to st
    }

    // NavSession for its opener only: no fetch, no voice, never started.
    private object NoPrefs : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
        override fun getString(key: String?, defValue: String?) = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String?, defValue: Int) = defValue
        override fun getLong(key: String?, defValue: Long) = defValue
        override fun getFloat(key: String?, defValue: Float) = defValue
        override fun getBoolean(key: String?, defValue: Boolean) = defValue
        override fun contains(key: String?) = false
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private val session: NavSession by lazy {
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, _ ->
            throw AssertionError("a replay fetches nothing (${m.name})")
        } as MapDataSource
        NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = true }
    }

    // ---- Baseline ----

    /** The lines of [b] that are not in [a] ("+ ") and the other way ("- "), in order, each run
     *  of changes under the block it is in ("@ "). */
    fun diff(a: List<String>, b: List<String>): List<String> {
        val n = a.size; val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        val out = ArrayList<String>()
        var i = 0; var j = 0
        var header = ""; var shown = ""
        fun emit(line: String) {
            if (header != shown) { out += "@ $header"; shown = header }
            out += line
        }
        while (i < n || j < m) {
            when {
                i < n && j < m && a[i] == b[j] -> { if (a[i].startsWith("block ")) header = a[i]; i++; j++ }
                i < n && (j >= m || dp[i + 1][j] >= dp[i][j + 1]) -> { if (a[i].startsWith("block ")) header = a[i]; emit("- " + a[i]); i++ }
                else -> { if (b[j].startsWith("block ")) header = b[j]; emit("+ " + b[j]); j++ }
            }
        }
        return out
    }
}
