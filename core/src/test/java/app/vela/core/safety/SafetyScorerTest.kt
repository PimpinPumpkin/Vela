package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class OffenceMapperTest {
    private fun cat(t: String) = OffenceMapper.map(t)?.category

    @Test fun `police and open data labels land in the traveller categories`() {
        assertEquals(SafetyCategory.THEFT_PERSON, cat("Theft from the person"))
        assertEquals(SafetyCategory.THEFT_PERSON, cat("GRAND LARCENY LARCENY,GRAND FROM PERSON,PURS SNATCH"))
        assertEquals(SafetyCategory.THEFT_PERSON, cat("theft-pick-pocket larceny"))
        assertEquals(SafetyCategory.VEHICLE, cat("Vehicle crime"))
        assertEquals(SafetyCategory.VEHICLE, cat("theft-from-motor-vehicle"))
        assertEquals(SafetyCategory.VEHICLE, cat("MOTOR VEHICLE THEFT"))
        assertEquals(SafetyCategory.VEHICLE, cat("Larceny - From Vehicle"))
        assertEquals(SafetyCategory.VEHICLE, cat("Vol de véhicule à moteur"))
        assertEquals(SafetyCategory.ROBBERY, cat("ROBBERY OPEN AREA"))
        assertEquals(SafetyCategory.ROBBERY, cat("Vol qualifié"))
        assertEquals(SafetyCategory.VIOLENCE, cat("Violence and sexual offences"))
        assertEquals(SafetyCategory.VIOLENCE, cat("BATTERY SIMPLE"))
        assertEquals(SafetyCategory.VIOLENCE, cat("Assault With Weapon"))
        assertEquals(SafetyCategory.BIKE_THEFT, cat("Bicycle theft"))
        assertEquals(SafetyCategory.BIKE_THEFT, cat("LARCENY,PETIT OF BICYCLE"))
        assertEquals(SafetyCategory.WEAPONS, cat("Possession of weapons"))
        assertEquals(SafetyCategory.WEAPONS, cat("WEAPONS VIOLATION"))
    }

    @Test fun `order keeps person theft out of vehicle crime and weapon assaults in violence`() {
        assertEquals(SafetyCategory.THEFT_PERSON, cat("larceny from person in vehicle"))
        val a = OffenceMapper.map("Assault With Weapon")!!
        assertEquals(SafetyCategory.VIOLENCE, a.category)
        assertTrue(a.weapon)
        assertFalse(OffenceMapper.map("simple assault")!!.weapon)
    }

    @Test fun `other offences and non-violent groups map to nothing`() {
        assertNull(cat("Burglary"))
        assertNull(cat("Anti-social behaviour"))
        assertNull(cat("Shoplifting"))
        assertNull(cat("Non-Violent Fraud"))
        assertNull(cat("   "))
    }
}

class SafetyScorerTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val req = SafetyRequest(davis, window)
    private val plain = CityBaseline("Testville", emptyMap())

    private fun day(offset: Long) = window.end.toEpochDay() - offset

    private fun records(cat: SafetyCategory, n: Int, dLat: Double = 0.0, dayOffset: Long = 30, hour: Int? = null, weapon: Boolean = false) =
        (0 until n).map { CrimeRecord(davis.lat + dLat, davis.lng, cat, day(dayOffset), hour, weapon) }

    private fun data(list: List<CrimeRecord>, prior: Boolean = false) = PointData("test", list, "Dec 2025 to Nov 2026", priorYearCovered = prior)

    private fun score(list: List<CrimeRecord>, b: CityBaseline = plain, e: Exposure? = null, prior: Boolean = false) =
        SafetyScorer.scorePoints(data(list, prior), req, b, e, "test source", 1L)

    private fun expectedAt(c: SafetyCategory) = SafetyModel.expected(c, 1.0, null, 12)

    /** The fewest reports that reach [ratio] times the typical in the category, at the given scale and exposure. */
    private fun need(c: SafetyCategory, ratio: Double, scale: Double = 1.0, e: Exposure? = null): Int =
        Math.ceil(ratio * (SafetyModel.expected(c, scale, e?.units, 12) + SafetyModel.SMOOTH) - SafetyModel.SMOOTH).toInt()

    private fun level(c: SafetyCategory, n: Int) = SafetyScorer.levelFor(n, expectedAt(c), c).first

    @Test fun `levels switch at 2x 3x and 5x of the typical`() {
        val c = SafetyCategory.VIOLENCE
        val e = expectedAt(c)
        fun nFor(ratio: Double) = Math.ceil(ratio * (e + SafetyModel.SMOOTH) - SafetyModel.SMOOTH).toInt()
        assertEquals(SafetyLevel.NONE, level(c, nFor(2.0) - 1))
        assertEquals(SafetyLevel.HIGHER, level(c, nFor(2.0)))
        assertEquals(SafetyLevel.HIGHER, level(c, nFor(3.0) - 1))
        assertEquals(SafetyLevel.HIGH, level(c, nFor(3.0)))
        assertEquals(SafetyLevel.HIGH, level(c, nFor(5.0) - 1))
        assertEquals(SafetyLevel.VERY_HIGH, level(c, nFor(5.0)))
    }

    @Test fun `a ratio above 2x without the minimum count raises nothing`() {
        // Weapons expect under 1 report; 4 reports are 2.3x but below the 5-report floor.
        val tiny = CityBaseline("Testville", mapOf(SafetyCategory.WEAPONS to 0.1))
        val a = score(records(SafetyCategory.WEAPONS, 4), tiny)
        assertTrue(a.notices.isEmpty())
        val b = score(records(SafetyCategory.WEAPONS, 5), tiny)
        assertEquals(SafetyLevel.HIGHER, b.notices.single().level)
    }

    @Test fun `exposure lowers the ratio where many people are around and raises it where few are`() {
        val c = SafetyCategory.VIOLENCE
        val list = records(c, need(c, 2.4))
        assertEquals(SafetyLevel.HIGHER, score(list).notices.single().level)
        val busy = Exposure(buildings = 3000, pois = 600, stops = 20)
        assertTrue("busy place: ${score(list, e = busy).notices}", score(list, e = busy).notices.isEmpty())
        val quiet = records(c, need(c, 1.5))
        assertTrue(score(quiet).notices.isEmpty())
        val sparse = Exposure(buildings = 60, pois = 5, stops = 0)
        assertTrue(score(quiet, e = sparse).notices.single().level >= SafetyLevel.HIGHER)
        assertTrue(score(quiet, e = sparse).exposureAdjusted)
        assertFalse(score(quiet).exposureAdjusted)
    }

    @Test fun `exposure units follow the building poi and stop weights`() {
        assertEquals(500.0, Exposure(500, 0, 0).units, 1e-9)
        assertEquals(3.0, Exposure(0, 1, 0).units, 1e-9)
        assertEquals(40.0, Exposure(0, 0, 1).units, 1e-9)
    }

    @Test fun `only offences within 300 m and inside the year count`() {
        val inside = records(SafetyCategory.VIOLENCE, 100)
        val far = records(SafetyCategory.VIOLENCE, 500, dLat = 0.004) // about 440 m north
        val old = records(SafetyCategory.VIOLENCE, 500, dayOffset = 400)
        val a = score(inside + far + old)
        assertEquals(100, a.counts.getValue(SafetyCategory.VIOLENCE))
    }

    @Test fun `a city that records fewer offences per resident gets a smaller expectation`() {
        val low = CityBaseline.fromTotals("Lowtown", mapOf(SafetyCategory.VIOLENCE to 2_858), 880_000) // a tenth of London's per-resident rate
        assertEquals(0.1, low.scaleFor(SafetyCategory.VIOLENCE), 0.01)
        assertEquals(1.0, low.scaleFor(SafetyCategory.ROBBERY), 1e-9)
        val list = records(SafetyCategory.VIOLENCE, need(SafetyCategory.VIOLENCE, 5.5, 0.1))
        assertEquals(SafetyLevel.VERY_HIGH, score(list, low).notices.single().level)
        assertTrue(score(list, plain).notices.isEmpty())
    }

    @Test fun `notices sort strongest first and carry plain direct text with raw counts`() {
        val nV = need(SafetyCategory.VIOLENCE, 2.5)
        val list = records(SafetyCategory.ROBBERY, 40, weapon = true) + records(SafetyCategory.VIOLENCE, nV)
        val a = score(list)
        assertEquals(SafetyCategory.ROBBERY, a.notices.first().category)
        assertEquals(SafetyLevel.VERY_HIGH, a.topLevel)
        val n = a.notices.first { it.category == SafetyCategory.VIOLENCE }
        assertEquals("Violent crime is higher than usual here", n.headline)
        assertTrue(n.text, n.text.startsWith("Violent crime is higher than usual here: $nV violent crimes reported within 300 m in the last 12 months, "))
        assertTrue(n.text, n.text.endsWith("x the typical level for Testville."))
        val r = a.notices.first { it.category == SafetyCategory.ROBBERY }
        assertTrue(r.text, r.text.contains("40 of them involved a weapon."))
        assertEquals(40, r.weaponCount)
    }

    @Test fun `trend compares with the year before only when it was covered and big enough`() {
        val cur = records(SafetyCategory.VIOLENCE, 120)
        val prior = records(SafetyCategory.VIOLENCE, 96, dayOffset = 400)
        val up = score(cur + prior, prior = true).notices.single()
        assertEquals(25, up.trendPct)
        assertTrue(up.text, up.text.endsWith("Up 25% on the year before."))
        assertNull(score(cur + prior, prior = false).notices.single().trendPct)
        val few = records(SafetyCategory.VIOLENCE, 4, dayOffset = 400)
        assertNull(score(cur + few, prior = true).notices.single().trendPct)
        val same = records(SafetyCategory.VIOLENCE, 118, dayOffset = 400)
        assertTrue(score(cur + same, prior = true).notices.single().text.endsWith("About the same as the year before."))
    }

    @Test fun `busiest hours name the densest three hour stretch and stay quiet on flat data`() {
        val night = (0 until 60).map { CrimeRecord(davis.lat, davis.lng, SafetyCategory.VIOLENCE, day(5), 22 + it % 3 - if (it % 3 == 2) 24 else 0, false) }
        val b = SafetyScorer.busiestHours(night.mapNotNull { it.hour })!!
        assertEquals(22, b.startHour)
        assertEquals("10 pm to 1 am", b.label)
        val flat = (0 until 240).map { it % 24 }
        assertNull(SafetyScorer.busiestHours(flat))
        assertNull(SafetyScorer.busiestHours(listOf(3, 3, 3)))
    }

    @Test fun `ratio text rounds and caps`() {
        assertEquals("3.6", SafetyScorer.ratioText(3.64))
        assertEquals("4", SafetyScorer.ratioText(4.02))
        assertEquals("14", SafetyScorer.ratioText(13.7))
        assertEquals("over 50", SafetyScorer.ratioText(224.0))
    }

    @Test fun `area data scores a neighbourhood against the reference rate`() {
        val area = AreaData(
            "area-test", "Northgate", AreaUnit.NEIGHBOURHOOD, mapOf(SafetyCategory.ROBBERY to 40, SafetyCategory.VIOLENCE to 20),
            residents = 10_000, referencePer1000 = mapOf(SafetyCategory.ROBBERY to 0.5, SafetyCategory.VIOLENCE to 5.0),
            referenceName = "the national rate", period = "2025",
        )
        val a = SafetyScorer.scoreArea(area, davis, "test", 1L)
        val n = a.notices.single()
        assertEquals(SafetyCategory.ROBBERY, n.category)
        assertEquals(SafetyLevel.VERY_HIGH, n.level)
        assertTrue(n.text, n.text.contains("in the neighbourhood of Northgate"))
        assertTrue(n.text, n.text.contains("x the national rate."))
        assertEquals(20, a.counts[SafetyCategory.VIOLENCE])
    }
}
