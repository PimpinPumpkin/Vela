package app.vela.ui.map

import android.util.Log
import android.util.LruCache
import app.vela.core.data.LowDataMode
import app.vela.core.data.transit.Transitous
import app.vela.core.gtiles.GNameKind
import app.vela.core.gtiles.GPlace
import app.vela.core.gtiles.GPlaces
import app.vela.core.gtiles.GStop
import app.vela.core.gtiles.GTileDecoder
import app.vela.core.gtiles.GTileKey
import app.vela.core.gtiles.GTileSource
import app.vela.core.model.LatLng
import app.vela.core.model.MapLabel
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.ui.AppTune
import app.vela.ui.GoogleMapDetail
import app.vela.ui.MapPoiPrefs
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow

/**
 * The PLACES and NAMES off Google's map tiles (SPEC 6.6): which place shows at which zoom, its icon, its words and its id come from the tiles [GoogleAreas]
 * fetches and keeps anyway, so a view costs no request of its own, against the nearby searches of the view model's place pass.
 *
 * After the camera rests [GoogleAreas] either reports the view's places here ([report] with a [Shown]) or says the tiles cannot help (null: offline, refused,
 * a picture map); the view model paints the first and falls back to its own pass on the second. Inside [Shown.box] Vela's other place layers step
 * aside ([GooglePlaceLayers]), outside it they stay, so a view that is half covered has both and never the same place twice.
 */
internal object GooglePlaces {
    private const val TAG = "VelaAreas"
    private const val MAX_PLACES = 260
    private const val MAX_STATIONS = 200
    private const val MAX_DOTS = 120
    /** [MapLabel.kind] of a place that is only a small dot. */
    const val DOT = "DOT"

    /** The places of the complete tiles of [box], the most important first, then the dots out of the finer tiles [dots] (those of them that were there). */
    class Shown(
        val z: Int, val box: GoogleAreasPlan.Box, val tiles: Set<GTileKey>, val places: List<Place>, val dots: Set<GTileKey> = emptySet(),
        /** The tiles under the screen itself, without the ring round it. */
        val need: GoogleAreasPlan.Box = box,
        /** Where those tiles mark bus stops ([GoogleStops]). */
        val stops: List<GStop> = emptyList(),
    ) {
        fun holds(at: LatLng, zoom: Double): Boolean {
            val x = GoogleAreasPlan.worldX(at.lng); val y = GoogleAreasPlan.worldY(at.lat)
            return z == GoogleAreasPlan.tileZoom(zoom) && x > box.x0 && x < box.x1 && y > box.y0 && y < box.y1
        }
    }

    val found = MutableSharedFlow<Shown?>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** The last places read. Main thread. */
    var latest: Shown? = null
        private set
    /** The places the view model last put on the map; the layers clear its rectangle, whatever the tiles say by then. Main thread. */
    var painted: Shown? = null

    private val names = LruCache<GTileKey, List<GPlace>>(200)
    private var namesLang = ""
    private val busStops = LruCache<GTileKey, List<GStop>>(200)

    init { GPlaces.onUnknown = { Log.i(TAG, "place type $it is not known: neutral pin") } }

    /** The switch is the ground's ("Detailed map from Google"), and the dial `googleTilePlaces`. Off too for who wants no Google page behind a tapped place. */
    fun wanted(zoom: Double): Boolean =
        zoom >= GoogleAreasPlan.MIN_ZOOM && GoogleMapDetail.active && !LowDataMode.enabled && MapPoiPrefs.showPois.value && MapPoiPrefs.lookupTappedPlaces.value &&
            AppTune.on("googleTilePlaces", true)

    /** The view's places are already read. */
    fun has(l: GoogleAreasPlan.Level, dots: List<GTileKey>): Boolean = latest?.let { it.z == l.z && it.tiles.containsAll(l.view) && it.dots.containsAll(dots) } == true

    /** Main thread: what the tiles say about the view at rest. */
    fun report(s: Shown?) {
        latest = s
        found.tryEmit(s)
    }

