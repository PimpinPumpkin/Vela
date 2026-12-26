package app.vela.core.nav

import app.vela.core.nav.RouteFuel.Inputs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fuel estimate behind the chooser's leaf: the curve, the terms, the all-or-nothing rule and the
 *  three gates (3% saving, 10% extra time, steps of 5). The routes are made up. */
class RouteFuelTest {
    private fun at(kmh: Double) = RouteFuel.at(RouteFuel.Model.BASE_L_PER_100KM, kmh)

    private fun r(km: Double, min: Double, lights: Int? = null, stops: Int? = null, turns: Int? = null) =
        Inputs(km * 1000.0, min * 60.0, lights, stops, turns)

    @Test fun curveIsLowestInTheMiddleAndHighWhenCrawling() {
        val crawl = at(10.0)
        val mid = at(80.0)
        val fast = at(130.0)
        assertTrue(crawl > mid && fast > mid)
        assertEquals(at(130.0), at(200.0), 1e-9) // flat beyond the end
        assertEquals(14.0, at(5.0), 1e-9) // and before the start
        assertEquals((8.3 + 6.8) / 2, at(37.5), 1e-9) // halfway between 30 and 45
    }

    @Test fun congestedRouteBurnsMoreThanSteadyOneOverTheSameDistance() {
        val l = RouteFuel.estimate(listOf(r(10.0, 12.0), r(10.0, 30.0)))
        assertTrue(l[1]!! > l[0]!!)
    }

    @Test fun lightsStopsAndTurnsAddTheirConstants() {
        val a = r(10.0, 10.0, lights = 0, stops = 0, turns = 0)
        val b = r(10.0, 10.0, lights = 10, stops = 5, turns = 20)
        val l = RouteFuel.estimate(listOf(a, b))
        val extra = 10 * RouteFuel.Model.LIGHT_L + 5 * RouteFuel.Model.STOP_SIGN_L + 20 * RouteFuel.Model.TURN_L
        assertEquals(extra, l[1]!! - l[0]!!, 1e-9)
    }

    @Test fun aTermMissingOnAnyRouteIsDroppedForAll() {
        // Counts known for one route only: neither route gets the light cost.
        val withLights = r(10.0, 10.0, lights = 20)
        val without = r(10.0, 10.0, lights = null)
        val l = RouteFuel.estimate(listOf(withLights, without))
        assertEquals(l[0]!!, l[1]!!, 1e-12)
    }

    @Test fun unusableRouteGivesNoPick() {
        assertNull(RouteFuel.pick(listOf(r(10.0, 10.0), Inputs(0.0, 0.0))))
        assertNull(RouteFuel.pick(listOf(r(10.0, 10.0))))
        assertNull(RouteFuel.pick(emptyList()))
    }

    @Test fun fastestAndLeanestIsCalledOutAgainstTheBestAlternative() {
        // Route 0 is both quicker and steadier (60 km/h) than route 1 (24 km/h, many lights).
        val p = RouteFuel.pick(listOf(r(10.0, 10.0, lights = 2), r(10.0, 25.0, lights = 14)))
        assertNotNull(p)
        assertEquals(0, p!!.index)
        assertNotNull(p.savingPct)
        assertEquals(0, p.savingPct!! % 5)
    }

    @Test fun leanerButSlightlySlowerRouteWinsTheLeafWithASaving() {
        // Route 1 is a motorway-ish run: 3% longer in time, far fewer lights, a steadier speed.
        val fast = r(12.0, 20.0, lights = 12, stops = 3) // 36 km/h
        val lean = r(13.0, 20.5, lights = 1, stops = 0) // 38 km/h, almost no stops
        val p = RouteFuel.pick(listOf(fast, lean))
        assertNotNull(p)
        assertEquals(1, p!!.index)
    }

    @Test fun aRouteMoreThanTenPercentSlowerNeverGetsTheLeaf() {
        val fast = r(10.0, 20.0, lights = 15, stops = 4)
        val lean = r(10.0, 23.0, lights = 0, stops = 0) // 15% slower
        assertNull(RouteFuel.pick(listOf(fast, lean)))
    }

