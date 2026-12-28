package app.vela.ui.map

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import app.vela.core.data.camera.TrafficCamera
import app.vela.data.CameraStreamHealth
import app.vela.ui.AppVisibility
import app.vela.core.model.LatLng as Place
import app.vela.ui.camera.CameraBrowse
import app.vela.ui.camera.CameraBrowseHost
import app.vela.ui.camera.CameraViewer
import app.vela.ui.camera.PinnedCameras
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * The camera pins (SPEC 4.9c). A road camera is a round badge, blue with live video and orange with still pictures, gray when its video
 * failed in this session. A view that is no road is a rounded square with its own glyph, in a layer above, so a road camera or a place
 * name never pushes it off the map. A pinned camera carries a dark dot. The open one is drawn larger over a halo that breathes.
 */
internal object TrafficCameraMapLayer {
    private const val SRC = "vela-trafficcams-src"
    private const val ROADS = "vela-trafficcams"
    private const val VIEWS = "vela-trafficcams-views"
    private const val OPEN_SRC = "vela-trafficcams-open-src"
    private const val HALO = "vela-trafficcams-halo"
    private const val OPEN = "vela-trafficcams-open"

    /** The camera's row on each feature, for the tap handler. */
    const val INDEX_PROP = "vela_trafficcam"
    private const val IMG_PROP = "img"
    private const val LIVE_PROP = "live"
    private const val VIEW_PROP = "view"
    private const val TINT_PROP = "tint"
    private const val IMG = "vela-trafficcam-"
    private const val PIN_DP = 26f

    private const val LIVE_TINT = 0xFF1A73E8.toInt()
    private const val STILL_TINT = 0xFFE8710A.toInt()
    private const val FAILED_TINT = 0xFF8A9099.toInt()

    /** The place pins' own colors: beaches and nature the teal of schools, cities the violet of sights, airports and railways the blue of transit. */
    private fun viewTint(category: String): Int = android.graphics.Color.parseColor(
        PoiIcons.colorFor(when (category) { "beach_nature" -> "edu"; "city_street" -> "culture"; "airport", "rail" -> "transit"; else -> "civic" }),
    )

    private fun tint(c: TrafficCamera): Int = if (c.category != "traffic") viewTint(c.category) else if (c.live) LIVE_TINT else STILL_TINT

    private fun kind(c: TrafficCamera): String =
        if (c.category != "traffic") c.category else if (CameraStreamHealth.failed(c.url)) "failed" else if (c.live) "live" else "still"

