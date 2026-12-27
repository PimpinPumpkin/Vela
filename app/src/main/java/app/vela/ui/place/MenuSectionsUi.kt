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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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
internal fun MenuLinkRow(url: String, dark: Boolean, onOpen: () -> Unit) {
    val host = menuLinkHost(url) ?: return
    val shape = RoundedCornerShape(8.dp)
    val ink = menuTitleInk(dark)
    val link = if (dark) Color(0xFF58B9CA) else Color(0xFF007B8B)
    Box(Modifier.fillMaxWidth().height(1.dp).background(if (dark) Color(0xFF5F6368) else Color(0xFFDADCE0)))
    Row(
        Modifier.fillMaxWidth().padding(bottom = 14.dp).height(47.dp).dpadHighlight(shape).clickable(onClick = onOpen),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Sym.Language, contentDescription = null, tint = link, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(16.dp))
        Text(
            stringResource(R.string.place_menu_link) + " · ",
            style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 1,
        )
        Text(host, style = MaterialTheme.typography.bodyMedium, color = link, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A menu written per weekday ("Tuesday Menu") starts with today's, the days before it follow at the end; any other menu stays as it is.
 *  The day is read in English and in [locale]. */
internal fun menuFromToday(sections: List<MenuSection>, today: java.time.DayOfWeek, locale: java.util.Locale = java.util.Locale.getDefault()): List<MenuSection> {
    val names = listOf(java.util.Locale.ENGLISH, locale).map { today.getDisplayName(java.time.format.TextStyle.FULL, it).lowercase(it) }
    val first = sections.indexOfFirst { s -> names.any { s.title.trim().lowercase().startsWith(it) } }
    return if (first <= 0) sections else sections.drop(first) + sections.take(first)
}

/** The menu's own white (near black by day). */
private fun menuTitleInk(dark: Boolean) = if (dark) Color.White else Color(0xFF202124)

/** The Menu tab's headings "Highlights" and each section's. */
internal val MENU_HEADING: TextStyle
    @Composable get() = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 25.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)

/** The band between the Menu tab's parts, from edge to edge of the sheet. */
@Composable
internal fun MenuBand(dark: Boolean) {
    Box(Modifier.pageBleed(16.dp).fillMaxWidth().height(10.dp).background(if (dark) Color(0xFF27292A) else Color(0xFFF1F3F4)))
}

/** "Show more" / "Show less" under a long part of the menu. */
@Composable
internal fun MenuMoreRow(open: Boolean, ink: Color, onTap: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 2.dp).height(48.dp).dpadHighlight(RoundedCornerShape(8.dp)).clickable(onClick = onTap),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (open) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(4.dp))
        Text(stringResource(if (open) R.string.place_menu_show_less else R.string.place_menu_show_more), style = MaterialTheme.typography.labelLarge, color = ink)
    }
}

/** Item rows composed with the Menu tab, and added each frame after that. */
private const val MENU_FIRST_ITEMS = 12
private const val MENU_STEP_ITEMS = 6

/** How many sections to have composed after [shown]: whole sections until [rows] more item rows are in. [counts] is each section's drawn rows. */
internal fun menuSectionsNext(counts: List<Int>, shown: Int, rows: Int): Int {
    var n = shown
    var added = 0
    while (n < counts.size && added < rows) { added += counts[n]; n++ }
    return n
}

/**
 * The menu's sections under the Highlights: a 20 sp title, then one row per item (name, description and price under it in gray) with 1 dp rules,
 * a band between sections, and a "Show more" row on a section longer than [MENU_SECTION_COLLAPSED]. [requesters] has one entry per section
 * so the chip row can scroll to it. Item names, descriptions and prices are drawn exactly as the listing wrote them. The sections are composed
 * a few rows per frame: a long menu is hundreds of rows, and composed at once it stopped the page half way through the change of tabs.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MenuSectionsBlock(
    sections: List<MenuSection>,
    requesters: List<BringIntoViewRequester>,
    dark: Boolean,
    key: Any,
    pin: SectionPin? = null,
    firstIndex: Int = 0,
) {
    val counts = remember(sections) { sections.map { menuItemsShown(it.items.size, false) } }
    var composed by remember(key, sections) { mutableIntStateOf(menuSectionsNext(counts, 0, MENU_FIRST_ITEMS)) }
    LaunchedEffect(key, sections) {
        while (composed < sections.size) {
            withFrameNanos { }
            composed = menuSectionsNext(counts, composed, MENU_STEP_ITEMS)
        }
    }
    Column(Modifier.fillMaxWidth()) {
        for (si in 0 until minOf(composed, sections.size)) {
            MenuSectionView(sections[si], requesters[si], dark, key, si, pin, firstIndex + si, last = si == sections.lastIndex)
        }
    }
}

/** One section of [MenuSectionsBlock], its own scope so the sections already drawn are skipped as more arrive. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MenuSectionView(
    section: MenuSection, requester: BringIntoViewRequester, dark: Boolean, key: Any, index: Int, pin: SectionPin?, chip: Int, last: Boolean,
) {
    val rule = if (dark) Color(0xFF5F6368) else Color(0xFFDADCE0)
    val ink = menuTitleInk(dark)
    val dim = if (dark) Color(0xFF9AA0A6) else Color(0xFF70757A)
    var expanded by remember(key, index) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Text(
            section.title, style = MENU_HEADING, color = ink,
            modifier = Modifier.sectionAnchor(pin, chip).bringIntoViewRequester(requester).padding(top = 19.4.dp, bottom = 4.6.dp),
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
        if (section.items.size > MENU_SECTION_COLLAPSED) MenuMoreRow(expanded, ink) { expanded = !expanded }
        if (!last) MenuBand(dark)
    }
}
