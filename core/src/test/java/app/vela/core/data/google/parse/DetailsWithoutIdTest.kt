package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A reply to a search for a name, holding one made-up bar; a car park of the same name has no Google id. */
class DetailsWithoutIdTest {
    private fun arr(size: Int, vararg at: Pair<Int, String>): String = at.toMap().let { m -> (0 until size).joinToString(",", "[", "]") { m[it] ?: "null" } }

    private val bar = arr(
        40, 9 to "[null,null,38.57,-121.48]", 10 to "\"0xAAA:0xBBB\"", 11 to "\"Sample Garage\"", 32 to "[null,[null,\"Buzzy bar\"]]",
    )
    private val reply = ")]}'\n[" + arr(2, 1 to "[" + arr(15, 14 to bar) + "]") + "]"

    @Test fun theBlurbGoesToThePlaceAskedForByItsId() = assertEquals("Buzzy bar", PopularTimesParser.parse(reply, "0xAAA:0xBBB")?.editorialSummary)

    @Test fun aPlaceWithoutAGoogleIdTakesNoneOfIt() {
        val details = PopularTimesParser.parse(reply)
        assertNull(details?.editorialSummary)
        assertNull(details?.ownerDescription)
        assertNull(details?.popularTimes)
    }
}
