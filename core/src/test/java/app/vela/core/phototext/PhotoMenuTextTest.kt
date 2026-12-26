package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Prices of a printed menu line, their share of the translation, shorter wordings, raised cents (invented dishes). */
class PhotoMenuTextTest {
    private fun prices(s: String) = PhotoMenuText.prices(s).map { s.substring(it.first, it.last + 1) }

    @Test fun pricesAreFoundAndCountsAreNot() {
        assertEquals(listOf("\$26.00"), prices("\$26.00/\u4EFD"))
        assertEquals(listOf("90"), prices("\u9BAE\u725B\u8089......90"))
        assertEquals(listOf("1400 \u0435\u0432\u0440\u043E"), prices("\u0441\u0442\u0443\u0434\u0435\u043D\u0430 \u043F\u0430\u0447\u0430 1400 \u0435\u0432\u0440\u043E"))
        assertEquals(listOf("5\u20AC00"), prices("Nems porc ou poulet x4 5\u20AC00"))
        assertEquals(listOf("2,50", "3,20"), prices("Espresso 2,50 Cappuccino 3,20"))
        assertEquals(emptyList<String>(), prices("\uD55C\uC6B0 \uBD88\uACE0\uAE30(2\uC778\uC774\uC0C1)"))
        assertEquals(emptyList<String>(), prices("Tel 555-277-2000"))
        assertEquals(emptyList<String>(), prices("Atidaryta nuo 2015"))
    }

    @Test fun theTranslationIsCutAtThePrintedPrices() {
        assertEquals(listOf("Fresh beef......", ""), PhotoMenuText.cutAtPrices("Fresh beef......90", listOf(90.0)))
        assertEquals(listOf("", "/each"), PhotoMenuText.cutAtPrices("\$26.00/each", listOf(26.0)))
        assertEquals(5.0, PhotoMenuText.amount("5\u20AC00")!!, 0.0)
        assertNull(PhotoMenuText.cutAtPrices("Two people", listOf(90.0)))
    }

    @Test fun unitsAndWhatStaysInEveryWording() {
        assertEquals(listOf("portion", "each", "half", "pot", "person", null), listOf("/\u4EFD", "/\u96BB", "/\u534A", "/\u7172", "\u4F4D", "/abc").map { PhotoMenuText.unit(it) })
        val phone = PhotoMenuText.wordings("Telephone: 555-0100 Open daily 10:00am - 10:00pm www.hall.example")
        assertTrue(phone.all { "555-0100" in it.text && "10:00pm" in it.text && "www.hall.example" in it.text })
        assertTrue(PhotoMenuText.wordings("Abundant harvests and fragrant gardens").none { it.text == "Gardens" })
    }

    @Test fun theGlossaryMendsWhatTranslatorsGetWrong() {
        assertEquals("Garlic slices and beef cubes", MenuGlossary.apply("\u849C\u7247\u725B\u4ED4\u7C92", "Garlic slices and denim", "zh-Hant"))
        assertEquals("Raw goose webs", MenuGlossary.apply("\u751F\u9D5D\u638C", "Raw goosefoot", "zh-Hant"))
        assertEquals("Monkfish", MenuGlossary.apply("Rape", "Rape", "es"))
    }

    @Test fun frenchDishNamesAreNotTranslatedWordForWord() {
        for ((printed, told, right) in listOf(
            Triple("Boudin noir aux deux pommes", "Black slut with two apples", "blood sausage with two apples"),
            Triple("Boudin noir .....", "Black pudding.....", "Blood sausage"), Triple("Boudin blanc truffé", "Truffled white boudin", "Truffled white sausage"),
            Triple("Baba au rhum .", "Baba with rum .", "Rum cake"), Triple("Baba au rhum.......", "Baba with rum.......", "Rum cake"),
            Triple("Andouille de Vire", "Idiot of Vire", "tripe sausage of Vire"), Triple("Crottin chaud", "Hot dung", "Hot goat cheese"),
            Triple("Pets de nonne au sucre", "Nun's farts with sugar", "choux fritters with sugar"), Triple("Ris de veau poêlé", "Pan-fried veal rice", "Pan-fried veal sweetbreads"),
            Triple("Dame blanche meringuée", "White lady meringue", "vanilla sundae meringue"), Triple("Chou chantilly maison", "Homemade chantilly cabbage", "Homemade cream puff"),
            Triple("Pommes anglaise", "Apples Anglaie", "boiled potatoes"), Triple("Pommes grenaille rôties", "Roasted grenade apples", "Roasted baby potatoes"),
            Triple("Pommes frites.", "French fried apples.", "Fries"),
        )) assertEquals(printed, right, MenuGlossary.apply(printed, told, "fr"))
    }

