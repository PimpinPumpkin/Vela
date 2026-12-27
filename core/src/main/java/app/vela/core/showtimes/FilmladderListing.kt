package app.vela.core.showtimes

import app.vela.core.model.LatLng
import java.time.LocalDate

/**
 * filmladder.nl, for the Netherlands: a town's page of cinemas, and one page a cinema with its position
 * and every screening's start written out with its offset.
 */
object FilmladderListing : ShowtimesListing {
    private const val SITE = "https://www.filmladder.nl"

    override val host = "filmladder.nl"
    override val countries = setOf("NL")

    private val POSTCODE_TOWN = Regex("""^\d{4}\s?[A-Z]{2}\s+(.+)$""")
    private val POSTCODE = Regex("""^\d{4}\s?[A-Z]{2}$""")

    /** Towns the site files under their everyday name, and The Hague as open map data writes it in English. */
    private val SLUGS = mapOf("s-hertogenbosch" to "den-bosch", "s-gravenhage" to "den-haag", "the-hague" to "den-haag")
    private val LINK = Regex("""<a title="Scroll naar ([^"]*)" href="#([a-z0-9-]+)">""")
    private val POSITION = Regex("""setView\(\[\s*(-?[\d.]+),\s*(-?[\d.]+)\]""")
    private val FILM = Regex(
        """<h4>\s*<a class="movie-link[^"]*" title="([^"]*)"[^>]*>(.*?)</a>""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val SUP = Regex("""<sup[^>]*>(.*?)</sup>""")
    private val TIME = Regex("""itemprop="startDate" content="([^"]+)">\s*(?:<a\b[^>]*?\shref="([^"]*)")?""")

    override fun town(address: String): Town? = ListingText.town(address, POSTCODE_TOWN, POSTCODE)?.let { Town(it) }

    override fun townPage(town: Town): String {
        val slug = ListingText.slug(town.name)
        return "$SITE/${SLUGS[slug] ?: slug}/bioscopen"
    }

    override fun theaters(html: String, pageUrl: String): List<ListedTheater> = LINK.findAll(html)
        .map { ListedTheater(ListingText.of(it.groupValues[1]), "$SITE/bioscoop/${it.groupValues[2]}") }
        .distinctBy { it.url }.toList()

    override fun position(html: String): LatLng? = POSITION.find(html)?.let {
        val lat = it.groupValues[1].toDoubleOrNull() ?: return null
        LatLng(lat, it.groupValues[2].toDoubleOrNull() ?: return null)
    }

    override fun shows(html: String, theater: ListedTheater, today: LocalDate): List<SiteShow> {
        val films = FILM.findAll(html).toList()
        return films.flatMapIndexed { i, film ->
            val title = SchemaShowtimes.unescape(film.groupValues[1]).trim()
            val format = SUP.find(film.groupValues[2])?.let { ListingText.of(it.groupValues[1]) }.orEmpty()
            val end = films.getOrNull(i + 1)?.range?.first ?: html.length
            TIME.findAll(html.substring(film.range.last, end)).map { t ->
                val ticket = t.groupValues[2].takeIf { it.startsWith("https://") }
                SiteShow(title, t.groupValues[1], ticket ?: theater.url, format.takeUnless { it == "2D" }.orEmpty())
            }.toList()
        }
    }
}
