package app.vela.core.data.transit

import app.vela.core.data.OpenServiceDials
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * OpenStreetMap's stations, from the baked station table (`scripts/osm_stations.py`, SPEC 8,
 * Stations from OSM). With dial `osmStations` on and a table loaded for the view, each Transitous
 * station stop joins the OSM station it belongs to ([assign]) and the map draws one icon per OSM
 * station complex, under OSM's name. Stops no table row takes keep the feed rules
 * ([Transitous.stopIcons]).
 *
 * `:app` downloads a region's table and hands it here ([put]); this object only holds and reads
 * them.
 */
object OsmStations {

    /** One row of the table. */
    class Station(
        /** The OSM object: n123, w45, r6. */
        val id: String,
        /** The bake's complex: the first station of a stop area it shares, else empty, or [ALONE]
         *  for a station the override file splits off. */
        val complex: String,
        /** What calls there: R train, S subway, L light rail, M monorail, F funicular, T tram. */
        val kinds: String,
        val lat: Double,
        val lon: Double,
        val name: String,
        /** alt_name, official_name, short_name, the name:<language> tags and the like. */
        val names: List<String>,
        /** uic:<7 digits>, dhid:<place>, naptan:<code>, id:<code> (SPEC 8, Stations from OSM). */
        val refs: Set<String>,
        /** The outline as lat, lon pairs: the station's own shape and its stop areas' platforms and
         *  stop positions. Empty for a lone node. */
        val hull: DoubleArray,
    )

    /** One region's table: its stations, and the stops the override file pins to a station. */
    class Table(val stations: List<Station>, val pins: Map<String, String>) {
        private val grid = HashMap<Long, MutableList<Station>>()

        init {
            for (s in stations) grid.getOrPut(cell(s.lat, s.lon)) { ArrayList(2) } += s
        }

        /** The stations whose point is in the box. */
        fun inBox(south: Double, west: Double, north: Double, east: Double): List<Station> {
            val out = ArrayList<Station>()
            var r = Math.floor(south / CELL).toLong()
            while (r <= Math.floor(north / CELL).toLong()) {
                var c = Math.floor(west / CELL).toLong()
                while (c <= Math.floor(east / CELL).toLong()) {
                    grid[key(r, c)]?.forEach { if (it.lat in south..north && it.lon in west..east) out += it }
                    c++
                }
                r++
            }
            return out
        }
    }

    /** The stations and pins around one list of stops. */
    class View(val stations: List<Station>, val pins: Map<String, String>)

    /** An OSM station complex as an icon shows it: its key, and the name and point of the station
     *  that names it ([leads]). [tram]: its stations are tram stops ([tramRow]). */
    class Complex(val key: String, val name: String, val lat: Double, val lon: Double, val tram: Boolean = false)

    /** Which complex each stop joined (null: none), the complexes by key, and the step of [assign]
     *  that joined each stop (0: none). */
    class Assignment(val keys: Array<String?>, val complexes: Map<String, Complex>, val steps: IntArray)

    @Volatile private var tables: Map<String, Table> = emptyMap()

    /** Hold [table] for [region], replacing an older one. */
    @Synchronized fun put(region: String, table: Table) { tables = tables + (region to table) }

    /** Forget [region]'s table. */
    @Synchronized fun drop(region: String) { tables = tables - region }

    /** The regions held. */
    fun regions(): Set<String> = tables.keys

    /**
     * The stations around [stops] (their box padded by [REACH_M]) from every table held, when dial
     * `osmStations` is on. Null when it is off, nothing is held, or no station is there.
     */
    fun around(stops: List<Transitous.MapStop>, on: Boolean = OpenServiceDials.osmStations()): View? {
        val held = tables
        if (!on || held.isEmpty() || stops.isEmpty()) return null
        var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
        for (st in stops) {
            if (st.lat < s) s = st.lat; if (st.lat > n) n = st.lat
            if (st.lon < w) w = st.lon; if (st.lon > e) e = st.lon
        }
        val dLat = REACH_M / M_PER_DEG
        val dLon = REACH_M / (M_PER_DEG * Math.cos(Math.toRadians((s + n) / 2)).coerceAtLeast(0.01))
        val seen = HashSet<String>()
        val stations = ArrayList<Station>()
        val pins = HashMap<String, String>()
        for (t in held.values) {
            for (st in t.inBox(s - dLat, w - dLon, n + dLat, e + dLon)) if (seen.add(st.id)) stations += st
            pins.putAll(t.pins)
        }
        return if (stations.isEmpty()) null else View(stations, pins)
    }

