package app.vela.ui.map

import app.vela.offline.HoodTiles
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

/**
 * Names of countries, regions, counties, cities, towns and neighborhoods on the Vela look (SPEC 6.3, Names): the layers
 * the basemap style does not have, and the text, zoom range and room of the ones it has. [MapTypography] holds
 * the tables, [LabelPolicy] the face, size and ink.
 */
internal object MapNameLayers {
    /** What a drive hides, next to the style's own `label_other` and `label_village`. */
    val HIDDEN_IN_DRIVE = NeighborhoodColors.LAYERS + MapLayerOrder.TOWN_AHEAD

    /** Past this zoom the name of the city, town or village on the screen is gone; it fades out just before. */
    private const val PLACE_MAX_ZOOM = 15f

    // The style's own values on the layers [browseLook] changes, read once per style.
    private val ownSize = mutableMapOf<String, PropertyValue<*>>()
    private val ownSpacing = mutableMapOf<String, PropertyValue<*>>()

    /** Style load, after the basemap's layers are in place and before the palette. [src] is the basemap source,
     *  [name] the text of a place label. */
    fun add(style: Style, src: String, name: Expression, countiesJson: () -> String) {
        ownSize.clear(); ownSpacing.clear(); CityMarkers.newStyle()
        neighborhoods(style, src, name)
        runCatching { earlyRegions(style, src, name) }
        runCatching { lateCountry(style, src, name) }
        runCatching { townsAhead(style, name) }
        runCatching { counties(style, countiesJson) }
    }

    private fun placeLayer(id: String, src: String, filter: Expression, name: Expression) = SymbolLayer(id, src).apply {
        setSourceLayer("place")
        setFilter(filter)
        setProperties(PropertyFactory.textField(name), PropertyFactory.textHaloWidth(LabelPolicy.HALO_DP), PropertyFactory.textHaloBlur(0f))
    }

    private fun classIs(vararg classes: String): Expression =
        Expression.match(Expression.get("class"), Expression.literal(false), *classes.map { Expression.stop(it, true) }.toTypedArray())

    private fun neighborhoods(style: Style, src: String, name: Expression) {
        if (style.getLayer(NeighborhoodColors.SUBURB_LAYER) != null || style.getLayer("poi_r20") == null) return
        fun tier(id: String, source: String, filter: Expression, from: Float) = placeLayer(id, source, filter, name).apply {
            setMinZoom(from)
            setMaxZoom(NeighborhoodColors.MAX)
            setProperties(
                PropertyFactory.textFont(arrayOf(LabelPolicy.FONT_MEDIUM)),
                PropertyFactory.textSize(Expression.raw(MapTypography.neighborhoodSizeJson())),
                PropertyFactory.textTransform(Property.TEXT_TRANSFORM_UPPERCASE),
                PropertyFactory.textLetterSpacing(NeighborhoodColors.LETTER_SPACING),
                PropertyFactory.symbolSortKey(rankBand()),
            )
        }
        // Just under `label_other`, which drew these names before, so they place before the shops: under those they
        // lost every spot from zoom 13 in a dense city.
        val suburbs = tier(NeighborhoodColors.SUBURB_LAYER, src, classIs(NeighborhoodColors.CLASS_SUBURB), NeighborhoodColors.SUBURB_MIN)
        style.addLayerBelow(suburbs, if (style.getLayer("label_other") != null) "label_other" else "poi_r20")
        val small = classIs(NeighborhoodColors.CLASS_QUARTER, NeighborhoodColors.CLASS_NEIGHBOURHOOD)
        style.addLayerBelow(tier(NeighborhoodColors.QUARTER_LAYER, src, small, NeighborhoodColors.QUARTER_MIN), NeighborhoodColors.SUBURB_LAYER)
        if (style.getSource(HoodTiles.SOURCE) != null) {
            val ahead = tier(NeighborhoodColors.AHEAD_LAYER, HoodTiles.SOURCE, small, HoodTiles.FADE_FROM)
            ahead.setMaxZoom(HoodTiles.END)
            ahead.setProperties(PropertyFactory.textOpacity(fade(HoodTiles.FADE_FROM to 0f, HoodTiles.FADE_FULL to 1f)))
            style.addLayerBelow(ahead, NeighborhoodColors.QUARTER_LAYER)
        }
        // `label_other` draws whatever is not listed here, so no name is drawn twice. Hamlets keep it.
        (style.getLayer("label_other") as? SymbolLayer)?.setFilter(Expression.not(classIs(
            "city", "continent", "country", "state", "province", "town", "village",
            NeighborhoodColors.CLASS_SUBURB, NeighborhoodColors.CLASS_QUARTER, NeighborhoodColors.CLASS_NEIGHBOURHOOD,
        )))
    }

