package app.vela.core.data.google

import app.vela.core.data.google.parse.SearchParser
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The query as Google read it, at `root[0][0]` (`paths.echo`). */
class SearchCorrectionTest {
    private fun reply(echo: String) = Json.parseToJsonElement("""[["$echo",[]]]""")

    @Test fun `a misspelled name with no place carries Google's spelling`() {
        val r = SearchParser.parse("nepture oyster", reply("neptune oyster"))
        assertTrue(r.places.isEmpty())
        assertEquals("neptune oyster", r.corrected)
    }

    @Test fun `the query as typed, in another case or with accents, is not a correction`() {
        assertNull(SearchParser.parse("neptune oyster", reply("neptune oyster")).corrected)
        assertNull(SearchParser.parse("Pizza", reply("pizza")).corrected)
        assertNull(SearchParser.parse("cafe de flore", reply("Café de Flore")).corrected)
    }
}
