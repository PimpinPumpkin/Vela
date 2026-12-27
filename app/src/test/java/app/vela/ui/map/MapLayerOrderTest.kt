package app.vela.ui.map

import app.vela.car.CarStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The map's draw order against [MapLayerOrder] (SPEC 6.3, Draw order): the looks' own layers, the
 * layers the app adds (replayed through the same placement rules the app calls), the car map's
 * style and, with `-DvelaLayerDump=<folder>`, live stacks dumped by `scripts/map-layer-order.sh`.
 *
 * Where today's order is not the table's, the disagreement is listed in [KNOWN] with its cause.
 * An entry that no longer happens fails the test, so the list only shrinks.
 */
class MapLayerOrderTest {

    // --- The looks -------------------------------------------------------------------------

    private class Base(val id: String, val type: String, val sourceLayer: String)

    private val looks: Map<String, List<Base>> by lazy {
        val liberty = org.json.JSONObject(File("src/main/assets/styles/liberty-roboto.json").readText()).getJSONArray("layers")
        val out = linkedMapOf("liberty" to (0 until liberty.length()).map {
            val l = liberty.getJSONObject(it)
            Base(l.getString("id"), l.getString("type"), l.optString("source-layer"))
        })
        for (look in listOf("bright", "positron", "fiord", "dark")) {
            val text = javaClass.getResource("/map-looks/$look.txt")!!.readText()
            out[look] = text.lines().filter { it.isNotBlank() && !it.startsWith("#") }.map {
                val f = it.split('|')
                Base(f[0], f[1], f.getOrElse(2) { "" })
            }
        }
        out
    }

    /** The Vela look is Liberty painted; an offline map with no cache of its look loads the same. */
    private fun painted(look: String) = look == "liberty"

    // --- The app, replayed -------------------------------------------------------------------

    private val source = File("src/main/java/app/vela/ui/map/VelaMapView.kt").readText()

    private class L(val id: String, val type: String, val sourceLayer: String = "")

