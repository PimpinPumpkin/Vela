package app.vela.core.gtiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GRoadNumbersTest {
    private fun style(zoom: Float) = ((31f - zoom) * 512).toInt()
    private fun road(text: String, x: Int, rank: Int, zoom: Float = 10f, ink: Int = 20164) =
        GName(intArrayOf(908, 931), style(zoom), rank, listOf(GText(text, ink)), emptyList(), intArrayOf(x, 100), null, null, null)
    private fun tile(z: Int, vararg names: GName) = GTile(z, 1, 1, 2048, emptyList(), emptyList(), names.toList())

    @Test fun `the road's rank says from which zoom a number stands`() {
        fun stands(rank: Int, from: Float) = GBadge("1", 0, "", from, 0, 0, rank).stands
        assertEquals("a highway one zoom after its own", 11, stands(18724, 10f))
        assertEquals(11, stands(4489, 10.2f))
        assertEquals("a small road at its own", 9, stands(3908, 10f))
        assertEquals("but not close in", 14, stands(3908, 14f))
        assertEquals(9, stands(664, 10f))
        assertEquals("only a whole one", 10, stands(664, 10.3f))
        assertEquals(10, stands(0, 10f))
    }

    @Test fun `numbers come by rank, once within reach of themselves, and only where the tile gives a zoom`() {
        val got = GRoadNumbers.of(
            tile(12, road("80", 100, 18724), road("80", 600, 18724), road("80", 1900, 18724), road("113", 300, 3908), road("9", 400, 0, zoom = 13f), road("7", 500, 0, zoom = 40f)),
        ) { it.text }
        assertEquals("the small road stands first, the highway again only 100 dp on, and a number past the tile's zoom waits", listOf("113" to 90, "80" to 110, "80" to 110), got.map { it.picture to it.from })
        assertTrue(GRoadNumbers.of(tile(7, road("80", 100, 0, zoom = 5f))) { it.text }.isEmpty())
        assertTrue("no picture, no number", GRoadNumbers.of(tile(12, road("80", 100, 0))) { null }.isEmpty())
    }

    @Test fun `a board stands from the next whole zoom and a station's exit not before Google's 17`() {
        fun board(text: String, ink: Int, zoom: Float) = GName(intArrayOf(), style(zoom), 0, listOf(GText(text, ink)), emptyList(), intArrayOf(100, 100), null, null, null)
        val got = GRoadNumbers.badges(tile(17, board("Exit A3", GRoadNumbers.STATION_EXIT_INK, 14.8f), board("North IC", GRoadNumbers.INTERCHANGE_INK, 12.4f)))
        assertTrue(got.all { it.board })
        assertEquals(15.95f, got[0].from, 0.001f)
        assertEquals(11.95f, got[1].from, 0.001f)
    }

    @Test fun `the numbers of a tile read from its bytes go into the ground's text`() {
        val w = TileWriter(12, 653, 1582, extent = 2048).full(0, 543)
        w.name(908, 931, at = intArrayOf(400, 500), first = listOf("12" to 20164), rank = 18724, style = style(10f))
        val pack = checkNotNull(GAreaJson.pack(w.tile()) { "us.w|${it.text}" })
        assertTrue(GRoadNumbers.KIND in pack.kinds)
        assertTrue(pack.json, "\"c\":\"BADGE\",\"b\":\"us.w|12\",\"r\":110},\"geometry\":{\"type\":\"Point\",\"coordinates\":[-" in pack.json)
        assertTrue(GRoadNumbers.KIND !in checkNotNull(GAreaJson.pack(w.tile())).kinds)
    }
}
