package app.vela.web

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import dagger.hilt.android.qualifiers.ApplicationContext
import java.math.BigInteger
import javax.inject.Inject
import javax.inject.Singleton

/** The low half of a Maps feature ID (0xHIGH:0xLOW), written as unsigned decimal. */
internal fun cidOf(featureId: String): String? {
    val low = featureId.substringAfter(":", "").removePrefix("0x").ifBlank { return null }
    return runCatching { BigInteger(low, 16).toString() }.getOrNull()
}

/**
 * The place a `?cid=` link names (issue #1020), such as Vela's own shared place links. The bare
 * `/maps?cid=<n>` page carries nothing about the place until its script runs; then Google
 * rewrites the address to the place's own URL, `/maps/place/<name>/@lat,lng,17z/data=...!1s<feature
 * id>!8m2!3d<lat>!4d<lng>`, which [app.vela.core.data.MapLinkParser] reads like any place link. A
 * hidden page loads the link and hands back that URL, or null after [TIMEOUT_MS].
 */
@Singleton
class WebCidResolver @Inject constructor(
    @ApplicationContext context: Context,
) : HiddenWebView(context, "cid") {

    /** The place URL Google rewrites [cid]'s page to, or null. */
    suspend fun resolve(cid: String): String? {
        if (cid.isEmpty() || cid.length > 24 || !cid.all(Char::isDigit)) return null
        return session {
            request(TIMEOUT_MS) { id -> load(app.vela.core.config.CalibrationStore.latest.cidPage(cid), id) }
        }?.takeIf { PLACE_PATH in it }
    }

    override fun configure(view: WebView) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setCookie("https://www.google.com", "SOCS=CAESHAgBEhIaAB; path=/; domain=.google.com")
        cm.setCookie("https://www.google.com", "CONSENT=YES+; path=/; domain=.google.com")
    }

    /** Watched from the start: the address is rewritten long before the page is all in. */
    override fun onPageStarted(view: WebView, url: String?, requestId: String) = watch(view, requestId)

    override fun onPageFinished(view: WebView, url: String?, requestId: String) = watch(view, requestId)

    private fun watch(view: WebView, requestId: String) {
        if (isPending(requestId)) view.evaluateJavascript(JsNames.of(poll(requestId)), null)
    }

    /** Watches the page's address until it is a place's, then reports it (empty when it never is). */
    private fun poll(id: String): String = """
        (function(){
          var n = 0;
          var t = setInterval(function(){
            n++;
            var h = location.href;
            var done = h.indexOf("$PLACE_PATH") >= 0;
            if (done || n > $POLLS) { clearInterval(t); VelaBridge.onResult("$id", done ? h : ""); }
          }, $POLL_MS);
        })();
    """.trimIndent()

    private companion object {
        const val PLACE_PATH = "/maps/place/"
        const val TIMEOUT_MS = 10_000L
        const val POLL_MS = 150
        const val POLLS = 60
    }
}