    @Test fun savingUnderThreePercentShowsNothing() {
        assertNull(RouteFuel.pick(listOf(r(10.0, 15.0), r(10.0, 15.1))))
    }

    @Test fun smallSavingSaysUsesLessAndBiggerOnesRoundDownToFive() {
        // Pick a pair where the saving lands between 3% and 5%: base curve at 55 vs 60 km/h over 10 km.
        val small = RouteFuel.pick(listOf(r(10.0, 10.0), r(10.0, 10.9)))
        assertNotNull(small)
        assertNull(small!!.savingPct)
        // Crawling against steady: well over 5%, a multiple of 5.
        val big = RouteFuel.pick(listOf(r(10.0, 10.0), r(10.0, 30.0)))!!
        assertNotNull(big.savingPct)
        assertEquals(0, big.savingPct!! % 5)
        assertTrue(big.savingPct!! >= 5)
    }

    @Test fun engineParsesItsStoredNameAndDefaultsToGas() {
        assertEquals(RouteFuel.Engine.ELECTRIC, RouteFuel.Engine.parse("ELECTRIC"))
        assertEquals(RouteFuel.Engine.HYBRID, RouteFuel.Engine.parse("hybrid"))
        assertEquals(RouteFuel.Engine.GAS, RouteFuel.Engine.parse(null))
        assertEquals(RouteFuel.Engine.GAS, RouteFuel.Engine.parse("steam"))
        assertTrue(RouteFuel.Engine.ELECTRIC.usesEnergy)
        assertTrue(!RouteFuel.Engine.HYBRID.usesEnergy && !RouteFuel.Engine.DIESEL.usesEnergy && !RouteFuel.Engine.GAS.usesEnergy)
    }

    @Test fun gasIsTheDefaultAndDieselRanksLikeGas() {
        val set = listOf(r(10.0, 10.0, lights = 2), r(10.0, 25.0, lights = 14))
        assertEquals(RouteFuel.pick(set), RouteFuel.pick(set, RouteFuel.Engine.GAS))
        assertEquals(RouteFuel.pick(set), RouteFuel.pick(set, RouteFuel.Engine.DIESEL))
        // Diesel burns the same shape at 85%, in every term.
        val gas = RouteFuel.estimate(set, RouteFuel.Engine.GAS)
        val diesel = RouteFuel.estimate(set, RouteFuel.Engine.DIESEL)
        assertEquals(gas[1]!! * RouteFuel.Model.DIESEL_SCALE, diesel[1]!!, 1e-9)
    }

    @Test fun hybridTakesALotLessForAStopThanGas() {
        // Quick route with six stop signs against a stop-free one 6% slower: gas calls it, a hybrid does not.
        val stoppy = r(10.0, 10.0, stops = 6)
        val clean = r(10.6, 10.6, stops = 0)
        val gas = RouteFuel.pick(listOf(stoppy, clean))
        assertNotNull(gas)
        assertEquals(1, gas!!.index)
        assertNull(RouteFuel.pick(listOf(stoppy, clean), RouteFuel.Engine.HYBRID))
        val stopCost = { e: RouteFuel.Engine -> RouteFuel.estimate(listOf(r(10.0, 10.0, stops = 6)), e)[0]!! - RouteFuel.estimate(listOf(r(10.0, 10.0, stops = 0)), e)[0]!! }
        assertTrue(stopCost(RouteFuel.Engine.HYBRID) < stopCost(RouteFuel.Engine.GAS) * 0.5)
    }

    @Test fun electricCountsInItsOwnUnit() {
        val l = RouteFuel.estimate(listOf(r(10.0, 10.0, stops = 0), r(10.0, 10.0, stops = 10)), RouteFuel.Engine.ELECTRIC)
        assertEquals(10 * RouteFuel.Model.EV_STOP_SIGN_KWH, l[1]!! - l[0]!!, 1e-9)
        assertEquals(1.35, l[0]!!, 1e-9) // 10 km at 60 km/h
    }
}
