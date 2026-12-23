package app.vela.ui.camera

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.text.format.DateFormat
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.LowDataMode
import app.vela.core.data.camera.CameraAgency
import app.vela.core.data.camera.CameraCadence
import app.vela.core.data.camera.CameraFrame
import app.vela.core.data.camera.CameraHistory
import app.vela.core.data.camera.CameraResolver
import app.vela.core.data.camera.CameraViewerEvent
import app.vela.core.data.camera.CameraViewerModel
import app.vela.core.data.camera.CameraViewerState
import app.vela.core.data.camera.TrafficCamera
import app.vela.data.CameraCollector
import app.vela.data.CameraPlaceholders
import app.vela.data.CameraStreamHealth
import app.vela.data.StreamFailure
import app.vela.ui.AppVisibility
import app.vela.ui.HideExternalLinks
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.TrafficCamerasShown
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

/** Pace of a pinned camera's time-lapse: the agency's own pictures, one every [PLAY_STEP_MS], with a short fade between them. */
private const val PLAY_STEP_MS = 800L
private const val FADE_MS = 210

/**
 * The opened traffic camera (SPEC 4.9c), in a sheet over the map: live video, the newest still picture with Refresh, or a web page's live
 * view. A pinned still camera collects the agency's pictures and plays them as a time-lapse. [onSettled] gets the sheet's height in px.
 */
@Composable
internal fun CameraViewer(camera: TrafficCamera, onSettled: (Float) -> Unit) {
    OverActivity {
        key(camera.url) { if (camera.kind == 'p' || camera.kind == 'y') CameraPageSheet(camera, onSettled) else CameraSheet(camera, onSettled) }
    }
}

