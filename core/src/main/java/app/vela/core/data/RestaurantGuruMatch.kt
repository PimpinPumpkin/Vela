package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import java.text.Normalizer
import java.util.Locale

/**
 * Which restaurants Restaurant Guru is asked about, and whether one of its cards or pages is the
 * place that is open (SPEC 5.11). A card has a name and a street and no point, so the name picks one
 * card and the page's own point, street or phone then has to fit.
 */
internal object RestaurantGuruMatch {
    /** A page this near the place is the place, its name agreeing already. */
    const val NEAR_M = 150.0

    /** With the same house number and street, or no point on the page. */
    const val SAME_STREET_M = 3000.0

    /** With the same phone number, or the whole name on one card of the answer alone. */
    const val SAME_PHONE_M = 1500.0

    private val MARKS = Regex("\\p{Mn}+")
    private val PAREN = Regex("\\([^)]*\\)")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val NOT_LETTER = Regex("[^\\p{L}]+")

    private fun fold(s: String): String = MARKS.replace(Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD), "")

    private fun words(name: String): List<String> =
        NOT_WORD.split(fold(name).replace(PAREN, " ").replace("&", " and ").replace("'", "").replace("\u2019", ""))
            .filter { it.isNotEmpty() && it !in LEGAL }

    private val LEGAL = setOf("the", "inc", "llc", "ltd")

    /** Words that do not say which restaurant it is. */
    private val FILLER = setOf(
        "restaurant", "restaurants", "restaurante", "ristorante", "restaurang", "resto", "eatery",
        "and", "et", "y", "e", "und", "le", "la", "les", "el", "los", "las", "il", "lo", "de", "du", "des", "di", "del", "della", "da", "of", "at", "a", "an",
    )

    /** Words for the kind of restaurant. One name may have one where the other has none, but "Joe's
     *  Pizza" and "Joe's Bar" are two businesses. */
    private val KIND = mapOf(
        "cafe" to "cafe", "bar" to "bar", "bistro" to "bistro", "bistrot" to "bistro", "brasserie" to "brasserie", "pizza" to "pizza", "pizzeria" to "pizza",
        "trattoria" to "trattoria", "osteria" to "osteria", "grill" to "grill", "kitchen" to "kitchen", "diner" to "diner", "pub" to "pub", "tavern" to "tavern",
    )

    private fun own(w: List<String>): Set<String> = w.filterTo(LinkedHashSet()) { it !in FILLER && it !in KIND }

    private fun kindsDiffer(a: List<String>, b: List<String>): Boolean {
        val x = a.mapNotNullTo(HashSet()) { KIND[it] }
        val y = b.mapNotNullTo(HashSet()) { KIND[it] }
        return x.isNotEmpty() && y.isNotEmpty() && x != y
    }

    /** 1 for the same words, 0.95 in another order, 0.9 once filler and a lone kind word are set
     *  aside, 0.75 and 0.7 when one name holds 60% of the other's words, or of its own words (two or
     *  more of them), else 0. */
    fun nameScore(a: String, b: String): Double {
        val x = words(a); val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        if (x == y) return 1.0
        if (x.sorted() == y.sorted()) return 0.95
        val (short, long) = if (x.size <= y.size) x to y else y to x
        if (short.distinct().size >= 2 && long.containsAll(short) && short.size >= 0.6 * long.size) return 0.75
        val ox = own(x); val oy = own(y)
        if (ox.isEmpty() || oy.isEmpty() || kindsDiffer(x, y)) return 0.0
        if (ox == oy) return 0.9
        val (small, big) = if (ox.size <= oy.size) ox to oy else oy to ox
        return if (small.size >= 2 && big.containsAll(small) && small.size >= 0.6 * big.size) 0.7 else 0.0
    }

    /** One name stands whole inside the other ("Nopa", "NOPA Restaurant & Bar Divisadero"), with four
     *  letters or more to go by. Enough only for the nearest card or one on the place's street. */
    fun nameInside(a: String, b: String): Boolean {
        val x = words(a); val y = words(b)
        val ox = own(x); val oy = own(y)
        if (ox.isEmpty() || oy.isEmpty() || kindsDiffer(x, y)) return false
        val (small, big) = if (ox.size <= oy.size) ox to oy else oy to ox
        return big.containsAll(small) && small.sumOf { it.length } >= 4
    }

    private val STREET_WORD = setOf(
        "rue", "street", "st", "avenue", "ave", "av", "boulevard", "blvd", "bd", "drive", "dr", "road", "rd", "lane", "ln", "court", "ct", "place", "pl", "way",
        "highway", "hwy", "parkway", "pkwy", "circle", "cir", "chemin", "ch", "allee", "impasse", "quai", "cours", "square", "calle", "avenida", "via",
        "de", "du", "des", "la", "le", "les", "l", "d", "of", "the", "and", "et", "n", "s", "e", "w", "north", "south", "east", "west",
    )
    private val ORDINAL = Regex("^(\\d+)(?:st|nd|rd|th)$")
    private val ORDINAL_WORDS = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth")

    /** The house number and the street's own words, so "12 Boulevard Saint-Michel" and "12 Bd
     *  Saint-Michel", or "14 Third Street" and "14 3rd St", agree. Null without a number. */
    private fun streetKey(address: String?): String? {
        val w = NOT_WORD.split(fold(address?.substringBefore(',') ?: return null)).filter { it.isNotEmpty() }
        val number = w.firstOrNull()?.takeWhile { it.isDigit() }?.takeIf { it.isNotEmpty() } ?: return null
        val rest = w.drop(1).mapIndexedNotNull { i, t ->
            when {
                t == "st" && i < w.size - 2 -> "saint" // "St Anne Street" is a saint, "Main St" a street
                t in STREET_WORD -> null
                t in ORDINAL_WORDS -> (ORDINAL_WORDS.indexOf(t) + 1).toString()
                else -> ORDINAL.find(t)?.groupValues?.get(1) ?: t
            }
        }
        // "100 Avenue Rd" has nothing but such words: then all of them count.
        return "$number " + rest.ifEmpty { w.drop(1) }.ifEmpty { return null }.joinToString(" ")
    }

    fun sameStreet(a: String?, b: String?): Boolean = streetKey(a)?.let { it == streetKey(b) } == true

    /** The same number written two ways ("+1 530 ..." and "(530) ..."): the last nine digits agree. */
    fun samePhone(a: String?, b: String?): Boolean {
        fun line(s: String?) = s?.filter { it.isDigit() }?.takeIf { it.length >= 9 }?.takeLast(9)
        return line(a)?.let { it == line(b) } == true
    }

    private val NAME_END = Regex("\\s+[&|/\\u2013\\u2014-]\\s+|\\s*[,(]")

    /** The name up to its first " & ", " - ", " | ", " / ", comma or bracket, to search again when the
     *  whole one found nothing. Null when it has none, so an unknown restaurant costs one search. */
    fun shorter(name: String): String? = name.trim().split(NAME_END).first().trim().takeIf { it.length >= 3 && it.length < name.trim().length }

    /** The cards worth opening, two at most. The site sorts by the point sent, so of those that agree the
     *  first is the nearest; a card on the place's own street goes before it, and the second is the
     *  nearest of the rest. */
    fun pick(place: Place, cards: List<RestaurantGuru.Card>): List<RestaurantGuru.Card> {
        val fit = agreeing(place, cards)
        return listOfNotNull(fit.firstOrNull(), fit.drop(1).minByOrNull { cards.indexOf(it) })
    }

    private fun agreeing(place: Place, cards: List<RestaurantGuru.Card>): List<RestaurantGuru.Card> =
        cards.withIndex().mapNotNull { (i, c) ->
            val street = sameStreet(place.address, c.address)
            val full = nameScore(place.name, c.name) > 0.0
            if (full || ((street || i == 0) && nameInside(place.name, c.name))) Triple(c, street, full) else null
        }.sortedWith(compareByDescending<Triple<RestaurantGuru.Card, Boolean, Boolean>> { it.second }.thenByDescending { it.third }).map { it.first }

    /** The place's whole name, two words or more, is on [card] and on no other card. */
    fun onlyOne(place: Place, cards: List<RestaurantGuru.Card>, card: RestaurantGuru.Card): Boolean =
        words(place.name).size >= 2 && nameScore(place.name, card.name) >= 0.95 && cards.count { nameScore(place.name, it.name) >= 0.9 } == 1

    /** The opened page is [place]. */
    fun fits(place: Place, at: LatLng?, street: String?, phone: String?, onlyOne: Boolean): Boolean {
        val m = at?.distanceTo(place.location)
        if (m != null && m <= NEAR_M) return true
        if (sameStreet(place.address, street) && (m == null || m <= SAME_STREET_M)) return true
        if (samePhone(place.phone, phone) && (m == null || m <= SAME_PHONE_M)) return true
        return onlyOne && m != null && m <= SAME_PHONE_M
    }

    private val EAT = setOf(
        "restaurant", "restaurants", "cafe", "cafes", "coffee", "espresso", "tea", "bar", "bars", "pub", "pubs", "tavern", "brewery", "brewpub", "taproom",
        "bakery", "bagel", "donut", "doughnut", "pastry", "patisserie", "bistro", "brasserie", "diner", "eatery", "canteen", "cafeteria", "pizzeria", "pizza",
        "burger", "sandwich", "deli", "delicatessen", "takeaway", "takeout", "juice", "smoothie", "dessert", "gelato", "creamery", "sushi", "ramen", "noodle",
        "steakhouse", "barbecue", "bbq", "grill", "kebab", "taqueria", "tacos", "buffet", "seafood", "dumpling", "winery", "izakaya", "trattoria", "cantina",
        "gastropub", "cuisine",
    )
    private val EAT_NAMES = listOf("fast food", "fast_food", "food court", "food_court", "food truck", "ice cream", "ice_cream", "hot dog", "hot pot")
    private val EAT_TYPES = setOf("RESTAURANT", "CAFE", "BAR", "BAKERY", "MEAL", "BREWERY", "PUB", "DELI", "PIZZA", "COFFEE", "DESSERT")
    private val NOT_EAT = setOf(
        "supermarket", "grocery", "greengrocer", "butcher", "butchers", "convenience", "liquor", "fishmonger", "barber", "barbershop", "pet", "gas", "bank",
        "hotel", "motel", "inn", "resort", "hostel", "lodging", "association", "furniture", "supply", "supplier", "equipment",
    )

    /** A restaurant, cafe or bar, by its category or by Google's type for it, which is the same in
     *  every language. Never a shop that sells food, a dropped pin or a place closed for good. */
    fun servesFood(place: Place): Boolean {
        if (place.id.startsWith("pin:") || place.permanentlyClosed || place.name.isBlank()) return false
        val type = place.placeType?.uppercase(Locale.ROOT)?.split('.', '_').orEmpty()
        if (type.any { it in setOf("SUPERMARKET", "GROCERY", "CONVENIENCE", "LIQUOR", "LODGING", "HOTEL") }) return false
        if (type.any { it in EAT_TYPES }) return true
        val category = fold(place.category ?: return false)
        val w = NOT_LETTER.split(category)
        val restaurant = w.any { it == "restaurant" || it == "restaurants" || it == "cafe" || it == "bar" || it == "pub" }
        return (restaurant || w.none { it in NOT_EAT }) && (w.any { it in EAT } || EAT_NAMES.any { it in category })
    }
}
