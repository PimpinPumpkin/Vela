package app.vela.ui.map

import android.os.Process
import app.vela.core.gtiles.GMapTile
import app.vela.core.gtiles.GShapes
import app.vela.core.gtiles.GTileKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.CustomVectorSource
import org.maplibre.android.style.sources.CustomVectorTileProvider
import org.maplibre.android.style.sources.TileData
import org.maplibre.android.tile.TileOperation
import java.util.concurrent.ConcurrentHashMap

/**
 * A map source whose tiles are made on the phone out of [GShapes] (SPEC 6.5). As one GeoJSON text the same shapes were read anew
 * with every upload, cut anew for every tile that came into view, and thrown away on the thread that draws, which stopped drags.
 * Here a map tile is made when the engine first asks for it, and again only when what lies on it changes. Everything the engine
 * is told goes over the main thread, where a style also ends.
 *
 * It is MapLibre's source for made tiles, not an ordinary one answered on the phone: that one takes a "nothing yet" for a failed
 * connection and waits on it, and tiles stayed missing for good. Its own fault is mended by [heal].
 */
internal class MadeTiles(private val name: String) : CustomVectorTileProvider {
    /** The engine's wish for a tile: it lasts from its call until it lets go of the tile. */
    private class Wish {
        val askedAt = android.os.SystemClock.uptimeMillis()
        @Volatile var givenAt = 0L
        @Volatile var endedAt = 0L
    }

    private val wishes = ConcurrentHashMap<GTileKey, Wish>()
    /** Wishes that ended after their tile was given: the engine lets go of a wish at times while the tile goes on being drawn. */
    private val ended = ConcurrentHashMap<GTileKey, Wish>()
    /** The last wish for each tile, over or not: one that ended without a tile leaves the engine with an empty one. */
    private val newest = ConcurrentHashMap<GTileKey, Wish>()
    private val layout = Layout()

    /** What the engine says of its tiles: which are being laid out, and when each was last done. */
    internal class Layout {
        private val begun = ConcurrentHashMap<GTileKey, Long>()
        private val done = ConcurrentHashMap<GTileKey, Long>()
        fun step(op: TileOperation, k: GTileKey, now: Long) {
            when (op) {
                TileOperation.StartParse -> begun[k] = now
                TileOperation.EndParse -> {
                    begun.remove(k)
                    if (done.size > 4 * KEPT) done.clear()
                    done[k] = now
                }
                TileOperation.Cancelled, TileOperation.Error -> begun.remove(k)
                else -> Unit
            }
        }
        fun clear() {
            begun.clear()
            done.clear()
        }
        fun busy(k: GTileKey) = begun.containsKey(k)
        /** On the map as it was given at [since] or later. */
        fun laid(k: GTileKey, since: Long) = (done[k] ?: -1L) >= since
        /**
         * A tile asked for at [asked] whose wish is over since [over]: empty for good, when the engine neither has laid it out
         * nor is at it. A short while is allowed, since layout begins a moment after the tile is given.
         */
        fun lost(k: GTileKey, asked: Long, over: Long, now: Long) = !busy(k) && !laid(k, asked) && now - over >= SOON_MS
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(2))
    private var source: CustomVectorSource? = null

    /**
     * The name of the source, another one on every style. Between two styles the engine keeps the tiles of a source that has the
     * same name in both, and those had been asked for from the one that is gone: they could never be given anything again.
     */
    var id = name
        private set
    private var styles = 0

    /** Puts the source on [style] when it is not there. Main thread. */
    fun on(style: Style) {
        if (style.getSource(id) != null) return
        given.clear()
        fetched.clear()
        wishes.clear()
        ended.clear()
        newest.clear()
        layout.clear()
        BY_ID.remove(id)
        id = "$name-${styles++}"
        BY_ID[id] = this
        // Every whole zoom has tiles of its own, see MAX_ZOOM.
        val s = CustomVectorSource(id, this, scope, 0, MAX_ZOOM)
        s.setPrefetchZoomDelta(0) // a wider tile ahead would be made for nothing: its layers begin further in
        style.addSource(s)
        source = s
    }

    /** The engine needs a tile. The call ends when it lets go of the tile; what the tile shows is handed over meanwhile. */
    override suspend fun fetchTile(z: Int, x: Int, y: Int): TileData {
        val k = GTileKey(z, x, y)
        val wish = Wish()
        wishes[k]?.endedAt = android.os.SystemClock.uptimeMillis()
        asked(wishes, ended, k, wish) { it.givenAt > 0 }
        if (newest.size > 4 * KEPT) newest.clear()
        newest[k] = wish
        try {
            ask(k)
            awaitCancellation()
        } finally {
            wish.endedAt = android.os.SystemClock.uptimeMillis()
            if (ended.size > 2 * KEPT) ended.clear()
            over(wishes, ended, k, wish) { it.givenAt > 0 }
        }
    }

