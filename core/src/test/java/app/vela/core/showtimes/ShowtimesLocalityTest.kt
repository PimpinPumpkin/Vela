package app.vela.core.showtimes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A theater far from the searcher's map is not found by its name alone: the Search page shows no showtimes panel for
 * "<name> showtimes" and does for "<name> <city> showtimes" (measured for a London cinema from a US egress). The locality for
 * that second ask is read from the address, including the UK form where the postcode is glued to the city.
 */
class ShowtimesLocalityTest {
    @Test fun `a UK address gives its city with the postcode cut off`() {
        assertEquals("London", ShowtimesPolicy.localityOf("Leicester Square, London WC2H 7JY, United Kingdom"))
        assertEquals("London", ShowtimesPolicy.localityOf("South Bank, London SE1 8XR"))
        assertEquals("London", ShowtimesPolicy.localityOf("South Bank, London, UK"))
    }

    @Test fun `a US or Canadian address reads as before`() {
        assertEquals("San Francisco", ShowtimesPolicy.localityOf("135 4th St, San Francisco, CA 94103"))
        assertEquals("Toronto", ShowtimesPolicy.localityOf("10 Dundas St E, Toronto, ON M5B 2G9, Canada"))
        assertEquals("Davis", ShowtimesPolicy.localityOf("Davis, CA"))
    }

    @Test fun `no locality in the address gives none`() {
        assertNull(ShowtimesPolicy.localityOf(null))
        assertNull(ShowtimesPolicy.localityOf("239 G St"))
        assertNull(ShowtimesPolicy.localityOf("123 Main St, USA"))
    }

    @Test fun `the retry asks with the city unless the name has it or it is the same query`() {
        assertEquals(
            "ODEON Luxe Leicester Square London",
            ShowtimesPolicy.retryQuery("ODEON Luxe Leicester Square", "Leicester Square, London WC2H 7JY", "ODEON Luxe Leicester Square"),
        )
        assertNull(ShowtimesPolicy.retryQuery("Regal Davis", "420 G St, Davis, CA 95616", "Regal Davis"))
        assertNull(ShowtimesPolicy.retryQuery("BFI IMAX", "South Bank, London, UK", "BFI IMAX London"))
        assertNull(ShowtimesPolicy.retryQuery("AMC Metreon 16", null, "AMC Metreon 16"))
    }
}
