package app.vela.core.weather

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo

/**
 * Pure policy for the beach water-temperature row on the place sheet: which places get a reading, when a cached reading is fresh,
 * when the answering sea cell is too far inland to trust, and how the numbers
 * read in the reader's units. No Android types, so :core unit tests cover it.
 */
object SeaPolicy {

    /** A cached reading stays live this long (the sea model moves slowly). */
    const val TTL_MS = 60 * 60 * 1000L

    /** A sea cell further than this from the place is an inland match: dropped. */
    const val MAX_CELL_M = 25_000.0

    /** Exact forecast URL fetched for [lat]/[lng] (rounded to 2 decimals): current temperature + wave/swell split, hourly temperature
     *  and today's modeled min/max, in the cell's own timezone. */
    fun marineUrl(lat: Double, lng: Double): String {
        val la = kotlin.math.round(lat * 100) / 100.0
        val lo = kotlin.math.round(lng * 100) / 100.0
        val ll = String.format(java.util.Locale.US, "latitude=%.2f&longitude=%.2f", la, lo)
        return "https://marine-api.open-meteo.com/v1/marine?" + ll +
            "&current=sea_surface_temperature,wave_height,wave_period,wave_direction,swell_wave_height,swell_wave_period" +
            "&hourly=sea_surface_temperature" +
            "&daily=sea_surface_temperature_max,sea_surface_temperature_min&timezone=auto"
    }

    /** How a category earns the row. */
    enum class Kind {
        /** No row. */
        NONE,
        /** On water by nature (beach, bathing place, marina, ferry terminal, lake...): sea source, then the lake chain. */
        WATER,
        /** A bath or pool that may or may not sit on a shore: only a lake model cell within [SHORE_MAX_M] counts. */
        SHORE,
    }

    /** A lake-model cell further than this from a pool or public bath says "not on the shore". */
    const val SHORE_MAX_M = 300.0

    /**
     * Whether the place gets a water row, from Google's English category text
     * alone (never the name: a restaurant named "Beach House" has category
     * "Restaurant"). [Kind.WATER]: beach words ("Beach", "Lido", "Strand",
     * "Plage", "Seebad", "Bathing area", "Swimming area", "Surf spot", "Dive
     * site") and places on water by nature ("Marina", "Harbor", "Pier", "Ferry
     * terminal", "Boat ramp", "Lake", "Fjord", "Bay", "Waterfront park").
     * [Kind.SHORE]: "Public bath", "Swimming pool", "Bathhouse", which count
     * only next to a modeled lake. Businesses ("Beach resort", "Hotel", "Bar",
     * "Surf school", "Yacht club", "Boat rental") and indoor pools never match.
     */
    fun kind(category: String?): Kind {
        val c = category?.trim()?.takeIf { it.isNotEmpty() } ?: return Kind.NONE
        if (REJECT.containsMatchIn(c)) return Kind.NONE
        return when {
            ACCEPT.containsMatchIn(c) || ON_WATER.containsMatchIn(c) -> Kind.WATER
            SHORE_ONLY.containsMatchIn(c) -> Kind.SHORE
            else -> Kind.NONE
        }
    }

    /**
     * A place with no waterside type of its own (no category, "Wellness center", a search hit with no category) whose NAME carries a
     * beach or shore word in a recognized form. It only gets the row once the map's own water data puts it within [NAME_SHORE_M] of a
     * coast or lake shore (ShoreProbe); a business word in the name or category vetoes ("Beach Road Hotel").
     */
    fun nameCandidate(place: Place): Boolean =
        kind(place) == Kind.NONE && SHORE_NAME.containsMatchIn(place.name) &&
            !REJECT.containsMatchIn(place.name) && !REJECT.containsMatchIn(place.category.orEmpty())

    /** How close to the shore a name-only beach must lie. */
    const val NAME_SHORE_M = 250.0

    /** True for [Kind.WATER] only; a [Kind.SHORE] pool or bath needs the shore test first (use [kind]). */
    fun appliesTo(category: String?): Boolean = kind(category) == Kind.WATER

