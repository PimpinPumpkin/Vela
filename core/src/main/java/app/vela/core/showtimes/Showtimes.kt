package app.vela.core.showtimes

import app.vela.core.model.Place
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Up to seven days of films at one movie theater, each film's times grouped by format (Standard, IMAX,
 * Dolby Cinema, ...), read from the showtimes panel of Google Search ([ShowtimesScript], [ShowtimesJson]) or,
 * when that has none, from the data on the theater's own web site ([TheaterSite], [SchemaShowtimes]).
 */
data class TheaterShowtimes(
    val theaterName: String,
    val timeZoneNote: String?,
    val days: List<ShowDay>,
    /** The cinema's own zone, stamped by the sheet; its wall clock is what [ShowTime.epochSeconds] counts. Null: the phone's. */
    val zone: app.vela.core.util.PlaceZone? = null,
    /** Who the times are from, shown under them: "Google", or the theater site's host. */
    val source: String? = null,
) {
    /** Total showtimes across all days (what the sheet logs). */
    val totalTimes: Int get() = days.sumOf { d -> d.films.sumOf { f -> f.formats.sumOf { it.times.size } } }

    /** Distinct films across all days, first-seen order. */
    fun allFilms(): List<FilmShows> = days.flatMap { it.films }.distinctBy { it.filmId }

}

data class ShowDay(
    /** Verbatim day label from the panel ("Mon, Nov 30"). */
    val dateLabel: String,
    /** Epoch seconds of the day's earliest showtime; anchor for sorting and past checks. */
    val date: Long,
    val films: List<FilmShows>,
)

data class FilmShows(
    /** The panel's film id (`data-sm`, e.g. "/g/11zzxq100n"); stable across days. */
    val filmId: String,
    val title: String,
    val formats: List<FormatShows>,
)

data class FormatShows(
    /** Verbatim panel label ("IMAX", "3D 4DX", "DBOX UltraAVX", ...); never dropped. */
    val label: String,
    val kind: FormatKind,
    /** Extra tags from the label ("3D", "Laser", "Subtitles", "Dubbed", ...). */
    val tags: List<String> = emptyList(),
    val times: List<ShowTime>,
)

data class ShowTime(
    val epochSeconds: Long,
    /** Verbatim panel clock text ("2:15p.m."). */
    val label: String,
    /** True when the time is already past (kept, flagged). */
    val past: Boolean = false,
    /** The page that sells this screening, when the source gives one. */
    val url: String? = null,
)

/**
 * Policy for the Now Playing section: which places get it, what to ask for, and whether an
 * answer may be kept. Pure so the repository and its tests share it.
 */
object ShowtimesPolicy {
    /** Categories that are movie theaters (lowercase compare). */
    private val THEATER_CATEGORIES = setOf("movie theater", "imax theater", "drive-in movie theater", "cinema")

    /** Whether [place] is a movie theater: Google's own type, the same in every language, else its category in English. */
    fun appliesTo(place: Place): Boolean = place.placeType?.contains("MOVIE_THEATER") == true || categoryApplies(place.category)

    /** True when ANY of the categories in [category] is a theater: Google joins several ("Nightlife",
     *  "Movie theater") and the list order is not the theater's own. */
    fun categoryApplies(category: String?): Boolean =
        category?.split(',', '/', ';', '|', '·', '•')?.any { it.trim().lowercase() in THEATER_CATEGORIES } == true

    private val FILM_WORDS = setOf("cinema", "cinemas", "cinéma", "movie", "movies", "film", "films")

    /** Category words of a business that handles films without showing them, or of one that only borrows the word. */
    private val NOT_A_SCREEN = setOf(
        "apartment", "bar", "cafe", "café", "coffee", "company", "distributor", "equipment", "hotel", "lab", "pizza",
        "production", "rental", "restaurant", "school", "service", "shop", "store", "studio", "supplier",
    )

    private fun words(s: String?): List<String> = s?.lowercase()?.split(Regex("[^\\p{L}]+"))?.filter { it.isNotEmpty() }.orEmpty()

    /** A place filed as something else whose category or name says cinema, movie or film (an art house filed as a
     *  non-profit). Only its own web site is asked, never Google. */
    fun saysFilm(place: Place): Boolean {
        val category = words(place.category)
        return (category + words(place.name)).any { it in FILM_WORDS } && category.none { it in NOT_A_SCREEN }
    }

    /** Whether [place] can have a Showtimes tab at all. */
    fun wants(place: Place): Boolean = appliesTo(place) || saysFilm(place)

    private val GOOGLE_HOST = Regex("""(^|\.)(google\.[a-z]{2,3}(\.[a-z]{2})?|goo\.gl|g\.co|g\.page)$""")
    private val TICKET_WORDS = Regex("ticket|showtime|show-time|now-?playing", RegexOption.IGNORE_CASE)

