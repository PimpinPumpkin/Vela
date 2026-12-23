package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.google.parse.DirectoryParser
import app.vela.core.model.DirectoryPlace
import app.vela.core.model.Place
import app.vela.core.model.PlaceDirectory
import app.vela.core.model.SimilarPlace
import app.vela.ui.RatingStars
import app.vela.ui.dpadFieldEscape
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.ResultPhotos
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

/**
 * The Directory tab of a big place (an airport, a mall), laid out like Google's: a
 * "Directory" heading, a "Search for a place here" field that filters the loaded list on the
 * phone, Google's category chips (tap one to filter, tap again to clear) and a card
 * for each place inside: a row of photos, its name, rating and kind. A tap opens that place.
 *
 * Battery: the list is not lazy (it sits inside the sheet's own scroll), so it grows a few cards at
 * a time as its end comes on screen, and a card asks for its photos, one request, only after it has been on
 * screen for [PHOTO_DWELL_MS]; a card scrolled past never asks.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun DirectoryTab(
    place: Place,
    directory: PlaceDirectory,
    ink: Color,
    dim: Color,
    onOpen: (SimilarPlace) -> Unit,
) {
    var query by remember(place.id) { mutableStateOf("") }
    var chip by remember(place.id) { mutableStateOf<String?>(null) }
    var cards by remember(place.id, query, chip) { mutableIntStateOf(PAGE_CARDS) }
    val shown = remember(directory, query, chip) { directory.matching(query, chip) }
    val focus = LocalFocusManager.current
    // While typing, the field rides to the top of the sheet and the tab keeps a keyboard's height
    // of room under the results, so the keyboard never covers the field or a short result list.
    var typing by remember(place.id) { mutableStateOf(false) }
    val fieldInView = remember { BringIntoViewRequester() }
    val pinnedPx = with(androidx.compose.ui.platform.LocalDensity.current) { PINNED_HEADER.toPx() }
    LaunchedEffect(typing, query, chip) {
        if (typing) {
            delay(KEYBOARD_SETTLE_MS)
            // Start the rect above the field by the pinned top bar and tab row, which overlay the body.
            fieldInView.bringIntoView(Rect(0f, -pinnedPx, 1f, BRING_RECT_PX))
        }
    }
    val dark = ink.luminance() > 0.5f
    val fieldLine = if (dark) Color(0xFF5F6368) else Color(0xFFDADCE0)
    val chipFill = if (dark) Color(0xFF303134) else Color(0xFFF1F3F4)
    val accent = MaterialTheme.colorScheme.primary

    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.place_tab_directory),
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
            fontWeight = FontWeight.Medium,
            color = ink,
            modifier = Modifier.padding(top = 3.7.dp, bottom = 14.3.dp),
        )
        // The search field: an outlined box with the magnifier at its end, as Google draws it.
        Row(
            Modifier.bringIntoViewRequester(fieldInView).fillMaxWidth().height(36.dp).clip(RoundedCornerShape(8.dp))
                .border(1.dp, fieldLine, RoundedCornerShape(8.dp)).padding(start = 16.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(stringResource(R.string.place_directory_search), style = MaterialTheme.typography.bodyMedium.copy(letterSpacing = 0.sp), color = dim, maxLines = 1)
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = ink, letterSpacing = 0.sp),
                    cursorBrush = SolidColor(accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().onFocusChanged { typing = it.isFocused }.dpadFieldEscape(),
                )
            }
            Icon(Sym.Search, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
        }
        if (directory.groups.isNotEmpty()) {
            Row(
                Modifier.edgeToEdge().fillMaxWidth().padding(top = 18.dp).horizontalScroll(rememberScrollState()).padding(horizontal = CARD_SIDE),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                directory.groups.forEach { c ->
                    val on = chip == c.label
                    val shape = RoundedCornerShape(8.dp)
                    Box(
                        Modifier.height(32.dp).clip(shape)
                            .background(if (on) accent.copy(alpha = 0.18f) else chipFill)
                            .then(if (on) Modifier.border(1.dp, accent, shape) else Modifier)
                            .dpadHighlight(shape)
                            .clickable { chip = if (on) null else c.label }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(c.label, style = MaterialTheme.typography.labelLarge, color = if (on) accent else ink, maxLines = 1) }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (shown.isEmpty()) {
            Text(stringResource(R.string.place_directory_none), style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.padding(vertical = 8.dp))
        }
        val visibleCount = minOf(shown.size, cards)
        shown.take(visibleCount).forEach { p ->
            DirectoryCard(p, ink, dim, dark, chipFill) { onOpen(SimilarPlace(p.name, p.location, p.rating, p.featureId)) }
        }
        // The end of what is drawn: once it is on screen, draw a few cards more.
        if (visibleCount < shown.size) {
            // Grow once per drawn count: several layout passes before the next composition must
            // not add several pages.
            val grownAt = remember(place.id, query, chip) { intArrayOf(-1) }
            Box(
                Modifier.fillMaxWidth().height(1.dp).onGloballyPositioned { c ->
                    if (c.isAttached && c.boundsInWindow().height > 0f && grownAt[0] != visibleCount) {
                        grownAt[0] = visibleCount
                        cards += PAGE_CARDS
                    }
                },
            )
        }
        // The sheet does not resize for the keyboard, so give the scroll a screen of room while typing.
        if (typing) Spacer(Modifier.height(LocalConfiguration.current.screenHeightDp.dp))
    }
}

/** Past the sheet's own margin to both of its edges. */
private fun Modifier.edgeToEdge(): Modifier = layout { m, c ->
    val px = SHEET_SIDE.roundToPx()
    val p = m.measure(c.copy(minWidth = c.minWidth + 2 * px, maxWidth = c.maxWidth + 2 * px))
    layout(p.width - 2 * px, p.height) { p.place(-px, 0) }
}

