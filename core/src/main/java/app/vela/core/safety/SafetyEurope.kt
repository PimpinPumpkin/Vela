package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

/**
 * Europe area and point sources verified live on 2026-11-30 (keyless, generic User-Agent):
 * Denmark (StatBank STRAF11, kommune), Norway (SSB 08487, kommune), Finland (StatFin 13ex,
 * kunta), Ireland (CSO CJA07, Garda division from station rows), Czechia (policie.cz
 * municipality point feed with a server-side type filter), Poland (dane.gov.pl police CSVs,
 * voivodeship), Zurich (canton statistics Gemeinden CSV, municipality/Stadtkreis) and
 * Basel-Stadt (data.bs.ch records API, municipality). Every source returns AreaData (or
 * PointData for Czechia) with the wider-region rate from the same dataset as the reference;
 * Zurich and Basel carry a cantonal reference queried the same night (France pattern), Czechia
 * points score against the fixed baseline (France/South-Africa pattern). A missing answer is
 * null, never "quiet"; a category the dataset does not publish is not tracked.
 */

/** A city an area source serves: its dataset code and residents (2024-ish, see each source). */
internal class EuroCity(val name: String, val code: String, val lat: Double, val lng: Double, val residents: Int)

/** The nearest served city within [maxDeg] degrees, or null (outside every served place).
 * Longitude is scaled by cos(latitude): one degree of longitude is only cos(lat) of a degree
 * of latitude (half as much at 60 N), so unscaled distance picks the wrong city near borders. */
internal fun nearestEuro(cities: List<EuroCity>, lat: Double, lng: Double, maxDeg: Double = 0.15): EuroCity? {
    var best: EuroCity? = null
    var bd = Double.MAX_VALUE
    val kx = Math.cos(Math.toRadians(lat))
    for (c in cities) {
        val d = Math.hypot(lat - c.lat, (lng - c.lng) * kx)
        if (d < bd) {
            bd = d
            best = c
        }
    }
    return if (bd <= maxDeg) best else null
}

/** SSB/StatFin PxWeb rows: {"columns":[...],"data":[{"key":[...],"values":[...]}]}. */
internal fun pxRows(body: String): List<Pair<List<String>, List<String>>>? {
    val arr = (parseObject(body) ?: return null)["data"] as? JsonArray ?: return null
    val out = ArrayList<Pair<List<String>, List<String>>>()
    for (e in arr) {
        val o = e as? JsonObject ?: continue
        val k = (o["key"] as? JsonArray)?.map { it.str() ?: "" } ?: continue
        val v = (o["values"] as? JsonArray)?.map { it.str() ?: "" } ?: continue
        out += k to v
    }
    return out
}

/** Minimal quote-aware line split for the portal CSVs (comma or semicolon separated). */
internal fun splitCsv(line: String, sep: Char): List<String> {
    val out = ArrayList<String>()
    val sb = StringBuilder()
    var q = false
    for (ch in line) {
        when {
            ch == '"' -> q = !q
            ch == sep && !q -> {
                out += sb.toString()
                sb.clear()
            }
            else -> sb.append(ch)
        }
    }
    out += sb.toString()
    return out
}

/** Letters-only upper-case skeleton: the Polish CSVs arrive as ISO-8859-2 read as UTF-8, so every
 * diacritic is a replacement character on the phone; the skeleton is identical either way. */
internal fun skeleton(s: String): String = s.uppercase().filter { it in 'A'..'Z' }

/**
 * Denmark, kommune level: StatBank table STRAF11 (reported offences by municipality and quarter,
 * keyless JSON-stat POST). Annual = the four quarters of the last complete year. Violence,
 * robbery, vehicle theft, bicycle theft and weapons offences map; the reference is the national
 * (000 = Hele landet) count over 5,933,000 residents.
 */
class DenmarkSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "dk-statbank"
    override val attribution = "Statistics Denmark"

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val city = nearestEuro(CITIES, req.center.lat, req.center.lng) ?: return null
        val year = req.window.end.year - 1
        for (y in listOf(year, year - 1)) {
            val body = fetcher.get(
                ENDPOINT,
                body = """{"table":"straf11","format":"JSONSTAT","variables":[{"code":"OMRÅDE","values":["${city.code}","000"]},{"code":"OVERTRÆD","values":["12","1380","1328","1339","1345","3410"]},{"code":"Tid","values":["${y}K1","${y}K2","${y}K3","${y}K4"]}]}""",
            ) ?: continue
            fromBody(body, city, y)?.let { return it }
        }
        return null
    }

    internal fun fromBody(body: String, city: EuroCity, year: Int): AreaData? {
        val root = parseObject(body) ?: return null
        val ds = (root["dataset"] as? JsonObject) ?: root
        val vals = (ds["value"] as? JsonArray)?.map { it.dbl() } ?: return null
        if (vals.size != 48) return null // [OMRADE(2), offence(6), quarter(4)]
        fun sum(om: Int, off: Int): Int? {
            var s = 0.0
            for (q in 0..3) s += vals[(om * 6 + off) * 4 + q] ?: return null
            return s.toInt()
        }
        val counts = HashMap<SafetyCategory, Int>()
        val ref = HashMap<SafetyCategory, Double>()
        fun put(cat: SafetyCategory, co: Int?, no: Int?) {
            if (co == null || no == null || no <= 0) return
            counts[cat] = co
            ref[cat] = no * 1000.0 / NATIONAL_RESIDENTS
        }
        put(SafetyCategory.VIOLENCE, sum(0, 0), sum(1, 0))
        put(SafetyCategory.ROBBERY, sum(0, 1), sum(1, 1))
        val vehC = sum(0, 2)?.let { a -> sum(0, 3)?.let { b -> a + b } }
        val vehN = sum(1, 2)?.let { a -> sum(1, 3)?.let { b -> a + b } }
        put(SafetyCategory.VEHICLE, vehC, vehN)
        put(SafetyCategory.BIKE_THEFT, sum(0, 4), sum(1, 4))
        put(SafetyCategory.WEAPONS, sum(0, 5), sum(1, 5))
        if (counts.isEmpty()) return null
        return AreaData(id, city.name, AreaUnit.MUNICIPALITY, counts, city.residents, ref, "the Danish national rate", year.toString(), counts.keys.toSet())
    }

    companion object {
        const val ENDPOINT = "https://api.statbank.dk/v1/data"
        const val NATIONAL_RESIDENTS = 5_933_000
        internal val CITIES = listOf(
            EuroCity("Copenhagen", "101", 55.6761, 12.5683, 668_000),
            EuroCity("Aarhus", "751", 56.1629, 10.2039, 361_000),
            EuroCity("Odense", "461", 55.4038, 10.4024, 208_000),
            EuroCity("Aalborg", "851", 57.0489, 9.9217, 223_000),
        )
    }
}

/**
 * Norway, kommune level: SSB table 08487 (reported offences, annual average over a two-year
 * interval, per 1,000 given). Only "Vold og mishandling" maps to a traveller category, so
 * violence is the tracked category; residents come from the count over its rate.
 */
class NorwaySource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "no-ssb"
    override val attribution = "Statistics Norway"

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val city = nearestEuro(CITIES, req.center.lat, req.center.lng) ?: return null
        val y = req.window.end.year
        for (iv in listOf("${y - 2}-${y - 1}", "${y - 3}-${y - 2}")) {
            val body = fetcher.get(
                ENDPOINT,
                body = """{"query":[{"code":"Gjerningssted","selection":{"filter":"item","values":["${city.code}","0"]}},{"code":"LovbruddKrim","selection":{"filter":"item","values":["4AAAAA-4ZZZZz"]}},{"code":"ContentsCode","selection":{"filter":"item","values":["AnmeldteLovbrudd","AnmLovbrPer1000"]}},{"code":"Tid","selection":{"filter":"item","values":["$iv"]}}],"response":{"format":"json"}}""",
            ) ?: continue
            fromRows(pxRows(body) ?: continue, city, iv)?.let { return it }
        }
        return null
    }

    internal fun fromRows(rows: List<Pair<List<String>, List<String>>>, city: EuroCity, interval: String): AreaData? {
        var n: Double? = null
        var rate: Double? = null
        var natRate: Double? = null
        for ((k, v) in rows) {
            if (k.size < 3 || v.size < 2) continue
            if (k[2] != interval) continue
            when (k[0]) {
                city.code -> {
                    n = v[0].toDoubleOrNull()
                    rate = v[1].toDoubleOrNull()
                }
                "0" -> natRate = v[1].toDoubleOrNull()
            }
        }
        val count = n?.toInt()?.takeIf { it >= 0 } ?: return null
        val residents = if (rate != null && rate > 0) (n!! / rate * 1000).toInt() else return null
        val ref = natRate?.takeIf { it > 0 } ?: return null
        return AreaData(
            id, city.name, AreaUnit.MUNICIPALITY, mapOf(SafetyCategory.VIOLENCE to count), residents,
            mapOf(SafetyCategory.VIOLENCE to ref), "the Norwegian national rate", interval, setOf(SafetyCategory.VIOLENCE),
        )
    }

    companion object {
        const val ENDPOINT = "https://data.ssb.no/api/v0/no/table/sk/sk02/lovbrudda/SBMENU11917/Anmeldt04"
        internal val CITIES = listOf(
            EuroCity("Oslo", "0301", 59.9139, 10.7522, 0),
            EuroCity("Bergen", "4601", 60.3913, 5.3221, 0),
            EuroCity("Trondheim", "5001", 63.4305, 10.3951, 0),
            EuroCity("Stavanger", "1103", 58.9700, 5.7331, 0),
        )
    }
}

