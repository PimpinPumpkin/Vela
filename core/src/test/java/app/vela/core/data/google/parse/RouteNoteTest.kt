package app.vela.core.data.google.parse

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouteNoteTest {
    /** A route node with nothing but [at19] at the headline note's place. */
    private fun route(at19: String) = Json.parseToJsonElement("[" + "null,".repeat(15) + "[" + "null,".repeat(19) + at19 + "]]")

    @Test fun readsTheHeadlineNote() {
        assertEquals("Fastest route", DirectionsParser.routeNote(route("""[[2,["Fastest route"]]]""")))
    }

    @Test fun nothingWhereTheReplyHasNoNote() {
        assertNull(DirectionsParser.routeNote(route("null")))
        assertNull(DirectionsParser.routeNote(route("""[[2,[" "]]]""")))
        assertNull(DirectionsParser.routeNote(Json.parseToJsonElement("[]")))
    }
}
