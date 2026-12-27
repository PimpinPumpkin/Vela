package app.vela.ui.map

import app.vela.core.gtiles.GNameKind
import app.vela.core.gtiles.GPlaces
import app.vela.core.model.MapLabel
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * Draws the names of [GooglePlaces] that are no pins (towns, neighborhoods, waters, islands, parks and plazas without an icon, stations, parking) and makes
 * room for all of them. The pins themselves go through the ambient place layer.
 *
 * Making room, once per covered rectangle and only while the map rests: the open places, the basemap's points and parking lots inside it are filtered out
 * (their sources hold nothing else, so no road is laid out again), and the basemap's own towns, lakes and airports are switched off by zoom, which lays out
 * nothing either; transparent names would keep their room and take it from the places beside them. Outside the rectangle the places stay. No tiles, no rectangle: the map is as before.
 */
internal object GooglePlaceLayers {
    private const val SRC = "vela-gname-src"
    private const val PFX = "vela-gname-"
    /** Towns and cities, over the other names here. */
    private const val CITY = PFX + "city"
    private const val TOWN = PFX + "town"
    private const val HOOD = PFX + "hood"
    private const val WATER = PFX + "water"
    private const val AREA = PFX + "area"
    /** The `k` of a landmark with Google's picture. */
    private const val LAND = "LAND"
    private const val STATION = PFX + "station"
    private const val LOT = PFX + "lot"
    private const val TERMINAL = PFX + "terminal"
    private val BASE_TOWNS = listOf("label_city_capital", "label_city", "label_town", "label_village", "label_other")
    private val BASE_WATER = listOf("water_name_point_label", "water_name_line_label")
    private val BASE_AIRPORT = listOf("airport")
    private val BASE_LOTS = listOf("vela-osm-parking")

    /** True outside the covered rectangle, for the filters of the layers that step aside; null = nothing covered. */
    var exclude: Expression? = null
        private set
    /** Goes up with every change of [exclude]. */
    var revision = 0
        private set
    private var box: GoogleAreasPlan.Box? = null
    private var filled = false
    private val hidden = HashMap<String, Float>() // layer to its own lowest zoom
    private var waterRead = false // the style numbers of Google's water names still hold
    private var pinsCollide = false
    private const val FONT = "Noto Sans Regular"
    private const val NAME_SP = 12f
    /** Vela's own place pins may lie over each other from zoom 17, where a strip of shops fills the screen. */
    val PIN_OVERLAP: Expression get() = Expression.step(Expression.zoom(), Expression.literal(false), Expression.stop(17f, Expression.literal(true)))
    private val lotFilters = HashMap<String, Expression?>()

    /**
     * The places of both sources reach half a screen past the view and no further, so a tile finer than this cuts them into more pieces without leaving one
     * out, and every piece is a draw call of its own for each layer and [sortBand]: up to eight tiles on a tilted screen, one or two like this.
     */
    const val POINT_TILES = 15
    /** The sort key of a place off Google's tiles. Each value costs an icon, a halo and a text draw in every tile and Google's ranks run from
     *  4 to 23, a dozen half steps in one view. Inside a tile the places already stand in the order of their rank; three bands keep it between tiles. */
    fun sortBand(prominence: Double): Double = if (prominence >= 14.0) 0.0 else if (prominence >= 9.0) 1.0 else 2.0

    /** A town's place in line: the larger one is placed first. Far out it is the zoom Google shows it from, which its far rank holds, the
     *  earlier the sooner; nearer, its size (3 large to 10 small), since the near ranks put a suburb over its city. */
    fun townOrder(size: Int, prominence: Double, far: Boolean): Double = if (far) 31.0 - kotlin.math.floor(prominence * 1000 / 512) else size.toDouble()

    /**
     * Pins go by [MapLabel.from], the zoom from which Google shows each, not by the tile's rank, which follows the kind of place: on 34 stills beside its tiles
     * that order gave 93 of 100 of Google's names, against 91 by rank. And a pin seen further out stays when one zooms in: what comes in there is placed after
     * it. The number is a place in the upload's order (higher first), the band is the sort key between tiles.
     */
    fun pinOrder(l: MapLabel?, prominence: Double): Double =
        if (l == null || l.kind != GNameKind.PLACE.name) prominence else if (l.from <= 0f) prominence / 100 else 40.0 - l.from
    fun pinBand(from: Float, prominence: Double): Double = if (from <= 0f) sortBand(prominence) else if (from <= 15.5f) 0.0 else if (from <= 17.5f) 1.0 else 2.0

