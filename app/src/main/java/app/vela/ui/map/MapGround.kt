package app.vela.ui.map

import android.graphics.Color
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer

/** A color by zoom: MapLibre zooms and `#RRGGBB`, linear between two stops, flat outside them. */
internal typealias Ramp = List<Pair<Float, String>>

internal object Ramps {
    private fun rgb(hex: String): Int = hex.substring(1).toInt(16)

    /** The color (0xRRGGBB) of [stops] at [zoom]. */
    fun at(stops: Ramp, zoom: Float): Int {
        if (zoom <= stops.first().first) return rgb(stops.first().second)
        if (zoom >= stops.last().first) return rgb(stops.last().second)
        val i = stops.indexOfLast { it.first <= zoom }
        val (z0, c0) = stops[i]
        val (z1, c1) = stops[i + 1]
        val f = (zoom - z0) / (z1 - z0)
        val a = rgb(c0)
        val b = rgb(c1)
        fun ch(shift: Int) = Math.round(((a shr shift) and 0xFF) + (((b shr shift) and 0xFF) - ((a shr shift) and 0xFF)) * f)
        return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    fun color(hex: String): Expression = Expression.color(Color.parseColor(hex))

    /** One interpolate on the zoom at the top: a zoom expression inside a case or a match is a style error. */
    fun expression(stops: Ramp): Expression = if (stops.size == 1) color(stops[0].second)
        else Expression.interpolate(Expression.linear(), Expression.zoom(), *stops.map { (z, c) -> Expression.stop(z, color(c)) }.toTypedArray())

    /** One layer, two ramps: [yes] for the roads [which] picks (it is given the zoom of the stop), [no] for the others. */
    fun either(yes: Ramp, no: Ramp, which: (Float) -> Expression): Expression =
        Expression.interpolate(Expression.linear(), Expression.zoom(), *(yes + no).map { it.first }.distinct().sorted().map { z ->
            fun paint(stops: Ramp) = Expression.color(at(stops, z) or 0xFF000000.toInt())
            Expression.stop(z, Expression.switchCase(which(z), paint(yes), paint(no)))
        }.toTypedArray())
}

/** Roads of one layer that are drawn apart, as filters on the tile's tags. */
internal object RoadKind {
    /** Networks whose primary roads are highway blue at every zoom. */
    private val HIGHWAY_NETWORKS = arrayOf("us-highway", "ca-provincial", "ca-transcanada")
    /** US state routes are highway blue in the wide view and streets up close. */
    private const val STATE_UNTIL = 11.5f

    private fun isClass(c: String) = Expression.eq(Expression.get("class"), Expression.literal(c))
    private fun network(names: Array<String>) = Expression.match(
        Expression.get("network"), Expression.literal(false),
        *names.map { Expression.stop(it, Expression.literal(true)) }.toTypedArray(),
    )

    /** Highway blue on the trunk and primary layer. */
    fun highway(zoom: Float): Expression =
        Expression.any(isClass("trunk"), network(if (zoom <= STATE_UNTIL) HIGHWAY_NETWORKS + "us-state" else HIGHWAY_NETWORKS))

    fun edge(highway: String, street: String): Expression = Expression.switchCase(highway(99f), Ramps.color(highway), Ramps.color(street))

    /** An alley, or a plain two-way service road. */
    fun lane(): Expression = Expression.any(
        Expression.eq(Expression.get("service"), Expression.literal("alley")),
        Expression.all(
            Expression.not(Expression.has("service")),
            Expression.eq(Expression.coalesce(Expression.get("oneway"), Expression.literal(0)), Expression.literal(0)),
        ),
    )

    fun numbered(): Expression = Expression.any(Expression.has("network"), isClass("trunk"))
}

/** The light Modern colors. Roads are pale while the view is wide and gain contrast as it closes in, so a city at zoom 12 is
 *  not a net of blue-gray lines and a street at zoom 18 still stands out from its blocks. */
internal object LightGround {
    const val LAND = "#F8F7F7"
    const val WATER = "#90DAEE"
    /** Parks and lawns; [FIELD] is woods, wetland, fields and open country. */
    const val PARK = "#C3F1D5"
    const val FIELD = "#D3F8E1"
    const val CAMPUS = "#F0EDED"
    const val BUILDING = "#E8E9ED"
    const val BUILDING_EDGE = "#D6D9E6"

