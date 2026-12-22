package app.vela.core.indoor

import app.vela.core.model.LatLng
import java.io.InputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream

/**
 * Turns one Overpass `out geom` reply (see [IndoorOverpass.query]) into an [IndoorVenue].
 *
 * STREAM-PARSED like every Overpass reader (CLAUDE.md memory rule): [parse] decodes straight off the
 * socket into the slim DTOs below, never holding the body as a String or a JsonElement tree.
 *
 * The reply holds the enclosing building candidates first, then everything mapped inside them. The venue
 * is the largest candidate (a mall or terminal tag wins over a plain building) whose ring contains the
 * query point; the rest is bucketed per level as described on [IndoorLevel].
 */
internal object IndoorParser {
    private val json = Json { ignoreUnknownKeys = true }

    /** A venue ring bigger than this is not a venue (a campus-sized polygon would drown the map). */
    const val MAX_VENUE_AREA_M2 = 4_000_000.0

    /** An entrance counts as the building's own door when it sits this close to the outline (m); a `shop`
     *  entrance is a tenant door and only counts when it is practically on the wall. */
    private const val ENTRANCE_MAX_M = 12.0
    private const val SHOP_ENTRANCE_MAX_M = 2.0

    @Serializable
    private data class OvPt(val lat: Double? = null, val lon: Double? = null)

    @Serializable
    private data class OvMember(val role: String? = null, val geometry: List<OvPt?>? = null)

    @Serializable
    private data class OvEl(
        val type: String = "",
        val id: Long = 0,
        val lat: Double? = null,
        val lon: Double? = null,
        val tags: Map<String, String> = emptyMap(),
        val geometry: List<OvPt?>? = null,
        val members: List<OvMember>? = null,
    )

    @Serializable
    private data class OvMeta(@SerialName("timestamp_areas_base") val areasBase: String? = null)

    @Serializable
    private data class OvResp(val elements: List<OvEl> = emptyList(), val remark: String? = null, val osm3s: OvMeta? = null)

    /** A station, terminal or mall this close to the point stands in when no venue polygon encloses it (m);
     *  the camera over a station's roofed tracks sits between the buildings that hold the indoor map. */
    const val NEAR_M = IndoorShapes.NEAR_M
    private val NEAR_BUILDING = setOf("train_station", "transportation")

    /** [input] is read incrementally and closed by the caller. Null when no venue encloses ([lat], [lng]) or
     *  the venue carries neither levels nor entrances. */
    fun parse(input: InputStream, lat: Double, lng: Double, countryCode: String?): IndoorVenue? =
        parseChecked(input, lat, lng, countryCode).venue

    /** [parse] plus Overpass's own `remark`: a query that ran out of memory or time still answers HTTP 200,
     *  with the elements it had (often none) and a "runtime error" remark, so the caller must look at it
     *  ([IndoorReplyCheck]) before trusting a null or a thin venue. */
    @OptIn(ExperimentalSerializationApi::class)
    fun parseChecked(input: InputStream, lat: Double, lng: Double, countryCode: String?): Parsed {
        val resp = json.decodeFromStream<OvResp>(input)
        return Parsed(build(resp.elements, LatLng(lat, lng), countryCode), resp.remark, resp.osm3s?.areasBase)
    }

    /** [areasBase] is the mirror's `timestamp_areas_base` (null when it sent none). */
    class Parsed(val venue: IndoorVenue?, val remark: String?, val areasBase: String? = null)

    /** A way or relation reduced to its points; [closed] when it is a ring (stored open, without the repeat). */
    private class Shape(val pts: List<LatLng>, val closed: Boolean)

    private fun points(g: List<OvPt?>?): List<LatLng> =
        g.orEmpty().mapNotNull { p -> if (p?.lat != null && p.lon != null) LatLng(p.lat, p.lon) else null }

    private fun shapeOf(el: OvEl): Shape? = when (el.type) {
        "way" -> {
            val p = points(el.geometry)
            if (p.size >= 4 && p.first() == p.last()) Shape(p.dropLast(1), true)
            else if (p.size >= 2) Shape(p, false) else null
        }
        "relation" -> {
            val outers = el.members.orEmpty().filter { it.role == "outer" }.map { points(it.geometry) }
            stitch(outers)?.let { Shape(it, true) }
        }
        else -> null
    }

