package app.vela.core.net

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one Google session: Google cookies go to the (CookieManager-shaped) store and come back,
 *  a new jar over the same store sees them (an app restart), other hosts never reach the store. */
class SessionCookieJarTest {
    /** CookieManager's semantics, enough for the jar: Set-Cookie in, "a=1; b=2" out, domain cookies
     *  shared by subdomains, a later value replacing an earlier one. Counts flushes. */
    private class FakeStore : CookieStore {
        val byDomain = LinkedHashMap<String, LinkedHashMap<String, String>>()
        var flushes = 0
        override fun get(url: String): String? {
            val host = url.toHttpUrl().host
            val out = LinkedHashMap<String, String>()
            byDomain.forEach { (d, m) -> if (host == d || host.endsWith(".$d")) out.putAll(m) }
            return out.entries.joinToString("; ") { "${it.key}=${it.value}" }.ifEmpty { null }
        }
        override fun set(url: String, setCookie: String) {
            // By hand: OkHttp checks a Domain attribute against a list that unit tests do not have.
            val parts = setCookie.split(';').map { it.trim() }
            val domain = parts.firstOrNull { it.startsWith("domain=", ignoreCase = true) }?.substringAfter('=')?.removePrefix(".") ?: url.toHttpUrl().host
            byDomain.getOrPut(domain) { LinkedHashMap() }[parts[0].substringBefore('=')] = parts[0].substringAfter('=')
        }
        override fun flush() { flushes++ }
        override fun removeAll() { byDomain.clear() }
    }

    private val maps = "https://www.google.com/maps/_/MapsWizUi/data/batchexecute".toHttpUrl()
    private val search = "https://www.google.com/search?tbm=map".toHttpUrl()
    private val photon = "https://photon.komoot.io/api".toHttpUrl()

    private fun cookie(url: okhttp3.HttpUrl, s: String): Cookie {
        val parts = s.split(';').map { it.trim() }
        val b = Cookie.Builder().name(parts[0].substringBefore('=')).value(parts[0].substringAfter('=')).path("/")
        return (if (parts.any { it.startsWith("Domain=") }) b.domain("google.com") else b.hostOnlyDomain(url.host)).build()
    }

    @Test fun `a google cookie round-trips through the store`() {
        val store = FakeStore()
        val jar = SessionCookieJar().apply { this.store = store }
        jar.saveFromResponse(maps, listOf(cookie(maps, "NID=abc; Domain=.google.com; Path=/; Max-Age=15552000; Secure; HttpOnly")))
        assertEquals("abc", store.byDomain["google.com"]?.get("NID"))
        val sent = jar.loadForRequest(search).associate { it.name to it.value }
        assertEquals("abc", sent["NID"])
    }

    @Test fun `a new jar over the same store keeps the session (an app restart)`() {
        val store = FakeStore()
        SessionCookieJar().apply { this.store = store }
            .saveFromResponse(maps, listOf(cookie(maps, "__Secure-ENID=e1; Domain=.google.com; Path=/; Max-Age=100000; Secure")))
        val afterRestart = SessionCookieJar().apply { this.store = store }
        assertEquals("e1", afterRestart.loadForRequest(search).first { it.name == "__Secure-ENID" }.value)
    }

    @Test fun `other hosts stay in memory and never reach the store`() {
        val store = FakeStore()
        val jar = SessionCookieJar().apply { this.store = store }
        jar.saveFromResponse(photon, listOf(cookie(photon, "lb=1; Path=/")))
        assertTrue(store.byDomain.isEmpty())
        assertEquals("1", jar.loadForRequest(photon).single().value)
        // A restart forgets them, as before.
        assertTrue(SessionCookieJar().apply { this.store = store }.loadForRequest(photon).isEmpty())
    }

    @Test fun `consent is seeded once and a downgrade is refused`() {
        val store = FakeStore()
        val jar = SessionCookieJar().apply { this.store = store }
        assertEquals(SessionCookieJar.SOCS, jar.loadForRequest(search).first { it.name == "SOCS" }.value)
        assertEquals(SessionCookieJar.SOCS, store.byDomain["google.com"]?.get("SOCS"))
        assertEquals(1, jar.loadForRequest(search).count { it.name == "SOCS" }) // from the store now, not seeded twice
        jar.saveFromResponse(maps, listOf(cookie(maps, "CONSENT=PENDING+987; Domain=.google.com; Path=/")))
        assertNull(store.byDomain["google.com"]?.get("CONSENT"))
    }

    @Test fun `with no store everything is in memory`() {
        val jar = SessionCookieJar()
        jar.saveFromResponse(maps, listOf(cookie(maps, "NID=m; Path=/")))
        assertEquals("m", jar.loadForRequest(maps).first { it.name == "NID" }.value)
    }

    @Test fun `a store that throws falls back to memory for the rest of the process`() {
        val dead = object : CookieStore {
            override fun get(url: String): String? = throw IllegalStateException("no WebView")
            override fun set(url: String, setCookie: String) = throw IllegalStateException("no WebView")
            override fun flush() {}
            override fun removeAll() {}
        }
        val jar = SessionCookieJar().apply { store = dead }
        assertEquals(SessionCookieJar.SOCS, jar.loadForRequest(search).first { it.name == "SOCS" }.value)
        assertNull(jar.store)
        jar.saveFromResponse(maps, listOf(cookie(maps, "NID=kept; Path=/")))
        assertEquals("kept", jar.loadForRequest(maps).first { it.name == "NID" }.value)
    }

    @Test fun `flushes are spaced and reset empties the store`() {
        var now = 1_000_000L
        val store = FakeStore()
        val jar = SessionCookieJar(clock = { now }).apply { this.store = store }
        repeat(5) { jar.saveFromResponse(maps, listOf(cookie(maps, "NID=v$it; Domain=.google.com; Path=/"))) }
        assertEquals(1, store.flushes)
        now += SessionCookieJar.FLUSH_EVERY_MS
        jar.saveFromResponse(maps, listOf(cookie(maps, "NID=late; Domain=.google.com; Path=/")))
        assertEquals(2, store.flushes)
        jar.reset()
        assertFalse(store.byDomain.values.any { it.containsKey("NID") })
    }
}
