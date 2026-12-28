package app.vela.core.model

enum class TravelMode { DRIVE, WALK, BICYCLE, TRANSIT }

enum class ManeuverType {
    DEPART, ARRIVE, CONTINUE, STRAIGHT,
    TURN_LEFT, TURN_RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT, SHARP_LEFT, SHARP_RIGHT,
    UTURN, MERGE, FORK_LEFT, FORK_RIGHT, RAMP_LEFT, RAMP_RIGHT,
    ROUNDABOUT, EXIT_ROUNDABOUT, KEEP_LEFT, KEEP_RIGHT, UNKNOWN,
}

/** One step of a route. [instruction] is the human text fed to TTS + the banner. */
data class Maneuver(
    val type: ManeuverType,
    val instruction: String,
    val location: LatLng,
    val distanceMeters: Double,   // travel AFTER this maneuver, to the next one (OSRM step.distance;
                                  // the Google parser places each turn at the START of its step)
    val durationSeconds: Double,
    val road: String? = null,     // road being entered, for "… onto Elm Street"
    val ref: String? = null,      // highway ref of the road entered ("I 80") for the shield badge —
                                  // separate from [road] because a highway can have a name AND a ref
    val laneHint: String? = null, // e.g. "Use the right 2 lanes" (from Google's step markup)
    val side: String? = null,     // ARRIVE only: "left"/"right" — which side the destination is on
                                  // (OSRM's arrive modifier); null = unknown/straight ahead
    val lanes: List<Lane> = emptyList(), // per-lane turn guidance (from OSRM) for the Google-style diagram
    val roundabout: RoundaboutGeometry? = null, // ROUNDABOUT/EXIT_ROUNDABOUT only: how to draw the glyph
    val roundaboutExit: Int? = null, // ROUNDABOUT and its exit step: which exit to take (1 = first); every router phrases it, the car needs it as a number
    // Where the road you are on changes its NAME with no turn, along this maneuver's leg: the
    // "new name" steps foldRenames folded into it (a road that is called one thing here and
    // another a mile on). Ascending by [RoadRename.atMeters] from this maneuver. The banner and
    // the under-the-puck pill read the current name through [roadAt].
    val renames: List<RoadRename> = emptyList(),
    // The same instruction with the road left OUT, built by the same per-language template rather
    // than by stripping a tail (issue #596). Spoken instead of [instruction] when the user has
    // turned street names off in spoken directions; the banner and the step list always keep the
    // named form. Null where the router gave us no way to rebuild it (Google's abbreviated steps),
    // in which case speech falls back to [instruction] and simply keeps saying the name.
    val instructionNoRoad: String? = null,
    // Traffic lights the route drives through on the way to this maneuver, as meters before it
    // along the line (RouteGeometry.enrichWithLights; "Traffic-light guidance"). The voice says
    // "Pass the traffic light, then ..." for the ones still ahead of the car when it speaks.
    val lightsBeforeM: List<Double> = emptyList(),
    // The turn's own junction has a traffic light (RouteGeometry.enrichWithLights): the voice says
    // "At the light, turn left onto ..." near the turn and at it.
    val lightAtTurn: Boolean = false,
    // Stop signs the route stops at on the way to this maneuver, as meters before it, and whether
    // the car stops at one at the turn itself (RouteGeometry.enrichWithLights): "At the stop sign,
    // turn right onto ...", and further out "At the next stop sign" when none comes first.
    val stopsBeforeM: List<Double> = emptyList(),
    val stopAtTurn: Boolean = false,
    // OpenStreetMap bans this turn and both open routers refused it, but the legal way round cost
    // too much to replace Google's turn (TurnBans): the turn card and the step list say it may not
    // be allowed.
    val mayBeBanned: Boolean = false,
    // The compass letter ("N") Google's own step signs [ref] with here ("Turn right onto CA-1 N"),
    // which the map data does not carry (HybridRoute.headRefs). Null when no Google step says.
    val refHeading: String? = null,
    /** The step is a ferry crossing: it runs from the boarding to the landing. */
    val ferry: Boolean = false,
) {
    /** [ref] as the turn card's shield reads it: with [refHeading] after it ("CA 1 N"). */
    val shieldRef: String? get() = ref?.let { r -> refHeading?.let { "$r $it" } ?: r }

    /** The route number of the road you are on [traveledM] meters past this maneuver, as a shield
     *  reads it: with the letter Google gave where that number began (the latest rename passed that
     *  has one, else [refHeading]), kept while the road keeps that number. */
    fun shieldRefAt(traveledM: Double): String? {
        val r = roadAt(traveledM).second ?: return null
        val letter = renames.lastOrNull { it.atMeters <= traveledM && it.refHeading != null && sameRouteNumber(it.ref, r) }?.refHeading
            ?: refHeading?.takeIf { sameRouteNumber(r, ref) }
        return letter?.let { "$r $it" } ?: r
    }

    /** What the VOICE should say for this maneuver, honoring the spoken-street-names preference. */
    fun spokenInstruction(): String =
        if (app.vela.core.nav.SpokenRoadNames.enabled) instruction else instructionNoRoad ?: instruction

    /** The road (name, ref) you are on [traveledM] meters past this maneuver: the last rename
     *  already passed, else the road the maneuver itself entered. */
    fun roadAt(traveledM: Double): Pair<String?, String?> {
        var name = road; var r = ref
        for (x in renames) {
            if (x.atMeters > traveledM) break
            // A piece the map data has only by the road's number, with no name, is the same road:
            // its name stays. The router calls it a new road, and the pill showed the bare number
            // partway along a named state route (user drive 2026-12-02). A real new name is taken.
            if (!(x.road.isNullOrBlank() && !name.isNullOrBlank() && sameRouteNumber(x.ref, r))) name = x.road
            r = x.ref
        }
        return name to r
    }

    private fun sameRouteNumber(a: String?, b: String?): Boolean {
        fun key(s: String?) = s?.uppercase()?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() }
        val ka = key(a) ?: return false
        return ka == key(b)
    }
}

