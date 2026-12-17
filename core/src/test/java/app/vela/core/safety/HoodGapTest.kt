package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A place inside a large park (a gap between the table's units) reads the surrounding neighborhood; the edge of the table stays null. */
class HoodGapTest {
    @Test fun `central park resolves to a surrounding neighborhood of new york city`() {
        val (city, unit) = SafetyHoods.unitAt(LatLng(40.7829, -73.9654))!!
        assertEquals("nyc", city.id)
        assertTrue(unit.name, unit.name.isNotBlank())
        val a = SafetyHoods.assess(LatLng(40.7829, -73.9654), 1L)!!
        assertEquals(SafetyTier.NEIGHBOURHOOD, a.tier)
        assertTrue(a.areaName, a.areaName.endsWith("New York City"))
    }

    @Test fun `prospect park resolves too and a point in the sea past the table does not`() {
        assertEquals("nyc", SafetyHoods.unitAt(LatLng(40.6602, -73.9690))?.first?.id)
        assertNull(SafetyHoods.unitAt(LatLng(40.45, -73.90)))
        assertNotNull(SafetyHoods.unitAt(LatLng(40.7580, -73.9855)))
    }
}
