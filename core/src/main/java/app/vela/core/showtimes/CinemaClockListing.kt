package app.vela.core.showtimes

import app.vela.core.model.LatLng
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * cinemaclock.com, for Canada: a page of theaters for a town, and one page a theater with its position, and
 * each film's runs by format with their days and times. The site also lists the United States; it is not asked
 * there, because its pages for some theaters give morning shows as evening ones.
 */
object CinemaClockListing : ShowtimesListing {
    private const val SITE = "https://www.cinemaclock.com"

    override val host = "cinemaclock.com"
    override val countries = setOf("CA")

    /** "ON M5V 3M6" or the bare code; the town is the part before it. */
    private val REGION = Regex("""^([A-Z]{2})(?:\s+[A-Z]\d[A-Z] ?\d[A-Z]\d)?$""")

    /** Open map data writes the postcode on its own, the province spelled out or left off: its first letter names it. */
    private val POSTCODE = Regex("""^([A-Z])\d[A-Z] ?\d[A-Z]\d$""")
    private val PROVINCES = mapOf(
        'A' to "NL", 'B' to "NS", 'C' to "PE", 'E' to "NB", 'G' to "QC", 'H' to "QC", 'J' to "QC", 'K' to "ON", 'L' to "ON",
        'M' to "ON", 'N' to "ON", 'P' to "ON", 'R' to "MB", 'S' to "SK", 'T' to "AB", 'V' to "BC", 'X' to "NT", 'Y' to "YT",
    )
    private val NO_JOINED = Regex("(?!)")
    private val CARD = Regex(
        """<a href="(/movie-theaters/[^"]+)" class="cinemaname"><h3>(.*?)</h3>\s*<em class="address">(.*?)</em>""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val CHAIN = Regex("""<s class="chain">(.*?)</s>""")
    private val POSITION = Regex(""""latitude":\s*"(-?[\d.]+)",\s*"longitude":\s*"(-?[\d.]+)"""")
    private val FILM = Regex("""<h3 class='movietitle[^']*'[^>]*>\s*<a [^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)

    /** One film in one format; the attribute is its first day, with the year. */
    private val RUN = Regex("""<div data-earliest-date="(\d{8})"""")
    private val FORMAT = Regex("""<p class="timesalso">(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
    private val DAY = Regex("""<span class="timesdate">([A-Z][a-z]{2}) (\d{1,2})</span></u>\s*<i>(.*?)</i>""", RegexOption.DOT_MATCHES_ALL)

    /** `data-time` is the 24-hour clock ("1640"); the id, when there is one, names the ticket link. */
    private val TIME = Regex("""<span class="(?:no)?tix[^"]*" data-time="(\d{1,4})"(?: id="(tix\w+)")?""")
    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** An age rule the site writes after a name or a format ("19+ only", "reserved for ages 19+"). */
    private val AGES = Regex("""\s*(?:reserved for ages )?\b\d\d\+(?: only)?""")

    /** Words about the seats and the projector that are no format of the film. */
    private val PLAIN = Regex(
        """Standard auditorium|Reserved Seating|Recliner Seating|Premiere Seat|Laser Projection|Infinity Vision|""" +
            """On-screen|Motion Seats|270 degrees|(?<=VIP) cinema|\bVersion\b|\bScreen\b""",
        RegexOption.IGNORE_CASE,
    )
    private val GAPS = Regex("""\s+""")

    override fun town(address: String): Town? {
        val parts = address.split(',').map { it.trim() }
        val at = parts.indexOfLast { REGION.matches(it) }
        if (at >= 1) return Town(parts[at - 1], REGION.find(parts[at])!!.groupValues[1])
        val province = parts.firstNotNullOfOrNull { POSTCODE.find(it) }?.let { PROVINCES[it.groupValues[1][0]] } ?: return null
        return ListingText.town(address, NO_JOINED, POSTCODE)?.let { Town(it, province) }
    }

    override fun townPage(town: Town) = "$SITE/${ListingText.slug(town.name)}-${town.region.lowercase()}/movie-theaters"

    override fun theaters(html: String, pageUrl: String): List<ListedTheater> = CARD.findAll(html).mapNotNull { m ->
        val (path, head, address) = m.destructured
        if ("CLOSED" in head) return@mapNotNull null
        val chain = CHAIN.find(head)?.let { ListingText.of(it.groupValues[1]) }.orEmpty()
        ListedTheater(ListingText.of(head.replace(CHAIN, "")).replace(AGES, ""), SITE + path, ListingText.of(address), chain)
    }.distinctBy { it.url }.toList()

    override fun position(html: String): LatLng? = POSITION.find(html)?.let {
        val lat = it.groupValues[1].toDoubleOrNull() ?: return null
        LatLng(lat, it.groupValues[2].toDoubleOrNull() ?: return null)
    }

    override fun shows(html: String, theater: ListedTheater, today: LocalDate): List<SiteShow> {
        val films = FILM.findAll(html).map { it.range.first to ListingText.of(it.groupValues[1]) }.toList()
        val runs = RUN.findAll(html).toList()
        return runs.flatMapIndexed { i, run ->
            val from = run.range.first
            val title = films.lastOrNull { it.first < from }?.second ?: return@flatMapIndexed emptyList()
            val first = runCatching { LocalDate.parse(run.groupValues[1], DateTimeFormatter.BASIC_ISO_DATE) }.getOrNull() ?: today
            val to = minOf(runs.getOrNull(i + 1)?.range?.first ?: html.length, films.firstOrNull { it.first > from }?.first ?: html.length)
            val part = html.substring(from, to)
            val format = FORMAT.find(part)?.let { label(it.groupValues[1]) }.orEmpty()
            DAY.findAll(part).flatMap { d ->
                val date = ListingText.dated(d.groupValues[2].toInt(), MONTHS.indexOf(d.groupValues[1]) + 1, first)
                TIME.findAll(d.groupValues[3]).mapNotNull { t ->
                    val clock = t.groupValues[1].toInt()
                    val start = date?.let { ListingText.start(it, clock / 100, clock % 100) } ?: return@mapNotNull null
                    val ticket = t.groupValues[2].takeIf { it.isNotEmpty() }?.let { "$SITE/buy-tickets/$it" }
                    SiteShow(title, start, ticket ?: theater.url, format)
                }
            }.toList()
        }
    }

    /** "IMAX Screen" is IMAX, a standard auditorium with recliners has no label. */
    private fun label(raw: String): String = ListingText.of(raw).split('•')
        .map { it.replace(AGES, "").replace(PLAIN, " ").replace("Dolby Atmos", "Atmos").replace(GAPS, " ").trim().removePrefix("with ") }
        .filter { it.isNotEmpty() }.joinToString(" ")
}