    /** Joins the outer member ways of a multipolygon end to end and returns the largest closed ring. */
    private fun stitch(parts: List<List<LatLng>>): List<LatLng>? {
        val remaining = parts.filter { it.size >= 2 }.toMutableList()
        val rings = ArrayList<List<LatLng>>()
        while (remaining.isNotEmpty()) {
            val cur = ArrayList(remaining.removeAt(0))
            var progress = true
            while (cur.first() != cur.last() && progress) {
                progress = false
                var i = 0
                while (i < remaining.size) {
                    val s = remaining[i]
                    val joined = when {
                        s.first() == cur.last() -> { cur.addAll(s.drop(1)); true }
                        s.last() == cur.last() -> { cur.addAll(s.reversed().drop(1)); true }
                        s.last() == cur.first() -> { cur.addAll(0, s.dropLast(1)); true }
                        s.first() == cur.first() -> { cur.addAll(0, s.reversed().dropLast(1)); true }
                        else -> false
                    }
                    if (joined) { remaining.removeAt(i); progress = true; break }
                    i++
                }
            }
            if (cur.size >= 4 && cur.first() == cur.last()) rings.add(cur.dropLast(1))
        }
        return rings.maxByOrNull { IndoorGeo.areaM2(it) }
    }

    private fun isCandidateTags(t: Map<String, String>): Boolean =
        !t.containsKey("indoor") &&
            (t.containsKey("building") || t["shop"] == "mall" || t["aeroway"] == "terminal")

    private fun idOf(el: OvEl) = when (el.type) { "way" -> "w"; "relation" -> "r"; else -> "n" } + el.id

