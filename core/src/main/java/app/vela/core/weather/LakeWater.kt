package app.vela.core.weather

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One water temperature for a lake or fjord place, from a regional source:
 * the value, who said it, when it was observed (or the model step it is for)
 * and where it was taken (station, grid cell or model cell).
 */
data class LakeReading(
    val waterC: Double,
    val source: String,
    val observedAtMs: Long,
    val lat: Double,
    val lng: Double,
    val detail: String? = null,
)

/** One step of a source's lookup: a reading, or the next URL to ask (SYKE needs two). */
class LakeStep(val reading: LakeReading? = null, val nextUrl: String? = null)

/** What the chain found, and whether every request it made got an answer (a failed
 *  request must not be cached as "no reading"). */
class LakeOutcome(val reading: LakeReading?, val complete: Boolean)

/**
 * A keyless regional water-temperature source: point in, reading out. A source
 * is only asked inside its [covers] area; [parse] gets every reply so far.
 */
interface LakeWaterSource {
    val name: String
    fun covers(lat: Double, lng: Double): Boolean
    fun firstUrl(lat: Double, lng: Double, nowMs: Long): String
    fun parse(replies: List<String>, lat: Double, lng: Double, nowMs: Long): LakeStep
}

/**
 * The lake/fjord chain behind the sea row: asked only when the sea source has no
 * value. At most [MAX_REQUESTS] requests per place open; a reading is accepted
 * only when plausible, at most [MAX_AGE_MS] old, and within [MAX_KM] of the place.
 */
object LakeChain {
    const val MAX_REQUESTS = 2
    const val MAX_AGE_MS = 3 * 24 * 3600 * 1000L
    const val MAX_KM = 15.0
    const val DAY_MS = 24 * 3600 * 1000L

    /** Nearest-first priority: models of named lakes, national station feeds, then grids and buoys. */
    val sources: List<LakeWaterSource> = listOf(
        AlplakesSource, SykeSource, MetNorwaySource, GlerlSource, CoopsSource, GeoMetMarineSource, UsgsSource, NdbcSource, CoastWatchErddapSource,
    )

    suspend fun resolve(lat: Double, lng: Double, nowMs: Long, fetch: suspend (String) -> String?): LakeOutcome {
        var used = 0
        var complete = true
        for (s in sources) {
            if (used >= MAX_REQUESTS) break
            if (!s.covers(lat, lng)) continue
            val replies = ArrayList<String>()
            var url: String? = s.firstUrl(lat, lng, nowMs)
            while (url != null && used < MAX_REQUESTS) {
                used++
                val body = fetch(url)
                if (body == null) { complete = false; break }
                replies += body
                val step = runCatching { s.parse(replies, lat, lng, nowMs) }.getOrNull() ?: break
                step.reading?.takeIf { accept(it, lat, lng, nowMs) }?.let { return LakeOutcome(it, true) }
                url = step.nextUrl
            }
        }
        return LakeOutcome(null, complete)
    }

    /** Plausible for the latitude, fresh enough, and near the place. */
    fun accept(r: LakeReading, lat: Double, lng: Double, nowMs: Long): Boolean {
        val hi = if (kotlin.math.abs(lat) >= 55) 26.0 else if (kotlin.math.abs(lat) >= 35) 32.0 else 36.0
        if (!r.waterC.isFinite() || r.waterC < -0.5 || r.waterC > hi) return false
        if (nowMs - r.observedAtMs > MAX_AGE_MS || r.observedAtMs - nowMs > 6 * 3600 * 1000L) return false
        return distKm(lat, lng, r.lat, r.lng) <= MAX_KM
    }

    fun distKm(lat: Double, lng: Double, lat2: Double, lng2: Double): Double =
        LatLng(lat, lng).distanceTo(LatLng(lat2, lng2)) / 1000.0

    /** True when the reading is older than a day and the row must carry its date. */
    fun isDated(observedAtMs: Long, nowMs: Long): Boolean = nowMs - observedAtMs > DAY_MS

