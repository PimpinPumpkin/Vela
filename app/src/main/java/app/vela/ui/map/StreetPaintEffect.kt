package app.vela.ui.map

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import app.vela.core.data.LowDataMode
import app.vela.core.model.LatLng
import app.vela.ui.AppTune
import app.vela.ui.StreetPaint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/** The route stands this long before the first view of its drive is made: the map's own fit and tiles come first. */
private const val WARM_DELAY_MS = 900L

/** A drive as the street paint reads it: the line's point so many meters from the start, and how far along the car is (null off the line). */
internal class PaintRoute(val length: Int, val pointAt: (Double) -> LatLng, val progressM: () -> Double?)

/**
 * Keeps the street paint on the map ([PaintedRoadsLayer]): of the view on the browse map, of the road ahead in a drive ([driving]). The
 * squares held on the phone are drawn at once and the missing ones asked for beside them; their arrival wakes the loop, and so does the
 * camera when it comes to a new place ([StreetPaintFeed.looked]). [planned]: a drive's route is on the map with no drive running. [view3d]: the
 * drive is seen in 3D, whose roads are [DriveLook3d.ROAD_SCALE] times as wide, and so is their paint.
 */
@Composable
internal fun StreetPaintEffect(style: Style?, map: MapLibreMap?, view: MapView, dark: Boolean, navMode: Boolean, driving: Boolean, planned: Boolean, view3d: Boolean, route: PaintRoute, car: LatLng?, lifecycle: Lifecycle) {
    val context = LocalContext.current
    val now by rememberUpdatedState(route)
    val fix by rememberUpdatedState(car)
    val pace = remember { MapPace() }
    val veil = remember { StreetVeil() }
    LaunchedEffect(Unit) { if (StreetPaint.on.value) withContext(Dispatchers.IO) { runCatching { StreetPaintFeed.prepare(context) } } }
    DisposableEffect(map) {
        val follow = MapLibreMap.OnCameraMoveListener {
            map?.cameraPosition?.let { c ->
                c.target?.let { pace.stepped(it.latitude, it.longitude, c.zoom) }
                StreetPaintFeed.moved(c, pace.hand)
            }
        }
        val began = MapLibreMap.OnCameraMoveStartedListener { why -> pace.hand = why == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE }
        val frame = MapView.OnDidFinishRenderingFrameListener { whole, _, _ -> veil.framed(whole) }
        val idle = MapView.OnDidBecomeIdleListener { pace.hand = false; veil.framed(true) }
        map?.addOnCameraMoveStartedListener(began)
        map?.addOnCameraMoveListener(follow)
        view.addOnDidFinishRenderingFrameListener(frame)
        view.addOnDidBecomeIdleListener(idle)
        onDispose {
            map?.removeOnCameraMoveStartedListener(began)
            map?.removeOnCameraMoveListener(follow)
            view.removeOnDidFinishRenderingFrameListener(frame)
            view.removeOnDidBecomeIdleListener(idle)
        }
    }
    // The paint of the drive's first view is made while the route is looked at, so Start finds it. Once per start; not under Low data.
    LaunchedEffect(planned, route.length, StreetPaint.on.value) {
        if (!planned || route.length < 2 || !StreetPaint.on.value || LowDataMode.enabled) return@LaunchedEffect
        delay(WARM_DELAY_MS)
        val feed = StreetPaintFeed.drive(context)
        val at = now.pointAt(DrivePaint.LEAD_M)
        if (!DrivePaint.holds(feed.shown?.box, now.pointAt(0.0), at)) DrivePaint.warm(feed, DrivePaint.boxAround(at))
    }
    LaunchedEffect(style, map, dark, navMode, driving, view3d) {
        if (style == null || map == null) return@LaunchedEffect
        val feed = StreetPaintFeed.browse(context)
        val driveFeed = StreetPaintFeed.drive(context)
        driveFeed.wide = !view3d
        val scale = if (view3d) DriveLook3d.ROAD_SCALE else 1.0
        var box: DoubleArray? = null
        var painted: DoubleArray? = null // the box whose paint is on the map
        var mode = -1 // whatever an earlier run of this left on the map goes first
        var driveBox: DoubleArray? = null
        var looks = 0
        runCatching { PaintedRoadsLayer.clearDrive(style) }
        while (true) {
            MapHidden.awaitShown(lifecycle)
            val active = if (driving) driveFeed else feed
            val arrivals = active.arrivals
            val lookedAt = SystemClock.uptimeMillis()
            val dial = StreetPaint.source(AppTune.local("paintedRoads")?.toInt(), StreetPaint.on.value, navMode)
            if (dial != mode) { runCatching { PaintedRoadsLayer.clear(style); PavementLayer.clear(style) }; box = null; painted = null; mode = dial }
            val driveOn = dial == 0 && driving && StreetPaint.on.value
            if (!driveOn && driveBox != null) { runCatching { PaintedRoadsLayer.clearDrive(style) }; driveBox = null }
            val cam = map.cameraPosition
            val t = cam.target?.let { LatLng(it.latitude, it.longitude) }
            if (driveOn && t != null && cam.zoom >= PaintedRoadsLayer.DRIVE_MIN_ZOOM) {
                val at = now.progressM()
                // The car, not the camera's middle: at Start that one is still on its way from the route's view.
                val here = if (at != null) now.pointAt(at) else fix ?: t
                fun ahead(m: Double) = if (at != null) now.pointAt(at + m) else here
                val need = ahead(DrivePaint.NEED_M)
                val b = driveBox?.takeIf { DrivePaint.holds(it, here, need) } ?: driveFeed.shown?.box?.takeIf { DrivePaint.holds(it, here, need) }
                    ?: DrivePaint.boxAround(ahead(DrivePaint.LEAD_M))
                driveBox = b
                val (soon, later) = DrivePaint.ahead(::ahead)
                driveFeed.step(b, soon, later)?.let { got ->
                    if (!PaintedRoadsLayer.shows(got.marks)) withContext(Dispatchers.Default) { runCatching { PaintedRoadsLayer.prepare(got.marks, scale, drive = true) } }
                    runCatching { PaintedRoadsLayer.applyDrive(style, got.marks, dark, scale) }
                }
            }
            if (dial == 1) runCatching { PaintedRoadsLayer.applyBaked(style, dark); PaintedRoadsLayer.updateZebra(style) }
            if (dial == 2 && t != null) {
                if (cam.zoom >= PaintedRoadsLayer.ZEBRA_MIN_ZOOM) {
                    val stands = box
                    val bare = !feed.inside(stands, t.lat, t.lng)
                    // While the map moves the loop only looks whether there is anything to do. From the pavement's zoom on there is: it follows the map.
                    if (stands != null && painted === stands && cam.zoom < PavementLayer.FROM_ZOOM && !pace.still() && !veil.closed && feed.quiet(stands, t.lat, t.lng)) { feed.await(arrivals, 800L); continue }
                    // A place without paint gets the small box first, as soon as it can. Else a new box goes up only when the old one's edge
                    // comes near; a small one gives way to the wide one at rest.
                    if (bare || feed.due(stands, t.lat, t.lng) || stands != null && feed.isSmall(stands) && pace.still()) {
                        box = feed.ready(t.lat, t.lng)?.box?.takeIf { it !== stands && (bare || !feed.isSmall(it)) }
                            ?: if (bare) feed.small(t.lat, t.lng) else feed.wide(t.lat, t.lng)
                    }
                    // A start, a new style or a jump: the basemap's streets of this view first. A hand has them on the screen already.
                    if (feed.jump() || painted == null || bare && feed.flown) veil.close()
                    fun onward(by: Double) = if (LowDataMode.enabled) null else feed.onward(t.lat, t.lng, by)
                    val url = savedReply()
                    val got = feed.step(box!!, listOfNotNull(onward(0.5)), listOf(0.75, 1.0, 1.25, 1.5).mapNotNull(::onward), url, want = feed.near(t.lat, t.lng))
                    if (got != null) {
                        val swap = !PaintedRoadsLayer.shows(got.marks)
                        if (swap) {
                            withContext(Dispatchers.Default) { runCatching { PaintedRoadsLayer.prepare(got.marks) } }
                            // Another box: at rest, or at once when the edge of the one on the map is near. New squares of the same box: at a
                            // slow moment, 0.8 s after this look at the latest.
                            val shown = painted
                            if (shown === got.box) pace.rest(lookedAt)
                            else if (shown != null) pace.settle { map.cameraPosition.target?.let { feed.due(shown, it.latitude, it.longitude) } ?: true }
                        }
                        runCatching { PaintedRoadsLayer.apply(style, got.marks, dark) }
                        if (veil.closed) veil.hang(style)
                        if (swap && painted != null) delay(32) // the lines and the bars on different frames
                        painted = got.box
                        runCatching { PaintedRoadsLayer.updateZebra(style) }
                        runCatching { PavementLayer.update(style, got.ways, cam.zoom, t.lat, t.lng, dark) { pace.rest(lookedAt) } }
                            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                        if (veil.closed) veil.hang(style)
                        if (veil.closed && !pace.fast()) {
                            runCatching { veil.look(map, style, got.ways, got.marks) }
                            // And on the map's own frames from here, until the streets are there.
                            if (veil.closed) veil.ask = { if (!pace.fast()) runCatching { veil.look(map, style, got.ways, got.marks) } }
                        }
                    }
                    // The place the map is moving to, before it is there.
                    if (url.isEmpty()) map.cameraPosition.target?.let { feed.readyNext(it.latitude, it.longitude) }?.let { next ->
                        withContext(Dispatchers.Default) { runCatching { StreetPaintFeed.aside { PaintedRoadsLayer.prepare(next.marks) } } }
                    }
                } else if (feed.shown == null && ++looks == 3) {
                    // Once per start, from the phone alone and after the streets are up: the kept paint of the opening view is made while it still
                    // lies too far out, so the first view of a street does not wait for the code and the files to be read.
                    feed.step(feed.small(t.lat, t.lng), ask = false)
                }
            }
            // The drive's first square is asked for again soon: at Start the camera flies in and is under the paint's zoom at first.
            active.await(arrivals, if (dial == 2 && veil.fresh()) 100L else if (driveOn && driveBox == null) 250L else if (dial == 0) 1500L else 800L)
        }
    }
}

/** `debug.vela.paintUrl`: a saved Overpass reply, so work on the look does not ask the public servers. */
private fun savedReply(): String = runCatching {
    @Suppress("PrivateApi")
    val get = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
    (get.invoke(null, "debug.vela.paintUrl") as? String).orEmpty().trim()
}.getOrDefault("")
