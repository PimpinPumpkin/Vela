package app.vela.streetview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import app.vela.core.data.BingStreetside
import app.vela.core.model.LatLng
import app.vela.core.model.StreetViewPano
import app.vela.core.model.StreetViewTime
import app.vela.core.source.StreetShot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.YearMonth

/** The pictures of a [StreetShot], put together to the whole sphere the viewer draws. A piece that does not come means no picture, never one with a hole. */
internal class LocalStreetPictures(private val http: OkHttpClient, private val scope: CoroutineScope) {
    private val gate = Semaphore(6)
    private val shots = LinkedHashMap<String, StreetShot>()

    /** The picture [newerThan] has fetched already, handed out once. */
    private class Held(val panoId: String, val quick: Boolean, val picture: Bitmap)
    @Volatile private var held: Held? = null

    /** The panorama around [at], or the one a walk link names; null where none of the sites has one. */
    suspend fun pano(at: LatLng, id: String? = null): StreetViewPano? = find?.invoke(at, id?.takeIf(StreetShot::isLocal))?.let { s ->
        synchronized(shots) { shots[s.pano.panoId] = s; while (shots.size > KEPT) shots.remove(shots.keys.first()) }
        s.pano
    }

    /**
     * The panorama that opens instead of Google's old one ([StreetShot.goesFirst]), with Google's dates behind its own, or null. Google's
     * picture waits for the site's word [NEWER_MS] at most, and only when it is old enough to lose.
     */
    suspend fun newerThan(google: StreetViewPano, at: LatLng): StreetViewPano? {
        val now = YearMonth.now()
        if (!StreetShot.isOld(google, now.year * 12 + now.monthValue - 1)) return null
        // The question goes on after the wait, so its answer is kept for the next opening.
        val asked = scope.async { runCatching { pano(at) }.getOrNull() }
        val own = withTimeoutOrNull(NEWER_MS) { asked.await() }?.takeIf { StreetShot.goesFirst(it, google, at) } ?: return null
        // Its picture has to be there: Google's old one is better than none.
        val quick = synchronized(shots) { shots[own.panoId] }?.strip != null
        held = picture(own.panoId, quick)?.let { Held(own.panoId, quick, it) } ?: return null
        val dates = google.history.ifEmpty { listOf(StreetViewTime(google.panoId, google.captureYear!!, google.captureMonth!!)) }
        return own.copy(history = listOf(StreetViewTime(own.panoId, own.captureYear!!, own.captureMonth!!)) + dates)
    }

    /** The picture of a panorama [pano] gave: a small one at once where the site has it ([quick]), else the whole one. */
    suspend fun picture(panoId: String, quick: Boolean): Bitmap? {
        held?.takeIf { it.panoId == panoId && it.quick == quick }?.let { held = null; return it.picture }
        return synchronized(shots) { shots[panoId] }?.let { if (quick) small(it) else full(it) }
    }

    /** The quick small one, where the site has one. */
    private suspend fun small(s: StreetShot): Bitmap? = s.strip?.let { fetch(it, s.referer) }?.let { cube(it, 1024) }

    private suspend fun full(s: StreetShot): Bitmap? {
        if (s.strip != null) return sheet(s, 6 * StreetShot.FACE, StreetShot.FACE)?.let { cube(it, s.width) }
        return sheet(s, s.width, s.width / 2)
    }

    private suspend fun sheet(s: StreetShot, w: Int, h: Int): Bitmap? = coroutineScope {
        val parts = s.tiles.map { t -> async { fetch(t.url, s.referer) } }.awaitAll()
        if (parts.any { it == null }) return@coroutineScope null
        withContext(Dispatchers.Default) {
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            s.tiles.forEachIndexed { i, t ->
                val p = parts[i]!!
                canvas.drawBitmap(p, null, if (t.whole) Rect(0, 0, w, h) else Rect(t.x, t.y, t.x + p.width, t.y + p.height), null)
                p.recycle()
            }
            out
        }
    }

    /** Six faces side by side (left, front, right, back, down, up) to a sphere [width] wide with the front in its middle. */
    private suspend fun cube(strip: Bitmap, width: Int): Bitmap? = withContext(Dispatchers.Default) {
        val n = strip.height
        if (strip.width != 6 * n) return@withContext null
        val f = List(6) { i -> IntArray(n * n).also { strip.getPixels(it, 0, n, i * n, 0, n, n) } }
        strip.recycle()
        val out = Bitmap.createBitmap(width, width / 2, Bitmap.Config.ARGB_8888)
        BingStreetside.toEquirect(listOf(f[1], f[2], f[3], f[0], f[5], f[4]), width) { y, row -> out.setPixels(row, 0, width, 0, y, width, 1) }
        out
    }

    private suspend fun fetch(url: String, referer: String): Bitmap? = gate.withPermit {
        withContext(Dispatchers.IO) {
            runCatching {
                val b = Request.Builder().url(url).apply { if (referer.isNotEmpty()) header("Referer", referer) }
                http.newCall(b.build()).execute().use { r ->
                    val src = r.body?.source()?.takeIf { r.isSuccessful } ?: return@runCatching null
                    if (src.request(MAX_BYTES + 1)) null else src.readByteArray()
                }?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }.getOrNull()
        }
    }

    companion object {
        private const val KEPT = 24
        private const val MAX_BYTES = 6L * 1024 * 1024
        /** Two questions from another continent on fresh connections take over two seconds. */
        private const val NEWER_MS = 3_500L

        /** Set by [app.vela.data.OtherSites]: the panorama of a local site around a point, or the one a walk link names. */
        @Volatile var find: (suspend (LatLng, String?) -> StreetShot?)? = null
    }
}