    /** The stack as the app builds it. Mirrors the order of the app's calls; every computed
     *  position comes from [MapLayerOrder]'s rules, the same ones `VelaMapView` runs. */
    private inner class Model(val look: String, val sat: Boolean = false) {
        val layers = ArrayList<L>()

        val stack: MapLayerOrder.LayerStack
            get() = MapLayerOrder.ListStack(
                layers.map { MapLayerOrder.info(it.id, it.type == "symbol", it.sourceLayer.takeIf { _ -> it.type == "line" || it.type == "fill" }) },
            )

        fun has(id: String) = layers.any { it.id == id }
        private fun index(id: String) = layers.indexOfFirst { it.id == id }.also { require(it >= 0) { "$look: no $id" } }
        fun place(l: L, slot: MapLayerOrder.Slot) {
            when (slot) {
                is MapLayerOrder.Slot.Above -> layers.add(index(slot.id) + 1, l)
                is MapLayerOrder.Slot.Below -> layers.add(index(slot.id), l)
                MapLayerOrder.Slot.Top -> layers.add(l)
            }
        }
        fun above(id: String, type: String, anchor: String, sl: String = "") = place(L(id, type, sl), MapLayerOrder.Slot.Above(anchor))
        fun below(id: String, type: String, anchor: String, sl: String = "") = place(L(id, type, sl), MapLayerOrder.Slot.Below(anchor))
        fun top(id: String, type: String) = place(L(id, type), MapLayerOrder.Slot.Top)
        fun remove(id: String) { layers.removeAll { it.id == id } }
        fun ids() = layers.map { it.id }

        /** The style-load callback: the style, then ensureLayers, the palette, the shields,
         *  satellite, traffic and transit. */
        fun load(traffic: Boolean = false, transit: Boolean = false): Model {
            looks.getValue(look).forEach { layers += L(it.id, it.type, it.sourceLayer) }
            top("org.maplibre.annotations.points", "symbol") // MapLibre's, added with the style
            ensureLayers()
            if (painted(look)) onewayTwins()
            if (!sat) sinkWater()
            place(L(MapLayerOrder.EXIT_SHIELD, "symbol"), MapLayerOrder.exitShields(stack))
            if (sat) satellite()
            if (traffic) place(L(MapLayerOrder.TRAFFIC, "raster"), MapLayerOrder.traffic(stack))
            if (transit) place(L("vela-transit", "line"), MapLayerOrder.transit(stack))
            raiseNames()
            return this
        }

        /** `raiseNames`, the last call of the style-load callback. */
        fun raiseNames() {
            val up = MapLayerOrder.namesOnTop(stack) ?: return
            for (id in up.move) {
                val l = layers.first { it.id == id }
                layers.remove(l)
                place(l, up.to)
            }
        }

        private fun ensureLayers() {
            if (painted(look) && has("landcover_wetland")) {
                above("vela-wetland", "fill", "landcover_wetland", "landcover")
                if (has("road_area_pattern")) above("vela-plaza", "fill", "road_area_pattern", "transportation")
            }
            if (painted(look) && has("park")) {
                above("vela-pitch", "fill", "park", "landuse")
                above("vela-commercial", "fill", "park", "landuse")
            }
            if (painted(look) && has("road_minor")) {
                below("vela-trails", "line", "road_minor", "transportation")
                below("vela-bikeroutes", "line", "road_minor", "transportation")
            }
            if (has("poi_r20")) below("vela-osm-parking", "symbol", "poi_r20", "poi")
            place(L(MapLayerOrder.HILLSHADE, "hillshade"), MapLayerOrder.hillshade(stack))
            top("vela-housenumber", "symbol")
            val route = MapLayerOrder.route(stack)
            place(L(MapLayerOrder.ROUTE, "line"), route)
            above("vela-route-traffic", "line", MapLayerOrder.ROUTE)
            place(L("vela-route-dash", "symbol"), route)
            place(L("vela-route-ahead", "line"), route)
            below("vela-route-tail", "line", "vela-route-ahead")
            above("vela-route-cut", "line", "vela-route-ahead")
            above("vela-route-tail-b", "line", "vela-route-tail")
            above("vela-route-ahead-b", "line", "vela-route-ahead")
            above("vela-route-cut-b", "line", "vela-route-cut")
            for (id in MapLayerOrder.ROUTE_PIECES) below("$id-ol", "line", MapLayerOrder.ROUTE)
            place(L(MapLayerOrder.ALT_ROUTE, "line"), MapLayerOrder.alternates(stack))
            above("vela-alt-route-edge", "line", MapLayerOrder.ALT_ROUTE)
            top("vela-markers-dots", "symbol")
            top(MapLayerOrder.MARKERS, "symbol")
            top("vela-parking", "symbol")
            top("vela-saved", "symbol")
            top("vela-sv", "symbol")
            below(MapLayerOrder.AMBIENT, "symbol", MapLayerOrder.MARKERS)
            place(L(MapLayerOrder.AMBIENT_DOTS, "circle"), MapLayerOrder.ambientDots(stack))
            place(L(MapLayerOrder.CONTROLS, "symbol"), MapLayerOrder.controls(stack))
            below(MapLayerOrder.CONTROLS_CLAIM, "symbol", MapLayerOrder.AMBIENT)
            place(L(MapLayerOrder.FLOCK, "symbol"), MapLayerOrder.flock(stack))
            below("vela-flock-cluster", "symbol", MapLayerOrder.FLOCK)
            below("vela-flock-dir", "symbol", MapLayerOrder.FLOCK)
            place(L("vela-speedcam", "symbol"), MapLayerOrder.speedCameras(stack))
            top(MapLayerOrder.TRANSIT_STOPS, "symbol")
            place(L("vela-osm-stations", "symbol", "poi"), MapLayerOrder.osmStations(stack))
            top("vela-me-accuracy", "fill")
            top("vela-me-accuracy-edge", "line")
            top("vela-me-arrow", "symbol")
            top("vela-me", "circle")
            top("vela-preview", "circle")
        }

        /** widenStreets: a one-way twin over each class whose one-way width differs. */
        private fun onewayTwins() {
            for (cls in listOf("motorway_link", "link", "secondary_tertiary", "trunk_primary", "motorway")) {
                for (kind in listOf("road", "bridge", "tunnel")) for (n in listOf("${kind}_$cls", "${kind}_${cls}_casing")) {
                    if (has(n)) above("$n-1w", "line", n, "transportation")
                }
            }
        }

        /** `sinkWaterLabels`: each water name above the lowest road layer that is not a tunnel
         *  moves just under it, in its own order. */
        private fun sinkWater() {
            val sink = MapLayerOrder.waterSink(stack) ?: return
            for (id in sink.move) {
                val l = layers.first { it.id == id }
                layers.remove(l)
                layers.add(index(sink.under), l)
            }
        }

        /** ensureSatellite: the photo, the ghost roads on it, then `liftWaterLabels`. */
        private fun satellite() {
            place(L(MapLayerOrder.SATELLITE, "raster"), MapLayerOrder.satellite(stack))
            above(MapLayerOrder.SATELLITE_ROADS, "line", MapLayerOrder.SATELLITE, "transportation")
            val lift = MapLayerOrder.waterLift(stack) ?: return
            var at = lift.above
            for (id in lift.move) {
                val l = layers.first { it.id == id }
                layers.remove(l)
                layers.add(index(at) + 1, l)
                at = id
            }
        }

        // Added by effects after the style has loaded, in the order they land.

        fun overlays(): Model {
            place(L("vela-ovl-0", "fill", "building"), MapLayerOrder.buildingOverlay(stack))
            place(L("vela-places-0", "symbol", "places"), MapLayerOrder.openPlaces(stack))
            place(L("vela-places-dots-0", "circle", "places"), MapLayerOrder.openPlaceDots(stack, "vela-places-0"))
            place(L("vela-addr-0", "symbol", "address"), MapLayerOrder.addressNumbers(stack))
            return this
        }

        fun preview(): Model { top("vela-route-bubbles", "symbol"); return this }

        fun drive(): Model {
            // ensureNavRoadLabels: the exit and turn callouts, the street callouts, the fade.
            top("vela-nav-exit", "symbol")
            top(MapLayerOrder.NAV_TURN, "symbol")
            top(MapLayerOrder.NAV_TURN_CARD, "symbol")
            place(L(MapLayerOrder.NAV_LABELS, "symbol"), MapLayerOrder.callouts(stack))
            place(L(MapLayerOrder.NAV_LABELS_MINOR, "symbol"), MapLayerOrder.callouts(stack))
            top("vela-nav-roadlabels-fade", "symbol")
            // ensureTurnArrows: edges, head edges, shafts, heads, each above the last.
            assertTrue(MapLayerOrder.turnArrowsNeedSeat(stack))
            var slot = MapLayerOrder.turnArrows(stack)
            for (part in listOf("-casing", "-head-casing", "", "-head")) for (near in listOf("", "-near0", "-near1")) {
                val id = "vela-turn-arrows$part$near"
                place(L(id, if (part.endsWith("head") || part == "-head-casing") "symbol" else "line"), slot)
                slot = MapLayerOrder.Slot.Above(id)
            }
            place(L(MapLayerOrder.NAV_SHIELDS, "symbol"), MapLayerOrder.routeShields(stack))
            // DriveWaterLabels: the boxes the water names keep off, none with imagery on.
            if (!sat) MapLayerOrder.waterClaim(stack)?.let { place(L(MapLayerOrder.WATER_CLAIM, "symbol"), it) }
            return this
        }

        /** Every optional layer: transit lines and labels, bike share, drawings, a GPX track,
         *  route stop numbers, street paint, a transit preview, deep imagery. */
        fun everything(): Model {
            place(L("vela-transit-lines", "line"), MapLayerOrder.transitLines(stack))
            place(L("vela-transit-labels", "symbol"), MapLayerOrder.transitLabels(stack))
            place(L("vela-bikeshare", "symbol"), MapLayerOrder.bikeShare(stack, MapLayerOrder.TRANSIT_STOPS))
            var shape = MapLayerOrder.shapes(stack)
            for ((id, type) in listOf("vela-shapes-fill" to "fill", "vela-shapes-draft-fill" to "fill", "vela-shapes-line" to "line", "vela-shapes-draft-line" to "line")) {
                place(L(id, type), shape)
                if (shape is MapLayerOrder.Slot.Above) shape = MapLayerOrder.Slot.Above(id)
            }
            val labels = MapLayerOrder.drawingLabels(stack)
            place(L("vela-shapes-label", "symbol"), labels); place(L("vela-shapes-area-label", "symbol"), labels)
            place(L("vela-shapes-dots", "circle"), labels)
            val track = MapLayerOrder.gpxTrack(stack)
            place(L("vela-gpx-track-casing", "line"), track); place(L("vela-gpx-track", "line"), track)
            place(L("vela-gpx-start", "symbol"), MapLayerOrder.besideResults(stack))
            place(L("vela-stopnums", "symbol"), MapLayerOrder.besideResults(stack))
            fun paint(ids: List<String>, first: MapLayerOrder.Slot) {
                var slot = first
                for (id in ids) {
                    place(L(id, if ("arrow" in id) "symbol" else if ("zebra" in id || "box" in id || "pavement" in id && "curb" !in id) "fill" else "line"), slot)
                    slot = MapLayerOrder.Slot.Above(id)
                }
            }
            paint(MapLayerOrder.STREET_PAINT.toList(), MapLayerOrder.streetPaint(stack))
            paint(MapLayerOrder.PAVEMENT, MapLayerOrder.pavement(stack))
            paint(listOf("casing", "surface", "median", "lane", "lane-fw", "edge", "center", "arrow").map { "vela-paint-$it-b" }, MapLayerOrder.bridgePaint(stack))
            for (p in listOf("walk", "ride", "stops")) below("vela-transit-prev-$p", if (p == "stops") "circle" else "line", MapLayerOrder.ROUTE)
            if (has("vela-sat")) above("vela-sat-deep", "raster", "vela-sat")
            return this
        }
    }