    /** Commercial and retail blocks: a tint until the footprints show, then plain land. */
    val COMMERCIAL: Ramp = listOf(MapGround.BUILDINGS_FROM to "#F8F0DE", MapGround.BUILDINGS_FULL to LAND)

    val STREET: Ramp = listOf(15.5f to "#D8E0E7", 16f to "#CBD9E6", 17f to "#BBC9D8", 18f to "#AAB9C9")
    /** Secondary and tertiary: a thin darker line far out, then the street ramp. */
    val MIDDLE: Ramp = listOf(10f to "#A9B8C7", 12f to "#D3DBE3", 13f to "#D8E0E7") + STREET
    val MINOR: Ramp = listOf(12f to "#E1E6EA", 13f to "#DEE4E9", 14f to "#D8E0E7") + STREET
    /** Every main road in a country view, before the freeway blue takes over. */
    const val FAR_ROAD = "#96A7C8"
    val MOTORWAY: Ramp = listOf(5f to FAR_ROAD, 8f to FAR_ROAD, 10f to "#ABBCD6", 12f to "#9BB0CB", 14f to "#8BA5C1")
    /** Trunk roads are freeway blue until street zoom. */
    val TRUNK: Ramp = MOTORWAY + listOf(15.75f to "#8BA5C1") + STREET.drop(1)
    val PRIMARY: Ramp = listOf(5f to FAR_ROAD, 8f to FAR_ROAD, 12f to "#D8E0E7") + STREET
    /** Parking aisles, driveways and one-way loops; [LANE] is an alley or a plain back lane, a street up close. */
    val SERVICE: Ramp = listOf(13f to "#E6EAEE", 14f to "#DAE1E8", 15f to "#CFD9E3", 16f to "#DBE0E8")
    val LANE: Ramp = SERVICE.take(3) + STREET.drop(1)

    const val EDGE_STREET = "#BDC8CF"
    const val EDGE_HIGHWAY = "#5B7DA5"
    const val TUNNEL = "#DCE0E7"
    const val TUNNEL_EDGE = "#768AB3"
    const val RAIL = "#E3E4E6"
    const val RAIL_TIE = "#D7DADE"
}

/** The dark Modern colors: a blue-gray land light enough to tell from black water, greens and buildings a clear step above it,
 *  and streets that fade out as the view widens instead of drawing a gray net. */
internal object DarkGround {
    const val LAND = "#1C2A40"
    const val WATER = "#00102E"
    const val STREET = "#3E5A77"
    const val HIGHWAY = "#47688A"
    const val EDGE_STREET = "#06080C"
    const val EDGE_HIGHWAY = "#131B27"
    const val WOOD = "#133949"
    const val PARK = "#144A57"
    const val PITCH = "#155361"
    const val BUILDING = "#213D69"
    const val BUILDING_EDGE = "#1D273A"
    const val CAMPUS = "#21344D"
    const val PLAZA = "#1F2E47"
    const val SAND = "#2F364A"
    const val TUNNEL = "#435A70"
    const val TUNNEL_EDGE = "#223142"
    const val RAIL_TIE = "#465273"

