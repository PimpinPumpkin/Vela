package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-applyforgotten-1130 item 1: the first matching box wins, so a city box must come before the country box around it. */
class SafetyProfileOrderTest {
    @Test fun `zurich and basel resolve to their own profiles`() {
        assertEquals("ch-zurich", SafetyProfiles.at(LatLng(47.3769, 8.5417))?.id)
        assertEquals("ch-basel", SafetyProfiles.at(LatLng(47.5596, 7.5886))?.id)
    }

    @Test fun `lyon still resolves to france`() {
        assertEquals("france", SafetyProfiles.at(LatLng(45.7640, 4.8357))?.id)
    }

    // Duplicate fallback profiles (same box, same city, other source) are deliberate and reached by id.
    private val sameBoxFallbacks = setOf("cm-los-angeles", "cm-nashville")

    @Test fun `no profile box is fully hidden by an earlier one`() {
        val all = SafetyProfiles.all
        val hidden = mutableListOf<String>()
        for (j in all.indices) {
            if (all[j].id in sameBoxFallbacks) continue
            for (i in 0 until j) {
                val covered = all[j].boxes.all { x ->
                    all[i].boxes.any { y -> x.south >= y.south && x.north <= y.north && x.west >= y.west && x.east <= y.east }
                }
                if (covered) hidden += "${all[j].id} hidden by ${all[i].id}"
            }
        }
        assertTrue(hidden.toString(), hidden.isEmpty())
    }

    @Test fun `san diego and tijuana split at the 32 55 border`() {
        assertEquals("mx-tijuana", SafetyProfiles.at(LatLng(32.54, -117.03))?.id)
        assertEquals("cm-san-diego", SafetyProfiles.at(LatLng(32.56, -117.03))?.id)
    }
}
