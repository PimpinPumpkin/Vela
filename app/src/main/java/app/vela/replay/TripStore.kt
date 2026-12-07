package app.vela.replay

import android.content.Context
import android.location.Location
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.replay.TripLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** One recorded GPS fix along a trip. */
data class TripFix(val lat: Double, val lng: Double, val t: Long, val bearing: Float, val speed: Float)

/** Header for a saved trip — enough to list + replay it. */
data class TripMeta(
    val id: String,
    val label: String,
    val startedAt: Long,
    val fixCount: Int,
    val dest: LatLng?,
    /** Meters covered by the recorded fixes, and the time between the first and last one. */
    val distanceM: Double = 0.0,
    val durationMs: Long = 0L,
)

/**
 * Records navigation trips (the GPS trace + destination) to on-device files, so a
 * drive can be **replayed** later for testing turn-by-turn without driving it again.
 * On from the first-run card for new installs, off by default before it (the "save my trips"
 * switch); strictly local, never uploaded. Old drives can clear themselves ([pruneExpired]).
 *
 * Plain CSV (no JSON dep in `:app`): line 1 = `META,<label>,<startedAt>,<destLat>,<destLng>,
 * <versionCode>`, then one `lat,lng,t,bearing,speed,offRoute,accuracy` per fix. FLIGHT-RECORDER
 * lines (2026-07-16, all appended formats - every parser reads by index/prefix and skips what it
 * doesn't know, so old files and old parsers stay compatible): `S,<epochMs>,<text>` = a line the
 * voice actually SPOKE (the voice-vs-card questions answer themselves); `J,<epochMs>,<frames>,
 * <janky>,<worstMs>` = a 30 s UI-thread frame-pacing sample while navigating (Choreographer
 * cadence - catches UI/vsync stalls, though the GL map thread renders separately); `B,<epochMs>,
 * <pct>` = battery level every ~2 min (drain per drive becomes measurable).
 *
 * Optionally the navigated **route** is saved too (right after META), so a replay drives the
 * *same* blue line the user actually saw — not a fresh re-route — and an offline analysis can
 * regenerate exactly what the cards/voice said at each fix and diff it against the route's real
 * maneuver positions. Those lines are `RP,<encoded-polyline>`, `RD,<distM>,<durS>,<trafficS?>`,
 * and one `M,<type>,<lat>,<lng>,<distM>,<instruction>` per maneuver; [load] skips them (their
 * first field never parses as a latitude).
 */