    // --- the table file -----------------------------------------------------------------------

    /** A gzipped table, as the bake writes it. */
    fun parse(input: InputStream): Table =
        BufferedReader(InputStreamReader(GZIPInputStream(input, 1 shl 16), Charsets.UTF_8)).useLines { parseLines(it) }

    /** The table's lines, already inflated. A line that does not parse is skipped. */
    fun parseLines(lines: Sequence<String>): Table {
        val stations = ArrayList<Station>()
        val pins = HashMap<String, String>()
        for (line in lines) {
            if (line.isBlank()) continue
            val f = line.split('\t')
            if (f[0] == "pin") {
                if (f.size >= 3) pins[f[1]] = f[2]
                continue
            }
            if (f.size < 9) continue
            val lat = f[3].toDoubleOrNull() ?: continue
            val lon = f[4].toDoubleOrNull() ?: continue
            val hull = if (f[8].isEmpty()) EMPTY else runCatching {
                val pts = app.vela.core.data.google.PolylineCodec.decode(f[8], 5)
                DoubleArray(pts.size * 2) { if (it % 2 == 0) pts[it / 2].lat else pts[it / 2].lng }
            }.getOrDefault(EMPTY)
            stations += Station(
                id = f[0], complex = f[1], kinds = f[2], lat = lat, lon = lon, name = f[5],
                names = if (f[6].isEmpty()) emptyList() else f[6].split('|'),
                refs = if (f[7].isEmpty()) emptySet() else f[7].split('|').toHashSet(),
                hull = hull,
            )
        }
        return Table(stations, pins)
    }

    // --- matching -------------------------------------------------------------------------------

