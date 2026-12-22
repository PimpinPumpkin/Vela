package app.vela.core.fuel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

internal fun fuelFixture(name: String): String =
    checkNotNull(GasBuddyClientTest::class.java.getResource("/fuel/$name")) { "missing fixture $name" }.readText()

class GasBuddyClientTest {
    private val davis = fuelFixture("gb_davis.json")

    /** Scripted transport: [onPage] and [onGraphql] answer each call in order of arrival; every request is recorded. */
    private class Fake(
        val onPage: (Int) -> FuelHttpReply? = { FuelHttpReply(200, """<script>window.gbcsrf = "1.testtoken";</script>""") },
        val onGraphql: suspend (Int, FuelHttpRequest) -> FuelHttpReply?,
    ) : FuelHttp {
        val requests = ArrayList<FuelHttpRequest>()
        var pages = 0
        var posts = 0
        override suspend fun execute(req: FuelHttpRequest): FuelHttpReply? {
            requests += req
            return if (req.jsonBody == null) onPage(pages++) else onGraphql(posts++, req)
        }
    }

    private class Clock(var now: Long = 1_000_000L) : () -> Long {
        override fun invoke() = now
    }

    private fun ok() = FuelHttpReply(200, fuelFixture("gb_davis.json"))

    @Test fun `parses the Davis reply into stations with grades prices and times`() {
        val list = GasBuddyParser.parse(davis)!!
        assertEquals(8, list.size)
        val shell = list.first { it.id == "12052" }
        assertEquals("Shell", shell.name)
        assertEquals("Shell", shell.brand)
        assertEquals("1010 Olive Dr, Davis, CA 95616-4721", shell.address)
        assertEquals(38.5408, shell.location!!.lat, 0.001)
        assertEquals(listOf("Regular", "Midgrade", "Premium", "Diesel"), shell.grades.map { it.name })
        val reg = shell.regular!!
        assertEquals(5.39, reg.price, 1e-9)
        assertEquals(FuelUnit.PER_GALLON, reg.unit)
        assertEquals("USD", reg.currency)
        assertEquals("dollars_per_gallon", reg.rawUnit)
        assertEquals(java.time.Instant.parse("2026-11-28T06:53:23.891Z").toEpochMilli(), reg.postedEpochMs)
        assertEquals("$5.39", reg.format())
    }

    @Test fun `credit price wins and cash fills in when credit is missing or zero`() {
        val list = GasBuddyParser.parse(davis)!!
        assertEquals(5.59, list.first { it.id == "20837" }.regular!!.price, 1e-9) // credit 5.59, cash 5.29
        val arco = list.first { it.id == "19605" }
        assertEquals(5.45, arco.regular!!.price, 1e-9)
        assertNull(arco.grade("Midgrade")) // 0 means unknown
    }

    @Test fun `a station nobody priced keeps no grades`() {
        val s = GasBuddyParser.parse(davis)!!.first { it.id == "12593" }
        assertTrue(s.grades.isEmpty())
        assertNull(s.regular)
    }

    @Test fun `Canadian cents per litre become dollars per litre and keep the raw unit`() {
        val s = GasBuddyParser.parse(fuelFixture("gb_ca_synthetic.json"))!!.single()
        val reg = s.regular!!
        assertEquals(1.379, reg.price, 1e-9)
        assertEquals(FuelUnit.PER_LITER, reg.unit)
        assertEquals("CAD", reg.currency)
        assertEquals(137.9, reg.rawPrice, 0.0)
        assertEquals("cents_per_liter", reg.rawUnit)
        assertEquals("CA$1.38", reg.format())
        assertEquals("CA$1.379", reg.format(3))
        assertEquals(listOf("Regular", "Premium"), s.grades.map { it.name }) // diesel: cash 0, dropped
    }

    @Test fun `implausible prices and unknown units are dropped`() {
        val body = """{"data":{"locationBySearchTerm":{"stations":{"results":[
          {"id":"1","name":"A","priceUnit":"dollars_per_gallon","address":{"country":"US"},"prices":[{"longName":"Regular","credit":{"price":530.0}}]},
          {"id":"2","name":"B","priceUnit":"mystery","address":{"country":"US"},"prices":[{"longName":"Regular","credit":{"price":5.3}}]}]}}}}"""
        val list = GasBuddyParser.parse(body)!!
        assertEquals(2, list.size)
        assertTrue(list.all { it.grades.isEmpty() })
    }

    @Test fun `unusable bodies parse to null and an empty page parses to an empty list`() {
        assertNull(GasBuddyParser.parse("<html>challenge</html>"))
        assertNull(GasBuddyParser.parse("""{"errors":[{"message":"bad"}],"data":null}"""))
        assertEquals(
            emptyList<FuelStation>(),
            GasBuddyParser.parse("""{"data":{"locationBySearchTerm":{"stations":{"count":0,"results":[]}}}}"""),
        )
    }