    /** An empty list takes the pins off the map. */
    fun apply(style: Style, cameras: List<TrafficCamera>, pinned: Set<String>) {
        val standing = style.getSourceAs<GeoJsonSource>(SRC)
        if (cameras.isEmpty()) {
            if (standing != null) remove(style, SRC, VIEWS, ROADS)
            return
        }
        val fc = FeatureCollection.fromFeatures(
            cameras.map { c ->
                Feature.fromGeometry(Point.fromLngLat(c.lng, c.lat)).apply {
                    addNumberProperty(INDEX_PROP, c.index)
                    addStringProperty(IMG_PROP, image(style, c, c.url in pinned))
                    addBooleanProperty(LIVE_PROP, c.live)
                    addBooleanProperty(VIEW_PROP, c.category != "traffic")
                }
            },
        )
        if (standing != null) { standing.setGeoJson(fc); return }
        style.addSource(GeoJsonSource(SRC, fc))
        val roads = SymbolLayer(ROADS, SRC).apply {
            minZoom = TrafficCameras.MIN_ZOOM.toFloat()
            setFilter(Expression.not(Expression.get(VIEW_PROP)))
            setProperties(
                PropertyFactory.iconImage(Expression.get(IMG_PROP)),
                PropertyFactory.iconSize(SIZE),
                // Below z14 a pin gives way to one already placed, live video first, so a highway with a camera every few hundred meters stays readable.
                PropertyFactory.iconAllowOverlap(Expression.step(Expression.zoom(), Expression.literal(false), Expression.stop(14f, true))),
                PropertyFactory.iconPadding(
                    Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(11f, 30f), Expression.stop(12f, 18f), Expression.stop(13f, 8f), Expression.stop(14f, 3f)),
                ),
                PropertyFactory.symbolSortKey(Expression.switchCase(Expression.get(LIVE_PROP), Expression.literal(0f), Expression.literal(1f))),
            )
        }
        val views = SymbolLayer(VIEWS, SRC).apply {
            minZoom = TrafficCameras.VIEWS_MIN_ZOOM.toFloat()
            setFilter(Expression.get(VIEW_PROP))
            setProperties(PropertyFactory.iconImage(Expression.get(IMG_PROP)), PropertyFactory.iconSize(SIZE), PropertyFactory.iconAllowOverlap(true))
        }
        style.place(roads, MapLayerOrder.trafficCameras(StyleStack(style)))
        style.addLayerAbove(views, ROADS)
        // The open camera's own layers stay on top of pins that came back.
        for (id in listOf(HALO, OPEN)) style.getLayer(id)?.let { style.removeLayer(it); style.addLayerAbove(it, if (id == HALO) VIEWS else HALO) }
    }

    private val SIZE = Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(8f, 0.65f), Expression.stop(11f, 0.65f), Expression.stop(14f, 0.8f), Expression.stop(17f, 1f))

    /** The open camera's pin, 1.5 times as large over a halo; null takes it away. */
    fun open(style: Style, camera: TrafficCamera?) {
        if (style.getSource(OPEN_SRC) != null) remove(style, OPEN_SRC, OPEN, HALO)
        if (camera == null) return
        val f = Feature.fromGeometry(Point.fromLngLat(camera.lng, camera.lat)).apply {
            addStringProperty(IMG_PROP, image(style, camera, pinned = false, open = true))
            addStringProperty(TINT_PROP, String.format("#%06X", tint(camera) and 0xFFFFFF))
        }
        style.addSource(GeoJsonSource(OPEN_SRC, f))
        val halo = CircleLayer(HALO, OPEN_SRC).apply {
            setProperties(
                PropertyFactory.circleColor(Expression.toColor(Expression.get(TINT_PROP))),
                PropertyFactory.circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(8f, 18f), Expression.stop(17f, 28f))),
                PropertyFactory.circleBlur(0.35f),
                PropertyFactory.circleOpacity(HALO_LOW),
            )
            circleOpacityTransition = TransitionOptions(PULSE_MS, 0L)
        }
        val pin = SymbolLayer(OPEN, OPEN_SRC).apply {
            setProperties(
                PropertyFactory.iconImage(Expression.get(IMG_PROP)),
                PropertyFactory.iconSize(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(11f, 0.98f), Expression.stop(14f, 1.2f), Expression.stop(17f, 1.5f))),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            )
        }
        val under = listOf(VIEWS, ROADS).firstOrNull { style.getLayer(it) != null }
        if (under != null) style.addLayerAbove(halo, under) else style.place(halo, MapLayerOrder.trafficCameras(StyleStack(style)))
        style.addLayerAbove(pin, HALO)
    }

    const val PULSE_MS = 800L
    private const val HALO_LOW = 0.25f
    private const val HALO_HIGH = 0.6f

    /** One half of the halo's breath; the change itself eases on the map's side. */
    fun breathe(style: Style, high: Boolean) {
        style.getLayer(HALO)?.setProperties(PropertyFactory.circleOpacity(if (high) HALO_HIGH else HALO_LOW))
    }

    private fun remove(style: Style, source: String, vararg layers: String) {
        for (l in layers) runCatching { style.removeLayer(l) }
        runCatching { style.removeSource(source) }
    }

    /** The style's image for [c], drawn the first time it is needed. */
    private fun image(style: Style, c: TrafficCamera, pinned: Boolean, open: Boolean = false): String {
        val kind = kind(c)
        val id = IMG + kind + (if (open) "-open" else if (pinned) "-pinned" else "")
        if (style.getImage(id) == null) style.addImage(id, badge(if (kind == "failed") FAILED_TINT else tint(c), pinned, open, c.category.takeIf { it != "traffic" }, dim = kind == "failed"))
        return id
    }

    private fun badge(tint: Int, pinned: Boolean, open: Boolean, category: String?, dim: Boolean): Bitmap {
        val metrics = Resources.getSystem().displayMetrics
        // The open pin is drawn 1.5 times as large, so its image has the pixels for it.
        val s = (PIN_DP * metrics.density * (if (open) 1.5f else 1f)).toInt().coerceAtLeast(20)
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        // MapLibre scales an image by its bitmap density: pin it to the screen's.
        bmp.density = (metrics.densityDpi * (if (open) 1.5f else 1f)).toInt()
        val c = Canvas(bmp)
        c.scale(s / 44f, s / 44f) // the badge is drawn in a 44 unit square
        val layer = if (dim) c.saveLayerAlpha(0f, 0f, 44f, 44f, 150) else -1
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        val field = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint }
        val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
        val inset = if (open) 7f else 4f
        if (category != null) {
            c.drawRoundRect(0f, 0f, 44f, 44f, 11f, 11f, shade)
            c.drawRoundRect(1.5f, 1.5f, 42.5f, 42.5f, 10f, 10f, white)
            c.drawRoundRect(inset, inset, 44f - inset, 44f - inset, 8f, 8f, field)
            CameraCategoryGlyphs.draw(c, category)
        } else {
            c.drawCircle(22f, 22f, 22f, shade)
            c.drawCircle(22f, 22f, 20.5f, white)
            c.drawCircle(22f, 22f, 22f - inset, field)
            // A camera on a post.
            c.drawRoundRect(RectF(11f, 17f, 28f, 26f), 2f, 2f, white)
            c.drawCircle(29.5f, 21.5f, 4f, white)
            c.drawCircle(29.5f, 21.5f, 1.9f, field)
            val arm = Paint(white).apply { strokeWidth = 2.4f; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
            c.drawLine(16f, 26f, 16f, 32f, arm)
            c.drawLine(11f, 32f, 21f, 32f, arm)
        }
        if (layer >= 0) c.restoreToCount(layer)
        if (pinned) {
            c.drawCircle(35.5f, 8.5f, 7f, white)
            c.drawCircle(35.5f, 8.5f, 4.6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF202124.toInt() })
        }
        return bmp
    }

    /** Moves a camera under the sheet, or off the screen, into the strip above the sheet, at the same zoom. A sheet as tall as the map moves nothing. */
    fun bringAboveSheet(map: MapLibreMap, camera: TrafficCamera, sheetPx: Float, density: Float) {
        val w = map.width
        val h = map.height
        if (w <= 0f || h <= 0f || sheetPx <= 0f || sheetPx >= h * 0.8f) return
        val p = map.projection.toScreenLocation(LatLng(camera.lat, camera.lng))
        val to = stripShift(p.x, p.y, w, h, sheetPx, density) ?: return
        map.easeCamera(CameraUpdateFactory.newLatLng(map.projection.fromScreenLocation(PointF(w / 2f + to.first, h / 2f + to.second))), 450)
    }

    /** Flies to a place at [zoom], into the strip above a sheet [sheetPx] tall. */
    fun goTo(map: MapLibreMap, lat: Double, lng: Double, zoom: Double, sheetPx: Float) {
        // The middle of the map goes half a sheet south of the place, at the size a pixel will have there.
        val meters = map.projection.getMetersPerPixelAtLatitude(lat) * Math.pow(2.0, map.cameraPosition.zoom - zoom)
        val south = (sheetPx / 2) * meters / 111_320.0
        map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng((lat - south).coerceIn(-85.0, 85.0), lng), zoom), 900)
    }

    /** How far the middle of the map moves so that a pin at ([x], [y]) stands in the strip above the sheet; null when it already does. */
    internal fun stripShift(x: Float, y: Float, w: Float, h: Float, sheet: Float, density: Float): Pair<Float, Float>? {
        val top = 90f * density
        val bottom = h - sheet - 28f * density
        if (bottom <= top) return null
        val sideOk = x in (24f * density)..(w - 24f * density)
        if (sideOk && y in top..bottom) return null
        return (if (sideOk) 0f else x - w / 2f) to y - (top + bottom) / 2f
    }
}