/**
 * Finland, kunta level: StatFin table 13ex (offences by municipality of offence and year, keyless
 * PxWeb POST). Assault total = violence, robbery total = robbery, theft through breaking into a
 * motor vehicle plus unauthorised taking = vehicle; the national (SSS) row of the same reply is
 * the reference over 5,623,000 residents.
 */
class FinlandSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "fi-statfin"
    override val attribution = "Statistics Finland, StatFin recorded offences by municipality"

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val city = nearestEuro(CITIES, req.center.lat, req.center.lng) ?: return null
        val year = req.window.end.year - 1
        for (y in listOf(year, year - 1, year - 2)) {
            val body = fetcher.get(
                ENDPOINT,
                body = """{"query":[{"code":"timeperiod_y","selection":{"filter":"item","values":["$y"]}},{"code":"alue_23_20230101","selection":{"filter":"item","values":["${city.code}","SSS"]}},{"code":"rikokset_74_20211209","selection":{"filter":"item","values":["211T213","121T122","101T103a0103","101T103a0106"]}},{"code":"contentscode","selection":{"filter":"item","values":["rikokset_lkm"]}}],"response":{"format":"json"}}""",
            ) ?: continue
            fromRows(pxRows(body) ?: continue, city, y)?.let { return it }
        }
        return null
    }

    internal fun fromRows(rows: List<Pair<List<String>, List<String>>>, city: EuroCity, year: Int): AreaData? {
        val local = HashMap<String, Int>()
        val national = HashMap<String, Int>()
        for ((k, v) in rows) {
            if (k.size < 3 || v.isEmpty()) continue
            val n = v[0].toDoubleOrNull()?.toInt() ?: continue
            when (k[1]) {
                city.code -> local[k[2]] = n
                "SSS" -> national[k[2]] = n
            }
        }
        val counts = HashMap<SafetyCategory, Int>()
        val ref = HashMap<SafetyCategory, Double>()
        fun put(cat: SafetyCategory, vararg codes: String) {
            var c = 0
            var nn = 0
            for (code in codes) {
                c += local[code] ?: return
                nn += national[code] ?: return
            }
            if (nn <= 0) return
            counts[cat] = c
            ref[cat] = nn * 1000.0 / NATIONAL_RESIDENTS
        }
        put(SafetyCategory.VIOLENCE, "211T213")
        put(SafetyCategory.ROBBERY, "121T122")
        put(SafetyCategory.VEHICLE, "101T103a0103", "101T103a0106")
        if (counts.isEmpty()) return null
        return AreaData(id, city.name, AreaUnit.MUNICIPALITY, counts, city.residents, ref, "the Finnish national rate", year.toString(), counts.keys.toSet())
    }

    companion object {
        const val ENDPOINT = "https://pxdata.stat.fi/PxWeb/api/v1/en/StatFin/rpk/13ex.px"
        const val NATIONAL_RESIDENTS = 5_623_000
        internal val CITIES = listOf(
            EuroCity("Helsinki", "KU091", 60.1699, 24.9384, 675_000),
            EuroCity("Espoo", "KU049", 60.2055, 24.6559, 321_000),
            EuroCity("Tampere", "KU837", 61.4978, 23.7610, 255_000),
            EuroCity("Vantaa", "KU092", 60.2941, 25.0403, 248_000),
            EuroCity("Turku", "KU853", 60.4518, 22.2666, 202_000),
        )
    }
}