    /** "Nov 29" for the dated row, in US English. */
    fun dateLabel(observedAtMs: Long, zone: java.time.ZoneId = ZoneOffset.UTC): String =
        DateTimeFormatter.ofPattern("MMM d", Locale.US).format(Instant.ofEpochMilli(observedAtMs).atZone(zone))

    /** The expanded row's source line: who, which station, how far. */
    fun sourceLine(r: LakeReading, placeLat: Double, placeLng: Double): String {
        val km = Math.round(distKm(placeLat, placeLng, r.lat, r.lng)).toInt()
        if (r.source == AlplakesSource.name) return "Lake conditions from Alplakes (Eawag), modeled for this lake."
        return buildString {
            append(r.source)
            r.detail?.let { append(", ").append(it) }
            if (km >= 2) append(", about ").append(km).append(" km away")
        }
    }

    fun asConditions(r: LakeReading, placeLat: Double, placeLng: Double): SeaConditions = SeaConditions(
        waterC = r.waterC, waterMinC = null, waterMaxC = null,
        waveM = null, wavePeriodS = null, swellM = null, swellPeriodS = null,
        cellLat = r.lat, cellLng = r.lng,
        sourceLine = sourceLine(r, placeLat, placeLng), observedAtMs = r.observedAtMs,
    )
}

// ---------------------------------------------------------------- shared helpers

private fun parseObj(s: String): JsonObject? =
    runCatching { Json.parseToJsonElement(s) as? JsonObject }.getOrNull()

private fun JsonObject.dbl(key: String): Double? =
    (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

private fun isoMs(s: String): Long? =
    runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()

private fun utc(nowMs: Long, pattern: String): String =
    DateTimeFormatter.ofPattern(pattern, Locale.US).withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(nowMs))

private fun inBox(lat: Double, lng: Double, s: Double, n: Double, w: Double, e: Double) =
    lat in s..n && lng in w..e

// ---------------------------------------------------------------- Alplakes (Eawag)

/**
 * Eawag Alplakes: simulated surface temperature (0.5 m) for named alpine lakes
 * at `alplakes-api.eawag.ch/simulations/point/{model}/{lake}/{from}/{to}/0.5/{lat}/{lng}`.
 * Each lake carries the model that matched measurements (Zurich: MITgcm; the
 * Delft3D Zurich run read 2 C warm against the water police station). The
 * reply's own `distance` (m to the nearest grid cell) rejects shore places that
 * only sit inside the lake's box.
 */
object AlplakesSource : LakeWaterSource {
    override val name = "Alplakes (Eawag), lake model"
    private const val MAX_CELL_M = 1500.0

    private class Lake(val id: String, val model: String, val s: Double, val n: Double, val w: Double, val e: Double)

    private val LAKES = listOf(
        Lake("geneva", "delft3d-flow", 46.18, 46.54, 6.14, 7.07),
        Lake("zurich", "mitgcm", 47.16, 47.37, 8.52, 8.99),
        Lake("zug", "mitgcm", 47.08, 47.20, 8.42, 8.56),
        Lake("neuchatel", "mitgcm", 46.80, 47.05, 6.45, 6.96),
        Lake("biel", "delft3d-flow", 47.04, 47.17, 7.05, 7.25),
        Lake("murten", "delft3d-flow", 46.89, 46.96, 7.04, 7.14),
        Lake("joux", "delft3d-flow", 46.58, 46.71, 6.20, 6.36),
        Lake("lugano", "delft3d-flow", 45.82, 46.05, 8.78, 9.10),
        Lake("garda", "delft3d-flow", 45.43, 45.90, 10.51, 10.81),
        Lake("hallwil", "delft3d-flow", 47.25, 47.36, 8.17, 8.23),
        Lake("greifensee", "delft3d-flow", 47.32, 47.38, 8.64, 8.71),
        Lake("ageri", "delft3d-flow", 47.09, 47.16, 8.59, 8.69),
        Lake("stmoritz", "delft3d-flow", 46.47, 46.51, 9.79, 9.85),
        Lake("annecy", "delft3d-flow", 45.78, 45.93, 6.10, 6.23),
        Lake("bourget", "delft3d-flow", 45.63, 45.80, 5.83, 5.90),
    )