    val COMMERCIAL: Ramp = listOf(MapGround.BUILDINGS_FROM to "#23314F", MapGround.BUILDINGS_FULL to LAND)
    /** Footprints come in from the block tint's color, so the tint does not blink off under them. */
    val BUILDING_FILL: Ramp = listOf(MapGround.BUILDINGS_FROM to "#202C4C", MapGround.BUILDINGS_FULL to BUILDING)
    val BUILDING_OUTLINE: Ramp = listOf(MapGround.BUILDINGS_FROM to "#202C4C", MapGround.BUILDINGS_FULL to BUILDING_EDGE)
    /** Rails: a quiet blue-gray. The style's own light gray drew every track white on the dark map. */
    val RAIL: Ramp = listOf(12f to "#394A67", 14f to "#313E5A", 15f to "#313E5A", 16f to "#3A4766")
    val FIELD: Ramp = listOf(7f to "#1C4854", 10f to WOOD)
    /** Freeways are a step brighter than other main roads in a country view. */
    val MOTORWAY: Ramp = listOf(4f to "#46566F", 7f to "#6383A4", 10f to HIGHWAY)
    private val FAR_MAIN: Ramp = listOf(4f to "#46566F", 7f to "#4C6681")
    val TRUNK: Ramp = FAR_MAIN + (10f to HIGHWAY) + (13f to HIGHWAY)
    val PRIMARY: Ramp = FAR_MAIN + (10f to STREET)
    /** Secondary and tertiary roads without a number. */
    val MIDDLE: Ramp = listOf(10f to "#2D3B4E", 12f to "#2A3C4F", 13f to STREET)
    val MINOR: Ramp = listOf(12f to "#202D43", 13f to "#313F50", 14f to STREET)
    val SERVICE: Ramp = listOf(13f to "#2D3C51", 14f to "#3A5470", 15f to STREET)
}

/**
 * The map's colors while driving. A drive looks at the road and not at the blocks, so the land has one tint, streets and freeway
 * stand farther from it than on the browse map, and by night everything is a step lighter: the browse map's dark streets are hard
 * to make out from a mount. Seen from far (the overview, a low zoom) the night land gets darker and the streets grayer.
 */
internal class DriveColors(
    val land: Ramp, val wood: String, val grass: String, val park: Ramp, val water: Ramp,
    val motorway: Ramp, val street: Ramp, val service: String,
    val building: String, val buildingEdge: String,
    val edgeMotorway: Ramp, val edgeStreet: Ramp, val edgeService: Ramp, val rail: Ramp,
) {
    companion object {
        private fun flat(hex: String): Ramp = listOf(0f to hex)

        val LIGHT = DriveColors(
            land = flat("#F6F6F2"), wood = "#C6F0C2", grass = "#D3F3D0", park = flat("#C6F0C2"), water = flat("#A6DFF6"),
            motorway = flat("#7D8BA8"), street = flat("#ABB5C5"), service = "#9BACBC",
            building = "#F0ECEB", buildingEdge = "#DAD7D4",
            edgeMotorway = flat("#54638B"), edgeStreet = flat("#969FB0"), edgeService = flat("#8593A2"), rail = flat("#BBBBBB"),
        )
        const val FAR_LAND = "#19324C"
        /** The far colors hold up to [NEAR], the close ones from [CLOSE]. */
        const val NEAR = 15f
        const val CLOSE = 16.5f
        private const val CLOSE_EDGE = "#324462"
        val DARK = DriveColors(
            land = listOf(NEAR to FAR_LAND, CLOSE to "#1F3C5A"), wood = "#005E72", grass = "#004D66",
            park = listOf(NEAR to "#005266", CLOSE to "#005E72"), water = listOf(NEAR to "#001A3C", CLOSE to "#002258"),
            motorway = listOf(13f to "#7797C4", 16f to "#688AC8"), street = listOf(13f to "#566B8A", 15.5f to "#657AAC"), service = "#4F6390",
            building = "#2F4C72", buildingEdge = "#40567B",
            edgeMotorway = listOf(NEAR to DarkGround.EDGE_HIGHWAY, 16f to CLOSE_EDGE), edgeStreet = listOf(NEAR to DarkGround.EDGE_STREET, 16f to CLOSE_EDGE),
            edgeService = listOf(NEAR to FAR_LAND, 16f to CLOSE_EDGE), rail = listOf(NEAR to "#001A3C", CLOSE to "#BBBBBB"),
        )

        fun of(dark: Boolean) = if (dark) DARK else LIGHT
    }
}

/**
 * Paints the Modern look's ground: land, water, greens, blocks, roads with their edges, rails and footprints, by zoom, for the
 * browse map or a drive. [applyMapTheme] runs [paint] after the palette function, and a drive's start and end run it again on
 * the loaded style. Every call sets every color it owns, so the order of calls never leaves a mix. Classic, Contrast by night and
 * AMOLED call [plain], which puts Vela's extra ground layers away.
 */
internal object MapGround {
    /** Footprints start here ([applyBuildingFloor]) and have their full color at [BUILDINGS_FULL]. */
    const val BUILDINGS_FROM = 16f
    const val BUILDINGS_FULL = 16.2f

    /** Vela's own ground under the woods: fields, the ground between them, the towns over it, campuses. */
    val LAYERS = listOf("vela-farmland", "vela-farmland-gap", "vela-town", "vela-campus")
    /** A second background over the style's own, faded by zoom, under the far picture of [far]. */
    const val FAR_LAYER = "vela-far-ground"