/**
 * Ireland, Garda division level: CSO table CJA07 (recorded crime by Garda station and year,
 * keyless JSON-stat, ~850 KB, cached a week). Station rows are summed into their division
 * (six Dublin D.M.R. divisions act as one Dublin area); attempts/threats/assaults = violence,
 * robbery/extortion = robbery, weapons/explosives = weapons. The national sum of the same reply
 * is the reference over 5,380,000 residents.
 */
class IrelandSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "ie-cso"
    override val attribution = "Central Statistics Office, Ireland"

    @Volatile private var cached: Pair<Long, String>? = null

    private suspend fun body(): String? {
        cached?.takeIf { clock() - it.first in 0 until CACHE_MS }?.let { return it.second }
        val b = fetcher.get(ENDPOINT) ?: return null
        cached = clock() to b
        return b
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val city = nearestEuro(CITIES, req.center.lat, req.center.lng) ?: return null
        val b = body() ?: return null
        return fromBody(b, city)
    }

    internal fun fromBody(body: String, city: EuroCity): AreaData? {
        val root = parseObject(body) ?: return null
        val dims = (root["dimension"] as? JsonObject) ?: return null
        fun dim(id: String): Pair<List<String>, Map<String, String>>? {
            val cat = ((dims[id] as? JsonObject)?.get("category") as? JsonObject) ?: return null
            val idx = (cat["index"] as? JsonArray)?.mapNotNull { it.str() } ?: return null
            val lab = (cat["label"] as? JsonObject)?.entries?.associate { it.key to (it.value.str() ?: "") } ?: return null
            return idx to lab
        }
        val (years, _) = dim("TLIST(A1)") ?: return null
        val (stations, labels) = dim("C03037V03742") ?: return null
        val (offences, _) = dim("C02480V03003") ?: return null
        if (years.isEmpty() || stations.isEmpty()) return null
        val sizes = (root["size"] as? JsonArray)?.mapNotNull { it.dbl()?.toInt() } ?: return null
        if (sizes.size != 4) return null
        val nY = sizes[1]
        val nS = sizes[2]
        val nO = sizes[3]
        if (nS != stations.size || nO != offences.size) return null
        val vals = (root["value"] as? JsonArray)?.map { it.dbl() } ?: return null
        val yPos = nY - 1 // latest published year
        val yLabel = years.getOrNull(yPos) ?: return null
        val want = mapOf("03" to SafetyCategory.VIOLENCE, "06" to SafetyCategory.ROBBERY, "11" to SafetyCategory.WEAPONS)
        val local = HashMap<SafetyCategory, Double>()
        val national = HashMap<SafetyCategory, Double>()
        for ((s, code) in stations.withIndex()) {
            val div = divisionOf(labels[code] ?: continue)
            for ((off, cat) in want) {
                val o = offences.indexOf(off)
                if (o < 0) continue
                val v = vals.getOrNull(((yPos) * nS + s) * nO + o) ?: continue
                national.merge(cat, v, Double::plus) // the reference sums every station
                if (div == city.code) local.merge(cat, v, Double::plus)
            }
        }
        val counts = HashMap<SafetyCategory, Int>()
        val ref = HashMap<SafetyCategory, Double>()
        for ((cat, v) in local) {
            val nv = national[cat] ?: continue
            if (nv <= 0) continue
            counts[cat] = v.toInt()
            ref[cat] = nv * 1000.0 / NATIONAL_RESIDENTS
        }
        if (counts.isEmpty()) return null
        return AreaData(id, city.name, AreaUnit.MUNICIPALITY, counts, city.residents, ref, "the Irish national rate", yLabel, counts.keys.toSet())
    }

    internal fun divisionOf(label: String): String? {
        val div = label.substringAfterLast(",").trim()
        return when {
            "D.M.R." in div -> "Dublin"
            div == "Galway Division" -> "Galway"
            div == "Limerick Division" -> "Limerick"
            div.endsWith("Cork City Division") -> "Cork"
            else -> null
        }
    }

    companion object {
        const val ENDPOINT = "https://ws.cso.ie/public/api.restful/PxStat.Data.Cube_API.ReadDataset/CJA07/JSON-stat/2.0/en"
        const val CACHE_MS = 7L * 24 * 3_600_000
        const val NATIONAL_RESIDENTS = 5_380_000
        internal val CITIES = listOf(
            EuroCity("Dublin", "Dublin", 53.3498, -6.2603, 1_458_000),
            EuroCity("Cork", "Cork", 51.8985, -8.4756, 224_000),
            EuroCity("Galway", "Galway", 53.2707, -9.0568, 277_000),
            EuroCity("Limerick", "Limerick", 52.6638, -8.6267, 209_000),
        )
    }
}

