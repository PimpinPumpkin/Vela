package app.vela.ui.map

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.search.ShownDistance
import app.vela.core.search.SuggestHighlight

/** Every row of the typed search page is at least this high, with one line of text or two, so rows do not move as replies land. */
internal val SUGGEST_ROW_H = 64.dp

/** [title] with the part already [typed] in [quiet] and what it would complete in [ink], a touch heavier. Plain when nothing of it was typed. */
internal fun suggestTitle(title: String, typed: String, ink: Color, quiet: Color): AnnotatedString = buildAnnotatedString {
    append(title)
    // All of it typed: the row is the answer, not a completion.
    if (SuggestHighlight.coversWhole(typed, title)) return@buildAnnotatedString
    val ranges = SuggestHighlight.typedRanges(typed, title)
    if (ranges.isEmpty()) return@buildAnnotatedString
    addStyle(SpanStyle(color = ink, fontWeight = FontWeight.Medium), 0, title.length)
    ranges.forEach { addStyle(SpanStyle(color = quiet, fontWeight = FontWeight.Normal), it.first, it.last + 1) }
}

/** How far a suggested place is from the live location, null without a live fix or when the row has no location of its own. */
internal fun suggestMeters(my: LatLng?, stale: Boolean, place: LatLng?): Double? {
    val from = ShownDistance.from(my, stale) ?: return null
    return ShownDistance.from(place, stale = false)?.let(from::distanceTo)
}

/** A row's icon with the distance under it. */
@Composable
internal fun SuggestLead(icon: ImageVector, tint: Color, distance: String) {
    Column(Modifier.widthIn(min = 44.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, contentDescription = null, tint = tint)
        Text(distance, style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
    }
}
