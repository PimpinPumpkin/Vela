package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Home / Work travel time on the search page: when to ask, what the second line says, when a result is stale. */
class HomeEtaTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)
    // About 100 m from Davis, and about 400 m.
    private val nearDavis = LatLng(38.5458, -121.7405)
    private val farishDavis = LatLng(38.5485, -121.7405)
    private val now = 1_000_000L

    private fun decide(
        start: LatLng? = davis, place: LatLng = sacramento, lowData: Boolean = false, mode: TravelMode = TravelMode.DRIVE,
        offline: Boolean = false, cached: HomeEtaResult? = null, covered: Boolean = false,
    ) = homeEtaDecision(start, place, mode, lowData, offline, cached, now, covered)

    @Test fun asksWhenAwayAndNothingCached() = assertEquals(HomeEtaAsk.ROUTE, decide())

    @Test fun noFixSkips() = assertEquals(HomeEtaAsk.SKIP, decide(start = null))

    @Test fun withinTwoHundredMetersSkips() = assertEquals(HomeEtaAsk.SKIP, decide(start = nearDavis, place = davis))

    @Test fun freshCachedResultIsReused() {
        val r = HomeEtaResult(900.0, davis, sacramento, now - 60_000)
        assertEquals(HomeEtaAsk.USE_CACHED, decide(cached = r))
    }

    @Test fun cachedResultReusedWithin300mAndAskedAgainBeyond() {
        val close = HomeEtaResult(900.0, nearDavis, sacramento, now - 60_000)
        assertEquals(HomeEtaAsk.USE_CACHED, decide(cached = close))
        val far = HomeEtaResult(900.0, farishDavis, sacramento, now - 60_000)
        assertEquals(HomeEtaAsk.ROUTE, decide(cached = far))
    }

    @Test fun staleCachedResultAsksAgain() {
        val r = HomeEtaResult(900.0, davis, sacramento, now - HomeEtaRules.FRESH_MS - 1)
        assertEquals(HomeEtaAsk.ROUTE, decide(cached = r))
    }

    @Test fun lowDataAndOfflineUseOfflineRouterOnlyWhenCovered() {
        for (case in 0..1) {
            val lowData = case == 0; val offline = case == 1
            assertEquals(HomeEtaAsk.OFFLINE, decide(lowData = lowData, offline = offline, covered = true))
            assertEquals(HomeEtaAsk.SKIP, decide(lowData = lowData, offline = offline, covered = false))
        }
    }

    @Test fun publicTransportHasNoOneTime() = assertEquals(HomeEtaAsk.SKIP, decide(mode = TravelMode.TRANSIT))

    @Test fun theTimeWearsTheRouteListsTrafficColors() {
        assertEquals(app.vela.ui.SheetPalette.TrafficRed, homeEtaColor(app.vela.core.model.TrafficGrade.HEAVY, true))
        assertEquals(app.vela.ui.SheetPalette.TrafficAmber, homeEtaColor(app.vela.core.model.TrafficGrade.MODERATE, false))
        assertNull(homeEtaColor(null, true))
    }

    @Test fun subtitleTimeAddressAndUnset() {
        assertEquals("12 min", homeEtaSubtitle(true, "1 Main St", "Home", "Set location", 720.0))
        assertEquals("1 h 5 min", homeEtaSubtitle(true, "1 Main St", "Home", "Set location", 3900.0))
        assertEquals("1 Main St", homeEtaSubtitle(true, "1 Main St", "Home", "Set location", null))
        assertEquals("Davis Station", homeEtaSubtitle(true, null, "Davis Station", "Set location", null))
        assertEquals("Set location", homeEtaSubtitle(false, null, null, "Set location", 720.0))
    }

    @Test fun staleResultIsNotShownAsCurrent() {
        val r = HomeEtaResult(720.0, davis, sacramento, now)
        assertEquals(720.0, homeEtaShownSeconds(r, sacramento, davis, now + 4 * 60_000)!!, 0.0)
        assertNull(homeEtaShownSeconds(r, sacramento, davis, now + HomeEtaRules.FRESH_MS))
        assertNull(homeEtaShownSeconds(r, sacramento, davis, now + 6 * 60_000))
    }

    @Test fun resultForAnotherPlaceOrWhenArrivedIsNotShown() {
        val r = HomeEtaResult(720.0, davis, sacramento, now)
        assertNull(homeEtaShownSeconds(r, davis, davis, now))
        assertNull(homeEtaShownSeconds(r, sacramento, LatLng(38.5817, -121.4945), now))
        assertNull(homeEtaShownSeconds(null, sacramento, davis, now))
    }

    @Test fun freshnessNeedsSamePlaceAndNoClockGoingBack() {
        val r = HomeEtaResult(720.0, davis, sacramento, now)
        assertTrue(homeEtaFresh(r, davis, sacramento, now))
        assertFalse(homeEtaFresh(r, davis, davis, now))
        assertFalse(homeEtaFresh(r, davis, sacramento, now - 1))
        assertFalse(homeEtaFresh(r, null, sacramento, now))
    }

    private val result = HomeEtaResult(720.0, davis, sacramento, now, app.vela.core.model.TrafficGrade.HEAVY)

    @Test fun chipShowsOnlyWithHomeFixFarAndFreshTime() {
        assertTrue(homeEtaChipShown(result, sacramento, davis, now + 1000))
        assertFalse(homeEtaChipShown(result, null, davis, now))
        assertFalse(homeEtaChipShown(result, sacramento, null, now))
        assertFalse(homeEtaChipShown(null, sacramento, davis, now))
        assertFalse(homeEtaChipShown(result, sacramento, LatLng(38.5817, -121.4945), now))
        assertFalse(homeEtaChipShown(result, sacramento, davis, now + HomeEtaRules.FRESH_MS))
    }

    private fun ask(
        visible: Boolean = true, foreground: Boolean = true, here: LatLng? = davis, last: HomeEtaResult? = null,
        session: Boolean = true, lastAsk: Long? = null, at: Long = now,
    ) = homeEtaChipShouldAsk(visible, foreground, here, sacramento, last, session, lastAsk, at)

    @Test fun chipNeverAsksWhenHiddenBackgroundedOrNearHome() {
        assertFalse(ask(visible = false, session = false))
        assertFalse(ask(foreground = false, session = false))
        assertFalse(ask(here = null, session = false))
        assertFalse(ask(here = LatLng(38.5817, -121.4945), session = false))
    }

    @Test fun chipAsksOncePerSessionStartThenOnlyWhenOldAndMovedOrVeryOld() {
        assertTrue(ask(session = false))
        val r = result.copy(atMs = now)
        assertFalse(ask(last = r, at = now + 4 * 60_000))
        assertFalse(ask(last = r, at = now + 6 * 60_000))
        assertTrue(ask(last = r, here = LatLng(38.60, -121.74), at = now + 6 * 60_000))
        assertTrue(ask(last = r, at = now + 11 * 60_000))
        assertTrue(ask(last = null, at = now))
    }

    @Test fun chipNeverAsksTwiceWithinFiveMinutesSoAtMostTwelveAnHour() {
        assertFalse(ask(session = false, lastAsk = now - 60_000))
        assertFalse(ask(last = result.copy(atMs = now - 11 * 60_000), lastAsk = now - HomeEtaRules.FRESH_MS + 1))
        // A user who moves 300 m+ every time: the first ask is allowed 5 minutes after the last, so 12 in an hour at most.
        var lastAsk: Long? = null
        var count = 0
        var t = now
        var res: HomeEtaResult? = null
        var x = 38.54
        repeat(3600) { sec ->
            t = now + sec * 1000L
            x += 0.00005 // about 5.5 m a second, over 300 m in a minute
            val here = LatLng(x, -121.74)
            if (homeEtaChipShouldAsk(true, true, here, sacramento, res, true, lastAsk, t)) {
                count++; lastAsk = t; res = HomeEtaResult(600.0, here, sacramento, t)
            }
        }
        assertTrue("asks in an hour: $count", count <= 12)
    }
}
