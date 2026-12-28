package app.vela.core.nav

import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardRoadTest {
    private fun step(type: ManeuverType, text: String, road: String? = null, ref: String? = null, meters: Double = 500.0, at: LatLng = LatLng(38.55, -121.74)) =
        Maneuver(type = type, instruction = text, location = at, distanceMeters = meters, durationSeconds = 0.0, road = road, ref = ref)

    private fun merge(sign: String, own: String = "Merge onto Fifth Trail SE") =
        listOf(step(ManeuverType.RAMP_LEFT, "Turn left toward $sign"), step(ManeuverType.MERGE, own, "Fifth Trail SE"))

    @Test fun aMergeTakesTheRouteTheSignBeforeItLedTo() {
        assertEquals("301 W", CardRoad.ref(merge("301 West"), 1))
        assertEquals("US 101 S", CardRoad.ref(merge("US 101 S, 22X"), 1))
        assertNull(CardRoad.ref(merge("I 80 East: Sacramento"), 1)) // that sign had towns: it was that step's
        assertNull(CardRoad.ref(merge("17 Avenue NW"), 1)) // a numbered street
        assertNull(CardRoad.ref(merge("Downtown"), 1))
        assertNull(CardRoad.ref(merge("301 West", own = "Merge toward Davis"), 1)) // it has a sign of its own
    }

    @Test fun aNamedCountyRoadHasNoSign() {
        assertNull(CardRoad.ref(listOf(step(ManeuverType.TURN_LEFT, "", "W Covell Blvd", "CR E6")), 0))
        assertEquals("CR E6", CardRoad.ref(listOf(step(ManeuverType.TURN_LEFT, "", null, "CR E6")), 0))
        assertEquals("CA 113", CardRoad.ref(listOf(step(ManeuverType.TURN_LEFT, "", "Main St", "CA 113")), 0))
    }

    @Test fun aFreewayGoesByItsNumberAndAStreetByItsName() {
        val ramp = listOf(step(ManeuverType.RAMP_RIGHT, ""), step(ManeuverType.CONTINUE, ""), step(ManeuverType.TURN_LEFT, ""))
        assertTrue(CardRoad.byNumber(ramp, 1, "Fifth Trail SE", "AB 201"))
        assertTrue(CardRoad.byNumber(ramp, 2, "Dwight D. Eisenhower Highway", "I 80"))
        assertFalse(CardRoad.byNumber(ramp, 0, "Russell Blvd", "CA 113"))
        assertFalse(CardRoad.byNumber(ramp, 2, "Yolo Causeway", "CA 99"))
        assertTrue(CardRoad.byNumber(ramp, 2, null, "CA 99"))
    }

    @Test fun aStartOnAFreewayShowsItsNumberAndWay() {
        fun start(ref: String, to: LatLng, road: String? = "Dwight D. Eisenhower Highway") =
            listOf(step(ManeuverType.DEPART, "Head east", road, ref, 3000.0), step(ManeuverType.RAMP_RIGHT, "Take exit 71", null, null, at = to), step(ManeuverType.ARRIVE, ""))
        assertEquals("I 80 E", FirstCard.of(start("I 80", LatLng(38.56, -121.60)), 1, 0.0)!!.sign)
        assertEquals("I 80 W", FirstCard.of(start("I 80", LatLng(38.50, -121.90)), 1, 0.0)!!.sign)
        assertEquals("I 5 N", FirstCard.of(start("I 5", LatLng(38.70, -121.74)), 1, 0.0)!!.sign)
        assertEquals("CA 113", FirstCard.of(start("CA 113", LatLng(38.70, -121.74), road = null), 1, 0.0)!!.sign) // its number says no way
        assertNull(FirstCard.of(start("CA 113", LatLng(38.70, -121.74), road = "Russell Blvd"), 1, 0.0)!!.sign)
    }

    private val fork = listOf(
        step(ManeuverType.RAMP_RIGHT, "Take the ramp on the right"), step(ManeuverType.FORK_LEFT, "Keep left at the fork", meters = 900.0), step(ManeuverType.ARRIVE, "Arrive"),
    )

    @Test fun aNamelessForkToTheArrivalNamesTheDestinationsStreet() {
        assertEquals("Cypress Trail SE", CardRoad.lastStreet(fork, 1, "1200 Cypress Trail SE, Davis, CA"))
        assertEquals("Cypress Trail SE", CardRoad.lastStreet(fork, 0, "Cypress Trail SE, Davis"))
        assertNull(CardRoad.lastStreet(fork, 1, "Downtown, Davis"))
        assertNull(CardRoad.lastStreet(fork, 1, null))
        assertNull(CardRoad.lastStreet(listOf(fork[1].copy(road = "Main St"), fork[2]), 0, "Cypress Trail SE"))
        assertNull(CardRoad.lastStreet(listOf(fork[1], step(ManeuverType.TURN_LEFT, "", "A St"), fork[2]), 0, "Cypress Trail SE"))
    }

    @Test fun itsCardStaysUntilTheArrivalIsNear() {
        assertEquals(1, CardRoad.held(fork, 2, 800.0))
        assertEquals(2, CardRoad.held(fork, 2, 150.0))
        assertEquals(1, CardRoad.held(fork, 1, 800.0))
        assertEquals(1, CardRoad.held(listOf(fork[1].copy(road = "Main St"), fork[2]), 1, 800.0))
    }

    @Test fun theLanguageThatHasNoSignWordsBorrowsNothing() =
        assertNull(CardRoad.mergeRef(merge("301 West"), 1, NavStringsRegistry.forLanguage("fr")))
}
