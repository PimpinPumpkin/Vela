package app.vela.ui.map

import app.vela.core.data.PlaceActivity
import app.vela.core.data.PlaceActivityStore
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class AmbientSubMemoryTest {
    private val now = 5_000_000_000L
    private val davis = LatLng(38.5449, -121.7405)
    private fun viewed(at: Long) = PlaceActivity(SavedPlace("id-1", "Corner Cafe Davis", davis.lat, davis.lng), PlaceActivityStore.KIND_VIEWED, at)

    @Before fun reset() = AmbientSubMemory.clear()

    @Test fun anOpenedPlaceBumpsTheRevisionOnceAndGivesTheLine() {
        val before = AmbientSubMemory.revision
        AmbientSubMemory.setActivity(listOf(viewed(now - 1_000L)), now)
        assertEquals(before + 1, AmbientSubMemory.revision)
        AmbientSubMemory.setActivity(listOf(viewed(now - 1_000L)), now) // same set again: no new upload
        assertEquals(before + 1, AmbientSubMemory.revision)
        assertEquals("Recently viewed", AmbientSubMemory.lookup(now, "Recently viewed")?.invoke("corner cafe davis", davis))
    }

    @Test fun aClosedSheetBumpsTheRevision() {
        val before = AmbientSubMemory.revision
        AmbientSubMemory.noteClosed(Place(id = "id-1", name = "Corner Cafe Davis", location = davis), now)
        assertEquals(before + 1, AmbientSubMemory.revision)
        assertNotNull(AmbientSubMemory.lookup(now, "Recently viewed"))
    }

    @Test fun clearHistoryBumpsOnlyWhenSomethingWasHeld() {
        AmbientSubMemory.setActivity(listOf(viewed(now - 1_000L)), now)
        val held = AmbientSubMemory.revision
        AmbientSubMemory.clear()
        assertEquals(held + 1, AmbientSubMemory.revision)
        AmbientSubMemory.clear()
        assertEquals(held + 1, AmbientSubMemory.revision)
        assertNull(AmbientSubMemory.lookup(now, "Recently viewed"))
    }
}
