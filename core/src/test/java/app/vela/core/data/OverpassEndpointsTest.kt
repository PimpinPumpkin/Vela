package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** `OverpassEndpoints.run` with the remote settings (SPEC 11, Community services): the off
 *  switch, the pushed mirrors, and the cooldown after every mirror refused. */
class OverpassEndpointsTest {
    private var now = 1_000_000L
    private val asked = mutableListOf<String>()

    /** A client whose every mirror answers [code] for its host; -1 is a network error. */
    private fun net(code: (String) -> Int) = OkHttpClient.Builder().addInterceptor { chain ->
        val host = chain.request().url.host
        asked += host
        val c = code(host)
        if (c < 0) throw java.io.IOException("unreachable")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(c).message("x")
            .body("""{"elements":[]}""".toResponseBody("application/json".toMediaType())).build()
    }.build()

    private fun use(vararg tuning: Pair<String, Double>, mirrors: List<String>? = null) {
        val c = Calibration.DEFAULT.copy(tuning = mapOf(*tuning)).let { if (mirrors != null) it.copy(overpassMirrors = mirrors) else it }
        OpenServiceDials.source = { c }
    }

    private fun run(http: OkHttpClient) = OverpassEndpoints.run(http, "node(1,2,3,4);out;") { "ok" }

    @Before fun setUp() {
        OverpassEndpoints.clock = { now }
        OverpassEndpoints.resetCooldown()
        use()
    }

    @After fun tearDown() {
        OverpassEndpoints.clock = { System.nanoTime() / 1_000_000 }
        OverpassEndpoints.resetCooldown()
        OpenServiceDials.source = { CalibrationStore.latest }
    }

    @Test fun theFirstMirrorThatAnswersIsUsed() {
        val http = net { if (it == "overpass-api.de") 504 else 200 }
        assertEquals("ok", run(http))
        assertEquals(listOf("overpass-api.de", "overpass.kumi.systems"), asked)
    }

    @Test fun offMakesNoRequestAndReadsAsAFailedFetch() {
        use("overpassOff" to 1.0)
        assertNull(run(net { 200 }))
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun pushedMirrorsAreTriedInTheirOrder() {
        use(mirrors = listOf("https://b.example.org/api/interpreter", "https://a.example.org/api/interpreter"))
        assertNull(run(net { 503 }))
        assertEquals(listOf("b.example.org", "a.example.org"), asked)
    }

    @Test fun everyMirrorRefusingStartsACooldown() {
        val http = net { if (it == "overpass.kumi.systems") 429 else 503 }
        assertNull(run(http))
        assertEquals(4, asked.size)
        // Inside the cooldown: nothing is asked, and the caller sees a failed fetch.
        now += 59_000
        assertNull(run(net { 200 }))
        assertEquals(4, asked.size)
        // After it: asked again.
        now += 1_000
        assertEquals("ok", run(net { 200 }))
        assertEquals(5, asked.size)
    }

    @Test fun aNetworkErrorOnAnyMirrorStartsNoCooldown() {
        assertNull(run(net { if (it == "maps.mail.ru") -1 else 503 }))
        assertEquals(4, asked.size)
        assertEquals("ok", run(net { 200 }))
        assertEquals(5, asked.size)
        // No mirror reachable at all is the phone's connection, not a refusal.
        assertNull(run(net { -1 }))
        assertEquals("ok", run(net { 200 }))
    }

    @Test fun anAnswerThatIsNotARefusalStartsNoCooldown() {
        assertNull(run(net { if (it == "overpass.private.coffee") 404 else 504 }))
        assertEquals("ok", run(net { 200 }))
        // A body that fails to parse is not a refusal either.
        asked.clear()
        assertNull(OverpassEndpoints.run(net { 200 }, "q") { throw IllegalStateException("bad body") })
        assertEquals(4, asked.size)
        assertEquals("ok", run(net { 200 }))
    }

    @Test fun theCooldownFollowsItsDialAndZeroTurnsItOff() {
        use("overpassCooldownSec" to 0.0)
        assertNull(run(net { 503 }))
        assertEquals("ok", run(net { 200 }))
        use("overpassCooldownSec" to 10.0)
        assertNull(run(net { 503 }))
        now += 9_999
        assertNull(run(net { 200 }))
        now += 1
        assertEquals("ok", run(net { 200 }))
    }
}
