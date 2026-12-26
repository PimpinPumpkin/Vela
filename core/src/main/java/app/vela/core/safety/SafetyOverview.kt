package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlin.math.cos

/** Which bundled level the zoomed-out safety layer draws: countries (a labeled dot each) or cities and municipalities (tinted areas). */
enum class OverviewTier { COUNTRY, CITY }

/**
 * One drawn thing of the overview: a country dot, a bundled city circle or an outlined municipality. [label] is the
 * classifier's label for the whole place; [byCategory] holds the label of each kind the source publishes, so a chip
 * filter shows only what has that kind and colors it by that kind.
 */
class OverviewItem(
    val name: String,
    val lat: Double,
    val lng: Double,
    val radiusKm: Double,
    val rings: List<DoubleArray>,
    val label: CrimeLabel,
    val byCategory: Map<SafetyCategory, CrimeLabel>,
    val year: String,
    val dot: Boolean = false,
    /** A close-view fallback figure (the US agency table): drawn lighter than the overview tints so streets and labels keep their contrast. */
    val local: Boolean = false,
    /** A table of one part of crime (thefts only, homicides only): it has no overall level, so it draws under the chip of its kind and never under All. */
    val gradeless: Boolean = false,
    /** A district of [DistrictOverview]: the legend says "by area". */
    val district: Boolean = false,
) {
    /** The drawn outline: the municipality's own rings, else a 24-gon of [radiusKm] around the center (flat lat/lng pairs). */
    fun polygons(): List<DoubleArray> {
        if (rings.isNotEmpty()) return rings
        if (dot) return emptyList()
        val k = cos(Math.toRadians(lat)).coerceAtLeast(0.2)
        val out = DoubleArray(50)
        for (i in 0..24) {
            val a = Math.PI * 2 * (i % 24) / 24
            out[2 * i] = lat + radiusKm / 111.32 * kotlin.math.sin(a)
            out[2 * i + 1] = lng + radiusKm / (111.32 * k) * cos(a)
        }
        return listOf(out)
    }
}

/**
 * The zoomed-out safety layer's data, all bundled (no request): at a country view one dot per country colored by the
 * classifier's country factor (the UNODC homicide rate, the one kind defined alike everywhere), at a regional view the
 * 450 bundled city rows (classifier B against the country's same-source rates) and the 645 municipalities of Sao Paulo
 * state (SSP-SP, the same classifier). Each level uses the label the place sheet shows for it, so the map and the sheet
 * never disagree. The close view (neighborhoods and points) stays with the repository.
 */
object SafetyOverview {
    /** Below this zoom the view is a country view (a 200 km scale bar is about zoom 6). */
    const val COUNTRY_BELOW = 4.5
    const val MAX_ITEMS = 800

    /** Points a country outline is thinned to: a regional view draws a country in full detail, a world view in a rough one. */
    const val BACKDROP_POINTS = 1500
    const val COUNTRY_POINTS = 120

    /** A city circle's radius by its residents: 5 km at 100,000, 10 km at a million, 27 km at 12 million, so dense places stand out among large rural municipalities. */
    fun cityRadiusKm(residents: Long): Double = 3.0 + 2.2 * kotlin.math.sqrt(residents.coerceAtLeast(0L) / 100_000.0)

    /**
     * The country figures under the view: every land in the box tinted by its country's label (the same classifier line the
     * country dots use), so an area with no local figures reads as "country figures only", never as unshaded. Empty over open sea.
     * [maxPoints] thins each outline: a regional view draws it in detail, a world view roughly.
     */
    fun backdrop(south: Double, west: Double, north: Double, east: Double, maxPoints: Int = BACKDROP_POINTS): List<OverviewItem> {
        val table = SafetyWorld.countries()
        val out = ArrayList<OverviewItem>()
        for ((iso, rings) in SafetyCountryOutlines.landInView(south, west, north, east, maxPoints)) {
            val w = table[iso]
            val cls = SafetyClassifier.country(iso, w?.name ?: iso, w?.year) ?: continue
            val c = centers[iso]
            out += OverviewItem(cls.areaName, c?.get(0) ?: rings[0][0], c?.get(1) ?: rings[0][1], 0.0, rings, cls.label, mapOf(SafetyCategory.VIOLENCE to cls.label), cls.monthsLabel)
        }
        return out
    }

    fun tierFor(zoom: Double, detailFrom: Double): OverviewTier? = when {
        zoom >= detailFrom -> null
        zoom < COUNTRY_BELOW -> OverviewTier.COUNTRY
        else -> OverviewTier.CITY
    }

    private val centers: Map<String, DoubleArray> by lazy {
        val body = try {
            SafetyOverview::class.java.getResourceAsStream("/app/vela/core/safety/country_centers.json")?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        } catch (e: Exception) { "" }
        val root = try { SAFETY_JSON.parseToJsonElement(body) as? JsonObject } catch (e: Exception) { null }
        root?.mapNotNull { (iso, v) -> (v as? JsonArray)?.mapNotNull { it.dbl() }?.takeIf { it.size == 2 }?.let { iso to it.toDoubleArray() } }?.toMap() ?: emptyMap()
    }