    private fun put(k: GTileKey, bytes: ByteArray) {
        runCatching { source?.setTileData(k.z, k.x, k.y, TileData.Mvt(bytes)) }
    }

    /**
     * Every tile of [view] was given what it should show and laid out since: nothing under it may be switched off before.
     * Main thread.
     */
    fun whole(view: GoogleAreasPlan.Box, zoom: Double): Boolean {
        val of = shapes
        return tilesOf(view, zoom).all { k ->
            val w = wishes[k] ?: ended[k]?.takeIf { layout.laid(k, it.askedAt) }
            w != null && w.givenAt > 0 && layout.laid(k, w.givenAt) && given[k] == sum(of, k)
        }
    }

    private fun isLost(k: GTileKey, now: Long) =
        newest[k]?.let { w -> !wishes.containsKey(k) && layout.lost(k, w.askedAt, maxOf(w.givenAt, w.endedAt), now) } ?: !wishes.containsKey(k)

    private fun tilesOf(view: GoogleAreasPlan.Box, zoom: Double) = GoogleAreasPlan.cover(view, kotlin.math.floor(zoom).toInt().coerceIn(0, MAX_ZOOM))

    @Volatile private var shapes: List<GShapes> = emptyList()
    /** The tiles the engine has asked for, and what was on each. Main thread. */
    private val given = object : LinkedHashMap<GTileKey, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<GTileKey, Int>): Boolean {
            if (size <= KEPT) return false
            eldest.key.let { k -> runCatching { source?.invalidateTile(k.z, k.x, k.y) } } // should the engine still have it, it asks again
            return true
        }
    }
    /** Tiles being made, up to the moment they are given. */
    private val busy = ConcurrentHashMap.newKeySet<GTileKey>()

    /** What the source shows from now on. Tiles on which nothing changes are left alone. Main thread. */
    fun show(of: List<GShapes>) {
        shapes = of
        val asked = given.toList().asReversed() // the ones asked for last are the ones on the screen
        if (asked.isNotEmpty()) scope.launch { for ((k, was) in asked) if (sum(of, k) != was) ask(k) }
    }

    private fun sum(of: List<GShapes>, k: GTileKey): Int = of.fold(1) { h, g -> if (g.near(k.z, k.x, k.y)) 31 * h + g.sum else h }

    /** A tile is wanted. One already under way is given to whoever wants it by then, and with what the map shows by then. */
    private fun ask(k: GTileKey) {
        if (busy.add(k)) scope.launch {
            runCatching { hand(k) }.onFailure { busy.remove(k); android.util.Log.w(TAG, "$id $k: $it") }
        }
    }

    /** The bytes of a tile, made behind what draws, not behind everything. */
    private fun make(k: GTileKey, of: List<GShapes>): ByteArray {
        val tid = Process.myTid()
        val was = Process.getThreadPriority(tid)
        Process.setThreadPriority(tid, 5)
        return try { GMapTile.make(k.z, k.x, k.y, of) } finally { Process.setThreadPriority(tid, was) }
    }

    /** Makes a tile and gives it to the engine; what changed meanwhile is made once more. */
    private suspend fun hand(k: GTileKey) {
        while (true) {
            val of = shapes
            val bytes = make(k, of)
            val sum = sum(of, k)
            val done = withContext(Dispatchers.Main) {
                if (shapes !== of && sum(shapes, k) != sum) return@withContext false
                busy.remove(k) // from here on a new wish is a new tile
                given[k] = sum
                put(k, bytes)
                wishes[k]?.givenAt = android.os.SystemClock.uptimeMillis()
                true
            }
            if (done) return
        }
    }

    // ---- a tile the engine has forgotten -------------------------------------------------------------------------------------

    /** How often a tile was fetched anew. */
    private val fetched = HashMap<GTileKey, Int>()
    private var askedAgainAt = 0L

    /**
     * Fetches the tiles of [view] the engine has lost. When it throws an old copy of a tile away after the new one has asked,
     * as at the end of a flight, the new one's wish goes with it (MapLibre's `CustomVectorTileLoader::removeTile` knows a tile
     * by its place alone) and it stays empty for ever ([Layout.lost]). Main thread, the map lying still.
     */
    fun heal(map: MapLibreMap, style: Style, view: GoogleAreasPlan.Box) {
        if (source == null || style.getSource(id) == null) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - askedAgainAt < AGAIN_AFTER_MS) return
        val zoom = map.cameraPosition.zoom
        val lost = tilesOf(view, zoom).filter { (fetched[it] ?: 0) < MOST_TRIES && newest.containsKey(it) && isLost(it, now) }
        if (lost.isEmpty()) return
        // Switched off or out of its zooms nothing of it shows, and nothing is asked for: that is no loss.
        val layers = mine(style).filter { it.minZoom <= zoom && it.maxZoom > zoom && it.visibility.value != org.maplibre.android.style.layers.Property.NONE }
        if (layers.isEmpty()) return
        android.util.Log.w(TAG, "$id lost ${lost.size}: ${lost.first()}")
        if (fetched.size > KEPT) fetched.clear()
        lost.forEach { fetched[it] = (fetched[it] ?: 0) + 1 }
        askAgain(style)
    }

    private fun mine(style: Style) = style.layers.filter { l ->
        when (l) {
            is org.maplibre.android.style.layers.FillLayer -> l.sourceId
            is org.maplibre.android.style.layers.LineLayer -> l.sourceId
            is org.maplibre.android.style.layers.SymbolLayer -> l.sourceId
            else -> null
        } == id
    }

    /** The engine lets go of all tiles and takes them back: for two frames none of the source's layers is due. */
    private fun askAgain(style: Style) {
        askedAgainAt = android.os.SystemClock.uptimeMillis()
        val mine = mine(style).map { it to it.minZoom }
        mine.forEach { (l, _) -> l.minZoom = OFF_ZOOM }
        val frames = android.view.Choreographer.getInstance()
        // Two frames: the engine draws on a thread of its own and has to have seen it.
        frames.postFrameCallback { frames.postFrameCallback { if (style.isFullyLoaded) mine.forEach { (l, z) -> runCatching { if (l.minZoom == OFF_ZOOM) l.minZoom = z } } } }
    }

    internal companion object {
        private const val TAG = "VelaMadeTiles"
        private val BY_ID = ConcurrentHashMap<String, MadeTiles>()

        /** What the engine tells of its tiles, of every source. Any thread. */
        fun heard(op: TileOperation, source: String, z: Int, x: Int, y: Int) {
            BY_ID[source]?.layout?.step(op, GTileKey(z, x, y), android.os.SystemClock.uptimeMillis())
        }

        /** The engine has begun with a tile it was given by then, the drawing thread's own work included. */
        private const val SOON_MS = 500L
        private const val AGAIN_AFTER_MS = 800L
        /**
         * The engine asks for a tile once more while the first copy lies on the map, and often lets go of the second before it
         * has its shapes: the tile is drawn, and nothing knew that it was given. What was given last stays known, in [ended],
         * until a later copy was given.
         */
        fun <W : Any> asked(wishes: ConcurrentHashMap<GTileKey, W>, ended: MutableMap<GTileKey, W>, k: GTileKey, w: W, given: (W) -> Boolean) {
            wishes.put(k, w)?.let { if (given(it)) ended[k] = it }
        }
        /** The wish [w] is over. */
        fun <W : Any> over(wishes: ConcurrentHashMap<GTileKey, W>, ended: MutableMap<GTileKey, W>, k: GTileKey, w: W, given: (W) -> Boolean) {
            if (wishes.remove(k, w) && given(w)) ended[k] = w
        }

        /**
         * Further in than the map goes, so that every whole zoom has tiles of its own. Were one tile to serve two of them, the
         * engine (`CustomVectorTileLoader::cancelTile`) would forget the second when it lets go of the first before that has its
         * shapes.
         */
        const val MAX_ZOOM = 25
        private const val OFF_ZOOM = 25.4f
        /** More than the engine keeps of one source on any screen. */
        private const val KEPT = 192
        /** By then a given tile is laid out. */
        const val LAID_MS = 300L
        private const val MOST_TRIES = 3
    }
}

/** A layer of a made source reads the one layer its tiles have ([GMapTile.LAYER]). */
internal fun <L : Layer> L.ofMade(): L = also { l ->
    when (l) {
        is FillLayer -> l.sourceLayer = GMapTile.LAYER
        is LineLayer -> l.sourceLayer = GMapTile.LAYER
        is SymbolLayer -> l.sourceLayer = GMapTile.LAYER
    }
}
