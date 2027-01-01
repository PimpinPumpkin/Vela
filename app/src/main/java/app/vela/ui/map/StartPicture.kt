package app.vela.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.vela.core.data.LowRamMode
import app.vela.ui.AppTune
import app.vela.ui.Start
import app.vela.ui.StartCamera
import app.vela.ui.StartView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.math.abs

// Cache only the bare map, with a matching camera, size and theme. See SPEC 10.2.
internal object StartPicture {
    class Shot(val image: ImageBitmap, val view: StartCamera, val key: String)

    // One launch, one consumer. A late decode must not pin the bitmap after the layer goes away.
    val pending = AtomicReference<State<Shot?>?>()
    @Volatile var generation = 0
        private set

    @Volatile var nextStart: ((StartCamera) -> Start?)? = null

    fun on() = AppTune.on("startPicture", true) && !LowRamMode.enabled

    private fun image(c: Context) = File(c.cacheDir, "start-map.jpg")
    private fun about(c: Context) = File(c.cacheDir, "start-map.txt")

    fun load(context: Context) {
        if (!on()) { pending.set(null); return }
        val app = context.applicationContext
        val start = generation
        val shot = mutableStateOf<Shot?>(null)
        pending.set(shot)
        thread(name = "start-picture") {
            val t0 = SystemClock.elapsedRealtime()
            shot.value = runCatching { read(app, start) }
                .onFailure { Log.w(TAG, "not read: ${it.javaClass.simpleName}") }.getOrNull()
            if (shot.value == null) pending.compareAndSet(shot, null)
            else Log.d(TAG, "read in ${SystemClock.elapsedRealtime() - t0} ms")
        }
    }

    // Only worker threads touch these files. Read the matching JPEG and metadata together.
    @Synchronized private fun read(app: Context, start: Int): Shot? {
        if (generation != start) return null
        val (view, key) = about(app).takeIf { it.exists() }?.readText()?.split('\n', limit = 2)?.takeIf { it.size == 2 } ?: return null
        val at = StartCamera.parse(view) ?: return null
        return Shot(decode(image(app))?.asImageBitmap() ?: return null, at, key)
    }

    private fun decode(file: File): Bitmap? =
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(file))
        } else android.graphics.BitmapFactory.decodeFile(file.path)

    @Synchronized fun save(context: Context, bitmap: Bitmap, view: StartCamera, key: String, start: Int) {
        if (generation != start) return
        val part = File(context.cacheDir, "start-map.part")
        // Publish metadata last. A partial write must never display with the old view.
        about(context).delete()
        part.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
        check(part.renameTo(image(context)))
        app.vela.core.util.AtomicFiles.writeText(about(context), view.encode() + "\n" + key)
    }

    @Synchronized fun forget(c: Context) {
        generation++
        pending.set(null)
        File(c.cacheDir, "start-map.part").delete()
        about(c).delete()
        image(c).delete()
    }

    const val TAG = "VelaStart"
}

internal fun opensOn(next: Start?, view: StartCamera, widthDp: Float, heightDp: Float): Boolean {
    val center = next?.center ?: return false
    if (next.drive) return false
    val (dx, dy) = pictureShift(view, StartCamera(center, next.zoom ?: StartView.HOME_ZOOM)) ?: return false
    return abs(dx) <= widthDp * MAX_SHIFT && abs(dy) <= heightDp * MAX_SHIFT
}

internal fun pictureShift(from: StartCamera, to: StartCamera): Pair<Float, Float>? {
    if (abs(from.zoom - to.zoom) > SAME_ZOOM) return null
    val world = 512.0 * Math.pow(2.0, to.zoom)
    var dLng = from.center.lng - to.center.lng
    if (dLng > 180) dLng -= 360 else if (dLng < -180) dLng += 360
    fun y(lat: Double) = Math.toRadians(lat.coerceIn(-85.05, 85.05)).let { Math.log(Math.tan(Math.PI / 4 + it / 2)) / (2 * Math.PI) }
    return (dLng / 360 * world).toFloat() to ((y(to.center.lat) - y(from.center.lat)) * world).toFloat()
}

