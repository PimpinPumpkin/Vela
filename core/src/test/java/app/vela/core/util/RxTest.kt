package app.vela.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RxTest {
    @Test fun `a fixed pattern is made once, with its option kept apart`() {
        assertSame(rx("\\s+"), rx("\\s+"))
        val any = rx("ab", RegexOption.IGNORE_CASE)
        assertNotSame(rx("ab"), any)
        assertSame(any, rx("ab", RegexOption.IGNORE_CASE))
        assertTrue(any.matches("AB"))
        assertEquals("ab", any.pattern)
    }
}
