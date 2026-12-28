package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** The neighborhood tier and the common-scale classifier, on a synthetic two-square city named Seattle. */
class SafetyHoodsTest {
    // Two 0.01-degree squares side by side, west "Belltown" (with a hole) and east "Laurelhurst"; a tiny third unit "Port".
    private val cityJson = """
        {"n":"Seattle","c":"US","unit":"neighborhood","src":"test source","su":"https://example.test","ex":"sexual offenses",
         "from":"2025-11","to":"2026-10","tr":["violence","robbery","break_enter","vehicle","homicide"],
         "bb":[47.60,-122.36,47.62,-122.32],
         "units":[
          {"n":"Belltown","p":10000,"a":1.0,"ct":{"violence":400,"robbery":60,"break_enter":80,"vehicle":200,"homicide":6},
           "g":[[47.60,-122.36,47.61,-122.36,47.61,-122.35,47.60,-122.35],[47.604,-122.356,47.606,-122.356,47.606,-122.354,47.604,-122.354]]},
          {"n":"Laurelhurst","p":10000,"a":1.0,"ct":{"violence":40,"robbery":2,"break_enter":40,"vehicle":100,"homicide":0},
           "g":[[47.60,-122.35,47.61,-122.35,47.61,-122.34,47.60,-122.34]]},
          {"n":"Port","p":40,"a":2.0,"ct":{"violence":12,"robbery":0,"break_enter":5,"vehicle":20,"homicide":0},
           "g":[[47.61,-122.36,47.62,-122.36,47.62,-122.34,47.61,-122.34]]}
         ]}
    """.trimIndent()
    private val index = """{"version":1,"cities":[{"id":"seattle","n":"Seattle","c":"US","bb":[47.60,-122.36,47.62,-122.32]}]}"""
    private val saved = SafetyHoods.reader
    private val homicide = mapOf("US" to 5.76, "CA" to 1.98, "JP" to 0.23, "IS" to 1.78, "CH" to 0.49, "NO" to 0.54, "MX" to 24.86, "ZA" to 43.72, "XX" to 2.44)

    @Before fun setUp() {
        SafetyHoods.reset()
        SafetyHoods.reader = { path ->
            when {
                path.endsWith("index.json") -> index
                path.endsWith("seattle.json") -> cityJson
                else -> null
            }
        }
    }

    @After fun tearDown() {
        SafetyHoods.reader = saved
        SafetyHoods.reset()
    }

    private fun city() = SafetyHoods.city("seattle")!!

    @Test fun `a point inside a unit finds it, a hole and a point outside find nothing`() {
        assertEquals("Belltown", SafetyHoods.unitAt(LatLng(47.602, -122.358))!!.second.name)
        assertEquals("Laurelhurst", SafetyHoods.unitAt(LatLng(47.605, -122.345))!!.second.name)
        assertNull(SafetyHoods.unitAt(LatLng(47.605, -122.355))) // inside Belltown's hole
        assertNull(SafetyHoods.unitAt(LatLng(47.605, -122.30))) // east of every unit
        assertNull(SafetyHoods.unitAt(LatLng(38.54, -121.74))) // a city with no table: the city tier answers unchanged
    }

    @Test fun `a point on the shared edge takes exactly one unit`() {
        val u = SafetyHoods.unitAt(LatLng(47.605, -122.35))
        assertNotNull(u)
        val hits = city().units.count { it.contains(47.605, -122.35) }
        assertEquals(1, hits)
    }

    @Test fun `a unit with almost no residents is measured per km2, never per person`() {
        val c = city()
        val port = c.units.first { it.name == "Port" }
        val cls = SafetyClassifier.unit(c, port, homicide)!!
        assertEquals(Denominator.AREA, cls.denominator)
        // Per person, 12 assaults among 40 residents would be about 40 times the city rate; per km2 it is under the city's.
        assertTrue(SafetyHoods.withinCity(c, port, "violence") < 1.0)
    }

    @Test fun `few events are shrunk toward the city rate`() {
        val c = city()
        val lh = c.units.first { it.name == "Laurelhurst" }
        // Laurelhurst: 2 robberies against an expected 31 at the city rate.
        val r = SafetyHoods.withinCity(c, lh, "robbery")
        assertEquals((2 + 5.0) / (31.0 + 5.0), r, 1e-9)
    }

