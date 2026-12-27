package app.vela.core.incident

import app.vela.core.model.LatLng
import app.vela.core.util.scan
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** The map window a parser keeps incidents inside (a statewide feed is cut to the view before anything is built). */
class IncidentBox(val south: Double, val west: Double, val north: Double, val east: Double) {
    /** The longitude stretches this box covers, each inside -180..180: one normally, two when the box crosses
     *  the antimeridian (west greater than east, or east past 180), the whole globe when it is 360 wide or more. */
    private fun lngRanges(): List<DoubleArray> {
        val span = if (east >= west) east - west else east - west + 360.0
        return when {
            span >= 360.0 -> listOf(doubleArrayOf(-180.0, 180.0))
            west in -180.0..180.0 && east in -180.0..180.0 ->
                if (west <= east) listOf(doubleArrayOf(west, east)) else listOf(doubleArrayOf(west, 180.0), doubleArrayOf(-180.0, east))
            else -> {
                val w = IncidentMath.wrapLng(west)
                if (w + span <= 180.0) listOf(doubleArrayOf(w, w + span))
                else listOf(doubleArrayOf(w, 180.0), doubleArrayOf(-180.0, w + span - 360.0))
            }
        }
    }

    fun has(lat: Double, lng: Double) =
        lat in south..north && lngRanges().any { lng in it[0]..it[1] || lng + 360.0 in it[0]..it[1] || lng - 360.0 in it[0]..it[1] }

    fun intersects(o: IncidentBox): Boolean {
        if (!(south <= o.north && north >= o.south)) return false
        val b = o.lngRanges()
        return lngRanges().any { a -> b.any { r -> listOf(-360.0, 0.0, 360.0).any { sh -> a[0] <= r[1] + sh && a[1] >= r[0] + sh } } }
    }

    /** How many degrees of longitude this box covers (0..360), also when it crosses the antimeridian. */
    val lngSpan: Double get() = lngRanges().sumOf { it[1] - it[0] }

    /** This box as one or two plain boxes (west <= east, inside -180..180), cut at the antimeridian. */
    fun split(): List<IncidentBox> = lngRanges().map { IncidentBox(south, it[0], north, it[1]) }
}

/** Parsers for the public road-incident feeds. Each takes the raw reply and
 *  returns incidents inside [box] that are active at [now]; a reply that does not parse gives an empty list. */
object IncidentParsers {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun JsonElement?.obj() = this as? JsonObject
    private fun JsonElement?.arr() = this as? JsonArray
    private fun JsonElement?.s() = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.d() = (this as? JsonPrimitive)?.doubleOrNull
    private operator fun JsonElement?.get(k: String): JsonElement? = (this as? JsonObject)?.get(k)
    private fun parse(body: String): JsonElement? = runCatching { json.parseToJsonElement(body) }.getOrNull()

    /** GeoJSON coordinates ([lng, lat] pairs at any nesting) flattened to points. */
    private fun coords(n: JsonElement?, out: MutableList<LatLng>) {
        val a = n.arr() ?: return
        if (a.size >= 2 && a[0] is JsonPrimitive && a[1] is JsonPrimitive) {
            val x = a[0].d(); val y = a[1].d()
            if (x != null && y != null) out.add(LatLng(y, x))
        } else a.forEach { coords(it, out) }
    }

    private fun geomPoints(g: JsonElement?): List<LatLng> {
        val out = ArrayList<LatLng>()
        if (g["type"].s() == "GeometryCollection") g["geometries"].arr()?.forEach { coords(it["coordinates"], out) }
        else coords(g["coordinates"], out)
        return out
    }

    private fun mid(line: List<LatLng>): LatLng =
        if (line.size == 2) LatLng((line[0].lat + line[1].lat) / 2, (line[0].lng + line[1].lng) / 2) else line[line.size / 2]

