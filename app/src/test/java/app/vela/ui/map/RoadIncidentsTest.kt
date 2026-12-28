package app.vela.ui.map

import app.vela.core.incident.IncidentBox
import app.vela.core.incident.IncidentFetch
import app.vela.core.incident.IncidentKind
import app.vela.core.incident.RoadIncident
import app.vela.ui.RoadIncidentsLayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the map asks the road incident feeds, and what it draws (Davis fixture). */
class RoadIncidentsTest {
    private val asked = ArrayList<IncidentBox>()
    private val state = MutableStateFlow(MapUiState())
    private var reply: List<RoadIncident>? = listOf(RoadIncident("a", IncidentKind.CLOSURE, 38.545, -121.745, "Russell Blvd", source = "test"))

    private fun incidents() = RoadIncidents(CoroutineScope(Dispatchers.Unconfined), state, IncidentFetch(OkHttpClient()), settleMs = 0) { b -> asked += b; reply }

    private fun RoadIncidents.davis(zoom: Double = 13.0) = onViewport(38.54, -121.75, 38.55, -121.74, zoom)

    @After fun reset() {
        RoadIncidentsLayer.on.value = false
        RoadIncidentsShown.list.value = emptyList()
    }

    @Test fun offAsksNothing() {
        incidents().davis()
        assertTrue(asked.isEmpty())
    }

    @Test fun oneRequestServesASmallPanAndTheSignsShow() {
        RoadIncidentsLayer.on.value = true
        val r = incidents()
        r.davis()
        r.onViewport(38.54, -121.7475, 38.55, -121.7375, 13.0)
        assertEquals(1, asked.size)
        assertEquals(listOf("a"), RoadIncidentsShown.list.value.map { it.id })
    }

    @Test fun farOutAndInADriveTheSignsLeave() {
        RoadIncidentsLayer.on.value = true
        val r = incidents()
        r.davis()
        r.davis(zoom = 9.0)
        assertTrue(RoadIncidentsShown.list.value.isEmpty())
        r.davis()
        assertEquals(2, asked.size)
    }

    @Test fun theTrafficLayerBringsThemUnlessSwitchedOff() {
        try {
            app.vela.ui.Traffic.on.value = true
            assertTrue(RoadIncidentsLayer.wanted())
            RoadIncidentsLayer.auto.value = false
            assertTrue(!RoadIncidentsLayer.wanted())
        } finally {
            app.vela.ui.Traffic.on.value = false
            RoadIncidentsLayer.auto.value = true
        }
    }

    @Test fun aFailureKeepsWhatIsDrawnAndIsAskedAgain() {
        RoadIncidentsLayer.on.value = true
        val r = incidents()
        r.davis()
        reply = null
        r.onViewport(38.60, -121.75, 38.61, -121.74, 13.0)
        assertEquals(1, RoadIncidentsShown.list.value.size)
        r.onViewport(38.60, -121.75, 38.61, -121.74, 13.0)
        assertEquals(3, asked.size)
    }

    @Test fun offlineAsksNothing() {
        RoadIncidentsLayer.on.value = true
        state.value = state.value.copy(offline = true)
        incidents().davis()
        assertTrue(asked.isEmpty())
    }

    @Test fun everyKindHasOneLayerAndAName() {
        for (k in IncidentKind.entries) assertEquals(k.name, 1, RoadIncidentMapLayer.Tier.entries.filter { it != RoadIncidentMapLayer.Tier.ROUTE }.count { k in it.kinds })
        assertEquals(IncidentKind.entries.size, IncidentKind.entries.map { incidentLabel(it) }.distinct().size)
        for (t in RoadIncidentMapLayer.Tier.entries.filter { it != RoadIncidentMapLayer.Tier.ROUTE }) assertEquals("road incidents", MapLayerOrder.groupOf(t.layer)?.name)
    }
}
