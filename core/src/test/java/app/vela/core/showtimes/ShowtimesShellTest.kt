package app.vela.core.showtimes

import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The widget-less "enable JavaScript" shell: how the script and its log line describe it. */
class ShowtimesShellTest {
    // Trimmed from a captured Google shell page (94 KB: this noscript block, then scripts).
    private val shell = "<!DOCTYPE html><html lang=\"en-CA\"><head><title>Google Search</title></head><body><noscript>" +
        "<meta content=\"0;url=/httpservice/retry/enablejs?sei=3WQNa4GMEvy_0PEPvffz6Q8\" http-equiv=\"refresh\">" +
        "<div style=\"display:block\">Please click <a href=\"/httpservice/retry/enablejs?sei=3WQNa4GMEvy_0PEPvffz6Q8\">here</a>" +
        "</div></noscript><script>(function(){})();</script></body></html>"

    @Test fun shellReplyIsNotAPanelAndLogsItsMarkers() {
        val reply = """{"theater":null,"tz":null,"days":[],"shell":true,"bytes":93881,""" +
            """"diag":{"first":{"bytes":93881,"wid":false,"enablejs":true,"refresh":true,"sorry":false,"status":200},""" +
            """"second":{"bytes":3413,"wid":false,"enablejs":false,"refresh":false,"sorry":true,"status":200,"seiLen":23}}}"""
        assertFalse(ShowtimesDiag.hasPanel(reply))
        assertEquals(
            "first=[status=200 bytes=93881 wid=0 enablejs=1 refresh=1 sorry=0] " +
                "second=[status=200 bytes=3413 seiLen=23 wid=0 enablejs=0 refresh=0 sorry=1]",
            ShowtimesDiag.describe(reply),
        )
    }

    @Test fun liveReplyLogsPollsAndPanelCount() {
        val reply = """{"theater":"Davis Cinema","tz":null,"days":[],"shell":false,"bytes":500000,""" +
            """"diag":{"live":{"polls":3,"ms":820,"wid":8,"bytes":500000,"enablejs":false,"sorry":false,"path":"/search"}}}"""
        assertEquals("live=[bytes=500000 polls=3 ms=820 wid=8 enablejs=0 sorry=0 path=/search]", ShowtimesDiag.describe(reply))
    }

    @Test fun noDiagIsBlank() {
        assertEquals("", ShowtimesDiag.describe(null))
        assertEquals("", ShowtimesDiag.describe("null"))
        assertEquals("", ShowtimesDiag.describe("""{"days":[]}"""))
        assertEquals(
            "found=[days=7 movies=12 groups=0 buttons=0 sk=30]",
            ShowtimesDiag.describe("""{"days":[],"found":{"days":7,"movies":12,"groups":0,"buttons":0,"sk":30}}"""),
        )
    }

    @Test fun shellTextCarriesTheMarkersTheScriptLooksFor() {
        assertTrue(shell.contains("enablejs?sei="))
        assertTrue(shell.contains("http-equiv=\"refresh\""))
        assertFalse(shell.contains("WIDPrb"))
        assertTrue(ShowtimesScript.SCRIPT.contains("http-equiv=\\\"refresh\\\""))
        assertTrue(ShowtimesScript.SCRIPT.contains("diag.second"))
    }

    @Test fun liveScriptPollsForThePanelAndSharesTheWalk() {
        val js = ShowtimesScript.renderLive("\"9\"")
        assertTrue(js.contains("var id = \"9\""))
        assertTrue(js.contains("div.WIDPrb[data-date]"))
        assertTrue(js.contains("8000"))
        assertTrue(js.contains("function walk(doc"))
        assertTrue(ShowtimesScript.SCRIPT.contains("function walk(doc"))
        assertFalse(js.contains("__SHOWTIMES_ID__"))
    }

    @Test fun theaterIsRecognizedFromAnyOfItsCategories() {
        fun p(c: String?) = Place(id = "1", name = "Davis Cinema", location = app.vela.core.model.LatLng(38.5, -121.7), category = c)
        assertTrue(ShowtimesPolicy.appliesTo(p("Movie theater")))
        assertTrue(ShowtimesPolicy.appliesTo(p("Nightlife, Movie theater")))
        assertTrue(ShowtimesPolicy.appliesTo(p("Nightlife \u00b7 Movie theater")))
        assertFalse(ShowtimesPolicy.appliesTo(p("Nightlife")))
        assertFalse(ShowtimesPolicy.appliesTo(p("Movie rental")))
        assertFalse(ShowtimesPolicy.appliesTo(p(null)))
        assertTrue(ShowtimesPolicy.categoryApplies("Cinema"))
    }
}
