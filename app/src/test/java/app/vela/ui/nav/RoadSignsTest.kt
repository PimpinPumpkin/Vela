package app.vela.ui.nav

import app.vela.core.nav.RoadTagTable
import app.vela.ui.map.RoadBadges
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The turn card's badge of a road is the map's, once the tiles have said which road it is. */
class RoadSignsTest {
    private fun seen(country: String, vararg roads: List<String?>) =
        RoadSigns.Seen(RoadTagTable().apply { for ((ref, network, cls, route) in roads) add(ref, network, cls, route) }.snapshot(), country)

    private val gb = seen("GB", listOf("M25", "gb-motorway", "motorway", null), listOf("A1", "gb-primary", "trunk", null), listOf("B1000", null, "secondary", null))

    @Test fun `British and Irish roads keep their letter on the sign the map has`() {
        assertEquals(RoadBadges.Badge("b", "M25"), RoadSigns.badge("M25", gb))
        assertEquals(RoadBadges.Badge("b", "M25"), RoadSigns.badge("M25 N", gb))
        assertEquals(RoadBadges.Badge("G", "A1"), RoadSigns.badge("A1", gb))
        assertEquals(RoadBadges.Badge("w", "B1000"), RoadSigns.badge("B1000", gb))
        val ie = seen("IE", listOf("M50", "ie-motorway", "motorway", null), listOf("N11", "ie-national", "trunk", null))
        assertEquals(RoadBadges.Badge("b", "M50"), RoadSigns.badge("M50", ie))
        assertEquals(RoadBadges.Badge("G", "N11"), RoadSigns.badge("N11", ie))
    }

    @Test fun `the Trans-Canada has its leaf and a province its own sign`() {
        val ca = seen("CA", listOf("1", "ca-transcanada", "trunk", "CA:transcanada"), listOf("401", "ca-provincial", "motorway", "CA:ON:primary"))
        assertEquals(RoadBadges.Badge("leaf.L", "1"), RoadSigns.badge("1", ca))
        assertEquals("the letters a step adds", "leaf.L", RoadSigns.badge("BC 1 E", ca)?.form)
        assertEquals("chev.w", RoadSigns.badge("ON 401", ca)?.form)
    }

    @Test fun `other countries wear the map's badge too`() {
        val fr = seen("FR", listOf("A 6;E 15", null, "motorway", "FR:A-road"))
        assertEquals(RoadBadges.of("FR", null, "motorway", "FR:A-road", "A 6"), RoadSigns.badge("A6", fr))
        assertNotNull(RoadSigns.badge("A6", fr))
    }

    @Test fun `without the tiles only a motorway's letter is enough`() {
        val bare = seen("GB")
        assertEquals("b", RoadSigns.badge("M11", bare)?.form)
        assertNull(RoadSigns.badge("A1", bare))
        assertNull(RoadSigns.badge("M11", seen("PL")))
        assertNull(RoadSigns.badge("1", seen("CA")))
    }

    @Test fun `US roads are told by their own label`() {
        val us = seen("US", listOf("113", "us-state", "primary", "US:CA"))
        for (l in listOf("I 80 E", "US 50", "CA 113", "113")) assertNull(l, RoadSigns.badge(l, us))
        assertNull(RoadSigns.badge("I 80", gb))
        assertNull("no country yet", RoadSigns.badge("M25", RoadSigns.Seen()))
    }
}
