package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The scripts that come with a reader of their own: telling them apart, picking the reader, and repairing its lines. */
class OfflineScriptTextTest {
    @Test fun aPhotoOfEachScriptIsToldApart() {
        val samples = mapOf(
            OfflineScript.CYRILLIC to "Борщ со сметаной", OfflineScript.ARABIC to "حمص بالطحينة", OfflineScript.DEVANAGARI to "पनीर मसाला",
            OfflineScript.TAMIL to "மசாலா தோசை", OfflineScript.TELUGU to "మసాలా దోశ", OfflineScript.THAI to "ต้มยำกุ้ง",
            OfflineScript.GREEK to "Χωριάτικη σαλάτα", OfflineScript.KOREAN to "김치찌개",
        )
        for ((script, text) in samples) assertEquals(text, script, OfflinePhotoPolicy.photoScript(listOf(text, "350", "12,50 €")))
        // One Greek letter in Latin print changes nothing.
        assertEquals(OfflineScript.LATIN, OfflinePhotoPolicy.scriptOf("β-carotene smoothie"))
        assertEquals(OfflineScript.JAPANESE, OfflinePhotoPolicy.photoScript(listOf("생맥주", "ビール")))
    }

    @Test fun theReaderThatWritesItsOwnScriptIsPicked() {
        val latin = listOf("Steak frites" to 0.99f, "8,50" to 0.9f)
        val russian = listOf("Пельмени" to 0.98f, "350P" to 0.9f)
        assertNull(OfflineScriptText.pickReader(mapOf(OfflineScript.CYRILLIC to latin, OfflineScript.GREEK to latin)))
        assertEquals(OfflineScript.CYRILLIC, OfflineScriptText.pickReader(mapOf(OfflineScript.CYRILLIC to russian, OfflineScript.GREEK to latin)))
        // A sign's short Thai line beside long English ones is enough.
        val sign = listOf("Private Property, All Rights Reserved" to 0.97f, "ที่ส่วนบุคคล" to 0.95f)
        assertEquals(OfflineScript.THAI, OfflineScriptText.pickReader(mapOf(OfflineScript.THAI to sign)))
        // Look-alike letters in a Latin word, or a line it is not sure of, are not enough.
        assertNull(OfflineScriptText.pickReader(mapOf(OfflineScript.GREEK to listOf("OPEKTIKA ΩΠ" to 0.9f))))
        assertNull(OfflineScriptText.pickReader(mapOf(OfflineScript.THAI to listOf("กขคงจช" to 0.5f))))
        assertNull(OfflineScriptText.pickReader(emptyMap()))
        // Two readers qualify on a Greek sign: the one surer of the whole sample is Greek's.
        val greek = listOf("\u039A\u03C1\u03B1\u03BD\u03B9\u03CE\u03BD\u03B1\u03C2" to 0.96f, "\u03A4\u039F\u0399\u039A\u0397" to 0.9f)
        val spelledInCyrillic = listOf("Kpavicivas" to 0.82f, "\u0422\u041E\u0419\u0406\u041A\u041D \u041A\u041E\u0406\u041D\u041E\u0422\u041D\u0422\u0410" to 0.9f)
        val both = mapOf(OfflineScript.CYRILLIC to spelledInCyrillic, OfflineScript.GREEK to greek)
        assertEquals(OfflineScript.GREEK, OfflineScriptText.pickReader(both))
        // Where the country writes one of the two, that one is taken.
        assertEquals(OfflineScript.CYRILLIC, OfflineScriptText.pickReader(both, setOf(OfflineScript.CYRILLIC)))
        assertEquals(OfflineScript.GREEK, OfflineScriptText.pickReader(both, setOf(OfflineScript.THAI)))
        // "KAKATIYA" written in Greek capitals that look the same.
        assertNull(OfflineScriptText.pickReader(mapOf(OfflineScript.GREEK to listOf("\u039A\u0391\u039A\u0391\u03A4\u0399\u03A5\u0391" to 0.98f))))
        assertFalse(OfflineScriptText.usesScriptLine(OfflineScript.GREEK, "KAKATIYA", 0.98f, "\u039A\u0391\u039A\u0391\u03A4\u0399\u03A5\u0391"))
    }

    @Test fun theLinesTheBaseReaderMadeNoWordsOfAreTriedFirst() {
        val base = List(10) { "Fish and chips" to 0.99f } + listOf("" to 0f, "wnva" to 0.6f)
        val widths = List(10) { 100f + it } + listOf(20f, 30f)
        val tried = OfflineScriptText.sample(base, widths)
        assertEquals(listOf(11, 10, 9, 8), tried.take(4))
        assertEquals(OfflineScriptText.SAMPLE_LINES, tried.size)
    }

    @Test fun theEnglishHalfOfASignKeepsTheBaseReadersLine() {
        val thai = OfflineScript.THAI
        assertFalse(OfflineScriptText.usesScriptLine(thai, "Private Property", 0.99f, "Private Propertv"))
        assertTrue(OfflineScriptText.usesScriptLine(thai, "wnva", 0.6f, "ทางขึ้นเขา"))
        assertTrue(OfflineScriptText.usesScriptLine(thai, "Waanana", 0.9f, "ที่ส่วนบุคคล"))
        assertTrue(OfflineScriptText.usesScriptLine(thai, "B120", 0.9f, "฿120"))
    }

