package app.vela.core.source

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.PlaceNames
import java.lang.Character.UnicodeScript

/** One hit of a source, as far as it says who it is. [weight] (its rating count) picks between two entries of one place. */
class SourceHit(
    val name: String, val at: LatLng? = null, val address: String? = null, val phones: List<String> = emptyList(),
    val city: String? = null, val featureId: String? = null, val weight: Int = 0,
)

/**
 * Whether a source's hit is the place on the screen: [PlaceMatcher] (name in any script AND position, street or phone), plus: Google's
 * own id settles it both ways; the town may stand in one name only ("Hotel Adlon Kempinski Berlin"); a big site (zoo, mall, hotel) may
 * be pinned up to [WIDE_M] apart, where a shop at that distance is another branch. Anything less is no match.
 */
object SourceMatch {
    /** Over 14 sights on Yandex Maps against Google's pins: 2 to 167 m, an airport 616 m (left out on purpose). */
    const val WIDE_M = 250.0
    private const val SAME_SPOT_M = 20.0
    private val SIGHT = Regex(
        "museum|gallery|\\bzoo|aquarium|\\bpark\\b|garden|\\bmall|shopping cent|palace|castle|cathedral|basilica|church|mosque|temple|shrine|monument|landmark|" +
            "attraction|hospital|university|campus|stadium|arena|resort|beach|tower|observation|historic",
        RegexOption.IGNORE_CASE,
    )
    private val HOTEL = Regex("otel\\b|hostel|ホテル|酒店|호텔|отель|гостиница|فندق|מלון", RegexOption.IGNORE_CASE)

    fun isSight(place: Place): Boolean = SIGHT.containsMatchIn(place.category.orEmpty())

    /** 0 = not the place; more = surer. [top] = the source put this hit first when asked for the place's name. */
    fun score(place: Place, hit: SourceHit, top: Boolean = true): Double {
        val mine = place.featureId?.lowercase(); val theirs = hit.featureId?.lowercase()
        if (!mine.isNullOrBlank() && !theirs.isNullOrBlank()) return if (mine == theirs) 1.0 else 0.0
        val phone = hit.phones.firstOrNull { PlaceMatcher.samePhone(place.phone, it) } ?: hit.phones.firstOrNull()
        val direct = PlaceMatcher.evaluate(place, hit.name, hit.at, hit.address, phone)
        if (direct.accepted) return direct.confidence
        val town = PlaceNames.cityWords(place.address) + PlaceNames.tokens(hit.city)
        val a = without(place.name, town); val b = without(hit.name, town)
        val plain = PlaceMatcher.evaluate(place.copy(name = a), b, hit.at, hit.address, phone)
        if (plain.accepted) return plain.confidence * 0.95
        // "India Gate Indian Restaurant - Istanbul" is the "India Gate" of its street: the listing's own kind, and the town, stand in one name only.
        val short = withoutKind(place, hit)
        if (short != null && short == PlaceMatcher.normalizeName(hit.name)) {
            val named = PlaceMatcher.evaluate(place.copy(name = short), hit.name, hit.at, hit.address, phone)
            if (named.accepted) return named.confidence * 0.9
        }
        val dist = hit.at?.let { place.location.distanceTo(it) }
        val samePhone = PlaceMatcher.samePhone(place.phone, phone)
        // Two names in different alphabets cannot be compared. The source's own first answer to the name, with the same phone line close by, is
        // the place; the phone alone is not (a beach and its tourist office share one).
        val theirScripts = scripts(hit.name)
        if (top && samePhone && dist != null && dist <= PlaceMatcher.FARTHEST_M && theirScripts.isNotEmpty() && scripts(place.name).intersect(theirScripts).isEmpty()) return 0.6
        if (dist == null || dist > WIDE_M) return 0.0
        if (samePhone) return if (PlaceNames.agree(a, b)) 0.5 else 0.0
        val otherPhone = place.phone != null && phone != null
        if (otherPhone || !(isSight(place) || HOTEL.containsMatchIn(place.category.orEmpty()))) return 0.0
        if (PlaceMatcher.nameScore(a, b) == 1.0) return 0.5
        // "Museo Larco" and "Larco Museum" on one spot: the words that name it agree, and neither has a word more ("... Library").
        val named = PlaceNames.distinctive(a)
        return if (dist <= SAME_SPOT_M && named.isNotEmpty() && named == PlaceNames.distinctive(b) && a.split(' ').size == b.split(' ').size) 0.4 else 0.0
    }

    /** The hit that is the place, or null. Of several entries for it, the best name, then the one people rated most. */
    fun <T> best(place: Place, rows: List<T>, hit: (T) -> SourceHit): T? =
        rows.mapIndexed { i, row -> Triple(row, hit(row), score(place, hit(row), top = i == 0)) }.filter { it.third > 0.0 }
            .maxWithOrNull(compareBy<Triple<T, SourceHit, Double>>({ PlaceMatcher.nameScore(place.name, it.second.name) }, { it.second.weight }, { it.third }))?.first

    /** [name] less the words of the town, unless nothing else is left ("Berlin"). */
    private fun without(name: String, town: Set<String>): String {
        val words = PlaceMatcher.normalizeName(name).split(' ')
        return words.filter { it !in town }.ifEmpty { words }.joinToString(" ")
    }

    /** The place's name less its whole kind ("indian restaurant", never one word: a museum's library is not the museum) and the towns of both addresses; null when nothing went or one word is left. */
    private fun withoutKind(place: Place, hit: SourceHit): String? {
        val kind = PlaceMatcher.normalizeName(place.category.orEmpty())
        val name = PlaceMatcher.normalizeName(place.name)
        if (' ' !in kind || " $kind " !in " $name ") return null
        val towns = PlaceNames.cityWords(place.address) + PlaceNames.tokens(hit.city) + PlaceNames.tokens(hit.address)
        val rest = " $name ".replace(" $kind ", " | ").trim().split(' ')
        val cut = rest.indexOf("|")
        // The town only where it follows the kind: "Istanbul Kebab" keeps its first word.
        return (rest.take(cut) + rest.drop(cut + 1).filter { it !in towns }).takeIf { it.size >= 2 }?.joinToString(" ")
    }

    private fun scripts(s: String): Set<UnicodeScript> = s.filter { it.isLetter() }.map { UnicodeScript.of(it.code) }.toSet()
}
