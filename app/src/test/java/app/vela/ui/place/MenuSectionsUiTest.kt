package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MenuSectionsUiTest {
    @Test fun `a section of eight or fewer shows every item`() {
        assertEquals(8, menuItemsShown(8, false))
        assertEquals(3, menuItemsShown(3, false))
        assertEquals(0, menuItemsShown(0, false))
    }

    @Test fun `a longer section folds to eight until it is expanded`() {
        assertEquals(8, menuItemsShown(9, false))
        assertEquals(8, menuItemsShown(92, false))
        assertEquals(92, menuItemsShown(92, true))
    }

    @Test fun `the highlights grid shows four dishes until it is expanded`() {
        assertEquals(4, menuDishesShown(10, false))
        assertEquals(10, menuDishesShown(10, true))
        assertEquals(3, menuDishesShown(3, false))
    }

    @Test fun `the menu link shows the site without scheme or www`() {
        assertEquals("example.com", menuLinkHost("https://www.example.com/menu/all-day?x=1"))
        assertEquals("shop.example.org", menuLinkHost("http://shop.example.org/m"))
        assertNull(menuLinkHost("not a url"))
    }

    @Test
    fun aLongMenuIsComposedAFewRowsAtATime() {
        val counts = List(84) { 8 }
        assertEquals(2, menuSectionsNext(counts, 0, 12)) // whole sections, so 16 rows
        assertEquals(3, menuSectionsNext(counts, 2, 6))
        assertEquals("a whole menu, and no further", 84, menuSectionsNext(counts, 83, 6))
        assertEquals("one that is empty costs nothing", 3, menuSectionsNext(listOf(0, 0, 9), 0, 6))
    }

    @Test fun `a menu per weekday starts with today's, any other menu stays`() {
        val week = listOf("Sunday Menu", "Monday Menu", "Tuesday Menu - Specials", "Tuesday Menu", "Saturday Menu").map { app.vela.core.model.MenuSection(it, emptyList()) }
        val tuesday = java.time.DayOfWeek.TUESDAY
        assertEquals(listOf("Tuesday Menu - Specials", "Tuesday Menu", "Saturday Menu", "Sunday Menu", "Monday Menu"), menuFromToday(week, tuesday, java.util.Locale.US).map { it.title })
        assertEquals(week, menuFromToday(week, java.time.DayOfWeek.SUNDAY, java.util.Locale.US))
        assertEquals(week, menuFromToday(week, java.time.DayOfWeek.FRIDAY, java.util.Locale.US))
        val plain = listOf("Starters", "Burgers").map { app.vela.core.model.MenuSection(it, emptyList()) }
        assertEquals(plain, menuFromToday(plain, tuesday, java.util.Locale.GERMANY))
    }
}