    /** Each scenario, by name, for one look. */
    private fun scenarios(look: String): Map<String, List<String>> = linkedMapOf(
        "browse" to Model(look).load().overlays().ids(),
        "preview" to Model(look).load().overlays().preview().ids(),
        "drive" to Model(look).load().overlays().preview().drive().ids(),
        "everything" to Model(look).load(traffic = true, transit = true).overlays().everything().preview().drive().ids(),
        "satellite" to Model(look, sat = true).load(traffic = true, transit = true).overlays().everything().preview().drive().ids(),
    )

    @Test fun `city names are placed before shields, signs, pictures and pins, and the smaller name gives way`() {
        val m = Model("liberty").load()
        // GooglePlaceLayers.add: its stations and its cities stand right above the pins.
        for (id in listOf("vela-gname-station", "vela-gname-town", "vela-gname-city")) m.above(id, "symbol", MapLayerOrder.AMBIENT)
        m.raiseNames()
        val ids = m.overlays().ids()
        fun at(id: String) = ids.indexOf(id).also { assertTrue("no $id", it >= 0) }
        val yields = MapLayerOrder.BASEMAP_SHIELDS.filter { it in ids } +
            listOf(MapLayerOrder.AMBIENT, "vela-gname-station", "vela-places-0", MapLayerOrder.TRANSIT_STOPS, "vela-osm-stations")
        val names = MapLayerOrder.NAMES_ON_TOP.filter { it != MapLayerOrder.MARKERS }
        assertTrue("a sign or pin placed before a name", yields.maxOf { at(it) } < names.minOf { at(it) })
        // The higher layer places first: town under city under capital under country, and the results over all, under the dot.
        assertEquals(names, ids.filter { it in names })
        assertEquals(at("vela-me-accuracy") - 1, at(MapLayerOrder.MARKERS))
        assertEquals("a second lift moves nothing", null, MapLayerOrder.namesOnTop(m.stack))
    }

