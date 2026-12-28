package app.vela.core.data.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitLineSplitTest {
    @Test fun `only a refusal for the box itself splits it`() {
        assertTrue(Transitous.shouldSplit(422))
        for (status in listOf(0, 200, 404, 429, 500, 503)) assertFalse("$status", Transitous.shouldSplit(status))
    }

    @Test fun `four quarters cover the box`() {
        val q = Transitous.quarters(38.0, -122.0, 39.0, -121.0).map { it.toList() }
        assertEquals(listOf(listOf(38.0, -122.0, 38.5, -121.5), listOf(38.0, -121.5, 38.5, -121.0), listOf(38.5, -122.0, 39.0, -121.5), listOf(38.5, -121.5, 39.0, -121.0)), q)
    }
}