/** One of Google's exits: where it leaves the road ([at]), its [number] when it has one ("4A"),
 *  the signs it is posted toward ([dest]) in the open router's form ("I-5 N: Redding"), and
 *  which side it leaves on ([left]; null when Google's icon does not say). */
data class ExitSign(val at: LatLng, val number: String?, val dest: String?, val left: Boolean? = null)

/** A road leaving the route's road near straight on, where the route does not take it: the ramp
 *  or fork branch's point ([at]) and side ([left]), and whether the road the route stays on there
 *  is a freeway ([freeway]). Read from the open router's junctions between steps
 *  (`RouteGeometry.divergesOf`); one the router gives no road class for becomes a freeway one when
 *  the matcher's road piece at the junction is a motorway (`RouteGeometry.freewayDiverges`).
 *  `NavEngine`'s lane advice reads the freeway ones only. */
data class Diverge(val at: LatLng, val left: Boolean, val freeway: Boolean = true)

/** The lanes at a junction a step of the open router passes straight through (OSRM's
 *  `intersections[1..]`), where some go the route's way and some do not: the junction's point
 *  ([at]) and its [lanes], valid where they go the route's way. Read by
 *  `RouteGeometry.parseOsrmRoute`, for the lanes of a keep of Google's put in there
 *  (`GoogleKeepFill`). */
data class PassLanes(val at: LatLng, val lanes: List<Lane>)

/** One of Google's steps: its point ([at]), the street it goes onto ([road], as Google writes it,
 *  "E 8th St"), the side it turns ([left]; null when the step does not say), what its words say it
 *  does ([kind]; null for a plain turn or none), and whether they keep the road it is on
 *  ([stays]: "Keep right to stay on I-80 W"). */
data class StepName(val at: LatLng, val road: String?, val left: Boolean?, val kind: StepKind? = null, val stays: Boolean = false)

/** What one of Google's steps does, by its words: "Keep left" ([KEEP]), "Turn slightly right" or
 *  "Slight left" ([SLIGHT]), or a step onto a ramp ([RAMP]). */
enum class StepKind { KEEP, SLIGHT, RAMP }

/** One of Google's departures ("Head west on M1 toward A4"): its point ([at]), the street it
 *  starts on ([on]; null when its words name none, "Head toward Al Urubah Rd") and the one named
 *  after "toward" ([toward]). */
data class StepHead(val at: LatLng, val on: String?, val toward: String?)