    // --- Known disagreements ---------------------------------------------------------------

    private enum class Side { HIGH, LOW }

    /** Today's order where it is not the table's. [groups] draw too [side] in [looks] (in
     *  [scenarios] only, when set); a pair of groups out of order is covered when its upper group
     *  is listed as too high or its lower group as too low. */
    private class Known(
        val looks: Set<String>,
        val side: Side,
        val groups: Set<String>,
        val why: String,
        val scenarios: Set<String>? = null,
    )

    private val KNOWN: List<Known> = emptyList()

    /** The same for the car map's style (`CarStyle.inject`). */
    private val CAR_KNOWN: List<Known> = emptyList()

    private fun applies(k: Known, look: String, scenario: String?) =
        look in k.looks && (k.scenarios == null || scenario in k.scenarios)

    private fun coveredBy(look: String, scenario: String?, upper: String, lower: String, known: List<Known> = KNOWN): List<Known> =
        known.filter {
            applies(it, look, scenario) &&
                ((it.side == Side.HIGH && upper in it.groups) || (it.side == Side.LOW && lower in it.groups))
        }

    // --- Tests ------------------------------------------------------------------------------

    @Test fun `the table runs bottom to top`() {
        val levels = MapLayerOrder.GROUPS.map { it.level }
        assertEquals("GROUPS out of level order", levels.sorted(), levels)
        MapLayerOrder.GROUPS.forEach { assertTrue("${it.name}: highest under level", it.highest >= it.level) }
        val names = MapLayerOrder.GROUPS.map { it.name }
        assertEquals("a group name twice", names.size, names.toSet().size)
        val ids = MapLayerOrder.GROUPS.flatMap { it.ids }
        assertEquals("an id in two groups: ${ids.groupBy { it }.filter { it.value.size > 1 }.keys}", ids.size, ids.toSet().size)
    }

