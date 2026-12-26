package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A section heading above a big dish name is not its translation; "Shaoxing wine" is an English name, not a reading. */
class PhotoBilingualHeadingTest {
    private fun line(text: String, cx: Float, cy: Float, w: Float, h: Float, translated: String, lang: String, para: Int) =
        PhotoLine(PhotoQuad(cx, cy, w, h, 0f), text, translated, 0xFF000000L, 0xFFFFFFFFL, PhotoTextAlignment.LEFT, paragraph = para, sourceLanguage = lang)

    private fun menu() = PhotoText(
        listOf(
            line("FOOD", 0.15f, 0.30f, 0.08f, 0.015f, "", "en", 0),
            line("焼餃子", 0.17f, 0.335f, 0.12f, 0.03f, "Grilled dumplings", "ja", 1),
            line("ALCOHOL", 0.65f, 0.30f, 0.10f, 0.015f, "", "en", 2),
            line("生ビール", 0.67f, 0.335f, 0.12f, 0.03f, "Draft beer", "ja", 3),
        ), "ja", "en",
    )

    @Test fun dishNamesUnderSectionHeadingsAreTranslated() {
        val out = PhotoBilingual.apply(menu(), "en", 1f)
        assertEquals(0, out.skippedBilingual)
        assertEquals(listOf("焼餃子", "生ビール"), out.text.lines.filter { it.translated.isNotBlank() }.map { it.original })
    }

    @Test fun anEnglishLineUnderTheNameIsStillItsTranslation() {
        val withEnglish = menu().let { it.copy(lines = it.lines + line("grilled dumplings", 0.17f, 0.37f, 0.12f, 0.02f, "", "en", 4)) }
        val out = PhotoBilingual.apply(withEnglish, "en", 1f)
        assertEquals(1, out.skippedBilingual)
        assertEquals(listOf("生ビール"), out.text.lines.filter { it.translated.isNotBlank() }.map { it.original })
    }

    @Test fun headingShape() {
        assertTrue(PhotoBilingual.sectionHeading("SOFT DRINK"))
        assertTrue(PhotoBilingual.sectionHeading("TAKE OUT"))
        assertFalse(PhotoBilingual.sectionHeading("grilled dumplings"))
        assertFalse(PhotoBilingual.sectionHeading("Soft drink"))
        assertFalse(PhotoBilingual.sectionHeading("A B C D E"))
    }

    @Test fun englishNamesOfTeaAndWineAreNotReadings() {
        assertFalse(PhotoBilingual.looksRomanized("紹興酒", "Shaoxing wine"))
        assertFalse(PhotoBilingual.looksRomanized("ウーロン茶", "Oolong tea"))
        assertTrue(PhotoBilingual.looksRomanized("牛百叶", "Niu Baiye"))
    }
}
