package app.vela.core.data.transit

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo

/**
 * Which Google listing is the same stop as an open-feed (Transitous) stop icon.
 *
 * An icon-tapped stop carries an open-feed id, a name and coordinates but no
 * Google listing, so the board enrichment (which needs a Google feature id for
 * the `?cid=` page) cannot run. The fix is one lookup through the existing
 * search path for the stop's name at its coordinates, and this is the rule
 * that accepts the answer: a transit stop/station kind within [ACCEPT_RADIUS_M]
 * whose name overlaps the stop's name. A wrong stop's board is worse than
 * none, so all three must hold. Pure; unit-tested.
 */
object StopBoardResolve {

    /** The resolve lookup asks the existing search path over this window around
     *  the stop. (The search path floors spans at 1 km; the 80 m accept gate
     *  below is the real correctness bound.) */
    const val SEARCH_SPAN_M = 150.0

    /** A resolved listing farther than this from the stop is never accepted. */
    const val ACCEPT_RADIUS_M = 80.0

    /** A resolved open-feed-stop-id -> Google-feature-id entry lives this long
     *  on disk (listings are stable; 30 days bounds staleness). */
    const val REF_TTL_MS = 30L * 24L * 3600L * 1000L

    /** Bound for the on-disk ref file (one entry per visited stop). */
    const val REF_MAX_ENTRIES = 256

    /** The board's zone id: the first non-blank Transitous wire `tz` (every stop
     *  time carries the stop's IANA zone). The caller learns it into
     *  [PlaceZones][app.vela.core.util.PlaceZones] so the struck scheduled time
     *  renders in the stop's clock even when no Google listing was ever seen. */
    fun boardZoneId(times: List<Transitous.StopTime>): String? = runCatching {
        times.mapNotNull { it.place.tz?.trim()?.takeIf { z -> z.isNotEmpty() } }.firstOrNull()
    }.getOrNull()

    /** Teach [app.vela.core.util.PlaceZones] the board's wire zone for this spot, so a stop opened by its map icon (no feature id) still reads in the stop's own zone. */
    fun learnBoardZone(times: List<Transitous.StopTime>, lat: Double, lng: Double) {
        boardZoneId(times)?.let { z -> runCatching { app.vela.core.util.PlaceZones.learn(null, lat, lng, z) } }
    }

    /** The disk/session cache key for an open-feed stop: the entity the board
     *  query runs against (`parentId ?: stopId`), trimmed. Two bays of one
     *  parent resolve once. */
    fun cacheKey(openStopId: String): String = openStopId.trim()

    /** A disk ref written at [atMs] still counts at [nowMs]. */
    fun refFresh(atMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        val age = nowMs - atMs
        return age in 0..REF_TTL_MS
    }

    /**
     * The Google listing is the stop at ([stopLat], [stopLng]) named [stopName].
     * Closed listings never count (their board is dead); of the rest the
     * nearest accepting one wins ([pick]).
     */
    fun accept(stopName: String, stopLat: Double, stopLng: Double, candidate: Place): Boolean {
        if (!isTransitKind(candidate.category)) return false
        if (candidate.location.distanceTo(LatLng(stopLat, stopLng)) > ACCEPT_RADIUS_M) return false
        return nameOverlaps(stopName, candidate.name)
    }

    /** The nearest live listing passing [accept], or null (a miss beats a
     *  wrong stop's board). Never throws. */
    fun pick(candidates: List<Place>, stopName: String, stopLat: Double, stopLng: Double, busStop: Boolean? = null): Place? =
        pickAll(candidates, stopName, stopLat, stopLng, busStop).firstOrNull()

    /** At most this many stand listings of one stop group are returned by [pickAll]. */
    const val MAX_STANDS = 4

    /**
     * The listings whose boards belong to the open stop, best first. Usually one ([pick]'s
     * answer). A bus stop that Google splits into lettered stands ("X (Stop A)" .. "X (Stop D)")
     * also has a bare "X" group listing whose page carries the stop's name and operators but NO
     * departures; that group listing never counts while any of its stands is a candidate, and
     * the stands come back nearest first (up to [MAX_STANDS]), because an open board that merges
     * the bays needs every stand's board for its routes' colors and live rows. Never throws.
     */
    fun pickAll(
        candidates: List<Place>,
        stopName: String,
        stopLat: Double,
        stopLng: Double,
        busStop: Boolean? = null,
        max: Int = MAX_STANDS,
    ): List<Place> {
        val at = LatLng(stopLat, stopLng)
        return runCatching {
            val ok = candidates
                .filterNot { it.permanentlyClosed }
                .filter { accept(stopName, stopLat, stopLng, it) }
                // A bus-only open board takes only a bus listing: a railway station of the same name
                // 40 m away is a different board (trains only, no bus routes or colors). Any other
                // board prefers the non-bus listing but takes a bus one when it is all there is.
                .filter { busStop != true || isBusKind(it.category) }
            val groups = if (busStop == true) ok.filter { g -> ok.any { isStandOf(it.name, g.name) } } else emptyList()
            val sorted = (ok - groups.toSet())
                .sortedWith(compareBy<Place>({ if (busStop == false && isBusKind(it.category)) 1 else 0 }, { it.location.distanceTo(at) }))
            if (groups.isEmpty()) return@runCatching sorted.take(1)
            sorted.filter { s -> groups.any { isStandOf(s.name, it.name) } }.ifEmpty { sorted }.take(max.coerceAtLeast(1))
        }.getOrDefault(emptyList())
    }

