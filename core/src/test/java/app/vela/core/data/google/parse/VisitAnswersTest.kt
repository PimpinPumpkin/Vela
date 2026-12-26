package app.vela.core.data.google.parse

import app.vela.core.model.Review
import app.vela.core.model.VisitAnswer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The scores and answers Google boxes under a review, from real replies with names and texts taken out. */
class VisitAnswersTest {
    private fun fixture(name: String) = javaClass.getResource("/google/reviews/$name")!!.readText()
    private fun search(name: String) = SearchReviewParser.parse(fixture(name))!!.reviews
    private fun score(name: String, n: Int) = VisitAnswer(name, score = n)
    private fun said(name: String, vararg values: String) = VisitAnswer(name, values = values.toList())

    @Test fun `a British restaurant read in German keeps Google's names, typed answers translated`() {
        val (first, second) = search("search_gb_restaurant_de.txt")
        assertEquals(listOf("Abendessen", "60\u201370\u00a0\u00a3"), first.visitDetails)
        assertEquals(listOf(score("Essen", 5), score("Service", 5), score("Ambiente", 5)), first.visitAnswers.take(3))
        assertTrue(said("Wartezeit", "Keine Wartezeit") in first.visitAnswers)
        assertEquals(score("Ambiente", 4), second.visitAnswers[2])
        assertTrue(said("Kinderfreundlichkeit", "Ich bin mir nicht sicher, ob Kinder hier hilfreich sind!") in second.visitAnswers)
        // The meal and the price stay on the line under the stars.
        assertTrue(second.visitAnswers.none { it.name == "Art der Mahlzeit" || it.name == "Preis pro Person" || it.name == "Bestellart" })
    }

    @Test fun `a French restaurant keeps several picks and an untranslated typed answer`() {
        val answers = search("search_fr_restaurant.txt").single().visitAnswers
        assertEquals(
            listOf("Cuisine", "Service", "Ambiance", "Niveau de bruit", "Taille de groupe", "Type de si\u00e8ge", "Options v\u00e9g\u00e9tariennes", "Espace de stationnement"),
            answers.map { it.name },
        )
        assertEquals(said("Taille de groupe", "Deux personnes", "Trois-quatre personnes"), answers[4])
        assertEquals(said("Options v\u00e9g\u00e9tariennes", "Burger v\u00e9g\u00e9"), answers[6])
    }

    @Test fun `an Italian hotel has its own scores`() {
        val r = search("search_it_hotel.txt").single()
        assertEquals(listOf("Affari", "Da solo"), r.visitDetails)
        assertEquals(listOf(score("Camere", 5), score("Servizio", 5), score("Posizione", 5)), r.visitAnswers.take(3))
        assertEquals(said("Vista della stanza", "Vista sulla citt\u00e0", "Cortile o piscina"), r.visitAnswers.last())
    }

    @Test fun `the Maps feed carries the same answers`() {
        val r = ReviewFeedParser.parse(fixture("maps_gb_restaurant_en.txt"))!!.reviews.single()
        assertEquals(listOf("Dinner", "\u00a350\u201360"), r.visitDetails)
        assertEquals(listOf(score("Food", 5), score("Service", 5), score("Atmosphere", 5), said("Noise level", "Quiet, easy to talk")), r.visitAnswers.take(4))
        assertEquals(said("Seating type", "Indoor dining area", "Outdoor patio / terrace"), r.visitAnswers.last())
    }

    @Test fun `a damaged reply gives less, never something else`() {
        fun attr(name: String, score: String, group: String, picks: String = "null") =
            "[[\"ID\"],\"Q\",$picks,null,null,$name,null,null,null,null,null,$score,null,$group]"
        val damaged = listOf(
            attr("\"Food\"", "[9]", "2"),
            attr("\"Service\"", "[\"x\"]", "2"),
            attr("null", "[5]", "2"),
            attr("\"Noise\"", "null", "3", "[[[[\"E:X\"]]],1]"),
            attr("\"Atmosphere\"", "[5]", "null"),
            "[[\"ID\"],\"Q\"]",
            "7",
            attr("\"Rooms\"", "[4]", "2"),
        ).joinToString(",", "[", "]")
        assertEquals(listOf(score("Rooms", 4)), SearchReviewParser.visitAnswers(Json.parseToJsonElement(damaged)))
        assertTrue(SearchReviewParser.visitAnswers(Json.parseToJsonElement("{}")).isEmpty())
        val cut = fixture("search_fr_restaurant.txt")
        assertNull(SearchReviewParser.parse(cut.substring(0, cut.length / 2)))
    }

    @Test fun `a review saved before the answers existed still loads`() {
        val old = """{"author":"A","authorPhoto":null,"rating":5,"relativeTime":null,"text":null}"""
        assertTrue(Json.decodeFromString(Review.serializer(), old).visitAnswers.isEmpty())
    }
}
