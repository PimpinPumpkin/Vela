package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.TuneOverride
import app.vela.core.data.google.parse.DirectionsParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlacePartsTest {
    private val airport = LatLng(38.6951, -121.5908)

    @Before @After fun reset() { TuneOverride.reader = null; PlaceParts.clear() }

    private fun part(name: String, fid: String, lat: Double, lng: Double) =
        """[3,["$name, 6900 Airport Blvd, Sacramento, CA 95837","$fid",[null,null,$lat,$lng],"$name",null,0]]"""
    private fun waypoint(parts: String) = """[["Sacramento International Airport","0x1:0x2",null,null,null,null,null,null,null,null,null,$parts]]"""
    private fun reply(vararg waypoints: String) = Json.parseToJsonElement("[[[${waypoints.joinToString(",")}],[]]]")

    private val terminalA = part("Terminal A", "0x1:0xa", 38.6935, -121.5914)
    private val arrivals = part("Terminal B Arrivals", "0x1:0xb", 38.69560, -121.5875)

    @Test fun `the destination's parts are read in Google's order`() {
        val got = DirectionsParser.placeParts(reply("[[\"Davis\"]]", waypoint("[$terminalA,$arrivals]")))
        assertEquals(listOf("Terminal A", "Terminal B Arrivals"), got.map { it.name })
        assertEquals("0x1:0xa", got[0].featureId)
        assertEquals(LatLng(38.6935, -121.5914), got[0].location)
        assertEquals("Terminal A, 6900 Airport Blvd, Sacramento, CA 95837", got[0].address)
    }

    @Test fun `the start's parts, an empty list and a broken entry are no parts`() {
        assertTrue(DirectionsParser.placeParts(reply(waypoint("[$terminalA]"), "[[\"Davis\"]]")).isEmpty())
        assertTrue(DirectionsParser.placeParts(reply("[[\"Davis\"]]", waypoint("[]"))).isEmpty())
        assertTrue(DirectionsParser.placeParts(reply(waypoint("[$terminalA]"))).isEmpty())
        assertTrue(DirectionsParser.placeParts(Json.parseToJsonElement("[]")).isEmpty())
        val broken = """[3,["No point","0x1:0xc",null,"No point"]]"""
        assertEquals(1, DirectionsParser.placeParts(reply("[[\"Davis\"]]", waypoint("[$broken,null,$terminalA]"))).size)
    }

    @Test fun `a moved list is a path edit`() {
        val moved = Json.parseToJsonElement("""[[[[["Davis"]],[["Airport","0x1:0x2",[$terminalA]]]],[]]]""")
        assertTrue(DirectionsParser.placeParts(moved).isEmpty())
        assertEquals(1, DirectionsParser.placeParts(moved, Calibration.DEFAULT_DIRECTIONS_PATHS + ("parts" to listOf(0, 2))).size)
    }

    private fun place(name: String, at: LatLng, address: String? = null) = Place(id = name, name = name, location = at, address = address, featureId = "0x1:0x$name")

    @Test fun `parts at one point are told apart`() {
        val p = PlaceParts.apart(listOf(place("a", airport), place("b", airport), place("c", airport)))
        assertEquals(airport, p[0].location)
        for (i in p.indices) for (j in i + 1 until p.size) assertTrue(p[i].location.distanceTo(p[j].location) > 2.0)
        assertTrue(p.all { it.location.distanceTo(airport) < 10.0 })
    }

    @Test fun `a reply with no parts keeps the list, and the dial turns it off`() {
        PlaceParts.found(airport, listOf(place("a", airport)))
        PlaceParts.found(LatLng(38.5449, -121.7405), emptyList())
        assertEquals(airport, PlaceParts.latest.value?.destination)
        PlaceParts.clear()
        TuneOverride.reader = { if (it == "placeParts") 0.0 else null }
        PlaceParts.found(airport, listOf(place("a", airport)))
        assertNull(PlaceParts.latest.value)
    }

    @Test fun `a part's address names the place it belongs to`() {
        val whole = place("Sacramento International Airport", airport)
        fun line(name: String, address: String?) = PlaceParts.asDestination(place(name, airport, address), whole).address
        assertEquals("Sacramento International Airport, Sacramento, CA 95837", line("Terminal A", "Terminal A, Sacramento, CA 95837"))
        assertEquals("Sacramento International Airport", line("Terminal A", null))
        assertEquals("6900 Airport Blvd", line("Daily Lot Sacramento International Airport", "Daily Lot Sacramento International Airport, 6900 Airport Blvd"))
    }
}
