package app.vela.core.data.footprint

import app.vela.core.gtiles.Bytes
import app.vela.core.gtiles.GArea
import app.vela.core.gtiles.GTile
import app.vela.core.gtiles.GTileDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The tint follows Google's building ids, not shared walls (made-up walls and ids). */
class GoogleBuildingTest {
    private val building = intArrayOf(0, 581, 3287)
    private fun box(x0: Int, y0: Int, x1: Int, y1: Int, id: Long) =
        GArea(building, 0, false, listOf(listOf(intArrayOf(x0, y0, x1, y0, x1, y1, x0, y1))), id = id)

    private fun at(px: Double, py: Double) = PlaceFootprint.toLatLng(Pt((21208 + px / 4096) / 8 * 4096.0, (50304 + py / 4096) / 8 * 4096.0))

    @Test fun oneIdIsOneBuildingAndATouchingNeighborIsNot() {
        val tile = GTile(17, 21208, 50304, 4096, listOf(box(100, 100, 300, 300, 7), box(300, 100, 500, 300, 7), box(500, 100, 900, 300, 9)), emptyList(), emptyList())
        assertEquals(2, GoogleBuilding.at(listOf(tile), at(200.0, 200.0))!!.fills.size)
        assertEquals(1, GoogleBuilding.at(listOf(tile), at(700.0, 200.0))!!.fills.size)
        assertNull(GoogleBuilding.at(listOf(tile), at(2000.0, 2000.0)))
        // A building that runs into a tile we do not hold is not drawn half.
        val cut = GTile(17, 21208, 50304, 4096, listOf(box(4000, 100, 4130, 300, 7)), emptyList(), emptyList())
        assertNull(GoogleBuilding.at(listOf(cut), at(4050.0, 200.0)))
    }

    @Test fun theDecoderReadsABuildingsId() {
        // Field 4 of the place record, 8 bytes, lowest first; each value under 128, so a varint writes it as that one byte.
        val payload = Bytes().apply {
            msg(1) { int(1, 17); int(2, 21208); int(3, 50304) }
            msg(2) { int(2, 1) }
            msg(8) {
                msg(3) { packed(1, listOf(0, 581, 3287)) }
                msg(1) {
                    int(17, 0); int(8, 1)
                    msg(1) { points(1, intArrayOf(100, 100, 300, 100, 300, 300, 100, 300)) }
                    msg(53863091) { varint(4L shl 3 or 1); listOf(9L, 1L, 0L, 0L, 0L, 0L, 0L, 0L).forEach { varint(it) } }
                }
            }
        }.done()
        assertEquals(265L, GTileDecoder.decode(payload)!!.areas.single().id)
    }
}
