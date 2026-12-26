package app.vela.core.area

import app.vela.core.model.Place
import app.vela.core.safety.SafetyPlaceCountry
import java.io.File
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.security.MessageDigest
import java.util.Locale

/** One row of the About card's facts. */
data class VelaAreaFact(val kind: Kind, val value: String) {
    enum class Kind { CAPITAL, POPULATION, AREA, CURRENCY, LANGUAGES, CALLING_CODE }
}

/** One country of the bundled table (`countries.tsv`: iso, name, capital, capital lat, lng, currency, languages, calling code, km2, population). */
data class VelaCountry(
    val iso: String, val name: String, val capital: String, val capLat: Double?, val capLng: Double?,
    val currency: String, val languages: String, val calling: String, val areaKm2: Long, val population: Long?,
)

object VelaCountries {
    /** Countries larger than this have no single climate: their sheet shows no month table. */
    const val MAX_CLIMATE_AREA_KM2 = 2_000_000L

    /** The bundled table, read once. */
    val all: List<VelaCountry> by lazy {
        val tsv = try { VelaCountries::class.java.getResourceAsStream("/app/vela/core/data/countries.tsv")?.use { it.readBytes().toString(Charsets.UTF_8) } } catch (e: Exception) { null }
        parse(tsv.orEmpty())
    }

    /** Where a country's weather is read and the name of that place: its capital. Null when the table does not have it. */
    fun capitalOf(place: Place): Pair<app.vela.core.model.LatLng, String>? = find(all, place)?.let { c ->
        if (c.capLat != null && c.capLng != null) app.vela.core.model.LatLng(c.capLat, c.capLng) to c.capital else null
    }

    fun parse(tsv: String): List<VelaCountry> = tsv.lineSequence().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size < 10 || f[0].length != 2) return@mapNotNull null
        VelaCountry(f[0], f[1], f[2], f[3].toDoubleOrNull(), f[4].toDoubleOrNull(), f[5], f[6], f[7], f[8].toLongOrNull() ?: 0L, f[9].toLongOrNull())
    }.toList()

    /** The table row for a country sheet: by the name's ISO code (aliases and accents handled there), else the exact name. */
    fun find(all: List<VelaCountry>, place: Place): VelaCountry? {
        val iso = SafetyPlaceCountry.isoOf(place.name)
        return all.firstOrNull { it.iso.equals(iso, ignoreCase = true) } ?: all.firstOrNull { AreaNames.norm(it.name) == AreaNames.norm(place.name) }
    }

    fun populationText(n: Long): String = when {
        n >= 1_000_000_000L -> String.format(Locale.US, "%.2f billion", n / 1e9)
        n >= 100_000_000L -> String.format(Locale.US, "%.0f million", n / 1e6)
        n >= 1_000_000L -> String.format(Locale.US, "%.1f million", n / 1e6)
        else -> String.format(Locale.US, "%,d", n)
    }

    /** Capital, population, area, currency, languages and calling code, each only when the table has it. */
    fun facts(c: VelaCountry): List<VelaAreaFact> = listOfNotNull(
        c.capital.takeIf { it.isNotBlank() }?.let { VelaAreaFact(VelaAreaFact.Kind.CAPITAL, it) },
        c.population?.takeIf { it > 0 }?.let { VelaAreaFact(VelaAreaFact.Kind.POPULATION, populationText(it)) },
        c.areaKm2.takeIf { it > 0 }?.let { VelaAreaFact(VelaAreaFact.Kind.AREA, String.format(Locale.US, "%,d km² (%,d mi²)", it, Math.round(it / 2.589988))) },
        c.currency.takeIf { it.isNotBlank() }?.let { VelaAreaFact(VelaAreaFact.Kind.CURRENCY, it) },
        c.languages.takeIf { it.isNotBlank() }?.let { VelaAreaFact(VelaAreaFact.Kind.LANGUAGES, it) },
        c.calling.takeIf { it.isNotBlank() }?.let { VelaAreaFact(VelaAreaFact.Kind.CALLING_CODE, it) },
    )
}

