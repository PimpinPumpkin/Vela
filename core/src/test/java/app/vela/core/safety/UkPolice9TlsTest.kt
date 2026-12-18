package app.vela.core.safety

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

/** data.police.uk is TLS 1.3 only; Android 9 has no TLS 1.3, so those phones route it through the app transport (sp-ukpolice9-1130). */
class UkPolice9TlsTest {
    private fun answer(chain: Interceptor.Chain, who: String): Response =
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
            .body(who.toResponseBody(null)).build()

    private fun client(lacks: Boolean, transport: Interceptor?) = OkHttpClient.Builder()
        .addInterceptor(OkHttpSafetyHttp.tls13Carrier({ lacks }, { transport }))
        .addInterceptor { chain -> answer(chain, "okhttp") } // stands for the platform network stack
        .build()

    private fun body(c: OkHttpClient, url: String) = c.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.string() }

    private val uk = "https://data.police.uk/api/crime-last-updated"
    private val cronet = Interceptor { chain -> answer(chain, "cronet") }

    @Test fun `old platform sends the TLS 1_3 only host through the app transport`() {
        assertEquals("cronet", body(client(true, cronet), uk))
    }

    @Test fun `new platform and other hosts stay on OkHttp`() {
        assertEquals("okhttp", body(client(false, cronet), uk))
        assertEquals("okhttp", body(client(true, cronet), "https://api.example.org/x"))
    }

    @Test fun `no transport or a transport that fails before answering falls back to OkHttp`() {
        assertEquals("okhttp", body(client(true, null), uk))
        assertEquals("okhttp", body(client(true, Interceptor { throw IOException("cronet unavailable") }), uk))
    }
}
