package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.vela.core.hazard.Hazard
import app.vela.core.hazard.HazardBadge
import app.vela.core.hazard.HazardPolicy
import app.vela.core.hazard.HazardSnapshot
import app.vela.core.hazard.HazardText
import app.vela.core.model.LatLng
import app.vela.data.HazardFeed
import app.vela.ui.WeatherHazards
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng as MLLatLng
import org.maplibre.android.geometry.LatLngBounds as MLLatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

private const val HAZARD_SRC = "vela-hazard-src"
private const val HAZARD_BADGE_LAYER = "vela-hazard-badge"
private const val HAZARD_SEL_SRC = "vela-hazard-sel-src"
private const val HAZARD_SEL_LINE_LAYER = "vela-hazard-sel-line"
private const val HAZARD_SEL_HALO_LAYER = "vela-hazard-sel-halo"
private const val HAZARD_IMG_PREFIX = "vela-hazard-" // + "dark-" or "light-" + the badge's key: "dark-flood-severe"
internal const val HAZARD_PINK = "#FAD2CF" // marker, label and sheet icon on dark
private const val HAZARD_ROUTE_YELLOW = "#F9AB00" // the marker on a far route
private const val HAZARD_RED = "#D93025" // the marker on light
private const val HAZARD_LABEL_RED = "#C5221F"
private const val HAZARD_OUTLINE_RED = "#EA4335"
private const val HAZARD_MIN_ZOOM = 9.9 // no markers on a wider view

private var lastBadgeKey: String? = null // the selected alert the badges were built for
private var lastHazards: List<Hazard>? = null
private var lastSelectedHazard: Hazard? = null

/**
 * Weather warnings on the map (SPEC 4.9b): a marker with the warning's name for each one in view, the outline of the opened one,
 * and the camera's flight to it. Nothing is drawn on a drive. The feed is read only while the map is in the foreground.
 */
@Composable
internal fun WeatherHazardEffects(map: MapLibreMap?, style: Style?, dark: Boolean, nav: Boolean) {
    val density = LocalDensity.current.density
    val on = WeatherHazards.on.value
    val shown = when {
        !on || nav -> HazardSnapshot.EMPTY
        HazardFeed.planning.value -> HazardFeed.routeMap
        else -> HazardFeed.homeMap
    }
    val selected = HazardFeed.selected.value?.current
    LaunchedEffect(shown, selected, style, dark) {
        val s = style ?: return@LaunchedEffect
        runCatching { if (s.isFullyLoaded) ensureHazardLayers(s, shown, selected, dark, density) }
    }
    HazardCameraFit(map, selected, density, nav)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            HazardFeed.onForeground()
            HazardFeed.startPolling()
            try { kotlinx.coroutines.awaitCancellation() } finally { HazardFeed.stopPolling() }
        }
    }
}

/** Opens the warning whose marker is under [p] (within [r] pixels). False when there is none. A tap elsewhere closes an open one. */
internal fun tapWeatherHazard(map: MapLibreMap, p: PointF, r: Float): Boolean {
    if (map.style?.getLayer(HAZARD_BADGE_LAYER) == null) return false
    val hit = runCatching { map.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), HAZARD_BADGE_LAYER) }.getOrDefault(emptyList())
        .filter { it.hasProperty("hid") }
        .minByOrNull { f -> (f.geometry() as? Point)?.let { val s = map.projection.toScreenLocation(MLLatLng(it.latitude(), it.longitude())); (s.x - p.x) * (s.x - p.x) + (s.y - p.y) * (s.y - p.y) } ?: Float.MAX_VALUE }
    if (hit == null) { HazardFeed.dismiss(); return false }
    val at = hit.geometry() as? Point ?: return false
    HazardFeed.select(hit.getStringProperty("hid"), at.latitude(), at.longitude(), fromRoute = HazardFeed.planning.value)
    return true
}

/**
 * A selected alert fits the camera to its outline in the strip the alert sheet leaves clear . One fit per alert, and once more when its outline arrives (the zone
 * shapes of an NWS alert load after the tap). An alert with no outline centers on its point.
 */
