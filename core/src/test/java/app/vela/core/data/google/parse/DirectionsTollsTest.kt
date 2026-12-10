package app.vela.core.data.google.parse

import app.vela.core.model.TollNote
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Google's own toll note on a route (issue #909): the summary's notes at [9], each with its text
 * and its icon. The shape is the one a Wilmington, DE to Baltimore reply had on 2026-12-05.
 */
class DirectionsTollsTest {
    private fun note(text: String, icon: String) =
        "[1,\"$text\",null,null,null,null,null,null,2,null,null,null,null,null," +
            "[null,null,null,null,[[\"//maps.gstatic.com/mapfiles/directions/advisory/svg/$icon\",1,[64,64],null,0]," +
            "[\"//maps.gstatic.com/mapfiles/directions/advisory/svg_light/$icon\",1,[64,64],null,3]]]]"

    private fun summary(notes: String?) =
        "[null,\"via I-95 S\",[112078.0,\"69.6 mi\"],[4759.0,\"1 hr 19 min\"],null,null,null," +
            "[null,null,null,[null,null,39.74,-75.54]],null,${notes ?: "null"}]"

    private fun parse(notes: String?) = DirectionsParser.parse(Json.parseToJsonElement("[[null,[[${summary(notes)}]]]]")).single()

    @Test fun `a route Google marks with the toll note has tolls`() {
        assertEquals(TollNote.MAY_HAVE_TOLLS, parse("[${note("This route has tolls.", "toll2.svg")}]").tolls)
    }

    @Test fun `the icon decides, not the text, so any language works`() {
        assertEquals(TollNote.MAY_HAVE_TOLLS, parse("[${note("Cette route comporte des péages.", "toll2.svg")}]").tolls)
    }

    @Test fun `a route with no notes or other notes says nothing about tolls`() {
        assertNull(parse(null).tolls)
        assertNull(parse("[${note("This route includes a ferry.", "ferry2.svg")}]").tolls)
    }

    @Test fun `only an advisory icon counts`() {
        assertTrue(DirectionsParser.tolled(Json.parseToJsonElement("[\"//maps.gstatic.com/mapfiles/directions/advisory/svg/toll2.svg\"]")))
        assertFalse(DirectionsParser.tolled(Json.parseToJsonElement("[\"Toll road\"]")))
        assertFalse(DirectionsParser.tolled(Json.parseToJsonElement("[\"//maps.gstatic.com/mapfiles/tollbooth/x.svg\"]")))
        assertFalse(DirectionsParser.tolled(null))
    }
}
