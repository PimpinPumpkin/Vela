package app.vela.car.screen

import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.vela.car.CarMapRenderer
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.service.NavigationService
import kotlinx.coroutines.launch
import app.vela.car.appQuantityString
import app.vela.car.appString

/** Route preview for a chosen destination: fetches routes via [app.vela.core.data.MapDataSource],
 *  lists them with live ETAs on a map showing the route framed, and on "Go" names the picked route
 *  and starts [NavSession]. [place], when the destination is a Google place, is asked for as the
 *  place, so the route ends at its entrance as the phone's does ([app.vela.core.data.DestinationPlaces]).
 *  [address] goes to the drive for its arrival card, on the car and the phone. */
class RoutePreviewCarScreen(
    carContext: CarContext,
    private val deps: CarDeps,
    private val destName: String,
    private val dest: LatLng,
    private val place: app.vela.core.model.Place? = null,
    private val address: String? = place?.address,
) : Screen(carContext), DefaultLifecycleObserver {

    private var routes: List<Route> = emptyList()
    private var wazeOnRoute: List<app.vela.core.data.WazeRouteAlertCounts> = emptyList()
    private var selected = 0
    private var loading = true
    private var fetched = false
    private var origin: LatLng? = null
    /** The routes were planned from the plain last-known position, with no fresh, good fix: the
     *  drive waits for a good one before it speaks ([app.vela.core.nav.PoorStart]). */
    private var originNoFix = false

    init { lifecycle.addObserver(this) }

    override fun onDestroy(owner: LifecycleOwner) {
        if (!deps.navSession.state.value.navigating) {
            app.vela.car.CarBridge.wazePolice.value = emptyList()
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        // Shared renderer, preview mode (frame the selected route). Never clear/stop on transitions.
        val renderer = deps.mapRenderer(carContext)
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
        renderer.start()
        showSelected(renderer)
    }

    /** The selected route framed in blue, the other listed routes in gray under it, only while this
     *  screen is started. The host calls the route list's selection listener after the drive screen
     *  has replaced this one, and a preview set then would hold the drive in its framing. */
    private fun showSelected(renderer: app.vela.car.CarMapRenderer) {
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return
        val shown = routes.take(3)
        renderer.showPreview(shown.getOrNull(selected), shown.filterIndexed { i, _ -> i != selected })
    }

    override fun onGetTemplate(): Template {
        if (!fetched) { fetched = true; fetchRoutes() }

        val builder = RoutePreviewNavigationTemplate.Builder().setHeaderAction(Action.BACK)
        builder.setTitle(destName)

        if (loading) {
            builder.setLoading(true)
            return builder.build()
        }
        if (routes.isEmpty()) {
            // No location / no route found. RoutePreviewNavigationTemplate REQUIRES a navigate action
            // whenever its list is set (non-loading) — a "no items" list with none throws
            // "navigation action cannot be null". So show a MessageTemplate instead of the preview.
            return MessageTemplate.Builder(carContext.appString(app.vela.R.string.car_no_route))
                .setTitle(destName)
                .setHeaderAction(Action.BACK)
                .build()
        }

        // RoutePreviewNavigationTemplate caps its route list at 3 — more rows THROW at build.
        val shown = routes.take(3)
        val fastestIdx = shown.indices.minByOrNull { i ->
            shown[i].durationInTrafficSeconds ?: shown[i].durationSeconds
        } ?: 0
        val list = ItemList.Builder()
        shown.forEachIndexed { idx, r -> list.addItem(routeRow(idx, r, fastestIdx)) }
        list.setOnSelectedListener { idx -> selected = idx; showSelected(deps.mapRenderer(carContext)) }
        list.setSelectedIndex(selected.coerceIn(0, shown.lastIndex))
        builder.setItemList(list.build())
        builder.setNavigateAction(
            Action.Builder()
                .setTitle(carContext.appString(app.vela.R.string.car_go))
                .setOnClickListener { startNav() }
                .build(),
        )
        // Map controls: zoom in on part of the route, then the overview button frames the whole
        // route again (here that is the way back, there is no puck to recenter on).
        val renderer = deps.mapRenderer(carContext)
        builder.setMapActionStrip(
            ActionStrip.Builder()
                .addAction(mapAction(app.vela.R.drawable.ic_car_overview) { showSelected(renderer) })
                .addAction(mapAction(app.vela.R.drawable.ic_car_zoom_in) { renderer.zoomBy(1.0) })
                .addAction(mapAction(app.vela.R.drawable.ic_car_zoom_out) { renderer.zoomBy(-1.0) })
                .build(),
        )
        return builder.build()
    }

    private fun mapAction(iconRes: Int, onClick: () -> Unit): Action =
        Action.Builder()
            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, iconRes)).build())
            .setOnClickListener(onClick)
            .build()

    private fun routeRow(idx: Int, r: Route, fastestIdx: Int): Row {
        // Whole minutes, rounded as the phone and the map's time bubbles round them: the host
        // drops the seconds, and showed 28 min in the row beside a 29 min bubble.
        val secs = Math.round((r.durationInTrafficSeconds ?: r.durationSeconds) / 60.0) * 60L
        val title = r.summary?.takeIf { it.isNotBlank() } ?: destName
        val counts = wazeOnRoute.getOrNull(idx)
        val fastestPolice = wazeOnRoute.getOrNull(fastestIdx)?.police ?: 0
        val routePolice = counts?.police ?: 0
        val suffix = when {
            idx != fastestIdx && app.vela.ui.WazeAlertsPrefs.evadePoliceEffective() && wazeOnRoute.size >= routes.size.coerceAtMost(3) && fastestPolice > routePolice -> {
                val n = fastestPolice - routePolice
                " · " + carContext.appQuantityString(app.vela.R.plurals.car_route_police_avoided, n, n)
            }
            routePolice > 0 ->
                " · " + carContext.appQuantityString(app.vela.R.plurals.car_route_police_count, routePolice, routePolice)
            else -> ""
        }
        // The RoutePreviewNavigationTemplate REQUIRES every route row to carry a DurationSpan or
        // DistanceSpan on its title/texts (else "All rows must have either a distance or duration
        // span attached" — a hard crash). Attach both: a DurationSpan and a DistanceSpan, each
        // replacing a placeholder char, so the host renders the ETA + distance in its own format.
        val base = "  ·  "
        val text = SpannableString(base + suffix)
        text.setSpan(DurationSpan.create(secs), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        text.setSpan(
            DistanceSpan.create(app.vela.car.ManeuverMapper.carDistance(r.distanceMeters, app.vela.ui.Units.imperial.value)),
            base.length - 1, base.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE,
        )
        return Row.Builder()
            .setTitle(CarText.create(title))
            .addText(text)
            .build()
    }

    private fun fetchRoutes() {
        // Don't invalidate() here — this runs during onGetTemplate (which already returns the loading
        // template); invalidate mid-build is a no-op the host discourages. Only invalidate on completion.
        loading = true
        lifecycleScope.launch {
            // The GPS fix may still be locking when this screen opens — poll up to ~15 s for a location
            // instead of giving up immediately (which left the screen stuck on "loading" forever).
            // A fresh, good fix first ([app.vela.core.location.StartFix]); the plain last-known one only without it.
            var noFix = false
            fun here(): LatLng? {
                deps.locationProvider.startFix()?.let { noFix = false; return it.at }
                return deps.locationProvider.lastKnown().also { noFix = it != null }
            }
            var from = here()
            var tries = 0
            while (from == null && tries < 30) {
                kotlinx.coroutines.delay(500)
                from = here()
                tries++
            }
            origin = from
            originNoFix = noFix
            // Reroutes and rechecks to the same point ask for the place too.
            place?.let { p -> app.vela.core.data.DestinationPlaces.rememberPlace(dest, p.name, p.address, p.featureId) }
            val rawRoutes = if (from == null) emptyList()
            else runCatching {
                // The avoid settings (car Settings or the phone's chooser); without them a car
                // preview offered toll roads to a driver who had turned tolls off.
                deps.mapDataSource.directions(
                    from, dest, TravelMode.DRIVE,
                    avoidTolls = app.vela.core.data.RoutingPrefs.avoidTolls,
                    avoidHighways = app.vela.core.data.RoutingPrefs.avoidHighways,
                    avoidFerries = app.vela.core.data.RoutingPrefs.avoidFerries,
                )
            }.getOrDefault(emptyList())
            val allowed = app.vela.ui.WazeAlertsPrefs.enabledCategories()
            val box = if (from != null && rawRoutes.isNotEmpty() && !app.vela.ui.GoogleFree.on.value && allowed.isNotEmpty()) {
                app.vela.ui.PoliceRoutePlanner.routesBox(rawRoutes)
            } else null
            if (box != null && from != null) {
                val alerts = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val list = runCatching {
                        app.vela.core.data.WazePoliceAlerts.fetchInBox(deps.http, box[0], box[1], box[2], box[3])
                            ?.filter { !it.isExpired() && it.category() in allowed }
                    }.getOrNull()
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        app.vela.ui.WazeAlertsPrefs.syncStatusFromClient()
                    }
                    list
                }.orEmpty()
                app.vela.car.CarBridge.wazePolice.value = alerts
                var budget = app.vela.core.nav.CameraDetour.MAX_REQUESTS
                val res = app.vela.ui.PoliceRoutePlanner.evadePreviewRoutes(
                    dataSource = deps.mapDataSource,
                    routes = rawRoutes,
                    alerts = alerts,
                    origin = from,
                    dest = dest,
                    stops = emptyList(),
                    avoidTolls = app.vela.core.data.RoutingPrefs.avoidTolls,
                    avoidHighways = app.vela.core.data.RoutingPrefs.avoidHighways,
                    avoidFerries = app.vela.core.data.RoutingPrefs.avoidFerries,
                    keepSaved = false,
                    takeDetourRequest = { if (budget > 0) { budget--; true } else false },
                    stillValid = { lifecycle.currentState != androidx.lifecycle.Lifecycle.State.DESTROYED },
                )
                routes = res.routes
                wazeOnRoute = res.counts
            } else {
                routes = rawRoutes
                wazeOnRoute = emptyList()
            }
            loading = false
            invalidate()
            showSelected(deps.mapRenderer(carContext)) // frame the route once fetched
        }
    }

    private fun startNav() {
        val from = origin ?: deps.locationProvider.lastKnown() ?: return
        val picked = routes.getOrNull(selected) ?: routes.firstOrNull() ?: return
        lifecycleScope.launch {
            val named = if (picked.provisional) {
                runCatching { deps.mapDataSource.nameRoute(picked, from, dest, TravelMode.DRIVE) }.getOrDefault(picked)
            } else picked
            // Speak through the user's chosen engine, the same mapping as the phone's init path:
            // no pick or a vela.* pick means the in-process Piper voice when it is installed (the
            // service attaches the synth), else the system TTS. Until 2026-09-21 the car always
            // handed nav the system engine and a drive started from the car did not sound like Vela.
            val savedRaw = carContext.applicationContext
                .getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
                .getString("voice_engine", null)
            val engine = when {
                savedRaw == null || savedRaw.startsWith("vela.") ->
                    if (app.vela.core.voice.VelaPiper.isReady(carContext.applicationContext)) app.vela.core.voice.VelaPiper.ENGINE_ID else null
                else -> savedRaw
            }
            // Where the car is now, from a fresh, good fix only, as the phone's Start: a drive started
            // away from the route plans again quietly from it, pinned to the car's course while it
            // moves, and one started rolling along the route opens with "Continue on".
            val start = deps.locationProvider.startFix()
            // The name and the address the arrival card shows, as the phone's start makes them.
            val (label, addr) = app.vela.core.nav.NavSession.destinationDisplay(destName, address, dest)
            val silentStops = picked.detourPlan.map { app.vela.core.nav.NavSession.NavStop(it, "", silent = true) }
            deps.navSession.start(
                named, dest, label, engine, silentStops, TravelMode.DRIVE,
                destinationAddress = addr.orEmpty(), from = start?.at, fromCourseDeg = start?.courseDeg,
                originAccuracyM = if (originNoFix) Double.POSITIVE_INFINITY else null,
            )
            runCatching { NavigationService.start(carContext.applicationContext) }
            // VelaCarSession opens the drive screen when the session reports the drive.
        }
    }

}
