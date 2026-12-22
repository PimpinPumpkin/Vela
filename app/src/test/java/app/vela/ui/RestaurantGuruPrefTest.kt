package app.vela.ui

import app.vela.web.GoogleStanding
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When Restaurant Guru's copies of Google's rating and reviews are shown (SPEC 5.11). */
class RestaurantGuruPrefTest {
    @After fun tearDown() {
        GoogleFree.on.value = false
        GoogleStanding.limited.value = false
        RestaurantGuruPref.google.value = true
    }

    @Test fun bothSwitchesStartOn() = assertTrue(RestaurantGuruPref.on.value && RestaurantGuruPref.google.value)

    @Test fun theCopiesStandInOnlyWhereGoogleGivesLittleOrNothing() {
        assertFalse(RestaurantGuruPref.standsInForGoogle(placeLimited = false))
        assertTrue(RestaurantGuruPref.standsInForGoogle(placeLimited = true))
        GoogleStanding.limited.value = true
        assertTrue(RestaurantGuruPref.standsInForGoogle(placeLimited = false))
        GoogleStanding.limited.value = false
        GoogleFree.on.value = true
        assertTrue(RestaurantGuruPref.standsInForGoogle(placeLimited = false))
        RestaurantGuruPref.google.value = false
        assertFalse(RestaurantGuruPref.standsInForGoogle(placeLimited = true))
    }
}
