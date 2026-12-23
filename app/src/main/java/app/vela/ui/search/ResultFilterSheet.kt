package app.vela.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.RangeSlider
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.Place
import app.vela.ui.SheetPalette
import app.vela.ui.StarGold
import app.vela.ui.dpadAutoFocus
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.CoversWholeMap
import app.vela.ui.map.FilterChoice
import app.vela.ui.map.PriceFilter
import app.vela.ui.map.ResultFilters
import app.vela.ui.map.TealButtons
import app.vela.ui.map.cuisineOptions
import app.vela.ui.map.filterPickedFill
import app.vela.ui.map.resultChipHasPrice
import app.vela.ui.map.sortLabel
import app.vela.ui.place.PlaceLook
import app.vela.ui.place.PlaceType
import app.vela.ui.theme.isAppInDarkTheme
import kotlin.math.roundToInt

/** The results list's filter panels: every filter as a full sheet, or one of them over the dimmed list. */
internal enum class FilterPanel { ALL, SORT, CUISINE, PRICE }

/** The dim over the map and the list behind a panel. */
private const val PANEL_DIM = 0.6f
private const val PANEL_MS = 50

/**
 * The tune icon opens one full sheet whose picks wait for Apply; the sort, Cuisine and Price chips a panel at the bottom,
 * where a pick of the first two also closes it.
 */
@Composable
internal fun ResultFilterHost() {
    val open = ResultFilters.panel
    val results = ResultFilters.results
    var shown by remember { mutableStateOf<FilterPanel?>(null) }
    val slide = remember { Animatable(0f) }
    LaunchedEffect(open) {
        if (open != null) shown = open
        val to = if (open != null) 1f else 0f
        if (!app.vela.ui.PageTransitions.enabled.value) slide.snapTo(to) else slide.animateTo(to, tween(PANEL_MS))
        if (open == null) shown = null
    }
    val panel = shown ?: return
    val close = { ResultFilters.panel = null }
    BackHandler(enabled = open != null) { close() }
    val dark = isAppInDarkTheme()
    CoversWholeMap(panel == FilterPanel.ALL && open != null) // the map draws nothing under the full sheet
    Box(Modifier.fillMaxSize()) {
        if (panel == FilterPanel.ALL) {
            FullFilters(results, dark, Modifier.graphicsLayer { translationY = (1f - slide.value) * size.height }, close)
        } else {
            Box(
                Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = PANEL_DIM * slide.value) }
                    // dpad-ok: Back closes the panel, in the BackHandler above.
                    .pointerInput(Unit) { detectTapGestures { close() } },
            )
            Column(
                Modifier.align(Alignment.BottomCenter)
                    .graphicsLayer { translationY = (1f - slide.value) * size.height; alpha = slide.value }
                    .widthIn(max = 600.dp).fillMaxWidth().background(SheetPalette.bg(dark)).absorbTouches().focusGroup()
                    .navigationBarsPadding().padding(bottom = 16.dp),
            ) {
                OnePanel(panel, results, dark, close)
            }
        }
    }
}

@Composable
private fun OnePanel(panel: FilterPanel, results: List<Place>, dark: Boolean, close: () -> Unit) {
    val f = ResultFilters
    val c = f.choice
    val title = when (panel) {
        FilterPanel.CUISINE -> R.string.filters_cuisine
        FilterPanel.PRICE -> R.string.filters_price_person
        else -> R.string.filters_sort_by
    }
    // 56 dp of title, the 48 dp row and 16 dp under it.
    Label(stringResource(title), dark, 56f, 16f)
    when (panel) {
        FilterPanel.CUISINE -> CuisineGrid(cuisineOptions(f.searchKey, results), c.cuisine, dark) { f.pick(c.copy(cuisine = it)); close() }
        FilterPanel.PRICE -> PriceSlider(c, results, dark) { f.pick(it) }
        else -> SortRow(c, dark, if (dark) Color(0xFF373738) else Color.Transparent) { f.pick(it); close() }
    }
}