@Composable
private fun HazardCameraFit(map: MapLibreMap?, hazard: Hazard?, density: Float, nav: Boolean) {
    // An alert opened from the route preview gives the route's view back when it closes.
    val routeView = remember { arrayOfNulls<CameraPosition>(1) }
    LaunchedEffect(map, hazard?.id, hazard?.polygons?.isNotEmpty()) {
        val m = map ?: return@LaunchedEffect
        if (hazard == null) {
            if (!nav) routeView[0]?.let { m.animateCamera(CameraUpdateFactory.newCameraPosition(it), 500) }
            routeView[0] = null
        } else if (routeView[0] == null && HazardFeed.selected.value?.fromRoute == true) routeView[0] = m.cameraPosition
        val h = hazard ?: return@LaunchedEffect
        runCatching {
            val landscape = m.width > m.height
            val side = (32 * density).toInt()
            val top = (96 * density).toInt()
            val left = if (landscape) (HAZARD_SHEET_LANDSCAPE_WIDTH.value * density).toInt() + side else side
            val bottom = if (landscape) side else (m.height * HAZARD_SHEET_FRAC).toInt() + side
            val builder = MLLatLngBounds.Builder()
            var n = 0
            for (poly in h.polygons) for (ring in poly) for (p in ring) { builder.include(MLLatLng(p.lat, p.lng)); n++ }
            val pt = h.representativePoint()
            if (n >= 3) {
                val bounds = builder.build()
                val cp = m.getCameraForLatLngBounds(bounds, intArrayOf(left, top, side, bottom))
                if (cp != null) {
                    // Never closer than a county-sized view: a small outline still shows its surroundings.
                    val z = minOf(cp.zoom, 14.0)
                    m.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(cp).zoom(z).build()), 500)
                }
            } else if (pt != null) {
                m.animateCamera(CameraUpdateFactory.newLatLngZoom(MLLatLng(pt.lat, pt.lng), 10.5), 500)
            }
        }
    }
}

