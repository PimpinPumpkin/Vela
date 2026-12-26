package app.vela.core.indoor

import app.vela.core.model.LatLng
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class IndoorRepositoryTest {
    private val at = LatLng(38.5444384, -121.7402785)
    private val nearby = LatLng(38.5445000, -121.7405000) // same venue, another spot
    private val elsewhere = LatLng(38.5000, -121.5000)
    private val day = 24L * 3600 * 1000

    private lateinit var dir: File
    private var now = 1_000_000_000_000L
    private var online = true
    private var lowData = false
    private val calls = AtomicInteger()
    private var script: () -> IndoorFetch = { IndoorFetch.Done(venue) }

    private val venue: IndoorVenue by lazy {
        val text = javaClass.classLoader!!.getResourceAsStream("indoor/venue_davis.json")!!.use { String(it.readBytes()) }
        IndoorParser.parse(ByteArrayInputStream(text.toByteArray()), at.lat, at.lng, "US")!!
    }

    @Before fun setUp() { dir = Files.createTempDirectory("indoor-cache").toFile() }

    @After fun tearDown() { dir.deleteRecursively() }

    private fun repo(gap: Long = 0L) = IndoorRepository(
        dir = dir,
        fetcher = { _, _, _ -> calls.incrementAndGet(); script() },
        isOnline = { online },
        lowData = { lowData },
        countryOf = { _, _ -> "US" },
        clock = { now },
        minGapMs = gap,
    )

    @Test fun firstViewFetchesOnceThenServesMemory() = runBlocking {
        val r = repo()
        val v = r.venueAt(at.lat, at.lng)
        assertNotNull(v)
        assertEquals("w900001", v!!.id)
        assertEquals(1, calls.get())
        // another point inside the same venue: no second request
        assertEquals("w900001", r.venueAt(nearby.lat, nearby.lng)!!.id)
        assertEquals(1, calls.get())
    }

    @Test fun diskCacheSurvivesARestartAndExpiresAfterThirtyDays() = runBlocking {
        repo().venueAt(at.lat, at.lng)
        assertEquals(1, calls.get())
        // a new process: same directory, empty memory
        val reopened = repo().venueAt(nearby.lat, nearby.lng)!!
        assertEquals(1, calls.get())
        assertEquals(venue.levels.map { it.ref }, reopened.levels.map { it.ref })
        assertEquals(venue.entrances, reopened.entrances) // the whole model round-trips through the file
        assertEquals(venue, reopened)
        now += 29 * day
        repo().venueAt(at.lat, at.lng)
        assertEquals(1, calls.get())
        now += 2 * day // 31 days after the fetch
        repo().venueAt(at.lat, at.lng)
        assertEquals(2, calls.get())
    }

    @Test fun aPointOutsideTheCachedVenueAsksAgain() = runBlocking {
        val r = repo()
        r.venueAt(at.lat, at.lng)
        script = { IndoorFetch.Done(null) }
        assertNull(r.venueAt(elsewhere.lat, elsewhere.lng))
        assertEquals(2, calls.get())
    }

    @Test fun noVenueIsRememberedForAWeekButNotForever() = runBlocking {
        script = { IndoorFetch.Done(null) }
        val r = repo()
        assertEquals(IndoorLookup.None, r.lookup(elsewhere.lat, elsewhere.lng))
        assertEquals(IndoorLookup.None, r.lookup(elsewhere.lat, elsewhere.lng))
        assertEquals(1, calls.get())
        assertEquals(IndoorLookup.None, repo().lookup(elsewhere.lat, elsewhere.lng)) // from disk
        assertEquals(1, calls.get())
        now += 8 * day
        repo().lookup(elsewhere.lat, elsewhere.lng)
        assertEquals(2, calls.get())
    }

    @Test fun offlineAndLowDataNeverTouchTheNetworkButServeTheCache() = runBlocking {
        online = false
        val r = repo()
        assertEquals(IndoorLookup.Unavailable(IndoorLookup.Reason.OFFLINE), r.lookup(at.lat, at.lng))
        online = true; lowData = true
        assertEquals(IndoorLookup.Unavailable(IndoorLookup.Reason.LOW_DATA), r.lookup(at.lat, at.lng))
        assertEquals(0, calls.get())
        lowData = false
        assertTrue(r.lookup(at.lat, at.lng) is IndoorLookup.Found)
        assertEquals(1, calls.get())
        online = false; lowData = true
        assertTrue("cached venue is served offline", repo().lookup(nearby.lat, nearby.lng) is IndoorLookup.Found)
        assertEquals(1, calls.get())
    }

    @Test fun failureBacksOffExponentiallyAndIsNeverCachedAsNoVenue() = runBlocking {
        script = { IndoorFetch.Failed() }
        val r = repo()
        assertEquals(IndoorLookup.Unavailable(IndoorLookup.Reason.FAILED), r.lookup(at.lat, at.lng))
        assertEquals(1, calls.get())
        // inside the 30 s window: gated, no request
        now += 29_000
        assertEquals(IndoorLookup.Unavailable(IndoorLookup.Reason.BACKOFF), r.lookup(at.lat, at.lng))
        assertEquals(1, calls.get())
        // after it: asks again, fails again, the window doubles to 60 s
        now += 2_000
        r.lookup(at.lat, at.lng)
        assertEquals(2, calls.get())
        now += 59_000
        assertEquals(IndoorLookup.Unavailable(IndoorLookup.Reason.BACKOFF), r.lookup(at.lat, at.lng))
        now += 2_000
        script = { IndoorFetch.Done(venue) }
        assertTrue(r.lookup(at.lat, at.lng) is IndoorLookup.Found) // recovered: a failure was never a "none"
        assertEquals(3, calls.get())
        // success resets the ladder
        script = { IndoorFetch.Failed() }
        now += 1
        r.lookup(elsewhere.lat, elsewhere.lng)
        now += 31_000
        assertEquals(IndoorLookup.Unavailable(IndoorLookup.Reason.FAILED), r.lookup(elsewhere.lat, elsewhere.lng))
    }

    @Test fun retryAfterFromAThrottleWins() = runBlocking {
        script = { IndoorFetch.Failed(retryAfterMs = 120_000) }
        val r = repo()
        r.lookup(at.lat, at.lng)
        now += 100_000
        assertEquals(IndoorLookup.Unavailable(IndoorLookup.Reason.BACKOFF), r.lookup(at.lat, at.lng))
        now += 21_000
        script = { IndoorFetch.Done(venue) }
        assertTrue(r.lookup(at.lat, at.lng) is IndoorLookup.Found)
    }

    @Test fun backoffIsCappedAtFifteenMinutes() = runBlocking {
        script = { IndoorFetch.Failed(retryAfterMs = 24L * 3600 * 1000) }
        val r = repo()
        r.lookup(at.lat, at.lng)
        now += 16 * 60_000
        script = { IndoorFetch.Done(venue) }
        assertTrue(r.lookup(at.lat, at.lng) is IndoorLookup.Found)
    }

    @Test fun anOversizedReplyIsNotRetried() = runBlocking {
        script = { IndoorFetch.TooLarge }
        val r = repo()
        assertEquals(IndoorLookup.Unavailable(IndoorLookup.Reason.TOO_LARGE), r.lookup(at.lat, at.lng))
        assertEquals(IndoorLookup.None, r.lookup(at.lat, at.lng))
        assertEquals(1, calls.get())
    }

    @Test fun onlyOneRequestIsInFlightAndTheSecondCallerHitsTheCache() = runBlocking {
        val active = AtomicInteger(); val peak = AtomicInteger()
        script = {
            val n = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, n) }
            Thread.sleep(150)
            active.decrementAndGet()
            IndoorFetch.Done(venue)
        }
        val r = repo()
        val got = coroutineScope {
            listOf(
                async { r.lookup(at.lat, at.lng) },
                async { r.lookup(nearby.lat, nearby.lng) },
                async { r.lookup(at.lat, at.lng) },
            ).awaitAll()
        }
        assertTrue(got.all { it is IndoorLookup.Found })
        assertEquals(1, calls.get())
        assertEquals(1, peak.get())
    }

    @Test fun distinctVenuesAreSerialized() = runBlocking {
        val active = AtomicInteger(); val peak = AtomicInteger()
        script = {
            val n = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, n) }
            Thread.sleep(60)
            active.decrementAndGet()
            IndoorFetch.Done(null)
        }
        val r = repo()
        coroutineScope {
            listOf(
                async { r.lookup(38.50, -121.50) },
                async { r.lookup(38.60, -121.60) },
                async { r.lookup(38.70, -121.70) },
            ).awaitAll()
        }
        assertEquals(3, calls.get())
        assertEquals(1, peak.get())
    }

    @Test fun corruptCacheFilesAreIgnored() = runBlocking {
        repo().venueAt(at.lat, at.lng)
        File(dir, "index.json").writeText("{ not json")
        File(dir, "v_w900001.json").writeText("garbage")
        assertNotNull(repo().venueAt(at.lat, at.lng))
        assertEquals(2, calls.get())
    }

    @Test fun diskKeepsAtMostFortyVenues() = runBlocking {
        script = {
            // a tiny distinct venue per call
            val i = calls.get()
            val o = listOf(LatLng(38.0 + i, -121.0), LatLng(38.0 + i, -120.99), LatLng(38.01 + i, -120.99), LatLng(38.01 + i, -121.0))
            IndoorFetch.Done(IndoorVenue("w$i", null, o, emptyList(), listOf(Entrance(o[0], EntranceKind.MAIN, 0.0))))
        }
        val r = repo()
        for (i in 1..45) { now += 1000; r.lookup(38.005 + i, -120.995) }
        val files = dir.listFiles { f -> f.name.startsWith("v_") && f.name.endsWith(".json") }!!
        assertEquals(IndoorRepository.MAX_DISK_VENUES, files.size)
        assertFalse(File(dir, "v_w1.json").exists()) // the oldest went first
        assertTrue(File(dir, "v_w45.json").exists())
    }

    @Test fun cellKeysAreAbout100Meters() {
        assertEquals(IndoorRepository.cellOf(LatLng(38.5441, -121.7401)), IndoorRepository.cellOf(LatLng(38.5449, -121.7409)))
        assertFalse(IndoorRepository.cellOf(LatLng(38.5441, -121.7401)) == IndoorRepository.cellOf(LatLng(38.5461, -121.7401)))
    }
}
