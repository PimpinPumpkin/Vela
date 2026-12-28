package app.vela.ui.place

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.Place
import app.vela.core.source.ChargerNow
import app.vela.core.source.charger
import app.vela.data.LiveSites
import app.vela.data.OtherSiteSwitches
import app.vela.ui.AppVisibility
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.text.NumberFormat

private const val AGAIN_MS = 60_000L

/**
 * Plugs at a charging station (SPEC 5.20): live availability from ChargePoint (refreshed every minute
 * while open and visible), or static connector types and power from OpenStreetMap (fetched once).
 * Nothing for any other place.
 */
@Composable
internal fun ChargerCard(place: Place, ink: Color, dim: Color) {
    val live = LiveSites.live ?: return
    val now: ChargerNow = produceState<ChargerNow?>(null, place.id) {
        while (true) {
            val got = live.charger(place, OtherSiteSwitches::on) ?: break
            value = got
            if (!got.live) return@produceState
            delay(AGAIN_MS)
            AppVisibility.foreground.first { it }
        }
        value = null
    }.value ?: return
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(
            stringResource(if (now.live) R.string.charger_title else R.string.charger_plugs_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = ink,
        )
        now.plugs.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                val power = if (p.kw > 0) stringResource(R.string.charger_plug, p.plug, NumberFormat.getInstance().format(p.kw)) else p.plug
                Text(power, style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                val countText = when {
                    now.live -> stringResource(R.string.charger_free, p.free, p.known)
                    p.known > 0 -> pluralStringResource(R.plurals.charger_count, p.known, p.known)
                    else -> null
                }
                if (countText != null) {
                    Text(countText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = ink, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
        val footer = if (now.live) {
            stringResource(R.string.place_fuel_source_at, now.label, app.vela.ui.formatDateTime(LocalContext.current, now.atMs, withYear = false))
        } else {
            now.label
        }
        Text(footer, style = MaterialTheme.typography.labelMedium, color = dim, modifier = Modifier.padding(top = 4.dp))
    }
}
