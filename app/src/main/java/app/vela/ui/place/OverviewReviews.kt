package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.Place
import app.vela.core.model.Review
import app.vela.ui.ReviewActions
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.theme.isAppInDarkTheme

/** The Reviews tab lists every topic, the Overview the first few. */
private const val OVERVIEW_TOPICS = 6
private const val OVERVIEW_CARDS = 2

/**
 * The reviews on the Overview: the rating with its star counts, the topics, two quotes that name one, and the first two
 * reviews. Everything but a card's own buttons opens the Reviews tab. The cards ask for reviews only through
 * [ReviewActions.overviewSeen], which sends one request at most and never loads the hidden page.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OverviewReviews(place: Place, reviews: List<Review>, ink: Color, dim: Color, onOpen: () -> Unit, onPhotoTap: (List<String>, Int, String?) -> Unit) {
    val dark = isAppInDarkTheme()
    val topics = place.reviewTopics.take(OVERVIEW_TOPICS)
    val quotes = remember(place.reviewTopics, reviews) { ReviewSnippets.pick(topics, reviews) }
    val asked = remember(place.id) { BooleanArray(1) }
    Column(
        Modifier.fillMaxWidth().padding(top = 18.dp).onGloballyPositioned { c ->
            if (!asked[0] && reviews.isEmpty() && c.isAttached && c.boundsInWindow().height > 0f) { asked[0] = true; ReviewActions.overviewSeen?.invoke() }
        },
    ) {
        val shape = RoundedCornerShape(8.dp)
        Text(stringResource(R.string.place_review_summary), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = ink)
        RatingFigures(place, ink, dim, holdBars = false, modifier = Modifier.padding(top = 6.dp).clip(shape).dpadHighlight(shape).clickable(onClick = onOpen).padding(vertical = 6.dp))
        if (topics.isNotEmpty()) FlowRow(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            topics.forEach { t ->
                Row(
                    Modifier.height(32.dp).clip(CircleShape).background(ReviewLook.chip(dark, false)).dpadHighlight(CircleShape).clickable(onClick = onOpen).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(t.label, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1)
                    t.count?.let { Text(" $it", style = MaterialTheme.typography.labelLarge, color = dim, maxLines = 1) }
                }
            }
        }
        // Without a quote of our own, the one line Google put in the place's reply.
        if (quotes.isNotEmpty()) Column(Modifier.padding(top = 8.dp)) { quotes.forEach { Quote(it, ink, onOpen) } }
        else place.featuredReview?.let { Quote(ReviewSnippet(Review("", null, 0, null, null), "\u201c$it\u201d", 0, 0), ink, onOpen, avatar = false) }
        RateAndReview(place, ink, dim, Modifier.padding(top = 16.dp))
        if (reviews.isNotEmpty()) {
            Text(stringResource(R.string.place_reviews_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = ink, modifier = Modifier.padding(top = 16.dp))
            reviews.take(OVERVIEW_CARDS).forEach { r -> key(r.id ?: (r.author + r.text)) { ReviewCard(r, place, ink, dim, dark, onPhotoTap, "") } }
        }
        FilledTonalButton(onClick = onOpen, shape = CircleShape, modifier = Modifier.fillMaxWidth().padding(top = 14.dp).dpadHighlight(CircleShape)) {
            Text(stringResource(R.string.place_show_reviews))
        }
    }
}

/** A sentence from a review with its topic in bold. */
@Composable
private fun Quote(s: ReviewSnippet, ink: Color, onOpen: () -> Unit, avatar: Boolean = true) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(shape).dpadHighlight(shape).clickable(onClick = onOpen).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (avatar) { Avatar(s.review, 36.dp); Spacer(Modifier.width(12.dp)) }
        Text(
            buildAnnotatedString { append(s.text); addStyle(SpanStyle(fontWeight = FontWeight.Bold), s.boldFrom, s.boldTo) },
            style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        Icon(Sym.ChevronRight, null, tint = ink, modifier = Modifier.padding(start = 8.dp).size(22.dp))
    }
}
