package app.vela.core.feed

import app.vela.core.data.FuelGb
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import java.util.Locale

/**
 * Fuel prices in Portugal (SPEC 5.8). The Direcção-Geral de Energia e Geologia publishes what every station
 * reports, for anybody's use on three conditions: it is named, the time of the last report is shown,
 * and the numbers are passed on as they are. So a station's text is its own two prices, and
 * [Place.fuelSource] makes the sheet show the source and the exact time.
 */
class FuelPt(private val feeds: OpenFeeds) {
    class Station(val name: String, val brand: String, val at: LatLng, val petrol: Double?, val diesel: Double?, val updatedS: Long)

    /** One list for the whole country, kept for [KEEP_MS]. */
    suspend fun stations(): List<Station>? = feeds.read(Feed.DGEG, URL, KEEP_MS) { e ->
        e.rows("resultado").groupBy { it.text("Id") }.values.mapNotNull { rows ->
            val at = LatLng(rows[0].number("Latitude") ?: return@mapNotNull null, rows[0].number("Longitude") ?: return@mapNotNull null)
            fun price(fuel: String): Double? = rows.firstOrNull { it.text("Combustivel") == fuel }?.text("Preco")
                ?.let { PRICE.find(it)?.value?.replace(',', '.')?.toDoubleOrNull() }?.takeIf { it in 0.8..3.5 }
            val time = rows.mapNotNull { timeOf(it.text("DataAtualizacao"), "Europe/Lisbon") }.maxOrNull() ?: return@mapNotNull null
            Station(rows[0].text("Nome").orEmpty(), rows[0].text("Marca").orEmpty(), at, price(PETROL), price(DIESEL), time / 1000)
        }.ifEmpty { null }
    }

    companion object {
        private const val URL = "https://precoscombustiveis.dgeg.gov.pt/api/PrecoComb/PesquisarPostos?idsTiposComb=3201,2101&idMarca=&idTipoPosto=&idDistrito=&idsMunicipios=&qtdPorPagina=20000&pagina=1"
        private const val KEEP_MS = 24 * 3_600_000L
        private const val PETROL = "Gasolina simples 95"
        private const val DIESEL = "Gas\u00f3leo simples"
        private val PRICE = Regex("""\d+[.,]\d+""")
        const val SOURCE = "DGEG"

        /** A station reports only when a price changes; one older than this is not shown. */
        private const val MAX_AGE_S = 21L * 86_400L

        /** In Portugal: the place's own country when it has one, else the mainland's box, whose Spanish
         *  part has no station in the list. */
        fun wants(p: Place, byCategory: (Place) -> Boolean): Boolean =
            p.fuelPrice == null && FuelGb.isGasStation(p, byCategory) &&
                (p.countryCode?.equals("PT", ignoreCase = true) ?: (p.location.lat in 36.9..42.2 && p.location.lng in -9.6..-6.1))

        /** The station at [p]: the nearest within 75 m, or one whose brand is in the place's name and
         *  that is no more than 25 m farther. */
        fun pick(p: Place, all: List<Station>): Station? {
            val near = all.map { it to it.at.distanceTo(p.location) }.filter { it.second <= FuelGb.MATCH_M }.sortedBy { it.second }
            val (first, d0) = near.firstOrNull() ?: return null
            if (FuelGb.brandAgrees(first.brand, p.name)) return first
            return near.firstOrNull { (s, d) -> d - d0 <= FuelGb.BRAND_SLACK_M && FuelGb.brandAgrees(s.brand, p.name) }?.first ?: first
        }

        /** "1.889 \u20ac/95 \u00b7 1.989 \u20ac/Gas\u00f3leo"; the map's bubble shows what stands before the slash. */
        fun label(s: Station, nowS: Long): String? {
            if (nowS - s.updatedS > MAX_AGE_S) return null
            fun euro(v: Double) = String.format(Locale.US, "\u20ac%.3f", v)
            return listOfNotNull(s.petrol?.let { euro(it) + "/95" }, s.diesel?.let { euro(it) + "/Gas\u00f3leo" }).joinToString(" \u00b7 ").ifEmpty { null }
        }

        /** [places] with the prices filled in; the same list when there is nothing to fill. */
        fun fill(places: List<Place>, all: List<Station>, nowS: Long, byCategory: (Place) -> Boolean): List<Place> {
            val out = places.map { p ->
                val s = if (wants(p, byCategory)) pick(p, all) else null
                s?.let { label(it, nowS) }?.let { p.copy(fuelPrice = it, fuelPriceAt = s.updatedS, fuelSource = SOURCE) } ?: p
            }
            return if (out.indices.all { out[it] === places[it] }) places else out
        }
    }
}
