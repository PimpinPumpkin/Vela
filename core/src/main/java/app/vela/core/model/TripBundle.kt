package app.vela.core.model

import kotlinx.serialization.Serializable

/**
 * One saved trip: everything needed to open a trip with no network, in one package. The
 * destination's place sheet, the drive routes (whole: polyline, legs and maneuvers, so Start
 * drives one offline), the walking route, the transit board with its departures, the Street View
 * panoramas at the destination, and the name of the offline map region holding the corridor tiles.
 *
 * Files live under `tripbundles/<id>/`: `bundle.json`, the place records under `places/`, the
 * panoramas (metadata JSON + JPEG) under `sv/`. Deleting the directory deletes the trip; the
 * MapLibre tile region ([regionName]) is removed alongside by the caller.
 *
 * [pieces] is what the save actually got, one row per kind, so neither the save's own summary nor
 * the saved-trips list ever claims a piece that is not there.
 */
@Serializable
data class TripBundle(
    val id: String,
    /** "Your location to Google Cafe". */
    val name: String,
    val createdAtMs: Long = 0L,
    /** Planned wall-clock (null = a trip for now). Centers the transit slices. */
    val tripTimeMs: Long? = null,
    val originName: String,
    /** Null when the phone had no location fix and no origin was picked: no routes then. */
    val originLat: Double? = null,
    val originLng: Double? = null,
    /** Custom origin place when the trip starts somewhere named (null = live location). */
    val originPlace: Place? = null,
    /** Full destination place (details included) for offline sheet opens. */
    val destPlace: Place,
    val waypoints: List<Place> = emptyList(),
    /** The mode the trip opens on (the mode the user had picked when saving). */
    val travelMode: TravelMode = TravelMode.DRIVE,
    /** The primary drive route. Kept for bundles written before [driveRoutes] existed. */
    val route: Route? = null,
    /** Every drive route the router offered, named (full turn-by-turn), fastest first. */
    val driveRoutes: List<Route> = emptyList(),
    /** The way back: drive routes from the destination to the origin, named, saved with the outbound ones. */
    val returnRoutes: List<Route> = emptyList(),
    /** File name under the bundle folder of the destination's street picture (the one the place sheet shows), or null. */
    val picture: String? = null,
    val walkRoute: Route? = null,
    /** Transit itineraries from several departure slices, deduplicated, by departure. */
    val transit: List<TransitItinerary> = emptyList(),
    val transitAsOfMs: Long = 0L,
    /** MapLibre offline region holding the corridor tiles. */
    val regionName: String = "",
    /** File names (no dirs) of the copied place records under `places/`. */
    val placeFiles: List<String> = emptyList(),
    /** Pano ids copied under `sv/`. */
    val svPanoIds: List<String> = emptyList(),
    /** What each part of the save got. */
    val pieces: List<TripPiece> = emptyList(),
    /** True once every piece has finished (a save killed midway reads false). */
    val complete: Boolean = false,
    /** Format version, written by the saver ([FORMAT_VERSION]); 0 = a file from before the field existed. Readers ignore fields they do not know. */
    val version: Int = 0,
) {
    companion object {
        /** 2 = adds [returnRoutes], [picture] and a day of transit slices. */
        const val FORMAT_VERSION = 2
    }

    val origin: LatLng? get() = if (originLat != null && originLng != null) LatLng(originLat, originLng) else null

    /** The drive routes, falling back to the single [route] older bundles carried. */
    val drives: List<Route> get() = driveRoutes.ifEmpty { listOfNotNull(route) }

    fun piece(kind: TripPieceKind): TripPiece? = pieces.firstOrNull { it.kind == kind }
}

/** The parts of a saved trip, in the order the save runs and the card lists them. */
@Serializable
enum class TripPieceKind { PLACE, DRIVE, WALK, TRANSIT, STREET_VIEW, MAP }

@Serializable
enum class TripPieceStatus {
    /** Not started yet. */
    WAITING,
    RUNNING,
    /** Saved; [TripPiece.count] says how many. */
    SAVED,
    /** The provider answered, with nothing: no transit service, no Street View coverage. */
    NO_DATA,
    /** The fetch itself failed (timeout, error); [TripPiece.reason] says which. */
    FAILED,
    /** Deliberately not fetched; [TripPiece.reason] says why. */
    SKIPPED,
}

/** Why a piece failed or was skipped. */
@Serializable
enum class TripPieceReason {
    TIMEOUT,
    ERROR,
    /** No origin: the phone had no location fix. */
    NO_ORIGIN,
    /** Too far to walk. */
    TOO_FAR,
    /** The map corridor is too large to download on a metered connection. */
    WIFI_ONLY,
    /** Over the size cap. */
    TOO_LARGE,
    /** "Use Vela without Google" is on and the piece only exists on Google. */
    GOOGLE_OFF,
    /** "Load photos" or "Use less data" says no: no street pictures are fetched. */
    PHOTOS_OFF,
    CANCELED,
}

@Serializable
data class TripPiece(
    val kind: TripPieceKind,
    val status: TripPieceStatus = TripPieceStatus.WAITING,
    /** Routes, itineraries, panoramas, photos; tiles for [TripPieceKind.MAP]. */
    val count: Int = 0,
    /** A second count where one helps: reviews for the place, departures for transit. */
    val count2: Int = 0,
    val bytes: Long = 0L,
    val reason: TripPieceReason? = null,
    /** Free-form detail for the log (an exception message); never shown as UI text. */
    val detail: String? = null,
    /** 0..100 while [TripPieceStatus.RUNNING], for the pieces that can tell. */
    val pct: Int? = null,
)
