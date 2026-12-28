package app.vela.ui.place

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.LowDataMode
import app.vela.core.data.transit.ServiceAlerts
import app.vela.core.data.transit.StopAlerts
import app.vela.core.model.Place
import app.vela.core.model.StopDepartures
import app.vela.ui.AppLocale
import app.vela.ui.GoogleFree
import app.vela.ui.HideExternalLinks
import app.vela.ui.StopAlertsPref
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.core.model.LatLng
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** Asks for a stop page's service alerts, one stop at a time; the view model hands over its client ([useClient]). */
internal object StopAlertSource {
    @Volatile private var alerts: StopAlerts? = null
    private val one = Mutex()

    fun useClient(http: OkHttpClient) { alerts = StopAlerts(http) }

    /** Whether anything may be asked for now. */
    fun allowed(): Boolean = StopAlertsPref.on.value && !LowDataMode.enabled

    suspend fun of(place: Place, labels: List<String>): List<ServiceAlerts.Alert> =
        ask { at(place.location.lat, place.location.lng, place.name, labels, lang(), GoogleFree.on.value) }.orEmpty()

    /** The alerts on a run's whole line, looked at from the stop it is boarded at. */
    suspend fun ofLine(step: TransitStep): List<ServiceAlerts.Alert> {
        val at = (step.boardStop ?: step.alightStop)?.location ?: return emptyList()
        val label = step.line?.name?.trim()?.ifEmpty { null } ?: return emptyList()
        return ask { line(at.lat, at.lng, label, lang(), GoogleFree.on.value) }.orEmpty()
    }

    /** The alerts on a planned trip while it runs: its lines where they are boarded and left. */
    suspend fun ofTrip(trip: TransitItinerary): List<ServiceAlerts.Alert> = trip.steps.filter { it.rental == null }.flatMap { step ->
        val label = step.line?.name?.trim()?.ifEmpty { null } ?: return@flatMap emptyList()
        listOf(step.boardStop to trip.departureEpochSec, step.alightStop to trip.arrivalEpochSec).flatMap { (stop, sec) ->
            val at = stop?.location ?: return@flatMap emptyList()
            ask { if (sec != null) at(at.lat, at.lng, stop.name, listOf(label), lang(), GoogleFree.on.value, sec) else at(at.lat, at.lng, stop.name, listOf(label), lang(), GoogleFree.on.value) }.orEmpty()
        }
    }.distinctBy { it.header to it.body }

    /** The signs for a map view, or null when nothing could be asked. */
    suspend fun onMap(south: Double, west: Double, north: Double, east: Double, lines: Map<String, LatLng>): List<StopAlerts.OnMap>? =
        ask { onMap(south, west, north, east, lines, lang(), GoogleFree.on.value) }

    private fun lang() = AppLocale.effective().language

    private suspend fun <T> ask(what: StopAlerts.() -> T): T? {
        val from = alerts?.takeIf { allowed() } ?: return null
        return one.withLock { withContext(Dispatchers.IO) { from.what() } }
    }
}

/** The lines a board shows, without the ones it has no name for. */
internal fun lineLabels(board: StopDepartures): List<String> = board.lines.mapNotNull { it.label?.trim()?.ifEmpty { null } }.distinct()

/** The agencies' service alerts for this stop and the lines that call here, above its departures (SPEC 8, Service alerts). */
@Composable
internal fun StopAlertCards(place: Place, board: StopDepartures?, ink: Color, dim: Color) {
    if (!StopAlertsPref.on.value || board == null || LowDataMode.enabled) return
    val labels = lineLabels(board)
    var alerts by remember(place.id) { mutableStateOf(emptyList<ServiceAlerts.Alert>()) }
    LaunchedEffect(place.id, labels) { alerts = StopAlertSource.of(place, labels) }
    AlertList(alerts, place.id, ink, dim)
}

/** The alerts on the whole line of an opened run, under its header. */
@Composable
internal fun LineAlertCards(step: TransitStep?, ink: Color, dim: Color) {
    if (step == null || !StopAlertSource.allowed()) return
    var alerts by remember(step) { mutableStateOf(emptyList<ServiceAlerts.Alert>()) }
    LaunchedEffect(step) { alerts = StopAlertSource.ofLine(step) }
    Column(Modifier.padding(horizontal = 16.dp)) { AlertList(alerts, step, ink, dim) }
}

