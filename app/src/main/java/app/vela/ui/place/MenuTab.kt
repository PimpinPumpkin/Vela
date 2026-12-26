package app.vela.ui.place

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.google.parse.PhotoChip
import app.vela.core.data.google.parse.SearchPhotosParser
import app.vela.core.model.Place
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.theme.isAppInDarkTheme
import coil.compose.AsyncImage
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import kotlinx.coroutines.launch

/**
 * One dish for the Overview carousel and the Highlights grid: its name and photo. Google's own popular dishes ([Place.menuHighlights],
 * when the reply carried them) win; else the dish chips of the photo browser ([PhotoTabsEntry.dishes]), which cost no extra request.
 */
internal data class MenuDish(val name: String, val photoUrl: String)

internal fun menuDishes(place: Place, entry: PhotoTabsEntry): List<MenuDish> {
    val own = place.menuHighlights.mapNotNull { h -> h.photoUrl?.let { MenuDish(h.name, it) } }
    return own.ifEmpty { entry.dishes.mapNotNull { c -> c.thumbUrl?.let { MenuDish(c.label, it) } } }
}

/** The photo browser's "Food & drink" tab. */
internal const val FOOD_TAB_TOKEN = "CgIYIA=="

/**
 * Whether the place serves food or drink, so a Menu tab may show at all. A "Food & drink" tab of Google's
 * always counts, and so does a food category, also while the tabs are still on the way. A grocery store
 * counts only when Google lists a Menu tab for it. Any other place does not, even with a Menu tab: on a
 * pharmacy that is a price board or a flyer. A place with no category at all is not judged.
 */
internal fun menuPlaceServesFood(category: String?, placeType: String?, chips: List<PhotoChip>?): Boolean {
    if (chips?.any { it.token == FOOD_TAB_TOKEN } == true) return true
    if (category.isNullOrBlank() && placeType.isNullOrBlank()) return true
    val name = category.orEmpty().lowercase()
    val type = placeType.orEmpty().uppercase()
    val grocery = GROCERY.any { it in name } || "SUPERMARKET" in type || "GROCERY" in type
    if (grocery) return chips?.any { it.token == SearchPhotosParser.FILTER_MENU } == true
    return "cuisine" in name || app.vela.ui.map.PoiIcons.groupFor(null, category, placeType) == "food"
}
private val GROCERY = listOf("supermarket", "grocery", "convenience", "market", "butcher", "greengrocer", "fishmonger")

/** Whether a results row shows its Menu button. Under Google: menu photos are known, or it is a food place, whose
 *  menu is looked for on the tap. Without Google: only when a source is known to have one ([sourceHasMenu]). */
internal fun menuButtonVisible(googleFree: Boolean, hasMenuPhotos: Boolean, food: Boolean, sourceHasMenu: Boolean): Boolean =
    if (googleFree) hasMenuPhotos || sourceHasMenu else hasMenuPhotos || food

/** [menuButtonVisible] for a row; without Google it also asks for the area's restaurants once. */
@Composable
internal fun menuButtonShown(place: Place): Boolean {
    val free = app.vela.ui.GoogleFree.on.value
    if (free) LaunchedEffect(place.id) { PhotoTabs.ensureArea(place) }
    return menuButtonVisible(free, hasMenuPhotos(place), app.vela.ui.map.PoiIcons.groupFor(place) == "food", free && PhotoTabs.rowKnowsMenu(place))
}

/** Whether the Menu tab shows: there is something for it, or the results row's button asked for it and the look is still on. */
internal fun menuTabVisible(hasTextMenu: Boolean, hasMenuPhotos: Boolean, pillAsked: Boolean, walkInFlight: Boolean): Boolean =
    hasTextMenu || hasMenuPhotos || (pillAsked && walkInFlight)

/**
 * Whether the place has anything for a Menu tab: a text menu, menu photos, dishes, or a menu from outside Google
 * ([PhotoTabs.extra]). The browser also lists what a gas station has ("Filling station"), so dishes count only on a
 * food place or one with a Menu tab.
 */
internal fun menuTabHasContent(place: Place, entry: PhotoTabsEntry): Boolean =
    place.menu.isNotEmpty() || entry.menu.urls.isNotEmpty() || PhotoTabs.extra(place) != null ||
        (menuDishes(place, entry).isNotEmpty() && dishesAreDishes(place, entry))

/** Google's own highlights, a Menu tab, a food place, or a Food & drink tab on a place of no known other group (a gas station with a snack counter is not). */
private fun dishesAreDishes(place: Place, entry: PhotoTabsEntry): Boolean {
    if (place.menuHighlights.isNotEmpty() || entry.hasMenuTab) return true
    val group = app.vela.ui.map.PoiIcons.groupFor(null, place.category, place.placeType)
    return group == "food" || (entry.hasFoodTab && group == "default")
}