/** The full sheet. Its picks are a copy until Apply; Clear puts the copy back to nothing filtered. */
@Composable
private fun FullFilters(results: List<Place>, dark: Boolean, modifier: Modifier, close: () -> Unit) {
    var c by remember { mutableStateOf(ResultFilters.choice) }
    val any = stringResource(R.string.filters_any)
    Column(modifier.fillMaxSize().background(SheetPalette.bg(dark)).absorbTouches().focusGroup().statusBarsPadding().navigationBarsPadding()) {
        Spacer(Modifier.height(12.dp))
        SheetTitleRow(stringResource(R.string.mapscreen_filters_cd), stringResource(R.string.place_close), dark, Modifier.dpadAutoFocus(), onClose = close)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Label(stringResource(R.string.filters_sort_by), dark)
            SortRow(c, dark) { c = it }
            Spacer(Modifier.height(16.dp))
            if (resultChipHasPrice(ResultFilters.searchKey)) {
                Label(stringResource(R.string.filters_price_person), dark, 52f)
                PriceSlider(c, results, dark) { c = it }
            }
            Label(stringResource(R.string.mapscreen_filter_rating), dark)
            Segments(dark, listOf(0.0, 3.5, 4.0, 4.5).map { r -> Seg(if (r == 0.0) any else r.toString(), c.minRating == r, star = r > 0.0) { c = c.copy(minRating = r) } })
            Spacer(Modifier.height(16.dp))
            Label(stringResource(R.string.filters_reviews_count), dark)
            Segments(dark, listOf(0, 100, 200, 500).map { n -> Seg(if (n == 0) any else "$n+", c.minReviews == n) { c = c.copy(minReviews = n) } })
            Spacer(Modifier.height(16.dp))
            Label(stringResource(R.string.place_hours), dark)
            Segments(dark, listOf(
                Seg(any, !c.openOnly) { c = c.copy(openOnly = false) },
                Seg(stringResource(R.string.mapscreen_filter_open_now), c.openOnly) { c = c.copy(openOnly = true) },
            ))
            Spacer(Modifier.height(16.dp))
            Segments(dark, listOf(
                Seg(any, !c.accessibleOnly) { c = c.copy(accessibleOnly = false) },
                Seg(stringResource(R.string.mapscreen_filter_accessible), c.accessibleOnly) { c = c.copy(accessibleOnly = true) },
            ))
            Spacer(Modifier.height(16.dp))
            val cuisines = remember(results) { cuisineOptions(ResultFilters.searchKey, results) }
            if (cuisines.isNotEmpty()) {
                Label(stringResource(R.string.filters_cuisine), dark, 48f)
                CuisineGrid(cuisines, c.cuisine, dark) { c = c.copy(cuisine = it) }
                Spacer(Modifier.height(16.dp))
            }
        }
        // The list ends 5 dp over the buttons, on a soft edge.
        Box(Modifier.fillMaxWidth().height(5.dp).background(Brush.verticalGradient(listOf(FOOT_EDGE.copy(alpha = 0f), FOOT_EDGE.copy(alpha = 0.155f)))))
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SheetButton(stringResource(R.string.settings_clear_history_action), TealButtons.tonal(dark), TealButtons.onTonal(dark), Modifier.weight(1f)) { c = FilterChoice() }
            SheetButton(stringResource(R.string.filters_apply), TealButtons.primary(dark), TealButtons.onPrimary(dark), Modifier.weight(1f)) { ResultFilters.pick(c); close() }
        }
    }
}

