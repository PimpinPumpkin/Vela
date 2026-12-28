package app.vela.ui.map

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.incident.IncidentAhead
import app.vela.core.incident.RoadIncident
import app.vela.ui.SheetPalette
import app.vela.ui.formatDistance
import app.vela.ui.theme.isAppInDarkTheme

/** How long a card about what lies ahead stays, counted while it is on screen. */
private const val CARD_MS = 12_000L

/** An upward drag this long takes the card away. */
private const val SWIPE_DP = 24

/** The card reaches no lower than this share of the screen: the car is drawn below it. */
private const val FLOOR = 0.6f

/** The incidents whose card this drive has closed or let run out. File level: picture-in-picture
 *  drops the host from the screen, and a closed card must not come back with it. */
private object DriveCards {
    var gone by mutableStateOf(emptySet<String>())
}

/**
 * During a drive, the next closure, crash or roadworks ahead on the route, on a card under the turn
 * card (SPEC 4.9a): what it is, the road, how far ahead, and the agency's own words. Once for each,
 * as it becomes the next one. A tapped sign shows on the same card. It waits while another card has
 * the place, or a list, a page or the steps have the screen.
 */
@Composable
internal fun BoxScope.DriveIncidentCard(state: MapUiState) {
    LaunchedEffect(state.navigating) {
        RoadIncidentsShown.inDrive.value = state.navigating
        RoadIncidentsShown.opened.value = null // a sign belongs to the screen it was opened on
        if (!state.navigating) DriveCards.gone = emptySet()
    }
    if (!state.navigating || state.arrived || app.vela.ui.PipMode.active.value) return
    if (state.results.isNotEmpty() || state.selected != null || state.showSteps || state.previewStepIndex != null || state.streetView != null) return
    if (state.status != null || state.fasterRoute != null) return // the same place under the turn card
    val tapped = RoadIncidentsShown.opened.value
    if (tapped != null) {
        val close = { RoadIncidentsShown.opened.value = null }
        BackHandler(onBack = close)
        IncidentCard(tapped, rememberIncidentDetail(tapped), null, close)
        return
    }
    val line = state.activeRoute?.polyline ?: return
    val found = RoadIncidentsShown.route.value?.takeIf { it.first === line }?.second.orEmpty()
    val along = remember(line, found) { IncidentAhead.along(line, found) }
    val next = IncidentAhead.next(along, state.nav.traveledM) ?: return
    val id = next.incident.id
    if (id in DriveCards.gone) return
    val ahead = (next.fromM - state.nav.traveledM).takeIf { it >= 50.0 }?.let { stringResource(R.string.nav_stop_offer_ahead, formatDistance(it)) }
    IncidentCard(next.incident, listOfNotNull(ahead, next.incident.detail.trim().ifEmpty { null }).joinToString("  \u00B7  "), CARD_MS) {
        DriveCards.gone = DriveCards.gone + id
    }
}

@Composable
private fun BoxScope.IncidentCard(incident: RoadIncident, detail: String, autoMs: Long?, onClose: () -> Unit) {
    val dark = isAppInDarkTheme()
    val cfg = LocalConfiguration.current
    val landscape = cfg.screenWidthDp > cfg.screenHeightDp
    val density = LocalDensity.current.density
    val close by rememberUpdatedState(onClose)
    var held by remember(incident.id) { mutableStateOf(false) }
    // The clock runs only while there is room to draw the card: nothing may run out unseen.
    var drawn by remember(incident.id) { mutableStateOf(false) }
    val clock = autoMs?.let { app.vela.ui.rememberPromptCountdown(it, onClose, restartKey = incident.id, held = held || !drawn) }
    val sign = remember(incident.kind, density) { RoadIncidentSigns.bitmap(incident.kind, 32f * density).asImageBitmap() }
    val road = incident.title.trim()
    Surface(
        color = SheetPalette.bg(dark), contentColor = SheetPalette.ink(dark), shape = RoundedCornerShape(16.dp), shadowElevation = 6.dp,
        modifier = Modifier
            .align(if (landscape) Alignment.TopStart else Alignment.TopCenter)
            .landscapeColumn(landscape, sidePanelWidth())
            .under { fits -> if (fits != drawn) drawn = fits }
            .padding(horizontal = 12.dp)
            .fillMaxWidth()
            .onFocusChanged { held = it.hasFocus }
            .pointerInput(incident.id) {
                var dragged = 0f
                detectVerticalDragGestures(
                    onDragStart = { dragged = 0f },
                    onDragEnd = { if (dragged < -SWIPE_DP.dp.toPx()) close() },
                ) { change, dy -> change.consume(); dragged += dy }
            },
    ) {
        Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(sign, contentDescription = null, modifier = Modifier.size(32.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    stringResource(incidentLabel(incident.kind)) + if (road.isEmpty()) "" else "  \u00B7  $road",
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (detail.isNotEmpty() && !detail.equals(road, ignoreCase = true)) Text(
                    detail, style = MaterialTheme.typography.bodySmall, color = SheetPalette.dim(dark),
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            app.vela.ui.TimedCloseButton(
                label = stringResource(R.string.mapscreen_dismiss), onClick = onClose, countdown = clock,
                ink = SheetPalette.ink(dark), card = SheetPalette.bg(dark),
            )
        }
    }
}

/** Puts the card 10 dp under the turn card ([NavChromeEdges.bannerBottom]), read in the layout pass, so a
 *  banner that grows moves it without recomposing. Nothing is drawn while there is no room above the car,
 *  and [onFit] says which it is. */
private fun Modifier.under(onFit: (Boolean) -> Unit): Modifier = layout { measurable, constraints ->
    val top = NavChromeEdges.bannerBottom.intValue + 10.dp.roundToPx()
    val card = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    val fits = NavChromeEdges.bannerBottom.intValue > 0 && (!constraints.hasBoundedHeight || top + card.height <= constraints.maxHeight * FLOOR)
    onFit(fits)
    if (fits) layout(card.width, top + card.height) { card.place(0, top) } else layout(0, 0) {}
}
