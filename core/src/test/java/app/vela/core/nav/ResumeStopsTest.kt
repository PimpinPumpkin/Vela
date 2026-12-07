package app.vela.core.nav

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stops a drive resumed after its process died goes on through (SPEC 4.6, Resume after the app was killed). Davis fixture. */
class ResumeStopsTest {
    @Test fun `the stops ahead come back as they were, the silent ones too`() {
        val stops = listOf(
            NavSession.NavStop(LatLng(38.5449, -121.7405), "Davis Food Co-op, \"G\" St; [2]"),
            NavSession.NavStop(LatLng(38.5531, -121.6947), "", silent = true),
            NavSession.NavStop(LatLng(38.5816, -121.4944), "Sacramento"),
        )
        assertEquals(stops, ResumeStops.decode(ResumeStops.encode(stops)))
    }

    @Test fun `none, or an unreadable record, is no stops`() {
        assertTrue(ResumeStops.decode(ResumeStops.encode(emptyList())).isEmpty())
        assertTrue(ResumeStops.decode(null).isEmpty())
        assertTrue(ResumeStops.decode("not json").isEmpty())
        assertTrue(ResumeStops.decode("""[{"lat":38.5}]""").isEmpty())
    }
}