/** The alerts on a planned trip that Google's own list ([TransitItinerary.alerts]) does not have. [full] shows each as a card, else the first as one line. */
@Composable
internal fun TripAlerts(trip: TransitItinerary, full: Boolean, ink: Color, dim: Color) {
    if (!StopAlertSource.allowed() || trip.steps.none { it.line != null }) return
    var alerts by remember(trip) { mutableStateOf(emptyList<ServiceAlerts.Alert>()) }
    LaunchedEffect(trip) { alerts = StopAlertSource.ofTrip(trip) }
    val own = alerts.filter { a -> trip.alerts.none { it.trim().equals(a.header.trim(), ignoreCase = true) } }
    if (full) { AlertList(own, trip, ink, dim); return }
    val first = own.firstOrNull() ?: return
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Sym.Warning, contentDescription = stringResource(R.string.stop_alert_cd), tint = AMBER, modifier = Modifier.size(18.dp))
        Text(alertTitle(first), style = MaterialTheme.typography.bodyMedium, color = AMBER, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** [SHOWN] alerts and "N more". */
@Composable
internal fun AlertList(alerts: List<ServiceAlerts.Alert>, key: Any, ink: Color, dim: Color) {
    if (alerts.isEmpty()) return
    var all by remember(key) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        (if (all) alerts else alerts.take(SHOWN)).forEach { AlertCard(it, ink, dim) }
        if (!all && alerts.size > SHOWN) {
            Text(
                pluralStringResource(R.plurals.stop_alerts_more, alerts.size - SHOWN, alerts.size - SHOWN),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { all = true }.padding(8.dp),
            )
        }
    }
}

private const val SHOWN = 3

/** One alert: its title, and on a tap the longer text and the agency's page. */
@Composable
private fun AlertCard(alert: ServiceAlerts.Alert, ink: Color, dim: Color) {
    val link = alert.url?.takeIf { !HideExternalLinks.on.value }
    val more = alert.body != null || link != null || alert.foreign
    var open by remember(alert) { mutableStateOf(false) }
    var original by remember(alert) { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    val shape = RoundedCornerShape(12.dp)
    Surface(
        shape = shape, color = AMBER.copy(alpha = 0.14f),
        modifier = Modifier.fillMaxWidth().then(if (more) Modifier.dpadHighlight(shape).clickable { open = !open } else Modifier),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                Icon(Sym.Warning, contentDescription = stringResource(R.string.stop_alert_cd), tint = AMBER, modifier = Modifier.size(20.dp))
                Text(
                    alertTitle(alert), style = MaterialTheme.typography.bodyMedium, color = ink,
                    maxLines = if (open || !more) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                if (more) Icon(if (open) Sym.ExpandLess else Sym.ExpandMore, contentDescription = null, tint = dim, modifier = Modifier.size(20.dp))
            }
            if (open) {
                if (alert.foreign) {
                    Text(
                        stringResource(if (original) R.string.stop_alert_hide_original else R.string.stop_alert_show_original),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { original = !original }.padding(vertical = 6.dp),
                    )
                    if (original) Text(listOfNotNull(alert.header, alert.body).joinToString("\n\n"), style = MaterialTheme.typography.bodySmall, color = dim)
                } else {
                    alert.body?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = dim) }
                }
                link?.let { url ->
                    Text(
                        stringResource(R.string.stop_alert_page), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { runCatching { uri.openUri(url) } }.padding(vertical = 6.dp),
                    )
                }
            }
        }
    }
}

/** The alert's title: the agency's, or for words in a language the reader did not ask for one from its effect and cause ("Detour (construction)"). */
@Composable
private fun alertTitle(alert: ServiceAlerts.Alert): String {
    if (!alert.foreign) return alert.header
    val effect = stringResource(effectName(alert.effect))
    return causeName(alert.cause)?.let { stringResource(R.string.stop_alert_effect_cause, effect, stringResource(it)) } ?: effect
}

/** GTFS-Realtime `Alert.Effect`. */
internal fun effectName(effect: Int): Int = when (effect) {
    1 -> R.string.stop_alert_no_service
    2 -> R.string.stop_alert_reduced
    3 -> R.string.stop_alert_delays
    4 -> R.string.stop_alert_detour
    5 -> R.string.stop_alert_additional
    6 -> R.string.stop_alert_modified
    7 -> R.string.stop_alert_change
    9 -> R.string.stop_alert_stop_moved
    10 -> R.string.stop_alert_notice
    11 -> R.string.stop_alert_accessibility
    else -> R.string.stop_alert_cd
}

/** GTFS-Realtime `Alert.Cause`, null for an unknown or another one. */
internal fun causeName(cause: Int): Int? = when (cause) {
    3 -> R.string.stop_alert_technical
    4 -> R.string.stop_alert_strike
    5 -> R.string.stop_alert_demonstration
    6 -> R.string.stop_alert_accident
    7 -> R.string.stop_alert_holiday
    8 -> R.string.stop_alert_weather
    9 -> R.string.stop_alert_maintenance
    10 -> R.string.stop_alert_construction
    11 -> R.string.stop_alert_police
    12 -> R.string.stop_alert_medical
    else -> null
}

/** Reads on the light and on the dark sheet. */
private val AMBER = Color(0xFFE37400)
