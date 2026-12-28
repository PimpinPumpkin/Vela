package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.res.stringResource
import app.vela.R
import app.vela.core.data.transit.StopAlerts
import app.vela.core.data.transit.Transitous
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.ui.StopAlertsPref
import app.vela.ui.TransitLayer
import app.vela.ui.VelaDialog
import app.vela.ui.place.AlertList
import app.vela.ui.place.StopAlertSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/** The alert signs on the map and the one that is open. A holder, not map state, like [BikeShareTripsShown]: MapScreen takes no new parameter. */
internal object TransitAlertsShown {
    val signs = mutableStateOf<List<StopAlerts.OnMap>>(emptyList())
    val opened = mutableStateOf<StopAlerts.OnMap?>(null)
}

/**
 * Service alerts on the transit map (SPEC 8, Service alerts): while the transit lines are shown and the map is at [MIN_ZOOM] or closer, a
 * sign on each stop an alert names and on each drawn line one names. Same feeds and same kept replies as a stop's page. Not in a drive.
 *
 * Call [bind] from the view model's `init`.
 */
internal class TransitAlertSigns(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MapUiState>,
    private val settleMs: Long = 500L,
    private val ask: suspend (DoubleArray, Map<String, LatLng>) -> List<StopAlerts.OnMap>? = { b, lines -> StopAlertSource.onMap(b[0], b[1], b[2], b[3], lines) },
) {
    private var view: DoubleArray? = null
    private var box: DoubleArray? = null
    private val requests = ViewFetch(scope)

    private fun wanted() = StopAlertsPref.on.value && TransitLayer.on.value && !state.value.navigating

    fun bind() {
        scope.launch {
            combine(snapshotFlow { StopAlertsPref.on.value && TransitLayer.on.value }, state.map { it.navigating }.distinctUntilChanged(), state.map { it.transitLines }.distinctUntilChanged()) { on, nav, lines -> Triple(on, nav, lines) }
                .distinctUntilChanged()
                .collect { box = null; view?.let { v -> onViewport(v[0], v[1], v[2], v[3], v[4]) } }
        }
    }

    fun onViewport(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        view = doubleArrayOf(south, west, north, east, zoom)
        if (!wanted() || zoom < MIN_ZOOM) {
            box = null
            requests.cancel()
            show(emptyList())
            return
        }
        box?.let { b -> if (BikeShareStations.covers(b, south, west, north, east)) return }
        if (app.vela.core.data.LowDataMode.enabled || state.value.offline) return
        requests.ask(settleMs, send = send@{
            val v = view ?: return@send false
            val b = BikeShareStations.padded(v[0], v[1], v[2], v[3])
            val got = ask(b, linesIn(state.value.transitLines, b)) ?: return@send false
            if (!wanted()) return@send false
            box = b
            Log.i("VelaTransit", "service alerts on the map: ${got.size}")
            show(got)
            true
        }, landed = {
            val b = box
            val nv = view
            if (b != null && nv != null && !BikeShareStations.covers(b, nv[0], nv[1], nv[2], nv[3])) onViewport(nv[0], nv[1], nv[2], nv[3], nv[4])
        })
    }

    private fun show(next: List<StopAlerts.OnMap>) {
        if (next != TransitAlertsShown.signs.value) TransitAlertsShown.signs.value = next
    }

    companion object {
        const val MIN_ZOOM = 12.0

        /** Each line drawn in box [b] by its label, with the middle of its longest piece there: where its sign goes. */
        internal fun linesIn(lines: List<Transitous.MapLine>, b: DoubleArray): Map<String, LatLng> {
            val best = HashMap<String, Pair<Double, LatLng>>()
            for (l in lines) {
                val mid = middle(l.points) ?: continue
                if (mid.lat !in b[0]..b[2] || mid.lng !in b[1]..b[3]) continue
                val m = l.points.zipWithNext().sumOf { (p, q) -> p.distanceTo(q) }
                for ((label, _) in l.labels) if (m > (best[label]?.first ?: -1.0)) best[label] = m to mid
            }
            return best.mapValues { it.value.second }
        }

        /** The point halfway along [p]. */
        internal fun middle(p: List<LatLng>): LatLng? {
            if (p.size < 2) return p.firstOrNull()
            var left = p.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) } / 2
            for ((a, b) in p.zipWithNext()) {
                val d = a.distanceTo(b)
                if (d >= left && d > 0) return LatLng(a.lat + (b.lat - a.lat) * left / d, a.lng + (b.lng - a.lng) * left / d)
                left -= d
            }
            return p.last()
        }
    }
}

