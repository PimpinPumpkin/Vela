package app.vela.ui.map

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.CustomVectorSource
import org.maplibre.android.tile.TileOperation
import java.lang.ref.WeakReference
import kotlin.math.floor

/**
 * Tiles that are never finished. A tile shows a new layout only once every image in it has been answered for. When it is laid out
 * again while a question for an image the style lacks is still open, the engine takes the tile off the list of askers but leaves
 * the question on the tile (MapLibre 13.6.1, `ImageManager::removeRequestor`), so the next missing image is never answered to it.
 * The tile then stays empty, or keeps what it showed before, and no further layout helps. Only a tile made anew does.
 *
 * So the map is watched: a tile of the zoom on screen that has been in layout for a second with nothing it could be waiting for,
 * seen twice, has its source's layers switched off for two frames. The engine drops the tiles and reads them again.
 */
internal object StuckTiles {
    private val main = Handler(Looper.getMainLooper())

    /** Which tiles of which source are being laid out, and since when. Any thread. */
    internal class Open {
        private val since = HashMap<String, HashMap<String, Long>>()
        /** When a tile of a source was last begun or done: one that waits its turn behind others is not stuck. */
        private val stirred = HashMap<String, Long>()
        private var last = 0L
        private val letters = HashSet<String>()
        private var answeredAt = 0L

        /** [key] ends in the tile's zoom on screen. */
        @Synchronized fun step(op: TileOperation, source: String, key: String, now: Long) {
            when (op) {
                TileOperation.StartParse -> since.getOrPut(source) { HashMap() }[key] = now
                TileOperation.EndParse, TileOperation.Cancelled, TileOperation.Error -> since[source]?.remove(key)
                else -> return
            }
            stirred[source] = now
            last = now
        }

        /** Letters were asked for ([asked]), or came, or will not. */
        @Synchronized fun letters(key: String, asked: Boolean, now: Long) {
            if (asked) letters += key else { letters -= key; answeredAt = now }
        }

        /**
         * The sources with a tile of [zoom] that has been at it for [ms], with nothing under way it could wait for and the last
         * answer at least as long ago: letters over a slow line are not lost ones.
         */
        @Synchronized fun longer(ms: Long, now: Long, zoom: Int): Set<String> =
            if (letters.isNotEmpty() || now - answeredAt < ms || now - last < IDLE_MS) {
                emptySet()
            } else {
                since.filter { (s, tiles) -> tiles.any { (k, at) -> k.endsWith("/$zoom") && now - at >= ms } && now - (stirred[s] ?: 0L) >= ms }.keys.toSet()
            }

        /** A tile of [zoom] is still in layout, in a source that is not [done] with. */
        @Synchronized fun waiting(zoom: Int, done: (String) -> Boolean = { false }): Boolean =
            since.any { (s, tiles) -> !done(s) && tiles.keys.any { it.endsWith("/$zoom") } }

        @Synchronized fun clear(source: String? = null) {
            if (source == null) since.clear() else since.remove(source)
        }
    }

    private val open = Open()
    private val tries = HashMap<String, Int>()
    private var suspects = emptySet<String>()
    private var mapRef: WeakReference<MapLibreMap>? = null
    private var flying: () -> Boolean = { false }
    private var finger = false
    private var due = false

    /** Listen to [mv]'s tiles and letters. [inFlight] is true while the camera flies somewhere. Call once per map, before its style. */
    fun watch(mv: MapView, map: MapLibreMap, inFlight: () -> Boolean) {
        main.removeCallbacks(look)
        due = false
        finger = false
        open.clear()
        mapRef = WeakReference(map)
        flying = inFlight
        fun key(font: Array<String>, from: Int) = font.joinToString() + from
        mv.addOnGlyphsRequestedListener { f, a, _ -> open.letters(key(f, a), true, SystemClock.uptimeMillis()) }
        mv.addOnGlyphsLoadedListener { f, a, _ -> open.letters(key(f, a), false, SystemClock.uptimeMillis()) }
        mv.addOnGlyphsErrorListener { f, a, _ -> open.letters(key(f, a), false, SystemClock.uptimeMillis()) }
        mv.addOnTileActionListener { op, x, y, z, wrap, over, source -> open.step(op, source, "$z/$x/$y/$wrap/$over", SystemClock.uptimeMillis()) }
        map.addOnCameraMoveStartedListener { if (it == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) finger = true }
        map.addOnCameraIdleListener { finger = false; soon() }
    }

    /** A new style is there. */
    fun begin() {
        tries.clear()
        soon()
    }

    /** Look in a moment. A look already due is not put off: in a drive the camera comes to rest after every frame. */
    private fun soon(ms: Long = LONG_MS + 100) {
        if (due) return
        due = true
        main.postDelayed(look, ms)
    }

    private val look = Runnable { look() }

    private fun look() {
        due = false
        val map = mapRef?.get() ?: return
        val style = map.style?.takeIf { it.isFullyLoaded } ?: return
        // Of the zoom on screen alone: tiles further out are asked for as stand-ins, and the engine drops some without a word.
        val zoom = floor(map.cameraPosition.zoom).toInt()
        // Not a source whose tiles are made on the phone: laying a large one out may take over a second, and MapLibre can drop the
        // new wish for a tile along with the old one (`CustomVectorTileLoader::removeTile` knows a tile by its place alone).
        val stuck = open.longer(LONG_MS, SystemClock.uptimeMillis(), zoom)
            .filter { (tries[it] ?: 0) < MOST_TRIES && style.getSource(it) !is CustomVectorSource }
        // Seen twice: after a long moment of the main thread its answers are only just on their way.
        val twice = stuck.filter { it in suspects }
        suspects = stuck.toSet()
        if (twice.isEmpty() || finger || flying()) {
            if (open.waiting(zoom) { (tries[it] ?: 0) >= MOST_TRIES }) soon(AGAIN_MS)
            return
        }
        twice.forEach { tries[it] = (tries[it] ?: 0) + 1; open.clear(it) }
        Log.w(TAG, "tiles never laid out to the end, made anew: ${twice.joinToString()}")
        anew(style, twice.toSet())
        soon()
    }

    /** The engine drops the tiles of these [sources] and reads them again: for two frames none of their layers is seen. */
    private fun anew(style: Style, sources: Set<String>) {
        val off = style.layers.filter { sourceOf(it) in sources && it.visibility.value != Property.NONE }
        off.forEach { it.setProperties(PropertyFactory.visibility(Property.NONE)) }
        val frames = Choreographer.getInstance()
        frames.postFrameCallback {
            frames.postFrameCallback {
                if (style.isFullyLoaded) off.forEach { l -> runCatching { l.setProperties(PropertyFactory.visibility(Property.VISIBLE)) } }
            }
        }
    }

    private fun sourceOf(l: Layer): String? = when (l) {
        is FillLayer -> l.sourceId
        is LineLayer -> l.sourceId
        is SymbolLayer -> l.sourceId
        is CircleLayer -> l.sourceId
        is FillExtrusionLayer -> l.sourceId
        else -> null
    }

    private const val TAG = "VelaMap"
    private const val LONG_MS = 1_000L
    private const val AGAIN_MS = 300L
    /** The workers have had nothing to do this long: a tile that waits its turn is not stuck. */
    private const val IDLE_MS = 350L
    /** How often one source is made anew under one style. */
    private const val MOST_TRIES = 2
}
