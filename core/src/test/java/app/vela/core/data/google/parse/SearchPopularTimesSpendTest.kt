package app.vela.core.data.google.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The "People typically spend ... here" range out of a Search result page. */
class SearchPopularTimesSpendTest {
    @Test fun `plain text`() {
        assertEquals("30 min to 2.5 hr", SearchPopularTimesParser.timeSpent("x\"People typically spend 30 min to 2.5 hr here\"y"))
    }

    @Test fun `bold tags and their json escapes are dropped`() {
        assertEquals("1 to 2 hr", SearchPopularTimesParser.timeSpent("People typically spend <b>1 to 2 hr</b> here"))
        assertEquals("45 min", SearchPopularTimesParser.timeSpent("People typically spend \u003cb\u003e45 min\u003c/b\u003e here"))
    }

    @Test fun `absent`() {
        assertNull(SearchPopularTimesParser.timeSpent("no such line"))
    }
}