/**
 * Czechia, point level: the police crime map's public municipality feed
 * (`/api/v2/municipality/{kod}/delicts?from&to&types`, keyless, exact coordinates, timestamps).
 * The `types` filter keeps the reply to traveller-relevant tactical-statistical codes only
 * (robbery 3, theft from the person 43, motor-vehicle theft 37/38/41, bicycles 42, the violent
 * group 1/2/4-12 and weapons 84-87; checked 2026-11-30: 0 of 9,230 Prague rows hide coordinates).
 * One request covers the current 12 months; a row carrying several codes scores its most
 * traveller-relevant one (robbery first).
 */
class CzechiaSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "cz-policie"
    override val attribution = "Czech Police crime map"

    fun urlFor(code: String, from: LocalDate, to: LocalDate): String =
        "https://kriminalita.policie.gov.cz/api/v2/municipality/$code/delicts?from=$from&to=$to&types=$TYPES"

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val city = nearestEuro(CITIES, req.center.lat, req.center.lng) ?: return null
        val body = fetcher.get(urlFor(city.code, req.window.currentStart, req.window.end)) ?: return null
        val rows = (parseObject(body)?.get("data") as? JsonObject)?.get("rows") as? JsonArray ?: return null
        val records = ArrayList<CrimeRecord>()
        for (e in rows) {
            val o = e as? JsonObject ?: continue
            val lng = o["x"].dbl() ?: continue
            val lat = o["y"].dbl() ?: continue
            if (lat == 0.0 || lng == 0.0) continue
            val types = (o["types"] as? JsonArray)?.mapNotNull { it.dbl()?.toInt() } ?: continue
            val cat = catFor(types) ?: continue
            val day = isoDay(o.s("date")) ?: continue
            records += CrimeRecord(lat, lng, cat, day, isoHour(o.s("date")), cat == SafetyCategory.WEAPONS)
        }
        if (records.isEmpty()) return null
        return PointData(
            id, records, req.window.periodLabel(),
            monthsCovered = 12, priorYearCovered = false,
            currentFromDay = req.window.currentStart.toEpochDay(), tracked = TRACKED,
        )
    }

    internal fun catFor(types: List<Int>): SafetyCategory? {
        var best: SafetyCategory? = null
        var rank = 99
        for (t in types) {
            val (c, r) = when (t) {
                3 -> SafetyCategory.ROBBERY to 0
                43 -> SafetyCategory.THEFT_PERSON to 1
                37, 38, 41 -> SafetyCategory.VEHICLE to 2
                42 -> SafetyCategory.BIKE_THEFT to 3
                1, 2, 4, 5, 6, 7, 8, 9, 10, 11, 12, 98 -> SafetyCategory.VIOLENCE to 4
                84, 85, 86, 87, 105 -> SafetyCategory.WEAPONS to 5
                else -> continue
            }
            if (r < rank) {
                rank = r
                best = c
            }
        }
        return best
    }

    companion object {
        const val TYPES = "1,2,3,4,5,6,7,8,9,10,11,12,98,37,38,41,42,43,84,85,86,87,105"
        val TRACKED = setOf(
            SafetyCategory.ROBBERY, SafetyCategory.THEFT_PERSON, SafetyCategory.VEHICLE,
            SafetyCategory.BIKE_THEFT, SafetyCategory.VIOLENCE, SafetyCategory.WEAPONS,
        )
        internal val CITIES = listOf(
            EuroCity("Prague", "554782", 50.0755, 14.4378, 1_335_000),
            EuroCity("Brno", "582786", 49.1952, 16.6068, 402_000),
            EuroCity("Ostrava", "554821", 49.8209, 18.2625, 284_000),
        )
    }
}

