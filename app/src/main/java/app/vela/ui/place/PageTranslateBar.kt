package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.SymOutlined

internal const val PAGE_BAR_DP = 48

/**
 * The slim top bar of the partner page: the page's host on the left with, under it while translation is in play, one status line
 * (the offer "Translate this page", "Translating...", "Translated · Show original", or the failure and Try again), and the
 * globe (Translate) on the right. The status lives in the bar so it never covers the page's own title.
 */
@Composable
internal fun PageTranslateBar(
    host: String, state: PageTranslator.State, dark: Boolean, onGlobe: () -> Unit, onTranslate: () -> Unit, onOriginal: () -> Unit,
) {
    val bg = if (dark) Color(0xFF1F1F1F) else Color.White
    val ink = if (dark) Color(0xFFE8EAED) else Color(0xFF202124)
    val dim = if (dark) Color(0xFF9AA0A6) else Color(0xFF5F6368)
    val accent = if (dark) Color(0xFF8AB4F8) else Color(0xFF1A73E8)
    val on = state == PageTranslator.State.Translated || state == PageTranslator.State.Working
    val description = stringResource(R.string.partner_page_translate)
    Row(
        Modifier.fillMaxWidth().height(PAGE_BAR_DP.dp).background(bg).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(host, color = ink, fontSize = if (state == PageTranslator.State.Idle) 15.sp else 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            when (state) {
                PageTranslator.State.Offer ->
                    Text(stringResource(R.string.partner_page_translate_offer), color = accent, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, modifier = Modifier.dpadHighlight(RoundedCornerShape(4.dp)).clickable(onClick = onTranslate))
                PageTranslator.State.Working ->
                    Text(stringResource(R.string.partner_page_translating), color = dim, fontSize = 12.sp, maxLines = 1)
                PageTranslator.State.Translated ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.partner_page_translated), color = dim, fontSize = 12.sp, maxLines = 1)
                        Text(stringResource(R.string.partner_page_show_original), color = accent, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, modifier = Modifier.dpadHighlight(RoundedCornerShape(4.dp)).clickable(onClick = onOriginal))
                    }
                PageTranslator.State.Failed ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.partner_page_translate_failed), color = dim, fontSize = 12.sp, maxLines = 1)
                        Text(stringResource(R.string.partner_page_retry), color = accent, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, modifier = Modifier.dpadHighlight(RoundedCornerShape(4.dp)).clickable(onClick = onTranslate))
                    }
                PageTranslator.State.Idle -> {}
            }
        }
        Box(
            Modifier.size(48.dp).semantics { contentDescription = description }.dpadHighlight(CircleShape).clickable(role = Role.Button, onClick = onGlobe),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(if (on) Color(0xFF1A73E8) else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SymOutlined.Language, contentDescription = null, tint = if (on) Color.White else ink, modifier = Modifier.size(20.dp))
            }
        }
    }
}