    /** [stand] is a lettered/numbered stand of the group listing [group]: the group's name plus
     *  a stand suffix ("(Stop A)", "Stand 3", "- Bay 12", "(Stance C)"). A direction suffix
     *  ("(WB)") is not a stand: those are separate stops with their own boards. */
    internal fun isStandOf(stand: String?, group: String?): Boolean {
        val s = stand?.trim() ?: return false
        val g = group?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (s.length <= g.length || !s.startsWith(g, ignoreCase = true)) return false
        return STAND_SUFFIX.matches(s.substring(g.length))
    }

    private val STAND_SUFFIX = Regex(
        """\s*(\(\s*(stop|stand|stance|bay|platform|gate|bstg|steig|quai|andén|dársena)\s*[\p{L}\p{N}]{1,4}\s*\)|""" +
            """[-,]?\s*(stop|stand|stance|bay|platform|gate)\s+[\p{L}\p{N}]{1,4})""",
        RegexOption.IGNORE_CASE,
    )

    /** The search text the resolve runs for a stop. A bus-only stop asks for "<name> bus stop":
     *  a bare-name search answers with the group listing (no departures) and the railway station
     *  of the same name, while the stands that carry the boards only come back for this text. */
    fun searchQuery(stopName: String, busStop: Boolean?): String {
        val n = stopName.trim()
        return if (busStop == true && !BUS_WORD.containsMatchIn(n)) "$n bus stop" else n
    }

    private val BUS_WORD = Regex("""\bbus\b""", RegexOption.IGNORE_CASE)

    /** Google's bus-stop category ("Bus stop", "Bus station", "Coach station"). */
    internal fun isBusKind(category: String?): Boolean = category?.let { BUS_KIND.containsMatchIn(it) } == true

    private val BUS_KIND = Regex("""\bbus\b|coach|autobus|busbahnhof""", RegexOption.IGNORE_CASE)

    /**
     * The category reads like a transit stop or station. Mirrors the board
     * fetch gate in MapViewModel (gate word AND no exclusion word); the
     * remote calibration override does not apply here - a resolved listing's
     * category is Google's English label either way.
     */
    internal fun isTransitKind(category: String?): Boolean {
        val c = category?.trim().orEmpty()
        if (c.isEmpty()) return false
        return GATE.containsMatchIn(c) && !OUT.containsMatchIn(c)
    }

    private val GATE = Regex(
        """station|stop|subway|metro|transit|transport|\bhub\b|\bbus\b|train|\brail\b|tram|light rail|terminal|ferry|""" +
            """bahnhof|haltestelle|gare|estaci|estaç|stazione|fermata|estação|halte|stanice|""" +
            """지하철|вокзал|станц|остановка|停|駅|车站|車站|תחנ|אוטובוס|רכבת|מסוף|רציף|""" +
            """arrêt|parada|paragem|hållplats|przystanek|dworzec|зупинка|станція|megálló|állomás""",
        RegexOption.IGNORE_CASE,
    )

    private val OUT = Regex(
        """gas|fuel|petrol|filling|gasolin|benzin|essence|carburant|paliw|бензин|заправ|азс|tank|""" +
            """station-service|servicio|serviço|servizio|加油|ガソリン|주유|דלק|""" +
            """charging|laadstation|ladestation|recharge|recarga|ricarica|зарядн|טעינה|充电|充電|""" +
            """fire|police|power|pumping|weigh|radio|television|\btv\b|pompiers|bomberos|feuerwehr""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The two names share a significant token, order-free ("Covell Blvd &
     * Anderson Rd" is "Anderson Rd / Covell Blvd"). Transit words, street
     * types, compass points and one-letter bits are generic; what is left must
     * share at least one token (digits count: "5th" matters).
     */
    internal fun nameOverlaps(stopName: String?, candidateName: String?): Boolean {
        val a = significant(stopName)
        val b = significant(candidateName)
        if (a.isEmpty() || b.isEmpty()) return false
        return a.intersect(b).isNotEmpty()
    }

    private fun significant(name: String?): Set<String> {
        if (name.isNullOrBlank()) return emptySet()
        return TOKEN.split(name.lowercase())
            .filter { it.isNotEmpty() && (it.length >= 2 || it.any(Char::isDigit)) }
            .filterNot { it in GENERIC }
            .toSet()
    }

    private val TOKEN = Regex("[^\\p{L}\\p{N}]+")

    private val GENERIC = setOf(
        "bus", "buses", "stop", "stops", "station", "stations", "subway", "metro",
        "underground", "train", "trains", "railway", "rail", "transit", "terminal",
        "terminals", "halt", "halts", "platform", "platforms", "shelter", "shelters",
        "hub", "depot", "interchange",
        "st", "street", "ave", "avenue", "av", "blvd", "boulevard", "rd", "road",
        "dr", "drive", "ln", "lane", "way", "pkwy", "parkway", "pl", "place",
        "sq", "square", "cir", "circle", "ct", "court", "ter", "terrace", "hwy",
        "highway", "bl", "str", "strasse",
        "n", "s", "e", "w", "ne", "nw", "se", "sw",
        "north", "south", "east", "west", "nord", "sud", "este", "oeste",
        "and", "the", "of", "de", "la", "le", "du", "der", "die", "das",
        "no", "nr",
    )
}
