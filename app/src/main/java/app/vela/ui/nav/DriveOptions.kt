package app.vela.ui.nav

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.RoutingPrefs
import app.vela.core.model.Route
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.theme.isAppInDarkTheme

/** The things a drive can avoid, matching the route picker's chips. */
enum class DriveAvoid { TOLLS, HIGHWAYS, FERRIES, CAMERAS, POLICE }

/**
 * What the step list's Drive options reach outside the list (issue #1121). The view model sets
 * the drive's own actions and `VelaRoot` the way into Settings: a holder, since MapScreen takes no
 * new parameter.
 */
object DriveActions {
    /** An avoid chip changed to the given state; saved when the third argument is true, else for
     *  this drive only. The drive replans once. */
    @Volatile var setAvoid: ((DriveAvoid, Boolean, Boolean) -> Unit)? = null
    /** "Remember for next time" turned on: the drive's choices become the saved ones. */
    @Volatile var rememberNow: (() -> Unit)? = null
    /** The satellite tile flipped `SatelliteLayer` (the view model's imagery checks). */
    @Volatile var satelliteToggled: (() -> Unit)? = null
    /** A guidance volume tier was picked: the same value Settings > Voice writes. */
    @Volatile var setVolume: ((Float) -> Unit)? = null
    /** Opens Settings > Navigation with the hub one Back away; Back from the hub is the drive. */
    @Volatile var openNavigationSettings: (() -> Unit)? = null
}

/** "Remember for next time" under the drive's avoid chips, off by default: off, a chip holds for
 *  this drive only; on, it is saved as the route picker's chips are. */
object DriveRemember {
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "drive_options_remember"
}

/** Whether the step list's Drive options are open. Closed by default and again at the start of
 *  each drive (`MapViewModel`), so a block opened in a drive stays open for that drive only. */
object DriveOptionsOpen {
    val expanded = mutableStateOf(false)
}

/** The closed row's summary: "Avoiding: Tolls, Ferries" when anything is avoided, then [others]
 *  (a look, Satellite, Traffic, a volume tier) that differ from the defaults, one line apart by
 *  " · ". Empty when everything is at its default. */
internal fun driveSummary(avoided: List<String>, others: List<String>, avoiding: (String) -> String): String =
    (listOfNotNull(avoided.takeIf { it.isNotEmpty() }?.let { avoiding(it.joinToString(", ")) }) + others).joinToString(" · ")

/** The guidance volume tiers the drive offers: Settings > Voice's Softer, Normal and Louder. */
private val VOLUME_TIERS = listOf(
    0.6f to R.string.settings_voice_volume_softer,
    1.0f to R.string.settings_voice_volume_normal,
    1.6f to R.string.settings_voice_volume_louder,
)

/** The tier a stored [volume] shows as: Louder also stands for Settings' Loudest (2.2). */
internal fun volumeTier(volume: Float): Float = when {
    volume < 0.8f -> 0.6f
    volume < 1.3f -> 1.0f
    else -> 1.6f
}

/**
 * The block at the top of the drive's step list, under the stops row (issue #1121): one row,
 * "Drive options" with a chevron, that opens in place on a tap or OK ([DriveOptionsOpen]) onto the
 * route picker's avoid chips with "Remember for next time", the layers panel's map type and
 * traffic tiles, the guidance volume, and a row into Settings > Navigation. Closed, the row names
 * what differs from the defaults ([driveSummary]), so the steps stay in view. Google's swipe-up
 * menu during a drive carries the same kinds of things. [onSettings] runs before Settings opens:
 * the step list closes, so Back from Settings lands on the drive. [interactive] false draws it for
 * the bar's drag preview, where nothing takes a tap.
 */
