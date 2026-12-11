package app.vela.core.data.transit

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class OsmStationsTest {

    // Rows as the bake writes them (scripts/osm_stations.py), from OpenStreetMap: London's King's
    // Cross, St Pancras and the Underground's King's Cross St Pancras, and Philadelphia's 30th
    // Street, the railway station and SEPTA's subway station beside it.
    private fun row(vararg f: String) = f.joinToString("\t")
    private val london = OsmStations.parseLines(sequenceOf(
        row("n119274464", "", "S", "51.53061", "-0.12395", "King's Cross St Pancras", "", "naptan:940GZZLUKSX|id:ZKX", "mioyHlpWZWkAgEcIwUSNwGbK?FxKjL"),
        row("n3662847634", "", "R", "51.53272", "-0.12700", "London St. Pancras International", "St Pancras International", "uic:7015400|id:STP", "_hpyHbeXjKcI^_@xIeJCMG[Mo@AC_KtEsHjFiEfDBLJf@"),
        row("n7159162454", "", "R", "51.53240", "-0.12302", "London King's Cross", "King's Cross", "naptan:910GKNGX|id:KGX", """i|oyHzgWxF{BTiA@I@sAKOQCsJUi@?WBi@HWFuA\?Bh@lC|GbC"""),
        row("n12254780537", "", "R", "51.53221", "-0.12762", "St Pancras International", "", "uic:7015400|naptan:910GSTPXBOX|id:STP", "_cpyHx_XfDo@rC_AlAi@\\Ql@c@XYK[eNxE"),
    ))
    private val phl = OsmStations.parseLines(sequenceOf(
        row("n5358059677", "", "RST", "39.95503", "-75.18347", "30th Street", "", "", "yuzrFbo{iMh@oDFgACAEAYEQRAjF"),
        row("n6097540131", "", "R", "39.95593", "-75.18191", "Philadelphia 30th Street Station", "", "id:PHL", "o_{rFbg{iMhLiDLiBDs@gKkBYEg@G}ESEp@KjBtDhHZD"),
        "pin\tx-feed_PIN1\tn5358059677",
    ))

    private fun ms(id: String, parent: String?, lat: Double, lng: Double, mode: String, name: String) =
        Transitous.MapStop(name = name, stopId = id, parentId = parent, lat = lat, lon = lng, modes = mode.split(','))

    private fun view(t: OsmStations.Table) = OsmStations.View(t.stations, t.pins)

    @Test fun `the table reads stations, codes, outlines and pins`() {
        val kx = london.stations.single { it.id == "n7159162454" }
        assertEquals("London King's Cross", kx.name)
        assertEquals(listOf("King's Cross"), kx.names)
        assertEquals(setOf("naptan:910GKNGX", "id:KGX"), kx.refs)
        assertTrue(kx.hull.size >= 6)
        assertEquals(mapOf("x-feed_PIN1" to "n5358059677"), phl.pins)
        assertEquals(2, london.inBox(51.530, -0.125, 51.533, -0.122).size)
    }

    @Test fun `a NaPTAN code joins the station whose code a stop's code starts with`() {
        assertEquals("940GZZLULVT", OsmStations.naptan("9400ZZLULVT"))
        assertEquals("910GLIVST1", OsmStations.naptan("9100LIVST1"))
        val codes = OsmStations.codesOf(ms("gb-dft-bods_9400ZZLUKSX8", null, 51.5306, -0.1236, "SUBWAY", "King's Cross St. Pancras Underground Station"))
        assertEquals("naptan:940GZZLUKSX".length, OsmStations.refMatch(codes, setOf("naptan:940GZZLUKSX")))
        // A platform adds at most three characters to its station's code.
        assertEquals(-1, OsmStations.refMatch(codes, setOf("naptan:940GZZLU")))
        // WMATA's platform "PF_B03_C" carries the station code its OSM node has as railway:ref.
        assertTrue("id:B03" in OsmStations.codesOf(ms("us-dc-WMATA-rail_PF_B03_C", "us-dc-WMATA-rail_STN_B03", 38.8975, -77.0075, "SUBWAY", "Union Station")))
        assertTrue("id:PHL" in OsmStations.codesOf(ms("us-Amtrak_PHL", null, 39.9556, -75.1810, "LONG_DISTANCE", "Philadelphia")))
    }

    // The feed rules folded St Pancras into the Underground's King's Cross St Pancras in a full
    // box (issue #1114). With the table each stop joins its own OSM station, and no feed rule puts
    // two OSM stations in one icon.
    @Test fun `king's cross, st pancras and the underground station are three icons under osm names`() {
        val stops = listOf(
            ms("fr-eurostar-gtfs-plan-de-transport-et-temps-reel_st_pancras_international", "fr-eurostar-gtfs-plan-de-transport-et-temps-reel_st_pancras_international_station_area", 51.531425, -0.126133, "HIGHSPEED_RAIL", "St-Pancras-International"),
            ms("nl-OpenOV_2993917", "nl-OpenOV_stoparea:279985", 51.530540, -0.125150, "HIGHSPEED_RAIL", "London St. Pancras Int."),
            ms("gb-national-rail_9100STPX1", "gb-national-rail_910GSTPX", 51.532390, -0.127189, "LONG_DISTANCE,REGIONAL_RAIL,SUBURBAN", "London St Pancras International"),
            ms("gb-national-rail_9100STPXBOXA", "gb-national-rail_910GSTPX", 51.532100, -0.127600, "SUBURBAN", "London St Pancras International"),
            ms("gb-national-rail_9100KNGX1R", "gb-national-rail_910GKNGX", 51.530884, -0.122926, "LONG_DISTANCE,REGIONAL_RAIL", "London Kings Cross"),
            ms("gb-dft-bods_9400ZZLUKSX1", "gb-dft-bods_940GZZLUKSX", 51.530733, -0.122623, "SUBWAY", "King's Cross St. Pancras Underground Station"),
            ms("gb-dft-bods_9400ZZLUKSX8", null, 51.530700, -0.123900, "SUBWAY", "King's Cross St. Pancras Underground Station"),
        )
        val icons = Transitous.stopIcons(stops, nameMatch = true, osm = view(london))
        assertEquals(setOf("London St. Pancras International", "London King's Cross", "King's Cross St Pancras"), icons.map { it.name }.toSet())
        // A third feed's stop named "St Pancras" nests in both station names. The feed rules then
        // fold St Pancras into the Underground's icon; with the table it joins one station and
        // the two stay apart.
        val more = stops + ms("x-rail_STP", null, 51.53110, -0.12450, "REGIONAL_RAIL", "St Pancras")
        assertEquals(2, Transitous.stopIcons(more, nameMatch = true, osm = null).size)
        assertEquals(3, Transitous.stopIcons(more, nameMatch = true, osm = view(london)).size)
        val stp = icons.single { it.name == "London St. Pancras International" }
        assertEquals(
            setOf("gb-national-rail_910GSTPX", "nl-OpenOV_stoparea:279985", "fr-eurostar-gtfs-plan-de-transport-et-temps-reel_st_pancras_international_station_area"),
            Transitous.boardIds(stp).toSet(),
        )
        // The icon stands at OSM's station, not at the mean of its stops.
        assertEquals(51.53272, stp.lat, 1e-6)
        assertEquals(setOf("gb-dft-bods_940GZZLUKSX", "gb-dft-bods_9400ZZLUKSX8"), Transitous.boardIds(icons.single { it.name == "King's Cross St Pancras" }).toSet())
    }

    // New Jersey Transit lists its stop as "30TH ST. PHL.", a name the feed rules join to nothing,
    // and Amtrak names its stop for the city. Amtrak's code is OSM's railway:ref; New Jersey
    // Transit's and SEPTA's names hold OSM's "30th Street", and the two OSM stations are one
    // complex because one name ends the other.
    @Test fun `philadelphia's 30th street is one icon with amtrak, septa and new jersey transit`() {
        val stops = listOf(
            ms("us-pa-SEPTA-Rail_90004", null, 39.95667, -75.18166, "REGIONAL_RAIL", "Gray 30th St Station"),
            ms("us-Amtrak_PHL", null, 39.955616, -75.18104, "HIGHSPEED_RAIL,LONG_DISTANCE", "Philadelphia"),
            ms("us-nj-NJ-Transit-Rail_1", null, 39.956566, -75.18233, "REGIONAL_RAIL", "30TH ST. PHL."),
        )
        assertEquals(2, Transitous.stopIcons(stops, nameMatch = true, osm = null).size)
        val a = OsmStations.assign(stops, view(phl), 160.0)
        assertEquals(listOf(4, 2, 4), a.steps.toList())
        val icons = Transitous.stopIcons(stops, nameMatch = true, osm = view(phl))
        assertEquals(listOf("Philadelphia 30th Street Station"), icons.map { it.name })
        assertEquals(3, Transitous.boardIds(icons[0]).size)
    }

    @Test fun `a pin in the override file decides a stop's station`() {
        val far = ms("x-feed_PIN1", null, 39.9590, -75.1780, "REGIONAL_RAIL", "Somewhere Else")
        assertNull(OsmStations.assign(listOf(far), OsmStations.View(phl.stations, emptyMap()), 160.0).keys[0])
        val a = OsmStations.assign(listOf(far), view(phl), 160.0)
        assertEquals("30th Street", a.complexes.getValue(a.keys[0]!!).name)
    }

    @Test fun `a bus stop and a tram stop at a railway station's door join no station`() {
        val a = OsmStations.assign(listOf(
            ms("x-bus_1", null, 51.53240, -0.12302, "BUS", "London King's Cross"),
            ms("x-tram_1", null, 51.53240, -0.12302, "TRAM", "King's Cross"),
            ms("x-rail_1", null, 51.53240, -0.12302, "REGIONAL_RAIL", "Platform Zero"),
        ), view(london), 160.0)
        assertEquals(listOf(null, null, "n7159162454"), a.keys.toList())
    }

    // Berlin's Alexanderplatz as OSM maps it: the railway station and the U-Bahn station share a
    // stop area; a tram stop area with no station object north of them is named for the station,
    // and a tram station object sits in the station's own stop area.
    private val alex = OsmStations.parseLines(sequenceOf(
        row("n1", "n1", "RS", "52.52150", "13.41100", "Berlin Alexanderplatz", "", "", ""),
        row("n2", "n1", "S", "52.52170", "13.41250", "U Alexanderplatz", "", "", ""),
        row("r3", "", "T", "52.52280", "13.41300", "U Alexanderplatz [Tram]", "", "", ""),
        row("n4", "n1", "T", "52.52140", "13.41000", "Alexanderplatz (Tram)", "", "", ""),
    ))

    @Test fun `a tram stop named for its station keeps its own icon`() {
        // Neither the name test nor the shared stop area puts a tram stop row in a station's complex.
        val c = OsmStations.complexes(alex.stations, 160.0)
        assertEquals(c["n1"], c["n2"])
        assertTrue(c["r3"] != c["n1"])
        assertTrue(c["n4"] != c["n1"])
        val parent = "de-VBB_de:11000:900100003"
        val stops = listOf(
            ms("de-VBB_de:11000:900100003:1:50", parent, 52.52150, 13.41100, "REGIONAL_RAIL,SUBURBAN", "S+U Alexanderplatz Bhf (Berlin)"),
            ms("de-VBB_de:11000:900100003::1", parent, 52.52170, 13.41250, "SUBWAY", "S+U Alexanderplatz Bhf (Berlin)"),
            // A tram platform the feed lists under the station's own parent stays in the station.
            ms("de-VBB_de:11000:900100003::5", parent, 52.52140, 13.41000, "TRAM", "S+U Alexanderplatz Bhf (Berlin)"),
            // A tram stop of the same feed under the station's name, with no parent.
            ms("de-VBB_de:11000:900100026::1", null, 52.52280, 13.41300, "TRAM", "S+U Alexanderplatz Bhf (Berlin)"),
        )
        // The feed rules join the same-name tram stop to the station.
        assertEquals(1, Transitous.stopIcons(stops, nameMatch = true, osm = null).size)
        val icons = Transitous.stopIcons(stops, nameMatch = true, osm = view(alex))
        assertEquals(listOf("Berlin Alexanderplatz", "U Alexanderplatz [Tram]"), icons.map { it.name }.sorted())
        assertEquals(listOf("de-VBB_de:11000:900100026::1"), Transitous.boardIds(icons.single { it.name == "U Alexanderplatz [Tram]" }))
    }

    @Test fun `a tram stop joins a tram stop row or a light rail station only`() {
        val t = OsmStations.parseLines(sequenceOf(
            // A railway station that lists its trams, a light rail and subway station, a tram stop.
            row("n1", "", "RT", "37.80000", "-122.40000", "Example Central", "", "", ""),
            row("n2", "", "LS", "37.79290", "-122.39710", "Embarcadero", "", "", ""),
            row("n3", "", "T", "37.78500", "-122.40800", "Example Square", "", "", ""),
        ))
        val a = OsmStations.assign(listOf(
            ms("x-tram_1", null, 37.80000, -122.40000, "TRAM", "Example Central"),
            ms("x-tram_2", null, 37.79290, -122.39710, "TRAM", "Metro Embarcadero Station"),
            ms("x-tram_3", null, 37.78500, -122.40800, "TRAM", "Example Square"),
            ms("x-subway_1", null, 37.78500, -122.40800, "SUBWAY", "Example Square"),
            // San Francisco's cable cars come as FUNICULAR, and OSM maps their stops as tram stops.
            ms("x-cable_1", null, 37.78500, -122.40800, "FUNICULAR", "Example Square"),
        ), view(t), 160.0)
        assertEquals(listOf(null, "n2", "n3", null, "n3"), a.keys.toList())
        assertTrue(a.complexes.getValue("n3").tram)
        assertFalse(a.complexes.getValue("n2").tram)
    }

    @Test fun `stations are one complex when one name's words end the other's`() {
        fun w(name: String) = Transitous.looseWords(name).toList()
        assertTrue(OsmStations.tailOf(w("Liverpool Street"), w("London Liverpool Street")))
        assertTrue(OsmStations.tailOf(w("Hauptbahnhof"), w("München Hauptbahnhof")))
        assertTrue(OsmStations.tailOf(w("Gare de l'Est"), w("Paris Gare de l'Est")))
        assertTrue(OsmStations.tailOf(w("30th Street"), w("Philadelphia 30th Street Station")))
        assertFalse(OsmStations.tailOf(w("London Waterloo"), w("London Waterloo East")))
        assertFalse(OsmStations.tailOf(w("Stratford"), w("Stratford International")))
        assertFalse(OsmStations.tailOf(w("Shepherd's Bush"), w("Shepherd's Bush Market")))
        assertFalse(OsmStations.tailOf(w("London King's Cross"), w("King's Cross St Pancras")))
        // A parenthesis naming a line keeps one of two same-named stations apart.
        val stations = OsmStations.parseLines(sequenceOf(
            row("n1", "", "S", "51.51548", "-0.17536", "Paddington", "", "", ""),
            row("n2", "", "S", "51.51851", "-0.17875", "Paddington (Circle and Hammersmith & City lines)", "", "", ""),
            row("n3", "", "R", "51.51710", "-0.17732", "London Paddington", "", "", ""),
        )).stations
        val c = OsmStations.complexes(stations, 400.0)
        assertEquals(c["n1"], c["n3"])
        assertTrue(c["n2"] != c["n1"])
    }

    @Test fun `with the dial off or no table held the feed rules group alone`() {
        val stops = listOf(ms("us-Amtrak_PHL", null, 39.955616, -75.18104, "LONG_DISTANCE", "Philadelphia"))
        assertNull(OsmStations.around(stops, on = true))
        OsmStations.put("phl", phl)
        try {
            assertNull(OsmStations.around(stops, on = false))
            assertEquals(2, OsmStations.around(stops, on = true)!!.stations.size)
        } finally {
            OsmStations.drop("phl")
        }
    }


    /**
     * Desk check: every saved `map/stops` reply grouped by the feed rules alone and with the station
     * tables, written out for comparison (SPEC 8, Stations from OSM).
     *
     *     ./gradlew :core:testDebugUnitTest --tests '*OsmStationsTest.replies' \
     *       -DvelaStations=<folder of <region>.bin tables> \
     *       -DvelaStopReplies=<folder>[,<folder>...] -DvelaStationsOut=<file.json>
     *
     * A replies folder holds one JSON reply per box and an index.json of {file, city, name, lat,
     * lng}. The output has, per box, the icons of both runs (stop ids, name, point, complex), the
     * middle of five timings of each, and which step of [OsmStations.assign] joined its stops.
     */
    @Test fun replies() {
        val tables = System.getProperty("velaStations")
        val replies = System.getProperty("velaStopReplies")
        val out = System.getProperty("velaStationsOut")
        assumeTrue(tables != null && replies != null && out != null)
        for (f in File(tables!!).listFiles { f -> f.name.endsWith(".bin") }.orEmpty().sortedBy { it.name }) {
            OsmStations.put(f.name.removeSuffix(".bin"), f.inputStream().use { OsmStations.parse(it) })
        }
        val json = Json { ignoreUnknownKeys = true }
        val result = LinkedHashMap<String, JsonObject>()
        for (dir in replies!!.split(',').map { File(it) }) {
            val index = json.parseToJsonElement(File(dir, "index.json").readText()).jsonArray
            for (e in index) {
                val file = e.jsonObject["file"]!!.jsonPrimitive.content
                val stops = json.decodeFromString(ListSerializer(Transitous.MapStop.serializer()), File(dir, file).readText())
                // Each run five times; the middle time counts, so the first box's warm-up does not.
                fun timed(run: () -> Unit): Double = List(5) { val t0 = System.nanoTime(); run(); (System.nanoTime() - t0) / 1e6 }.sorted()[2]
                val base = Transitous.grouped(stops, nameMatch = true, osm = null)
                val osm = Transitous.grouped(stops, nameMatch = true, osm = OsmStations.around(stops, on = true))
                val baseMs = timed { Transitous.grouped(stops, nameMatch = true, osm = null) }
                val ms = timed { Transitous.grouped(stops, nameMatch = true, osm = OsmStations.around(stops, on = true)) }
                val use = stops.filter { it.modes.isNotEmpty() }
                val steps = OsmStations.around(use, on = true)?.let { OsmStations.assign(use, it, OsmStations.COMPLEX_M) }
                    ?.let { a -> use.indices.filter { Transitous.isStation(use[it]) }.groupingBy { a.steps[it] }.eachCount() }.orEmpty()
                result["${dir.name}/$file"] = JsonObject(mapOf(
                    "city" to e.jsonObject["city"]!!, "name" to e.jsonObject["name"]!!,
                    "ms" to JsonPrimitive(ms), "baseMs" to JsonPrimitive(baseMs), "stops" to JsonPrimitive(stops.size),
                    "steps" to JsonObject(steps.entries.associate { (k, v) -> k.toString() to JsonPrimitive(v) }),
                    "base" to icons(base), "osm" to icons(osm),
                ))
            }
        }
        File(out!!).writeText(JsonObject(result).toString())
        OsmStations.regions().toList().forEach { OsmStations.drop(it) }
    }

    private fun icons(groups: List<Pair<List<Transitous.MapStop>, OsmStations.Complex?>>): JsonArray =
        JsonArray(groups.map { (g, c) ->
            val icon = Transitous.iconOf(g, c)
            JsonObject(mapOf(
                "ids" to JsonArray(g.map { JsonPrimitive(it.stopId) }),
                "name" to JsonPrimitive(icon.name),
                "lat" to JsonPrimitive(icon.lat), "lon" to JsonPrimitive(icon.lon),
                "complex" to (c?.key?.let { JsonPrimitive(it) } ?: JsonNull),
            ))
        })
}
