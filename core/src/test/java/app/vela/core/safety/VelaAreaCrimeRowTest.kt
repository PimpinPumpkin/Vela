package app.vela.core.safety

import app.vela.core.area.AreaClassifier
import app.vela.core.area.AreaNames
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The crime row of a country sheet opened without Google. The hit for Belgium arrives untyped (Photon: "Administrative"), so the plain
 * place sheet kept the finest figure under the pin, the municipality at the country's center ("Walhain · Municipality-wide: Low crime").
 */
class VelaAreaCrimeRowTest {
    private val center = LatLng(50.64, 4.67)
    private val photonBelgium = Place(id = "photon:52411", name = "Belgium", location = center, address = "Belgium", category = "Administrative")

    /** What the repository answers under the pin: a municipality's table row. */
    private fun municipality() = SafetyAssessment(
        center, "x", "src", "2024", "in this municipality", "Walhain", emptyList(), emptyMap(), null, false, false, 0L,
        SafetyTier.NEIGHBOURHOOD, "Walhain", null, emptyMap(), "municipality level", null, null,
    )

    @Test fun `an untyped country keeps the municipality under its pin, which is the bug`() {
        val kind = AreaClassifier.classify(photonBelgium)
        val a = SafetyArea.apply(municipality(), kind, center, "Belgium", "BE")
        assertEquals("Walhain", a!!.areaName)
        assertNull(a.wholeScope)
    }

    @Test fun `a country typed from its name shows the country figure, never the municipality`() {
        val typed = photonBelgium.copy(placeType = AreaNames.typeOf(photonBelgium.name, photonBelgium.address)!!)
        val a = SafetyArea.apply(municipality(), AreaClassifier.classify(typed), center, typed.name, "BE")
        assertNotNull("Belgium has a country figure", a)
        assertEquals(SafetyArea.Scope.COUNTRY, a!!.wholeScope)
        val model = SafetyPageModels.of(a)!!
        assertEquals(FigureScope.COUNTRY, model.scope)
        assertEquals("Belgium", model.area)
        assertEquals(SafetyTier.COUNTRY, model.tier)
        assertNotEquals("Municipality", model.scopeWord)
        assertEquals("Country", model.scopeWord)
    }

    @Test fun `a region with no table of its own gets no crime row`() {
        val state = Place(id = "photon:1", name = "California", location = LatLng(36.78, -119.42), address = "United States", category = "Administrative")
        val typed = state.copy(placeType = AreaNames.typeOf(state.name, state.address)!!)
        assertNull(SafetyArea.apply(municipality(), AreaClassifier.classify(typed), typed.location, typed.name, "US"))
    }
}
