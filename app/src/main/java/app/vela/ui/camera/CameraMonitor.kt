package app.vela.ui.camera

import android.graphics.BitmapFactory
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.ViewQuilt
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.vela.R
import app.vela.core.data.LowDataMode
import app.vela.core.data.camera.CameraFrame
import app.vela.core.data.camera.CameraMonitorLayout
import app.vela.core.data.camera.CameraRegion
import app.vela.core.data.camera.CameraResolver
import app.vela.core.data.camera.TrafficCamera
import app.vela.data.CameraCollector
import app.vela.data.CameraRegionStatus
import app.vela.data.CameraStreamHealth
import app.vela.ui.PageTransitions
import app.vela.ui.VelaDialog
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.TrafficCamerasShown
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Whether the camera wall (SPEC 4.9c) is open: every pinned camera at once. */
object CameraMonitor {
    val open = mutableStateOf(false)
}

private val MONITOR_BG = Color(0xFF0A0C0F)
private val TILE_BG = Color(0xFF000000)
private val TILE_GAP = 4.dp
private const val CAPTION_DP = 28f
private val CAPTION_BG = Color(0xFF15181C)
private val NO_FRAMES = kotlinx.coroutines.flow.MutableStateFlow(emptyList<CameraFrame>())
private val NO_OFFLINE = kotlinx.coroutines.flow.MutableStateFlow(false)

/** A web page or YouTube camera: no picture of its own to tile, so the tile only opens the viewer. */
private fun isPageCam(c: TrafficCamera) = c.kind == 'y' || c.kind == 'p'

/** A camera that plays as video in a tile: live HLS, or the short looped clip some operators refresh. */
private fun isVideoCam(c: TrafficCamera) = !isPageCam(c) && c.moving

/** The button of the pinned lists that opens the wall; shown only with 2 or more pinned cameras. [onOpened] runs after the screen is requested. */
@Composable
internal fun CameraMonitorButton(onOpened: () -> Unit = {}) {
    if (PinnedCameras.list.value.size < 2) return
    FilledTonalButton(
        onClick = { CameraMonitor.open.value = true; TrafficCamerasShown.opened.value = null; onOpened() },
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).dpadHighlight(CircleShape),
    ) {
        Icon(Icons.Filled.GridView, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.camera_monitor_button), maxLines = 1, fontSize = 14.sp, modifier = Modifier.padding(start = 8.dp))
    }
}

/** The camera wall over everything; it closes by itself when fewer than 2 cameras stay pinned. */
@Composable
internal fun CameraMonitorHost() {
    if (!CameraMonitor.open.value) return
    val count = PinnedCameras.list.value.size
    LaunchedEffect(count) { if (count < 2) CameraMonitor.open.value = false }
    if (count < 2) return
    val ctx = LocalContext.current
    // The bars are black behind the wall, with light icons; what they were comes back with the map.
    DisposableEffect(Unit) {
        val window = ctx.activity()?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val status = bars?.isAppearanceLightStatusBars
        val navigation = bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            if (status != null) bars.isAppearanceLightStatusBars = status
            if (navigation != null) bars.isAppearanceLightNavigationBars = navigation
        }
    }
    OverActivity {
        val shown = remember { MutableTransitionState(false).apply { targetState = true } }
        val motion = PageTransitions.enabled.value
        AnimatedVisibility(shown, enter = if (motion) fadeIn() else EnterTransition.None, exit = if (motion) fadeOut() else ExitTransition.None) {
            CameraMonitorScreen(onClose = { shown.targetState = false })
        }
        LaunchedEffect(shown.isIdle, shown.currentState) { if (shown.isIdle && !shown.currentState && !shown.targetState) CameraMonitor.open.value = false }
    }
}

