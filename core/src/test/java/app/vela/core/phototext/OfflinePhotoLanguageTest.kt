package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source-language choice for the on-phone photo translation, the catalog's scope and the Settings row order. Pure logic. */
class OfflinePhotoLanguageTest {
    private val catalog = OfflinePhotoManifest.catalog
    private val all = catalog.translators
    private fun packs(vararg langs: String) = langs.map { l -> all.first { it.from == l } }
    private fun pick(script: OfflineScript, installed: List<OfflineAddonPack>, hint: LanguageHint = LanguageHint.NONE) =
        OfflinePhotoPolicy.packFor(script, "en", installed, hint)?.from

    // ---- country to languages ----

    @Test fun countryLanguagesInOrder() {
        assertEquals(listOf("lt"), OfflineCountryLanguages.of("LT"))
        assertEquals(listOf("lt"), OfflineCountryLanguages.of("lt"))
        assertEquals(listOf("de", "fr", "it"), OfflineCountryLanguages.of("CH"))
        assertEquals(listOf("nl", "fr", "de"), OfflineCountryLanguages.of("BE"))
        assertEquals(listOf("de"), OfflineCountryLanguages.of("AT"))
        assertEquals("es", OfflineCountryLanguages.of("ES").first())
        assertTrue("ca" in OfflineCountryLanguages.of("ES"))
        assertEquals(listOf("fi", "sv"), OfflineCountryLanguages.of("FI"))
        assertEquals(listOf("nb"), OfflineCountryLanguages.of("NO"))
        assertEquals(listOf("pt"), OfflineCountryLanguages.of("BR"))
        for (iso in listOf("MX", "AR", "CL", "CO", "PE")) assertEquals(listOf("es"), OfflineCountryLanguages.of(iso))
        assertEquals(listOf("zh"), OfflineCountryLanguages.of("CN"))
        assertEquals(listOf("ja"), OfflineCountryLanguages.of("JP"))
        assertEquals(emptyList<String>(), OfflineCountryLanguages.of(null))
        assertEquals(emptyList<String>(), OfflineCountryLanguages.of("ZZ"))
        assertEquals(emptyList<String>(), OfflineCountryLanguages.of("US"))
    }

    @Test fun everyCountryLanguageHasAPackInTheCatalog() {
        val have = all.map { it.from }.toSet()
        for (a in 'A'..'Z') for (b in 'A'..'Z') for (l in OfflineCountryLanguages.of("$a$b")) assertTrue("$a$b: $l", l in have)
    }

    // ---- letter and word score: 23 short menu and sign texts in 22 languages ----

