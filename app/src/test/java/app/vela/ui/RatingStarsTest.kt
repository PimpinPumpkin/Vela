package app.vela.ui

import app.vela.ui.icons.OwnIcons
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingStarsTest {
    private fun row(halves: Int) = (1..5).map { starFill(halves, it) }

    @Test fun `a rating fills whole stars, then a half, then none`() {
        assertEquals(listOf(1f, 1f, 1f, 1f, 0.5f), row(9))
        assertEquals(listOf(1f, 1f, 1f, 0f, 0f), row(6))
        assertEquals(listOf(0f, 0f, 0f, 0f, 0f), row(0))
        assertEquals(listOf(1f, 1f, 1f, 1f, 1f), row(10))
    }

    /** A path that does not parse throws the first time a screen draws the icon; here it throws first. */
    @Test fun `every icon parses`() {
        listOf(Sym, SymOutlined, OwnIcons).forEach { set ->
            val icons = set.javaClass.methods.filter { it.name.startsWith("get") && it.returnType.simpleName == "ImageVector" }
            assertTrue(icons.isNotEmpty())
            icons.forEach { it.invoke(set) }
        }
    }
}
