package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.incident.IncidentKind
import app.vela.core.incident.RoadIncident
import app.vela.ui.VelaDialog
import app.vela.ui.dpadHighlight
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * The road incident signs (SPEC 4.9a): one GeoJSON source and one symbol layer per [Tier], so closures and
 * crashes show from far out and the many roadworks only closer in. The signs do not depend on the theme.
 * An empty list takes the layers off the map.
 */
internal object RoadIncidentMapLayer {
    private const val SRC = "vela-incidents-src"
    /** The incident's id on each feature, for the tap handler. */
    const val ID_PROP = "vela_incident_id"
    private const val KIND_PROP = "kind"
    private const val ROUTE_PROP = "route"
    private const val IMG = "vela-incident-"
    private const val SIGN_DP = 26f

    /** One layer: its id, the zoom it starts at and the kinds it draws. */
    enum class Tier(val layer: String, val minZoom: Float, val kinds: Set<IncidentKind>) {
        /** The ones on the route shown, at every zoom and never dropped for a label. */
        ROUTE("vela-incidents-route", 0f, IncidentKind.entries.toSet()),
        ALL("vela-incidents-all", 14.5f, setOf(IncidentKind.HAZARD)),
        WORKS("vela-incidents-works", 13f, setOf(IncidentKind.LANE_CLOSURE, IncidentKind.CONSTRUCTION)),
        CLOSED("vela-incidents-closed", RoadIncidents.MIN_ZOOM.toFloat(), setOf(IncidentKind.CLOSURE, IncidentKind.ACCIDENT, IncidentKind.WEATHER)),
    }

    private var last: List<RoadIncident>? = null
    private var lastRoute: Set<String> = emptySet()

    private fun clear(style: Style) {
        Tier.entries.forEach { t -> runCatching { style.removeLayer(t.layer) } }
        runCatching { style.removeSource(SRC) }
        last = null
    }

    fun apply(style: Style, view: List<RoadIncident>, route: List<RoadIncident>) {
        val incidents = if (route.isEmpty()) view else (route + view).distinctBy { it.id }
        val onRoute = route.mapTo(HashSet()) { it.id }
        if (incidents.isEmpty()) {
            if (style.getSource(SRC) != null) clear(style)
            return
        }
        val standing = style.getSourceAs<GeoJsonSource>(SRC)
        if (incidents == last && onRoute == lastRoute && standing != null) return
        val fc = FeatureCollection.fromFeatures(
            incidents.map { i ->
                Feature.fromGeometry(Point.fromLngLat(i.lng, i.lat)).apply {
                    addStringProperty(ID_PROP, i.id)
                    addStringProperty(KIND_PROP, i.kind.key)
                    addBooleanProperty(ROUTE_PROP, i.id in onRoute)
                }
            },
        )
        last = incidents
        lastRoute = onRoute
        if (standing != null) { standing.setGeoJson(fc); return }
        val px = SIGN_DP * android.content.res.Resources.getSystem().displayMetrics.density
        for (k in IncidentKind.entries) if (style.getImage(IMG + k.key) == null) style.addImage(IMG + k.key, RoadIncidentSigns.bitmap(k, px))
        style.addSource(GeoJsonSource(SRC, fc))
        // Added bottom to top, so a closure sign draws over a roadworks sign beside it.
        for (t in Tier.entries) {
            val layer = SymbolLayer(t.layer, SRC).apply {
                minZoom = t.minZoom
                setFilter(
                    Expression.all(
                        Expression.eq(Expression.get(ROUTE_PROP), Expression.literal(t == Tier.ROUTE)),
                        Expression.any(*t.kinds.map { Expression.eq(Expression.get(KIND_PROP), Expression.literal(it.key)) }.toTypedArray()),
                    ),
                )
                setProperties(
                    PropertyFactory.iconImage(Expression.concat(Expression.literal(IMG), Expression.get(KIND_PROP))),
                    PropertyFactory.iconSize(
                        Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(12f, 0.7f), Expression.stop(15f, 1f)),
                    ),
                    // A closure always draws; the others give way where signs would pile up.
                    PropertyFactory.iconAllowOverlap(t == Tier.CLOSED || t == Tier.ROUTE),
                    PropertyFactory.iconIgnorePlacement(t == Tier.ROUTE),
                    PropertyFactory.iconPadding(2f),
                )
            }
            style.place(layer, MapLayerOrder.roadIncidents(StyleStack(style)))
        }
    }
}

/** Keeps the signs in step with the feeds and the style. The list is read inside a snapshot flow, so a new
 *  one never recomposes the map view. */
