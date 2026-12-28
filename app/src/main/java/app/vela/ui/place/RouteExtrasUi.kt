package app.vela.ui.place

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.nav.RouteExtras
import app.vela.core.nav.RouteFuel
import app.vela.ui.EngineType
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym

/** What a route picker says about its [routes] beside their times: read once for the whole list,
 *  since a label and the fuel mark compare the routes with each other. */
internal class RouteListExtras(
    private val infos: List<RouteExtrasInfo?>,
    private val labels: List<RouteExtras.Label?>,
    val fuel: RouteFuel.Pick?,
) {
    fun info(i: Int) = infos.getOrNull(i)
    fun label(i: Int) = labels.getOrNull(i)
}

@Composable
internal fun rememberRouteListExtras(routes: List<Route>, mode: TravelMode): RouteListExtras {
    val shown = RouteExtrasShown.byRoute.value
    val engine = EngineType.engine.value
    return remember(routes, mode, shown, engine) {
        if (mode != TravelMode.DRIVE) return@remember RouteListExtras(emptyList(), emptyList(), null)
        val infos = routes.map { shown[RouteExtrasShown.key(it)] }
        val etas = routes.map { it.durationInTrafficSeconds ?: it.durationSeconds }
        val fastest = etas.indices.minByOrNull { etas[it] } ?: 0
        RouteListExtras(
            infos,
            RouteExtras.labels(routes.map { it.distanceMeters }, infos.map { it?.lights }, fastest),
            fuelPick(routes, mode, shown, engine),
        )
    }
}

/** "Shortest" or "Fewer traffic lights", null for a route with neither. */
@Composable
internal fun routeLabelText(label: RouteExtras.Label?): String? = when (label) {
    RouteExtras.Label.SHORTEST -> stringResource(R.string.route_label_shortest)
    RouteExtras.Label.FEWER_LIGHTS -> stringResource(R.string.route_label_fewer_lights)
    null -> null
}

/** "2 stop signs", null when there are none or the count is not known. */
@Composable
internal fun routeStopsText(info: RouteExtrasInfo?): String? =
    info?.stops?.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.route_stop_signs, it, it) }

/** A traffic light of three lamps, in the colors of the map's own. */
@Composable
private fun TrafficLightGlyph(height: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = height * 0.5f, height = height)) {
        val r = size.width * 0.34f
        drawRoundRect(Color(0xFF9AA0A6), size = size, cornerRadius = CornerRadius(size.width * 0.36f))
        val rim = size.width * 0.09f
        drawRoundRect(Color(0xFF202124), Offset(rim, rim), Size(size.width - 2 * rim, size.height - 2 * rim), CornerRadius(size.width * 0.3f))
        listOf(Color(0xFFE53935), Color(0xFFFFC107), Color(0xFF43A047)).forEachIndexed { i, lamp ->
            drawCircle(lamp, r * 0.72f, Offset(size.width / 2f, size.height * (0.22f + 0.28f * i)))
        }
    }
}

/** A traffic light and [count], in the ink and size of the figure it stands beside. Nothing when
 *  the count is null or zero. A screen reader hears "6 traffic lights". */
@Composable
internal fun RouteLightsCount(count: Int?, color: Color, textSize: TextUnit, modifier: Modifier = Modifier) {
    if (count == null || count <= 0) return
    val cd = pluralStringResource(R.plurals.route_traffic_lights, count, count)
    val em = with(LocalDensity.current) { textSize.toDp() }
    Row(
        modifier.clearAndSetSemantics { contentDescription = cd },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(em * 0.25f),
    ) {
        TrafficLightGlyph(em * 0.95f)
        Text(count.toString(), color = color, fontSize = textSize, maxLines = 1)
    }
}

/** The Material "eco" leaf. */
internal val LeafIcon: ImageVector by lazy {
    ImageVector.Builder("Leaf", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = addPathNodes("M17 8C8 10 5.9 16.17 3.82 21.34l1.89.66.95-2.3c.48.17.98.3 1.34.3C19 20 22 3 22 3c-1 2-8 2.25-13 3.25S2 11.5 2 13.5s1.75 3.75 1.75 3.75C7 8 17 8 17 8z"),
        fill = SolidColor(Color.Black),
    ).build()
}

internal fun leafGreen(onDark: Boolean) = if (onDark) Color(0xFF81C995) else Color(0xFF188038)

/** The words for the marked route: "Uses about 10% less fuel" or "Uses less fuel", in energy for an
 *  electric car. */
@Composable
internal fun fuelText(pick: RouteFuel.Pick): String {
    val energy = EngineType.engine.value.usesEnergy
    val pct = pick.savingPct
    return if (pct != null) stringResource(if (energy) R.string.route_energy_less_pct else R.string.route_fuel_less_pct, pct)
    else stringResource(if (energy) R.string.route_energy_less else R.string.route_fuel_less)
}

/** The leaf beside a route's time, for the marked route only. */
@Composable
internal fun RouteLeaf(extras: RouteListExtras, index: Int, dark: Boolean, modifier: Modifier = Modifier) {
    val pick = extras.fuel?.takeIf { it.index == index } ?: return
    Icon(LeafIcon, contentDescription = fuelText(pick), tint = leafGreen(dark), modifier = modifier.size(16.dp))
}

/** Under the open route: its surface note, and for the marked route the leaf line. With the sheet
 *  open ([expanded]) the line says what it is worked out from and leads to the engine setting. */
@Composable
internal fun RouteDetailRows(extras: RouteListExtras, index: Int, expanded: Boolean, dark: Boolean, ink: Color, dim: Color) {
    when (extras.info(index)?.note) {
        RouteExtras.SurfaceNote.UNPAVED -> DetailRow(Sym.Terrain, dim, stringResource(R.string.route_unpaved), dim)
        RouteExtras.SurfaceNote.ROUGH -> DetailRow(Sym.Terrain, dim, stringResource(R.string.route_rough), dim)
        null -> Unit
    }
    val pick = extras.fuel?.takeIf { it.index == index } ?: return
    if (!expanded) {
        DetailRow(LeafIcon, leafGreen(dark), fuelText(pick), dim)
        return
    }
    val energy = EngineType.engine.value.usesEnergy
    val setting = stringResource(R.string.settings_engine_type)
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.Top) {
        Icon(LeafIcon, contentDescription = null, tint = leafGreen(dark), modifier = Modifier.padding(top = 1.dp).size(20.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(fuelText(pick), style = MaterialTheme.typography.bodyLarge, color = ink)
            Text(stringResource(if (energy) R.string.route_energy_hint else R.string.route_fuel_hint), style = MaterialTheme.typography.bodyMedium, color = dim)
            app.vela.ui.nav.DriveActions.openNavigationRow?.let { open ->
                Text(
                    setting,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .dpadHighlight(RoundedCornerShape(6.dp))
                        .clickable { open(setting) }
                        .padding(vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun DetailRow(icon: ImageVector, tint: Color, text: String, dim: Color) {
    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = dim)
    }
}
