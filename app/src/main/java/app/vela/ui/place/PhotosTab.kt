package app.vela.ui.place

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import app.vela.ui.theme.isAppInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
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

/** One category tile: its token, its name, its picture, and the age of its newest photo ("Latest" only, when the dates are known). */
private data class CategoryTile(val token: String, val label: String, val thumb: String?, val age: String? = null)

/** The small copy of the category row that stays under the tabs once the tall one has scrolled away; the place sheet draws [content]
 *  when [bottomY] (the tall row's lower rule in the window) has gone under it. */
internal object PhotosTabPin {
    var content by mutableStateOf<(@Composable () -> Unit)?>(null)
    var bottomY by mutableFloatStateOf(Float.MAX_VALUE)
    /** 13 dp above, a 40.5 dp tile, 12.5 dp below and the 1 dp rule. */
    val HEIGHT = 67.5.dp
}

/** The row of category tiles: tall in the page, [small] in the pinned copy (name in the middle, no age). Tiles 111.5 x 148.5 dp
 *  (40.5 dp small), 8.5 dp apart; the picked one has a 4 dp ring on its edge. */
@Composable
private fun CategoryRow(tiles: List<CategoryTile>, picked: String, scroll: ScrollState, small: Boolean, dim: Color, modifier: Modifier, onPick: (String) -> Unit) {
    val ring = MaterialTheme.colorScheme.primary
    Row(modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.5.dp)) {
        tiles.forEach { t ->
            val shape = RoundedCornerShape(8.dp)
            Box(
                Modifier.width(111.5.dp).height(if (small) 40.5.dp else 148.5.dp)
                    .drawWithContent {
                        drawContent()
                        if (t.token == picked) {
                            val out = 0.3.dp.toPx() // a little more of the ring outside the tile than inside
                            drawRoundRect(ring, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out), CornerRadius(8.dp.toPx() + out), Stroke(4.dp.toPx()))
                        }
                    }
                    .clip(shape).background(dim.copy(alpha = 0.25f)).dpadHighlight(shape).clickable { onPick(t.token) },
            ) {
                t.thumb?.let { AsyncImage(model = it.atWidth(400), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))))
                Column(Modifier.align(if (small) Alignment.CenterStart else Alignment.BottomStart).padding(horizontal = 12.dp, vertical = if (small) 0.dp else 12.dp)) {
                    Text(
                        t.label, style = categoryType, color = Color.White, maxLines = if (small) 1 else 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (t.age != null && !small) Text(t.age, style = MaterialTheme.typography.bodySmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The tiles' names and the heading over the grid. */
private val categoryType @Composable get() = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 25.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)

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
        val shown: List<CategoryTile> = if (useChips) chips.map { CategoryTile(it.token, it.label, it.thumbUrl) }
        else if (groups.isNotEmpty()) listOf(CategoryTile(ALL_TOKEN, stringResource(R.string.place_photos_all), place.photoUrls.firstOrNull())) +
            groups.map { g ->
                val first = g.indices.firstOrNull()
                val latest = g.token == PhotoGroups.LATEST
                val age = if (latest) first?.let { place.photoDates.getOrNull(it) }?.let { photoAgeLabel(it) } else null
                CategoryTile(g.token, if (latest) stringResource(R.string.place_photos_latest) else g.label, first?.let { place.photoUrls.getOrNull(it) }, age)
            }
        else emptyList()
        if (shown.isNotEmpty()) {
            val rowScroll = rememberScrollState()
            val rule = dim.copy(alpha = 0.25f)
            val dark = isAppInDarkTheme()
            // One lambda per content, so publishing it never asks the sheet to redraw for nothing.
            val small: @Composable () -> Unit = remember(shown, picked, dim, dark) {
                @Composable {
                    Column(Modifier.fillMaxWidth()) {
                        CategoryRow(shown, picked, rowScroll, true, dim, Modifier.padding(top = 13.dp, bottom = 12.5.dp)) { picked = it }
                        HorizontalDivider(thickness = 1.dp, color = rule)
                    }
                }
            }
            SideEffect { if (PhotosTabPin.content !== small) PhotosTabPin.content = small }
            DisposableEffect(Unit) { onDispose { PhotosTabPin.content = null; PhotosTabPin.bottomY = Float.MAX_VALUE } }
            CategoryRow(shown, picked, rowScroll, false, dim, Modifier.pageBleed(16.dp).padding(top = 11.5.dp, bottom = 10.dp)) { picked = it }
            HorizontalDivider(
                Modifier.pageBleed(16.dp).padding(top = 11.dp).onGloballyPositioned { PhotosTabPin.bottomY = it.positionInWindow().y + it.size.height },
                thickness = 1.dp, color = rule,
            )
            Box(Modifier.fillMaxWidth().height(64.dp).padding(start = 4.dp), contentAlignment = Alignment.CenterStart) {
                Text(
                    shown.firstOrNull { it.token == picked }?.label ?: stringResource(R.string.place_photos_all),
                    style = categoryType,
                    color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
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
        // The grid runs to 4 dp from the edges; only its two top corners are round (16 dp), the others 2 dp.
        Row(Modifier.pageBleed(12.dp).fillMaxWidth().graphicsLayer { alpha = gridAlpha.value }, horizontalArrangement = Arrangement.spacedBy(3.5.dp)) {
            listOf(left, right).forEachIndexed { side, col ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    col.forEachIndexed { row, c ->
                        val shape = RoundedCornerShape(
                            topStart = if (row == 0 && side == 0) 16.dp else 2.dp, topEnd = if (row == 0 && side == 1) 16.dp else 2.dp,
                            bottomEnd = 2.dp, bottomStart = 2.dp,
                        )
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
