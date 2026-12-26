package app.vela.core.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The general-theft relabel of a city row must not move any other kind's index. */
class GeneralTheftWeightTest {
    private fun row(general: Boolean) = WorldCity(
        "Testville", "FR", 48.85, 2.35, 10.0, 2024,
        mapOf(
            SafetyCategory.VIOLENCE to 400.0, SafetyCategory.ROBBERY to 90.0, SafetyCategory.THEFT_PERSON to 1500.0, SafetyCategory.VEHICLE to 700.0,
        ),
        emptyMap(), population = 500_000, generalTheft = general,
    )
    private val peer = CityPeer(
        "FR", "France",
        mapOf(SafetyCategory.VIOLENCE to 300.0, SafetyCategory.ROBBERY to 60.0, SafetyCategory.THEFT_PERSON to 400.0, SafetyCategory.VEHICLE to 500.0),
    )
    private val table = mapOf("FR" to 1.3)

    @Test fun `every non theft kind keeps its index and label when the row is read as general theft`() {
        val off = SafetyClassifier.city(row(false), peer, table)!!
        val on = SafetyClassifier.city(row(true), peer, table)!!
        for (k in listOf("violence", "robbery", "vehicle")) {
            val a = off.categories.first { it.key == k }
            val b = on.categories.first { it.key == k }
            assertEquals(k, a.index, b.index, 1e-12)
            assertEquals(k, a.label, b.label)
        }
        assertTrue(on.categories.any { it.key == "theft" })
        assertEquals(off.index, on.index, 1e-12)
    }
}
