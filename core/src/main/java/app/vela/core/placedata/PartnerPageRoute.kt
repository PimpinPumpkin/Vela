package app.vela.core.placedata

/**
 * Where the link of a place's button opens. Google's own "Order online" (google.com/searchviewer/..)
 * and "Reserve a table" (google.com/maps/reserve/..) pages, which list the partners, open inside Vela;
 * everything else, a partner on that page included, opens in a browser tab over it.
 */
object PartnerPageRoute {
    private val PAGE_PATHS = listOf("/searchviewer", "/maps/reserve")

    /** Scheme, host and path of an http(s) link. Unlike java.net.URI it accepts the raw `[`, `|` and spaces real links carry. */
    private class Parts(val scheme: String, val host: String, val path: String)

    private val LINK = Regex("""^([A-Za-z][A-Za-z0-9+.-]*)://(?:[^/?#@]*@)?([^/?#:]+)(?::\d+)?([^?#]*)""")

    private fun parse(url: String): Parts? {
        val m = LINK.find(url.trim()) ?: return null
        return Parts(m.groupValues[1].lowercase(), m.groupValues[2].lowercase(), m.groupValues[3])
    }

    private val GOOGLE_HOST = Regex("""^(www\.)?google\.(com|[a-z]{2}|co\.[a-z]{2}|com\.[a-z]{2})${'$'}""")

    private fun isGoogleHost(host: String): Boolean = GOOGLE_HOST.matches(host)

    private fun underPage(path: String): Boolean {
        if (path.split('/').any { it == ".." || it == "." || it.contains("%2e", ignoreCase = true) }) return false
        return PAGE_PATHS.any { path == it || path.startsWith("$it/") }
    }

    /** True for Google's provider-selection and reservation pages, which Vela shows full screen. */
    fun isGooglePartnerPage(url: String): Boolean {
        val u = parse(url) ?: return false
        return u.scheme == "https" && isGoogleHost(u.host) && underPage(u.path)
    }

    /**
     * A navigation inside that page that stays in it: the two kinds of Google page, and the two screens Google may put
     * in front of them on a fresh browser (the cookie consent page and the "unusual traffic" check). A sign-in page
     * does not: a browser tab shows it.
     */
    fun staysInPage(url: String): Boolean {
        if (url == "about:blank" || isGooglePartnerPage(url)) return true
        val u = parse(url) ?: return false
        if (u.scheme != "https") return false
        if (u.host == "consent.google.com") return true
        return isGoogleHost(u.host) && (u.path == "/sorry" || u.path.startsWith("/sorry/"))
    }

    /** True for a plain web link a browser tab can show. */
    fun isWebLink(url: String): Boolean {
        val u = parse(url) ?: return false
        return u.scheme == "https" || u.scheme == "http"
    }
}
