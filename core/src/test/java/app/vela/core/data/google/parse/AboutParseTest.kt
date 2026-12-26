package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The About sections, on replies written by hand in the shape of the real ones. */
class AboutParseTest {
    private fun item(label: String, flag: String) = """["/geo/x","$label",[$flag,[0],[0]],null,[4],0]"""

    private fun parse(about: String) = SearchParser.parseAbout(entry(about), Calibration.DEFAULT_PATHS)

    private fun entry(about: String): JsonElement {
        val node = MutableList(101) { "null" }
        node[100] = about
        return Json.parseToJsonElement("[null,${node.joinToString(",", "[", "]")}]")
    }

    @Test fun whatThePlaceDoesNotOfferIsKeptApart() {
        val s = parse("""[null,[["service_options","Service options",[${item("Dine-in", "1")},${item("Delivery", "0")},${item("Takeout", "0")}]],["x","Popular for",[${item("Dinner", "1")}]]]]""")
        assertEquals(listOf("Service options", "Popular for"), s.map { it.title })
        assertEquals(listOf("Dine-in"), s[0].items)
        assertEquals(listOf("Delivery", "Takeout"), s[0].missing)
        assertTrue(s[1].missing.isEmpty())
    }

    @Test fun anItemWithoutAFlagIsOffered() {
        assertEquals(listOf("Washroom"), parse("""[null,[["amenities","Amenities",[["/geo/x","Washroom"]]]]]""").single().items)
    }

    @Test fun aSectionOfMissingThingsStays() {
        assertEquals(listOf("Delivery"), parse("""[null,[["x","Service options",[${item("Delivery", "0")}]]]]""").single().missing)
        assertTrue(parse("[null,null]").isEmpty())
    }
}