    /** The tiles' "grass" that is open country, not a lawn. */
    private val ROUGH_GRASS = listOf("meadow", "grassland", "scrub", "heath")
    private val PITCHES = listOf("vela-pitch", "landuse_pitch", "landuse_track")
    private val GREENS = setOf("park", "landcover_grass", "landcover_wood", "landuse_pitch", "landuse_track")

    private val MOTORWAYS = both("motorway") + both("motorway_link")
    private val TRUNKS = both("trunk_primary")
    private val MIDDLES = both("secondary_tertiary")
    private val LINKS = both("link")
    private val MINORS = listOf("road_minor", "bridge_street")
    private val SERVICES = both("service_track")
    private val EDGE_MOTORWAYS = MOTORWAYS.map { it + "_casing" }
    private val EDGE_TRUNKS = TRUNKS.map { it + "_casing" }
    private val EDGE_MIDDLES = MIDDLES.map { it + "_casing" }
    private val EDGE_MINORS = (MINORS + LINKS).map { it + "_casing" }
    private val EDGE_SERVICES = SERVICES.map { it + "_casing" }
    private val TUNNELS = listOf(
        "tunnel_motorway", "tunnel_motorway_link", "tunnel_trunk_primary",
        "tunnel_secondary_tertiary", "tunnel_link", "tunnel_minor", "tunnel_service_track",
    )
    private val TUNNEL_EDGES = listOf(
        "tunnel_motorway_casing", "tunnel_motorway_link_casing", "tunnel_trunk_primary_casing",
        "tunnel_secondary_tertiary_casing", "tunnel_link_casing", "tunnel_street_casing", "tunnel_service_track_casing",
    )
    private val RAILS = listOf(
        "road_major_rail", "road_transit_rail", "bridge_major_rail", "bridge_transit_rail", "tunnel_major_rail", "tunnel_transit_rail",
    )
    private val TIES = RAILS.filter { it != "tunnel_transit_rail" }.map { it + "_hatching" }

    private fun both(cls: String) = listOf("road_$cls", "bridge_$cls")

    /** The footprints' fill and outline, for the open-data footprints beside the basemap's. */
    fun buildingFill(dark: Boolean, drive: Boolean): String = if (drive) DriveColors.of(dark).building else if (dark) DarkGround.BUILDING else LightGround.BUILDING
    fun buildingEdge(dark: Boolean, drive: Boolean): String = if (drive) DriveColors.of(dark).buildingEdge else if (dark) DarkGround.BUILDING_EDGE else LightGround.BUILDING_EDGE

    fun paint(style: StyleLayers, dark: Boolean, drive: Boolean, edges: Boolean) {
        if (drive) drive(style, dark, edges) else browse(style, dark, edges)
    }

    /** A look with colors of its own: Vela's extra ground goes away and the far picture is the style's by day, none by night. */
    fun plain(style: StyleLayers, dark: Boolean) {
        LAYERS.forEach { style.getLayer(it)?.setProperties(PropertyFactory.visibility(Property.NONE)) }
        far(style, dark = dark, tinted = false, drive = false)
        ties(style, null)
    }

    private fun lines(style: StyleLayers, ids: List<String>, color: Expression) =
        ids.forEach { style.getLayer(it)?.setProperties(PropertyFactory.lineColor(color)) }

    private fun fill(style: StyleLayers, id: String, color: Expression) =
        style.getLayer(id)?.setProperties(PropertyFactory.fillColor(color), PropertyFactory.fillOpacity(1f))

    private fun water(style: StyleLayers, color: Expression) {
        style.getLayer("water")?.setProperties(PropertyFactory.fillColor(color))
        lines(style, listOf("waterway_river", "waterway_other", "waterway_tunnel"), color)
    }

    /** Lawns and parks in [park], open country in the [field] ramp. */
    private fun grass(park: String, field: Ramp): Expression =
        Expression.interpolate(Expression.linear(), Expression.zoom(), *(if (field.size > 1) field else field + (22f to field[0].second)).map { (z, f) ->
            Expression.stop(z, Expression.match(Expression.get("subclass"), Ramps.color(park), *ROUGH_GRASS.map { Expression.stop(it, Ramps.color(f)) }.toTypedArray()))
        }.toTypedArray())