@Composable
private fun DirectoryCard(p: DirectoryPlace, ink: Color, dim: Color, dark: Boolean, fill: Color, onClick: () -> Unit) {
    var onScreen by remember(p.featureId) { mutableStateOf(false) }
    val fetched = ResultPhotos.urls[p.featureId]
    // The inline thumbnail is the first photo again, so the fetched list replaces it.
    val urls = (fetched ?: listOfNotNull(p.photoUrl)).take(CARD_PHOTOS).map { DirectoryParser.sized(it, TILE_PX) }
    // Asked only for a card that stays on screen a moment (a fling past asks nothing).
    LaunchedEffect(p.featureId, onScreen) {
        if (onScreen && fetched == null) {
            delay(PHOTO_DWELL_MS)
            ResultPhotos.want(p.featureId)
        }
    }
    val line = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.7.sp, letterSpacing = 0.sp)
    Column(
        Modifier.edgeToEdge().fillMaxWidth()
            .onGloballyPositioned { c ->
                val v = c.isAttached && c.boundsInWindow().height > 0f
                if (v != onScreen) onScreen = v
            }
            .dpadHighlight(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        Spacer(Modifier.height(8.dp))
        // The row's room stands from the first frame while photos can come, and goes only when there are none.
        if (urls.isNotEmpty() || (ResultPhotos.allowed() && p.featureId !in ResultPhotos.none)) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = CARD_SIDE),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                repeat(if (fetched == null) CARD_PHOTOS else urls.size) { i ->
                    Box(Modifier.size(PHOTO_W, PHOTO_H).clip(PHOTO_SHAPE).background(fill)) {
                        urls.getOrNull(i)?.let { AsyncImage(model = it, contentDescription = p.name, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        Column(Modifier.padding(horizontal = CARD_SIDE)) {
            Text(
                p.name, style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 25.sp, letterSpacing = 0.sp),
                color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (p.rating != null || p.reviewCount != null) Row(verticalAlignment = Alignment.CenterVertically) {
                p.rating?.let {
                    Text(String.format(java.util.Locale.US, "%.1f", it), style = line, color = dim)
                    RatingStars(it, Modifier.padding(horizontal = 2.dp), starSize = 14.7.dp)
                }
                p.reviewCount?.let { Text("(" + java.text.NumberFormat.getIntegerInstance().format(it) + ")", style = line, color = dim, maxLines = 1) }
            }
            p.category?.let { Text(it, style = line, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth().height(8.dp).background(if (dark) Color.Black else Color(0xFFE8EAED)))
    }
}

private const val PAGE_CARDS = 8
private const val CARD_PHOTOS = 3
private const val TILE_PX = 420
private val SHEET_SIDE = 16.dp // the tab body's own padding, which the cards' bands run past
private val CARD_SIDE = 20.dp
private val PHOTO_W = 142.dp
private val PHOTO_H = 134.dp
private val PHOTO_SHAPE = RoundedCornerShape(16.dp)
private const val PHOTO_DWELL_MS = 400L
private const val KEYBOARD_SETTLE_MS = 250L
// A rect much taller than the sheet: the scroller then aligns its TOP edge, the field, with the top.
private const val BRING_RECT_PX = 20_000f
private val PINNED_HEADER = 132.dp