    private val distinct: List<Pair<String, List<String>>> = listOf(
        "lt" to listOf("Vištienos sriuba su daržovėmis", "Kepta žuvis su bulvėmis", "Kava ir arbata"),
        "lt" to listOf("Alus ir vynas", "Salotos su mėsa", "Desertai ir gėrimai", "Pietūs nuo 12 iki 15"),
        "lv" to listOf("Zupa ar gaļu", "Zivs un kartupeļi", "Kafija un tēja", "Brokastis no 8 līdz 11"),
        "pl" to listOf("Zupa z kurczaka", "Mięso i ryba", "Kawa, herbata, piwo", "Sałatka i deser, napoje"),
        "cs" to listOf("Kuřecí polévka", "Hovězí maso s knedlíkem", "Pivo a víno", "Dnešní nabídka: řízek, guláš, můj dezert"),
        "sk" to listOf("Kuracia polievka", "Bravčové mäso so zemiakmi", "Káva, čaj a pivo", "Hlavné jedlá a šalát", "Ľadový čaj, ôsmy deň"),
        "hu" to listOf("Gulyásleves és saláta", "Sült hús a ház ételei", "Italok: sör, bor, tea", "Ár: 2500 Ft, főételek"),
        "ro" to listOf("Supă de pui", "Carne și pește", "Cafea, ceai, bere și vin", "Băuturi, desert, preț"),
        "de" to listOf("Gemüsesuppe mit Brot", "Fleisch oder Fisch vom Grill", "Kaffee und Tee, Bier, Wein", "Vorspeisen und Hauptgerichte"),
        "fr" to listOf("Soupe à l'oignon et pain", "Viande ou poisson avec frites", "Café, thé, bière et vin", "Entrées et plats, fromage, dessert"),
        "es" to listOf("Sopa de pollo con verduras", "Carne o pescado sin gluten", "Café, té, cerveza y vino", "Ensalada, postre y bebidas", "Menú del día ¿Qué desea?"),
        "pt" to listOf("Sopa de legumes com frango", "Carne ou peixe sem glúten", "Café, chá, cerveja e vinho", "Sobremesa e bebidas, preço", "Pão com manteiga e feijão"),
        "it" to listOf("Zuppa di verdure e pane", "Carne o pesce con contorno", "Caffè, tè, birra e vino", "Primi, secondi, antipasti", "Dolci e bevande, prezzo"),
        "ca" to listOf("Sopa de verdures amb pa", "Carn i peix sense gluten", "Cafè, te, cervesa i vi", "Postres i begudes, preu", "Col·lecció de formatges"),
        "nl" to listOf("Soep met groenten", "Vlees of vis van de grill", "Koffie, thee, bier en wijn", "Voorgerechten en hoofdgerechten", "Nagerechten en dranken, prijs"),
        "sv" to listOf("Soppa med grönsaker och bröd", "Kött eller fisk utan sås", "Kaffe, te, öl och vin", "Förrätter och varmrätter", "Efterrätt och drycker, dagens"),
        "fi" to listOf("Keittoa ja leipää", "Liha tai kala ilman kastiketta", "Kahvi, tee, olut ja viini", "Alkuruoat ja pääruoat", "Jälkiruoka ja juomat, hinta"),
        "tr" to listOf("Mercimek çorbası ve ekmek", "Et ya da balık ile pilav", "Kahve, çay, bira, şarap", "Başlangıçlar ve ana yemekler", "Tatlı ve içecekler, fiyat"),
        "is" to listOf("Súpa með brauði og grænmeti", "Kjöt eða fiskur", "Kaffi, te, bjór og vín", "Eftirréttur og drykkir, verð"),
        "et" to listOf("Supp ja leib", "Liha ja kala, õlu ja vein", "Kohv, tee, salat", "Magustoit ja joogid, hind"),
    )

    private val profiled = listOf(
        "lt", "lv", "et", "pl", "cs", "sk", "hu", "ro", "hr", "sr", "sl", "de", "fr", "es", "pt", "it", "ca", "gl", "nl", "sv", "da", "nb", "fi", "is", "tr", "id", "ms", "af",
    )

    @Test fun textsInTwentyLanguagesHaveAClearWinnerAmongAllLanguages() {
        assertTrue(distinct.size >= 20)
        for ((lang, lines) in distinct) assertEquals("text in $lang: $lines", lang, OfflineLanguageScore.clearWinner(lines, profiled))
    }

    private fun top(lines: List<String>, among: List<String>): String? =
        OfflineLanguageScore.scores(lines, among).entries.maxByOrNull { it.value }?.key

    private fun close(group: List<String>, vararg expected: Pair<String, List<String>>) {
        for ((lang, lines) in expected) assertEquals("text in $lang among $group", lang, top(lines, group))
    }

    @Test fun closePairsSpanishPortugueseItalianCatalanGalician() {
        val group = listOf("es", "pt", "it", "ca", "gl")
        close(group, *distinct.filter { it.first in group }.toTypedArray())
        close(group, "gl" to listOf("Caldo con peixe", "Cervexa e viño", "Sobremesa e prezo"))
    }

