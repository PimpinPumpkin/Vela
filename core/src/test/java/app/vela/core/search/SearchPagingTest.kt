package app.vela.core.search

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchPagingTest {
    @Test fun `later pages are asked within a screen of the end only`() {
        assertFalse(SearchPaging.nearEnd(lastInView = 3, total = 21, inView = 4))
        assertTrue(SearchPaging.nearEnd(lastInView = 16, total = 21, inView = 4))
        assertFalse(SearchPaging.nearEnd(lastInView = -1, total = 0, inView = 0))
    }
}