/** A name change along a maneuver's leg: [atMeters] past the maneuver the road becomes [road] / [ref].
 *  [refHeading] is the compass letter Google signs [ref] with from there (HybridRoute.headRefs). */
data class RoadRename(val atMeters: Double, val road: String?, val ref: String?, val refHeading: String? = null)

/**
 * The shape of a roundabout maneuver, so its glyph can be DRAWN rather than picked from a fixed
 * pair of icons (issue #259: the old glyph was Material's `RoundaboutLeft` for every roundabout on
 * earth - permanently a 270-degree counter-clockwise exit, so it was wrong about the exit for
 * nearly every roundabout and wrong about the direction of travel for every left-hand-traffic
 * driver; a glance at it actively misinformed).
 *
 * [exitAngleDeg] is where the exit road leaves RELATIVE to the road you approached on: 0 = straight
 * on through, +90 = a right turn out, -90 = a left turn out, +/-180 = back the way you came.
 * Normalized to (-180, 180].
 *
 * [clockwise] is which way traffic circulates - true in left-hand-traffic countries, false in
 * right-hand ones. It is DERIVED, never assumed: joining a roundabout you always veer toward the
 * circulating lane, so the sign of the entry step's own turn is the driving side (verified against
 * live OSRM: an entry in Paris turns +84 degrees, entries in Milton Keynes turn -24 to -52).
 */
data class RoundaboutGeometry(val exitAngleDeg: Double, val clockwise: Boolean)

/** One approach lane's turn guidance: the arrow directions it permits ([indications], OSRM's set —
 *  "straight", "left", "slight right", "sharp left", "uturn", "none", …) and whether it's a valid lane
 *  for THIS maneuver ([valid] → drawn bright/highlighted; the others dimmed). [awayFromNext]: the
 *  router marks the lane valid, but by position it does not lead to the lanes of the fork right
 *  after this maneuver ([app.vela.core.data.RouteGeometry.lanesToNextFork]), so [valid] is false.
 *  The pass reads it to start again from the router's own flags. */
data class Lane(val indications: List<String>, val valid: Boolean, val awayFromNext: Boolean = false)

/** Which side of the roadway the lanes to use are on (for spoken/written lane guidance). */
enum class LaneSide { LEFT, RIGHT, CENTER }

/** A spoken-lane recommendation derived from OSRM's per-lane [Lane.valid] flags — the side the valid
 *  lanes sit on and how many there are ("use the right 2 lanes"). */
data class LaneGuidance(val side: LaneSide, val count: Int)

/**
 * Reduce a maneuver's [lanes] to a simple "use the <side> <n> lane(s)" hint, or null when there's
 * nothing useful to say — fewer than 2 lanes, no valid lane, every lane valid (any lane works), or the
 * valid lanes aren't a contiguous block at one edge (too fiddly to phrase; the arrow diagram covers it).
 * Mirrors the bright/dim logic the banner already uses, so the spoken hint matches the arrows.
 */
fun laneGuidance(lanes: List<Lane>): LaneGuidance? {
    if (lanes.size < 2) return null
    val valid = lanes.indices.filter { lanes[it].valid }
    if (valid.isEmpty() || valid.size == lanes.size) return null
    if (valid.last() - valid.first() != valid.size - 1) return null // not contiguous
    val side = when {
        valid.first() == 0 -> LaneSide.LEFT
        valid.last() == lanes.size - 1 -> LaneSide.RIGHT
        else -> LaneSide.CENTER
    }
    return LaneGuidance(side, valid.size)
}

/**
 * For a CONTINUE/STRAIGHT maneuver, whether the lanes represent a GENUINE fork worth announcing —
 * an "off" (invalid) lane that itself offers a straight/slight onward path, i.e. a parallel road you
 * could accidentally follow ("use the left 2 lanes to stay on I-80"). This is the case Google DOES
 * voice. It is FALSE for a plain turn bay at an intersection (an off lane marked only left/right/uturn):
 * you're sailing straight through, the turn lane is irrelevant, and Google stays silent — exactly the
 * "it says use the lanes to continue when nothing changes but the name" report. Requires a real valid
 * subset ([laneGuidance] != null) AND at least one off lane pointing straight-ish. When there are no
 * lanes, or every lane continues, [laneGuidance] is null → false → the continue is silenced.
 */
