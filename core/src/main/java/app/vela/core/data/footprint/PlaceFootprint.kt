package app.vela.core.data.footprint

import app.vela.core.VelaConfig
import app.vela.core.config.CalibrationStore
import app.vela.core.data.LowDataMode
import app.vela.core.data.NominatimGate
import app.vela.core.data.OverpassEndpoints
import app.vela.core.data.naming.NamedLine
import app.vela.core.data.naming.RoadNameTiles
import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sinh
import kotlin.math.tan

/** What is drawn around the open place: a filled building, a dotted boundary, a street line, or nothing. */
enum class HighlightKind { BUILDING, AREA_DASHED, STREET, NONE }

/** Which polygon an AREA_DASHED place falls back to when no named `park` polygon matches. */
enum class AreaHint { PARK, NEIGHBORHOOD, COUNTRY, REGION, CITY, CONTINENT, NONE }

/** One row of the allow/deny table: a category matches when it holds one of [words] as a whole word
 *  (or equals one, when [exact]). */
internal class FootprintRule(
    val kind: HighlightKind, val area: AreaHint, val exact: Boolean, val words: List<String>,
    /** BUILDING only: also fill every building that touches the picked one (a school's joined wings). */
    val merge: Boolean = false,
    /** BUILDING only: the pin must stand in the building. An open stadium's stands run around the pin and are not tinted. */
    val insideOnly: Boolean = false,
)

/**
 * What an open place is outlined with, by its category and its area type (SPEC 6.4, The open place). The
 * first matching row wins, so the kinds with no outline come first: a campus, an airport, water, a
 * mountain or a trail has no one building, and its point would light up whichever one is nearest; a mall
 * shows its floor plan, and a hotel is left as it is. A school and a police station fill every wing that
 * joins theirs, a hospital only the building at the pin, and an open stadium's stands are not tinted.
 * Every other business or sight fills its building. The words are English; in another language a category
 * that no row knows is a business, and an area is still known by its type.
 */
object FootprintRules {
    internal val DEFAULT_BUILDING = FootprintRule(HighlightKind.BUILDING, AreaHint.NONE, false, emptyList())
    private val GENERIC_NON_BUILDING_TYPES = setOf("establishment", "point of interest", "premise", "geocode")

    internal val TABLE: List<FootprintRule> = listOf(
        FootprintRule(HighlightKind.NONE, AreaHint.NONE, false, listOf(
            "university", "college", "airport", "reservoir", "lake", "river", "creek", "pond", "beach",
            "mountain", "peak", "trail", "hiking", "campground", "amusement", "trailer", "parking",
            "school district", "bus stop", "transit stop", "subway station", "train station", "atm",
            "intersection", "postal code", "zip code",
            // A mall gets no tint: its floor plan shows instead.
            "mall", "shopping center", "shopping centre",
            // Nor does a hotel in its own building.
            "hotel", "motel",
        )),
        // A hospital fills only the building at the pin: which of its neighbors belong to it is not in the open data.
        FootprintRule(HighlightKind.BUILDING, AreaHint.NONE, false, listOf("hospital", "medical center", "medical centre")),
        FootprintRule(HighlightKind.BUILDING, AreaHint.NONE, false, listOf("school", "police"), merge = true),
        FootprintRule(HighlightKind.BUILDING, AreaHint.NONE, false, listOf("stadium"), insideOnly = true),
        FootprintRule(HighlightKind.BUILDING, AreaHint.NONE, false, listOf(
            "city hall", "town hall", "government", "arena", "library", "museum", "church", "cathedral", "place of worship",
            "garden center", "garden centre",
        )),
        FootprintRule(HighlightKind.BUILDING, AreaHint.NONE, false, listOf("restaurant", "cafe", "coffee shop")),
        FootprintRule(HighlightKind.AREA_DASHED, AreaHint.PARK, false, listOf("park", "garden", "nature reserve")),
        FootprintRule(HighlightKind.AREA_DASHED, AreaHint.NEIGHBORHOOD, false, listOf(
            "neighborhood", "neighbourhood", "district", "suburb", "sublocality",
        )),
        // Administrative areas (the reply's own type, e.g. "locality", or an OSM
        // place class): below the park and building rows on purpose, so "State park" stays a park
        // and "City hall" stays a building. Exact match only: a business whose category merely
        // contains an admin word ("Town square", "Country club", "State police") must never match.
        FootprintRule(HighlightKind.AREA_DASHED, AreaHint.COUNTRY, true, listOf("country")),
        // A continent: no outline is drawn.
        FootprintRule(HighlightKind.AREA_DASHED, AreaHint.CONTINENT, true, listOf("continent")),
        FootprintRule(HighlightKind.AREA_DASHED, AreaHint.REGION, true, listOf(
            "state", "province", "region", "county", "prefecture", "territory", "administrative area",
            "administrative area level",
            // The reply's own token for a US state decodes with an underscore
            // ("us_state" -> tokens [us, state]): the two-word exact form.
            "us state",
            // Japan's prefecture type from the place reply ("jp_prefecture", Hokkaido): tokens [jp, prefecture].
            "jp prefecture",
        )),
        FootprintRule(HighlightKind.AREA_DASHED, AreaHint.CITY, true, listOf(
            "city", "town", "locality", "municipality", "township", "village", "borough",
            // A city known by its popular name ("colloquial_city": Sydney).
            "colloquial city",
        )),
        FootprintRule(HighlightKind.STREET, AreaHint.NONE, true, listOf("street", "road", "avenue", "boulevard", "highway", "route")),
    )

    private fun tokens(s: String): List<String> = s.lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }

    private fun hasWords(cat: List<String>, words: List<String>, exact: Boolean): Boolean {
        for (w in words) {
            val wt = w.split(' ')
            if (exact) { if (cat == wt) return true; continue }
            for (i in 0..cat.size - wt.size) if (cat.subList(i, i + wt.size) == wt) return true
        }
        return false
    }

    private fun tableRuleOf(text: String?): FootprintRule? {
        val c = tokens(text ?: return null)
        if (c.isEmpty()) return null
        for (r in TABLE) if (hasWords(c, r.words, r.exact)) return r
        return null
    }

    private fun isGenericNonBuilding(text: String?): Boolean {
        val joined = tokens(text ?: return true).joinToString(" ")
        return joined.isEmpty() || joined in GENERIC_NON_BUILDING_TYPES
    }

    internal fun ruleOf(category: String?): FootprintRule? =
        tableRuleOf(category) ?: if (!isGenericNonBuilding(category)) DEFAULT_BUILDING else null

    /** Category first, then the reply's place type ("locality", "country",
     *  "administrative_area_level_1"): a city from search has an empty category and
     *  only this type, so without it no outline, fit or pin gate ever fires. Any other
     *  named place/business category (supermarket, fast food, store, hotel, clinic, etc.)
     *  defaults to [HighlightKind.BUILDING]. */
    internal fun ruleOf(category: String?, placeType: String?): FootprintRule? =
        tableRuleOf(category) ?: tableRuleOf(placeType) ?: if (!isGenericNonBuilding(category)) DEFAULT_BUILDING else null

    fun kindOf(category: String?): HighlightKind = ruleOf(category)?.kind ?: HighlightKind.NONE

    fun kindOf(category: String?, placeType: String?): HighlightKind =
        ruleOf(category, placeType)?.kind ?: HighlightKind.NONE

    /** The area family of a category ("country", "state", "locality", ...), [AreaHint.NONE] otherwise. */
    fun hintOf(category: String?): AreaHint = ruleOf(category)?.area ?: AreaHint.NONE

    fun hintOf(category: String?, placeType: String?): AreaHint =
        ruleOf(category, placeType)?.area ?: AreaHint.NONE

    /** True only for a country, a state/province/region or a city: an area selection draws its
     *  outline instead of a pin (a park or a neighborhood keeps today's pin). */
    fun isAdminArea(category: String?): Boolean = hintOf(category).let {
        it == AreaHint.COUNTRY || it == AreaHint.REGION || it == AreaHint.CITY || it == AreaHint.CONTINENT
    }

    /** The map's no-pin gate (also a neighborhood). */
    fun isAdminArea(category: String?, placeType: String?): Boolean = hintOf(category, placeType).let {
        it == AreaHint.COUNTRY || it == AreaHint.REGION || it == AreaHint.CITY || it == AreaHint.CONTINENT ||
            it == AreaHint.NEIGHBORHOOD
    }
}

/** A point in world units: the z14 tile grid at 4096 units per tile, so tile x / y and the local tile
 *  position add up in one plane. Mercator is conformal, so contains / crossing tests need no projection. */
internal class Pt(val x: Double, val y: Double)

/** One polygon part of a tile layer in world units. [tx], [ty] name the tile it was cut from. */
internal class FpPoly(
    val layer: String, val cls: String?, val sub: String?, val name: String?, val hide3d: Boolean,
    val tx: Int, val ty: Int, val outer: List<Pt>, val holes: List<List<Pt>>,
) {
    val minX = outer.minOf { it.x }
    val maxX = outer.maxOf { it.x }
    val minY = outer.minOf { it.y }
    val maxY = outer.maxOf { it.y }
    fun contains(p: Pt): Boolean = PlaceFootprint.ringContains(outer, p) && holes.none { PlaceFootprint.ringContains(it, p) }
    /** Area in squared world units, holes taken out. */
    fun area(): Double = abs(PlaceFootprint.signedArea(outer)) - holes.sumOf { abs(PlaceFootprint.signedArea(it)) }
    fun edgeDistance(p: Pt): Double = PlaceFootprint.ringDistance(outer, p)
    private fun lx(v: Double) = v - tx * TILE
    private fun ly(v: Double) = v - ty * TILE
    /** Directions (dx, dy) of the neighbor tiles the polygon runs into: a vertex at or past the tile square. */
    fun neighborDirs(): List<Pair<Int, Int>> {
        val dxs = ArrayList<Int>()
        if (lx(minX) <= 0.0) dxs += -1
        if (lx(maxX) >= TILE) dxs += 1
        val dys = ArrayList<Int>()
        if (ly(minY) <= 0.0) dys += -1
        if (ly(maxY) >= TILE) dys += 1
        val out = ArrayList<Pair<Int, Int>>()
        for (a in dxs) out += a to 0
        for (b in dys) out += 0 to b
        for (a in dxs) for (b in dys) out += a to b
        return out
    }
}

private const val TILE = 4096.0
/** Overpass starts for an area outline when Nominatim has not answered in this long. */
private const val ADMIN_HEDGE_MS = 2_500L
private const val ADMIN_HEDGE_CITY_MS = 5_000L
private const val Z = 14
private const val WORLD = (1 shl Z) * TILE

/** What a pick found. [reason] is the logged outcome, always set. */
class FootprintOutcome(val kind: HighlightKind, val footprint: Footprint?, val reason: String, val ms: Long)

/**
 * The drawn highlight. [fills] are polygon pieces (rings, outer first; one piece per tile square, so
 * pieces abut and never overlap); [lines] are the strokes (a building edge, a dotted boundary or the
 * street line) with the seams between tile pieces left out.
 */
class Footprint(
    val kind: HighlightKind,
    val fills: List<List<List<LatLng>>>,
    val lines: List<List<LatLng>>,
    val m2: Double,
    val lengthM: Double,
    val tiles: Int,
    val source: String,
)

/** A named area from a web lookup: outer ring plus holes. [name] and [typeText] are the source's
 *  own label for the feature (Nominatim `name` / `addresstype`, Overpass tags), checked against
 *  the place before an administrative boundary is drawn; null when the source did not say. */
class RemoteArea(
    val outer: List<LatLng>, val holes: List<List<LatLng>> = emptyList(),
    val name: String? = null, val typeText: String? = null,
    /** Which source feature this part came from (Nominatim place_id / OSM type+id), so same-named
     *  features never merge; null for hand-built fixtures, which fall back to the name group. */
    val featureId: String? = null,
    /** Other names the source gives the same feature (Nominatim namedetails, Overpass name:en):
     *  an exonym match here still verifies. */
    val aliases: List<String> = emptyList(),
    /** The OSM `admin_level` of the source feature (Nominatim extratags, Overpass tag); null when the source gives none. */
    val adminLevel: Int? = null,
    /** The population tag of the place node in the same Nominatim name-search reply (the city's own, not the polygon's); null when none. */
    val placePopulation: Long? = null,
)