private fun ensureHazardLayers(
    style: Style,
    snapshot: HazardSnapshot,
    selected: Hazard?,
    dark: Boolean,
    dp: Float,
) {
    val list = snapshot.hazards
    val src = style.getSourceAs<GeoJsonSource>(HAZARD_SRC)
    if (list.isEmpty()) {
        if (src != null) {
            runCatching { style.removeLayer(HAZARD_BADGE_LAYER) }
            if (lastHazards != null) src.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        }
        runCatching { style.removeLayer(HAZARD_SEL_HALO_LAYER) }
        runCatching { style.removeLayer(HAZARD_SEL_LINE_LAYER) }
        if (lastSelectedHazard != null) style.getSourceAs<GeoJsonSource>(HAZARD_SEL_SRC)?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        lastHazards = null
        lastSelectedHazard = null
        return
    }
    ensureHazardBadgeBitmap(style, dp, dark)
    val badgeKey = selected?.id
    if (src == null || list !== lastHazards || badgeKey != lastBadgeKey) {
        lastBadgeKey = badgeKey
        // One marker per warning per spot: a national feed sends one alert per zone, and their markers and
        // labels piled up along one shore (HazardPolicy.mapBadges). "o" keeps the worst alert's label first.
        val badges = HazardPolicy.mapBadges(list)
        val features = ArrayList<Feature>(badges.size)
        badges.forEachIndexed { i, b ->
            val h = b.hazard
            features.add(
                Feature.fromGeometry(Point.fromLngLat(b.point.lng, b.point.lat)).apply {
                    addStringProperty("hid", h.id)
                    addStringProperty("t", HazardText.title(h))
                    addStringProperty("img", HazardBadge.imageKey(h))
                    addStringProperty("a", b.area)
                    addNumberProperty("o", i)
                    // The far route's marker and the opened alert show at the zoom their own fit chose.
                    addNumberProperty("z", if (h.id == badgeKey || h.title.isEmpty()) 0.0 else maxOf(b.minZoom, HAZARD_MIN_ZOOM))
                },
            )
        }
        val fc = FeatureCollection.fromFeatures(features)
        if (src == null) {
            style.addSource(GeoJsonSource(HAZARD_SRC, fc, GeoJsonOptions().withMaxZoom(14)))
        } else {
            src.setGeoJson(fc)
        }
        lastHazards = list
    }

    // Two lines: both pink on the dark map, red over gray on the light one.
    fun ink(hex: String) = Expression.FormatOption.formatTextColor(Expression.color(android.graphics.Color.parseColor(hex)))
    val areaInk = if (dark) HAZARD_PINK else "#5F6368"
    val icon = Expression.concat(Expression.literal(HAZARD_IMG_PREFIX + (if (dark) "dark-" else "light-")), Expression.get("img"))
    val label = Expression.format(
        Expression.formatEntry(Expression.get("t"), ink(if (dark) HAZARD_PINK else HAZARD_LABEL_RED)),
        Expression.formatEntry(Expression.literal("\n")),
        Expression.formatEntry(
            Expression.get("a"),
            Expression.FormatOption.formatFontScale(0.86),
            ink(areaInk),
        ),
    )
    val halo = if (dark) "#1C2A40" else "#FFFFFF"
    val iconAlpha = if (snapshot.stale) 0.6f else 1f
    val existing = style.getLayer(HAZARD_BADGE_LAYER) as? SymbolLayer
    if (existing != null) {
        existing.setProperties(PropertyFactory.iconImage(icon), PropertyFactory.textField(label), PropertyFactory.textHaloColor(halo), PropertyFactory.iconOpacity(iconAlpha))
    } else {
        val badge = SymbolLayer(HAZARD_BADGE_LAYER, HAZARD_SRC).withProperties(
            PropertyFactory.iconImage(icon),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconOpacity(iconAlpha),
            PropertyFactory.textField(label),
            PropertyFactory.textFont(arrayOf("Noto Sans Medium")),
            PropertyFactory.textSize(13f),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_LEFT),
            PropertyFactory.textJustify(Property.TEXT_JUSTIFY_LEFT),
            PropertyFactory.textOffset(arrayOf(1.15f, 0f)),
            PropertyFactory.textMaxWidth(12f),
            // The marker always draws; its label gives way when it would cover another alert's label or a
            // name already placed, so labels never print over each other (worst alert placed first).
            PropertyFactory.textAllowOverlap(false),
            PropertyFactory.textIgnorePlacement(false),
            PropertyFactory.textOptional(true),
            PropertyFactory.symbolSortKey(Expression.get("o")),
            PropertyFactory.textHaloColor(halo),
            PropertyFactory.textHaloWidth(1.0f),
        )
        // A further marker of the same warning (one per zone) joins only once it has room beside the earlier ones.
        badge.setFilter(Expression.lte(Expression.get("z"), Expression.zoom()))
        // Furniture is never covered by a label: below the lowest camera badge, claim,
        // visible traffic-light, or ambient POI layer when one exists (the cross-street bubble
        // rule), else under pins. The visible vela-controls layer draws the traffic lights and
        // stop icons, so the alert marker and its label sit under it and can never cover one.
        val under = style.layers.firstOrNull {
            it.id in MapLayerOrder.CAMERA_BADGES || it.id == MapLayerOrder.CONTROLS_CLAIM || it.id == MapLayerOrder.CONTROLS || it.id == MapLayerOrder.AMBIENT || it.id == MapLayerOrder.MARKERS
        }?.id
        if (under != null) style.addLayerBelow(badge, under) else style.addLayer(badge)
    }
    ensureSelectedHazardLayers(style, selected, dark)
}

