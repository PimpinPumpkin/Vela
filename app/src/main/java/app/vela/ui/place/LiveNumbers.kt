package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.feed.Feed
import app.vela.core.feed.ParkWaits
import app.vela.core.feed.RideWaits
import app.vela.core.model.Place
import app.vela.ui.FeedSwitches
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight

/** Theme parks by their category, in the languages the park lists cover. */
private val PARK = Regex(
    "theme ?park|amusement ?park|water ?park|freizeitpark|vergn\u00fcgungspark|themenpark|parc d.attractions|parc \u00e0 th\u00e8me|parque de atracciones|parque de divers|parque tem\u00e1tico|" +
        "parco divertimenti|parco a tema|pretpark|attractiepark|themapark|n\u00f6jespark|forlystelsespark|\u904a\u5712\u5730|\u30c6\u30fc\u30de\u30d1\u30fc\u30af|\u6e38\u4e50\u56ed|\u4e3b\u9898\u516c\u56ed|\ub180\uc774\uacf5\uc6d0|\ud14c\ub9c8\ud30c\ud06c",
    RegexOption.IGNORE_CASE,
)

internal fun isThemePark(p: Place): Boolean = p.category?.let(PARK::containsMatchIn) == true

private const val FIRST_ROWS = 5

/** The waits at an open theme park (SPEC 5.14): the average and the longest ones, all on a tap, with the
 *  time they were measured and the feeds they are from. Nothing for any other place, and nothing until
 *  they are in. */
@Composable
internal fun RideWaitsCard(place: Place, ink: Color, dim: Color, dark: Boolean) {
    if (!isThemePark(place)) return
    val feeds = FeedSwitches.feeds ?: return
    val waits: ParkWaits = produceState<ParkWaits?>(null, place.id, FeedSwitches.isOn(Feed.THEME_PARKS), FeedSwitches.isOn(Feed.QUEUE_TIMES)) {
        value = RideWaits(feeds).of(place.name, place.location)
    }.value ?: return
    var all by remember(place.id) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(16.dp)).background(SheetPalette.row(dark)).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.ride_waits_title), style = MaterialTheme.typography.titleSmall, color = ink)
        Text(
            stringResource(R.string.ride_waits_average, waits.averageMin, app.vela.ui.formatDateTime(androidx.compose.ui.platform.LocalContext.current, waits.atMs, withYear = false)),
            style = MaterialTheme.typography.bodyMedium, color = dim,
        )
        (if (all) waits.rides else waits.rides.take(FIRST_ROWS)).forEach { r ->
            Row(Modifier.fillMaxWidth()) {
                Text(r.name, style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                Text(pluralStringResource(R.plurals.ride_waits_minutes, r.minutes, r.minutes), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = ink)
            }
        }
        if (waits.rides.size > FIRST_ROWS) {
            TextButton(onClick = { all = !all }, modifier = Modifier.dpadHighlight(RoundedCornerShape(8.dp))) {
                Text(if (all) stringResource(R.string.ride_waits_fewer) else pluralStringResource(R.plurals.ride_waits_all, waits.rides.size, waits.rides.size))
            }
        }
        FeedCredits(waits.credits, dim)
    }
}

/** Who the numbers are from, each a link to it: every feed asks for that. */
@Composable
internal fun FeedCredits(feeds: List<Feed>, color: Color, modifier: Modifier = Modifier) {
    val uri = LocalUriHandler.current
    Column(modifier) {
        feeds.distinct().forEach { f ->
            Text(
                f.credit, style = MaterialTheme.typography.labelSmall, color = color, textDecoration = TextDecoration.Underline,
                modifier = Modifier.dpadHighlight(RoundedCornerShape(4.dp)).clickable { runCatching { uri.openUri(f.link) } }.padding(vertical = 2.dp),
            )
        }
    }
}
