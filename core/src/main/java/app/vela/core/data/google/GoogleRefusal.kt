package app.vela.core.data.google

import okhttp3.HttpUrl

/**
 * Google refusing the client outright: HTTP 429, or a reply that landed on its "sorry" page or its
 * consent wall after a redirect. The same rule the daily health probe reports as BLOCKED. Asking
 * again within seconds gets the same answer and adds to the count that caused it.
 */
object GoogleRefusal {
    /** True for a reply with [code] whose request, after redirects, was [url]. */
    fun refused(code: Int, url: HttpUrl): Boolean =
        code == 429 || url.encodedPath.startsWith("/sorry/") || url.host.startsWith("consent.google.")
}

/** A Google request [GoogleRefusal] refused. Not drift: the reply says nothing about the shapes. */
class GoogleRefusedException(where: String) : java.io.IOException("Google refused the request: $where")
