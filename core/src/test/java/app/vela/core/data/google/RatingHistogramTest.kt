package app.vela.core.data.google

import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The star breakdown read from the search reply's place node (`ratingHistogram`, `[1][175][3]`). */
class RatingHistogramTest {
    private val davis = LatLng(38.5449, -121.7405)

    /** A focused place node with [175] set to [block] when given. */
    private fun node(block: String?): String {
        val cells = MutableList(260) { "null" }
        cells[9] = "[null,null,38.55,-121.74]"; cells[10] = "\"0x1:0x2\""; cells[11] = "\"Acme\""; cells[13] = "[\"Grocery store\"]"
        cells[39] = "\"1451 W Covell Blvd, Davis, CA 95616\""; cells[243] = "\"US\""
        cells[4] = "[null,null,null,null,null,null,null,4.6,1103]"
        block?.let { cells[175] = it }
        return cells.joinToString(",", "[", "]")
    }
    private fun root(focus: String) = Json.parseToJsonElement("[[null,[[" + List(14) { "null" }.joinToString(",") + ",$focus]]]]")
    private fun parse(block: String?) = SearchParser.parse("acme", root(node(block)), davis).places.single()

    @Test fun `the counts by stars come 5-star first`() {
        assertEquals(listOf(791, 215, 58, 17, 22), parse("[null,null,null,[22,17,58,215,791]]").ratingHistogram)
    }

    @Test fun `no block, a short one or one of zeros gives no bars`() {
        assertNull(parse(null).ratingHistogram)
        assertNull(parse("[null,null,null,[22,17,58,215]]").ratingHistogram)
        assertNull(parse("[null,null,null,[0,0,0,0,0]]").ratingHistogram)
        assertNull(parse("[null,null,null,[22,17,\"x\",215,791]]").ratingHistogram)
        assertNull(parse("[null,null,null,[22,17,-1,215,791]]").ratingHistogram)
    }
}
