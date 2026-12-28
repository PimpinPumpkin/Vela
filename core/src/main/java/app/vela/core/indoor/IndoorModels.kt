package app.vela.core.indoor

import app.vela.core.model.LatLng
import kotlinx.serialization.Serializable

/**
 * One indoor venue (a mall, an airport terminal, a station) built from OpenStreetMap "Simple Indoor
 * Tagging". [outline] is the building ring (open: the closing point is not repeated), [levels] are
 * ordered bottom to top, and [entrances] sit on the outline. A venue with an empty [levels] list is a
 * footprint-plus-entrances venue (most malls: nobody has mapped the interior).
 *
 * [defaultLevelRef] is the floor a selector should open on (the entrance level), [countryCode] the
 * ISO country the level labels were derived for (null when unknown).
 */
@Serializable
data class IndoorVenue(
    val id: String,
    val name: String?,
    val outline: List<LatLng>,
    val levels: List<IndoorLevel>,
    val entrances: List<Entrance>,
    val defaultLevelRef: String? = null,
    val countryCode: String? = null,
) {
    fun level(ref: String): IndoorLevel? = levels.firstOrNull { it.ref == ref }
}

/**
 * One floor. [ref] is the canonical OSM `level` value ("0", "-1", "1.5"); [displayName] is the label a
 * floor selector shows (see [IndoorLevelNames]). Content is per floor: a room that spans several
 * levels appears in each of them.
 */
@Serializable
data class IndoorLevel(
    val ref: String,
    val displayName: String,
    val rooms: List<Room> = emptyList(),
    val corridors: List<Corridor> = emptyList(),
    val pois: List<IndoorPoi> = emptyList(),
    val connectors: List<Connector> = emptyList(),
    /** The floor's own name tag (`level:ref`, `level:name`, `level_name`, majority vote), null when untagged. */
    val tagName: String? = null,
) {
    /** Numeric height order (OSM level values are numbers; [ref] is always parseable). */
    val ordinal: Double get() = ref.toDoubleOrNull() ?: 0.0
}

@Serializable
enum class RoomKind {
    /** A shop, restaurant or other named tenant (a shop/amenity tag, or a named `indoor=room`). */
    TENANT,

    /** Shared space: atrium, food court, concourse (`indoor=area`). */
    COMMON,

    TOILETS,

    /** Storage, plant, staff or vacant units: drawn as a plain fill, never labeled. */
    SERVICE,

    OTHER,
}

/** What a room is used for, which picks its fill on the map ([IndoorFill]). */
@Serializable
enum class RoomFill { SHOP, FOOD, TOILETS, TRANSIT, COMMON, SERVICE, ROOM }

/** [fill] is null when the parser had nothing better than the [kind] ([IndoorFill.of] resolves it). */
@Serializable
data class Room(val polygon: List<LatLng>, val name: String?, val kind: RoomKind, val fill: RoomFill? = null)

/** A walkway: [path] is a ring when [closed] (`indoor=corridor` areas) or a line (`highway=corridor`). */
@Serializable
data class Corridor(val path: List<LatLng>, val closed: Boolean)

/**
 * A tenant or amenity label point. [category] is a PoiIcons group key ("food", "cafe", "shop",
 * "health", ...). [levelAssumed] is true when the element carried no `level` tag and was put on
 * level 0 (the OSM default).
 */
@Serializable
data class IndoorPoi(
    val point: LatLng,
    val name: String,
    val category: String,
    val level: String,
    val osmId: String = "",
    val levelAssumed: Boolean = false,
)

@Serializable
enum class ConnectorKind { ELEVATOR, ESCALATOR, STAIRS, TOILETS, INFO }

@Serializable
data class Connector(val point: LatLng, val kind: ConnectorKind, val name: String? = null)

@Serializable
enum class EntranceKind { MAIN, SECONDARY, SERVICE, EMERGENCY }

/** A door in the building outline. [bearing] is the compass direction pointing OUT of the building
 *  (0 = north, clockwise); [level] is the entrance's own level tag when it has one. */
@Serializable
data class Entrance(
    val point: LatLng,
    val kind: EntranceKind,
    val bearing: Double,
    val level: String? = null,
)
