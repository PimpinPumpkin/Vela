package app.vela.core.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `~geo` mark of a camera row (it plays only inside its own country) and the rule that hides its pin elsewhere. */
class CameraRowMarkTest {
    private val rows = listOf(
        "s~mjpeg~geo\t30\ttw-freeway\tTW\tA\thttps://cctv.example/a",
        "h~geo\t30\ttw-kaohsiung\tTW\tB\thttps://cctv.example/b.m3u8",
        "s~jsonurl~geo^beach_nature\t60\ttw-wra\tTW\tC\thttps://cctv.example/c",
        "h~jsonurl\t30\ttxdot-live\tUS\tD\thttps://cctv.example/d",
        "h~geo\t30\tx\t\tE\thttps://cctv.example/e.m3u8",
    )
    private val ds = TrafficCameraDataset.parseText(
        ("#vela-cameras\t1\t${rows.size}\t20261222\n" + rows.joinToString("") { "23.00000\t121.00000\t$it\n" }).toByteArray(),
    )!!

    @Test fun theMarkIsTakenOffTheResolverAndKeptAsTheRowsCountry() {
        assertEquals(listOf("mjpeg", "", "jsonurl", "jsonurl", ""), (0 until 5).map { ds.resolver(it) })
        assertEquals(listOf("TW", "TW", "TW", "", ""), (0 until 5).map { ds.homeCountry(it) })
        assertEquals("beach_nature", ds.category(2))
        assertTrue(ds.isLive(1) && ds.isLive(3))
        assertFalse(ds.isLive(0))
        assertEquals("https://cctv.example/b.m3u8", ds.camera(1).url)
    }

    @Test fun aMarkedPinShowsOnlyInItsOwnCountry() {
        var asked = 0
        fun shown(network: String?, sim: String?, position: String?) = CameraRegion.shownIn("TW", network, sim) { asked++; position }
        assertTrue(shown("tw", "us", null))
        assertTrue(shown("jp", "TW", null))
        assertEquals(0, asked) // the position is not looked at when the phone's network or SIM already names the country
        assertTrue(shown("", null, "TW"))
        assertFalse(shown("us", "us", "US"))
        assertFalse(shown(null, null, null))
        assertTrue(CameraRegion.shownIn("", "us", "us") { null })
    }
}
