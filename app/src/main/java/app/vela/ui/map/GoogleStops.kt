package app.vela.ui.map

import app.vela.core.data.transit.Transitous
import app.vela.core.gtiles.GStop
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.ui.AppTune
import app.vela.ui.MapPoiPrefs
import app.vela.ui.TransitLayer
import org.maplibre.android.style.expressions.Expression
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point

/**
 * The stop layer beside Google's tiles (SPEC 8): a bus stop begins at the zoom Google's record names and stands on Google's mark, a stop only Google has joins,
 * and a station's mark waits for the zoom of Google's station. Where no tile is read the layer is as before. Dial `googleStops` 0 turns it off.
 */
internal object GoogleStops {
    /** From here in every stop of the layer is drawn. */
    private const val ALL_FROM = 16f

    fun enabled() = AppTune.on("googleStops", true)

    /** The bus stops the tiles in view mark, none where the settings draw no bus stop. */
    fun marks(shown: GooglePlaces.Shown?): List<GStop> =
        if (!enabled() || !MapPoiPrefs.showTransit.value || !TransitLayer.stopBus.value) emptyList() else shown?.stops.orEmpty()

    /**
     * Short of [ALL_FROM] a feature waits for the zoom it names, and a bus stop is drawn only where Google lists it; a station with no zoom named is drawn
     * from the layer's first. MapLibre takes a filter's zoom at whole zooms, so a stop's number lies a little under its own.
     */
    fun filter(): Expression = Expression.any(
        Expression.gte(Expression.zoom(), Expression.literal(ALL_FROM)),
        Expression.all(
            Expression.lte(Expression.get("from"), Expression.zoom()),
            Expression.any(Expression.neq(Expression.get("kind"), Expression.literal("bus")), Expression.eq(Expression.get("listed"), Expression.literal(1))),
        ),
    )

    /** A feature of the stop layer: [index] in the view model's stops (-1: only Google has it), [curb] the physical stop behind a shared icon. */
    class Spot(val at: LatLng, val name: String, val kind: String, val index: Int, val curb: Int, val from: Float, val listed: Boolean, val gid: String? = null)

    /** The layer's points: the feeds' [stops] with their bus stops on Google's [marks], and Google's own beside them. [places]: the tiles' stations. */
    fun spots(stops: List<Transitous.MapStop>, marks: List<GStop>, places: List<Place>): List<Spot> {
        val members = stops.map { st -> st.curbs.ifEmpty { listOf(st) } }
        val kinds = stops.map { stopKind(it.modes) }
        val feed = members.indices.filter { kinds[it] == "bus" }.flatMap { i -> members[i].map { LatLng(it.lat, it.lon) } }
        val both = Transitous.placeStops(feed, marks)
        val froms = marks.associate { it.at to it.from }
        val moved = both.at.iterator()
        val own = stops.indices.flatMap { i ->
            val bus = kinds[i] == "bus"
            val station = if (bus) 0f else GooglePlaces.stationFrom(stops[i], places)
            members[i].mapIndexedNotNull { n, m ->
                // Null: a second icon on the corner of a stop Google marks.
                val at = (if (bus) moved.next() else LatLng(m.lat, m.lon)) ?: return@mapIndexedNotNull null
                Spot(at, stops[i].name, kinds[i], i, if (stops[i].curbs.isEmpty()) -1 else n, froms[at] ?: station, at in froms)
            }
        }
        return own + both.only.map { Spot(it.at, it.name, "bus", -1, -1, it.from, true, it.id) }
    }

    fun features(spots: List<Spot>, indexProp: String): List<Feature> = spots.map { s ->
        Feature.fromGeometry(Point.fromLngLat(s.at.lng, s.at.lat)).apply {
            addNumberProperty(indexProp, s.index)
            addNumberProperty("curb", s.curb)
            addStringProperty("name", s.name)
            addStringProperty("kind", s.kind)
            addNumberProperty("from", s.from)
            addNumberProperty("listed", if (s.listed) 1 else 0)
            s.gid?.let { addStringProperty("gid", it) }
        }
    }
}
