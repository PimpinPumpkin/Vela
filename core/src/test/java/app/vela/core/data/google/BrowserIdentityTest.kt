package app.vela.core.data.google

import app.vela.core.VelaConfig
import app.vela.core.data.google.BrowserHeaders.browserXhrHeaders
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One identity per request: the UA string and the client hints always describe the same browser,
 *  desktop by default, Android Chrome once the app sets [BrowserHeaders.native]. */
class BrowserIdentityTest {
    @After fun clear() { BrowserHeaders.native = null }

    private fun build() = Request.Builder().url("https://www.google.com/search?tbm=map")
        .browserXhrHeaders(VelaConfig.USER_AGENT, VelaConfig.SEC_CH_UA, "https://www.google.com/maps/").build()

    @Test fun `without a native identity the calibrated desktop set goes out`() {
        val r = build()
        assertEquals(VelaConfig.USER_AGENT, r.header("User-Agent"))
        assertEquals("?0", r.header("Sec-CH-UA-Mobile"))
        assertEquals("\"Windows\"", r.header("Sec-CH-UA-Platform"))
    }

    @Test fun `the android identity replaces ua and every hint together`() {
        BrowserHeaders.native = BrowserHeaders.androidChrome(157)
        val r = build()
        val ua = r.header("User-Agent")!!
        assertTrue(ua.startsWith("Mozilla/5.0 (Linux; Android 10; K) "))
        assertTrue(ua.endsWith(" Mobile Safari/537.36"))
        assertEquals("157", BrowserHeaders.chromeMajor(ua))
        assertEquals("?1", r.header("Sec-CH-UA-Mobile"))
        assertEquals("\"Android\"", r.header("Sec-CH-UA-Platform"))
        // The brand list carries the same major as the UA, in Chrome's own order for that major.
        assertEquals(BrowserHeaders.secChUaFor(157), r.header("Sec-CH-UA"))
        assertTrue(BrowserHeaders.brands(r.header("Sec-CH-UA")!!).filter { !it.name.startsWith("Not") }.all { it.major == "157" })
        // The rest of the XHR set is unchanged.
        assertEquals("cors", r.header("Sec-Fetch-Mode"))
        assertEquals("https://www.google.com/maps/", r.header("Referer"))
    }

    @Test fun `the android ua is header safe`() {
        val id = BrowserHeaders.androidChrome(160)
        assertEquals(id.ua, BrowserHeaders.sanitize(id.ua))
    }
}
