package app.vela.ui.map

/**
 * The map's draw order, bottom to top, as one table: every layer of every look the map loads
 * (Liberty for the Vela look and offline, OpenFreeMap's Bright, Positron, Fiord and Dark, which
 * the app calls Black) and every layer Vela adds belongs to one [Group]. Draw order is also
 * placement order: the topmost symbol layer places first (SPEC 6.3).
 *
 * A new layer goes into a group here before it goes on the map. `MapLayerOrderTest` fails on a
 * layer id in no group, and on a stack whose groups are out of order: the bundled Liberty style,
 * the other looks' layer lists, and the app's own insertions replayed through the placement rules
 * below. `scripts/map-layer-order.sh` checks a live map the same way.
 *
 * A group sits at [Group.level]. Groups on the same level may interleave. A group with a
 * [Group.highest] above its level may sit anywhere in that span: the looks disagree about where
 * those layers go and no order among them shows on the map (flat building footprints, for one,
 * never overlap a road).
 *
 * The placement rules (the functions under "Where Vela's layers go") are the decisions the app
 * makes when it inserts a layer, written over a plain list of ids so the test can run them.
 * `VelaMapView` calls them through `StyleStack` and `place`.
 */
object MapLayerOrder {

    // Ids the rules and the table share. The rest are named in the table only; the layers' own
    // constants are in VelaMapView and friends.
    const val HILLSHADE = "vela-hillshade"
    const val ROUTE = "vela-route"
    const val ALT_ROUTE = "vela-alt-route"
    const val AMBIENT = "vela-ambient"
    /** The ambient places whose name has the one side Google's tile names. */
    const val AMBIENT_SIDE = "vela-ambient-side"
    const val AMBIENT_DOTS = "vela-ambient-dots"
    const val MARKERS = "vela-markers"
    const val CONTROLS = "vela-controls"
    const val CONTROLS_CLAIM = "vela-controls-claim"
    const val FLOCK = "vela-flock"
    const val TRANSIT_STOPS = "vela-transit-stops"
    const val TRAFFIC = "vela-traffic"
    const val NAV_LABELS = "vela-nav-roadlabels"
    const val NAV_LABELS_MINOR = "vela-nav-roadlabels-minor"
    const val NAV_TURN = "vela-nav-turn"
    const val NAV_TURN_CARD = "vela-nav-turn-card"
    const val NAV_SHIELDS = "vela-nav-shields"
    const val TURN_ARROWS_CASING = "vela-turn-arrows-casing"
    const val ROAD_SHIELD_US = "road_shield_us"
    const val EXIT_SHIELD = "vela-exit-shield"
    const val SATELLITE = "vela-sat"
    const val SATELLITE_ROADS = "vela-sat-roads"

    /** What is placed before every road shield, station sign, landmark picture and place pin, as on Google's map, bottom to top:
     *  towns, cities, the national capital and countries, each giving way to the ones after it, and over them the search results. */
    val NAMES_ON_TOP = listOf(
        "label_town", "vela-gname-town", "label_city", "vela-gname-city", "label_city_capital",
        "label_country_3", "label_country_2", "label_country_1", MARKERS,
    )

    /** The route line's pieces, each with an outline under it (`<id>-ol`). */
    val ROUTE_PIECES = listOf(
        ROUTE, "vela-route-tail", "vela-route-tail-b", "vela-route-ahead", "vela-route-ahead-b",
        "vela-route-cut", "vela-route-cut-b",
    )

    /** The live car map's layers (`CarLiveLayers`), bottom to top. The route lines and the turn
     *  arrows go under every label by [route], in the phone's route and arrow groups. */
    val CAR_ROUTE = listOf(
        "vela-car-others", "vela-car-preview", "vela-car-driven", "vela-car-ahead", "vela-car-ahead-b",
        "vela-car-piece", "vela-car-piece-b",
    )
    val CAR_ARROWS = listOf("vela-car-arrow-edge", "vela-car-arrow-head-edge", "vela-car-arrow-body", "vela-car-arrow-head")

    /** The car map's drive shields (`RouteShields`), over the turn arrows and under the labels,
     *  where the phone seats its own. */
    const val CAR_SHIELDS = "vela-car-shields"

