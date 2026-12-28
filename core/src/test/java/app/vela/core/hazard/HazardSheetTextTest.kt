package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HazardSheetTextTest {
    @Test
    fun areaNameDropsStateAndFollowingAreas() {
        assertEquals("Alamosa", HazardPolicy.areaName("Alamosa, CO; Rio Grande, CO"))
        assertEquals("San Juan", HazardPolicy.areaName("San Juan, NM"))
    }

    @Test
    fun areaNameKeepsAZoneNameAndHandlesNothing() {
        assertEquals("Upper Rio Grande Valley", HazardPolicy.areaName("Upper Rio Grande Valley"))
        assertNull(HazardPolicy.areaName(null))
        assertNull(HazardPolicy.areaName("  "))
    }

    @Test
    fun reflowJoinsHardWrappedLinesAndKeepsParagraphs() {
        val raw = "Turn around, don't drown when encountering\nflooded roads. Most flood\ndeaths occur in vehicles.\n\nMotorists should not attempt\nto drive around barricades."
        assertEquals(
            "Turn around, don't drown when encountering flooded roads. Most flood deaths occur in vehicles.\n\nMotorists should not attempt to drive around barricades.",
            HazardPolicy.reflow(raw),
        )
    }
}