    /** The order the places go up in. Of features with one sort key MapLibre places the LATER one first (`lower_bound` in its `symbol_layout.cpp`), so what
     *  is to be placed first comes last. */
    fun uploadOrder(markers: List<MapMarker>): List<IndexedValue<MapMarker>> =
        markers.withIndex().sortedByDescending { pinOrder(it.value.google, it.value.prominence) }.asReversed()

    /** The one place of a name whose side the tile names (`side` 3: left of the pin, 2: right), as `text-anchor` (also its justification) and `text-offset`. */
    const val SIDE_ANCHOR = "[\"match\",[\"get\",\"side\"],3,\"right\",\"left\"]"
    const val SIDE_OFFSET = "[\"match\",[\"get\",\"side\"],3,[\"literal\",[-1.4,-1.2]],[\"literal\",[1.4,-1.2]]]"

    /** Drawn by the ambient place layer: a place with a pin. Parking wears a badge without a tail, like a station. */
    fun isPin(l: MapLabel): Boolean = l.kind == GNameKind.PLACE.name && l.look != "parking" && !isLandmark(l)
    /** A landmark Google draws, with its picture: it stands in the areas' layer and not among the pins. */
    private fun isLandmark(l: MapLabel): Boolean = l.kind == GNameKind.PLACE.name && l.pic.isNotEmpty() && GooglePictures.on()
    /** Before the areas, and among themselves by the zoom Google draws them from: of two places with one key the later in the upload is placed first, so each has its own. */
    internal fun landmarkSort(from: Float): Double = from - 100.0
    /** Drawn here: neither a pin nor a dot, which both come out of the ambient source. */
    private fun isName(l: MapLabel): Boolean = !isPin(l) && l.kind != GooglePlaces.DOT

    private fun text(): Expression = Expression.format(
        Expression.formatEntry(Expression.string(Expression.get("name"))),
        Expression.formatEntry(Expression.string(Expression.coalesce(Expression.get("loc"), Expression.literal(""))),
            Expression.FormatOption.formatFontScale(0.9)),
    )

    /** A basemap's text size as another layer can take it: a getter hands an expression over as raw JSON, which the setter refuses. */
    internal fun takenSize(size: PropertyValue<Float>): PropertyValue<*> =
        if (size.isExpression) PropertyFactory.textSize(checkNotNull(size.expression)) else size