/** Where the resolver reads from. The app uses [live]; tests pass fixtures. */
class FootprintSources(
    val tile: suspend (z: Int, x: Int, y: Int) -> ByteArray?,
    val nominatim: suspend (name: String, near: LatLng) -> List<RemoteArea>?,
    val overpass: suspend (name: String, near: LatLng) -> List<RemoteArea>?,
    /** Administrative boundaries (country / region / city): their own requests, biased by [near]
     *  only, never the park lookup's small bounded box. Null sources in tests that do not set them. */
    val nominatimArea: suspend (name: String, near: LatLng, hint: AreaHint) -> List<RemoteArea>? = { _, _, _ -> null },
    val overpassArea: suspend (name: String, near: LatLng, hint: AreaHint) -> List<RemoteArea>? = { _, _, _ -> null },
    /** The administrative polygon that holds [near] (Nominatim reverse): the second and last Nominatim request of a city whose
     *  name search found only its place node (Mumbai, Cape Town). Null sources in tests that do not set it. */
    val nominatimReverse: suspend (near: LatLng, hint: AreaHint) -> List<RemoteArea>? = { _, _ -> null },
    /** The city polygon through the place node's Wikidata item (Who's On First record): the last step of a city whose name search
     *  found only its place node and whose reverse polygon was no city. At most two requests (Wikidata, Who's On First). */
    val wikidataCity: suspend (name: String, near: LatLng) -> List<RemoteArea>? = { _, _ -> null },
) {
    companion object {
        /** With "Use less data" only what the map's own tiles say. */
        private suspend fun <T> web(ask: suspend () -> T?): T? = if (LowDataMode.enabled) null else ask()

        val live = FootprintSources(
            tile = { z, x, y -> RoadNameTiles.fetch?.invoke(z, x, y) },
            nominatim = { name, near -> web { FootprintRemote.nominatim(name, near) } },
            overpass = { name, near -> web { FootprintRemote.overpass(name, near) } },
            nominatimArea = { name, near, hint -> web { FootprintRemote.nominatimArea(name, near, hint) } },
            overpassArea = { name, near, hint -> web { FootprintRemote.overpassArea(name, near, hint) } },
            nominatimReverse = { near, hint -> web { FootprintRemote.nominatimReverse(near, hint) } },
            wikidataCity = { name, _ -> if (CalibrationStore.latest.tune("outlineWikidata", 1.0) < 0.5) null else web { WikidataBoundary.cityAreas(name) } },
        )
    }
}

/**
 * Finds the outline of the open place, from the z14 vector tiles the map
 * itself reads (the building, the park by name, the street line), then Nominatim and Overpass for an
 * area the tiles do not name. Pure Kotlin; `ui/map/PlaceOutlineLayer` only draws.
 */
class PlaceFootprint(private val src: FootprintSources = FootprintSources.live, private val clock: () -> Long = System::currentTimeMillis) {
    private class Entry(val out: FootprintOutcome, val at: Long)

    /** The sea share above which an untouched ocean cut counts as failed; a replay of recorded boundary replies with no tiles raises it. */
    internal var failedCutSeaShare = LAND_FAILED_CUT_SEA_SHARE

    /** The raster cut (a seam so a test can make it fail the way the phone's did: a first pass that finds the sea and cuts nothing). */
    internal var landCut: (List<RemoteArea>, List<FpPoly>, Int) -> List<RemoteArea> = { admin, water, grid -> LandClip.land(admin, water, grid) }

