package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which packs a photo goes through for a reader of English and of another language. */
class OfflinePhotoRouteTest {
    private val all = OfflinePhotoManifest.catalog.translators
    private val reader = OfflinePhotoManifest.catalog.reader!!.id
    private val french = listOf("Soupe à l'oignon et pain", "Viande ou poisson avec frites", "Entrées et plats, fromage, dessert")
    private val english = listOf("Grilled chicken and rice", "Fresh soup of the day with salad", "Coffee or tea, beer and wine")
    private val spanish = listOf("Sopa de pollo con verduras", "Carne o pescado sin gluten", "Café, té, cerveza y vino")

    private fun route(script: OfflineScript, target: String, lines: List<String> = emptyList(), country: String? = null, packs: List<OfflineAddonPack> = all) =
        OfflinePhotoPolicy.route(script, target, packs, LanguageHint(null, OfflineCountryLanguages.of(country), lines), all)?.map { it.id }

    @Test fun englishTakesOnePackAsBefore() {
        assertEquals(listOf("mt-fr-en"), route(OfflineScript.LATIN, "en", french))
        assertEquals(listOf("mt-ja-en"), route(OfflineScript.JAPANESE, "en"))
        assertNull(route(OfflineScript.THAI, "en", packs = all.filter { it.from != "th" }))
    }

    @Test fun anotherLanguageGoesThroughEnglish() {
        assertEquals(listOf("mt-fr-en", "mt-en-es"), route(OfflineScript.LATIN, "es", french))
        assertEquals(listOf("mt-ja-en", "mt-en-de"), route(OfflineScript.JAPANESE, "de"))
        assertEquals(listOf("mt-ru-en", "mt-en-ja"), route(OfflineScript.CYRILLIC, "ja", country = "RU"))
        assertEquals(listOf("mt-zh-en", "mt-en-pt"), route(OfflineScript.CHINESE, "pt"))
    }

    @Test fun englishPrintTakesOnlyThePackFromEnglish() {
        assertEquals(listOf("mt-en-es"), route(OfflineScript.LATIN, "es", english))
        assertEquals(listOf("mt-en-fr"), route(OfflineScript.LATIN, "fr", country = "US"))
    }

    @Test fun printInTheReadersOwnLanguageNeedsNothing() {
        assertEquals(emptyList<String>(), route(OfflineScript.LATIN, "es", spanish))
        assertEquals(emptyList<String>(), route(OfflineScript.JAPANESE, "ja"))
        assertEquals(emptyList<String>(), route(OfflineScript.CHINESE, "zh_hant"))
        assertEquals(emptyList<String>(), route(OfflineScript.CYRILLIC, "ru", country = "RU"))
    }

    @Test fun aMissingPackIsAskedForOneAtATime() {
        fun notice(installed: Set<String>) = PhotoNotices.missing(
            OfflinePhotoManifest.catalog, installed, OfflineScript.JAPANESE, "de",
        )?.packId
        assertEquals("mt-ja-en", notice(setOf(reader)))
        assertEquals("mt-en-de", notice(setOf(reader, "mt-ja-en")))
        assertNull(notice(setOf(reader, "mt-ja-en", "mt-en-de")))
        // A language with no pack from English lists what can be read.
        assertNull(PhotoNotices.missing(OfflinePhotoManifest.catalog, setOf(reader, "mt-ja-en"), OfflineScript.JAPANESE, "kmr")!!.packId)
    }

    @Test fun traditionalChineseHasItsOwnPack() {
        assertEquals("zh_hant", OfflinePhotoPolicy.targetOf("zh-TW"))
        assertEquals("zh_hant", OfflinePhotoPolicy.targetOf("zh-Hant-HK"))
        assertEquals("zh", OfflinePhotoPolicy.targetOf("zh-CN"))
        assertEquals("pt", OfflinePhotoPolicy.targetOf("pt-BR"))
        assertEquals("id", OfflinePhotoPolicy.targetOf("id-ID"))
        assertEquals(listOf("mt-ja-en", "mt-en-zh_hant"), route(OfflineScript.JAPANESE, "zh-TW"))
    }
}
