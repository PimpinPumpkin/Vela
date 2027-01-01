package app.vela.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NetTimesTest {
    @Test fun `another host is named with its first plain word and nothing after it`() {
        assertEquals("routing.openstreetmap.de", NetTimes.nameOf("routing.openstreetmap.de", "/", null))
        assertEquals("valhalla1.openstreetmap.de/route", NetTimes.nameOf("valhalla1.openstreetmap.de", "/route", "json={}"))
        assertEquals("routing.openstreetmap.de/routed-car", NetTimes.nameOf("routing.openstreetmap.de", "/routed-car/route/v1/driving/-121.74,38.54;-121.49,38.58", "steps=true"))
        // A first part that is not a plain word could be anything, a coordinate too.
        assertEquals("example.org", NetTimes.nameOf("example.org", "/-121.74,38.54/x", null))
        assertEquals("example.org", NetTimes.nameOf("example.org", "/14/2650/6300.pbf", null))
    }

    @Test fun `a google request is named by its kind, never by what it asked`() {
        val name = NetTimes.nameOf("www.google.com", "/maps/search/coffee+near+davis", "q=coffee&pb=!1d-121.74")
        assertFalse(name, "coffee" in name || "121" in name || "davis" in name)
    }
}
