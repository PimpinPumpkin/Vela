package app.vela.core

import app.vela.core.data.google.parse.PopularTimesParser
import org.junit.Assert.assertEquals
import org.junit.Test

/** The business's picture out of a place's details reply (`logo`, `[1][157]`). */
class PlaceLogoTest {
    private fun arr(size: Int, vararg at: Pair<Int, String>): String {
        val m = at.toMap()
        return (0 until size).joinToString(",", "[", "]") { m[it] ?: "null" }
    }

    @Test fun theDetailsReplyCarriesTheLogo() {
        val url = "https://lh3.googleusercontent.com/a/made-up=s44-p-k"
        val geo = arr(4, 2 to "38.58", 3 to "-121.49")
        val place = arr(158, 9 to geo, 10 to "\"0xAAA:0xBBB\"", 11 to "\"Test Spa\"", 39 to "\"123 Main St, Sacramento, CA\"", 157 to "\"$url\"")
        val body = ")]}'\n[${arr(2, 1 to "[${arr(15, 14 to place)}]")}]"
        assertEquals(url, PopularTimesParser.parse(body, "0xAAA:0xBBB")!!.logoUrl)
    }
}