    /** Worker: the places of a level and the dots of the finer tiles [next], or null when a tile of the view is missing or not understood. [below]: the tiles one
     *  zoom finer that are asked for anyway; the places Google already writes at this zoom out of them join ([GPlaces.finer]). */
    fun read(tiles: GTileSource, level: GoogleAreasPlan.Level, next: List<GTileKey>, lang: String, below: List<GTileKey> = emptyList()): Shown? {
        if (lang != namesLang) { names.evictAll(); busStops.evictAll(); namesLang = lang }
        fun of(k: GTileKey): List<GPlace>? = names.get(k)
            ?: tiles.tile(lang, k)?.let(GTileDecoder::decode)?.let { t -> busStops.put(k, GPlaces.busStops(t)); GPlaces.of(t) }?.also { names.put(k, it) }
        val view = level.view.map { of(it) ?: return null }
        // The ring round the view joins only when it is whole: the covered part must stay one rectangle.
        val ring = level.wide.filter { it !in level.view }.map(::of)
        val whole = null !in ring
        val covered = if (whole) (level.view + level.wide).toSet() else level.view.toSet()
        val own = GPlaces.merge(if (whole) view + ring.filterNotNull() else view)
        val more = GPlaces.finer(own, below.mapNotNull(::of).flatten(), level.z)
        val all = if (more.isEmpty()) own else (own + more).sortedWith(compareBy({ -it.rank }, { -it.score }))
        val fine = next.mapNotNull { k -> of(k)?.let { k to it } }.toMap()
        val dots = GPlaces.dots(all, fine) { PlacePins.tileDot(it).isNotEmpty() }.take(MAX_DOTS)
        val standing = capped(GPlaces.standing(own, all, level.z))
        return Shown(level.z, GoogleAreasPlan.boxOf(covered), covered, standing.map { placeOf(it) } + dots.map { placeOf(it, DOT) }, next.toSet(), GoogleAreasPlan.boxOf(level.view.toSet()),
            covered.flatMap { busStops.get(it).orEmpty() }.distinctBy { it.id })
            .also { Log.i(TAG, "places: ${all.size} in ${covered.size} tiles z${level.z}, ${more.size} of them finer, ${dots.size} dots in ${fine.size} of ${next.size} finer tiles") }
    }

    /**
     * The first [MAX_PLACES] of [all], which stands in the order of the tiles' ranks, stations counted apart. They rank over every museum, hospital and hotel,
     * and a city has hundreds of their records: Paris at Google's zoom 14 has 330 stations of 484 names, and 28 of its 83 places went up.
     */
    internal fun capped(all: List<GPlace>): List<GPlace> {
        var stations = 0
        var others = 0
        return all.filter { if (it.kind == GNameKind.STATION) stations++ < MAX_STATIONS else others++ < MAX_PLACES }
    }

    internal fun placeOf(g: GPlace, kind: String = g.kind.name) = Place(
        id = "gt:" + (g.id ?: "${g.title}@${(g.lat * 1e4).toInt()},${(g.lng * 1e4).toInt()}"),
        name = g.title, location = LatLng(g.lat, g.lng), featureId = g.id,
        mapLabel = MapLabel(kind, g.look, (if (g.kind == GNameKind.PLACE && g.lines.isEmpty() && g.local.isEmpty()) GPlaces.broken(g.title) else g.lines).joinToString("\n"), g.local.joinToString("\n"), g.rank, g.size, g.side, g.from),
    )

    fun markerOf(p: Place): MapMarker? = p.mapLabel?.let { MapMarker(p.name, p.location, prominence = it.rank / 1000.0, google = it) }

    /** The zoom from which Google shows the rail stop [st], by its station beside it in the tiles; 0 where they have none. */
    fun stationFrom(st: Transitous.MapStop, places: List<Place>): Float {
        val here = LatLng(st.lat, st.lon)
        return places.filter { it.mapLabel?.kind == GNameKind.STATION.name && it.location.distanceTo(here) < STATION_TWIN_M }
            .minOfOrNull { it.mapLabel?.from ?: 0f } ?: 0f
    }

    /** [places] without what the map already shows: the stations Vela's own stop layer marks (its badge opens the departures at once), and the open place. */
    fun withoutDoubles(places: List<Place>, stops: List<Transitous.MapStop>, open: Place?): List<Place> {
        if (places.none { it.mapLabel != null }) return places
        val rail = stops.filter { stopKind(it.modes) != "bus" }
        return places.filterNot { p ->
            (open?.featureId != null && p.featureId == open.featureId) ||
                (p.mapLabel?.kind == GNameKind.STATION.name && p.mapLabel?.look !in OWN_MARKS && rail.any { p.location.distanceTo(LatLng(it.lat, it.lon)) < STATION_TWIN_M })
        }
    }
    private const val STATION_TWIN_M = 150.0
    /** Marks no stop of Vela's stop layer stands for. */
    private val OWN_MARKS = setOf("ferry", "gondola", "funicular", "terminal")
}
