package app.vela.core

import app.vela.core.data.MapLinkParser
import app.vela.core.location.PlusCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapLinkParserPlusCodeTest {

    private val lat = 38.5449
    private val lng = -121.7405

    @Test fun plusCodesFull() {
        val full = PlusCode.encode(lat, lng)
        val area = PlusCode.decode(full)!!
        val link = MapLinkParser.parse("https://plus.codes/$full")!!
        assertEquals(area.centerLat, link.lat!!, 1e-6)
        assertEquals(area.centerLon, link.lng!!, 1e-6)
        assertNull(link.query)
    }

    @Test fun plusCodesFullWithoutScheme() {
        val full = PlusCode.encode(lat, lng)
        val area = PlusCode.decode(full)!!
        val link = MapLinkParser.parse("plus.codes/$full")!!
        assertEquals(area.centerLat, link.lat!!, 1e-6)
        assertEquals(area.centerLon, link.lng!!, 1e-6)
    }

    @Test fun plusCodesShortIsQuery() {
        val full = PlusCode.encode(lat, lng)
        val short = PlusCode.localPart(full)
        val link = MapLinkParser.parse("https://plus.codes/$short")!!
        assertEquals(short, link.query)
        assertNull(link.lat)
    }

    @Test fun googleQueryParamFull() {
        val full = PlusCode.encode(lat, lng)
        val area = PlusCode.decode(full)!!
        val encoded = full.replace("+", "%2B")
        val link = MapLinkParser.parse("https://www.google.com/maps?q=$encoded")!!
        assertEquals(area.centerLat, link.lat!!, 1e-6)
        assertEquals(area.centerLon, link.lng!!, 1e-6)
    }

    @Test fun googlePlaceShortWithLocality() {
        val full = PlusCode.encode(lat, lng)
        val short = PlusCode.localPart(full)
        val seg = short.replace("+", "%2B") + "+Davis"
        val link = MapLinkParser.parse("https://www.google.com/maps/place/$seg/@38.5449,-121.7405,15z")!!
        val area = PlusCode.decode(full)!!
        assertEquals(area.centerLat, link.lat!!, 1e-6)
        assertEquals(area.centerLon, link.lng!!, 1e-6)
        assertNull(link.query)
    }

    @Test fun googleSearchFull() {
        val full = PlusCode.encode(lat, lng)
        val area = PlusCode.decode(full)!!
        val seg = full.replace("+", "%2B")
        val link = MapLinkParser.parse("https://www.google.com/maps/search/$seg")!!
        assertEquals(area.centerLat, link.lat!!, 1e-6)
        assertEquals(area.centerLon, link.lng!!, 1e-6)
    }

    @Test fun lowercaseFull() {
        val full = PlusCode.encode(lat, lng).lowercase()
        val area = PlusCode.decode(full)!!
        val link = MapLinkParser.parse("https://plus.codes/$full")!!
        assertEquals(area.centerLat, link.lat!!, 1e-6)
        assertEquals(area.centerLon, link.lng!!, 1e-6)
    }

    @Test fun aPastedPlusCodesAddressIsALink() {
        assertTrue(MapLinkParser.isMapsUrl("https://plus.codes/84CWG7V5+XR"))
        assertTrue(MapLinkParser.isMapsUrl("plus.codes/84CWG7V5+XR"))
        assertFalse(MapLinkParser.isMapsUrl("what are plus codes"))
        assertFalse(MapLinkParser.isMapsUrl("84CWG7V5+XR"))
    }

    /** Three lines a share carries: the name, the short code with its town, the address of the whole code. */
    @Test fun aSharedPlusCodeOpensAtItsPoint() {
        val link = MapLinkParser.parse("https://plus.codes/84CWG7V5%2BXR")!!
        assertEquals(PlusCode.decode("84CWG7V5+XR")!!.centerLat, link.lat!!, 1e-9)
    }

    @Test fun linkWithNoCodeIsUnchanged() {
        assertNull(MapLinkParser.parse("https://plus.codes/"))
    }

    @Test fun normalCoordinateLinkIsUnchanged() {
        val link = MapLinkParser.parse("https://www.google.com/maps?q=38.5449,-121.7405")!!
        assertEquals(38.5449, link.lat!!, 1e-6)
        assertEquals(-121.7405, link.lng!!, 1e-6)
        assertNull(link.query)
    }

    @Test fun gymNameWithPlusIsNotACode() {
        val link = MapLinkParser.parse("https://www.google.com/maps/place/24+HR+Gym/@38.5449,-121.7405,15z")!!
        assertEquals("24 HR Gym", link.query)
        assertEquals(38.5449, link.lat!!, 1e-6)
        assertEquals(-121.7405, link.lng!!, 1e-6)
        assertEquals(15.0, link.zoom!!, 1e-9)
    }

    @Test fun shortLookingNameIsNotACode() {
        val link = MapLinkParser.parse("https://www.google.com/maps/place/3522+GH+Somewhere")!!
        assertEquals("3522 GH Somewhere", link.query)
        assertNull(link.lat)
        assertNull(link.lng)
    }

    @Test fun plusCodesHostCaseInsensitive() {
        val full = PlusCode.encode(lat, lng)
        val area = PlusCode.decode(full)!!
        val link = MapLinkParser.parse("https://PLUS.CODES/$full")!!
        assertEquals(area.centerLat, link.lat!!, 1e-6)
        assertEquals(area.centerLon, link.lng!!, 1e-6)
        assertNull(link.query)
    }

    @Test fun capitalDottedIBeforeThePlusCodesHostDoesNotShiftTheCode() {
        // lowercase() turns U+0130 into two chars, so an index taken on the lowercased text was off by one.
        val full = PlusCode.encode(lat, lng)
        val area = PlusCode.decode(full)!!
        val link = MapLinkParser.parse("İstanbul https://plus.codes/$full")!!
        assertEquals(area.centerLat, link.lat!!, 1e-6)
        assertEquals(area.centerLon, link.lng!!, 1e-6)
    }

    @Test fun plusCodesTextThatIsNotACodeFallsThroughToTheMapsLink() {
        val link = MapLinkParser.parse("https://www.google.com/maps/@38.5449,-121.7405,15z?ref=plus.codes/")!!
        assertEquals(38.5449, link.lat!!, 1e-6)
        assertEquals(-121.7405, link.lng!!, 1e-6)
    }

    @Test fun googlePlaceFullCodeWithLiteralPlus() {
        val full = PlusCode.encode(lat, lng)
        val area = PlusCode.decode(full)!!
        val link = MapLinkParser.parse("https://www.google.com/maps/place/$full")!!
        assertEquals(area.centerLat, link.lat!!, 1e-6)
        assertEquals(area.centerLon, link.lng!!, 1e-6)
        assertNull(link.query)
    }
}
