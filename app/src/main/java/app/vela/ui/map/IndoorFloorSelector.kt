package app.vela.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.collectAsState
import app.vela.R
import app.vela.ui.dpadHighlight

/** The picker's sizes. */
internal object IndoorSelectorSpec {
    val PILL_W = 48.dp
    val PILL_H = 118.dp
    val ITEM = 48.dp
    val CIRCLE = 39.dp
    val EDGE = 32.dp
    /** The pill's center sits this far down the screen. */
    const val CENTER_FRACTION = 0.335f
    val TEAL = Color(0xFF014F5A)
}

/**
 * Whether the floor pill may draw (SPEC 6.4a). It belongs to the bare map and to a sheet at its minimized or
 * half detent, where it sits above the sheet edge; any surface that covers its spot (full sheet, search page,
 * directions planner, steps, navigation, transit guidance, results panel in landscape, pickers, street view,
 * the arrival card) hides it. In landscape a selected place or the results are a left panel over its column.
 */
internal fun indoorPickerVisible(
    searchOpen: Boolean,
    fullSheetUp: Boolean,
    landscape: Boolean,
    placeSelected: Boolean,
    resultsUp: Boolean,
    directionsOpen: Boolean,
    showSteps: Boolean,
    navigating: Boolean,
    transitNav: Boolean,
    arrived: Boolean,
    pickOnMap: Boolean,
    areaPicking: Boolean,
    streetView: Boolean,
): Boolean = !(searchOpen || fullSheetUp || directionsOpen || showSteps || navigating || transitNav || arrived ||
    pickOnMap || areaPicking || streetView || (landscape && (placeSelected || resultsUp)))

/** The top edge of the sheet over the map: the open place's, the results list's or the higher of the two; [hostH] with none. */
internal fun indoorSheetTop(hostH: Int, placeTop: Int?, resultsTop: Int?): Int = minOf(hostH, placeTop ?: hostH, resultsTop ?: hostH)

/**
 * Where the floor pill's top edge goes: its usual spot (centered at [IndoorSelectorSpec.CENTER_FRACTION], never above
 * [minTop]), lifted so its bottom stays [gap] above [sheetTop]. Null when the sheet leaves no room for the whole pill
 * below [minTop].
 */
internal fun indoorPickerTop(hostH: Int, pillH: Int, minTop: Int, gap: Int, sheetTop: Int): Int? {
    val want = (hostH * IndoorSelectorSpec.CENTER_FRACTION - pillH / 2f).toInt().coerceAtLeast(minTop)
    val maxTop = sheetTop - gap - pillH
    return if (maxTop < minTop) null else minOf(want, maxTop)
}

/**
 * The floor selector: a vertical pill listing the floors high to low, the selected one in a teal circle,
 * left side of the map. A clipped scroll window: the selected floor is centered, the
 * neighbors peek in. Drawn only while the venue's interior shows and it has two floors or more; a tap
 * swaps the floor (one filter change on the map, no fetch). Each floor is D-pad focusable with the ring.
 * Collects the controller's state itself, so a floor change recomposes this pill and nothing else.
 */
@Composable
internal fun BoxScope.IndoorFloorSelector(controller: IndoorController, allowed: Boolean, resultsUp: Boolean, sheet: SheetEdge) {
    val ui by controller.state.collectAsState()
    if (!allowed || !ui.selectorVisible) return
    val floors = ui.floors
    val dark = app.vela.ui.theme.isAppInDarkTheme()
    val pill = if (dark) Color(0xFF393939) else Color.White
    val ink = if (dark) Color(0xFFE8EAED) else Color(0xFF3C4043)
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    val selectedIndex = floors.indexOfFirst { it.ref == ui.level }.coerceAtLeast(0)
    LaunchedEffect(selectedIndex, floors.size) {
        scroll.animateScrollTo(with(density) { (IndoorSelectorSpec.ITEM * selectedIndex).roundToPx() })
    }
    // Centered at CENTER_FRACTION of the host's height, the left edge EDGE from the screen edge, lifted to stay
    // above the open sheet's top edge (the one the other map buttons read) and faded out when no room is left.
    val edgePx = with(density) { IndoorSelectorSpec.EDGE.roundToPx() }
    val minTopPx = with(density) { 96.dp.roundToPx() }
    val pillHPx = with(density) { IndoorSelectorSpec.PILL_H.roundToPx() }
    val gapPx = with(density) { 8.dp.roundToPx() }
    val screenHPx = with(density) { LocalConfiguration.current.screenHeightDp.dp.roundToPx() }
    fun sheetTop(hostH: Int) = indoorSheetTop(hostH, sheet.top.value.takeIf { sheet.shown.value }, sheet.resultsTop.value.takeIf { resultsUp })
    // One boolean in composition: it flips only when the sheet's edge crosses the no-room line, not per drag frame.
    val room by remember(resultsUp, screenHPx, pillHPx, minTopPx, gapPx) {
        derivedStateOf { indoorPickerTop(screenHPx, pillHPx, minTopPx, gapPx, sheetTop(screenHPx)) != null }
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = room,
        modifier = Modifier.layout { m, c ->
            val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
            layout(c.maxWidth, c.maxHeight) {
                // Read while placing: a sheet drag moves the pill, nothing recomposes.
                p.place(edgePx, indoorPickerTop(c.maxHeight, pillHPx, minTopPx, gapPx, sheetTop(c.maxHeight)) ?: minTopPx)
            }
        },
        enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut(),
    ) {
    Surface(
        color = pill,
        shape = CircleShape,
        shadowElevation = 3.dp,
        modifier = Modifier
            .width(IndoorSelectorSpec.PILL_W)
            .height(IndoorSelectorSpec.PILL_H),
    ) {
        val pad = (IndoorSelectorSpec.PILL_H - IndoorSelectorSpec.ITEM) / 2
        // A drag scrolls the list (a venue can have ten floors); a tap picks one and the window re-centers on it.
        Column(Modifier.clip(CircleShape).verticalScroll(scroll).padding(vertical = pad)) {
            for (lv in floors) {
                val selected = lv.ref == ui.level
                val levelName = stringResource(R.string.indoor_level, lv.label)
                Box(
                    Modifier
                        .size(IndoorSelectorSpec.PILL_W, IndoorSelectorSpec.ITEM)
                        .dpadHighlight(CircleShape)
                        .semantics { contentDescription = levelName }
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() }, indication = androidx.compose.material3.ripple(),
                            role = Role.Button,
                        ) { controller.selectLevel(lv.ref) },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(IndoorSelectorSpec.CIRCLE).clip(CircleShape)
                            .background(if (selected) IndoorSelectorSpec.TEAL else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            lv.label, fontSize = if (lv.label.length > 3) 12.sp else 17.sp, maxLines = 1,
                            fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Medium else null,
                            color = if (selected) Color.White else ink,
                        )
                    }
                }
            }
        }
    }
    }
}
