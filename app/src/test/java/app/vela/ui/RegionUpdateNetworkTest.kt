package app.vela.ui

import app.vela.ui.RegionUpdates.Allowed
import app.vela.ui.RegionUpdates.Mode
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which networks an automatic region update runs on, and where whole files may download. */
class RegionUpdateNetworkTest {
    private fun allows(
        mode: Mode, meteredWifi: Boolean = false, unmetered: Boolean = false, wifi: Boolean = false,
        saver: Boolean = false, constrained: Boolean = false,
    ) = RegionUpdates.allows(mode, meteredWifi, unmetered, wifi, saver, constrained)

    private val everything = Allowed(pass = true, whole = true)
    private val nothing = Allowed(pass = false, whole = false)
    private val patchesOnly = Allowed(pass = true, whole = false)

    @Test fun neverRunsNothing() {
        assertEquals(nothing, allows(Mode.OFF, unmetered = true, wifi = true))
    }

    @Test fun onWifiRunsOnAnUnmeteredNetwork() {
        assertEquals(everything, allows(Mode.WIFI, unmetered = true, wifi = true))
    }

    @Test fun onWifiSkipsAHotspotUnlessMeteredWifiIsIncluded() {
        assertEquals(nothing, allows(Mode.WIFI, wifi = true))
        assertEquals(everything, allows(Mode.WIFI, meteredWifi = true, wifi = true))
    }

    @Test fun includingMeteredWifiLeavesMobileDataOut() {
        assertEquals(nothing, allows(Mode.WIFI, meteredWifi = true, wifi = false))
    }

    @Test fun mobileDataDownloadsWholeFiles() {
        assertEquals(everything, allows(Mode.MOBILE))
        assertEquals(everything, allows(Mode.MOBILE, wifi = true))
    }

    @Test fun dataSaverHoldsWholeFilesOnAMeteredNetworkOnly() {
        assertEquals(patchesOnly, allows(Mode.MOBILE, saver = true))
        assertEquals(patchesOnly, allows(Mode.WIFI, meteredWifi = true, wifi = true, saver = true))
        assertEquals(everything, allows(Mode.MOBILE, unmetered = true, wifi = true, saver = true))
    }

    @Test fun aConstrainedLinkTakesPatchesOnly() {
        assertEquals(patchesOnly, allows(Mode.MOBILE, constrained = true))
    }
}
