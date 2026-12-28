package app.vela.core

import app.vela.core.data.PlaceActivity
import app.vela.core.data.PlaceActivityStore
import app.vela.core.model.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Test

/** The "You" page's activity log: one row per place and action within half an hour, newest first. */
class PlaceActivityTest {
    private val coop = SavedPlace("a", "Davis Food Co-op", 38.5449, -121.7405)
    private val park = SavedPlace("b", "Central Park", 38.5459, -121.7445)

    @Test fun `looking twice in a few minutes is one row, moved to the top`() {
        var log = emptyList<PlaceActivity>()
        log = PlaceActivityStore.merged(log, PlaceActivity(coop, PlaceActivityStore.KIND_VIEWED, 1_000))
        log = PlaceActivityStore.merged(log, PlaceActivity(park, PlaceActivityStore.KIND_VIEWED, 2_000))
        log = PlaceActivityStore.merged(log, PlaceActivity(coop, PlaceActivityStore.KIND_VIEWED, 3_000))
        assertEquals(listOf("a", "b"), log.map { it.place.id })
        assertEquals(3_000L, log[0].at)
    }

    @Test fun `different actions on one place, or the same one later, are separate rows`() {
        var log = emptyList<PlaceActivity>()
        log = PlaceActivityStore.merged(log, PlaceActivity(coop, PlaceActivityStore.KIND_VIEWED, 0))
        log = PlaceActivityStore.merged(log, PlaceActivity(coop, PlaceActivityStore.KIND_DIRECTIONS, 1_000))
        log = PlaceActivityStore.merged(log, PlaceActivity(coop, PlaceActivityStore.KIND_VIEWED, PlaceActivityStore.MERGE_MS + 10))
        assertEquals(3, log.size)
    }

    @Test fun `the log is capped`() {
        var log = emptyList<PlaceActivity>()
        repeat(PlaceActivityStore.CAP + 20) { i ->
            log = PlaceActivityStore.merged(log, PlaceActivity(SavedPlace("p$i", "P$i", 0.0, 0.0), PlaceActivityStore.KIND_VIEWED, i.toLong()))
        }
        assertEquals(PlaceActivityStore.CAP, log.size)
        assertEquals("p${PlaceActivityStore.CAP + 19}", log[0].place.id)
    }
}
