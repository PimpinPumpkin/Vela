package app.vela.ui.place

import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.Place
import app.vela.core.source.Crowd
import app.vela.core.source.crowd
import app.vela.data.LiveSites
import app.vela.data.OtherSiteSwitches
import app.vela.ui.AppVisibility
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private const val AGAIN_MS = 5 * 60_000L

/** How full a gym, a library or a museum is now (SPEC 5.16), asked for again every five minutes while the page is open and on the screen. Nothing for any other place. */
@Composable
internal fun CrowdCard(place: Place, ink: Color, dim: Color) {
    val live = LiveSites.live ?: return
    val now: Crowd = produceState<Crowd?>(null, place.id) {
        while (true) {
            value = live.crowd(place, OtherSiteSwitches::on) ?: break
            delay(AGAIN_MS)
            AppVisibility.foreground.first { it }
        }
        value = null
    }.value ?: return
    val full = now.percent?.let { stringResource(R.string.crowd_full, it) }
    val line = listOfNotNull(now.people?.let { pluralStringResource(R.plurals.crowd_people, it, it) }, full, now.waitMin?.let { stringResource(R.string.crowd_wait, it) })
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(stringResource(R.string.crowd_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ink)
        Text(line.joinToString(" \u00B7 "), style = MaterialTheme.typography.bodyMedium, color = ink)
        Text(
            stringResource(R.string.place_fuel_source_at, now.label, app.vela.ui.formatDateTime(LocalContext.current, now.atMs, withYear = false)),
            style = MaterialTheme.typography.labelMedium, color = dim,
        )
    }
}
