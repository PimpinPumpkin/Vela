package app.vela.core.showtimes

import java.net.URLEncoder
import java.time.LocalDate

/**
 * allekinos.de, for Germany: one page a town, a grid of films by day with every cinema's name, street
 * and times. The one page is the list of theaters and each theater's program.
 */
object AlleKinosListing : ShowtimesListing {
    override val host = "allekinos.de"
    override val countries = setOf("DE")

    private val POSTCODE_TOWN = Regex("""^\d{5}\s+(.+)$""")
    private val POSTCODE = Regex("""^\d{5}$""")
    private const val CINEMA_START = """<div class="c""""
    private val CINEMA = Regex(
        """<div class="c"[^>]*><a data-k="kino" data-v="([^"]*)"[^>]*>[^<]*</a><div>(.*?)</div>""",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** A column head, "So. 27. Dez.". */
    private val DAY = Regex("""<div class="day">\s*\p{L}+\.?,?\s*(\d{1,2})\.\s*(\p{L}+)\.?\s*</div>""")
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "mai", "jun", "jul", "aug", "sep", "okt", "nov", "dez")
    private val TITLE = Regex("""<h2><a [^>]*>(.*?)</a>(.*?)</h2>""", RegexOption.DOT_MATCHES_ALL)

    /** The version, picture and sound marks behind a title ("OV", "3D", "DolbyAtmos"). */
    private val MARK = Regex("""<a data-k="(?:version|bild|ton)"[^>]*>(.*?)</a>""")
    private val CELL = Regex("""<p>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
    private val TIME = Regex("""<(?:a|span)\b(?:[^>]*?\shref="([^"]*)")?[^>]*>\s*(\d{1,2}):(\d\d)""")

    /** Open map data names these towns in English for an English phone; the site knows its own names. */
    private val GERMAN = mapOf("Cologne" to "Köln", "Munich" to "München", "Nuremberg" to "Nürnberg", "Hanover" to "Hannover", "Brunswick" to "Braunschweig")

    override fun town(address: String): Town? = ListingText.town(address, POSTCODE_TOWN, POSTCODE)?.let { Town(GERMAN[it] ?: it) }

    override fun townPage(town: Town) = "https://allekinos.de/programm?stadt=" + URLEncoder.encode(town.name, "UTF-8")

    override fun theaters(html: String, pageUrl: String): List<ListedTheater> =
        CINEMA.findAll(html).map { cinema(it, pageUrl) }.distinct().toList()

    private fun cinema(m: MatchResult, pageUrl: String) =
        ListedTheater(ListingText.of(m.groupValues[1]), pageUrl, ListingText.of(m.groupValues[2]).substringBefore('•').trim())

    override fun shows(html: String, theater: ListedTheater, today: LocalDate): List<SiteShow> {
        val days = DAY.findAll(html).map { d ->
            val month = MONTHS.indexOf(ListingMatch.words(d.groupValues[2]).firstOrNull()?.take(3)) + 1
            ListingText.dated(d.groupValues[1].toInt(), month, today)
        }.toList()
        return html.split("""<div class="mp">""").drop(1).flatMap { film ->
            val head = TITLE.find(film) ?: return@flatMap emptyList()
            val title = ListingText.of(head.groupValues[1])
            // "DolbyAtmos" is one word too wide for the format column.
            val format = MARK.findAll(head.groupValues[2]).joinToString(" ") { ListingText.of(it.groupValues[1]).replace("DolbyAtmos", "Atmos") }
            CINEMA.findAll(film).filter { cinema(it, theater.url) == theater }.flatMap { m ->
                val end = film.indexOf(CINEMA_START, m.range.last).takeIf { it >= 0 } ?: film.length
                // One cell a day, in the order of the column heads.
                CELL.findAll(film.substring(m.range.last, end)).take(days.size).flatMapIndexed { i, cell ->
                    TIME.findAll(cell.groupValues[1]).mapNotNull { t ->
                        val start = days[i]?.let { ListingText.start(it, t.groupValues[2].toInt(), t.groupValues[3].toInt()) }
                            ?: return@mapNotNull null
                        val ticket = SchemaShowtimes.unescape(t.groupValues[1]).takeIf { it.startsWith("https://") }
                        SiteShow(title, start, ticket ?: theater.url, format)
                    }
                }
            }.toList()
        }
    }
}
