package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Google's dropped-pin answers, recorded 2026-12-05 at fixture points. Three are whole replies
 * (`resources/reveal`); the range and Big Ben are cut down to the fields the parser reads.
 */
class RevealParserTest {
    private val near = 5.0..150.0

    private fun reply(name: String) = javaClass.getResource("/reveal/$name.txt")!!.readText()

    private fun parse(body: String, at: LatLng) = RevealParser.parse(body, at, near)!!

    @Test fun `a street address names the pin and stands where Google matched it`() {
        val at = LatLng(37.788, -122.401)
        val pin = parse(reply("sf-market"), at)
        assertEquals("pin:37.788,-122.401", pin.id)
        assertEquals("55 New Montgomery St", pin.name)
        assertEquals("55 New Montgomery St, San Francisco, CA 94105", pin.address)
        assertEquals(at, pin.location)
        // The house is 2 m from the point: under the 5 m that says anything.
        assertNull(pin.addressAt)
        // Pressed 30 m off the house, the house is where the address stands.
        val off = LatLng(37.78827, -122.401)
        assertEquals(LatLng(37.7880057, -122.40102449999999), parse(reply("sf-market"), off).addressAt)
        // Farther than 150 m, Google matched another house.
        assertNull(parse(reply("sf-market"), LatLng(37.7900, -122.401)).addressAt)
    }

    @Test fun `a range between houses names the pin but is no house`() {
        val body = """)]}'
[["501-555 Antioch Dr","Davis, CA 95616"],["501-555 Antioch Dr, Davis, CA 95616","0x808529afe9f9b463:0x68c83c84a1a7df68",[null,null,38.5530294,-121.7551556],null,null,0],
[null,null,{"184":[[[7,[["501-555 Antioch Dr"],["Davis, CA 95616"]]],[1,[["501-555 Antioch Dr, Davis, CA 95616"]]]],[null,"501-555 Antioch Dr","501-555 Antioch Dr","Davis","95616","California","US"]]}]]"""
        val pin = parse(body, LatLng(38.5531, -121.7562))
        assertEquals("501-555 Antioch Dr", pin.name)
        assertEquals("501-555 Antioch Dr, Davis, CA 95616", pin.address)
        assertNull(pin.addressAt) // 91 m off, inside the distance rule, but a range is not a house
    }

    @Test fun `a place with a street is the street, without the place's name`() {
        // Tokyo writes the station's name into the street part too.
        val body = reply("tokyo")
        val a = RevealParser.read(body)!!
        assertEquals("JR Tokyo Station", a.line1)
        assertEquals("JR Tokyo Station, 1-chōme-9-1 Marunouchi", a.street)
        val pin = parse(body, LatLng(35.6812, 139.7671))
        assertEquals("1-chōme-9-1 Marunouchi", pin.name)
        assertEquals("1-chōme-9-1 Marunouchi, Chiyoda City, Tokyo 100-0005, Japan", pin.address)
        assertNull(pin.addressAt) // a block number, not one house
        // A business whose street leads with one house number: its own point is where its address
        // stands (the fields as the parser reads them for a business at the San Francisco fixture).
        val shop = RevealParser.Answer(
            line1 = "A Cafe", line2 = "55 New Montgomery St, San Francisco, CA 94105",
            address = "A Cafe, 55 New Montgomery St, San Francisco, CA 94105",
            matched = LatLng(37.7880057, -122.40102449999999), hasParts = true, street = "55 New Montgomery St",
        )
        val at = RevealParser.place(shop, LatLng(37.78827, -122.401), near)
        assertEquals("55 New Montgomery St", at.name)
        assertEquals("55 New Montgomery St, San Francisco, CA 94105", at.address)
        assertEquals(LatLng(37.7880057, -122.40102449999999), at.addressAt)
    }

    @Test fun `a landmark without a street keeps its name and only its town`() {
        val body = """)]}'
[["Big Ben","London SW1A 2JR, UK"],["Big Ben, London SW1A 2JR, UK","0x487604c43f11b9e1:0x2c660b27c9568369",[null,null,51.500699499999996,-0.1246062],null,null,0],
[null,[null,{"184":[[[7,[["Big Ben"],["London"],["SW1A 2JR"],["UK"]]]],[null,null,null,"London",null,null,"GB"]]}]]]"""
        val a = RevealParser.read(body)!!
        assertTrue(a.hasParts)
        assertNull(a.street)
        val pin = parse(body, LatLng(51.5009, -0.1246))
        assertEquals("Big Ben", pin.name)
        assertEquals("London SW1A 2JR, UK", pin.address)
        assertNull(pin.addressAt)
    }

    @Test fun `water is the water body, never where an address stands`() {
        val at = LatLng(37.8, -122.37)
        val pin = parse(reply("sf-bay-water"), at)
        assertEquals("San Francisco Bay", pin.name)
        assertEquals("California", pin.address)
        assertNull(pin.addressAt)
        // Google's point for the bay is kilometers from the press.
        assertTrue(RevealParser.read(reply("sf-bay-water"))!!.matched!!.distanceTo(at) > 5_000)
    }

    @Test fun `a reply that names nothing is no answer`() {
        assertNull(RevealParser.read(""))
        assertNull(RevealParser.read("<!doctype html><html></html>"))
        assertNull(RevealParser.read(")]}'\n[]"))
        assertNull(RevealParser.read(")]}'\n[[null,null],[null,\"0x1:0x2\",[null,null,1.0,2.0]],[{\"184\":[[],[null,null]]}]]"))
    }

    @Test fun `the positions come from calibration`() {
        val body = reply("tokyo")
        // The parts moved under another key: the street is unknown, so the reply is taken as it
        // reads, with no house.
        val moved = Calibration.DEFAULT_REVEAL_PATHS + ("partsKey" to listOf(999))
        val a = RevealParser.read(body, moved)!!
        assertFalse(a.hasParts)
        val pin = RevealParser.place(a, LatLng(35.6815, 139.7671), near)
        assertEquals("JR Tokyo Station", pin.name)
        assertEquals("JR Tokyo Station, 1-chōme-9-1 Marunouchi, Chiyoda City, Tokyo 100-0005, Japan", pin.address)
        assertNull(pin.addressAt)
        // A pushed path is read where it points.
        val swapped = Calibration.DEFAULT_REVEAL_PATHS + ("line1" to listOf(0, 1)) + ("address" to listOf(0, 0))
        val b = RevealParser.read(body, swapped)!!
        assertEquals("1-chōme-9-1 Marunouchi, Chiyoda City, Tokyo 100-0005, Japan", b.line1)
        assertEquals("JR Tokyo Station", b.address)
    }
}
