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
import kotlin.concurrent.thread

/** The order of downloads. No network: the last interceptor answers, the street tile when told to. */
class StreetsBeforeNamesTest {
    private val street = "https://tiles.openfreemap.org/planet/20261220_080001_pt/14/2651/6287.pbf"
    private val places = "https://example.org/places.pmtiles"
    private val letters = "https://example.org/fonts/Noto/0-255.pbf"

    /** The order in which the answers were asked of the server while a street tile was on its way. */
    private fun order(other: String): List<String> {
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        val streetAsked = CountDownLatch(1)
        val streetAnswer = CountDownLatch(1)
        val http = OkHttpClient.Builder()
            .addInterceptor(StreetsBeforeNames(waitMs = 5_000L, stepMs = 10L))
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url == street) {
                    streetAsked.countDown()
                    streetAnswer.await(5, TimeUnit.SECONDS)
                    order += "street done"
                } else {
                    order += "other asked"
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("x")
                    .body(ByteArray(0).toResponseBody(null)).build()
            }.build()
        fun ask(url: String) = thread { http.newCall(Request.Builder().url(url).build()).execute().close() }
        val first = ask(street)
        streetAsked.await(5, TimeUnit.SECONDS)
        val second = ask(other)
        Thread.sleep(300)
        streetAnswer.countDown()
        first.join(10_000)
        second.join(10_000)
        return order.toList()
    }

    @Test fun `places wait for the street tile`() = assertEquals(listOf("street done", "other asked"), order(places))

    @Test fun `letters do not`() = assertEquals(listOf("other asked", "street done"), order(letters))
}