    /** The basemap's road number layers (Liberty's, Bright's and Positron's three, Fiord's
     *  `highway_ref`), hidden in a drive on the phone and the car. */
    val BASEMAP_SHIELDS = listOf("highway-shield-non-us", "highway-shield-us-interstate", ROAD_SHIELD_US, "highway_ref")

    /** The car map's corridor marks and destination, bottom to top, over everything, where the
     *  snapshots draw them. */
    val CAR_MARKS = listOf("vela-car-corridor-dots", "vela-car-stops", "vela-car-lights", "vela-car-dest-ring", "vela-car-dest-dot")

    /** Camera badges the street callouts yield to. */
    val CAMERA_BADGES = setOf(FLOCK, "vela-flock-cluster", "vela-speedcam")

    /** Water names, under Liberty's ids (Bright and Positron share them) and Fiord's and Black's. */
    val WATER_LABELS = setOf("waterway_line_label", "water_name_point_label", "water_name_line_label", "water_name")

    /** The unseen boxes along the route that the water names keep off in a drive. */
    const val WATER_CLAIM = "vela-water-claim"

    /** One-way arrows, under Liberty's ids and Bright's and Black's. A drive hides them all. */
    val ONE_WAY_ARROWS = setOf("road_one_way_arrow", "road_one_way_arrow_opposite", "road_oneway", "road_oneway_opposite")

    /** The streets' own pavement up close ([PavementLayer]), bottom to top. */
    val PAVEMENT = listOf("vela-pavement-sidewalk", "vela-pavement-sidewalk-dots", "vela-pavement-surface", "vela-pavement-curb", "vela-pavement-freeway", "vela-pavement-freeway-curb")

    /** The street paint of the browse map on the ground ([PaintedRoadsLayer]), bottom to top. */
    val STREET_PAINT = setOf(
        "vela-paint-casing", "vela-paint-surface", "vela-paint-box", "vela-paint-median", "vela-paint-zebra",
        "vela-paint-lane", "vela-paint-lane-fw", "vela-paint-edge", "vela-paint-center", "vela-paint-arrow",
    )

    class Group(
        val name: String,
        val level: Int,
        val ids: Set<String> = emptySet(),
        val prefixes: List<String> = emptyList(),
        val highest: Int = level,
        /** Where the group sits instead, lowest to highest, while satellite imagery is on. */
        val withImagery: IntRange? = null,
    ) {
        fun levelWith(imagery: Boolean): Int = if (imagery) withImagery?.first ?: level else level
        fun highestWith(imagery: Boolean): Int = if (imagery) withImagery?.last ?: highest else highest
    }

