package app.vela.core.data.google.parse

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** The sign Google's reply names for a result, on made-up entries of the reply's shape. */
class ResultMarkTest {
    /** An entry with [type] at `[1][88][1]` and [pin] at `[1][88][4][2]`. */
    private fun entry(type: String?, pin: Int? = null): String? {
        val gap = "null,".repeat(88)
        val mark = "[null,${type?.let { "\"$it\"" }},null,null,[null,null,$pin]]"
        return ResultMark.icon(Json.parseToJsonElement("[null,[$gap$mark]]"))
    }

    @Test fun `the reply's type names the sign`() {
        assertEquals("doctor", entry("SearchResult.TYPE_DOCTOR"))
        assertEquals("castle", entry("SearchResult.TYPE_HISTORICAL"))
        assertEquals("cafe", entry("SearchResult.TYPE_COFFEE"))
        assertEquals("food", entry("SearchResult.TYPE_JAPANESE_RESTAURANT"))
        assertEquals("transit", entry("SearchResult.TYPE_TRAIN_STATION"))
        assertEquals("a gas station is no transit stop", "fuel", entry("SearchResult.TYPE_GAS_STATION"))
    }

    @Test fun `a clinic has the plain dot and an unknown kind no sign`() {
        assertEquals("default", entry("SearchResult.TYPE_MEDICAL_CLINIC", 188))
        assertEquals(null, entry("SearchResult.TYPE_SOMETHING_NEW"))
        assertEquals(null, entry(null))
    }
}