    /** `rank` in six bands: MapLibre draws each distinct sort key on its own, and a tile has dozens of ranks. */
    private fun rankBand(): Expression = Expression.step(
        Expression.coalesce(Expression.get("rank"), Expression.literal(99)), Expression.literal(0),
        Expression.stop(3, 1), Expression.stop(6, 2), Expression.stop(11, 3), Expression.stop(21, 4), Expression.stop(41, 5),
    )

    private fun earlyRegions(style: Style, src: String, name: Expression) {
        if (style.getLayer(MapLayerOrder.REGION_EARLY) != null || style.getLayer("label_state") == null) return
        val boxes = MapTypography.EARLY_REGION_BOXES.map { (w, s, e, n) ->
            Expression.within(Polygon.fromLngLats(listOf(listOf(
                Point.fromLngLat(w, s), Point.fromLngLat(e, s), Point.fromLngLat(e, n), Point.fromLngLat(w, n), Point.fromLngLat(w, s)))))
        }
        val large = Expression.lte(Expression.coalesce(Expression.get("rank"), Expression.literal(99)), Expression.literal(MapTypography.EARLY_REGION_MAX_RANK))
        val layer = placeLayer(MapLayerOrder.REGION_EARLY, src, Expression.all(classIs("state"), Expression.any(large, *boxes.toTypedArray())), name)
        layer.setMinZoom(MapTypography.EARLY_REGION_MIN_ZOOM)
        layer.setMaxZoom(MapTypography.REGION_MIN_ZOOM)
        layer.setProperties(*regionLook())
        style.addLayerBelow(layer, "label_state")
    }

    private fun regionLook(): Array<PropertyValue<*>> = arrayOf(
        PropertyFactory.textFont(arrayOf(LabelPolicy.FONT_MEDIUM)),
        PropertyFactory.textSize(Expression.raw(MapTypography.regionSizeJson())),
        PropertyFactory.textTransform(Property.TEXT_TRANSFORM_UPPERCASE),
        PropertyFactory.textLetterSpacing(MapTypography.REGION_TRACKING_EM),
    )

    private fun lateCountry(style: Style, src: String, name: Expression) {
        if (style.getLayer(MapLayerOrder.COUNTRY_LATE) != null || style.getLayer("label_city") == null) return
        val layer = placeLayer(MapLayerOrder.COUNTRY_LATE, src, classIs("country"), name)
        layer.setMinZoom(MapTypography.COUNTRY_LATE_FROM_ZOOM)
        layer.setProperties(
            PropertyFactory.textFont(arrayOf(LabelPolicy.FONT_REGULAR)),
            PropertyFactory.textSize(Expression.raw(MapTypography.countryLateSizeJson())),
            PropertyFactory.textMaxWidth(8f),
            PropertyFactory.textVariableAnchor(arrayOf(Property.TEXT_ANCHOR_CENTER, Property.TEXT_ANCHOR_TOP, Property.TEXT_ANCHOR_BOTTOM)),
            PropertyFactory.textRadialOffset(0.2f),
        )
        style.addLayerBelow(layer, "label_city")
    }

