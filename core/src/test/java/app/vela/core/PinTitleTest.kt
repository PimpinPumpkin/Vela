package app.vela.core

import app.vela.core.data.PinTitle
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinTitleTest {
    @Test fun `a house number counts in front of the street and behind it`() {
        for (s in listOf("123 F St", "42B 1st St", "Unter den Linden 77", "Via Roma 12a", "120-124 F St", "1-chōme-9-1 Marunouchi")) assertTrue(s, PinTitle.hasHouseNumber(s))
    }

    @Test fun `a road's own number is not a house number`() {
        for (s in listOf("128th St", "Highway 99", "Calle 14", "Interstate 80", "Covell Blvd", "77", "")) assertFalse(s, PinTitle.hasHouseNumber(s))
    }

    @Test fun `only a number after the name is behind`() {
        assertTrue(PinTitle.numberBehind("Unter den Linden 77"))
        assertFalse(PinTitle.numberBehind("123 F St"))
        assertFalse(PinTitle.numberBehind("Highway 99"))
    }

    @Test fun `coordinates read in degrees, minutes and seconds`() {
        assertEquals("38\u00b032'41.6\"N\n121\u00b044'25.8\"W", PinTitle.formatDms(LatLng(38.54489, -121.74050)))
        assertEquals("33\u00b051'25.0\"S\n151\u00b012'54.0\"E", PinTitle.formatDms(LatLng(-33.85694, 151.215)))
    }

    @Test fun `seconds that round up to 60 carry over`() {
        assertEquals("39\u00b000'00.0\"N\n0\u00b000'00.0\"E", PinTitle.formatDms(LatLng(38.99999999, 0.0)))
    }
}
