package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

/** Seattle to New York, 2026-12-01: "No transit routes found" showed while the continent-long fetch (about 25 s) was still out. */
class TransitListPhaseTest {
    @Test fun `a fetch in flight is loading, never empty`() {
        assertEquals(TransitListPhase.LOADING, transitListPhase(loading = true, rows = 0))
        assertEquals(TransitListPhase.LOADING, transitListPhase(loading = true, rows = 3))
    }

    @Test fun `empty only after the fetch ended with no rows`() {
        assertEquals(TransitListPhase.EMPTY, transitListPhase(loading = false, rows = 0))
        assertEquals(TransitListPhase.ROWS, transitListPhase(loading = false, rows = 6))
    }

}
