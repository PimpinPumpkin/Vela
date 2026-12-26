package app.vela.core.data

import app.vela.core.data.RestaurantGuruMatch.fits
import app.vela.core.data.RestaurantGuruMatch.nameInside
import app.vela.core.data.RestaurantGuruMatch.nameScore
import app.vela.core.data.RestaurantGuruMatch.onlyOne
import app.vela.core.data.RestaurantGuruMatch.pick
import app.vela.core.data.RestaurantGuruMatch.samePhone
import app.vela.core.data.RestaurantGuruMatch.sameStreet
import app.vela.core.data.RestaurantGuruMatch.servesFood
import app.vela.core.data.RestaurantGuruMatch.shorter
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which card and which page of Restaurant Guru is the open restaurant (SPEC 5.11). */
class RestaurantGuruMatchTest {
    private val davis = LatLng(38.5435, -121.7402)
    private fun place(name: String, address: String? = null, phone: String? = null) = Place("t", name, davis, category = "Restaurant", address = address, phone = phone)
    private fun card(name: String, address: String? = null, url: String = "https://restaurantguru.com/" + name.replace(' ', '-')) = RestaurantGuru.Card(name, url, address)
    private fun same(a: String, b: String): Boolean {
        assertEquals("$a / $b either way round", nameScore(a, b), nameScore(b, a), 0.0)
        return nameScore(a, b) > 0.0
    }

    @Test fun spellingsOfOneNameAgree() {
        for ((a, b) in listOf(
            "Amapola" to "Amapola Caf\u00e9", // a kind word on one side
            "Marbella Pizzeria" to "Pizzeria Marbella",
            "Pizzeria Marbella" to "Marbella Pizza",
            "Copper Bakery & Cafe" to "Copper Bakery",
            "Du Four & des Pains" to "Du Four et des Pa\u00efns",
            "Cafe de Flores Restaurant" to "Caf\u00e9 de Flores",
            "Comptoir du Lac" to "Le comptoir du Lac",
            "Tomaso's Pizza" to "Tomaso\u2019s Pizza Napoletana",
        )) assertTrue("$a / $b", same(a, b))
    }

    @Test fun anotherRestaurantDoesNot() {
        for ((a, b) in listOf(
            "Amapola" to "Amapola Street Brewing Company",
            "Copper Bakery" to "Copper Manufactory",
            "Blue Lantern" to "Blue Lanterne's Ice Cream Shop",
            "Joe's Pizza" to "Joe's Bar", // two kinds, two businesses
            "Pizza" to "Bar",
            "La Pizza" to "Le Bar",
            "" to "Amapola",
        )) assertFalse("$a / $b", same(a, b))
    }

    @Test fun theNearestCardIsTakenAndOneOnTheSameStreetBeforeIt() {
        val cards = listOf(card("Marbella Pizzeria", "240 G St"), card("Marbella Pizzeria - North", "36 Covell Blvd"), card("Marbella Sign Works", "9 Elm St"))
        assertEquals(listOf("240 G St", "36 Covell Blvd"), pick(place("Pizzeria Marbella"), cards).map { it.address })
        assertEquals(listOf("36 Covell Blvd", "240 G St"), pick(place("Pizzeria Marbella", "36 Covell Boulevard, Davis"), cards).map { it.address })
        assertTrue(pick(place("Sushi Place"), cards).isEmpty())
        assertTrue(pick(place("Sushi Place"), emptyList()).isEmpty())
    }

    @Test fun twoCardsAtMostAndTheSecondIsTheNearestOfTheRest() {
        val cards = (1..4).map { card("Blue Lantern", "$it Elm St", "https://restaurantguru.com/$it") }
        assertEquals(listOf(cards[2], cards[0]), pick(place("Blue Lantern", "3 Elm Street, Davis"), cards))
    }

    @Test fun aLongNameHasAShorterOneToSearch() {
        assertEquals("Copper Bakery", shorter("Copper Bakery & Cafe"))
        assertEquals("Marbella Pizzeria", shorter("Marbella Pizzeria - North"))
        assertEquals("Amapola", shorter("Amapola (Downtown)"))
        for (none in listOf("Blue Lantern", "Amapola", "Z & Co", "")) assertNull(none, shorter(none))
    }

