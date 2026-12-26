package app.vela.core

import app.vela.core.location.PlusCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PlusCodeTest {
    // The two fixture cities and San Francisco, as (lat, lon, ten-digit code).
    private val davis = Triple(38.5449, -121.7405, "84CWG7V5+XR")
    private val sacramento = Triple(38.5816, -121.4944, "84CWHGJ4+J6")
    private val sanFrancisco = Triple(37.7749, -122.4194, "849VQHFJ+X6")

    @Test fun `encoding gives the known ten digit codes`() {
        for ((lat, lon, code) in listOf(davis, sacramento, sanFrancisco)) assertEquals(code, PlusCode.encode(lat, lon))
    }

    @Test fun `a longer code adds a grid digit and a shorter one pads`() {
        assertEquals("84CWG7V5+XR6", PlusCode.encode(davis.first, davis.second, 11))
        assertEquals("84CWG7V5+", PlusCode.encode(davis.first, davis.second, 8))
        assertEquals("84CWG700+", PlusCode.encode(davis.first, davis.second, 6))
    }

    @Test fun `decoding returns a cell that holds the point`() {
        for ((lat, lon, code) in listOf(davis, sacramento, sanFrancisco)) {
            val a = PlusCode.decode(code)!!
            assertEquals(10, a.length)
            assertTrue(lat >= a.south && lat < a.north && lon >= a.west && lon < a.east)
            assertTrue(abs(a.north - a.south - 0.000125) < 1e-9)
            assertTrue(abs(a.centerLat - lat) < 0.0001 && abs(a.centerLon - lon) < 0.0001)
        }
    }

    @Test fun `a code round trips at every length`() {
        for (len in listOf(2, 4, 6, 8, 10, 11, 12, 15)) {
            val code = PlusCode.encode(davis.first, davis.second, len)
            val a = PlusCode.decode(code)!!
            assertEquals(len, a.length)
            assertTrue(davis.first >= a.south && davis.first <= a.north)
            assertTrue(davis.second >= a.west && davis.second <= a.east)
        }
    }

    @Test fun `validity tells full and short codes apart`() {
        assertTrue(PlusCode.isFull(davis.third))
        assertFalse(PlusCode.isShort(davis.third))
        assertTrue(PlusCode.isShort("G7V5+XR"))
        assertFalse(PlusCode.isFull("G7V5+XR"))
        assertTrue(PlusCode.isFull("84cwg7v5+xr"))
        assertFalse(PlusCode.isValid("84CWG7V5"))
        assertFalse(PlusCode.isValid("84CWG7V5+X"))
        assertFalse(PlusCode.isValid("84CWG7V5+XR+"))
        assertFalse(PlusCode.isValid("84CWG7VA+XR"))
        assertFalse(PlusCode.isValid("84002222+"))
        assertFalse(PlusCode.isValid("84900222+"))
        assertNull(PlusCode.decode("G7V5+XR"))
    }

    @Test fun `a short code is recovered next to a reference`() {
        for ((lat, lon, code) in listOf(davis, sacramento)) {
            assertEquals(code, PlusCode.recoverNearest(PlusCode.shorten(code, lat, lon), lat, lon))
        }
        // Davis to Sacramento is about 20 km: a six digit short code still lands on the right cell from the other town.
        assertEquals(sacramento.third, PlusCode.recoverNearest(sacramento.third.substring(4), davis.first, davis.second))
        assertEquals(sanFrancisco.third, PlusCode.recoverNearest(sanFrancisco.third.substring(4), sanFrancisco.first, sanFrancisco.second))
    }

    @Test fun `shorten trims by distance and never leaves a bare plus`() {
        val near = PlusCode.shorten(davis.third, davis.first, davis.second)
        assertTrue(PlusCode.isShort(near) && near.length < davis.third.length && near.endsWith("+XR"))
        assertEquals(davis.third, PlusCode.shorten(davis.third, sanFrancisco.first, sanFrancisco.second))
        assertTrue(PlusCode.isValid(PlusCode.shorten("84CWG7V5+", davis.first, davis.second)))
    }

    @Test fun `the local part drops the first four characters`() {
        assertEquals("G7V5+XR", PlusCode.localPart(davis.third))
        assertEquals("G7V5+XR", PlusCode.localPart("84cwg7v5+xr"))
        assertEquals("84CWG7V5+", PlusCode.localPart("84CWG7V5+"))
    }

    @Test fun `find picks the code out of text`() {
        val alone = PlusCode.find(davis.third)!!
        assertEquals(davis.third, alone.code)
        assertEquals("", alone.rest)
        val withTown = PlusCode.find("G7V5+XR Davis, CA")!!
        assertEquals("G7V5+XR", withTown.code)
        assertEquals("Davis, CA", withTown.rest)
        assertEquals("G7V5+XR", PlusCode.find("g7v5+xr Davis")!!.code)
        assertEquals("Meet at tomorrow", PlusCode.find("Meet at 84CWG7V5+XR tomorrow")!!.rest)
        assertEquals("Davis, CA", PlusCode.find("Davis, G7V5+XR, CA")!!.rest)
        assertEquals("Davis", PlusCode.find("G7V5+XR+Davis")!!.rest)
    }

    @Test fun `find leaves phone numbers, counts and plain words alone`() {
        for (text in listOf("hello world", "95616", "+44 20 7946 0958", "55+ apartments", "25+50", "24+HR", "GG+WP")) assertNull(text, PlusCode.find(text))
    }

    @Test fun `a point that is not finite gives no code`() {
        assertEquals("", PlusCode.encode(Double.NaN, davis.second))
        assertEquals("", PlusCode.encode(davis.first, Double.POSITIVE_INFINITY))
        // A NaN reference used to encode to "" and crash substring().
        assertTrue(PlusCode.isFull(PlusCode.recoverNearest("G7V5+XR", Double.NaN, davis.second)))
    }
}