    /** The empty source and its layers, on a style that has none. */
    fun add(style: Style, ambient: String) {
        if (style.getSource(SRC) != null) return
        exclude = null; box = null; filled = false; revision++
        hidden.clear(); lotFilters.clear(); pinsCollide = false
        style.addSource(GeoJsonSource(SRC, GeoJsonOptions().withMaxZoom(POINT_TILES)))
        fun layer(id: String, vararg kinds: String) = SymbolLayer(id, SRC).withFilter(
            Expression.any(*kinds.map { Expression.eq(Expression.get("k"), Expression.literal(it)) }.toTypedArray()),
        ).withProperties(
            PropertyFactory.textField(text()), PropertyFactory.symbolSortKey(Expression.get("sort")),
            PropertyFactory.textFont(arrayOf(FONT)), PropertyFactory.textSize(NAME_SP), PropertyFactory.textHaloWidth(1.1f), PropertyFactory.textMaxWidth(12f),
        )
        // Each wears the face of the basemap's names it stands in for; towns and neighborhoods take Google's sizes ([GoogleNameSizes]).
        fun SymbolLayer.like(id: String, vararg also: PropertyValue<*>) = apply {
            (style.getLayer(id) as? SymbolLayer)?.let { b -> runCatching { setProperties(*arrayOf(b.textFont, takenSize(b.textSize), b.textLetterSpacing, b.textTransform).map(::worn).toTypedArray()) } }
            setProperties(*also)
        }
        val big = Expression.lte(Expression.get("rank"), Expression.literal(5))
        val cities = layer(CITY, GNameKind.CITY.name).like("label_city", PropertyFactory.textSize(GoogleNameSizes.city())).apply { setFilter(Expression.all(checkNotNull(filter), big)) }
        val towns = layer(TOWN, GNameKind.CITY.name).like("label_town", PropertyFactory.textSize(GoogleNameSizes.town())).apply { setFilter(Expression.all(checkNotNull(filter), Expression.not(big))) }
        val hoods = layer(HOOD, GNameKind.HOOD.name).like("label_other", PropertyFactory.textSize(GoogleNameSizes.hood()))
        val waters = layer(WATER, GNameKind.WATER.name, GNameKind.ISLAND.name).like(BASE_WATER[0])
        for (l in listOf(cities, towns)) l.maxZoom = GoogleNameSizes.UP_TO
        fun badge(id: String, kind: String, font: String, sp: Float, left: Boolean, rise: Float = 0f) = layer(id, kind).withProperties(
            PropertyFactory.iconImage(if (id == STATION) StationBadges.image() else Expression.get("icon")), PropertyFactory.iconSize(1f),
            PropertyFactory.textFont(arrayOf(font)), PropertyFactory.textSize(sp), PropertyFactory.textOptional(true),
            PropertyFactory.textJustify(Property.TEXT_JUSTIFY_AUTO),
        ).also { l ->
            // A station's name keeps clear of its whole row of marks, on the left first.
            if (id == STATION) l.setProperties(PropertyFactory.textVariableAnchor(arrayOf(Property.TEXT_ANCHOR_RIGHT, Property.TEXT_ANCHOR_LEFT)), PropertyFactory.textRadialOffset(StationBadges.gap()))
            else l.setProperties(PropertyFactory.textVariableAnchorOffset(slots(left, rise)))
        }
        val under = listOf(ambient)
        put(style, badge(LOT, "LOT", FONT, NAME_SP, left = false), below = under)
        put(style, badge(STATION, GNameKind.STATION.name, FONT, NAME_SP, left = true), above = ambient) // these three over the pins, as Google ranks them
        // An airport terminal's mark stands ON its point, its name beside its middle.
        put(style, badge(TERMINAL, "TERMINAL", FONT, NAME_SP, left = true, rise = -0.9f)
            .withProperties(PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM)), above = ambient)
        // A landmark stands in the areas' layer: Google's picture on its point, the name under it, left out where it has no room while the drawing stays.
        put(style, layer(AREA, GNameKind.AREA.name, LAND).withProperties(
            PropertyFactory.iconImage(Expression.get("icon")), PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM), PropertyFactory.textOptional(true),
            PropertyFactory.textAnchor(Expression.switchCase(Expression.has("icon"), Expression.literal(Property.TEXT_ANCHOR_TOP), Expression.literal(Property.TEXT_ANCHOR_CENTER))),
        ), above = ambient)
        for (l in listOf(waters, hoods, towns, cities)) put(style, l, above = ambient)
    }

    private fun put(style: Style, l: SymbolLayer, above: String? = null, below: List<String> = emptyList()) {
        val under = below.firstOrNull { style.getLayer(it) != null }
        if (above != null && style.getLayer(above) != null) style.addLayerAbove(l, above) else if (under != null) style.addLayerBelow(l, under) else style.addLayer(l)
    }

    /** Beside the badge, below, above: a station's name is on its left first, a car park's on its right, as Google sets them. */
    private fun slots(left: Boolean, rise: Float): Array<Any> {
        val gap = 1.4f
        val sides = listOf<Pair<Any, Any>>(Property.TEXT_ANCHOR_RIGHT to arrayOf(-gap, rise), Property.TEXT_ANCHOR_LEFT to arrayOf(gap, rise))
        val order = (if (left) sides else sides.reversed()) + listOf(Property.TEXT_ANCHOR_TOP to arrayOf(0f, 1.2f + rise), Property.TEXT_ANCHOR_BOTTOM to arrayOf(0f, 2 * rise - (if (rise == 0f) 1.2f else 0.2f)))
        return order.flatMap { listOf(it.first, it.second) }.toTypedArray()
    }

    /** Main thread, with the ambient upload: the names of [markers] that are no pins, and the room for all of them. True when [exclude] changed. */
    fun upload(style: Style, ambient: String, markers: List<MapMarker>, indexProp: String, dark: Boolean): Boolean {
        val src = style.getSourceAs<GeoJsonSource>(SRC) ?: return false
        val named = markers.withIndex().filter { it.value.google != null }
        val far = (GooglePlaces.painted?.z ?: 99) <= GPlaces.FAR_TILES
        val rest = named.filter { isName(it.value.google!!) }
        if (filled || rest.isNotEmpty()) src.setGeoJson(FeatureCollection.fromFeatures(rest.asReversed().map { (i, m) ->
            val l = m.google!!
            Feature.fromGeometry(Point.fromLngLat(m.location.lng, m.location.lat)).apply {
                addStringProperty("k", if (l.kind == GNameKind.PLACE.name) (if (isLandmark(l)) LAND else "LOT") else if (l.look == "terminal") "TERMINAL" else l.kind)
                addStringProperty("name", l.text)
                if (l.local.isNotEmpty()) addStringProperty("loc", (if (l.text.isEmpty()) "" else "\n") + l.local)
                addNumberProperty("rank", l.size)
                if (l.kind == GNameKind.CITY.name && l.look == "capital") addBooleanProperty("cap", true) // its ring ([CityRings])
                addNumberProperty("sort", if (isLandmark(l)) landmarkSort(l.from) else if (l.kind == GNameKind.CITY.name) townOrder(l.size, m.prominence, far) else sortBand(m.prominence))
                addNumberProperty(indexProp, i)
                when (l.kind) {
                    GNameKind.STATION.name -> if (l.look == "terminal") addStringProperty("icon", StationBadges.TERMINAL) else {
                        StationBadges.ensure(style, l.look)
                        StationBadges.wear(this, l.look, NAME_SP)
                        // Google's sign for a system where Vela has only the plain badge for it; the marks Vela draws itself, and rows of several, stay.
                        if (l.pic.isNotEmpty() && '+' !in l.look && !l.look.startsWith("mark-") && GooglePictures.on()) {
                            addStringProperty("sign", GooglePictures.sign(style, l, dark) { StationBadges.row(l.look, it) })
                            StationBadges.wearSign(this, NAME_SP)
                        }
                    }
                    GNameKind.PLACE.name -> if (!isLandmark(l)) addStringProperty("icon", StationBadges.LOT) else {
                        addStringProperty("icon", GooglePictures.landmark(style, l, dark))
                        addStringProperty("gink", if (dark) "#DADCE0" else "#3C4043") // Google's ink under its drawings
                    }
                    GNameKind.AREA.name -> addStringProperty("gink", PlacePins.ink(l.look, dark))
                }
            }
        }))
        filled = rest.isNotEmpty()
        val kinds = named.mapTo(HashSet()) { it.value.google!!.kind }
        val on = kinds.isNotEmpty()
        waterRead = waterRead || GNameKind.WATER.name in kinds
        off(style, BASE_TOWNS, on)
        off(style, BASE_WATER, on && waterRead)
        off(style, BASE_AIRPORT, on && (GooglePlaces.painted?.z ?: 0) >= AIRPORT_TILES)
        if (on != pinsCollide) style.getLayer(ambient)?.let { l ->
            // Google's pins take room from each other at every zoom and leave a dot; Vela's own all draw from zoom 17.
            l.setProperties(PropertyFactory.iconAllowOverlap(if (on) Expression.literal(false) else PIN_OVERLAP))
            pinsCollide = on
        }
        val next = if (named.isEmpty()) null else GooglePlaces.painted?.let { room(box, it) }
        if (next === box) return false
        box = next
        exclude = next?.let { Expression.not(Expression.within(polygon(it))) }
        revision++
        for (id in BASE_LOTS) (style.getLayer(id) as? SymbolLayer)?.let { l ->
            if (id !in lotFilters) lotFilters[id] = l.filter
            val own = lotFilters[id]
            (listOfNotNull(own, exclude)).let { f -> l.setFilter(if (f.isEmpty()) Expression.literal(true) else if (f.size == 1) f[0] else Expression.all(*f.toTypedArray())) }
        }
        return true
    }
    /**
     * The rectangle Vela's own places leave: the one in force while it still holds the screen, else the new one with a screen or two to spare. Each change of it
     * lays out every tile of the basemap and of the open places again, and it used to change at every step of a zoom and every pan of a tile.
     */
    internal fun room(now: GoogleAreasPlan.Box?, s: GooglePlaces.Shown): GoogleAreasPlan.Box =
        if (now != null && now.contains(s.need)) now else s.box.grown(1.0).clippedTo(GoogleAreasPlan.Box(0.0, 0.0, 1.0, 1.0))

    /** Google's airports carry their pin from this tile zoom. */
    private const val AIRPORT_TILES = 11

    private fun polygon(b: GoogleAreasPlan.Box): org.maplibre.geojson.Polygon {
        fun at(x: Double, y: Double) = Point.fromLngLat(x * 360 - 180, Math.toDegrees(kotlin.math.atan(kotlin.math.sinh(Math.PI * (1 - 2 * y)))))
        return org.maplibre.geojson.Polygon.fromLngLats(listOf(listOf(at(b.x0, b.y0), at(b.x1, b.y0), at(b.x1, b.y1), at(b.x0, b.y1), at(b.x0, b.y0))))
    }

    /** Off by zoom: not drawn, not placed, not found by a tap. Back on, the tiles that came in meanwhile hold nothing of the layer; one changed layout value
     *  (the angle limit of names on a curve, a degree apart) makes the engine read its source again, once a source. */
    private fun off(style: Style, ids: List<String>, hide: Boolean) {
        val back = ArrayList<SymbolLayer>()
        for (id in ids) {
            if (!hide && id !in hidden) continue
            val l = style.getLayer(id) as? SymbolLayer ?: continue
            if (!hide) { l.minZoom = hidden.remove(id) ?: 0f; back += l }
            else if (l.minZoom != OFF_ZOOM) { hidden[id] = l.minZoom; l.minZoom = OFF_ZOOM } // also after another pass has set it
        }
        back.distinctBy { it.sourceId }.forEach { l -> l.setProperties(PropertyFactory.textMaxAngle(if (l.textMaxAngle.value == 46f) 45f else 46f)) }
    }
    private const val OFF_ZOOM = 24f

    /** The inks and halos of the theme; the palette pass has just set the basemap's own names, so the ones that are off are switched off again. */
    fun paint(style: StyleLayers, dark: Boolean, amoled: Boolean) {
        fun set(id: String, vararg p: PropertyValue<*>) { style.getLayer(id)?.setProperties(*p) }
        val halo = PropertyFactory.textHaloColor(if (amoled) "#000000" else if (dark) "#11161C" else "#FFFFFF")
        fun like(id: String, base: String, or: String) = set(id, (style.getLayer(base) as? SymbolLayer)?.let { b -> runCatching { b.textColor }.getOrNull() } ?: PropertyFactory.textColor(or), halo)
        like(CITY, "label_city", if (dark) "#c3cad6" else "#333333"); like(TOWN, "label_town", if (dark) "#c3cad6" else "#333333")
        like(HOOD, "label_other", if (dark) "#c3cad6" else "#666666"); like(WATER, BASE_WATER[0], if (dark) "#6f9ad6" else "#5d8fc2")
        set(AREA, PropertyFactory.textColor(Expression.toColor(Expression.get("gink"))), halo)
        val station = PropertyFactory.textColor(if (dark) "#C8C8C8" else "#3B5162")
        set(STATION, station, halo); set(TERMINAL, station, halo)
        set(LOT, PropertyFactory.textColor(PlacePins.ink("parking", dark)), halo)
        if (style.getLayer(TOWN) != null) for (id in hidden.keys.toList()) style.getLayer(id)?.let { l -> if (l.minZoom != OFF_ZOOM) { hidden[id] = l.minZoom; l.minZoom = OFF_ZOOM } }
    }
}
