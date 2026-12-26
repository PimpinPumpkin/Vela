package app.vela.core.data

import app.vela.core.hazard.HazardPolicy
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Environment Canada is two requests (warnings, watches): watches alone must never stand in for the list. */
class HazardClientEcccTest {
    private fun body(type: String) = """{"features":[{"id":"$type","properties":{"alert_type":"$type","alert_name_en":"rainfall $type"},
        "geometry":{"type":"Polygon","coordinates":[[[-80.0,50.0],[-79.0,50.0],[-79.0,51.0],[-80.0,50.0]]]}}]}"""

    /** Answers each request by its address; null is an HTTP 500. */
    private fun client(answer: (String) -> String?): OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val text = answer(chain.request().url.toString())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(if (text == null) 500 else 200).message("x")
            .body((text ?: "").toResponseBody("application/json".toMediaType()))
            .build()
    }).build()

    private val areas = listOf(HazardPolicy.Box(50.0, -80.0, 51.0, -79.0))

    private fun ids(http: OkHttpClient) = HazardClient.fetchEccc(http, french = false, areas = areas)?.map { it.id }

    @Test fun `failed warnings keep the old list even when watches answer`() {
        assertNull(ids(client { if ("alert_type=watch" in it) body("watch") else null }))
    }

    @Test fun `failed warnings are retried by area first`() {
        val http = client {
            when {
                "alert_type=watch" in it -> body("watch")
                "bbox=" in it -> body("warning")
                else -> null
            }
        }
        assertEquals(listOf("warning", "watch"), ids(http))
    }

    @Test fun `failed watches leave the warnings`() {
        assertEquals(listOf("warning"), ids(client { if ("alert_type=warning" in it) body("warning") else null }))
    }
}
