package app.vela.core.transit

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LeftHandTrafficTest {
    @Test fun byCountry() {
        assertTrue(LeftHandTraffic.inCountry("GB"))
        assertTrue(LeftHandTraffic.inCountry(" jp "))
        assertFalse(LeftHandTraffic.inCountry("US"))
        assertFalse(LeftHandTraffic.inCountry(""))
    }

    @Test fun byTheFeedInATransitousTripId() {
        assertTrue(LeftHandTraffic.ofTransitousTrip("20261128_21:41_gb-dft-bods_VJ5001"))
        assertFalse(LeftHandTraffic.ofTransitousTrip("20261128_21:41_us-demo-transit_5001"))
        assertFalse(LeftHandTraffic.ofTransitousTrip("5001"))
        assertFalse(LeftHandTraffic.ofTransitousTrip(null))
    }
}
