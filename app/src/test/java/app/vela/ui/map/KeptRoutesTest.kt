package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class KeptRoutesTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)
    private val woodland = LatLng(38.6785, -121.7733)
    private var clock = 0L

    private fun trip(to: LatLng = sacramento, from: LatLng = davis, ferries: Boolean = false, time: String = "0|null") =
        TripKey(from, to, emptyList(), tolls = false, highways = false, ferries = ferries, rest = time)
    private fun route(seconds: Double = 1_500.0, meters: Double = 25_000.0) =
        Route(polyline = listOf(davis, sacramento), legs = emptyList(), distanceMeters = meters, durationSeconds = seconds, durationInTrafficSeconds = null)
    private fun answer(r: Route = route(), whole: Boolean = true) = KeptAnswer(listOf(r), r, atMs = clock, whole = whole)
    private fun store() = KeptRoutes { clock }

    @Test fun anAnswerIsFoundForItsOwnTripAndModeOnly() {
        val kept = store()
        kept.open(trip())
        val walk = answer()
        kept.put(trip(), TravelMode.WALK, walk)
        assertSame(walk, kept.get(trip(), TravelMode.WALK))
        assertSame("a few steps on", walk, kept.get(trip(from = LatLng(davis.lat + 0.0003, davis.lng)), TravelMode.WALK)) // 33 m
        assertNull(kept.get(trip(), TravelMode.BICYCLE))
        assertNull(kept.get(trip(to = woodland), TravelMode.WALK))
        assertNull(kept.get(trip(from = LatLng(davis.lat + 0.001, davis.lng)), TravelMode.WALK)) // 111 m
        assertNull(kept.get(trip(ferries = true), TravelMode.WALK))
        assertNull(kept.get(trip(time = "1|1800000000"), TravelMode.WALK))
    }

    @Test fun aLateAnswerOfATripThatIsGoneIsDropped() {
        val kept = store()
        kept.open(trip())
        kept.open(trip(to = woodland))
        kept.open(trip(to = davis)) // two trips are kept: the first one is out
        kept.put(trip(), TravelMode.WALK, answer())
        assertNull(kept.get(trip(), TravelMode.WALK))
        assertNull(kept.get(trip(to = woodland), TravelMode.WALK))
        assertNull(kept.get(trip(to = davis), TravelMode.WALK))
    }

    @Test fun theLastTripStaysAndAChangeOfOptionsOrTimeEmptiesAll() {
        val kept = store()
        kept.open(trip()); kept.put(trip(), TravelMode.DRIVE, answer())
        kept.open(trip(to = woodland))
        assertTrue(kept.get(trip(), TravelMode.DRIVE) != null)
        kept.open(trip(to = woodland, ferries = true))
        kept.open(trip())
        assertNull(kept.get(trip(), TravelMode.DRIVE))
        kept.put(trip(), TravelMode.DRIVE, answer())
        kept.open(trip(time = "2|1800000000"))
        kept.open(trip())
        assertNull(kept.get(trip(), TravelMode.DRIVE))
    }

    @Test fun anUnfinishedAnswerNeverReplacesAWholeOneAndAnOldOneIsGone() {
        val kept = store()
        kept.open(trip())
        val half = answer(whole = false)
        kept.put(trip(), TravelMode.DRIVE, half)
        val whole = answer()
        kept.put(trip(), TravelMode.DRIVE, whole)
        kept.put(trip(), TravelMode.DRIVE, answer(whole = false))
        assertSame(whole, kept.get(trip(), TravelMode.DRIVE))
        clock = KeptRoutes.KEEP_MS + 1
        assertNull(kept.get(trip(), TravelMode.DRIVE))
    }

    @Test fun aTripOfDaysIsNotHeld() {
        val kept = store()
        kept.open(trip())
        kept.put(trip(), TravelMode.DRIVE, answer(route(meters = 600_000.0)))
        assertNull(kept.get(trip(), TravelMode.DRIVE))
    }

    // ---- ModeAhead ----
    private var asked = 0
    private var reply = CompletableDeferred<List<Route>>()
    private val kept = KeptRoutes { clock }
    private val ahead = ModeAhead(CoroutineScope(Dispatchers.Unconfined), { _, _ -> asked++; reply.await() }) { t, m, r ->
        kept.put(t, m, KeptAnswer(r, r.first(), atMs = clock))
    }

    @Test fun aTapJoinsTheRequestUnderWayAndTheAnswerIsKept() = runBlocking {
        kept.open(trip())
        val a = ahead.get(trip(), TravelMode.WALK)
        assertSame(a, ahead.get(trip(), TravelMode.WALK))
        assertSame(a, ahead.find(trip(), TravelMode.WALK))
        assertNull(ahead.find(trip(to = woodland), TravelMode.WALK))
        reply.complete(listOf(route()))
        assertEquals(listOf(route()), a.await())
        assertEquals(listOf(route()), kept.get(trip(), TravelMode.WALK)?.routes)
        assertNull("the kept answer serves from here on", ahead.find(trip(), TravelMode.WALK))
        assertEquals(1, asked)
    }

    @Test fun anEmptyAnswerIsNotAskedAgain() = runBlocking {
        kept.open(trip())
        reply.complete(emptyList())
        assertTrue(ahead.get(trip(), TravelMode.BICYCLE).await().isEmpty())
        ahead.get(trip(), TravelMode.BICYCLE)
        assertEquals(1, asked)
        assertNull(kept.get(trip(), TravelMode.BICYCLE))
    }

    @Test fun aDroppedRequestKeepsNothing() {
        kept.open(trip())
        val a = ahead.get(trip(), TravelMode.WALK)
        ahead.cancelAll()
        assertTrue(a.isCancelled)
        reply.complete(listOf(route()))
        assertNull(kept.get(trip(), TravelMode.WALK))
        assertNull(ahead.find(trip(), TravelMode.WALK))
    }

    // ---- what may reach the screen, and what is asked ----
    @Test fun anAnswerOfAnotherTripOrModeNeverLands() {
        fun lands(shown: TripKey? = trip(), screen: TravelMode = TravelMode.DRIVE, open: Boolean = true, driving: Boolean = false) =
            mayLand(trip(), shown, TravelMode.DRIVE, screen, open, driving)
        assertTrue(lands())
        assertFalse(lands(shown = trip(to = woodland)))
        assertFalse(lands(shown = trip(ferries = true)))
        assertFalse(lands(shown = null))
        assertFalse(lands(screen = TravelMode.WALK))
        assertFalse(lands(open = false))
        assertFalse(lands(driving = true))
    }

    @Test fun theOtherModesAreAskedWholeAfterTheFirstOne() {
        fun modes(except: TravelMode = TravelMode.DRIVE, has: Set<TravelMode> = emptySet(), low: Boolean = false, off: Boolean = false, driving: Boolean = false, drive: Boolean = true) =
            modesAskedAhead(except, { it in has }, low, off, driving, drive)
        assertEquals(listOf(TravelMode.WALK, TravelMode.BICYCLE), modes())
        assertEquals(listOf(TravelMode.WALK, TravelMode.BICYCLE, TravelMode.DRIVE), modes(except = TravelMode.TRANSIT))
        assertEquals(listOf(TravelMode.BICYCLE), modes(has = setOf(TravelMode.WALK)))
        assertEquals(listOf(TravelMode.BICYCLE), modes(except = TravelMode.WALK, drive = false))
        assertEquals(emptyList<TravelMode>(), modes(low = true))
        assertEquals(emptyList<TravelMode>(), modes(off = true))
        assertEquals(emptyList<TravelMode>(), modes(driving = true))
    }

    @Test fun aFreshDriveChangesTheScreenOnlyWhenAFigureDiffers() {
        assertTrue(sameFigures(listOf(route(1_500.0, 25_000.0)), listOf(route(1_520.0, 25_030.0))))
        assertFalse("a minute more", sameFigures(listOf(route(1_500.0)), listOf(route(1_580.0))))
        assertFalse("300 m longer", sameFigures(listOf(route(meters = 25_000.0)), listOf(route(meters = 25_300.0))))
        assertFalse("a route more", sameFigures(listOf(route()), listOf(route(), route(1_900.0))))
    }
}