    private val cache = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Entry>) = size > CACHE_MAX
    }

    suspend fun resolve(key: String, name: String, category: String?, at: LatLng): FootprintOutcome =
        resolve(key, name, category, null, at)

    suspend fun resolve(key: String, name: String, category: String?, placeType: String?, at: LatLng): FootprintOutcome {
        val t0 = clock()
        val rule = FootprintRules.ruleOf(category, placeType)
        val kind = rule?.kind ?: HighlightKind.NONE
        if (kind == HighlightKind.NONE) {
            val why = if (category.isNullOrBlank()) "none:no-category" else "none:kind(${category.lowercase()})"
            return FootprintOutcome(kind, null, why, clock() - t0)
        }
        synchronized(cache) { cache[key] }?.let { e ->
            if (e.out.footprint != null || t0 - e.at < FAIL_TTL_MS)
                return FootprintOutcome(e.out.kind, e.out.footprint, "cache:" + e.out.reason, clock() - t0)
        }
        // An opened country, region or city drew its outline before: the device copy answers at once (AreaOutlineCache).
        val diskKey = if (FootprintRules.isAdminArea(category, placeType)) AreaOutlineCache.keyOf(name, at, rule!!.area) else null
        diskKey?.let { AreaOutlineCache.load(it) }?.let { fp ->
            val hit = FootprintOutcome(fp.kind, fp, "ok:device-cache", clock() - t0)
            synchronized(cache) { cache[key] = Entry(hit, clock()) }
            return hit
        }
        val out = try {
            withContext(Dispatchers.Default) { compute(rule!!, name, at) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FootprintOutcome(kind, null, "none:error(${e.javaClass.simpleName})", 0)
        }
        val done = FootprintOutcome(out.kind, out.footprint, out.reason, clock() - t0)
        // An outline held back for a tile is asked again, not remembered as "no outline".
        if (done.footprint != null || !tileMissing(done.reason)) synchronized(cache) { cache[key] = Entry(done, clock()) }
        if (diskKey != null) done.footprint?.let { AreaOutlineCache.save(diskKey, it) }
        return done
    }

    private suspend fun compute(rule: FootprintRule, name: String, at: LatLng): FootprintOutcome {
        val pin = toWorld(at)
        val mpu = metersPerUnit(at.lat)
        val tiles = TileBook(src.tile)
        val (tx, ty) = tileOf(pin)
        return when (rule.kind) {
            HighlightKind.BUILDING -> {
                val local = tiles.get(tx, ty) ?: return none(rule.kind, "none:no-tile")
                val seed = pickBuilding(local, pin, mpu, rule.insideOnly) ?: return none(rule.kind, "none:no-building")
                val m2 = seed.area() * mpu * mpu
                if (m2 > MAX_BUILDING_M2) return none(rule.kind, "none:too-large(${m2.toInt()} m2)")
                val capUnits = MAX_BUILDING_M2 / (mpu * mpu)
                val (pieces, capped) = assemble(seed, tiles, rule.merge, capUnits) { it.layer == seed.layer && it.cls == seed.cls && it.hide3d == seed.hide3d }
                // Half a building is never drawn: a piece that runs on into a tile that was not read waits for it.
                if (runsIntoUnread(pieces, tiles)) return none(rule.kind, "none:tile-missing")
                val built = fromPieces(rule.kind, pieces, mpu, tiles.count, "tile-" + seed.layer, true, capped)
                // The cap holds for the whole stitched outline, not only the piece the pin is in.
                val total = built.footprint?.m2 ?: 0.0
                if (total > MAX_BUILDING_M2) none(rule.kind, "none:too-large(${total.toInt()} m2)") else built
            }
            HighlightKind.AREA_DASHED -> resolveArea(rule, name, at, pin, mpu, tiles, tx, ty)
            HighlightKind.STREET -> resolveStreet(name, at)
            HighlightKind.NONE -> none(rule.kind, "none:kind")
        }
    }

    private fun none(kind: HighlightKind, why: String) = FootprintOutcome(kind, null, why, 0)

    private suspend fun resolveArea(rule: FootprintRule, name: String, at: LatLng, pin: Pt, mpu: Double, tiles: TileBook, tx: Int, ty: Int): FootprintOutcome {
        if (rule.area == AreaHint.CONTINENT) return none(HighlightKind.AREA_DASHED, "none:continent")
        // A country, region or city boundary never comes from a z14 tile (a suburb polygon under
        // the pin is a neighborhood, not the city): straight to the web lookups, tiles untouched.
        if (rule.area == AreaHint.COUNTRY || rule.area == AreaHint.REGION || rule.area == AreaHint.CITY)
            return resolveAdminArea(rule.area, name, at, mpu, tiles.count)
        val local = tiles.get(tx, ty)
        var cut = false
        if (local != null) {
            // A neighborhood never takes a same-named park polygon ("Lincoln Park" the district vs the park).
            val byName = if (rule.area == AreaHint.PARK) pickParkByName(local, name, pin, mpu) else null
            val fallback = when (rule.area) {
                AreaHint.PARK -> smallestContaining(local, pin) { it.layer == "landcover" }
                AreaHint.NEIGHBORHOOD -> smallestContaining(local, pin) { it.layer == "landuse" && it.cls == "suburb" }
                AreaHint.NONE, AreaHint.CONTINENT -> null
            }
            val seed = byName ?: fallback
            if (seed != null) {
                val (pieces, capped) = assemble(seed, tiles, false, 0.0) {
                    it.layer == seed.layer && it.cls == seed.cls && it.sub == seed.sub && (seed.layer != "park" || it.name == seed.name)
                }
                val label = if (byName != null) "tile-park" else "tile-" + seed.layer
                // An area that runs on into a tile that was not read (or past the tile cap) takes the web's whole outline.
                cut = runsIntoUnread(pieces, tiles)
                if (!cut) return fromPieces(HighlightKind.AREA_DASHED, pieces, mpu, tiles.count, label, false, capped)
            }
        }
        val tileWhy = if (local == null) "no-tile" else if (cut) "tile-missing" else "no-polygon"
        if (name.isBlank()) return none(HighlightKind.AREA_DASHED, "none:no-area($tileWhy,no-name)")
        for ((label, fetch) in listOf<Pair<String, suspend (String, LatLng) -> List<RemoteArea>?>>("nominatim" to src.nominatim, "overpass" to src.overpass)) {
            val areas = try { fetch(name, at) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            val pick = areas?.let { pickRemote(it, at, mpu) }
            if (pick != null) {
                val lines = ArrayList<List<LatLng>>()
                lines += closed(pick.outer)
                pick.holes.forEach { lines += closed(it) }
                val m2 = abs(signedArea(pick.outer.map { toWorld(it) })) * mpu * mpu
                return FootprintOutcome(HighlightKind.AREA_DASHED,
                    Footprint(HighlightKind.AREA_DASHED, emptyList(), lines, m2, 0.0, tiles.count, label), "ok:$label(${m2.toLong()} m2,$tileWhy)", 0)
            }
        }
        return none(HighlightKind.AREA_DASHED, "none:no-area($tileWhy,web-empty)")
    }

    /** A country / region / city outline: one bounded web request per source (Nominatim first, the
     *  order this file already uses), the reply checked against the place (name and admin type),
     *  every polygon part of the picked feature kept (islands), then simplified to the family's
     *  vertex cap. Any doubt is no outline, never a wrong one. Runs under resolve's Default context. */
    private suspend fun resolveAdminArea(hint: AreaHint, name: String, at: LatLng, mpu: Double, tileCount: Int): FootprintOutcome {
        if (name.isBlank()) return none(HighlightKind.AREA_DASHED, "none:no-area(admin,no-name)")
        val sources = listOf<Pair<String, suspend (String, LatLng, AreaHint) -> List<RemoteArea>?>>(
            "nominatim-area" to src.nominatimArea, "overpass-area" to src.overpassArea,
        )
        // Nominatim first; Overpass starts when Nominatim fails or has not answered in ADMIN_HEDGE_MS
        // (one public server timing out must not eat the whole wait), first accepted outline wins.
        // A detached scope: the loser's blocking request cannot be interrupted, so it is not waited for.
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        try {
            val first = scope.async { tryAdminSource(sources[0].first, sources[0].second, hint, name, at, mpu, tileCount) }
            val second = scope.async {
                // A city may take a second Nominatim request (reverse, one second after the search): the hedge waits for it.
                withTimeoutOrNull(if (hint == AreaHint.CITY) ADMIN_HEDGE_CITY_MS else ADMIN_HEDGE_MS) { first.join() }
                if (first.isCompleted && first.await() != null) null
                else tryAdminSource(sources[1].first, sources[1].second, hint, name, at, mpu, tileCount)
            }
            val won = select<FootprintOutcome?> { first.onAwait { it }; second.onAwait { it } }
            (won ?: first.await() ?: second.await())?.let { return it }
        } finally { scope.cancel() }
        return none(HighlightKind.AREA_DASHED, "none:no-area(admin,web-empty)")
    }

    private fun holdsPin(parts: List<RemoteArea>, at: LatLng): Boolean {
        val pin = toWorld(at)
        return parts.any { p -> ringContains(p.outer.map { toWorld(it) }, pin) && p.holes.none { h -> ringContains(h.map { toWorld(it) }, pin) } }
    }

    /** One source's try: its reply checked, capped and drawn, or null (any doubt is no outline). */
    private suspend fun tryAdminSource(
        label: String, fetch: suspend (String, LatLng, AreaHint) -> List<RemoteArea>?,
        hint: AreaHint, name: String, at: LatLng, mpu: Double, tileCount: Int,
    ): FootprintOutcome? {
        val areas = try { fetch(name, at, hint) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            FootprintRemote.log("$label error ${e.javaClass.simpleName}"); null
        }
        FootprintRemote.log("$label candidates=${areas?.size ?: -1} for \"$name\" hint=$hint")
        var osm = areas?.let { pickAdminParts(it, hint, name, at, mpu) }
        val pop = areas?.firstNotNullOfOrNull { it.placePopulation }
        var cityVia = "search"
        // A name search that finds only the city's place node (a Point, so no polygon) is asked once more for the
        // administrative polygon that holds the place point (Mumbai, Cape Town). A pick that is itself doubtful (a
        // region, or a boundary far outside city size) starts the same steps: the first step whose polygon is not doubtful wins, and
        // with none the pick stays (else the first polygon any step found).
        if (hint == AreaHint.CITY && label == "nominatim-area" && (osm == null || doubtfulCity(osm, pop, mpu))) {
            val first = osm
            var fallback = first
            var fallbackVia = "search"
            var chosen: List<RemoteArea>? = null
            var chosenVia = ""
            var reverseGot: List<RemoteArea>? = null
            val steps = listOf<Pair<String, suspend () -> List<RemoteArea>?>>(
                "reverse" to { reverseCityParts(name, at, mpu).also { reverseGot = it } },
                "same-name" to { if (first == null && reverseGot == null) areas?.let { sameNameRegionParts(it, name, at, mpu) } else null },
                "wikidata" to { wikidataCityParts(name, at, mpu) },
            )
            for ((via, step) in steps) {
                val got = step() ?: continue
                // The same-named province or county is the city there (Istanbul, Juba): no fall-through.
                if (via == "same-name") { chosen = got; chosenVia = via; break }
                // A polygon that replaces an earlier one must hold the place point and, when the earlier one is region-level, must not
                // be region-level itself (a smaller district is no better than the region); the first polygon found only has to be near it.
                val replaces = fallback != null
                val better = !replaces || (holdsPin(got, at) && !(OutlineGuards.regionLevel(fallback!!) && OutlineGuards.regionLevel(got)))
                if (!doubtfulCity(got, pop, mpu) && better) { chosen = got; chosenVia = via; break }
                if (fallback == null) { fallback = got; fallbackVia = via }
            }
            osm = chosen ?: fallback
            cityVia = if (chosen != null) chosenVia else fallbackVia
            FootprintRemote.log("city source: $cityVia")
        } else if (hint == AreaHint.CITY && label == "nominatim-area") FootprintRemote.log("city source: search")
        if (hint == AreaHint.CITY && osm != null) FootprintRemote.log("city final name=\"${osm[0].name}\" type=\"${osm[0].typeText}\" level=${osm[0].adminLevel}")
        // A region-level boundary with room for many times the people the place node reports is the region, not the city. The
        // same-named province or county of step 3 is exempt: those cities (Juba, Istanbul) are drawn as the region on purpose.
        if (hint == AreaHint.CITY && osm != null && cityVia != "same-name" && OutlineGuards.regionLevel(osm) && OutlineGuards.tooBigForPopulation(partsM2(osm, mpu), pop)) {
            FootprintRemote.log("$label rejected: region boundary km2=${(partsM2(osm, mpu) / 1e6).toLong()} for population $pop, no outline"); return null
        }
        if (hint == AreaHint.CITY && osm != null && partsM2(osm, mpu) > CITY_RELAXED_MAX_M2) {
            FootprintRemote.log("$label rejected: city boundary over ${(CITY_RELAXED_MAX_M2 / 1e6).toLong()} km2, no outline"); return null
        }
        // A dependent territory or special region that OSM files as a state, territory or county (Guam, Puerto Rico, Macau, Reunion)
        // carries the exact country-list name: asked for as a country, it is drawn as that boundary.
        if (osm == null && hint == AreaHint.COUNTRY) osm = areas?.let { territoryParts(it, name, at, mpu) }
        osm ?: return null
        // A small country (Hong Kong, Singapore, Malta) is a coast too fine for the 1:50m land data: it is cut like a city.
        val small = hint == AreaHint.COUNTRY && osm.sumOf { signedAreaWorld(it.outer) } * mpu * mpu < SMALL_COUNTRY_M2
        var picked = if (hint == AreaHint.COUNTRY && !small) LandOutlines.prefer(osm, name, osm.flatMap { p -> listOfNotNull(p.name) + p.aliases }) else osm
        // The coarse land data can miss the very spot the boundary holds (Abu Dhabi island, Tarawa): the boundary stays then.
        if (picked !== osm && !holdsPin(picked, at) && holdsPin(osm, at)) picked = osm
        // A city or region boundary reaches over the sea: only its land is drawn.
        val land: LandResult? = if (hint == AreaHint.CITY || hint == AreaHint.REGION || small) {
            clipToLand(picked, label, always = small)
        } else LandResult(picked, false)
        if (land == null) { FootprintRemote.log("$label rejected: land shape not built, no outline"); return null }
        val parts = dropTinyParts(land.parts)
        val capped = capAreaVertices(parts, if (land.clipped) AREA_LAND_MAX_VERTICES else vertexCapFor(hint))
        if (capped.isEmpty() || capped.all { it.outer.size < 3 }) { FootprintRemote.log("$label rejected: empty after vertex cap"); return null }
        val lines = ArrayList<List<LatLng>>()
        var units = 0.0
        for (p in capped) {
            lines += closed(p.outer)
            p.holes.forEach { lines += closed(it) }
            units += abs(signedAreaWorld(p.outer)) - p.holes.sumOf { abs(signedAreaWorld(it)) }
        }
        val m2 = units * mpu * mpu
        if (hint == AreaHint.CITY && OutlineGuards.isDegenerate(capped, m2)) {
            FootprintRemote.log("$label rejected: sliver or degenerate shape km2=${m2 / 1e6} compactness=${OutlineGuards.compactness(capped)}, no outline"); return null
        }
        val verts = capped.sumOf { it.outer.size + it.holes.sumOf { h -> h.size } }
        FootprintRemote.log("$label accepted parts=${capped.size} verts=$verts km2=${(m2 / 1e6).toInt()}")
        return FootprintOutcome(HighlightKind.AREA_DASHED,
            Footprint(HighlightKind.AREA_DASHED, emptyList(), lines, m2, 0.0, tileCount, label),
            "ok:$label(${m2.toLong()} m2,${capped.size} parts,$verts verts)", 0)
    }

    private fun partsM2(parts: List<RemoteArea>, mpu: Double): Double =
        parts.sumOf { signedAreaWorld(it.outer) - it.holes.sumOf { h -> signedAreaWorld(h) } } * mpu * mpu

    /** A city pick that another source is asked to better: under [CITY_MIN_M2], over [CITY_MAX_M2], under a thirtieth of the area the node's population needs, or a region-level boundary
     *  over [OutlineGuards.REGION_COMFORT_M2] or far beyond what the node's population needs. */
    internal fun doubtfulCity(parts: List<RemoteArea>, pop: Long?, mpu: Double): Boolean {
        val m2 = partsM2(parts, mpu)
        if (m2 < CITY_MIN_M2 || m2 > CITY_MAX_M2) return true
        if (OutlineGuards.tooSmallForPopulation(m2, pop)) return true
        if (!OutlineGuards.regionLevel(parts)) return false
        // With the node's population the area is judged against it; without, against the fixed comfort size.
        return if (pop != null) OutlineGuards.tooBigForPopulation(m2, pop, OutlineGuards.POPULATION_DOUBT_FACTOR) else m2 > OutlineGuards.REGION_COMFORT_M2
    }

    /** The Nominatim reverse polygon at the place point as a city outline, or null. It must carry the place's name (or an alias),
     *  and its whole feature must be between [CITY_MIN_M2] and [CITY_MAX_M2] (a district, not a country or a block). A level the
     *  family check would refuse by type ("county", "state_district") is accepted here for that reason: the point, the name and
     *  the area table do the verifying. */
    private suspend fun reverseCityParts(name: String, at: LatLng, mpu: Double): List<RemoteArea>? {
        val rev = try { src.nominatimReverse(at, AreaHint.CITY) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            FootprintRemote.log("nominatim-reverse error ${e.javaClass.simpleName}"); null
        }
        FootprintRemote.log("nominatim-reverse candidates=${rev?.size ?: -1} for \"$name\"")
        val sized = rev?.groupBy { it.featureId ?: ("name:" + normName(it.name ?: name)) }?.values?.filter { g ->
            val m2 = g.sumOf { signedAreaWorld(it.outer) } * mpu * mpu
            (m2 in CITY_MIN_M2..CITY_MAX_M2).also { ok -> if (!ok) FootprintRemote.log("nominatim-reverse rejected: km2=${(m2 / 1e6).toLong()} outside the city range") }
        }?.filter { g -> g.any { p -> (listOfNotNull(p.name) + p.aliases).any { closeName(it, name) } } }
            ?.flatten()?.takeIf { it.isNotEmpty() } ?: return null
        val generic = sized.map { RemoteArea(it.outer, it.holes, it.name, "administrative", it.featureId, it.aliases, it.adminLevel, it.placePopulation) }
        return pickAdminParts(generic, AreaHint.CITY, name, at, mpu)
    }

    /** The Who's On First polygon linked from the place node's Wikidata item, as a city outline, or null. The id link is the identity
     *  proof; the polygon must be a city-sized feature ([CITY_MIN_M2] to [CITY_MAX_M2]) holding or beside the place point. */
    private suspend fun wikidataCityParts(name: String, at: LatLng, mpu: Double): List<RemoteArea>? {
        val got = try { src.wikidataCity(name, at) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            FootprintRemote.log("wikidata-city error ${e.javaClass.simpleName}"); null
        }
        FootprintRemote.log("wikidata-city candidates=${got?.size ?: -1} for \"$name\"")
        val m2 = (got ?: return null).sumOf { signedAreaWorld(it.outer) } * mpu * mpu
        if (m2 !in CITY_MIN_M2..CITY_MAX_M2) { FootprintRemote.log("wikidata-city rejected: km2=${(m2 / 1e6).toLong()} outside the city range"); return null }
        return pickAdminParts(got, AreaHint.CITY, name, at, mpu)
    }

    /** The name without a bracketed part: "Cocos (Keeling) Islands" is the place the list calls "Cocos Islands". */
    internal fun bareName(s: String): String = s.replace(Regex("\\s*\\([^)]*\\)"), "")

    /** A country-family lookup whose reply holds no country-typed boundary: the boundary that carries exactly the place's name at the
     *  state, territory or county level (admin 3 to 4 by the type text) and holds the place point or is near it. Tried only after the
     *  strict country pick failed, so a real country (Georgia) never gives way to a same-named state. */
    internal fun territoryParts(areas: List<RemoteArea>, name: String, at: LatLng, mpu: Double): List<RemoteArea>? {
        val want = normName(name)
        val same = areas.filter { p ->
            p.outer.size >= 3 && p.typeText != null && "boundary" in p.typeText.lowercase() &&
                (p.name != null && (normName(p.name) == want || normName(bareName(p.name)) == want) || p.aliases.any { normName(it) == want || normName(bareName(it)) == want })
        }
        val pick = pickAdminParts(same, AreaHint.REGION, name, at, mpu)
        if (pick != null) FootprintRemote.log("territory boundary taken for the country family (state/territory type, exact name)")
        return pick
    }

    private val GENERIC_NAME_WORDS = setOf(
        "city", "municipality", "metropolitan", "suburban", "district", "subdistrict", "governorate", "prefecture", "province", "provincia",
        "region", "regional", "unit", "county", "commune", "department", "municipio", "distrito", "sector", "mairie", "cidade", "arrondissement",
        "parish", "greater", "inkhundla", "mueang", "central", "of", "de", "the", "capital", "urban", "community",
    )

    /** Whether [feature] is the place called [want], or the front part of its name, once the generic administrative words and single
     *  letters (a possessive s, a roman numeral) are dropped: "City of Cape Town", "Mumbai Suburban District", "Saint John" for
     *  "Saint John's". A feature that adds a word of its own ("Lagos Island", "Ibadan North East", "Kano Municipal": a district inside
     *  the city) is not the city. */
    internal fun closeName(feature: String, want: String): Boolean {
        fun core(s: String) = normName(s).split(' ').filter { it.length > 1 && it !in GENERIC_NAME_WORDS }.joinToString(" ")
        val w = core(want); val f = core(feature)
        return w.isNotEmpty() && f.isNotEmpty() && ("$w ").startsWith("$f ")
    }

    /** Last resort for a city: the reply's own boundary that carries exactly the place's name at the state, province or county
     *  level (Istanbul's province and Juba's county are the city) and holds the place point, up to
     *  [CITY_RELAXED_MAX_M2]. Never tried while the strict pick or the reverse polygon works, so a city with its own boundary
     *  (Los Angeles) never takes the county. */
    internal fun sameNameRegionParts(areas: List<RemoteArea>, name: String, at: LatLng, mpu: Double): List<RemoteArea>? {
        val want = normName(name)
        val same = areas.filter { it.outer.size >= 3 && it.name != null && normName(it.name) == want && areaTypeOk(AreaHint.REGION, it.typeText) }
        val sized = same.groupBy { it.featureId ?: ("name:$want") }.values.filter { g ->
            g.sumOf { signedAreaWorld(it.outer) } * mpu * mpu <= CITY_RELAXED_MAX_M2
        }.flatten()
        val pick = pickAdminParts(sized, AreaHint.REGION, name, at, mpu)
        if (pick != null) FootprintRemote.log("same-name region boundary taken for the city (relaxed)")
        return pick
    }

    private class LandResult(val parts: List<RemoteArea>, val clipped: Boolean)

    /** [parts] cut down to land with the basemap's ocean polygons (see [LandClip]), read at the finest zoom that needs at most
     *  [LandClip.MAX_TILES] tiles. A boundary nowhere near a coast is returned as it is, without a request; null when it is
     *  coastal and the land could not be built in [LAND_TIMEOUT_MS] (a tile missing, too big, timed out): no outline. */
    private suspend fun clipToLand(parts: List<RemoteArea>, label: String, always: Boolean = false): LandResult? {
        // [always]: a small country's boundary is its territorial sea, whose few vertices all sit 20 km off the coast (Malta, 36 vertices):
        // the "vertex near a coast" test reads it as inland.
        if (!always && !LandOutlines.nearCoast(parts, LAND_COAST_KM)) { FootprintRemote.log("$label land: inland, boundary kept"); return LandResult(parts, false) }
        val plan = LandClip.plan(parts) ?: run { FootprintRemote.log("$label land: box too big for $MAX_LAND_TILES tiles"); return null }
        // One pass reads every tile and cuts. A cut that leaves the boundary untouched while the boundary is mostly sea
        // (Helsinki on a cold start: sea polygons found, no overlap, 712 km2 kept) is a failed cut, never a final outline:
        // it is retried once with the tiles read again, and without a real cut there is no outline at all.
        for (pass in 0..1) {
            val t0 = clock()
            val ocean = withTimeoutOrNull(LAND_TIMEOUT_MS) {
                coroutineScope {
                    plan.tiles.map { (x, y) ->
                        async {
                            // A reply that is not a vector tile (an error page with status 200) would read as "no sea here" and leave the
                            // boundary uncut over the water; it is asked for twice more (a busy mirror can answer its error page twice in
                            // a row) and otherwise counts as a missing tile. An empty body is a tile with nothing in it.
                            var tile: List<FpPoly>? = null
                            for (attempt in 0..BAD_TILE_ATTEMPTS) {
                                val bytes = try { src.tile(plan.z, x, y) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                                if (bytes == null || (bytes.isNotEmpty() && !isTile(bytes))) { FootprintRemote.log("$label land: tile ${plan.z}/$x/$y bad reply bytes=${bytes?.size ?: -1} try=$attempt"); continue }
                                tile = runCatching { decodeOcean(bytes, plan.z, x, y) }.getOrNull()
                                break
                            }
                            tile
                        }
                    }.awaitAll()
                }
            }
            if (ocean == null || ocean.any { it == null }) { FootprintRemote.log("$label land: tiles z${plan.z} ${plan.tiles.size} missing or late"); return null }
            val water = ocean.filterNotNull().flatten()
            // The retry reads the raster at half the resolution: a cut that failed on one grid is not repeated on the same one.
            val cut = landCut(parts, water, if (pass == 0) LandClip.GRID else LandClip.GRID / 2)
            val seaPolys = water.count { it.cls == "ocean" }
            val share = if (cut === parts) LandOutlines.seaShare(parts) else 0.0
            // The bundled land can be absent or coarse (seaShare reads 0 then); the tiles' own ocean polygons are always at hand.
            val overlap = if (cut === parts) LandClip.oceanOverlap(parts, water) else 0.0
            FootprintRemote.log("$label land: z${plan.z} tiles=${plan.tiles.size} water=${water.size} sea=$seaPolys rings=${cut.size} cut=${cut !== parts}" +
                (if (cut === parts) " untouched seaShare=${(share * 100).toInt()}% overlap=${(overlap * 100).toInt()}% landData=${LandOutlines.loaded}" else "") + " pass=$pass ms=${clock() - t0}")
            if (cut === parts && (share > failedCutSeaShare || overlap > LAND_FAILED_CUT_OVERLAP)) {
                if (pass == 0) { FootprintRemote.log("$label land: cut left a boundary that is mostly sea, reading the tiles again"); continue }
                FootprintRemote.log("$label land: cut failed twice over a sea boundary, no outline")
                return null
            }
            return if (cut.isEmpty()) null else LandResult(cut, cut !== parts)
        }
        return null
    }

    /** With more than one part, the parts under 1/2000 of the largest one's area are dropped: a speck of an
     *  islet simplifies to a ring that shows as a circle in the sea (Iceland). One part is kept whole. */
    internal fun dropTinyParts(parts: List<RemoteArea>): List<RemoteArea> {
        if (parts.size < 2) return parts
        val areas = parts.map { signedAreaWorld(it.outer) }
        val big = areas.max()
        return parts.filterIndexed { i, _ -> areas[i] >= big / 2000.0 }
    }

    private fun signedAreaWorld(ring: List<LatLng>): Double = abs(signedArea(ring.map { toWorld(it) }))

    /** The parts of ONE verified feature: the source's name must match the place's and its admin
     *  type must fit the family (a same-named county never stands in for its state). A group that
     *  holds the pin wins (smallest first); else the nearest group inside the family's tolerance. */
    internal fun pickAdminParts(parts: List<RemoteArea>, hint: AreaHint, name: String, at: LatLng, mpu: Double): List<RemoteArea>? {
        val pin = toWorld(at)
        fun nameOk(p: RemoteArea): Boolean {
            if (p.name.isNullOrBlank() || p.typeText.isNullOrBlank()) return false
            // "Cocos (Keeling) Islands" is the place the list calls "Cocos Islands": a bracketed part is not part of the name.
            if (nameMatches(p.name!!, name) || nameMatches(bareName(p.name!!), name)) return true
            return p.aliases.any { nameMatches(it, name) || nameMatches(bareName(it), name) }
        }
        val verified = parts.filter { p ->
            val ok = p.outer.size >= 3 && nameOk(p) && areaTypeOk(hint, p.typeText)
            FootprintRemote.log("candidate name=\"${p.name}\" type=\"${p.typeText}\" id=${p.featureId} verts=${p.outer.size} " +
                (if (ok) "kept" else "rejected(" + listOfNotNull(
                    "verts".takeIf { p.outer.size < 3 }, "name".takeIf { !nameOk(p) }, "type".takeIf { !areaTypeOk(hint, p.typeText) },
                ).joinToString(",") + ")"))
            ok
        }
        if (verified.isEmpty()) return null
        val groups = verified.groupBy { it.featureId ?: ("name:" + normName(it.name ?: name)) }.values
        fun containsPin(g: List<RemoteArea>): Boolean = g.any { p ->
            val outerW = p.outer.map { toWorld(it) }
            ringContains(outerW, pin) && p.holes.none { h -> ringContains(h.map { toWorld(it) }, pin) }
        }
        // A group holding the pin first (largest, so a state beats its same-named county around
        // the same point); else the nearest group inside the family's tolerance.
        val holding = groups.filter { containsPin(it) }
        if (holding.isNotEmpty()) {
            // A city lookup that finds the commune (admin level 7) and the town inside it (8) draws the smaller: the deeper level
            // is the city limit, the shallower one the area around it (Cayenne 26 km2 against 16,870 km2). Groups with no level
            // keep the largest-first rule.
            val levels = holding.map { g -> g.firstNotNullOfOrNull { it.adminLevel } }
            val deepest = levels.filterNotNull().maxOrNull()
            val pool = if (hint == AreaHint.CITY && deepest != null && levels.filterNotNull().distinct().size > 1)
                holding.filterIndexed { i, _ -> levels[i] == deepest } else holding
            return pool.maxByOrNull { g -> g.sumOf { signedAreaWorld(it.outer) } }
        }
        val near = groups
            .map { g -> g to g.minOf { p -> ringDistance(p.outer.map { toWorld(it) }, pin) } * mpu }
        FootprintRemote.log("no group holds the place point; nearest km=" + near.joinToString(",") { (it.second / 1000).toInt().toString() })
        return near
            .filter { it.second <= ADMIN_NEAR_M.getValue(hint) }
            .minByOrNull { it.second }?.first
    }

    /** Whether a source type text ("country", "state", "city", "administrative", ...) fits [hint].
     *  An explicit OSM admin_level decides first (2 country, 3-6 region, 7-8 city, 9+ never an
     *  admin selection); a compound addresstype ("city_district") or a non-admin kind (suburb,
     *  quarter, district, park) never fits. A bare generic label with no level or subtype still
     *  fits any family (the name and pin checks still apply); a null label keeps the old direct
     *  contract, while pickAdminParts refuses blank name/type before anything is drawn. */
    internal fun areaTypeOk(hint: AreaHint, typeText: String?): Boolean {
        if (typeText.isNullOrBlank()) return true
        val raw = typeText.lowercase()
        val level = Regex("admin\\s+(\\d+)").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("administrative_area_level_(\\d+)").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (level != null) {
            return when (hint) {
                AreaHint.COUNTRY -> level in 2..4 // 3 and 4: Hong Kong, Macau
                AreaHint.REGION -> level in 3..6
                AreaHint.CITY -> level == 7 || level == 8
                else -> false
            }
        }
        if (raw.contains("city_district")) return false
        val t = tokens2(typeText)
        if (t.any { it == "suburb" || it == "quarter" || it == "neighborhood" || it == "neighbourhood" || it == "district" || it == "hamlet" }) return false
        return when {
            "country" in t -> hint == AreaHint.COUNTRY
            t.any { it in CITY_TYPES } -> hint == AreaHint.CITY
            // A special administrative region typed "country" (Hong Kong, Macau) is a region in OSM (admin level 3).
            t.any { it in REGION_TYPES } -> hint == AreaHint.REGION || (hint == AreaHint.COUNTRY && "region" in t)
            "administrative" in t || "boundary" in t -> true
            else -> false
        }
    }

    /** Type words with compound addresstypes kept whole, so "city_district" never reads as "city". */
    private fun tokens2(s: String): List<String> = s.lowercase().split(Regex("\\s+"))
        .flatMap { part -> if ('_' in part) listOf(part.trim('_').replace(Regex("_+"), "_")) else part.split(Regex("[^a-z]+")) }
        .filter { it.isNotEmpty() }

    /** Total vertices an administrative outline may upload, by family: a country is drawn whole
     *  but coarse, a city keeps more of its bends. The country cap is the contract's 4000. */
    internal fun vertexCapFor(hint: AreaHint): Int = when (hint) {
        AreaHint.COUNTRY -> AREA_COUNTRY_MAX_VERTICES
        AreaHint.REGION -> AREA_REGION_MAX_VERTICES
        else -> AREA_CITY_MAX_VERTICES
    }

    /** Douglas-Peucker in world units plus a stride fallback: every ring of every part is thinned
     *  until the whole feature fits [cap] vertices. Rings stay open here; the caller closes them. */
    internal fun capAreaVertices(parts: List<RemoteArea>, cap: Int): List<RemoteArea> {
        fun open(r: List<LatLng>): List<LatLng> = if (r.size > 1 && r.first() == r.last()) r.dropLast(1) else r
        fun keep3(r: List<LatLng>): List<LatLng>? = open(r).takeIf { it.size >= 3 }
        fun count(ps: List<RemoteArea>) = ps.sumOf { open(it.outer).size + it.holes.sumOf { h -> open(h).size } }
        // Closed-vertex count (what the caller uploads: one extra vertex per ring): the cap holds for it.
        fun countClosed(ps: List<RemoteArea>) = count(ps) + ps.sumOf { 1 + it.holes.size }
        var cur = parts.mapNotNull { p ->
            val o = keep3(p.outer) ?: return@mapNotNull null
            val h = p.holes.mapNotNull { keep3(it) }
            RemoteArea(o, h, p.name, p.typeText, p.featureId, p.aliases)
        }
        if (countClosed(cur) <= cap) return cur
        var tol = AREA_SIMPLIFY_START_UNITS
        while (countClosed(cur) > cap && tol <= AREA_SIMPLIFY_MAX_UNITS) {
            cur = cur.mapNotNull { p ->
                val o = keep3(simplifyRing(p.outer, tol)) ?: return@mapNotNull null
                val h = p.holes.mapNotNull { keep3(simplifyRing(it, tol)) }
                RemoteArea(o, h, p.name, p.typeText, p.featureId, p.aliases)
            }
            if (cur.isEmpty()) return emptyList()
            tol *= 2.0
        }
        if (countClosed(cur) > cap) {
            // Last resort: first drop the smallest parts (islands) until the cap holds, then keep an
            // even stride of each surviving ring, at least three points a ring.
            cur = cur.sortedByDescending { abs(signedAreaWorld(it.outer)) }
            while (cur.size > 1 && countClosed(cur) > cap) cur = cur.dropLast(1)
        }
        if (countClosed(cur) > cap) {
            val total = count(cur).coerceAtLeast(1).toLong()
            cur = cur.map { p ->
                fun thin(r: List<LatLng>): List<LatLng> {
                    if (r.size < 4) return r
                    val keep = maxOf(3, (r.size.toLong() * cap / total).toInt())
                    if (keep >= r.size) return r
                    val step = r.size.toDouble() / keep
                    return (0 until keep).map { r[(it * step).toInt()] }
                }
                RemoteArea(thin(p.outer), p.holes.map { h -> thin(h) }, p.name, p.typeText, p.featureId, p.aliases)
            }
        }
        return cur
    }

    /** One ring thinned to [tol] world units; endpoints always kept, under 4 points untouched. */
    internal fun simplifyRing(ring: List<LatLng>, tol: Double): List<LatLng> {
        if (ring.size < 4) return ring
        val pts = ring.map { toWorld(it) }
        val keep = BooleanArray(pts.size)
        keep[0] = true
        keep[pts.size - 1] = true
        val stack = ArrayList<Pair<Int, Int>>()
        stack += 0 to (pts.size - 1)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeAt(stack.size - 1)
            var far = -1
            var farD = tol
            for (i in a + 1 until b) {
                val d = pointLineDistance(pts[i], pts[a], pts[b])
                if (d > farD) { farD = d; far = i }
            }
            if (far >= 0) {
                keep[far] = true
                stack += a to far
                stack += far to b
            }
        }
        return pts.indices.filter { keep[it] }.map { toLatLng(pts[it]) }
    }

    private fun pointLineDistance(p: Pt, a: Pt, b: Pt): Double {
        val dx = b.x - a.x; val dy = b.y - a.y
        val l2 = dx * dx + dy * dy
        if (l2 == 0.0) return hypot(p.x - a.x, p.y - a.y)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0.0, 1.0)
        return hypot(a.x + t * dx - p.x, a.y + t * dy - p.y)
    }

    private fun closed(r: List<LatLng>): List<LatLng> = if (r.size > 1 && r.first() != r.last()) r + r.first() else r

    private fun pickRemote(areas: List<RemoteArea>, at: LatLng, mpu: Double): RemoteArea? {
        val pin = toWorld(at)
        val scored = areas.filter { it.outer.size >= 3 }.map { a ->
            val ring = a.outer.map { toWorld(it) }
            val inside = ringContains(ring, pin) && a.holes.none { h -> ringContains(h.map { toWorld(it) }, pin) }
            Triple(a, if (inside) 0.0 else ringDistance(ring, pin) * mpu, abs(signedArea(ring)))
        }
        val ok = scored.filter { it.second <= REMOTE_NEAR_M }
        // One that holds the pin first (smallest), else the nearest.
        return ok.minWithOrNull(compareBy<Triple<RemoteArea, Double, Double>> { it.second > 0.0 }.thenBy { if (it.second > 0.0) it.second else it.third })?.first
    }

    private suspend fun resolveStreet(name: String, at: LatLng): FootprintOutcome {
        val book = HashMap<Long, List<NamedLine>?>()
        val fetched = ArrayList<Pair<Int, Int>>()
        suspend fun linesOf(tx: Int, ty: Int): List<NamedLine>? {
            val k = (tx.toLong() shl 32) or (ty.toLong() and 0xFFFFFFFFL)
            if (book.containsKey(k)) return book[k]
            fetched += tx to ty
            val bytes = try { src.tile(Z, tx, ty) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            val r = bytes?.let { b -> runCatching { RoadNameTiles.decode(b, Z, tx, ty) }.getOrNull() }
            book[k] = r
            return r
        }
        val pin = toWorld(at)
        val (px, py) = tileOf(pin)
        linesOf(px, py) ?: return none(HighlightKind.STREET, "none:no-tile")
        val want = normStreet(name)
        fun matching(): List<NamedLine> = book.values.filterNotNull().flatten().filter { streetMatches(it.name, want) }
        val first = matching().minByOrNull { l -> l.points.minOf { it.distanceMeters(at) } }
        if (first == null || first.points.minOf { it.distanceMeters(at) } > STREET_SEED_M) return none(HighlightKind.STREET, "none:street-not-found")
        val cluster = LinkedHashSet<NamedLine>()
        cluster += first
        var capped = false
        while (true) {
            // Grow over every matching line that meets the cluster, then fetch the tiles the cluster runs into.
            val grid = HashMap<Long, MutableList<LatLng>>()
            fun cell(p: LatLng): Long {
                val w = toWorld(p)
                return (floor(w.x / CELL).toLong() shl 32) xor floor(w.y / CELL).toLong()
            }
            fun reg(l: NamedLine) { l.points.forEach { grid.getOrPut(cell(it)) { ArrayList() }.add(it) } }
            cluster.forEach { reg(it) }
            var grew = true
            while (grew) {
                grew = false
                for (l in matching()) {
                    if (l in cluster) continue
                    if (touches(l, grid)) { cluster += l; reg(l); grew = true }
                }
            }
            val need = LinkedHashSet<Pair<Int, Int>>()
            for (l in cluster) for (p in l.points) {
                val t = tileOf(toWorld(p))
                if (!book.containsKey((t.first.toLong() shl 32) or (t.second.toLong() and 0xFFFFFFFFL))) need += t
            }
            if (need.isEmpty()) break
            var any = false
            for ((nx, ny) in need) {
                if (fetched.size >= MAX_STREET_TILES) { capped = true; break }
                linesOf(nx, ny); any = true
            }
            if (!any) break
        }
        val lines = cluster.map { it.points }
        val len = lines.sumOf { pts -> pts.zipWithNext().sumOf { (a, b) -> a.distanceMeters(b) } }
        val why = "ok:street(${cluster.size} lines, ${len.toInt()} m, ${fetched.size} tiles${if (capped) ", capped" else ""})"
        return FootprintOutcome(HighlightKind.STREET, Footprint(HighlightKind.STREET, emptyList(), lines, 0.0, len, fetched.size, "tile-street"), why, 0)
    }

    private fun touches(l: NamedLine, grid: Map<Long, List<LatLng>>): Boolean {
        for (p in l.points) {
            val w = toWorld(p)
            val cx = floor(w.x / CELL).toLong(); val cy = floor(w.y / CELL).toLong()
            for (dx in -1L..1L) for (dy in -1L..1L) {
                val cand = grid[((cx + dx) shl 32) xor (cy + dy)] ?: continue
                if (cand.any { it.distanceMeters(p) <= STREET_JOIN_M }) return true
            }
        }
        return false
    }

    /** Pieces (one per tile square) from the seed outward: any polygon in a neighboring tile that
     *  [same] accepts and that overlaps a piece already held is the same feature cut at the tile edge. */
    private suspend fun assemble(seed: FpPoly, tiles: TileBook, merge: Boolean, capUnits: Double, same: (FpPoly) -> Boolean): Pair<List<FpPoly>, Boolean> {
        val pieces = arrayListOf(seed)
        var units = seed.area()
        var frontier = listOf(seed)
        var capped = false
        var late = false
        var deadline = clock() + ASSEMBLE_BUDGET_MS
        while (frontier.isNotEmpty()) {
            val want = LinkedHashSet<Pair<Int, Int>>()
            for (p in frontier) for ((dx, dy) in p.neighborDirs()) want += (p.tx + dx) to (p.ty + dy)
            for ((nx, ny) in want) {
                if (tiles.has(nx, ny)) continue
                if (tiles.count >= MAX_AREA_TILES) { capped = true; continue }
                val asked = clock()
                tiles.get(nx, ny)
                deadline += clock() - asked // the budget is for joining: a slow tile must not leave the other half out
            }
            val added = ArrayList<FpPoly>()
            var grew = true
            while (grew) {
                grew = false
                for (cand in tiles.all()) {
                    // A dense block (every abutting building joins, each pass clips every candidate against every piece) ran for
                    // minutes on a worker nobody could cancel, holding its tiles: stop when the place is closed or the budget is spent.
                    currentCoroutineContext().ensureActive()
                    if (clock() > deadline) late = true // no more wings; the cut halves are still joined
                    if (cand in pieces) continue
                    val copy = same(cand) && pieces.any { sameFeature(it, cand) || seamJoined(it, cand) }
                    // A joined wing: another building that shares a wall with one already held (capped in area).
                    val wing = !late && !copy && merge && cand.layer == "building" && units + cand.area() <= capUnits && pieces.any { abuts(it, cand) } &&
                        pieces.none { p -> cand.outer.all { v -> p.contains(v) } }  // a part inside the podium adds nothing
                    if (copy || wing) {
                        pieces += cand; added += cand; grew = true
                        if (wing) units += cand.area()
                    }
                }
            }
            frontier = added
        }
        return pieces to (capped || late)
    }

    /** A piece runs on into a tile that was not read (the fetch failed, or past the tile cap): it would be drawn cut. */
    private fun runsIntoUnread(pieces: List<FpPoly>, tiles: TileBook) = pieces.any { p ->
        SIDES.any { (dx, dy) -> seamSection(p, dx, dy).isNotEmpty() && tiles.missing(p.tx + dx, p.ty + dy) }
    }

    private fun fromPieces(kind: HighlightKind, pieces: List<FpPoly>, mpu: Double, tileCount: Int, source: String, withFill: Boolean, capped: Boolean): FootprintOutcome {
        val fills = ArrayList<List<List<LatLng>>>()
        val lines = ArrayList<List<LatLng>>()
        var units = 0.0
        for (p in pieces) {
            val x0 = p.tx * TILE; val y0 = p.ty * TILE; val x1 = x0 + TILE; val y1 = y0 + TILE
            val outer = clipRect(p.outer, x0, y0, x1, y1)
            if (outer.size < 3) continue
            val holes = p.holes.map { clipRect(it, x0, y0, x1, y1) }.filter { it.size >= 3 }
            units += abs(signedArea(outer)) - holes.sumOf { abs(signedArea(it)) }
            if (withFill) fills += listOf(outer.map { toLatLng(it) }) + holes.map { h -> h.map { toLatLng(it) } }
            for (ring in listOf(outer) + holes) for (s in strokeLines(ring, x0, y0, x1, y1)) lines += s.map { toLatLng(it) }
        }
        val m2 = units * mpu * mpu
        if (fills.isEmpty() && lines.isEmpty()) return none(kind, "none:empty-after-clip")
        val tag = if (capped) ",capped" else ""
        return FootprintOutcome(kind, Footprint(kind, fills, lines, m2, 0.0, tileCount, source), "ok:$source(${m2.toLong()} m2,${pieces.size} pieces,$tileCount tiles$tag)", 0)
    }

    private class TileBook(val fetch: suspend (Int, Int, Int) -> ByteArray?) {
        private val got = LinkedHashMap<Long, List<FpPoly>?>()
        val count get() = got.size
        fun has(tx: Int, ty: Int) = got.containsKey((tx.toLong() shl 32) or (ty.toLong() and 0xFFFFFFFFL))
        fun missing(tx: Int, ty: Int) = got[(tx.toLong() shl 32) or (ty.toLong() and 0xFFFFFFFFL)] == null
        fun all(): List<FpPoly> = got.values.filterNotNull().flatten()
        suspend fun get(tx: Int, ty: Int): List<FpPoly>? {
            val k = (tx.toLong() shl 32) or (ty.toLong() and 0xFFFFFFFFL)
            if (got.containsKey(k)) return got[k]
            val bytes = try { fetch(Z, tx, ty) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            val r = bytes?.let { b -> runCatching { decodePolygons(b, Z, tx, ty) }.getOrNull() }
            got[k] = r
            return r
        }
    }

    companion object {
        const val MAX_BUILDING_M2 = 400_000.0
        const val NEAR_BUILDING_M = 25.0
        const val PARK_NAME_NEAR_M = 150.0
        const val REMOTE_NEAR_M = 300.0
        const val MAX_AREA_TILES = 9
        const val MAX_STREET_TILES = 12
        const val STREET_SEED_M = 120.0
        const val STREET_JOIN_M = 12.0
        private const val CELL = 12.0 / 0.4 // world units: about 12 m at mid latitudes, a bucket not a limit
        private const val SEAM_BUFFER = 60.0
        private const val TOUCH_UNITS = 1.5
        private const val SAME_SPOT_UNITS = 3.0
        /** Two pieces are one shape when their cross-sections on the shared tile line cover each other this much. */
        private const val SEAM_SHARE = 0.8
        private const val SEAM_MIN_UNITS = 4.0
        private val SIDES = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
        /** Whether [reason] says the outline was held back because a tile it runs into was not read. */
        fun tileMissing(reason: String): Boolean = "tile-missing" in reason
        const val CACHE_MAX = 8
        /** The most time [assemble] may spend joining one place's pieces; past it the pieces held so far are the outline. */
        const val ASSEMBLE_BUDGET_MS = 4_000L
        const val FAIL_TTL_MS = 10 * 60 * 1000L
        // Administrative outlines: vertex caps by family (a country outline must not upload more
        // than about 4000 vertices) and how far a non-containing same-named feature may sit from
        // the place point before it is refused as someone else's boundary.
        const val AREA_COUNTRY_MAX_VERTICES = 4000
        const val AREA_REGION_MAX_VERTICES = 3000
        const val AREA_CITY_MAX_VERTICES = 2000
        /** A land-only city or region outline keeps its coast: more vertices than the sea-reaching polygon had. */
        const val AREA_LAND_MAX_VERTICES = 3000
        const val MAX_LAND_TILES = LandClip.MAX_TILES
        const val LAND_TIMEOUT_MS = 7_000L
        /** A tile whose reply is not a tile is asked for again up to this many times (so 1 + this many asks in all). */
        const val BAD_TILE_ATTEMPTS = 2
        /** A boundary left untouched by the ocean cut that is more than this share sea (by the bundled land) counts as a failed cut. */
        const val LAND_FAILED_CUT_SEA_SHARE = 0.35
        /** A boundary left untouched by the ocean cut with more than this share of its area on the tiles' own ocean polygons is a failed cut. */
        const val LAND_FAILED_CUT_OVERLAP = 0.05
        /** Countries under this area (30,000 km2) are cut with the basemap's water like a city, not swapped for the coarse land outline. */
        const val SMALL_COUNTRY_M2 = 3.0e10
        /** A city outline from the reverse lookup: 5 km2 to 8,000 km2 (Cape Town's municipality is about 2,800). */
        const val CITY_MIN_M2 = 5.0e6
        const val CITY_MAX_M2 = 8.0e9
        /** The same-name province or county of a city (Istanbul, Juba) may reach 20,000 km2 before the coast cut. */
        const val CITY_RELAXED_MAX_M2 = 2.0e10
        /** A boundary with no vertex this near a coast of the bundled land data is inland: no ocean cut, no tile request. */
        const val LAND_COAST_KM = 15.0
        private const val AREA_SIMPLIFY_START_UNITS = 24.0
        private const val AREA_SIMPLIFY_MAX_UNITS = 24.0 * 512.0
        private val ADMIN_NEAR_M: Map<AreaHint, Double> = mapOf(
            AreaHint.COUNTRY to 250_000.0, AreaHint.REGION to 100_000.0, AreaHint.CITY to 25_000.0,
        )
        internal val CITY_TYPES = setOf("locality", "city", "town", "village", "municipality", "township", "borough")
        private val REGION_TYPES = setOf("state", "province", "region", "county", "prefecture", "territory")

        /** The building the pin is in: the `hide_3d` outline when there is one (the whole
         *  podium, not the tower part), else the largest containing part, else the nearest edge within
         *  [NEAR_BUILDING_M]. An open stadium (grounds, no building at the pin) gets nothing. */
        internal fun pickBuilding(polys: List<FpPoly>, pin: Pt, mpu: Double, insideOnly: Boolean = false): FpPoly? {
            val buildings = polys.filter { it.layer == "building" }
            val inside = buildings.filter { it.contains(pin) }
            if (inside.isNotEmpty()) return inside.maxWithOrNull(compareBy<FpPoly> { it.hide3d }.thenBy { it.area() })
            if (insideOnly) return null
            val near = buildings.map { it to it.edgeDistance(pin) * mpu }.filter { it.second <= NEAR_BUILDING_M }
            near.minWithOrNull(compareBy<Pair<FpPoly, Double>> { it.second }.thenByDescending { it.first.area() })?.let { return it.first }
            return null
        }

        internal fun pickParkByName(polys: List<FpPoly>, name: String, pin: Pt, mpu: Double): FpPoly? =
            polys.filter { it.layer == "park" && it.name != null && nameMatches(it.name, name) }
                .map { it to if (it.contains(pin)) 0.0 else it.edgeDistance(pin) * mpu }
                .filter { it.second <= PARK_NAME_NEAR_M }
                .minWithOrNull(compareBy<Pair<FpPoly, Double>> { it.second > 0.0 }.thenByDescending { it.first.area() })?.first

        internal fun smallestContaining(polys: List<FpPoly>, pin: Pt, test: (FpPoly) -> Boolean): FpPoly? {
            val subOk = { p: FpPoly -> p.layer != "landcover" || p.sub == "park" || p.sub == "garden" }
            return polys.filter { test(it) && subOk(it) && it.contains(pin) }.minByOrNull { it.area() }
        }

        fun normName(s: String): String =
            java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        /** Equal after normalizing, or one holds the other (the shorter at least 4 characters). */
        fun nameMatches(a: String, b: String): Boolean {
            val x = normName(a); val y = normName(b)
            if (x.isEmpty() || y.isEmpty()) return false
            if (x == y) return true
            val (s, l) = if (x.length <= y.length) x to y else y to x
            return s.length >= 4 && " $l ".contains(" $s ")
        }

        private val ABBREV = mapOf(
            "ave" to "avenue", "av" to "avenue", "st" to "street", "rd" to "road", "blvd" to "boulevard", "dr" to "drive",
            "hwy" to "highway", "ln" to "lane", "pkwy" to "parkway", "trl" to "trail", "ct" to "court", "cres" to "crescent", "pl" to "place",
        )

        /** A street name with the usual abbreviations spelled out and ordinal suffixes dropped, so
         *  "17 Ave SW" and "17th Avenue SW" read the same. */
        fun normStreet(s: String): String =
            normName(s.replace(Regex("(\\d+)(st|nd|rd|th)\\b", RegexOption.IGNORE_CASE), "$1"))
                .split(' ').joinToString(" ") { ABBREV[it] ?: it }

        internal fun streetMatches(lineName: String, wantNorm: String): Boolean = nameMatches(normStreet(lineName), wantNorm)

        internal fun toWorld(p: LatLng): Pt {
            val r = Math.toRadians(p.lat)
            return Pt((p.lng + 180.0) / 360.0 * WORLD, (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * WORLD)
        }

        internal fun toLatLng(p: Pt): LatLng =
            LatLng(Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * p.y / WORLD)))), p.x / WORLD * 360.0 - 180.0)

        internal fun tileOf(p: Pt): Pair<Int, Int> = floor(p.x / TILE).toInt() to floor(p.y / TILE).toInt()

        /** Meters in one world unit at [lat]. */
        fun metersPerUnit(lat: Double): Double = 40_075_016.686 * cos(Math.toRadians(lat)) / WORLD

        private fun LatLng.distanceMeters(o: LatLng): Double {
            val dy = (lat - o.lat) * 111_320.0
            val dx = (lng - o.lng) * 111_320.0 * cos(Math.toRadians(lat))
            return hypot(dx, dy)
        }

        internal fun signedArea(r: List<Pt>): Double {
            var s = 0.0
            for (i in r.indices) { val a = r[i]; val b = r[(i + 1) % r.size]; s += a.x * b.y - b.x * a.y }
            return s / 2.0
        }

        internal fun ringContains(r: List<Pt>, p: Pt): Boolean {
            var inside = false
            var j = r.size - 1
            for (i in r.indices) {
                val a = r[i]; val b = r[j]
                if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
                j = i
            }
            return inside
        }

        internal fun ringDistance(r: List<Pt>, p: Pt): Double {
            var best = Double.MAX_VALUE
            for (i in r.indices) {
                val a = r[i]; val b = r[(i + 1) % r.size]
                val dx = b.x - a.x; val dy = b.y - a.y
                val l2 = dx * dx + dy * dy
                val t = if (l2 == 0.0) 0.0 else (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0.0, 1.0)
                best = min(best, hypot(a.x + t * dx - p.x, a.y + t * dy - p.y))
            }
            return best
        }

        /** Do two polygons share a wall or overlap: a vertex of one within [TOUCH_UNITS] of the other's outline,
         *  or one inside the other? */
        internal fun abuts(a: FpPoly, b: FpPoly): Boolean {
            if (a.maxX + TOUCH_UNITS < b.minX || b.maxX + TOUCH_UNITS < a.minX || a.maxY + TOUCH_UNITS < b.minY || b.maxY + TOUCH_UNITS < a.minY) return false
            if (a.outer.any { ringDistance(b.outer, it) <= TOUCH_UNITS } || b.outer.any { ringDistance(a.outer, it) <= TOUCH_UNITS }) return true
            return b.contains(a.outer[0]) || a.contains(b.outer[0])
        }

        /** Is [b] the copy of [a] cut by the neighboring tile? Both tiles carry the whole feature inside
         *  their 64 px buffer, so within the strip the two squares share (kept just under the buffer) the
         *  two pieces must cover the same area. Equal areas, not a vertex or crossing test: walls that run
         *  square along the strip edge defeat those. */
        internal fun sameFeature(a: FpPoly, b: FpPoly): Boolean {
            if (abs(a.tx - b.tx) > 1 || abs(a.ty - b.ty) > 1 || (a.tx == b.tx && a.ty == b.ty)) return false
            val x0 = maxOf(a.tx, b.tx) * TILE - SEAM_BUFFER; val x1 = (minOf(a.tx, b.tx) + 1) * TILE + SEAM_BUFFER
            val y0 = maxOf(a.ty, b.ty) * TILE - SEAM_BUFFER; val y1 = (minOf(a.ty, b.ty) + 1) * TILE + SEAM_BUFFER
            // The two copies sit in the same place: boxes that do not overlap are two features (every pair of
            // similar-sized buildings in a dense block has equal strip areas, so area alone chains a whole block).
            if (a.maxX < b.minX || b.maxX < a.minX || a.maxY < b.minY || b.maxY < a.minY) return false
            fun inStrip(p: FpPoly): Pair<Double, List<Pt>>? {
                val o = clipRect(p.outer, x0, y0, x1, y1)
                if (o.size < 3) return null
                return (abs(signedArea(o)) - p.holes.sumOf { h -> clipRect(h, x0, y0, x1, y1).let { if (it.size < 3) 0.0 else abs(signedArea(it)) } }) to o
            }
            val (ia, ra) = inStrip(a) ?: return false
            val (ib, rb) = inStrip(b) ?: return false
            if (ia <= 1.0 || ib <= 1.0 || abs(ia - ib) > 0.1 * maxOf(ia, ib)) return false
            // The clipped parts cover the same area at the same spot: their boxes coincide.
            return abs(ra.minOf { it.x } - rb.minOf { it.x }) <= SAME_SPOT_UNITS && abs(ra.maxOf { it.x } - rb.maxOf { it.x }) <= SAME_SPOT_UNITS &&
                abs(ra.minOf { it.y } - rb.minOf { it.y }) <= SAME_SPOT_UNITS && abs(ra.maxOf { it.y } - rb.maxOf { it.y }) <= SAME_SPOT_UNITS
        }

        /** Where [p] runs on past its tile square on side ([dx], [dy]): the stretches of that tile line inside the polygon,
         *  within the square's own span. Empty when it does not cross the line. */
        internal fun seamSection(p: FpPoly, dx: Int, dy: Int): List<Pair<Double, Double>> {
            val line = if (dx != 0) (p.tx + maxOf(dx, 0)) * TILE else (p.ty + maxOf(dy, 0)) * TILE
            val past = if (dx > 0) p.maxX > line else if (dx < 0) p.minX < line else if (dy > 0) p.maxY > line else p.minY < line
            if (!past) return emptyList()
            val at = ArrayList<Double>()
            for (ring in listOf(p.outer) + p.holes) for (i in ring.indices) {
                val a = ring[i]; val b = ring[(i + 1) % ring.size]
                val au = if (dx != 0) a.x else a.y; val bu = if (dx != 0) b.x else b.y
                if ((au > line) == (bu > line)) continue
                val av = if (dx != 0) a.y else a.x; val bv = if (dx != 0) b.y else b.x
                at += av + (line - au) / (bu - au) * (bv - av)
            }
            at.sort()
            val lo = (if (dx != 0) p.ty else p.tx) * TILE
            return (0 until at.size - 1 step 2).map { maxOf(at[it], lo) to minOf(at[it + 1], lo + TILE) }.filter { it.second > it.first }
        }

        /** Are [a] and [b], from tiles side by side, the two halves of one shape? Both carry it past the shared line, so their
         *  stretches along that line match. This holds where [sameFeature] does not: one tile can hold the same building
         *  split into more polygons than the other. (Feature ids do not help: a z14 tile merges many buildings under one.) */
        internal fun seamJoined(a: FpPoly, b: FpPoly): Boolean {
            val dx = b.tx - a.tx; val dy = b.ty - a.ty
            if (abs(dx) + abs(dy) != 1) return false
            if (a.maxX < b.minX || b.maxX < a.minX || a.maxY < b.minY || b.maxY < a.minY) return false
            val ea = seamSection(a, dx, dy); if (ea.isEmpty()) return false
            val eb = seamSection(b, -dx, -dy); if (eb.isEmpty()) return false
            val shared = ea.sumOf { (p, q) -> eb.sumOf { (r, s) -> maxOf(0.0, minOf(q, s) - maxOf(p, r)) } }
            return shared > SEAM_MIN_UNITS && shared >= SEAM_SHARE * minOf(ea.sumOf { it.second - it.first }, eb.sumOf { it.second - it.first })
        }

        private fun clipEdge(poly: List<Pt>, inside: (Pt) -> Boolean, cross: (Pt, Pt) -> Pt): List<Pt> {
            if (poly.isEmpty()) return poly
            val out = ArrayList<Pt>()
            var prev = poly.last()
            for (cur in poly) {
                val ci = inside(cur); val pi = inside(prev)
                if (ci) { if (!pi) out += cross(prev, cur); out += cur } else if (pi) out += cross(prev, cur)
                prev = cur
            }
            return out
        }

        /** Sutherland-Hodgman against the tile square; points on the square sit exactly on it. */
        internal fun clipRect(ring: List<Pt>, x0: Double, y0: Double, x1: Double, y1: Double): List<Pt> {
            var r = ring
            r = clipEdge(r, { it.x >= x0 }) { a, b -> Pt(x0, a.y + (x0 - a.x) / (b.x - a.x) * (b.y - a.y)) }
            r = clipEdge(r, { it.x <= x1 }) { a, b -> Pt(x1, a.y + (x1 - a.x) / (b.x - a.x) * (b.y - a.y)) }
            r = clipEdge(r, { it.y >= y0 }) { a, b -> Pt(a.x + (y0 - a.y) / (b.y - a.y) * (b.x - a.x), y0) }
            r = clipEdge(r, { it.y <= y1 }) { a, b -> Pt(a.x + (y1 - a.y) / (b.y - a.y) * (b.x - a.x), y1) }
            return r
        }

        /** The ring's edges as open lines, leaving out every edge that lies on the tile square: that
         *  edge is a seam against the neighbor piece, not the building's wall. */
        internal fun strokeLines(ring: List<Pt>, x0: Double, y0: Double, x1: Double, y1: Double): List<List<Pt>> {
            val n = ring.size
            fun seam(a: Pt, b: Pt) = (a.x == x0 && b.x == x0) || (a.x == x1 && b.x == x1) || (a.y == y0 && b.y == y0) || (a.y == y1 && b.y == y1)
            val firstSeam = (0 until n).firstOrNull { seam(ring[it], ring[(it + 1) % n]) }
                ?: return listOf(ring + ring[0])
            val out = ArrayList<List<Pt>>()
            var cur = ArrayList<Pt>()
            for (k in 1..n) {
                val e = (firstSeam + k) % n
                val a = ring[e]; val b = ring[(e + 1) % n]
                if (seam(a, b)) { if (cur.size >= 2) out += cur; cur = ArrayList() }
                else { if (cur.isEmpty()) cur.add(a); cur.add(b) }
            }
            if (cur.size >= 2) out += cur
            return out
        }

        // ---- vector tile polygons ----------------------------------------------------------------

        /** Building, park, landcover (park / garden) and landuse (suburb / stadium) polygons of one z/x/y
         *  tile, in world units. Same protobuf reading as RoadNameTiles, polygons instead of lines. */
        internal fun decodePolygons(raw: ByteArray, z: Int, x: Int, y: Int): List<FpPoly> = decodeTile(raw, x, y)

        internal fun decodeTile(raw: ByteArray, x: Int, y: Int): List<FpPoly> = decodeLayers(raw, x, y, false, 0)

        /** The `ocean`, `lake` and `dock` polygons of the `water` layer of a z/x/y tile of any zoom, in the same world units as every other
         *  polygon here ([LandClip] cuts the ocean, and the lakes and docks only where they connect to it). */
        internal fun decodeOcean(raw: ByteArray, z: Int, x: Int, y: Int): List<FpPoly> =
            decodeLayers(raw, x shl (Z - z), y shl (Z - z), true, Z - z)

        /** Whether [raw] (gzip or plain) is a vector tile with at least one layer; an empty or foreign body is not. */
        internal fun isTile(raw: ByteArray): Boolean = try {
            val bytes = if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte())
                GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() } else raw
            val tile = Pb(bytes, 0, bytes.size)
            var layers = 0
            while (tile.more()) {
                val (field, wire) = tile.key()
                if (field == 3 && wire == 2) { tile.lenRange(); layers++ } else tile.skip(wire)
            }
            layers > 0
        } catch (e: Exception) { false }

        private fun decodeLayers(raw: ByteArray, x: Int, y: Int, ocean: Boolean, shift: Int): List<FpPoly> {
            val bytes = if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte())
                GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() } else raw
            val out = ArrayList<FpPoly>()
            val tile = Pb(bytes, 0, bytes.size)
            while (tile.more()) {
                val (field, wire) = tile.key()
                if (field == 3 && wire == 2) { val (s, e) = tile.lenRange(); readLayer(bytes, s, e, x, y, out, ocean, shift) } else tile.skip(wire)
            }
            return out
        }

        private fun readLayer(b: ByteArray, s: Int, e: Int, tx: Int, ty: Int, out: MutableList<FpPoly>, ocean: Boolean = false, shift: Int = 0) {
            var name = ""
            val features = ArrayList<IntRange>()
            val keys = ArrayList<String>()
            val values = ArrayList<Any?>()
            var extent = 4096
            val p = Pb(b, s, e)
            while (p.more()) {
                val (field, wire) = p.key()
                when {
                    field == 1 && wire == 2 -> name = p.string()
                    field == 2 && wire == 2 -> p.lenRange().let { features += it.first until it.second }
                    field == 3 && wire == 2 -> keys += p.string()
                    field == 4 && wire == 2 -> p.lenRange().let { values += readValue(b, it.first, it.second) }
                    field == 5 && wire == 0 -> extent = p.varint().toInt()
                    else -> p.skip(wire)
                }
            }
            if (ocean) { if (name != "water") return }
            else if (name != "building" && name != "park" && name != "landcover" && name != "landuse") return
            val k = TILE / extent * (1 shl shift)
            for (range in features) {
                val f = Pb(b, range.first, range.last + 1)
                var tags = IntArray(0)
                var type = 0
                var geom = IntArray(0)
                while (f.more()) {
                    val (field, wire) = f.key()
                    when {
                        field == 2 && wire == 2 -> tags = f.packed()
                        field == 3 && wire == 0 -> type = f.varint().toInt()
                        field == 4 && wire == 2 -> geom = f.packed()
                        else -> f.skip(wire)
                    }
                }
                if (type != 3) continue
                var cls: String? = null; var sub: String? = null; var nm: String? = null; var hide = false
                var i = 0
                while (i + 1 < tags.size) {
                    val key = keys.getOrNull(tags[i]); val v = values.getOrNull(tags[i + 1])
                    when (key) {
                        "class" -> cls = v as? String
                        "subclass" -> sub = v as? String
                        "name" -> nm = v as? String
                        "hide_3d" -> hide = v == true || v == 1L
                    }
                    i += 2
                }
                if (ocean && cls != "ocean" && cls != "lake" && cls != "dock") continue
                if (name == "landcover" && sub != "park" && sub != "garden") continue
                if (name == "landuse" && cls != "suburb" && cls != "stadium" && cls != "retail") continue
                for ((outer, holes) in polygonsOf(geom, tx, ty, k)) out += FpPoly(name, cls, sub, nm, hide, tx, ty, outer, holes)
            }
        }

        /** Polygon geometry commands to (outer, holes) parts. The first ring fixes the exterior winding;
         *  a ring of the same winding starts a new part, the opposite winding is a hole of the last. */
        private fun polygonsOf(geom: IntArray, tx: Int, ty: Int, k: Double): List<Pair<List<Pt>, List<List<Pt>>>> {
            val rings = ArrayList<List<Pt>>()
            var cx = 0; var cy = 0; var gi = 0
            var cur: ArrayList<Pt>? = null
            while (gi < geom.size) {
                val cmd = geom[gi] and 7; val count = geom[gi] ushr 3; gi++
                when (cmd) {
                    1, 2 -> repeat(count) {
                        if (gi + 1 >= geom.size) return@repeat
                        cx += zigzag(geom[gi]); cy += zigzag(geom[gi + 1]); gi += 2
                        val pt = Pt(tx * TILE + cx * k, ty * TILE + cy * k)
                        if (cmd == 1) {
                            cur?.let { if (it.size >= 3) rings += it }
                            cur = arrayListOf(pt)
                        } else cur?.add(pt)
                    }
                    7 -> { cur?.let { if (it.size >= 3) rings += it }; cur = null }
                    else -> {}
                }
            }
            cur?.let { if (it.size >= 3) rings += it }
            if (rings.isEmpty()) return emptyList()
            val out = ArrayList<Pair<List<Pt>, ArrayList<List<Pt>>>>()
            val ref = signedArea(rings[0]) >= 0
            for (r in rings) {
                if ((signedArea(r) >= 0) == ref || out.isEmpty()) out.add(Pair(r, ArrayList<List<Pt>>()))
                else out.last().second.add(r)
            }
            return out
        }

        private fun readValue(b: ByteArray, s: Int, e: Int): Any? {
            val p = Pb(b, s, e)
            while (p.more()) {
                val (field, wire) = p.key()
                when {
                    field == 1 && wire == 2 -> return p.string()
                    (field == 4 || field == 5) && wire == 0 -> return p.varint()
                    field == 6 && wire == 0 -> return p.varint().let { (it ushr 1) xor -(it and 1) }
                    field == 7 && wire == 0 -> return p.varint() != 0L
                    else -> p.skip(wire)
                }
            }
            return null
        }

        private fun zigzag(n: Int) = (n ushr 1) xor -(n and 1)

        private class Pb(val b: ByteArray, var pos: Int, val end: Int) {
            fun more() = pos < end
            fun varint(): Long {
                var shift = 0; var r = 0L
                while (true) {
                    val c = b[pos++].toInt() and 0xff
                    r = r or ((c and 0x7f).toLong() shl shift)
                    if (c < 0x80) return r
                    shift += 7
                }
            }
            fun key(): Pair<Int, Int> { val k = varint().toInt(); return (k ushr 3) to (k and 7) }
            fun lenRange(): Pair<Int, Int> { val n = varint().toInt(); val s = pos; pos += n; return s to pos }
            fun string(): String { val (s, e) = lenRange(); return String(b, s, e - s, Charsets.UTF_8) }
            fun packed(): IntArray {
                val (s, e) = lenRange()
                val q = Pb(b, s, e); val out = ArrayList<Int>()
                while (q.more()) out += q.varint().toInt()
                return out.toIntArray()
            }
            fun skip(wire: Int) {
                when (wire) {
                    0 -> varint()
                    1 -> pos += 8
                    2 -> lenRange()
                    5 -> pos += 4
                    else -> pos = end
                }
            }
        }
    }
}

