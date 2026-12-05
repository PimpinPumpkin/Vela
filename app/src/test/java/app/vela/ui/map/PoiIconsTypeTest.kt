package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

/** Google's place type picks the map icon before the category words, which are English only.
 *  Categories here are Google's own wording for the same places under hl=en and hl=it. */
class PoiIconsTypeTest {
    private fun g(category: String?, type: String?) = PoiIcons.groupFor(null, category, type)

    @Test fun typeDecidesWhateverTheLanguage() {
        assertEquals("parking", g("Area di parcheggio", "SearchResult.TYPE_PARKING"))
        assertEquals("parking", g("Parking lot", "SearchResult.TYPE_PARKING"))
        assertEquals("food", g("Ristorante giapponese", "SearchResult.TYPE_JAPANESE_RESTAURANT"))
        assertEquals("fuel", g("Benzinaio", "SearchResult.TYPE_GAS_STATION"))
        assertEquals("health", g("Farmacia", "SearchResult.TYPE_PHARMACY"))
        assertEquals("civic", g("Bancomat", "SearchResult.TYPE_CASH_MACHINE"))
        assertEquals("edu", g("Scuola elementare", "SearchResult.TYPE_SCHOOL"))
    }

    @Test fun typeFixesEnglishWordsInsideOtherWords() {
        assertEquals("edu", g("Public library", "SearchResult.TYPE_LIBRARY"))
        assertEquals("civic", g("Passport office", "SearchResult.TYPE_GOVERNMENT"))
        assertEquals("parking", g("Park & ride", "SearchResult.TYPE_PARKING"))
    }

    @Test fun aBroadTypeLetsTheCategoryDecideFirst() {
        assertEquals("fuel", g("Gas station", "SearchResult.TYPE_CONVENIENCE_STORE"))
        assertEquals("shop", g("Minimarket", "SearchResult.TYPE_CONVENIENCE_STORE"))
        assertEquals("health", g("Medical clinic", "SearchResult.TYPE_PERSONAL_CARE"))
        assertEquals("shop", g("Centro estetico", "SearchResult.TYPE_PERSONAL_CARE"))
    }

    @Test fun noTypeOrAnUnknownOneKeepsTheCategoryWords() {
        assertEquals("food", g("Pizza restaurant", null))
        assertEquals("shop", g("Hardware store", "SearchResult.TYPE_SOMETHING_NEW"))
        assertEquals("default", g("Area di parcheggio", null))
    }
}