    @Test fun `every layer of every look is in a group`() {
        for ((look, layers) in looks) {
            val unknown = layers.map { it.id }.filter { MapLayerOrder.groupOf(it) == null }
            assertTrue("$look: layers in no group: $unknown. Add them to MapLayerOrder.GROUPS.", unknown.isEmpty())
        }
    }

    @Test fun `every layer the app adds is in a group`() {
        for (look in looks.keys) for ((name, ids) in scenarios(look)) {
            val unknown = MapLayerOrder.check(ids).unknown
            assertTrue("$look $name: layers in no group: $unknown. Add them to MapLayerOrder.GROUPS.", unknown.isEmpty())
        }
    }

    @Test fun `every layer constructed in the app's code is in a group`() {
        val unknown = codeLayerIds().filter { MapLayerOrder.groupOf(it) == null && MapLayerOrder.groupOf(it + "0") == null }
        assertTrue("layers in no group: $unknown. Add them to MapLayerOrder.GROUPS.", unknown.isEmpty())
    }

    @Test fun `the app's stack agrees with the table, apart from what KNOWN lists`() {
        val problems = ArrayList<String>()
        val used = HashSet<Known>()
        for (look in looks.keys) for ((name, ids) in scenarios(look)) {
            for ((pair, m) in MapLayerOrder.check(ids).groupPairs()) {
                val k = coveredBy(look, name, pair.first, pair.second)
                if (k.isNotEmpty()) used += k else problems += "$look $name: ${pair.first} (${m.upper}) draws above ${pair.second} (${m.lower})"
            }
        }
        val stale = KNOWN.filter { it !in used }
        assertTrue(
            "Out of the table's order (fix the placement, or move the group if the table is wrong):\n" + problems.distinct().joinToString("\n"),
            problems.isEmpty(),
        )
        assertTrue("KNOWN entries that no longer happen, remove them: ${stale.map { it.why }}", stale.isEmpty())
    }

    @Test fun `in a drive the water names' claim draws above every water name and under the route`() {
        var seen = 0
        for (look in looks.keys) for ((name, ids) in scenarios(look)) {
            val claim = ids.indexOf(MapLayerOrder.WATER_CLAIM)
            if (claim < 0) continue
            seen++
            val top = ids.indices.filter { ids[it] in MapLayerOrder.WATER_LABELS }.maxOrNull()
            if (top != null) assertTrue("$look $name: a water name above its claim", claim > top)
            val route = ids.indices.filter { ids[it] in MapLayerOrder.ROUTE_PIECES }.minOrNull()
            if (route != null) assertTrue("$look $name: the claim above the route", claim < route)
        }
        assertTrue("no drive with a claim", seen >= looks.size)
    }

    @Test fun `water names draw under the roads and the route`() {
        for (look in looks.keys) for ((name, ids) in scenarios(look)) {
            val bad = MapLayerOrder.check(ids).misorders.filter {
                it.upperGroup == "water labels" && coveredBy(look, name, it.upperGroup, it.lowerGroup).isEmpty()
            }
            assertTrue("$look $name: water names above ${bad.map { it.lower }.distinct()}", bad.isEmpty())
        }
    }