    /** Bottom to top. */
    val GROUPS: List<Group> = listOf(
        Group("background", 0, setOf("background", MapGround.FAR_LAYER, "natural_earth")),
        Group(
            "land", 10,
            setOf("park", "park_outline", "vela-wetland", "vela-pitch", "vela-commercial") + MapGround.LAYERS,
            listOf("landuse", "landcover"),
        ),
        Group("water", 10, setOf("water", "water-intermittent"), listOf("waterway")),
        // Bright, Positron, Fiord and Black draw the airport fills above their tunnels.
        Group("aeroways", 10, prefixes = listOf("aeroway"), highest = 30),
        // Liberty draws its footprints above the bridges, the others under the tunnels. Overlay
        // footprints (vela-ovl-<i>) go directly under `building`.
        Group("flat buildings", 10, setOf("building", "building-top"), listOf("vela-ovl-"), highest = 58),
        // The areas of Google's tiles, over the basemap's own ground and under its tunnels, on the Vela look only.
        Group("Google's ground", 12, prefixes = listOf("vela-garea-", "vela-gway-")),
        // Above the land and water, under the roads. Its anchor is the first `road` layer, which
        // comes after the tunnels (and on some looks the airport and building fills).
        Group("terrain relief", 20, setOf(HILLSHADE), highest = 30),
        Group("tunnels and ferries", 30, setOf("ferry"), listOf("tunnel")),
        // Their building outlines: over the tunnels, under the first road.
        Group("Google's buildings", 30, setOf("vela-garea-far-house", "vela-garea-far-edge", "vela-garea-close-house", "vela-garea-close-edge"), highest = 40),
        // Under the roads and the route, so a road or a bridge over a river covers its name
        // ([waterSink]). Black's `water_name` is under its airport and building fills. With
        // imagery on they draw above the photo, where the look puts them, or it covers them
        // ([waterLift]).
        Group("water labels", 30, WATER_LABELS, highest = 35, withImagery = 63..120),
        // Unseen boxes along the route in a drive, right above the water names, which keep off
        // them (`DriveWaterLabels`).
        Group("water label claim", 30, setOf(WATER_CLAIM), highest = 38),
        Group(
            "roads", 40,
            setOf("vela-plaza", "vela-trails", "vela-bikeroutes"),
            listOf("road_", "highway_", "highway-", "railway"),
        ),
        // On the road, under every bridge and the paint.
        Group("pavement", 40, PAVEMENT.toSet(), highest = 45),
        // On the road and under every bridge.
        Group("street paint", 40, STREET_PAINT, highest = 45),
        // With the roads, under the route: Liberty's sit between its roads and bridges, Bright's
        // above its boundaries.
        Group("one-way arrows", 40, ONE_WAY_ARROWS, highest = 50),
        Group(
            "bridges", 50,
            setOf("highway_motorway_bridge_casing", "highway_motorway_bridge_inner"),
            listOf("bridge", "cablecar"),
        ),
        // Liberty, Bright and Positron draw them under the labels, Fiord and Black among them.
        Group("boundaries", 50, prefixes = listOf("boundary"), highest = 115),
        // A bridge's own paint, and a drive's, which has no levels.
        Group("street paint on bridges", 52, prefixes = listOf("vela-paint-")),
        // With imagery on they sit on it, or it buries them.
        Group("transit lines", 54, setOf("vela-transit", "vela-transit-lines"), highest = 64),
        Group("3D buildings", 60, setOf("building-3d")),
        Group("satellite imagery", 62, setOf(SATELLITE, "vela-sat-deep", SATELLITE_ROADS)),
        Group("traffic raster", 64, setOf(TRAFFIC)),
        Group("drawn shapes", 64, setOf("vela-shapes-fill", "vela-shapes-draft-fill", "vela-shapes-line", "vela-shapes-draft-line")),
        // Under every label, so a label's halo covers its dot, and under the route.
        Group("place dots", 68, setOf(AMBIENT_DOTS), listOf("vela-places-dots-")),
        Group("alternate routes", 70, setOf(ALT_ROUTE, "vela-alt-route-edge", CAR_ROUTE.first())),
        Group("route outlines", 72, ROUTE_PIECES.map { it + "-ol" }.toSet()),
        Group(
            "tracks and transit preview", 74,
            setOf("vela-gpx-track-casing", "vela-gpx-track", "vela-transit-prev-walk", "vela-transit-prev-ride", "vela-transit-prev-stops"),
        ),
        Group("route", 76, ROUTE_PIECES.toSet() + setOf("vela-route-traffic", "vela-route-dash", "vela-route-dash-past") + CAR_ROUTE.drop(1)),
        Group("turn arrows", 78, CAR_ARROWS.toSet(), listOf("vela-turn-arrows")),
        Group("route shields", 80, setOf(NAV_SHIELDS, CAR_SHIELDS)),
        Group("traffic controls", 82, setOf(CONTROLS)),
        Group("basemap places", 100, setOf("vela-osm-parking"), listOf("poi")),
        Group(
            "road names", 110,
            setOf("highway-name-path", "highway-name-minor", "highway-name-major", "highway_name_other", "highway_name_motorway"),
            listOf("vela-gstreet-name"),
        ),
        Group("shields", 115, BASEMAP_SHIELDS.toSet()),
        Group("exit numbers", 115, setOf(EXIT_SHIELD)),
        Group("place labels", 120, setOf("airport"), listOf("label_", "place_")),
        // Where Liberty's style has them, and up to under the location dot once [namesOnTop] has lifted them.
        Group("big names", 120, NAMES_ON_TOP.toSet() - MARKERS, highest = 183),
        // MapLibre's own, for the annotation API Vela does not use; added with the style.
        Group("MapLibre annotations", 125, prefixes = listOf("org.maplibre.annotations.")),
        Group("house numbers", 130, setOf("vela-housenumber"), listOf("vela-addr-")),
        Group("search result dots", 130, setOf("vela-markers-dots")),
        Group("street callouts", 140, setOf(NAV_LABELS, NAV_LABELS_MINOR)),
        Group("traffic control claim", 145, setOf(CONTROLS_CLAIM)),
        Group("cameras", 150, CAMERA_BADGES + setOf("vela-flock-dir")),
        Group("transit line labels", 155, setOf("vela-transit-labels")),
        Group("ambient places", 160, setOf(AMBIENT, AMBIENT_SIDE)),
        // Towns, waters, stations and car parks off Google's tiles, on and beside its pins.
        Group("Google's names", 160, prefixes = listOf("vela-gname-")),
        Group("open places", 165, prefixes = listOf("vela-places-")),
        Group("search results", 170, setOf(MARKERS, "vela-stopnums", "vela-gpx-start"), highest = 183),
        Group("pins", 175, setOf("vela-parking", "vela-saved", "vela-sv")),
        Group("drawing labels and points", 175, setOf("vela-shapes-label", "vela-shapes-area-label", "vela-shapes-dots")),
        Group("stations", 180, setOf("vela-osm-stations", "vela-bikeshare", TRANSIT_STOPS)),
        Group("location", 185, setOf("vela-me-accuracy", "vela-me-accuracy-edge", "vela-me-arrow", "vela-me")),
        Group("on top", 190, setOf("vela-preview", "vela-route-bubbles", "vela-nav-exit", NAV_TURN, NAV_TURN_CARD, "vela-nav-roadlabels-fade")),
        Group("car map marks", 190, CAR_MARKS.toSet()),
    )

