package app.vela.ui.place

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.google.parse.PhotoChip
import app.vela.core.model.Place
import app.vela.core.placedata.PhotoGroups
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import coil.compose.AsyncImage

/** One tile of the Photos tab's mosaic: which photo and the tile's height over its width. */
internal data class MosaicCell(val index: Int, val ratio: Float)

/** The tiles' height over width, repeated: the pager gives no size per photo, so the rhythm is fixed. */
internal val MOSAIC_RATIOS = listOf(0.78f, 1.28f, 1.0f, 1.5f, 0.9f, 1.15f)

/** Two columns of equal width; each next photo goes to the shorter column (the left on a tie), so the columns end within one tile of each other. */
internal fun mosaicColumns(count: Int, ratios: List<Float> = MOSAIC_RATIOS): Pair<List<MosaicCell>, List<MosaicCell>> {
    val left = ArrayList<MosaicCell>(); val right = ArrayList<MosaicCell>()
    var hl = 0f; var hr = 0f
    for (i in 0 until count) {
        val c = MosaicCell(i, ratios[i % ratios.size])
        if (hl <= hr) { left += c; hl += c.ratio } else { right += c; hr += c.ratio }
    }
    return left to right
}

/** The browser's tabs without photos: Street View and Videos. */
private val UNSUPPORTED_TABS = setOf("CgIgARICCAI=", "CgIgARICCAQ=")

/** The chips to draw: the browser's tabs (All first, as Google lists them) then its dishes, minus the tabs that hold no photos here. */
internal fun photoChipsToShow(chips: List<PhotoChip>?): List<PhotoChip> = chips.orEmpty().filter { it.token !in UNSUPPORTED_TABS }

private const val ALL_TOKEN = "CgIgAQ=="

/**
 * The Photos tab: a row of tiles for the photo browser's tabs and dishes (All, Latest, Menu, Food and drink),
 * then the picked one's photos in two columns, more of them as the end scrolls in. The tabs are one request
 * ([PhotoTabs]). All shows the place's own gallery and pages with [onMore]. Without tabs from Google the
 * gallery's own categories and dates stand in ([PhotoGroups]).
 */