@Composable
internal fun RoadIncidentEffect(style: Style?) {
    LaunchedEffect(style) {
        if (style == null) return@LaunchedEffect
        snapshotFlow { RoadIncidentsShown.list.value to RoadIncidentsShown.route.value?.second.orEmpty() }
            .collect { (view, route) -> runCatching { RoadIncidentMapLayer.apply(style, view, route) } }
    }
    if (!RoadIncidentsShown.inDrive.value) RoadIncidentsShown.opened.value?.let { RoadIncidentDialog(it) { RoadIncidentsShown.opened.value = null } }
}

/** The words for a sign's kind. */
internal fun incidentLabel(kind: IncidentKind): Int = when (kind) {
    IncidentKind.CLOSURE -> R.string.incident_closed
    IncidentKind.LANE_CLOSURE -> R.string.incident_lane
    IncidentKind.ACCIDENT -> R.string.incident_crash
    IncidentKind.WEATHER -> R.string.incident_weather
    IncidentKind.CONSTRUCTION -> R.string.incident_works
    IncidentKind.HAZARD -> R.string.incident_hazard
}

/** What the feed says about [incident], fetched now when its list did not bring the text. */
@Composable
internal fun rememberIncidentDetail(incident: RoadIncident): String {
    var detail by remember(incident.id) { mutableStateOf(incident.detail.trim()) }
    LaunchedEffect(incident.id) {
        if (detail.isEmpty()) detail = runCatching { RoadIncidentsShown.detail?.invoke(incident) }.getOrNull().orEmpty()
    }
    return detail
}

