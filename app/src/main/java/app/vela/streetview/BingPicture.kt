package app.vela.streetview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.LruCache
import app.vela.core.data.BingAhead
import app.vela.core.data.BingCubeBlend
import app.vela.core.data.BingPlaceShot
import app.vela.core.data.BingStreetside
import app.vela.core.model.LatLng
import app.vela.ui.MemoryPressure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** A Bing Streetside picture as the one bitmap the sphere viewer textures (SPEC 10.7). */
object BingPicture {
    /** The sharp picture's width: half on a low-memory phone, as its faces are. */
    fun sharpWidth() = if (MemoryPressure.lowRam) 2048 else 4096

    /** The quick first picture is 6 tiles, the sharp one 96, or 24 on a low-memory phone. */
    suspend fun load(http: OkHttpClient, panoId: String, quick: Boolean): Bitmap? = withContext(Dispatchers.Default) {
        val level = if (quick) 0 else if (MemoryPressure.lowRam) 1 else 2
        val faces = BingStreetside.faces(http, panoId, level, ::pixels) ?: return@withContext null
        BingCubeBlend.equalize(faces) // no seams between the six exposures
        val w = if (quick) StreetViewTiles.PREVIEW_W else sharpWidth()
        val out = Bitmap.createBitmap(w, w / 2, Bitmap.Config.ARGB_8888)
        BingStreetside.toEquirect(faces, w) { y, row -> out.setPixels(row, 0, w, 0, y, w, 1) }
        out
    }

    /** A place's answer, kept so a dragged sheet does not ask again. A miss is asked again after a minute. */
    private class Shot(val picture: Bitmap?, val at: Long = SystemClock.elapsedRealtime())

    private val places = LruCache<LatLng, Shot>(48) // 156 KB a picture, 7 MB at most

    init {
        MemoryPressure.register { if (MemoryPressure.isSevere(it)) places.evictAll() }
    }

    /** The small picture above the place card, or null where Bing has none close by. */
    suspend fun place(http: OkHttpClient, at: LatLng): Bitmap? {
        places.get(at)?.let { if (it.picture != null || SystemClock.elapsedRealtime() - it.at < 60_000) return it.picture }
        val picture = withContext(Dispatchers.Default) {
            BingPlaceShot.picture(http, at, ::pixels)
                ?.let { Bitmap.createBitmap(it, BingPlaceShot.WIDTH, BingPlaceShot.HEIGHT, Bitmap.Config.ARGB_8888) }
        }
        places.put(at, Shot(picture))
        return picture
    }

    /** The large picture on an address's or a stop's page, or null where Bing has none close by. */
    suspend fun large(http: OkHttpClient, at: LatLng, w: Int, h: Int): Bitmap? = withContext(Dispatchers.Default) {
        BingPlaceShot.large(http, at, if (MemoryPressure.lowRam) 1 else 2, w, h, ::pixels)?.let { Bitmap.createBitmap(it, w, h, Bitmap.Config.ARGB_8888) }
    }

    /** The quick pictures of the way ahead, kept for the next steps. */
    fun ahead(scope: CoroutineScope, http: OkHttpClient) = BingAhead<Bitmap>(
        scope,
        list = { at, panoId -> BingStreetside.pano(http, at, panoId) },
        build = { load(http, it, quick = true) },
        copy = { it.copy(Bitmap.Config.ARGB_8888, false) },
        free = { it.recycle() },
    ).also { ahead ->
        val trim = MemoryPressure.register { if (MemoryPressure.isSevere(it)) ahead.release() }
        scope.coroutineContext[Job]?.invokeOnCompletion { trim.close() }
    }

    private fun pixels(jpeg: ByteArray): IntArray? {
        val n = BingStreetside.TILE
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val px = if (b.width == n && b.height == n) IntArray(n * n).also { b.getPixels(it, 0, n, 0, 0, n, n) } else null
        b.recycle()
        return px
    }
}