    @Test fun aNameInsideALongerOneCountsOnItsStreetOrAsTheNearest() {
        val long = card("AMAPOLA Restaurant & Bar Downtown Davis", "1100 Third St")
        val mine = place("Amapola", "1100 3rd St, Davis")
        assertEquals(0.0, nameScore("Amapola", long.name), 0.0)
        assertTrue(nameInside("Amapola", long.name))
        assertEquals(listOf(long), pick(mine, listOf(long, card("Amapola Thai Garden", "9 Elm St"))))
        assertEquals(listOf(long), pick(mine, listOf(card("Copper Bakery", "1 Elm St"), long)))
        assertTrue(pick(mine, listOf(card("Copper Bakery", "1 Elm St"), card("Amapola Thai Garden House", "9 Elm St"))).isEmpty())
        assertFalse(nameInside("Zen", "Zen Garden Bistro")) // three letters
        assertFalse(nameInside("Joe's Pizza", "Joe's Bar and Restaurant Group"))
        // A name that agrees in full goes before one that only holds it.
        assertEquals("AMAPOLA", pick(place("Amapola"), listOf(card("Amapola Downtown Davis"), card("AMAPOLA"))).first().name)
    }

    @Test fun streetsAgreeAcrossTheirSpellings() {
        for ((a, b) in listOf(
            "1100 Third Street, Davis" to "1100 3rd St", "210 12th Avenue" to "210 12 Ave", "12 Boulevard Saint-Michel, Paris" to "12 Bd Saint-Michel",
            "3 Saint Anne St" to "3 St Anne Street", "34 Rue du Lac" to "34 Lac St",
        )) assertTrue("$a / $b", sameStreet(a, b))
        for ((a, b) in listOf(
            "1100 Third Street" to "1102 Third Street", "20 Rue du Lac" to "20 Rue du Pont", "Third Street" to "Third Street", null to "1 Main St", "" to "",
        )) assertFalse("$a / $b", sameStreet(a, b))
    }

    @Test fun aPhoneNumberIsTheSameAcrossItsWritings() {
        assertTrue(samePhone("(530) 555-0142", "+15305550142"))
        assertFalse(samePhone("(530) 555-0142", "(530) 555-0143"))
        assertFalse(samePhone("555-01", "555-01"))
        assertFalse(samePhone(null, "+15305550142"))
    }

    @Test fun aPageFitsByItsPointStreetOrPhoneOrAsTheOnlyOneOfThatName() {
        val p = place("Blue Lantern", "240 G St, Davis", "(530) 555-0142")
        fun north(m: Double) = LatLng(davis.lat + m / 111_195.0, davis.lng)
        assertTrue(fits(p, north(140.0), null, null, onlyOne = false))
        assertFalse(fits(p, north(160.0), null, null, onlyOne = false))
        assertTrue(fits(p, north(1300.0), "240 G Street", null, onlyOne = false))
        assertTrue(fits(p, null, "240 G Street", null, onlyOne = false))
        assertFalse(fits(p, north(3100.0), "240 G Street", null, onlyOne = false)) // the same street in the next town
        assertTrue(fits(p, north(1300.0), null, "+15305550142", onlyOne = false))
        assertFalse(fits(p, north(3100.0), null, "+15305550142", onlyOne = false))
        assertTrue(fits(p, north(1300.0), null, null, onlyOne = true))
        assertFalse(fits(p, north(3100.0), null, null, onlyOne = true))
        assertFalse(fits(p, null, null, null, onlyOne = true))
    }

    @Test fun theOnlyOneHasTwoWordsAndOneSuchCard() {
        val one = card("Blue Lantern")
        assertTrue(onlyOne(place("Blue Lantern"), listOf(one, card("Copper Bakery")), one))
        assertFalse(onlyOne(place("Blue Lantern"), listOf(one, card("Blue Lantern", url = "https://restaurantguru.com/2")), one))
        assertFalse(onlyOne(place("Amapola"), listOf(card("Amapola")), card("Amapola")))
        assertFalse(onlyOne(place("Blue Lantern"), listOf(card("Blue Lantern Restaurant Bar")), card("Blue Lantern Restaurant Bar")))
    }

    @Test fun restaurantsCafesAndBarsServeFood() {
        fun of(category: String?, type: String? = null) = servesFood(place("X").copy(category = category, placeType = type))
        for (yes in listOf("Restaurant", "Pizza restaurant", "Coffee shop", "Bar", "Caf\u00e9", "fast_food", "European Cuisine", "Hotel restaurant")) assertTrue(yes, of(yes))
        for (no in listOf("Supermarket", "Hospital", "Butcher shop", "Pet bakery", "Bank", "Hotel", "Barber shop", "Farmers market", null)) assertFalse("$no", of(no))
        // Google's type reads the same in every language.
        assertTrue(of("Mexikanisches Lokal", "SearchResult.TYPE_MEXICAN_RESTAURANT"))
        assertFalse(of("Bar im Supermarkt", "SearchResult.TYPE_SUPERMARKET"))
    }
}