private fun ensureSelectedHazardLayers(style: Style, selected: Hazard?, dark: Boolean) {
    val selSrc = style.getSourceAs<GeoJsonSource>(HAZARD_SEL_SRC)
    if (selected == null || selected.polygons.isEmpty()) {
        if (selSrc != null) selSrc.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        lastSelectedHazard = null
        return
    }
    if (selSrc == null || selected !== lastSelectedHazard) {
        val outline = hazardPolygonsToGeoJson(selected.polygons)
        val features = ArrayList<Feature>(2)
        if (outline != null) features.add(Feature.fromGeometry(outline).apply { addStringProperty("kind", "outline") })
        selected.representativePoint()?.let { pt ->
            features.add(Feature.fromGeometry(Point.fromLngLat(pt.lng, pt.lat)).apply { addStringProperty("kind", "halo") })
        }
        val fc = FeatureCollection.fromFeatures(features)
        if (selSrc == null) {
            style.addSource(GeoJsonSource(HAZARD_SEL_SRC, fc, GeoJsonOptions().withMaxZoom(14)))
        } else {
            selSrc.setGeoJson(fc)
        }
        lastSelectedHazard = selected
    }
    fun kind(k: String) = Expression.eq(Expression.get("kind"), Expression.literal(k))
    if (style.getLayer(HAZARD_SEL_LINE_LAYER) == null) {
        val line = LineLayer(HAZARD_SEL_LINE_LAYER, HAZARD_SEL_SRC).apply {
            setFilter(kind("outline"))
            setProperties(
                PropertyFactory.lineColor(HAZARD_OUTLINE_RED),
                PropertyFactory.lineWidth(1.2f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        }
        addHazardPolygonLayer(style, line)
    }
    if (style.getLayer(HAZARD_SEL_HALO_LAYER) == null) {
        val halo = CircleLayer(HAZARD_SEL_HALO_LAYER, HAZARD_SEL_SRC).apply {
            setFilter(kind("halo"))
            setProperties(
                PropertyFactory.circleColor(if (dark) HAZARD_PINK else HAZARD_RED),
                PropertyFactory.circleOpacity(0.24f),
                PropertyFactory.circleRadius(20.5f),
            )
        }
        if (style.getLayer(HAZARD_BADGE_LAYER) != null) style.addLayerBelow(halo, HAZARD_BADGE_LAYER) else style.addLayer(halo)
    }
}

/** The outline goes under the whole route stack: its other routes and its outlines sit under the main line. */
private fun addHazardPolygonLayer(style: Style, layer: org.maplibre.android.style.layers.Layer) {
    val route = style.layers.firstOrNull { it.id.startsWith(MapLayerOrder.ROUTE) || it.id.startsWith(MapLayerOrder.ALT_ROUTE) }?.id
    if (route != null) style.addLayerBelow(layer, route) else style.addLayer(layer)
}

private fun hazardPolygonsToGeoJson(polygons: List<List<List<LatLng>>>): org.maplibre.geojson.Geometry? {
    val mlPolys = polygons.mapNotNull { rings ->
        val mlRings = rings.mapNotNull { ring ->
            if (ring.size < 3) null else ring.map { Point.fromLngLat(it.lng, it.lat) }
        }
        if (mlRings.isEmpty()) null else org.maplibre.geojson.Polygon.fromLngLats(mlRings)
    }
    return when (mlPolys.size) {
        0 -> null
        1 -> mlPolys[0]
        else -> org.maplibre.geojson.MultiPolygon.fromPolygons(mlPolys)
    }
}

/**
 * The warning's marker, drawn as a vector, the alert type's glyph on a disc: on dark a pale pink disc of 20 dp with a dark glyph
 * and no rim, on light the level's red with a white rim and glyph. The Moderate images are the far route's yellow marker: no
 * Moderate alert is marked on the browse map.
 */
private fun ensureHazardBadgeBitmap(style: Style, dp: Float, dark: Boolean) {
    val prefix = HAZARD_IMG_PREFIX + if (dark) "dark-" else "light-"
    if (style.getImage(prefix + HazardBadge.KEYS.first()) != null) return
    val darkGlyph = android.graphics.Color.parseColor("#202124")
    for (key in HazardBadge.KEYS) {
        val onRoute = key.endsWith("moderate")
        val fill = if (onRoute) HAZARD_ROUTE_YELLOW else if (dark) HAZARD_PINK else HazardBadge.colorOf(key)
        val plain = dark && !onRoute
        style.addImage(prefix + key, hazardBadgeBitmap(if (plain) dp * 20f / 24f else dp, key.substringBefore('-'),
            android.graphics.Color.parseColor(fill), if (dark || onRoute) darkGlyph else android.graphics.Color.WHITE, rim = !plain))
    }
}

private fun hazardBadgeBitmap(dp: Float, glyph: String, fill: Int, ink: Int, rim: Boolean): Bitmap {
    val sizePx = (24f * dp).toInt().coerceAtLeast(20)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val r = sizePx / 2f
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.style = Paint.Style.FILL
    p.color = android.graphics.Color.WHITE
    c.drawCircle(r, r, r, p)
    p.color = fill
    c.drawCircle(r, r, if (rim) r - 1.2f * dp else r, p)
    p.color = ink
    val s = sizePx.toFloat()
    when (glyph) {
        "flood" -> {
            p.style = Paint.Style.STROKE
            p.strokeCap = Paint.Cap.ROUND
            p.strokeWidth = (1.35f * dp).coerceAtLeast(1.2f)
            val w = s * 0.56f
            val x0 = r - w / 2f
            val amp = s * 0.065f
            val q = w / 8f
            for (dy in floatArrayOf(-0.19f, 0f, 0.19f)) {
                val y = r + s * dy
                val path = android.graphics.Path()
                path.moveTo(x0, y)
                for (k in 0 until 4) {
                    val xs = x0 + k * 2 * q
                    path.quadTo(xs + q, y + if (k % 2 == 0) -amp * 2 else amp * 2, xs + 2 * q, y)
                }
                c.drawPath(path, p)
            }
        }
        "winter" -> {
            p.style = Paint.Style.STROKE
            p.strokeCap = Paint.Cap.ROUND
            val mainW = (1.5f * dp).coerceAtLeast(1.4f)
            val arm = s * 0.27f
            val barb = s * 0.095f
            val bAt = arm * 0.60f
            for (i in 0 until 6) {
                val a = Math.toRadians(i * 60.0 - 90.0)
                val ca = kotlin.math.cos(a).toFloat()
                val sa = kotlin.math.sin(a).toFloat()
                p.strokeWidth = mainW
                c.drawLine(r, r, r + arm * ca, r + arm * sa, p)
                val bx = r + bAt * ca
                val by = r + bAt * sa
                p.strokeWidth = mainW * 0.85f
                for (da in doubleArrayOf(-0.68, 0.68)) {
                    val ba = a + da
                    c.drawLine(bx, by, bx + barb * kotlin.math.cos(ba).toFloat(), by + barb * kotlin.math.sin(ba).toFloat(), p)
                }
            }
        }
        "wind" -> {
            p.style = Paint.Style.STROKE
            p.strokeCap = Paint.Cap.ROUND
            p.strokeWidth = (1.45f * dp).coerceAtLeast(1.3f)
            val path = android.graphics.Path().apply {
                moveTo(s * 0.23f, s * 0.42f); lineTo(s * 0.65f, s * 0.42f)
                cubicTo(s * 0.76f, s * 0.42f, s * 0.76f, s * 0.27f, s * 0.64f, s * 0.28f)
                moveTo(s * 0.20f, s * 0.56f); lineTo(s * 0.74f, s * 0.56f)
                moveTo(s * 0.28f, s * 0.68f); lineTo(s * 0.60f, s * 0.68f)
                cubicTo(s * 0.71f, s * 0.68f, s * 0.71f, s * 0.80f, s * 0.59f, s * 0.79f)
            }
            c.drawPath(path, p)
        }
        "fire" -> {
            val path = android.graphics.Path().apply {
                moveTo(r, s * 0.20f)
                cubicTo(s * 0.68f, s * 0.36f, s * 0.74f, s * 0.56f, s * 0.68f, s * 0.68f)
                cubicTo(s * 0.63f, s * 0.77f, s * 0.56f, s * 0.80f, r, s * 0.80f)
                cubicTo(s * 0.38f, s * 0.80f, s * 0.30f, s * 0.70f, s * 0.32f, s * 0.56f)
                cubicTo(s * 0.34f, s * 0.44f, s * 0.44f, s * 0.34f, r, s * 0.20f)
                close()
            }
            c.drawPath(path, p)
        }
        "storm" -> {
            val path = android.graphics.Path().apply {
                moveTo(s * 0.56f, s * 0.20f)
                lineTo(s * 0.32f, s * 0.54f)
                lineTo(s * 0.50f, s * 0.54f)
                lineTo(s * 0.43f, s * 0.80f)
                lineTo(s * 0.69f, s * 0.45f)
                lineTo(s * 0.51f, s * 0.45f)
                close()
            }
            c.drawPath(path, p)
        }
        "heat" -> {
            c.drawCircle(r, r, s * 0.14f, p)
            p.style = Paint.Style.STROKE
            p.strokeCap = Paint.Cap.ROUND
            p.strokeWidth = (1.45f * dp).coerceAtLeast(1.3f)
            for (i in 0 until 8) {
                val a = Math.toRadians(i * 45.0)
                val ca = kotlin.math.cos(a).toFloat()
                val sa = kotlin.math.sin(a).toFloat()
                c.drawLine(r + s * 0.21f * ca, r + s * 0.21f * sa, r + s * 0.30f * ca, r + s * 0.30f * sa, p)
            }
        }
        else -> {
            val barW = (2.2f * dp).coerceAtLeast(2f)
            c.drawRoundRect(RectF(r - barW / 2f, sizePx * 0.26f, r + barW / 2f, sizePx * 0.58f), barW / 2f, barW / 2f, p)
            c.drawCircle(r, sizePx * 0.72f, (1.2f * dp).coerceAtLeast(1.1f), p)
        }
    }
    return bmp
}