    /** Same, from the place's own category. */
    fun appliesTo(place: Place): Boolean = appliesTo(place.category)

    /** The place's kind, by its category. */
    fun kind(place: Place): Kind = kind(place.category)

    /** Whether the answering sea cell is close enough to trust for the place:
     *  further than 25 km means an inland place that happened to match. */
    fun cellNear(placeLat: Double, placeLng: Double, cellLat: Double, cellLng: Double): Boolean =
        LatLng(placeLat, placeLng).distanceTo(LatLng(cellLat, cellLng)) <= MAX_CELL_M

    /** Cache slot for the place: its coordinates on a 0.05-degree grid.
     *  Explicit floor-based bucketing (not round(): negative halves differ by platform). */
    fun cacheKey(lat: Double, lng: Double): String {
        fun r(v: Double) = kotlin.math.floor(v / 0.05 + 0.5) * 0.05
        return String.format(java.util.Locale.US, "%.2f,%.2f", r(lat), r(lng))
    }

    /** A cached reading from [fetchedAtMs] is still shown at [nowMs]. */
    fun cacheFresh(nowMs: Long, fetchedAtMs: Long): Boolean =
        fetchedAtMs > 0L && nowMs - fetchedAtMs < TTL_MS

    /** Water temperature in the reader's unit ("17°"). */
    fun waterLabel(waterC: Double, useF: Boolean): String =
        "${SeaRowText.degrees(waterC, useF)}°"

    /** Wave height in the reader's unit ("0.6 m", or feet where the app shows imperial). */
    fun waveLabel(waveM: Double, imperial: Boolean): String =
        if (imperial) String.format(java.util.Locale.US, "%.1f ft", waveM * 3.28084)
        else String.format(java.util.Locale.US, "%.1f m", waveM)

    /** Whole km from the place to its answering sea cell, for the source line. */
    fun offshoreKm(placeLat: Double, placeLng: Double, cellLat: Double, cellLng: Double): Int =
        kotlin.math.round(LatLng(placeLat, placeLng).distanceTo(LatLng(cellLat, cellLng)) / 1000.0)
            .toInt().coerceAtLeast(1)

    /** Business words that veto an otherwise beachy category. */
    private val REJECT = Regex(
        """hotel|resort|motel|hostel|lodg|restaurant|dining|\bbar\b|\bpub\b|cafe|café|coffee|shop|store|rental|school|campground|caravan|\brv\b|club|court|volleyball|service|cleaning|pavill?ion|indoor|repair|supply|tour|cruise|apartment|real estate""",
        RegexOption.IGNORE_CASE,
    )

    /** Swim/surf spot words (both spellings where they exist). Bare "nudist"/"naturist"
     *  alone is a business/venue too often ("Nudist club"), so only the beach forms match. */
    private val ACCEPT = Regex(
        """beach|lido\b|bathing|surf(?:ing)? spot|swim(?:ming)? (?:area|hole)|dive site|diving spot|\bstrand\b|\bplage\b|seebad|badestrand""",
        RegexOption.IGNORE_CASE,
    )

    private val SHORE_NAME = Regex(
        """beach|\bpraia\b|\bplaya\b|spiaggia|\bplage\b|\bstrand\b|\blido\b|seebad|badestrand|\bshore\b|lakeside|waterfront|\bcove\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Places that are on water by nature, so no shore test is needed. */
    private val ON_WATER = Regex(
        """\bmarina\b|\bharbou?r\b|\bpier\b|ferry terminal|boat (?:ramp|launch)|\blake\b|\bfjord\b|\bbay\b|waterfront""",
        RegexOption.IGNORE_CASE,
    )

    /** Baths and pools that sit on a shore only sometimes. */
    private val SHORE_ONLY = Regex("""public bath|outdoor bath|open[- ]air bath|bath ?house|swimming pool""", RegexOption.IGNORE_CASE)
}