    /**
     * The OSM station each stop in [stops] joins, as its complex's key. Only station stops
     * ([Transitous.isStation]) join; a bus stop never does. A stop joins, in this order:
     * 1. the station the override file pins it to (its id or its parent's);
     * 2. a station within [REF_M] that carries one of its codes ([codesOf]: a UIC number, a DHID,
     *    a NaPTAN code; the stop's own id within [ID_REF_M]), the longest NaPTAN code first;
     * 3. a station whose outline holds it (within [HULL_PAD_M]; a lone node within [NODE_M]) and
     *    whose name fits its name, as in step 4;
     * 4. a station within [NAME_M] whose name, or another of its names, is its name: one
     *    [Transitous.stationKey], the same words ([Transitous.looseWords]), or names that nest
     *    ([Transitous.namesNest]);
     * 5. a station of its kind (train, metro, tram) whose outline holds it;
     * 6. the nearest station of its kind within [NEAR_M].
     * Steps 3 and 4 take a station of the stop's kind before one of another kind. A tram stop
     * ([tramStop]: only trams or cable cars call) takes a tram stop row ([tramRow]) or a light rail
     * station only, and a train or subway stop never takes a tram stop row, so a tram stop named
     * for its station (Berlin's "U Alexanderplatz [Tram]") keeps its own icon. A stop named for a corner
     * ([Transitous.cornerName]: "Powell St & Geary St/Union Square") takes a station of its own
     * [Transitous.stationKey] in steps 3 and 4 and none by steps 5 and 6: a cable car or tram stop
     * at a station's door keeps its own icon unless OSM puts it in the station's stop area or names
     * it alike. Each step takes the nearest station it finds.
     */
    fun assign(stops: List<Transitous.MapStop>, view: View, complexM: Double = OpenServiceDials.osmComplexM()): Assignment {
        val byId = view.stations.associateBy { it.id }
        val stationOf = arrayOfNulls<Station>(stops.size)
        val stepOf = IntArray(stops.size)
        val words = HashMap<String, List<Set<String>>>()
        val keys = HashMap<String, Set<String>>()
        fun keysOf(s: Station) = keys.getOrPut(s.id) { (listOf(s.name) + s.names).map { Transitous.stationKey(it) }.filter { it.isNotEmpty() }.toHashSet() }
        fun wordsOf(s: Station) = words.getOrPut(s.id) { (listOf(s.name) + s.names).map { Transitous.looseWords(it) }.filter { it.isNotEmpty() } }
        for ((i, stop) in stops.withIndex()) {
            if (!Transitous.isStation(stop)) continue
            val pinned = (view.pins[stop.stopId] ?: stop.parentId?.let { view.pins[it] })?.let { byId[it] }
            if (pinned != null) { stationOf[i] = pinned; stepOf[i] = 1; continue }
            val family = familyOfStop(stop)
            val tramOnly = family == TRAM
            val corner = Transitous.cornerName(stop.name)
            val codes = codesOf(stop)
            val railStop = Transitous.railStation(stop)
            val near = view.stations.filter { if (tramOnly) tramRow(it) || 'L' in it.kinds else !(railStop && tramRow(it)) }
                .map { it to distM(stop.lat, stop.lon, it.lat, it.lon) }.filter { it.second < REF_M }
            // 2. codes
            var best: Station? = null
            var bestLen = -1; var bestD = Double.MAX_VALUE
            for ((s, d) in near) {
                val len = refMatch(codes, s.refs, ids = d < ID_REF_M)
                if (len < 0) continue
                if (len > bestLen || (len == bestLen && d < bestD)) { best = s; bestLen = len; bestD = d }
            }
            if (best != null) { stationOf[i] = best; stepOf[i] = 2; continue }
            val stopKey = Transitous.stationKey(stop.name)
            val stopWords = Transitous.looseWords(stop.name)
            // Steps 3 to 6, by rank: (kind mismatch, step, meters).
            var bestRank = Int.MAX_VALUE
            bestD = Double.MAX_VALUE
            for ((s, d) in near) {
                val fits = family and familyOfStation(s) != 0
                val held = inside(stop.lat, stop.lon, s)
                val named = d < NAME_M && (if (corner) stopKey.isNotEmpty() && stopKey in keysOf(s) else nameFits(stopKey, stopWords, keysOf(s), wordsOf(s)))
                val step = when {
                    held && named -> 3
                    named -> 4
                    corner || !fits -> continue
                    held -> 5
                    d < NEAR_M -> 6
                    else -> continue
                }
                val rank = (if (fits) 0 else 10) + step
                if (rank < bestRank || (rank == bestRank && d < bestD)) { best = s; bestRank = rank; bestD = d }
            }
            stationOf[i] = best
            if (best != null) stepOf[i] = bestRank % 10
        }
        // The complexes of the stations around (a chain may run through a station no stop joined),
        // and the station that names each: one some stop joined.
        val joined = stationOf.filterNotNull().distinctBy { it.id }
        val root = complexes(view.stations, complexM)
        val votes = HashMap<String, Int>()
        for (s in stationOf) if (s != null) votes[s.id] = (votes[s.id] ?: 0) + 1
        val lead = HashMap<String, Station>()
        for (s in joined) {
            val k = root.getValue(s.id)
            val cur = lead[k]
            if (cur == null || leads(s, cur, votes)) lead[k] = s
        }
        val complexes = lead.mapValues { (k, s) -> Complex(k, s.name, s.lat, s.lon, tramRow(s)) }
        return Assignment(Array(stops.size) { i -> stationOf[i]?.let { root[it.id] } }, complexes, stepOf)
    }

