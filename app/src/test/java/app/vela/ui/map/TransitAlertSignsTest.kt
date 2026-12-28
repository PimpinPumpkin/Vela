package app.vela.ui.map

import app.vela.core.data.transit.StopAlerts
import app.vela.core.data.transit.Transitous
import app.vela.core.model.LatLng
import app.vela.ui.StopAlertsPref
import app.vela.ui.TransitLayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the alert signs are asked for and where a line's sign goes (Davis fixture). */
class TransitAlertSignsTest {
    private val state = MutableStateFlow(MapUiState())
    private val asked = ArrayList<Map<String, LatLng>>()
    private val sign = StopAlerts.OnMap("s|1", "Elm St", false, 38.545, -121.745, emptyList())
    private val signs = TransitAlertSigns(CoroutineScope(Dispatchers.Unconfined), state, settleMs = 0) { _, lines -> asked += lines; listOf(sign) }

    private fun davis(zoom: Double = 14.0) = signs.onViewport(38.540, -121.750, 38.550, -121.740, zoom)

    @After fun reset() {
        TransitLayer.on.value = false
        StopAlertsPref.on.value = true
        TransitAlertsShown.signs.value = emptyList()
    }

    @Test fun onlyWithTheTransitLinesNearEnoughAndNotInADrive() {
        davis()
        TransitLayer.on.value = true
        davis(zoom = 11.9)
        assertTrue(asked.isEmpty())
        davis()
        assertEquals(listOf(sign), TransitAlertsShown.signs.value)
        davis()
        assertEquals("the same box", 1, asked.size)
        state.value = state.value.copy(navigating = true)
        davis()
        assertTrue(TransitAlertsShown.signs.value.isEmpty())
    }

    @Test fun aLinesSignIsHalfwayAlongItsLongestPieceInView() {
        fun line(label: String, vararg p: LatLng) = Transitous.MapLine(p.toList(), listOf("#ff0000"), Transitous.Kind.METRO, listOf(label to "#ff0000"))
        val box = doubleArrayOf(38.5, -121.8, 38.6, -121.7)
        val at = TransitAlertSigns.linesIn(
            listOf(
                line("A", LatLng(38.54, -121.75), LatLng(38.55, -121.75)),
                line("A", LatLng(38.55, -121.75), LatLng(38.59, -121.75)),
                line("B", LatLng(39.0, -121.75), LatLng(39.1, -121.75)),
            ),
            box,
        )
        assertEquals(setOf("A"), at.keys)
        assertEquals(38.57, at.getValue("A").lat, 1e-4)
    }

    @Test fun everyEffectAndCauseHasItsOwnWords() {
        assertEquals(11, (1..11).map { app.vela.ui.place.effectName(it) }.distinct().size)
        assertEquals(10, (3..12).mapNotNull { app.vela.ui.place.causeName(it) }.distinct().size)
        assertEquals(null, app.vela.ui.place.causeName(1))
        assertEquals(app.vela.R.string.stop_alert_cd, app.vela.ui.place.effectName(0))
    }
}