    private fun timeMs(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        return runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.Instant.parse(s).toEpochMilli() }.getOrNull()
    }

    private val CLOSED = Regex("\\bclos(?:ed|ure|ures|ing)\\b|suljet|sperr|ferm\u00e9|fermeture|cerrad", RegexOption.IGNORE_CASE)
    private val LANE = Regex("\\blanes?\\b|kaista|fahrstreif|\\bvoies?\\b", RegexOption.IGNORE_CASE)
    private val WORK = Regex("\\b(?:construction|road ?works?|works|work zone|maintenance|resurfacing|paving)\\b|tiety\u00f6|baustelle|travaux|obras", RegexOption.IGNORE_CASE)
    private val CRASH = Regex("\\b(?:crash|collision|accident)\\b|unfall|accidente|onnettomuus", RegexOption.IGNORE_CASE)
    /** Wording that closes the whole road, even where a lane is mentioned ("all lanes closed", "closed to traffic"). */
    private val FULL = Regex("all lanes (?:are )?closed|both lanes|(?:road|bridge|tunnel|ramp) (?:is )?closed|closed to (?:all )?traffic|fully closed|completely closed|tie on suljettu", RegexOption.IGNORE_CASE)

    /** CLOSURE / LANE_CLOSURE when [text] says the road or a lane is closed, else null. A full closure wins over a mentioned lane. */
    private fun closureOf(text: String): IncidentKind? = when {
        FULL.containsMatchIn(text) -> IncidentKind.CLOSURE
        LANE.containsMatchIn(text) && CLOSED.containsMatchIn(text) -> IncidentKind.LANE_CLOSURE
        CLOSED.containsMatchIn(text) -> IncidentKind.CLOSURE
        else -> null
    }

    private fun kindOf(text: String, fallback: IncidentKind = IncidentKind.HAZARD) = closureOf(text) ?: when {
        CRASH.containsMatchIn(text) -> IncidentKind.ACCIDENT
        WORK.containsMatchIn(text) -> IncidentKind.CONSTRUCTION
        else -> fallback
    }

    private fun segSeg(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, dx: Double, dy: Double): Boolean {
        if (maxOf(ax, bx) < minOf(cx, dx) || maxOf(cx, dx) < minOf(ax, bx) || maxOf(ay, by) < minOf(cy, dy) || maxOf(cy, dy) < minOf(ay, by)) return false
        fun side(px: Double, py: Double, qx: Double, qy: Double, rx: Double, ry: Double) = (qx - px) * (ry - py) - (qy - py) * (rx - px)
        val d1 = side(ax, ay, bx, by, cx, cy)
        val d2 = side(ax, ay, bx, by, dx, dy)
        val d3 = side(cx, cy, dx, dy, ax, ay)
        val d4 = side(cx, cy, dx, dy, bx, by)
        return d1 * d2 <= 0.0 && d3 * d4 <= 0.0
    }

    private fun segHitsBox(aLat: Double, aLng: Double, bLat: Double, bLng: Double, south: Double, west: Double, north: Double, east: Double): Boolean {
        fun inside(lat: Double, lng: Double) = lat in south..north && lng in west..east
        if (inside(aLat, aLng) || inside(bLat, bLng)) return true
        if (segSeg(aLng, aLat, bLng, bLat, west, south, east, south)) return true
        if (segSeg(aLng, aLat, bLng, bLat, west, north, east, north)) return true
        if (segSeg(aLng, aLat, bLng, bLat, west, south, west, north)) return true
        if (segSeg(aLng, aLat, bLng, bLat, east, south, east, north)) return true
        return false
    }

    /** True when any consecutive pair of [line] meets [box], the short way round the globe. */
    private fun lineCrossesBox(line: List<LatLng>, box: IncidentBox): Boolean {
        if (line.size < 2) return false
        val pieces = box.split()
        for (i in 0 until line.size - 1) {
            val a = line[i]
            val b = line[i + 1]
            val aLng = IncidentMath.wrapLng(a.lng)
            val bLng = aLng + IncidentMath.wrapLng(b.lng - a.lng)
            for (p in pieces) {
                for (sh in doubleArrayOf(-360.0, 0.0, 360.0)) {
                    if (segHitsBox(a.lat, aLng, b.lat, bLng, p.south, p.west + sh, p.north, p.east + sh)) return true
                }
            }
        }
        return false
    }

    private fun add(out: MutableList<RoadIncident>, box: IncidentBox?, i: RoadIncident) {
        if (box == null) { out.add(i); return }
        if (box.has(i.lat, i.lng)) { out.add(i); return }
        val line = i.line
        if (line.size >= 2 && lineCrossesBox(line, box)) {
            val at = mid(line)
            out.add(i.copy(lat = at.lat, lng = at.lng))
        }
    }

    private val WA_INTERSTATE = setOf(5, 82, 90, 182, 205, 405, 705)
    private val WA_US = setOf(2, 12, 97, 101, 195, 197, 395, 730)

    /** A road as people say it: a bare route number (WSDOT writes "005", "520") becomes "I-5", "US 2", "SR 520" by the state's own
     *  numbering; names that are already words ("I-80", "Main St") pass through. */
    fun roadName(raw: String, source: String): String {
        val n = raw.trim().toIntOrNull() ?: return raw.trim()
        return when {
            source == "wzdx-wa" -> if (n in WA_INTERSTATE) "I-$n" else if (n in WA_US) "US $n" else "SR $n"
            else -> "Route $n"
        }
    }

    /** US work-zone data exchange (WZDx 4.x GeoJSON): about 23 state and city feeds. */
    fun wzdx(body: String, source: String, box: IncidentBox?, now: Long): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (f in parse(body)["features"].arr().orEmpty()) {
            val p = f["properties"]
            val core = p["core_details"] ?: p
            if (core["event_type"].s() == "detour") continue
            val end = timeMs(p["end_date"].s() ?: core["end_date"].s())
            if (end != null && end < now) continue
            val start = timeMs(p["start_date"].s() ?: core["start_date"].s())
            if (start != null && start > now + 6 * 3_600_000L) continue
            val line = geomPoints(f["geometry"])
            if (line.isEmpty()) continue
            val at = mid(line)
            val impact = p["vehicle_impact"].s().orEmpty()
            val kind = when {
                impact.startsWith("all-lanes-closed") -> IncidentKind.CLOSURE
                impact == "some-lanes-closed" || impact == "alternating-one-way" -> IncidentKind.LANE_CLOSURE
                else -> IncidentKind.CONSTRUCTION
            }
            val road = core["road_names"].arr()?.firstOrNull().s()?.let { roadName(it, source) }
            val dir = core["direction"].s()?.takeIf { it != "undefined" && it != "unknown" }
            val title = listOfNotNull(road, dir).joinToString(" ")
            add(out, box, RoadIncident(f["id"].s() ?: "$source:${at.lat},${at.lng}", kind, at.lat, at.lng, title, core["description"].s().orEmpty(), source, if (line.size > 1) line else emptyList(), end))
        }
        return out
    }

    /** Open511 (DriveBC and other Open511 servers). */
    fun open511(body: String, source: String, box: IncidentBox?): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (e in parse(body)["events"].arr().orEmpty()) {
            if (e["status"].s() != "ACTIVE") continue
            val line = geomPoints(e["geography"])
            if (line.isEmpty()) continue
            val at = mid(line)
            val desc = e["description"].s().orEmpty()
            val kind = closureOf(desc) ?: when (e["event_type"].s()) {
                "INCIDENT" -> if (CRASH.containsMatchIn(desc)) IncidentKind.ACCIDENT else IncidentKind.HAZARD
                "CONSTRUCTION" -> IncidentKind.CONSTRUCTION
                else -> kindOf(desc, IncidentKind.HAZARD)
            }
            val road = e["roads"].arr()?.firstOrNull()["name"].s().orEmpty()
            add(out, box, RoadIncident(e["id"].s() ?: "$source:${at.lat},${at.lng}", kind, at.lat, at.lng, road, desc.take(240), source, if (line.size > 1) line else emptyList()))
        }
        return out
    }

    /** Castle Rock 511 sites (ON, GA, FL, AZ, PA, WI, ID ...): `/map/mapIcons/<layer>` lists points only, the layer says what they are. */
    fun castleRock(layer: String, body: String, host: String, box: IncidentBox?): List<RoadIncident> {
        val kind = when {
            layer.contains("Closure", true) -> IncidentKind.CLOSURE
            layer.contains("Construction", true) || layer.contains("Roadwork", true) -> IncidentKind.CONSTRUCTION
            layer.contains("Weather", true) || layer.contains("Wind", true) || layer.contains("Winter", true) -> IncidentKind.WEATHER
            layer.equals("MajorRouteIncident", true) -> IncidentKind.ACCIDENT
            else -> IncidentKind.HAZARD
        }
        val out = ArrayList<RoadIncident>()
        for (item in parse(body)["item2"].arr().orEmpty()) {
            val loc = item["location"].arr() ?: continue
            val lat = loc.getOrNull(0).d() ?: continue
            val lng = loc.getOrNull(1).d() ?: continue
            val id = item["itemId"].s() ?: continue
            add(out, box, RoadIncident("$host/$layer/$id", kind, lat, lng, item["title"].s().orEmpty(), source = host, textUrl = "https://$host/tooltip/$layer/${java.net.URLEncoder.encode(id, "UTF-8")}?lang=en&noCss=true"))
        }
        return out
    }

    /** Finland's Digitraffic traffic messages (GeoJSON, Finnish text). */
    fun digitraffic(body: String, box: IncidentBox?, now: Long): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (f in parse(body)["features"].arr().orEmpty()) {
            val p = f["properties"]
            val a = p["announcements"].arr()?.firstOrNull() ?: continue
            val end = timeMs(a["timeAndDuration"]["endTime"].s())
            if (end != null && end < now) continue
            val begins = timeMs(a["timeAndDuration"]["startTime"].s())
            if (begins != null && begins > now + 6 * 3_600_000L) continue
            val line = geomPoints(f["geometry"])
            if (line.isEmpty()) continue
            val at = mid(line)
            val names = a["features"].arr().orEmpty().joinToString(" ") { it["name"].s().orEmpty() }
            val kind = kindOf(names + " " + a["comment"].s().orEmpty() + " " + a["title"].s().orEmpty(), IncidentKind.HAZARD)
            // English content only: the road number from the structured address, never the Finnish title or comment.
            val road = a["locationDetails"]["roadAddressLocation"]["primaryPoint"]["roadAddress"]["road"].s()
            val title = if (road != null) "Road $road" else ""
            add(out, box, RoadIncident(p["situationId"].s() ?: "fi:${at.lat},${at.lng}", kind, at.lat, at.lng, title, source = "digitraffic.fi", line = if (line.size > 1) line else emptyList(), endMs = end))
        }
        return out
    }

    /** London: TfL road disruptions. */
    fun tfl(body: String, box: IncidentBox?): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (d in parse(body).arr().orEmpty()) {
            if (d["status"].s()?.startsWith("Active") != true) continue
            val line = geomPoints(d["geography"])
            if (line.isEmpty()) continue
            val g = line.first()
            val cat = d["category"].s().orEmpty()
            val text = d["comments"].s().orEmpty()
            val kind = when {
                d["hasClosures"].s() == "true" -> IncidentKind.CLOSURE
                closureOf(text.take(200)) != null && !cat.contains("Collision", true) -> closureOf(text.take(200))!!
                cat.contains("Collision", true) -> IncidentKind.ACCIDENT
                cat.contains("Works", true) -> IncidentKind.CONSTRUCTION
                else -> IncidentKind.HAZARD
            }
            val title = d["location"].s().orEmpty().replace("[", "").replace("]", "").take(80)
            add(out, box, RoadIncident(d["id"].s() ?: "tfl:${g.lat},${g.lng}", kind, g.lat, g.lng, title, text.take(240), "tfl.gov.uk", line = if (line.size > 1) line else emptyList(), endMs = timeMs(d["endDateTime"].s())))
        }
        return out
    }

    /** New South Wales Live Traffic hazard GeoJSON (incident, roadwork or major-event file). */
    fun nsw(body: String, box: IncidentBox?): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (f in parse(body)["features"].arr().orEmpty()) {
            val p = f["properties"]
            if (p["ended"].s() == "true") continue
            val line = geomPoints(f["geometry"])
            if (line.isEmpty()) continue
            val at = mid(line)
            val cat = p["mainCategory"].s().orEmpty()
            val closure = p["periods"].arr().orEmpty().map { it["closureType"].s().orEmpty() }
            val kind = when {
                closure.any { it == "ROAD_CLOSURE" } -> IncidentKind.CLOSURE
                closure.any { it == "LANE_CLOSURE" } -> IncidentKind.LANE_CLOSURE
                cat.equals("CRASH", true) -> IncidentKind.ACCIDENT
                cat.contains("ROADWORK", true) -> IncidentKind.CONSTRUCTION
                else -> IncidentKind.HAZARD
            }
            val road = p["roads"].arr()?.firstOrNull()
            val title = listOfNotNull(road["mainStreet"].s(), road["suburb"].s()).filter { it.isNotBlank() }.joinToString(", ")
            add(out, box, RoadIncident("nsw:${f["id"].s() ?: "${at.lat},${at.lng}"}", kind, at.lat, at.lng, title, p["headline"].s().orEmpty(), "livetraffic.com", if (line.size > 1) line else emptyList()))
        }
        return out
    }

    /** New Zealand NZTA `events/all` (WKT geometry). */
    fun nzta(body: String, box: IncidentBox?): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        val num = Regex("(-?\\d+(?:\\.\\d+)?)\\s+(-?\\d+(?:\\.\\d+)?)")
        for (e in parse(body)["response"]["roadevent"].arr().orEmpty()) {
            val pts = num.scan(e["geometry"].s().orEmpty()).map { LatLng(it.groupValues[2].toDouble(), it.groupValues[1].toDouble()) }.toList()
            if (pts.isEmpty()) continue
            val at = mid(pts)
            val text = e["eventType"].s().orEmpty() + " " + e["eventDescription"].s().orEmpty() + " " + e["impact"].s().orEmpty()
            add(out, box, RoadIncident("nz:${e["id"].s() ?: "${at.lat},${at.lng}"}", kindOf(text), at.lat, at.lng, e["journey"]["name"].s().orEmpty(), e["eventComments"].s().orEmpty().trim().take(240), "nzta.govt.nz", if (pts.size > 1) pts else emptyList(), timeMs(e["endDate"].s())))
        }
        return out
    }

    private val DX_REC = Regex("<(?:\\w+:)?situationRecord\\b([^>]*)>(.*?)</(?:\\w+:)?situationRecord>", RegexOption.DOT_MATCHES_ALL)
    private val DX_TYPE = Regex("xsi:type=\"(?:\\w+:)?(\\w+)\"")
    private val DX_ID = Regex("\\bid=\"([^\"]*)\"")
    private val DX_XY = Regex("<(?:\\w+:)?latitude>\\s*(-?\\d+(?:\\.\\d+)?)\\s*</(?:\\w+:)?latitude>\\s*<(?:\\w+:)?longitude>\\s*(-?\\d+(?:\\.\\d+)?)\\s*<")
    private val DX_ZEROS = Regex("^([A-Za-z]+)0+("+"\\d)")
    private val DX_WS = Regex("\\s+")
    private val DX_POS = Regex("<(?:\\w+:)?posList(?:\\s[^>]*)?>([^<]*)<")
    private val DX_STATUS = Regex("<(?:\\w+:)?validityStatus(?:\\s[^>]*)?>\\s*([^<]*?)\\s*<")
    private val DX_END = Regex("<(?:\\w+:)?overallEndTime(?:\\s[^>]*)?>\\s*([^<]*?)\\s*<")
    private val DX_START = Regex("<(?:\\w+:)?overallStartTime(?:\\s[^>]*)?>\\s*([^<]*?)\\s*<")
    private val DX_MGMT = Regex("<(?:\\w+:)?roadOrCarriagewayOrLaneManagementType(?:\\s[^>]*)?>\\s*([^<]*?)\\s*<")
    private val DX_ROAD = Regex("<(?:\\w+:)?(?:roadName|roadNumber)(?:\\s[^>]*)?>\\s*([^<]*?)\\s*<")

    /** DATEX II situation publications, version 2 and 3 alike (NL NDW, FR Bison Fute, ES DGT, LU, Flanders ...): one record per
     *  `situationRecord`; its type and management type give the kind, its coordinates the place. Only the structured fields are
     *  read (kind, road number, end time), never the national-language comments, so what Vela shows is English. */
    fun datex(body: String, source: String, box: IncidentBox?, now: Long): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        // One matcher over the whole national file (RegexScan): findAll copied the body into native memory once per record.
        for (m in DX_REC.scan(body)) {
            val attrs = m.groupValues[1]; val rec = m.groupValues[2]
            val type = DX_TYPE.find(attrs)?.groupValues?.get(1).orEmpty()
            val kind = when {
                type.contains("Accident") -> IncidentKind.ACCIDENT
                type == "MaintenanceWorks" || type == "ConstructionWorks" -> IncidentKind.CONSTRUCTION
                type.endsWith("Obstruction") -> IncidentKind.HAZARD
                type == "RoadOrCarriagewayOrLaneManagement" -> {
                    val t = DX_MGMT.find(rec)?.groupValues?.get(1).orEmpty()
                    when {
                        t == "roadClosed" || t == "carriagewayClosures" -> IncidentKind.CLOSURE
                        t == "laneClosures" || t == "narrowLanes" || t == "contraflow" || t == "singleAlternateLineTraffic" || t.startsWith("intermittent") -> IncidentKind.LANE_CLOSURE
                        else -> continue
                    }
                }
                else -> continue
            }
            if (DX_STATUS.find(rec)?.groupValues?.get(1) == "suspended") continue
            val end = timeMs(DX_END.find(rec)?.groupValues?.get(1))
            if (end != null && end < now) continue
            val start = timeMs(DX_START.find(rec)?.groupValues?.get(1))
            if (start != null && start > now + 6 * 3_600_000L) continue
            // A gml line (NDW) lists "lat lon lat lon ..."; otherwise the point coordinates (ES, FR, LU, v3 TPEG from/to).
            val gml = DX_POS.findAll(rec).flatMap { p -> p.groupValues[1].trim().split(DX_WS).mapNotNull { it.toDoubleOrNull() }.chunked(2).filter { it.size == 2 }.map { Lambert72.orDegrees(it[0], it[1], it[0], it[1]) } }.toList()
            val line = gml.ifEmpty {
                DX_XY.findAll(rec).map {
                    val a = it.groupValues[1].toDouble()
                    val b = it.groupValues[2].toDouble()
                    Lambert72.orDegrees(a, b, b, a)
                }.distinct().toList()
            }
            if (line.isEmpty()) continue
            val at = mid(line)
            val id = DX_ID.find(attrs)?.groupValues?.get(1) ?: "${at.lat},${at.lng}"
            add(out, box, RoadIncident("$source:$id", kind, at.lat, at.lng, DX_ROAD.find(rec)?.groupValues?.get(1).orEmpty().replace(DX_ZEROS, "$1$2").take(40), detail = since(start), source = source, line = if (line.size > 1) line else emptyList(), endMs = end))
        }
        return out
    }

    /** Quebec's transport ministry WFS (`ms:evenements` live events, `ms:chantiers_mtmdet` work zones), GeoJSON with French text:
     *  the kind comes from the French wording, the title from the route number, and no French text is carried (English only). */
    fun quebec(body: String, source: String, box: IncidentBox?, now: Long): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        val day = java.time.format.DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss")
        fun at(s: String?) = runCatching { java.time.LocalDateTime.parse(s, day).atZone(java.time.ZoneId.of("America/Toronto")).toInstant().toEpochMilli() }.getOrNull()
        for (f in parse(body)["features"].arr().orEmpty()) {
            val p = f["properties"]
            val end = at(p["fin"].s()); if (end != null && end < now) continue
            val begin = at(p["debut"].s()); if (begin != null && begin > now + 6 * 3_600_000L) continue
            val line = geomPoints(f["geometry"]); if (line.isEmpty()) continue
            val w = mid(line)
            val text = p["entrave"].s().orEmpty()
            val work = p["identificationDesTravaux"].s() != null
            val kind = when {
                text.contains("alternance", true) -> IncidentKind.LANE_CLOSURE
                else -> closureOf(text) ?: if (work) IncidentKind.CONSTRUCTION else IncidentKind.HAZARD
            }
            val route = (p["numeroRoute"].s().orEmpty().ifBlank { p["routeAutoroute"].s().orEmpty() }).trim()
            add(out, box, RoadIncident("qc:${if (work) "w" else "e"}${p["identifiant"].s()?.ifBlank { null } ?: "${w.lat},${w.lng}"}", kind, w.lat, w.lng, if (route.isEmpty()) "" else "Route $route", source = source, line = if (line.size > 1) line else emptyList(), endMs = end))
        }
        return out
    }

    /** South Australia's Traffic SA ArcGIS layers (GeoJSON): layer 0 incidents and works at a point, layer 2 road closures as lines. */
    fun southAustralia(body: String, source: String, box: IncidentBox?): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (f in parse(body)["features"].arr().orEmpty()) {
            val p = f["properties"]
            val line = geomPoints(f["geometry"]); if (line.isEmpty()) continue
            val at = mid(line)
            val text = p["description"].s().orEmpty()
            val kind = when {
                p["plot_type"].s() == "RD_CLOSURE" -> IncidentKind.CLOSURE
                p["rec_type"].s() == "COLLISION" -> IncidentKind.ACCIDENT
                text.contains("closure", true) -> IncidentKind.CLOSURE
                text.contains("works", true) -> IncidentKind.CONSTRUCTION
                else -> IncidentKind.HAZARD
            }
            val road = (p["local_road"].s() ?: p["local_road_name"].s()).orEmpty().trim().lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            add(out, box, RoadIncident("sa:${p["incident_id"].s() ?: p["ESRI_OID"].s() ?: "${at.lat},${at.lng}"}:${kind.key}", kind, at.lat, at.lng, road, source = source, line = if (line.size > 1) line else emptyList()))
        }
        return out
    }

    /** City of Calgary traffic incidents (open data, Socrata JSON). The feed keeps old rows, so one not touched for 6 hours is dropped. */
    fun calgary(body: String, source: String, box: IncidentBox?, now: Long): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        val maxAgeMs = 6L * 3_600_000L
        for (i in parse(body).arr().orEmpty()) {
            val lat = i["latitude"].s()?.toDoubleOrNull() ?: i["latitude"].d() ?: continue
            val lng = i["longitude"].s()?.toDoubleOrNull() ?: i["longitude"].d() ?: continue
            val mod = i["modified_dt_utc"].s()?.let { s ->
                val iso = if (s.endsWith("Z") || s.contains("+")) s else "${s}Z"
                timeMs(iso)
            }
            if (mod != null && now - mod > maxAgeMs) continue
            val info = i["incident_info"].s().orEmpty().trim()
            val desc = i["description"].s().orEmpty().trim()
            val combined = "$info $desc"
            val kind = when {
                Regex("\\b(?:snow|ice|icy|unplowed|drifting|blizzard|sleet|freezing)\\b", RegexOption.IGNORE_CASE).containsMatchIn(combined) -> IncidentKind.WEATHER
                Regex("\\b(?:blocking|blocked)\\b.*\\blane", RegexOption.IGNORE_CASE).containsMatchIn(combined) -> IncidentKind.LANE_CLOSURE
                Regex("\\b(?:vehicle|collision|crash|pedestrian|ems|multi-vehicle)\\b", RegexOption.IGNORE_CASE).containsMatchIn(combined) -> IncidentKind.ACCIDENT
                else -> kindOf(combined, IncidentKind.HAZARD)
            }
            val id = i["id"].s()?.ifBlank { null } ?: "$lat,$lng"
            add(out, box, RoadIncident("calgary:$id", kind, lat, lng, info.take(90), desc.take(200), source))
        }
        return out
    }

    /** CityAlert `api/incidents?format=json` (infra category): official 511 items only, never news or police rows. */
    fun cityAlert(body: String, box: IncidentBox?): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (i in parse(body)["incidents"].arr().orEmpty()) {
            val src = i["source"].s().orEmpty()
            if (i["category"].s() != "infra" || src.endsWith("-media") || src.contains("police") || src.endsWith("-crime") || src.endsWith("-cfs")) continue
            val lat = i["lat"].d() ?: continue
            val lng = i["lon"].d() ?: continue
            val text = i["type"].s().orEmpty() + " " + i["title"].s().orEmpty()
            if (text.contains("crime", true) || text.contains("border wait", true)) continue
            add(out, box, RoadIncident("ca:${i["id"].s() ?: "$lat,$lng"}", kindOf(text), lat, lng, i["title"].s().orEmpty().take(90), i["description"].s().orEmpty().take(200), "cityalert.live"))
        }
        return out
    }

    private val UTIC_LIST = Regex("<list>(.*?)</list>", RegexOption.DOT_MATCHES_ALL)
    private val UTIC_DATE = Regex("(\\d+)년\\s*(\\d+)월\\s*(\\d+)일\\s*(\\d+)시\\s*(\\d+)분")
    private val UTIC_NUMS = Regex("(-?\\d+(?:\\.\\d+)?)\\s+(-?\\d+(?:\\.\\d+)?)")

    private val UTIC_POTHOLE = Regex("포트홀|도로파손")

    private fun uticField(x: String, tag: String) =
        Regex("<$tag>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL).find(x)?.groupValues?.get(1)?.trim().orEmpty()

    private fun uticTime(s: String): Long? {
        val m = UTIC_DATE.find(s) ?: return null
        val g = m.groupValues
        return runCatching {
            java.time.LocalDateTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt())
                .toInstant(java.time.ZoneOffset.ofHours(9)).toEpochMilli()
        }.getOrNull()
    }

    /** "Since Dec 24, 2026", the age of a report; empty when the feed gives no start. */
    private fun since(startMs: Long?): String = startMs?.let { "Since " + DAY.format(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault())) }.orEmpty()

    private val DAY = java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy", java.util.Locale.US)
    private val DIRECTION = Regex("[^()]{1,40} -> [^()]{1,40}")

    /**
     * The German motorway company's `services/warning`, `closure` and `roadworks` replies for one motorway [road]. Its text is
     * German, so only the motorway, a plain "from -> to" direction and the start date are carried. Entries marked for the future
     * are left out.
     */
    fun autobahn(body: String, road: String, source: String, box: IncidentBox?, now: Long): List<RoadIncident> {
        val root = parse(body) as? JsonObject ?: return emptyList()
        val out = ArrayList<RoadIncident>()
        for ((service, list) in root) {
            for (e in list.arr().orEmpty()) {
                if ((e["future"] as? JsonPrimitive)?.contentOrNull == "true") continue
                val line = e["geometry"]["coordinates"].arr().orEmpty().mapNotNull { p ->
                    val c = p.arr()
                    val lng = c?.getOrNull(0).d()
                    val lat = c?.getOrNull(1).d()
                    if (lat == null || lng == null) null else LatLng(lat, lng)
                }
                val at = if (line.isNotEmpty()) mid(line) else {
                    val lat = e["coordinate"]["lat"].s()?.toDoubleOrNull() ?: e["coordinate"]["lat"].d()
                    val lng = e["coordinate"]["long"].s()?.toDoubleOrNull() ?: e["coordinate"]["long"].d()
                    if (lat == null || lng == null) continue else LatLng(lat, lng)
                }
                val type = e["display_type"].s().orEmpty()
                val words = e["description"].arr().orEmpty().joinToString(" ") { it.s().orEmpty() }
                val kind = when {
                    service == "closure" -> IncidentKind.CLOSURE
                    service == "roadworks" -> IncidentKind.CONSTRUCTION
                    "Unfall" in words && "Unfallfolgen" !in words -> IncidentKind.ACCIDENT
                    "Fahrstreifen gesperrt" in words -> IncidentKind.LANE_CLOSURE
                    else -> IncidentKind.HAZARD
                }
                val direction = e["subtitle"].s()?.trim()?.takeIf { DIRECTION.matches(it) }?.replace("->", "\u2192")
                val where = if (type == "CLOSURE_ENTRY_EXIT") "$road entrance or exit" else listOfNotNull(road, direction).joinToString(" ")
                val started = timeMs(e["startTimestamp"].s())?.takeIf { it <= now }
                add(out, box, RoadIncident("$source:${e["identifier"].s() ?: "${at.lat},${at.lng}"}", kind, at.lat, at.lng, where, since(started), source, if (line.size > 1) line else emptyList()))
            }
        }
        return out
    }

    private fun xmlText(s: String): String = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
        .replace(Regex("\\s+"), " ").trim()

    private val HK_OVER = Regex("(?i)re-?opened to all traffic|resumed? (to )?normal|back to normal")

    /**
     * Hong Kong Transport Department's special traffic news (`trafficnews.xml`): one `message` per report. Only reports that
     * carry a position are used; closed ones and those that say the road is open again are left out. Times are Hong Kong's.
     */
    fun hongKong(body: String, source: String, box: IncidentBox?): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (m in HK_MESSAGE.scan(body)) {
            val x = m.groupValues[1]
            fun field(tag: String) = xmlText(uticField(x, tag))
            val lat = field("LATITUDE").toDoubleOrNull() ?: continue
            val lng = field("LONGITUDE").toDoubleOrNull() ?: continue
            if (field("INCIDENT_STATUS_EN").equals("CLOSED", ignoreCase = true)) continue
            val content = field("CONTENT_EN")
            if (HK_OVER.containsMatchIn(content)) continue
            val heading = field("INCIDENT_HEADING_EN") + " " + field("INCIDENT_DETAIL_EN")
            val kind = when {
                heading.contains("accident", ignoreCase = true) -> IncidentKind.ACCIDENT
                heading.contains("wind", ignoreCase = true) || heading.contains("rain", ignoreCase = true) || heading.contains("flood", ignoreCase = true) -> IncidentKind.WEATHER
                else -> kindOf("$heading $content")
            }
            val title = field("LOCATION_EN").ifEmpty { field("INCIDENT_HEADING_EN") }
            val announced = runCatching {
                HK_TIME.format(java.time.LocalDateTime.parse(field("ANNOUNCEMENT_DATE")))
            }.getOrNull()?.let { "Announced $it, Hong Kong time" }
            val id = field("ID").ifEmpty { "$lat,$lng" }
            add(out, box, RoadIncident("$source:$id", kind, lat, lng, title.take(80), listOfNotNull(content.ifEmpty { null }, announced).joinToString("\n"), source))
        }
        return out
    }

    private val HK_MESSAGE = Regex("<message>(.*?)</message>", RegexOption.DOT_MATCHES_ALL)
    private val HK_TIME = java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a", java.util.Locale.US)

    /** Northern Territory road report: `startPoint` is latitude first; the stretch is only its two ends, so no line is drawn. Limits for trucks and four-wheel drives are not incidents. */
    fun northernTerritory(body: String, source: String, box: IncidentBox?): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (e in parse(body)["response"].arr().orEmpty()) {
            val at = e["startPoint"].arr()?.takeIf { it.size == 2 }?.let { p -> p[0].d()?.let { la -> p[1].d()?.let { ln -> LatLng(la, ln) } } } ?: continue
            val why = e["obstructionType"].s().orEmpty()
            val kind = when (e["restrictionType"].s()) {
                "Road Closed", "Impassable" -> IncidentKind.CLOSURE
                "With Caution" -> if (WATER.containsMatchIn(why)) IncidentKind.WEATHER else kindOf(why)
                else -> continue
            }
            if (e["status"].s() != "CURRENT") continue
            add(out, box, RoadIncident("nt:${e["obstructionId"].s() ?: "${at.lat},${at.lng}"}", kind, at.lat, at.lng, listOfNotNull("Flooded road".takeIf { kind == IncidentKind.WEATHER }, e["roadName"].s()?.trim()).joinToString(" \u00B7 "), e["comment"].s().orEmpty().trim(), source))
        }
        return out
    }

    /** Main Roads Western Australia's incident layer (ArcGIS JSON, asked for in degrees). "Road Closure" is only the form's name: `ClosureTyp` says whether the road is shut. */
    fun westernAustralia(body: String, source: String, box: IncidentBox?): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (f in parse(body)["features"].arr().orEmpty()) {
            val a = f["attributes"]; val g = f["geometry"]
            val lat = g["y"].d()?.takeIf { it in -36.0..-13.0 } ?: continue; val lng = g["x"].d()?.takeIf { it in 112.0..130.0 } ?: continue
            val type = a["IncidentTy"].s().orEmpty(); val lanes = a["TrafficCon"].s().orEmpty()
            val kind = when {
                a["ClosureTyp"].s().equals("Road closed", true) -> IncidentKind.CLOSURE
                lanes.contains("emergency", true) || type.contains("emergency bay", true) -> continue // on the shoulder, out of the way
                lanes.contains("blocked", true) || lanes.contains("single lane", true) -> IncidentKind.LANE_CLOSURE
                WATER.containsMatchIn(type) -> IncidentKind.WEATHER
                type.startsWith("Break Down", true) -> continue
                else -> kindOf(type)
            }
            add(out, box, RoadIncident("wa:${a["Id"].s() ?: "$lat,$lng"}", kind, lat, lng, listOfNotNull("Flooded road".takeIf { kind == IncidentKind.WEATHER }, a["Road"].s()?.substringBefore(" (")?.trim()).joinToString(" \u00B7 "), a["Location"].s().orEmpty(), source))
        }
        return out
    }

    private val WATER = Regex("flood|water over", RegexOption.IGNORE_CASE)

    /** Korea's UTIC `tsdms/mapViewIncidentList.do` (the urban traffic center's own map call; the same
     *  query works with GET and no key): XML `<list>` rows with a point plus an optional WKT line or
     *  polygon, and a `::`-separated title (category, road, from, to, lanes). The kind comes from the
     *  category and the lanes ("N차로" a lane, "전체차로" the whole road); no Korean text is carried,
     *  so the row shows the kind label in English. */
    fun utic(body: String, source: String, box: IncidentBox?, now: Long): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (m in UTIC_LIST.scan(body)) {
            val x = m.groupValues[1]
            val lng = uticField(x, "LOCATION_DATA_X").toDoubleOrNull() ?: continue
            val lat = uticField(x, "LOCATION_DATA_Y").toDoubleOrNull() ?: continue
            val end = uticTime(uticField(x, "END_DATE"))
            if (end != null && end < now) continue
            val start = uticTime(uticField(x, "START_DATE"))
            if (start != null && start > now + 6 * 3_600_000L) continue
            val parts = uticField(x, "INCIDENT_TITLE").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&").split("::")
            val lanes = parts.getOrElse(4) { "" }
            val kind = when (parts.getOrNull(0)) {
                // Drivers' pothole reports are filed under "accident" too.
                "<사고>" -> if (UTIC_POTHOLE.containsMatchIn(x)) IncidentKind.HAZARD else IncidentKind.ACCIDENT
                "<공사>" -> if (lanes.contains("전체")) IncidentKind.CLOSURE else if (lanes.contains("차로")) IncidentKind.LANE_CLOSURE else IncidentKind.CONSTRUCTION
                "<통제>" -> if (lanes.contains("전체")) IncidentKind.CLOSURE else if (lanes.contains("차로")) IncidentKind.LANE_CLOSURE else IncidentKind.HAZARD
                "<행사>" -> IncidentKind.CLOSURE
                "<기상>", "<재난>" -> IncidentKind.HAZARD
                else -> when (uticField(x, "INCIDENT_TYPE_CD")) {
                    "1" -> IncidentKind.ACCIDENT
                    "2" -> if (uticField(x, "INCIDENT_SUBTYPE_CD") == "20") IncidentKind.HAZARD else IncidentKind.CONSTRUCTION
                    else -> IncidentKind.HAZARD
                }
            }
            val line = UTIC_NUMS.scan(uticField(x, "LOCATION_DATA")).map { LatLng(it.groupValues[2].toDouble(), it.groupValues[1].toDouble()) }.toList()
            val at = if (line.size >= 2) mid(line) else LatLng(lat, lng)
            add(out, box, RoadIncident("kr:${uticField(x, "INCIDENT_ID").ifBlank { "$lat,$lng" }}", kind, at.lat, at.lng, "", source = source, line = if (line.size > 1) line else emptyList(), endMs = end))
        }
        return out
    }

    /** Japan's JARTIC regulation layer 301 (`/d/traffic_info/r1/<batch>/d/301/<AREA>.json`, the batch id
     *  read from `.../r1/target.json`; a per-area 404 means no events there): real EPSG:4612
     *  coordinates on lines, points and polygons. The kind comes from the regulation `rd` (通行止 is
     *  closed, lane wordings are lane closures) else the cause `c` (accidents crash, works build,
     *  the rest hazard). Congestion segments (neither `rd` nor `c`) are skipped, and road names stay
     *  unshown (English kind labels only). */
    fun jartic(body: String, source: String, box: IncidentBox?): List<RoadIncident> {
        val out = ArrayList<RoadIncident>()
        for (f in parse(body)["features"].arr().orEmpty()) {
            val p = f["properties"]
            val rd = p["rd"].s().orEmpty(); val cause = p["c"].s().orEmpty()
            if (rd.isEmpty() && cause.isEmpty()) continue
            val kind = when {
                rd.contains("通行止") -> IncidentKind.CLOSURE
                rd.contains("車線") || rd.contains("走行規制") || rd.contains("交互通行") -> IncidentKind.LANE_CLOSURE
                cause.contains("事故") -> IncidentKind.ACCIDENT
                cause.contains("工事") || cause.contains("作業") || cause.contains("補修") || cause.contains("点検") -> IncidentKind.CONSTRUCTION
                else -> IncidentKind.HAZARD
            }
            val line = geomPoints(f["geometry"])
            if (line.isNotEmpty()) {
                val at = mid(line)
                add(out, box, RoadIncident("jartic:${p["rn"].s() ?: "x"}:${at.lat},${at.lng}", kind, at.lat, at.lng, "", source = source, line = if (line.size > 1) line else emptyList()))
            } else {
                val pts = p["p"].arr().orEmpty().mapNotNull { a ->
                    val xy = a.arr() ?: return@mapNotNull null
                    if (xy.size < 2) null else LatLng(xy[1].d() ?: return@mapNotNull null, xy[0].d() ?: return@mapNotNull null)
                }
                if (pts.isEmpty()) continue
                val at = mid(pts)
                add(out, box, RoadIncident("jartic:${p["rn"].s() ?: "x"}:${at.lat},${at.lng}", kind, at.lat, at.lng, "", source = source, line = if (pts.size > 1) pts else emptyList()))
            }
        }
        return out
    }
}
