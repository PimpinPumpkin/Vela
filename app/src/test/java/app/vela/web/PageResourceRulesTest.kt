package app.vela.web

import app.vela.core.model.DayBusyness
import app.vela.core.model.HourBusyness
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.PopularTimes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The data-only popular-times page skips images, fonts and media, and skips bare addresses/pins. */
class PageResourceRulesTest {
    private val loc = LatLng(0.0, 0.0)
    private fun place(
        category: String? = null,
        placeType: String? = null,
        featureId: String? = null,
        rating: Double? = null,
        popularTimes: PopularTimes? = null,
    ) = Place(
        id = "p1",
        name = "Sample Place",
        location = loc,
        category = category,
        placeType = placeType,
        featureId = featureId,
        rating = rating,
        popularTimes = popularTimes,
    )

    @Test fun imagesFontsAndMediaAreSkipped() {
        assertTrue(PageResourceRules.skippableUrl("www.google.com", "/images/branding/googlelogo/2x/googlelogo_color_272x92dp.png", null))
        assertTrue(PageResourceRules.skippableUrl("www.gstatic.com", "/images/icons/material/system/2x/search_black_24dp.svg", null))
        assertTrue(PageResourceRules.skippableUrl("lh3.googleusercontent.com", "/gps-cs-s/ABC", null))
        assertTrue(PageResourceRules.skippableUrl("fonts.gstatic.com", "/s/googlesans/v1/x", null))
        assertTrue(PageResourceRules.skippableUrl("www.gstatic.com", "/fonts/GoogleSans.WOFF2", null))
        assertTrue(PageResourceRules.skippableUrl("www.google.com", "/clip.mp4", null))
        assertTrue(PageResourceRules.skippableUrl("www.google.com", "/logo", "image/avif,image/webp,*/*;q=0.8"))
    }

    @Test fun scriptsStylesheetsBeaconsAndFetchesPass() {
        assertFalse(PageResourceRules.skippableUrl("www.gstatic.com", "/og/_/js/k=og.qtm.en_US.x/rt=j/m=q_dnp", "*/*"))
        assertFalse(PageResourceRules.skippableUrl("www.gstatic.com", "/og/_/ss/k=og.qtm.css", "text/css,*/*;q=0.1"))
        assertFalse(PageResourceRules.skippableUrl("www.google.com", "/gen_204", "*/*"))
        assertFalse(PageResourceRules.skippableUrl("www.google.com", "/search", "*/*"))
        assertFalse(PageResourceRules.skippableUrl("www.google.com", "/", "text/html,application/xhtml+xml"))
        assertFalse(PageResourceRules.skippableUrl("www.google.com", "/complete/search", null))
    }

    @Test fun aDotInADirectoryIsNotAnExtension() {
        assertFalse(PageResourceRules.skippableUrl("www.gstatic.com", "/a.png/script", null))
    }

    @Test fun navNoiseSkipsScriptBundlesButKeepsSearchDocumentAndGooglePings() {
        assertTrue(PageResourceRules.navNoise("www.gstatic.com", "/og/_/js/k=x"))
        // Pings follow the telemetry setting, never this rule.
        assertFalse(PageResourceRules.navNoise("www.google.com", "/gen_204"))
        assertFalse(PageResourceRules.navNoise("play.google.com", "/log"))
        assertFalse(PageResourceRules.navNoise("ogads-pa.clients6.google.com", "/\$rpc/x"))
        assertFalse(PageResourceRules.navNoise("www.google.com", "/maps/_/log"))
        assertTrue(PageResourceRules.navNoise("www.google.com", "/xjs/_/js/k=x"))
        assertTrue(PageResourceRules.navNoise("www.google.com", "/complete/search"))
        assertFalse(PageResourceRules.navNoise("www.google.com", "/search"))
    }

    @Test fun popularPageAndNavSkipAddressesPinsAndAreasButAllowListings() {
        assertFalse(PageResourceRules.popularPageWanted(place()))
        assertFalse(PageResourceRules.popularPageWanted(place(placeType = "SearchResult.TYPE_STREET_ADDRESS", featureId = "0x1:0x2")))
        assertFalse(PageResourceRules.popularPageWanted(place(placeType = "SearchResult.TYPE_LOCALITY", featureId = "0x1:0x2")))
        assertTrue(PageResourceRules.popularPageWanted(place(category = "Cafe")))
        assertTrue(PageResourceRules.popularPageWanted(place(rating = 4.5)))
        assertTrue(PageResourceRules.popularPageWanted(place(placeType = "SearchResult.TYPE_GAS_STATION")))

        val week = PopularTimes(listOf(DayBusyness(1, listOf(HourBusyness(12, 50)))))
        assertFalse(PageResourceRules.navWanted(place(category = "Cafe", popularTimes = week)))
        assertFalse(PageResourceRules.navWanted(place()))
        assertFalse(PageResourceRules.navWanted(place(placeType = "SearchResult.TYPE_STREET_ADDRESS", featureId = "0x1:0x2")))
        assertTrue(PageResourceRules.navWanted(place(category = "Cafe", featureId = "0x1:0x2")))
    }
}
