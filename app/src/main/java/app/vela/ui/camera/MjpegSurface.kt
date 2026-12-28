package app.vela.ui.camera

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.vela.core.data.camera.CameraPicture
import app.vela.core.data.camera.MjpegReader
import app.vela.data.CameraStreamClient
import app.vela.data.StreamFailure
import app.vela.ui.AppVisibility
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import java.util.concurrent.atomic.AtomicReference

private const val MJPEG_RETRY_MS = 1_000L
/** A server that ends the stream after a picture or two is asked again this much later. */
private const val MJPEG_SHORT_RETRY_MS = 5_000L

/**
 * An endless stream of pictures (MJPEG), each shown as it arrives. It ends while the app is off screen. A stream that breaks off after it
 * gave pictures is opened again; one that never gave any is [onFailed].
 */
@Composable
internal fun MjpegSurface(url: String, onStarted: () -> Unit, onFailed: (StreamFailure) -> Unit, logId: String) {
    var frame by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(url) { mutableStateOf(false) }
    val open = remember(url) { AtomicReference<Call?>() }
    LaunchedEffect(url) {
        val host = Uri.parse(url).host.orEmpty()
        while (true) {
            AppVisibility.foreground.first { it }
            var shown = 0
            val why = withContext<StreamFailure?>(Dispatchers.IO) {
                try {
                    val call = CameraStreamClient.http.newCall(Request.Builder().url(url).header("User-Agent", CameraPicture.userAgent(url)).build())
                    open.set(call)
                    if (!isActive) return@withContext null
                    call.execute().use { r ->
                        if (!r.isSuccessful) return@withContext StreamFailure.fromStatus(host, r.code, r.header("Content-Type"), emptyList())
                        val reader = MjpegReader(r.body!!.byteStream().buffered(32 * 1024))
                        while (isActive && AppVisibility.foreground.value) {
                            val jpeg = reader.nextFrame() ?: break
                            frame = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.asImageBitmap() ?: continue
                            if (shown++ == 0) withContext(Dispatchers.Main) { onStarted() }
                        }
                    }
                    StreamFailure(StreamFailure.Kind.NOT_PLAYLIST, host)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    StreamFailure.fromException(host, e)
                }
            }
            Log.i("VelaCameras", "$logId MJPEG $shown frames, ended: ${why?.logFields()}")
            if (shown == 0 && why != null && AppVisibility.foreground.value) { failed = true; onFailed(why); return@LaunchedEffect }
            delay(if (shown > 5) MJPEG_RETRY_MS else MJPEG_SHORT_RETRY_MS)
        }
    }
    DisposableEffect(url) { onDispose { open.get()?.cancel() } } // a read that waits for the next picture ends at once
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        frame?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize()) }
        FadingNote(frame == null && !failed)
    }
}
