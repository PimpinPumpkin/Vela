package app.vela.ui.camera

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.vela.R
import app.vela.core.data.LowDataMode
import app.vela.core.data.camera.CameraAgency
import app.vela.core.data.camera.CameraEmbed
import app.vela.core.data.camera.TrafficCamera
import app.vela.data.CameraEmbedResolver
import app.vela.data.CameraStreamHealth
import app.vela.ui.AppVisibility
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.map.TrafficCamerasShown
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** The label of a page camera's category; a category with no label of its own reads "Webcam". */
internal fun pageCategoryLabelRes(category: String): Int = when (category) {
    "city_street" -> R.string.camera_page_cat_city_street
    "beach_nature" -> R.string.camera_page_cat_beach_nature
    "airport" -> R.string.camera_page_cat_airport
    "rail" -> R.string.camera_page_cat_rail
    else -> R.string.camera_page_cat_other
}

/**
 * The sheet of a camera whose address is a web page with a live view (kind `p`, or `y`), played inside the sheet like every other
 * camera. The page's stream answer names a YouTube broadcast and the public player request returns its HLS manifest
 * ([CameraEmbedResolver]); [VideoSurface] plays it muted, with the rules of the other cameras. Under Low data nothing loads until
 * "Load anyway". When no manifest comes (an ended broadcast, a retired client version, a failed player) the video's own embedded web
 * player plays in the same box, muted; when even the video is unknown the page itself loads there. With "Use Vela without Google" on
 * nothing is asked of YouTube, and the sheet offers the page.
 */
@Composable
internal fun CameraPageSheet(cam: TrafficCamera, onSettled: (Float) -> Unit) {
    val ctx = LocalContext.current
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val dim = SheetPalette.dim(dark)
    val pinned = PinnedCameras.has(cam)
    val lowData = LowDataMode.enabled
    var loadAnyway by remember(cam.url) { mutableStateOf(false) }
    val regionCc = regionCcFor(cam.url)
    val blocked = (lowData && !loadAnyway) || regionCc != null
    val logId = "${cam.source} id=${cam.index}"

    var outcome by remember(cam.url) { mutableStateOf<CameraEmbedResolver.Outcome?>(null) }
    var playing by remember(cam.url) { mutableStateOf(false) }
    var webShown by remember(cam.url) { mutableStateOf(false) }
    var playerFailed by remember(cam.url) { mutableStateOf(false) }
    var webFailed by remember(cam.url) { mutableStateOf(false) }
    LaunchedEffect(cam.url, blocked) {
        if (blocked || outcome != null) return@LaunchedEffect
        AppVisibility.foreground.first { it }
        val o = CameraEmbedResolver.resolve(cam)
        android.util.Log.i("VelaCameras", "$logId page via ${if (o.hls != null) "hls" else if (o.videoId != null) "web embed" else "page"} (${o.note})")
        outcome = o
    }
    val o = outcome
    val viaHls = o?.hls != null && !playerFailed
    val state = when {
        blocked -> null
        playing -> R.string.camera_embed_live
        webShown -> R.string.camera_embed_web
        o?.signIn == true || o?.noGoogle == true -> null // the box already says why
        webFailed -> R.string.camera_embed_failed
        else -> R.string.camera_embed_loading
    }

    val subtitle = CameraAgency.name(cam.url, cam.source) + " \u00b7 " + stringResource(R.string.camera_page_subtitle, stringResource(pageCategoryLabelRes(cam.category)))
    CameraSheetFrame(dark, cam.name.ifBlank { stringResource(R.string.traffic_camera) }, subtitle, onSettled, onClosed = { TrafficCamerasShown.opened.value = null }) {
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            when {
                lowData && !loadAnyway && regionCc == null -> CameraNote(stringResource(R.string.camera_low_data))
                regionCc != null -> RegionNote(regionCc)
                o == null -> Unit // the note is drawn after this block, so it fades out when the player arrives
                o.signIn -> CameraNote(stringResource(R.string.camera_embed_network))
                o.noGoogle -> CameraNote(stringResource(R.string.camera_embed_no_google))
                viaHls -> VideoSurface(
                    o.hls!!, logId = logId,
                    onStarted = { playing = true; CameraStreamHealth.markPlaying(cam.url) },
                    onFailed = { playerFailed = true },
                )
                else -> EmbeddedPlayer(
                    html = o.videoId?.let { CameraEmbed.embedHtml(it) }, pageUrl = cam.url, logId = logId,
                    onStarted = { webShown = true }, onFailed = { webFailed = true },
                )
            }
            FadingNote(regionCc == null && !(lowData && !loadAnyway) && o == null)
        }
        if (state != null) {
            Text(stringResource(state), fontSize = 13.sp, color = dim, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
        }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = { PinnedCameras.toggle(ctx, cam) },
                modifier = Modifier.dpadHighlight(CircleShape),
            ) { Text(stringResource(if (pinned) R.string.camera_unpin else R.string.camera_pin), maxLines = 1, fontSize = 14.sp) }
            if (lowData && !loadAnyway && regionCc == null) {
                FilledTonalButton(onClick = { loadAnyway = true }, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Text(stringResource(R.string.camera_page_load_anyway), maxLines = 1, fontSize = 14.sp)
                }
            }
            SourcePageButton(cam)
        }
        OtherPinned(cam, ink, dim)
    }
}

private const val EMBED_START_TIMEOUT_MS = 20_000L

/**
 * The fallback player: a WebView sized to the 16:9 box that shows only the video's embed page (muted, autoplaying, no
 * controls), or the directory page when no video id is known. It lives exactly as long as the sheet: stopped and
 * destroyed on dispose, paused while the app is off screen. A page that has not finished loading after 20 s reads as failed.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun EmbeddedPlayer(html: String?, pageUrl: String, logId: String, onStarted: () -> Unit, onFailed: () -> Unit) {
    val ctx = LocalContext.current
    val web = remember(html, pageUrl) { runCatching { WebView(ctx) }.getOrNull() }
    if (web == null) { LaunchedEffect(Unit) { onFailed() }; return }
    val t0 = remember(web) { android.os.SystemClock.elapsedRealtime() }
    var finished by remember(web) { mutableStateOf(false) }
    DisposableEffect(web) {
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.setSupportMultipleWindows(false)
        s.userAgentString = WebSettings.getDefaultUserAgent(ctx).replace("; wv", "").replace(" Version/4.0", "")
        web.setBackgroundColor(android.graphics.Color.BLACK)
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.isForMainFrame && html != null
            override fun onPageFinished(view: WebView, url: String?) {
                if (finished) return
                finished = true
                android.util.Log.i("VelaCameras", "$logId web player loaded after ${android.os.SystemClock.elapsedRealtime() - t0} ms")
                onStarted()
            }
        }
        if (html != null) web.loadDataWithBaseURL("https://worldwatcher.live/", html, "text/html", "utf-8", null) else web.loadUrl(pageUrl)
        onDispose { runCatching { web.stopLoading(); web.loadUrl("about:blank"); web.onPause(); (web.parent as? ViewGroup)?.removeView(web); web.destroy() } }
    }
    LaunchedEffect(web) {
        delay(EMBED_START_TIMEOUT_MS)
        if (!finished) onFailed()
    }
    LaunchedEffect(web) {
        AppVisibility.foreground.collect { fg -> runCatching { if (fg) web.onResume() else web.onPause() } }
    }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { web.apply { layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) } })
}
