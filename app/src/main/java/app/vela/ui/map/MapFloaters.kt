package app.vela.ui.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.nav.DrivingChrome

/** Small things that float over the map and decide for themselves when to show. One call from
 *  MapScreen, which has no room for more (see the size notes there). */
@Composable
internal fun BoxScope.MapFloaters(state: MapUiState, vm: MapViewModel, sheet: SheetEdge) {
    // Driving mode's bar and buttons (issue #727); it draws only while the gates let it.
    DrivingChrome(state, vm)
    if (state.replaying && !state.demoDriving) ReplayControls(state, vm)
    // Only beside its sheet: with the search page up the place stays selected and the sheet is gone.
    if (sheet.shown.value) StreetViewThumb(state, vm, sheet.top)
    MapKeysCrosshair(state)
}

/** The map strip beside the landscape panel the Street View window needs: 12 dp off the panel, the
 *  window's 96, 12 dp, then the map buttons' 72 (a 56 dp button 16 dp in from the edge). */
private val SV_THUMB_LAND_ROOM = 192.dp

/** What Bing answered for a place: its picture, or none. */
private class BingAnswer(val picture: android.graphics.Bitmap?)

/** The Street View preview of the open place, above the place card's left corner (beside
 *  the panel in landscape); a tap opens the viewer. The search reply names the view (pano id and
 *  heading), so this is the image request and nothing else, and it follows the photo settings.
 *  With "Street pictures from Bing" on, Bing's picture of the place is asked for first and Google's
 *  only where Bing has none close by, so a covered place sends Google no Street View request.
 *  When no picture loads by itself (no pano named, photos off or on tap, or the picture failed),
 *  the same window shows the Street View figure and "360°" instead, asking for the tap, which
 *  makes the lookup the card's Street View button makes (user 2026-10-18). Nothing is requested
 *  until then. */
@Composable
private fun BoxScope.StreetViewThumb(state: MapUiState, vm: MapViewModel, sheetTop: State<Int>) {
    val place = state.selected ?: return
    if (place.id.startsWith("shape:")) return // a drawn line or area has no one place to stand
    if (state.navigating || state.directionsOpen || state.transitNav != null || state.streetView != null || state.streetViewLoading) return
    val googleOff = app.vela.ui.GoogleFree.on.value
    if ((googleOff && !app.vela.ui.BingStreetPref.on.value) || state.offline) return
    val pictures = app.vela.ui.LoadPhotos.on.value && !app.vela.ui.PhotosOnTap.on.value
    val pano = place.svPanoId?.takeIf { pictures && !googleOff }
    val cfg = LocalConfiguration.current
    val landscape = cfg.screenWidthDp > cfg.screenHeightDp
    val windowH = LocalView.current.height
    // Portrait: only while the card leaves map above it to float on.
    val room by remember(windowH) { derivedStateOf { sheetTop.value > windowH * 0.35f } }
    if (!landscape && !room) return
    val panel = sidePanelWidth()
    // Landscape: only while the strip beside the panel holds the window clear of the map buttons.
    if (landscape && cfg.screenWidthDp.dp - panel < SV_THUMB_LAND_ROOM) return
    // Asked only while the window shows, and not on a low data connection.
    val askBing = pictures && app.vela.ui.BingStreetPref.on.value && !app.vela.core.data.LowDataMode.enabled &&
        !app.vela.core.data.BingPlaceShot.isArea(place.placeType, place.category)
    val answer by androidx.compose.runtime.produceState<BingAnswer?>(null, place.location, askBing) {
        value = null
        if (askBing) value = BingAnswer(vm.bingPlacePicture(place.location))
    }
    val bing = answer?.picture
    val googleTurn = !askBing || (answer != null && bing == null)
    val url = remember(pano, place.svYawDeg) {
        pano?.let { app.vela.core.config.CalibrationStore.latest.streetViewThumb(it, place.svYawDeg ?: 0.0) }
    }
    // No picture (Google refused it): the window stays, as the tap-to-open kind.
    // Per place, not per picture: two neighbors can share a pano, and the first one's refusal
    // must not turn the second's picture off.
    var failed by remember(place.id) { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    val label = stringResource(R.string.place_street_view)
    Surface(
        shape = shape,
        border = BorderStroke(2.dp, Color.White),
        shadowElevation = 4.dp,
        modifier = (
            // Landscape: 12 dp off the panel's edge, over the map credit (which starts there too).
            // The panel's width already holds the cutout and a start-side nav bar
            // (landscapeColumn), so they are not added again: that left the window floating a
            // cutout's width out in the map (issue #1188).
            if (landscape) Modifier.align(Alignment.BottomStart)
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                .padding(start = panel + 12.dp, bottom = 44.dp) // clear of the map credit
            else Modifier.align(Alignment.TopStart).padding(start = 12.dp)
                .offset { IntOffset(0, sheetTop.value - 64.dp.roundToPx() - 12.dp.roundToPx()) }
            )
            .size(width = 96.dp, height = 64.dp)
            .dpadHighlight(shape)
            .clickable(onClickLabel = label) { vm.openStreetView(place) },
    ) {
        // The tile under the picture, and the 360 button with none: Google's gray in Vela's own
        // themes, the wallpaper's secondary container with its colors on.
        val material = app.vela.ui.theme.wallpaperColorsInUse()
        val tile = if (material) MaterialTheme.colorScheme.secondaryContainer else Color(0xFF3C4043)
        val tileInk = if (material) MaterialTheme.colorScheme.onSecondaryContainer else Color.White
        Box(Modifier.clip(shape).background(tile)) {
            val google = url?.takeIf { googleTurn && !failed }
            if (bing != null || google != null) {
                if (bing != null) androidx.compose.foundation.Image(
                    bing.asImageBitmap(),
                    contentDescription = label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                ) else coil.compose.AsyncImage(
                    model = google,
                    contentDescription = label,
                    contentScale = ContentScale.Crop,
                    onError = { failed = true },
                )
                Icon(
                    Sym.Streetview, contentDescription = null, tint = Color.White,
                    modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).size(18.dp).background(Color(0x99000000), CircleShape).padding(2.dp),
                )
            } else {
                Column(
                    Modifier.align(Alignment.Center).semantics { contentDescription = label },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Sym.Streetview, contentDescription = null, tint = tileInk, modifier = Modifier.size(26.dp))
                    Text("360\u00b0", color = tileInk, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/** Drive chrome that comes back after the step list closes pops in (a short scale and fade)
 *  where it used to appear all at once. */
internal fun Modifier.popIn(): Modifier = composed {
    val t = remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        t.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.7f, stiffness = 380f))
    }
    graphicsLayer { alpha = t.value.coerceIn(0f, 1f); scaleX = 0.8f + 0.2f * t.value; scaleY = 0.8f + 0.2f * t.value }
}
