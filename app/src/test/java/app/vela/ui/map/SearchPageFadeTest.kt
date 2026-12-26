package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The search page's fade state (SearchPageFade.kt): the list stays mounted while it is visible, so a close fades instead of rebuilding. */
class SearchPageFadeTest {
    @Test fun `a closed page has nothing visible and waits for its list`() {
        val f = SearchPageFade(false)
        assertFalse(f.leaving.value)
        assertFalse(f.listReady.value)
    }

    @Test fun `an open page is visible and ready`() {
        val f = SearchPageFade(true)
        assertTrue(f.leaving.value)
        assertTrue(f.listReady.value)
    }

    @Test fun `the list counts as leaving until its fade reaches zero`() = runBlocking {
        val f = SearchPageFade(true)
        f.content.snapTo(0.2f)
        assertTrue(f.leaving.value)
        f.content.snapTo(0f)
        assertFalse(f.leaving.value)
    }

    private fun rows(query: String, shown: Boolean = true) = TypedRows(query, shown, emptyList(), emptyList(), listOf("$query bar"))

    @Test fun `a page on its way out keeps the rows the pick came from`() {
        val live = rows("coffee house", shown = false) // the pick filled the box and emptied the lists
        assertSame(live, leavingRows(null, rows("cof"), live))
        val from = rows("cof")
        assertSame(from, leavingRows(from, null, live))
        val submitted = rows("cof")
        assertSame(submitted, leavingRows(null, submitted, rows("cof", shown = false)))
    }

    @Test fun `opening a place or running a search counts as leaving, the place behind the page does not`() {
        val place = Place(id = "p", name = "Coffee House", location = LatLng(38.5449, -121.7405))
        assertFalse(searchPicked(MapUiState(selected = place), openedOn = "p"))
        assertTrue(searchPicked(MapUiState(selected = place), openedOn = null))
        assertTrue(searchPicked(MapUiState(searching = true), openedOn = null))
        assertFalse(searchPicked(MapUiState(query = "cof"), openedOn = null))
    }
}