/**
 * Poland, voivodeship level: Police Headquarters CSVs on dane.gov.pl (keyless, ~20 KB each,
 * annual to 2024): affray/battery and rape = violence, robbery/extortion = robbery, car theft =
 * vehicle. The Polska row of the same files is the reference over 37,600,000 residents.
 * The files are ISO-8859-2; units match on letter skeletons, identical under any decoding.
 */
class PolandSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "pl-police"
    override val attribution = "Polish Police Headquarters via dane.gov.pl (CC0)"

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val city = nearestEuro(CITIES, req.center.lat, req.center.lng) ?: return null
        val counts = HashMap<SafetyCategory, Int>()
        val ref = HashMap<SafetyCategory, Double>()
        var year: String? = null
        val veh = HashMap<SafetyCategory, Int>()
        val vehRef = HashMap<SafetyCategory, Double>()
        for ((url, cats) in FILES) {
            val body = fetcher.get(url) ?: return null
            val table = parseCsv(body) ?: return null
            if (year == null) year = table.year
            if (table.year != year) return null // all four files must describe the same year
            // Mazowieckie rows carry a composite suffix (Warsaw + Radom HQs): prefix match.
            val c = table.local.entries.firstOrNull { it.key.startsWith(city.code) }?.value ?: continue
            for (cat in cats) {
                val n = table.national ?: continue
                if (n <= 0) continue
                if (cat == SafetyCategory.VEHICLE) {
                    veh.merge(cat, c, Int::plus)
                    vehRef.merge(cat, n.toDouble(), Double::plus)
                } else {
                    counts.merge(cat, c, Int::plus)
                    ref.merge(cat, n.toDouble(), Double::plus)
                }
            }
        }
        for ((cat, c) in veh) {
            counts[cat] = c
            ref[cat] = vehRef.getValue(cat) * 1000.0 / NATIONAL_RESIDENTS
        }
        for ((cat, n) in ref) {
            if (cat !in veh) ref[cat] = n * 1000.0 / NATIONAL_RESIDENTS
        }
        if (counts.isEmpty() || year == null) return null
        return AreaData(id, city.name, AreaUnit.MUNICIPALITY, counts, city.residents, ref, "the Polish national rate", year, counts.keys.toSet())
    }

    internal class Table(val year: String, val local: Map<String, Int>, val national: Int?)

    internal fun parseCsv(body: String): Table? {
        var year: String? = null
        var national: Int? = null
        val local = HashMap<String, Int>()
        for (line in body.lineSequence()) {
            val p = splitCsv(line, ';')
            if (p.size < 3 || p[1].trim().firstOrNull()?.isDigit() != true) continue
            val y = p[1].trim()
            if (year == null) year = y
            if (y != year) continue // newest year block only (files list years newest first)
            val n = p[2].replace(" ", "").replace(",", ".").toDoubleOrNull()?.toInt() ?: continue
            val u = skeleton(p[0]).removePrefix("WOJ")
            if (u == "POLSKA") {
                if (national == null) national = n
            } else {
                if (u !in local) local[u] = n
            }
        }
        if (year == null) return null
        return Table(year, local, national)
    }

    companion object {
        const val NATIONAL_RESIDENTS = 37_600_000
        // (stable download URLs; files hold every year 1999-2024, newest block first)
        val FILES: List<Pair<String, List<SafetyCategory>>> = listOf(
            "https://api.dane.gov.pl/resources/1160427,przestepstwa-bojka-i-pobicie-wg-jednostek-podziau-administracyjnego-kraju-przestepstwa-stwierdzone-przestepstwa-wykryte-wykrycia/file" to listOf(SafetyCategory.VIOLENCE),
            "https://api.dane.gov.pl/resources/1160450,zgwacenie-wg-jednostek-podziau-administracyjnego-kraju-przestepstwa-stwierdzone-przestepstwa-wykryte-wykrycia/file" to listOf(SafetyCategory.VIOLENCE),
            "https://api.dane.gov.pl/resources/1160444,rozboj-kradziez-rozbojnicza-i-wymuszenie-rozbojnicze-wg-jednostek-podziau-administracyjnego-kraju-przestepstwa-stwierdzone-przestepstwa-wykryte-wykrycia/file" to listOf(SafetyCategory.ROBBERY),
            "https://api.dane.gov.pl/resources/1160434,kradziez-samochodu-wg-jednostek-podziau-administracyjnego-kraju-przestepstwa-stwierdzone-przestepstwa-wykryte-wykrycia/file" to listOf(SafetyCategory.VEHICLE),
        )
        // skeleton keys: letter-only upper case of the voivodeship name ("WOJ." stripped)
        internal val CITIES = listOf(
            EuroCity("the Mazowieckie region", "MAZOWIECKIE", 52.2297, 21.0122, 5_510_000),
            EuroCity("the Małopolskie region", "MAOPOLSKIE", 50.0647, 19.9450, 3_429_000),
            EuroCity("the Pomorskie region", "POMORSKIE", 54.3520, 18.6466, 2_359_000),
            EuroCity("the Dolnośląskie region", "DOLNOLSKIE", 51.1079, 17.0385, 2_886_000),
            EuroCity("the Wielkopolskie region", "WIELKOPOLSKIE", 52.4084, 16.9336, 3_489_000),
            EuroCity("the Łódzkie region", "DZKIE", 51.7592, 19.4560, 2_357_000),
            EuroCity("the Śląskie region", "LSKIE", 50.2649, 19.0238, 4_321_000),
        )
    }
}