    /** Fields and the ground between them in [field], the towns' own ground in [land]. */
    private fun fields(style: StyleLayers, field: Expression, land: Expression) {
        style.getLayer("vela-farmland")?.setProperties(PropertyFactory.fillColor(field), PropertyFactory.visibility(Property.VISIBLE))
        style.getLayer("vela-farmland-gap")?.setProperties(PropertyFactory.lineColor(field), PropertyFactory.visibility(Property.VISIBLE))
        style.getLayer("vela-town")?.setProperties(PropertyFactory.fillColor(land), PropertyFactory.visibility(Property.VISIBLE))
    }

    /** Every other landuse and landcover fill: the style's own are cream patches on a dark map. */
    private fun areas(style: StyleLayers, tint: (String) -> Expression) = style.layers.forEach { l ->
        if (l is FillLayer && l.id !in GREENS && (l.id.startsWith("landuse") || l.id.startsWith("landcover")))
            l.setProperties(PropertyFactory.fillColor(tint(l.id)), PropertyFactory.fillOpacity(1f))
    }

    private fun footprints(style: StyleLayers, fill: Expression, edge: Expression, flat: String, flatEdge: String) {
        style.getLayer("building")?.setProperties(PropertyFactory.fillColor(fill), PropertyFactory.fillOutlineColor(edge))
        style.getLayer("building-3d")?.setProperties(PropertyFactory.fillExtrusionColor(flat)) // a tilt never recolors the footprints
        style.layers.forEach { l ->
            if (l is FillLayer && l.id.startsWith("vela-ovl-")) l.setProperties(PropertyFactory.fillColor(flat), PropertyFactory.fillOutlineColor(flatEdge))
        }
    }

    private fun browse(style: StyleLayers, dark: Boolean, edges: Boolean) {
        val r = Ramps
        val land = r.color(if (dark) DarkGround.LAND else LightGround.LAND)
        style.getLayer("background")?.setProperties(PropertyFactory.backgroundColor(land))
        water(style, r.color(if (dark) DarkGround.WATER else LightGround.WATER))
        val field = r.expression(if (dark) DarkGround.FIELD else listOf(0f to LightGround.FIELD))
        fill(style, "park", r.color(if (dark) DarkGround.PARK else LightGround.PARK))
        fill(style, "landcover_grass", grass(if (dark) DarkGround.PARK else LightGround.PARK, if (dark) DarkGround.FIELD else listOf(0f to LightGround.FIELD)))
        for (id in listOf("landcover_wood", "vela-wetland")) fill(style, id, r.color(if (dark) DarkGround.WOOD else LightGround.FIELD))
        fields(style, field, land)
        style.getLayer("vela-campus")?.setProperties(
            PropertyFactory.fillColor(if (dark) DarkGround.CAMPUS else LightGround.CAMPUS), PropertyFactory.visibility(Property.VISIBLE),
        )
        fill(style, "vela-commercial", r.expression(if (dark) DarkGround.COMMERCIAL else LightGround.COMMERCIAL))
        if (dark) {
            style.getLayer("vela-plaza")?.setProperties(PropertyFactory.fillColor(DarkGround.PLAZA))
            PITCHES.forEach { fill(style, it, r.color(DarkGround.PITCH)) }
            areas(style) { id ->
                r.color(when (id) {
                    "landuse_residential" -> DarkGround.LAND
                    "landcover_sand" -> DarkGround.SAND
                    "landuse_cemetery" -> DarkGround.PITCH
                    else -> DarkGround.CAMPUS
                })
            }
        }
        roads(style, dark)
        lines(style, TUNNELS, r.color(if (dark) DarkGround.TUNNEL else LightGround.TUNNEL))
        lines(style, TUNNEL_EDGES, r.color(if (dark) DarkGround.TUNNEL_EDGE else LightGround.TUNNEL_EDGE))
        browseEdges(style, dark, land, edges)
        rails(style, dark)
        if (dark) footprints(style, r.expression(DarkGround.BUILDING_FILL), r.expression(DarkGround.BUILDING_OUTLINE), DarkGround.BUILDING, DarkGround.BUILDING_EDGE)
        else footprints(style, r.color(LightGround.BUILDING), r.color(LightGround.BUILDING_EDGE), LightGround.BUILDING, LightGround.BUILDING_EDGE)
        far(style, dark, tinted = dark, drive = false)
    }