    private fun lakeFor(lat: Double, lng: Double) = LAKES.firstOrNull { inBox(lat, lng, it.s, it.n, it.w, it.e) }

    override fun covers(lat: Double, lng: Double) = lakeFor(lat, lng) != null

    override fun firstUrl(lat: Double, lng: Double, nowMs: Long): String {
        val l = lakeFor(lat, lng)!!
        val from = utc(nowMs - 4 * 3600_000L, "yyyyMMddHHmm")
        val to = utc(nowMs + 4 * 3600_000L, "yyyyMMddHHmm")
        val ll = String.format(Locale.US, "%.4f/%.4f", lat, lng)
        return "https://alplakes-api.eawag.ch/simulations/point/${l.model}/${l.id}/$from/$to/0.5/$ll"
    }

    override fun parse(replies: List<String>, lat: Double, lng: Double, nowMs: Long): LakeStep {
        val root = parseObj(replies.last()) ?: return LakeStep()
        val cellM = (root["distance"] as? JsonObject)?.dbl("data") ?: return LakeStep()
        if (cellM > MAX_CELL_M) return LakeStep()
        val times = (root["time"] as? JsonArray) ?: return LakeStep()
        val temps = (((root["variables"] as? JsonObject)?.get("temperature") as? JsonObject)?.get("data") as? JsonArray)
            ?: return LakeStep()
        var best = -1
        var bestMs = Long.MIN_VALUE
        for (i in 0 until minOf(times.size, temps.size)) {
            val ms = isoMs((times[i] as? JsonPrimitive)?.content ?: continue) ?: continue
            if (ms <= nowMs && ms > bestMs && (temps[i] as? JsonPrimitive)?.doubleOrNull != null) { best = i; bestMs = ms }
        }
        if (best < 0) return LakeStep()
        val t = (temps[best] as JsonPrimitive).doubleOrNull ?: return LakeStep()
        return LakeStep(LakeReading(t, name, bestMs, root.dbl("lat") ?: lat, root.dbl("lng") ?: lng))
    }
}

// ---------------------------------------------------------------- SYKE (Finland)

/**
 * Finnish Environment Institute (SYKE) open hydrology API: daily surface water
 * temperature at lake stations (`LampoPintavesi`), then the station coordinates
 * (`Paikka`, degrees/minutes/seconds as a six-digit string). Two requests.
 */
object SykeSource : LakeWaterSource {
    override val name = "SYKE (Finnish Environment Institute)"
    private const val BASE = "https://rajapinnat.ymparisto.fi/api/Hydrologiarajapinta/1.1/odata/"

    override fun covers(lat: Double, lng: Double) = inBox(lat, lng, 59.5, 70.2, 19.0, 31.8)

    override fun firstUrl(lat: Double, lng: Double, nowMs: Long): String =
        BASE + "LampoPintavesi?\$filter=Aika%20ge%20datetime'" + utc(nowMs - 3 * 24 * 3600_000L, "yyyy-MM-dd") +
            "T00:00:00'&\$orderby=Aika%20desc"

    private fun dms(s: String): Double? {
        val t = s.trim()
        if (t.length < 5 || !t.all { it.isDigit() }) return null
        return t.dropLast(4).toInt() + t.takeLast(4).take(2).toInt() / 60.0 + t.takeLast(2).toInt() / 3600.0
    }