@Composable
fun DriveOptions(onSettings: () -> Unit, modifier: Modifier = Modifier, interactive: Boolean = true) {
    val ctx = LocalContext.current
    val dark = isAppInDarkTheme() || LocalStepsOnDark.current
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    // The drive's choices as the fetches read them; this drive's own over the saved ones.
    var tolls by remember { mutableStateOf(RoutingPrefs.avoidTollsNow) }
    var highways by remember { mutableStateOf(RoutingPrefs.avoidHighwaysNow) }
    var ferries by remember { mutableStateOf(RoutingPrefs.avoidFerriesNow) }
    var cameras by remember { mutableStateOf(RoutingPrefs.tripCameras ?: app.vela.ui.FlockRouteAlert.on.value) }
    val policeAvailable = !app.vela.ui.GoogleFree.on.value &&
        app.vela.ui.WazeAlertsPrefs.masterOn.value &&
        app.vela.ui.WazeAlertsPrefs.policeOn.value
    var police by remember {
        mutableStateOf(RoutingPrefs.tripEvadePolice ?: app.vela.ui.WazeAlertsPrefs.evadePoliceEffective())
    }
    var volume by remember {
        mutableStateOf(volumeTier(ctx.getSharedPreferences("vela_settings", Context.MODE_PRIVATE).getFloat("voice_volume", 1.0f)))
    }
    /** Asks for [kind] on or off; false in the drag preview, which changes nothing. */
    fun avoid(kind: DriveAvoid, on: Boolean): Boolean {
        if (!interactive) return false
        DriveActions.setAvoid?.invoke(kind, on, DriveRemember.on.value)
        return true
    }
    val open = DriveOptionsOpen.expanded.value
    // What differs from the defaults: nothing avoided, the Vela look, no satellite, no traffic,
    // Normal volume.
    val look = app.vela.ui.MapLook.style.value
    val satellite = app.vela.ui.SatelliteLayer.on.value
    val avoided = listOf(
        tolls to R.string.place_avoid_short_tolls,
        highways to R.string.place_avoid_short_highways,
        ferries to R.string.place_avoid_short_ferries,
        cameras to R.string.place_avoid_short_cameras,
        (policeAvailable && police) to R.string.place_avoid_short_police,
    ).filter { it.first }.map { stringResource(it.second) }
    val others = listOfNotNull(
        if (satellite) stringResource(R.string.map_layers_satellite)
        else if (look != app.vela.core.data.tiles.MapStyle.LIBERTY) stringResource(app.vela.ui.map.lookLabel(look)) else null,
        if (app.vela.ui.Traffic.on.value) stringResource(R.string.map_layers_traffic) else null,
        VOLUME_TIERS.firstOrNull { it.first == volume && volume != 1.0f }?.let { stringResource(it.second) },
    )
    val avoidingFormat = stringResource(R.string.drive_options_avoiding)
    val summary = driveSummary(avoided, others) { avoidingFormat.format(it) }
    Column(modifier.fillMaxWidth()) {
        // The row: a tap or OK opens and closes the block in place.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .dpadHighlight(RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = interactive) { DriveOptionsOpen.expanded.value = !open }
                .padding(top = 10.dp, bottom = 10.dp, end = 12.dp),
        ) {
            Icon(Sym.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.drive_options_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ink)
                if (!open && summary.isNotEmpty()) {
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(
                if (open) Sym.ExpandLess else Sym.ExpandMore,
                contentDescription = stringResource(if (open) R.string.settings_collapse else R.string.settings_expand),
                tint = dim,
            )
        }
        if (open) DriveOptionsBody(
            ctx, interactive, onSettings, ink, dim,
            tolls, highways, ferries, cameras, if (policeAvailable) police else null, volume,
            onTolls = { if (avoid(DriveAvoid.TOLLS, it)) tolls = it },
            onHighways = { if (avoid(DriveAvoid.HIGHWAYS, it)) highways = it },
            onFerries = { if (avoid(DriveAvoid.FERRIES, it)) ferries = it },
            onCameras = { if (avoid(DriveAvoid.CAMERAS, it)) cameras = it },
            onPolice = { if (avoid(DriveAvoid.POLICE, it)) police = it },
            onVolume = { volume = it },
        )
        HorizontalDivider(color = dim.copy(alpha = 0.25f))
    }
}

/** The open block's controls, in order: avoid chips, Remember, map tiles, volume, Settings. */
@Composable
private fun DriveOptionsBody(
    ctx: Context,
    interactive: Boolean,
    onSettings: () -> Unit,
    ink: androidx.compose.ui.graphics.Color,
    dim: androidx.compose.ui.graphics.Color,
    tolls: Boolean,
    highways: Boolean,
    ferries: Boolean,
    cameras: Boolean,
    police: Boolean?,
    volume: Float,
    onTolls: (Boolean) -> Unit,
    onHighways: (Boolean) -> Unit,
    onFerries: (Boolean) -> Unit,
    onCameras: (Boolean) -> Unit,
    onPolice: (Boolean) -> Unit,
    onVolume: (Float) -> Unit,
) {
    val remembered = DriveRemember.on.value
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp, end = 12.dp)) {
        app.vela.ui.place.AvoidChipsRow(
            tolls, highways, ferries, cameras,
            onTolls, onHighways, onFerries, onCameras,
            labelColor = dim,
            police = police,
            onPolice = onPolice,
        )
        app.vela.ui.map.SwitchRow(stringResource(R.string.drive_options_remember), remembered) {
            if (!interactive) return@SwitchRow
            DriveRemember.set(ctx, it)
            if (it) DriveActions.rememberNow?.invoke()
        }
        Spacer(Modifier.height(6.dp))
        app.vela.ui.map.DriveLayerTiles(onSatellite = { if (interactive) DriveActions.satelliteToggled?.invoke() })
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.settings_voice_volume), style = MaterialTheme.typography.labelLarge, color = dim)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VOLUME_TIERS.forEach { (v, label) ->
                FilterChip(
                    selected = volume == v,
                    onClick = {
                        if (interactive && volume != v) {
                            onVolume(v)
                            DriveActions.setVolume?.invoke(v)
                        }
                    },
                    label = { Text(stringResource(label)) },
                    shape = CircleShape,
                    modifier = Modifier.dpadHighlight(CircleShape),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .dpadHighlight(RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = interactive) {
                    onSettings()
                    DriveActions.openNavigationSettings?.invoke()
                }
                .padding(vertical = 12.dp),
        ) {
            Icon(Sym.Settings, contentDescription = null, tint = dim, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
            Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.bodyLarge, color = ink)
        }
    }
}

