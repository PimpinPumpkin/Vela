package app.vela.ui.place

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.data.OtherSiteInfo
import app.vela.ui.dpadHighlight

private val FIELDS = mapOf(
    "rating" to R.string.source_field_rating, "hours" to R.string.source_field_hours, "phone" to R.string.source_field_phone,
    "photos" to R.string.source_field_photos, "busy" to R.string.source_field_busy,
    "menu" to R.string.source_field_menu,
)

/** Who gave what of this page that is not the place's own (SPEC 5.15): "KAYAK: rating, photos". */
@Composable
internal fun OtherSiteCredits(credits: Map<String, String>, dim: Color) {
    if (credits.isEmpty()) return
    val lines = credits.entries.groupBy({ it.value }, { it.key }).map { (site, fields) ->
        val names = fields.mapNotNull { FIELDS[it] }.map { stringResource(it) }
        stringResource(R.string.source_credit, site, names.joinToString(", "))
    }
    Text(lines.joinToString("\n"), style = MaterialTheme.typography.labelMedium, color = dim, modifier = Modifier.padding(top = 6.dp))
}

/** The reviews other sites have, each site under its name, below the place's own. */
@Composable
internal fun OtherSiteReviews(placeId: String, ink: Color, row: @Composable (app.vela.core.model.Review) -> Unit) {
    OtherSiteInfo.of(placeId)?.reviews.orEmpty().forEach { s ->
        Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
            val page = s.page
            val uri = LocalUriHandler.current
            // A site with a page for the place opens it there.
            Text(
                stringResource(R.string.source_reviews_on, OtherSiteInfo.creditOf(s)), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = ink,
                textDecoration = if (page != null) TextDecoration.Underline else null,
                modifier = if (page == null) Modifier else Modifier.dpadHighlight(RoundedCornerShape(4.dp)).clickable { runCatching { uri.openUri(page) } },
            )
            OtherSiteInfo.reviewsOf(s).forEach { row(it) }
        }
    }
}

/** While the sheet is scrolled, what other sites answer waits: nothing above the reader's line moves. */
@Composable
internal fun OtherSitesWait(body: androidx.compose.foundation.ScrollState) {
    androidx.compose.runtime.DisposableEffect(body) {
        val scrolled = { body.value > 0 }
        OtherSiteInfo.reading = scrolled
        onDispose { if (OtherSiteInfo.reading === scrolled) OtherSiteInfo.reading = { false } }
    }
}