    /** Villages and hamlets between zoom 10 and 11, before the basemap's own tiles carry them ([HoodTiles]). */
    private fun townsAhead(style: Style, name: Expression) {
        if (style.getSource(HoodTiles.TOWN_SOURCE) == null || style.getLayer(MapLayerOrder.TOWN_AHEAD) != null || style.getLayer("label_village") == null) return
        val layer = placeLayer(MapLayerOrder.TOWN_AHEAD, HoodTiles.TOWN_SOURCE, classIs("village", "hamlet"), name)
        layer.setMinZoom(10f)
        layer.setMaxZoom(11f)
        layer.setProperties(
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_BOTTOM), // as `label_village`: a name both carry lands on itself and one drops
            PropertyFactory.textMaxWidth(8f),
        )
        style.addLayerBelow(layer, "label_village")
    }

    /** County names, a source of their own, placed after every town. */
    private fun counties(style: Style, json: () -> String) {
        if (style.getLayer(CountyLabels.LAYER) != null || style.getLayer("label_state") == null) return
        if (style.getSource(CountyLabels.SOURCE) == null) {
            val points = CountyLabels.parse(json()).map { r ->
                Feature.fromGeometry(Point.fromLngLat(r.lng, r.lat)).also { it.addStringProperty("name", r.name) }
            }
            style.addSource(GeoJsonSource(CountyLabels.SOURCE, FeatureCollection.fromFeatures(points)))
        }
        style.addLayerBelow(SymbolLayer(CountyLabels.LAYER, CountyLabels.SOURCE).apply {
            setMinZoom(CountyLabels.MIN_ZOOM)
            setMaxZoom(CountyLabels.MAX_ZOOM)
            setProperties(
                PropertyFactory.textField(Expression.get("name")),
                PropertyFactory.textFont(arrayOf(LabelPolicy.FONT_REGULAR)),
                PropertyFactory.textSize(CountyLabels.SIZE_SP),
                PropertyFactory.textTransform(Property.TEXT_TRANSFORM_UPPERCASE),
                PropertyFactory.textLetterSpacing(CountyLabels.TRACKING_EM),
                PropertyFactory.textMaxWidth(CountyLabels.MAX_WIDTH_EM),
                // A name moves to a free side of its point instead of dropping.
                PropertyFactory.textVariableAnchor(arrayOf(Property.TEXT_ANCHOR_CENTER, Property.TEXT_ANCHOR_TOP, Property.TEXT_ANCHOR_BOTTOM, Property.TEXT_ANCHOR_LEFT, Property.TEXT_ANCHOR_RIGHT)),
                PropertyFactory.textRadialOffset(0.6f),
                PropertyFactory.textHaloWidth(1.2f),
            )
        }, "label_state")
    }

    /**
     * The text, zoom range and room of the place names, on the phone and the car. [name] is the label text for
     * the "Names on the map" setting. [twoLines] writes the local script under an English name; [editable] is
     * false when [name] has two names already, and then it is used as it is. Style load only: a filter
     * written later lays the whole basemap out again.
     */
    fun texts(style: StyleLayers, name: Expression, twoLines: Boolean, editable: Boolean) {
        val base = name.toString()
        fun local(json: String) = if (twoLines) MapTypography.withLocalLineJson(json) else json
        fun short(words: List<Pair<String, String>>) = if (editable) MapTypography.replaceFirstJson(base, words) else base
        fun edit(id: String, block: (SymbolLayer) -> Unit) { runCatching { (style.getLayer(id) as? SymbolLayer)?.let(block) } }
        // A name in two scripts has formatted text in it, which goes to the layer as it is.
        fun text(id: String, json: String) = edit(id) { it.setProperties(PropertyFactory.textField(if (editable) Expression.raw(json) else name)) }

        for (id in LabelPolicy.PLACE_NAME_LAYERS + MapLayerOrder.COUNTRY_LATE) text(id, local(base))
        val hood = local(short(MapTypography.NEIGHBORHOOD_SHORT))
        for (id in NeighborhoodColors.LAYERS) text(id, hood)
        val region = short(MapTypography.REGION_SUFFIXES.map { it to "" })
        for (id in listOf("label_state", MapLayerOrder.REGION_EARLY)) text(id, region)

        // A hamlet is written like any town; the style's spaced capitals are the neighborhoods' look. The car's
        // pictures have no layers of ours, so there one layer still draws both.
        if (style.getLayer(NeighborhoodColors.SUBURB_LAYER) != null) edit("label_other") { it.setProperties(PropertyFactory.textTransform(Property.TEXT_TRANSFORM_NONE), PropertyFactory.textLetterSpacing(0f)) }
        for (id in listOf("label_city_capital", "label_city", "label_town", "label_village")) edit(id) {
            it.maxZoom = PLACE_MAX_ZOOM
            it.setProperties(PropertyFactory.textOpacity(fade(PLACE_MAX_ZOOM - 0.3f to 1f, PLACE_MAX_ZOOM - 0.05f to 0f)))
        }
        edit("label_city") {
            it.setFilter(Expression.raw(MapTypography.cityFilterJson(false)))
            it.setProperties(
                PropertyFactory.symbolSortKey(Expression.raw(MapTypography.citySortKeyJson())),
                PropertyFactory.textPadding(Expression.raw(MapTypography.cityPaddingJson(MapTypography.CITY_PAD_DP))),
            )
        }
        edit("label_city_capital") { it.setFilter(Expression.raw(MapTypography.cityFilterJson(true))) }
        for (id in COUNTRIES) edit(id) {
            it.setProperties(PropertyFactory.textSize(Expression.raw(MapTypography.countrySizeJson())))
            if (style.getLayer(MapLayerOrder.COUNTRY_LATE) != null) it.maxZoom = MapTypography.COUNTRY_LATE_FROM_ZOOM
        }
        edit("label_state") {
            it.setFilter(classIs("state", "province"))
            it.minZoom = MapTypography.REGION_MIN_ZOOM
            it.maxZoom = MapTypography.REGION_MAX_ZOOM
            it.setProperties(*regionLook())
        }
    }

    /** The ink of regions, counties, airports, countries and neighborhoods, after the palette and before [LabelPolicy]. */
    fun inks(style: StyleLayers, dark: Boolean, amoled: Boolean, classic: Boolean) {
        fun ink(id: String, hex: String) = runCatching { style.getLayer(id)?.setProperties(PropertyFactory.textColor(hex)) }
        for (id in listOf("label_state", MapLayerOrder.REGION_EARLY)) ink(id, if (dark) MapTypography.REGION_INK_DARK else MapTypography.REGION_INK_LIGHT)
        ink(CountyLabels.LAYER, if (dark) CountyLabels.INK_DARK else CountyLabels.INK_LIGHT)
        ink("airport", if (dark) MapTypography.AIRPORT_INK_DARK else MapTypography.AIRPORT_INK_LIGHT)
        for (id in COUNTRIES + MapLayerOrder.COUNTRY_LATE) ink(id, if (dark) MapTypography.COUNTRY_INK_DARK else MapTypography.COUNTRY_INK_LIGHT)
        val palette = NeighborhoodColors.palette(dark, amoled, classic)
        for (id in NeighborhoodColors.LAYERS) runCatching {
            style.getLayer(id)?.setProperties(PropertyFactory.textColor(NeighborhoodColors.text(palette)), PropertyFactory.textHaloColor(NeighborhoodColors.halo(palette)))
        }
        runCatching { style.getLayer(CountyLabels.LAYER)?.setProperties(PropertyFactory.textHaloColor(NeighborhoodColors.halo(palette))) }
    }

    /**
     * The browse map writes cities by importance, with a dot before the name far out. A drive ([browse] false)
     * puts back what the style had. Called at style load and when a drive starts or ends.
     */
    fun browseLook(style: Style, browse: Boolean, density: Float) {
        if (style.getLayer(MapLayerOrder.COUNTRY_LATE) == null) return // another look keeps its own cities
        runCatching { CityMarkers.apply(style, browse, density) }
        for ((id, capital) in listOf("label_city_capital" to true, "label_city" to false)) runCatching {
            val l = style.getLayer(id) as? SymbolLayer ?: return@runCatching
            val size = ownSize.getOrPut(id) { l.textSize }
            val spacing = ownSpacing.getOrPut(id) { l.textLetterSpacing }
            if (browse) l.setProperties(
                PropertyFactory.textSize(Expression.raw(if (capital) MapTypography.capitalSizeJson() else MapTypography.citySizeJson())),
                PropertyFactory.textLetterSpacing(Expression.raw(MapTypography.zoomCurveJson(if (capital) MapTypography.CAPITAL_TRACKING_EM else MapTypography.CITY_TRACKING_EM))),
            ) else l.setProperties(size, spacing)
        }
    }

    /** City, town and country names place before the icons of shops and places ([MapLayerOrder.placeNames]). The place
     *  layers that come later go under them. */
    fun raise(style: Style) = runCatching {
        val move = MapLayerOrder.placeNames(StyleStack(style)) ?: return@runCatching
        for (id in move.ids) {
            val l = style.getLayer(id) ?: continue
            style.removeLayer(l)
            style.place(l, move.slot)
        }
    }

    private val COUNTRIES = listOf("label_country_1", "label_country_2", "label_country_3")

    private fun fade(vararg stops: Pair<Float, Float>): Expression =
        Expression.interpolate(Expression.linear(), Expression.zoom(), *stops.map { (z, v) -> Expression.stop(z, v) }.toTypedArray())
}
