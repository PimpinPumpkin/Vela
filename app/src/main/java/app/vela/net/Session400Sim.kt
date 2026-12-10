package app.vela.net

import app.vela.ui.AppTune
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * A test hook only adb can set (`adb shell setprop debug.vela.tune.session400Sim <n>`, SPEC 3.6,
 * Sessions): the next n Google searches after it is set, 1 to 5, are answered on the phone with
 * HTTP 400, the answer Google gives a session it will no longer serve, and nothing is sent. 1 is a
 * session that a new one heals, 2 a 400 the new session gets too. The map's nearby-places searches
 * and place details pass, so the 400 lands on a search typed in the box. Set 0, then n again, to arm
 * it once more. Unset, every request passes to [next], the Google transport.
 */
class Session400Sim(private val next: Interceptor) : Interceptor {
    /** The property value the hook last armed for; 0 while unset. */
    private var armed = 0
    private var left = 0

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val n = AppTune.local("session400Sim")?.toInt()?.coerceIn(0, 5) ?: 0
        val search = req.url.queryParameter("tbm") == "map" && req.url.encodedPath == "/search" &&
            req.tag(app.vela.core.net.GoogleUsage.Kind::class.java) == null
        val answer = synchronized(this) {
            if (n != armed) { armed = n; left = n }
            (search && left > 0).also { if (it) left-- }
        }
        if (!answer) return next.intercept(chain)
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_2)
            .code(400)
            .message("Bad Request")
            .body("<!doctype html><title>Error 400 (Bad Request)</title>".toResponseBody("text/html; charset=UTF-8".toMediaType()))
            .build()
    }
}