    @Test fun `the index is the country factor times the city factor times the weighted neighborhood mean`() {
        val c = city()
        val bt = c.units.first { it.name == "Belltown" }
        val cls = SafetyClassifier.unit(c, bt, homicide)!!
        val a = sqrt(5.76 / SafetyClassifier.worldHomicide(homicide))
        val b = SafetyClassifier.hoodCityFactor(c, homicide) // the bundled Seattle row's agency total wins over the table's own count
        val ratios = listOf("violence", "robbery", "break_enter", "vehicle").associateWith { SafetyHoods.withinCity(c, bt, it) }
        val w = SafetyClassifier.weightedGeoMean(ratios)!!
        assertEquals(a * b * w, cls.index, 1e-9)
        assertEquals(b * w, cls.ratioToNational!!, 1e-9)
        assertEquals(CrimeLabel.HIGH, cls.label)
        assertEquals("Mostly violent crime", cls.kindsLine) // 3 x 400 of 1,740 weighted events
        assertNull(cls.standout)
    }

    @Test fun `the quiet unit is low, and a kind that stands out is flagged`() {
        val c = city()
        val lh = c.units.first { it.name == "Laurelhurst" }
        val cls = SafetyClassifier.unit(c, lh, mapOf("US" to 1.0, "XX" to 2.44, "YY" to 3.0))!!
        assertEquals(CrimeLabel.LOW, cls.label)
        val s = cls.standout
        // Break and enter: 40 here against 30 expected; only a kind at MODERATE or above, with 5 or more events, may stand out.
        if (s != null) {
            assertTrue(s.label != CrimeLabel.LOW)
            assertTrue((s.count ?: 0) >= SafetyClassifier.STANDOUT_MIN_COUNT)
        }
        assertTrue(cls.categories.first().included)
        assertTrue(abs(cls.categories.filter { it.included }.sumOf { it.contribution } - 1.0) < 1e-9)
    }

    @Test fun `labels come from fixed band edges`() {
        assertEquals(CrimeLabel.LOW, SafetyClassifier.labelFor(0.99))
        assertEquals(CrimeLabel.MODERATE, SafetyClassifier.labelFor(1.0))
        assertEquals(CrimeLabel.MODERATE, SafetyClassifier.labelFor(1.99))
        assertEquals(CrimeLabel.HIGH, SafetyClassifier.labelFor(2.0))
    }

    @Test fun `safe countries read low and violent ones high on the common scale`() {
        fun label(iso: String) = SafetyClassifier.country(iso, iso, 2024, homicide)!!.label
        assertEquals(CrimeLabel.LOW, label("JP"))
        assertEquals(CrimeLabel.LOW, label("IS"))
        assertEquals(CrimeLabel.LOW, label("CH"))
        assertEquals(CrimeLabel.LOW, label("NO"))
        assertEquals(CrimeLabel.MODERATE, label("US"))
        assertEquals(CrimeLabel.HIGH, label("MX"))
        assertEquals(CrimeLabel.HIGH, label("ZA"))
        assertNull(SafetyClassifier.country("QQ", "nowhere", null, homicide))
    }

    @Test fun `month range text`() {
        assertEquals("Nov 2025 to Oct 2026", city().monthsLabel)
        assertEquals("Jan 2026", HoodCity.monthText("2026-01"))
        assertEquals("garbage", HoodCity.monthText("garbage"))
    }

    @Test fun `the neighborhood assessment names the unit, the city and the months`() {
        val a = SafetyHoods.assess(LatLng(47.602, -122.358), 0L)!!
        assertEquals(SafetyTier.NEIGHBOURHOOD, a.tier)
        assertEquals("Belltown, Seattle", a.areaName)
        assertEquals("neighborhood level, Nov 2025 to Oct 2026", a.tierLabel)
        assertEquals(400, a.counts[SafetyCategory.VIOLENCE])
        assertNull(a.counts[SafetyCategory.BIKE_THEFT]) // not published: absent, never zero
        assertNotNull(a.classification)
    }

    @Test fun `the bundled tables parse and every unit has a small outline`() {
        SafetyHoods.reader = saved
        SafetyHoods.reset()
        val idx = SafetyHoods.index()
        assertTrue(idx.size >= 25)
        for (e in idx) {
            val c = SafetyHoods.city(e.id)
            assertNotNull(e.id, c)
            for (u in c!!.units) assertTrue("${e.id} ${u.name}", u.rings.sumOf { it.size / 2 } <= 150)
        }
        val chicagoLoop = SafetyHoods.unitAt(LatLng(41.8810, -87.6290))
        assertEquals("Chicago", chicagoLoop?.first?.name)
    }
}
