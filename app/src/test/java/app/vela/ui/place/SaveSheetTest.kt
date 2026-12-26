package app.vela.ui.place

import app.vela.core.model.ListPlace
import app.vela.core.model.PlaceList
import app.vela.core.model.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "Place saved" sheet's list order, colors and what Unsave asks about. */
class SaveSheetTest {
    @Test fun `built-in lists come first, own lists keep their order after them`() {
        val own = listOf(PlaceList("list:b", "B"), PlaceList("list:a", "A"))
        val all = listOf(own[0], PlaceList(PlaceList.WANT_TO_GO, "w"), own[1], PlaceList(PlaceList.TRAVEL_PLANS, "t"), PlaceList(PlaceList.FAVORITES, "f"))
        assertEquals(
            listOf(PlaceList.FAVORITES, PlaceList.TRAVEL_PLANS, PlaceList.WANT_TO_GO, "list:b", "list:a"),
            chooserOrder(all).map { it.id },
        )
    }

    @Test fun `a renamed built-in list shows its new name, an untouched one the translated one`() {
        assertEquals("Favoriten", chooserName(PlaceList.FAVORITES, "Favorites", "Favoriten"))
        assertEquals("TopSpots", chooserName(PlaceList.FAVORITES, "TopSpots", "Favorites"))
        assertEquals("Trips", chooserName(PlaceList.TRAVEL_PLANS, "Trips", "Travel plans"))
        assertEquals("Favorites", chooserName("list:a", "Favorites", null))
    }

    @Test fun `only an untouched built-in list takes the dark tint`() {
        assertEquals(0xFFFF8BCB, chooserListColor(PlaceList.FAVORITES, "favorite", 0xFFD93025, dark = true))
        assertEquals(0xFFFDD663, chooserListColor(null, "star", 0xFFF9AB00, dark = true))
        // Recolored by the owner, the owner's own list, and the light theme (not recorded) keep the stored color.
        assertEquals(0xFF9334E6, chooserListColor(PlaceList.FAVORITES, "favorite", 0xFF9334E6, dark = true))
        assertEquals(0xFF1A73E8, chooserListColor("list:a", "luggage", 0xFF1A73E8, dark = true))
        assertEquals(0xFFD93025, chooserListColor(PlaceList.FAVORITES, "favorite", 0xFFD93025, dark = false))
    }

    private val name = "Cafe"
    private val id = "g:" + name.hashCode() + ":385000"
    private val quick = SavedPlace(id, name, 38.5, -121.7)
    private val entry = ListPlace(id, name, 38.5, -121.7)
    private fun loss(q: SavedPlace? = null, inLists: Int = 0, entries: List<ListPlace> = emptyList(), note: String = "") =
        unsaveLoss(q, starred = q != null, inLists, entries, note, droppedPin = "Dropped pin")

    @Test fun `Unsave goes at once when nothing the owner made would be lost`() {
        for (l in listOf(loss(q = quick), loss(inLists = 1, entries = listOf(entry)))) {
            var done = 0
            assertNull(askOrUnsave(l) { done++ })
            assertEquals(1, done)
        }
    }

    @Test fun `Unsave asks for a note, an own name, an own icon or two lists, and changes nothing until answered`() {
        val cases = listOf(
            loss(inLists = 1, entries = listOf(entry.copy(note = "n"))) to UnsaveLoss(1, note = true, name = false, icon = false),
            loss(inLists = 1, entries = listOf(entry), note = "typed") to UnsaveLoss(1, note = true, name = false, icon = false),
            loss(q = quick.copy(name = "Mine")) to UnsaveLoss(1, note = false, name = true, icon = false),
            loss(q = quick.copy(icon = "emoji:x")) to UnsaveLoss(1, note = false, name = false, icon = true),
            loss(inLists = 1, entries = listOf(entry.copy(icon = "flag"))) to UnsaveLoss(1, note = false, name = false, icon = true),
            loss(inLists = 2, entries = listOf(entry, entry)) to UnsaveLoss(2, note = false, name = false, icon = false),
            loss(q = quick, inLists = 1, entries = listOf(entry)) to UnsaveLoss(2, note = false, name = false, icon = false),
        )
        for ((got, want) in cases) {
            assertEquals(want, got)
            // The question is all that happens: cancelling it only drops it.
            var done = 0
            assertEquals(want, askOrUnsave(got) { done++ })
            assertEquals(0, done)
        }
    }

    @Test fun `a name is the owner's when the id was not made from it`() {
        assertFalse(ownName(id, name, "Dropped pin"))
        assertTrue(ownName(id, "Mine", "Dropped pin"))
        assertFalse(ownName("pin:38.5,-121.7", "Dropped pin", "Dropped pin"))
        assertFalse(ownName("pin:38.5,-121.7", "1451 W Covell Blvd", "Dropped pin"))
        assertTrue(ownName("pin:38.5,-121.7", "Parking", "Dropped pin"))
        assertFalse(ownName("osm:1", "Anything", "Dropped pin"))
    }

    @Test fun `ticking a list replaces the stand-in star and keeps its icon`() {
        val did = mutableListOf<String>()
        val left = tickList(true, true, "emoji:x", { did += "add" }, { did += "icon $it" }, { did += "unstar" })
        assertFalse(left)
        assertEquals(listOf("add", "icon emoji:x", "unstar"), did)
    }

    @Test fun `the owner's own star stays when a list is ticked`() {
        val did = mutableListOf<String>()
        assertFalse(tickList(false, true, "emoji:x", { did += "add" }, { did += "icon" }, { did += "unstar" }))
        assertEquals(listOf("add"), did)
    }
}