@Composable
internal fun PhotosTab(
    place: Place,
    ink: Color,
    dim: Color,
    loading: Boolean,
    more: Boolean,
    onMore: () -> Unit,
    onCategories: (() -> Unit)?,
    onOpen: (urls: List<String>, dates: List<String?>, start: Int) -> Unit,
) {
    val context = LocalContext.current
    val fid = place.featureId
    val allowed = PhotoTabs.allowed()
    LaunchedEffect(fid, allowed) { if (allowed) PhotoTabs.ensureChips(fid) }
    val entry = PhotoTabs.entry(fid)
    val chips = photoChipsToShow(entry.chips)
    // No chips from Google: the gallery's own category tags stand in.
    val cats = remember(place.photoCategories) { place.photoCategories.filterNotNull().distinct() }
    // Latest (newest first, from the photos' dates) and each category that holds a photo.
    val groups = remember(place.photoCategories, place.photoDates, place.photoUrls.size) {
        PhotoGroups.chips(place.photoCategories, place.photoDates, place.photoUrls.size)
    }
    val useChips = chips.isNotEmpty()
    if (!useChips && !entry.chipsLoading && (entry.failed || !allowed) && cats.isEmpty() && onCategories != null) LaunchedEffect(place.id) { onCategories() }
    var picked by remember(place.id) { mutableStateOf(ALL_TOKEN) }
    val allPicked = picked == ALL_TOKEN
    LaunchedEffect(fid, picked) { if (useChips && !allPicked) PhotoTabs.ensureTab(fid, picked) }

    val tab = entry.tabs[picked]
    val urls: List<String>
    val dates: List<String?>
    if (!useChips && !allPicked) {
        val idx = groups.firstOrNull { it.token == picked }?.indices ?: place.photoUrls.indices.filter { place.photoCategories.getOrNull(it) == picked }
        urls = idx.map { place.photoUrls[it] }; dates = idx.map { place.photoDates.getOrNull(it) }
    } else if (allPicked || !useChips) {
        urls = place.photoUrls; dates = place.photoDates
    } else {
        urls = tab?.urls.orEmpty(); dates = urls.map { null }
    }

    Column(Modifier.fillMaxWidth()) {
        val shown: List<Triple<String, String, String?>> = if (useChips) chips.map { Triple(it.token, it.label, it.thumbUrl) }
        else if (groups.isNotEmpty()) listOf(Triple(ALL_TOKEN, stringResource(R.string.place_photos_all), place.photoUrls.firstOrNull())) +
            groups.map { g -> Triple(g.token, if (g.token == PhotoGroups.LATEST) stringResource(R.string.place_photos_latest) else g.label, g.indices.firstOrNull()?.let { place.photoUrls.getOrNull(it) }) }
        else emptyList()
        if (shown.isNotEmpty()) {
            Row(
                Modifier.pageBleed(16.dp).fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                shown.forEach { (token, label, thumb) ->
                    val shape = RoundedCornerShape(14.dp)
                    val on = token == picked
                    Box(
                        Modifier.width(115.dp).height(150.dp).clip(shape).background(dim.copy(alpha = 0.25f)).dpadHighlight(shape)
                            .let { if (on) it.border(BorderStroke(3.dp, MaterialTheme.colorScheme.primary), shape) else it }
                            .clickable { picked = token },
                    ) {
                        thumb?.let { AsyncImage(model = it.atWidth(400), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))))
                        Text(
                            label, style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp, lineHeight = 22.sp), fontWeight = FontWeight.Bold, color = Color.White,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
                        )
                    }
                }
            }
            HorizontalDivider(Modifier.pageBleed(16.dp).padding(top = 8.dp), thickness = 1.dp, color = dim.copy(alpha = 0.25f))
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    shown.firstOrNull { it.first == picked }?.second ?: stringResource(R.string.place_photos_all),
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!app.vela.ui.HideExternalLinks.on.value) {
                    // Adding one needs a Google account, so this is Google's own page of the place.
                    androidx.compose.material3.FilledTonalButton(onClick = { openLink(context, sharePlaceUrl(place)) }, modifier = Modifier.dpadHighlight(CircleShape)) {
                        Icon(Sym.Add, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.place_photos_add))
                    }
                }
            }
        }

        if (urls.isEmpty() && !loading && tab?.loading != true) {
            Text(stringResource(R.string.place_no_photos), style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.padding(vertical = 8.dp))
        }
        val (left, right) = remember(urls.size) { mosaicColumns(urls.size) }
        // A category pick swaps the whole grid: the new grid fades up (not on the first open, the tab's own fade covers that).
        val gridAlpha = remember { androidx.compose.animation.core.Animatable(1f) }
        val gridSeen = remember { booleanArrayOf(false) }
        LaunchedEffect(picked) {
            if (!gridSeen[0]) { gridSeen[0] = true; return@LaunchedEffect }
            gridAlpha.snapTo(0f)
            gridAlpha.animateTo(1f, androidx.compose.animation.core.tween(210))
        }
        Row(Modifier.fillMaxWidth().graphicsLayer { alpha = gridAlpha.value }, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (col in listOf(left, right)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    col.forEach { c ->
                        val shape = RoundedCornerShape(10.dp)
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(1f / c.ratio).clip(shape).background(dim.copy(alpha = 0.2f)).dpadHighlight(shape)
                                .clickable { onOpen(urls, dates, c.index) },
                        ) {
                            AsyncImage(
                                model = urls[c.index].atWidth(520), contentDescription = stringResource(R.string.place_photo_number, c.index + 1),
                                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
        // Paging: the end of the mosaic scrolling into the window asks for the next page once per photo count.
        val windowH = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
        var pagedAt by remember(place.id, picked) { mutableIntStateOf(-1) }
        val canPage = if (allPicked || !useChips) more else tab?.next != null
        val busy = if (allPicked || !useChips) loading else tab?.loading == true
        if (canPage && !busy) {
            Box(
                Modifier.fillMaxWidth().height(1.dp).onGloballyPositioned { c ->
                    if (c.isAttached && pagedAt != urls.size && c.positionInWindow().y < windowH) {
                        pagedAt = urls.size
                        if (allPicked || !useChips) onMore() else PhotoTabs.moreTab(fid, picked)
                    }
                },
            )
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
        else if (canPage) TextButton(
            onClick = { if (allPicked || !useChips) onMore() else PhotoTabs.moreTab(fid, picked) },
            modifier = Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)),
        ) { Text(stringResource(R.string.place_more_photos)) }
    }
}

/** Draws a row out to the page's edges, past the page's own side padding [h]. */
internal fun Modifier.pageBleed(h: Dp): Modifier = layout { m, c ->
    val px = h.roundToPx()
    val placeable = m.measure(c.copy(minWidth = c.minWidth + 2 * px, maxWidth = c.maxWidth + 2 * px))
    layout(placeable.width - 2 * px, placeable.height) { placeable.place(-px, 0) }
}

internal fun openLink(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}