/**
 * The two web lookups for an area the tiles do not name: Nominatim first (one request a second at
 * most), Overpass last. Both send only the app's own UA.
 */
object FootprintRemote {
    private const val NOMINATIM = "https://nominatim.openstreetmap.org/search"
    private val http = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).build()
    private val gate = Mutex()
    private var lastStartMs = 0L

    /** Diagnostic sink (the app routes it to the `VelaFootprint` log). Lines never carry coordinates. */
    @Volatile var log: (String) -> Unit = {}

    /** One request's outcome for the log: the URL with its view box cut, status and bytes. */
    private fun fetchLogged(client: OkHttpClient, url: String, label: String): String? {
        val shown = url.replace(Regex("viewbox=[^&]*"), "viewbox=<cut>").replace(Regex("lat=[^&]*&lon=[^&]*"), "pos=<cut>")
        log("$label GET $shown")
        val req = Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()
        return try {
            client.newCall(req).execute().use { r ->
                val body = if (r.isSuccessful) readBounded(r.body, AREA_REPLY_MAX_BYTES) else null
                log("$label http=${r.code} bytes=${body?.length ?: -1}${if (r.isSuccessful && body == null) " over-cap" else ""}")
                body
            }
        } catch (e: java.io.IOException) {
            log("$label failed ${e.javaClass.simpleName}")
            throw e
        }
    }

    /** One Nominatim request, in the app's one line for them ([NominatimGate]); none while
     *  `nominatimOff` is set. */
    private suspend fun asked(url: String, label: String, timeoutS: Long): String? = NominatimGate.app.pass {
        withContext(Dispatchers.IO) { fetchLogged(http.newBuilder().callTimeout(timeoutS, TimeUnit.SECONDS).build(), url, label) }
    }

    suspend fun nominatim(name: String, near: LatLng): List<RemoteArea>? = gate.withLock {
        val wait = lastStartMs + 1_000 - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastStartMs = System.currentTimeMillis()
        val d = 0.02
        val url = NOMINATIM + "?format=jsonv2&polygon_geojson=1&polygon_threshold=0.0001&limit=1&q=" + URLEncoder.encode(name, "UTF-8") +
            "&viewbox=${near.lng - d},${near.lat + d},${near.lng + d},${near.lat - d}&bounded=1"
        asked(url, "nominatim", 6)?.let { parseNominatim(it) }
    }

    /** An administrative boundary (country / region / city): ONE request, the polygon simplified
     *  server-side by family (Portugal 31,044 bytes / 1271 vertices at 0.002,
     *  Delaware 6,471 bytes / 83 at 0.001, Davis 1,784 bytes / 50 at 0.0005), the view box only a
     *  bias (bounded=0: a country's polygon reaches far past any small box), the body read under a
     *  byte cap. Shares the park lookup's one-request-a-second gate. */
    suspend fun nominatimArea(name: String, near: LatLng, hint: AreaHint): List<RemoteArea>? = gate.withLock {
        val wait = lastStartMs + 1_000 - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastStartMs = System.currentTimeMillis()
        val span = when (hint) { AreaHint.COUNTRY -> 8.0; AreaHint.REGION -> 4.0; else -> 0.6 }
        val threshold = when (hint) { AreaHint.COUNTRY -> "0.002"; AreaHint.REGION -> "0.001"; else -> "0.0005" }
        val lang = Locale.getDefault().language?.takeIf { it.isNotBlank() }?.lowercase() ?: "en"
        val accept = if (lang == "en" || lang.startsWith("en")) "en" else "$lang,en"
        // The country list's "Palestine" is OSM's "State of Palestine" (a bare search finds only the place node).
        val term = if (hint == AreaHint.COUNTRY && PlaceFootprint.normName(name) == "palestine") "State of Palestine" else name
        val url = NOMINATIM + "?format=jsonv2&polygon_geojson=1&polygon_threshold=$threshold&limit=3&q=" + URLEncoder.encode(term, "UTF-8") +
            "&viewbox=${near.lng - span},${near.lat + span},${near.lng + span},${near.lat - span}&bounded=0" +
            "&accept-language=" + URLEncoder.encode(accept, "UTF-8") + "&namedetails=1&extratags=1"
        asked(url, "nominatim-area", 8)?.let { body -> if (hint == AreaHint.CITY) WikidataBoundary.remember(name, body, near); parseNominatimAreas(body) }
    }

    /** The administrative polygon holding [near] (reverse geocoding at the county level, zoom 8): the city's second Nominatim
     *  request when the name search returned only the place node. Same gate and byte cap as [nominatimArea]. */
    suspend fun nominatimReverse(near: LatLng, hint: AreaHint): List<RemoteArea>? = gate.withLock {
        val wait = lastStartMs + 1_000 - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastStartMs = System.currentTimeMillis()
        val lang = Locale.getDefault().language?.takeIf { it.isNotBlank() }?.lowercase() ?: "en"
        val accept = if (lang == "en" || lang.startsWith("en")) "en" else "$lang,en"
        val url = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&polygon_geojson=1&polygon_threshold=0.0005&zoom=8" +
            "&lat=${near.lat}&lon=${near.lng}&accept-language=" + URLEncoder.encode(accept, "UTF-8") + "&namedetails=1&extratags=1"
        asked(url, "nominatim-reverse", 8)?.let { parseNominatimReverse(it) }
    }

    /** A reverse reply is ONE object, not a list: read it through the list parser. */
    internal fun parseNominatimReverse(body: String): List<RemoteArea>? = parseNominatimAreas("[" + body.trim() + "]")

    /** Last resort for an administrative boundary: the named administrative relation around the
     *  place point (radius by family), still one bounded request per mirror. */
    suspend fun overpassArea(name: String, near: LatLng, hint: AreaHint): List<RemoteArea>? = withContext(Dispatchers.IO) {
        val client = http.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
        OverpassEndpoints.run(client, overpassAreaQuery(name, near, hint)) { body -> readBounded(body, AREA_REPLY_MAX_BYTES)?.let { parseOverpass(it) } }
    }

    internal fun overpassAreaQuery(name: String, near: LatLng, hint: AreaHint): String {
        val n = name.replace("\\", "\\\\").replace("\"", "\\\"")
        val radius = when (hint) { AreaHint.COUNTRY -> 600_000; AreaHint.REGION -> 250_000; else -> 40_000 }
        val lang = Locale.getDefault().language?.takeIf { it.isNotBlank() }?.lowercase() ?: "en"
        val langQ = if (lang == "en" || lang.startsWith("en")) "" else
            "relation(around:$radius,${near.lat},${near.lng})[\"boundary\"=\"administrative\"][\"name:$lang\"=\"$n\"];"
        return "[out:json][timeout:8][maxsize:3000000];(" +
            "relation(around:$radius,${near.lat},${near.lng})[\"boundary\"=\"administrative\"][\"name\"=\"$n\"];" +
            "relation(around:$radius,${near.lat},${near.lng})[\"boundary\"=\"administrative\"][\"name:en\"=\"$n\"];" +
            langQ + ");out geom tags;"
    }

    /** A reply body read as text only while it stays under [cap] bytes; over the cap it is dropped. */
    internal fun readBounded(body: okhttp3.ResponseBody?, cap: Long): String? {
        body ?: return null
        if (body.contentLength() > cap) return null
        val out = java.io.ByteArrayOutputStream()
        body.byteStream().use { s ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > cap) return null
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    internal const val AREA_REPLY_MAX_BYTES = 2_000_000L

    suspend fun overpass(name: String, near: LatLng): List<RemoteArea>? = withContext(Dispatchers.IO) {
        val client = http.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
        OverpassEndpoints.run(client, overpassQuery(name, near)) { body -> readBounded(body, AREA_REPLY_MAX_BYTES)?.let { parseOverpass(it) } }
    }

    internal fun overpassQuery(name: String, near: LatLng): String {
        val n = name.replace("\\", "\\\\").replace("\"", "\\\"")
        val at = "${near.lat},${near.lng}"
        return "[out:json][timeout:7][maxsize:3000000];is_in($at)->.a;(" +
            "way(pivot.a)[\"name\"=\"$n\"];relation(pivot.a)[\"name\"=\"$n\"];" +
            "way(around:150,$at)[\"name\"=\"$n\"];relation(around:150,$at)[\"name\"=\"$n\"];);out geom tags;"
    }

    private fun ring(el: JsonElement): List<LatLng> = el.jsonArray.map { val a = it.jsonArray; LatLng(a[1].jsonPrimitive.double, a[0].jsonPrimitive.double) }

    /** The first result's polygon (or multipolygon) as areas; null when the result is not a polygon. */
    internal fun parseNominatim(body: String): List<RemoteArea>? {
        val first = Json.parseToJsonElement(body).jsonArray.firstOrNull()?.jsonObject ?: return null
        val g = first["geojson"]?.jsonObject ?: return null
        val coords = g["coordinates"]?.jsonArray ?: return null
        fun poly(c: JsonArray): RemoteArea? {
            val rings = c.map { ring(it) }
            return if (rings.isEmpty()) null else RemoteArea(rings[0], rings.drop(1))
        }
        return when (g["type"]?.jsonPrimitive?.content) {
            "Polygon" -> listOfNotNull(poly(coords))
            "MultiPolygon" -> coords.mapNotNull { poly(it.jsonArray) }
            else -> null
        }
    }

    /** EVERY result of an administrative search, each polygon part carrying its feature's own
     *  `name` and type (`addresstype`, else `category` + `type`), plus its feature id and every
     *  `namedetails` variant, so the pick can refuse a same-named feature of the wrong family
     *  before anything is drawn. */
    internal fun parseNominatimAreas(body: String): List<RemoteArea>? {
        val arr = runCatching { Json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return null
        val out = ArrayList<RemoteArea>()
        fun text(o: JsonObject, k: String): String? =
            runCatching { o[k]?.jsonPrimitive?.content }.getOrNull()?.takeIf { it.isNotBlank() && it != "null" }
        fun poly(c: JsonArray, nm: String?, typeText: String?, fid: String?, aliases: List<String>, level: Int?, pop: Long?): RemoteArea? {
            val rings = c.map { ring(it) }
            return if (rings.isEmpty()) null else RemoteArea(rings[0], rings.drop(1), nm, typeText, fid, aliases, level, pop)
        }
        // The population the reply's place node carries (a city, town or village node): the expected size of the city.
        val nodePop: Long? = arr.firstNotNullOfOrNull { el ->
            val o = runCatching { el.jsonObject }.getOrNull() ?: return@firstNotNullOfOrNull null
            if (text(o, "osm_type") != "node" || text(o, "category") != "place") return@firstNotNullOfOrNull null
            val at = text(o, "addresstype")
            if (at == null || at !in PlaceFootprint.CITY_TYPES) return@firstNotNullOfOrNull null
            runCatching { o["extratags"]?.jsonObject?.get("population")?.jsonPrimitive?.content }.getOrNull()
                ?.replace(Regex("[^0-9]"), "")?.toLongOrNull()?.takeIf { it > 0 }
        }
        for ((idx, el) in arr.withIndex()) {
            val o = runCatching { el.jsonObject }.getOrNull() ?: continue
            val g = o["geojson"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: continue
            val coords = g["coordinates"]?.jsonArray ?: continue
            val nm = text(o, "name") ?: text(o, "display_name")?.substringBefore(",")?.trim()
            val typeText = listOfNotNull(text(o, "addresstype"), text(o, "category"), text(o, "type"))
                .joinToString(" ").ifBlank { null }
            val fid = text(o, "place_id")
                ?: listOfNotNull(text(o, "osm_type"), text(o, "osm_id")).joinToString(":").takeIf { it.isNotBlank() && it != ":" }
                ?: "nominatim:$idx"
            val level = runCatching { o["extratags"]?.jsonObject?.get("admin_level")?.jsonPrimitive?.content }.getOrNull()?.toIntOrNull()
            val aliases = ArrayList<String>()
            o["namedetails"]?.let { nd ->
                // An old name ("old_name:en": Shanghai County, now the Huangpu district) is not a name of the feature today.
                runCatching { nd.jsonObject }.getOrNull()?.filterKeys { !it.startsWith("old_name") }?.values?.forEach { v ->
                    runCatching { v.jsonPrimitive.content }.getOrNull()?.takeIf { it.isNotBlank() }?.let { aliases += it }
                }
            }
            o["extratags"]?.let { et ->
                runCatching { et.jsonObject }.getOrNull()?.forEach { (k, v) ->
                    if (k == "name:en" || k.startsWith("name:")) {
                        runCatching { v.jsonPrimitive.content }.getOrNull()?.takeIf { it.isNotBlank() }?.let { aliases += it }
                    }
                }
            }
            when (text(g, "type") ?: g["type"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }) {
                "Polygon" -> poly(coords, nm, typeText, fid, aliases, level, nodePop)?.let { out += it }
                "MultiPolygon" -> coords.forEach { p -> poly(p.jsonArray, nm, typeText, fid, aliases, level, nodePop)?.let { out += it } }
            }
        }
        return out.ifEmpty { null }
    }

    /** Overpass `out geom`: closed ways are areas; a relation's outer ways are joined end to end. */
    internal fun parseOverpass(body: String): List<RemoteArea>? {
        val els = Json.parseToJsonElement(body).jsonObject["elements"]?.jsonArray ?: return null
        val out = ArrayList<RemoteArea>()
        fun geom(o: JsonObject): List<LatLng> = o["geometry"]?.jsonArray?.map {
            val g = it.jsonObject; LatLng(g["lat"]!!.jsonPrimitive.double, g["lon"]!!.jsonPrimitive.double)
        } ?: emptyList()
        for (e in els) {
            val o = e.jsonObject
            when (o["type"]?.jsonPrimitive?.content) {
                "way" -> { val g = geom(o); if (g.size >= 4 && g.first() == g.last()) out += RemoteArea(g) }
                "relation" -> {
                    val members = o["members"]?.jsonArray?.map { it.jsonObject }.orEmpty().filter { it["type"]?.jsonPrimitive?.content == "way" }
                    val outers = stitch(members.filter { it["role"]?.jsonPrimitive?.content != "inner" }.map { geom(it) })
                    val inners = stitch(members.filter { it["role"]?.jsonPrimitive?.content == "inner" }.map { geom(it) })
                    // The relation's own tags name and classify the feature (an administrative
                    // boundary check reads them); a relation without tags keeps today's behavior.
                    val tags = runCatching { o["tags"]?.jsonObject }.getOrNull()
                    fun tag(k: String): String? = tags?.let { t -> runCatching { t[k]?.jsonPrimitive?.content }.getOrNull() }?.takeIf { it.isNotBlank() }
                    val nm = tag("name") ?: tag("name:en")
                    val aliases = tags?.keys?.filter { it != "name" && (it == "name:en" || it.startsWith("name:")) }
                        ?.mapNotNull { tag(it) }.orEmpty()
                    val fid = o["id"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                        ?.takeIf { it.isNotBlank() }?.let { "relation:$it" }
                    val typeText = listOfNotNull(tag("boundary"), tag("admin_level")?.let { "admin $it" }, tag("type"))
                        .joinToString(" ").ifBlank { null }
                    for (r in outers) {
                        val w = r.map { PlaceFootprint.toWorld(it) }
                        out += RemoteArea(r, inners.filter { h -> PlaceFootprint.ringContains(w, PlaceFootprint.toWorld(h[0])) }, nm, typeText, fid, aliases,
                            tag("admin_level")?.toIntOrNull())
                    }
                }
            }
        }
        return out
    }

    /** Joins open ways end to end into closed rings; a way that never closes is dropped. */
    internal fun stitch(ways: List<List<LatLng>>): List<List<LatLng>> {
        val left = ways.filter { it.size >= 2 }.toMutableList()
        val rings = ArrayList<List<LatLng>>()
        // A way that closes on its own is a ring already; chaining it onto an open way would lose it.
        left.removeAll { w -> (w.size >= 4 && w.first() == w.last() && w.distinct().size >= 3).also { if (it) rings += w } }
        while (left.isNotEmpty()) {
            val cur = ArrayList(left.removeAt(0))
            var progressed = true
            while (cur.first() != cur.last() && progressed) {
                progressed = false
                val i = left.indexOfFirst { it.first() == cur.last() || it.last() == cur.last() }
                if (i >= 0) {
                    val w = left.removeAt(i)
                    cur.addAll(if (w.first() == cur.last()) w.drop(1) else w.reversed().drop(1))
                    progressed = true
                }
            }
            if (cur.size >= 4 && cur.first() == cur.last() && cur.distinct().size >= 3) rings += cur
        }
        return rings
    }
}
