package app.vela.core.showtimes

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.safety.SafetyCountryOutlines
import app.vela.core.util.PlaceZone
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/** A town as a listing site asks for it, read from a place's address. */
data class Town(val name: String, val region: String = "")

/** A theater as a listing site names it; [url] is the page with its screenings. */
data class ListedTheater(val name: String, val url: String, val address: String = "", val chain: String = "")

/** A cinema listing site: where it lists a town's theaters and how its pages read. Pure; [ListingSites] does the asking. */
interface ShowtimesListing {
    /** The site's name, shown under the times. */
    val host: String

    /** ISO codes of the countries it is asked for. */
    val countries: Set<String>

    /** The town a postal address names, or null. */
    fun town(address: String): Town?

    /** The page that lists [town]'s theaters. */
    fun townPage(town: Town): String

    fun theaters(html: String, pageUrl: String): List<ListedTheater>

    /** Where the theater's page says it stands; null when it does not say. */
    fun position(html: String): LatLng? = null

    /** [theater]'s screenings on its page. [today] dates the days a page writes without a year. */
    fun shows(html: String, theater: ListedTheater, today: LocalDate): List<SiteShow>
}

/**
 * A theater's screenings from the listing sites, asked after its own web site and under the same rules
 * ([TheaterSite.page]: robots.txt, no cookie, an hour's rest after a refusal). One theater matching by
 * name and by place (its address, or within [NEAR_M] of where the page puts it), or nothing.
 */
class ListingSites(
    private val site: TheaterSite,
    private val listings: List<ShowtimesListing> = listOf(CinemaClockListing, AlleKinosListing, FilmladderListing),
) {
    /** Blocking: call off the main thread. */
    fun showtimes(place: Place, zone: PlaceZone?, nowMs: Long): TheaterShowtimes? {
        val country = place.countryCode?.takeIf { it.isNotBlank() }
            ?: SafetyCountryOutlines.isoAt(place.location.lat, place.location.lng) ?: return null
        val listing = listings.firstOrNull { country in it.countries } ?: return null
        val address = place.address ?: return null
        val town = listing.town(address) ?: return null
        val list = site.page(listing.townPage(town)) ?: return null
        val named = listing.theaters(list.body, list.url).filter { ListingMatch.sameName(place.name, it, town.name) }
        // Of several that match ("Thornton Place", "Longston Place"): the one on this street, else the one named just so.
        val theater = named.singleOrNull() ?: named.singleOrNull { ListingMatch.sameStreet(address, it.address) }
            ?: named.singleOrNull { ListingMatch.words(it.name) == ListingMatch.words(place.name) } ?: return null
        val page = if (theater.url == list.url) list else site.page(theater.url) ?: return null
        val near = listing.position(page.body)?.let { it.distanceTo(place.location) <= NEAR_M } == true
        if (!near && !ListingMatch.sameStreet(address, theater.address)) return null
        val nowSec = nowMs / 1000
        val offset = zone?.offsetSec(nowSec) ?: (java.util.TimeZone.getDefault().getOffset(nowMs) / 1000)
        val today = java.time.Instant.ofEpochSecond(nowSec + offset).atZone(ZoneOffset.UTC).toLocalDate()
        return SchemaShowtimes.build(listing.shows(page.body, theater, today), place.name, zone, listing.host, nowMs)
    }

    companion object {
        private const val NEAR_M = 400.0

        /** The names the listing sites are shown under. */
        val HOSTS: Set<String> = setOf(CinemaClockListing.host, AlleKinosListing.host, FilmladderListing.host)
    }
}

/** Whether a listed theater is the place on the map. Pure. */
object ListingMatch {
    private val MARKS = Regex("\\p{M}+")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val STRASSE = Regex("""str\.|str(?=\s+\d)""")
    private val STREET_NOISE = setOf(
        "n", "s", "e", "w", "ne", "nw", "se", "sw", "north", "south", "east", "west", "st", "street", "ave", "av", "avenue",
        "blvd", "boulevard", "rd", "road", "dr", "drive", "ste", "suite", "unit", "floor", "level", "way", "pkwy", "parkway",
        "hwy", "highway", "ln", "lane", "ct", "court", "the",
    )

