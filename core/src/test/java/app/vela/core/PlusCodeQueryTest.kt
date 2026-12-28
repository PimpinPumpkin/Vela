package app.vela.core

import app.vela.core.location.PlusCodeQuery
import app.vela.core.location.PlusCodeQuery.At
import app.vela.core.location.PlusCodeQuery.NearTown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PlusCodeQueryTest {
    // Davis, California, and Sacramento, about 20 km east of it.
    private val davisLat = 38.5449
    private val davisLng = -121.7405
    private val sacLat = 38.5816
    private val sacLng = -121.4944

    private fun assertNear(lat: Double, lng: Double, at: PlusCodeQuery?) {
        val a = at as At
        assertTrue("${a.lat}, ${a.lng}", abs(a.lat - lat) < 0.0001 && abs(a.lng - lng) < 0.0001)
    }

    @Test fun `a full code names its own spot with no reference`() {
        assertNear(davisLat, davisLng, PlusCodeQuery.of("84CWG7V5+XR", null, null))
        assertNear(sacLat, sacLng, PlusCodeQuery.of("84cwhgj4+j6", null, null))
    }

    @Test fun `a short code alone counts from the reference`() {
        assertNear(davisLat, davisLng, PlusCodeQuery.of("G7V5+XR", sacLat, sacLng))
        assertNear(sacLat, sacLng, PlusCodeQuery.of("HGJ4+J6", davisLat, davisLng))
    }

    @Test fun `a short code alone with no reference is an ordinary search`() {
        assertNull(PlusCodeQuery.of("G7V5+XR", null, null))
        assertNull(PlusCodeQuery.of("G7V5+XR", davisLat, null))
    }

    @Test fun `a short code with a town waits for the town`() {
        assertEquals(NearTown("G7V5+XR", "Davis, CA"), PlusCodeQuery.of("G7V5+XR Davis, CA", null, null))
        assertEquals(NearTown("G7V5+XR", "Davis"), PlusCodeQuery.of("g7v5+xr Davis", davisLat, davisLng))
    }

    @Test fun `the town found places the code next to it`() {
        val q = PlusCodeQuery.of("G7V5+XR Davis", null, null) as NearTown
        assertNear(davisLat, davisLng, PlusCodeQuery.placeNear(q, davisLat + 0.01, davisLng - 0.01))
    }

    @Test fun `text without a plus code is not one`() {
        for (text in listOf("coffee near me", "95616", "55+ apartments", "+44 20 7946 0958", "")) assertNull(text, PlusCodeQuery.of(text, davisLat, davisLng))
    }
}
