package app.vela.ui.place

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.core.model.Place
import app.vela.core.model.PlaceAction
import app.vela.core.placedata.PartnerPageRoute
import app.vela.ui.GoogleFree
import app.vela.ui.HideExternalLinks
import app.vela.ui.InAppBrowser
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym

/** The buttons Google lists for the place (Reserve a table, Order online, Book online), or the one link of an older reply. */
internal fun placeActionsOf(place: Place): List<PlaceAction> = place.actions.ifEmpty {
    val label = place.actionLabel
    val url = place.actionUrl
    if (!label.isNullOrBlank() && url != null) listOf(PlaceAction(0, label, null, url)) else emptyList()
}

/** A fork and knife for an order or a link of unknown kind, a calendar for anything booked. */
internal fun actionIconFor(kind: Int): ImageVector = if (kind == 4 || kind == 0) Sym.Restaurant else Sym.Event

/** The first two buttons side by side with their full text; a single one spans the width. Hidden with the other external links. */
@Composable
internal fun PlaceActionButtons(place: Place, dark: Boolean) {
    if (HideExternalLinks.on.value) return
    val actions = placeActionsOf(place).take(2)
    if (actions.isEmpty()) return
    val context = LocalContext.current
    val shape = RoundedCornerShape(12.dp)
    val accent = MaterialTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEach { act ->
            Row(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(shape).background(accent.copy(alpha = 0.13f)).dpadHighlight(shape)
                    .clickable { openPartnerAction(context, act, dark) }.padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(actionIconFor(act.kind), contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(act.label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * A place action's button (Reserve a table, Order online, Book online). Google's own page for it opens in
 * [PartnerPageActivity], any other link in a browser tab. "Use Vela without Google" goes straight to the partner.
 */
internal fun openPartnerAction(context: Context, act: PlaceAction, dark: Boolean) {
    act.directUrl?.takeIf { GoogleFree.on.value }?.let { InAppBrowser.open(context, it); return }
    if (PartnerPageRoute.isGooglePartnerPage(act.url)) {
        val i = Intent(context, PartnerPageActivity::class.java)
            .apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            .putExtra(PartnerPageActivity.EXTRA_URL, act.url)
            .putExtra(PartnerPageActivity.EXTRA_DARK, dark)
            .putExtra(PartnerPageActivity.EXTRA_PROVIDER, act.provider)
            .putExtra(PartnerPageActivity.EXTRA_DIRECT_URL, act.directUrl)
        if (runCatching { context.startActivity(i) }.isSuccess) return
    }
    InAppBrowser.open(context, act.url)
}