    private val byId: Map<String, Group> = GROUPS.flatMap { g -> g.ids.map { it to g } }.toMap()
    private val byPrefix: List<Pair<String, Group>> = GROUPS.flatMap { g -> g.prefixes.map { it to g } }.sortedByDescending { it.first.length }

    /** The group [id] belongs to: an exact id first, else the longest matching prefix. */
    fun groupOf(id: String): Group? = byId[id] ?: byPrefix.firstOrNull { id.startsWith(it.first) }?.second

    /** Two layers in the wrong order: [upper] draws above [lower], but its group belongs below. */
    data class Misorder(val upper: String, val lower: String) {
        val upperGroup: String get() = groupOf(upper)!!.name
        val lowerGroup: String get() = groupOf(lower)!!.name
    }

    class Report(val unknown: List<String>, val misorders: List<Misorder>) {
        /** One line per pair of groups out of order, with the first two layers that show it. */
        fun groupPairs(): Map<Pair<String, String>, Misorder> =
            misorders.groupBy { it.upperGroup to it.lowerGroup }.mapValues { it.value.first() }
    }

    /** Checks [ids], bottom to top, against [GROUPS]; with [SATELLITE] among them, each group
     *  where it sits with imagery on. */
    fun check(ids: List<String>): Report {
        val imagery = SATELLITE in ids
        val unknown = ids.filter { groupOf(it) == null }
        val known = ids.mapNotNull { id -> groupOf(id)?.let { id to it } }
        val out = ArrayList<Misorder>()
        for (j in known.indices) for (i in j + 1 until known.size) {
            val (upper, ug) = known[i]
            val (lower, lg) = known[j]
            if (ug.highestWith(imagery) < lg.levelWith(imagery)) out += Misorder(upper, lower)
        }
        return Report(unknown, out)
    }

    // ---------------------------------------------------------------------------------------
    // Where Vela's layers go.

    /** One layer as the placement rules see it. */
    interface LayerInfo {
        val id: String
        val symbol: Boolean

        /** A line or fill layer's source layer; null for every other type. */
        val sourceLayer: String? get() = null
    }

    fun info(id: String, symbol: Boolean, sourceLayer: String? = null): LayerInfo = object : LayerInfo {
        override val id = id
        override val symbol = symbol
        override val sourceLayer = sourceLayer
    }

    /** The style's layers, bottom to top. [has] can be cheaper than a walk of [layers]. */
    abstract class LayerStack {
        abstract val layers: List<LayerInfo>
        open fun has(id: String): Boolean = layers.any { it.id == id }
    }

    class ListStack(override val layers: List<LayerInfo>) : LayerStack()

    sealed class Slot {
        data class Above(val id: String) : Slot()
        data class Below(val id: String) : Slot()
        object Top : Slot()
    }

    private fun LayerStack.firstOf(vararg ids: String): String? = ids.firstOrNull { has(it) }

