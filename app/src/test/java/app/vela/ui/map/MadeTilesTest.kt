package app.vela.ui.map

import app.vela.core.gtiles.GTileKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.android.tile.TileOperation
import java.util.concurrent.ConcurrentHashMap

class MadeTilesTest {
    private val k = GTileKey(15, 10, 20)

    @Test fun `a tile is lost when nobody lays it out and nobody is at it`() {
        val l = MadeTiles.Layout()
        assertFalse("just over", l.lost(k, asked = 1_000, over = 1_100, now = 1_200))
        assertTrue(l.lost(k, asked = 1_000, over = 1_100, now = 2_000))
        l.step(TileOperation.StartParse, k, 1_150)
        assertFalse("being laid out", l.lost(k, 1_000, 1_100, 2_000))
        l.step(TileOperation.EndParse, k, 1_300)
        assertFalse("on the map", l.lost(k, 1_000, 1_100, 2_000))
        assertTrue(l.laid(k, 1_200))
        assertFalse(l.laid(k, 1_400))
    }

    @Test fun `what was given stays known when a later wish ends without it`() {
        class Wish(var given: Boolean)
        val wishes = ConcurrentHashMap<GTileKey, Wish>()
        val ended = HashMap<GTileKey, Wish>()
        val first = Wish(true)
        MadeTiles.asked(wishes, ended, k, first) { it.given }
        val second = Wish(false)
        MadeTiles.asked(wishes, ended, k, second) { it.given }
        MadeTiles.over(wishes, ended, k, second) { it.given }
        assertEquals(first, ended[k])
        assertTrue(wishes.isEmpty())
    }
}
