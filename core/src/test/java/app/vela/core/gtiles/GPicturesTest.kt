package app.vela.core.gtiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Google's pictures by the type chains met in its tiles of Paris, London and Tokyo (Dec 25 2026). */
class GPicturesTest {
    private fun chain(s: String) = s.split('/').map { it.toInt() }.toIntArray()

    @Test fun `a landmark has its own drawing in four colored layers`() {
        val p = checkNotNull(GPictures.of(chain("0/2123/2185/2242/2245")))
        assertTrue(p.landmark)
        assertEquals("notre_dame_2_layer_1,notre_dame_2_layer_2,notre_dame_2_layer_3,notre_dame_2_layer_4", p.key)
        assertEquals(p.key, GPictures.byKey(p.key)?.key)
        assertEquals(
            "https://www.google.com/maps/vt/icon/name=" + (1..4).joinToString(",") { "assets/icons/poi/iconic/notre_dame_2_layer_$it-2-medium.png" } +
                "&highlight=FFFFFF,BEC0C5,83878C,3E4144&scale=4",
            GPictures.url(p, night = false),
        )
        assertTrue(GPictures.url(p, night = true).contains("&highlight=FFFFFF,6D7B98,"))
    }

    @Test fun `a station's sign is its container and its system's mark`() {
        val metro = checkNotNull(GPictures.of(chain("0/581/1853/1855/1875/1888/1940")))
        assertTrue(!metro.landmark)
        assertEquals("transit-container-round-outline,paris-metro_v2", metro.key)
        assertTrue(GPictures.url(metro, night = false).contains("assets/icons/transit/icon_attachment/fr/paris-metro_v2-3-large.png&highlight=FFFFFF&scale=4"))
        val tube = checkNotNull(GPictures.of(chain("0/581/1853/1855/1941/1953/1960")))
        assertEquals("london-underground_v2", tube.key)
        assertTrue("no color, no highlight", !GPictures.url(tube, night = false).contains("highlight"))
    }

    @Test fun `a tram stop's glyph comes in the round box, with the box's color for it`() {
        val tram = checkNotNull(GPictures.of(chain("0/581/1853/1855/2115/2120/2121")))
        assertEquals("transit-round-container-shadow_v4,transit-round-container-outline_v3,transit-round-container_v3,tram", tram.key)
        assertEquals("FFFFFF", tram.layers.last().day); assertEquals("191A1C", tram.layers.last().night)
        assertTrue("the shadow holds its place in the list", GPictures.url(tram, night = true).contains("&highlight=000000,657085,C8C8C8,191A1C&"))
    }

    @Test fun `no picture where the sheet gives a box without a sign, or nothing`() {
        assertNull(GPictures.of(chain("0/581/1853/1855/2121")))
        assertNull(GPictures.of(chain("0/2123/2185/3083/3086")))
        assertNull(GPictures.of(intArrayOf()))
    }
}