    private fun roads(style: StyleLayers, dark: Boolean) {
        val r = Ramps
        if (dark) {
            lines(style, both("motorway"), r.expression(DarkGround.MOTORWAY))
            lines(style, both("motorway_link"), r.color(DarkGround.HIGHWAY))
            lines(style, TRUNKS, r.either(DarkGround.TRUNK, DarkGround.PRIMARY, RoadKind::highway))
            lines(style, MIDDLES, r.either(listOf(10f to DarkGround.STREET), DarkGround.MIDDLE) { RoadKind.numbered() })
            lines(style, LINKS, r.color(DarkGround.STREET))
            lines(style, MINORS, r.expression(DarkGround.MINOR))
            lines(style, SERVICES, r.expression(DarkGround.SERVICE))
        } else {
            lines(style, MOTORWAYS, r.expression(LightGround.MOTORWAY))
            lines(style, TRUNKS, r.either(LightGround.TRUNK, LightGround.PRIMARY, RoadKind::highway))
            lines(style, MIDDLES, r.expression(LightGround.MIDDLE))
            lines(style, LINKS, r.expression(LightGround.STREET))
            lines(style, MINORS, r.expression(LightGround.MINOR))
            lines(style, SERVICES, r.either(LightGround.LANE, LightGround.SERVICE) { RoadKind.lane() })
        }
    }

    /** The browse map's road edges: a hairline that comes in with the road's size, so a wide view keeps clean lines. Service
     *  roads have none: an edge round a 2 dp alley is all edge. */
    private fun browseEdges(style: StyleLayers, dark: Boolean, land: Expression, on: Boolean) {
        val street = if (dark) DarkGround.EDGE_STREET else LightGround.EDGE_STREET
        val highway = if (dark) DarkGround.EDGE_HIGHWAY else LightGround.EDGE_HIGHWAY
        fun edge(ids: List<String>, color: Expression, vararg opacity: Pair<Float, Float>) = ids.forEach {
            style.getLayer(it)?.setProperties(
                PropertyFactory.lineColor(if (on) color else land),
                PropertyFactory.lineOpacity(
                    if (!on || opacity.isEmpty()) Expression.literal(1f)
                    else Expression.interpolate(Expression.linear(), Expression.zoom(), *opacity.map { (z, a) -> Expression.stop(z, a) }.toTypedArray()),
                ),
            )
        }
        edge(EDGE_MOTORWAYS, Ramps.color(highway), 8f to 0f, 10f to 0.7f, 12f to 1f)
        edge(EDGE_TRUNKS, RoadKind.edge(highway, street), 12.5f to 0f, 13f to 1f)
        edge(EDGE_MIDDLES, Ramps.color(street), 11.5f to 0f, 12.5f to 1f)
        edge(EDGE_MINORS, Ramps.color(street), 13.25f to 0f, 13.75f to 1f)
        edge(EDGE_SERVICES, land)
    }

    private fun drive(style: StyleLayers, dark: Boolean, edges: Boolean) {
        val c = DriveColors.of(dark)
        val r = Ramps
        val land = r.expression(c.land)
        style.getLayer("background")?.setProperties(PropertyFactory.backgroundColor(r.color(c.land.last().second)))
        water(style, r.expression(c.water))
        fill(style, "park", r.expression(c.park))
        for (id in listOf("landcover_wood", "vela-wetland")) fill(style, id, r.color(c.wood))
        fill(style, "landcover_grass", r.color(c.grass))
        fields(style, r.color(c.grass), land)
        // One ground: no shop, school or plaza tint. Parks and sports ground stay green.
        style.getLayer("vela-campus")?.setProperties(PropertyFactory.visibility(Property.NONE))
        fill(style, "vela-commercial", land)
        if (dark) {
            style.getLayer("vela-plaza")?.setProperties(PropertyFactory.fillColor(land))
            PITCHES.forEach { fill(style, it, r.color("#0D4956")) }
            areas(style) { land }
        }
        lines(style, MOTORWAYS, r.expression(c.motorway))
        lines(style, TRUNKS + MIDDLES + LINKS + MINORS, r.expression(c.street))
        lines(style, SERVICES, r.color(c.service))
        lines(style, TUNNELS, r.color(if (dark) DarkGround.TUNNEL else LightGround.TUNNEL))
        lines(style, TUNNEL_EDGES, r.color(if (dark) DarkGround.TUNNEL_EDGE else LightGround.TUNNEL_EDGE))
        fun edge(ids: List<String>, color: Ramp, opacity: Expression = Expression.literal(1f)) = ids.forEach {
            style.getLayer(it)?.setProperties(PropertyFactory.lineColor(if (edges) r.expression(color) else land), PropertyFactory.lineOpacity(opacity))
        }
        edge(EDGE_MOTORWAYS, c.edgeMotorway)
        edge(EDGE_TRUNKS + EDGE_MIDDLES, c.edgeStreet)
        // In the overview a dark edge round a one pixel line would swallow the line.
        edge(EDGE_MINORS, c.edgeStreet, Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(13f, 0f), Expression.stop(14f, 1f)))
        edge(EDGE_SERVICES, c.edgeService)
        lines(style, RAILS, r.expression(c.rail))
        RAILS.forEach {
            style.getLayer(it)?.setProperties(
                PropertyFactory.lineWidth(Expression.interpolate(Expression.exponential(1.4f), Expression.zoom(), Expression.stop(14f, 0.4f), Expression.stop(15f, 0.75f), Expression.stop(20f, 2f))),
            )
        }
        ties(style, null)
        footprints(style, r.color(c.building), r.color(c.buildingEdge), c.building, c.buildingEdge)
        far(style, dark, tinted = false, drive = true)
    }

