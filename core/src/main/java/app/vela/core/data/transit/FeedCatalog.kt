package app.vela.core.data.transit

/**
 * Live vehicle feeds out of the public Mobility Database catalog CSV (`catalogs-csv`), pure and
 * network-free so the filter rules are pinned by tests.
 *
 * A catalog row of data_type `gtfs-rt` whose entity_type holds `vp` is a live vehicle feed. Live
 * rows carry no location: the service area is the bounding box of the schedule (`gtfs`) row named
 * in `static_reference`, a `|` separated list of mdb_source_ids (the first one that exists wins).
 * A feed is kept only when it needs no key, is not deprecated or inactive, has a download address,
 * and its schedule row has an address and a numeric box no wider than [MAX_SPAN_DEG] each way
 * (one national agency's box spans much of a continent, which would pin the feed to every view).
 *
 * A schedule row that carries no box at all (about a third of the keyless live feeds, whole regions among them) takes a baked one instead: [bakedBoxes], the stop extent of the feed's schedule
 * worked out once offline and shipped as the resource `feed_boxes.json`, keyed by the live row's
 * mdb_source_id. A box the catalog does carry wins, except one wider than [MAX_SPAN_DEG] (a national
 * agency such as OVapi or Entur's operators): there the baked box, the feed's measured vehicle
 * extent, replaces it. With no baked box that wide catalog box still drops the feed. A box that is
 * invalid (empty, all zeros, inverted, under 1 km on both axes) counts as none; with no usable baked
 * box either the feed is listed by `parse(unknownBox = true)` (boxKnown false) and the app learns its box from one snapshot.
 */
object FeedCatalog {
    /** [staticGtfsUrl] prefers the schedule's `urls.latest` mirror; [staticDirectUrl] is always the
     *  schedule's own `urls.direct_download`, so a hard-coded feed can be recognized by either. */
    data class Entry(
        val id: String,
        val provider: String,
        val vehiclesUrl: String,
        val staticGtfsUrl: String,
        val south: Double, val west: Double, val north: Double, val east: Double,
        val staticDirectUrl: String = "",
        /** False when neither the catalog nor [bakedBoxes] holds a usable box: the south..east values are then 0 and the app learns the box from one live snapshot ([boxFromPositions]). */
        val boxKnown: Boolean = true,
        /** ISO code of the schedule's country, empty when the catalog has none. */
        val country: String = "",
    )

    const val MAX_SPAN_DEG = 12.0

    /** A service area, degrees. */
    data class Box(val south: Double, val west: Double, val north: Double, val east: Double)

    private const val BAKED_RESOURCE = "/app/vela/core/data/transit/feed_boxes.json"

    /** The shipped boxes, read once; empty when the resource is missing or unreadable. */
    val bakedBoxes: Map<String, Box> by lazy {
        runCatching {
            FeedCatalog::class.java.getResourceAsStream(BAKED_RESOURCE)?.use { parseBoxes(it.readBytes().toString(Charsets.UTF_8)) }
        }.getOrNull() ?: emptyMap()
    }

