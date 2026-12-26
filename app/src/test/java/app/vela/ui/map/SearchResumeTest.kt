package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which searches are asked again when the app comes back from the background (SearchResume.kt). */
class SearchResumeTest {
    private val running = MapUiState(query = "coffee", searching = true)

    @Test fun `a search with no answer yet is asked again after a real stay away`() {
        assertTrue(SearchResume.shouldRestart(running, 5_000))
        assertFalse(SearchResume.shouldRestart(running, 1_000))
    }

    @Test fun `an answered or finished search is left alone`() {
        val place = Place(id = "p", name = "Coffee House", location = LatLng(38.5449, -121.7405))
        assertFalse(SearchResume.shouldRestart(running.copy(searching = false), 5_000))
        assertFalse(SearchResume.shouldRestart(running.copy(results = listOf(place)), 5_000))
        assertFalse(SearchResume.shouldRestart(running.copy(selected = place), 5_000))
        assertFalse(SearchResume.shouldRestart(running.copy(query = " "), 5_000))
    }

    @Test fun `a drive, open directions and a pick keep what they show`() {
        assertFalse(SearchResume.shouldRestart(running.copy(navigating = true), 5_000))
        assertFalse(SearchResume.shouldRestart(running.copy(directionsOpen = true), 5_000))
        assertFalse(SearchResume.shouldRestart(running.copy(pickingStop = true), 5_000))
    }
}
