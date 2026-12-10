package app.vela.core.location

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where a drive started on the car screen starts from (SPEC 4.6, Start away from the route). Davis fixture. */
class StartFixTest {
    private val gpsAt = LatLng(38.5449, -121.7405)
    private val netAt = LatLng(38.5460, -121.7390)

    @Test fun `a good GPS fix wins over a newer coarse network fix`() {
        val fix = StartFix.pick(listOf(
            StartFix.Candidate(gpsAt, 8f, ageMs = 1_500, speedMps = 12f, bearingDeg = 90f),
            StartFix.Candidate(netAt, 80f, ageMs = 200, speedMps = null, bearingDeg = null),
        ))
        assertEquals(gpsAt, fix?.at)
        assertEquals(90.0, fix?.courseDeg!!, 0.0)
    }

    @Test fun `a stale fix or a coarse one alone is no start`() {
        assertNull(StartFix.pick(listOf(StartFix.Candidate(gpsAt, 8f, ageMs = 60_000, speedMps = 0f, bearingDeg = null))))
        assertNull(StartFix.pick(listOf(StartFix.Candidate(netAt, 300f, ageMs = 1_000, speedMps = null, bearingDeg = null))))
        assertNull(StartFix.pick(emptyList()))
    }

    @Test fun `the course counts only while the car moves`() {
        assertNull(StartFix.pick(listOf(StartFix.Candidate(gpsAt, 8f, ageMs = 1_000, speedMps = 1f, bearingDeg = 90f)))?.courseDeg)
        assertEquals(180.0, StartFix.course(180f, 3f)!!, 0.0)
        assertNull(StartFix.course(180f, null))
    }
}