    /** Whether [a] names its complex before [b]: a train calls there before a subway, a light rail
     *  or a tram; then a name without a qualifier ([qualified]: "Berlin Hauptbahnhof" over "Berlin
     *  Hauptbahnhof (tief)"); then the larger outline (the main building over a platform wing); then fewer
     *  kinds (a railway station over a metro station that also lists its trains); then more stops
     *  joined it; then the shorter name. */
    private fun leads(a: Station, b: Station, votes: Map<String, Int>): Boolean {
        val ka = KIND_ORDER.indexOfFirst { it in a.kinds }.let { if (it < 0) 99 else it }
        val kb = KIND_ORDER.indexOfFirst { it in b.kinds }.let { if (it < 0) 99 else it }
        if (ka != kb) return ka < kb
        val qa = qualified(a.name); val qb = qualified(b.name)
        if (qa != qb) return !qa
        val aa = areaM2(a); val ab = areaM2(b)
        if (aa != ab) return aa > ab
        if (a.kinds.length != b.kinds.length) return a.kinds.length < b.kinds.length
        val va = votes[a.id] ?: 0; val vb = votes[b.id] ?: 0
        if (va != vb) return va > vb
        return a.name.length < b.name.length
    }

    /** A name that says it is a part of a station: a parenthesis at its end, or a platform suffix
     *  ("München Hbf Gleis 27-36, Starnberger Bahnhof"). */
    private fun qualified(name: String): Boolean = name.trimEnd().endsWith(")") || Transitous.stationLabel(name) != name.trim()

