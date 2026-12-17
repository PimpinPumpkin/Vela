package app.vela.core.translate

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** English for an official text: one request per text, none for English, Google only when Bing gives nothing and Google is on. */
class EnglishTextTest {
    private val page = """<html><script>_G={IG:"AB12CD34EF56"};</script><div data-iid="translator.5026"></div><script>var params_AbusePreventionHelper = [1795954788548,"tok_en-1",3600000];</script></html>"""

    private inner class Fake(val bing: (String) -> String?, val google: String? = null) : TranslateHttp {
        val urls = ArrayList<String>()
        val forms = ArrayList<Map<String, String>>()
        override suspend fun fetch(url: String, form: Map<String, String>?): String? {
            urls += url
            if (form != null) { forms += form; return bing(form.getValue("text")) }
            return if ("translate.googleapis.com" in url) google else page
        }
    }

    private fun answer(en: String, lang: String) = """[{"translations":[{"text":"$en","to":"en"}],"detectedLanguage":{"language":"$lang"}}]"""

    @Test fun aForeignResultIsTranslatedOnce() = runBlocking {
        val http = Fake({ answer("Good hygiene", "es") })
        val t = EnglishText(http, { true })
        assertEquals("Good hygiene", t.of("Buena higiene"))
        assertEquals("Good hygiene", t.of(" Buena higiene "))
        assertEquals(2, http.urls.size) // the page once, the text once
        assertEquals("tok_en-1", http.forms.single()["token"])
        assertEquals("1795954788548", http.forms.single()["key"])
    }

    @Test fun englishAsksNothingAndAnUnchangedAnswerIsKept() = runBlocking {
        val http = Fake({ answer("Pass", "en") })
        val t = EnglishText(http, { true })
        assertNull(t.of("There is a good place and the staff was very friendly"))
        assertTrue(http.urls.isEmpty())
        assertNull(t.of("Bestanden")); assertNull(t.of("Bestanden"))
        assertEquals(2, http.urls.size)
        assertNull(t.of("x".repeat(EnglishText.MAX_CHARS + 1)))
    }

    @Test fun googleAnswersOnlyWhenBingFailsAndGoogleIsOn() = runBlocking {
        val reply = """[[["Closed by ","Geschlossen ",null],["order","Anordnung",null]],null,"de"]"""
        assertEquals("Closed by order", EnglishText(Fake({ null }, reply), { true }).of("Geschlossen Anordnung"))
        val off = Fake({ null }, reply)
        assertNull(EnglishText(off, { false }).of("Geschlossen Anordnung"))
        assertFalse(off.urls.any { "googleapis" in it })
    }

    @Test fun aFailureLeavesBingAloneForAMinute() = runBlocking {
        var now = 0L
        val http = Fake({ null })
        val t = EnglishText(http, { false }, { now })
        t.of("Bonjour tout le monde"); val after = http.urls.size
        t.of("Merci beaucoup pour tout"); assertEquals(after, http.urls.size)
        now += 61_000; t.of("Merci beaucoup pour tout"); assertTrue(http.urls.size > after)
    }

    @Test fun brokenRepliesAreNoTranslation() {
        assertNull(EnglishText.parsePage("<html></html>", 0L))
        assertNull(EnglishText.parseReply("""{"ShowCaptcha":true}"""))
        assertNull(EnglishText.parseGoogle("<html>"))
        assertNull(EnglishText.parseGoogle("[]"))
    }
}
