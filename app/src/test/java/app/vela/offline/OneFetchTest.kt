package app.vela.offline

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Two askers of one tile, one download. No network: the last interceptor answers. */
class OneFetchTest {
    private val tile = "https://tiles.openfreemap.org/planet/20261220_080001_pt/14/2651/6287.pbf"

    private fun client(served: AtomicInteger, asked: CountDownLatch, answer: CountDownLatch, code: Int) = OkHttpClient.Builder()
        .addInterceptor(OneFetch(waitMs = 5_000L))
        .addInterceptor { chain ->
            served.incrementAndGet()
            asked.countDown()
            answer.await(5, TimeUnit.SECONDS)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body("tile".toByteArray().toResponseBody(null)).build()
        }.build()

    private fun both(url: String, code: Int = 200): Pair<Int, List<String>> {
        val served = AtomicInteger()
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val http = client(served, asked, answer, code)
        val bodies = java.util.Collections.synchronizedList(ArrayList<String>())
        fun ask() = thread { http.newCall(Request.Builder().url(url).build()).execute().use { bodies += it.peekBody(1_000).string() } }
        val first = ask()
        asked.await(5, TimeUnit.SECONDS)
        val second = ask()
        Thread.sleep(300) // the second is waiting by now
        answer.countDown()
        first.join(10_000)
        second.join(10_000)
        return served.get() to bodies.toList()
    }

    @Test fun `a tile asked for twice at once is fetched once`() {
        val (served, bodies) = both(tile)
        assertEquals(1, served)
        assertEquals(listOf("tile", "tile"), bodies)
    }

    @Test fun `an error is not handed on`() = assertEquals(2, both(tile, code = 503).first)

    @Test fun `other addresses are left alone`() = assertEquals(2, both("https://tiles.openfreemap.org/planet").first)
}