/**
 * Zurich, municipality level: the cantonal statistics office's PKS Gemeinden CSV (keyless,
 * ~900 KB, cached a week; years to 2025). Zurich city's twelve Stadtkreise are summed; "Total
 * gegen Leib und Leben" plus "Total gegen sexuelle Integrität" = violence. The cantonal
 * reference (2024: 8,393 over 1,606,000 residents = 5.226/1,000, summed from the Bezirke table
 * the same night) is fixed like the French national rates.
 */
class ZurichSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) : SafetySource {
    override val id = "ch-zh"
    override val attribution = "Canton of Zurich police statistics"

    @Volatile private var cached: Pair<Long, String>? = null

    private suspend fun body(): String? {
        cached?.takeIf { clock() - it.first in 0 until CACHE_MS }?.let { return it.second }
        val b = fetcher.get(ENDPOINT) ?: return null
        cached = clock() to b
        return b
    }

    override suspend fun load(req: SafetyRequest): SafetyData? {
        if (nearestEuro(CITIES, req.center.lat, req.center.lng) == null) return null
        val b = body() ?: return null
        return fromCsv(b)
    }

    internal fun fromCsv(body: String): AreaData? {
        var year = ""
        var count = 0
        val pops = HashMap<String, Int>()
        for (line in body.lineSequence()) {
            val p = splitCsv(line, ',')
            if (p.size < 14 || p[0].firstOrNull()?.isDigit() != true) continue
            // Filter and parse first: a newer year on a non-Zürich (or non-matching) row must
            // not wipe the latest complete Zürich year, and a row whose population is blank
            // must not add its crimes while excluding its residents.
            if (p[2] != "Zürich" || !p[4].startsWith("Kreis")) continue
            if (p[8] != "Total gegen Leib und Leben" && p[8] != "Total gegen sexuelle Integrität") continue
            val c = p[9].toIntOrNull() ?: continue
            val pop = p[12].toIntOrNull() ?: continue
            if (p[0] > year) {
                year = p[0]
                count = 0
                pops.clear()
            }
            if (p[0] != year) continue
            count += c
            pops.putIfAbsent(p[4], pop)
        }
        val residents = pops.values.sum()
        if (year.isEmpty() || count <= 0 || residents <= 0) return null
        return AreaData(
            id, "Zurich", AreaUnit.MUNICIPALITY, mapOf(SafetyCategory.VIOLENCE to count), residents,
            mapOf(SafetyCategory.VIOLENCE to CANTON_PER_1000), "the cantonal rate", year, setOf(SafetyCategory.VIOLENCE),
        )
    }

