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

    suspend fun of(place: Place, labels: List<String>): List<ServiceAlerts.Alert> {
        val from = alerts ?: return emptyList()
        return one.withLock {
            withContext(Dispatchers.IO) {
                from.at(place.location.lat, place.location.lng, place.name, labels, AppLocale.effective().language, GoogleFree.on.value)
            }
        }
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
    if (alerts.isEmpty()) return
    var all by remember(place.id) { mutableStateOf(false) }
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
    val more = alert.body != null || link != null
    var open by remember(alert) { mutableStateOf(false) }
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
                    alert.header, style = MaterialTheme.typography.bodyMedium, color = ink,
                    maxLines = if (open || !more) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                if (more) Icon(if (open) Sym.ExpandLess else Sym.ExpandMore, contentDescription = null, tint = dim, modifier = Modifier.size(20.dp))
            }
            if (open) {
                alert.body?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = dim) }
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

/** Reads on the light and on the dark sheet. */
private val AMBER = Color(0xFFE37400)
