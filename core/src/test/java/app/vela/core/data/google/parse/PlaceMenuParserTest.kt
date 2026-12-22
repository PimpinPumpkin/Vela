package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A place's menu as text, from the saved reply for a bakery and small made-up ones. */
class PlaceMenuParserTest {
    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResourceAsStream("/google/menu/$name.txt")) { "missing fixture $name" }.readBytes().toString(Charsets.UTF_8)

    @Test fun `a bakery menu keeps its sections, items, descriptions and prices`() {
        val menu = PlaceMenuParser.parse(fixture("sf_bakery"))
        assertEquals(14, menu.size)
        assertEquals(listOf("COOKBOOKS", "SOUP & SALAD", "NA BEVERAGES", "MERCHANDISE"), menu.take(4).map { it.title })
        assertEquals(58, menu.sumOf { it.items.size })
        val first = menu[0].items[0]
        assertEquals("TARTINE REVISITED", first.name)
        assertEquals("$40.00", first.price)
        assertNull(first.description) // a blank description is no description
        val salad = menu[1].items[0]
        assertEquals("CHOPPED APPLE & WALNUT SALAD", salad.name)
        assertTrue(salad.description!!.startsWith("(wf)(vo)(n) treviso"))
        assertEquals("$18.50", salad.price)
    }

    @Test fun `the price may ride the older slot and a nameless item is dropped`() {
        val tea = "[[\"Tea\",\"\"],[[[[\"Black\",\"\"],[\"\$4.25\"]],[[\"\",\"x\"],[null,\"\$1\"]]]]]"
        val empty = "[[\"Empty\",\"\"],[[]]]"
        val untitled = "[[\"\",\"\"],[[[[\"Z\",\"\"],null]]]]"
        val raw = ")]}'\n[[32,[null,null,null,null,null,null,null,null,null,null,null," +
            "[[[[null,[$tea,$empty,$untitled]]]]]]]]"
        val menu = PlaceMenuParser.parse(raw)
        assertEquals(listOf("Tea"), menu.map { it.title })
        assertEquals(listOf("Black"), menu[0].items.map { it.name })
        assertEquals("\$4.25", menu[0].items[0].price)
    }

    @Test fun `a reply with no menu, or garbage, reads as none`() {
        assertTrue(PlaceMenuParser.parse(")]}'\n[[null,[]],[null,[[[\"0x1:0x2\"],[[13,[null]]]]]]]").isEmpty())
        assertTrue(PlaceMenuParser.parse("").isEmpty())
        assertTrue(PlaceMenuParser.parse("<html>sorry</html>").isEmpty())
    }
}
