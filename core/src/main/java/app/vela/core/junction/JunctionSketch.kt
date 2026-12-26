package app.vela.core.junction

import app.vela.core.model.Lane
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoundaboutGeometry

/** A painted lane arrow: the direction a lane allows, as one of six drawn shapes. */
enum class ArrowDir { LEFT, SLIGHT_LEFT, STRAIGHT, SLIGHT_RIGHT, RIGHT, UTURN }

/** One approach lane, left to right in the driving direction: the arrows painted in it and whether it serves this maneuver. */
data class SketchLane(val arrows: List<ArrowDir>, val valid: Boolean)

enum class ArmKind { THROUGH, EXIT }

/** A road leaving the junction: [bearingDeg] is relative to the approach (0 straight on, +90 right, -90 left, 180 back),
 *  [lanesEachWay] the lanes in each direction. */
data class SketchArm(val bearingDeg: Double, val lanesEachWay: Int, val kind: ArmKind)

/**
 * What the junction picture draws, from the maneuver the drive already has (type, lanes, roundabout shape):
 * the approach lanes with their arrows and valid flags, the roads the maneuver implies (the road ahead and the exit),
 * the driving side, and for a roundabout the ring. Never built without lane data.
 * [key] names the maneuver so a tap-dismiss lasts for that maneuver only.
 */
data class JunctionSketch(
    val lanes: List<SketchLane>,
    val arms: List<SketchArm>,
    val exitBearingDeg: Double,
    val leftHand: Boolean,
    val ring: Boolean,
    /** Ring travel direction when [ring]: clockwise on screen (left-hand traffic). */
    val ringClockwise: Boolean,
    val oppositeLanes: Int,
    val key: String,
    /** A motorway-class exit or fork: drawn as one carriageway with a gore, no crosswalks and no corner blocks. */
    val freeway: Boolean = false,
)

object JunctionSketcher {
    /** Types that get a picture. MERGE, STRAIGHT, CONTINUE, UTURN, ARRIVE, DEPART never do. */
    private val TYPES = setOf(
        ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
        ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT, ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT,
        ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT,
        ManeuverType.ROUNDABOUT,
    )

    private fun norm(s: String) = s.trim().lowercase().replace('_', ' ')

    /** The drawn arrows of one lane indication; "none", "unknown" and blank draw no arrow (a stem only, never an invented one). */
    fun arrowOf(indication: String): ArrowDir? = when (norm(indication)) {
        "straight" -> ArrowDir.STRAIGHT
        "left", "sharp left" -> ArrowDir.LEFT
        "slight left", "merge to left" -> ArrowDir.SLIGHT_LEFT
        "right", "sharp right" -> ArrowDir.RIGHT
        "slight right", "merge to right" -> ArrowDir.SLIGHT_RIGHT
        "uturn" -> ArrowDir.UTURN
        else -> null
    }

    /** A lane that only turns (every arrow a turn, at least one). */
    private fun dedicated(l: SketchLane) = l.arrows.isNotEmpty() && l.arrows.none { it == ArrowDir.STRAIGHT }

    /** Where the exit road leaves, relative to the approach: from the maneuver type, or the roundabout's measured angle. */
    fun exitBearing(type: ManeuverType, roundabout: RoundaboutGeometry?): Double? = when (type) {
        ManeuverType.TURN_LEFT -> -90.0
        ManeuverType.TURN_RIGHT -> 90.0
        ManeuverType.SLIGHT_LEFT -> -45.0
        ManeuverType.SLIGHT_RIGHT -> 45.0
        ManeuverType.SHARP_LEFT -> -135.0
        ManeuverType.SHARP_RIGHT -> 135.0
        ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT -> -22.0
        ManeuverType.FORK_RIGHT, ManeuverType.KEEP_RIGHT -> 22.0
        ManeuverType.RAMP_LEFT -> -30.0
        ManeuverType.RAMP_RIGHT -> 30.0
        ManeuverType.ROUNDABOUT -> roundabout?.exitAngleDeg
        else -> null
    }