@Singleton
class TripStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val dir: File get() = File(context.filesDir, "trips").apply { mkdirs() }

    @Volatile private var active: File? = null
    private val lock = Any()
    // The route the active trip's last block holds, as brought up to date ([updateRoute]).
    private var written: Route? = null

    /** Begin a trip; returns its id (or null if one's already recording). */
    fun startTrip(label: String, dest: LatLng?, startedAt: Long): String? = synchronized(lock) {
        if (active != null) return null
        val id = "trip_$startedAt"
        val f = File(dir, "$id.csv")
        val safe = label.replace(',', ' ').replace('\n', ' ').take(80).ifBlank { "Trip" }
        runCatching {
            // versionCode LAST: TripLog.parse reads META by index, so appending keeps old files
            // and old parsers compatible - and an audit can now say which build recorded a trip.
            f.writeText("META,$safe,$startedAt,${dest?.lat ?: ""},${dest?.lng ?: ""},${app.vela.BuildConfig.VERSION_CODE}\n")
            active = f
            written = null
            app.vela.diag.NavTrace.attachTrip(context, id, startedAt)
        }
        return id
    }

    /** The recording trip's id, or null. */
    val activeId: String? get() = active?.nameWithoutExtension

    /** Record again into the trip [id] a killed process left behind, so a resumed drive stays
     *  one trip. False when one is already recording or the file is gone (pruned, deleted). */
    fun resumeTrip(id: String): Boolean = synchronized(lock) {
        if (active != null) return false
        val f = File(dir, "$id.csv")
        if (!f.isFile) return false
        active = f
        lastFixWallMs = 0L
        written = null
        readMeta(f)?.let { app.vela.diag.NavTrace.attachTrip(context, id, it.startedAt) }
        true
    }

    /** Append a fix to the active trip (no-op if none is recording). */
    fun record(loc: Location, offRoute: Boolean = false, offRouteHits: Int = 0, still: Boolean = false) = synchronized(lock) {
        val f = active ?: return
        runCatching {
            // offRoute + accuracy LAST (appended columns, 2026-07-16): the parser reads fixes by
            // index, so old files and old parsers stay compatible. offRoute = which fixes the
            // engine considered off-route; accuracy = what the accuracy-scaled corridor actually
            // saw (an off-route audit is unreconstructable without it).
            // provider + offRouteHits LAST (appended columns, 2026-09-13): which provider the fix
            // came from (a network fix that slipped in explains a teleport) and how far the
            // engine's off-route debounce had counted (a reroute about to fire shows as 1, 2, 3).
            // Speed accuracy, course accuracy and the at-rest flag LAST (2026-11-17): what the
            // position filter took from this fix, so a replay can run the filter as the drive did.
            // The satellites' signal LAST (2026-11-18): the four strongest used satellites' mean
            // C/N0 and the count used, on a GPS fix with a fresh status (GnssSignal).
            // The phone's clock LAST (2026-12-07, TripLog.WALL_FIELD): a GPS fix's time is the
            // satellites' and every event line is on the phone's, so the share's trim compares
            // the two on this one.
            val sig = if (loc.provider == android.location.LocationManager.GPS_PROVIDER)
                app.vela.core.location.GnssSignal.latest(android.os.SystemClock.elapsedRealtime()) else null
            val wall = System.currentTimeMillis()
            f.appendText(
                "${loc.latitude},${loc.longitude},${loc.time},${loc.bearing},${loc.speed}," +
                    "${if (offRoute) 1 else 0},${loc.accuracy},${loc.provider ?: ""},$offRouteHits," +
                    "${if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond else ""}," +
                    "${if (loc.hasBearingAccuracy()) loc.bearingAccuracyDegrees else ""},${if (still) 1 else 0}," +
                    (sig?.let { String.format(java.util.Locale.US, "%.1f,%d", it.first, it.second) } ?: ",") + ",$wall\n",
            )
            lastFixWallMs = wall
        }
        Unit
    }

    @Volatile private var lastFixWallMs = 0L

    /** Append what the nav engine was just handed as an `N` line ([TripLog.Input]), timed from
     *  the last fix line so a replay can hand it over at the same moment. No-op unless recording. */
    fun recordInput(kind: Char, loc: LatLng, speedMps: Double?, accuracyM: Double?, bearingDeg: Double?) = synchronized(lock) {
        val f = active ?: return
        val now = System.currentTimeMillis()
        val since = if (lastFixWallMs > 0L) now - lastFixWallMs else 0L
        runCatching { f.appendText("N,$now," + TripLog.inputPayload(kind, since, loc, speedMps, accuracyM, bearingDeg) + "\n") }
        Unit
    }

    /** A step of a walk being navigated (TripLog `W`): the time since the step before, the compass
     *  heading the dot took it toward (empty when none) and the step length then learned. */
    fun recordStep(intervalS: Double, compassDeg: Double?, stepLengthM: Double) = synchronized(lock) {
        val f = active ?: return
        runCatching {
            f.appendText(String.format(java.util.Locale.US, "W,%d,%.3f,%s,%.2f\n", System.currentTimeMillis(), intervalS,
                compassDeg?.let { String.format(java.util.Locale.US, "%.1f", it) }.orEmpty(), stepLengthM))
        }
        Unit
    }

    /** Append a flight-recorder EVENT line: [tag] is one of "S" (spoken), "J" (jank sample),
     *  "B" (battery). No-op unless a trip is recording. Commas inside [payload] are fine for S
     *  (the parser splits with a limit); J/B payloads are numeric. */
    fun note(tag: String, payload: String) = synchronized(lock) {
        val f = active ?: return
        runCatching { f.appendText("$tag,${System.currentTimeMillis()},${payload.replace('\n', ' ')}\n") }
        Unit
    }

    /**
     * Persist the navigated [route] (blue line + maneuvers) into the active trip. Written once,
     * right after [startTrip], so a later replay drives the exact same route and an analysis can
     * diff the spoken/printed directions against where the turns really are. No-op if no trip is
     * recording or the route is too short to be meaningful.
     */
    fun saveRoute(route: Route, reason: String = "") = synchronized(lock) {
        val f = active ?: return
        if (route.polyline.size < 2) return
        runCatching { f.appendText(TripLog.encodeRoute(route, reason)); written = route }
        Unit
    }

    /**
     * Bring the active trip's last block up to [route], the same line with more on it: the traffic
     * lights and stop signs marked after it landed, the arrival's side. Each step that changed is
     * an `MU` line ([TripLog.stepUpdates]); steps that no longer pair up write a whole block with
     * [reason]. No-op unless recording, or when [route] is on another line.
     */
    fun updateRoute(route: Route, reason: String = "") = synchronized(lock) {
        val f = active ?: return
        val w = written ?: return
        if (w === route || w.polyline !== route.polyline) return
        runCatching {
            val ups = TripLog.stepUpdates(w, route)
            if (ups == null) f.appendText(TripLog.encodeRoute(route, reason))
            else if (ups.isNotEmpty()) {
                val now = System.currentTimeMillis()
                f.appendText(ups.joinToString("") { "MU,$now,$it\n" })
            }
            written = route
        }
        Unit
    }

    /** Close the active trip. Deletes it if it captured too few fixes to be useful. */
    /**
     * Close the active trip.
     *
     * Returns the saved trip when one was KEPT, so a caller can offer to name it; null when
     * nothing was recording or the trip was too short to be worth keeping (under [minFixes] -
     * starting nav and immediately ending it should not leave litter in the list). A location
     * test passes 0: a test that got few fixes or none is the finding.
     */
    fun finishTrip(minFixes: Int = 5): TripMeta? = synchronized(lock) {
        val f = active ?: return null
        active = null
        written = null
        app.vela.diag.NavTrace.detachTrip()
        return runCatching {
            if (countFixes(f) < minFixes) {
                f.delete()
                app.vela.diag.NavTrace.deleteTrip(context, f.nameWithoutExtension)
                null
            } else readMeta(f)
        }.getOrNull()
    }

    val isRecording: Boolean get() = active != null

    fun list(): List<TripMeta> = runCatching {
        dir.listFiles { f -> f.extension == "csv" }.orEmpty()
            .mapNotNull { readMeta(it) }
            .sortedByDescending { it.startedAt }
    }.getOrDefault(emptyList())

    fun load(id: String): List<TripFix> = runCatching {
        File(dir, "$id.csv").readLines().drop(1).mapNotNull { line ->
            val p = line.split(',')
            if (p.size < 5) return@mapNotNull null
            TripFix(
                p[0].toDoubleOrNull() ?: return@mapNotNull null,
                p[1].toDoubleOrNull() ?: return@mapNotNull null,
                p[2].toLongOrNull() ?: 0L,
                p[3].toFloatOrNull() ?: 0f,
                p[4].toFloatOrNull() ?: 0f,
            )
        }
    }.getOrDefault(emptyList())

    /**
     * Re-read the route saved alongside a trip (the same blue line the user drove), or null if it
     * wasn't recorded — e.g. an older trip from before route-saving, in which case the caller
     * re-routes. Reconstructs a [Route] with a single leg holding all the maneuvers; enough for
     * [app.vela.core.nav.NavEngine] to replay turn-by-turn identically.
     */
    fun loadRoute(id: String): Route? =
        runCatching { TripLog.parseRoute(File(dir, "$id.csv").readLines()) }.getOrNull()

    /** The raw CSV for a saved trip, for export/share (or null if missing). */
    fun rawCsv(id: String): String? = runCatching { File(dir, "$id.csv").readText() }.getOrNull()

    /**
     * Rename a saved trip.
     *
     * The header surgery itself is `TripLog.renameHeader` in :core (beside the format, and unit
     * tested); this does the file IO. Written to a temp file and renamed over the original,
     * because a half-written header makes the whole recording unparseable and a drive cannot be
     * recorded again.
     *
     * Returns false when the file is missing or is not a trip - nothing is written then.
     */
    fun rename(id: String, label: String): Boolean = synchronized(lock) {
        val f = File(dir, "$id.csv")
        return runCatching {
            if (!f.exists()) return false
            val out = TripLog.renameHeader(f.readLines(), label) ?: return false
            val tmp = File(dir, "$id.csv.tmp")
            tmp.writeText(out.joinToString("\n") + "\n")
            val ok = tmp.renameTo(f)
            if (!ok) tmp.delete()
            ok
        }.getOrDefault(false)
    }

    fun delete(id: String) {
        runCatching { File(dir, "$id.csv").delete() }
        if (active?.name == "$id.csv") { active = null; app.vela.diag.NavTrace.detachTrip() }
        app.vela.diag.NavTrace.deleteTrip(context, id)
    }

    /** Deletes the drives past [app.vela.core.replay.TripRetention.KEEP_DAYS], never the one being
     *  recorded; returns how many went. */
    fun pruneExpired(nowMs: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        val all = dir.listFiles { f -> f.extension == "csv" }.orEmpty()
        val old = all.filter { it != active && app.vela.core.replay.TripRetention.expired(it.lastModified(), nowMs) }
        val gone = old.count { runCatching { it.delete() }.getOrDefault(false) }
        // A trip's nav trace goes with it, and one left by a trip deleted some other way too.
        app.vela.diag.NavTrace.pruneTrips(context, all.filter { it.isFile }.map { it.nameWithoutExtension }.toSet())
        gone
    }

    private fun readMeta(f: File): TripMeta? = runCatching {
        val first = f.bufferedReader().use { it.readLine() } ?: return null
        if (!first.startsWith("META,")) return null
        val p = first.removePrefix("META,").split(',')
        val label = p.getOrNull(0)?.ifBlank { "Trip" } ?: "Trip"
        val startedAt = p.getOrNull(1)?.toLongOrNull() ?: 0L
        val dest = p.getOrNull(2)?.toDoubleOrNull()?.let { la -> p.getOrNull(3)?.toDoubleOrNull()?.let { lo -> LatLng(la, lo) } }
        // One pass for the list row's figures (fix count, distance, duration).
        val stats = f.useLines { TripLog.stats(it) }
        TripMeta(f.nameWithoutExtension, label, startedAt, stats.fixes, dest, stats.distanceM, stats.durationMs)
    }.getOrNull()

    // Count only the `lat,...` fix lines. A trip with a saved route also holds RP/RD/M
    // lines; lines-minus-header counted those as fixes, inflating the count and letting
    // a no-fix trip slip past the too-short-to-keep delete check.
    private fun countFixes(f: File): Int = runCatching {
        f.useLines { lines -> lines.count { it.substringBefore(',').toDoubleOrNull() != null } }
    }.getOrDefault(0)
}
