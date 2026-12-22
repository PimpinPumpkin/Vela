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
import androidx.compose.foundation.layout.aspectRatio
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
import app.vela.ui.dpadFieldEscape
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.ResultPhotos
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

/**
 * The Directory tab of a big place (an airport, a mall), laid out like Google's: a
 * "Directory" heading, a "Search for a place here" field that filters the loaded list on the
 * phone, Google's category chips (tap one to filter, tap again to clear) and a three-column grid
 * of the places inside, each with its photo, name and category. A tap opens that place.
 *
 * Battery: the grid is not lazy (it sits inside the sheet's own scroll), so it grows a few rows at
 * a time as its end comes on screen, and a tile asks for its photo only after it has been on
 * screen for [PHOTO_DWELL_MS]; a tile scrolled past never asks. The few featured entries carry
 * Google's own thumbnail and need no request at all.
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
    var rows by remember(place.id, query, chip) { mutableIntStateOf(PAGE_ROWS) }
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
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp),
            fontWeight = FontWeight.SemiBold,
            color = ink,
            modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
        )
        // The search field: an outlined box with the magnifier at its end, as Google draws it.
        Row(
            Modifier.bringIntoViewRequester(fieldInView).fillMaxWidth().height(52.dp).clip(RoundedCornerShape(8.dp))
                .border(1.dp, fieldLine, RoundedCornerShape(8.dp)).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(stringResource(R.string.place_directory_search), style = MaterialTheme.typography.bodyLarge, color = dim, maxLines = 1)
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = ink),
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
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                directory.groups.forEach { c ->
                    val on = chip == c.label
                    val shape = RoundedCornerShape(8.dp)
                    Text(
                        c.label,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp),
                        color = if (on) accent else ink,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(shape)
                            .background(if (on) accent.copy(alpha = 0.18f) else chipFill)
                            .then(if (on) Modifier.border(1.dp, accent, shape) else Modifier)
                            .dpadHighlight(shape)
                            .clickable { chip = if (on) null else c.label }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (shown.isEmpty()) {
            Text(stringResource(R.string.place_directory_none), style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.padding(vertical = 8.dp))
        }
        val visibleCount = minOf(shown.size, rows * COLUMNS)
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            shown.take(visibleCount).chunked(COLUMNS).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { p ->
                        DirectoryTile(p, ink, dim, chipFill, Modifier.weight(1f)) { onOpen(SimilarPlace(p.name, p.location, p.rating, p.featureId)) }
                    }
                    repeat(COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        // The end of what is drawn: once it is on screen, draw a few rows more.
        if (visibleCount < shown.size) {
            // Grow once per drawn count: several layout passes before the next composition must
            // not add several pages.
            val grownAt = remember(place.id, query, chip) { intArrayOf(-1) }
            Box(
                Modifier.fillMaxWidth().height(1.dp).onGloballyPositioned { c ->
                    if (c.isAttached && c.boundsInWindow().height > 0f && grownAt[0] != visibleCount) {
                        grownAt[0] = visibleCount
                        rows += PAGE_ROWS
                    }
                },
            )
        }
        // The sheet does not resize for the keyboard, so give the scroll a screen of room while typing.
        if (typing) Spacer(Modifier.height(LocalConfiguration.current.screenHeightDp.dp))
    }
}

@Composable
private fun DirectoryTile(p: DirectoryPlace, ink: Color, dim: Color, fill: Color, modifier: Modifier, onClick: () -> Unit) {
    var onScreen by remember(p.featureId) { mutableStateOf(false) }
    val fetched = ResultPhotos.urls[p.featureId]?.firstOrNull()
    val url = (p.photoUrl ?: fetched)?.let { DirectoryParser.sized(it, TILE_PX) }
    // Ask for a photo only for a tile that stays on screen a moment (a fling past asks nothing).
    LaunchedEffect(p.featureId, onScreen) {
        if (onScreen && p.photoUrl == null && fetched == null) {
            delay(PHOTO_DWELL_MS)
            ResultPhotos.want(p.featureId)
        }
    }
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .onGloballyPositioned { c ->
                val v = c.isAttached && c.boundsInWindow().height > 0f
                if (v != onScreen) onScreen = v
            }
            .clip(shape)
            .dpadHighlight(shape)
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(fill), contentAlignment = Alignment.Center) {
            Icon(Sym.Storefront, contentDescription = null, tint = dim.copy(alpha = 0.6f), modifier = Modifier.size(28.dp))
            if (url != null) {
                AsyncImage(model = url, contentDescription = p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
            }
        }
        Text(
            p.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        p.category?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private const val COLUMNS = 3
private const val PAGE_ROWS = 6
private const val TILE_PX = 360
private const val PHOTO_DWELL_MS = 400L
private const val KEYBOARD_SETTLE_MS = 250L
// A rect much taller than the sheet: the scroller then aligns its TOP edge, the field, with the top.
private const val BRING_RECT_PX = 20_000f
private val PINNED_HEADER = 132.dp
