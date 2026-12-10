package app.vela.ui.map

import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapAskDialsTest {
    private fun with(vararg kv: Pair<String, Double>): TuneRead = { key, def -> mapOf(*kv)[key] ?: def }
    private val none = with()

    @Test fun withNoDialTheCompiledValuesHold() {
        assertEquals(14.0, AmbientDials.minZoom(none), 0.0)
        assertEquals(180.0, AmbientDials.moveM(none), 0.0)
        assertEquals(0.8, AmbientDials.zoomDelta(none), 0.0)
        assertEquals(300L, AmbientDials.settleMs(none))
        assertEquals(1_500L, AmbientDials.bothSettleMs(none))
        assertEquals(180_000L, AmbientDials.freshMs(none))
        assertTrue(AmbientDials.prefetch(none))
        assertEquals(320L, SuggestDials.debounceMs(none))
        assertEquals(2, SuggestDials.minChars(none))
        TravelMode.entries.forEach { assertTrue(ModeEtaDials.on(it, none)) }
        assertEquals(MapViewModel.PHOTOS_CACHE_MS, PlaceCacheDials.photosMs(none))
        assertEquals(MapViewModel.REVIEWS_CACHE_MS, PlaceCacheDials.reviewsMs(none))
        assertEquals(MapViewModel.DETAILS_CACHE_MS, PlaceCacheDials.detailsMs(none))
        assertEquals(MapViewModel.TAKEOUT_LOOKUP_GAP_MS, TakeoutDials.gapMs(none))
    }

    @Test fun theAppsOwnLookupGivesTheDefaultsWithNoBundle() {
        assertEquals(14.0, AmbientDials.minZoom(), 0.0)
        assertEquals(320L, SuggestDials.debounceMs())
        assertTrue(ModeEtaDials.on(TravelMode.TRANSIT))
        assertEquals(MapViewModel.DETAILS_CACHE_MS, PlaceCacheDials.detailsMs())
        assertEquals(400L, TakeoutDials.gapMs())
    }

    @Test fun aPushedDialMovesItsValue() {
        val t = with(
            "ambientMinZoom" to 15.0, "ambientMoveM" to 400.0, "ambientZoomDelta" to 1.2, "ambientSettleMs" to 600.0,
            "ambientBothSettleMs" to 2500.0, "ambientFreshSec" to 600.0, "ambientPrefetch" to 0.0,
            "suggestDebounceMs" to 500.0, "suggestMinChars" to 3.0, "modeEtaTransit" to 0.0,
            "photosCacheSec" to 3600.0, "reviewsCacheSec" to 7200.0, "detailsCacheSec" to 300.0, "takeoutGapMs" to 1000.0,
        )
        assertEquals(15.0, AmbientDials.minZoom(t), 0.0)
        assertEquals(400.0, AmbientDials.moveM(t), 0.0)
        assertEquals(1.2, AmbientDials.zoomDelta(t), 0.0)
        assertEquals(600L, AmbientDials.settleMs(t))
        assertEquals(2_500L, AmbientDials.bothSettleMs(t))
        assertEquals(600_000L, AmbientDials.freshMs(t))
        assertFalse(AmbientDials.prefetch(t))
        assertEquals(500L, SuggestDials.debounceMs(t))
        assertEquals(3, SuggestDials.minChars(t))
        assertFalse(ModeEtaDials.on(TravelMode.TRANSIT, t))
        assertTrue(ModeEtaDials.on(TravelMode.WALK, t))
        assertEquals(3_600_000L, PlaceCacheDials.photosMs(t))
        assertEquals(7_200_000L, PlaceCacheDials.reviewsMs(t))
        assertEquals(300_000L, PlaceCacheDials.detailsMs(t))
        assertEquals(1_000L, TakeoutDials.gapMs(t))
    }

    @Test fun aBadPushIsClamped() {
        val low = with(
            "ambientMinZoom" to 0.0, "ambientMoveM" to 0.0, "ambientZoomDelta" to 0.0, "ambientSettleMs" to 0.0,
            "ambientBothSettleMs" to 0.0, "ambientFreshSec" to -60.0, "suggestDebounceMs" to 0.0, "suggestMinChars" to 0.0,
            "photosCacheSec" to 0.0, "reviewsCacheSec" to 0.0, "detailsCacheSec" to 0.0, "takeoutGapMs" to 0.0,
        )
        assertEquals(13.0, AmbientDials.minZoom(low), 0.0)
        assertEquals(50.0, AmbientDials.moveM(low), 0.0)
        assertEquals(0.3, AmbientDials.zoomDelta(low), 0.0)
        assertEquals(100L, AmbientDials.settleMs(low))
        assertEquals(300L, AmbientDials.bothSettleMs(low))
        assertEquals(0L, AmbientDials.freshMs(low))
        assertEquals(150L, SuggestDials.debounceMs(low))
        assertEquals(2, SuggestDials.minChars(low))
        assertEquals(60_000L, PlaceCacheDials.photosMs(low))
        assertEquals(60_000L, PlaceCacheDials.reviewsMs(low))
        assertEquals(60_000L, PlaceCacheDials.detailsMs(low))
        assertEquals(250L, TakeoutDials.gapMs(low))
        val high = with(
            "ambientMinZoom" to 30.0, "ambientMoveM" to 1e9, "ambientZoomDelta" to 1e9, "ambientSettleMs" to 1e9,
            "ambientBothSettleMs" to 1e9, "ambientFreshSec" to 1e9, "suggestDebounceMs" to 1e9, "suggestMinChars" to 1e9,
            "photosCacheSec" to 1e9, "reviewsCacheSec" to 1e9, "detailsCacheSec" to 1e9, "takeoutGapMs" to 1e9,
        )
        assertEquals(17.0, AmbientDials.minZoom(high), 0.0)
        assertEquals(2000.0, AmbientDials.moveM(high), 0.0)
        assertEquals(3.0, AmbientDials.zoomDelta(high), 0.0)
        assertEquals(3000L, AmbientDials.settleMs(high))
        assertEquals(5000L, AmbientDials.bothSettleMs(high))
        assertEquals(1_800_000L, AmbientDials.freshMs(high))
        assertEquals(1500L, SuggestDials.debounceMs(high))
        assertEquals(5, SuggestDials.minChars(high))
        assertEquals(86_400_000L, PlaceCacheDials.photosMs(high))
        assertEquals(86_400_000L, PlaceCacheDials.reviewsMs(high))
        assertEquals(86_400_000L, PlaceCacheDials.detailsMs(high))
        assertEquals(5000L, TakeoutDials.gapMs(high))
    }

    @Test fun aValueThatIsNotANumberIsTheDefault() {
        val nan = with(
            "ambientMinZoom" to Double.NaN, "ambientMoveM" to Double.POSITIVE_INFINITY, "ambientFreshSec" to Double.NaN,
            "ambientPrefetch" to Double.NaN, "suggestDebounceMs" to Double.NaN, "suggestMinChars" to Double.NaN,
            "modeEtaDrive" to Double.NaN, "detailsCacheSec" to Double.NEGATIVE_INFINITY, "takeoutGapMs" to Double.NaN,
        )
        assertEquals(14.0, AmbientDials.minZoom(nan), 0.0)
        assertEquals(180.0, AmbientDials.moveM(nan), 0.0)
        assertEquals(180_000L, AmbientDials.freshMs(nan))
        assertTrue(AmbientDials.prefetch(nan))
        assertEquals(320L, SuggestDials.debounceMs(nan))
        assertEquals(2, SuggestDials.minChars(nan))
        assertTrue(ModeEtaDials.on(TravelMode.DRIVE, nan))
        assertEquals(MapViewModel.DETAILS_CACHE_MS, PlaceCacheDials.detailsMs(nan))
        assertEquals(400L, TakeoutDials.gapMs(nan))
    }
}
