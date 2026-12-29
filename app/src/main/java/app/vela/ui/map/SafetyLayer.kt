package app.vela.ui.map

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.LowDataMode
import app.vela.core.model.LatLng
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.OverviewItem
import app.vela.core.safety.OverviewTier
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyLevel
import app.vela.core.safety.SafetyOverview
import app.vela.core.safety.SafetyRepository
import app.vela.core.safety.SafetyUsLocal
import app.vela.core.safety.UsLocal
import app.vela.core.safety.UsScope
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.SymOutlined
import app.vela.ui.place.SafetyNotes
import app.vela.ui.place.SafetyOverlay
import app.vela.ui.theme.isAppInDarkTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.ceil
import kotlin.math.floor

/** The Safety map layer switch (Layers sheet tile): persisted, OFF by default, like [app.vela.ui.Traffic]. */
object SafetyLayer {
    val on = mutableStateOf(false)
    val chip = mutableStateOf(SafetyChip.ALL)
    private var inited = false

    fun ensure(context: Context) {
        if (inited) return
        inited = true
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean, src: String = "layers-tile") {
        runCatching { android.util.Log.d("VelaSafety", "layer toggle=$value src=$src") }
        ensure(context)
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
        if (!value) SafetyLayerFeed.clear() else SafetyLayerFeed.refresh()
    }

    fun setChip(c: SafetyChip) { chip.value = c }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "safety_layer"
}

enum class SafetyChip { ALL, VIOLENCE, THEFT, CAR_BREAK_INS }

/** One crime point for the heatmap: [w] is the recency weight. */
class SafetyPoint(val lat: Double, val lng: Double, val cat: SafetyCategory, val w: Double)

/** One neighborhood-level cell for the fill layer: a repository grid cell tinted by its level. */
class SafetyCell(val south: Double, val west: Double, val north: Double, val east: Double, val level: SafetyLevel, val cats: Set<SafetyCategory> = emptySet())

/** Pure layer decisions, unit-tested without Compose or MapLibre. */
object SafetyLayerLogic {
    const val MIN_ZOOM = 11.0
    const val CACHE_MS = 10 * 60_000L
    const val MAX_AREA_CELLS = 36
    const val MAX_CACHE_ENTRIES = 64

    /** Normalized heatmap alpha stops (Expression.rgba alpha is 0..1). */
    val HEAT_ALPHAS = listOf(0.0, 0.35, 0.59, 0.75, 0.86)