    @Test fun closePairsDanishNorwegianSwedish() {
        val group = listOf("da", "nb", "sv")
        close(
            group,
            "da" to listOf("Suppe med grøntsager og brød", "Kød eller fisk uden sauce", "Kaffe, te, øl og vin", "Forretter og hovedretter", "Drikkevarer og dessert, pris"),
            "nb" to listOf("Suppe med grønnsaker og brød", "Kjøtt eller fisk uten saus", "Kaffe, te, øl og vin", "Forretter og hovedretter", "Drikke og dessert, pris"),
            "sv" to distinct.first { it.first == "sv" }.second,
        )
    }

    @Test fun closePairsCzechSlovak() {
        val group = listOf("cs", "sk")
        close(group, *distinct.filter { it.first in group }.toTypedArray())
        close(group, "cs" to listOf("Polévka dne", "Maso se zeleninou"), "sk" to listOf("Polievka dňa", "Mäso so zeleninou"))
    }

    @Test fun closePairsLithuanianLatvian() {
        val group = listOf("lt", "lv")
        close(group, *distinct.filter { it.first in group }.toTypedArray())
        close(group, "lt" to listOf("Kaina su PVM"), "lv" to listOf("Cena ar PVN, karsts"))
    }

    @Test fun closePairsSlovenianCroatianSerbian() {
        close(
            listOf("sl", "hr", "sr"),
            "sl" to listOf("Zelenjavna juha in kruh", "Meso ali ribe z omako", "Kava, čaj, pivo in vino", "Solata, sladica, pijače, cena", "Jedi dneva"),
            "hr" to listOf("Juha od povrća i kruh", "Meso ili riba uz prilog", "Kava, čaj, pivo i vino", "Salata, desert, pića, cijena", "Đuveč"),
            "sr" to listOf("Supa od povrća", "Meso ili riba sa prilogom", "Kafa, čaj, pivo i vino", "Salata, dezert, piće, cena"),
        )
    }

    @Test fun indonesianVersusMalay() {
        close(listOf("id", "ms"), "id" to listOf("Nasi goreng ayam yang pedas", "Tidak pakai gula"), "ms" to listOf("Nasi goreng ayam boleh tambah", "Tiada gula sahaja"))
    }

    @Test fun noEvidenceIsNoWinner() {
        assertNull(OfflineLanguageScore.clearWinner(emptyList(), profiled))
        assertNull(OfflineLanguageScore.clearWinner(listOf("Pizza 12.50", "Cola 3.00"), profiled))
        assertNull(OfflineLanguageScore.clearWinner(listOf("Pivo"), listOf("cs", "sk")))
        assertTrue(OfflineLanguageScore.scores(listOf("zzz"), listOf("xx")).isEmpty())
    }

    // ---- the selection order ----

    private val lithuanian = distinct.first { it.first == "lt" }.second
    private val french = distinct.first { it.first == "fr" }.second

    @Test fun withoutAHintTheFirstInstalledPackOfTheScriptTranslates() {
        assertEquals("pl", pick(OfflineScript.LATIN, packs("pl", "lt")))
        assertNull(pick(OfflineScript.LATIN, emptyList()))
        assertNull(pick(OfflineScript.CHINESE, packs("pl")))
    }

    @Test fun explicitChoiceBeatsScoreAndCountry() {
        val installed = packs("lt", "pl", "de")
        assertEquals("pl", pick(OfflineScript.LATIN, installed, LanguageHint("pl", listOf("lt"), lithuanian)))
        // A choice that is not installed is ignored: the score decides.
        assertEquals("lt", pick(OfflineScript.LATIN, packs("lt", "de"), LanguageHint("pl", listOf("de"), lithuanian)))
    }

    @Test fun aClearScoreBeatsTheCountry() {
        val installed = packs("de", "fr", "it")
        assertEquals("fr", pick(OfflineScript.LATIN, installed, LanguageHint(null, OfflineCountryLanguages.of("CH"), french)))
        assertEquals("de", pick(OfflineScript.LATIN, installed, LanguageHint(null, OfflineCountryLanguages.of("CH"), distinct.first { it.first == "de" }.second)))
    }