fun continueHasGenuineFork(lanes: List<Lane>): Boolean {
    if (laneGuidance(lanes) == null) return false
    return lanes.any { lane ->
        // Only an EXPLICIT straight/slight arrow on an off lane signals a parallel onward path. OSRM's
        // "none" means the lane has NO painted arrow (its API's own wording), NOT "continues straight" — a
        // plain turn bay or an unmarked outer lane is commonly emitted as "none", and treating it as
        // straight-ish would re-speak the exact turn-bay case this gate silences. ("through" is never
        // emitted — OSRM normalizes the OSM `turn:lanes` value `through` to `straight` — so it's omitted.)
        !lane.valid && lane.indications.any { ind -> ind == "straight" || ind.startsWith("slight") }
    }
}

data class RouteLeg(
    val distanceMeters: Double,
    val durationSeconds: Double,
    val durationInTrafficSeconds: Double?, // null when no live traffic available
    val maneuvers: List<Maneuver>,
)

/** One leg of a trip through stops as the router timed it: its length, its typical time and its
 *  live one (null without traffic). See [Route.legTimes]. */
data class LegTime(
    val distanceMeters: Double,
    val typicalSeconds: Double,
    val trafficSeconds: Double?,
)

/** One live-traffic congestion span along the route. [level] is Google's
 *  congestion grade (1 = moderate, 2 = heavy, 3+ = severe); free-flowing stretches
 *  are NOT listed (they're the gaps). [startMeters]..[startMeters]+[lengthMeters]
 *  locates it by distance from the route start — divide by the route distance for a
 *  fraction-along-route, which drives the per-segment color of the route line. */
data class TrafficSpan(
    val level: Int,
    val startMeters: Double,
    val lengthMeters: Double,
)

/** One stretch of the route with a known posted limit, in km/h, located like [TrafficSpan] by
 *  meters along the route's polyline. Stretches with no known limit are not listed. */
data class LimitSpan(
    val startMeters: Double,
    val lengthMeters: Double,
    val kmh: Double,
)

/**
 * A full route. When [durationInTrafficSeconds] is non-null it came straight
 * out of Google's directions response — i.e. the traffic is already baked in,
 * which is the entire reason for scraping directions rather than self-routing.
 */
/**
 * Where a route came from, as ONE fact instead of four booleans. Every consumer that used to ask
 * "is it provisional, is it abbreviated, is it offline, does it have traffic" in some combination
 * asks [Route.drivable] or [Route.hasRealSteps] instead, and the trip log records the name so a
 * replay says which router produced the line. The booleans stay for one release as the source of
 * truth for the derived properties; the source is stamped at every constructor and the next step
 * computes the booleans from it.
 */
enum class RouteSource {
    /** The open router's own route (FOSSGIS OSRM), full turn-by-turn. */
    OSRM,
    /** OSRM driven through vias sampled from a Google polyline: Google's path, OSRM's steps. */
    OSRM_VIA_SNAP,
    /** Google's keyless directions with their own steps; long trips can carry abbreviated ones. */
    GOOGLE_NAMED,
    /** Google's route adopted while the open router was down: the steps are abbreviated and the
     *  nav recheck upgrades them once OSRM answers again. */
    GOOGLE_ABBREVIATED,
    /** A Google alternate in the picker: polyline and ETA are real, the steps are placeholders
     *  until it is picked and named. Never driven as is. */
    GOOGLE_PROVISIONAL,
    /** Google's line kept as is, turns taken from its bends and each stretch named from the map's
     *  vector tiles (LineNamer), with exit numbers and signs where Google's reply has the exit.
     *  No lanes. */
    GOOGLE_LINE_NAMED,
    /** Google's line, with the open router's maneuvers where the two routes share the road and
     *  tile-named turns (LineNamer) where Google leaves it (HybridRoute). */
    GOOGLE_HYBRID,
    /** On-device OsmAnd obf routing (downloaded region). */
    OBF,
    /** On-device GraphHopper graph (the retired offline engine; kept so old trip files read back). */
    GRAPHHOPPER,
    /** The FOSSGIS Valhalla bicycle profile (the bike-safe setting). */
    VALHALLA,
    /** A route read back from a trip file that predates the source field. */
    UNKNOWN,
}