    /** The outline's area in square meters, 0 for a lone node or a line. */
    private fun areaM2(s: Station): Double {
        val h = s.hull
        if (h.size < 6) return 0.0
        val k = M_PER_DEG * Math.cos(Math.toRadians(s.lat))
        var sum = 0.0
        val n = h.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            sum += (h[2 * i + 1] - h[1]) * k * (h[2 * j] - h[0]) * M_PER_DEG - (h[2 * j + 1] - h[1]) * k * (h[2 * i] - h[0]) * M_PER_DEG
        }
        return Math.abs(sum) / 2
    }

    /**
     * The complex of each station in [stations], by a key shared within it. Two stations are one
     * complex when the bake put them in one (they share a stop area), or when their outlines are
     * within [complexM] of each other (dial `osmComplexM`) and their names say one station:
     * - one [Transitous.stationKey] ("Paddington" and "Paddington", "München Hbf Gleis 27-36" and
     *   "München Hauptbahnhof");
     * - one name's words end the other's ([tailOf]: "Liverpool Street" and "London Liverpool
     *   Street", "Hauptbahnhof" and "München Hauptbahnhof", "Gare du Nord" and "Paris Gare du Nord";
     *   never "London Waterloo" and "London Waterloo East", nor "Stratford" and "Stratford
     *   International"), when neither name joins two places with a dash ("57th Street–7th
     *   Avenue") or ends in a parenthesis naming a line ([Transitous.namesLine]: "Paddington
     *   (Circle and Hammersmith & City lines)", "Hammersmith (District and Piccadilly lines)", OSM's
     *   own way of keeping a separate station of one name apart) or names a corner
     *   ([Transitous.cornerName]: the cable car stop "Powell Street & Market Street");
     * Two stations of one kind under one key and nothing else must have outlines within [TOUCH_M]:
     * New York names stations of different lines alike ("Canal Street", "Chambers Street").
     * A tram stop row ([tramRow]) joins only tram stop rows, by either test or a shared stop area:
     * Berlin's "U Alexanderplatz [Tram]" stays apart from Alexanderplatz.
     * OSM's stop area groups are not read: they join the stations of an interchange that keep
     * their own names (Bank and Monument; King's Cross, St Pancras and the Underground's King's
     * Cross St Pancras).
     */
    internal fun complexes(stations: List<Station>, complexM: Double): Map<String, String> {
        val n = stations.size
        val up = IntArray(n) { it }
        fun find(i: Int): Int { var r = i; while (up[r] != r) r = up[r]; var j = i; while (up[j] != r) { val nx = up[j]; up[j] = r; j = nx }; return r }
        fun join(a: Int, b: Int) { val ra = find(a); val rb = find(b); if (ra != rb) up[maxOf(ra, rb)] = minOf(ra, rb) }
        val tram = BooleanArray(n) { tramRow(stations[it]) }
        val byComplex = HashMap<String, Int>()
        for (i in 0 until n) {
            val c = stations[i].complex.ifEmpty { continue }
            if (c == ALONE) continue
            val first = byComplex.getOrPut(if (tram[i]) "$c/T" else c) { i }
            if (first != i) join(first, i)
        }
        val keys = stations.map { Transitous.stationKey(it.name) }
        // Single letters are left out: Berlin's "S Friedrichstraße" and "U Friedrichstraße" are the
        // S-Bahn and U-Bahn of "Berlin Friedrichstraße".
        val words = stations.map { s -> Transitous.looseWords(s.name).filter { it.length > 1 || !it[0].isLetter() } }
        // A name that keeps a station apart from the looser tests: one that names its line, or a
        // corner ("Powell Street & Market Street", a cable car stop beside Powell Street station).
        // New York's names join two places with a dash ("57th Street–7th Avenue"), as Paris's
        // "Châtelet - Les Halles" does.
        val loose = stations.map {
            Transitous.namesLine(it.name) || Transitous.cornerName(it.name.replace(BRACKETS, " ")) || JOINED.containsMatchIn(it.name)
        }
        val family = stations.map { familyOfStation(it) }
        for (i in 0 until n) for (j in i + 1 until n) {
            if (find(i) == find(j) || stations[i].complex == ALONE || stations[j].complex == ALONE || tram[i] != tram[j]) continue
            if (distM(stations[i].lat, stations[i].lon, stations[j].lat, stations[j].lon) > complexM + MAX_HULL_M) continue
            val sameKey = keys[i].isNotEmpty() && keys[i] == keys[j]
            val tail = !loose[i] && !loose[j] && (tailOf(words[i], words[j]) || tailOf(words[j], words[i]))
            if (!sameKey && !tail) continue
            // One name on two stations of one kind is two stations unless their outlines touch:
            // New York's Canal Street of the 1 and of the A, C and E, 115 m apart, have no
            // transfer between them.
            val reach = if (sameKey && !tail && family[i] == family[j]) TOUCH_M else complexM
            if (gapM(stations[i], stations[j]) <= reach) join(i, j)
        }
        // The key is the complex's first station id in table order, so it does not depend on the view.
        val keyOf = HashMap<Int, String>()
        for (i in 0 until n) {
            val r = find(i)
            val cur = keyOf[r]
            if (cur == null || stations[i].id < cur) keyOf[r] = stations[i].id
        }
        return (0 until n).associate { stations[it].id to keyOf.getValue(find(it)) }
    }

    /** [short]'s words, in order, are the last words of [long], which has more: what a city's name
     *  or "Gare du" before a station's name adds ([Transitous.looseWords] keeps the words in order). */
    internal fun tailOf(short: List<String>, long: List<String>): Boolean =
        short.isNotEmpty() && long.size > short.size && long.subList(long.size - short.size, long.size) == short

    private fun nameFits(key: String, words: Set<String>, keys: Set<String>, names: List<Set<String>>): Boolean =
        (key.isNotEmpty() && key in keys) || (words.isNotEmpty() && names.any { it == words || Transitous.namesNest(words, it) })

    /**
     * The codes a Transitous stop's ids carry, in the table's spelling: [Transitous.stationCodes]
     * (uic:, dhid:), the local part of the stop's id and its parent's after the feed tag as id: and
     * naptan:, and each part of those ids (split at _ : . -) that has a letter and a digit
     * ("B03" in WMATA's "PF_B03_C").
     */
    internal fun codesOf(stop: Transitous.MapStop): Set<String> {
        val out = HashSet<String>(Transitous.stationCodes(stop))
        for (id in listOfNotNull(stop.stopId, stop.parentId)) {
            val local = id.substringAfter('_', "").ifEmpty { continue }
            out += "id:$local"
            out += "naptan:" + naptan(local)
            for (part in local.split('_', ':', '.', '-')) {
                if (part.length >= 3 && part.any { it.isLetter() } && part.any { it.isDigit() }) out += "id:$part"
            }
        }
        return out
    }

    /** How well [codes] meet [refs]: -1 not at all, else the length of the NaPTAN code that matched
     *  (a stop's code starts with the station's and adds at most [NAPTAN_TAIL] characters: platform
     *  "9400ZZLULVT1" of station "940GZZLULVT"), or 0 for an equal code. An `id:` code (a railway
     *  or GTFS ref, short and only unique nearby) counts only when [ids]. */
    internal fun refMatch(codes: Set<String>, refs: Set<String>, ids: Boolean = true): Int {
        if (refs.isEmpty()) return -1
        var best = -1
        for (r in refs) {
            if (r.startsWith("naptan:")) {
                for (c in codes) if (c.startsWith(r) && c.length - r.length <= NAPTAN_TAIL && r.length > best) best = r.length
            } else if (r in codes && best < 0 && (ids || !r.startsWith("id:"))) best = 0
        }
        return best
    }

    /** A NaPTAN code with its fourth character read as G: a stop area code (910GLIVST, 940GZZLULVT)
     *  and its stops' codes (9100LIVST1, 9400ZZLULVT1) then share a prefix. */
    internal fun naptan(code: String): String {
        val c = code.trim().uppercase()
        return if (c.length > 4 && c[0].isDigit() && c[1].isDigit() && c[2].isDigit() && (c[3] == '0' || c[3] == 'G')) c.substring(0, 3) + "G" + c.substring(4) else c
    }

    private const val TRAIN = 1
    private const val METRO = 2
    private const val TRAM = 4

    private fun familyOfStop(stop: Transitous.MapStop): Int {
        var f = 0
        for (m in stop.modes) {
            f = f or when {
                m == "TRAM" || m == "CABLE_CAR" -> TRAM
                Transitous.kindOf(m) == Transitous.Kind.METRO -> METRO
                Transitous.kindOf(m) == Transitous.Kind.TRAIN -> TRAIN
                else -> 0
            }
        }
        return f
    }

    /** A stop where only trams or cable cars call, among the modes that make a station. */
    fun tramStop(stop: Transitous.MapStop): Boolean = familyOfStop(stop) == TRAM

    /** A row that is a tram stop: trams alone call there ("U Alexanderplatz [Tram]", a tram stop
     *  area OSM maps with no station object). */
    fun tramRow(s: Station): Boolean = s.kinds.isNotEmpty() && s.kinds.all { it == 'T' }

    private fun familyOfStation(s: Station): Int {
        var f = 0
        for (k in s.kinds) f = f or when (k) {
            'R' -> TRAIN
            'S', 'M', 'F' -> METRO
            'L' -> METRO or TRAM
            'T' -> TRAM
            else -> 0
        }
        return f
    }

    // --- geometry -----------------------------------------------------------------------------

    /** Whether a point is inside [s]'s outline or within [HULL_PAD_M] of it; for a lone node,
     *  within [NODE_M] of it. */
    internal fun inside(lat: Double, lon: Double, s: Station): Boolean {
        if (s.hull.size < 6) {
            if (s.hull.size == 4) return segDistM(lat, lon, s.hull[0], s.hull[1], s.hull[2], s.hull[3]) <= HULL_PAD_M
            return distM(lat, lon, s.lat, s.lon) <= NODE_M
        }
        return contains(s.hull, lat, lon) || edgeDistM(s.hull, lat, lon) <= HULL_PAD_M
    }

    /** Meters between two stations' outlines (a lone node is its point); 0 when they overlap. */
    internal fun gapM(a: Station, b: Station): Double {
        val pa = pointsOf(a); val pb = pointsOf(b)
        if (a.hull.size >= 6) for (k in pb.indices step 2) if (contains(a.hull, pb[k], pb[k + 1])) return 0.0
        if (b.hull.size >= 6) for (k in pa.indices step 2) if (contains(b.hull, pa[k], pa[k + 1])) return 0.0
        var best = Double.MAX_VALUE
        for (k in pb.indices step 2) best = minOf(best, if (pa.size >= 4) edgeDistM(pa, pb[k], pb[k + 1]) else distM(pa[0], pa[1], pb[k], pb[k + 1]))
        for (k in pa.indices step 2) best = minOf(best, if (pb.size >= 4) edgeDistM(pb, pa[k], pa[k + 1]) else distM(pb[0], pb[1], pa[k], pa[k + 1]))
        return best
    }

    private fun pointsOf(s: Station): DoubleArray = if (s.hull.size >= 4) s.hull else doubleArrayOf(s.lat, s.lon)

    /** Ray casting on lat, lon pairs. */
    private fun contains(ring: DoubleArray, lat: Double, lon: Double): Boolean {
        var inside = false
        val n = ring.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val yi = ring[2 * i]; val xi = ring[2 * i + 1]; val yj = ring[2 * j]; val xj = ring[2 * j + 1]
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** Meters from a point to the nearest edge of a closed ring (or a two-point line). */
    private fun edgeDistM(ring: DoubleArray, lat: Double, lon: Double): Double {
        val n = ring.size / 2
        var best = Double.MAX_VALUE
        for (i in 0 until n) {
            val j = (i + 1) % n
            if (n == 2 && i == 1) break
            best = minOf(best, segDistM(lat, lon, ring[2 * i], ring[2 * i + 1], ring[2 * j], ring[2 * j + 1]))
        }
        return best
    }

    private fun segDistM(lat: Double, lon: Double, aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val k = M_PER_DEG * Math.cos(Math.toRadians(lat))
        val px = (lon - aLon) * k; val py = (lat - aLat) * M_PER_DEG
        val bx = (bLon - aLon) * k; val by = (bLat - aLat) * M_PER_DEG
        val len2 = bx * bx + by * by
        val t = if (len2 == 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        val dx = px - t * bx; val dy = py - t * by
        return Math.sqrt(dx * dx + dy * dy)
    }

    private fun distM(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val dx = (bLon - aLon) * M_PER_DEG * Math.cos(Math.toRadians((aLat + bLat) / 2))
        val dy = (bLat - aLat) * M_PER_DEG
        return Math.sqrt(dx * dx + dy * dy)
    }

    private fun cell(lat: Double, lon: Double) = key(Math.floor(lat / CELL).toLong(), Math.floor(lon / CELL).toLong())
    private fun key(r: Long, c: Long) = (r shl 32) xor (c and 0xffffffffL)

    /** The complex column of a station the override file splits off: it joins no other station. */
    const val ALONE = "-"
    private val EMPTY = DoubleArray(0)
    /** A dash between two places in a name: an en dash, an em dash, or a hyphen between spaces. */
    private val JOINED = Regex("\u2013|\u2014|\\s-\\s")
    /** Outlines this close touch: one station mapped as two objects of one kind. */
    private const val TOUCH_M = 40.0
    /** A bracket, which names modes in Berlin's stop areas ("Berlin, U Oranienburger Tor [Tram/Bus]"). */
    private val BRACKETS = Regex("\\[[^\\[\\]]*\\]")
    private const val CELL = 0.01
    private const val M_PER_DEG = 111_320.0
    /** Kinds in the order a complex's name is taken from. */
    private const val KIND_ORDER = "RSLMFT"

    /** How far past the stops' box stations are read: the farthest any step reaches. */
    const val REACH_M = 1000.0
    /** A code joins a stop to a station this far away at most: one station's farthest platforms. */
    const val REF_M = 1000.0
    /** A railway or GTFS ref joins a stop to a station this far away at most: such codes repeat
     *  across a country, and OSM has New York's 14 St (MTA D19) on West 4th Street, 830 m away. */
    const val ID_REF_M = 400.0
    /** A stop this close to a station's outline is in it: a platform's stop point drawn beside the
     *  platform. */
    const val HULL_PAD_M = 30.0
    /** A stop this close to a station mapped as a lone node is in it. */
    const val NODE_M = 60.0
    /** A stop named for a station joins it this far away at most. */
    const val NAME_M = 250.0
    /** A stop with no other link joins the nearest station of its kind this close. */
    const val NEAR_M = 150.0
    /** Stations this far apart are never one complex whatever their outlines: a big station's
     *  outline is within this of its point. */
    private const val MAX_HULL_M = 1500.0
    /** A stop's NaPTAN code may add this many characters to its station's: a platform number. */
    private const val NAPTAN_TAIL = 3
    /** Two stations whose names say one station are one complex when their outlines are this
     *  close (dial `osmComplexM`). */
    const val COMPLEX_M = 160.0
}