    private fun LayerStack.lowestIn(groups: Set<String>): String? = layers.firstOrNull { groupOf(it.id)?.name in groups }?.id

    private fun LayerStack.topIn(groups: Set<String>): String? = layers.lastOrNull { groupOf(it.id)?.name in groups }?.id

    /** The level of the basemap's own labels, from its places up. */
    private const val LABELS = 100

    /** The road network, which the painted roads and the transit lines go above. */
    private val ROADS = setOf("tunnels and ferries", "roads", "one-way arrows", "bridges")
    private val PAINT = setOf("pavement", "street paint", "street paint on bridges")

    /** Everything the imagery and the traffic raster cover: the roads, the buildings and the
     *  painted roads. */
    private val GEOMETRY = ROADS + setOf("flat buildings", "3D buildings") + PAINT

    /** "Under every label": the lowest symbol layer at the labels' level. Below it, and so skipped,
     *  are the symbol layers the looks and Vela draw among the roads and the route: the water names
     *  (sunk under the roads), the one-way arrows (Liberty's under its bridges, Bright's above its
     *  boundaries, Black's amid its road lines), the route's dots and the traffic controls. */
    fun firstLabel(stack: LayerStack): String? =
        stack.layers.firstOrNull { it.symbol && (groupOf(it.id)?.level ?: -1) >= LABELS }?.id

    /** The lowest of the route's layers: the alternates, which sit under its outlines. The place
     *  dots and the drawings go under it. */
    private fun routeFloor(stack: LayerStack): String? = stack.firstOf(ALT_ROUTE, "$ROUTE-ol", ROUTE)

    /** Where the water names go: just under [under], the lowest road layer that is not a tunnel,
     *  each of [move] (the water name layers above it, bottom to top) in its own order. */
    class WaterSink(val under: String, val move: List<String>)

    fun waterSink(stack: LayerStack): WaterSink? {
        val layers = stack.layers
        val road = layers.indexOfFirst { it.sourceLayer == "transportation" && !it.id.contains("tunnel") }
        if (road < 0) return null
        return WaterSink(layers[road].id, layers.drop(road + 1).filter { it.id in WATER_LABELS }.map { it.id })
    }

    /** The claim the water names keep off: over the sunk names and under the roads, so it places
     *  just before the names and after everything else. Null on a style with no road layer. */
    fun waterClaim(stack: LayerStack): Slot? = waterSink(stack)?.let { Slot.Below(it.under) }

    /** With imagery on, the water names go just above [above], the imagery's top layer, each of
     *  [move] (those under it, bottom to top) in its own order, or the photo covers them. */
    class WaterLift(val above: String, val move: List<String>)

    fun waterLift(stack: LayerStack): WaterLift? {
        val layers = stack.layers
        val top = layers.indexOfFirst { it.id == SATELLITE_ROADS }.takeIf { it >= 0 } ?: layers.indexOfFirst { it.id == SATELLITE }
        if (top < 0) return null
        val move = layers.take(top).filter { it.id in WATER_LABELS }.map { it.id }
        return if (move.isEmpty()) null else WaterLift(layers[top].id, move)
    }

    /** The layers of [NAMES_ON_TOP] to take out and put back at [to], in this order. */
    class Raise(val to: Slot, val move: List<String>)

    /** The higher symbol layer places first, so [NAMES_ON_TOP] go up right under the location dot; null when they stand there. */
    fun namesOnTop(stack: LayerStack): Raise? {
        val ids = stack.layers.map { it.id }
        val move = NAMES_ON_TOP.filter { it in ids }
        val dot = "vela-me-accuracy".takeIf { it in ids }
        val under = if (dot == null) ids else ids.subList(0, ids.indexOf(dot))
        if (under.takeLast(move.size) == move) return null
        return Raise(dot?.let { Slot.Below(it) } ?: Slot.Top, move)
    }

    fun hillshade(stack: LayerStack): Slot =
        stack.layers.firstOrNull { it.id.startsWith("road") }?.id?.let { Slot.Below(it) } ?: Slot.Top

    /** The route line and its pieces: under every label, above the roads, bridges and buildings. */
    fun route(stack: LayerStack): Slot = firstLabel(stack)?.let { Slot.Below(it) } ?: Slot.Top

