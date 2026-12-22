package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarlyRoutesTest {
    private fun line(n: Int) = List(n) { LatLng(38.54 + it * 0.001, -121.74) }
    private fun route(n: Int, typical: Double, traffic: Double?) = Route(
        polyline = line(n), legs = emptyList(), distanceMeters = n * 111.0, durationSeconds = typical,
        durationInTrafficSeconds = traffic, source = RouteSource.GOOGLE_NAMED,
    )

    @Test fun picksDrawableRoutesProvisionalFastestFirst() {
        val slow = route(10, 900.0, 1000.0)
        val fast = route(10, 800.0, 850.0)
        val noLine = route(2, 500.0, 500.0)
        val picked = EarlyRoutes.pick(listOf(slow, noLine, fast))
        assertEquals(2, picked.size)
        assertEquals(850.0, picked[0].durationInTrafficSeconds!!, 0.0)
        assertTrue(picked.all { it.provisional && it.source == RouteSource.GOOGLE_PROVISIONAL && !it.drivable })
    }

    @Test fun longTripsPaintAtOnceShortOnesWait() {
        assertEquals(0L, EarlyRoutes.graceMs(listOf(route(10, 1.0, 1.0).copy(distanceMeters = 300_000.0))))
        assertEquals(EarlyRoutes.GRACE_MS, EarlyRoutes.graceMs(listOf(route(10, 1.0, 1.0).copy(distanceMeters = 20_000.0))))
        assertEquals(EarlyRoutes.GRACE_MS, EarlyRoutes.graceMs(emptyList()))
    }

    @Test fun nothingWithoutAGoogleAnswer() {
        assertTrue(EarlyRoutes.pick(emptyList()).isEmpty())
        assertTrue(EarlyRoutes.pick(listOf(route(10, 0.0, null))).isEmpty())
    }

    @Test fun theSinkRidesTheCoroutineContextIntoAnIoHop() = runBlocking {
        var got: List<Route>? = null
        val sink = EarlyRoutes.Sink { got = it }
        assertNull(kotlin.coroutines.coroutineContext[EarlyRoutes.Sink])
        withContext(sink) {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                kotlin.coroutines.coroutineContext[EarlyRoutes.Sink]!!.onEarly(listOf(route(10, 1.0, 1.0)))
            }
        }
        assertEquals(1, got!!.size)
    }
}
