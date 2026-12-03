package app.vela.offline

import android.content.ContextWrapper
import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class MaxspeedOverlayStoreTest {
    private val davis = LatLng(38.55, -121.74)

    @Test
    fun regionCoversUsesBboxWhenNoPolygonLoaded() {
        val ca = MaxspeedOverlayStore.Region("us/california", "https://example.com/ca.pmtiles", 32.5, -124.5, 42.0, -114.1)
        assertTrue(ca.covers(davis))
        assertFalse(ca.covers(LatLng(45.5, -122.6)))
    }

    @Test
    fun antimeridianSpanningBboxDoesNotCoverDavisWithoutPolygon() {
        val ak = MaxspeedOverlayStore.Region("us/alaska", "https://example.com/ak.pmtiles", 51.0, -179.9, 71.5, 179.9)
        assertFalse(ak.covers(davis))
        assertFalse(ak.covers(LatLng(55.0, -121.74)))
    }

    @Test
    fun smallestAreaRegionSortsFirst() {
        val us = MaxspeedOverlayStore.Region("us", "https://example.com/us.pmtiles", 24.5, -125.0, 49.4, -66.9)
        val ca = MaxspeedOverlayStore.Region("us/california", "https://example.com/ca.pmtiles", 32.5, -124.5, 42.0, -114.1)
        val sorted = listOf(us, ca).filter { it.covers(davis) }.sortedBy { it.area() }
        assertEquals(listOf("us/california", "us"), sorted.map { it.id })
    }

    @Test
    fun sourceRefreshUpdatesImmediatelyWithCachedManifestAndHonorsRetryDelayOnFailure() {
        // Without a cached manifest, failed discovery waits the full 60 s retry window even when prevCenter moved.
        assertTrue(
            MaxspeedOverlayStore.shouldQuerySources(
                manifestReady = false,
                prevCenter = null,
                here = davis,
                lastTryMs = 0L,
                nowMs = 1_000L,
            ),
        )
        val movedWithinRetry = LatLng(38.58, -121.49) // Sacramento, inside Davis/Sacramento fixture box
        assertFalse(
            MaxspeedOverlayStore.shouldQuerySources(
                manifestReady = false,
                prevCenter = davis,
                here = movedWithinRetry,
                lastTryMs = 1_000L,
                nowMs = 60_999L,
            ),
        )
        assertTrue(
            MaxspeedOverlayStore.shouldQuerySources(
                manifestReady = false,
                prevCenter = davis,
                here = movedWithinRetry,
                lastTryMs = 1_000L,
                nowMs = 61_000L,
            ),
        )

        // Once the manifest is cached in memory, moving to another fix refreshes immediately (no 5 km threshold).
        val shortMove = LatLng(38.551, -121.740)
        assertTrue(
            MaxspeedOverlayStore.shouldQuerySources(
                manifestReady = true,
                prevCenter = davis,
                here = shortMove,
                lastTryMs = 1_000L,
                nowMs = 1_500L,
            ),
        )
        assertFalse(
            MaxspeedOverlayStore.shouldQuerySources(
                manifestReady = true,
                prevCenter = davis,
                here = davis,
                lastTryMs = 1_000L,
                nowMs = 1_500L,
            ),
        )
    }

    @Test
    fun cachedManifestDropsSourcesImmediatelyWhenCrossingOutOfCoverage() = runBlocking {
        val requests = AtomicInteger(0)
        val json = """{"regions":[{"id":"custom/davis","name":"Davis","url":"https://example.com/davis.pmtiles","sizeMb":1,"bbox":[38.50,-121.85,38.60,-121.65]}]}"""
        val http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                requests.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        val store = MaxspeedOverlayStore(ContextWrapper(null), http)
        assertFalse(store.hasManifest)

        val coveredUris = store.sourcesFor(davis, "https://example.com/manifest.json")
        assertTrue(store.hasManifest)
        assertEquals(listOf("pmtiles://https://example.com/davis.pmtiles"), coveredUris)

        val outsideSubBox = LatLng(38.5816, -121.4944) // Sacramento
        assertEquals(emptyList<String>(), store.sourcesFor(outsideSubBox, "https://example.com/manifest.json"))
        assertEquals(1, requests.get())
    }

    @Test
    fun sampledLimitResolutionAnchorsToSampledFixAndRejectsStaleDelayedResults() {
        val sampledAt = davis
        val nearbyFix = LatLng(38.5504, -121.7400) // ~44 m north, within 150 m
        val farFix = LatLng(38.5520, -121.7400) // ~222 m north, beyond 150 m

        // Anchors hit location to sampledAt (not latestHere).
        val fresh = MaxspeedOverlayStore.resolveLimitSample(
            sampledKmh = 50.0,
            sampledAt = sampledAt,
            latestHere = nearbyFix,
            prevKmh = null,
            prevHitAt = null,
            keepForGapAllowed = true,
            forgetM = 150.0,
        )
        assertEquals(50.0, fresh.kmh!!, 1e-6)
        assertEquals(sampledAt, fresh.hitLoc)

        // If the vehicle moved past forgetM while the streamed lookup blocked, the delayed sample is rejected.
        val stale = MaxspeedOverlayStore.resolveLimitSample(
            sampledKmh = 50.0,
            sampledAt = sampledAt,
            latestHere = farFix,
            prevKmh = 50.0,
            prevHitAt = sampledAt,
            keepForGapAllowed = true,
            forgetM = 150.0,
        )
        assertNull(stale.kmh)
        assertNull(stale.hitLoc)

        // Missed lookup retains previous limit up to 150 m from the sampled anchor and drops past 150 m.
        val retained = MaxspeedOverlayStore.resolveLimitSample(
            sampledKmh = null,
            sampledAt = nearbyFix,
            latestHere = nearbyFix,
            prevKmh = 50.0,
            prevHitAt = sampledAt,
            keepForGapAllowed = true,
            forgetM = 150.0,
        )
        assertEquals(50.0, retained.kmh!!, 1e-6)
        assertEquals(sampledAt, retained.hitLoc)

        val expired = MaxspeedOverlayStore.resolveLimitSample(
            sampledKmh = null,
            sampledAt = farFix,
            latestHere = farFix,
            prevKmh = 50.0,
            prevHitAt = sampledAt,
            keepForGapAllowed = true,
            forgetM = 150.0,
        )
        assertNull(expired.kmh)
        assertNull(expired.hitLoc)
    }
}
