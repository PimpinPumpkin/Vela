package app.vela.ui.map

import app.vela.core.model.Route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class EarlyRouteStartTest {
    private val route = Route(emptyList(), emptyList(), 1.0, 1.0, null)
    private val shown = MapUiState(directionsOpen = true, activeRoute = route)

    @Test fun `Start accepts its own completed fetch but never a replacement or a closed trip`() {
        val fetch = Job()
        fetch.complete()
        assertSame(route, shown.routeForStart(fetch, fetch))
        assertThrows(CancellationException::class.java) { shown.routeForStart(fetch, Job()) }
        assertThrows(CancellationException::class.java) { shown.copy(directionsOpen = false).routeForStart(fetch, fetch) }
        assertThrows(CancellationException::class.java) { shown.copy(activeRoute = null).routeForStart(fetch, fetch) }
    }

    @Test fun `a preview can be named on timeout but not after Back cancels the fetch`() {
        val fetch = Job()
        val preview = route.copy(provisional = true, early = true)
        val pending = shown.copy(activeRoute = preview)
        assertSame(preview, pending.routeForStart(fetch, fetch))
        fetch.cancel()
        assertThrows(CancellationException::class.java) { pending.routeForStart(fetch, fetch) }
    }
}
