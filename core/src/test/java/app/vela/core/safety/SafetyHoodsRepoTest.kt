package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The neighborhood tier inside the repository, the country test and the common scale, on the bundled tables. */
class SafetyHoodsRepoTest {
    private val today = LocalDate.of(2026, 11, 30)

    private fun repo(http: FakeHttp) = SafetyRepository(
        SafetySources.default(SafetyFetcher(http)), world = SafetyWorldSource(null), today = { today },
    )

    @Test fun `a failed street-level lookup falls to the neighborhood tier, never a calm answer of its own`() = runBlocking {
        val r = repo(FakeHttp { null })
        val a = r.assess(LatLng(43.6426, -79.3871))!! // Toronto waterfront: the TPS point layer refuses
        assertEquals(SafetyTier.NEIGHBOURHOOD, a.tier)
        assertEquals("Toronto", a.cityName)
        assertNotNull(a.classification)
        assertTrue(a.classification!!.label != CrimeLabel.NONE)
    }

    @Test fun `a municipality-wide source gives way to the neighborhood table`() = runBlocking {
        val http = FakeHttp { null }
        val r = repo(http)
        val a = r.assess(LatLng(33.7490, -84.3880))!! // Atlanta: the FBI agency source answers one figure for the city
        assertEquals(SafetyTier.NEIGHBOURHOOD, a.tier)
        assertEquals("hood-atlanta", a.sourceId)
    }

    @Test fun `every tier carries the same classification for one place`() = runBlocking {
        val p = LatLng(41.8810, -87.6290) // Chicago Loop
        val viaRepo = repo(FakeHttp { null }).assess(p)!!.classification!!
        val direct = SafetyClassifier.at(p)!!
        assertEquals(direct.label, viaRepo.label)
        assertEquals(direct.areaName, viaRepo.areaName)
        assertEquals(SafetyTier.NEIGHBOURHOOD, direct.tier)
    }

    @Test fun `a source that fails is not asked again by any cell for 30 minutes`() = runBlocking {
        var now = 1_000_000_000L
        val http = FakeHttp { null }
        val r = SafetyRepository(
            SafetySources.default(SafetyFetcher(http)), world = SafetyWorldSource(null), today = { today }, clock = { now },
        )
        assertNotNull(r.assess(LatLng(41.8810, -87.6290))) // Chicago Loop: the CPD source refuses, the neighborhood tier answers
        val spent = http.urls.size
        assertTrue(spent > 0)
        assertNotNull(r.assess(LatLng(41.9500, -87.7000))) // another Chicago cell, same source
        assertEquals(null, r.layerData(41.87, -87.64, 41.89, -87.62)) // the map layer waits too
        assertEquals(spent, http.urls.size)
        now += SafetyRepository.SOURCE_WAIT_MS + 1
        r.assess(LatLng(41.9000, -87.6500))
        assertTrue(http.urls.size > spent)
    }

    /**
     * A city row and the same city's neighborhood table must anchor the city alike, or a place changes label when the
     * other tier answers. Factor 1.25 on the square-rooted city factor is about 1.56 on the underlying homicide ratio:
     * wider than the year-to-year swing of a big city's homicide count, narrower than a wrong national base (the bug
     * this guards against put rows 1.5 to 2 times above their own tables).
     */
    @Test fun `a city row and its own neighborhood table agree`() {
        var compared = 0
        for (e in SafetyHoods.index()) {
            val hc = SafetyHoods.city(e.id) ?: continue
            val row = SafetyWorld.cities.firstOrNull { !it.borough && it.iso2 == hc.iso2 && it.name.equals(hc.name, ignoreCase = true) } ?: continue
            val viaRow = SafetyClassifier.city(row, SafetyWorld.peers[row.iso2])?.index ?: continue
            val a = SafetyClassifier.countryFactor(hc.iso2) ?: continue
            val viaHoods = a * SafetyClassifier.hoodCityFactor(hc)
            val ratio = maxOf(viaRow, viaHoods) / minOf(viaRow, viaHoods)
            assertTrue("${e.id}: row $viaRow vs table $viaHoods", ratio <= 1.25)
            compared++
        }
        assertTrue(compared >= 20)
    }

    @Test fun `a unit whose jobs dwarf its residents is measured per daytime person`() {
        val p = LatLng(41.8810, -87.6290) // Chicago Loop: far more jobs than residents
        val (hc, u) = SafetyHoods.unitAt(p)!!
        assertTrue((u.jobs ?: 0) >= SafetyClassifier.JOBS_RATIO * u.residents)
        assertEquals(Denominator.DAYTIME, hc.denominatorOf(u))
        assertEquals(Denominator.DAYTIME, SafetyClassifier.at(p)!!.denominator)
    }

    @Test fun `a Swiss city reads as Switzerland and French border cities stay French`() {
        assertEquals("CH", SafetyWorld.countryIsoAt(LatLng(46.2109, 6.1546))) // Geneva lakefront
        assertEquals("CH", SafetyWorld.countryIsoAt(LatLng(47.3769, 8.5417))) // Zurich
        assertEquals("CH", SafetyWorld.countryIsoAt(LatLng(47.5596, 7.5886))) // Basel
        assertEquals("FR", SafetyWorld.countryIsoAt(LatLng(48.5734, 7.7521))) // Strasbourg
        assertEquals("FR", SafetyWorld.countryIsoAt(LatLng(50.6292, 3.0573))) // Lille
        assertEquals("BE", SafetyWorld.countryIsoAt(LatLng(50.8503, 4.3517))) // Brussels
        assertEquals("AT", SafetyWorld.countryIsoAt(LatLng(48.2082, 16.3738))) // Vienna
        assertEquals("US", SafetyWorld.countryIsoAt(LatLng(38.5449, -121.7405))) // Davis: outside Europe, boxes as before
    }

    @Test fun `safe countries never read high from their own police counting rules`() {
        for (iso in listOf("NO", "CH", "IS", "JP")) {
            assertEquals(iso, CrimeLabel.LOW, SafetyClassifier.country(iso, iso, null)!!.label)
        }
        // A fjord village in Norway gets the country's label, not "very high" violent crime.
        val c = SafetyClassifier.at(LatLng(61.2275, 7.0960))!!
        assertEquals(CrimeLabel.LOW, c.label)
        val ge = SafetyClassifier.at(LatLng(46.2109, 6.1546))!!
        assertEquals("Switzerland", ge.areaName)
        assertEquals(CrimeLabel.LOW, ge.label)
        assertEquals(CrimeLabel.HIGH, SafetyClassifier.country("MX", "Mexico", null)!!.label)
    }
}
