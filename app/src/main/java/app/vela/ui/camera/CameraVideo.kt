package app.vela.ui.camera

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import app.vela.R
import app.vela.core.data.camera.CameraPicture
import app.vela.data.AskAgain
import app.vela.data.CameraPlayers
import app.vela.data.CameraStreamClient
import app.vela.data.CameraStreamProxy
import app.vela.data.StreamFailure
import app.vela.ui.AppVisibility
import app.vela.ui.MemoryPressure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private const val VIDEO_PREPARE_TIMEOUT_MS = 20_000L
private const val VIDEO_STALL_TIMEOUT_MS = 15_000L
/** Some builds of Android's player never say when the first frame is drawn: a prepared stream counts as playing after this long. */
private const val FIRST_FRAME_GRACE_MS = 2_500L

/** A white sentence on the black picture box. */
@Composable
internal fun CameraNote(text: String) {
    Text(text, color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))
}

/** "Loading camera…", there at once and gone with a fade. */
@Composable
internal fun FadingNote(shown: Boolean) {
    AnimatedVisibility(shown, enter = EnterTransition.None, exit = fadeOut()) { CameraNote(stringResource(R.string.camera_loading)) }
}

/**
 * One camera's live video, muted, on a TextureView: ExoPlayer first, Android's own player for a stream it cannot read ([CameraPlayers]),
 * both through a [CameraStreamProxy] of their own. Several can stand on screen at once; nothing here is shared. It is paused off
 * screen and let go when it leaves the screen or memory runs short. [onFailed] gets the reason; [logId] names the camera in the log. With
 * [ask] (a `jsonurl` camera) [url] answers with the stream's address, which is asked for again after a player error ([AskAgain]). An
 * endless stream of pictures ([mjpeg]) needs no player ([MjpegSurface]).
 */
@Composable
internal fun VideoSurface(
    url: String, onStarted: () -> Unit, onFailed: (StreamFailure) -> Unit, loop: Boolean = false, logId: String = "", ask: Boolean = false, mjpeg: Boolean = false,
) {
    if (mjpeg) { MjpegSurface(url, onStarted, onFailed, logId); return }
    var attempt by remember(url) { mutableStateOf(0) }
    val again = remember(url) { AskAgain() }
    // produceState keeps its value when its key changes, so without this a second camera would get the first one's closed address.
    key(url, attempt) {
        VideoSurfaceFor(
            url, ask,
            onStarted = { again.started(android.os.SystemClock.elapsedRealtime()); onStarted() },
            onFailed = { f -> if (ask && f.exception != "MemoryTrim" && again.ask(android.os.SystemClock.elapsedRealtime())) attempt++ else onFailed(f) },
            loop, logId,
        )
    }
}

