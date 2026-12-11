package app.vela.core.data.naming

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.RouteEngine
import app.vela.core.data.google.GoogleMapsDataSource
import app.vela.core.data.google.GoogleSession
import app.vela.core.diag.DiagLog
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.location.DemoTrace
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import app.vela.core.nav.ExitLabel
import app.vela.core.nav.NavEngine
import app.vela.core.nav.NavReplay
import app.vela.core.nav.ShieldType
import app.vela.core.nav.StepAudit
import app.vela.core.nav.TurnCard
import app.vela.core.nav.parseRouteRef
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * GUIDANCE OUTSIDE THE US, end to end. Every captured line outside the US (the `.txt` lines in
 * `google_lines` and `google_lines/world`, see `WorldLinesTest`) goes through the app's own route building,
 * `GoogleMapsDataSource.directions`, with Google's reply rebuilt from the capture (the line, its
 * time, and every step's words and point from `google.steps`, so `exitSigns`, `stepNames` and
 * `stepPoints` read what the app read) and the open router, the matcher and the map tiles asked
 * live: turn bans, the hybrid's stretches, the stitch, `StepFit`, the parking-lot wording. Then
 * `StepAudit`, the turn card's shields, and a simulated drive (`DemoTrace` speeds, `NavReplay` with
 * the drive's quiet corners) in English and in the country's own language where Vela has a
 * `NavStrings` table, printing every line the voice says, as written and as spoken.
 *
 * Each route is checked against the country's rules (SPEC 4.6, Guidance; 9.1) and its steps against
 * Google's own (`google.steps`). On demand only; the answers of the open services are kept in
 * `-DvelaWorldCache=<folder>` (default `core/build/vela-world-cache`) so a second run is the same:
 *
 *   ./gradlew :core:testDebugUnitTest --tests '*WorldDrivesTest' -DvelaWorld=1 --rerun-tasks
 *
 * `-DvelaWorldOnly=dublin-1,tokyo-2` runs only those lines. The report is written to
 * `core/build/world-drives.txt` as well. A rule a route breaks fails the test.
 */
class WorldDrivesTest {
    /** How a country drives and speaks: [leftHand] traffic, [imperial] units on its signs, and the
     *  language of the `NavStrings` table its drivers would pick (null: English only). */
    private data class Country(val code: String, val leftHand: Boolean, val imperial: Boolean, val lang: String?)

    private val gb = Country("GB", leftHand = true, imperial = true, lang = null)
    private val countries = mapOf(
        "london" to gb, "mk" to gb, "m25" to gb, "birmingham" to gb,
        "dublin" to Country("IE", true, false, null),
        "sydney" to Country("AU", true, false, null),
        "auckland" to Country("NZ", true, false, null),
        "mumbai" to Country("IN", true, false, null),
        "johannesburg" to Country("ZA", true, false, null),
        "tokyo" to Country("JP", true, false, "ja"),
        "paris" to Country("FR", false, false, "fr"), "lyon" to Country("FR", false, false, "fr"),
        "prague" to Country("CZ", false, false, null),
        "telaviv" to Country("IL", false, false, "he"),
        "berlin" to Country("DE", false, false, "de"), "munich" to Country("DE", false, false, "de"),
        "amsterdam" to Country("NL", false, false, "nl"),
        "madrid" to Country("ES", false, false, "es"),
        "rome" to Country("IT", false, false, "it"),
        "toronto" to Country("CA", false, false, null),
        "mexico" to Country("MX", false, false, "es"),
        "saopaulo" to Country("BR", false, false, "pt-BR"),
        "stockholm" to Country("SE", false, false, "sv"),
        "warsaw" to Country("PL", false, false, "pl"),
        "riyadh" to Country("SA", false, false, null),
        "seoul" to Country("KR", false, false, null),
    )

    /** Trips Google gives no driving route for (South Korea): the app drives the open router's. */
    private val openOnly = listOf(Triple("seoul-1", LatLng(37.5600, 126.8000), LatLng(37.4979, 127.0276)))

