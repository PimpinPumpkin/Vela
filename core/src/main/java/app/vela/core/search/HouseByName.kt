package app.vela.core.search

import app.vela.core.data.OfflineRank
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.AddressQuery
import app.vela.core.util.SerbianScript

/**
 * A submitted street and number with no street word ("Nehruova 51", "Graben 21"; SPEC 5.6,
 * Suggestions and addresses). The words alone may as well be a business's name ("Motel 6", "Pier
 * 39"), so Google's results decide ([asked]). Its search endpoint answers such a house with a
 * business in the building, and its autocomplete with the house.
 */
object HouseByName {
    /** A result this near that is the house makes the autocomplete's answer unneeded. */
    const val NEAR_M = 5_000.0

    /** With no town typed, a house farther than this is not the one meant. */
    const val FAR_M = 300_000.0

    /** Whether [query] is read as a house: it ends in a number, names no kind of street, and none of
     *  [results] is a business (a rating, reviews or a phone number) with every typed word in its name. */
    fun asked(query: String, results: List<Place>): Boolean {
        if (AddressQuery.numberLast(query) == null) return false
        val typed = words(query.substringBefore(','))
        return results.none { p -> (p.rating != null || p.reviewCount != null || p.phone != null) && words(p.name).containsAll(typed) }
    }

    /** The place [name] at [address] is that house: its name is made of the typed words, the number
     *  among them, and holds every word typed before a comma, unless its address does ("Nehruova 51"
     *  at "Belgrade, Serbia"). Accents and case are ignored, and Serbian is read in either alphabet. */
    fun matches(query: String, name: String, address: String?): Boolean {
        val (number, street) = AddressQuery.numberLast(query) ?: return false
        val typed = "$street $number"
        if (same(words(typed), number, words(name), words(address.orEmpty()))) return true
        val cyrillicTyped = cyrillic(typed)
        val cyrillicName = cyrillic(name)
        if (cyrillicTyped == typed && cyrillicName == name) return false
        return same(words(cyrillicTyped), number, words(cyrillicName), words(cyrillic(address.orEmpty())))
    }

    /** The autocomplete's [rows] that are the house: within [FAR_M] of [near] unless a town was typed,
     *  less those one of [results] already is. */
    fun pick(query: String, rows: List<Place>, results: List<Place>, near: LatLng?): List<Place> = rows.filter { r ->
        matches(query, r.name, r.address) &&
            (near == null || ',' in query || r.location.distanceTo(near) <= FAR_M) &&
            results.none { it.location.distanceTo(r.location) < SAME_M && matches(query, it.name, it.address) }
    }

    private fun same(typed: Set<String>, number: String, named: Set<String>, address: Set<String>): Boolean =
        number in named && typed.containsAll(named) && address.containsAll(typed - named)

    private fun cyrillic(text: String): String = SerbianScript.cyrillic(text) ?: text

    private fun words(text: String): Set<String> =
        OfflineRank.fold(AddressQuery.normalize(text)).split(SPLIT).filterTo(HashSet()) { it.isNotEmpty() }

    private const val SAME_M = 60.0
    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")
}
