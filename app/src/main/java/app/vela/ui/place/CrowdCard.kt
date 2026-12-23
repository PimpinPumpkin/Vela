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
import app.vela.core.source.Crowd
import app.vela.core.source.CrowdWord
import app.vela.core.source.crowd
import app.vela.data.LiveSites
import app.vela.data.OtherSiteSwitches
import app.vela.ui.AppVisibility
import app.vela.ui.formatDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private const val AGAIN_MS = 5 * 60_000L

/** The longest waits of a mountain's lifts. */
private const val LONGEST = 5

private val SAYS = mapOf(
    CrowdWord.SEATS_FREE to R.string.crowd_seats_free, CrowdWord.SEATS_FEW to R.string.crowd_seats_few, CrowdWord.SEATS_FULL to R.string.crowd_seats_full,
    CrowdWord.QUEUE_NORMAL to R.string.crowd_queue_normal, CrowdWord.QUEUE_BUSY to R.string.crowd_queue_busy, CrowdWord.QUEUE_VERY_BUSY to R.string.crowd_queue_very_busy,
    CrowdWord.BUSIER to R.string.crowd_busier, CrowdWord.QUIETER to R.string.crowd_quieter, CrowdWord.AS_USUAL to R.string.crowd_as_usual,
)

/** How full a gym, a library or a museum is now (SPEC 5.16), or how long the wait is at an emergency room, a border or a ski lift (SPEC 5.19), asked for again every five minutes while the page is open and on the screen. Nothing for any other place. */
@Composable
internal fun CrowdCard(place: Place, ink: Color, dim: Color) {
    val live = LiveSites.live ?: return
    // The kind too: a place opened from a suggestion gets its kind with its details, and before that no operator knows it.
    val now: Crowd = produceState<Crowd?>(null, place.id, place.category) {
        while (true) {
            value = live.crowd(place, OtherSiteSwitches::on) ?: break
            delay(AGAIN_MS)
            AppVisibility.foreground.first { it }
        }
        value = null
    }.value ?: return
    val full = now.percent?.let { stringResource(R.string.crowd_full, it) }
    val wait = now.waitMin?.let { m ->
        when (now.word) {
            CrowdWord.ER_WAIT -> stringResource(R.string.crowd_er_wait, formatDuration(m * 60.0))
            CrowdWord.BORDER_WAIT -> stringResource(R.string.crowd_border_wait, formatDuration(m * 60.0))
            CrowdWord.LIFT_WAIT -> stringResource(R.string.crowd_lift_wait, formatDuration(m * 60.0))
            else -> stringResource(R.string.crowd_wait, m)
        }
    }
    val line = listOfNotNull(now.people?.let { pluralStringResource(R.plurals.crowd_people, it, it) }, full, wait, now.word?.let { SAYS[it] }?.let { stringResource(it) })
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(stringResource(R.string.crowd_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ink)
        Text(line.joinToString(" \u00B7 "), style = MaterialTheme.typography.bodyMedium, color = ink)
        now.lifts.take(LONGEST).forEach { lift ->
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(lift.name, style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(formatDuration(lift.minutes * 60.0), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = ink, modifier = Modifier.padding(start = 12.dp))
            }
        }
        Text(
            stringResource(R.string.place_fuel_source_at, now.label, app.vela.ui.formatDateTime(LocalContext.current, now.measuredMs, withYear = false)),
            style = MaterialTheme.typography.labelMedium, color = dim,
        )
    }
}
