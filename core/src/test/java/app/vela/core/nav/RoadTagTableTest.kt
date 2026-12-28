package app.vela.core.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which road of the tiles a sign on the turn card names. */
class RoadTagTableTest {
    private fun table(vararg refs: String) = RoadTagTable().apply { for (r in refs) add(r, "road", "primary", null) }.snapshot()

    @Test fun `a number is found however it is written, with or without the direction`() {
        val t = table("M25", "A 6;E 15", "22X")
        assertEquals("M25", RoadTagTable.find(t, "M25")?.ref)
        assertEquals("M25", RoadTagTable.find(t, "M 25 N")?.ref)
        assertEquals("A 6", RoadTagTable.find(t, "A6")?.ref)
        assertEquals("E 15", RoadTagTable.find(t, "E 15")?.ref)
        assertEquals("22X", RoadTagTable.find(t, "22X WEST")?.ref)
        assertNull(RoadTagTable.find(t, "A 25"))
        assertNull(RoadTagTable.find(t, "Main St"))
    }

    @Test fun `letters left out on one side match by the number, when one road has it`() {
        assertEquals("ON-401", RoadTagTable.find(table("ON-401", "16"), "401")?.ref)
        assertEquals("401", RoadTagTable.find(table("401"), "ON 401")?.ref)
        assertNull("the A1 and the M1", RoadTagTable.find(table("A1", "M1"), "1"))
    }

    @Test fun `a road with no tags tells nothing and the first one stays`() {
        val t = RoadTagTable()
        t.add("M1", null, null, null); t.add(null, "gb-motorway", null, null)
        assertEquals(0, t.size)
        t.add("M1", "gb-motorway", "motorway", null); t.add("M1", "x", "y", null)
        assertEquals("gb-motorway", RoadTagTable.find(t.snapshot(), "M1")?.network)
    }
}
