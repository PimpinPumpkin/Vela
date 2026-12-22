package app.vela.core.data.google.parse

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** Google's remarks on a route, less the toll one, which [DirectionsParser.tolled] reads. */
class RouteNotesTest {
    private fun notes(json: String) = DirectionsParser.notes(Json.parseToJsonElement(json))

    @Test fun `the words of each remark, without the toll and its icon`() {
        val icon = { n: String -> "[\"//maps.gstatic.com/mapfiles/directions/advisory/svg/$n.svg\"]" }
        assertEquals(
            listOf("This route includes a ferry.", "Your destination is in a different time zone."),
            notes(
                """[[1,"This route has tolls.",${icon("toll2")}],[2,"This route includes a ferry.",${icon("ferry")}],""" +
                    """[2,"This route includes a ferry."],[3,"Your destination is in a different time zone.",null]]""",
            ),
        )
    }

    @Test fun `anything else in its place says nothing`() {
        assertEquals(emptyList<String>(), notes("null"))
        assertEquals(emptyList<String>(), notes("[1,null,[null,\"//maps.gstatic.com/x.svg\"],[5]]"))
        assertEquals(emptyList<String>(), DirectionsParser.notes(null))
    }
}