    /** Railways on the browse map: a thin line with wide cross ties, so a yard of several tracks reads as one band. */
    private fun rails(style: StyleLayers, dark: Boolean) {
        lines(style, RAILS, if (dark) Ramps.expression(DarkGround.RAIL) else Ramps.color(LightGround.RAIL))
        RAILS.forEach {
            style.getLayer(it)?.setProperties(
                PropertyFactory.lineWidth(
                    Expression.interpolate(
                        Expression.linear(), Expression.zoom(), Expression.stop(11f, 0f), Expression.stop(12f, 1f), Expression.stop(14f, 1.75f),
                        Expression.stop(15f, 1.75f), Expression.stop(16f, 1f), Expression.stop(19f, 1.2f),
                    ),
                ),
            )
        }
        ties(style, if (dark) DarkGround.RAIL_TIE else LightGround.RAIL_TIE)
    }

    private fun ties(style: StyleLayers, color: String?) = TIES.forEach {
        val l = style.getLayer(it) ?: return@forEach
        if (color == null) { l.setProperties(PropertyFactory.visibility(Property.NONE)); return@forEach }
        l.minZoom = 14f
        l.setProperties(
            PropertyFactory.visibility(Property.VISIBLE), PropertyFactory.lineColor(color),
            PropertyFactory.lineWidth(5.2f), PropertyFactory.lineDasharray(arrayOf(0.2f, 2.9f)),
        )
    }

