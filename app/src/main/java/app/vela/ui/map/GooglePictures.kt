package app.vela.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import app.vela.core.config.CalibrationStore
import app.vela.core.data.LowDataMode
import app.vela.core.data.NoGoogle
import app.vela.core.data.google.BrowserHeaders.browserXhrHeaders
import app.vela.core.data.google.GoogleRefusal
import app.vela.core.gtiles.GPictures
import app.vela.core.gtiles.GTileSource
import app.vela.core.model.MapLabel
import app.vela.core.net.GoogleUsage
import app.vela.core.net.NoSession
import app.vela.ui.AppTune
import app.vela.ui.GoogleMapDetail
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import org.maplibre.android.maps.Style

/**
 * Google's own pictures on the map ([GPictures]): the drawn landmarks and the signs of stations, each fetched once from Google's icon address and kept on the
 * phone. Until one is there its image is empty under a landmark's name (a station wears the plain badge), and the picture takes it where it stands: no
 * feature is uploaded again (a sign is not the badge's size, so MapLibre lays the tiles out once more). A picture kept on the phone is there at once. Part of "Detailed map from Google"; the dial `googlePictures` 0 turns them off.
 */
internal object GooglePictures {
    fun on(): Boolean = GoogleMapDetail.active && AppTune.on("googlePictures", true)

    private var app: Context? = null
    private var shared: OkHttpClient? = null
    fun init(context: Context, http: OkHttpClient) { app = context.applicationContext; shared = http }

    private val got = ConcurrentHashMap<String, Bitmap>()
    private val waiting = HashMap<String, MutableList<(Bitmap) -> Unit>>() // main thread
    /** Google said no to these: not asked again while the app runs. */
    private val refused = ConcurrentHashMap.newKeySet<String>()
    /** Several at once: a first view asks for a dozen, and one after the other the last came some three seconds late. */
    private val worker by lazy { Executors.newFixedThreadPool(4) }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    /** The shared client counts the request; no cookie goes with it, as with the tiles. */
    private val client by lazy { shared?.newBuilder()?.cookieJar(CookieJar.NO_COOKIES)?.callTimeout(20, TimeUnit.SECONDS)?.build() }

    private fun id(key: String, night: Boolean) = (if (night) "n:" else "d:") + key

    fun ready(key: String, night: Boolean): Bitmap? = got[id(key, night)] ?: kept(key, night)

    /** A picture the phone already has, read where it is asked for (a few kilobytes, once a run), so that nothing stands in for it first. */
    private fun kept(key: String, night: Boolean): Bitmap? {
        val context = app ?: return null
        val picture = GPictures.byKey(key) ?: return null
        val file = file(File(context.filesDir, "gpics"), GPictures.url(picture, night))
        if (file.length() == 0L) return null
        return BitmapFactory.decodeFile(file.path)?.also { got[id(key, night)] = it }
    }
    private fun file(dir: File, url: String) = File(dir, MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) } + ".png")

    /** Has the picture read, from the phone or else from Google, and tells [then] on the main thread; never told when it does not come. Main thread. */
    fun ask(key: String, night: Boolean, then: (Bitmap) -> Unit) {
        val id = id(key, night)
        val context = app ?: return
        val picture = GPictures.byKey(key) ?: return
        if (id in refused) return
        waiting[id]?.let { it += then; return }
        waiting[id] = mutableListOf(then)
        worker.execute {
            val bitmap = runCatching { load(File(context.filesDir, "gpics"), GPictures.url(picture, night), id) }.getOrNull()
            main.post {
                val told = waiting.remove(id).orEmpty()
                if (bitmap != null) { got[id] = bitmap; told.forEach { it(bitmap) } }
            }
        }
    }

    private fun load(dir: File, url: String, id: String): Bitmap? {
        val file = file(dir, url)
        if (file.length() > 0) BitmapFactory.decodeFile(file.path)?.let { return it }
        if (!GoogleMapDetail.active || NoGoogle.enabled || LowDataMode.enabled) return null
        val cal = CalibrationStore.latest
        val request = Request.Builder().url(url).browserXhrHeaders(cal.userAgent, cal.secChUa, "https://www.google.com/maps/")
            .tag(NoSession::class.java, NoSession).tag(GoogleUsage.Kind::class.java, GoogleUsage.Kind(GTileSource.USAGE)).build()
        val body = (client ?: return null).newCall(request).execute().use { r ->
            if (r.code in 400..499 || GoogleRefusal.refused(r.code, r.request.url)) refused.add(id)
            if (!r.isSuccessful) return null
            val source = r.body?.source() ?: return null
            if (source.request(MAX_BYTES + 1L)) throw IOException("picture too large")
            source.readByteArray()
        }
        val bitmap = BitmapFactory.decodeByteArray(body, 0, body.size) ?: return null
        dir.mkdirs()
        val part = File(dir, file.name + ".part")
        part.writeBytes(body)
        part.renameTo(file)
        return bitmap
    }
    private const val MAX_BYTES = 256 * 1024

    /** Image pixels to a dp: the address gives four, and Google's app draws the picture so. */
    private const val PX_PER_DP = 4f
    /** Every landmark's image is a square of this side, the drawing on the middle of its lower edge: the widest met is 44 dp, the tallest 48. */
    private const val BOX_DP = 48f
    /** A newer style may stand when a picture comes: the old one takes nothing more. */
    private fun add(style: Style, name: String, image: Bitmap) { runCatching { if (style.isFullyLoaded) style.addImage(name, image) } }

    /** The image of the landmark [l] on [style], made and added when it is not there yet; empty until the picture comes. */
    fun landmark(style: Style, l: MapLabel, dark: Boolean): String {
        val name = "vela-gpic:" + id(l.pic, dark)
        val have = ready(l.pic, dark)
        if (style.getImage(name) == null) add(style, name, box(have, BOX_DP))
        if (have == null) ask(l.pic, dark) { picture -> add(style, name, box(picture, BOX_DP)) }
        return name
    }

    /**
     * The name of the station [l]'s sign, whose image at step i of [StationBadges.image] is "name@i": Google's picture once it is there,
     * the plain badge ([standIn] of the step) until then.
     */
    fun sign(style: Style, l: MapLabel, dark: Boolean, standIn: (Int) -> String): String {
        val have = ready(l.pic, dark)
        val name = "vela-gsign:" + id(l.pic, dark)
        for (i in 0..3) {
            if (style.getImage("$name@$i") != null) continue
            val image = if (have != null) box(have, StationBadges.signDp(i))
            else style.getImage(standIn(i))?.let { first -> first.copy(Bitmap.Config.ARGB_8888, false).also { it.density = first.density } }
            if (image != null) add(style, "$name@$i", image)
        }
        if (have == null) ask(l.pic, dark) { picture -> for (i in 0..3) add(style, "$name@$i", box(picture, StationBadges.signDp(i))) }
        return name
    }

    /** The picture brings its own outline (its first layer), so nothing is drawn round it. */
    private fun box(picture: Bitmap?, dp: Float): Bitmap {
        val side = (dp * PX_PER_DP).toInt()
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        out.density = (160 * PX_PER_DP).toInt()
        if (picture != null) {
            val fit = minOf(1f, side.toFloat() / picture.width, side.toFloat() / picture.height)
            val w = picture.width * fit
            Canvas(out).drawBitmap(picture, null, RectF((side - w) / 2f, side - picture.height * fit, (side + w) / 2f, side.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return out
    }
}
