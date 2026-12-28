package app.vela.web

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which hidden-page requests are answered empty: ads and third-party trackers always; Google's
 *  own page beacons only when the user blocks telemetry ([BlockedHosts.telemetryUrl], GoogleTelemetry); pages and photos never. */
class BlockedHostsTest {
    @Test fun adAndTrackerHostsAreBlocked() {
        assertTrue(BlockedHosts.blockedUrl("pagead2.googlesyndication.com"))
        assertTrue(BlockedHosts.blockedUrl("www.google-analytics.com"))
        assertTrue(BlockedHosts.blockedUrl("adservice.google.com"))
        assertTrue(BlockedHosts.blockedUrl("googleads.g.doubleclick.net"))
    }

    @Test fun googlesOwnBeaconsAreNotBlockedButAreTelemetry() {
        val beacons = listOf(
            Triple("csi.gstatic.com", "/csi", true),
            Triple("www.google.com", "/gen_204", true),
            Triple("www.google.com", "/domainreliability/upload", false),
            Triple("play.google.com", "/log", true),
            Triple("www.google.com", "/maps/_/log", true),
            Triple("www.google.com", "/log204", true),
            Triple("ogads-pa.clients6.google.com", "/\$rpc/google.internal.onegoogle.asyncdata.v1.AsyncDataService/GetAsyncData", false),
        )
        for ((h, p, q) in beacons) {
            assertFalse("$h$p blocked", BlockedHosts.blockedUrl(h))
            assertTrue("$h$p telemetry", BlockedHosts.telemetryUrl(h, p, q))
        }
    }

    @Test fun aPagePathEndingInLogIsNotABeacon() {
        assertFalse(BlockedHosts.telemetryUrl("www.google.com", "/maps/place/log", false))
        assertFalse(BlockedHosts.telemetryUrl("lh3.googleusercontent.com", "/gps-cs-s/ABC123/log", true))
    }

    @Test fun mapsPagesAndPhotosPass() {
        for ((h, p) in listOf(
            "www.google.com" to "/maps/place/Cafe/@38.5,-121.7,17z",
            "lh3.googleusercontent.com" to "/p/AF1QipPhoto",
            "maps.gstatic.com" to "/tactile/pane/default.js",
            "www.google.com" to "/maps/_/MapsWizUi/data/batchexecute",
        )) {
            assertFalse(BlockedHosts.blockedUrl(h))
            assertFalse(BlockedHosts.telemetryUrl(h, p, true))
        }
    }
}
