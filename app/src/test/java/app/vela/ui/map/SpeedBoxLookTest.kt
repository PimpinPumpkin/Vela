package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

/** The speed box's colors follow the two numbers it shows. */
class SpeedBoxLookTest {
    private fun s(speed: Int, limit: Int?, imperial: Boolean) = SpeedBoxLook.state(speed, limit, imperial)

    @Test fun `no limit, no color`() = assertEquals(SpeedBoxLook.State.UNDER, s(90, null, true))

    @Test fun `orange from the limit up`() {
        assertEquals(SpeedBoxLook.State.UNDER, s(24, 25, true))
        assertEquals(SpeedBoxLook.State.AT_LIMIT, s(25, 25, true))
        assertEquals(SpeedBoxLook.State.AT_LIMIT, s(59, 50, false))
    }

    @Test fun `red from five miles or ten kilometers an hour over`() {
        assertEquals(SpeedBoxLook.State.AT_LIMIT, s(29, 25, true))
        assertEquals(SpeedBoxLook.State.OVER, s(30, 25, true))
        assertEquals(SpeedBoxLook.State.OVER, s(60, 50, false))
    }

    @Test fun `the digits stand in the middle of the plate`() {
        for (sp in listOf(18f, 26f)) assertEquals(25.7f, SpeedBoxLook.baselineDp(sp) - 0.357f * sp, 0.01f)
        assertEquals(24f, SpeedBoxLook.ringSp(2, 46f), 0.01f)
        assertEquals(18f, SpeedBoxLook.ringSp(3, 46f), 0.01f)
    }
}