    /** The car map's stack: the look with `CarStyle.inject`'s layers, then the live map's own
     *  (`CarLiveLayers.install`): the route and the arrows by [MapLayerOrder.route], each above the
     *  one before, and the marks on top. */
    private fun carStack(look: String, layers: List<Base>): List<String> {
        val json = org.json.JSONObject().put("version", 8)
            .put("sources", org.json.JSONObject().put("openmaptiles", org.json.JSONObject().put("type", "vector")))
            .put("layers", org.json.JSONArray(layers.map {
                org.json.JSONObject().put("id", it.id).put("type", it.type).put("source", "openmaptiles").put("source-layer", it.sourceLayer)
            }))
        val out = org.json.JSONObject(CarStyle.inject(json.toString(), "https://t/{z}/{x}/{y}.png", twins = painted(look))).getJSONArray("layers")
        val m = Model(look)
        for (i in 0 until out.length()) out.getJSONObject(i).let { m.layers += L(it.getString("id"), it.getString("type"), it.optString("source-layer")) }
        var slot = MapLayerOrder.route(m.stack)
        for (id in MapLayerOrder.CAR_ROUTE + MapLayerOrder.CAR_ARROWS) {
            m.place(L(id, if (id.endsWith("head") || id.endsWith("head-edge")) "symbol" else "line"), slot)
            if (slot is MapLayerOrder.Slot.Above) slot = MapLayerOrder.Slot.Above(id)
        }
        m.place(L(MapLayerOrder.CAR_SHIELDS, "symbol"), slot)
        for (id in MapLayerOrder.CAR_MARKS) m.top(id, if (id.endsWith("dots") || id.startsWith("vela-car-dest")) "circle" else "symbol")
        return m.ids()
    }

    @Test fun `the car map's style agrees with the table, apart from what KNOWN lists`() {
        for ((look, layers) in looks) {
            val ids = carStack(look, layers)
            assertTrue("car $look: the live map's layers missing", ids.containsAll(MapLayerOrder.CAR_ROUTE + MapLayerOrder.CAR_ARROWS + MapLayerOrder.CAR_SHIELDS + MapLayerOrder.CAR_MARKS))
            val report = MapLayerOrder.check(ids)
            assertTrue("car $look: in no group: ${report.unknown}", report.unknown.isEmpty())
            val problems = report.groupPairs().filter { (pair, _) ->
                coveredBy(look, null, pair.first, pair.second, KNOWN + CAR_KNOWN).isEmpty()
            }
            assertTrue("car $look: ${problems.map { "${it.key.first} above ${it.key.second}" }}", problems.isEmpty())
        }
    }

    /** `scripts/map-layer-order.sh --check <folder>`: each dump against the table, and against
     *  the replay when the dump is named `<look>-<scenario>`. Writes `<folder>/check.txt`. */
    @Test fun `live dumps agree with the table`() {
        val dir = System.getProperty("velaLayerDump")?.let(::File)
        assumeTrue("set -DvelaLayerDump=<folder> (scripts/map-layer-order.sh --check)", dir != null && dir.isDirectory)
        val out = StringBuilder()
        var failed = false
        for (f in dir!!.listFiles { x -> x.name.endsWith(".txt") && x.name != "check.txt" }!!.sortedBy { it.name }) {
            val lines = f.readLines()
            val look = lines.firstOrNull { it.startsWith("# look=") }?.removePrefix("# look=") ?: "?"
            val ids = lines.filter { !it.startsWith("#") && it.isNotBlank() }.map { it.split('|')[1] }
            val report = MapLayerOrder.check(ids)
            out.append("== ${f.name} (look $look, ${ids.size} layers)\n")
            if (report.unknown.isNotEmpty()) { failed = true; out.append("  in no group (add to MapLayerOrder.GROUPS): ${report.unknown}\n") }
            val scenario = f.name.removeSuffix(".txt").substringAfter('-')
            val known = LinkedHashMap<Known, MutableList<String>>()
            for ((pair, m) in report.groupPairs()) {
                val k = coveredBy(look, scenario, pair.first, pair.second).firstOrNull()
                if (k != null) { known.getOrPut(k) { ArrayList() } += "${pair.first} above ${pair.second}"; continue }
                failed = true
                out.append("  NEW   ${pair.first} (${m.upper}) above ${pair.second} (${m.lower})\n")
            }
            for ((k, pairs) in known) out.append("  known ${k.why}: ${pairs.size} pairs, as ${pairs.first()}\n")
            val modelLook = if (look in looks) look else null
            val model = modelLook?.let { scenarios(it)[scenario] }
            if (model != null) {
                val live = ids.filter { it in model }
                val replay = model.filter { it in ids }
                out.append("  replay: ${if (live == replay) "same order" else "differs"}")
                val onlyLive = ids.filter { it !in model }
                val onlyReplay = model.filter { it !in ids }
                if (onlyLive.isNotEmpty()) out.append("; on the map only: $onlyLive")
                if (onlyReplay.isNotEmpty()) out.append("; in the replay only: $onlyReplay")
                if (live != replay) {
                    val at = live.indices.first { live[it] != replay[it] }
                    out.append("; first difference at ${live[at]} (map) / ${replay[at]} (replay)")
                }
                out.append('\n')
            }
        }
        File(dir, "check.txt").writeText(out.toString())
        println(out)
        assertTrue(out.toString(), !failed)
    }