    override fun parse(replies: List<String>, lat: Double, lng: Double, nowMs: Long): LakeStep {
        val rows = (parseObj(replies[0])?.get("value") as? JsonArray) ?: return LakeStep()
        // Rows come newest first: the first row per station is its latest day.
        val latest = LinkedHashMap<Long, Pair<String, Double>>()
        for (r in rows) {
            val o = r as? JsonObject ?: continue
            val id = (o["Paikka_Id"] as? JsonPrimitive)?.content?.toLongOrNull() ?: continue
            val v = (o["Arvo"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: continue
            val at = (o["Aika"] as? JsonPrimitive)?.content ?: continue
            latest.putIfAbsent(id, at to v)
        }
        if (latest.isEmpty()) return LakeStep()
        if (replies.size == 1) {
            val filter = latest.keys.joinToString("%20or%20") { "Paikka_Id%20eq%20$it" }
            return LakeStep(nextUrl = BASE + "Paikka?\$select=Paikka_Id,Nimi,KoordLat,KoordLong&\$filter=" + filter)
        }
        val stations = (parseObj(replies[1])?.get("value") as? JsonArray) ?: return LakeStep()
        var best: LakeReading? = null
        var bestKm = Double.MAX_VALUE
        for (s in stations) {
            val o = s as? JsonObject ?: continue
            val id = (o["Paikka_Id"] as? JsonPrimitive)?.content?.toLongOrNull() ?: continue
            val (at, v) = latest[id] ?: continue
            val sLat = dms((o["KoordLat"] as? JsonPrimitive)?.content ?: continue) ?: continue
            val sLng = dms((o["KoordLong"] as? JsonPrimitive)?.content ?: continue) ?: continue
            val ms = runCatching { LocalDateTime.parse(at).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull() ?: continue
            val km = LakeChain.distKm(lat, lng, sLat, sLng)
            if (km < bestKm) {
                bestKm = km
                best = LakeReading(v, name, ms, sLat, sLng, (o["Nimi"] as? JsonPrimitive)?.content?.trim())
            }
        }
        return LakeStep(best)
    }
}

// ---------------------------------------------------------------- MET Norway

/** MET Norway Oceanforecast: sea water temperature in fjords and Nordic coasts (needs the app's descriptive User-Agent). */
object MetNorwaySource : LakeWaterSource {
    override val name = "MET Norway ocean forecast"

    override fun covers(lat: Double, lng: Double) = inBox(lat, lng, 55.0, 72.0, 3.0, 32.0)

    override fun firstUrl(lat: Double, lng: Double, nowMs: Long): String =
        String.format(Locale.US, "https://api.met.no/weatherapi/oceanforecast/2.0/complete?lat=%.2f&lon=%.2f", lat, lng)

    override fun parse(replies: List<String>, lat: Double, lng: Double, nowMs: Long): LakeStep {
        val root = parseObj(replies.last()) ?: return LakeStep()
        val series = (root["properties"] as? JsonObject)?.get("timeseries") as? JsonArray ?: return LakeStep()
        var bestMs = Long.MIN_VALUE
        var bestT: Double? = null
        for (e in series) {
            val o = e as? JsonObject ?: continue
            val ms = isoMs((o["time"] as? JsonPrimitive)?.content ?: continue) ?: continue
            val t = (((o["data"] as? JsonObject)?.get("instant") as? JsonObject)?.get("details") as? JsonObject)
                ?.dbl("sea_water_temperature") ?: continue
            if (ms <= nowMs && ms > bestMs) { bestMs = ms; bestT = t }
        }
        val t = bestT ?: return LakeStep()
        val c = (root["geometry"] as? JsonObject)?.get("coordinates") as? JsonArray ?: return LakeStep()
        val cLng = (c.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return LakeStep()
        val cLat = (c.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return LakeStep()
        return LakeStep(LakeReading(t, name, bestMs, cLat, cLng))
    }
}

// ---------------------------------------------------------------- NOAA GLERL (Great Lakes)

/**
 * NOAA GLERL CoastWatch ERDDAP, `GLSEA_ACSPO_GCS` (daily satellite surface
 * temperature of the Great Lakes, ~1.5 km cells): one point-box query around
 * the place, nearest cell with a value (cloud and ice cells are NaN).
 */
object GlerlSource : LakeWaterSource {
    override val name = "NOAA GLERL Great Lakes surface temperature"

    override fun covers(lat: Double, lng: Double) = inBox(lat, lng, 41.3, 49.2, -92.2, -75.9)

    override fun firstUrl(lat: Double, lng: Double, nowMs: Long): String {
        fun r(v: Double) = String.format(Locale.US, "%.4f", v)
        return "https://apps.glerl.noaa.gov/erddap/griddap/GLSEA_ACSPO_GCS.csv?sst%5B(last)%5D" +
            "%5B(${r(lat - 0.05)}):(${r(lat + 0.05)})%5D%5B(${r(lng - 0.07)}):(${r(lng + 0.07)})%5D"
    }

    override fun parse(replies: List<String>, lat: Double, lng: Double, nowMs: Long): LakeStep {
        var best: LakeReading? = null
        var bestKm = Double.MAX_VALUE
        for (line in replies.last().lineSequence().drop(2)) {
            val p = line.split(',')
            if (p.size < 4) continue
            val t = p[3].trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: continue
            val cLat = p[1].toDoubleOrNull() ?: continue
            val cLng = p[2].toDoubleOrNull() ?: continue
            val ms = isoMs(p[0].trim()) ?: continue
            val km = LakeChain.distKm(lat, lng, cLat, cLng)
            if (km < bestKm) { bestKm = km; best = LakeReading(t, name, ms, cLat, cLng) }
        }
        return LakeStep(best)
    }
}

// ---------------------------------------------------------------- USGS water services

/** USGS instantaneous values, parameter 00010 (water temperature) at lake-type sites in a box around the place. */
object UsgsSource : LakeWaterSource {
    override val name = "USGS water services"

    override fun covers(lat: Double, lng: Double) =
        inBox(lat, lng, 24.3, 49.6, -125.0, -66.8) || inBox(lat, lng, 51.0, 71.6, -170.0, -129.9) ||
            inBox(lat, lng, 18.8, 22.4, -160.7, -154.7) || inBox(lat, lng, 17.8, 18.6, -67.4, -65.2)

    override fun firstUrl(lat: Double, lng: Double, nowMs: Long): String {
        val dLat = 0.14
        val dLng = 0.14 / kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.2)
        fun r(v: Double) = String.format(Locale.US, "%.4f", v)
        return "https://waterservices.usgs.gov/nwis/iv/?format=json&parameterCd=00010&siteType=LK&siteStatus=active" +
            "&bBox=${r(lng - dLng)},${r(lat - dLat)},${r(lng + dLng)},${r(lat + dLat)}"
    }

    override fun parse(replies: List<String>, lat: Double, lng: Double, nowMs: Long): LakeStep {
        val series = (parseObj(replies.last())?.get("value") as? JsonObject)?.get("timeSeries") as? JsonArray
            ?: return LakeStep()
        var best: LakeReading? = null
        var bestKm = Double.MAX_VALUE
        for (e in series) {
            val o = e as? JsonObject ?: continue
            val src = o["sourceInfo"] as? JsonObject ?: continue
            val geo = (src["geoLocation"] as? JsonObject)?.get("geogLocation") as? JsonObject ?: continue
            val sLat = geo.dbl("latitude") ?: continue
            val sLng = geo.dbl("longitude") ?: continue
            val vals = ((o["values"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("value") as? JsonArray ?: continue
            val last = vals.lastOrNull() as? JsonObject ?: continue
            val t = (last["value"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: continue
            val ms = isoMs((last["dateTime"] as? JsonPrimitive)?.content ?: continue) ?: continue
            val km = LakeChain.distKm(lat, lng, sLat, sLng)
            if (km < bestKm) {
                bestKm = km
                best = LakeReading(t, name, ms, sLat, sLng, (src["siteName"] as? JsonPrimitive)?.content?.trim())
            }
        }
        return LakeStep(best)
    }
}

// ---------------------------------------------------------------- NOAA NDBC

/** NOAA National Data Buoy Center latest observations (one shared text file): nearest buoy or coastal station with a water temperature. */
object NdbcSource : LakeWaterSource {
    override val name = "NOAA NDBC buoy"
    private const val WTMP = 18

    override fun covers(lat: Double, lng: Double) = UsgsSource.covers(lat, lng)

    override fun firstUrl(lat: Double, lng: Double, nowMs: Long) = "https://www.ndbc.noaa.gov/data/latest_obs/latest_obs.txt"

    override fun parse(replies: List<String>, lat: Double, lng: Double, nowMs: Long): LakeStep {
        var best: LakeReading? = null
        var bestKm = Double.MAX_VALUE
        for (line in replies.last().lineSequence()) {
            if (line.startsWith("#") || line.isBlank()) continue
            val p = line.trim().split(Regex("\\s+"))
            if (p.size <= WTMP) continue
            val t = p[WTMP].toDoubleOrNull() ?: continue
            val sLat = p[1].toDoubleOrNull() ?: continue
            val sLng = p[2].toDoubleOrNull() ?: continue
            val ms = runCatching {
                LocalDateTime.of(p[3].toInt(), p[4].toInt(), p[5].toInt(), p[6].toInt(), p[7].toInt())
                    .toInstant(ZoneOffset.UTC).toEpochMilli()
            }.getOrNull() ?: continue
            val km = LakeChain.distKm(lat, lng, sLat, sLng)
            if (km < bestKm) { bestKm = km; best = LakeReading(t, name, ms, sLat, sLng, "station ${p[0]}") }
        }
        return LakeStep(best)
    }
}

// ---------------------------------------------------------------- NOAA CO-OPS

/** NOAA CO-OPS live coastal & Great Lakes water temperature stations (235 stations, 2-step: station directory then latest reading). */
object CoopsSource : LakeWaterSource {
    override val name = "NOAA CO-OPS"
    private const val STATIONS_URL = "https://api.tidesandcurrents.noaa.gov/mdapi/prod/webapi/stations.json?type=watertemp"

    override fun covers(lat: Double, lng: Double) = lat in 17.0..72.0 && lng in -180.0..-64.0

    override fun firstUrl(lat: Double, lng: Double, nowMs: Long) = STATIONS_URL

    override fun parse(replies: List<String>, lat: Double, lng: Double, nowMs: Long): LakeStep {
        if (replies.size == 1) {
            val root = runCatching { Json.parseToJsonElement(replies[0]) as? JsonObject }.getOrNull() ?: return LakeStep()
            val stations = root["stations"] as? JsonArray ?: return LakeStep()
            var bestId: String? = null
            var bestKm = LakeChain.MAX_KM + 5.0
            for (el in stations) {
                val o = el as? JsonObject ?: continue
                val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: continue
                val sLat = (o["lat"] as? JsonPrimitive)?.doubleOrNull ?: continue
                val sLng = (o["lng"] as? JsonPrimitive)?.doubleOrNull ?: continue
                val km = LakeChain.distKm(lat, lng, sLat, sLng)
                if (km < bestKm) { bestKm = km; bestId = id }
            }
            val next = bestId?.let {
                "https://api.tidesandcurrents.noaa.gov/api/prod/datagetter?date=latest&station=$it&product=water_temperature&units=metric&time_zone=gmt&format=json"
            }
            return LakeStep(nextUrl = next)
        }
        val root = runCatching { Json.parseToJsonElement(replies.last()) as? JsonObject }.getOrNull() ?: return LakeStep()
        val meta = root["metadata"] as? JsonObject
        val sLat = (meta?.get("lat") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: lat
        val sLng = (meta?.get("lon") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: lng
        val stName = (meta?.get("name") as? JsonPrimitive)?.contentOrNull
        val row = (root["data"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return LakeStep()
        val v = (row["v"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: return LakeStep()
        val tStr = (row["t"] as? JsonPrimitive)?.contentOrNull ?: return LakeStep()
        val ms = runCatching {
            val parts = tStr.trim().split(" ", "-", ":")
            LocalDateTime.of(parts[0].toInt(), parts[1].toInt(), parts[2].toInt(), parts[3].toInt(), parts[4].toInt())
                .toInstant(ZoneOffset.UTC).toEpochMilli()
        }.getOrNull() ?: nowMs
        return LakeStep(LakeReading(v, name, ms, sLat, sLng, stName))
    }
}

// ---------------------------------------------------------------- Environment Canada MSC GeoMet

/** Environment Canada MSC GeoMet marine realtime observations (Canadian coasts and Great Lakes). */
object GeoMetMarineSource : LakeWaterSource {
    override val name = "Environment Canada Marine"

    override fun covers(lat: Double, lng: Double) = lat in 41.5..75.0 && lng in -142.0..-52.0

    override fun firstUrl(lat: Double, lng: Double, nowMs: Long): String {
        val d = 0.25
        return String.format(
            Locale.US,
            "https://api.weather.gc.ca/collections/marineweather-realtime/items?f=json&limit=20&bbox=%.3f,%.3f,%.3f,%.3f",
            lng - d, lat - d, lng + d, lat + d,
        )
    }

    override fun parse(replies: List<String>, lat: Double, lng: Double, nowMs: Long): LakeStep {
        val root = runCatching { Json.parseToJsonElement(replies.last()) as? JsonObject }.getOrNull() ?: return LakeStep()
        val features = root["features"] as? JsonArray ?: return LakeStep()
        var best: LakeReading? = null
        var bestKm = Double.MAX_VALUE
        for (el in features) {
            val f = el as? JsonObject ?: continue
            val props = f["properties"] as? JsonObject ?: continue
            val temp = ((props["sea_surface_temperature"] ?: props["water_temperature"]) as? JsonPrimitive)?.doubleOrNull ?: continue
            val coords = ((f["geometry"] as? JsonObject)?.get("coordinates") as? JsonArray) ?: continue
            val sLng = (coords.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: continue
            val sLat = (coords.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: continue
            val station = (props["station_name"] as? JsonPrimitive)?.contentOrNull
            val obsStr = (props["observation_datetime"] as? JsonPrimitive)?.contentOrNull
            val ms = obsStr?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: nowMs
            val km = LakeChain.distKm(lat, lng, sLat, sLng)
            if (km < bestKm) { bestKm = km; best = LakeReading(temp, name, ms, sLat, sLng, station) }
        }
        return LakeStep(best)
    }
}

// ---------------------------------------------------------------- NOAA CoastWatch Global ERDDAP

/** NOAA CoastWatch ACSPO global satellite sea-surface temperature (2 km daily near-real-time ERDDAP grid). */
object CoastWatchErddapSource : LakeWaterSource {
    override val name = "NOAA CoastWatch SST"

    override fun covers(lat: Double, lng: Double) = lat in 17.0..72.0 && lng in -180.0..-52.0

    override fun firstUrl(lat: Double, lng: Double, nowMs: Long): String = String.format(
        Locale.US,
        "https://cwcgom.aoml.noaa.gov/erddap/griddap/noaacwLEOACSPOSSTL3SnrtCDaily.csv?sea_surface_temperature%%5B(last)%%5D%%5B(%.3f):(%.3f)%%5D%%5B(%.3f):(%.3f)%%5D",
        lat, lat, lng, lng,
    )

    override fun parse(replies: List<String>, lat: Double, lng: Double, nowMs: Long): LakeStep {
        val lines = replies.last().lineSequence().drop(2) // header + units
        for (line in lines) {
            val p = line.split(",")
            if (p.size < 4) continue
            val t = p[3].trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: continue
            val sLat = p[1].trim().toDoubleOrNull() ?: lat
            val sLng = p[2].trim().toDoubleOrNull() ?: lng
            val ms = runCatching { java.time.Instant.parse(p[0].trim()).toEpochMilli() }.getOrNull() ?: nowMs
            return LakeStep(LakeReading(t, name, ms, sLat, sLng, "satellite SST"))
        }
        return LakeStep()
    }
}
