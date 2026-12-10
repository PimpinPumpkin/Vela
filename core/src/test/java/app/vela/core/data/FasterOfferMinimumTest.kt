package app.vela.core.data

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #1029: under the least saving picked in Settings, a faster route is not offered unless
 *  "Still offer smaller savings" is on. */
class FasterOfferMinimumTest {
    @After fun reset() {
        RoutingPrefs.fasterMinMinutes = 0
        RoutingPrefs.fasterOfferSmaller = false
    }

    @Test fun anyMinimumOffersEverySaving() {
        RoutingPrefs.fasterMinMinutes = 0
        assertTrue(RoutingPrefs.offersFaster(61.0))
    }

    @Test fun aSavingUnderTheMinimumIsNotOffered() {
        RoutingPrefs.fasterMinMinutes = 5
        assertFalse(RoutingPrefs.offersFaster(4 * 60.0))
        assertTrue(RoutingPrefs.offersFaster(5 * 60.0))
    }

    @Test fun theMinimumIsJudgedInTheMinutesTheCardPrints() {
        RoutingPrefs.fasterMinMinutes = 3
        assertTrue(RoutingPrefs.offersFaster(150.0))  // "3 min" on the card
        assertFalse(RoutingPrefs.offersFaster(149.0)) // "2 min"
    }

    @Test fun smallerSavingsAreOfferedWhenAskedFor() {
        RoutingPrefs.fasterMinMinutes = 10
        RoutingPrefs.fasterOfferSmaller = true
        assertTrue(RoutingPrefs.offersFaster(90.0))
    }
}