    /** Access-ordered map that drops the eldest entry past [max]: the feed's box cache. */
    class Lru<K, V>(private val max: Int) : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(e: Map.Entry<K, V>?): Boolean = size > max
    }

    /** Grid stride so the sampled cells never exceed [MAX_AREA_CELLS]. */
    fun strideFor(rows: Int, cols: Int): Int {
        var s = ceil(kotlin.math.sqrt((rows * cols).toDouble() / MAX_AREA_CELLS)).toInt().coerceAtLeast(1)
        while (ceil(rows.toDouble() / s) * ceil(cols.toDouble() / s) > MAX_AREA_CELLS) s++
        return s
    }

    /** True only when the wanted box changed while a pass was in flight (a failed pass must not relaunch itself). */
    fun shouldRefetch(next: DoubleArray?, startKey: String): Boolean =
        next != null && cacheKey(next) != startKey

    /** The view rounded outward to 0.05 degrees, so a small pan reuses the cache (the incident feed's shape). */
    fun roundBox(south: Double, west: Double, north: Double, east: Double): DoubleArray {
        fun f(v: Double) = floor(v * 20) / 20
        fun c(v: Double) = ceil(v * 20) / 20
        return doubleArrayOf(f(south), f(west), c(north), c(east))
    }

    fun cacheKey(box: DoubleArray): String = box.joinToString(",") { "%.2f".format(java.util.Locale.ROOT, it) }

    /**
     * True when what the pill and the layer show was computed for [answered] and the center of [next] is outside that view: the answer
     * names another place (it kept "Davis" over London), so it is dropped at once and the pill reads loading until the new view answers.
     */
    fun answerLeft(answered: DoubleArray?, next: DoubleArray): Boolean {
        if (answered == null) return false
        val lat = (next[0] + next[2]) / 2
        val lng = SafetyRepository.centerLng(next[1], next[3])
        return !(lat in answered[0]..answered[2] && SafetyRepository.lngInBox(lng, answered[1], answered[3]))
    }

    /** A reply for the view with [replyKey] is applied only while that is still the view wanted; a late reply for an earlier view is dropped. */
    fun replyCurrent(replyKey: String, wanted: DoubleArray?): Boolean = wanted != null && cacheKey(wanted) == replyKey

    /**
     * True while the view [key] failed under 10 s ago: it is not asked again until a later idle. Only that view: a move from a place without a feed
     * straight to one with a feed was held too, and as nothing moved after it the map stayed bare without a word.
     */
    fun heldAfterFailure(key: String, failedKey: String, failedMs: Long, nowMs: Long): Boolean = key == failedKey && nowMs - failedMs < 10_000L

    fun categoriesFor(chip: SafetyChip): Set<SafetyCategory> = when (chip) {
        SafetyChip.ALL -> SafetyCategory.entries.toSet()
        SafetyChip.VIOLENCE -> setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS)
        SafetyChip.THEFT -> setOf(SafetyCategory.THEFT_PERSON, SafetyCategory.BIKE_THEFT)
        SafetyChip.CAR_BREAK_INS -> setOf(SafetyCategory.VEHICLE)
    }

    /** Recency weight within the source period: 1.0 at the period end, 0.35 a year earlier, clamped. */
    fun weight(epochDay: Long, windowEndDay: Long): Double {
        val age = (windowEndDay - epochDay).coerceIn(0, 365)
        return 1.0 - 0.65 * age / 365.0
    }

    /** No fetch unless the layer is on, online, not in low data mode, not navigating and zoomed to 11 or closer. */
    fun allowed(on: Boolean, offline: Boolean, lowData: Boolean, zoom: Double, navMode: Boolean): Boolean =
        on && !offline && !lowData && !navMode && zoom >= MIN_ZOOM

    fun levelFill(level: SafetyLevel): String = when (level) {
        SafetyLevel.HIGHER -> "#F9AB00"
        SafetyLevel.HIGH -> "#F29900"
        SafetyLevel.VERY_HIGH -> "#D93025"
        SafetyLevel.NONE -> "#00000000"
    }

    /** The zoomed-out overview needs no network (everything it draws is bundled), so only the layer switch and navigation gate it. */
    fun overviewAllowed(on: Boolean, navMode: Boolean, zoom: Double): Boolean = on && !navMode && zoom < MIN_ZOOM

    /**
     * The overview ramp separates by LIGHTNESS as well as hue: pale yellow, orange, deep purple. On the dark map the old
     * yellow / orange / red pair under protanopia was one color (simulated delta E 1.6 between Low and High); this ramp keeps every
     * pair above delta E 11 under deuteranopia and protanopia, on a dark and a light map.
     */
    fun overviewFill(label: CrimeLabel): String = when (label) {
        CrimeLabel.HIGH -> SafetyPalette.HIGH
        CrimeLabel.MODERATE -> SafetyPalette.MODERATE
        else -> SafetyPalette.LOW
    }

    /** Light fills with a same-hue border: labels and roads keep their contrast (measured on the Sao Paulo and Davis fixtures). */
    fun overviewOpacity(label: CrimeLabel): Double = when (label) {
        CrimeLabel.HIGH -> 0.34
        CrimeLabel.MODERATE -> 0.30
        else -> 0.26
    }

    /** Below this zoom a large rural municipality fill is halved: the fill is a per-capita rate, so a thin-peopled area must not shout as loudly as a dense city. */
    const val MUNI_FADE_ZOOM = 7.0
    const val MUNI_FADE_FACTOR = 0.5

    /** The fill under the figures, tinted by the best coarser figure (the country's) where the view has nothing finer: faint, with a dashed border. */
    const val BACKDROP_OPACITY = 0.16

    /** What the legend names. FALLBACK ("Country figures") appears only with a regional view that has country figures under it. */
    enum class LegendEntry { LOW, MODERATE, HIGH, FALLBACK }

    fun legendEntries(tier: OverviewTier, hasBackdrop: Boolean): List<LegendEntry> =
        listOf(LegendEntry.LOW, LegendEntry.MODERATE, LegendEntry.HIGH) + if (tier == OverviewTier.CITY && hasBackdrop) listOf(LegendEntry.FALLBACK) else emptyList()

    /**
     * The US fallback tint (a city, county or state figure with no incident feed): lighter than the overview's, because a close view
     * keeps street names and labels on top of one big fill. Checked on the Davis fixture at zoom 12 on the dark and the light map: 0.10, 0.18 and 0.24 keep every street name and road readable under the tint.
     */
    fun localOpacity(label: CrimeLabel): Double = when (label) {
        CrimeLabel.HIGH -> 0.24
        CrimeLabel.MODERATE -> 0.18
        else -> 0.10
    }

    /** A chip is usable when All, or when the data on screen publishes at least one of its kinds. */
    fun chipEnabled(chip: SafetyChip, present: Set<SafetyCategory>): Boolean = chip == SafetyChip.ALL || categoriesFor(chip).any { it in present }

    /** The chip that draws: a chosen chip whose kinds the screen's data lacks falls back to All (the chip itself shows disabled). */
    fun effectiveChip(chip: SafetyChip, present: Set<SafetyCategory>): SafetyChip = if (chipEnabled(chip, present)) chip else SafetyChip.ALL

    /** True when at least one point or cell touches the visible box (west greater than east crosses the antimeridian). */
    fun anyInView(points: List<SafetyPoint>, cells: List<SafetyCell>, south: Double, west: Double, north: Double, east: Double): Boolean =
        points.any { it.lat in south..north && SafetyRepository.lngInBox(it.lng, west, east) } ||
            cells.any { it.north >= south && it.south <= north && (SafetyRepository.lngInBox(it.west, west, east) || SafetyRepository.lngInBox(it.east, west, east) || SafetyRepository.lngInBox(west, it.west, it.east)) }

    /** Hit test for a tap: only points and cells the current chip shows can catch it. */
    fun tapHit(points: List<SafetyPoint>, cells: List<SafetyCell>, lat: Double, lng: Double, chip: SafetyChip): Boolean {
        val cats = categoriesFor(chip)
        val nearPoint = points.any { it.cat in cats && kotlin.math.abs(it.lat - lat) < 0.006 && SafetyRepository.lngDelta(it.lng, lng) < 0.006 }
        val inCell = cells.any { (chip == SafetyChip.ALL || it.cats.any { c -> c in cats }) && lat in it.south..it.north && SafetyRepository.lngInBox(lng, it.west, it.east) }
        return nearPoint || inCell
    }
}

/**
 * The view's safety data, fetched only when the map settles with the layer on (no timer, one pass at a
 * time, rounded-box cache of 10 minutes). Point sources draw a heatmap; area sources are sampled on the
 * repository grid and draw as tinted cells. Nothing is drawn where a source has no data.
 */
object SafetyLayerFeed {
    val points = mutableStateOf<List<SafetyPoint>>(emptyList())
    val cells = mutableStateOf<List<SafetyCell>>(emptyList())

    /** The zoomed-out level on screen: countries or cities and municipalities (bundled); null at a close view. */
    class Overview(val tier: OverviewTier, val items: List<OverviewItem>, val backdrop: List<OverviewItem> = emptyList())
    val overview = mutableStateOf<Overview?>(null)

    /** Set while a close view with no incident feed draws its bundled US city, county or state figure: the pill then says which. */
    val local = mutableStateOf<UsLocal?>(null)

    /** The kinds the data on screen publishes: a chip with none of them is shown disabled. */
    val present = mutableStateOf<Set<SafetyCategory>>(emptySet())

    /** Set (to the country's name) while a close view got nothing drawable, so the pill can say what figures apply instead of a blank map. */
    val detailEmpty = mutableStateOf<String?>(null)

    /** True while a close-view pass is in flight, so a slow source reads as loading, never as an empty layer. */
    val loading = mutableStateOf(false)

