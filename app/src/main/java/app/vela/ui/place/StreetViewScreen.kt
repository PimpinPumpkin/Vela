package app.vela.ui.place

import app.vela.ui.icons.Sym

import android.graphics.Bitmap
import app.vela.core.model.distanceTo
import app.vela.core.model.pictureMaker
import app.vela.core.model.bearingTo
import app.vela.ui.item
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.vela.R
import app.vela.core.model.StreetViewLink
import app.vela.core.model.StreetViewPano
import app.vela.core.model.StreetViewTime
import app.vela.streetview.PanoramaView
import app.vela.streetview.GroundArrows
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import app.vela.ui.dpadHighlight
import app.vela.ui.dpadAutoFocus
import androidx.compose.ui.focus.focusRequester
import app.vela.ui.map.coversMap
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * In-app Street View, Google-style HALF-SCREEN by default: the pano pane takes the top of the
 * screen and the live map stays visible underneath, showing a view-direction cone at the pano's
 * position (fed via [onPose]) that rotates as you look around and hops as you walk. A corner
 * button toggles full screen. The panorama renders on a GL sphere ([PanoramaView]); on top we
 * overlay **walk arrows** and a **date chip** that goes back in time when there are older captures.
 */
@Composable
fun StreetViewScreen(
    pano: StreetViewPano?,
    bitmap: Bitmap?,
    loading: Boolean,
    shownYear: Int?,
    shownMonth: Int?,
    historical: Boolean,
    onClose: () -> Unit,
    onMove: (StreetViewLink) -> Unit,
    onTimeTravel: (StreetViewTime) -> Unit,
    onPose: (lat: Double, lng: Double, yawDeg: Float) -> Unit = { _, _, _ -> },
    /** The place it was opened from: its sheet stays under the picture until the first step, its name stands in the picture. */
    place: StreetViewPlace? = StreetViewFrom.place.value,
) {
    var full by remember { mutableStateOf(true) }
    var datesOpen by remember { mutableStateOf(false) }
    var sheetPx by remember { mutableIntStateOf(0) }
    // The pane's share of the screen; the map slides in under it (and out again).
    val share = remember { androidx.compose.animation.core.Animatable(1f) }
    var showsFull by remember { mutableStateOf(true) } // which way the split button points: changes at the tap
    // The place's sheet leaves with the first step; the sheet of the spot takes over.
    var steppedTo by remember { mutableStateOf<String?>(null) }
    val away = if (place == null || pano == null) 0.0 else app.vela.core.model.LatLng(pano.lat, pano.lng).distanceTo(place.at)
    val atPlace = place != null && steppedTo == null && away < BUBBLE_MAX_M
    // Live camera yaw / pitch / fov, polled each frame so the arrows track where you look.
    var yaw by remember { mutableFloatStateOf(0f) }
    var pitch by remember { mutableFloatStateOf(SV_PITCH_DEG) }
    var fov by remember { mutableFloatStateOf(SV_FOV_DEG) }
    // How many degrees the picture shows top to bottom: the same in both pane sizes, a pinch changes it.
    var vDeg by remember { mutableFloatStateOf(SV_FOV_DEG) }
    // D-pad focus ring (fork-only): pano look-around <-> the overlay controls. Predictable
    // ORDER, not spatial - the controls overlap the fullscreen pano box, so directional focus
    // movement can't separate them (docs/dpad.md).
    val rPano = remember { androidx.compose.ui.focus.FocusRequester() }
    val rClose = remember { androidx.compose.ui.focus.FocusRequester() }
    val rFull = remember { androidx.compose.ui.focus.FocusRequester() }
    val rMenu = remember { androidx.compose.ui.focus.FocusRequester() }
    val rTime = remember { androidx.compose.ui.focus.FocusRequester() }
    val hasTime = !atPlace && (pano?.history?.size ?: 0) > 1
    // Arrow cycling for a control in the ring: forward -> next, back -> prev. OK falls
    // through (the Surface's own onClick activates it); BACK closes the whole viewer.
    fun ringKey(ev: androidx.compose.ui.input.key.KeyEvent, prev: androidx.compose.ui.focus.FocusRequester, next: androidx.compose.ui.focus.FocusRequester): Boolean {
        if (ev.type != KeyEventType.KeyDown) return false
        return when (ev.key) {
            Key.DirectionDown, Key.DirectionRight -> { runCatching { next.requestFocus() }; true }
            Key.DirectionUp, Key.DirectionLeft -> { runCatching { prev.requestFocus() }; true }
            Key.Back -> { onClose(); true }
            else -> false
        }
    }
    // A resized pane gets a new GL view (below), black for its first few frames. A still of the same look, cut from the panorama in the shape of
    // the new pane, covers them.
    var still by remember { mutableStateOf<Bitmap?>(null) }
    val resize = remember { mutableStateOf<(Boolean) -> Unit>({ full = it }) }
    // Back closes the dates, then the split, then the viewer.
    BackHandler(onBack = { if (datesOpen) datesOpen = false else if (!full) resize.value(true) else onClose() })
    // At full screen the pano covers the whole map, which then draws nothing under it.
    app.vela.ui.map.CoversWholeMap(on = full)
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val screenH = constraints.maxHeight
    val aspectFull = (constraints.maxWidth.toFloat() / screenH.coerceAtLeast(1)).coerceAtLeast(0.2f)
    fun aspectOf(f: Boolean) = if (f) aspectFull else aspectFull / HALF_SHARE
    BoxWithConstraints(
        Modifier.fillMaxWidth().fillMaxHeight(share.value).coversMap().background(Color.Black),
    ) {
            val density = LocalDensity.current
            val wPx = with(density) { maxWidth.toPx() }
            val hPx = with(density) { maxHeight.toPx() }

            // A step toward a neighbor is under way: the view is moving forward, the arrows are
            // down, and the next pano keeps the direction you were looking (as Google's does).
            var walking by remember { mutableStateOf(false) }
            var panoView by remember { mutableStateOf<PanoramaView?>(null) }
            fun walk(link: StreetViewLink) {
                if (walking) return
                walking = true
                steppedTo = link.panoId
                datesOpen = false
                panoView?.beginWalk()
                onMove(link)
            }

            val scope = androidx.compose.runtime.rememberCoroutineScope()
            var resizing by remember { mutableStateOf(false) }
            androidx.compose.runtime.SideEffect {
                resize.value = resize@{ toFull ->
                    if (resizing || toFull == full) return@resize
                    val eq = bitmap?.takeUnless { it.isRecycled }
                    showsFull = toFull
                    val to = if (toFull) 1f else HALF_SHARE
                    if (pano == null || eq == null) { full = toFull; scope.launch { share.snapTo(to) }; return@resize }
                    resizing = true
                    val aspect = aspectOf(false)
                    scope.launch {
                        try {
                            still = withContext(Dispatchers.Default) {
                                cutView(eq, pano.headingDeg, yaw.toDouble(), pitch.toDouble(), vDeg.toDouble(), (STILL_H * aspect).toInt().coerceIn(1, 900), STILL_H)
                            }
                            if (!toFull) full = false // the smaller picture is made ready under the still
                            share.animateTo(to, androidx.compose.animation.core.tween(SPLIT_MS, easing = SPLIT_EASING))
                            full = toFull
                            kotlinx.coroutines.delay(NEW_VIEW_MS)
                        } finally { still = null; resizing = false }
                    }
                }
            }

            if (pano != null) {
                val ctx = LocalContext.current
                // ONE view per PANE SIZE - NOT keyed on panoId (a per-pano instance left the OLD
                // texture on screen after a walk), but RE-CREATED on the fullscreen toggle: a
                // SurfaceView's window hole doesn't follow a pure-Compose resize (device-caught
                // 2026-07-16: the GL render grew to full height but stayed CROPPED in the old
                // half-screen hole, reading as "fullscreen just zoomed"). key(view) makes
                // AndroidView actually swap instances; the effects below are view-keyed so the
                // fresh view gets the texture and the CURRENT look direction re-fed.
                // The new view looks as far up or down as the old one did and shows as much from top to bottom.
                val view = remember(full) { PanoramaView(ctx).apply { setLook(pitch, acrossDeg(vDeg, aspectOf(full))) } }
                DisposableEffect(view) { panoView = view; onDispose { view.onPause() } }
                // Aim and texture land together, when the picture is in: aiming the new pano's
                // heading at the OLD picture swung it at every corner while the next one loaded.
                // A pano we were already showing (fullscreen toggle, time travel swapping in the
                // historical capture's heading) and a walk keep the user's compass yaw; a newly
                // opened pano faces its requested direction (Google's yaw, the look-at target).
                var seenPano by remember { mutableStateOf<String?>(null) }
                val aimPano by androidx.compose.runtime.rememberUpdatedState(pano)
                LaunchedEffect(view, bitmap) {
                    val bmp = bitmap?.takeUnless { it.isRecycled } ?: return@LaunchedEffect
                    val cur = aimPano
                    val face = if (seenPano != null && (cur.panoId == seenPano || walking)) yaw
                    else (cur.initialFacingDeg ?: cur.headingDeg).toFloat()
                    seenPano = cur.panoId
                    view.setPanorama(bmp, cur.headingDeg.toFloat(), face)
                    walking = false
                }
                // Report the pose to the map underneath: immediately on each pano (position hop),
                // then whenever the compass yaw moves ~a degree - not every frame, so the map's
                // cone update stays a trickle instead of a 60 Hz recomposition storm.
                var sentYaw by remember { mutableFloatStateOf(Float.NaN) }
                LaunchedEffect(pano.panoId) {
                    sentYaw = view.currentYawDeg()
                    onPose(pano.lat, pano.lng, sentYaw)
                }
                // The frame loop is keyed on `view` (which survives a pano change), so its closure
                // must read the CURRENT pano's position, not the one captured when it started -
                // otherwise moving the pano (map tap) then rotating reported the OLD coords and the
                // map puck snapped back to the start pano (user 2026-07-16).
                val posPano by androidx.compose.runtime.rememberUpdatedState(pano)
                LaunchedEffect(view) {
                    while (true) {
                        androidx.compose.runtime.withFrameNanos { }
                        yaw = view.currentYawDeg()
                        pitch = view.currentPitchDeg()
                        fov = view.currentFovDeg()
                        vDeg = topToBottomDeg(fov, aspectOf(full)).toFloat()
                        if (sentYaw.isNaN() || abs(normDeg(yaw - sentYaw)) > 1f) {
                            sentYaw = yaw
                            onPose(posPano.lat, posPano.lng, yaw)
                        }
                    }
                }
                key(view) {
                    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
                }
                still?.let { s ->
                    androidx.compose.foundation.Image(remember(s) { s.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                }
                // D-pad look-around (docs/dpad.md rule 3: the drag gesture needs a key path). The
                // engage model mirrors MapDpadController: focused-but-not-engaged, OK engages and
                // arrows fall through to reach the controls; engaged, arrows pan the sphere and
                // +/- zoom. BACK disengages first (the screen's BackHandler then closes). Opens
                // focused here so the first key looks around, not into the void.
                var engaged by remember(pano.panoId) { mutableStateOf(false) }
                Box(
                    Modifier
                        .fillMaxSize()
                        .dpadAutoFocus(rPano)
                        .onKeyEvent { ev ->
                            val isOk = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
                            if (!engaged) {
                                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent isOk
                                return@onKeyEvent when (ev.key) {
                                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { engaged = true; true }
                                    // Enter the control ring: forward lands on Close, back on the
                                    // last control (Time if present, else Fullscreen).
                                    Key.DirectionDown, Key.DirectionRight -> {
                                        runCatching { rClose.requestFocus() }; true
                                    }
                                    Key.DirectionUp, Key.DirectionLeft -> {
                                        runCatching { (if (hasTime) rTime else rFull).requestFocus() }; true
                                    }
                                    else -> false
                                }
                            }
                            val step = 0.28f
                            when (ev.type) {
                                KeyEventType.KeyDown -> when (ev.key) {
                                    // Signs mirror the drag-the-world touch convention so a key
                                    // press turns the VIEW in the arrow's direction (RIGHT looks
                                    // right), which is the natural key mapping - the inverse of dx/dy.
                                    Key.DirectionLeft -> { view.panByFraction(step, 0f); true }
                                    Key.DirectionRight -> { view.panByFraction(-step, 0f); true }
                                    Key.DirectionUp -> { view.panByFraction(0f, step); true }
                                    Key.DirectionDown -> { view.panByFraction(0f, -step); true }
                                    Key.ZoomIn, Key.Plus, Key.Equals -> { view.zoomStep(1.25f); true }
                                    Key.ZoomOut, Key.Minus -> { view.zoomStep(0.8f); true }
                                    Key.Back -> { engaged = false; true }
                                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                        val fwd = pano.neighbors.minByOrNull { abs(normDeg(it.bearingDeg.toFloat() - yaw)) }
                                        if (fwd != null && abs(normDeg(fwd.bearingDeg.toFloat() - yaw)) < 60f) walk(fwd)
                                        true
                                    }
                                    else -> false
                                }
                                KeyEventType.KeyUp -> ev.key in setOf(
                                    Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown,
                                    Key.ZoomIn, Key.Plus, Key.Equals, Key.ZoomOut, Key.Minus,
                                )
                                else -> false
                            }
                        }
                        .focusable(),
                )
            }

            // Walk arrows: a chevron on the road per neighbor, projected through the panorama's
            // own camera (GroundArrows), so it turns and foreshortens as you look around. Shown in
            // historical views too (the neighbor graph is the base pano's, so you can still walk
            // from an older capture). Down while loading or mid-step, and they fade back in.
            val arrowsUp = pano != null && bitmap != null && !loading && !walking
            // In after a step lands; gone at once when one starts (a fade-out drew the next pano's
            // arrows over the old picture).
            val fadeIn by androidx.compose.animation.core.animateFloatAsState(if (arrowsUp) 1f else 0f, androidx.compose.animation.core.tween(if (arrowsUp) 220 else 0), label = "svArrows")
            val arrowAlpha = if (arrowsUp) fadeIn else 0f
            if (pano != null && arrowAlpha > 0f) {
                val scale = (wPx / hPx).coerceIn(0.6f, 1.4f).toDouble() * 0.8
                val shapes = pano.neighbors.map { link ->
                    GroundArrows.chevron(link.bearingDeg, yaw.toDouble(), pitch.toDouble(), fov.toDouble(), wPx, hPx, scale)
                        ?.takeIf { pts -> pts.all { it.x > -wPx * 0.5f && it.x < wPx * 1.5f && it.y < hPx * 1.2f } }
                }
                val centers = shapes.map { pts -> pts?.let { Offset(it.sumOf { p -> p.x.toDouble() }.toFloat() / it.size, it.sumOf { p -> p.y.toDouble() }.toFloat() / it.size) } }
                val reach = with(density) { 72.dp.toPx() }
                // A tap that misses a chevron's hit box but lands near it still walks.
                androidx.compose.runtime.SideEffect {
                    panoView?.onTap = { x, y ->
                        if (arrowsUp) GroundArrows.pick(Offset(x, y), centers, reach)?.let { walk(pano.neighbors[it]) }
                    }
                }
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    for (pts in shapes) {
                        if (pts == null) continue
                        val path = androidx.compose.ui.graphics.Path().apply {
                            moveTo(pts[0].x, pts[0].y)
                            for (k in 1 until pts.size) lineTo(pts[k].x, pts[k].y)
                            close()
                        }
                        // A soft shadow on the road, then the white chevron with a thin dark edge so it
                        // reads on pale concrete as well as on asphalt.
                        translate(0f, 3.dp.toPx()) { drawPath(path, Color.Black.copy(alpha = 0.28f * arrowAlpha)) }
                        drawPath(path, Color.White.copy(alpha = 0.94f * arrowAlpha))
                        drawPath(path, Color.Black.copy(alpha = 0.35f * arrowAlpha), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.2.dp.toPx()))
                    }
                }
                // Invisible hit boxes on the chevrons, for TalkBack and D-pad focus.
                val moveLabel = stringResource(R.string.street_view_move)
                if (arrowsUp) pano.neighbors.forEachIndexed { i, link ->
                    val c = centers[i] ?: return@forEachIndexed
                    val box = 56.dp
                    val half = with(density) { box.toPx() / 2f }
                    Box(
                        Modifier
                            .offset { IntOffset((c.x - half).roundToInt(), (c.y - half).roundToInt()) }
                            .size(box)
                            .dpadHighlight(CircleShape)
                            .clip(CircleShape)
                            .clickable(onClickLabel = null) { walk(link) }
                            .semantics { contentDescription = moveLabel },
                    )
                }
            }

            // The spinner waits a moment on a step: the forward move covers a quick load, and a
            // spinner flashed over it reads as stutter. A first open has nothing to show, so at once.
            val busy = loading || (pano != null && bitmap == null)
            var spin by remember { mutableStateOf(false) }
            LaunchedEffect(busy) {
                spin = false
                if (busy) {
                    if (panoView != null && pano != null) kotlinx.coroutines.delay(700)
                    spin = true
                }
            }
            if (busy && spin) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
            }

            if (pano != null && bitmap != null && !loading && place != null && away in 3.0..BUBBLE_MAX_M) {
                PlaceBubble(place.name, app.vela.core.model.LatLng(pano.lat, pano.lng).bearingTo(place.at), { yaw }, { pitch }, { fov })
            }
    }

    // Who took it, and when the shown capture was taken (it follows the date picked).
    if (pano != null) {
        val date = monthYear(shownYear, shownMonth)
        Surface(shape = CircleShape, color = OVER_PICTURE, modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start = 16.dp, top = 8.dp).height(32.dp)) {
            Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(listOfNotNull(pictureMaker(pano.copyright), date).joinToString(" \u00B7 "), color = Color.White, style = androidx.compose.material3.MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }

    val ctx = LocalContext.current
    val shared = place.takeIf { atPlace }
    val link = pano?.let { streetViewShareLink(it.panoId, it.lat, it.lng, shared?.name, shared?.at) }
    val sendLink: () -> Unit = {
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, link)
        if (link != null) runCatching { ctx.startActivity(android.content.Intent.createChooser(send, null)) }
    }
    // The menu and the way out.
    Row(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(end = 12.dp)) {
        var menu by remember { mutableStateOf(false) }
        Box {
            PictureButton(stringResource(R.string.place_viewer_more), Modifier.focusRequester(rMenu).onKeyEvent { ringKey(it, rClose, rFull) }, { menu = true }) {
                Icon(Sym.MoreVert, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
            app.vela.ui.VelaMenu(expanded = menu, onDismissRequest = { menu = false }) {
                item(stringResource(R.string.place_share)) { menu = false; sendLink() }
                item(stringResource(R.string.place_viewer_copy_link)) {
                    menu = false
                    if (link != null) runCatching {
                        (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                            .setPrimaryClip(android.content.ClipData.newPlainText("street view", link))
                        android.widget.Toast.makeText(ctx, R.string.place_viewer_link_copied, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        PictureButton(stringResource(R.string.steps_close_cd), Modifier.focusRequester(rClose).onKeyEvent { ringKey(it, if (hasTime) rTime else rFull, rMenu) }, onClose) {
            Icon(Sym.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }

    // Split / full screen: the bottom right of the picture, above the sheet. The dates row covers it.
    if (!(full && datesOpen)) {
        PictureButton(
            stringResource(R.string.street_view_fullscreen),
            Modifier.align(Alignment.TopEnd).padding(end = 12.dp)
                .offset {
                    val paneEnd = (screenH * share.value).toInt()
                    val end = if (pano != null || place != null) minOf(paneEnd, screenH - sheetPx) else paneEnd
                    androidx.compose.ui.unit.IntOffset(0, end - 60.dp.roundToPx())
                }
                .focusRequester(rFull).onKeyEvent { ringKey(it, rMenu, if (hasTime) rTime else rPano) },
            { resize.value(!full) },
        ) { androidx.compose.foundation.Canvas(Modifier.size(40.dp)) { drawSplitArrows(inward = showsFull) } }
    }

    // The sheet stays at the foot of the screen, under the map of the split view too.
    val sheet = Modifier.align(Alignment.BottomCenter).onSizeChanged { sheetPx = it.height }
    if (atPlace && place != null) {
        StreetViewPlaceSheet(place, sendLink, onClose, sheet)
    } else if (pano != null) {
        StreetViewSheet(
            pano, shownYear, shownMonth, datesOpen, onDates = { datesOpen = it }, onTimeTravel = onTimeTravel, onShare = sendLink,
            picture = bitmap, yawDeg = { yaw }, linkModifier = Modifier.focusRequester(rTime).onKeyEvent { ringKey(it, rFull, rPano) }, modifier = sheet,
        )
    }
    }
}

/** A 40 dp disc over the picture in a 48 dp touch box. */
@Composable
private fun PictureButton(label: String, modifier: Modifier, onClick: () -> Unit, glyph: @Composable () -> Unit) {
    Box(
        modifier.size(48.dp).dpadHighlight(CircleShape).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(40.dp).background(OVER_PICTURE, CircleShape), contentAlignment = Alignment.Center) { glyph() } }
}

private val OVER_PICTURE = Color.Black.copy(alpha = 0.55f)
/** The map sliding in under the picture. */
private const val SPLIT_MS = 125
private val SPLIT_EASING = androidx.compose.animation.core.CubicBezierEasing(0.62f, 0f, 0.33f, 1f)
/** Farther than this the place is not what you are looking at any more. */
private const val BUBBLE_MAX_M = 150.0

/** The pane's share of the screen over the map. */
private const val HALF_SHARE = 0.5f
/** Lines of the still that covers a pane changing size, and how long a new view needs before its first picture. */
private const val STILL_H = 320
private const val NEW_VIEW_MS = 140L

/** Smallest signed angle a→ into [-180, 180]. */
private fun normDeg(d: Float): Float {
    var x = (d + 540f) % 360f - 180f
    if (x < -180f) x += 360f
    return x
}

/** "May 2025" in the app locale, or null if we don't have a date. */
internal fun monthYear(year: Int?, month: Int?): String? {
    if (year == null || month == null || month !in 1..12) return null
    val name = java.text.DateFormatSymbols().months.getOrNull(month - 1) ?: return year.toString()
    return "$name $year"
}