@Composable
private fun CameraMonitorScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val regionBlocked by CameraRegionStatus.blocked.collectAsState()
    val pinnedCams = CameraMonitorLayout.regionLast(PinnedCameras.list.value) { CameraRegion.ccIn(regionBlocked, it.url) != null }

    // Which camera is large and which layout is on survive rotation. Every video tile on screen plays; there is no count cap.
    var focusKey by rememberSaveable { mutableStateOf("") }
    var focusMode by rememberSaveable { mutableStateOf(false) }
    val failed = remember { mutableStateListOf<String>() }
    val aspects = remember { mutableStateMapOf<String, Float>() }
    var stripOff by remember { mutableStateOf(0f) }
    var unpinAsk by remember { mutableStateOf<TrafficCamera?>(null) }
    // Tiles whose stream has shown its first picture (the bar counts them).
    val started = remember { mutableStateMapOf<String, Boolean>() }
    val scroll = rememberScrollState()

    // Nothing loads while the screen is not in front: players are released on stop and rebuilt on start.
    var active by remember { mutableStateOf(true) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) active = false else if (e == Lifecycle.Event.ON_START) active = true
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    // Keep the screen on while the wall is open; leave a flag the app set itself (navigation) alone.
    DisposableEffect(Unit) {
        val w = ctx.activity()?.window
        val had = ((w?.attributes?.flags ?: 0) and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        if (!had) w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { if (!had) w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    BackHandler(enabled = true) { onClose() }

    val focusCam = pinnedCams.firstOrNull { it.url == focusKey }
    val showFocus = focusMode && focusCam != null

    fun tap(c: TrafficCamera) {
        if (showFocus && focusKey == c.url) { // a second tap on the large camera opens the normal viewer
            TrafficCamerasShown.opened.value = c
            onClose()
            return
        }
        failed.remove(c.url)
        focusKey = c.url
        focusMode = true
    }

    Box(Modifier.fillMaxSize()) {
        Surface(color = MONITOR_BG, contentColor = Color.White, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                MonitorBar(count = pinnedCams.size, playingNow = pinnedCams.count { started[it.url] == true && it.url !in failed && CameraRegion.ccIn(regionBlocked, it.url) == null }, focus = showFocus, onGrid = { focusMode = false }, onFocus = {
                    if (focusCam == null) focusKey = pinnedCams.firstOrNull { started[it.url] == true }?.url ?: pinnedCams.first().url
                    focusMode = true
                }, onBack = onClose)
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = TILE_GAP / 2)) {
                    val landscape = maxWidth > maxHeight
                    val viewH = maxHeight.value
                    val focusIndex = if (showFocus) pinnedCams.indexOfFirst { it.url == focusKey } else -1
                    val asp = pinnedCams.map { aspects[it.url] ?: if (isVideoCam(it)) 16f / 9f else 4f / 3f }
                    val wall = CameraMonitorLayout.natural(asp, landscape, focusIndex, maxWidth.value, maxHeight.value, TILE_GAP.value, CAPTION_DP)
                    val maxStrip = (wall.stripWidth - maxWidth.value).coerceAtLeast(0f)
                    val stripShift = if (focusIndex >= 0) (if (maxStrip > 0f) -stripOff.coerceIn(0f, maxStrip) else (maxWidth.value - wall.stripWidth) / 2) else 0f
                    val density = LocalDensity.current.density
                    val visible = CameraMonitorLayout.visibleTiles(wall, focusIndex, scroll.value / density, viewH, if (maxStrip > 0f) stripOff.coerceIn(0f, maxStrip) else 0f, maxWidth.value)
                    Box(Modifier.fillMaxSize().verticalScroll(scroll)) {
                        Box(
                            Modifier.fillMaxWidth().height(maxOf(wall.height, viewH).dp)
                                .pointerInput(focusIndex, wall.stripTop, wall.stripBottom, maxStrip) {
                                    // Only the strip of small tiles scrolls sideways (tiles are siblings, so the offset is applied to each by hand).
                                    if (focusIndex < 0 || maxStrip <= 0f) return@pointerInput
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        if (down.position.y / density in wall.stripTop..wall.stripBottom) {
                                            horizontalDrag(down.id) { ch ->
                                                stripOff = (stripOff.coerceIn(0f, maxStrip) - ch.positionChange().x / density).coerceIn(0f, maxStrip)
                                                ch.consume()
                                            }
                                        }
                                    }
                                },
                        ) {
                            // Every tile is a direct child in pinned order and only moves and resizes between layouts, so its player is never rebuilt.
                            for ((i, c) in pinnedCams.withIndex()) key(c.url) {
                                val b = wall.boxes[i]
                                val dx = if (focusIndex >= 0 && i != focusIndex) stripShift else 0f
                                // A tile glides to its new box when a camera is pinned, unpinned, focused or the screen rotates. The
                                // animated values are read in the layout phase only, so a player never recomposes per frame; the strip
                                // drag (dx) is not animated, it follows the finger.
                                val boxSpec = tween<Float>(210)
                                val tx by animateFloatAsState(b.x, boxSpec, label = "tileX")
                                val ty by animateFloatAsState(b.y, boxSpec, label = "tileY")
                                val tw by animateFloatAsState(b.w, boxSpec, label = "tileW")
                                val th by animateFloatAsState(b.h, boxSpec, label = "tileH")
                                MonitorTile(
                                    cam = c, compact = b.w < 180f, active = active, playing = i in visible, failed = c.url in failed,
                                    onFailed = { if (c.url !in failed) failed.add(c.url) }, onRetry = { failed.remove(c.url) },
                                    onStartedChange = { started[c.url] = it }, onAspect = { aspects[c.url] = it },
                                    onTap = { tap(c) }, onLong = { unpinAsk = c },
                                    modifier = Modifier.layout { measurable, _ ->
                                        val w = (tw * density).roundToInt()
                                        val h = (th * density).roundToInt()
                                        val p = measurable.measure(Constraints.fixed(w, h))
                                        layout(w, h) { p.place(((tx + dx) * density).roundToInt(), (ty * density).roundToInt()) }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        unpinAsk?.let { c ->
            VelaDialog(
                onDismissRequest = { unpinAsk = null },
                title = stringResource(R.string.camera_monitor_unpin_title),
                confirmText = stringResource(R.string.camera_monitor_unpin),
                onConfirm = {
                    unpinAsk = null
                    PinnedCameras.toggle(ctx, c)
                },
                dismissText = stringResource(R.string.camera_monitor_cancel),
                onDismiss = { unpinAsk = null },
            ) { Text(stringResource(R.string.camera_monitor_unpin_body, c.name)) }
        }
    }
}

@Composable
private fun MonitorBar(count: Int, playingNow: Int, focus: Boolean, onGrid: () -> Unit, onFocus: () -> Unit, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        BarButton(onBack) { Icon(Sym.ArrowBack, contentDescription = stringResource(R.string.camera_browse_back), tint = Color.White) }
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(stringResource(R.string.camera_monitor_title), fontSize = 20.sp, color = Color.White, maxLines = 1)
            Text(stringResource(R.string.camera_monitor_count, count, playingNow), fontSize = 12.sp, color = Color(0xFFB0B6BE), maxLines = 1)
        }
        BarButton(onGrid, selected = !focus) { Icon(Icons.Filled.GridView, contentDescription = stringResource(R.string.camera_monitor_layout_grid), tint = Color.White) }
        BarButton(onFocus, selected = focus) { Icon(Icons.Filled.ViewQuilt, contentDescription = stringResource(R.string.camera_monitor_layout_focus), tint = Color.White) }
    }
}

@Composable
private fun BarButton(onClick: () -> Unit, selected: Boolean = false, content: @Composable () -> Unit) {
    Box(
        Modifier.padding(horizontal = 2.dp).size(44.dp).dpadHighlight(CircleShape).clip(CircleShape)
            .background(if (selected) Color(0x44FFFFFF) else Color.Transparent).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * One camera of the wall: its picture at the tile's full width and own shape, then one caption strip (status, then the name).
 * Nothing is drawn on the picture except the play glyph of a web page view and the "Not answering" state, so the
 * operators' own burned-in captions stay readable. Stills come from the collector's stored frames (no polling here).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MonitorTile(
    cam: TrafficCamera, compact: Boolean, active: Boolean, playing: Boolean, failed: Boolean,
    onFailed: () -> Unit, onRetry: () -> Unit, onStartedChange: (Boolean) -> Unit, onAspect: (Float) -> Unit, onTap: () -> Unit, onLong: () -> Unit, modifier: Modifier,
) {
    val ctx = LocalContext.current
    val video = remember(cam.url) { isVideoCam(cam) }
    val page = remember(cam.url) { isPageCam(cam) }
    val lowData = LowDataMode.enabled
    // The collector already runs for every pinned camera; this only reads its newest stored frame.
    val session = remember(cam.url, lowData) { if (video || page || lowData) null else CameraCollector.acquire(ctx, cam, true) }
    DisposableEffect(session) { onDispose { if (session != null) CameraCollector.release(cam, PinnedCameras.has(cam)) } }
    val frames by (session?.frames ?: NO_FRAMES).collectAsState()
    val offline by (session?.offline ?: NO_OFFLINE).collectAsState()
    val last = frames.lastOrNull()
    val regionCc = regionCcFor(cam.url)
    val bmp by produceState<ImageBitmap?>(null, last?.hash) {
        val f = last
        if (f != null && session != null) value = decodeScaled(session.file(f)) ?: value
    }
    var started by remember(cam.url) { mutableStateOf(false) }
    var startedAt by remember(cam.url) { mutableStateOf(0L) }
    LaunchedEffect(started) { onStartedChange(started) }
    // A tile whose stream failed tries again after 10 s, then 30 s, then every 60 s while it is on screen (the clock restarts when it scrolls back in).
    var attempt by remember(cam.url) { mutableStateOf(0) }
    LaunchedEffect(failed, playing, active, regionCc) {
        if (!CameraMonitorLayout.retryDue(failed, playing, active, video, regionCc != null)) return@LaunchedEffect
        delay(CameraMonitorLayout.retryDelayMs(attempt))
        attempt++
        started = false
        onRetry()
    }
    val still = bmp
    LaunchedEffect(still) { if (still != null && still.height > 0) onAspect(still.width.toFloat() / still.height) }
    val noSignal = regionCc == null && (failed || (!video && !page && (lowData || (still == null && offline))))
    val showVideo = regionCc == null && !noSignal && video && playing && active
    // A tile that leaves the screen releases its player, so it no longer counts as playing.
    LaunchedEffect(showVideo) { if (!showVideo) started = false }
    val shape = RoundedCornerShape(8.dp)
    val small = if (compact) 10.sp else 11.sp
    Column(modifier.dpadHighlight(shape).clip(shape).background(CAPTION_BG).combinedClickable(onClick = onTap, onLongClick = onLong)) {
        Box(Modifier.fillMaxWidth().weight(1f).background(TILE_BG), contentAlignment = Alignment.Center) {
            when {
                regionCc != null -> RegionNote(regionCc, compact = true)
                noSignal -> NoSignal(compact)
                showVideo -> VideoSurface(
                    cam.url, loop = !cam.live, logId = "${cam.source} wall",
                    ask = CameraResolver.of(cam) == CameraResolver.JSONURL, mjpeg = CameraResolver.of(cam) == CameraResolver.MJPEG,
                    onStarted = { started = true; startedAt = System.currentTimeMillis(); CameraStreamHealth.markPlaying(cam.url) },
                    onFailed = { CameraStreamHealth.markFailed(cam.url); onFailed() },
                )
                // A tile scrolled out of sight holds no player; one on screen is never left idle with a play button.
                video -> Unit
                page -> Box(Modifier.size(if (compact) 28.dp else 48.dp).clip(CircleShape).background(Color(0x66FFFFFF)), contentAlignment = Alignment.Center) {
                    Icon(Sym.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(if (compact) 18.dp else 30.dp))
                }
                // The "loading" note and the first picture crossfade; later refreshes of the still swap in place.
                else -> Crossfade(targetState = still != null, label = "tileStill") { has ->
                    if (has && still != null) Image(still, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    else Text(stringResource(R.string.camera_loading), fontSize = small, color = Color(0xFFB0B6BE))
                }
            }
        }
        Row(Modifier.fillMaxWidth().height(CAPTION_DP.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val liveNow = showVideo && started
            if (liveNow && !cam.live) {
                Text(stringResource(R.string.camera_monitor_clip, DateFormat.getTimeFormat(ctx).format(Date(startedAt))), color = Color(0xFFB0B6BE), fontSize = small, maxLines = 1, modifier = Modifier.padding(end = 6.dp))
            } else if (liveNow) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(Color(0xFFFF3B30)))
                Text(stringResource(R.string.camera_monitor_live), color = Color.White, fontSize = small, maxLines = 1, modifier = Modifier.padding(start = 4.dp, end = 6.dp))
            } else if (!noSignal && !video && !page && last != null) {
                Text(DateFormat.getTimeFormat(ctx).format(Date(last.atMs)), color = Color(0xFFB0B6BE), fontSize = small, maxLines = 1, modifier = Modifier.padding(end = 6.dp))
            }
            Text(cam.name, color = Color.White, fontSize = small, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun NoSignal(compact: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Filled.VideocamOff, contentDescription = null, tint = Color(0xFF8A9099), modifier = Modifier.size(if (compact) 20.dp else 34.dp))
        Text(stringResource(R.string.camera_monitor_no_signal), fontSize = if (compact) 9.sp else 12.sp, color = Color(0xFF8A9099), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
    }
}

/** A stored frame decoded at no more than about 960 px wide: six tiles stay small in memory. */
private suspend fun decodeScaled(file: java.io.File): ImageBitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= 960) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }.getOrNull()
}
