package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkViewTest {
    @Test fun theDotStandsAtOneHeightAndClearsAHighBar() {
        val h = 1604.0
        assertEquals(WalkView.DOT_Y, (1 + WalkView.pad(0.0, h, false)) / 2, 1e-9) // no bar measured yet
        assertEquals(WalkView.DOT_Y, (1 + WalkView.pad(1410.0, h, false)) / 2, 1e-9)
        assertEquals(1000.0 / h - 0.05, (1 + WalkView.pad(1000.0, h, false)) / 2, 1e-9)
        assertTrue(WalkView.pad(1410.0, h, true) < 0.1) // north up: near the middle
    }

    @Test fun aJogOfTheSidewalkTurnsTheMapAFewDegreesOnly() {
        val m = 1 / 111_320.0
        val k = Math.cos(Math.toRadians(38.55))
        // 10 m behind to 20 m ahead on a street due north whose sidewalk steps 4 m to the east at a crossing.
        val deg = WalkView.look(LatLng(38.55, -121.74), LatLng(38.55 + 30 * m, -121.74 + 4 * m / k), 0.0)
        assertEquals(7.6, deg, 0.1)
        assertEquals(270.0, WalkView.look(LatLng(38.55, -121.74), LatLng(38.55, -121.75), 0.0), 1e-6)
        assertEquals(33.0, WalkView.look(LatLng(38.55, -121.74), LatLng(38.55, -121.74), 33.0), 0.0) // the route's end
    }

    @Test fun theDiscBreathesOutAndBack() {
        assertEquals(WalkView.DISC_R_DP, WalkView.discDp(0f), 1e-3f)
        assertEquals(WalkView.DISC_R_DP, WalkView.discDp(1f), 1e-3f)
        assertTrue(WalkView.discDp(0.5f) > WalkView.DISC_R_DP + 4f)
    }
}
