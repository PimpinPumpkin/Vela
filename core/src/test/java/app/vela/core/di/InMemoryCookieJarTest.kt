package app.vela.core.di

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

/** The app's Google cookie jar (SPEC 3.6, Sessions): one cookie per name and host, the consent
 *  cookies seeded and never downgraded, and an expired cookie neither kept nor sent. */
class InMemoryCookieJarTest {
    private val url = "https://www.google.com/search?tbm=map".toHttpUrl()
    private var now = 1_000_000_000_000L
    private val jar = InMemoryCookieJar { now }

    private fun cookie(name: String, value: String, expiresAt: Long? = null): Cookie =
        Cookie.Builder().domain("google.com").name(name).value(value).path("/")
            .apply { expiresAt?.let { expiresAt(it) } }.build()

    private fun sent() = jar.loadForRequest(url).joinToString("; ") { "${it.name}=${it.value}" }

    @Test fun theConsentCookiesAreSeededAndNotDowngraded() {
        assertEquals("SOCS=CAESHAgBEhIaAB; CONSENT=YES+", sent())
        jar.saveFromResponse(url, listOf(cookie("CONSENT", "PENDING+123")))
        assertEquals("SOCS=CAESHAgBEhIaAB; CONSENT=YES+", sent())
    }

    @Test fun aCookieOfTheSameNameReplacesTheOldOne() {
        jar.saveFromResponse(url, listOf(cookie("__Secure-ENID", "a", now + 60_000)))
        jar.saveFromResponse(url, listOf(cookie("__Secure-ENID", "b", now + 60_000)))
        assertEquals("SOCS=CAESHAgBEhIaAB; CONSENT=YES+; __Secure-ENID=b", sent())
    }

    @Test fun anExpiredSetCookieRemovesTheCookie() {
        jar.saveFromResponse(url, listOf(cookie("__Secure-ENID", "a", now + 60_000), cookie("DV", "x", now + 60_000)))
        jar.saveFromResponse(url, listOf(cookie("DV", "", now - 1)))
        assertEquals("SOCS=CAESHAgBEhIaAB; CONSENT=YES+; __Secure-ENID=a", sent())
    }

    @Test fun aCookiePastItsExpiryIsNotSent() {
        jar.saveFromResponse(url, listOf(cookie("DV", "x", now + 600_000)))
        assertEquals("SOCS=CAESHAgBEhIaAB; CONSENT=YES+; DV=x", sent())
        now += 600_000
        assertEquals("SOCS=CAESHAgBEhIaAB; CONSENT=YES+", sent())
    }

    @Test fun resetLeavesOnlyTheConsentCookies() {
        jar.saveFromResponse(url, listOf(cookie("__Secure-ENID", "a", now + 60_000)))
        jar.reset()
        assertEquals("SOCS=CAESHAgBEhIaAB; CONSENT=YES+", sent())
    }
}
