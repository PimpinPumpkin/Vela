package app.vela.core.placedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BingTranslatorTest {
    private val page = """<div id="rich_tta" data-iid="translator.5023"></div><script>_G={IG:"0A1B2C3D",x:1};
        var params_AbusePreventionHelper = [1700000000000,"aToken-_x",3600000];</script>"""

    @Test fun `the page gives the ids, the key and the token`() {
        val s = BingTranslator.parsePage(page, 7L)!!
        assertEquals(listOf("0A1B2C3D", "translator.5023", "1700000000000", "aToken-_x"), listOf(s.ig, s.iid, s.key, s.token))
        assertNull(BingTranslator.parsePage("<html>nothing</html>", 7L))
    }

    @Test fun `the reply gives the text, an error gives nothing`() {
        assertEquals("Open every day", BingTranslator.parseReply("""[{"translations":[{"text":" Open every day ","to":"en"}],"detectedLanguage":{"language":"fr"}}]"""))
        assertEquals("fr", BingTranslator.parseLanguage("""[{"translations":[{"text":" Open every day ","to":"en"}],"detectedLanguage":{"language":"fr"}}]"""))
        assertNull(BingTranslator.parseReply("""{"statusCode":400,"errorMessage":""}"""))
        assertNull(BingTranslator.parseReply("<html>"))
    }

    @Test fun `languages under Bing's names`() {
        assertEquals(listOf("he", "zh-Hans", "nb", "de"), listOf("iw", "zh", "no", "de").map(BingTranslator::code))
    }

    @Test fun `a pushed path stays on Bing and keeps its two values`() {
        assertTrue(BingTranslator.usablePath(BingTranslator.DEFAULT_PATH))
        assertFalse(BingTranslator.usablePath("//evil.example/x?{IG}{IID}"))
        assertFalse(BingTranslator.usablePath("/ttranslatev3?IG={IG}"))
    }

    @Test fun `english text is known without asking`() {
        assertTrue(BingTranslator.looksEnglish("The food was good and the staff very friendly"))
        assertFalse(BingTranslator.looksEnglish("On a adore ce service"))
        assertFalse(BingTranslator.looksEnglish("Muy bueno"))
        assertFalse(BingTranslator.looksEnglish("Kaffee und Kuchen für alle"))
    }
}