/** Keeps the pins in step with the list and the style, and shows the opened camera. The list is read inside a snapshot flow, so a new one never recomposes the map view. */
@Composable
internal fun TrafficCameraEffect(style: Style?, map: MapLibreMap?) {
    val context = LocalContext.current
    LaunchedEffect(style) {
        if (style == null) return@LaunchedEffect
        snapshotFlow {
            val kind = CameraBrowse.pinCategory.value // a kind picked in the browse list narrows the pins to it
            val cameras = TrafficCamerasShown.list.value.let { all -> if (kind == null) all else all.filter { it.category == kind } }
            Triple(cameras, PinnedCameras.list.value.map { it.url }, CameraStreamHealth.changes.intValue)
        }.collect { (cameras, pinned) -> runCatching { TrafficCameraMapLayer.apply(style, cameras, pinned.toSet()) } }
    }
    val camera = TrafficCamerasShown.opened.value
    LaunchedEffect(style, camera?.url) {
        if (style == null) return@LaunchedEffect
        runCatching { TrafficCameraMapLayer.open(style, camera) }
        val still = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        var high = true
        while (camera != null && !still) {
            AppVisibility.foreground.first { it }
            if (!style.isFullyLoaded) return@LaunchedEffect // a new style draws it again
            runCatching { TrafficCameraMapLayer.breathe(style, high) }
            high = !high
            delay(TrafficCameraMapLayer.PULSE_MS)
        }
    }
    if (map != null) CameraBrowseHost(
        here = { TrafficCamerasShown.here() },
        center = { map.cameraPosition.target?.let { Place(it.latitude, it.longitude) } },
        goTo = { lat, lng, zoom, sheetPx -> TrafficCameraMapLayer.goTo(map, lat, lng, zoom, sheetPx) },
    )
    if (camera != null) CameraViewer(camera) { sheetPx ->
        if (map != null && sheetPx > 0f) TrafficCameraMapLayer.bringAboveSheet(map, camera, sheetPx, context.resources.displayMetrics.density)
    }
}
