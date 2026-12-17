package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pill and the layer's figures belong to the view they were computed for: moving to another city never leaves the old place's name on screen. */
class SafetyLayerAnswerTest {
    // Fixture views: Davis, Hyde Park (London) and a third view (Sacramento).
    private val davis = SafetyLayerLogic.roundBox(38.52, -121.78, 38.58, -121.70)
    private val london = SafetyLayerLogic.roundBox(51.49, -0.18, 51.53, -0.12)
    private val sacramento = SafetyLayerLogic.roundBox(38.55, -121.52, 38.60, -121.45)

    @Test fun `view A answered then the map moves to another city drops A's answer at once`() {
        assertTrue(SafetyLayerLogic.answerLeft(davis, london))
        assertTrue(SafetyLayerLogic.answerLeft(davis, sacramento))
    }

    @Test fun `a small pan inside the answered view keeps the answer`() {
        val nudged = SafetyLayerLogic.roundBox(38.525, -121.775, 38.585, -121.705)
        assertFalse(SafetyLayerLogic.answerLeft(davis, nudged))
        assertFalse(SafetyLayerLogic.answerLeft(null, london))
    }

    @Test fun `B's late reply after the map moved on to C is dropped`() {
        val keyB = SafetyLayerLogic.cacheKey(london)
        assertTrue(SafetyLayerLogic.replyCurrent(keyB, london))
        assertFalse(SafetyLayerLogic.replyCurrent(keyB, sacramento))
        assertFalse(SafetyLayerLogic.replyCurrent(keyB, null))
    }

    @Test fun `returning to A reuses A's cache key and keeps the answer there`() {
        val back = SafetyLayerLogic.roundBox(38.52, -121.78, 38.58, -121.70)
        assertEquals(SafetyLayerLogic.cacheKey(davis), SafetyLayerLogic.cacheKey(back))
        assertFalse(SafetyLayerLogic.answerLeft(davis, back))
    }
}