@Composable
private fun VideoSurfaceFor(url: String, ask: Boolean, onStarted: () -> Unit, onFailed: (StreamFailure) -> Unit, loop: Boolean, logId: String) {
    val ctx = LocalContext.current
    var started by remember(url) { mutableStateOf(false) }
    var failed by remember(url) { mutableStateOf(false) }
    var surface by remember(url) { mutableStateOf<SurfaceTexture?>(null) }
    val player = remember(url) { arrayOfNulls<MediaPlayer>(1) }
    val exo = remember(url) { arrayOfNulls<ExoPlayer>(1) }
    var software by remember(url) { mutableStateOf(false) }
    var decoder by remember(url) { mutableStateOf("") }
    var engine by remember(url) { mutableStateOf(CameraPlayers.firstEngine(runCatching { Uri.parse(url).host }.getOrNull() ?: "?")) }
    val proxyRef = remember(url) { arrayOfNulls<CameraStreamProxy>(1) }
    val handler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val t0 = remember(url) { android.os.SystemClock.elapsedRealtime() }
    val host = remember(url) { runCatching { Uri.parse(url).host }.getOrNull() ?: "?" }

    fun release() {
        runCatching { player[0]?.release() }; player[0] = null
        runCatching { exo[0]?.release() }; exo[0] = null
        handler.removeCallbacksAndMessages(null)
    }
    fun fail(reason: StreamFailure?, detail: String = "") {
        if (failed) return
        val p = proxyRef[0]
        val f = p?.failure ?: reason ?: StreamFailure(if ((p?.bytesServed?.get() ?: 0L) > 0) StreamFailure.Kind.PLAYER else StreamFailure.Kind.TIMEOUT, host, exception = "NoFirstFrame")
        failed = true
        android.util.Log.i("VelaCameras", "$logId FAILED after ${android.os.SystemClock.elapsedRealtime() - t0} ms ${f.logFields()} entry=${p?.entryInfo ?: "-"} bytes=${p?.bytesServed?.get() ?: 0}$detail")
        release(); p?.close(); proxyRef[0] = null
        onFailed(f)
    }
    fun begin() {
        if (started || failed) return
        started = true
        android.util.Log.i("VelaCameras", "$logId PLAYING after ${android.os.SystemClock.elapsedRealtime() - t0} ms entry=${proxyRef[0]?.entryInfo ?: "-"}" + (if (exo[0] != null) " decoder=${decoder.ifEmpty { "?" }} ${if (CameraPlayers.isSoftwareDecoder(decoder)) "software" else "hardware"}" else " player=platform"))
        onStarted()
    }

    DisposableEffect(url) {
        val mem = MemoryPressure.register { level -> if (MemoryPressure.isSevere(level)) handler.post { fail(StreamFailure(StreamFailure.Kind.PLAYER, host, exception = "MemoryTrim")) } }
        onDispose { mem.close(); release(); proxyRef[0]?.close(); proxyRef[0] = null }
    }
    val playUrl by produceState<String?>(null, url) {
        value = withContext(Dispatchers.IO) {
            val stream = (if (ask) CameraPicture.stream(CameraStreamClient.http, url) else url) ?: return@withContext null
            runCatching {
                val p = CameraStreamProxy(CameraStreamClient.http)
                if (!currentCoroutineContext().isActive) { p.close(); return@runCatching null }
                proxyRef[0] = p
                p.playUrl(CameraStreamClient.playable(stream))
            }.getOrNull()
        }
        if (value == null && !failed) fail(StreamFailure(StreamFailure.Kind.CONNECT, host, exception = if (ask) "NoStreamAddress" else "ProxyStart"))
    }
    LaunchedEffect(url) {
        delay(VIDEO_PREPARE_TIMEOUT_MS)
        if (!started) fail(null)
    }
    LaunchedEffect(url) {
        // Park the stream while the app is off screen; resume it on return.
        AppVisibility.foreground.collect { fg -> runCatching { if (fg) { if (started) { player[0]?.start(); exo[0]?.play() } } else { player[0]?.pause(); exo[0]?.pause() } } }
    }
    LaunchedEffect(playUrl, surface, engine, software) {
        val st = surface ?: return@LaunchedEffect
        val pu = playUrl ?: return@LaunchedEffect
        if (failed || player[0] != null || exo[0] != null) return@LaunchedEffect
        if (engine == CameraPlayers.Engine.EXO) {
            runCatching {
                val ex = CameraPlayers.createExo(ctx, software)
                exo[0] = ex
                ex.setVideoSurface(Surface(st))
                ex.volume = 0f
                ex.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                val stall = Runnable { fail(StreamFailure(StreamFailure.Kind.TIMEOUT, host, exception = "Stalled")) }
                ex.addAnalyticsListener(object : AnalyticsListener {
                    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { decoder = decoderName }
                })
                ex.addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() { handler.removeCallbacks(stall); begin() }
                    override fun onPlayerError(e: PlaybackException) {
                        // The hardware decoder refused this instance (many streams at once): one try on the CPU decoders before giving up.
                        if (!software && CameraPlayers.isDecoderError(e.errorCode)) {
                            android.util.Log.i("VelaCameras", "$logId decoder ${decoder.ifEmpty { "?" }} refused (${e.errorCodeName}) after ${android.os.SystemClock.elapsedRealtime() - t0} ms: retrying on a software decoder")
                            handler.post { runCatching { exo[0]?.release() }; exo[0] = null; software = true }
                            return
                        }
                        if (!started && CameraPlayers.retryOnPlatform(engine, proxyRef[0]?.failure)) {
                            android.util.Log.i("VelaCameras", "$logId ExoPlayer error ${e.errorCodeName} after ${android.os.SystemClock.elapsedRealtime() - t0} ms: retrying on the platform player")
                            CameraPlayers.rememberPlatformHost(host)
                            handler.post { runCatching { exo[0]?.release() }; exo[0] = null; engine = CameraPlayers.Engine.PLATFORM }
                            return
                        }
                        fail(StreamFailure(StreamFailure.Kind.PLAYER, host, exception = "Exo"), " exo=${e.errorCodeName} cause=${generateSequence<Throwable>(e) { it.cause }.last().let { it.javaClass.simpleName + ":" + (it.message ?: "").take(60) }}") }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_BUFFERING && started) handler.postDelayed(stall, VIDEO_STALL_TIMEOUT_MS) else handler.removeCallbacks(stall)
                    }
                })
                ex.setMediaItem(MediaItem.fromUri(pu))
                ex.playWhenReady = true
                ex.prepare()
            }.onFailure { fail(StreamFailure(StreamFailure.Kind.PLAYER, host, exception = it.javaClass.simpleName)) }
            return@LaunchedEffect
        }
        val mp = MediaPlayer()
        player[0] = mp
        runCatching {
            mp.setSurface(Surface(st))
            mp.setVolume(0f, 0f)
            mp.isLooping = loop
            mp.setDataSource(pu)
            mp.setOnPreparedListener { it.start(); handler.postDelayed({ begin() }, FIRST_FRAME_GRACE_MS) }
            mp.setOnErrorListener { _, what, extra -> fail(StreamFailure(StreamFailure.Kind.PLAYER, host, exception = "MediaPlayer"), " player=$what/$extra"); true }
            // A stream that starts and then stalls must not leave a frozen picture: give up after a while.
            val stall = Runnable { fail(StreamFailure(StreamFailure.Kind.TIMEOUT, host, exception = "Stalled")) }
            mp.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) begin()
                else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) handler.postDelayed(stall, VIDEO_STALL_TIMEOUT_MS)
                else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) handler.removeCallbacks(stall)
                false
            }
            mp.prepareAsync()
        }.onFailure { fail(StreamFailure(StreamFailure.Kind.PLAYER, host, exception = it.javaClass.simpleName)) }
    }
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentAlignment = Alignment.Center) {
        // One TextureView per camera: a reused view never says again that its surface is ready.
        key(url) { AndroidView(
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            factory = { c ->
                TextureView(c).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { surface = st }
                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            surface = null
                            runCatching { player[0]?.release() }; player[0] = null
                            runCatching { exo[0]?.release() }; exo[0] = null
                            return true
                        }
                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                    }
                }
            },
        ) }
        // The note fades out over the first frame.
        FadingNote(!started && !failed)
    }
}