    /** `{"<feed id>":[south,west,north,east],...}`; an entry that is not four finite numbers is skipped. */
    fun parseBoxes(json: String): Map<String, Box> {
        val obj = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) as? kotlinx.serialization.json.JsonObject }.getOrNull()
            ?: return emptyMap()
        val out = HashMap<String, Box>()
        for ((id, v) in obj) {
            val a = (v as? kotlinx.serialization.json.JsonArray)?.map { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull() }
            if (a == null || a.size != 4 || a.any { it == null || !it.isFinite() }) continue
            out[id] = Box(a[0]!!, a[1]!!, a[2]!!, a[3]!!)
        }
        return out
    }

    private fun tooWide(b: Box) = b.north - b.south > MAX_SPAN_DEG || b.east - b.west > MAX_SPAN_DEG

    /** About 1 km in degrees: a box smaller than this on both axes is a point, not a service area. */
    private const val MIN_SPAN_DEG = 0.009

    /** A box the app can use: finite, on the globe, not inverted, not all zeros and not a point
     *  (catalog rows with no extent carry 0,0,0,0, which would put the feed at null island). Width is checked apart by [tooWide]. */
    fun validBox(b: Box): Boolean {
        if (!(b.south.isFinite() && b.west.isFinite() && b.north.isFinite() && b.east.isFinite())) return false
        if (b.south < -90 || b.north > 90 || b.west < -180 || b.east > 180) return false
        if (b.north < b.south || b.east < b.west) return false
        if (b.south == 0.0 && b.west == 0.0 && b.north == 0.0 && b.east == 0.0) return false
        return b.north - b.south >= MIN_SPAN_DEG || b.east - b.west >= MIN_SPAN_DEG
    }

    /** The extent of live vehicle positions (lat to lng pairs) padded by [PAD_KM]; positions more than
     *  5 degrees from the median are data errors and ignored. Null when no usable box results. */
    fun boxFromPositions(points: List<Pair<Double, Double>>): Box? {
        val p = points.filter { it.first.isFinite() && it.second.isFinite() && !(it.first == 0.0 && it.second == 0.0) }
        if (p.isEmpty()) return null
        val ml = p.map { it.first }.sorted()[p.size / 2]
        val mo = p.map { it.second }.sorted()[p.size / 2]
        val k = p.filter { Math.abs(it.first - ml) <= 5.0 && Math.abs(it.second - mo) <= 5.0 }
        val s = k.minOf { it.first }; val n = k.maxOf { it.first }; val w = k.minOf { it.second }; val e = k.maxOf { it.second }
        val dLat = PAD_KM / 111.32
        val dLng = PAD_KM / (111.32 * Math.cos(Math.toRadians(Math.min(89.0, Math.max(Math.abs(s), Math.abs(n))))).coerceAtLeast(0.05))
        val box = Box(Math.max(-90.0, s - dLat), Math.max(-180.0, w - dLng), Math.min(90.0, n + dLat), Math.min(180.0, e + dLng))
        return box.takeIf { validBox(it) && !tooWide(it) }
    }

    private const val PAD_KM = 2.0

    /** Two schedule addresses are the same when only the scheme, case of the host or a trailing slash differ. */
    fun sameAddress(a: String, b: String): Boolean {
        fun norm(u: String) = u.trim().replace(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://"), "").trimEnd('/').lowercase()
        val na = norm(a)
        return na.isNotEmpty() && na == norm(b)
    }

    /** [unknownBox] false: the usable feeds. True: only the feeds that would be usable but for a box
     *  (none, or invalid and with no usable baked box), as [Entry.boxKnown] false entries. */
    fun parse(csv: String, baked: Map<String, Box> = bakedBoxes, unknownBox: Boolean = false): List<Entry> {
        val rows = readCsv(csv)
        if (rows.isEmpty()) return emptyList()
        val head = HashMap<String, Int>()
        rows[0].forEachIndexed { i, name -> head.putIfAbsent(name.trim().removePrefix("\uFEFF"), i) }
        fun col(r: List<String>, name: String): String = head[name]?.let { r.getOrNull(it) }?.trim().orEmpty()

        val schedules = HashMap<String, List<String>>()
        for (i in 1 until rows.size) {
            val r = rows[i]
            if (col(r, "data_type").equals("gtfs", ignoreCase = true)) schedules.putIfAbsent(col(r, "mdb_source_id"), r)
        }

        val out = ArrayList<Entry>()
        for (i in 1 until rows.size) {
            val r = rows[i]
            if (!col(r, "data_type").equals("gtfs-rt", ignoreCase = true)) continue
            if ("vp" !in col(r, "entity_type").split('|').map { it.trim().lowercase() }) continue
            val auth = col(r, "urls.authentication_type")
            if (auth.isNotEmpty() && auth != "0") continue
            val status = col(r, "status").lowercase()
            if (status == "deprecated" || status == "inactive") continue
            val vehiclesUrl = col(r, "urls.direct_download")
            if (vehiclesUrl.isEmpty()) continue
            val ref = col(r, "static_reference").split('|').map { it.trim() }.firstOrNull { it.isNotEmpty() && it in schedules } ?: continue
            val s = schedules.getValue(ref)
            val direct = col(s, "urls.direct_download")
            val latest = col(s, "urls.latest")
            val staticUrl = latest.ifEmpty { direct }
            if (staticUrl.isEmpty()) continue
            // Without a mirror the static schedule is fetched from its own address, which a keyed
            // schedule refuses (401/403): the live feed could never be matched to its routes.
            val staticAuth = col(s, "urls.authentication_type")
            if (latest.isEmpty() && staticAuth.isNotEmpty() && staticAuth != "0") continue
            val own = listOf("minimum_latitude", "minimum_longitude", "maximum_latitude", "maximum_longitude")
                .map { col(s, "location.bounding_box.$it").toDoubleOrNull() }
            // The catalog's own box wins; a baked one stands in when the catalog has none, or when
            // the catalog's is wider than [MAX_SPAN_DEG] (a national agency's box, which would pin the
            // feed to every view: the measured vehicle extent replaces it).
            val bakedBox = baked[col(r, "mdb_source_id")]
            val catalogBox = if (own.none { it == null }) Box(own[0]!!, own[1]!!, own[2]!!, own[3]!!) else null
            // An invalid catalog box (empty, all zeros, inverted, a point) counts as none.
            val usableCatalog = catalogBox?.takeIf { validBox(it) }
            val usableBaked = bakedBox?.takeIf { validBox(it) && !tooWide(it) }
            val box = if (usableCatalog != null && (usableBaked == null || !tooWide(usableCatalog))) usableCatalog else usableBaked
            val provider = col(r, "provider").ifEmpty { col(s, "provider") }
            val country = col(s, "location.country_code")
            if (box == null) {
                // Unknown box: kept (not dropped silently) so the app can learn it from one snapshot. A wide catalog box without a baked one stays dropped.
                if (unknownBox && (catalogBox == null || !validBox(catalogBox))) out += Entry(col(r, "mdb_source_id"), provider, vehiclesUrl, staticUrl, 0.0, 0.0, 0.0, 0.0, direct, boxKnown = false, country = country)
                continue
            }
            if (unknownBox || tooWide(box)) continue
            out += Entry(col(r, "mdb_source_id"), provider, vehiclesUrl, staticUrl, box.south, box.west, box.north, box.east, direct, country = country)
        }
        return out
    }

    /** RFC 4180: quoted fields, a doubled quote inside quotes is one quote, commas and line breaks
     *  inside quotes belong to the field. A line break outside quotes ends the row (CRLF or LF). */
    internal fun readCsv(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        val n = text.length
        fun endField() { row.add(sb.toString()); sb.setLength(0) }
        fun endRow() {
            endField()
            if (!(row.size == 1 && row[0].isEmpty())) rows.add(row) // a blank line is no row
            row = ArrayList()
        }
        while (i < n) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < n && text[i + 1] == '"') { sb.append('"'); i++ } else quoted = false
                } else sb.append(c)
            } else when (c) {
                // A quote opens a quoted field only at its start; inside an unquoted field it is
                // a literal character (12" Express), not a switch that swallows the following rows.
                '"' -> if (sb.isEmpty()) quoted = true else sb.append(c)
                ',' -> endField()
                '\r' -> { if (i + 1 < n && text[i + 1] == '\n') i++; endRow() }
                '\n' -> endRow()
                else -> sb.append(c)
            }
            i++
        }
        if (sb.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }
}
