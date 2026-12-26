package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic OCR line sets (invented dishes): a bilingual table is left alone, single-language pages are fully translated. */
class PhotoBilingualTest {
    private fun line(text: String, cx: Float, cy: Float, w: Float, translated: String, lang: String = "", para: Int = -1, h: Float = 0.012f) =
        PhotoLine(PhotoQuad(cx, cy, w, h, 0f), text, translated, 0xFF000000L, 0xFFFFFFFFL, PhotoTextAlignment.LEFT, paragraph = para, sourceLanguage = lang)

    private fun text(vararg l: PhotoLine) = PhotoText(l.toList(), "zh", "en")

    // English item with its Chinese line right under it, three rows, one column.
    private fun bilingual() = text(
        line("Grilled Lamb Skewer (3pcs)", 0.30f, 0.100f, 0.30f, "", "en"),
        line("烤羊肉串", 0.22f, 0.113f, 0.12f, "Grilled lamb skewers", "zh", 0),
        line("Pickled Radish (small)", 0.30f, 0.140f, 0.26f, "", "en"),
        line("腌萝卜", 0.20f, 0.153f, 0.09f, "Pickled radish", "zh", 1),
        line("Jade Noodle Soup", 0.30f, 0.180f, 0.22f, "", "en"),
        line("翡翠汤面", 0.21f, 0.193f, 0.11f, "Jade noodle soup", "zh", 2),
    )

    @Test
    fun foreignLineWithEnglishDirectlyAboveIsNotTranslated() {
        val out = PhotoBilingual.apply(bilingual(), "en")
        assertEquals(3, out.sourceLines)
        assertEquals(3, out.skippedBilingual)
        assertEquals(0, out.translated)
        assertTrue(out.text.lines.all { it.translated.isBlank() && it.paragraph == -1 })
    }

    @Test
    fun foreignLineWithEnglishBelowOrBesideIsNotTranslated() {
        val below = PhotoBilingual.apply(text(line("清蒸鲈鱼", 0.3f, 0.10f, 0.10f, "Steamed bass", "zh", 0), line("Steamed Sea Bass", 0.3f, 0.113f, 0.2f, "", "en")), "en")
        assertEquals(1, below.skippedBilingual)
        // Broth list: English on the left of the row, Chinese far to the right on the same row.
        val beside = PhotoBilingual.apply(text(line("Mild Mushroom Broth", 0.20f, 0.30f, 0.22f, "", "en"), line("菌汤锅", 0.80f, 0.301f, 0.08f, "Mushroom soup pot", "zh", 0)), "en")
        assertEquals(1, beside.skippedBilingual)
        assertEquals(0, beside.translated)
    }

    @Test
    fun anIsolatedForeignLineIsStillTranslated() {
        val page = bilingual().lines + line("今日特价", 0.30f, 0.40f, 0.10f, "Today's special", "zh", 3)
        val out = PhotoBilingual.apply(text(*page.toTypedArray()), "en")
        assertEquals(1, out.translated)
        assertEquals("Today's special", out.text.lines.last().translated)
    }

    @Test
    fun farAwayEnglishAboveDoesNotCount() {
        val out = PhotoBilingual.apply(text(line("Welcome to our shop", 0.3f, 0.10f, 0.3f, "", "en"), line("欢迎光临", 0.3f, 0.30f, 0.1f, "Welcome", "zh", 0)), "en")
        assertEquals(0, out.skippedBilingual)
        assertEquals(1, out.translated)
    }

    @Test
    fun singleLanguagePagesAreFullyTranslated() {
        val jp = PhotoText(
            listOf(
                line("焼き鳥盛り合わせ", 0.3f, 0.10f, 0.25f, "Assorted grilled skewers", "ja", 0),
                line("冷やしトマト", 0.3f, 0.14f, 0.2f, "Chilled tomato", "ja", 1),
                line("ビール小瓶", 0.3f, 0.18f, 0.2f, "Small beer", "ja", 2),
            ),
            "ja", "en",
        )
        val out = PhotoBilingual.apply(jp, "en")
        assertEquals(3, out.translated); assertEquals(0, out.skippedBilingual)
        // A French page: Latin neighbors are French, not target text.
        val fr = PhotoText(listOf(line("Poitrine de porc", 0.3f, 0.1f, 0.2f, "Pork belly", "fr", 0), line("Galette de pomme", 0.3f, 0.113f, 0.2f, "Potato pancake", "fr", 1)), "fr", "en")
        val frOut = PhotoBilingual.apply(fr, "en")
        assertEquals(2, frOut.translated); assertEquals(0, frOut.skippedBilingual)
    }

    @Test
    fun aHeadingPrintedInTwoLanguagesIsLeftAlone() {
        val out = PhotoBilingual.apply(text(line("SOUPS 汤类", 0.3f, 0.1f, 0.2f, "SOUPS Soups", "zh", 0)), "en")
        assertEquals(0, out.translated)
    }

    @Test
    fun allTargetPageHasNothingToTranslate() {
        val out = PhotoBilingual.apply(text(line("Open daily", 0.3f, 0.1f, 0.2f, "", "en"), line("Cash only", 0.3f, 0.13f, 0.2f, "", "en")), "en")
        assertEquals(0, out.sourceLines); assertEquals(0, out.translated)
    }

    @Test
    fun aRomanizationIsNotATranslation() {
        assertTrue(PhotoBilingual.looksRomanized("牛百叶", "Niu Baiye"))
        assertTrue(PhotoBilingual.looksRomanized("唐生菜", "Tang Shengrong"))
        assertTrue(PhotoBilingual.looksRomanized("牛肉", "niú ròu"))
        assertFalse(PhotoBilingual.looksRomanized("柠檬茶", "Lemon Tea"))
        assertFalse(PhotoBilingual.looksRomanized("豆腐", "Tofu"))
        assertFalse(PhotoBilingual.looksRomanized("Pork", "Pork"))
        val out = PhotoBilingual.apply(text(line("牛百叶", 0.3f, 0.5f, 0.1f, "Niu Baiye", "zh", 0)), "en")
        assertEquals(1, out.romanized); assertEquals("", out.text.lines[0].translated)
    }

    @Test
    fun linesOfOneParagraphInDifferentColumnsAreSeparateItems() {
        // A heading and its two column labels share a row and one paragraph; the labels stack with each other only.
        val p = PhotoText(
            listOf(
                line("Dumplings", 0.20f, 0.50f, 0.15f, "Dumplings", "zh", 5),
                line("Rd 1", 0.55f, 0.50f, 0.05f, "Rd 1", "zh", 5),
                line("Rd 2", 0.65f, 0.50f, 0.05f, "Rd 2", "zh", 5),
                line("Rd 3", 0.55f, 0.512f, 0.05f, "Rd 3", "zh", 5),
            ),
            "zh", "en",
        )
        val ids = PhotoBilingual.splitParagraphsByColumn(p.lines).map { it.paragraph }
        assertEquals(ids[1], ids[3])
        assertTrue(ids[0] != ids[1]); assertTrue(ids[2] != ids[1]); assertTrue(ids[0] != ids[2])
    }

    @Test
    fun aWrappedSentenceStaysOneParagraph() {
        val p = listOf(line("第一行文字内容", 0.3f, 0.5f, 0.3f, "A", "zh", 2), line("第二行文字内容", 0.3f, 0.513f, 0.28f, "B", "zh", 2))
        assertEquals(listOf(2, 2), PhotoBilingual.splitParagraphsByColumn(p).map { it.paragraph })
    }
}
