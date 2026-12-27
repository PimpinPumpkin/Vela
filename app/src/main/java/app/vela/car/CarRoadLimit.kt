package app.vela.car

import app.vela.core.data.RouteEngine
import app.vela.core.model.LatLng
import app.vela.core.model.TravelMode
import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo
import app.vela.data.RoadLimit
import app.vela.data.StreamedSpeedLimit
import app.vela.offline.CellStore
import app.vela.offline.MaxspeedOverlayStore
import app.vela.offline.ObfStore
import app.vela.offline.RegionCatalog
import app.vela.offline.RoutingRegion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The posted limit under the car for the car screen (SPEC 10.6), from the phone badge's sources
 * in its order ([RoadLimit]): a downloaded region's routing file where the region holds the roads,
 * else the streamed speed-limit archives. A car session can run with the phone's map never opened,
 * so it looks the limit up itself. One lookup at a time, off the main thread, once the car has
 * moved [STEP_M] since the last; a limit is kept across an untagged stretch until [FORGET_M] past
 * the road that last had one, or [RoadLimit.STREAMED_FORGET_M] for a streamed one, as the phone's
 * badge keeps it. The car map's sign and the car's
 * speeding alert ([app.vela.ui.DriveAlerts]) read the same value.
 */
object CarRoadLimit {
    /** The stores the lookup reads, bound by the car service. */
    class Sources(
        val engine: RouteEngine,
        val cells: CellStore,
        val obf: ObfStore,
        val catalog: RegionCatalog,
        val maxspeed: MaxspeedOverlayStore,
    )

    @Volatile private var sources: Sources? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var kmh: Double? = null
    @Volatile private var hit: LatLng? = null
    @Volatile private var hitStreamed = false // the limit in hand came from the streamed archives
    @Volatile private var streamed = false // the last lookup read the streamed archives
    private var asked: LatLng? = null
    private var job: Job? = null

    // What is downloaded, read again at most every REGIONS_MS: the region catalog (its disk copy
    // answers with no signal), the installed routing files and grid cells.
    @Volatile private var regions: List<RoutingRegion> = emptyList()
    @Volatile private var installed: Set<String> = emptySet()
    @Volatile private var cells: List<CellStore.Installed> = emptyList()
    @Volatile private var regionsReadMs = 0L

    /** The stores, and the shared client for the streamed archives when the map has not set it. */
    fun bind(s: Sources, http: okhttp3.OkHttpClient) {
        sources = s
        if (StreamedSpeedLimit.http == null) StreamedSpeedLimit.useClient(http)
    }

    /** The limit in km/h for a fix at [here], or null: the value in hand, with a lookup started
     *  when the car has moved [STEP_M] since the last one and none is running. */
    @Synchronized
    fun at(here: LatLng): Double? {
        val s = sources ?: return null
        val last = asked
        if ((last == null || last.distanceTo(here) >= STEP_M) && job?.isActive != true) {
            asked = here
            // The way the car came since the last lookup, which leaves cross streets out.
            val course = last?.takeIf { it.distanceTo(here) in STEP_M..COURSE_MAX_M }?.bearingTo(here)
            job = scope.launch {
                val found = lookup(s, here, course)
                if (found != null) {
                    kmh = found
                    hit = here
                    hitStreamed = streamed
                } else if (hit.let { it == null || it.distanceTo(here) > (if (hitStreamed) RoadLimit.STREAMED_FORGET_M else FORGET_M) }) {
                    kmh = null
                }
            }
        }
        return kmh
    }

    /** Forget the limit in hand, as the phone clears its badge when a drive ends. */
    @Synchronized
    fun clear() {
        job?.cancel()
        kmh = null; hit = null; asked = null; hitStreamed = false
    }

    /** The limit at [p] from the badge's sources. Blocking reads: run off the main thread. */
    private suspend fun lookup(s: Sources, p: LatLng, course: Double?): Double? {
        val now = android.os.SystemClock.elapsedRealtime()
        if (regionsReadMs == 0L || now - regionsReadMs > REGIONS_MS) {
            regionsReadMs = now
            if (regions.isEmpty()) regions = runCatching { s.catalog.manifest(app.vela.core.config.VelaLinks.obfManifest()) }.getOrDefault(emptyList())
            installed = runCatching { s.obf.installedIds() }.getOrDefault(emptySet())
            cells = runCatching { s.cells.installed() }.getOrDefault(emptyList())
        }
        val onPhone = RoadLimit.holdsRoads(p, cells, regions, installed) {
            runCatching { s.engine.covers(p, p, TravelMode.DRIVE) }.getOrDefault(false)
        }
        streamed = !onPhone
        if (onPhone) return runCatching { s.engine.currentRoadLimit(p.lat, p.lng) }.getOrNull().also { source("a downloaded region") }
        val uris = runCatching { s.maxspeed.sourcesFor(p, app.vela.core.config.VelaLinks.maxspeedManifest()) }.getOrDefault(emptyList())
        if (uris.isEmpty()) return null.also { source("nowhere: no download or streamed archive here") }
        return runCatching { StreamedSpeedLimit.limitAt(uris, p.lat, p.lng, course) }.getOrNull().also { source("the streamed archives") }
    }

    @Volatile private var lastSource = ""

    /** Logs where the limit is read when that changes. Never the place. */
    private fun source(from: String) {
        if (from == lastSource) return
        lastSource = from
        android.util.Log.i("VelaCar", "speed limit read from $from")
    }

    /** The car moves this far before the limit is looked up again (the phone badge's 18 m). */
    const val STEP_M = 18.0
    /** Two lookups farther apart than this say nothing about the course. */
    private const val COURSE_MAX_M = 80.0
    /** An untagged stretch this long past the last known limit from a downloaded region clears it
     *  (the phone's `SPEED_LIMIT_FORGET_M`). */
    const val FORGET_M = 300.0
    private const val REGIONS_MS = 30_000L
}
