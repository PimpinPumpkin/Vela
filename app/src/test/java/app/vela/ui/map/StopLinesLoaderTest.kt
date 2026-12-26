package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.ui.StopLinesPref
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a stop's lines are asked for and when they leave the map (Davis fixture). */
class StopLinesLoaderTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val asked = ArrayList<String>()
    private val stop = Place(id = "stop:1", name = "Elm St", location = LatLng(38.54, -121.74))
    private fun board(trip: String) = StopDepartures("Elm St", listOf(StopDepartureLine(label = "A", headsign = "Mall", upcoming = listOf(StopDeparture(epochSec = 5, tripId = trip)))))
    private val state = MutableStateFlow(MapUiState())
    private val path = listOf(LatLng(38.54, -121.74), LatLng(38.55, -121.74))

    private fun open(trip: String = "t1") { state.value = state.value.copy(selected = stop, stopDepartures = board(trip), stopDeparturesFor = stop.id) }
    private fun shown() = StopLinesShown.lines.value.map { it.name }

    @After fun reset() {
        scope.cancel()
        StopLinesPref.on.value = false
        StopLinesShown.lines.value = emptyList()
        Snapshot.sendApplyNotifications()
    }

    private fun loader(on: Boolean = true) {
        StopLinesPref.on.value = on
        StopLinesLoader(scope, state) { id -> asked += id; path }.bind()
    }

    @Test fun offAsksNothing() {
        loader(on = false)
        open()
        assertTrue(asked.isEmpty())
    }

    @Test fun aNewBoardOfTheSameStopAsksNothingMore() {
        loader()
        open("t1")
        assertEquals(listOf("A"), shown())
        open("t2")
        assertEquals(listOf("t1"), asked)
        assertEquals(listOf("A"), shown())
    }

    @Test fun closingTheStopOrDrivingTakesTheLinesOff() {
        loader()
        open()
        state.value = state.value.copy(selected = null)
        assertTrue(shown().isEmpty())
        open()
        assertEquals(listOf("A"), shown())
        assertEquals("the path is kept", listOf("t1"), asked)
        state.value = state.value.copy(navigating = true)
        assertTrue(shown().isEmpty())
    }

    @Test fun offlineAsksNothing() {
        loader()
        state.value = state.value.copy(offline = true)
        open()
        assertTrue(asked.isEmpty())
    }
}
