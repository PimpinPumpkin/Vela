package app.vela.core.data

import app.vela.core.model.LatLng
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class PhotonRestTest {
    private var now = 1_000_000L
    private var calls = 0
    private val davis = LatLng(38.5449, -121.7405)

    @Before fun setUp() { PhotonGeocoder.Rest.clock = { now }; PhotonGeocoder.Rest.end() }
    @After fun tearDown() { PhotonGeocoder.Rest.clock = { System.nanoTime() / 1_000_000 }; PhotonGeocoder.Rest.end() }

    private fun client(code: Int = 200, fail: java.io.IOException? = null) = OkHttpClient.Builder().addInterceptor { chain ->
        calls++
        fail?.let { throw it }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("m").body("{\"features\":[]}".toResponseBody(null)).build()
    }.build()

    private fun ask(http: OkHttpClient) = PhotonGeocoder.suggest(http, "200 F Street", davis)

    @Test fun aRefusalLeavesTheServerAloneForTwoMinutes() {
        val http = client(429)
        ask(http)
        ask(http)
        assertEquals(1, calls)
        now += PhotonGeocoder.Rest.MS
        ask(http)
        assertEquals(2, calls)
    }

    @Test fun aFailingServerAndATimeoutDoTheSame() {
        ask(client(503))
        assertTrue(PhotonGeocoder.Rest.on())
        PhotonGeocoder.Rest.end()
        ask(client(fail = SocketTimeoutException("timeout")))
        assertTrue(PhotonGeocoder.Rest.on())
    }

    @Test fun anAnswerABadQuestionOrNoNetworkDoNot() {
        ask(client(200))
        ask(client(400))
        ask(client(fail = UnknownHostException("photon.komoot.io")))
        ask(client(fail = java.io.InterruptedIOException("interrupted")))
        assertFalse(PhotonGeocoder.Rest.on())
        assertEquals(4, calls)
    }
}
