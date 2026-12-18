package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.safety.CrimeLabel
import app.vela.core.safety.SafetyOverview
import app.vela.core.safety.SafetyUsLocal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-crimeus-1201: the US close-view fallback as the chip row and the tint see it. */
class SafetyLayerUsLocalTest {
    private val davis = LatLng(38.5449, -121.7405)

    @Test fun `violence and theft chips work and car break-ins stays disabled`() {
        val present = SafetyUsLocal.at(davis)!!.chipCategories
        assertTrue(SafetyLayerLogic.chipEnabled(SafetyChip.ALL, present))
        assertTrue(SafetyLayerLogic.chipEnabled(SafetyChip.VIOLENCE, present))
        assertTrue(SafetyLayerLogic.chipEnabled(SafetyChip.THEFT, present))
        assertFalse(SafetyLayerLogic.chipEnabled(SafetyChip.CAR_BREAK_INS, present))
        assertEquals(SafetyChip.ALL, SafetyLayerLogic.effectiveChip(SafetyChip.CAR_BREAK_INS, present))
    }

    @Test fun `each chip shows the label of its own kinds`() {
        val item = SafetyUsLocal.at(davis)!!.item
        assertEquals(item.label, SafetyOverview.labelUnder(item, null))
        val cats = SafetyLayerLogic.categoriesFor(SafetyChip.VIOLENCE)
        assertNotNull(SafetyOverview.labelUnder(item, cats))
        assertNotNull(SafetyOverview.labelUnder(item, SafetyLayerLogic.categoriesFor(SafetyChip.THEFT)))
    }

    @Test fun `the close-view tint is lighter than the overview tint at every level and grows with the level`() {
        for (l in listOf(CrimeLabel.LOW, CrimeLabel.MODERATE, CrimeLabel.HIGH)) {
            assertTrue(SafetyLayerLogic.localOpacity(l) < SafetyLayerLogic.overviewOpacity(l))
        }
        assertTrue(SafetyLayerLogic.localOpacity(CrimeLabel.LOW) < SafetyLayerLogic.localOpacity(CrimeLabel.MODERATE))
        assertTrue(SafetyLayerLogic.localOpacity(CrimeLabel.MODERATE) < SafetyLayerLogic.localOpacity(CrimeLabel.HIGH))
        assertTrue(SafetyLayerLogic.localOpacity(CrimeLabel.HIGH) <= 0.3)
    }
}
