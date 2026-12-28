package app.vela.offline

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Which kept copies are good without asking the server (a start waits for that answer with its tiles on the phone). */
class KeptIsGoodTest {
    private val fonts = "https://pimpinpumpkin.github.io/Vela/fonts"
    private fun life(url: String, sinceStart: Long = 60_000L) = KeptIsGood.lifeOf(url.toHttpUrl(), fonts, sinceStart)

    @Test fun `what carries its bake in the address never needs the server`() {
        assertNotNull(life("https://tiles.openfreemap.org/planet/20261220_080001_pt/14/2651/6287.pbf"))
        assertNotNull(life("https://tiles.openfreemap.org/natural_earth/ne2sr/5/5/12.png"))
        assertNotNull(life("https://tiles.openfreemap.org/sprites/ofm_f384/ofm@2x.json"))
        assertNotNull(life("https://github.com/x/y/releases/download/places-overlays/places-california.pmtiles?rev=20261026"))
    }

    @Test fun `what can change under one address is asked for`() {
        assertNull(life("https://tiles.openfreemap.org/planet")) // names the week's tiles
        assertNull(life("https://tiles.openfreemap.org/styles/liberty"))
        assertNull(life("https://github.com/x/y/releases/download/places-overlays/places-california.pmtiles"))
    }

    @Test fun `letters are good while the app comes up only`() {
        val u = "$fonts/Noto%20Sans%20Regular/512-767.pbf"
        assertNotNull(life(u, 900L))
        assertNull(life(u, 60_000L))
    }
}
