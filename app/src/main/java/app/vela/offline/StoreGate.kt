package app.vela.offline

import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import app.vela.core.config.VelaLinks
import app.vela.ui.map.StreetsFirst
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import org.maplibre.android.maps.MapView
import org.maplibre.android.tile.TileOperation
import java.io.IOException
import java.util.concurrent.Semaphore

/**
 * The first streets of a start go to MapLibre's store (`mbgl-offline.db`) alone. One thread of MapLibre does all the store's work
 * in the order asked, and every answer from the network is written there, with a forced write to the disk. So what else the map
 * asks the network for waits until the street tiles of the first view are read, [HOLD_MS] after the app's start at the latest.
 */
internal object StoreGate : Interceptor {
    private const val HOLD_MS = 3_000L
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var seen = false
    /** Each one waiting holds one of MapLibre's 20 places: some stay free for a street tile that is not on the phone. */
    private val places = Semaphore(12)

    /** What the streets themselves need (their tiles, the list that names them, letters and signs), and what never reaches the network. */
    internal fun forStreets(url: HttpUrl, fontsBase: String): Boolean = when {
        url.host == "tiles.openfreemap.org" -> !url.encodedPath.startsWith("/natural_earth/")
        url.host.endsWith(".invalid") -> true // answered from a file on the phone (the car's tiles)
        else -> url.toString().startsWith("$fontsBase/")
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        if (!seen && !forStreets(req.url, VelaLinks.mapFonts()) && places.tryAcquire()) {
            try {
                while (!seen && SystemClock.uptimeMillis() - Process.getStartUptimeMillis() < HOLD_MS) {
                    if (chain.call().isCanceled()) throw IOException("Canceled")
                    Thread.sleep(40)
                }
            } finally {
                places.release()
            }
        }
        return chain.proceed(req)
    }

    /** Tells when the street tiles of the first view are all read, on whatever thread MapLibre says so. */
    internal class Tiles(private val source: String = "openmaptiles") {
        private val open = HashSet<String>()
        private var read = 0

        /** True when nothing of the view is missing any more. */
        @Synchronized fun step(op: TileOperation, key: String, from: String?): Boolean {
            if (from != source) return false
            when (op) {
                TileOperation.RequestedFromCache, TileOperation.RequestedFromNetwork -> {
                    open += key
                    return false
                }
                TileOperation.EndParse -> {
                    open -= key
                    read++
                }
                TileOperation.Error, TileOperation.Cancelled -> open -= key
                else -> return false
            }
            return all()
        }

        @Synchronized fun all() = read > 0 && open.isEmpty()
    }

    /** On a new map: opens [StreetsFirst] with the first streets, not with the last layer at rest. */
    fun watch(mv: MapView) {
        if (seen) return
        val tiles = Tiles()
        lateinit var ear: MapView.OnTileActionListener
        val done = Runnable {
            if (seen || !tiles.all()) return@Runnable
            seen = true
            StreetsFirst.drawn("street tiles read")
            mv.removeOnTileActionListener(ear)
        }
        ear = MapView.OnTileActionListener { op, x, y, z, wrap, over, source ->
            if (!seen && tiles.step(op, "$z/$x/$y/$wrap/$over", source)) {
                main.removeCallbacks(done)
                main.postDelayed(done, DRAW_MS)
            }
        }
        mv.addOnTileActionListener(ear)
    }

    /** From read to drawn; a tile asked for in between puts it off. */
    private const val DRAW_MS = 100L
}