    fun alternates(stack: LayerStack): Slot {
        val under = if (stack.has("$ROUTE-ol")) "$ROUTE-ol" else ROUTE
        return if (stack.has(under)) Slot.Below(under) else Slot.Top
    }

    /** Place dots: under the route, and so under every label, whose halos cover them. */
    fun ambientDots(stack: LayerStack): Slot = Slot.Below(routeFloor(stack) ?: firstLabel(stack) ?: AMBIENT)

    fun controls(stack: LayerStack): Slot {
        val firstSymbol = firstLabel(stack)
        return stack.firstOf("vela-route-cut-b", "vela-route-cut", "vela-route-ahead")?.let { Slot.Above(it) }
            ?: firstSymbol?.let { Slot.Below(it) }
            ?: Slot.Below(AMBIENT)
    }

    /** The highest street callout layer, if the drive has added them. */
    fun topCallout(stack: LayerStack): String? =
        stack.layers.lastOrNull { it.id == NAV_LABELS || it.id == NAV_LABELS_MINOR }?.id

    fun flock(stack: LayerStack): Slot =
        topCallout(stack)?.let { Slot.Above(it) }
            ?: stack.firstOf(AMBIENT)?.let { Slot.Below(it) }
            ?: stack.firstOf(CONTROLS_CLAIM)?.let { Slot.Below(it) }
            ?: Slot.Top

    fun speedCameras(stack: LayerStack): Slot =
        stack.firstOf(FLOCK)?.let { Slot.Below(it) }
            ?: topCallout(stack)?.let { Slot.Above(it) }
            ?: stack.firstOf(AMBIENT)?.let { Slot.Below(it) }
            ?: Slot.Top

    fun osmStations(stack: LayerStack): Slot = stack.firstOf(TRANSIT_STOPS)?.let { Slot.Below(it) } ?: Slot.Top

    /** Overlay footprints: under `building`, so OSM wins where it has the house. */
    fun buildingOverlay(stack: LayerStack): Slot = stack.firstOf("building")?.let { Slot.Below(it) } ?: Slot.Top

    /** Google's ground: [ground] is the layer its areas go under, [streets] the one its building outlines go under. */
    class GoogleGround(val ground: String, val streets: String)

    /** The areas go under the first tunnel or road, the far level under the [close] one too, and under the flat footprints once
     *  those have been moved down there. Null on a look without such roads. */
    fun googleGround(stack: LayerStack, close: Boolean): GoogleGround? {
        val ids = stack.layers.map { it.id }
        val roads = ids.indexOfFirst { it.startsWith("tunnel_") || it.startsWith("road_") }
        val streets = ids.firstOrNull { it.startsWith("road_") } ?: return null
        val ground = if (close) roads else ids.indexOfFirst { it.startsWith("vela-garea-close") || groupOf(it)?.name == "flat buildings" }.takeIf { it in 0 until roads } ?: roads
        return GoogleGround(ids[ground], streets)
    }

    fun openPlaces(stack: LayerStack): Slot = stack.firstOf(AMBIENT_SIDE, AMBIENT)?.let { Slot.Above(it) } ?: Slot.Top

    fun openPlaceDots(stack: LayerStack, places: String): Slot = Slot.Below(routeFloor(stack) ?: firstLabel(stack) ?: places)

    /** Beside the search results: route stop numbers, a GPX track's start. */
    fun besideResults(stack: LayerStack): Slot = stack.firstOf(MARKERS)?.let { Slot.Above(it) } ?: Slot.Top

    fun bikeShare(stack: LayerStack, below: String?): Slot =
        below?.takeIf { stack.has(it) }?.let { Slot.Below(it) } ?: Slot.Top

    fun addressNumbers(stack: LayerStack): Slot =
        stack.firstOf(CONTROLS_CLAIM, AMBIENT)?.let { Slot.Below(it) } ?: Slot.Top

    fun routeShields(stack: LayerStack): Slot =
        stack.firstOf(CONTROLS, NAV_LABELS, NAV_TURN)?.let { Slot.Below(it) } ?: Slot.Top

    /** Street callouts: under the lowest camera badge, the control claim or the ambient places,
     *  so they yield to all of them. */
    fun callouts(stack: LayerStack): Slot =
        stack.layers.firstOrNull { it.id in CAMERA_BADGES || it.id == CONTROLS_CLAIM || it.id == AMBIENT }?.id
            ?.let { Slot.Below(it) } ?: Slot.Top

