package app.vela.ui.place

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.MenuSection
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym

/** A section longer than this shows its first [MENU_SECTION_COLLAPSED] items and a "Show more" row. */
internal const val MENU_SECTION_COLLAPSED = 8

/** How many of [count] items a section draws: all of them when [expanded] or when it is no longer than the fold, else the first [MENU_SECTION_COLLAPSED]. */
internal fun menuItemsShown(count: Int, expanded: Boolean): Int =
    if (expanded || count <= MENU_SECTION_COLLAPSED) count else MENU_SECTION_COLLAPSED

/** How many of [count] dishes the Highlights grid draws: four (two rows) until it is expanded. */
internal fun menuDishesShown(count: Int, expanded: Boolean): Int = if (expanded) count else minOf(count, 4)

/** The site a menu link points at (no scheme, no "www."); null when [url] has no host. */
internal fun menuLinkHost(url: String): String? =
    runCatching { java.net.URI(url.trim()).host }.getOrNull()?.removePrefix("www.")?.takeIf { it.isNotBlank() }

/** The "Menu link · site" row under the menu photos: a globe, the words and the site in link blue. */
@Composable
internal fun MenuLinkRow(url: String, ink: Color, dark: Boolean, onOpen: () -> Unit) {
    val host = menuLinkHost(url) ?: return
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.fillMaxWidth().dpadHighlight(shape).clickable(onClick = onOpen).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Sym.Language, contentDescription = null, tint = if (dark) Color(0xFF8AB4F8) else Color(0xFF1A73E8), modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            stringResource(R.string.place_menu_link) + " · ",
            style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 1,
        )
        Text(host, style = MaterialTheme.typography.bodyMedium, color = if (dark) Color(0xFF8AB4F8) else Color(0xFF1A73E8), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The menu's sections under the Highlights: a 20 sp title, then one row per item (name, description and price under it in gray) with 1 dp rules,
 * a 4 dp band between sections, and a "Show more" row on a section longer than [MENU_SECTION_COLLAPSED]. [requesters] has one entry per section
 * so the chip row can scroll to it. Item names, descriptions and prices are drawn exactly as the listing wrote them.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MenuSectionsBlock(
    sections: List<MenuSection>,
    requesters: List<BringIntoViewRequester>,
    ink: Color,
    dim: Color,
    dark: Boolean,
    key: Any,
    pin: SectionPin? = null,
    firstIndex: Int = 0,
) {
    val rule = dim.copy(alpha = 0.3f)
    val band = if (dark) Color.Black else Color(0xFFF1F3F4)
    Column(Modifier.fillMaxWidth()) {
        sections.forEachIndexed { si, section ->
            var expanded by remember(key, si) { mutableStateOf(false) }
            Text(
                section.title,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                color = ink,
                modifier = Modifier.sectionAnchor(pin, firstIndex + si).bringIntoViewRequester(requesters[si]).padding(top = 20.dp, bottom = 4.dp),
            )
            val shown = menuItemsShown(section.items.size, expanded)
            section.items.take(shown).forEachIndexed { ii, item ->
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    Text(item.name, style = MaterialTheme.typography.bodyLarge, color = ink)
                    item.description?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = dim, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                    }
                    item.price?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.padding(top = 2.dp)) }
                }
                if (ii < shown - 1 || shown < section.items.size) Box(Modifier.fillMaxWidth().height(1.dp).background(rule))
            }
            if (section.items.size > MENU_SECTION_COLLAPSED) {
                Row(
                    Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable { expanded = !expanded }.padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (expanded) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (expanded) R.string.place_menu_show_less else R.string.place_menu_show_more), style = MaterialTheme.typography.bodyMedium, color = ink)
                }
            }
            if (si < sections.lastIndex) Box(Modifier.pageBleed(16.dp).fillMaxWidth().padding(top = 8.dp).height(4.dp).background(band))
        }
    }
}
