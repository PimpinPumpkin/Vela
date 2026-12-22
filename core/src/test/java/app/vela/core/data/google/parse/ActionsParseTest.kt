package app.vela.core.data.google.parse

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Google's place actions at [1][75][0]: each `[type, ..., [label, [_, _, [url]],
 * ..., short label at [10]]]`, type 1 reserve a table, 4 order online.
 */
class ActionsParseTest {
    private fun node(actions: String): JsonElement {
        val slots = MutableList(76) { "null" }
        slots[75] = "[[$actions]]"
        return Json.parseToJsonElement("[null,[${slots.joinToString(",")}]]")
    }

    private fun action(type: Int, label: String, url: String?, short: String?): String {
        val link = if (url == null) "null" else "[null,null,[\"$url\"]]"
        val shortJson = if (short == null) "null" else "\"$short\""
        return "[$type,null,null,null,1,[\"$label\",$link,0,32,1,null,null,\"$label\",null,\"id\",$shortJson]]"
    }

    @Test fun `every action keeps its type, label, short label and link, in order`() {
        val acts = SearchParser.parseActions(
            node(
                action(1, "Reserve a table", "https://www.google.com/maps/reserve/v/dine/c/x", "Reserve") + "," +
                    action(4, "Order online", "https://www.google.com/searchviewer/42", "Order"),
            ),
            emptyMap(),
        )
        assertEquals(listOf(1, 4), acts.map { it.kind })
        assertEquals(listOf("Reserve", "Order"), acts.map { it.shortLabel })
        assertEquals("Reserve a table", acts[0].label)
        assertEquals("https://www.google.com/searchviewer/42", acts[1].url)
    }

    @Test fun `an action without a web link is left out`() {
        val acts = SearchParser.parseActions(node(action(4, "Order online", null, "Order")), emptyMap())
        assertTrue(acts.isEmpty())
    }

    @Test fun `a place with no actions reads as none`() {
        val bare = Json.parseToJsonElement("[null,[\"name only\"]]")
        assertTrue(SearchParser.parseActions(bare, emptyMap()).isEmpty())
    }
}
