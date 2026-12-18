package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.safety.SafetyFetcher
import app.vela.core.safety.SafetyHttp
import app.vela.core.safety.SafetyReply
import app.vela.core.safety.SafetyRepository
import app.vela.core.safety.SafetySources
import app.vela.core.safety.SafetyWorldSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-crimeafrica2-1202: a table that publishes only an all-offenses total (Malawi's districts) reads "<district> · all reported offenses" and carries the one comparison. */
class SafetyTotalsOnlyUiTest {
    private class Http : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = null
    }

    private fun view(p: LatLng): SafetyView {
        val a = runBlocking { SafetyRepository(SafetySources.default(SafetyFetcher(Http())), world = SafetyWorldSource()).assess(p) }
        return SafetyUiLogic.view(a) ?: error("no view at $p")
    }

    @Test fun `the second line names the district and the total, never a kind or a figure word`() {
        for (p in listOf(LatLng(-13.9626, 33.7741), LatLng(-13.0254, 33.4783), LatLng(-15.7861, 35.0058))) {
            val v = view(p)
            val line = SafetyUiLogic.secondLine(v)
            assertTrue(line, line.endsWith(" · all crime"))
            assertTrue(line, !line.contains("mostly") && !line.contains("figure"))
            assertEquals(v.area + " · all crime", line)
        }
    }

    @Test fun `the one row carries its comparison with the country's own average and the detail numbers`() {
        val v = view(LatLng(-13.9626, 33.7741))
        assertEquals(1, v.figures.size)
        val f = v.figures.single()
        assertNotNull(f.comparison); assertTrue(f.comparison!!.endsWith("the Malawian average"))
        assertTrue(f.detail!!.contains("10,400 reports")); assertEquals("in 2023", v.periodPhrase)
    }
}