    /** One of Google's steps from `google.steps`: its point, its words with the names in braces. */
    private class GStep(val at: LatLng, val braced: String, val rampLeft: Boolean?) {
        val text: String = braced.replace("{", "").replace("}", "")
        val names: List<String> = NAME.findAll(braced).map { it.groupValues[1] }.toList()
        val left: Boolean? = names.firstOrNull { it == "left" || it == "right" }?.let { it == "left" }
        val ringExit: Int? = RING.find(braced)?.groupValues?.get(1)?.toInt()
        val junction: String? = JUNCTION.find(braced)?.groupValues?.get(1)
        val exitNumber: String? = junction ?: EXIT_NUMBER.find(braced)?.groupValues?.get(1)?.takeIf { it.any(Char::isDigit) }
        val parkingLot = "parking lot" in text.lowercase()
        val exit = ringExit == null && !parkingLot && (junction != null || EXIT_WORD.containsMatchIn(text))
        val uturn = "U-turn" in text
        val keep = KEEP.containsMatchIn(text)
        val turn = !exit && ringExit == null && !keep && left != null && TURN.containsMatchIn(text)
        val onto: String? = ONTO.find(braced)?.groupValues?.get(1)

        companion object {
            val NAME = Regex("""\{([^}]*)\}""")
            val RING = Regex("""take the \{(\d+)(?:st|nd|rd|th)\} exit""")
            val JUNCTION = Regex("""^At junction \{([^}]+)\}""")
            val EXIT_NUMBER = Regex("""\bexit \{([^}]+)\}""", RegexOption.IGNORE_CASE)
            val EXIT_WORD = Regex("""\bexit\b""", RegexOption.IGNORE_CASE)
            val KEEP = Regex("""\bkeep\b""", RegexOption.IGNORE_CASE)
            val TURN = Regex("""\b(turn|turns|slight)\b""", RegexOption.IGNORE_CASE)
            val ONTO = Regex("""(?:onto|stay on) (?:the )?\{([^}]+)\}""")
        }
    }

    private class Google(val meters: Double?, val seconds: Double?, val tolled: Boolean, val steps: List<GStep>)

    private fun googleSteps(dir: File): Map<String, Google> {
        val f = File(dir, "google.steps").takeIf { it.exists() } ?: return emptyMap()
        val rows = f.readLines().filter { it.isNotBlank() }.map { it.split('|', limit = 4) }
        return rows.groupBy { it[0] }.mapValues { (_, rs) ->
            val meta = rs.firstOrNull { it[1] == "meta" }
            Google(
                meta?.getOrNull(2)?.toDoubleOrNull(), meta?.getOrNull(3)?.toDoubleOrNull(), meta?.getOrNull(4) == "1",
                rs.filter { it[1] != "meta" }.map { r ->
                    val (la, lo) = r[1].split(',').map { it.toDouble() }
                    GStep(LatLng(la, lo), r[3], when (r[2]) { "L" -> true; "R" -> false; else -> null })
                },
            )
        }
    }

