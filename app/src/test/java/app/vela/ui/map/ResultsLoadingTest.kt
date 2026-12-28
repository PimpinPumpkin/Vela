package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The results sheet stands while its search runs, and nothing else takes the screen meanwhile. */
class ResultsLoadingTest {
    private val loading = MapUiState(query = "coffee", searching = true, resultsLoading = true)
    private fun overlay(s: MapUiState, search: Boolean = false) = BottomOverlay.of(s, search, false, true)

    @Test fun `a search under way has the sheet before any result`() {
        assertEquals(BottomOverlay.RESULTS, overlay(loading))
        val g = SearchGates.of(loading, false, false, driving = false)
        assertTrue(g.resultsShown); assertTrue(g.mapTargetHidden)
    }

    @Test fun `the search page over it wins`() {
        assertEquals(BottomOverlay.NONE, overlay(loading, search = true))
        assertFalse(SearchGates.of(loading, true, false, driving = false).resultsShown)
    }

    @Test fun `it ends with the answer, whatever the answer is`() {
        assertFalse(loading.copy(searching = false).resultsLoadingShown)
        val rows = listOf(Place(id = "a", name = "Cafe", location = LatLng(38.5449, -121.7405)))
        assertFalse(loading.copy(results = rows).resultsLoadingShown)
        assertEquals(BottomOverlay.NONE, overlay(loading.copy(searching = false, noResultFor = "coffee")))
    }

    @Test fun `a search that is no list shows no sheet`() = assertEquals(BottomOverlay.NONE, overlay(loading.copy(resultsLoading = false)))
}
