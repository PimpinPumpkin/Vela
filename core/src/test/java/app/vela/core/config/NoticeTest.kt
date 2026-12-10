package app.vela.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NoticeTest {
    private val json = """
        {"id": "search-down", "level": "error", "title": "Search is down", "body": "A fix is on the way.",
         "url": "https://example.org/en",
         "text": {
           "de": {"title": "Die Suche ist ausgefallen", "body": "Ein Fix ist unterwegs."},
           "pt_BR": {"title": "A busca caiu", "body": "Uma correção está a caminho.", "url": "https://example.org/pt"},
           "zh-TW": {"title": "搜尋暫停", "body": "正在修復。"},
           "iw": {"title": "החיפוש לא עובד", "body": "תיקון בדרך."},
           "fr": {"body": "no title, skipped"}
         }}
    """.trimIndent()

    private val notice = Notice.parse(json)!!

    @Test fun parsesTheEnglishFieldsAndEveryLanguageWithATitle() {
        assertEquals("search-down", notice.id)
        assertEquals(Notice.LEVEL_ERROR, notice.level)
        assertEquals("Search is down", notice.title)
        assertEquals(setOf("de", "pt_BR", "zh-TW", "iw"), notice.text.keys)
    }

    @Test fun picksTheWholeTagThenTheLanguageThenAnyOfThatLanguage() {
        assertEquals("Die Suche ist ausgefallen", notice.inLanguage("de").title)
        assertEquals("A busca caiu", notice.inLanguage("pt-br").title)
        // Portugal's Portuguese has no entry of its own: Brazil's is closer than English.
        assertEquals("A busca caiu", notice.inLanguage("pt").title)
        assertEquals("搜尋暫停", notice.inLanguage("zh-tw").title)
        assertEquals("搜尋暫停", notice.inLanguage("zh").title)
    }

    @Test fun hebrewMatchesUnderEitherCode() {
        assertEquals("החיפוש לא עובד", notice.inLanguage("he").title)
    }

    @Test fun aMissingLanguageIsEnglishAndAMissingUrlKeepsTheEnglishOne() {
        val fr = notice.inLanguage("fr")
        assertEquals("Search is down", fr.title)
        assertEquals("A fix is on the way.", fr.body)
        assertEquals("https://example.org/en", notice.inLanguage("de").url)
        assertEquals("https://example.org/pt", notice.inLanguage("pt-br").url)
        assertEquals(Notice.LEVEL_ERROR, notice.inLanguage("de").level)
    }

    @Test fun aNoticeWithoutAnIdOrATitleIsNoNotice() {
        assertNull(Notice.parse("""{"title": "x"}"""))
        assertNull(Notice.parse("""{"id": "x"}"""))
        assertNull(Notice.parse("not json"))
        assertEquals(Notice.LEVEL_INFO, Notice.parse("""{"id": "x", "title": "y"}""")!!.level)
    }
}