    @Test fun aSlurOrSexualWordIsNeverToldAsADish() {
        for (told in listOf("Black slut with two pon", "Cock in wine", "Whore's spaghetti", "Old bitch cheese")) assertTrue(told, PhotoMenuText.misread(told, "Spaghetti maison", "fr"))
        for (told in listOf("Blood sausage with apples", "Cocktail of the day", "Chicken in wine")) assertTrue(told, !PhotoMenuText.misread(told, "Spaghetti maison", "fr"))
    }

    @Test fun aLongNameKeepsItsDish() {
        fun all(s: String) = PhotoMenuText.wordings(s).map { it.text }
        assertTrue("Seafood soup" in all("Magpies herald the arrival of spring (seafood soup)"))
        assertTrue("Black moss & dried oysters" in all("Prosperous Market (with black moss and dried oysters)"))
        assertTrue("Pepper Squid" in all("Salt and Pepper Squid"))
        // What a dish is made of stays in every wording: never "Black moss" alone, never "Garlic slices" without the beef.
        assertTrue(all("Prosperous Market (with black moss and dried oysters)").drop(1).all { "moss" in it.lowercase() && "oysters" in it })
        assertTrue(all("Garlic slices and beef cubes").all { "arlic" in it && "eef" in it })
        assertTrue(all("Stir-fried kale with salted fish").all { it.contains("kale", ignoreCase = true) })
        assertTrue(all("Beef noodle soup").all { it.endsWith("oup") })
    }

    @Test fun smallRaisedCentsGetTheirPointBack() {
        // "2600": two tall bars and two short ones hanging from the top, three such prices and a flat one.
        val w = 200; val h = 160
        val px = IntArray(w * h) { -1 }
        fun bar(x: Int, y: Int, high: Int) { for (j in 0 until high) for (i in 0 until 5) px[(y + j) * w + x + i] = 0xFF000000.toInt() }
        val lines = (0..3).map { k ->
            val y = 10 + 40 * k
            bar(20, y, 20); bar(30, y, 20)
            if (k < 3) { bar(37, y, 10); bar(43, y, 10) } else { bar(37, y, 20); bar(43, y, 20) }
            // The box starts left of the figures by the width of the currency sign.
            PhotoLine(PhotoQuad(34f / w, (y + 10f) / h, 52f / w, 24f / h, 0f), "\$2600", "\$2600", 0L, 0L, PhotoTextAlignment.LEFT, paragraph = k)
        }
        val out = PhotoCents.fix(PhotoText(lines.take(3), "zh", "en"), px, w, h)
        assertEquals(List(3) { "\$26.00" }, out.lines.map { it.original })
        assertEquals(List(3) { "\$26.00" }, out.lines.map { it.translated })
        assertEquals("\$2600", PhotoCents.fix(PhotoText(listOf(lines[3]), "zh", "en"), px, w, h).lines[0].original)
        // A flat price among raised ones stays what it is ("\$138", not "\$1.38"), and "\$48/\u4F8B" is a price with its unit.
        assertEquals("\$2600", PhotoCents.fix(PhotoText(lines, "zh", "en"), px, w, h).lines[3].original)
        assertEquals(listOf("48"), prices("48/\u4F8B"))
    }

    @Test fun aHeadlineBesideAnEnglishSloganIsStillTranslated() {
        fun line(t: String, cy: Float, tr: String, lang: String, h: Float = 0.03f) =
            PhotoLine(PhotoQuad(0.5f, cy, 0.4f, h, 0f), t, tr, 0L, 0L, PhotoTextAlignment.LEFT, paragraph = 1, sourceLanguage = lang)
        val text = PhotoText(
            listOf(line("Happy Year of the Horse", 0.11f, "", "", 0.012f), line("\u65B0\u6625\u7F8E\u98DF\u63A8\u4ECB", 0.14f, "New Year dishes we recommend", "zh"), line("\u7CBE\u9078\u5957\u9910 www.hall.example.com", 0.30f, "Selected set meals", "zh")),
            "zh", "en",
        )
        assertEquals(2, PhotoBilingual.apply(text, "en").translated)
    }

    @Test fun figuresOfOtherScriptsAndMarksInThePlaceOfThePoint() {
        assertEquals(listOf("\u4E5D\u516B\u3007\u5186"), prices("\u30E2\u30C0\u30F3\u713C\u4E5D\u516B\u3007\u5186"))
        assertEquals(980.0, PhotoMenuText.amount("\u4E5D\u516B\u3007\u5186")!!, 0.0)
        assertEquals(1500.0, PhotoMenuText.amount("\u5343\u4E94\u767E\u5186")!!, 0.0)
        fun line(t: String) = PhotoLine(PhotoQuad(0.5f, 0.5f, 0.4f, 0.03f, 0f), t, t, 0L, 0L, PhotoTextAlignment.LEFT)
        assertEquals("Cocktail 3.60\u20AC", PhotoCents.fix(PhotoText(listOf(line("Cocktail 3\u20AC60")), "fr", "en"), null, 0, 0).lines[0].original)
    }
}
