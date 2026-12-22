package app.vela.data

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** A theater whose name alone finds no panel is asked once more with its city; a found panel or an error is never asked again. */
class ShowtimesRetryTest {
    private val panel = checkNotNull(ShowtimesRetryTest::class.java.getResource("/showtimes/showtimes-amc-2d.json")).readText()
    private val asked = ArrayList<String>()
    private val address = "135 4th St, San Francisco, CA 94103"

    private fun repo(answer: (String) -> String?): ShowtimesRepository =
        ShowtimesRepository().also { r ->
            r.pageFetch = { _, q -> asked += q; answer(q) }
        }

    private fun cinema(addr: String?, id: String = "t1") =
        Place(id = id, name = "AMC Metreon 16", location = LatLng(37.78, -122.40), category = "Movie theater", address = addr)

    @Test fun `no panel for the bare name asks again with the city`() = runBlocking {
        val r = repo { q -> if (q.endsWith("San Francisco")) panel else "null" }
        assertNotNull(r.load(cinema(address)))
        assertEquals(listOf("AMC Metreon 16", "AMC Metreon 16 San Francisco"), asked)
    }

    @Test fun `a found panel is asked once`() = runBlocking {
        val r = repo { panel }
        assertNotNull(r.load(cinema(address)))
        assertEquals(1, asked.size)
    }

    @Test fun `a miss twice stays a miss and a miss without a city asks once`() = runBlocking {
        val r = repo { "null" }
        assertNull(r.load(cinema(address)))
        assertEquals(2, asked.size)
        asked.clear()
        assertNull(r.load(cinema("239 G St", id = "t2")))
        assertEquals(1, asked.size)
    }

    @Test fun `a panel with days but no films is not a miss`() = runBlocking {
        val r = repo { """{"theater":"X","tz":null,"shell":true,"bytes":94314,"days":[{"date":"Mon","theater":"X","films":[]}]}""" }
        assertNull(r.load(cinema(address)))
        assertEquals(1, asked.size)
    }

    @Test fun `a page without any day counts as a miss`() = runBlocking {
        val r = repo { """{"theater":null,"tz":null,"days":[],"shell":false,"bytes":1311522}""" }
        assertNull(r.load(cinema(address)))
        assertEquals(2, asked.size)
    }

    @Test fun `an error is final`() = runBlocking {
        val r = repo { throw IllegalStateException("boom") }
        assertNull(r.load(cinema(address)))
        assertEquals(1, asked.size)
    }
}
