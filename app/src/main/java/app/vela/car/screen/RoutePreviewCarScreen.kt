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
import androidx.car.app.model.Distance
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
import app.vela.core.data.MapDataSource
import app.vela.core.data.RoutingPrefs
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.service.NavigationService
import kotlinx.coroutines.launch

/** Route preview for a chosen destination: fetches routes via [app.vela.core.data.MapDataSource],
 *  lists them with live ETAs on a map showing the route framed, and on "Go" names the picked route
 *  and starts [NavSession]. */
class RoutePreviewCarScreen(
    carContext: CarContext,
    private val deps: CarDeps,
    private val destName: String,
    private val dest: LatLng,
) : Screen(carContext), DefaultLifecycleObserver {

    private var routes: List<Route> = emptyList()
    private var selected = 0
    private var loading = true
    private var fetched = false
    private var request: CarPreviewRequest? = null

    init { lifecycle.addObserver(this) }

    override fun onStart(owner: LifecycleOwner) {
        // Shared renderer, preview mode (frame the selected route). Never clear/stop on transitions.
        val renderer = deps.mapRenderer(carContext)
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
        renderer.start()
        showSelected(renderer)
    }

    /** The selected route framed in blue, the other listed routes in gray under it. */
    private fun showSelected(renderer: app.vela.car.CarMapRenderer) {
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
            return MessageTemplate.Builder(carContext.getString(app.vela.R.string.car_no_route))
                .setTitle(destName)
                .setHeaderAction(Action.BACK)
                .build()
        }

        // RoutePreviewNavigationTemplate caps its route list at 3 — more rows THROW at build.
        val shown = routes.take(3)
        val list = ItemList.Builder()
        shown.forEach { r -> list.addItem(routeRow(r)) }
        list.setOnSelectedListener { idx -> selected = idx; showSelected(deps.mapRenderer(carContext)) }
        list.setSelectedIndex(selected.coerceIn(0, shown.lastIndex))
        builder.setItemList(list.build())
        builder.setNavigateAction(
            Action.Builder()
                .setTitle(carContext.getString(app.vela.R.string.car_go))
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

    private fun routeRow(r: Route): Row {
        // Whole minutes, rounded as the phone and the map's time bubbles round them: the host
        // drops the seconds, and showed 28 min in the row beside a 29 min bubble.
        val secs = Math.round((r.durationInTrafficSeconds ?: r.durationSeconds) / 60.0) * 60L
        val title = r.summary?.takeIf { it.isNotBlank() } ?: destName
        // The RoutePreviewNavigationTemplate REQUIRES every route row to carry a DurationSpan or
        // DistanceSpan on its title/texts (else "All rows must have either a distance or duration
        // span attached" — a hard crash). Attach both: a DurationSpan and a DistanceSpan, each
        // replacing a placeholder char, so the host renders the ETA + distance in its own format.
        val text = SpannableString("  ·  ")
        text.setSpan(DurationSpan.create(secs), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        text.setSpan(
            DistanceSpan.create(Distance.create(distanceValue(r.distanceMeters), distanceUnit())),
            text.length - 1, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE,
        )
        return Row.Builder()
            .setTitle(CarText.create(title))
            .addText(text)
            .build()
    }

    private fun distanceUnit(): Int =
        if (app.vela.ui.Units.imperial.value) Distance.UNIT_MILES else Distance.UNIT_KILOMETERS

    private fun distanceValue(meters: Double): Double =
        if (app.vela.ui.Units.imperial.value) meters / 1609.344 else meters / 1000.0

    private fun fetchRoutes() {
        // Don't invalidate() here — this runs during onGetTemplate (which already returns the loading
        // template); invalidate mid-build is a no-op the host discourages. Only invalidate on completion.
        loading = true
        lifecycleScope.launch {
            // The GPS fix may still be locking when this screen opens — poll up to ~15 s for a location
            // instead of giving up immediately (which left the screen stuck on "loading" forever).
            var from = deps.locationProvider.lastKnown()
            var tries = 0
            while (from == null && tries < 30) {
                kotlinx.coroutines.delay(500)
                from = deps.locationProvider.lastKnown()
                tries++
            }
            val preview = from?.let { CarPreviewRequest(deps.mapDataSource, it, dest) }
            request = preview
            routes = if (preview == null) emptyList() else runCatching { preview.routes() }.getOrDefault(emptyList())
            loading = false
            invalidate()
            showSelected(deps.mapRenderer(carContext)) // frame the route once fetched
        }
    }

    private fun startNav() {
        val preview = request ?: return
        val picked = routes.getOrNull(selected) ?: routes.firstOrNull() ?: return
        lifecycleScope.launch {
            val named = runCatching { preview.name(picked) }.getOrDefault(picked)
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

            // Naming can take time. Only Go uses the live fix, never the snap of the preview.
            val start = deps.locationProvider.driveStart()
            deps.navSession.start(
                named, dest, destName, engine, emptyList(), TravelMode.DRIVE,
                from = start?.position, fromCourseDeg = start?.courseDeg,
            )
            runCatching { NavigationService.start(carContext.applicationContext) }
            // VelaCarSession opens the drive screen when the session reports the drive.
        }
    }
}

/** Go names the route that was requested, even if the car or the settings changed. */
internal class CarPreviewRequest(private val data: MapDataSource, private val from: LatLng, private val to: LatLng) {
    private val tolls = RoutingPrefs.avoidTolls
    private val highways = RoutingPrefs.avoidHighways
    private val ferries = RoutingPrefs.avoidFerries

    suspend fun routes() = data.directions(
        from, to, TravelMode.DRIVE, avoidTolls = tolls, avoidHighways = highways, avoidFerries = ferries,
    )

    suspend fun name(picked: Route) = if (picked.provisional) {
        data.nameRoute(picked, from, to, TravelMode.DRIVE, tolls, highways, ferries)
    } else picked
}