/** The header of the results list and of the full filter sheet: the title and a circled X, 48 dp tall, with [extra] before the X. */
@Composable
internal fun SheetTitleRow(title: String, closeLabel: String, dark: Boolean, closeModifier: Modifier = Modifier, extra: @Composable () -> Unit = {}, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            modifier = Modifier.weight(1f).padding(top = 4.dp),
            style = PlaceType.pageTitle.copy(fontSize = 22.sp, fontWeight = FontWeight.Medium),
            color = SheetPalette.ink(dark),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        extra()
        Box(
            Modifier.size(32.dp).clip(CircleShape).background(PlaceLook.chip(dark)).then(closeModifier).dpadHighlight(CircleShape).clickable { onClose() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Sym.Close, contentDescription = closeLabel, tint = SheetPalette.ink(dark), modifier = Modifier.size(21.7.dp)) // an even number of pixels stands in the disc's middle
        }
    }
}

@Composable
private fun Label(text: String, dark: Boolean, heightDp: Float = 32f, sizeSp: Float = 14f) {
    Box(Modifier.fillMaxWidth().height(heightDp.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
        // The sort panel's larger one keeps the plain 20 sp box.
        val style = PlaceType.button.copy(fontSize = sizeSp.sp, letterSpacing = 0.sp).let { if (sizeSp > 14f) it.copy(lineHeight = 20.sp) else it }
        Text(text, style = style, color = PlaceLook.title(dark), maxLines = 1)
    }
}

@Composable
private fun SortRow(c: FilterChoice, dark: Boolean, offFill: Color = Color.Transparent, onChange: (FilterChoice) -> Unit) =
    Segments(dark, listOf(0, 2, 1).map { s -> Seg(stringResource(sortLabel(s)), c.sort == s) { onChange(c.copy(sort = s)) } }, offFill)

/** Lines and what is not picked. */
private fun lineColor(dark: Boolean) = if (dark) Color(0xFF5E5E5E) else Color(0xFFC7C7C7)

private class Seg(val label: String, val on: Boolean, val star: Boolean = false, val pick: () -> Unit)

/** One pick of several: a 32 dp row 16 dp in from both sides, 8 dp corners, 1 dp lines, the picked part filled with a check mark. */
@Composable
private fun Segments(dark: Boolean, segs: List<Seg>, offFill: Color = Color.Transparent) {
    val line = lineColor(dark)
    val ink = SheetPalette.ink(dark)
    val shape = RoundedCornerShape(8.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(32.dp).clip(shape).border(1.dp, line, shape).padding(horizontal = 1.dp)) {
        segs.forEachIndexed { i, s ->
            if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(line))
            Row(
                Modifier.weight(1f).fillMaxHeight().background(if (s.on) filterPickedFill(dark) else offFill)
                    .dpadHighlight(shape).selectable(selected = s.on, role = Role.RadioButton, onClick = s.pick),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (s.on) Icon(Sym.Check, contentDescription = null, tint = ink, modifier = Modifier.padding(end = 4.dp).size(20.dp))
                Text(s.label, style = PlaceType.button.copy(fontSize = 14.sp), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (s.star) Icon(Sym.Star, contentDescription = null, tint = StarGold, modifier = Modifier.padding(horizontal = 1.4.dp).size(15.4.dp))
            }
        }
    }
}

private val FOOT_EDGE = Color(0xFF5F6368)

/** The amount's bubble: 5.3 dp corners and a tail under the middle that narrows from 12.4 dp to a point 5.7 dp down, its sides hollow. */
private val PriceBubble = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val x = size.width / 2f
        val y = size.height
        Outline.Generic(Path().apply {
            addRoundRect(RoundRect(0f, 0f, x * 2f, y, cornerRadius = CornerRadius(5.3.dp.toPx())))
            moveTo(x + 6.2.dp.toPx(), y)
            quadraticBezierTo(x + 1.7.dp.toPx(), y + 1.15.dp.toPx(), x + 0.45.dp.toPx(), y + 5.7.dp.toPx())
            lineTo(x - 0.45.dp.toPx(), y + 5.7.dp.toPx())
            quadraticBezierTo(x - 1.7.dp.toPx(), y + 1.15.dp.toPx(), x - 6.2.dp.toPx(), y)
            close()
        })
    }
}

