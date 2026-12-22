package app.vela.web

import org.junit.Assert.assertTrue
import org.junit.Test

/** Google's first answer can be a shell without the table: the script follows the token it names. */
class AreaClimateShellTest {
    @Test fun scriptFetchesThenFollowsSei() {
        val js = climateScriptOf("7", "https://www.google.com/search?q=Davis+weather+by+month&hl=en")
        assertTrue(js.contains("VelaBridge.onResult(\"7\""))
        // First the plain URL; only when the shell answers, the sei follow-up.
        assertTrue(js.contains("enablejs\\?sei=([A-Za-z0-9_-]+)"))
        assertTrue(js.contains("\"&sei=\" + encodeURIComponent(m[1])"))
        assertTrue(js.contains("indexOf(\"Temperatures\")"))
    }
}