    /** Set when the close view's source answered but nothing in the visible map is above typical: the pill says so instead of leaving a bare map. */
    val quiet = mutableStateOf(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private class Cached(val atMs: Long, val points: List<SafetyPoint>, val cells: List<SafetyCell>)
    private val lock = Any()
    private val cache = SafetyLayerLogic.Lru<String, Cached>(SafetyLayerLogic.MAX_CACHE_ENTRIES)
    private var job: Job? = null
    private var gen = 0 // guarded by lock: a pass only applies when it still owns its generation
    @Volatile private var lastViewport: DoubleArray? = null // south, west, north, east, zoom, offline, navMode
    @Volatile private var wanted: DoubleArray? = null
    @Volatile private var running = false
    @Volatile private var lastKey = ""
    @Volatile private var answeredBox: DoubleArray? = null // the view the pill, local figure and layer on screen were computed for
    @Volatile private var lastFailMs = 0L
    @Volatile private var lastFailKey = ""

    fun allowedNow(zoom: Double, offline: Boolean, navMode: Boolean): Boolean =
        SafetyLayerLogic.allowed(SafetyLayer.on.value, offline || SafetyNotes.offline.value, LowDataMode.enabled, zoom, navMode)

    fun clear() {
        val j: Job?
        synchronized(lock) {
            wanted = null
            j = job; job = null
            lastKey = ""
            answeredBox = null
            gen++
        }
        j?.cancel()
        if (points.value.isNotEmpty()) points.value = emptyList()
        if (cells.value.isNotEmpty()) cells.value = emptyList()
        if (overview.value != null) overview.value = null
        if (local.value != null) local.value = null
        if (present.value.isNotEmpty()) present.value = emptySet()
        if (detailEmpty.value != null) detailEmpty.value = null
        if (loading.value) loading.value = false
        if (quiet.value) quiet.value = false
    }

    /** One place for every close-view publish, so the chips' enabled set and the empty note never drift from what is drawn. */
    private fun publish(p: List<SafetyPoint>, c: List<SafetyCell>, box: DoubleArray, failed: Boolean = false) {
        val v = lastViewport
        quiet.value = !failed && v != null && !SafetyLayerLogic.anyInView(p, c, v[0], v[1], v[2], v[3])
        answeredBox = box
        points.value = p; cells.value = c
        loading.value = false
        if (overview.value != null) overview.value = null
        if (local.value != null) local.value = null
        present.value = p.mapTo(HashSet()) { it.cat } + c.flatMap { it.cats }
        runCatching { android.util.Log.i("VelaSafety", "layer close view points=${p.size} cells=${c.size} cats=${present.value.map { it.key }.sorted()}") }
        detailEmpty.value = if (failed && p.isEmpty() && c.isEmpty()) {
            SafetyOverview.countryNameAt(LatLng((box[0] + box[2]) / 2, SafetyRepository.centerLng(box[1], box[3]))) ?: ""
        } else null
    }

    /**
     * A close view with no incident feed: the bundled US city, county or state figure the view center is in, tinted by its own level.
     */
    private fun localFor(south: Double, west: Double, north: Double, east: Double): UsLocal? =
        runCatching { SafetyUsLocal.at(LatLng((south + north) / 2, SafetyRepository.centerLng(west, east))) }.getOrNull()

    private fun publishLocal(l: UsLocal, box: DoubleArray) {
        answeredBox = box
        points.value = emptyList(); cells.value = emptyList()
        loading.value = false; quiet.value = false; detailEmpty.value = null
        local.value = l
        overview.value = Overview(OverviewTier.CITY, listOf(l.item))
        present.value = l.chipCategories
        runCatching { android.util.Log.i("VelaSafety", "layer local scope=${l.scope.word} label=${l.label.name.lowercase()} year=${l.year} cats=${l.chipCategories.map { it.key }.sorted()}") }
        if (!allowedNow(SafetyLayerLogic.MIN_ZOOM, offline = false, navMode = false)) return
        // The figure is on screen as a circle at once; the city's own boundary takes its place when it is known.
        val g = synchronized(lock) { gen }
        scope.launch {
            val rings = withContext(Dispatchers.IO) { runCatching { SafetyNotes.usOutlines.rings(l) }.getOrDefault(emptyList()) }
            if (rings.isEmpty()) return@launch
            synchronized(lock) {
                if (g != gen || local.value !== l || !SafetyLayer.on.value) return@launch
                val o = l.item
                val item = OverviewItem(o.name, o.lat, o.lng, o.radiusKm, rings, o.label, o.byCategory, o.year, local = true)
                local.value = UsLocal(l.scope, l.name, l.label, l.year, item, l.chipCategories)
                overview.value = Overview(OverviewTier.CITY, listOf(item))
            }
        }
    }

    /** The zoomed-out view: bundled items for the box, computed off the main thread; a newer view or a close view drops a stale pass. */
    private fun showOverview(tier: OverviewTier, south: Double, west: Double, north: Double, east: Double) {
        val g: Int
        val j: Job?
        synchronized(lock) {
            job?.cancel(); j = job; job = null
            wanted = null; running = false; lastKey = ""
            gen++; g = gen
        }
        j?.cancel()
        if (points.value.isNotEmpty()) points.value = emptyList()
        if (cells.value.isNotEmpty()) cells.value = emptyList()
        detailEmpty.value = null
        local.value = null
        loading.value = false
        scope.launch {
            var shown = tier
            // The district areas: off until somebody has seen them on a phone (`adb shell setprop debug.vela.tune.safetyDistricts 1`).
            val districts = app.vela.ui.AppTune.on("safetyDistricts", false)
            var items = SafetyOverview.items(shown, south, west, north, east, districts)
            // No bundled city in a regional view: fall back to the countries in view, then to the country under the view center.
            if (items.isEmpty() && shown == OverviewTier.CITY) {
                shown = OverviewTier.COUNTRY
                items = SafetyOverview.items(shown, south, west, north, east)
                if (items.isEmpty()) items = listOfNotNull(SafetyOverview.centerCountryItem(south, west, north, east))
            }
            val back = SafetyOverview.backdrop(south, west, north, east, if (shown == OverviewTier.CITY) SafetyOverview.BACKDROP_POINTS else SafetyOverview.COUNTRY_POINTS)
            synchronized(lock) {
                if (g != gen || !SafetyLayer.on.value) return@launch
                runCatching { android.util.Log.i("VelaSafety", "layer overview tier=${shown.name.lowercase()} items=${items.size} polygons=${items.count { it.rings.isNotEmpty() }} circles=${items.count { it.rings.isEmpty() && !it.dot }} dots=${items.count { it.dot }} backdrop=${back.size}") }
                overview.value = Overview(shown, items, back)
                present.value = SafetyOverview.categoriesIn(items)
            }
        }
    }

    fun refresh() {
        val v = lastViewport ?: return
        onViewport(v[0], v[1], v[2], v[3], v[4], v[5] == 1.0, v.size > 6 && v[6] == 1.0)
    }

    fun onViewport(south: Double, west: Double, north: Double, east: Double, zoom: Double, offline: Boolean, navMode: Boolean) {
        lastViewport = doubleArrayOf(south, west, north, east, zoom, if (offline) 1.0 else 0.0, if (navMode) 1.0 else 0.0)
        val tier = if (SafetyLayerLogic.overviewAllowed(SafetyLayer.on.value, navMode, zoom)) SafetyOverview.tierFor(zoom, SafetyLayerLogic.MIN_ZOOM) else null
        if (tier != null) { showOverview(tier, south, west, north, east); return }
        if (!allowedNow(zoom, offline, navMode)) {
            clear()
            // A close view that cannot fetch (offline, low data) still says which figures apply, never a blank map.
            if (SafetyLayer.on.value && !navMode) {
                val l = localFor(south, west, north, east)
                if (l != null) publishLocal(l, doubleArrayOf(south, west, north, east))
                else detailEmpty.value = SafetyOverview.countryNameAt(LatLng((south + north) / 2, SafetyRepository.centerLng(west, east))) ?: ""
            }
            return
        }
        if (overview.value != null && local.value == null) overview.value = null
        val box = SafetyLayerLogic.roundBox(south, west, north, east)
        if (SafetyLayerLogic.answerLeft(answeredBox, box)) dropAnswer()
        synchronized(lock) {
            if (wanted?.let { SafetyLayerLogic.cacheKey(it) } != SafetyLayerLogic.cacheKey(box)) {
                job?.cancel(); job = null
                running = false; gen++
            }
            wanted = box
        }
        pass()
    }

    /** The view moved out of the area the shown answer was computed for: nothing of it stays on screen (the pill reads loading until the new view answers). */
    private fun dropAnswer() {
        answeredBox = null
        if (points.value.isNotEmpty()) points.value = emptyList()
        if (cells.value.isNotEmpty()) cells.value = emptyList()
        if (overview.value != null) overview.value = null
        if (local.value != null) local.value = null
        if (present.value.isNotEmpty()) present.value = emptySet()
        if (detailEmpty.value != null) detailEmpty.value = null
        if (quiet.value) quiet.value = false
        lastKey = ""
    }

    private fun pass() {
        val box: DoubleArray
        val key: String
        val g: Int
        synchronized(lock) {
            box = wanted ?: return
            key = SafetyLayerLogic.cacheKey(box)
            if (running || key == lastKey) return
            if (cache[key] == null && SafetyLayerLogic.heldAfterFailure(key, lastFailKey, lastFailMs, System.currentTimeMillis())) return
            cache[key]?.takeIf { System.currentTimeMillis() - it.atMs < SafetyLayerLogic.CACHE_MS }?.let {
                publish(it.points, it.cells, box); lastKey = key; return
            }
            running = true; g = gen
            loading.value = true
        }
        val j = scope.launch {
            try {
                val got = fetch(box)
                currentCoroutineContext().ensureActive()
                synchronized(lock) {
                    if (g != gen) return@launch
                    val cur = wanted ?: return@launch
                    if (!SafetyLayerLogic.replyCurrent(key, cur) || !SafetyLayer.on.value) return@launch
                    if (got == null) {
                        lastKey = ""
                        lastFailMs = System.currentTimeMillis(); lastFailKey = key
                        val l = localFor(box[0], box[1], box[2], box[3])
                        if (l != null) publishLocal(l, box) else publish(emptyList(), emptyList(), box, failed = true)
                    } else {
                        cache[key] = Cached(System.currentTimeMillis(), got.first, got.second)
                        publish(got.first, got.second, box); lastKey = key
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failed pass draws nothing, never a quiet-looking map; the next settle retries.
                synchronized(lock) {
                    if (g != gen) return@launch
                    val cur = wanted ?: return@launch
                    if (SafetyLayerLogic.cacheKey(cur) != key) return@launch
                    lastKey = ""
                    lastFailMs = System.currentTimeMillis(); lastFailKey = key
                    val l = localFor(box[0], box[1], box[2], box[3])
                    if (l != null) publishLocal(l, box) else publish(emptyList(), emptyList(), box, failed = true)
                }
            } finally {
                synchronized(lock) { if (g == gen) running = false }
            }
            if (g == gen) {
                val next = wanted
                if (SafetyLayerLogic.shouldRefetch(next, key)) pass()
            }
        }
        synchronized(lock) { job = j }
    }

    /** Null when the load failed (or nothing covers the box): never cached, so the next settle retries. */
    private suspend fun fetch(box: DoubleArray): Pair<List<SafetyPoint>, List<SafetyCell>>? {
        val data = withContext(Dispatchers.IO) { SafetyNotes.repository.layerData(box[0], box[1], box[2], box[3]) }
            ?: return null
        return when (data) {
            is SafetyRepository.LayerData.Points -> data.records.map {
                SafetyPoint(it.lat, it.lng, it.category, SafetyLayerLogic.weight(it.epochDay, data.windowEndDay))
            } to emptyList()
            is SafetyRepository.LayerData.Area -> emptyList<SafetyPoint>() to sampleCells(box)
        }
    }

    /** Area sources have no polygons: sample the view on the repository grid and tint each elevated cell. */
    private suspend fun sampleCells(box: DoubleArray): List<SafetyCell> {
        currentCoroutineContext().ensureActive()
        val step = SafetyRepository.CELL_DEG
        val cols = ceil(SafetyRepository.boxWidthDeg(box[1], box[3]) / step).toInt().coerceAtLeast(1)
        val rows = ceil((box[2] - box[0]) / step).toInt().coerceAtLeast(1)
        val stride = SafetyLayerLogic.strideFor(rows, cols)
        val out = ArrayList<SafetyCell>()
        var r = 0
        while (r < rows) {
            var c = 0
            while (c < cols) {
                currentCoroutineContext().ensureActive()
                val s = box[0] + r * step; val w = SafetyRepository.normLng(box[1] + c * step)
                val a = withContext(Dispatchers.IO) {
                    runCatching { SafetyNotes.repository.assess(LatLng(s + step / 2, w + step / 2)) }.getOrNull()
                }
                if (a != null && a.topLevel != SafetyLevel.NONE) {
                    out += SafetyCell(s, w, s + step * stride, SafetyRepository.normLng(w + step * stride), a.topLevel, a.notices.map { it.category }.toSet())
                }
                c += stride
            }
            r += stride
        }
        return out
    }
}

private const val SAFETY_SRC = "vela-safety-src"
private const val SAFETY_HEAT = "vela-safety-heat"
private const val SAFETY_AREA_SRC = "vela-safety-area-src"
private const val SAFETY_FILL = "vela-safety-fill"
private var lastSafetyKey = 0

/** Keeps the safety source and layers in step with the feed, the chip and the style (the incident layer's shape). */
@Composable
@androidx.compose.runtime.NonRestartableComposable
internal fun SafetyLayerEffects(styleRefState: MutableState<Style?>, safetyOn: Boolean, navMode: Boolean) {
    val ctx = LocalContext.current
    SafetyLayer.ensure(ctx)
    LaunchedEffect(safetyOn, navMode) {
        if (safetyOn && !navMode) SafetyLayerFeed.refresh()
        snapshotFlow { Triple(styleRefState.value, SafetyLayerFeed.points.value, SafetyLayerFeed.cells.value to SafetyLayer.chip.value) }
            .collect { (style, pts, clsChip) ->
                if (style == null) return@collect
                val cats = SafetyLayerLogic.categoriesFor(clsChip.second)
                val cls = clsChip.first.filter { clsChip.second == SafetyChip.ALL || it.cats.any { c -> c in cats } }
                runCatching { ensureSafetyLayers(style, if (safetyOn && !navMode) pts else emptyList(), if (safetyOn && !navMode) cls else emptyList()) }
            }
    }
    LaunchedEffect(safetyOn, navMode) {
        snapshotFlow { SafetyLayer.chip.value }.collect { chip ->
            val style = styleRefState.value ?: return@collect
            runCatching { applySafetyFilter(style, chip) }
        }
    }
    // The zoomed-out level (countries, cities, municipalities): its own source and layers, redrawn per view and chip.
    val mapDark = app.vela.ui.theme.isMapDark()
    LaunchedEffect(safetyOn, navMode, mapDark) {
        snapshotFlow { Triple(styleRefState.value, SafetyLayerFeed.overview.value, SafetyLayer.chip.value to SafetyLayerFeed.present.value) }
            .collect { (style, ov, chipPresent) ->
                if (style == null) return@collect
                val chip = SafetyLayerLogic.effectiveChip(chipPresent.first, chipPresent.second)
                runCatching { ensureOverviewLayers(style, if (safetyOn && !navMode) ov else null, chip, mapDark) }
            }
    }
}

private const val OV_POLY_SRC = "vela-safety-ov-poly"
private const val OV_PT_SRC = "vela-safety-ov-pt"
private const val OV_FILL = "vela-safety-ov-fill"
private const val OV_LINE = "vela-safety-ov-line"
private const val OV_BACK_SRC = "vela-safety-ov-back"
private const val OV_BACK_FILL = "vela-safety-ov-back-fill"
private const val OV_BACK_LINE = "vela-safety-ov-back-line"
private const val OV_CIRC_SRC = "vela-safety-ov-circ"
private const val OV_CIRC_FILL = "vela-safety-ov-circ-fill"
private const val OV_CIRC_LINE = "vela-safety-ov-circ-line"
private const val OV_DOT = "vela-safety-ov-dot"
private const val OV_LABEL = "vela-safety-ov-label"
private const val OV_DOT_LABEL = "vela-safety-ov-dot-label"

private fun ensureOverviewLayers(style: Style, ov: SafetyLayerFeed.Overview?, chip: SafetyChip, dark: Boolean) {
    if (ov == null || ov.items.isEmpty()) {
        val drawn = style.getLayer(OV_FILL) != null
        listOf(OV_LABEL, OV_DOT_LABEL, OV_DOT, OV_CIRC_LINE, OV_CIRC_FILL, OV_LINE, OV_FILL, OV_BACK_LINE, OV_BACK_FILL).forEach { id -> if (style.getLayer(id) != null) runCatching { style.removeLayer(id) } }
        // Kept and emptied, not removed: a removed source may still have a setGeoJson in flight (put() below takes an existing source).
        if (drawn) listOf(OV_POLY_SRC, OV_PT_SRC, OV_CIRC_SRC, OV_BACK_SRC).forEach { id -> style.emptyKeepingGeoJson(id) }
        return
    }
    val cats = if (chip == SafetyChip.ALL) null else SafetyLayerLogic.categoriesFor(chip)
    val polys = ArrayList<Feature>()
    val circles = ArrayList<Feature>()
    val back = ArrayList<Feature>()
    val pts = ArrayList<Feature>()
    fun ringFeature(ring: DoubleArray, color: String, o: Double, o5: Double) =
        Feature.fromGeometry(Polygon.fromLngLats(listOf((0 until ring.size / 2).map { Point.fromLngLat(ring[2 * it + 1], ring[2 * it]) }))).apply {
            addStringProperty("c", color); addNumberProperty("o", o); addNumberProperty("o5", o5)
        }
    for (item in ov.backdrop) {
        val label = SafetyOverview.labelUnder(item, cats) ?: continue
        // Under finer figures the country's land is a faint backdrop; in the country view it is the figure itself.
        val o = if (ov.tier == OverviewTier.COUNTRY) SafetyLayerLogic.overviewOpacity(label) else SafetyLayerLogic.BACKDROP_OPACITY
        for (ring in item.polygons()) back += ringFeature(ring, SafetyLayerLogic.overviewFill(label), o, o)
    }
    for (item in ov.items) {
        val label = SafetyOverview.labelUnder(item, cats) ?: continue
        val color = SafetyLayerLogic.overviewFill(label)
        val circle = item.rings.isEmpty() && !item.dot && !item.local
        for (ring in item.polygons()) {
            val o = if (item.local) SafetyLayerLogic.localOpacity(label) else if (circle) 0.6 else SafetyLayerLogic.overviewOpacity(label)
            val o5 = if (item.rings.isNotEmpty() && !item.dot && !item.local) o * SafetyLayerLogic.MUNI_FADE_FACTOR else o
            (if (circle) circles else polys) += ringFeature(ring, color, o, o5)
        }
        pts += Feature.fromGeometry(Point.fromLngLat(item.lng, item.lat)).apply {
            addStringProperty("name", item.name); addStringProperty("c", color); addNumberProperty("dot", if (item.dot) 1 else 0)
        }
    }
    val polyFc = FeatureCollection.fromFeatures(polys)
    val ptFc = FeatureCollection.fromFeatures(pts)
    fun put(id: String, fc: FeatureCollection) { style.getSourceAs<GeoJsonSource>(id)?.setGeoJson(fc) ?: style.addSource(GeoJsonSource(id, fc)) }
    put(OV_BACK_SRC, FeatureCollection.fromFeatures(back)); put(OV_POLY_SRC, polyFc); put(OV_CIRC_SRC, FeatureCollection.fromFeatures(circles)); put(OV_PT_SRC, ptFc)
    if (style.getLayer(OV_FILL) == null) {
        val shading = ArrayList<org.maplibre.android.style.layers.Layer>()
        val dashed = PropertyFactory.lineDasharray(arrayOf(2f, 2f))
        // Bottom to top: country figures (faint, dashed border), municipality fills (halved below MUNI_FADE_ZOOM), their borders, then city circles by population.
        shading.add(FillLayer(OV_BACK_FILL, OV_BACK_SRC).withProperties(PropertyFactory.fillColor(Expression.toColor(Expression.get("c"))), PropertyFactory.fillOpacity(Expression.get("o"))))
        shading.add(LineLayer(OV_BACK_LINE, OV_BACK_SRC).withProperties(PropertyFactory.lineColor(Expression.toColor(Expression.get("c"))), PropertyFactory.lineWidth(1.2f), PropertyFactory.lineOpacity(0.7f), dashed))
        shading.add(FillLayer(OV_FILL, OV_POLY_SRC).withProperties(
            PropertyFactory.fillColor(Expression.toColor(Expression.get("c"))),
            PropertyFactory.fillOpacity(Expression.interpolate(Expression.linear(), Expression.zoom(),
                Expression.stop(SafetyLayerLogic.MUNI_FADE_ZOOM - 1.5, Expression.get("o5")), Expression.stop(SafetyLayerLogic.MUNI_FADE_ZOOM, Expression.get("o")))),
        ))
        shading.add(LineLayer(OV_LINE, OV_POLY_SRC).withProperties(PropertyFactory.lineColor(Expression.toColor(Expression.get("c"))), PropertyFactory.lineWidth(0.8f), PropertyFactory.lineOpacity(0.7f)))
        shading.add(FillLayer(OV_CIRC_FILL, OV_CIRC_SRC).withProperties(PropertyFactory.fillColor(Expression.toColor(Expression.get("c"))), PropertyFactory.fillOpacity(Expression.get("o"))))
        shading.add(LineLayer(OV_CIRC_LINE, OV_CIRC_SRC).withProperties(PropertyFactory.lineColor(Expression.toColor(Expression.get("c"))), PropertyFactory.lineWidth(1.2f), PropertyFactory.lineOpacity(0.9f)))
        placeShading(style, shading)
    }
    val ink = if (dark) "#E8EAED" else "#202124"
    val halo = if (dark) "#202124" else "#FFFFFF"
    // Placed one by one: each new layer changes the stack the next one is placed in.
    fun name(layer: org.maplibre.android.style.layers.Layer) = style.place(layer, MapLayerOrder.drawingLabels(StyleStack(style)))
    if (style.getLayer(OV_DOT) == null) {
        name(
            CircleLayer(OV_DOT, OV_PT_SRC).withFilter(Expression.eq(Expression.get("dot"), Expression.literal(1))).withProperties(
                PropertyFactory.circleRadius(7f),
                PropertyFactory.circleColor(Expression.toColor(Expression.get("c"))),
                PropertyFactory.circleOpacity(0.9f),
                PropertyFactory.circleStrokeColor(ink),
                PropertyFactory.circleStrokeWidth(1.2f),
            ),
        )
    }
    if (style.getLayer(OV_DOT_LABEL) == null) {
        // Country dots are named even where the basemap's own labels already crowd the spot.
        name(
            SymbolLayer(OV_DOT_LABEL, OV_PT_SRC).withFilter(Expression.eq(Expression.get("dot"), Expression.literal(1))).withProperties(
                PropertyFactory.textField(Expression.get("name")),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(12f),
                PropertyFactory.textColor(ink),
                PropertyFactory.textHaloColor(halo),
                PropertyFactory.textHaloWidth(1.4f),
                PropertyFactory.textAllowOverlap(false),
                PropertyFactory.textPadding(4f),
                PropertyFactory.textAnchor(org.maplibre.android.style.layers.Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, 0.8f)),
            ),
        )
    }
    if (style.getLayer(OV_LABEL) == null) {
        name(
            SymbolLayer(OV_LABEL, OV_PT_SRC).withFilter(Expression.eq(Expression.get("dot"), Expression.literal(0))).withProperties(
                PropertyFactory.textField(Expression.get("name")),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(12f),
                PropertyFactory.textColor(ink),
                PropertyFactory.textHaloColor(halo),
                PropertyFactory.textHaloWidth(1.4f),
                PropertyFactory.textOptional(true),
                PropertyFactory.textAnchor(org.maplibre.android.style.layers.Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, 0.6f)),
            ),
        )
    } else {
        listOf(OV_LABEL, OV_DOT_LABEL).forEach { id -> (style.getLayer(id) as? SymbolLayer)?.setProperties(PropertyFactory.textColor(ink), PropertyFactory.textHaloColor(halo)) }
        (style.getLayer(OV_DOT) as? CircleLayer)?.setProperties(PropertyFactory.circleStrokeColor(ink))
    }
}

private fun safetyFilter(chip: SafetyChip): Expression {
    val keys = SafetyLayerLogic.categoriesFor(chip).map { it.key }
    return Expression.`in`(Expression.get("cat"), Expression.literal(keys.toTypedArray()))
}

private fun applySafetyFilter(style: Style, chip: SafetyChip) {
    // Points filter in the layer (no refetch); area cells are filtered in the effect, their level is per-cell.
    (style.getLayer(SAFETY_HEAT) as? HeatmapLayer)?.setFilter(safetyFilter(chip))
}

/** Adds [layers], bottom to top, where [MapLayerOrder.shapes] puts a shading: over the roads and any imagery, under the route and every label. */
private fun placeShading(style: Style, layers: List<org.maplibre.android.style.layers.Layer>) {
    var slot = MapLayerOrder.shapes(StyleStack(style))
    for (layer in layers) {
        style.place(layer, slot)
        if (slot is MapLayerOrder.Slot.Above) slot = MapLayerOrder.Slot.Above(layer.id)
    }
}

private fun ensureSafetyLayers(style: Style, pts: List<SafetyPoint>, cls: List<SafetyCell>) {
    val heatSrc = style.getSourceAs<GeoJsonSource>(SAFETY_SRC)
    val areaSrc = style.getSourceAs<GeoJsonSource>(SAFETY_AREA_SRC)
    if (pts.isEmpty() && cls.isEmpty()) {
        listOf(SAFETY_HEAT, SAFETY_FILL).forEach { id -> if (style.getLayer(id) != null) runCatching { style.removeLayer(id) } }
        // Kept and emptied, not removed: a removed source may still have a setGeoJson in flight (the upload below takes an existing source).
        if (lastSafetyKey != 0) { listOf(SAFETY_SRC, SAFETY_AREA_SRC).forEach { id -> style.emptyKeepingGeoJson(id) } }
        lastSafetyKey = 0
        return
    }
    val key = pts.fold(pts.size) { a, p -> ((a * 31 + p.cat.ordinal) * 31 + p.lat.hashCode()) * 31 + p.lng.hashCode() } +
        cls.fold(cls.size) { a, c -> ((a * 31 + c.level.ordinal) * 31 + c.south.hashCode()) * 31 + c.west.hashCode() }
    if (heatSrc == null || key != lastSafetyKey) {
        val heatFc = FeatureCollection.fromFeatures(pts.map { p ->
            Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).apply {
                addStringProperty("cat", p.cat.key); addNumberProperty("w", p.w)
            }
        })
        if (heatSrc == null) style.addSource(GeoJsonSource(SAFETY_SRC, heatFc)) else heatSrc.setGeoJson(heatFc)
        val areaFc = FeatureCollection.fromFeatures(cls.map { c ->
            val ring = listOf(
                Point.fromLngLat(c.west, c.south), Point.fromLngLat(c.east, c.south),
                Point.fromLngLat(c.east, c.north), Point.fromLngLat(c.west, c.north), Point.fromLngLat(c.west, c.south),
            )
            Feature.fromGeometry(Polygon.fromLngLats(listOf(ring))).apply {
                addStringProperty("cat", "")
                addStringProperty("c", SafetyLayerLogic.levelFill(c.level))
                addNumberProperty("lvl", c.level.ordinal)
            }
        })
        if (areaSrc == null) style.addSource(GeoJsonSource(SAFETY_AREA_SRC, areaFc)) else areaSrc.setGeoJson(areaFc)
        lastSafetyKey = key
    }
    if (style.getLayer(SAFETY_FILL) == null && cls.isNotEmpty()) {
        val layer = FillLayer(SAFETY_FILL, SAFETY_AREA_SRC).withProperties(
            PropertyFactory.fillColor(Expression.toColor(Expression.get("c"))),
            PropertyFactory.fillOpacity(0.45f),
        )
        placeShading(style, listOf(layer))
        applySafetyFilter(style, SafetyLayer.chip.value)
    }
    if (style.getLayer(SAFETY_HEAT) == null && pts.isNotEmpty()) {
        val layer = HeatmapLayer(SAFETY_HEAT, SAFETY_SRC).withProperties(
            PropertyFactory.heatmapWeight(Expression.get("w")),
            PropertyFactory.heatmapIntensity(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(11, 0.6), Expression.stop(15, 1.3))),
            PropertyFactory.heatmapRadius(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(11, 18), Expression.stop(15, 44))),
            PropertyFactory.heatmapOpacity(0.55f),
            PropertyFactory.heatmapColor(
                Expression.interpolate(
                    Expression.linear(), Expression.heatmapDensity(),
                    Expression.stop(0, Expression.rgba(0, 0, 0, SafetyLayerLogic.HEAT_ALPHAS[0])),
                    Expression.stop(0.25, Expression.rgba(249, 171, 0, SafetyLayerLogic.HEAT_ALPHAS[1])),
                    Expression.stop(0.55, Expression.rgba(242, 153, 0, SafetyLayerLogic.HEAT_ALPHAS[2])),
                    Expression.stop(0.8, Expression.rgba(232, 113, 10, SafetyLayerLogic.HEAT_ALPHAS[3])),
                    Expression.stop(1, Expression.rgba(217, 48, 37, SafetyLayerLogic.HEAT_ALPHAS[4])),
                ),
            ),
        )
        // Above the area fill, still under the route and the labels.
        if (style.getLayer(SAFETY_FILL) != null) style.addLayerAbove(layer, SAFETY_FILL) else placeShading(style, listOf(layer))
        applySafetyFilter(style, SafetyLayer.chip.value)
    }
}

