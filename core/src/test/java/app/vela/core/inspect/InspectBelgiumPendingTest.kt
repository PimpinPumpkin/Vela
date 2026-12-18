package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Belgium: a preliminary assessment pending a re-inspection (sp-hyg-b1-1206). The page is the agency's English search reply for "pizza 1000" saved 2026-12-06, trimmed to its
 * result cards; the first card is the Brussels operator whose rating is "Satisfactory" with the line "preliminary assessment, pending a re-inspection" under it.
 * The French and Dutch wordings were read off the same search on the agency's /fr and /nl pages.
 */
class InspectBelgiumPendingTest {
    private val page = InspectBelgiumPendingTest::class.java.getResourceAsStream("/inspect/be_pending_en.html")!!.bufferedReader(Charsets.UTF_8).readText()
    private val gets = ArrayList<String>()
    private val src = FasfcSource { url -> gets.add(url); page }

    private fun ask(name: String, addr: String) = runBlocking { src.lookup(name, addr, 50.8579, 4.3561) }

    @Test fun aPreliminaryAssessmentIsAmberAndSaysSo() {
        val r = ask("Royale Pizza", "Chauss\u00e9e d'Anvers 230, 1000 Bruxelles, Belgium")
        assertNotNull(r)
        assertEquals(InspectionStatus.CONDITIONAL, r!!.status)
        assertEquals("Food hygiene rating: Satisfactory (preliminary assessment, pending a re-inspection)", r.headline)
        assertEquals("Satisfactory", r.grade)
        assertEquals("", r.lastDate)
        assertTrue(r.sourceUrl!!.endsWith("/en/operator/77125dbd-cf1c-43dc-80fd-243962ad7bdf"))
        assertEquals(1, gets.size)
    }

    @Test fun anOrdinaryRatingOnTheSamePageIsUnchanged() {
        val r = ask("Pronto Pizza", "Rue du March\u00e9 aux Poulets 57, 1000 Bruxelles, Belgium")!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Food hygiene rating: Good", r.headline)
    }

    @Test fun theCardsCarryTheNoteOnlyWhereTheAgencyWroteOne() {
        val cards = src.cards(page)
        assertEquals("preliminary assessment, pending a re-inspection", cards.first { it.name == "ROYALE PIZZA" }.note)
        assertNull(cards.first { it.name == "PRONTO PIZZA" }.note)
        assertNull(src.toRecord(cards.first { it.name == "Nano Pizza" })) // "No recent inspection" is no rating
    }

    private fun card(rating: String?, note: String? = null) = FasfcSource.Card("id", "N", "Rue 1", "1000", rating, note)

    @Test fun theFrenchAndDutchWordingsMapTheSameWay() {
        val fr = src.toRecord(card("Satisfaisant", "evaluation provisoire, en attendant un recontr\u00f4le"))!!
        assertEquals(InspectionStatus.CONDITIONAL, fr.status)
        assertEquals("Food hygiene rating: Satisfaisant (evaluation provisoire, en attendant un recontr\u00f4le)", fr.headline)
        val nl = src.toRecord(card("Voldoende", "voorlopige evaluatie, in afwachting van een hercontrole"))!!
        assertEquals(InspectionStatus.CONDITIONAL, nl.status)
        assertEquals(InspectionStatus.CONDITIONAL, src.toRecord(card("Satisfaisant"))!!.status)
        assertEquals(InspectionStatus.PASS, src.toRecord(card("Bien"))!!.status)
        assertEquals(InspectionStatus.PASS, src.toRecord(card("Tr\u00e8s bien"))!!.status)
        assertEquals(InspectionStatus.PASS, src.toRecord(card("Zeer goed"))!!.status)
        assertEquals(InspectionStatus.FAIL, src.toRecord(card("A am\u00e9liorer"))!!.status)
        assertEquals(InspectionStatus.FAIL, src.toRecord(card("Te verbeteren"))!!.status)
    }

    @Test fun aRatingThatCarriesTheWholePhraseInItsOwnTextIsAmberToo() {
        val r = src.toRecord(card("Satisfactory preliminary assessment, pending a re-inspection"))!!
        assertEquals(InspectionStatus.CONDITIONAL, r.status)
        assertEquals("Food hygiene rating: Satisfactory preliminary assessment, pending a re-inspection", r.headline)
    }

    @Test fun anUnknownWordOrNoRatingStaysNothing() {
        assertNull(src.toRecord(card(null)))
        assertNull(src.toRecord(card("Pending")))
        assertEquals(InspectionStatus.FAIL, src.toRecord(card("To be improved"))!!.status)
    }
}
