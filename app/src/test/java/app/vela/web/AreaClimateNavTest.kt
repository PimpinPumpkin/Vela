package app.vela.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The climate replies carry one diagnostic line; the live-page reader sends only the month tables. */
class AreaClimateNavTest {
    @Test fun diagLineIsSplitFromThePage() {
        assertEquals("{\"shell\":true}" to "<html>", splitClimateDiag("VDIAG {\"shell\":true}\n<html>"))
        assertEquals(null to "<html>", splitClimateDiag("<html>"))
        assertEquals(null to null, splitClimateDiag(null))
    }

    @Test fun domReaderLooksForTheThreeTables() {
        val js = climateDomScriptOf("9", final = false)
        assertTrue(js.contains("VelaBridge.onResult(\"9\""))
        assertTrue(js.contains("'[\"Temperatures\"'"))
        assertTrue(js.contains("'[\"Rainfall\"'"))
        assertTrue(js.contains("'[\"Snowfall\"'"))
        assertTrue(js.contains("if (false)"))
        assertTrue(climateDomScriptOf("9", final = true).contains("if (true)"))
    }

    @Test fun noDiagWhenNull() {
        assertNull(splitClimateDiag(null).first)
    }
}
