package app.vela.ui.map

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import app.vela.core.gtiles.GAreaJson
import app.vela.core.gtiles.GMapTile
import app.vela.core.gtiles.GRoad
import app.vela.core.gtiles.GShapes
import app.vela.core.gtiles.GStreetNames
import app.vela.core.gtiles.GStreets
import app.vela.core.gtiles.GTileDecoder
import app.vela.core.gtiles.GTileKey
import app.vela.core.model.LatLng
import app.vela.core.net.NetHealth
import app.vela.ui.AppTune
import app.vela.ui.GoogleMapDetail
import app.vela.ui.MemoryPressure
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

/**
 * Connects [GoogleAreas] to the map: a loaded style, the camera at rest and in motion, the colors of a drive, the switches. A composable of its own, so the map
 * function stays under the size Android compiles.
 */
@Composable
internal fun GoogleAreasEffect(map: MapLibreMap?, style: Style?, dark: Boolean, amoled: Boolean, drive: Boolean, picture: Boolean) {
    val context = LocalContext.current
    val active = GoogleMapDetail.active
    DisposableEffect(map) {
        val m = map ?: return@DisposableEffect onDispose { }
        val idle = MapLibreMap.OnCameraIdleListener { GoogleAreas.rest(m, context) }
        val move = MapLibreMap.OnCameraMoveListener { GoogleAreas.moved(m) }
        val started = MapLibreMap.OnCameraMoveStartedListener { why -> GoogleAreas.finger = why == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE }
        m.addOnCameraIdleListener(idle); m.addOnCameraMoveListener(move); m.addOnCameraMoveStartedListener(started)
        onDispose { m.removeOnCameraIdleListener(idle); m.removeOnCameraMoveListener(move); m.removeOnCameraMoveStartedListener(started) }
    }
    LaunchedEffect(map, style) { if (map != null && style != null) GoogleAreas.onStyle(map, style, context, dark, amoled, drive) }
    // After the map's own colors for a drive, which an effect above this one paints on the same change.
    LaunchedEffect(drive) { style?.let { GoogleAreas.paint(it, dark, amoled, drive) } }
    LaunchedEffect(active, picture) { GoogleAreas.refresh() }
}

/**
 * Google's AREAS under Vela's own roads (SPEC 6.5): land, water, green, shop streets, campus, airport and building outlines from the vector tiles Google's
 * web map draws from, and their borders. Rails and paint stay Vela's; the roads are Google's too from zoom 9 to 15.5 ([GoogleRoads]), and so
 * are the names of waters ([GoogleWays]); street names are written where Google writes them ([GoogleNames]). Up close the streets are
 * Google's as well ([GoogleStreets]). The places and names of the same tiles go to [GooglePlaces].
 *
 * It covers, it never hides: each delivered tile brings its own square of ground color, so the map's own ground shows wherever no tile lies, and a missing
 * tile, a refusal or an offline phone costs nothing but the difference. Two levels, one source each: `far` (tiles to zoom 16) above the basemap's
 * ground, `close` (zoom 17 up, with the buildings) over it. The basemap paints its flat buildings ABOVE the roads; once `close` covers the view
 * they move under it, so they still show where no tile lies.
 *
 * Work: none per frame. After the camera rests one request brings what the view lacks and what the next pan needs; shapes are built off the main thread and
 * handed to the level only when the view leaves what is drawn, never under a finger. Its map tiles are made from them as the engine asks ([MadeTiles]), and
 * only those on which something changed are made again. A level is drawn when it is complete for the view.
 */
internal object GoogleAreas {
    private const val TAG = "VelaAreas"
    /** Their place in the stack: [MapLayerOrder.googleGround]. */
    private const val PFX = "vela-garea-"
    private const val SETTLE_MS = 450L
    /** Google draws its lines at 1.5 pixels a unit where a phone has 1.75. */
    private const val LINE = 0.857f
    /** A camera that has moved by itself this long follows a car; before that it is a flight to a place. */
    private const val FOLLOW_MS = 5_000L
    /** An older view's pass holds a new view up no longer than this. */
    private const val STALE_MS = 1_500L
    /** One level's shapes, counted as their GeoJSON text would be ([GShapes.size]): about 4,000 outlines. */
    private const val MAX_CHARS = 1_600_000
    private const val PACKS_CHARS = 4_000_000
    /** When, after new shapes, the map is looked at again: tiles stand within the first of these on a fast phone. */
    private val LOOKS_MS = longArrayOf(400L, 1_000L, 2_050L)

    /** The layers of a level, bottom first: kinds in one layer never overlap, or lie in the right order in the tile. */
    private enum class Group(val kinds: List<String>) {
        BASE(listOf(GAreaJson.BASE)), WILD(listOf("WOOD", "DRY", "STEPPE", "FOREST", "GRASS", "SHRUB", "SAND", "BARREN", "SNOW")), TOWN(listOf("TOWN")),
        BLOCK(listOf("BUSINESS", "CAMPUS", "HOSPITAL", "AIRPORT")), GREEN(listOf("PARK", "CEMETERY", "THICK", "BARE")), FIELD(listOf("PITCH", "PARKING", "PAVED")),
        VEIL(listOf("ZONE", "LIT", "SHADE", "DARK")), STREAM(listOf(GAreaJson.STREAM)), WET(listOf("WATER", "RUNWAY")),
        /** Google's borders, under all streets as in its app. */ WARD(listOf(GAreaJson.WARD)), PROVINCE(listOf(GAreaJson.PROVINCE)), PROVINCE_LONG(listOf(GAreaJson.PROVINCE_LONG)),
        BORDER_OPEN(listOf(GAreaJson.BORDER_OPEN)), BORDER(listOf(GAreaJson.BORDER)),
        HOUSE(listOf("HOME", "SHOP")), EDGE(listOf(GAreaJson.EDGE + "HOME", GAreaJson.EDGE + "SHOP"))
    }

