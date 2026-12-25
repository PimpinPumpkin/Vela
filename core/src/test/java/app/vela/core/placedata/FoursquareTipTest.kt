package app.vela.core.placedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Foursquare tips Apple sends beside (or instead of) a review block: text and tipster, no stars. */
class FoursquareTipTest {
    // A restaurant in New York: a COMPONENT_TYPE_TIP block of three tips attributed to com.foursquare.
    private val place get() = AppleMapsPlaces.parse(Fixtures.text("apple_foursquare_tips_min.json")).single()

    @Test fun `a tip block parses to starless Foursquare snippets with the tipster as author`() {
        val r = place.reviews
        assertEquals(3, r.size)
        assertTrue(r.all { it.rating == null && it.provider == "Foursquare" && !it.isPreview && it.fullReviewUrl == null })
        assertEquals("Elvis R", r[0].author)
        assertTrue(r[0].text.startsWith("Came here for the lunch course"))
        assertEquals("66e2e665a281e372b1464353", r[0].reviewId)
        assertTrue(r[0].authorPhoto!!.startsWith("https://irs3.4sqi.net/"))
        assertEquals("2024-09-12", r[0].dateText)
        // A tip names no listing, so the other-branch check can never drop one.
        assertNull(r[0].listingId)
    }
}