@Composable
private fun CameraSheet(cam: TrafficCamera, onSettled: (Float) -> Unit) {
    val ctx = LocalContext.current
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val pinned = PinnedCameras.has(cam)
    val lowData = LowDataMode.enabled
    val clip = cam.motion == TrafficCamera.Motion.CLIP
    val ask = CameraResolver.of(cam) == CameraResolver.JSONURL

    var state by remember(cam.url) { mutableStateOf(CameraViewerModel.initial(cam.live && !lowData, hasStill = !cam.live)) }
    fun send(e: CameraViewerEvent) { state = CameraViewerModel.reduce(state, e) }

    // Still pictures: a session gets them while this sheet is open, and for a pinned camera after it.
    val session = remember(cam.url, lowData) {
        if (lowData || cam.live || clip) null else CameraCollector.acquire(ctx, cam, pinned)
    }
    DisposableEffect(session) { onDispose { if (session != null) CameraCollector.release(cam, PinnedCameras.has(cam)) } }
    val frames by (session?.frames ?: NO_FRAMES).collectAsState()
    val offline by (session?.offline ?: NO_OFFLINE).collectAsState()
    val regionCc = regionCcFor(cam.url)
    // The operator's own "no picture" image repeats byte for byte across its cameras: learn it, and say so instead of showing it.
    LaunchedEffect(frames) {
        CameraPlaceholders.attach(ctx)
        frames.lastOrNull()?.let { CameraPlaceholders.observe(cam.source, it.hash, cam.url) }
    }
    LaunchedEffect(frames) {
        val span = if (frames.size < 2) 0L else (frames.last().atMs - frames.first().atMs) / 1000
        send(CameraViewerEvent.Frames(frames.size, span))
    }
    LaunchedEffect(offline) { if (offline) send(CameraViewerEvent.FetchFailed) }
    LaunchedEffect(state.mode, state.playing, state.frames, pinned) {
        while (pinned && state.mode == CameraViewerState.Mode.PLAYBACK && state.playing) {
            delay(PLAY_STEP_MS)
            AppVisibility.foreground.first { it }
            send(CameraViewerEvent.Tick)
        }
    }

    // The next frames of the loop are decoded before they are shown, so the wrap shows no blank picture.
    LaunchedEffect(frames, state.position, state.mode, pinned) {
        if (session != null && pinned && state.mode == CameraViewerState.Mode.PLAYBACK && frames.isNotEmpty()) {
            for (d in 0..2) frames.getOrNull((state.position + d) % frames.size)?.let { FrameBitmaps.get(session.file(it)) }
        }
    }
    // The picture's own aspect ratio sets the picture box (16:9 until the first frame is decoded).
    var stillAspect by remember(cam.url) { mutableStateOf(16f / 9f) }
    val conf = LocalConfiguration.current
    val checking by (session?.checking ?: NO_OFFLINE).collectAsState()

    var liveFailure by remember(cam.url) { mutableStateOf<StreamFailure?>(null) }
    var clipEpoch by remember(cam.url) { mutableStateOf(0) }
    var clipAt by remember(cam.url) { mutableStateOf(0L) } // when the clip on the screen was fetched, 0 before the first one
    LaunchedEffect(cam.url, clip) {
        while (clip) { delay(maxOf(20_000L, cam.refreshS * 1000L)); AppVisibility.foreground.first { it }; clipEpoch++ }
    }
    var showClip by remember(cam.url) { mutableStateOf(false) }
    val clipUrl = remember(cam.url) { CameraHistory.clipUrl(cam.url) }

    val placeholder = frames.lastOrNull()?.let { CameraPlaceholders.isPlaceholder(cam.source, it.hash) } == true
    val subtitle = CameraAgency.name(cam.url, cam.source) + " \u00b7 " + when {
        // A clip is never called live: it says what it is and when it was fetched.
        clip && liveFailure == null && clipAt > 0L -> stringResource(R.string.camera_state_clip, timeOf(ctx, clipAt))
        cam.live || clip -> stringResource(
            when {
                liveFailure != null || state.mode == CameraViewerState.Mode.UNAVAILABLE -> R.string.camera_state_none
                state.mode == CameraViewerState.Mode.VIDEO -> R.string.camera_state_live
                else -> R.string.camera_state_loading
            },
        )
        placeholder || (state.mode == CameraViewerState.Mode.UNAVAILABLE && frames.isEmpty()) -> stringResource(R.string.camera_state_none)
        frames.isNotEmpty() -> stringResource(R.string.camera_updated, timeOf(ctx, frames.last().atMs))
        else -> stringResource(R.string.camera_state_loading)
    }
    CameraSheetFrame(dark, cam.name.ifBlank { stringResource(R.string.traffic_camera) }, subtitle, onSettled, onClosed = { TrafficCamerasShown.opened.value = null }) {
        Spacer(Modifier.height(10.dp))
        val stillNow = !lowData && !showClip && (state.mode == CameraViewerState.Mode.SINGLE || state.mode == CameraViewerState.Mode.PLAYBACK)
        // A still takes the picture's aspect ratio at the sheet's full width, at most 60% of the screen high (letterboxed beyond that).
        val stillHeight = minOf((minOf(conf.screenWidthDp, 600) - 32) / stillAspect, conf.screenHeightDp * 0.6f).dp
        Box(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().then(if (stillNow) Modifier.height(stillHeight) else Modifier.aspectRatio(16f / 9f)).clip(RoundedCornerShape(12.dp)).background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            when {
                lowData -> CameraNote(stringResource(R.string.camera_low_data))
                regionCc != null -> RegionNote(regionCc)
                // A short clip the source replaces now and then (`s~mp4`): looped, fetched again on its refresh interval.
                clip && liveFailure != null -> CameraNote(stringResource(liveFailure!!.words))
                clip -> key(clipEpoch) {
                    VideoSurface(
                        cam.url, loop = true, logId = "${cam.source} id=${cam.index}", onStarted = { clipAt = System.currentTimeMillis() },
                        onFailed = { f -> liveFailure = f; CameraStreamHealth.markFailed(cam.url) },
                    )
                }
                showClip && clipUrl != null -> VideoSurface(clipUrl, onStarted = {}, onFailed = { showClip = false }, loop = true, logId = cam.source)
                state.mode == CameraViewerState.Mode.VIDEO || (state.live && state.mode == CameraViewerState.Mode.LOADING) ->
                    VideoSurface(
                        cam.url, logId = "${cam.source} id=${cam.index}", ask = ask, mjpeg = cam.resolver == CameraResolver.MJPEG.key,
                        onStarted = { CameraStreamHealth.markPlaying(cam.url); send(CameraViewerEvent.VideoStarted) },
                        onFailed = { f -> liveFailure = f; CameraStreamHealth.markFailed(cam.url); send(CameraViewerEvent.VideoFailed) },
                    )
                state.mode == CameraViewerState.Mode.LOADING -> Unit // the note is drawn after this block, so it fades out over the first picture
                state.mode == CameraViewerState.Mode.UNAVAILABLE ->
                    CameraNote(stringResource(if (cam.live) (liveFailure?.words ?: R.string.camera_fail_no_stream) else if (state.offline) R.string.camera_offline_none else R.string.camera_unavailable))
                else -> {
                    val shown = frames.getOrNull(if (pinned && state.mode == CameraViewerState.Mode.PLAYBACK) state.position else frames.lastIndex)
                    if (shown != null && session != null && CameraPlaceholders.isPlaceholder(cam.source, shown.hash)) {
                        CameraNote(stringResource(R.string.camera_no_picture))
                    } else if (shown != null && session != null) {
                        Crossfade(targetState = shown, animationSpec = tween(FADE_MS), label = "camera-frame") { f -> FrameImage(session.file(f)) { stillAspect = it } }
                        Text(
                            timeOf(ctx, shown.atMs),
                            color = Color.White, fontSize = 11.sp,
                            modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).background(Color(0x99000000), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            FadingNote(!lowData && regionCc == null && !clip && !showClip && !state.live && state.mode == CameraViewerState.Mode.LOADING)
        }
        val videoNow = state.mode == CameraViewerState.Mode.VIDEO || showClip
        if (!videoNow && !lowData && state.mode != CameraViewerState.Mode.UNAVAILABLE && state.mode != CameraViewerState.Mode.LOADING) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(
                    if (state.offline && frames.isNotEmpty()) stringResource(R.string.camera_offline_age, ageLabel(frames.last().atMs))
                    else if (!pinned) stringResource(R.string.camera_updated, timeOf(ctx, frames.lastOrNull()?.atMs ?: System.currentTimeMillis()))
                    else lapseLabel(state.frames, state.spanS),
                    fontSize = 13.sp, color = dim, textAlign = TextAlign.Start,
                )
                if (!pinned && session != null) {
                    FilledTonalButton(onClick = { session.refresh() }, enabled = !checking, modifier = Modifier.dpadHighlight(CircleShape)) {
                        Text(stringResource(R.string.camera_refresh), maxLines = 1, fontSize = 14.sp)
                    }
                }
                if (pinned && state.frames >= 2) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(SheetPalette.row(dark)).dpadHighlight(CircleShape)
                                .clickable { send(CameraViewerEvent.TogglePlay) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (state.playing) Sym.Pause else Sym.PlayArrow,
                                contentDescription = stringResource(if (state.playing) R.string.camera_pause else R.string.camera_play),
                                tint = ink, modifier = Modifier.size(22.dp),
                            )
                        }
                        Slider(
                            value = state.position.toFloat(),
                            onValueChange = { send(CameraViewerEvent.Scrub(it.toInt())) },
                            valueRange = 0f..(state.frames - 1).toFloat().coerceAtLeast(1f),
                            modifier = Modifier.weight(1f).padding(start = 8.dp),
                        )
                    }
                }
            }
        }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { PinnedCameras.toggle(ctx, cam) }, modifier = Modifier.dpadHighlight(CircleShape)) {
                Text(stringResource(if (pinned) R.string.camera_unpin else R.string.camera_pin), maxLines = 1, fontSize = 14.sp)
            }
            if (clipUrl != null && !lowData) {
                FilledTonalButton(onClick = { showClip = !showClip }, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Text(stringResource(if (showClip) R.string.camera_frames else R.string.camera_clip), maxLines = 1, fontSize = 14.sp)
                }
            }
            SourcePageButton(cam)
        }
        if (pinned && session != null) {
            val mb = CameraViewerModel.megabytesPerHour(cam.refreshS)
            Text(
                stringResource(R.string.camera_pin_note, (CameraCadence.baseMs(cam.refreshS) / 1000).toInt(), "%.0f".format(mb)),
                fontSize = 12.sp, color = dim, modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }
        OtherPinned(cam, ink, dim)
    }
}

