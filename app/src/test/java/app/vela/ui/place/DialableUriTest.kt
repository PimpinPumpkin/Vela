package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

/** The Call buttons hand the dialer digits and a plus sign, whatever the listing's punctuation. */
class DialableUriTest {
    @Test fun dropsSpacesDashesAndBrackets() {
        assertEquals("tel:+15555550142", dialableUri("+1 (555) 555-0142"))
    }

    @Test fun keepsALocalNumberAsTyped() {
        assertEquals("tel:5555550142", dialableUri("555.555.0142"))
    }
}
