package app.vela.core.incident

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncidentAheadTest {
    // 4.4 km east through Davis, a point about every 870 m.
    private val line = (0..5).map { LatLng(38.5449, -121.7600 + it * 0.01) }
    private fun at(id: String, lng: Double, stretch: List<LatLng> = emptyList()) =
        RoadIncident(id, IncidentKind.CLOSURE, 38.5449, lng, "Russell Blvd", source = "test", line = stretch)

    @Test fun `they come in the order they are driven past`() {
        val along = IncidentAhead.along(line, listOf(at("far", -121.72), at("near", -121.75)))
        assertEquals(listOf("near", "far"), along.map { it.incident.id })
        assertEquals(870.0, along[0].fromM, 15.0)
    }

    @Test fun `a stretch stays the next one until its end is behind`() {
        val stretch = at("works", -121.745, listOf(LatLng(38.5449, -121.75), LatLng(38.5449, -121.74)))
        val along = IncidentAhead.along(line, listOf(stretch, at("closed", -121.72)))
        assertEquals("works", IncidentAhead.next(along, 0.0)!!.incident.id)
        assertEquals("works", IncidentAhead.next(along, 1_500.0)!!.incident.id)
        assertEquals("closed", IncidentAhead.next(along, 1_800.0)!!.incident.id)
        assertNull(IncidentAhead.next(along, 4_000.0))
    }

    @Test fun `a long stretch with no point near the route is placed by its sign`() {
        val crossing = RoadIncident(
            "cross", IncidentKind.CONSTRUCTION, 38.5479, -121.74, "", source = "test",
            line = listOf(LatLng(38.60, -121.74), LatLng(38.50, -121.74)),
        )
        assertEquals(1_740.0, IncidentAhead.along(line, listOf(crossing)).single().fromM, 30.0)
    }

    @Test fun `nothing without a line or incidents`() {
        assertTrue(IncidentAhead.along(line, emptyList()).isEmpty())
        assertTrue(IncidentAhead.along(line.take(1), listOf(at("a", -121.75))).isEmpty())
    }
}