/** A tap on the shaded map opens the safety page for that spot. True when the tap hit the shading. */
internal object SafetyLayerTap {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun handle(map: org.maplibre.android.maps.MapLibreMap, box: android.graphics.RectF, tapped: LatLng, navMode: Boolean): Boolean {
        if (!SafetyLayer.on.value || navMode) return false
        if (map.style?.getLayer(SAFETY_HEAT) == null && map.style?.getLayer(SAFETY_FILL) == null) return false
        // Heat layers are not reliably queryable, so the hit test reads the feed: a point near the tap, or a tinted cell holding it.
        if (!SafetyLayerLogic.tapHit(SafetyLayerFeed.points.value, SafetyLayerFeed.cells.value, tapped.lat, tapped.lng, SafetyLayer.chip.value)) return false
        scope.launch {
            val a = runCatching { SafetyNotes.assess(tapped) }.getOrNull() ?: return@launch
            SafetyOverlay.show(a, "This spot", tapped)
        }
        return true
    }
}

/** The chip row shown only while the layer is on: All, Violence, Theft, Car break-ins (the map chips' style), with the legend or pill under it. */
@Composable
internal fun SafetyLayerChips(modifier: Modifier = Modifier) {
    if (!SafetyLayer.on.value) return
    val ctx = LocalContext.current
    SafetyLayer.ensure(ctx)
    val dark = isAppInDarkTheme()
    val sel = if (dark) Color(0xFF8AB4F8) else Color(0xFF1A73E8)
    val chips = listOf(
        SafetyChip.ALL to stringResource(R.string.safety_chip_all),
        SafetyChip.VIOLENCE to stringResource(R.string.safety_chip_violence),
        SafetyChip.THEFT to stringResource(R.string.safety_chip_theft),
        SafetyChip.CAR_BREAK_INS to stringResource(R.string.safety_chip_car),
    )
    val present = SafetyLayerFeed.present.value
    // Until a view has answered, every chip stays usable: a disabled flash while loading would read as "no data".
    val known = SafetyLayerFeed.overview.value != null || SafetyLayerFeed.detailEmpty.value != null || present.isNotEmpty()
    val drawn = if (known) SafetyLayerLogic.effectiveChip(SafetyLayer.chip.value, present) else SafetyLayer.chip.value
    Column(modifier) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            chips.forEach { (chip, label) ->
                val picked = drawn == chip
                val enabled = !known || SafetyLayerLogic.chipEnabled(chip, present)
                Surface(
                    onClick = { SafetyLayer.setChip(chip) },
                    enabled = enabled,
                    shape = CircleShape,
                    color = if (dark) Color(0xFF393939) else MaterialTheme.colorScheme.surfaceContainerLowest,
                    contentColor = if (picked) sel else MaterialTheme.colorScheme.onSurface,
                    border = when {
                        picked -> BorderStroke(1.5.dp, sel)
                        dark -> BorderStroke(1.dp, Color(0xFF191A1C))
                        else -> null
                    },
                    shadowElevation = if (dark) 0.dp else 2.dp,
                    modifier = Modifier.height(36.dp).alpha(if (enabled) 1f else 0.4f).dpadHighlight(CircleShape),
                ) {
                    Row(Modifier.padding(start = 8.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (chip == SafetyChip.ALL) {
                            Icon(SymOutlined.Shield, contentDescription = null, modifier = Modifier.size(18.dp), tint = if (picked) sel else MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = if (picked) FontWeight.Medium else FontWeight.Normal, maxLines = 1)
                    }
                }
            }
        }
        SafetyLegend(dark)
    }
}