@Composable
internal fun BoxScope.StartPictureLayer(mapView: MapView, map: MapLibreMap?, open: StartCamera?, look: String, plain: Boolean) {
    val mapNow by rememberUpdatedState(map)
    val plainNow by rememberUpdatedState(plain)
    val lookNow by rememberUpdatedState(look)
    val settled = remember(mapView) { SettledClock(mapView) }
    var pending by remember {
        mutableStateOf(StartPicture.pending.getAndSet(null)?.takeIf { plain && open != null && StartPicture.on() })
    }
    val loading = pending
    if (loading != null && open != null) {
        val shot by loading
        val density = mapView.resources.displayMetrics.density
        var shift by remember { mutableStateOf<Offset?>(null) }
        var fade by remember { mutableFloatStateOf(1f) }
        fun place(live: StartCamera): Boolean {
            val s = shot ?: return true // not read yet
            val d = pictureShift(s.view, live)?.takeIf { (x, y) ->
                s.key == lookNow && abs(x) * density < s.image.width * MAX_SHIFT && abs(y) * density < s.image.height * MAX_SHIFT
            }
            shift = d?.let { Offset(Math.round(it.first * density).toFloat(), Math.round(it.second * density).toFloat()) }
            return d != null
        }
        remember(shot) { place(open) }
        LaunchedEffect(Unit) {
            val t0 = SystemClock.uptimeMillis()
            var why = "drawn"
            while (true) {
                withFrameNanos { }
                val waited = SystemClock.uptimeMillis() - t0
                if (!plainNow) { why = "something opened"; break }
                val current = mapNow
                if (shot != null && current != null && liveView(current)?.let(::place) != true) {
                    why = "another view"
                    break
                }
                if (settled.forMs() >= SETTLED_MS) break
                if (waited > GIVE_UP_MS) { why = "waited long enough"; break }
            }
            if (shot != null && shift != null) Log.d(StartPicture.TAG, "gone after ${SystemClock.uptimeMillis() - t0} ms: $why")
            if (shift != null && why != "another view" && why != "something opened") {
                val from = SystemClock.uptimeMillis()
                while (fade > 0f) { withFrameNanos { }; fade = 1f - (SystemClock.uptimeMillis() - from) / FADE_MS }
            }
            pending = null
        }
        Canvas(Modifier.matchParentSize()) {
            val s = shot ?: return@Canvas
            val at = shift ?: return@Canvas
            if (s.image.width != size.width.toInt() || s.image.height != size.height.toInt()) return@Canvas
            drawImage(s.image, at, alpha = fade.coerceIn(0f, 1f))
        }
    }
    var taken by remember { mutableStateOf<Pair<StartCamera, String>?>(null) }
    suspend fun take(): Boolean {
        val m = mapNow ?: return false
        val key = lookNow
        if (!StartPicture.on() || !plainNow || app.vela.ui.PipMode.active.value) return false
        val view = liveView(m) ?: return false
        val metrics = mapView.resources.displayMetrics
        if (!opensOn(StartPicture.nextStart?.invoke(view), view, mapView.width / metrics.density, mapView.height / metrics.density)) return false
        val previous = taken
        if (previous != null && previous.second == key) {
            pictureShift(previous.first, view)?.let { (dx, dy) -> if (abs(dx) + abs(dy) < 8f) return true }
        }
        val surface = mapView.renderView as? SurfaceView ?: return false
        val start = StartPicture.generation
        val bitmap = copy(surface) ?: return false
        if (mapView.isDestroyed || liveView(m) != view || lookNow != key || !plainNow) {
            bitmap.recycle()
            return false
        }
        taken = view to key
        val app = mapView.context.applicationContext
        // Outlives the screen: the app may be on its way out.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { StartPicture.save(app, bitmap, view, key, start) }
                .onFailure { Log.w(StartPicture.TAG, "not kept: ${it.javaClass.simpleName}") }
            bitmap.recycle()
        }
        return true
    }
    LaunchedEffect(mapView) {
        do delay(1_000) while (settled.forMs() < STILL_MS || !take())
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        if (settled.forMs() >= SETTLED_MS) CoroutineScope(Dispatchers.Main.immediate).launch { take() }
    }
}

// Only an idle after a fully drawn frame counts. Label fades can outlast the last tile.
private class SettledClock(mapView: MapView) {
    private var since = 0L

    init {
        mapView.addOnDidFinishRenderingFrameListener { fully, _, _ -> if (!fully) since = 0L }
        mapView.addOnDidBecomeIdleListener { if (since == 0L) since = SystemClock.uptimeMillis() }
    }

    fun forMs(): Long = if (since == 0L) -1L else SystemClock.uptimeMillis() - since
}

private fun liveView(map: MapLibreMap): StartCamera? {
    val cam = map.cameraPosition
    if (cam.tilt > 0.5 || abs((cam.bearing + 180).mod(360.0) - 180) > 0.1) return null
    val c = runCatching { map.projection.fromScreenLocation(PointF(map.width / 2f, map.height / 2f)) }.getOrNull() ?: return null
    return StartCamera.of(c.latitude, c.longitude, cam.zoom)
}

private suspend fun copy(surface: SurfaceView): Bitmap? {
    if (surface.width <= 0 || surface.height <= 0 || !surface.holder.surface.isValid) return null
    val out = Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
    return suspendCancellableCoroutine { done ->
        runCatching {
            PixelCopy.request(surface, out, { done.resume(if (it == PixelCopy.SUCCESS) out else null) }, android.os.Handler(android.os.Looper.getMainLooper()))
        }.onFailure { done.resume(null) }
    }
}

private const val SAME_ZOOM = 0.01
private const val MAX_SHIFT = 0.35f
private const val SETTLED_MS = 150L
private const val STILL_MS = 3_000L
private const val GIVE_UP_MS = 6_000L
private const val FADE_MS = 160f