    /** One level on the map. Main thread, but [tiles] is also read by the worker. */
    private class Side(val name: String) {
        val made = MadeTiles("$PFX$name-src")
        @Volatile var z = 0
        @Volatile var tiles: Set<GTileKey> = emptySet()
        var drawnAt = 0L
        fun id(g: Group) = "$PFX$name-${g.name.lowercase()}"
        fun holds(l: GoogleAreasPlan.Level) = l.z == z && tiles.containsAll(l.view)
        /** The rectangle its tiles fill without a gap, when known. */
        var box: GoogleAreasPlan.Box? = null
        var full = 0f // drawn at full strength from this zoom
        /** What this level hides, layer to its own lowest zoom, while it is switched off; [zoom]: the whole zoom that was done at. */
        val under = HashMap<String, Float>()
        var zoom = 0
        fun clear() { z = 0; tiles = emptySet(); box = null }
    }

    /** Counts up when tiles came: what is read out of them may know more now ([GoogleLights]). */
    val tilesCame = MutableStateFlow(0)
    private val far = Side("far")
    private val close = Side("close")
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val packs = object : LruCache<GTileKey, GAreaJson.Pack>(PACKS_CHARS) {
        override fun sizeOf(key: GTileKey, value: GAreaJson.Pack) = value.shapes.size
    }

    private var ctx: Context? = null
    private var mapRef: WeakReference<MapLibreMap>? = null
    private var styleRef: WeakReference<Style>? = null
    private var dark = false
    private var amoled = false
    private var drive = false
    /** A finger moves the map: nothing is uploaded and no layer is touched until the map rests. */
    var finger = false
    private var pending = false
    private var seen: CameraPosition? = null
    private var movingSince = 0L
    private var job: Job? = null
    private var jobAt = 0L
    private var jobView: List<GTileKey> = emptyList()
    /** The newest pass: an older one still under way draws nothing any more. */
    @Volatile private var pass = 0
    @Volatile private var again = false
    private val tiles get() = GoogleMapDetail.source

    // ---- called by the map ------------------------------------------------------------------------------------------------------

    /** A new style is loaded and painted; nothing of ours is on it. */
    fun onStyle(map: MapLibreMap, style: Style, context: Context, dark: Boolean, amoled: Boolean, drive: Boolean) {
        start(context)
        mapRef = WeakReference(map); styleRef = WeakReference(style)
        this.dark = dark; this.amoled = amoled; this.drive = drive
        for (s in listOf(far, close)) { s.clear(); s.under.clear() }
        roadsOff.clear()
        waysOff.clear()
        namesOff.clear()
        streetsOff.clear()
        patchy = false
        if (GoogleMapDetail.active) sinkBorders(style)
        soon()
    }

    /** The camera is idle. While it follows something this comes with every frame and only asks for a look later. */
    fun rest(map: MapLibreMap, context: Context) { finger = false; start(context); if (mapRef?.get() !== map) mapRef = WeakReference(map); soon() }

    /** Every step of the camera: what a level hides comes back before its border, or another zoom, reaches the screen. Next to nothing while all is well. */
    fun moved(map: MapLibreMap) {
        if (far.under.isEmpty() && close.under.isEmpty() && roadsOff.isEmpty() && waysOff.isEmpty() && namesOff.isEmpty() && streetsOff.isEmpty()) return
        val cam = map.cameraPosition
        val screen = screenOf(map, cam)
        if (roadsOff.isNotEmpty() && !roadsFill(cam.zoom, screen)) uncoverRoads()
        if (waysOff.isNotEmpty() && !waysFill(cam.zoom, screen)) uncoverWays()
        if (namesOff.isNotEmpty() && !namesFill(cam.zoom, screen)) uncoverNames()
        if (streetsOff.isNotEmpty() && !streetsFill(cam.zoom, screen)) uncoverStreets()
        for (s in listOf(close, far)) if (s.under.isNotEmpty() && !hides(s, cam.zoom, screen)) uncover(s, further = cam.zoom < s.zoom)
    }

    /** The palette changed without a new style: a drive began or ended. */
    fun paint(style: Style, dark: Boolean, amoled: Boolean, drive: Boolean) {
        this.drive = drive
        if (styleRef?.get() !== style || !style.isFullyLoaded) return
        this.dark = dark; this.amoled = amoled
        if (drive) { uncover(close, further = false); uncover(far, further = false) }
        for (side in listOf(far, close)) for (g in Group.entries) style.getLayer(side.id(g))?.let { color(style, it, g) }
        if (!GoogleRoads.enabled(amoled)) uncoverRoads()
        GoogleRoads.paint(style, dark, amoled, drive)
        GoogleWays.paint(style, dark || amoled)
        if (drive) uncoverNames()
        GoogleNames.paint(style, drive)
        if (drive || !GoogleStreets.enabled(amoled)) { uncoverStreets(); GoogleStreets.lower(style, houseLayers()) }
        GoogleStreets.paint(style, dark, amoled, drive)
    }