/** The signs' own source and layer: an amber triangle, beside a stop's icon or on a line. An empty list takes them off. */
internal object TransitAlertLayer {
    private const val SRC = "vela-transit-alerts-src"
    private const val LAYER = "vela-transit-alerts"
    private const val IMG = "vela-transit-alert"
    /** The sign's id on each feature, for the tap handler. */
    const val ID_PROP = "vela_transit_alert"

    fun apply(style: Style, signs: List<StopAlerts.OnMap>) {
        val standing = style.getSourceAs<GeoJsonSource>(SRC)
        if (signs.isEmpty()) {
            if (standing != null) { runCatching { style.removeLayer(LAYER) }; runCatching { style.removeSource(SRC) } }
            return
        }
        val fc = FeatureCollection.fromFeatures(
            signs.map { s -> Feature.fromGeometry(Point.fromLngLat(s.lng, s.lat)).apply { addStringProperty(ID_PROP, s.id); addBooleanProperty("line", s.line) } },
        )
        if (standing != null) { standing.setGeoJson(fc); return }
        if (style.getImage(IMG) == null) style.addImage(IMG, sign())
        style.addSource(GeoJsonSource(SRC, fc))
        style.place(SymbolLayer(LAYER, SRC).apply { minZoom = TransitAlertSigns.MIN_ZOOM.toFloat() }.withProperties(
            PropertyFactory.iconImage(IMG),
            PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
            // Beside a stop's icon, on a line.
            PropertyFactory.iconOffset(Expression.switchCase(Expression.get("line"), Expression.literal(arrayOf<Any>(0f, 0f)), Expression.literal(arrayOf<Any>(9f, -9f)))),
            PropertyFactory.iconSize(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(12f, 0.7f), Expression.stop(16f, 1f))),
        ), MapLayerOrder.transitAlerts(StyleStack(style)))
    }

    private fun sign(): Bitmap {
        val metrics = android.content.res.Resources.getSystem().displayMetrics
        val s = (22f * metrics.density).toInt().coerceAtLeast(20)
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        // MapLibre scales an image by its bitmap density: pin it to the screen's.
        bmp.density = metrics.densityDpi
        val c = Canvas(bmp)
        val f = s.toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun triangle(color: Int, top: Float, side: Float, bottom: Float) =
            c.drawPath(Path().apply { moveTo(f / 2, f * top); lineTo(f * (1 - side), f * bottom); lineTo(f * side, f * bottom); close() }, p.apply { this.color = color })
        triangle(0xFFFFFFFF.toInt(), 0.03f, 0f, 0.96f)
        triangle(0xFFF9AB00.toInt(), 0.18f, 0.12f, 0.88f)
        p.color = 0xFF3C4043.toInt()
        c.drawRoundRect(f * 0.455f, f * 0.4f, f * 0.545f, f * 0.66f, f * 0.04f, f * 0.04f, p)
        c.drawCircle(f / 2, f * 0.76f, f * 0.055f, p)
        return bmp
    }
}

/** Keeps the signs in step with the list and the style, and shows the opened one. The list is read inside a snapshot flow, so it never recomposes the map view. */
@Composable
internal fun TransitAlertEffect(style: Style?) {
    LaunchedEffect(style) {
        if (style == null) return@LaunchedEffect
        snapshotFlow { TransitAlertsShown.signs.value }.collect { runCatching { TransitAlertLayer.apply(style, it) } }
    }
    val open = TransitAlertsShown.opened.value ?: return
    val context = androidx.compose.ui.platform.LocalContext.current
    VelaDialog(
        onDismissRequest = { TransitAlertsShown.opened.value = null },
        title = if (open.line) stringResource(R.string.transit_alert_line, open.title) else open.title,
        confirmText = stringResource(R.string.place_close),
        onConfirm = { TransitAlertsShown.opened.value = null },
        dismissText = stringResource(R.string.transit_alert_off),
        onDismiss = { StopAlertsPref.set(context, false); TransitAlertsShown.opened.value = null },
        dismissLowEmphasis = true,
    ) { AlertList(open.alerts, open.id, MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onSurfaceVariant) }
}