    @Test fun `the token is fetched once and reused for later points`() = runBlocking {
        val http = Fake { _, _ -> ok() }
        val c = GasBuddyClient(http, Clock())
        assertEquals(8, c.stationsNear(38.5449, -121.7405).size)
        assertEquals(8, c.stationsNear(38.60, -121.60).size) // a different cell
        assertEquals(1, http.pages)
        assertEquals(2, http.posts)
        val post = http.requests.last()
        assertEquals("1.testtoken", post.headers["gbcsrf"])
        assertEquals("true", post.headers["apollo-require-preflight"])
        assertTrue(post.headers["User-Agent"]!!.startsWith("Mozilla/5.0"))
        assertTrue(post.jsonBody!!.contains("LocationBySearchTerm"))
        assertFalse(post.headers.keys.any { it.equals("Cookie", true) || it.equals("Authorization", true) })
        assertEquals(GasBuddyClient.PAGE_URL, http.requests.first().url)
    }

    @Test fun `a 403 refetches the token once and retries once`() = runBlocking {
        val http = Fake(onPage = { n -> FuelHttpReply(200, "window.gbcsrf = \"tok$n\";") }) { n, req ->
            if (n == 0) FuelHttpReply(403, null) else {
                assertEquals("tok1", req.headers["gbcsrf"])
                ok()
            }
        }
        val c = GasBuddyClient(http, Clock())
        assertEquals(8, c.stationsNear(38.5449, -121.7405).size)
        assertEquals(2, http.pages)
        assertEquals(2, http.posts)
        assertFalse(c.backingOff)
    }

    @Test fun `a 403 that survives the refresh starts a backoff`() = runBlocking {
        val http = Fake { _, _ -> FuelHttpReply(403, null) }
        val c = GasBuddyClient(http, Clock(), backoffBaseMs = 60_000)
        assertTrue(c.stationsNear(38.5449, -121.7405).isEmpty())
        assertTrue(c.backingOff)
        assertEquals(2, http.pages)
        assertEquals(2, http.posts)
    }

    @Test fun `while backing off nothing is sent and after the backoff the client tries again`() = runBlocking {
        val clock = Clock()
        var blocked = true
        val http = Fake { _, _ -> if (blocked) FuelHttpReply(429, null) else ok() }
        val c = GasBuddyClient(http, clock, backoffBaseMs = 60_000)
        assertTrue(c.stationsNear(38.5449, -121.7405).isEmpty())
        val sent = http.requests.size
        clock.now += 30_000
        assertTrue(c.stationsNear(38.5449, -121.7405).isEmpty())
        assertEquals(sent, http.requests.size)
        blocked = false
        clock.now += 31_000
        assertEquals(8, c.stationsNear(38.5449, -121.7405).size)
        assertFalse(c.backingOff)
    }

    @Test fun `503 on the token page also backs off and the backoff doubles while it keeps failing`() = runBlocking {
        val clock = Clock()
        val http = Fake(onPage = { FuelHttpReply(503, null) }) { _, _ -> ok() }
        val c = GasBuddyClient(http, clock, backoffBaseMs = 60_000)
        assertTrue(c.stationsNear(38.5, -121.7).isEmpty())
        assertTrue(c.backingOff)
        clock.now += 61_000
        assertFalse(c.backingOff)
        assertTrue(c.stationsNear(38.5, -121.7).isEmpty()) // second block: 120 s
        clock.now += 61_000
        assertTrue(c.backingOff)
        clock.now += 60_000
        assertFalse(c.backingOff)
    }

    @Test fun `answers are cached per cell for fifteen minutes`() = runBlocking {
        val clock = Clock()
        val http = Fake { _, _ -> ok() }
        val c = GasBuddyClient(http, clock)
        c.stationsNear(38.5449, -121.7405)
        c.stationsNear(38.5452, -121.7408) // same ~1 km cell
        assertEquals(1, http.posts)
        clock.now += 14 * 60_000
        c.stationsNear(38.5449, -121.7405)
        assertEquals(1, http.posts)
        clock.now += 2 * 60_000
        c.stationsNear(38.5449, -121.7405)
        assertEquals(2, http.posts)
    }

    @Test fun `failures are never cached and never thrown`() = runBlocking {
        val http = Fake { n, _ ->
            when (n) {
                0 -> null
                1 -> FuelHttpReply(200, "<html>nope</html>")
                else -> ok()
            }
        }
        val c = GasBuddyClient(http, Clock())
        assertTrue(c.stationsNear(38.5449, -121.7405).isEmpty())
        assertTrue(c.stationsNear(38.5449, -121.7405).isEmpty())
        assertFalse(c.backingOff)
        assertEquals(8, c.stationsNear(38.5449, -121.7405).size)
        assertTrue(c.stationsNear(Double.NaN, 0.0).isEmpty())
        assertTrue(c.stationsNear(95.0, 0.0).isEmpty())
    }

    @Test fun `a slow server times out into an empty list`() = runBlocking {
        val http = Fake { _, _ ->
            delay(5_000)
            ok()
        }
        val c = GasBuddyClient(http, Clock(), timeoutMs = 50)
        assertTrue(c.stationsNear(38.5449, -121.7405).isEmpty())
    }

    @Test fun `cancellation is rethrown`() {
        val http = Fake { _, _ -> throw CancellationException("stop") }
        val c = GasBuddyClient(http, Clock())
        try {
            runBlocking { c.stationsNear(38.5449, -121.7405) }
            fail("expected cancellation")
        } catch (e: CancellationException) {
            assertNotNull(e)
        }
    }

    @Test fun `any other exception from the transport becomes an empty list`() = runBlocking {
        val http = Fake { _, _ -> error("boom") }
        assertTrue(GasBuddyClient(http, Clock()).stationsNear(38.5449, -121.7405).isEmpty())
    }
}
