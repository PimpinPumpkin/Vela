package app.vela.core.data.google.parse

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Google's side of the road for the end of each leg: the code at the leg's end block
 * `[4][3][0][15]`, 1 left and 2 right. The shape is the one a Davis, CA reply had on 2026-12-12.
 */
class DirectionsLegSidesTest {
    private fun side(words: String, code: Int) =
        "[[null,\"$words\",null,null,null,null,null,null,8,null,null,null,null,null,null,$code]]"

    private fun leg(end: String?) =
        "[[null,null,[900.0,\"0.6 mi\"],[120.0,\"2 min\"]],[]" + (if (end == null) "" else ",null,null,$end") + "]"

    private fun end(sideBlock: String?) = "[[[\"1 Example St\",\"Davis, CA 95616\"]],null,null,${sideBlock ?: "null"},\"America/Los_Angeles\",\"PST\"]"

    private fun sides(vararg legs: String) =
        DirectionsParser.legSides(Json.parseToJsonElement("[[null,null,[1800.0]],[${legs.joinToString(",")}]]"))

    @Test fun `each leg takes its side from the code`() {
        assertEquals(
            listOf("left", "right"),
            sides(leg(end(side("Destination will be on the left", 1))), leg(end(side("Destination will be on the right", 2)))),
        )
    }

    @Test fun `the code decides, not the words, so any language works`() {
        assertEquals(listOf("right"), sides(leg(end(side("Votre destination se trouve sur la droite", 2)))))
    }

    @Test fun `an end block with no side is none, and a leg with no end block is unknown`() {
        assertEquals(listOf(""), sides(leg(end(null))))
        assertEquals(listOf<String?>(null), sides(leg(null)))
    }
}
