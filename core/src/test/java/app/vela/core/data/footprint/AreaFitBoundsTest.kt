package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The country fit never goes to the world view. The fixture holds the outlines the app draws (Nominatim's
 * country boundary, the bundled land parts, the app's pick and tiny-part steps), each ring thinned to 60 vertices, and
 * the point of the country.
 */
class AreaFitBoundsTest {
    private class Country(val pin: LatLng, val rings: List<List<LatLng>>)

    private val fixture: Map<String, Country> by lazy {
        val text = javaClass.classLoader!!.getResourceAsStream("footprint/country_fit_fixture.json")!!.readBytes().toString(Charsets.UTF_8)
        (Json.parseToJsonElement(text) as JsonObject).mapValues { (_, v) ->
            val o = v.jsonObject
            val pin = o["pin"]!!.jsonArray.let { LatLng(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }
            Country(pin, o["rings"]!!.jsonArray.map { r -> r.jsonArray.map { p -> p.jsonArray.let { LatLng(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) } } })
        }
    }

    private fun fit(name: String): LatLngBounds = fixture.getValue(name).let { AreaFitBounds.countryOf(it.rings, it.pin)!! }
    private fun old(name: String): LatLngBounds = FootprintBounds.of(fixture.getValue(name).rings)!!

    // --- a box across longitude 180 ---

    @Test fun aFijiBoxAcrossTheLineStaysOnFiji() {
        // The reply's box for Fiji: west 176.8, east -177.9. A plain min/max framed -177.9..176.8, centered at -0.5.
        val b = AreaFitBounds.continuous(LatLngBounds(-21.1, 176.8, -12.2, -177.9))
        assertEquals(182.1, b.east, 1e-9)
        assertEquals(179.45, AreaFitBounds.wrapLng((b.west + b.east) / 2.0), 1e-6)
    }

    @Test fun kiribatiCenterPast180IsWrappedForTheCamera() {
        // Kiribati's box 168.9..-145.2 has its middle at 191.85: the camera gets -168.15, which MapLibre keeps as written.
        val b = AreaFitBounds.continuous(LatLngBounds(-13.1, 168.9, 5.4, -145.2))
        assertEquals(-168.15, AreaFitBounds.wrapLng((b.west + b.east) / 2.0), 1e-6)
        assertEquals(10.0, AreaFitBounds.wrapLng(10.0), 1e-12)
        assertEquals(179.46, AreaFitBounds.wrapLng(-180.54), 1e-9)
    }

    @Test fun aBoxThatDoesNotCrossIsUnchanged() {
        val b = LatLngBounds(40.9, -6.3, 51.4, 11.5)
        assertEquals(b, AreaFitBounds.continuous(b))
    }

    @Test fun anOutlineWestOfTheLineIsMovedIntoTheBoxFrame() {
        val box = LatLngBounds(-21.1, 176.8, -12.2, -177.9)
        val o = AreaFitBounds.inFrameOf(LatLngBounds(-18.0, -179.5, -16.0, -178.5), box)
        assertEquals(180.5, o.west, 1e-9); assertEquals(181.5, o.east, 1e-9)
    }

    // --- Far territories leave the frame, the main body stays ---

    @Test fun franceIsFramedOnTheMainlandAndCorsicaNotOnGuianaAndReunion() {
        val b = fit("France")
        assertTrue("west $b", b.west > -6.0); assertTrue("south $b", b.south > 41.0)
        assertTrue("east keeps Corsica $b", b.east > 9.4 && b.east < 10.0)
        assertTrue("the old frame reached French Guiana", old("France").west < -50.0)
    }

    @Test fun norwayLeavesSvalbardAndJanMayenOut() {
        val b = fit("Norway")
        assertTrue("north $b", b.north < 72.0); assertTrue("west $b", b.west > 4.0)
        assertTrue("the old frame reached Svalbard", old("Norway").north > 80.0)
    }

    @Test fun ecuadorLeavesTheGalapagosOut() {
        val b = fit("Ecuador")
        assertTrue("west $b", b.west > -82.0)
    }

    @Test fun newZealandLeavesTheChathamsAndTheSubantarcticIslandsOut() {
        val b = fit("New Zealand")
        assertTrue("east $b", b.east < 180.0); assertTrue("south $b", b.south > -49.0); assertTrue("north $b", b.north > -35.0)
    }

    @Test fun theUnitedStatesKeepAlaskaButNotHawaiiOrPuertoRico() {
        val b = fit("United States")
        assertTrue("Alaska in $b", b.north > 70.0 && b.west < -165.0)
        assertTrue("no Hawaii or Puerto Rico $b", b.south > 24.0)
        assertTrue("one continuous box, not the globe $b", b.east - b.west < 120.0)
    }

    // --- Where there is no clear main body, the old rule decides ---

    @Test fun malaysiaKeepsBothHalvesBecauseNeitherHoldsThreeQuarters() {
        val b = fit("Malaysia")
        assertEquals(old("Malaysia"), b)
        assertTrue("the peninsula stays in $b", b.west < 101.0)
    }

    @Test fun archipelagosAndOneBodyCountriesKeepTheirFrame() {
        for (n in listOf("Kiribati", "Fiji", "Russia", "Chile", "Japan")) {
            val a = old(n); val b = fit(n)
            listOf(a.south to b.south, a.west to b.west, a.north to b.north, a.east to b.east).forEach { (x, y) -> assertEquals("$n $a $b", x, y, 1e-9) }
        }
    }

    @Test fun aPinOutsideTheMainBodyKeepsTheWholeFrame() {
        val c = fixture.getValue("France")
        val cayenne = LatLng(4.93, -52.33)
        assertEquals(FootprintBounds.of(c.rings), AreaFitBounds.countryOf(c.rings, cayenne))
    }

    @Test fun nothingOrOnePart() {
        assertNull(AreaFitBounds.countryOf(emptyList(), null))
        val one = listOf(LatLng(10.0, 20.0), LatLng(10.0, 25.0), LatLng(12.0, 25.0), LatLng(12.0, 20.0))
        assertEquals(FootprintBounds.of(listOf(one)), AreaFitBounds.countryOf(listOf(one), null))
    }
}