    @Test fun priceMarksReadAsLettersAreRestored() {
        assertEquals("350 \u20BD", OfflineScriptText.mend(OfflineScript.CYRILLIC, "350P"))
        assertEquals("350 \u20BD", OfflineScriptText.mend(OfflineScript.CYRILLIC, "350 P"))
        assertEquals("2 Pepsi", OfflineScriptText.mend(OfflineScript.CYRILLIC, "2 Pepsi"))
        assertEquals("\u0E3F140", OfflineScriptText.mend(OfflineScript.THAI, "B140"))
        assertEquals("AB12", OfflineScriptText.mend(OfflineScript.THAI, "AB12"))
        assertEquals("B2 \u0E1C\u0E31\u0E14", OfflineScriptText.mend(OfflineScript.THAI, "B2 \u0E1C\u0E31\u0E14"))
        assertEquals("\u20B970", OfflineScriptText.mend(OfflineScript.TAMIL, "F70"))
        assertEquals("12 \u0631.\u0633", OfflineScriptText.mend(OfflineScript.ARABIC, "\u0633\u0660\u0631 12"))
        assertEquals("\u20B9220", OfflineScriptText.mend(OfflineScript.DEVANAGARI, "\u0930220"))
        assertEquals("\u092A\u0930 2", OfflineScriptText.mend(OfflineScript.DEVANAGARI, "\u092A\u0930 2"))
        for (price in listOf("\u20AC 350", "\u20BD350")) assertTrue(PhotoMenuText.prices("350 \u20BD").isNotEmpty() && PhotoMenuText.prices(price).isNotEmpty())
    }

    @Test fun anArabicScriptLineComesBackInReadingOrder() {
        // As seen from the left: the price, then the name's letters last to first.
        assertEquals("حمص 15", OfflineScriptText.readingDirection("15 صمح"))
        assertEquals("كباب ٣٢٠،٠٠٠ ريال", OfflineScriptText.readingDirection("لاير ٣٢٠،٠٠٠ بابك"))
        assertEquals("مرغ (2)", OfflineScriptText.readingDirection("(2) غرم"))
        assertEquals("Rs. 850", OfflineScriptText.readingDirection("Rs. 850"))
        assertEquals("چلو کبابی", OfflineScriptText.persian("چلو كبابى"))
    }

    @Test fun arabicAndPersianPricesAreSeen() {
        for (line in listOf("12 \u0631.\u0633", "\u0661\u0665 \u0631\u0633", "45 \u062F.\u0625", "80,000 \u064A\u0627\u0644", "120,000 \u0631\u064A\u06271", "\u0663\u0662\u0660\u060C\u0660\u0660\u0660 \u0631\u064A\u0627\u0644")) {
            assertEquals(line, 1, PhotoMenuText.prices(line).size)
        }
        assertEquals(320000.0, PhotoMenuText.amount("\u0663\u0662\u0660\u060C\u0660\u0660\u0660")!!, 0.001)
    }

    @Test fun anEmptyDictionaryEntryIsTheSpace() {
        // Classes: blank, "a", "b", the empty entry. Steps: a, space, b.
        val logits = floatArrayOf(0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f)
        assertEquals("a b", OfflineOcrMath.ctcDecode(logits, 0, 3, 4, listOf("a", "b", "")).first)
    }

    @Test fun aPhotoCountsAsUnreadWhenFewOfItsBoxesGaveWords() {
        fun sure(vararg lines: List<String>) = lines.flatMap { it }.map { it to 0.95f }
        assertTrue(OfflineScriptText.mostlyUnread(17, sure(List(8) { "350 P" })))
        assertTrue(OfflineScriptText.mostlyUnread(17, sure(listOf("TARHT", "RIOT"), List(7) { "240" })))
        assertFalse(OfflineScriptText.mostlyUnread(17, sure(List(9) { "Steak frites" }, List(8) { "8,50" })))
        assertFalse(OfflineScriptText.mostlyUnread(0, emptyList()))
        assertFalse(OfflineScriptText.mostlyUnread(3, sure(listOf("1", "2", "3"))))
        // What the base reader makes of a dark Tamil menu: letters it is not sure of.
        val garbled = List(8) { "M51 61ML" to 0.64f } + List(7) { "220" to 0.9f }
        assertTrue(OfflineScriptText.mostlyUnread(17, garbled))
    }

    @Test fun theCountrysPackIsOfferedUntilItsReaderIsThere() {
        val catalog = OfflinePhotoManifest.catalog
        val base = setOf(catalog.reader!!.id)
        fun offer(iso: String, installed: Set<String>, target: String = "en") =
            PhotoNotices.unreadScript(catalog, installed, OfflineCountryLanguages.of(iso), target)?.packId
        assertEquals("mt-ru-en", offer("RU", base))
        assertNull(offer("RU", base + "mt-uk-en")) // its reader is the Russian one too
        assertEquals("mt-hi-en", offer("IN", base))
        assertEquals("mt-ta-en", offer("IN", base + "mt-hi-en"))
        assertNull(offer("FR", base))
        assertNull(offer("JP", base))
        assertEquals("mt-ru-en", offer("RU", base, target = "de"))
        assertNull(offer("RU", base, target = "ru"))
    }

    @Test fun packsOfOneScriptShareTheirReader() {
        val packs = OfflinePhotoManifest.catalog.translators
        val readers = listOf("ru", "uk", "bg", "be").map { l -> packs.first { it.from == l }.readerFile }
        assertNotNull(readers.first())
        assertEquals(1, readers.distinct().size)
        assertNull(packs.first { it.from == "fr" }.readerFile)
        val lines = listOf("Ћорба од поврћа", "Пиво и вино")
        assertNotNull(OfflinePhotoPolicy.packFor(OfflineScript.CYRILLIC, "en", packs, LanguageHint(null, listOf("bg"), lines)))
    }
}