    // --- The code ---------------------------------------------------------------------------

    /** Layer constructors whose id the scan cannot read, by file and first argument, with the
     *  ids they make. A new one fails [codeLayerIds] until it is listed here. */
    private val computedIds: Map<String, List<String>> = mapOf(
        "VelaMapView.kt: id + ROUTE_OUTLINE_SUFFIX" to MapLayerOrder.ROUTE_PIECES.map { "$it-ol" },
        "VelaMapView.kt: id + ONEWAY_TWIN" to listOf("road_motorway-1w", "bridge_motorway_casing-1w", "tunnel_link-1w"),
        // ensureNavRoadLabels' layer(): the street callouts.
        "VelaMapView.kt: SymbolLayer(id" to listOf(MapLayerOrder.NAV_LABELS, MapLayerOrder.NAV_LABELS_MINOR, "vela-turn-arrows-head", "vela-shapes-label", "vela-shapes-area-label"),
        // The route's second copies, the turn arrow shafts, the drawn lines.
        "VelaMapView.kt: LineLayer(id" to listOf("vela-route-tail-b", "vela-turn-arrows", "vela-shapes-line", "vela-shapes-draft-line"),
        // The pavement's outlines and curbs.
        "PavementLayer.kt: FillLayer(id" to MapLayerOrder.PAVEMENT.filter { "curb" !in it },
        "PavementLayer.kt: ids[1]" to listOf(MapLayerOrder.PAVEMENT[1]),
        "PavementLayer.kt: LineLayer(id" to MapLayerOrder.PAVEMENT.filter { "curb" in it },
        // The street paint of a drive, and its arrows on both maps.
        "PaintedRoadsLayer.kt: LineLayer(id" to listOf("vela-paint-drive-edge", "vela-paint-drive-center", "vela-paint-drive-lane"),
        "PaintedRoadsLayer.kt: ZEBRA_LAYER + sfx" to listOf("vela-paint-zebra", "vela-paint-zebra-b"),
        "PaintedRoadsLayer.kt: SymbolLayer(id" to listOf("vela-paint-arrow", "vela-paint-arrow-b", "vela-paint-drive-arrow"),
        "VelaMapView.kt: FillLayer(id" to listOf("vela-shapes-fill", "vela-shapes-draft-fill"),
        // Google's roads far out.
        "GoogleRoads.kt: LineLayer(id" to listOf("bridge_vela-r-case", "bridge_vela-r-fill"),
        // Google's railways, ferries and paths.
        "GoogleWays.kt: id(kind" to listOf("vela-gway-w_rail"),
        "GoogleWays.kt: stripes(kind" to listOf("vela-gway-w_rail_jp-d"),
        // Google's street names: a layer a size of letters and level.
        "GoogleNames.kt: SymbolLayer(id" to listOf("vela-gstreet-name-minor", "vela-gstreet-name-far-minor"),
        // Google's streets up close: a layer a part and level.
        "GoogleStreets.kt: FillLayer(id" to listOf("bridge_vela-g-pave-0"),
        "GoogleStreets.kt: LineLayer(id" to listOf("bridge_vela-g-edge-0"),
        "GoogleStreets.kt: SymbolLayer(id" to listOf("bridge_vela-g-way-0"),
        // The groups of Google's ground.
        "GoogleAreas.kt: LineLayer(id" to listOf("vela-garea-far-stream", "vela-garea-close-stream", "vela-garea-close-edge"),
        "GoogleAreas.kt: FillLayer(id" to listOf("vela-garea-far-base", "vela-garea-close-base", "vela-garea-close-house"),
        "GooglePlaceLayers.kt: SymbolLayer(id" to listOf("vela-gname-city", "vela-gname-town", "vela-gname-hood", "vela-gname-water", "vela-gname-area", "vela-gname-station", "vela-gname-terminal", "vela-gname-lot"),
        // The live car map's line(), head() and glyph() helpers.
        "CarLiveMap.kt: LineLayer(id" to MapLayerOrder.CAR_ROUTE + listOf("vela-car-arrow-edge", "vela-car-arrow-body"),
        "CarLiveMap.kt: SymbolLayer(id" to listOf("vela-car-arrow-head-edge", "vela-car-arrow-head", "vela-car-stops", "vela-car-lights"),
    )

