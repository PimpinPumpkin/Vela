package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.Place
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.theme.isAppInDarkTheme

/** What the Overview's Menu section draws, decided from what is known. */
internal data class MenuSectionPlan(val menuPhoto: String?, val dishes: List<MenuDish>, val price: String?, val reports: Int?, val hasTab: Boolean, val link: String?, val buckets: List<app.vela.core.model.PriceBucket> = emptyList()) {
    val visible: Boolean get() = menuPhoto != null || dishes.isNotEmpty() || link != null || hasTab
}

internal fun menuSectionPlan(place: Place, entry: PhotoTabsEntry, hideLinks: Boolean): MenuSectionPlan {
    val pt = place.popularTimes
    return MenuSectionPlan(
        menuPhoto = entry.menu.urls.firstOrNull(),
        dishes = menuDishes(place, entry).take(8),
        price = pt?.priceRange,
        reports = pt?.priceReports,
        buckets = pt?.priceBuckets.orEmpty(),
        hasTab = menuTabHasContent(place, entry),
        link = PhotoTabs.extra(place)?.link?.takeIf { !hideLinks },
    )
}

/**
 * The menu on Overview, after popular times: the first menu photo and the popular dishes in a row, what people pay per
 * person when they said so (a tap shows how the answers split), and "See the menu", which opens the Menu tab. Food places
 * only. Asks for nothing until it shows, and then for the photo tabs and one page of menu photos ([PhotoTabs]).
 */
@Composable
internal fun OverviewMenu(place: Place, ink: Color, dim: Color, onOpenMenu: () -> Unit) {
    val food = remember(place.category) { app.vela.ui.map.PoiIcons.groupFor(null, place.category, place.placeType) == "food" }
    if (!food) return
    val fid = place.featureId
    val allowed = PhotoTabs.allowed()
    // Keyed on the chips too: the Photos tab may have started their request first, and the menu page follows them.
    val haveChips = PhotoTabs.entry(fid).chips != null
    LaunchedEffect(fid, allowed, haveChips) { if (allowed) PhotoTabs.ensureMenu(fid) }
    LaunchedEffect(place.id) { PhotoTabs.ensureExtra(place) }
    val dark = isAppInDarkTheme()
    val context = LocalContext.current
    val plan = menuSectionPlan(place, PhotoTabs.entry(fid), app.vela.ui.HideExternalLinks.on.value)
    if (!plan.visible) return
    Column(Modifier.fillMaxWidth().padding(top = 28.dp)) {
        Box(Modifier.fillMaxWidth().height(48.dp).padding(start = 4.dp), contentAlignment = Alignment.CenterStart) {
            Text(stringResource(R.string.place_tab_menu), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, color = ink)
        }
        if (plan.menuPhoto != null || plan.dishes.isNotEmpty()) {
            Row(
                Modifier.pageBleed(16.dp).fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val tile = Modifier.width(156.dp).height(195.dp)
                plan.menuPhoto?.let { u ->
                    MenuTile(u, tile, label = stringResource(R.string.place_tab_menu), labelIcon = Sym.PhotoLibrary, onClick = onOpenMenu.takeIf { plan.hasTab })
                }
                val popular = stringResource(R.string.place_menu_popular)
                plan.dishes.forEach { d -> MenuTile(d.photoUrl, tile, badge = popular, label = d.name, onClick = onOpenMenu.takeIf { plan.hasTab }) }
            }
        }
        plan.price?.let { price ->
            var open by remember(place.id) { mutableStateOf(false) }
            // The menu's link is the second row of the same card group.
            val low = if (plan.link != null) 4.dp else 20.dp
            val shape = RoundedCornerShape(20.dp, 20.dp, low, low)
            val base = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, letterSpacing = 0.sp)
            Column(Modifier.padding(horizontal = 4.dp).padding(top = 16.dp).fillMaxWidth().clip(shape).background(menuCardFill(dark)).dpadHighlight(shape).clickable { open = !open }) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Sym.LocalAtm, null, tint = ink, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(16.dp))
                Text(
                    androidx.compose.ui.text.buildAnnotatedString {
                        append(stringResource(R.string.place_menu_price_per_person, price))
                        plan.reports?.let {
                            withStyle(androidx.compose.ui.text.SpanStyle(color = dim)) { append(" · " + androidx.compose.ui.res.pluralStringResource(R.plurals.place_menu_price_reports, it, it)) }
                        }
                    },
                    style = base, color = ink, maxLines = if (open) 3 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)), contentAlignment = Alignment.Center) {
                    val chevron by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, androidx.compose.animation.core.tween(200), label = "menuChevron")
                    Icon(Sym.ExpandMore, null, tint = ink, modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = chevron })
                }
            }
            androidx.compose.animation.AnimatedVisibility(open && plan.buckets.isNotEmpty()) { PriceHistogram(plan.buckets, base, dim, dark, Modifier.padding(start = 60.dp, end = 16.dp, bottom = 16.dp)) }
            }
        }
        plan.link?.let { url ->
            val top = if (plan.price != null) 4.dp else 20.dp
            val shape = RoundedCornerShape(top, top, 20.dp, 20.dp)
            Row(
                Modifier.padding(horizontal = 4.dp).padding(top = if (plan.price != null) 2.dp else 16.dp).fillMaxWidth().clip(shape).background(menuCardFill(dark))
                    .dpadHighlight(shape).clickable { openLink(context, url) }.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Sym.Language, null, tint = ink, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(stringResource(R.string.place_tab_menu), style = MaterialTheme.typography.bodyMedium, color = ink)
                    menuLinkHost(url)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        if (plan.hasTab) { // without a tab the pill would only open what the link row above already does
            androidx.compose.material3.FilledTonalButton(
                onClick = onOpenMenu,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).dpadHighlight(CircleShape),
            ) {
                Text(stringResource(R.string.place_see_the_menu))
                Spacer(Modifier.width(4.dp))
                Icon(Sym.ChevronRight, null, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** The fill of the Overview's menu cards. */
private fun menuCardFill(dark: Boolean) = if (dark) Color(0xFF1A2122) else Color(0xFFEFF5F6)

/** How the answers split: a bar per price range, as long as its share. */
@Composable
private fun PriceHistogram(buckets: List<app.vela.core.model.PriceBucket>, style: androidx.compose.ui.text.TextStyle, dim: Color, dark: Boolean, modifier: Modifier) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val labelW = remember(buckets, style) { with(density) { buckets.maxOf { measurer.measure(it.label, style).size.width }.toDp() } }
    val track = if (dark) Color(0xFF131313) else Color(0xFFE8EAED)
    Column(modifier.padding(top = 4.dp)) {
        buckets.forEach { b ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(b.label, style = style, color = dim, maxLines = 1, modifier = Modifier.width(labelW))
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(track)) {
                    Box(Modifier.fillMaxWidth((b.percent / 100f).coerceIn(0.03f, 1f)).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFFFFBB2A)))
                }
            }
        }
    }
}