/**
 * The drive's cameras rule for a Drive options replan (dial `driveCameraRank`, on): among the
 * router's answers, the one past the fewest mapped cameras leads when it adds at most the lesser
 * of `driveCameraShare` (0.25) of the fastest answer's time and `driveCameraMaxS` (600 s), ties
 * to the faster; `CameraDetour.choose`, the route picker's rule. Answers in the router's order
 * when the dial is off, the camera file has not loaded, or no answer passes fewer cameras.
 */
internal object DriveCameraRank {
    fun rank(routes: List<Route>): List<Route> {
        if (routes.size < 2 || !app.vela.ui.AppTune.on("driveCameraRank", true) || !app.vela.data.FlockCameras.isLoaded) return routes
        val share = app.vela.ui.AppTune.value("driveCameraShare", 0.25).coerceIn(0.0, 1.0)
        val maxS = app.vela.ui.AppTune.value("driveCameraMaxS", 600.0).coerceIn(0.0, 3600.0)
        val counts = routes.map { app.vela.data.FlockCameras.along(it.polyline).size }
        val etas = routes.map { it.durationInTrafficSeconds ?: it.durationSeconds }
        val eta0 = etas.filter { it.isFinite() && it >= 0 }.minOrNull() ?: return routes
        val best = app.vela.core.nav.CameraDetour.choose(
            routes.indices.map { app.vela.core.nav.CameraDetour.Option(counts[it], etas[it]) }, eta0, minOf(eta0 * share, maxS),
        )
        android.util.Log.i("VelaFlockRoute", "drive options: counts=$counts, leads ${best ?: 0}")
        if (best == null || best == 0) return routes
        return listOf(routes[best]) + routes.filterIndexed { i, _ -> i != best }
    }
}

/**
 * The drive's police rule for a Drive options replan: among the router's answers, the one past the
 * fewest active Waze police alerts leads when it adds at most the lesser of `wazeEvadeShare` and
 * `wazeEvadeMaxS` over the fastest answer.
 */
internal object DrivePoliceRank {
    fun rank(routes: List<Route>, alerts: List<app.vela.core.data.WazePoliceAlert>): List<Route> {
        if (routes.size < 2 || alerts.isEmpty() || !app.vela.ui.AppTune.on("wazeEvadePolice", true)) return routes
        val share = app.vela.ui.AppTune.value("wazeEvadeShare", 0.25).coerceIn(0.0, 1.0)
        val maxS = app.vela.ui.AppTune.value("wazeEvadeMaxS", 600.0).coerceIn(0.0, 3600.0)
        val nowMs = System.currentTimeMillis()
        val police = alerts.filter { !it.isExpired(nowMs) && it.category() == app.vela.core.data.WazeAlertCategory.POLICE }
        if (police.isEmpty()) return routes
        val counts = routes.map { app.vela.core.data.WazePoliceAlerts.policeAlongMeters(police, it.polyline, 45.0, 200.0).size }
        val etas = routes.map { it.durationInTrafficSeconds ?: it.durationSeconds }
        val eta0 = etas.filter { it.isFinite() && it >= 0 }.minOrNull() ?: return routes
        val best = app.vela.core.nav.CameraDetour.choose(
            routes.indices.map { app.vela.core.nav.CameraDetour.Option(counts[it], etas[it]) }, eta0, minOf(eta0 * share, maxS),
        )
        android.util.Log.i("VelaWazePolice", "drive options: counts=$counts, leads ${best ?: 0}")
        if (best == null || best == 0) return routes
        return listOf(routes[best]) + routes.filterIndexed { i, _ -> i != best }
    }
}
