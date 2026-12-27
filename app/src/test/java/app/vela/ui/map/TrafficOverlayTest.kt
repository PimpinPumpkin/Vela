package app.vela.ui.map

import app.vela.core.config.Calibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficOverlayTest {
    @Test fun `default calibration URL requests 2x HiDPI tiles`() {
        val url = TrafficOverlay.tileUrl(Calibration.DEFAULT_TRAFFIC_TILES, dark = false)
        assertTrue(url.endsWith("!5m2!1e0!5f2"))
        assertTrue(url.contains("!2sRoadmap!"))
        assertFalse(url.contains("!2sRoadmapDark"))
    }

    @Test fun `dark theme switches Google traffic tiles to RoadmapDark`() {
        val url = TrafficOverlay.tileUrl(Calibration.DEFAULT_TRAFFIC_TILES, dark = true)
        assertTrue(url.contains("!2sRoadmapDark!"))
        assertTrue(url.endsWith("!5m2!1e0!5f2"))
    }

    @Test fun `legacy 1x calibration template is upgraded to 2x HiDPI`() {
        val legacy =
            "https://www.google.com/maps/vt/pb=!1m4!1m3!1i{z}!2i{x}!3i{y}!2m9!1e2!2straffic!3i999999" +
                "!4m2!1sincidents!2s1!4m2!1sincidents_text!2s1!3m8!2sen!3sus!5e1105!12m4!1e68!2m2!1sset!2sRoadmap!4e0!5m1!1e0"
        assertEquals(
            Calibration.DEFAULT_TRAFFIC_TILES,
            TrafficOverlay.tileUrl(legacy, dark = false),
        )
        assertTrue(TrafficOverlay.tileUrl(legacy, dark = true).contains("!2sRoadmapDark!"))
    }

    @Test fun `custom non-pb tile URLs pass through unchanged`() {
        val custom = "https://tiles.example.com/traffic/{z}/{x}/{y}.png"
        assertEquals(custom, TrafficOverlay.tileUrl(custom, dark = false))
        assertEquals(custom, TrafficOverlay.tileUrl(custom, dark = true))
    }
}
