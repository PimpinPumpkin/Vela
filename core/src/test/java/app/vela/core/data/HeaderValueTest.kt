package app.vela.core.data

import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Test

class HeaderValueTest {
    @Test fun `an address with letters outside ASCII goes into a header without killing the app`() {
        val page = "https://restaurantguru.com/\u55AB\u8336\u5E97-Tokyo"
        val req = Request.Builder().url("https://example.com/").header("Referer", headerValue(page)).build()
        assertEquals("https://restaurantguru.com/%E5%96%AB%E8%8C%B6%E5%BA%97-Tokyo", req.header("Referer"))
    }

    @Test fun `plain values stay as they are and a line break cannot get in`() {
        assertEquals("en-US,en;q=0.9", headerValue("en-US,en;q=0.9"))
        assertEquals("ab", headerValue("a\r\nb"))
    }
}