    /**
     * The ground far out. The tiles hold no land cover under zoom 7, but the style's Natural Earth picture (zoom 0 to 6) has
     * green forests and tan dry land. By day it draws as the style has it. On the dark map it is a light gray relief over navy
     * land, so there it is laid on thinly, turned and darkened, over a blue base ([tinted]): forests are teal, deserts
     * purple-gray. A drive has its own far land instead, and the other night looks plain land.
     */
    private fun far(style: StyleLayers, dark: Boolean, tinted: Boolean, drive: Boolean) {
        fun fade(from: Float, top: Float, to: Float) =
            Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(from, top), Expression.stop(to, 0f))
        val base = tinted || drive && dark
        style.getLayer(FAR_LAYER)?.setProperties(
            PropertyFactory.visibility(if (base) Property.VISIBLE else Property.NONE),
            PropertyFactory.backgroundColor(if (tinted) Ramps.expression(listOf(4f to "#1A2C4E", 7f to "#123356")) else Ramps.color(DriveColors.FAR_LAND)),
            PropertyFactory.backgroundOpacity(if (tinted) fade(7f, 1f, 9f) else fade(DriveColors.NEAR, 1f, DriveColors.CLOSE)),
        )
        val picture = style.getLayer("natural_earth") as? RasterLayer ?: return
        picture.maxZoom = if (tinted) 9f else 7f
        picture.setProperties(
            PropertyFactory.visibility(if (tinted || !dark) Property.VISIBLE else Property.NONE),
            PropertyFactory.rasterHueRotate(if (tinted) 5.2f else 0f),
            PropertyFactory.rasterSaturation(if (tinted) 0.99f else 0f),
            PropertyFactory.rasterContrast(if (tinted) -0.6f else 0f),
            PropertyFactory.rasterBrightnessMin(if (tinted) 0.1f else 0f),
            PropertyFactory.rasterBrightnessMax(if (tinted) 0.29f else 1f),
            PropertyFactory.rasterOpacity(
                if (tinted) fade(7f, 0.11f, 9f)
                else Expression.interpolate(Expression.exponential(1.5f), Expression.zoom(), Expression.stop(0f, 0.6f), Expression.stop(6f, 0.1f)), // the style's own
            ),
        )
    }

    /** The ground layers the style does not have. Hidden until a palette paints them. */
    fun addLayers(style: Style, source: String) {
        fun cls(vararg names: String) =
            Expression.match(Expression.get("class"), Expression.literal(false), *names.map { Expression.stop(it, true) }.toTypedArray())
        if (style.getLayer(FAR_LAYER) == null && style.getLayer("background") != null)
            style.addLayerAbove(BackgroundLayer(FAR_LAYER).withProperties(PropertyFactory.visibility(Property.NONE)), "background")
        // The tiles file a heritage district (most of downtown San Francisco south of Market) under `park`; it is no green.
        (style.getLayer("park") as? FillLayer)?.let { park ->
            park.setFilter(
                Expression.match(
                    Expression.get("class"), Expression.literal(true),
                    *listOf("historic", "historic_district", "world_heritage_convention", "world_heritage_site").map { Expression.stop(it, false) }.toTypedArray(),
                ),
            )
            // Its outline is a bright green in the style, which no palette repaints.
            park.setProperties(PropertyFactory.fillAntialias(false))
        }
        // A covered yard's tracks (layer -1 or none) draw, a deep tunnel's do not.
        for (id in listOf("tunnel_major_rail", "tunnel_major_rail_hatching")) (style.getLayer(id) as? LineLayer)?.setFilter(
            Expression.all(
                Expression.eq(Expression.get("brunnel"), Expression.literal("tunnel")), Expression.eq(Expression.get("class"), Expression.literal("rail")),
                Expression.gt(Expression.coalesce(Expression.get("layer"), Expression.literal(0)), Expression.literal(-2)),
            ),
        )
        if (style.getLayer("vela-farmland") != null || style.getLayer("landcover_wood") == null || style.getLayer("park") == null) return
        val hidden = PropertyFactory.visibility(Property.NONE)
        // Fields and campuses: the style has no layer for either, so the ground round a town was plain land.
        val farmland = FillLayer("vela-farmland", source).withSourceLayer("landcover").withFilter(cls("farmland"))
        val campus = FillLayer("vela-campus", source).withSourceLayer("landuse").withFilter(cls("university", "college"))
        for (l in listOf(farmland, campus)) style.addLayerBelow(l.withProperties(hidden).apply { minZoom = 7f }, "landcover_wood")
        // The tiles hold single fields with unmapped ground between them. A wide band round every field closes the gaps (about
        // 1,200 m a side at zoom 10, 400 m at 12), and the towns' own ground goes back over it. Only the outer half is drawn, a hair
        // over the field's edge, with plain corners: the inner half lies under the field's own fill, and the bands of neighbors
        // overlap several times over, which the GPU pays for.
        val gap = LineLayer("vela-farmland-gap", source).withSourceLayer("landcover").withFilter(cls("farmland")).withProperties(
            hidden,
            PropertyFactory.lineJoin(Property.LINE_JOIN_MITER),
            PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(8f, 16f), Expression.stop(10f, 21f), Expression.stop(12f, 27f))),
            PropertyFactory.lineOffset(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(8f, -7f), Expression.stop(10f, -9.5f), Expression.stop(12f, -12.5f))), // out of the polygon
            PropertyFactory.lineOpacity(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(13f, 1f), Expression.stop(14f, 0f))),
        )
        val town = FillLayer("vela-town", source).withSourceLayer("landuse")
            .withFilter(cls("residential", "industrial", "commercial", "retail", "railway", "hospital", "school", "university", "college", "military"))
            .withProperties(hidden)
        for (l in listOf(gap, town)) {
            l.minZoom = 8f
            l.maxZoom = 14f
            style.addLayerBelow(l, "park")
        }
    }
}
