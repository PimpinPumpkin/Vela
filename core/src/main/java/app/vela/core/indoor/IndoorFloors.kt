package app.vela.core.indoor

import app.vela.core.model.LatLng
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * One chip of the floor selector. [ref] is the OSM level the chip stands for, [label] what it reads, and
 * [members] every OSM level drawn while it is selected: [ref] itself plus the fractional technical levels
 * folded into it.
 */
data class IndoorFloor(val ref: String, val label: String, val members: Set<String>)

/**
 * The floors a venue offers (SPEC 6.4a, pure). OSM maps split levels, ramps and stair landings as fractional
 * levels ("1.3", "-0.4"); a fractional level that holds no room is not a floor anyone picks, so its content is
 * drawn with the nearest real floor and it gets no chip. Labels: the floor's own name tag, else the level
 * number rounded, below ground "B1", "B2"; where the ground floor is called 1 (US, CA, JP, KR, CN, TW) and
 * the venue has a level 0, levels at or above 0 count from 1.
 */
object IndoorFloors {
    private val GROUND_IS_ONE = setOf("US", "CA", "JP", "KR", "CN", "TW")

    private fun fractional(ref: String): Boolean = (ref.toDoubleOrNull() ?: 0.0).let { it != floor(it) }

    /** The selector's floors, highest first. Empty for a venue with no levels. */
    fun of(v: IndoorVenue): List<IndoorFloor> {
        val levels = v.levels
        if (levels.isEmpty()) return emptyList()
        val kept = levels.filter { !fractional(it.ref) || it.rooms.isNotEmpty() }.ifEmpty { levels }
        val members = LinkedHashMap<String, MutableSet<String>>()
        for (k in kept) members[k.ref] = linkedSetOf(k.ref)
        for (lv in levels) {
            if (lv.ref in members) continue
            val target = kept.minWith(compareBy<IndoorLevel>({ abs(it.ordinal - lv.ordinal) }, { abs(it.ordinal) }))
            members.getValue(target.ref).add(lv.ref)
        }
        val labels = labels(kept, v.countryCode, levels.any { it.ref == "0" })
        return kept.sortedByDescending { it.ordinal }.map { IndoorFloor(it.ref, labels.getValue(it.ref), members.getValue(it.ref)) }
    }

    /** The floor whose chip shows OSM level [ref] (itself or the floor it is folded into); null when none. */
    fun floorOf(floors: List<IndoorFloor>, ref: String?): String? =
        if (ref == null) null else floors.firstOrNull { ref in it.members }?.ref

    /**
     * A label per level of [levels], never two alike: tag names and rounded numbers first; on a clash a
     * fractional level shows its exact number; then tags are dropped; then the raw OSM values.
     */
    fun labels(levels: List<IndoorLevel>, countryCode: String?, hasGround: Boolean): Map<String, String> {
        val shift = hasGround && countryCode?.uppercase() in GROUND_IS_ONE
        fun number(ref: String, exact: Boolean): String {
            val raw = ref.toDoubleOrNull() ?: return ref
            val v = if (shift && raw >= 0) raw + 1 else raw
            if (exact) return IndoorLevels.canonical(v.toString()) ?: ref
            return if (v < 0) "B" + max(1L, floor(-v + 0.5).toLong()) else floor(v + 0.5).toLong().toString()
        }
        fun attempt(tags: Boolean, exactFractions: Boolean): Map<String, String> = levels.associate { lv ->
            val tag = if (tags) lv.tagName?.trim()?.takeIf { it.isNotEmpty() } else null
            lv.ref to (tag ?: number(lv.ref, exactFractions && fractional(lv.ref)))
        }
        for ((tags, exact) in listOf(true to false, true to true, false to true)) {
            val m = attempt(tags, exact)
            if (m.values.toSet().size == levels.size) return m
        }
        return levels.associate { it.ref to it.ref }
    }
}

/** Which fill a room draws with (SPEC 6.4a): what it is used for, from its tags and its [RoomKind]. */
object IndoorFill {
    fun defaultFor(kind: RoomKind): RoomFill = when (kind) {
        RoomKind.TENANT -> RoomFill.SHOP
        RoomKind.COMMON -> RoomFill.COMMON
        RoomKind.TOILETS -> RoomFill.TOILETS
        RoomKind.SERVICE -> RoomFill.SERVICE
        RoomKind.OTHER -> RoomFill.ROOM
    }

    fun of(room: Room): RoomFill = room.fill ?: defaultFor(room.kind)

    /** [category] is the tenant's PoiIcons group when it has one ("food", "cafe", "shop", ...). */
    fun fromTags(tags: Map<String, String>, kind: RoomKind, category: String?): RoomFill = when {
        kind == RoomKind.SERVICE -> RoomFill.SERVICE
        kind == RoomKind.TOILETS -> RoomFill.TOILETS
        tags["railway"] == "platform" || tags["public_transport"] == "platform" || tags["aeroway"] == "gate" -> RoomFill.TRANSIT
        category == "food" || category == "cafe" -> RoomFill.FOOD
        kind == RoomKind.TENANT -> RoomFill.SHOP
        else -> defaultFor(kind)
    }
}

/** Geometry the map side needs from `:core` (IndoorGeo stays internal). */
object IndoorShapes {
    /** A station, terminal or mall this close to the camera stands in when no venue encloses it (m). */
    const val NEAR_M = 80.0

    /**
     * A point inside [ring] for its label: the centroid when it falls inside, else the middle of the widest
     * inside run of the east-west line through the centroid (an L or U shaped room).
     */
    fun labelPoint(ring: List<LatLng>): LatLng {
        val c = IndoorGeo.centroid(ring)
        if (ring.size < 3 || IndoorGeo.contains(ring, c)) return c
        val xs = ArrayList<Double>()
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]; val b = ring[j]
            if ((a.lat > c.lat) != (b.lat > c.lat)) xs.add((b.lng - a.lng) * (c.lat - a.lat) / (b.lat - a.lat) + a.lng)
            j = i
        }
        xs.sort()
        var best = -1.0
        var at = c
        var k = 0
        while (k + 1 < xs.size) {
            val w = xs[k + 1] - xs[k]
            if (w > best) { best = w; at = LatLng(c.lat, (xs[k] + xs[k + 1]) / 2) }
            k += 2
        }
        return at
    }

    /** Meters from [p] to [ring]: 0 inside, else the distance to its nearest edge. */
    fun distanceM(ring: List<LatLng>, p: LatLng): Double =
        if (ring.size < 3) Double.MAX_VALUE else if (IndoorGeo.contains(ring, p)) 0.0 else IndoorGeo.nearestEdge(ring, p).first

    fun distanceM(a: LatLng, b: LatLng): Double = IndoorGeo.distanceM(a, b)

    fun areaM2(ring: List<LatLng>): Double = IndoorGeo.areaM2(ring)
}