private val PLAIN_TURNS = setOf(
    ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
    ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT, ManeuverType.UTURN,
)

/** One ferry crossing of a route: [step] sits [startMeters] along the line and the crossing is [lengthMeters] long. */
@kotlinx.serialization.Serializable
data class FerrySpan(val startMeters: Double, val lengthMeters: Double, @kotlinx.serialization.Contextual val step: Maneuver)

/** [Route.tolls]: the fastest route differs from the one Google gives with tolls avoided, so it
 *  probably uses a toll road ([MAY_HAVE_TOLLS]); the avoiding route has none ([NO_TOLLS]). */
enum class TollNote { MAY_HAVE_TOLLS, NO_TOLLS }

data class Route(
    val polyline: List<LatLng>,
    val legs: List<RouteLeg>,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val durationInTrafficSeconds: Double?,
    val summary: String? = null,
    val trafficSpans: List<TrafficSpan> = emptyList(),
    // Google's *typical* best-case→worst-case spread for this trip ("usually 1 hr 8 min
    // to 1 hr 27 min"), independent of the current moment — its own depart-time planning
    // hint, from the response's summary[10][4]. Null when Google ships no range (short
    // trips, walk/bike). This is the keyless stand-in for a per-departure prediction:
    // the future-departure request field is login/app-only (see DirectionsPb), so we
    // surface the range Google itself shows rather than a false-precision single ETA.
    val typicalLowSeconds: Double? = null,
    val typicalHighSeconds: Double? = null,
    // A "provisional" alternate: its polyline + ETA are good (Google's), but its turn-by-turn is a
    // placeholder — it gets NAMED (map-matched / snapped) only when you actually pick it to navigate,
    // so the picker loads fast and we don't snap routes you never drive. Primary route is never provisional.
    val provisional: Boolean = false,
    // Google's keyless fallback steps: the polyline is complete but the maneuvers are ABBREVIATED
    // for longer trips (a 6-mile route once carried 2 of ~10 turns) — the banner can't match the
    // drawn line. Set only on the OSRM-down fallback branches; NavSession's recheck silently
    // upgrades an adopted abbreviated route to full steps once the open router recovers.
    val abbreviatedSteps: Boolean = false,
    // The user asked to avoid tolls/highways but this route came from a router that cannot
    // honor that (online OSRM rejects excludes, Google keyless has no avoid param, and the
    // on-device engine had no coverage or timed out) - the picker shows an honesty note so a
    // toggled-on avoid is never silently ignored (the Reddit "still routed me through the
    // motorway" report).
    val avoidNotHonored: Boolean = false,
    // Computed ON THE PHONE from a downloaded region (no network, or an avoid toggle Google could
    // not honor). The picker says so instead of a traffic word: an offline route has no live
    // traffic and the user should know which kind they are looking at (issue #350).
    val offline: Boolean = false,
    /** The open router's route a reroute took in place of Google's line: Google was not back in
     *  time, its best route goes another way that could not be named within the reroute's wait,
     *  or this route loops off its road and back (`RouteGeometry.loopsBack`). A re-check's Google
     *  line replaces it as it does a route planned on the phone (`RouteHeal.standIn`). */
    val standIn: Boolean = false,
    /** The ORDERED waypoint list this route was built through when the chooser's camera pass
     *  added side-street detour points to the user's stops (issue #600): the user's stops plus the
     *  invisible detour vias, in travel order. Empty for every ordinary route. Nav starts a drive on
     *  such a route with the vias as SILENT stops, so a reroute or recheck keeps the detour instead
     *  of routing straight back through the cameras. */
    val detourPlan: List<LatLng> = emptyList(),
    /** The name of the user's saved route this is (issue #622); shown on its row instead of the "via". */
    val savedName: String? = null,
    /** What the chooser can say about tolls on this route, from asking Google for the same trip with
     *  tolls avoided ([app.vela.core.nav.TollCompare]). Null when it says nothing. */
    val tolls: TollNote? = null,
    /** Where the route crosses water by ferry, as Google's own steps place it ([app.vela.core.data.FerrySteps]). */
    val ferrySpans: List<FerrySpan> = emptyList(),
    /** The reply's note that the route has a ferry, also for one that starts on the boat, which has no ferry step. */
    val ferryNotice: Boolean = false,
    // See [RouteSource]. Stamped by every constructor; UNKNOWN only for old trip files.
    val source: RouteSource = RouteSource.UNKNOWN,
    /** Local road name -> its Latin alias for the roads this route drives, from data the router had
     *  in hand: OSM `name:en`, else a Latin `name:latin`, on an obf route (the obf carries the tags
     *  natively), and Google's own name for the street at the same step on a route built against
     *  Google's reply ([app.vela.core.data.naming.GoogleLatinNames]). The tiles supply more as
     *  they load. Merged into the romanized-name dictionary when the route is shown or adopted, so
     *  guidance in a non-Latin region says and shows real names instead of the local script or
     *  the ICU skeleton (issue #184). */
    val roadNamesLatin: Map<String, String> = emptyMap(),
    /** The line to DRAW, when it is not [polyline] (2026-10-03): a route that follows Google's line
     *  is drawn on OpenStreetMap's geometry instead (the open router's line where the two agree,
     *  the matched road shape where Google goes its own way), because the roads under it are drawn
     *  from OpenStreetMap and Google's smoother line sat off their center on every curve. Guidance
     *  keeps [polyline]. */
    val drawPolyline: List<LatLng>? = null,
    /** How the steps were put together, for the trip file (the `RD` line's flags): `key=value`
     *  words joined by `;`, counts and milliseconds only. Never a name, a place or a comma. Empty
     *  when the route was not stitched from more than one source. */
    val made: String = "",
    /** The street names fell short: a stretch of the line went out with its turns read from its
     *  bends alone, because the services that name it did not answer before the deadline. The
     *  drive re-checks such a route on the fast interval and swaps in the same course once it
     *  comes back named ([app.vela.core.nav.RouteHeal]). */
    val namesShort: Boolean = false,
    /** Lane detail was skipped to meet a reroute's deadline: the stretches of Google's line named
     *  by the map matcher carry no lane arrows, which a planning fetch would have asked the open
     *  router for. The drive re-checks such a route on the fast interval and swaps in the same
     *  course built at leisure ([app.vela.core.nav.RouteHeal]). */
    val lanesShort: Boolean = false,
    /** The legs of a trip through stops, each with its own time, in trip order: Google answers a
     *  waypointed request with one per leg (read by `DirectionsParser`), and the on-device chain
     *  keeps each leg's. The steps stay in [legs] as one leg; this is only the figures, so the
     *  time to a stop is its legs' own rather than a share of the trip's
     *  (`NavEngine.legSecondsBeyond`). Empty for a direct trip and for a route whose router gave
     *  no per-leg times. */
    val legTimes: List<LegTime> = emptyList(),
    /** Google's exits along [polyline], each at the point Google puts it, with its number and
     *  signs (read by `DirectionsParser`). The steps of a route named from the map tiles take
     *  them, since the tiles carry neither (`LineNamer`). Empty for every other router. */
    val exitSigns: List<ExitSign> = emptyList(),
    /** Google's steps along [polyline] that name a street or a side, each at its own point (read
     *  by `DirectionsParser`). A turn the map tiles leave unnamed takes the street of the one at
     *  its corner (`LineNamer`). Empty for every other router. */
    val stepNames: List<StepName> = emptyList(),
    /** Google's departures along [polyline] that name a street, one per leg (read by
     *  `DirectionsParser`). The route's first street takes its Latin name from them
     *  (`GoogleLatinNames`). Empty for every other router. */
    val stepHeads: List<StepHead> = emptyList(),
    /** The point of every one of Google's steps along [polyline] (read by `DirectionsParser`), for
     *  telling where Google's directions have no step (`HybridRoute.stitch`). Empty for every
     *  other router. */
    val stepPoints: List<LatLng> = emptyList(),
    /** Google's side of the road for the end of each of its legs, the last one the destination
     *  (read by `DirectionsParser`): "left", "right", "" where Google's reply gives no side, or null
     *  where the reply lacks the leg's end block. The arrival says Google's side
     *  (`NavEngine.withArrivalSide`). Empty for every other router. */
    val googleLegSides: List<String?> = emptyList(),
    /** The posted limits along [polyline], when the router read them from its own data (the
     *  on-device obf router). Empty for every other source: the drive samples those ahead of the
     *  car instead ([app.vela.core.nav.LimitDrops.sample]). */
    val limitSpans: List<LimitSpan> = emptyList(),
    /** The roads that leave the route's road near straight on along [polyline] where the route
     *  goes on, from the open router's junctions ([Diverge]), the ones on a freeway marked. Empty
     *  for a route with none or a router that gives no junctions. A lane phrase is not spoken
     *  while a freeway one to the same side lies between the car and its step
     *  (`NavEngine.divergeBefore`). */
    val diverges: List<Diverge> = emptyList(),
    /** The open router's lanes at the junctions along [polyline] that its steps pass straight
     *  through, where the lanes split ([PassLanes]). Empty for a route with none or a router that
     *  gives none. A keep of Google's put in at such a junction takes its lanes
     *  (`GoogleKeepFill`). */
    val passLanes: List<PassLanes> = emptyList(),
) {
    /** The route takes a ferry, whichever source its steps came from. */
    val includesFerry: Boolean get() = ferryNotice || ferrySpans.isNotEmpty() || legs.any { l -> l.maneuvers.any { it.ferry } }

    val hasLiveTraffic: Boolean get() = durationInTrafficSeconds != null

    /** The congestion stretches the car at [traveledM] along the line has not yet passed, the one
     *  in it included: the count the trip notes give. */
    fun stretchesAhead(traveledM: Double): Int = trafficSpans.count { it.startMeters + it.lengthMeters > traveledM }

    /** The plain turns of this route: lefts, rights and U-turns. Ramps, exits, merges, forks and
     *  roundabouts are not counted: a sign names them, and no fallback produces them bare. */
    val turns: Int get() = maneuvers.count { it.type in PLAIN_TURNS }

    /** How many of [turns] name a road or a number. */
    val namedTurns: Int get() = maneuvers.count { it.type in PLAIN_TURNS && (!it.road.isNullOrBlank() || !it.ref.isNullOrBlank()) }

    /** Safe to hand to the nav session as is: not a provisional picker alternate whose steps are
     *  placeholders. The one question NavSession asks before adopting a candidate. */
    val drivable: Boolean get() = !provisional && source != RouteSource.GOOGLE_PROVISIONAL

    /** Its maneuvers match its line turn for turn: not Google's abbreviated fallback steps. The
     *  question the recheck asks before it lets a candidate replace the current route. */
    val hasRealSteps: Boolean get() = !abbreviatedSteps && source != RouteSource.GOOGLE_ABBREVIATED

    /** Computed on the phone, no live traffic possible. */
    val isOffline: Boolean get() = offline || source == RouteSource.OBF || source == RouteSource.GRAPHHOPPER
    val maneuvers: List<Maneuver> get() = legs.flatMap { it.maneuvers }

    /** Google's typical low→high spread, when present (and actually a spread, not a
     *  degenerate point) — drives the depart-time chooser's "usually X–Y" hint. */
    val typicalRangeSeconds: Pair<Double, Double>?
        get() {
            val lo = typicalLowSeconds ?: return null
            val hi = typicalHighSeconds ?: return null
            return if (hi - lo >= 30.0) lo to hi else null
        }

    /** How much slower the live, traffic-aware time is than the typical time
     *  (1.0 = no traffic; 1.4 = 40% slower). Null when no live traffic is known —
     *  drives the route line's congestion color. */
    val trafficRatio: Double?
        get() = durationInTrafficSeconds?.let { t -> if (durationSeconds > 0) t / durationSeconds else null }

    /** The seconds the live traffic adds: the live time less the typical one. Null when no live
     *  traffic is known. */
    val trafficDelaySeconds: Double?
        get() = durationInTrafficSeconds?.let { it - durationSeconds }

    /** How heavy the traffic is ([TrafficGrade.of], from [trafficRatio] and
     *  [trafficDelaySeconds]): what colors this route's time and names its traffic. Null when no
     *  live traffic is known. */
    val trafficGrade: TrafficGrade?
        get() = TrafficGrade.of(trafficRatio, trafficDelaySeconds)
}
