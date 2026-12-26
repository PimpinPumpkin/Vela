package app.vela.ui.place

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.LowDataMode
import app.vela.core.data.OverpassTrafficSignals
import app.vela.core.data.ValhallaRouter
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import app.vela.core.nav.RouteExtras
import app.vela.core.nav.RouteFuel
import app.vela.data.RoadFeatures
import app.vela.ui.map.controlsOnRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** What the chooser shows beside one route: where its traffic lights stand (meters along the line)
 *  and how many stop signs it passes, null with no road data, and its surface note, null when the
 *  road is fine or the check did not answer. */
class RouteExtrasInfo(val lightsAlongM: DoubleArray?, val stops: Int?, val note: RouteExtras.SurfaceNote?, val crossings: Int = 0) {
    val lights: Int? get() = lightsAlongM?.size
}

/**
 * The lights, stop signs and surface of the routes on offer (SPEC 4.9a), for both route pickers and
 * the map behind them. The view model runs [load] for each new list of routes; the readers take
 * [byRoute]. Drives under [FAR_M] only.
 *
 * Lights and signs come from the road file of the region, the one a drive reads, and count what the
 * drive's map draws (`controlsOnRoute`). A region with no file asks Overpass once per route. The
 * surface is one request per route to the open Valhalla router, which is asked for its matches
 * anyway. With "Use less data" neither is asked. Answers are kept by the route's line, so opening
 * the picker again or naming an alternate asks nothing.
 */
object RouteExtrasShown {
    val byRoute = mutableStateOf<Map<String, RouteExtrasInfo>>(emptyMap())

    /** A trip of days: its road files are megabytes of memory for a number nobody uses. */
    const val FAR_M = 500_000.0

    /** The longest route whose surface is asked for: the matcher takes 200 km. */
    private const val SURFACE_MAX_M = 120_000.0

    /** The line sent to the matcher keeps a point at least this far from the last. */
    private const val THIN_M = 20.0

    /** The match must cover this share of the route, or its surface says nothing about it. */
    private const val SURFACE_COVER = 0.8

    private val cache = object : LinkedHashMap<String, RouteExtrasInfo>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RouteExtrasInfo>?) = size > 24
    }

    fun key(r: Route): String = RouteExtras.keyOf(r.polyline, r.distanceMeters)

    fun of(r: Route): RouteExtrasInfo? = byRoute.value[key(r)]

    /** Meters along [poly] of its lights, when it is one of the routes on offer. */
    fun lightsOf(poly: List<LatLng>): DoubleArray? {
        val line = RouteExtras.lineKey(poly) + "|"
        return byRoute.value.entries.firstOrNull { it.key.startsWith(line) }?.value?.lightsAlongM
    }

    /** The counts first, the surface a beat later. */
    suspend fun load(context: Context, http: OkHttpClient, routes: List<Route>, mode: TravelMode) {
        val wanted = if (mode != TravelMode.DRIVE) emptyList() else routes.filter { it.polyline.size >= 2 && it.distanceMeters < FAR_M }
        val out = HashMap<String, RouteExtrasInfo>()
        synchronized(cache) { wanted.forEach { r -> cache[key(r)]?.let { out[key(r)] = it } } }
        byRoute.value = HashMap(out)
        val todo = wanted.filter { key(it) !in out }.distinctBy { key(it) }
        if (todo.isEmpty()) return
        for (r in todo) out[key(r)] = counts(context, http, r)
        byRoute.value = HashMap(out)
        if (!LowDataMode.enabled) {
            val notes = coroutineScope { todo.map { r -> async(Dispatchers.IO) { key(r) to surface(http, r) } }.awaitAll() }
            for ((k, note) in notes) out[k]?.let { out[k] = RouteExtrasInfo(it.lightsAlongM, it.stops, note, it.crossings) }
            byRoute.value = HashMap(out)
        }
        synchronized(cache) { for (r in todo) out[key(r)]?.takeIf { it.lightsAlongM != null }?.let { cache[key(r)] = it } }
        todo.forEach { r ->
            val x = out[key(r)]
            android.util.Log.i("VelaRouteExtras", "dist=${r.distanceMeters.toInt()} m lights=${x?.lights} stops=${x?.stops} note=${x?.note}")
        }
    }

    private suspend fun counts(context: Context, http: OkHttpClient, r: Route): RouteExtrasInfo = withContext(Dispatchers.Default) {
        val near = if (RoadFeatures.ensureAlong(context, app.vela.core.config.VelaLinks.roadFeaturesManifest(), r.polyline)) {
            RoadFeatures.controlsAlong(r.polyline, 60.0)
        } else if (LowDataMode.enabled) null
        else withContext(Dispatchers.IO) {
            runCatching { OverpassTrafficSignals.fetchControlsAlongCorridor(http, r.polyline) }.getOrNull()
        }
        val on = near?.let { controlsOnRoute(r, it) } ?: return@withContext RouteExtrasInfo(null, null, null)
        RouteExtrasInfo(RouteExtras.lightsAlong(r.polyline, on), RouteExtras.stopsAlong(r.polyline, on).size, null, RouteExtras.crossingsAlong(r.polyline, on).size)
    }

    private fun surface(http: OkHttpClient, r: Route): RouteExtras.SurfaceNote? {
        if (r.distanceMeters > SURFACE_MAX_M) return null
        val edges = ValhallaRouter.surfaceEdges(http, thin(r.polyline)) ?: return null
        val matched = edges.sumOf { it.lengthM }
        if (matched < r.distanceMeters * SURFACE_COVER) return null
        return RouteExtras.surfaceNote(RouteExtras.surfaceOf(edges), matched)
    }

    private fun thin(poly: List<LatLng>): List<LatLng> {
        val out = ArrayList<LatLng>()
        out.add(poly.first())
        for (i in 1 until poly.size - 1) if (poly[i].distanceTo(out.last()) >= THIN_M) out.add(poly[i])
        out.add(poly.last())
        return out
    }
}

/** What the fuel estimate reads of [route]: its time in traffic, the counts shown for it, and its
 *  turns when its steps are real (an alternate not yet named has placeholders). */
internal fun fuelInputsOf(route: Route, info: RouteExtrasInfo?): RouteFuel.Inputs = RouteFuel.Inputs(
    distanceM = route.distanceMeters,
    seconds = route.durationInTrafficSeconds ?: route.durationSeconds,
    lights = info?.lights,
    stops = info?.stops,
    turns = if (route.drivable && route.hasRealSteps) {
        route.maneuvers.count { it.type != ManeuverType.DEPART && it.type != ManeuverType.ARRIVE }.takeIf { it > 0 }
    } else null,
)

/** The route of a drive that likely uses the least fuel ([RouteFuel.pick]), or null. */
internal fun fuelPick(routes: List<Route>, mode: TravelMode, extras: Map<String, RouteExtrasInfo>, engine: RouteFuel.Engine): RouteFuel.Pick? =
    if (mode != TravelMode.DRIVE) null else RouteFuel.pick(routes.map { fuelInputsOf(it, extras[RouteExtrasShown.key(it)]) }, engine)
