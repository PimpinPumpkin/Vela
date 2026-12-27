package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Test

/** Round 2: second columns, romanization neighbors and lines printed in two scripts (synthetic lines, invented dishes). */
class PhotoBilingualLinesTest {
    private fun line(text: String, cx: Float, cy: Float, w: Float, translated: String, lang: String, para: Int = -1) =
        PhotoLine(PhotoQuad(cx, cy, w, 0.012f, 0f), text, translated, 0xFF000000L, 0xFFFFFFFFL, PhotoTextAlignment.LEFT, paragraph = para, sourceLanguage = lang)

    private fun page(vararg l: PhotoLine) = PhotoText(l.toList(), "zh", "en")

    @Test
    fun aSecondColumnItemIsNotSkippedByTheEnglishOfTheFirstColumn() {
        val out = PhotoBilingual.apply(
            page(
                line("Pepper Beef Bun", 0.20f, 0.100f, 0.25f, "", "en"), line("胡椒牛肉包", 0.17f, 0.113f, 0.12f, "Pepper beef bun", "zh", 0),
                line("Sweet Corn Soup", 0.20f, 0.200f, 0.25f, "", "en"), line("玉米羹", 0.15f, 0.213f, 0.09f, "Corn soup", "zh", 1),
                // second column: one Chinese-only item on the row of the first column's first English line
                line("清炒时蔬", 0.75f, 0.101f, 0.12f, "Stir-fried vegetables", "zh", 2),
            ),
            "en",
        )
        assertEquals(2, out.skippedBilingual)
        assertEquals(1, out.translated)
        assertEquals("Stir-fried vegetables", out.text.lines.last().translated)
    }

    @Test
    fun aListOfEnglishNamesWithItsForeignColumnBesideItStillSkips() {
        val out = PhotoBilingual.apply(
            page(
                line("Plain Rice Broth", 0.2f, 0.30f, 0.2f, "", "en"), line("白粥底", 0.8f, 0.301f, 0.08f, "Rice broth", "zh", 0),
                line("Tomato Broth", 0.2f, 0.34f, 0.2f, "", "en"), line("番茄底", 0.8f, 0.341f, 0.08f, "Tomato broth", "zh", 1),
            ),
            "en",
        )
        assertEquals(2, out.skippedBilingual); assertEquals(0, out.translated)
    }

    @Test
    fun aRomanizationBelowTheLineIsNotItsTranslation() {
        val zh = PhotoBilingual.apply(page(line("牛百叶", 0.3f, 0.10f, 0.1f, "Beef tripe", "zh", 0), line("Niu Baiye", 0.3f, 0.113f, 0.1f, "", "en")), "en")
        assertEquals(0, zh.skippedBilingual); assertEquals(1, zh.translated)
        val ko = PhotoText(listOf(line("김치찌개", 0.3f, 0.10f, 0.1f, "Kimchi stew", "ko", 0), line("Kimchi Jjigae", 0.3f, 0.113f, 0.12f, "", "en")), "ko", "en")
        assertEquals(1, PhotoBilingual.apply(ko, "en").translated)
        // a real English name below is still a bilingual pair
        assertEquals(1, PhotoBilingual.apply(page(line("牛百叶", 0.3f, 0.10f, 0.1f, "Beef tripe", "zh", 0), line("Beef Tripe", 0.3f, 0.113f, 0.1f, "", "en")), "en").skippedBilingual)
    }

    @Test
    fun japaneseReadAloudBelowTheLineIsNotItsTranslationButALoanwordIs() {
        fun jp(name: String, below: String, tr: String) = PhotoText(
            listOf(line(name, 0.3f, 0.10f, 0.2f, tr, "ja", 0), line(below, 0.3f, 0.113f, 0.2f, "", "en")), "ja", "en",
        )
        assertEquals(1, PhotoBilingual.apply(jp("だし巻き玉子", "Dashimaki tamago", "Rolled omelet"), "en").translated)
        // the loanword shares its word with the translation: it is the English name, so the pair is bilingual
        assertEquals(1, PhotoBilingual.apply(jp("枝豆", "Edamame", "Edamame"), "en").skippedBilingual)
    }

    @Test
    fun aPriceWithAUnitWordBesideTheLineIsNotItsTranslation() {
        val out = PhotoBilingual.apply(page(line("김치찌개", 0.2f, 0.10f, 0.15f, "Kimchi stew", "ko", 0), line("8500 won", 0.6f, 0.101f, 0.12f, "", "en")), "en")
        assertEquals(0, out.skippedBilingual); assertEquals(1, out.translated)
    }

    @Test
    fun aLinePrintedInTwoScriptsWithOnlyARomanizationIsTranslated() {
        val out = PhotoBilingual.apply(page(line("牛肉 Niu Rou", 0.3f, 0.1f, 0.2f, "Beef", "zh", 0)), "en")
        assertEquals(0, out.skippedBilingual); assertEquals(1, out.translated)
        assertEquals(0, PhotoBilingual.apply(page(line("汤类 Soups", 0.3f, 0.1f, 0.2f, "Soups", "zh", 0)), "en").translated)
    }
}
