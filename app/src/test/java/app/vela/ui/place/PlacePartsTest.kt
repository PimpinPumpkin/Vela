package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

/** The place page's parts (PlaceParts.kt). */
class PlacePartsTest {
    private fun slots(vararg present: Boolean) = infoCards(present.toList()).mapIndexedNotNull { i, s -> if (present[i]) s.first to s.last else null }

    @Test fun `the first and the last row present carry the group's corners`() {
        assertEquals(listOf(true to false, false to false, false to true), slots(true, true, false, true))
        assertEquals(listOf(true to false, false to true), slots(false, true, true, false))
        assertEquals(listOf(true to true), slots(false, false, true, false))
    }

    @Test fun `a website shows as its host`() {
        assertEquals("example.org", websiteLabel("http://www.example.org/davis?x=1"))
        assertEquals("shop.example.com", websiteLabel("https://user@shop.example.com:8080/a"))
        assertEquals("example.org", websiteLabel("example.org"))
        assertEquals("[2001:db8::1]", websiteLabel("http://[2001:db8::1]:80/"))
        assertEquals("not a site", websiteLabel("not a site"))
    }
}