/** What a tapped sign says: the kind, the road, the feed's own text, the planned end and who published it. */
@Composable
private fun RoadIncidentDialog(incident: RoadIncident, onClose: () -> Unit) {
    val context = LocalContext.current
    val detail = rememberIncidentDetail(incident)
    VelaDialog(
        onDismissRequest = onClose,
        title = stringResource(incidentLabel(incident.kind)),
        confirmText = stringResource(R.string.incident_hide_layer),
        onConfirm = { app.vela.ui.RoadIncidentsLayer.set(context, false); onClose() },
        dismissText = stringResource(R.string.place_close),
        onDismiss = onClose,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val road = incident.title.trim()
            if (road.isNotEmpty()) Text(road, color = MaterialTheme.colorScheme.onSurface)
            if (detail.isNotEmpty() && !detail.equals(road, ignoreCase = true)) Text(detail.take(MAX_DETAIL))
            incident.endMs?.let { end ->
                val day = remember(end) { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, context.resources.configuration.locales[0]).format(java.util.Date(end)) }
                Text(stringResource(R.string.incident_until, day))
            }
            Text(stringResource(R.string.incident_source, incident.source), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private const val MAX_DETAIL = 600

/** Under the routes: what lies on the chosen one, a row for each kind and road, at most three, closures first. A tap says more. */
@Composable
internal fun RouteIncidentRows(route: app.vela.core.model.Route?, ink: androidx.compose.ui.graphics.Color, dim: androidx.compose.ui.graphics.Color) {
    val found = RoadIncidentsShown.route.value?.takeIf { it.first === route?.polyline }?.second.orEmpty()
    if (found.isEmpty()) return
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val groups = found.groupBy { it.kind to it.title }.values.toList()
    // One row for each kind first, so three roadworks do not push a closure off the list.
    val rows = groups.distinctBy { it.first().kind }.let { first -> (first + groups.filter { it !in first }).take(3) }
    Column(androidx.compose.ui.Modifier.padding(top = 12.dp)) {
        rows.forEach { g ->
            val i = g.first()
            val shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
            androidx.compose.foundation.layout.Row(
                androidx.compose.ui.Modifier.fillMaxWidth().clip(shape).dpadHighlight(shape).clickable { RoadIncidentsShown.opened.value = i }.padding(vertical = 6.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val sign = remember(i.kind) { RoadIncidentSigns.bitmap(i.kind, 26f * density).asImageBitmap() }
                androidx.compose.foundation.Image(sign, contentDescription = null, modifier = androidx.compose.ui.Modifier.size(26.dp))
                Column {
                    val road = i.title.trim()
                    Text(stringResource(incidentLabel(i.kind)) + if (road.isEmpty()) "" else "  \u00b7  $road", color = ink, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                    val where = if (g.size > 1) androidx.compose.ui.res.pluralStringResource(R.plurals.incident_on_route_places, g.size, g.size) else stringResource(R.string.incident_on_route)
                    Text(where, color = dim, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text(stringResource(R.string.incident_source, found.map { it.source }.distinct().joinToString(", ")), color = dim, style = MaterialTheme.typography.bodySmall)
    }
}

/** The signs themselves, drawn on a canvas: a no-entry sign, a crossed-out lane, a worker, and triangles. */
internal object RoadIncidentSigns {
    private const val RED = 0xFFD93025.toInt()
    private const val AMBER = 0xFFF9AB00.toInt()
    private const val INK = 0xFF3C4043.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()

    fun bitmap(kind: IncidentKind, sizePx: Float): Bitmap {
        val size = sizePx.toInt().coerceAtLeast(20)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        // MapLibre scales an image by its bitmap density: pin it to the screen's.
        bmp.density = android.content.res.Resources.getSystem().displayMetrics.densityDpi
        Sign(Canvas(bmp), size.toFloat()).draw(kind)
        return bmp
    }

    private class Sign(private val c: Canvas, private val f: Float) {
        private val r = f / 2f
        private val edge = f * 0.07f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

        private fun shape(color: Int, vararg p: Float) {
            val path = Path().apply { moveTo(p[0] * f, p[1] * f); for (i in 2 until p.size step 2) lineTo(p[i] * f, p[i + 1] * f); close() }
            c.drawPath(path, fill.apply { this.color = color })
        }

        private fun line(color: Int, width: Float, x1: Float, y1: Float, x2: Float, y2: Float) =
            c.drawLine(x1 * f, y1 * f, x2 * f, y2 * f, pen.apply { this.color = color; strokeWidth = width * f })

        private fun disc(color: Int) {
            c.drawCircle(r, r, r, fill.apply { this.color = WHITE })
            c.drawCircle(r, r, r - edge, fill.apply { this.color = color })
        }

        private fun diamond() {
            shape(WHITE, 0.5f, 0.02f, 0.98f, 0.5f, 0.5f, 0.98f, 0.02f, 0.5f)
            shape(AMBER, 0.5f, 0.09f, 0.91f, 0.5f, 0.5f, 0.91f, 0.09f, 0.5f)
        }

        /** A triangle with an exclamation mark. */
        private fun warning(color: Int, mark: Int) {
            shape(WHITE, 0.5f, 0.04f, 1f, 0.95f, 0f, 0.95f)
            shape(color, 0.5f, 0.19f, 0.87f, 0.87f, 0.13f, 0.87f)
            c.drawRoundRect(r - f * 0.045f, f * 0.38f, r + f * 0.045f, f * 0.65f, f * 0.04f, f * 0.04f, fill.apply { this.color = mark })
            c.drawCircle(r, f * 0.76f, f * 0.055f, fill)
        }

        fun draw(kind: IncidentKind) {
            when (kind) {
                IncidentKind.CLOSURE -> {
                    disc(RED)
                    c.drawRoundRect(f * 0.22f, f * 0.425f, f * 0.78f, f * 0.575f, f * 0.04f, f * 0.04f, fill.apply { color = WHITE })
                }
                IncidentKind.LANE_CLOSURE -> {
                    diamond()
                    line(INK, 0.07f, 0.38f, 0.34f, 0.38f, 0.66f)
                    line(INK, 0.07f, 0.62f, 0.34f, 0.62f, 0.66f)
                    line(INK, 0.07f, 0.30f, 0.34f, 0.70f, 0.66f)
                }
                IncidentKind.CONSTRUCTION -> {
                    diamond()
                    // A worker with a shovel.
                    c.drawCircle(f * 0.47f, f * 0.30f, f * 0.065f, fill.apply { color = INK })
                    line(INK, 0.07f, 0.47f, 0.38f, 0.50f, 0.55f)
                    line(INK, 0.07f, 0.50f, 0.55f, 0.40f, 0.70f)
                    line(INK, 0.07f, 0.50f, 0.55f, 0.60f, 0.70f)
                    line(INK, 0.07f, 0.48f, 0.44f, 0.62f, 0.50f)
                    line(INK, 0.05f, 0.62f, 0.34f, 0.66f, 0.64f)
                }
                IncidentKind.ACCIDENT -> warning(RED, WHITE)
                IncidentKind.HAZARD -> warning(AMBER, INK)
                IncidentKind.WEATHER -> {
                    disc(AMBER)
                    // A snowflake: three lines through the middle.
                    for (deg in listOf(90.0, 30.0, 150.0)) {
                        val x = (Math.cos(Math.toRadians(deg)) * 0.27).toFloat()
                        val y = (Math.sin(Math.toRadians(deg)) * 0.27).toFloat()
                        line(INK, 0.065f, 0.5f - x, 0.5f - y, 0.5f + x, 0.5f + y)
                    }
                }
            }
        }
    }
}