    /** The turn arrows sit on the topmost route line piece, symbols (the route's dots) skipped. */
    fun turnArrows(stack: LayerStack): Slot =
        stack.layers.lastOrNull { it.id.startsWith("vela-route") && !it.symbol }?.id?.let { Slot.Above(it) } ?: Slot.Top

    /** True when the arrows are missing or a route piece has come in above them since. */
    fun turnArrowsNeedSeat(stack: LayerStack): Boolean {
        val layers = stack.layers
        val routeTop = layers.indexOfLast { it.id.startsWith("vela-route") && !it.symbol }
        val mine = layers.indexOfFirst { it.id == TURN_ARROWS_CASING }
        return mine < 0 || (routeTop >= 0 && mine < routeTop)
    }

    private fun satelliteTop(stack: LayerStack): String? = stack.firstOf(SATELLITE_ROADS, SATELLITE)

    /** The traffic raster: on the imagery, else above the roads and buildings. */
    fun traffic(stack: LayerStack): Slot =
        satelliteTop(stack)?.let { Slot.Above(it) }
            ?: stack.topIn(GEOMETRY)?.let { Slot.Above(it) }
            ?: firstLabel(stack)?.let { Slot.Below(it) }
            ?: Slot.Top

    /** Transit lines: on the imagery, else above the roads and bridges and any painted roads. */
    fun transit(stack: LayerStack): Slot =
        satelliteTop(stack)?.let { Slot.Above(it) }
            ?: stack.topIn(ROADS + PAINT)?.let { Slot.Above(it) }
            ?: firstLabel(stack)?.let { Slot.Below(it) }
            ?: Slot.Top

    fun transitLines(stack: LayerStack): Slot =
        stack.firstOf("vela-transit")?.let { Slot.Above(it) } ?: transit(stack)

    fun transitLabels(stack: LayerStack): Slot = stack.firstOf(AMBIENT)?.let { Slot.Below(it) } ?: Slot.Top

    /** The imagery: above the roads and buildings, where the basemap's geometry ends. */
    fun satellite(stack: LayerStack): Slot =
        stack.topIn(GEOMETRY)?.let { Slot.Above(it) }
            ?: firstLabel(stack)?.let { Slot.Below(it) }
            ?: Slot.Top

    /** The first drawn-shape layer; each next one goes above the one before when this is
     *  [Slot.Above], else under the same layer. On the imagery, else under the place dots. */
    fun shapes(stack: LayerStack): Slot =
        satelliteTop(stack)?.let { Slot.Above(it) }
            ?: (stack.lowestIn(setOf("place dots")) ?: routeFloor(stack) ?: firstLabel(stack))?.let { Slot.Below(it) }
            ?: Slot.Top

    /** A drawing's names and the points of one being drawn, each under the same layer: with the
     *  pins, under the stations and the location dot. */
    fun drawingLabels(stack: LayerStack): Slot =
        stack.lowestIn(setOf("stations", "location", "on top"))?.let { Slot.Below(it) } ?: Slot.Top

    fun gpxTrack(stack: LayerStack): Slot = if (stack.has(ROUTE)) Slot.Below(ROUTE) else Slot.Top

    /** The first layer of the pavement: above the roads, under the paint and the bridges, each next one above the last. */
    fun pavement(stack: LayerStack): Slot = stack.topIn(ROADS - "bridges" - "one-way arrows")?.let { Slot.Above(it) } ?: Slot.Top

    /** The first layer of the street paint on the ground: above the roads and the pavement and under the bridges, each next one above the last. */
    fun streetPaint(stack: LayerStack): Slot = stack.topIn(ROADS - "bridges" - "one-way arrows" + "pavement")?.let { Slot.Above(it) } ?: bridgePaint(stack)

    /** The first layer of the paint on bridges and of a drive's: above the roads and bridges, each next one above the last. */
    fun bridgePaint(stack: LayerStack): Slot = stack.topIn(ROADS + PAINT)?.let { Slot.Above(it) } ?: Slot.Top

    /** Exit numbers: above the basemap's road shields, else its road names. */
    fun exitShields(stack: LayerStack): Slot = stack.topIn(setOf("shields", "road names"))?.let { Slot.Above(it) } ?: Slot.Top
}