    /**
     * The theater's own page for a reader when neither source has a time: a tickets or showtimes link the place
     * carries on its own site, else its website. Never a Google link, and no address is guessed. Null without one.
     */
    fun ownPage(website: String?, actionUrl: String?, actionLabel: String?): String? {
        fun host(url: String?) = url?.toHttpUrlOrNull()?.host?.removePrefix("www.")?.takeUnless { GOOGLE_HOST.containsMatchIn(it) }
        val site = website?.takeIf { host(it) != null }
        val tickets = actionUrl?.takeIf { host(it) != null && TICKET_WORDS.containsMatchIn("${actionLabel.orEmpty()} ${it.substringAfter("//").substringAfter('/', "")}") }
        return tickets?.takeIf { site == null || host(it) == host(site) } ?: site
    }

    /** Trailing address tokens that are never the city (countries and US states). */
    private val NON_CITY = setOf(
        "USA", "UK", "Canada", "Japan", "France", "Germany", "England", "Scotland",
        "Alabama", "Alaska", "Arizona", "Arkansas", "California", "Colorado", "Connecticut",
        "Delaware", "Florida", "Georgia", "Hawaii", "Idaho", "Illinois", "Indiana", "Iowa",
        "Kansas", "Kentucky", "Louisiana", "Maine", "Maryland", "Massachusetts", "Michigan",
        "Minnesota", "Mississippi", "Missouri", "Montana", "Nebraska", "Nevada", "Ohio",
        "Oklahoma", "Oregon", "Pennsylvania", "Texas", "Utah", "Vermont", "Virginia",
        "Washington", "Wisconsin", "Wyoming", "New York",
    )

    private fun isRegionToken(s: String): Boolean =
        s.any(Char::isDigit) || s.length <= 3 || s in NON_CITY

    /** The city (address locality) the place already carries, or null. Best-effort: trailing
     *  country / state / zip segments are skipped; a UK-style "London SE1 8XR" single segment
     *  (city glued to the postcode) reads as a region and yields null rather than a wrong city. */
    fun cityOf(address: String?): String? {
        val parts = address?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (parts.size < 2) return null
        var idx = parts.size - 1
        while (idx > 0 && isRegionToken(parts[idx])) idx--
        if (idx == 0) return parts[0].takeIf { parts.size == 2 && !isRegionToken(parts[0]) }
        return parts[idx].takeIf { it.isNotBlank() }
    }

    /** A short name is ambiguous on its own ("BFI IMAX"); the city pins the query to this theater. */
    internal fun isAmbiguous(name: String): Boolean =
        name.split(Regex("\\s+")).filter { it.isNotEmpty() }.size <= 2

    /** Search query for the panel: the name, plus its city when the name alone is ambiguous. */
    fun queryFor(name: String, address: String?): String {
        val city = cityOf(address)
        return if (city != null && isAmbiguous(name) && !name.contains(city, ignoreCase = true)) "$name $city" else name
    }

    private val UK_POSTCODE = Regex("""\s+[A-Z]{1,2}\d[A-Z\d]?\s*\d[A-Z]{2}$""")

    /** Every country's English name. */
    private val COUNTRIES: Set<String> by lazy {
        java.util.Locale.getISOCountries().mapTo(HashSet()) { java.util.Locale("", it).getDisplayCountry(java.util.Locale.ENGLISH).lowercase() }
    }

    /** The city of [address] as [cityOf] reads it, plus a UK-style "London WC2H 7JY" segment (postcode cut off) and a trailing country name. */
    fun localityOf(address: String?): String? {
        val parts = address?.split(",")?.map { it.trim().replace(UK_POSTCODE, "") }?.filter { it.isNotEmpty() }.orEmpty()
        if (parts.size < 2) return null
        var idx = parts.size - 1
        while (idx > 0 && (isRegionToken(parts[idx]) || parts[idx].lowercase() in COUNTRIES)) idx--
        if (idx == 0) return parts[0].takeIf { parts.size == 2 && !isRegionToken(parts[0]) }
        return parts[idx].takeIf { it.isNotBlank() }
    }

    /** The name with the theater's locality, or null when that is [asked] already or there is no locality. */
    fun retryQuery(name: String, address: String?, asked: String): String? {
        val city = localityOf(address) ?: return null
        if (name.contains(city, ignoreCase = true)) return null
        return "$name $city".takeUnless { it.equals(asked, ignoreCase = true) }
    }

    /** The one query asked: [queryFor], with the theater's locality added where the address gives one. */
    fun searchQuery(name: String, address: String?): String = queryFor(name, address).let { retryQuery(name, address, it) ?: it }

    private val STOPWORDS = setOf("the", "cinema", "cinemas", "theater", "theaters", "theatre", "theatres", "and", "movie", "movies", "vip")

    /** True when the two names have a word in common, generic ones aside. */
    fun sharesWord(a: String, b: String): Boolean = tokens(a).any { it in tokens(b) }

    private fun tokens(s: String): Set<String> =
        s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it !in STOPWORDS }.toSet()

    /**
     * True when the panel's `data-theater-name` is this place (normalized token overlap):
     * a different theater's showtimes are worse than none. Short names (<= 2 tokens) need every
     * token present (so "AMC Metreon" never matches "AMC Empire 25") and a symmetric
     * majority too, so a brand-only place ("Cineplex") never matches a panel that adds a
     * locality ("Cineplex Yonge-Dundas"); longer names need a symmetric majority (so a panel
     * that only drops/adds a token still matches, but "AMC Metreon 16" never matches
     * "AMC Bay Street 16"). Generic words (cinema/cinemas/theatre/theater/movie/and/the/vip)
     * are dropped before comparing, so "Cineplex Cinemas Yonge-Dundas and VIP" matches
     * "Cineplex Cinemas Yonge-Dundas", but a shared brand alone is not enough when the
     * locality token differs ("Cineplex Yonge-Dundas" never matches "Cineplex Scarborough").
     */
    fun nameMatches(placeName: String, panelName: String?): Boolean {
        if (panelName.isNullOrBlank() || placeName.isBlank()) return false
        val place = tokens(placeName)
        if (place.isEmpty()) return false
        val panel = tokens(panelName)
        if (panel.isEmpty()) return false
        val overlap = place.intersect(panel).size
        if (place.size <= 2) return overlap == place.size && overlap * 2 > maxOf(place.size, panel.size)
        return overlap * 2 > maxOf(place.size, panel.size)
    }

}
