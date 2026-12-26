package app.vela.core.data.google.parse

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A listing's text menu and its popular dishes, read from the place node in the shape a focused
 * reply carries them (captured 2026-10-04): [125][0] = menus, each [1] = sections, a section
 * [0][0] title + [1][0] items, an item [0][0] name, [0][1] description, [1][0] price; and
 * [120][4][0][1] = popular dishes, each [4] name, [6][0][6][0] photo.
 */
class MenuParseTest {
    private fun node(menus: String, highlights: String): JsonElement {
        val slots = MutableList(126) { "null" }
        slots[125] = menus
        slots[120] = "[null,null,null,\"\",[[1,$highlights]]]"
        return Json.parseToJsonElement("[null,[${slots.joinToString(",")}]]")
    }

    private val menus = """
        [[[null,[
          [["Tea"],[[ [["Black",""],["$4.25"],null,null,null,null,null,"a"],
                      [["Matcha","Ceremonial grade"],["$5.50"],null,null,null,null,null,"b"] ]]],
          [["Food"],[[ [["Toast","Sourdough, butter"],null,null,null,null,null,null,"c"] ]]],
          [["Empty"],[[]]],
          [[""],[[ [["Nameless section item",""],null] ]]]
        ]]]]
    """.trimIndent()

    private val dishes = """
        [[null,null,null,null,"Cappuccino",null,[[null,null,null,null,null,null,["https://lh3.googleusercontent.com/x=w640"]]]],
         [null,null,null,null,"Flat White",null,null]]
    """.trimIndent()

    @Test fun `sections keep their items, descriptions and prices`() {
        val menu = SearchParser.parseMenu(node(menus, dishes), emptyMap())
        assertEquals(listOf("Tea", "Food"), menu.map { it.title })
        val tea = menu[0].items
        assertEquals("Black", tea[0].name)
        assertNull(tea[0].description) // a blank description is no description
        assertEquals("$4.25", tea[0].price)
        assertEquals("Ceremonial grade", tea[1].description)
        assertNull(menu[1].items[0].price) // an item may have no price
    }

    @Test fun `an empty or untitled section is left out`() {
        val menu = SearchParser.parseMenu(node(menus, dishes), emptyMap())
        assertTrue(menu.none { it.title == "Empty" || it.title.isBlank() })
    }

    @Test fun `popular dishes carry their photo when there is one`() {
        val h = SearchParser.parseMenuHighlights(node(menus, dishes), emptyMap())
        assertEquals(listOf("Cappuccino", "Flat White"), h.map { it.name })
        assertEquals("https://lh3.googleusercontent.com/x=w640", h[0].photoUrl)
        assertNull(h[1].photoUrl)
    }

    @Test fun `a place with no menu reads as none`() {
        val bare = Json.parseToJsonElement("[null,[\"name only\"]]")
        assertTrue(SearchParser.parseMenu(bare, emptyMap()).isEmpty())
        assertTrue(SearchParser.parseMenuHighlights(bare, emptyMap()).isEmpty())
    }
}