    private val SERVICE_NAME = Regex(
        "^(empty|vacant|storage|mechanical|electrical|janitor|service|staff|utility|loading|garbage|stairs?|stairwell|" +
            "elevator|escalators?|mall office|office|back of house)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val TOILET_NAME = Regex("\\b(washrooms?|restrooms?|toilets?|bathrooms?)\\b", RegexOption.IGNORE_CASE)
    private val SERVICE_ROOM = setOf("storage", "technical", "staff", "service", "plant", "utility", "mechanical", "electrical")
    private val ESCALATOR_CONVEYING = setOf("yes", "forward", "backward", "reversible")
    private val INFO_DESK = setOf("office", "visitor_centre")

    private class LevelBuilder(val ref: String) {
        val rooms = ArrayList<Room>()
        val corridors = ArrayList<Corridor>()
        val pois = ArrayList<IndoorPoi>()
        val connectors = ArrayList<Connector>()
    }

    private fun build(elements: List<OvEl>, at: LatLng, countryCode: String?): IndoorVenue? {
        // 1. The venue ring: candidates that contain the query point.
        class Cand(val el: OvEl, val ring: List<LatLng>)
        val rings = elements.filter { it.type != "node" && isCandidateTags(it.tags) }.mapNotNull { el ->
            val s = shapeOf(el)
            if (s != null && s.closed) Cand(el, s.pts) else null
        }
        val cands = rings.filter { IndoorGeo.contains(it.ring, at) }
        fun landmark(c: Cand) = c.el.tags["shop"] == "mall" || c.el.tags["aeroway"] == "terminal"
        val venue = if (cands.isNotEmpty()) {
            val pool = cands.filter(::landmark).ifEmpty { cands }
            pool.maxByOrNull { IndoorGeo.areaM2(it.ring) } ?: return null
        } else {
            // No venue polygon encloses the point (a station's roofed tracks): the nearby station, terminal or
            // mall holding the most mapped content stands in, nearest first on a tie.
            val near = rings.filter {
                (landmark(it) || it.el.tags["building"] in NEAR_BUILDING) &&
                    IndoorGeo.areaM2(it.ring) <= MAX_VENUE_AREA_M2 && IndoorGeo.nearestEdge(it.ring, at).first <= NEAR_M
            }
            if (near.isEmpty()) return null
            val nearIds = rings.map { idOf(it.el) }.toSet()
            val locs = elements.filter { it.tags.isNotEmpty() && idOf(it) !in nearIds }.mapNotNull { el ->
                if (el.type == "node") el.lat?.let { la -> el.lon?.let { lo -> LatLng(la, lo) } }
                else shapeOf(el)?.let { if (it.closed) IndoorGeo.centroid(it.pts) else IndoorGeo.midpoint(it.pts) }
            }
            near.maxWith(compareBy<Cand>({ c -> locs.count { IndoorGeo.contains(c.ring, it) } }, { c -> -IndoorGeo.nearestEdge(c.ring, at).first }))
        }
        if (IndoorGeo.areaM2(venue.ring) > MAX_VENUE_AREA_M2) return null
        val ring = venue.ring
        val venueId = idOf(venue.el)
        val candidateIds = (cands.ifEmpty { rings }).map { idOf(it.el) }.toSet()

        // 2. Contents.
        val levelB = sortedMapOf<Double, LevelBuilder>()
        fun lb(ref: String) = levelB.getOrPut(ref.toDouble()) { LevelBuilder(ref) }
        val nameVotes = HashMap<String, HashMap<String, Int>>()
        val entrances = ArrayList<Entrance>()
        val nodePois = ArrayList<Pair<IndoorPoi, String>>() // for the room-poi de-dup
        val roomPois = ArrayList<IndoorPoi>()

        for (el in elements) {
            val id = idOf(el)
            if (id == venueId || id in candidateIds) continue
            val t = el.tags
            if (t.isEmpty()) continue

            // entrances: nodes on the outline
            if (el.type == "node" && t["entrance"] != null) {
                val kind = entranceKind(t["entrance"]!!, t) ?: continue
                val p = LatLng(el.lat ?: continue, el.lon ?: continue)
                val (dist, _) = IndoorGeo.nearestEdge(ring, p)
                val max = if (t["entrance"] == "shop") SHOP_ENTRANCE_MAX_M else ENTRANCE_MAX_M
                if (dist > max) continue
                val lv = IndoorLevels.levelsOf(t).firstOrNull()
                entrances.add(Entrance(p, kind, IndoorGeo.outwardBearing(ring, p), lv))
                continue
            }
            if (isCandidateTags(t)) continue // a neighboring building or the mall's own row

            val shape = shapeOf(el)
            val loc: LatLng = when (el.type) {
                "node" -> LatLng(el.lat ?: continue, el.lon ?: continue)
                else -> when {
                    shape == null -> continue
                    shape.closed -> IndoorGeo.centroid(shape.pts)
                    else -> IndoorGeo.midpoint(shape.pts)
                }
            }
            if (!IndoorGeo.contains(ring, loc)) continue

            val tagged = IndoorLevels.levelsOf(t)
            val assumed = tagged.isEmpty()
            val levels = if (assumed) listOf("0") else tagged
            if (tagged.size == 1) IndoorLevels.nameTag(t)?.let { n ->
                nameVotes.getOrPut(tagged[0]) { HashMap() }.merge(n, 1, Int::plus)
            }

            val name = t["name"]?.trim()?.takeIf { it.isNotEmpty() }
            val amenity = t["amenity"]
            val shop = t["shop"]
            val indoor = t["indoor"]
            val highway = t["highway"]

            // vertical connectors
            val connKind = when {
                highway == "elevator" -> ConnectorKind.ELEVATOR
                highway == "steps" && t["conveying"] in ESCALATOR_CONVEYING -> ConnectorKind.ESCALATOR
                highway == "steps" && !assumed -> ConnectorKind.STAIRS
                t["tourism"] == "information" && t["information"] in INFO_DESK -> ConnectorKind.INFO
                else -> null
            }
            if (connKind != null) {
                for (l in levels) lb(l).connectors.add(Connector(loc, connKind, name))
                continue
            }
            // corridors
            if (indoor == "corridor" || highway == "corridor") {
                val s = shape ?: continue
                if (s.pts.size < 2) continue
                for (l in levels) lb(l).corridors.add(Corridor(s.pts, s.closed && indoor == "corridor"))
                continue
            }
            // toilets (node, way or room): a connector icon, plus a plain room fill when it is a polygon
            val toilets = amenity == "toilets" || t["room"] == "toilets" || (indoor == "room" && name != null && TOILET_NAME.containsMatchIn(name))
            if (toilets) {
                for (l in levels) {
                    lb(l).connectors.add(Connector(loc, ConnectorKind.TOILETS, name))
                    if (shape != null && shape.closed) lb(l).rooms.add(Room(shape.pts, name, RoomKind.TOILETS, RoomFill.TOILETS))
                }
                continue
            }
            // platforms and gates mapped as areas with a level: a transit fill, labeled by name or number
            val platform = t["railway"] == "platform" || t["public_transport"] == "platform" || t["aeroway"] == "gate"
            if (platform && el.type != "node" && shape != null && shape.closed && indoor != "room" && indoor != "area" && !assumed) {
                val label = name ?: t["ref"]?.trim()?.takeIf { it.isNotEmpty() }
                for (l in levels) lb(l).rooms.add(Room(shape.pts, label, RoomKind.COMMON, RoomFill.TRANSIT))
                continue
            }

            val isRoomWay = el.type != "node" && shape != null && shape.closed && (indoor == "room" || indoor == "area")
            val vacant = IndoorPoiCategory.isVacant(t)
            val poiName = name ?: t["brand"]?.trim()?.takeIf { it.isNotEmpty() }
            val hasTenantTag = (shop != null && !vacant) || (amenity != null && !IndoorPoiCategory.isNoiseAmenity(amenity))

            if (isRoomWay) {
                val service = vacant || t["room"] in SERVICE_ROOM || t["access"] in setOf("private", "no", "staff") ||
                    (name != null && SERVICE_NAME.containsMatchIn(name))
                val kind = when {
                    service -> RoomKind.SERVICE
                    hasTenantTag || (indoor == "room" && name != null) -> RoomKind.TENANT
                    indoor == "area" -> RoomKind.COMMON
                    else -> RoomKind.OTHER
                }
                val roomPoi = !service && poiName != null && (hasTenantTag || indoor == "room")
                val cat = if (roomPoi || hasTenantTag) IndoorPoiCategory.of(t, poiName) else null
                val fill = IndoorFill.fromTags(t, kind, cat)
                for (l in levels) lb(l).rooms.add(Room(shape!!.pts, if (service) null else name, kind, fill))
                // tenant label point: tagged shop/amenity, or a named indoor=room (not a named area)
                if (roomPoi && cat != null) {
                    for (l in levels) roomPois.add(IndoorPoi(loc, poiName!!, cat, l, id, assumed))
                }
                continue
            }

            if (hasTenantTag && poiName != null) {
                val cat = IndoorPoiCategory.of(t, poiName)
                for (l in levels) {
                    val p = IndoorPoi(loc, poiName, cat, l, id, assumed)
                    nodePois.add(p to l)
                }
            }
        }

        // 3. POIs: node/way tenants first; a room-derived label is dropped when a tagged tenant with the
        //    same name already sits within 40 m on the same level (OSM often maps both the polygon and the node).
        for ((p, l) in nodePois) lb(l).pois.add(p)
        for (p in roomPois) {
            val dup = lb(p.level).pois.any { it.name.equals(p.name, ignoreCase = true) && IndoorGeo.distanceM(it.point, p.point) <= 40.0 }
            if (!dup) lb(p.level).pois.add(p)
        }

        if (levelB.isEmpty() && entrances.isEmpty()) return null

        // 4. Labels and the default floor.
        val refs = levelB.values.map { it.ref }
        val tagNames = nameVotes.mapValues { (_, v) -> v.maxByOrNull { it.value }!!.key }
        val display = IndoorLevelNames.displayNames(refs, tagNames, countryCode)
        val levels = levelB.values.map {
            IndoorLevel(it.ref, display[it.ref] ?: it.ref, it.rooms, it.corridors, it.pois, it.connectors, tagNames[it.ref])
        }
        val defaultRef = entrances.mapNotNull { it.level }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            ?.takeIf { it in refs }
            ?: refs.firstOrNull { it == "0" }
            ?: refs.firstOrNull { it.toDouble() >= 0 }
            ?: refs.firstOrNull()

        val vname = venue.el.tags["name"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: venue.el.tags["official_name"]?.trim()?.takeIf { it.isNotEmpty() }
        return IndoorVenue(venueId, vname, ring, levels, entrances.sortedBy { it.kind.ordinal }, defaultRef, countryCode)
    }

    /** Null for entrances that are not a way into the building (staircase, home). */
    private fun entranceKind(value: String, tags: Map<String, String>): EntranceKind? = when (value) {
        "main" -> EntranceKind.MAIN
        "yes", "secondary", "shop" ->
            if (tags["access"] == "delivery" || tags["access"] == "private") EntranceKind.SERVICE else EntranceKind.SECONDARY
        "service", "delivery" -> EntranceKind.SERVICE
        "emergency", "exit" -> EntranceKind.EMERGENCY
        else -> null
    }
}
