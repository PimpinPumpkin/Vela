package app.vela.ui

import androidx.compose.ui.text.font.FontFamily
import app.vela.ui.theme.velaTypography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The font choice: what each one carries, and that a late import never undoes a newer choice. */
class AppFontChoiceTest {
    private val body = FontFamily.Serif
    private val display = FontFamily.Monospace

    @Test fun `an import that finishes after a newer choice is dropped`() {
        assertFalse(shouldCommitFontImport(startedGeneration = 7L, currentGeneration = 8L))
        assertTrue(shouldCommitFontImport(startedGeneration = 7L, currentGeneration = 7L))
    }

    @Test fun `the user's own file draws text and titles and keeps its name`() {
        val s = AppFontState.custom(body, "Davis Sans")
        assertEquals(body, s.family)
        assertEquals(body, s.displayFamily)
        assertEquals("Davis Sans", s.customName)
        assertEquals(FontChoice.CUSTOM, s.choice)
    }

    @Test fun `a bundled font has no file name, and one family for titles unless it brings its own`() {
        val sans = AppFontState.bundled(FontChoice.GOOGLE_SANS, body, display)
        assertEquals(body, sans.family)
        assertEquals(display, sans.displayFamily)
        assertNull(sans.customName)
        assertEquals(body, AppFontState.bundled(FontChoice.VAZIRMATN, body).displayFamily)
    }

    @Test fun `the system font carries no family`() {
        val s = AppFontState.system()
        assertNull(s.family)
        assertNull(s.displayFamily)
        assertEquals(FontChoice.SYSTEM, s.choice)
    }

    @Test fun `titles take the title cut and text the text cut`() {
        val t = velaTypography(body, display, ownSpacing = true)
        listOf(t.displaySmall, t.headlineMedium, t.titleLarge).forEach { assertEquals(display, it.fontFamily) }
        listOf(t.titleMedium, t.bodyLarge, t.labelSmall).forEach { assertEquals(body, it.fontFamily) }
        assertEquals(0f, t.bodyLarge.letterSpacing.value, 0f)
    }

    @Test fun `other fonts keep Material's letter spacing and the sizes never change`() {
        val plain = velaTypography(body)
        assertTrue(plain.bodyLarge.letterSpacing.value > 0f)
        assertEquals(plain.bodyLarge.fontSize, velaTypography(body, display, ownSpacing = true).bodyLarge.fontSize)
    }
}
