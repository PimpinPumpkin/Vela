package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The note under a result's name and the four places the name may stand, on made-up places. */
class ResultPinLabelTest {
    private val place = Place(id = "a", name = "A", location = LatLng(38.57, -121.48), statusText = "Closed \u00B7 Opens 8 AM", openNow = false)

    @Test fun theNoteIsAQuoteElseClosedAndForAHotelItsRatingAndClass() {
        assertEquals("Closed", ResultPinLabel.note(place))
        assertEquals("\"Kind staff.\"", ResultPinLabel.note(place.copy(mapNote = "\"Kind staff.\"")))
        assertNull(ResultPinLabel.note(place.copy(statusText = "Open \u00B7 Closes 5 PM", openNow = true)))
        assertEquals("Closed", ResultPinLabel.note(place.copy(mapNote = "\"Kind staff.\"", mapIcon = "transit")))
        val hotel = ResultPinLabel.note(place.copy(mapIcon = "lodging", mapNote = "3-star hotel", rating = 4.3, reviewCount = 264))!!
        assertTrue(hotel, hotel.endsWith(" (264)\n3-star hotel"))
    }

    @Test fun aLongQuoteIsCutInsideItsMarksAndKeepsTheSearchedWordBolder() {
        val u = ResultPinLabel.under("\"The museum was clean, the parking was easy and the staff friendly.\"", listOf(5, 11))!!
        assertEquals("\"The ", u.before)
        assertEquals("museum", u.bold)
        assertTrue(u.after, u.after.endsWith("...\""))
        assertTrue((u.before + u.bold + u.after).length <= ResultPinLabel.MAX_NOTE)
        assertEquals("\"Best doctor  here\"", ResultPinLabel.under("\"Best doctor \uD83D\uDC4F here\"")!!.before)
        assertNull(ResultPinLabel.under(null))
    }

    @Test fun theNameClearsThePictureOnAllFourSides() {
        for (body in listOf("pin", "rating", "fuel")) {
            val slots = ResultPinLabel.slots(body, 2f, 1.15f).toList().chunked(2).associate { (side, at) -> side to (at as Array<*>).map { it as Float } }
            assertEquals(setOf("left", "right", "top", "bottom"), slots.keys)
            assertTrue(slots.getValue("left")[0] > 0f && slots.getValue("right")[0] < 0f)
            assertTrue(slots.getValue("top")[1] > 0f)
            assertTrue("$body over", slots.getValue("bottom")[1] < slots.getValue("left")[1])
        }
        assertEquals("fuel", ResultPinLabel.bodyOf("vela-resb-fuel-534"))
        assertEquals("rating", ResultPinLabel.bodyOf("vela-resb-cafe-45"))
        assertEquals("pin", ResultPinLabel.bodyOf("vela-res-doctor"))
    }
}
