package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreetViewSheetTest {
    @Test fun `a capture's age is whole years from a year on, else months`() {
        assertEquals(true to 2, captureAge(2024, 5, 2026, 12))
        assertEquals(false to 7, captureAge(2026, 5, 2026, 12))
        assertEquals(true to 1, captureAge(2025, 12, 2026, 12))
        assertNull(captureAge(2026, 12, 2026, 12))
        assertNull(captureAge(null, 3, 2026, 12))
    }

    @Test fun `the angle top to bottom stays as the pane changes size`() {
        for (aspect in listOf(0.46f, 0.92f, 2.1f)) assertEquals(SV_FOV_DEG.toDouble(), topToBottomDeg(acrossDeg(SV_FOV_DEG, aspect), aspect), 0.01)
    }

    @Test fun `share sends Google's link to the panorama`() {
        assertEquals("https://www.google.com/maps/@?api=1&map_action=pano&pano=abc&viewpoint=38.5,-121.7", streetViewShareLink("abc", 38.5, -121.7))
    }

    @Test fun `another provider's picture shares coordinates, not a Google link`() {
        assertEquals("geo:38.5,-121.7?q=38.5,-121.7", streetViewShareLink("bing:123", 38.5, -121.7))
        assertEquals(
            "geo:38.6,-121.8?q=38.6,-121.8%28Some%20Cafe%29",
            streetViewShareLink("bing:123", 38.5, -121.7, "Some Cafe", app.vela.core.model.LatLng(38.6, -121.8)),
        )
    }
}
