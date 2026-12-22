package app.vela.streetview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.vela.core.data.BingStreetside
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** A Bing Streetside picture as the one bitmap the sphere viewer textures (SPEC 10.7). */
object BingPicture {
    /** The quick first picture is 6 tiles, the sharp one 96. */
    suspend fun load(http: OkHttpClient, panoId: String, quick: Boolean): Bitmap? = withContext(Dispatchers.Default) {
        val faces = BingStreetside.faces(http, panoId, if (quick) 0 else 2, ::pixels) ?: return@withContext null
        val w = if (quick) StreetViewTiles.PREVIEW_W else 4096
        val out = Bitmap.createBitmap(w, w / 2, Bitmap.Config.ARGB_8888)
        BingStreetside.toEquirect(faces, w) { y, row -> out.setPixels(row, 0, w, 0, y, w, 1) }
        out
    }

    private fun pixels(jpeg: ByteArray): IntArray? {
        val n = BingStreetside.TILE
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val px = if (b.width == n && b.height == n) IntArray(n * n).also { b.getPixels(it, 0, n, 0, 0, n, n) } else null
        b.recycle()
        return px
    }
}