    @Test fun theScoreOnlyCountsInstalledPacks() {
        // Lithuanian text, Lithuanian not installed: Latvian and Polish are what is there, so the first country language wins.
        assertEquals("pl", pick(OfflineScript.LATIN, packs("lv", "pl"), LanguageHint(null, listOf("pl", "lv"), listOf("Alus"))))
    }

    @Test fun noClearWinnerFallsBackToTheFirstInstalledCountryLanguage() {
        val installed = packs("sk", "cs", "de")
        assertEquals("cs", pick(OfflineScript.LATIN, installed, LanguageHint(null, OfflineCountryLanguages.of("CZ"), listOf("Pivo"))))
        assertEquals("sk", pick(OfflineScript.LATIN, installed, LanguageHint(null, OfflineCountryLanguages.of("SK"), listOf("Pivo"))))
        // A country language that is not installed is skipped; the first installed pack is the last resort.
        assertEquals("sk", pick(OfflineScript.LATIN, packs("sk", "de"), LanguageHint(null, OfflineCountryLanguages.of("CZ"), listOf("Pivo"))))
        assertEquals("de", pick(OfflineScript.LATIN, packs("de", "sk"), LanguageHint(null, emptyList(), listOf("Pivo"))))
    }

    @Test fun oneLanguageScriptsNeedNoHint() {
        assertEquals("zh", pick(OfflineScript.CHINESE, packs("zh", "pl")))
        assertEquals("ja", pick(OfflineScript.JAPANESE, listOf(all.first { it.from == "ja" }, all.first { it.from == "pl" })))
    }

    @Test fun theNoticeNamesTheBestLanguageThatIsNotInstalled() {
        val reader = catalog.reader!!.id
        fun notice(installed: Set<String>, hint: LanguageHint, script: OfflineScript = OfflineScript.LATIN) =
            PhotoNotices.missing(catalog, installed, script, "en", hint)
        // Nothing for Latin installed: the Lithuanian text names the Lithuanian pack, the Polish country the Polish one.
        val byText = notice(setOf(reader), LanguageHint(null, emptyList(), lithuanian))!!
        assertEquals("mt-lt-en", byText.packId)
        val byCountry = notice(setOf(reader), LanguageHint(null, OfflineCountryLanguages.of("PL"), listOf("Pizza")))!!
        assertEquals("mt-pl-en", byCountry.packId)
        val chosen = notice(setOf(reader), LanguageHint("hu", OfflineCountryLanguages.of("PL"), lithuanian))!!
        assertEquals("mt-hu-en", chosen.packId)
        // Any installed pack for the script translates: no message.
        assertNull(notice(setOf(reader, "mt-de-en"), LanguageHint(null, emptyList(), lithuanian)))
        // A script the reader cannot read has no pack at all: no action, the covered names are listed.
        val other = notice(setOf(reader), LanguageHint.NONE, OfflineScript.OTHER)!!
        assertNull(other.packId)
        assertTrue(other.covers.isNotEmpty())
    }

    // ---- the catalog ----

    @Test fun catalogParsesWithEveryAddedPackAndKeepsTheBase() {
        assertEquals(catalog.packs.size, catalog.packs.map { it.id }.toSet().size)
        assertEquals("reader-ppocrv6s", catalog.reader!!.id)
        assertNotNull(catalog.pack("mt-ja-en"))
        assertEquals(46, all.count { it.to == "en" })
        assertEquals(30, all.count { it.from == "en" })
        assertTrue(catalog.packs.flatMap { it.files }.all { it.url.startsWith("https://") && it.sha256.length == 64 })
        assertTrue(all.all { it.license == "MPL-2.0" && it.label == it.label.trim() })
        assertTrue(all.all { if (it.to == "en") it.label.endsWith(" to English") else it.from == "en" && it.label.startsWith("English to ") })
        for (l in listOf("lt", "lv", "et", "pl", "cs", "sk", "hu", "ro", "hr", "sr", "sl", "de", "fr", "es", "it", "pt", "nl", "sv", "da", "nb", "fi", "is", "tr", "id", "ms", "ca", "zh")) {
            assertEquals(l, 1, all.count { it.from == l })
        }
        assertEquals("Lithuanian to English", all.first { it.from == "lt" }.label)
        // The default manifest stays the base: the reader and Japanese.
        assertEquals(listOf("mt-ja-en"), OfflinePhotoManifest.default.translators.map { it.id })
    }