    /** Every layer id the main sources construct: string literals (a template's prefix up to its
     *  first `$`), constants, constant + literal, and the computed ones in [computedIds]. */
    private fun codeLayerIds(): List<String> {
        val root = File("src/main/java")
        val files = root.walkTopDown().filter { it.extension == "kt" }.toList()
        val consts = HashMap<String, String>()
        val constRe = Regex("""const val (\w+)\s*=\s*(?:"([^"]*)"|MapLayerOrder\.(\w+))""")
        val order = File("src/main/java/app/vela/ui/map/MapLayerOrder.kt").readText()
        val orderConsts = constRe.findAll(order).associate { it.groupValues[1] to it.groupValues[2] }
        val ctor = Regex("""\b(Symbol|Line|Fill|Circle|Raster|Hillshade|FillExtrusion|Heatmap|Background)Layer\(\s*([^,)]+)""")
        val ids = ArrayList<String>()
        val computed = HashMap<String, Int>()
        fun constsOf(text: String) = constRe.findAll(text).associate { m ->
            m.groupValues[1] to (m.groupValues[2].ifEmpty { orderConsts[m.groupValues[3]] ?: "" })
        }
        for (f in files) consts.putAll(constsOf(f.readText()))
        for (f in files) {
            val text = f.readText()
            val local = constsOf(text)
            for (m in ctor.findAll(text)) {
                val arg = m.groupValues[2].trim()
                val lit = Regex("""^"([^"$]*)(\$?)""").find(arg)
                when {
                    lit != null -> ids += lit.groupValues[1]
                    Regex("""^[A-Z_]+$""").matches(arg) -> ids += local[arg] ?: consts[arg] ?: error("${f.name}: no value for $arg")
                    Regex("""^[A-Z_]+ \+ "[^"]*"$""").matches(arg) -> {
                        val (c, s) = Regex("""^([A-Z_]+) \+ "([^"]*)"$""").find(arg)!!.destructured
                        ids += (local[c] ?: consts[c] ?: error("${f.name}: no value for $c")) + s
                    }
                    else -> {
                        val key = if (arg == "id") "${f.name}: ${m.groupValues[1]}Layer(id" else "${f.name}: $arg"
                        computed[key] = (computed[key] ?: 0) + 1
                    }
                }
            }
        }
        val unlisted = computed.keys - computedIds.keys
        assertTrue("layer constructors with a computed id: $unlisted. List the ids they make in computedIds.", unlisted.isEmpty())
        assertEquals("ROUTE_OUTLINE_SUFFIX", "-ol", Regex("""ROUTE_OUTLINE_SUFFIX = "([^"]*)"""").find(source)!!.groupValues[1])
        return (ids + computedIds.values.flatten()).distinct()
    }
}
