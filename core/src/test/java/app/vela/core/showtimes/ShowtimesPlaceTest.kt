package app.vela.core.showtimes

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which places can have showtimes, and where a theater without any sends the reader. */
class ShowtimesPlaceTest {
    private fun place(name: String, category: String?) = Place(id = "p", name = name, location = LatLng(38.54, -121.74), category = category)

    @Test fun `a place whose name or category says film has showtimes even when filed as something else`() {
        assertTrue(ShowtimesPolicy.wants(place("Orchard Film House", "Non-profit organization")))
        assertTrue(ShowtimesPolicy.wants(place("The Orchard", "Movie club")))
        assertTrue(ShowtimesPolicy.wants(place("Orchard Cinema", null)))
        assertFalse(ShowtimesPolicy.appliesTo(place("Orchard Cinema", null)))
    }

    @Test fun `ordinary places and film businesses are left alone`() {
        assertFalse(ShowtimesPolicy.wants(place("Orchard Market", "Grocery store")))
        assertFalse(ShowtimesPolicy.wants(place("Cinema Paradiso", "Italian restaurant")))
        assertFalse(ShowtimesPolicy.wants(place("Movie Mart", "Movie rental store")))
        assertFalse(ShowtimesPolicy.wants(place("Orchard", "Film production company")))
        assertFalse(ShowtimesPolicy.wants(place("Filmore Hall", "Event venue")))
    }

    @Test fun `the theater's own page is its ticket link on the same site, else its website, never Google's`() {
        val site = "https://www.orchard.example/"
        val tickets = "https://orchard.example/tickets"
        assertEquals(tickets, ShowtimesPolicy.ownPage(site, tickets, "Book online"))
        assertEquals(site, ShowtimesPolicy.ownPage(site, "https://seller.example/tickets/orchard", "Tickets"))
        assertEquals(site, ShowtimesPolicy.ownPage(site, "https://orchard.example/menu", "Order online"))
        assertEquals(site, ShowtimesPolicy.ownPage(site, "https://www.google.com/showtimes?x=1", "Showtimes"))
        assertEquals(tickets, ShowtimesPolicy.ownPage(null, tickets, "Buy tickets"))
        assertNull(ShowtimesPolicy.ownPage("https://sites.google.com/view/orchard", null, null))
        assertNull(ShowtimesPolicy.ownPage(null, null, null))
    }
}
