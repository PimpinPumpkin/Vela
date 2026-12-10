package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class PuckMeshStepTest {
    @Test
    fun aStraightsWobbleDrawsTheSameModel() {
        // A following camera on a straight: the heading relative to it moves by hundredths.
        val drawn = (0 until 20).map { PuckMesh.step(37.51f + it * 0.004f) }.toSet()
        assertEquals(setOf(37.5f), drawn)
    }

    @Test
    fun aTurnStillTurnsItInQuarterDegrees() {
        assertEquals(37.75f, PuckMesh.step(37.7f), 0f)
        assertEquals(38.0f, PuckMesh.step(37.9f), 0f)
        assertEquals(0.25f, PuckMesh.STEP_DEG, 0f)
    }
}
