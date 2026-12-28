package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.nav.RouteShields
import app.vela.core.nav.ShieldType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which lines carry a road number badge, how far apart, and the driven road's own signs. */
class RoadShieldsSignTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun sign(type: ShieldType, text: String, county: Boolean = false, ref: String = text) = RouteShields.Shield(davis, type, text, county, ref)
    private fun badge(sign: RouteShields.Shield, country: String) = RoadShields.badge(sign, country)?.let { "${it.form} ${it.text}" }

    @Test fun platformsRailsAndPathsAreNoRoads() {
        assertFalse(RoadShields.isShieldRoad("rail", null))
        assertFalse(RoadShields.isShieldRoad("transit", "platform"))
        assertFalse(RoadShields.isShieldRoad("path", null))
        assertFalse(RoadShields.isShieldRoad("primary", "platform"))
        assertTrue(RoadShields.isShieldRoad("trunk", null))
        assertTrue(RoadShields.isShieldRoad("motorway", "junction"))
    }

    @Test fun aDriveSpacesThemOut() {
        val town = RoadShields.spacingSteps(drive = true, route = false, interstate = false)
        val freeway = RoadShields.spacingSteps(drive = true, route = false, interstate = true)
        assertEquals(listOf(0f to 200f, 15f to 1000f, 16f to 800f), town)
        assertEquals(1600f, freeway.last().second)
        assertEquals(listOf(0f to 200f, 11f to 400f), RoadShields.spacingSteps(drive = false, route = false, interstate = true))
        assertEquals(listOf(0f to 200f, 15f to 400f), RoadShields.spacingSteps(drive = false, route = true, interstate = true))
    }

    @Test fun theBasemapLeavesTheDrivenRoadOut() {
        val d = RoadShields.driven(listOf(ShieldType.INTERSTATE to "80", ShieldType.STATE to "113", ShieldType.US_ROUTE to "50", ShieldType.GENERIC to "M25"))
        assertEquals(setOf("80"), d.interstate)
        assertEquals(setOf("us-state:113", "us-highway:50"), d.us)
        // A layer names no badge for them, at every zoom step.
        val all = RoadShields.image(drive = true, interstate = true, country = "\"US\"")
        val some = RoadShields.image(drive = true, interstate = true, country = "\"US\"", hidden = "true")
        assertFalse("\"case\"" in all)
        assertEquals(6, Regex("""\["case", true, "", """).findAll(some).count())
    }

    @Test fun theTileKnowsMoreOfARoadAbroad() {
        assertFalse(RoadShields.onRouteLine(sign(ShieldType.GENERIC, "M25"), "GB", basemapSigns = true))
        assertTrue(RoadShields.onRouteLine(sign(ShieldType.GENERIC, "M25"), "GB", basemapSigns = false))
        assertTrue(RoadShields.onRouteLine(sign(ShieldType.GENERIC, "E6", county = true), "US", basemapSigns = true))
        assertTrue(RoadShields.onRouteLine(sign(ShieldType.INTERSTATE, "80"), "US", basemapSigns = true))
        assertTrue(RoadShields.onRouteLine(sign(ShieldType.STATE, "113"), "US", basemapSigns = true))
        assertFalse(RoadShields.onRouteLine(sign(ShieldType.STATE, "70", ref = "SP 70"), "IT", basemapSigns = true))
    }

    @Test fun aSignOnTheRouteLineHasItsCountrysBadge() {
        assertEquals("int.b 80", badge(sign(ShieldType.INTERSTATE, "80"), "US"))
        assertEquals("us.w 50", badge(sign(ShieldType.US_ROUTE, "50"), "US"))
        assertEquals("round.w 113", badge(sign(ShieldType.STATE, "113", ref = "CA 113"), "US"))
        assertEquals("rect.w E6", badge(sign(ShieldType.GENERIC, "E6", county = true, ref = "CR E6"), "US"))
        assertEquals("chev.w 401", badge(sign(ShieldType.STATE, "401", ref = "ON 401"), "CA"))
        assertEquals("b M25", badge(sign(ShieldType.GENERIC, "M25"), "GB"))
        assertEquals("hexw.b 92", badge(sign(ShieldType.GENERIC, "A92", ref = "A 92"), "DE"))
        assertEquals("vela-sign|int.b|80", RoadShields.signName(RoadBadges.Badge("int.b", "80")))
    }

    @Test fun aNameIsReadBack() {
        val i80 = "vela-badge|n|US|15|us-interstate|motorway|US:I|80"
        assertEquals("n" to RoadBadges.Badge("int.b", "80"), RoadShields.asked(i80))
        assertEquals("b" to null, RoadShields.asked("vela-badge|b|US|12|road|secondary||CR E6")) // county roads from 14
        assertEquals("b" to RoadBadges.Badge("rect.w", "E6"), RoadShields.asked("vela-badge|b|US|14|road|secondary||CR E6"))
        assertEquals("d" to null, RoadShields.asked("vela-badge|d|US|14|road|secondary||CR E6")) // and none in a drive
        assertNull(RoadShields.asked("vela-exit_2"))
        assertNull(RoadShields.asked("vela-badge|b|US"))
    }

    /** Davis and Sacramento lie in one country, and a road of a US system asks for none. */
    @Test fun theCountryComesFromTheOutlines() {
        assertEquals("US", app.vela.core.data.DrivingConvention.countryAt(davis.lat, davis.lng))
        assertEquals(listOf("US", "US"), RoadShields.countries(listOf(sign(ShieldType.STATE, "113"), sign(ShieldType.INTERSTATE, "80"))).map { it.second })
    }
}
