package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Round 3: a romanization below a foreign line is never its translation (layouts of the four test menus, invented dishes). */
class PhotoBilingualColumnsTest {
    private fun line(text: String, cx: Float, cy: Float, w: Float, translated: String, lang: String, para: Int = -1, h: Float = 0.02f) =
        PhotoLine(PhotoQuad(cx, cy, w, h, 0f), text, translated, 0xFF000000L, 0xFFFFFFFFL, PhotoTextAlignment.LEFT, paragraph = para, sourceLanguage = lang)

    // Seoul menu: a Hangul name, its romanization under it (either line may be labeled "ko" or "en"), a price on the right.
    private val seoul = listOf(
        Triple("김치찌개", "Kimchi Jjigae", "Kimchi stew"), Triple("순두부찌개", "Sundubu Jjigae", "Soft tofu stew"),
        Triple("떡볶이", "Tteokbokki", "Rice cakes"), Triple("비빔밥", "Bibimbap", "Bibimbap"), Triple("불고기", "Bulgogi", "Bulgogi"),
        Triple("해물파전", "Haemul Pajeon", "Seafood pancake"), Triple("냉면", "Naengmyeon", "Cold noodles"), Triple("삼겹살", "Pork Belly", "Pork belly"),
    )

    private fun seoulPage(latinLang: String, latinSpelling: (String) -> String = { it }): PhotoText {
        val l = ArrayList<PhotoLine>()
        seoul.forEachIndexed { i, (ko, ro, en) ->
            val cy = (170f + i * 150f + 25f) / 1400f
            l += line(ko, 0.165f, cy, 0.17f, en, "ko", i * 2)
            l += line(latinSpelling(ro), 0.165f, cy + 0.04f, 0.17f, "", latinLang, i * 2 + 1)
            l += line("${8000 + 500 * ((170 + i * 150) / 150)} won", 0.82f, cy + 0.007f, 0.1f, "", "en", 100 + i)
        }
        return PhotoText(l, "ko", "en")
    }

    private fun translatedNames(out: PhotoBilingual.Outcome) = out.text.lines.filter { it.translated.isNotBlank() }.map { it.original }

    @Test
    fun everyHangulNameWithOnlyItsRomanizationUnderItIsTranslatedExceptTheRealEnglishOne() {
        for (lang in listOf("en", "ko")) {
            val out = PhotoBilingual.apply(seoulPage(lang), "en", 1000f / 1400f)
            assertEquals("latin lang $lang", seoul.map { it.first }.filter { it != "삼겹살" }.toSet(), translatedNames(out).toSet() - "삼겹살")
            assertEquals(1, out.skippedBilingual) // "Pork Belly" is English: that pair stays as photographed
        }
    }

    @Test
    fun aMisspelledOrDifferentlySpelledRomanizationIsStillOne() {
        // single j, k for g, no doubled consonants: the spellings menus really use
        val out = PhotoBilingual.apply(seoulPage("en") { it.replace("Jj", "J").replace("Tt", "T").replace("kk", "k") }, "en", 1000f / 1400f)
        assertEquals(7, out.translated)
    }

    @Test
    fun romanizationOfHangulIsRevisedRomanization() {
        assertEquals("gimchijjigae", PhotoBilingual.romanizeHangul("김치찌개"))
        assertEquals("naengmyeon", PhotoBilingual.romanizeHangul("냉면"))
        assertEquals("bibimbab", PhotoBilingual.romanizeHangul("비빔밥")) // final b: the fold treats b and p alike
        assertTrue(PhotoBilingual.hangulReadAloud("불고기", "Bulgogi"))
        assertFalse(PhotoBilingual.hangulReadAloud("삼겹살", "Pork Belly"))
        assertFalse(PhotoBilingual.hangulReadAloud("계란말이", "Rolled Omelet"))
    }

