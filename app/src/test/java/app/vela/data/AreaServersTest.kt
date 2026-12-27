package app.vela.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AreaServersTest {
    private val url = "https://archive-api.open-meteo.com/v1/archive?latitude=38.54"

    @Test fun aServerCanBeMovedOrSwitchedOff() {
        assertEquals(url, AreaServers.moved(url, emptyMap()))
        assertEquals("https://weather.example.org/v1/archive?latitude=38.54", AreaServers.moved(url, mapOf("archive-api.open-meteo.com" to "https://weather.example.org")))
        assertNull(AreaServers.moved(url, mapOf("archive-api.open-meteo.com" to "")))
        assertEquals(url, AreaServers.moved(url, mapOf("en.wikipedia.org" to "")))
    }
}
