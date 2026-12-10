package app.vela.net

import app.vela.ui.AppTune
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * A test hook only adb can set (`adb shell setprop debug.vela.tune.searchRefusalSim <n>`, SPEC 5.6):
 * Google's search and autocomplete requests are answered on the phone the way Google answers a
 * client it refuses, and nothing is sent. 1 is HTTP 429, 2 a reply that landed on the sorry page,
 * 3 one that landed on the consent wall. Anything else, or the property unset, passes every request
 * to [next], the Google transport.
 */
class SearchRefusalSim(private val next: Interceptor) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val mode = AppTune.local("searchRefusalSim")?.toInt() ?: 0
        val search = req.url.queryParameter("tbm") == "map" && (req.url.encodedPath == "/search" || req.url.encodedPath == "/s")
        if (mode !in 1..3 || !search) return next.intercept(chain)
        val landed = when (mode) {
            2 -> "https://www.google.com/sorry/index"
            3 -> "https://consent.google.com/ml"
            else -> null
        }
        val html = "text/html; charset=UTF-8".toMediaType()
        return Response.Builder()
            .request(landed?.let { req.newBuilder().url(it.toHttpUrl()).build() } ?: req)
            .protocol(Protocol.HTTP_2)
            .code(if (mode == 1) 429 else 200)
            .message(if (mode == 1) "Too Many Requests" else "OK")
            .body("<!doctype html><title>refused</title>".toResponseBody(html))
            .build()
    }
}