    // Tokyo menu: two columns, a name with its romaji under it; one romaji word stays in the translation.
    @Test
    fun aJapaneseNameWhoseTranslationKeepsOneRomajiWordIsStillReadAloudNotTranslated() {
        fun jp(name: String, below: String, tr: String) = PhotoText(
            listOf(line(name, 0.3f, 0.10f, 0.3f, tr, "ja", 0), line(below, 0.3f, 0.13f, 0.2f, "", "en")), "ja", "en",
        )
        assertEquals(1, PhotoBilingual.apply(jp("焼き鳥盛り合わせ", "Yakitori moriawase", "Assorted yakitori"), "en").translated)
        assertEquals(1, PhotoBilingual.apply(jp("焼き鳥盛り合わせ", "Yakitori moriawase", "Yakitori assortment"), "en").translated)
        assertEquals(1, PhotoBilingual.apply(jp("焼き鳥盛り合わせ", "Yakitori moriawase", "Yakitori Moriawase (Assorted"), "en").translated) // the romaji is repeated inside the translation
        // a loanword that is the whole translation is still the English name
        assertEquals(1, PhotoBilingual.apply(jp("枝豆", "Edamame", "Edamame"), "en").skippedBilingual)
    }

    @Test
    fun aPriceWithAShortUnitWordIsNeverAPartnerWhateverItsDigitsOrLetters() {
        for (price in listOf("50 yen", "350 yen", "8500 won", "USD 12.5", "9 €", "12,50 eur")) {
            val out = PhotoBilingual.apply(
                PhotoText(listOf(line("焼き鳥盛り合わせ", 0.2f, 0.13f, 0.3f, "Assorted skewers", "ja", 0), line(price, 0.43f, 0.132f, 0.09f, "", "")), "ja", "en"), "en",
            )
            assertEquals(price, 0, out.skippedBilingual)
        }
    }

    @Test
    fun aSmallerEnglishLineJustOverOneLineBelowALargerNameIsStillItsPartner() {
        // measured on a German and a Thai menu: name 0.021 tall, English 0.015 tall, gap 0.019 (1.27 of the smaller line)
        val de = PhotoText(listOf(line("Rinderrouladen", 0.2f, 0.5585f, 0.27f, "Beef roulades", "de", 0, h = 0.021f), line("Beef rolls", 0.13f, 0.5955f, 0.12f, "", "", 1, h = 0.015f)), "de", "en")
        assertEquals(1, PhotoBilingual.apply(de, "en").skippedBilingual)
        // two menu items a whole row apart are still not partners
        val apart = PhotoText(listOf(line("Rinderrouladen", 0.2f, 0.50f, 0.27f, "Beef roulades", "de", 0, h = 0.021f), line("Beef rolls", 0.2f, 0.60f, 0.12f, "", "", 1, h = 0.015f)), "de", "en")
        assertEquals(0, PhotoBilingual.apply(apart, "en").skippedBilingual)
    }

    @Test
    fun theEnglishLineOfASkippedPairLosesItsShareOfTheSplitTranslation() {
        // A Hindi name and its English line are joined into one paragraph, and "Potato and cauliflower sabzi" is split across them
        val hi = PhotoText(
            listOf(line("आलू गोभी की सब्ज़ी", 0.2f, 0.29f, 0.3f, "Potato and", "hi", 0, h = 0.036f), line("Potato and cauliflower", 0.2f, 0.324f, 0.28f, "cauliflower sabzi", "hi", 0, h = 0.014f)),
            "hi", "en",
        )
        val out = PhotoBilingual.apply(hi, "en")
        assertEquals(1, out.skippedBilingual); assertEquals(0, out.translated)
        assertTrue(out.text.lines.all { it.translated.isBlank() })
    }

    @Test
    fun aKoreanNameWithAnEnglishNameUnderItStillSkips() {
        val ko = PhotoText(listOf(line("삼겹살", 0.3f, 0.10f, 0.1f, "Pork belly", "ko", 0), line("Grilled Pork Belly", 0.3f, 0.13f, 0.2f, "", "en")), "ko", "en")
        assertEquals(1, PhotoBilingual.apply(ko, "en").skippedBilingual)
    }

    @Test
    fun theTraceNamesTheTestThatFiredForEverySkippedLine() {
        val log = ArrayList<String>()
        PhotoBilingual.apply(seoulPage("en"), "en", 1000f / 1400f) { log += it }
        assertTrue(log.any { it.startsWith("skip[") && it.contains("stacked") })
        assertTrue(log.any { it.contains("romanization (hangul-phonetic)") || it.contains("romanization (pinyin-or-clue)") })
    }
}