    @Test fun catalogHoldsNoPackForAScriptTheReaderCannotRead() {
        val unreadable = setOf("sr_cyrl", "ur", "ug", "he", "bn", "gu", "kn", "ml", "vi", "zh_hant")
        assertTrue(all.none { it.from in unreadable })
        // The base reader's scripts need nothing more; a pack in any other script brings that script's reader.
        val base = setOf("latin", "chinese", "japanese")
        assertTrue(all.all { p -> p.scripts.all { it in base } == (p.readerFile == null) })
        assertEquals(
            setOf("cyrillic", "arabic", "devanagari", "tamil", "telugu", "thai", "greek", "korean"),
            all.filter { it.readerFile != null }.flatMap { it.scripts }.toSet(),
        )
        for (p in all) p.readerFile?.let { assertEquals("reader-${p.scripts.single()}/rec.onnx", it.path) }
        assertTrue(all.none { "other" in it.scripts })
        assertTrue(all.none { it.from.contains("hant") })
    }

    @Test fun serbianAndCroatianShareTheirModelFiles() {
        val hr = all.first { it.from == "hr" }.files.map { it.path to it.sha256 }
        val sr = all.first { it.from == "sr" }.files.map { it.path to it.sha256 }
        assertEquals(hr, sr)
    }

    @Test fun parsePacksRejectsUnsafeEntries() {
        val sha = "a".repeat(64)
        fun one(url: String, path: String = "x/model.bin", id: String = "t") =
            """[{"id":"$id","kind":"translator","label":"X","from":"xx","to":"en","scripts":["latin"],"files":[{"path":"$path","url":"$url","size":5,"sha256":"$sha"}]}]"""
        assertNotNull(OfflinePhotoManifest.parsePacks(one("https://example.org/m")))
        assertNull(OfflinePhotoManifest.parsePacks(one("http://example.org/m")))
        assertNull(OfflinePhotoManifest.parsePacks(one("https://example.org/m", path = "../m")))
        assertNull(OfflinePhotoManifest.parsePacks("[]"))
        assertNull(OfflinePhotoManifest.parsePacks("nope"))
        assertNull(OfflinePhotoManifest.parsePacks(one("https://example.org/m").dropLast(1) + "," + one("https://example.org/m").drop(1)))
    }

    // ---- Settings order ----

    @Test fun settingsOrderInstalledThenRegionThenAlphabetical() {
        val installed = setOf("mt-pl-en", "mt-de-en")
        val ordered = OfflinePackOrder.order(all, installed, listOf("lt", "lv"))
        assertEquals(all.size, ordered.size)
        assertEquals(all.map { it.id }.toSet(), ordered.map { it.id }.toSet())
        assertEquals(listOf("mt-de-en", "mt-pl-en"), ordered.take(2).map { it.id })
        assertEquals(listOf("lt", "lv"), ordered.drop(2).take(2).map { it.from })
        val rest = ordered.drop(4).map { it.label.lowercase() }
        assertEquals(rest.sorted(), rest)
        val (first, more) = OfflinePackOrder.split(ordered)
        assertEquals(6, first.size)
        assertEquals(all.size - 6, more.size)
        assertEquals(ordered, first + more)
    }

    @Test fun settingsOrderWithNothingInstalledStartsWithTheRegionLanguages() {
        val ordered = OfflinePackOrder.order(all, emptySet(), OfflineCountryLanguages.of("CH"))
        assertEquals(listOf("de", "fr", "it"), ordered.take(3).map { it.from })
        assertFalse(ordered.drop(3).any { it.from in setOf("de", "fr", "it") })
        assertEquals(emptyList<OfflineAddonPack>() to emptyList<OfflineAddonPack>(), OfflinePackOrder.split(emptyList()))
    }
}