    companion object {
        const val ENDPOINT = "https://daten.statistik.zh.ch/ogd/daten/ressourcen/KTZH_00001202_00003600.csv"
        const val CACHE_MS = 7L * 24 * 3_600_000
        const val CANTON_PER_1000 = 5.226
        internal val CITIES = listOf(EuroCity("Zurich", "261", 47.3769, 8.5417, 435_000))
    }
}

/**
 * Basel, municipality level: the canton's Opendatasoft records API (keyless; one filtered
 * request for the latest year: `gemeinde="Basel"`, ~53 rows). Exact article rows map:
 * Art. 140 = robbery; pickpocketing and bag-snatching = theft from the person; motor-vehicle
 * thefts split into bicycles and other vehicles; violent and sexual offences = violence.
 * "Total ..." aggregate rows are skipped (they would double-count). The cantonal reference
 * (2024 city + Riehen + Bettingen totals: violence 2,660, vehicle 2,740, person theft 582,
 * bicycle theft 3,366, robbery 137 over 208,000 residents, read the same night) is fixed.
 */
class BaselSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "ch-bs"
    override val attribution = "Canton of Basel-Stadt police statistics"

    override suspend fun load(req: SafetyRequest): SafetyData? {
        if (nearestEuro(CITIES, req.center.lat, req.center.lng) == null) return null
        val year = req.window.end.year - 1
        for (y in listOf(year, year - 1)) {
            val body = fetcher.get(
                "https://data.bs.ch/api/v2/catalog/datasets/100508/records?where=" +
                    enc("gemeinde=\"Basel\" and jahr=date'$y-01-01'") + "&limit=100",
            ) ?: continue
            fromBody(body, y)?.let { return it }
        }
        return null
    }

    internal fun fromBody(body: String, year: Int): AreaData? {
        val recs = (parseObject(body) ?: return null)["records"] as? JsonArray ?: return null
        if (recs.isEmpty()) return null
        val counts = HashMap<SafetyCategory, Int>()
        for (e in recs) {
            val f = ((e as? JsonObject)?.get("record") as? JsonObject)?.get("fields") as? JsonObject ?: continue
            if ((f.s("jahr") ?: "").take(4) != year.toString()) continue
            val cat = baselCat(f.s("strafartikel") ?: "", f.s("straftaten") ?: "") ?: continue
            counts.merge(cat, f["anzahl_total"].dbl()?.toInt() ?: continue, Int::plus)
        }
        if (counts.isEmpty()) return null
        return AreaData(id, "Basel", AreaUnit.MUNICIPALITY, counts, CITY_RESIDENTS, CANTON_PER_1000, "the cantonal rate", year.toString(), counts.keys.toSet())
    }

    internal fun baselCat(artikel: String, text: String): SafetyCategory? {
        if (text.startsWith("Total ")) return null
        if (artikel == "Art. 140") return SafetyCategory.ROBBERY
        if (text == "Taschendiebstahl" || text == "Entreissdiebstahl") return SafetyCategory.THEFT_PERSON
        if (text.startsWith("Fahrzeugdiebstahl")) return if ("Fahrr" in text) SafetyCategory.BIKE_THEFT else SafetyCategory.VEHICLE
        if (VIOLENCE_KEYS.any { it in text }) return SafetyCategory.VIOLENCE
        return null
    }

    companion object {
        const val CITY_RESIDENTS = 176_000
        val CANTON_PER_1000: Map<SafetyCategory, Double> = mapOf(
            SafetyCategory.VIOLENCE to 12.79,
            SafetyCategory.VEHICLE to 13.17,
            SafetyCategory.THEFT_PERSON to 2.80,
            SafetyCategory.BIKE_THEFT to 16.18,
            SafetyCategory.ROBBERY to 0.66,
        )
        val VIOLENCE_KEYS = listOf(
            "Tötung", "Körperverletzung", "Tätlichkeiten", "Raufhandel", "Angriff", "Nötigung",
            "Vergewaltigung", "Drohung", "sexuell", "Sexuelle", "Beamte", "Gefährdung",
            "Menschenhandel", "Freiheitsberaubung", "Entführung",
        )
        internal val CITIES = listOf(EuroCity("Basel", "Basel", 47.5596, 7.5886, CITY_RESIDENTS))
    }
}