    /** The switch, "Use Vela without Google" or the network changed. */
    fun refresh() { main.post { soon() } }

    // ---- when -------------------------------------------------------------------------------------------------------------------

    private fun start(context: Context) {
        if (ctx != null) return
        val c = context.applicationContext
        ctx = c
        MemoryPressure.register { level -> if (MemoryPressure.isSevere(level)) packs.evictAll() }
    }

    private fun soon() {
        if (pending) return
        pending = true
        seen = mapRef?.get()?.cameraPosition
        main.postDelayed({ pending = false; look() }, SETTLE_MS)
    }

    private fun online() = !AppTune.localOn("offline") && (NetHealth.recentlyOnline() || (ctx?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.activeNetwork != null)

    private fun look() {
        val map = mapRef?.get() ?: return
        val style = map.style?.takeIf { it.isFullyLoaded && it === styleRef?.get() } ?: return
        // Only the look Vela paints has its ground; a satellite picture lies over it all.
        val areas = GoogleMapDetail.active && style.getLayer(MapGround.FAR_LAYER) != null
        if (!areas) drop(style)
        val picture = style.getLayer(MapLayerOrder.SATELLITE) != null
        // Offline Vela's own places draw: they carry address and hours, a tile only the name.
        val names = areas && !picture && !drive && GooglePlaces.wanted(map.cameraPosition.zoom) && online()
        if (!names) GooglePlaces.report(null)
        if (!areas || picture || finger) return // a finger's move ends in an idle of its own
        val cam = map.cameraPosition
        val now = System.currentTimeMillis()
        if (cam == seen) { movingSince = 0L; heal(); cover() }
        else {
            if (movingSince == 0L) movingSince = now
            if (!drive && now - movingSince < FOLLOW_MS) { soon(); return }
        }
        val moving = drive || movingSince != 0L
        val plan = GoogleAreasPlan.plan(cam.zoom, view(map, cam) ?: return, moving) ?: return
        // Following the car the places stay as they are read; past their rectangle Vela's own show.
        val read = names && !moving
        if (names && moving && GooglePlaces.latest?.holds(LatLng(cam.target?.latitude ?: 0.0, cam.target?.longitude ?: 0.0), cam.zoom) != true) GooglePlaces.report(null)
        val named = !read || GooglePlaces.has(plan.must, plan.dots)
        if (read && named) GooglePlaces.report(GooglePlaces.latest)
        if (named && (if (plan.must === plan.close) close else far).holds(plan.must)) return
        if (job?.isActive == true && (plan.must.view == jobView || SystemClock.uptimeMillis() - jobAt < STALE_MS)) { again = true; return }
        val me = ++pass
        jobAt = SystemClock.uptimeMillis(); jobView = plan.must.view
        val ask = online() && GoogleMapDetail.source.mayAsk(moving)
        val country = app.vela.ui.AppLocale.effective().country
        val lang = tileLang()
        job = scope.launch {
            runCatching { work(style, plan, ask, lang, country.lowercase().ifEmpty { "us" }, !named, me) }
                .onFailure { Log.w(TAG, "pass failed: $it"); if (!named) withContext(Dispatchers.Main) { if (me == pass) GooglePlaces.report(null) } }
            withContext(Dispatchers.Main) {
                val wait = GoogleMapDetail.source.wait()
                if (again) { again = false; main.post { soon() } }
                else if (ask && wait in 1L..60_000L) main.postDelayed({ soon() }, wait) // one lost answer: tried again though the map lies still
            }
        }
    }

    /** The language the tiles are asked and kept in. */
    fun tileLang(): String {
        val l = app.vela.ui.AppLocale.effective()
        return if (l.country.isNotEmpty() && l.language in setOf("zh", "pt")) "${l.language}-${l.country}" else l.language
    }

    /** The part of the world on the screen; a tilted view ends one and a half screens from its middle, not at the horizon. */
    private fun view(map: MapLibreMap, cam: CameraPosition): GoogleAreasPlan.Box? {
        val at = cam.target ?: return null
        val b = map.projection.visibleRegion.latLngBounds
        val dm = android.content.res.Resources.getSystem().displayMetrics
        val r = 1.5 * hypot(dm.widthPixels.toDouble(), dm.heightPixels.toDouble()) / 2 / dm.density / 512 / 2.0.pow(cam.zoom)
        val x = GoogleAreasPlan.worldX(at.longitude); val y = GoogleAreasPlan.worldY(at.latitude)
        val box = GoogleAreasPlan.Box(
            GoogleAreasPlan.worldX(b.longitudeWest), GoogleAreasPlan.worldY(b.latitudeNorth),
            GoogleAreasPlan.worldX(b.longitudeEast), GoogleAreasPlan.worldY(b.latitudeSouth),
        ).clippedTo(GoogleAreasPlan.Box(x - r, y - r, x + r, y + r))
        return box.takeIf { it.x1 > it.x0 && it.y1 > it.y0 }
    }

    // ---- fetch, keep, build (worker) -----------------------------------------------------------------------------------------------

    private suspend fun work(style: Style, plan: GoogleAreasPlan.Plan, ask: Boolean, lang: String, country: String, names: Boolean, me: Int) {
        fun lacks(k: GTileKey) = tiles.lacks(lang, k)
        fun places() { val found = GooglePlaces.read(tiles, plan.must, plan.dots, lang, plan.next); main.post { if (me == pass) GooglePlaces.report(found) } }
        var late = false // the view is there, the finer tiles with its dots are not: the pins do not wait for them
        val tid = android.os.Process.myTid()
        val prio = android.os.Process.getThreadPriority(tid)
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        val ready = try {
            if (ask && plan.must.view.any(::lacks)) fetch(plan.ask { !lacks(it) }, lang, country)
            else late = names && ask && plan.dots.count(::lacks) * 3 > plan.dots.size
            if (names) places()
            listOf(far to plan.far, close to plan.close).mapNotNull { (side, level) -> level?.let { build(side, it, lang) } }
        } finally { android.os.Process.setThreadPriority(tid, prio) }
        for (up in ready) { withContext(Dispatchers.Main) { if (me == pass) upload(style, up) }; delay(250) }
        if (late && me == pass) { fetch(plan.ask { !lacks(it) }, lang, country); places() }
    }

    private fun fetch(keys: List<GTileKey>, lang: String, country: String) {
        if (keys.isEmpty()) return
        val t0 = SystemClock.elapsedRealtime()
        val came = tiles.fetch(keys, lang, country)
        if (came) tilesCame.update { it + 1 }
        Log.i(TAG, "asked ${keys.size} tiles z${keys.first().z}: ${if (came) "answered" else "nothing"}, ${SystemClock.elapsedRealtime() - t0} ms")
    }

    /** [solid]: the tiles that bring their own ground; under the others the level below is still seen. */
    private class Up(val side: Side, val level: GoogleAreasPlan.Level, val tiles: Set<GTileKey>, val solid: Set<GTileKey>, val kinds: Set<String>, val shapes: List<GShapes>)

    /** The upload for one level, or null when it is already drawn or a tile of the view is missing. */
    private fun build(side: Side, level: GoogleAreasPlan.Level, lang: String): Up? {
        if (side.holds(level)) return null
        val got = LinkedHashMap<GTileKey, GAreaJson.Pack>()
        for (k in level.view) got[k] = pack(k, lang) ?: return null
        var chars = got.values.sumOf { it.shapes.size }
        for (k in level.wide) {
            if (k in got) continue
            val p = pack(k, lang) ?: continue
            chars += p.shapes.size
            if (chars > MAX_CHARS) break
            got[k] = p
        }
        return Up(side, level, got.keys.toSet(), got.filterValues { it.solid }.keys.toSet(), got.values.flatMapTo(HashSet()) { it.kinds }, got.values.map { it.shapes })
    }

    private fun pack(k: GTileKey, lang: String): GAreaJson.Pack? {
        packs.get(k)?.let { return it }
        val p = GTileDecoder.decode(tiles.tile(lang, k) ?: return null)?.let { GAreaJson.pack(it) }
        if (p != null) packs.put(k, p) else tiles.unreadable(lang, k) // not understood: asked again later, and not for ever
        return p
    }

    // ---- draw (main thread) ---------------------------------------------------------------------------------------------------------

    private suspend fun upload(style: Style, up: Up) {
        while (finger) delay(150)
        if (styleRef?.get() !== style || !style.isFullyLoaded || !GoogleMapDetail.active) return
        val side = up.side
        side.made.on(style)
        if (!install(style, up)) return
        if (up.side === far && up.kinds.any { it.startsWith(GRoad.PREFIX) }) GoogleRoads.install(style, far.made.id, dark, amoled, drive)
        if (up.side === far) GoogleWays.install(style, far.made.id, dark || amoled, up.kinds)
        if (GStreetNames.KIND in up.kinds) GoogleNames.install(style, up.side.made.id, near = up.side === close, drive = drive)
        if (up.side === close) {
            lined = GStreets.LINED in up.kinds
            GoogleStreets.install(style, close.made.id, up.kinds, houseLayers(), dark, amoled, drive)
        }
        uncover(side, further = false) // until the new tiles are drawn
        side.made.show(up.shapes)
        side.z = up.level.z; side.tiles = up.tiles
        side.box = GoogleAreasPlan.solid(up.solid) ?: GoogleAreasPlan.solid(up.level.view.toSet()).takeIf { up.solid.containsAll(up.level.view) }; side.full = GoogleAreasPlan.fade(up.level).second
        side.drawnAt = SystemClock.uptimeMillis() + MadeTiles.LAID_MS
        // Its map tiles are made as the engine asks for them: looked at until they stand.
        for (ms in LOOKS_MS) main.postDelayed({ heal(); cover() }, ms)
        Log.i(TAG, "${side.name}: ${up.tiles.size} tiles z${up.level.z}, ${up.shapes.sumOf { it.size } / 1024} KB")
        if (side === close) main.postDelayed({ lowerBuildings(style) }, 1200) // by then the outlines stand
    }

    /** The map's own flat footprints: the basemap's and the open-data ones beside them. */
    private fun house(id: String) = MapLayerOrder.groupOf(id)?.name == "flat buildings"

    /** The width of a border at Google's zoom 4, 5 and 6 up. A camera set to a whole zoom lands a hair under it. */
    private fun byZoom(z4: Float, z5: Float, z6: Float) = Expression.step(Expression.zoom(), Expression.literal(z4 * LINE), Expression.stop(3.99f, z5 * LINE), Expression.stop(4.99f, z6 * LINE))

    /** The basemap's borders go under the place of Google's ground, which hides them where it lies with its own; elsewhere they are seen as before. */
    private fun sinkBorders(style: Style) {
        if (style.getLayer(MapLayerOrder.SATELLITE) != null) return
        val roads = style.layers.firstOrNull { it.id.startsWith("tunnel_") || it.id.startsWith("road_") }?.id ?: return
        runCatching { for (id in listOf("boundary_3", "boundary_2", "boundary_disputed")) style.getLayer(id)?.let { style.removeLayer(it); style.addLayerBelow(it, roads) } }
            .onFailure { Log.w(TAG, "borders not moved: $it") }
    }

    /** A layer for each group the data has, made when first needed, at its place: under the first road or tunnel, the outlines over the tunnels. */
    private fun install(style: Style, up: Up): Boolean {
        val at = MapLayerOrder.googleGround(StyleStack(style), close = up.side === close) ?: return false
        val (from, full) = GoogleAreasPlan.fade(up.level)
        val opacity = Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(from, 0f), Expression.stop(full, 1f))
        var above: String? = null // the group over this one, when it is on the map
        for (g in Group.entries.reversed()) {
            val id = up.side.id(g)
            val built = g >= Group.HOUSE
            if (g == Group.BORDER) above = null // the outlines stand apart, over the tunnels
            var layer = style.getLayer(id)
            if (layer == null) {
                if (g.kinds.none { it in up.kinds }) continue
                layer = (if (g == Group.STREAM || g == Group.EDGE || g in Group.WARD..Group.BORDER) LineLayer(id, up.side.made.id) else FillLayer(id, up.side.made.id)).ofMade()
                val c = Expression.get("c")
                val filter = Expression.any(*g.kinds.map { Expression.eq(c, Expression.literal(it)) }.toTypedArray())
                if (layer is FillLayer) layer.setFilter(filter) else (layer as LineLayer).setFilter(filter)
                when (g) {
                    // Squares side by side, and veils: smoothing their edges would only draw them twice.
                    Group.BASE, Group.VEIL -> layer.setProperties(PropertyFactory.fillAntialias(false))
                    // The engine smooths a shape by a line along it, over all shapes of the layer: the edge of a wood shone through the meadow over it as a
                    // thin ring. Google's own edges are hard in the coarser tiles.
                    Group.WILD, Group.TOWN, Group.BLOCK, Group.GREEN, Group.WET -> if (up.side === far) layer.setProperties(PropertyFactory.fillAntialias(false))
                    // Google's brooks: half a pixel wide to its zoom 13, 2 at 14, 4 from 16.
                    Group.STREAM -> layer.setProperties(PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(),
                        Expression.stop(12f, 0.5f), Expression.stop(13f, 2f), Expression.stop(14f, 2f), Expression.stop(15f, 4f))))
                    Group.EDGE -> layer.setProperties(PropertyFactory.lineWidth(0.6f))
                    // Google's style sheet by its zoom, one more than the map's: widths in dp, dashes in widths.
                    Group.WARD -> layer.setProperties(PropertyFactory.lineWidth(0.5f * LINE), PropertyFactory.lineDasharray(arrayOf(6f, 6f)))
                    Group.PROVINCE -> layer.setProperties(PropertyFactory.lineWidth(byZoom(0.5f, 0.75f, 0.625f)), PropertyFactory.lineDasharray(arrayOf(3.2f, 3.2f)))
                    Group.PROVINCE_LONG -> layer.setProperties(PropertyFactory.lineWidth(byZoom(0.5f, 0.75f, 1f)), PropertyFactory.lineDasharray(arrayOf(3f, 3f)))
                    Group.BORDER_OPEN -> layer.setProperties(PropertyFactory.lineWidth(byZoom(0.5f, 1f, 1.25f)), PropertyFactory.lineDasharray(arrayOf(4.8f, 3.2f)))
                    Group.BORDER -> layer.setProperties(PropertyFactory.lineWidth(byZoom(0.5f, 1f, 1.25f)))
                    else -> Unit
                }
                color(style, layer, g)
                style.addLayerBelow(layer, above ?: if (built) at.streets else at.ground)
            }
            if (up.side === far && id in close.under) close.under[id] = from else layer.minZoom = from
            layer.setProperties(if (layer is LineLayer) PropertyFactory.lineOpacity(opacity) else PropertyFactory.fillOpacity(opacity))
            above = id
        }
        return true
    }

    private fun hex(c: Int) = String.format(java.util.Locale.US, "#%06X", c and 0xFFFFFF)

    /** One layer's color in the palette the map wears now. */
    private fun color(style: Style, layer: Layer, g: Group) {
        fun fill(id: String, or: String) = runCatching { hex((style.getLayer(id) as FillLayer).fillColorAsInt) }.getOrDefault(or)
        val flat = !modernGround(dark, amoled)
        val land = if (!flat) "" else runCatching { hex((style.getLayer("background") as BackgroundLayer).backgroundColorAsInt) }.getOrNull() ?: return
        val all = g.kinds.map { k ->
            k to when {
                k in GAreaJson.BORDERS -> AreaInk.browse(k, dark)
                flat -> AreaInk.flat(k, land, fill("landcover_grass", land), fill("water", land), fill("building", land))
                drive -> AreaInk.drive(k, dark)
                else -> AreaInk.browse(k, dark)
            }
        }
        val veils = !flat && !drive // the shading and reservations are the browse map's alone
        fun at(z: Float): Expression {
            fun one(k: String, s: Ramp): Expression {
                val a = AreaInk.veil(k)?.let { v -> if (veils) v.lastOrNull { it.first <= z }?.second ?: v[0].second else 0f } ?: 1f
                return Expression.color((Ramps.at(s, z) and 0xFFFFFF) or (Math.round(a * 255) shl 24))
            }
            return if (all.size == 1) one(all[0].first, all[0].second)
                else Expression.match(Expression.get("c"), one(all[0].first, all[0].second), *all.drop(1).map { (k, s) -> Expression.stop(k, one(k, s)) }.toTypedArray())
        }
        val zooms = all.flatMap { (k, s) -> s.map { it.first } + AreaInk.veil(k).orEmpty().map { it.first } }.distinct().sorted()
        val ink = if (zooms.size == 1) at(0f)
            else Expression.interpolate(Expression.linear(), Expression.zoom(), *zooms.map { Expression.stop(it, at(it)) }.toTypedArray())
        layer.setProperties(if (layer is LineLayer) PropertyFactory.lineColor(ink) else PropertyFactory.fillColor(ink))
    }

    /** Puts the basemap's flat buildings under the close level. They are redrawn behind its ground, so the change is not seen. */
    private fun lowerBuildings(style: Style) {
        if (styleRef?.get() !== style || !style.isFullyLoaded || close.tiles.isEmpty()) return
        if (finger) { main.postDelayed({ lowerBuildings(style) }, 500); return }
        val layers = style.layers
        val under = layers.indexOfFirst { it.id.startsWith(PFX + close.name) }
        if (under < 0 || layers.withIndex().none { (i, l) -> i > under && house(l.id) }) return
        val floor = layers[under].id
        runCatching { layers.filter { house(it.id) }.forEach { style.removeLayer(it); style.addLayerBelow(it, floor) } }
            .onFailure { Log.w(TAG, "buildings not moved: $it") }
    }

    // ---- what cannot be seen is not drawn (main thread) ---------------------------------------------------------------------------------

    /** A tile was made while a layer it should hold was off; one new layout puts it in, once that layer is seen again. */
    private var patchy = false
    /** Under this zoom the basemap also fetches coarser tiles ahead, and they would stay without what is off. */
    private const val COVER_ZOOM = 15.0

    private fun screenOf(map: MapLibreMap, cam: CameraPosition): GoogleAreasPlan.Box? {
        val at = cam.target?.takeIf { cam.tilt <= 1.0 } ?: return null
        val p = cam.padding
        val density = android.content.res.Resources.getSystem().displayMetrics.density
        return GoogleAreasPlan.screen(
            at.latitude, at.longitude, cam.zoom, cam.bearing, (map.width + if (p != null) abs(p[0] - p[2]) else 0.0) / density,
            (map.height + if (p != null) abs(p[1] - p[3]) else 0.0) / density,
        )
    }

    private fun hides(s: Side, zoom: Double, screen: GoogleAreasPlan.Box?) =
        screen != null && floor(zoom).toInt() == s.zoom && zoom >= s.full && s.box?.contains(screen) == true

    /** The map lies still: tiles of a level the engine has lost are asked for again ([MadeTiles.heal]). */
    private fun heal() {
        val map = mapRef?.get() ?: return
        val style = map.style?.takeIf { it.isFullyLoaded && it === styleRef?.get() } ?: return
        val cam = map.cameraPosition
        if (finger) return
        val screen = view(map, cam) ?: return
        for (s in listOf(far, close)) if (s.tiles.isNotEmpty() && cam.zoom >= s.full) s.made.heal(map, style, screen)
    }

    /** The made tiles of [s] under the screen are given and laid out: nothing they stand in for goes before that. */
    private fun made(s: Side, screen: GoogleAreasPlan.Box?, zoom: Double) = screen != null && s.made.whole(screen.grown(-0.05), zoom)

    /**
     * The map at rest: the far level lies over the basemap's own ground, the close one over the far one, each opaque to the last pixel, and every layer below
     * still cost its draw calls in every frame. Switched off by zoom, which lays out nothing: just past the end of the whole zoom in use, so tiles made
     * meanwhile hold the layer. Buildings and water stay, taps and the shore ask for them. Not in a drive, not tilted (far tiles are of other zooms there).
     */
    private fun cover() {
        val map = mapRef?.get() ?: return
        val style = map.style?.takeIf { it.isFullyLoaded && it === styleRef?.get() } ?: return
        coverRoads(map, style)
        coverWays(map, style)
        coverNames(map, style)
        coverStreets(map, style)
        val cam = map.cameraPosition
        if (finger || drive || cam.zoom < COVER_ZOOM || !AppTune.on("googleGroundCover", true)) return
        val screen = screenOf(map, cam) ?: return
        val now = SystemClock.uptimeMillis()
        val layers by lazy { style.layers }
        for (s in listOf(far, close)) {
            if (s.under.isNotEmpty() || now < s.drawnAt || s.box == null || style.getLayer(s.id(Group.BASE)) == null) continue
            s.zoom = floor(cam.zoom).toInt()
            if (!hides(s, cam.zoom, screen) || !made(s, screen, cam.zoom)) continue
            for (l in layers) {
                if (s === far && l.id == far.id(Group.BASE)) break
                if (s === close && !l.id.startsWith(PFX + far.name)) continue
                if ((l !is FillLayer && l !is LineLayer) || house(l.id) || l.id == "water" || l.minZoom > cam.zoom || l.maxZoom <= cam.zoom) continue
                s.under[l.id] = l.minZoom
                l.minZoom = s.zoom + 0.9999f
            }
        }
        if (patchy && far.under.isEmpty()) {
            patchy = false
            (style.getLayer("water_name_point_label") as? SymbolLayer)?.let { l -> l.setProperties(PropertyFactory.textMaxAngle(if (l.textMaxAngle.value == 44f) 45f else 44f)) }
        }
    }

    // ---- the basemap's roads under Google's (main thread) -------------------------------------------------------------------------------

    /** The basemap's road layers that are switched off, each to its own highest zoom, and the whole zoom that was done at. */
    private val roadsOff = HashMap<String, Float>()
    private var roadsZoom = 0

    /** Google's roads of this zoom fill the screen: the far level is the one this zoom asks for and has no gap on it. */
    private fun roadsFill(zoom: Double, screen: GoogleAreasPlan.Box?) = screen != null && zoom >= GoogleRoads.FROM && zoom < GoogleRoads.UNTIL &&
        floor(zoom).toInt() == roadsZoom && far.z == GoogleAreasPlan.tileZoom(zoom) && far.box?.contains(screen) == true

    /** At rest, once they are drawn: the basemap's road lines end just past the whole zoom in use, so tiles made meanwhile still hold them. */
    private fun coverRoads(map: MapLibreMap, style: Style) {
        if (roadsOff.isNotEmpty() || finger || drive || !GoogleRoads.enabled(amoled) || !GoogleRoads.stands(style) || SystemClock.uptimeMillis() < far.drawnAt) return
        val cam = map.cameraPosition
        roadsZoom = floor(cam.zoom).toInt()
        val screen = screenOf(map, cam)
        if (!roadsFill(cam.zoom, screen) || !made(far, screen, cam.zoom)) return
        val off = roadsZoom + 0.001f
        for (l in style.layers) if (l is LineLayer && GoogleRoads.replaces(l.id) && l.minZoom <= cam.zoom && l.maxZoom > cam.zoom) {
            roadsOff[l.id] = l.maxZoom
            l.maxZoom = off
        }
    }

    private fun uncoverRoads() {
        val style = styleRef?.get()?.takeIf { it.isFullyLoaded } ?: return
        for ((id, z) in roadsOff) style.getLayer(id)?.maxZoom = z
        roadsOff.clear()
    }

    // ---- the basemap's lines and water names that Google's stand in for (main thread) ---------------------------------------------------

    /** The basemap's layers that are switched off, each to its own highest zoom, and the whole zoom that was done at. */
    private val waysOff = HashMap<String, Float>()
    private var waysZoom = 0

    /** The far level is the one this zoom asks for and has no gap on the screen. */
    private fun waysFill(zoom: Double, screen: GoogleAreasPlan.Box?) =
        screen != null && floor(zoom).toInt() == waysZoom && far.z == GoogleAreasPlan.tileZoom(zoom) && far.box?.contains(screen) == true

    /** At rest, once Google's are drawn: the basemap's end just past the whole zoom in use, so tiles made meanwhile still hold them. */
    private fun coverWays(map: MapLibreMap, style: Style) {
        if (waysOff.isNotEmpty() || finger || drive || SystemClock.uptimeMillis() < far.drawnAt) return
        val cam = map.cameraPosition
        waysZoom = floor(cam.zoom).toInt()
        val screen = screenOf(map, cam)
        if (!waysFill(cam.zoom, screen) || !made(far, screen, cam.zoom)) return
        val off = waysZoom + 0.001f
        for (l in style.layers) if (GoogleWays.replaces(l.id)) {
            val own = when (l) { is LineLayer -> l.maxZoom; is SymbolLayer -> l.maxZoom; else -> continue }
            if (own <= cam.zoom) continue
            waysOff[l.id] = own
            l.maxZoom = off
        }
    }

    private fun uncoverWays() {
        val style = styleRef?.get()?.takeIf { it.isFullyLoaded } ?: return
        for ((id, z) in waysOff) style.getLayer(id)?.maxZoom = z
        waysOff.clear()
    }

    // ---- the basemap's street names that Google's stand in for (main thread) -----------------------------------------------------------

    /** The basemap's name layers that are switched off, each to its own highest zoom, and the whole zoom that was done at. */
    private val namesOff = HashMap<String, Float>()
    private var namesZoom = 0

    /** The level this zoom draws its names from is the one it asks for and has no gap on the screen. */
    private fun namesFill(zoom: Double, screen: GoogleAreasPlan.Box?): Boolean {
        if (screen == null || zoom < GoogleNames.FROM || floor(zoom).toInt() != namesZoom) return false
        val z = GoogleAreasPlan.tileZoom(zoom) ?: return false
        val side = if (z >= GoogleAreasPlan.CLOSE_TILES) close else far
        return side.z == z && side.box?.contains(screen) == true
    }

    /** At rest, once Google's are drawn: the basemap's end just past the whole zoom in use. */
    private fun coverNames(map: MapLibreMap, style: Style) {
        if (namesOff.isNotEmpty() || finger || drive || !GoogleNames.enabled()) return
        val cam = map.cameraPosition
        namesZoom = floor(cam.zoom).toInt()
        val now = SystemClock.uptimeMillis()
        val screen = screenOf(map, cam)
        if (now < far.drawnAt || now < close.drawnAt || !namesFill(cam.zoom, screen)) return
        if (!made(if ((GoogleAreasPlan.tileZoom(cam.zoom) ?: return) >= GoogleAreasPlan.CLOSE_TILES) close else far, screen, cam.zoom)) return
        val off = namesZoom + 0.001f
        for (l in style.layers) if (l is SymbolLayer && GoogleNames.replaces(l.id) && l.maxZoom > cam.zoom) {
            namesOff[l.id] = l.maxZoom
            l.maxZoom = off
        }
    }

    private fun uncoverNames() {
        val style = styleRef?.get()?.takeIf { it.isFullyLoaded } ?: return
        for ((id, z) in namesOff) style.getLayer(id)?.maxZoom = z
        namesOff.clear()
    }

    // ---- what lies under Google's streets (main thread) ---------------------------------------------------------------------------------

    /** The basemap's road layers and Vela's paint that are switched off, each to its own highest zoom. */
    private val streetsOff = HashMap<String, Float>()
    /** A tile of the close level has streets as lines only: the map's own roads are needed there. */
    private var lined = false

    private fun houseLayers() = listOf(close.id(Group.HOUSE), close.id(Group.EDGE))

    /** The close level is the one this zoom asks for, has pavement and has no gap on the screen. */
    private fun streetsFill(zoom: Double, screen: GoogleAreasPlan.Box?) =
        screen != null && !lined && zoom >= GoogleStreets.FULL_ZOOM && close.z == GoogleAreasPlan.tileZoom(zoom) && close.box?.contains(screen) == true

    /** At rest, once Google's are drawn: what lies under them ends just past the whole zoom in use. */
    private fun coverStreets(map: MapLibreMap, style: Style) {
        if (streetsOff.isNotEmpty() || finger || drive || !GoogleStreets.enabled(amoled) || SystemClock.uptimeMillis() < close.drawnAt) return
        val cam = map.cameraPosition
        val screen = screenOf(map, cam)
        if (!streetsFill(cam.zoom, screen) || !GoogleStreets.stands(style) || !made(close, screen, cam.zoom)) return
        val off = floor(cam.zoom).toFloat() + 0.001f
        for (l in style.layers) if (GoogleStreets.hides(l.id) && l.maxZoom > cam.zoom) {
            streetsOff[l.id] = l.maxZoom
            l.maxZoom = off
        }
    }

    private fun uncoverStreets() {
        val style = styleRef?.get()?.takeIf { it.isFullyLoaded } ?: return
        for ((id, z) in streetsOff) style.getLayer(id)?.maxZoom = z
        streetsOff.clear()
    }

    /** [further]: zoomed out past the whole zoom it was done at, where a tile may have been made a moment before this. */
    private fun uncover(s: Side, further: Boolean) {
        val style = styleRef?.get()?.takeIf { it.isFullyLoaded } ?: return
        if (s === far) uncoverRoads()
        if (s === far) uncoverWays()
        uncoverNames()
        if (s === close) uncoverStreets()
        for ((id, z) in s.under) style.getLayer(id)?.minZoom = z
        if (further) { if (s === far) patchy = true else far.z = 0 } // the far level simply goes up again at rest
        s.under.clear()
    }

    /** Off: the map as it was. The sources stay, empty. */
    private fun drop(style: Style) {
        if (far.tiles.isEmpty() && close.tiles.isEmpty()) return
        uncover(close, further = false); uncover(far, further = false)
        GoogleRoads.drop(style)
        GoogleWays.drop(style)
        GoogleNames.drop(style)
        GoogleStreets.lower(style, houseLayers())
        GoogleStreets.drop(style)
        far.clear(); close.clear()
        val layers = style.layers
        val roads = layers.indexOfFirst { it.id.startsWith("tunnel_") || it.id.startsWith("road_") }
        runCatching {
            if (style.getLayer("building-3d") != null)
                layers.filterIndexed { i, l -> i < roads && house(l.id) }.forEach { style.removeLayer(it); style.addLayerBelow(it, "building-3d") }
            layers.filter { it.id.startsWith(PFX) }.forEach { style.removeLayer(it) }
        }.onFailure { Log.w(TAG, "drop: $it") }
        for (side in listOf(far, close)) side.made.show(emptyList())
    }
}