/** "Price per person": the amount in a bubble over a line with two round handles, 25 dp in from the edges at their middles. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PriceSlider(c: FilterChoice, results: List<Place>, dark: Boolean, onChange: (FilterChoice) -> Unit) {
    val accent = PlaceLook.accent(dark)
    val off = lineColor(dark)
    val card = PlaceLook.card(dark)
    val label = remember(c.priceLo, c.priceHi, results) { PriceFilter.label(c, PriceFilter.sign(results), PriceFilter.unit(results)) }
    val span = (PriceFilter.TOP - 1).toFloat()
    // The slider gives a handle at least 16 dp and centres that on the line: a smaller one hung at its top, 3 px high.
    val handle: @Composable () -> Unit = {
        Box(Modifier.height(16.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(12.5.dp).shadow(2.dp, CircleShape).background(accent, CircleShape)) }
    }
    Box(Modifier.fillMaxWidth().height(54.5.dp)) {
        Text(
            label,
            style = PlaceType.body,
            color = SheetPalette.ink(dark),
            modifier = Modifier.align(Alignment.TopCenter).offset(y = (-6.9).dp).height(25.5.dp)
                .shadow(2.dp, PriceBubble, clip = false).background(card, PriceBubble).padding(horizontal = 12.dp).wrapContentHeight(),
        )
        RangeSlider(
            value = c.priceLo.toFloat()..c.priceHi.toFloat(),
            onValueChange = { r -> onChange(c.copy(priceLo = r.start.roundToInt().coerceIn(1, PriceFilter.TOP - 1), priceHi = r.endInclusive.roundToInt().coerceIn(2, PriceFilter.TOP))) },
            modifier = Modifier.align(Alignment.TopCenter).offset(y = 8.3.dp).requiredHeight(48.dp).padding(horizontal = 19.dp),
            valueRange = 1f..PriceFilter.TOP.toFloat(),
            startThumb = { handle() },
            endThumb = { handle() },
            track = {
                Box(
                    Modifier.fillMaxWidth().height(2.3.dp).drawBehind {
                        val a = (c.priceLo - 1) / span * size.width
                        val b = (c.priceHi - 1) / span * size.width
                        drawRect(off)
                        drawRect(accent, Offset(a, 0f), Size(b - a, size.height))
                    },
                )
            },
        )
    }
}

/** Three cells a row with thin lines between them, "Any" first. */
@Composable
private fun CuisineGrid(options: List<String>, picked: String?, dark: Boolean, onPick: (String?) -> Unit) {
    val offCell = if (dark) Color(0xFF202124) else PlaceLook.chip(false)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(4.dp)).background(lineColor(dark)).padding(1.dp),
        verticalArrangement = Arrangement.spacedBy(1.5.dp),
    ) {
        (listOf<String?>(null) + options).chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().height(77.dp), horizontalArrangement = Arrangement.spacedBy(1.5.dp)) {
                row.forEach { o ->
                    Box(
                        Modifier.weight(1f).fillMaxHeight().background(if (o == picked) filterPickedFill(dark) else offCell)
                            .dpadHighlight(RoundedCornerShape(4.dp)).selectable(selected = o == picked, role = Role.RadioButton) { onPick(o) }.padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            o ?: stringResource(R.string.filters_any),
                            style = PlaceType.fine.copy(fontSize = 11.4.sp, fontWeight = FontWeight.Medium),
                            color = SheetPalette.ink(dark), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
                repeat(3 - row.size) { Box(Modifier.weight(1f).fillMaxHeight().background(offCell)) }
            }
        }
    }
}

/** A tap between the controls stays on the sheet. Only the press is taken, so a finger's own small moves do not cancel a child's tap. */
private fun Modifier.absorbTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { if (it.pressed && !it.previousPressed) it.consume() } }
}

@Composable
private fun SheetButton(label: String, fill: Color, ink: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.height(40.dp).clip(CircleShape).background(fill).dpadHighlight(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(label, style = PlaceType.button, color = ink, maxLines = 1)
    }
}