    /**
     * The sketch for a maneuver, or null where no picture belongs: a type that is not a turn, fork, exit or roundabout,
     * no lane data, a roundabout with no measured shape, or a plain approach (fewer than 3 lanes and no dedicated turn
     * lane, unless it is a highway exit or fork).
     */
    fun build(
        type: ManeuverType,
        lanes: List<Lane>,
        roundabout: RoundaboutGeometry?,
        highway: Boolean,
        leftHandTraffic: Boolean?,
    ): JunctionSketch? {
        if (type !in TYPES || lanes.isEmpty()) return null
        val bearing = exitBearing(type, roundabout) ?: return null
        // A lane the router marks "none", or lists nothing for, goes straight on: the card's lane strip draws it so too.
        val sk = lanes.take(8).map { l ->
            val a = l.indications.mapNotNull { arrowOf(it) }.distinct()
            val through = l.indications.isEmpty() || l.indications.any { norm(it).let { n -> n == "none" || n.isEmpty() } }
            SketchLane(if (a.isEmpty() && through) listOf(ArrowDir.STRAIGHT) else a, l.valid)
        }
        val hwExit = highway && type in HIGHWAY_TYPES
        if (!(sk.size >= 3 || sk.any { dedicated(it) } || hwExit)) return null
        val ring = type == ManeuverType.ROUNDABOUT
        // Roundabouts say their own direction; elsewhere the router's driving side, else right-hand.
        val left = if (ring) roundabout!!.clockwise else leftHandTraffic == true
        val outLanes = sk.count { it.valid }.coerceIn(1, 3)
        val arms = mutableListOf<SketchArm>()
        val opp = (sk.size / 2).coerceIn(1, 3)
        if (!ring) arms += SketchArm(0.0, sk.size.coerceAtLeast(2), ArmKind.THROUGH)
        arms += SketchArm(bearing, outLanes, ArmKind.EXIT)
        val key = "$type|${lanes.joinToString(",") { (if (it.valid) "+" else "-") + it.indications.joinToString("/") }}|$bearing"
        return JunctionSketch(sk, arms, bearing, left, ring, ring && roundabout!!.clockwise, opp, key, hwExit && !ring)
    }

    private val HIGHWAY_TYPES = setOf(
        ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT,
        ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT,
    )
}

/**
 * When the picture is up: from 12 s of travel before the turn, never later than [MIN_M] and never earlier than [MAX_M] from it. Not while
 * you look at another step, nor off the route; a tap hides it for that turn.
 */
object JunctionGate {
    const val MIN_M = 200.0
    const val MAX_M = 300.0
    private const val SECONDS = 12.0

    fun showM(speedMps: Double?): Double = ((speedMps ?: 0.0) * SECONDS).coerceIn(MIN_M, MAX_M)

    fun visible(looking: Boolean, offRoute: Boolean, distanceM: Double, speedMps: Double?, dismissed: Boolean): Boolean =
        !looking && !offRoute && !dismissed && distanceM <= showM(speedMps)

    /** Where traffic keeps left (ISO 3166). */
    private val LEFT = setOf(
        "AG", "AI", "AU", "BB", "BD", "BM", "BN", "BS", "BT", "BW", "CC", "CK", "CX", "CY", "DM", "FJ", "FK", "GB", "GD", "GG", "GY",
        "HK", "ID", "IE", "IM", "IN", "JE", "JM", "JP", "KE", "KI", "KN", "KY", "LC", "LK", "LS", "MO", "MS", "MT", "MU", "MV", "MW",
        "MY", "MZ", "NA", "NF", "NP", "NR", "NU", "NZ", "PG", "PK", "PN", "SB", "SC", "SG", "SH", "SR", "SZ", "TC", "TH", "TK", "TL",
        "TO", "TT", "TV", "TZ", "UG", "VC", "VG", "VI", "WS", "ZA", "ZM", "ZW",
    )

    /** The side of a trip over [steps]: a roundabout on it says so by the way it turns, else the phone's [region]. */
    fun leftHand(steps: List<app.vela.core.model.Maneuver>, region: String?): Boolean =
        steps.firstNotNullOfOrNull { it.roundabout?.clockwise } ?: (region?.uppercase() in LEFT)
}