    /** The items inside the view box (a box that crosses the antimeridian has west greater than east). [districts] adds the areas of [DistrictOverview] under the city circles. */
    fun items(tier: OverviewTier, south: Double, west: Double, north: Double, east: Double, districts: Boolean = false): List<OverviewItem> {
        fun inView(lat: Double, lng: Double) = lat in south..north && SafetyRepository.lngInBox(lng, west, east)
        val out = ArrayList<OverviewItem>()
        val areas = if (districts && tier == OverviewTier.CITY) DistrictOverview.items(south, west, north, east) else emptyList()
        when (tier) {
            OverviewTier.COUNTRY -> {
                val table = SafetyWorld.countries()
                for ((iso, c) in centers) {
                    if (!inView(c[0], c[1])) continue
                    val w = table[iso]
                    val cls = SafetyClassifier.country(iso, w?.name ?: iso, w?.year) ?: continue
                    out += OverviewItem(cls.areaName, c[0], c[1], 0.0, emptyList(), cls.label, mapOf(SafetyCategory.VIOLENCE to cls.label), cls.monthsLabel, dot = true)
                }
            }
            OverviewTier.CITY -> {
                val peer = SaoPauloData.peer()
                for (m in SaoPauloData.table.munis) {
                    if (m.north < south || m.south > north) continue
                    if (if (west <= east) m.east < west || m.west > east else !SafetyRepository.lngInBox(m.lng, west, east)) continue
                    val cls = SafetyClassifier.city(SaoPauloData.row(m), peer) ?: continue
                    out += item(cls, m.lat, m.lng, 0.0, m.rings, SaoPauloData.table.year.toString())
                }
                for (row in SafetyWorld.cities) {
                    if (row.borough || !inView(row.lat, row.lng)) continue
                    // A bundled city is a circle sized by its residents, drawn over any municipality outline: a dense city stands out from a large rural municipality.
                    // A city inside Sao Paulo state reads the municipality's own figures, so the circle and the outline under it agree.
                    val muni = if (row.iso2 == "BR") SaoPauloData.muniAt(row.lat, row.lng) else null
                    val cls = (if (muni != null) SafetyClassifier.city(SaoPauloData.row(muni), peer)
                    else (if (districts) DistrictOverview.cityClass(row.iso2, row.name, row.lat, row.lng) else null) ?: SafetyClassifier.city(row, SafetyWorld.peers[row.iso2])) ?: continue
                    val pop = muni?.residents?.toLong() ?: row.population
                    val radius = if (pop > 0) cityRadiusKm(pop) else row.radiusKm.coerceIn(3.0, 25.0)
                    out += item(cls, row.lat, row.lng, radius, emptyList(), row.year?.toString() ?: "")
                }
            }
        }
        // The districts come first (they lie under the circles) and carry their own cap: cutting them by level would leave only the high ones on the map.
        return areas + if (out.size > MAX_ITEMS) out.sortedByDescending { it.label.ordinal }.take(MAX_ITEMS) else out
    }

    private fun item(cls: CrimeClassification, lat: Double, lng: Double, radiusKm: Double, rings: List<DoubleArray>, year: String): OverviewItem {
        val by = HashMap<SafetyCategory, CrimeLabel>()
        for (f in cls.categories) {
            val cat = SafetyClassifier.kind(f.key)?.category ?: continue
            if (f.included) by[cat] = f.label
        }
        return OverviewItem(cls.areaName, lat, lng, radiusKm, rings, cls.label, by, year)
    }

    /** The categories at least one item publishes (a chip with none of them is shown disabled). */
    fun categoriesIn(items: List<OverviewItem>): Set<SafetyCategory> = items.flatMapTo(HashSet()) { it.byCategory.keys }

    /** The label an item shows under a chip: the whole-place label for All, else the highest label among the chip's kinds; null = it has none of them (hidden). */
    fun labelUnder(item: OverviewItem, cats: Set<SafetyCategory>?): CrimeLabel? =
        if (cats == null) item.label.takeIf { !item.gradeless } else cats.mapNotNull { item.byCategory[it] }.maxByOrNull { it.ordinal }

    /** The country holding the view center as one dot at the center: the last level before the pill, so a regional view with no bundled city still shows the country figure. */
    fun centerCountryItem(south: Double, west: Double, north: Double, east: Double): OverviewItem? {
        val lat = (south + north) / 2
        val lng = SafetyRepository.centerLng(west, east)
        val iso = SafetyWorld.countryIsoAt(LatLng(lat, lng)) ?: return null
        val w = SafetyWorld.countries()[iso]
        val cls = SafetyClassifier.country(iso, w?.name ?: iso, w?.year) ?: return null
        return OverviewItem(cls.areaName, lat, lng, 0.0, emptyList(), cls.label, mapOf(SafetyCategory.VIOLENCE to cls.label), cls.monthsLabel, dot = true)
    }

    /** The country the view center is in, for the "country figures" pill when a close view has no finer source. */
    fun countryNameAt(p: LatLng): String? = SafetyWorld.countryIsoAt(p)?.let { SafetyWorld.countries()[it]?.name }
}