    internal fun words(s: String): List<String> =
        Normalizer.normalize(s.lowercase().replace("ß", "ss"), Normalizer.Form.NFD).replace(MARKS, "").split(NOT_WORD).filter { it.isNotEmpty() }

    /** [ShowtimesPolicy.nameMatches] either way round, accents set aside, with the town's own name kept or
     *  left out, and with or without the chain a site writes beside a theater's name. */
    fun sameName(place: String, theater: ListedTheater, town: String): Boolean {
        val drop = words(town).toSet()
        fun forms(s: String) = words(s).let { all -> listOf(all, all.filter { it !in drop }) }.filter { it.isNotEmpty() }.map { it.joinToString(" ") }
        val ours = forms(place)
        return (forms(theater.name) + forms("${theater.chain} ${theater.name}")).any { listed ->
            ours.any { ShowtimesPolicy.nameMatches(it, listed) || ShowtimesPolicy.nameMatches(listed, it) }
        }
    }

    /** The same house number on a street of the same name. */
    fun sameStreet(a: String, b: String): Boolean {
        val x = street(a) ?: return false
        val y = street(b) ?: return false
        return x.first == y.first && x.second.any { it in y.second }
    }

    /** The house number and the street's own words, from the first part of the address that has a number. */
    private fun street(address: String): Pair<String, Set<String>>? {
        for (part in address.split(',')) {
            val words = words(part.lowercase().replace(STRASSE, "strasse"))
            val at = words.indexOfFirst { it.first().isDigit() }
            if (at < 0) continue
            val rest = words.filterIndexed { i, w -> i != at && w !in STREET_NOISE }
            // A numbered road ("3555 Highway 7") has no other word; a suite number must not stand for a street.
            val named = rest.filterNot { w -> w.all(Char::isDigit) }.ifEmpty { rest }
            return words[at].takeWhile(Char::isDigit) to named.toSet()
        }
        return null
    }
}

/** What the three parsers share. */
internal object ListingText {
    private val MARKUP = Regex("""<!--.*?-->|<[^>]*>""", RegexOption.DOT_MATCHES_ALL)
    private val SPACE = Regex("""[\s\u00a0]+""")

    fun of(html: String): String =
        SchemaShowtimes.unescape(html.replace(MARKUP, " ").replace("&nbsp;", " ").replace("&bull;", "•")).replace(SPACE, " ").trim()

    fun slug(town: String): String = ListingMatch.words(town).joinToString("-")

    /**
     * The town beside a postcode, for a postal address in either shape the app has: "12345 Town" in one part
     * (Google), or the postcode on its own after the town (open map data, "8 Street, Town, State, 12345").
     * [joined] captures the town; [alone] is the bare postcode. Without one, the second part of "Street 8, Town".
     */
    fun town(address: String, joined: Regex, alone: Regex): String? {
        val parts = address.split(',').map { it.trim() }
        parts.firstNotNullOfOrNull { joined.find(it) }?.let { return it.groupValues[1] }
        val at = parts.indexOfFirst { alone.matches(it) }
        val streetFirst = parts[0].any(Char::isDigit)
        return when {
            at >= 2 && streetFirst -> parts[1]
            at >= 1 -> parts[at - 1].takeIf { it.none(Char::isDigit) }
            parts.size == 2 && streetFirst -> parts[1].takeIf { it.none(Char::isDigit) }
            else -> null
        }
    }

    /** The date a day and month without a year stand for: the one near [anchor]. */
    fun dated(day: Int, month: Int, anchor: LocalDate): LocalDate? {
        val d = runCatching { LocalDate.of(anchor.year, month, day) }.getOrNull() ?: return null
        return when {
            d.isBefore(anchor.minusDays(30)) -> d.plusYears(1)
            d.isAfter(anchor.plusDays(330)) -> d.minusYears(1)
            else -> d
        }
    }

    /** A screening's start on the theater's clock. A show before 4 a.m. is listed with the evening before it. */
    fun start(day: LocalDate, hour: Int, minute: Int): String? = runCatching {
        val date = if (hour < 4 || hour >= 24) day.plusDays(1) else day
        "${date}T${LocalTime.of(hour % 24, minute)}"
    }.getOrNull()
}