/** Under the chips: the legend of the zoomed-out tints, or the pill when a view has nothing to draw (never a silent blank). */
@Composable
private fun SafetyLegend(dark: Boolean) {
    val ov = SafetyLayerFeed.overview.value
    val country = SafetyLayerFeed.detailEmpty.value
    val local = SafetyLayerFeed.local.value
    val text: String
    val swatches: Boolean
    when {
        ov != null && ov.items.isEmpty() -> { text = stringResource(R.string.safety_ov_zoom); swatches = false }
        ov == null && SafetyLayerFeed.quiet.value && !SafetyLayerFeed.loading.value -> { text = stringResource(R.string.safety_ov_quiet); swatches = false }
        ov == null && SafetyLayerFeed.loading.value -> { text = stringResource(R.string.safety_ov_loading); swatches = false }
        local != null -> {
            val level = stringResource(when (local.label) { CrimeLabel.HIGH -> R.string.safety_ov_high; CrimeLabel.MODERATE -> R.string.safety_ov_moderate; else -> R.string.safety_ov_low })
            val scopeWord = stringResource(when (local.scope) { UsScope.CITY -> R.string.safety_local_city; UsScope.COUNTY -> R.string.safety_local_county; UsScope.STATE -> R.string.safety_local_state })
            text = stringResource(R.string.safety_local_pill, local.name, level, scopeWord, local.year); swatches = false
        }
        ov != null -> {
            text = stringResource(if (ov.tier == OverviewTier.COUNTRY) R.string.safety_ov_country_rate else if (ov.items.any { it.district }) R.string.safety_ov_area_rate else R.string.safety_ov_city_rate); swatches = true
        }
        country != null -> { text = stringResource(R.string.safety_ov_country_only, country.ifBlank { "This view" }); swatches = false }
        else -> return
    }
    Surface(
        shape = if (swatches) androidx.compose.foundation.shape.RoundedCornerShape(18.dp) else CircleShape,
        color = if (dark) Color(0xFF393939) else MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = if (dark) 0.dp else 2.dp,
        modifier = Modifier.padding(top = 6.dp),
    ) {
        // Two compact lines, opaque like the chips and never wider than the screen: the swatches (the country-figures one when the view has country figures under it), then what is shown.
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            if (swatches && ov != null) {
                SafetyLayerLogic.legendEntries(ov.tier, ov.backdrop.isNotEmpty()).forEach { e ->
                    when (e) {
                        SafetyLayerLogic.LegendEntry.FALLBACK -> DashedSwatch(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                        else -> {
                            val l = when (e) { SafetyLayerLogic.LegendEntry.HIGH -> CrimeLabel.HIGH; SafetyLayerLogic.LegendEntry.MODERATE -> CrimeLabel.MODERATE; else -> CrimeLabel.LOW }
                            Box(Modifier.size(10.dp).background(Color(android.graphics.Color.parseColor(SafetyLayerLogic.overviewFill(l))), CircleShape))
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                    val res = when (e) {
                        SafetyLayerLogic.LegendEntry.LOW -> R.string.safety_ov_low
                        SafetyLayerLogic.LegendEntry.MODERATE -> R.string.safety_ov_moderate
                        SafetyLayerLogic.LegendEntry.HIGH -> R.string.safety_ov_high
                        SafetyLayerLogic.LegendEntry.FALLBACK -> R.string.safety_ov_backdrop
                    }
                    Text(stringResource(res), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    Spacer(Modifier.width(8.dp))
                }
            }
            if (!swatches) Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
          }
          if (swatches) Text(text, style = MaterialTheme.typography.labelSmall, maxLines = 2, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** The legend's "Country figures" swatch: a faint disc with a dashed border, the same treatment the map gives land that has only country figures. */
@Composable
private fun DashedSwatch(color: Color) {
    androidx.compose.foundation.Canvas(Modifier.size(10.dp)) {
        drawCircle(color.copy(alpha = 0.18f))
        drawCircle(color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(5f, 4f))))
    }
}
