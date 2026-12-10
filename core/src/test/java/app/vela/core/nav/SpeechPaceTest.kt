package app.vela.core.nav

import app.vela.core.config.TuneOverride
import app.vela.core.i18n.NavStringsRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * How long a line takes to say, for the engine's "is it over before the turn" tests, in the
 * guidance language's own pace (SPEC 4.6, Guidance): Chinese and Japanese say a syllable a
 * character, about 5 a second, where the alphabet's 13 read a 20-character line as 2 s.
 */
class SpeechPaceTest {
    @After fun reset() {
        NavStringsRegistry.setLocale(Locale.US)
        TuneOverride.reader = null
    }

    @Test fun `a Chinese or Japanese line takes its characters at about five a second`() {
        val zh = "右转进入橡树大道，然后左转进入榆树街" // 18 characters
        NavStringsRegistry.setLocale(Locale.SIMPLIFIED_CHINESE)
        assertEquals(18 / 5.0 + 0.6, NavEngine.speechSeconds(zh), 1e-9)
        NavStringsRegistry.setLocale(Locale.forLanguageTag("zh-TW"))
        assertEquals(18 / 5.0 + 0.6, NavEngine.speechSeconds(zh), 1e-9)
        NavStringsRegistry.setLocale(Locale.JAPANESE)
        assertEquals(18 / 5.0 + 0.6, NavEngine.speechSeconds(zh), 1e-9)
    }

    @Test fun `an alphabet keeps thirteen letters a second`() {
        val en = "Turn right onto Oak Avenue"
        NavStringsRegistry.setLocale(Locale.US)
        assertEquals(en.length / 13.0 + 0.6, NavEngine.speechSeconds(en), 1e-9)
        NavStringsRegistry.setLocale(Locale.forLanguageTag("ru"))
        assertEquals(en.length / 13.0 + 0.6, NavEngine.speechSeconds(en), 1e-9)
    }

    @Test fun `the dial sets the Chinese and Japanese pace, clamped`() {
        NavStringsRegistry.setLocale(Locale.JAPANESE)
        TuneOverride.reader = { key -> if (key == "cjkSpeechCps") 13.0 else null }
        assertEquals(26 / 13.0 + 0.6, NavEngine.speechSeconds("a".repeat(26)), 1e-9)
        TuneOverride.reader = { key -> if (key == "cjkSpeechCps") 0.0 else null }
        assertTrue(NavEngine.speechSeconds("a".repeat(20)) <= 20 / 2.0 + 0.6 + 1e-9)
    }
}
