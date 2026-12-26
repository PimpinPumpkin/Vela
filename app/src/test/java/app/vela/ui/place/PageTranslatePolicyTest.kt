package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTranslatePolicyTest {
    @Test fun proseIsTranslatable() {
        assertTrue(PageTranslatePolicy.translatable("Pour toute demande d'information, merci de nous contacter"))
        assertTrue(PageTranslatePolicy.translatable("Terrasse"))
        assertTrue(PageTranslatePolicy.translatable("11:45 AM (CET) réservation confirmée"))
    }

    @Test fun numbersPricesPhonesLinksAndNamesStay() {
        assertFalse(PageTranslatePolicy.translatable("916 555 0100"))
        assertFalse(PageTranslatePolicy.translatable("12,50 €"))
        assertFalse(PageTranslatePolicy.translatable("11:45"))
        assertFalse(PageTranslatePolicy.translatable("https://example.com/reserve"))
        assertFalse(PageTranslatePolicy.translatable("contact@example.com"))
        assertFalse(PageTranslatePolicy.translatable("Chez Paul"))
        assertFalse(PageTranslatePolicy.translatable("Restaurant Le Jardin"))
        assertFalse(PageTranslatePolicy.translatable("a"))
        assertFalse(PageTranslatePolicy.translatable("   "))
    }

    @Test fun selectDedupesTrimsAndCaps() {
        val all = listOf(" Bonjour tout le monde ", "Bonjour tout le monde", "12", "Merci de votre visite")
        assertEquals(listOf("Bonjour tout le monde", "Merci de votre visite"), PageTranslatePolicy.select(all))
        val many = List(500) { "Texte numéro $it pour le test" }
        assertEquals(PageTranslatePolicy.MAX_STRINGS_PER_REQUEST, PageTranslatePolicy.select(many).size)
    }

    @Test fun foreignPages() {
        assertTrue(PageTranslatePolicy.looksForeign("Pour toute demande d'information, merci de nous contacter via notre site internet ou par téléphone", ""))
        assertTrue(PageTranslatePolicy.looksForeign("営業時間は午前十一時から午後十時までです。ご予約はお電話で", ""))
        assertTrue(PageTranslatePolicy.looksForeign("anything", "de-DE"))
        assertFalse(PageTranslatePolicy.looksForeign("Sign in with Google or reserve as a guest. Contact info for your table", "en"))
        assertFalse(PageTranslatePolicy.looksForeign("Hi", ""))
    }
}
