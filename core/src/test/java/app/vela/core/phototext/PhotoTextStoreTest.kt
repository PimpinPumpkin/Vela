package app.vela.core.phototext

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoTextStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun text(s: String) = PhotoText(
        listOf(PhotoLine(PhotoQuad(0.5f, 0.5f, 0.2f, 0.1f, 0f), "Suppe", s, 0xFF000000L, 0xFFFFFFFFL, PhotoTextAlignment.LEFT)), "de", "en",
    )

    @Test fun aTranslatedPhotoIsStillThereAfterARestart() {
        val f = File(tmp.root, "cache/photos.json")
        PhotoTextStore(f).put("https://example.com/a", "en", "", text("Soup"))
        assertEquals("Soup", PhotoTextStore(f).get("https://example.com/a", "en")!!.lines.single().translated)
        assertFalse("the address is not written", f.readText().contains("example.com"))
    }

    @Test fun languagesAndThePickedSourceAreKeptApart() {
        val s = PhotoTextStore(File(tmp.root, "p.json"))
        s.put("u", "en", "", text("Soup"))
        s.put("u", "en", "nl", text("Dutch"))
        assertEquals("Soup", s.get("u", "en")!!.lines.single().translated)
        assertEquals("Dutch", s.get("u", "en", "nl")!!.lines.single().translated)
        assertNull(s.get("u", "fr"))
    }

    @Test fun theLeastRecentlyUsedGoesFirst() {
        val s = PhotoTextStore(File(tmp.root, "p.json"), max = 2)
        s.put("a", "en", "", text("A")); s.put("b", "en", "", text("B"))
        s.get("a", "en")
        s.put("c", "en", "", text("C"))
        assertNull(s.get("b", "en"))
        assertEquals("A", s.get("a", "en")!!.lines.single().translated)
    }

    @Test fun aBrokenFileIsReadAsEmpty() {
        val f = File(tmp.root, "p.json").apply { writeText("{") }
        assertNull(PhotoTextStore(f).get("a", "en"))
    }

    @Test fun sameLanguageKeepsTheLinesWithoutATranslation() {
        val same = text("Soup").asSameLanguage()
        assertTrue(same.isSameLanguageOnly)
        assertEquals("Suppe", same.lines.single().original)
        assertFalse(text("Soup").isSameLanguageOnly)
    }

    @Test fun languageTagsMatchByTheirFirstPart() {
        assertTrue(PhotoLanguages.match("en", "en-US"))
        assertFalse(PhotoLanguages.match("ja", "en"))
        assertFalse(PhotoLanguages.match("", "en"))
        assertEquals("en", PhotoLanguages.of(null))
        assertEquals("ja", PhotoLanguages.of("ja-JP"))
    }
}
