package app.vela.data

import app.vela.core.model.AboutSection
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.source.SourceFacts
import app.vela.core.source.SourcePlace
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the sites of one kind of place add to a page: facts behind Google's About groups, a picture with its author. */
class OtherSitesTest {
    private val google = AboutSection("Accessibility", listOf("Wheelchair accessible entrance"))
    private val place = Place("p", "Bondi Beach", LatLng(-33.89, 151.28), about = listOf(google))
    private fun fill(s: SourcePlace, at: Long = 0L) = OtherSiteInfo.fill(place, OtherSiteInfo.Shown("p", details = listOf(s)), at)

    @Test fun `facts stand behind Google's groups, and go when they are over`() {
        val beach = SourcePlace("BeachSafe", facts = SourceFacts("Beach (BeachSafe)", listOf("Water 22 \u00B0C")), until = 1_000L)
        assertEquals(listOf(google, AboutSection("Beach (BeachSafe)", listOf("Water 22 \u00B0C"))), fill(beach).place.about)
        assertEquals(listOf(google), fill(beach, at = 1_000L).place.about)
    }

    @Test fun `a Commons picture names its author and license, another site's has no caption`() {
        val url = "https://upload.wikimedia.org/a.jpg"
        val p = fill(SourcePlace("Wikimedia Commons", photos = listOf(url), credits = mapOf(url to "Photographer 1, CC BY 2.0"))).place
        assertEquals(listOf(url) to listOf("Photographer 1, CC BY 2.0, Wikimedia Commons"), p.photoUrls to p.photoDates)
        assertEquals(emptyList<String?>(), fill(SourcePlace("OpenRice", photos = listOf(url))).place.photoDates)
    }

    @Test fun `an address is no business, a hotel without a price is not asked about`() {
        val hotel = place.copy(category = "Hotel", rating = 4.0, photoUrls = listOf("x"), phone = "1")
        assertEquals(emptySet<Any>(), OtherSites.missing(hotel, photos = true))
        assertEquals(listOf(false, false, true), listOf("Address", "Postal code", "Hotel").map { OtherSites.suits(place.copy(category = it)) })
    }
}