    /** Google's reply for [line], in the shape `DirectionsParser` reads (SPEC 3.4): the summary,
     *  the line as E7 deltas, and each step with its point (`[7][2]`), its words as parts with the
     *  names flagged (`[14]`) and its ramp icon beside it. */
    private fun googleReply(line: List<LatLng>, g: Google?): String {
        fun q(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()
        fun arr(size: Int, vararg at: Pair<Int, String>): String {
            val m = at.toMap()
            return (0 until size).joinToString(",", "[", "]") { m[it] ?: "null" }
        }
        var la = 0L; var ln = 0L
        val dLat = line.map { p -> val v = Math.round(p.lat * 1e7); (v - la).also { la = v } }
        val dLng = line.map { p -> val v = Math.round(p.lng * 1e7); (v - ln).also { ln = v } }
        val geometry = "[[${dLat.joinToString(",")}],[${dLng.joinToString(",")}]]"
        val len = app.vela.core.nav.RouteProjection.cumulative(line).last()
        val meters = g?.meters ?: len
        val seconds = g?.seconds ?: (len / 13.0)
        val advisories = if (g?.tolled == true) "[[null,[${q("https://maps.gstatic.com/tactile/directions/advisory/svg/toll2.svg")}]]]" else "null"
        val summary = arr(11, 2 to "[${meters.toInt()}]", 3 to "[${seconds.toInt()}]", 9 to advisories)
        val steps = g?.steps.orEmpty().joinToString(",", "[", "]") { s ->
            val parts = Regex("""\{[^}]*\}|[^{]+""").findAll(s.braced).joinToString(",", "[", "]") { m ->
                if (m.value.startsWith("{")) "[0,[${q(m.value.drop(1).dropLast(1))},1]]" else "[0,[${q(m.value)}]]"
            }
            val step = arr(15, 7 to "[null,null,[null,null,${s.at.lat},${s.at.lng}]]", 14 to parts)
            val icon = s.rampLeft?.let { if (it) "dir-tt-ramp-left" else "dir-tt-ramp-right" }
            if (icon != null) "[$step,[${q("https://maps.gstatic.com/$icon.png")}]]" else "[$step]"
        }
        val route = arr(8, 0 to summary, 5 to steps)
        return "[" + arr(8, 1 to "[$route]", 7 to "[$geometry]") + "]"
    }

    private fun context(dir: File): Context {
        @Suppress("UNCHECKED_CAST")
        val prefs = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)) { proxy, m, args ->
            when (m.name) {
                "edit", "putBoolean", "putString", "putInt", "putLong", "putFloat", "putStringSet", "remove", "clear" -> proxy
                "commit", "equals", "contains" -> false
                "getBoolean", "getString", "getInt", "getLong", "getFloat", "getStringSet" -> args?.getOrNull(1)
                "getAll" -> emptyMap<String, Any>()
                "hashCode" -> 0
                else -> null
            }
        } as SharedPreferences
        return object : ContextWrapper(null) {
            override fun getFilesDir() = dir
            override fun getCacheDir() = dir
            override fun getSharedPreferences(name: String?, mode: Int) = prefs
        }
    }

    private val noEngine = object : RouteEngine {
        override fun isReady(mode: TravelMode) = false
        override fun route(origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, departBearingDeg: Double?, maxMs: Long?) = emptyList<Route>()
    }

    private fun sha(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private val exitLike = setOf(ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT, ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT)
    private val hardTurns = setOf(ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT)
    private val anyTurn = hardTurns + setOf(ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT)
    private fun leftOf(t: ManeuverType): Boolean? = when {
        t.name.endsWith("LEFT") -> true
        t.name.endsWith("RIGHT") -> false
        else -> null
    }
    /** A street name for comparing ours with Google's: lowercase words, short forms written out. */
    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        .split(' ').joinToString(" ") { SHORT[it] ?: it }
    private val SHORT = mapOf(
        "st" to "street", "rd" to "road", "ave" to "avenue", "av" to "avenida", "dr" to "drive", "brg" to "bridge",
        "ln" to "lane", "pl" to "place", "wy" to "way", "blvd" to "boulevard", "hwy" to "highway", "c" to "calle",
        "p" to "paseo", "cto" to "circuito", "pte" to "ponte", "pont" to "pont",
    )
    /** Whether two street names are one: a long word in common, or the same with the spaces out. */
    private fun sameStreet(a: String, b: String): Boolean {
        val x = norm(a); val y = norm(b)
        return x.replace(" ", "") == y.replace(" ", "") || x.split(' ').any { w -> w.length > 3 && w in y.split(' ') }
    }

    @Test fun worldDrives() = runBlocking {
        assumeTrue("set -DvelaWorld=1", System.getProperty("velaWorld") != null)
        val only = System.getProperty("velaWorldOnly")?.split(',')?.map { it.trim() }?.toSet()
        val cache = File(System.getProperty("velaWorldCache") ?: "build/vela-world-cache").apply { mkdirs() }
        val root = File(javaClass.getResource("/google_lines")!!.toURI())
        val world = File(root, "world")
        val gsteps = googleSteps(world)
        val lines = (root.listFiles()!!.toList() + world.listFiles()!!.toList())
            .filter { it.name.endsWith(".txt") && countries.containsKey(it.name.substringBefore('-')) }
            .filter { only == null || it.name.removeSuffix(".txt") in only }
            .sortedBy { it.name }
        val out = StringBuilder()
        fun say(s: String) { println(s); out.append(s).append('\n') }

        var googleNow: String? = null
        val failed = java.util.Collections.synchronizedSet(HashSet<String>())
        val gate = Any()
        var lastAsk = 0L
        fun reply(r: Request, code: Int, body: ByteArray = ByteArray(0)) =
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()
        val http = OkHttpClient.Builder().callTimeout(40, TimeUnit.SECONDS).addInterceptor { chain ->
            val r = chain.request()
            if ("google" in r.url.host) {
                val g = googleNow
                return@addInterceptor if (r.url.encodedPath == "/maps/preview/directions" && g != null) reply(r, 200, g.toByteArray()) else reply(r, 503)
            }
            val body = r.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            val key = sha("${r.method} ${r.url}\n$body")
            val f = File(cache, key)
            if (f.exists()) return@addInterceptor reply(r, 200, f.readBytes())
            // A request that failed in this run fails again at once, and the public servers are
            // asked one request at a time, a second apart: the FOSSGIS servers refuse a client
            // that asks faster.
            if (key in failed) return@addInterceptor reply(r, 503)
            val resp = synchronized(gate) {
                val wait = lastAsk + 1_000L - System.currentTimeMillis()
                if (wait > 0) Thread.sleep(wait)
                lastAsk = System.currentTimeMillis()
                runCatching { chain.proceed(r) }.onFailure { failed += key }.getOrThrow()
            }
            if (resp.code != 200) { failed += key; return@addInterceptor resp }
            val bytes = resp.body!!.bytes()
            f.writeBytes(bytes)
            resp.newBuilder().body(bytes.toResponseBody(resp.body?.contentType())).build()
        }.build()
        val tilesBefore = RoadNameTiles.fetch
        val template by lazy {
            val tj = http.newCall(Request.Builder().url("https://tiles.openfreemap.org/planet").header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()).execute().use { it.body!!.string() }
            Regex("\"tiles\"\\s*:\\s*\\[\\s*\"([^\"]+)\"").find(tj)!!.groupValues[1]
        }
        RoadNameTiles.clearCache()
        RoadNameTiles.fetch = { z, x, y ->
            runCatching {
                http.newCall(Request.Builder().url(template.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build())
                    .execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
            }.getOrNull()
        }
        val dir = kotlin.io.path.createTempDirectory("vela-world").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)

        val breaks = ArrayList<String>()
        val mismatches = ArrayList<String>()
        val known = ArrayList<String>()
        val tally = HashMap<String, Int>()
        fun count(k: String) { tally[k] = (tally[k] ?: 0) + 1 }

        suspend fun build(from: LatLng, to: LatLng, lang: String): Route? {
            NavStringsRegistry.setLocale(Locale.forLanguageTag(lang))
            val routes = runCatching {
                source.directions(from, to, TravelMode.DRIVE, emptyList(), avoidTolls = false, avoidHighways = false, avoidFerries = false,
                    urgent = false, departBearingDeg = null, budgetMs = null, behind = emptyList(), turnRound = null)
            }.onFailure { say("WORLD   directions failed: ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()
            return routes?.firstOrNull()?.let { NavEngine.withArrivalSide(it, to) }
        }

        data class Job(val tag: String, val line: List<LatLng>?, val from: LatLng, val to: LatLng, val google: Google?)
        val jobs = lines.map { f ->
            val tag = f.name.removeSuffix(".txt")
            val line = app.vela.core.data.google.PolylineCodec.decode(f.readText().trim())
            Job(tag, line, line.first(), line.last(), gsteps[tag].takeIf { f.parentFile == world })
        } + openOnly.filter { only == null || it.first in only }.map { (tag, a, b) -> Job(tag, null, a, b, null) }

        app.vela.core.data.ValhallaRouter.onMatchFail = { why -> say("WORLD   match refused: ${why.take(160)}") }
        try {
            for (job in jobs) {
                val tag = job.tag
                val c = countries.getValue(tag.substringBefore('-'))
                // The phone's region is the country's, as on a phone bought there.
                app.vela.core.nav.RegionRules.phone = c.code
                googleNow = job.line?.let { googleReply(it, job.google) }
                val langs = listOfNotNull("en", c.lang).distinct()
                for (lang in langs) {
                    val route = build(job.from, job.to, lang) ?: run { say("WORLD $tag $lang: NO ROUTE"); null } ?: continue
                    val nav = NavStringsRegistry.current()
                    val en = lang == "en"
                    val imperial = c.imperial
                    val cum = app.vela.core.nav.RouteProjection.cumulative(route.polyline)
                    val placed = NavEngine.placeSteps(route, cum)
                    say("WORLD $tag $lang ${c.code}${if (c.leftHand) " left-hand" else ""}: ${(cum.last() / 1000).toInt()} km, ${route.source}, ${route.maneuvers.size} steps | ${route.made}")
                    // Google's Latin names for the streets the map names in another script (GoogleLatinNames).
                    if (en) route.roadNamesLatin.forEach { (local, latin) -> say("WORLD   LATIN $local -> $latin") }
                    if (en) {
                        val audit = StepAudit.check(route)
                        say("WORLD   ${audit.summary()}")
                        audit.findings.forEach { say("WORLD   AUDIT ${it.atM.toInt()} m ${it.what}") }
                    }
                    route.maneuvers.forEachIndexed { i, m ->
                        val signs = TurnCard.roadSigns(m.instruction, m.shieldRef)
                        val shields = signs.filter { !it.isExit }.joinToString(" ") { "[${it.label}:${parseRouteRef(it.label).type.name.take(3)}]" }
                        val ring = m.roundabout?.let { " ring=${if (it.clockwise) "cw" else "ccw"}" }.orEmpty() + (m.roundaboutExit?.let { " exit#$it" } ?: "")
                        say("WORLD   STEP ${placed[i].toInt()} ${m.type}$ring lanes=${m.lanes.joinToString("") { if (it.valid) "X" else "." }} $shields | ${m.instruction}")
                        // Shields: no US shape outside the US; a provincial shape in Canada only.
                        if (en) signs.filter { !it.isExit }.forEach { s ->
                            val t = parseRouteRef(s.label).type
                            val ok = t == ShieldType.GENERIC || (c.code == "CA" && t == ShieldType.STATE)
                            if (!ok) known += "$tag: shield ${s.label} drawn as a US ${t.name.lowercase()} shield (${m.instruction})"
                        }
                        // Roundabouts on left-hand roads go round clockwise, and right-hand ones the other way.
                        m.roundabout?.let { g ->
                            count("roundabout glyphs")
                            if (g.clockwise != c.leftHand) breaks += "$tag $lang: roundabout drawn ${if (g.clockwise) "clockwise" else "counterclockwise"} on ${if (c.leftHand) "left" else "right"}-hand roads | ${m.instruction}"
                        }
                        if ((m.type == ManeuverType.ROUNDABOUT) && m.roundabout == null && en) known += "$tag: roundabout with no geometry (the glyph and the car's icon take no direction) | ${m.instruction}"
                        if (m.type == ManeuverType.UTURN && c.leftHand && en) known += "$tag: U-turn drawn turning left on a left-hand road | ${m.instruction}"
                    }

                    // The drive.
                    val trace = DemoTrace.fromRoute(route)
                    val rep = NavReplay.analyze(route, trace.map { LatLng(it.lat, it.lng) }, imperial = imperial,
                        speeds = trace.map { it.speed.toDouble() }, bearings = trace.map { it.bearing.toDouble() }, cornerQuiet = true)
                    val spoken = rep.cards.flatMap { cd -> cd.spoke.map { cd to it } }
                    say("WORLD   drive: ${trace.size} s, ${spoken.size} lines, ${rep.suspects.size} suspect steps")
                    rep.suspects.forEach { say("WORLD   SUSPECT [${it.index}] ${it.type} \"${it.instruction}\" ${it.flags.joinToString("; ")}") }
                    for ((cd, text) in spoken) {
                        val voice = nav.expandForSpeech(text)
                        say("WORLD   SAY ${cd.alongM.toInt()} \"$text\"${if (voice != text) " -> \"$voice\"" else ""}")
                        if (en) {
                            val v = voice.lowercase()
                            // No Interstate wording outside the US.
                            if (Regex("""\beye\b|\binterstate\b""").containsMatchIn(v)) breaks += "$tag: US Interstate wording outside the US: \"$voice\""
                            if ("state route" in v && c.code != "CA") known += "$tag: \"State Route\" for a route outside the US: \"$text\" -> \"$voice\""
                            if ("state route" in v && c.code == "CA") known += "$tag: \"State Route\" for an Ontario highway, where drivers say Highway: \"$text\" -> \"$voice\""
                            // Units: the country's own.
                            val imperialWords = Regex("""\b(mile|miles|feet|foot)\b""").containsMatchIn(v)
                            val metricWords = Regex("""\b(meters|kilometers|kilometer|meter)\b""").containsMatchIn(v)
                            if (!imperial && imperialWords) breaks += "$tag: imperial distance in a metric country: \"$voice\""
                            if (imperial && metricWords) breaks += "$tag: metric distance in a country that signs miles: \"$voice\""
                            if (imperial && Regex("""\bin [\d,]+ feet\b""").containsMatchIn(v)) breaks += "$tag: feet on a UK phone, where Vela says yards: \"$voice\""
                            // The two-mile exit line said in km.
                            if (!imperial && Regex("""^in 3 kilometers\b""").containsMatchIn(v)) count("early exit lines in km")
                            if (Regex("""^in 2 miles\b""").containsMatchIn(v)) count("early exit lines in miles")
                            if (Regex("""\bexit [0-9]|\bthe [0-9]+[a-z]? exit\b""").containsMatchIn(v) && c.code == "GB") breaks += "$tag: a numbered exit on a UK phone, where Vela says junction: \"$voice\""
                        }
                    }

                    // Against Google's own steps.
                    val g = job.google
                    if (en && g != null && job.line != null) {
                        val gc = cum
                        var from = 0.0
                        var matched = 0
                        val used = HashSet<Int>()
                        for (s in g.steps) {
                            val along = NavEngine.projectAlong(route.polyline, gc, s.at, 0.0, gc.last(), anchorM = from).let { (a, off) -> if (off > 60.0) null else a } ?: continue
                            from = along
                            fun near(types: Set<ManeuverType>?, back: Double, ahead: Double, pick: (Maneuver) -> Boolean = { true }) =
                                route.maneuvers.indices.filter { i -> (types == null || route.maneuvers[i].type in types) && placed[i] in (along - back)..(along + ahead) && pick(route.maneuvers[i]) }
                                    .minByOrNull { Math.abs(placed[it] - along) }
                            val what = when {
                                s.parkingLot -> null
                                s.ringExit != null -> "roundabout"
                                s.exit -> "exit"
                                s.uturn -> "uturn"
                                s.keep -> "keep"
                                s.turn -> "turn"
                                else -> null
                            } ?: continue
                            if (along < 30.0 || along > gc.last() - 30.0) continue
                            count("google $what steps")
                            when (what) {
                                "roundabout" -> {
                                    val i = near(setOf(ManeuverType.ROUNDABOUT, ManeuverType.EXIT_ROUNDABOUT), 80.0, 120.0)
                                    if (i == null) { mismatches += "B $tag ${along.toInt()} m: Google \"${s.text}\", Vela says nothing for that roundabout"; continue }
                                    matched++; used += i
                                    val m = route.maneuvers[i]
                                    if (m.roundaboutExit != null && m.roundaboutExit != s.ringExit) mismatches += "A $tag ${along.toInt()} m: roundabout exit ${m.roundaboutExit} where Google counts ${s.ringExit}: Vela \"${m.instruction}\" | Google \"${s.text}\""
                                    if (m.roundaboutExit == null) mismatches += "C $tag ${along.toInt()} m: roundabout without an exit number: Vela \"${m.instruction}\" | Google \"${s.text}\""
                                }
                                "exit" -> {
                                    val i = near(exitLike + setOf(ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT, ManeuverType.MERGE), 200.0, 450.0)
                                    if (i == null) { mismatches += "B $tag ${along.toInt()} m: Google \"${s.text}\", Vela has no exit there"; continue }
                                    matched++; used += i
                                    val m = route.maneuvers[i]
                                    val ours = ExitLabel.of(m.instruction)
                                    if (s.exitNumber != null && s.exitNumber.any(Char::isDigit) && ours == null) mismatches += "C $tag ${along.toInt()} m: exit ${s.exitNumber} said without its number: Vela \"${m.instruction}\" | Google \"${s.text}\""
                                    if (s.exitNumber != null && ours != null && !ours.equals(s.exitNumber, true)) mismatches += "B $tag ${along.toInt()} m: exit $ours where Google says ${s.exitNumber}: Vela \"${m.instruction}\" | Google \"${s.text}\""
                                    if (s.junction != null) mismatches += "D $tag ${along.toInt()} m: Google says junction ${s.junction}: Vela \"${m.instruction}\" | Google \"${s.text}\""
                                    val side = s.rampLeft ?: s.left
                                    if (side != null && leftOf(m.type) != null && leftOf(m.type) != side) mismatches += "B $tag ${along.toInt()} m: exit to the ${if (leftOf(m.type) == true) "left" else "right"} where Google's is to the ${if (side) "left" else "right"}: Vela \"${m.instruction}\" | Google \"${s.text}\""
                                }
                                "turn", "uturn" -> {
                                    val types = if (what == "uturn") setOf(ManeuverType.UTURN) else anyTurn + ManeuverType.UTURN
                                    val i = near(types, 60.0, 60.0)
                                    if (i == null) {
                                        val any = near(null, 60.0, 60.0) { it.type != ManeuverType.CONTINUE && it.type != ManeuverType.STRAIGHT }
                                        if (any == null) mismatches += "B $tag ${along.toInt()} m: Google \"${s.text}\", Vela says nothing there"
                                        else { matched++; used += any; if (route.maneuvers[any].type !in setOf(ManeuverType.MERGE)) mismatches += "E $tag ${along.toInt()} m: Google \"${s.text}\", Vela \"${route.maneuvers[any].instruction}\"" }
                                        continue
                                    }
                                    matched++; used += i
                                    val m = route.maneuvers[i]
                                    if (what == "turn" && s.left != null && leftOf(m.type) != null && leftOf(m.type) != s.left && m.type in hardTurns)
                                        mismatches += "A $tag ${along.toInt()} m: turn ${if (leftOf(m.type) == true) "left" else "right"} where Google turns ${if (s.left) "left" else "right"}: Vela \"${m.instruction}\" | Google \"${s.text}\""
                                    val gRoad = s.onto
                                    // As an English reader sees it: a street in another script by its Latin name.
                                    val ours = m.road?.let { app.vela.core.voice.SpokenScript.forDisplay(it, "en", route.roadNamesLatin) }
                                    if (gRoad != null && ours != null && !sameStreet(gRoad, ours) && !sameStreet(gRoad, m.ref.orEmpty()))
                                        mismatches += "F $tag ${along.toInt()} m: street \"$ours\" where Google says \"$gRoad\""
                                }
                                "keep" -> {
                                    val i = near(exitLike + anyTurn + setOf(ManeuverType.MERGE), 150.0, 300.0)
                                    if (i == null) mismatches += "E $tag ${along.toInt()} m: Google \"${s.text}\", Vela says nothing there" else { matched++; used += i }
                                }
                            }
                        }
                        // Turns Vela says where Google has no step.
                        route.maneuvers.forEachIndexed { i, m ->
                            if (i in used || m.type !in hardTurns + ManeuverType.UTURN + ManeuverType.ROUNDABOUT) return@forEachIndexed
                            if (placed[i] < 40.0 || placed[i] > gc.last() - 40.0) return@forEachIndexed
                            val gNear = g.steps.any { s -> s.at.distanceTo(m.location) <= 80.0 }
                            if (!gNear) mismatches += "E $tag ${placed[i].toInt()} m: Vela \"${m.instruction}\" where Google has no step"
                        }
                        say("WORLD   google: ${g.steps.size} steps, $matched matched")
                    }
                }
            }
        } finally {
            app.vela.core.data.ValhallaRouter.onMatchFail = null
            app.vela.core.nav.RegionRules.phone = null
            NavStringsRegistry.setLocale(Locale.ENGLISH)
            RoadNameTiles.fetch = tilesBefore
            RoadNameTiles.clearCache()
        }
        say("WORLD TALLY " + tally.toSortedMap().entries.joinToString("; ") { "${it.key} ${it.value}" })
        say("WORLD MISMATCHES with Google (A: wrong instruction, B: a step missing or misplaced, C: number missing, D: wording, E: extra or other kind, F: street name)")
        mismatches.sorted().forEach { say("WORLD MISMATCH $it") }
        known.distinct().forEach { say("WORLD KNOWN $it") }
        breaks.distinct().forEach { say("WORLD BREAK $it") }
        File("build/world-drives.txt").writeText(out.toString())
        assertTrue("rules broken:\n" + breaks.distinct().joinToString("\n"), breaks.isEmpty())
    }
}