/** What the sections have delivered so far for one open area sheet; each section fills in as its request answers. */
data class VelaAreaContent(
    val summary: VelaSummary? = null,
    val photos: List<String> = emptyList(),
    val climate: ClimateTable? = null,
    val population: Long? = null,
    val country: VelaCountry? = null,
    /** True once every request has answered or failed. */
    val done: Boolean = false,
) {
    val description: AreaDescription?
        get() = summary?.let { AreaDescription(it.text, "Wikipedia", it.pageUrl) }

    /** The facts rows: a country's from its table, a city's or region's population from Wikidata. */
    fun facts(): List<VelaAreaFact> =
        country?.let { VelaCountries.facts(it) } ?: listOfNotNull(population?.let { VelaAreaFact(VelaAreaFact.Kind.POPULATION, VelaCountries.populationText(it)) })

    /** [d] with the overview and the month table filled in where Google-side data left them empty; the table starts at [month]. */
    fun mergeInto(d: AreaSheetData, month: Int): AreaSheetData = d.copy(
        description = d.description ?: description,
        // Open-Meteo's table (the repository's own, which runs without Google) gets the same best and hardest months as ours.
        climate = d.climate?.let { c ->
            if (c.rows.size == 12 && c.peakMonths.isEmpty() && c.offMonths.isEmpty()) BestMonths.compute(c.rows).let { (best, hard) -> c.copy(peakMonths = best, offMonths = hard) } else c
        } ?: climate?.let { it.copy(rows = ClimateOrder.startingAt(it.rows, month)) },
    )
}

/**
 * Parsed answers kept on the device between sheet opens (a file per key under [dir], first line the save time). A section that failed is
 * never saved, so it is asked again next time; at most [maxEntries] files are kept, oldest dropped first.
 */
class VelaAreaCache(
    private val dir: File,
    private val ttlMs: Long = 14L * 24 * 3600 * 1000,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = 400,
) {
    private fun file(key: String) = File(dir, MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) })

    fun get(key: String): String? = runCatching {
        val f = file(key)
        if (!f.isFile) return null
        val text = f.readText()
        val at = text.substringBefore('\n').toLongOrNull() ?: return null
        if (now() - at > ttlMs) null else text.substringAfter('\n')
    }.getOrNull()

    fun put(key: String, payload: String) {
        runCatching {
            dir.mkdirs()
            val written = file(key)
            written.writeText("${now()}\n$payload")
            // The oldest go; the file just written never does (two saves in one millisecond have equal times).
            val all = dir.listFiles()?.filter { it.isFile && it != written } ?: return
            if (all.size + 1 > maxEntries) all.sortedBy { it.lastModified() }.take(all.size + 1 - maxEntries).forEach { it.delete() }
        }
    }

    /** The saved value for [key], else [fetch]ed, encoded and saved; null when the fetch failed. */
    suspend fun <T : Any> getOrFetch(key: String, decode: (String) -> T?, encode: (T) -> String, fetch: suspend () -> T?): T? {
        get(key)?.let { s -> decode(s)?.let { return it } }
        val v = fetch() ?: return null
        put(key, encode(v))
        return v
    }
}

/** The saved form of each section's answer in [VelaAreaCache] (the app module has no serialization of its own). */
object VelaAreaCodec {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    private val strings = ListSerializer(String.serializer())

    fun encodeSummary(s: VelaSummary): String = json.encodeToString(VelaSummary.serializer(), s)
    fun decodeSummary(t: String): VelaSummary? = runCatching { json.decodeFromString(VelaSummary.serializer(), t) }.getOrNull()
    fun encodeClimate(c: ClimateTable): String = json.encodeToString(ClimateTable.serializer(), c)
    fun decodeClimate(t: String): ClimateTable? = runCatching { json.decodeFromString(ClimateTable.serializer(), t) }.getOrNull()
    fun encodePhotos(l: List<String>): String = json.encodeToString(strings, l)
    fun decodePhotos(t: String): List<String>? = runCatching { json.decodeFromString(strings, t) }.getOrNull()
}
