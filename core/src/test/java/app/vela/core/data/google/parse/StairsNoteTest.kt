package app.vela.core.data.google.parse

import kotlinx.serialization.json.Json
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StairsNoteTest {
    private fun has(json: String) = DirectionsParser.hasStairs(Json.parseToJsonElement(json))

    @Test fun findsTheStepNoteHoweverDeepItSits() {
        assertTrue(has("""[null,[[0,"<step>",[[["Take the stairs"]]]]]]"""))
    }

    @Test fun otherWordsAreNotStairs() {
        assertFalse(has("""["Stairwell Road","Take the ferry",3,null]"""))
    }
}