/** "Time-lapse · 3 pictures, last 9 min": the span is real, first picture to last. */
@Composable
private fun lapseLabel(frames: Int, spanS: Long): String {
    if (frames < 2) return stringResource(R.string.camera_lapse_first)
    val n = pluralStringResource(R.plurals.camera_pictures, frames, frames)
    return stringResource(R.string.camera_lapse, n, spanLabel(spanS))
}

@Composable
private fun spanLabel(s: Long): String =
    if (s < 90) stringResource(R.string.camera_seconds, s.coerceAtLeast(0).toInt()) else stringResource(R.string.camera_minutes, ((s + 30) / 60).toInt())

@Composable
private fun ageLabel(atMs: Long): String = spanLabel((System.currentTimeMillis() - atMs) / 1000)

private fun timeOf(context: Context, atMs: Long): String = DateFormat.getTimeFormat(context).format(Date(atMs))

/** Opens the camera's own address in the browser. A `jsonurl` address is a data query, no page to read. */
@Composable
internal fun SourcePageButton(camera: TrafficCamera) {
    val context = LocalContext.current
    if (HideExternalLinks.on.value || CameraResolver.of(camera) == CameraResolver.JSONURL) return
    FilledTonalButton(
        onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(camera.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
        modifier = Modifier.dpadHighlight(CircleShape),
    ) { Text(stringResource(R.string.camera_source_page), maxLines = 1, fontSize = 14.sp) }
}

/** The other pinned cameras, a tap away. */
@Composable
internal fun OtherPinned(open: TrafficCamera, ink: Color, dim: Color) {
    val all = PinnedCameras.list.value
    val others = all.filter { it.url != open.url }
    if (others.isEmpty()) return
    Text(stringResource(R.string.camera_pinned_title, all.size), fontSize = 13.sp, color = dim, modifier = Modifier.padding(start = 20.dp, top = 8.dp, bottom = 2.dp))
    CameraMonitorButton()
    for (c in others) {
        Text(
            c.name, fontSize = 15.sp, color = ink, maxLines = 1,
            modifier = Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable { TrafficCamerasShown.opened.value = c }.padding(horizontal = 20.dp, vertical = 8.dp),
        )
    }
}

private val NO_FRAMES = MutableStateFlow(emptyList<CameraFrame>())
private val NO_OFFLINE = MutableStateFlow(false)

/** Decoded stills, a few at a time: the next frames of the loop are ready before they are shown. Decoded at no more than about 1280 px wide. */
private object FrameBitmaps {
    private val cache = object : LruCache<String, ImageBitmap>(5) {}

    fun peek(file: File): ImageBitmap? = cache.get(file.path)

    suspend fun get(file: File): ImageBitmap? {
        peek(file)?.let { return it }
        val b = withContext(Dispatchers.IO) {
            runCatching {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, o)
                var sample = 1
                while (o.outWidth / (sample * 2) >= 1280) sample *= 2
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
            }.getOrNull()
        }
        if (b != null) cache.put(file.path, b)
        return b
    }
}

/** One stored frame at the picture box's full width, scaled up with filtering when the source is small; [onAspect] reports its shape. */
@Composable
private fun FrameImage(file: File, onAspect: (Float) -> Unit) {
    var bmp by remember(file.path) { mutableStateOf(FrameBitmaps.peek(file)) }
    LaunchedEffect(file.path) { if (bmp == null) bmp = FrameBitmaps.get(file) }
    bmp?.let { b ->
        LaunchedEffect(b) { if (b.height > 0) onAspect(b.width.toFloat() / b.height) }
        Image(b, contentDescription = null, contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium, modifier = Modifier.fillMaxSize())
    }
}