/** A dark translucent label over a photo. */
@Composable
internal fun PhotoLabel(text: String, modifier: Modifier = Modifier, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, maxLines: Int = 2) {
    Row(
        modifier.clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 19.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium),
            color = Color.White, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A photo tile (menu page or dish) with an optional top-left badge and bottom-left label. */
@Composable
internal fun MenuTile(
    url: String,
    modifier: Modifier,
    corner: Dp = 16.dp,
    badge: String? = null,
    label: String? = null,
    labelIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(corner)
    var m = modifier.clip(shape).background(Color.Gray.copy(alpha = 0.25f)).dpadHighlight(shape)
    if (onClick != null) m = m.clickable(onClick = onClick)
    Box(m) {
        PlacePhoto(url = url.atWidth(640), contentDescription = label, modifier = Modifier.fillMaxSize(), deferOffScreen = true)
        if (badge != null) PhotoLabel(badge, Modifier.align(Alignment.TopStart).padding(8.dp), maxLines = 1)
        if (label != null) PhotoLabel(label, Modifier.align(Alignment.BottomStart).padding(8.dp), labelIcon)
    }
}

/**
 * The Menu tab: a row of chips (View menu, Highlights, the sections), the menu's photos, the popular dishes as tiles
 * and the menu as text by section with its prices. A part without data is not drawn. The chips also stay under the
 * tab row while the page scrolls ([SectionPin]).
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun MenuTab(
    place: Place,
    ink: Color,
    dim: Color,
    onOpenPhoto: (urls: List<String>, index: Int) -> Unit,
) {
    val context = LocalContext.current
    val dark = isAppInDarkTheme()
    val fid = place.featureId
    val entry = PhotoTabs.entry(fid)
    LaunchedEffect(fid, entry.chips != null) { if (PhotoTabs.allowed()) PhotoTabs.ensureMenu(fid) }
    val photos = entry.menu.urls
    val dishes = menuDishes(place, entry)
    val scope = rememberCoroutineScope()
    val highlightsAt = remember { BringIntoViewRequester() }
    var selected by remember(place.id) { mutableIntStateOf(0) }
    val extra = PhotoTabs.extra(place)
    val menuUrl = extra?.link?.takeIf { !app.vela.ui.HideExternalLinks.on.value }
    // The listing's own text menu comes with the place; else one request, made only because this tab is open.
    LaunchedEffect(fid, place.menu.isEmpty()) { if (place.menu.isEmpty()) PhotoTabs.ensureText(fid) }
    val sections = place.menu.ifEmpty { entry.text.orEmpty() }.ifEmpty { extra?.sections.orEmpty() }
    val menuTexts = remember(dishes, sections) {
        dishes.map { it.name } + sections.flatMap { s -> listOf(s.title) + s.items.flatMap { listOfNotNull(it.name, it.description) } }
    }
    val tt = rememberTextTranslation(place.id, menuTexts, menu = true)
    val shownSections = tt.menu(sections)
    val sectionAt = remember(sections) { sections.map { BringIntoViewRequester() } }
    var allDishes by remember(place.id) { mutableStateOf(false) }
    // The chips also pin under the stuck tab row ([SectionPin]): same labels, same order; "View menu" opens the menu, the rest scroll.
    val pin = LocalSectionPin.current
    val viewLabel = stringResource(R.string.place_view_menu)
    val hiLabel = stringResource(R.string.place_menu_highlights)
    val hasView = photos.isNotEmpty() || menuUrl != null
    val labels = buildList { if (hasView) add(viewLabel); if (dishes.isNotEmpty()) add(hiLabel); shownSections.forEach { add(it.title) } }
    val hiIndex = if (hasView) 1 else 0
    val sectionBase = labels.size - sections.size
    androidx.compose.runtime.SideEffect {
        if (pin != null) {
            if (pin.chips != labels) pin.chips = labels
            pin.hook = { i -> if (hasView && i == 0) { if (menuUrl != null) openLink(context, menuUrl) else onOpenPhoto(photos, 0); true } else false }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        // Chips: "View menu" first, then the parts that scroll into view. Hidden (draw phase) while the pinned copy shows.
        Row(
            Modifier.pageBleed(16.dp).fillMaxWidth().horizontalScroll(rememberScrollState())
                .drawWithContent { if (pin?.pinnedShown != true) drawContent() }.padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            @Composable
            fun Chip(index: Int, label: String, onTap: () -> Unit) {
                val shape = RoundedCornerShape(8.dp)
                Box(
                    Modifier.height(40.dp).clip(shape).background(chipFill(ink, index == selected)).dpadHighlight(shape)
                        .clickable { selected = index; onTap() }.padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(label, style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp, letterSpacing = 0.sp), color = ink, maxLines = 1) }
            }
            if (photos.isNotEmpty() || menuUrl != null) Chip(0, stringResource(R.string.place_view_menu)) {
                if (menuUrl != null) openLink(context, menuUrl) else onOpenPhoto(photos, 0)
            }
            if (dishes.isNotEmpty()) Chip(1, stringResource(R.string.place_menu_highlights)) { scope.launch { highlightsAt.bringIntoView() } }
            shownSections.forEachIndexed { i, s -> Chip(2 + i, s.title) { scope.launch { sectionAt[i].bringIntoView() } } }
        }
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.place_tab_menu), style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp), color = ink,
                modifier = Modifier.weight(1f),
            )
        }
        TextTranslateRow(tt, dim)
        if (photos.isNotEmpty()) {
            val rowState = rememberScrollState()
            Row(
                Modifier.pageBleed(16.dp).fillMaxWidth().horizontalScroll(rowState).padding(horizontal = 20.dp).padding(bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                photos.forEachIndexed { i, u ->
                    MenuTile(u, Modifier.width(112.dp).height(112.dp), corner = 12.dp) { onOpenPhoto(photos, i) }
                }
            }
            // The row pages on when its end comes into view (one request per page, 20 photos). The scroll is read only inside
            // derivedStateOf: as an effect key it recomposed this tab on every frame of a row scroll.
            val nearEnd by remember(rowState) { derivedStateOf { rowState.maxValue > 0 && rowState.value >= rowState.maxValue - 400 } }
            LaunchedEffect(fid, nearEnd, entry.menu.next) {
                if (entry.menu.next != null && nearEnd) PhotoTabs.moreTab(fid, SearchPhotosParser.FILTER_MENU)
            }
        } else if (entry.menu.loading || entry.chipsLoading) {
            Box(Modifier.fillMaxWidth().height(112.dp), contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            }
        }
        if (menuUrl != null) MenuLinkRow(menuUrl, ink, dark) { openLink(context, menuUrl) }
        if (place.menu.isEmpty() && entry.text.isNullOrEmpty() && extra?.provider != null && sections.isNotEmpty()) {
            Text(stringResource(R.string.place_menu_from, extra.provider!!), style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.padding(vertical = 8.dp))
        }
        if (dishes.isNotEmpty()) {
            Box(Modifier.pageBleed(16.dp).fillMaxWidth().height(8.dp).background(if (dark) Color.Black else Color(0xFFF1F3F4)))
            Text(
                stringResource(R.string.place_menu_highlights), style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp), color = ink,
                modifier = Modifier.sectionAnchor(pin, hiIndex).bringIntoViewRequester(highlightsAt).padding(start = 4.dp, top = 24.dp, bottom = 16.dp),
            )
            val popular = stringResource(R.string.place_menu_popular)
            dishes.take(menuDishesShown(dishes.size, allDishes)).chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    pair.forEach { d ->
                        MenuTile(d.photoUrl, Modifier.weight(1f).aspectRatio(0.8f), corner = 14.dp, badge = popular, label = tt.show(d.name)) {
                            onOpenPhoto(dishes.map { it.photoUrl }, dishes.indexOf(d))
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            if (dishes.size > menuDishesShown(dishes.size, false)) {
                Row(
                    Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable { allDishes = !allDishes }.padding(bottom = 16.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (allDishes) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (allDishes) R.string.place_menu_show_less else R.string.place_menu_show_more), style = MaterialTheme.typography.bodyMedium, color = ink)
                }
            }
        }
        if (sections.isNotEmpty()) {
            Box(Modifier.pageBleed(16.dp).fillMaxWidth().height(8.dp).background(if (dark) Color.Black else Color(0xFFF1F3F4)))
            MenuSectionsBlock(shownSections, sectionAt, ink, dim, dark, place.id, pin, sectionBase)
            Spacer(Modifier.height(16.dp))
        } else if (entry.textLoading || PhotoTabs.extraLoading(place)) {
            Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
            }
        }
        if (photos.isEmpty() && dishes.isEmpty() && sections.isEmpty() && menuUrl == null && !entry.menu.loading && !entry.chipsLoading && !entry.textLoading && !PhotoTabs.extraLoading(place)) {
            Text(stringResource(R.string.place_no_menu), style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.padding(vertical = 16.dp))
        }
    }
}
