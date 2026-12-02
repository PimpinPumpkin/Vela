package app.vela.car

import androidx.car.app.model.CarColor
import androidx.car.app.model.CarText
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import app.vela.core.model.ManeuverType
import app.vela.core.model.Maneuver as VelaManeuver

/**
 * Maps Vela's routing model ([VelaManeuver]/[ManeuverType], meters, seconds) onto the
 * `androidx.car.app.navigation` types a [androidx.car.app.navigation.model.NavigationTemplate]
 * consumes. Pure + unit-testable — no Android Auto host needed.
 *
 * The one sharp edge the car API has: roundabout maneuvers built with an ENTER_AND_EXIT type
 * REQUIRE a roundabout exit number or `Maneuver.Builder.build()` throws. [carManeuver] always
 * supplies a concrete direction/side and a default exit number so no input ever throws.
 */
object ManeuverMapper {

    /** The car API needs a concrete CW/CCW roundabout type. The direction of travel comes from the
     *  MEASURED geometry when the router gave one (`RoundaboutGeometry.clockwise`, derived from the
     *  sign of the entry turn on OSRM routes, issue #259); with none, counter-clockwise, which is
     *  right-hand traffic (US, Israel, most of the world). A UK driver on a head unit used to get
     *  a counter-clockwise glyph for every roundabout (review 2026-09-12). */
    private const val ROUNDABOUT_CCW_DEFAULT = true

    fun carManeuver(m: VelaManeuver): Maneuver {
        val type = when (m.type) {
            ManeuverType.DEPART -> Maneuver.TYPE_DEPART
            ManeuverType.ARRIVE -> Maneuver.TYPE_DESTINATION
            ManeuverType.CONTINUE, ManeuverType.STRAIGHT, ManeuverType.UNKNOWN -> Maneuver.TYPE_STRAIGHT
            ManeuverType.TURN_LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
            ManeuverType.TURN_RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
            ManeuverType.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
            ManeuverType.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
            ManeuverType.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
            ManeuverType.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
            ManeuverType.UTURN -> Maneuver.TYPE_U_TURN_LEFT
            ManeuverType.MERGE -> Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
            ManeuverType.FORK_LEFT -> Maneuver.TYPE_FORK_LEFT
            ManeuverType.FORK_RIGHT -> Maneuver.TYPE_FORK_RIGHT
            ManeuverType.RAMP_LEFT -> Maneuver.TYPE_ON_RAMP_NORMAL_LEFT
            ManeuverType.RAMP_RIGHT -> Maneuver.TYPE_ON_RAMP_NORMAL_RIGHT
            ManeuverType.KEEP_LEFT -> Maneuver.TYPE_KEEP_LEFT
            ManeuverType.KEEP_RIGHT -> Maneuver.TYPE_KEEP_RIGHT
            ManeuverType.ROUNDABOUT, ManeuverType.EXIT_ROUNDABOUT -> {
                val ccw = m.roundabout?.let { !it.clockwise } ?: ROUNDABOUT_CCW_DEFAULT
                if (ccw) Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
                else Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW
            }
        }
        val b = Maneuver.Builder(type)
        if (type == Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW ||
            type == Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW
        ) {
            // The exit NUMBER the router phrased ("take the 2nd exit"), threaded on the maneuver by
            // all three routers; the builder throws without one, so 1 is the floor, not a guess
            // the card shows when the router actually said otherwise.
            b.setRoundaboutExitNumber(m.roundaboutExit?.takeIf { it > 0 } ?: 1)
        }
        glyph(m.type)?.let { b.setIcon(it) }
        return b.build()
    }

    /** The phone's glyph for a maneuver. Android Auto draws no turn card for a step whose maneuver
     *  has no icon, so every maneuver sent to the car gets one. */
    private fun glyph(type: ManeuverType): androidx.car.app.model.CarIcon? = runCatching {
        val bmp = app.vela.service.NavGlyphs.bitmap(type, GLYPH_PX, android.graphics.Color.TRANSPARENT)
        androidx.car.app.model.CarIcon.Builder(androidx.core.graphics.drawable.IconCompat.createWithBitmap(bmp)).build()
    }.getOrNull()

    private const val GLYPH_PX = 128

    /** "may not be allowed", in the car's language; set when the car session starts. */
    @Volatile var bannedNote: String = ""

    /** A car [Step] for the current maneuver: the short on-screen cue (`NavStrings.cue`, issue
     *  #851) with its street words abbreviated as on the phone's pill (`RoadNameShort`, issue #837),
     *  and the road name being entered. The host gives the cue two lines on the turn card and one
     *  on the "then" strip. [lanes] false leaves the lane diagram off: the phone shows it only
     *  within [app.vela.ui.nav.LANE_SHOW_M]. */
    fun carStep(m: VelaManeuver, carApiLevel: Int, lanes: Boolean = true, then: Boolean = false): Step {
        val short = app.vela.core.util.RoadNameShort
        val strings = app.vela.core.i18n.NavStringsRegistry.current()
        val said = short.inText(strings.cue(m.instruction), m.road)
        val full = said.ifBlank { m.road?.takeIf { it.isNotBlank() }?.let(short::shorten) ?: m.ref?.takeIf { it.isNotBlank() } ?: " " }
        // A turn OpenStreetMap bans that Google's route keeps (TurnBans) says so on the car too.
        fun cue(text: String): CharSequence = if (m.mayBeBanned && bannedNote.isNotBlank()) "$text ($bannedNote)" else text
        val compact = strings.compactCarExit(said, m.type)
        val builder = when {
            // Lead with the short action on the one-line strip even if the host ignores variants.
            compact != null && then -> Step.Builder(cue(compact))
            compact != null && carApiLevel >= 2 -> Step.Builder(CarText.Builder(cue(full)).addVariant(cue(compact)).build())
            else -> Step.Builder(cue(full))
        }
        return builder
            .setManeuver(carManeuver(m))
            .apply { (m.road?.let(short::shorten) ?: m.ref)?.takeIf { it.isNotBlank() }?.let { setRoad(it as CharSequence) } }
            // Lane guidance (Google's arrow diagram): both the Lane metadata and a rendered image,
            // unless the driver turned it off (CarLanes, issue #866).
            .apply {
                if (lanes && app.vela.ui.CarLanes.on.value) runCatching {
                    LaneImage.build(m.lanes, m.type)?.let { (lanes, image) ->
                        lanes.forEach { addLane(it) }
                        setLanesImage(image)
                    }
                }
            }
            .build()
    }

    /** Meters → a car [Distance], rounded Google-style, in the user's unit system. */
    fun carDistance(meters: Double, imperial: Boolean): Distance {
        return if (imperial) {
            val feet = meters * 3.28084
            if (feet < 1000) Distance.create(roundStep(feet, if (feet >= 100) 50.0 else 10.0), Distance.UNIT_FEET)
            else Distance.create(meters / 1609.344, Distance.UNIT_MILES)
        } else {
            if (meters < 1000) Distance.create(roundStep(meters, if (meters >= 100) 50.0 else 10.0), Distance.UNIT_METERS)
            else Distance.create(meters / 1000.0, Distance.UNIT_KILOMETERS)
        }
    }

    // Round to the nearest step, but allow 0 (at the turn / arrival the host renders "Now"). The old
    // coerceAtLeast(step) floored every distance to 10 ft/10 m so it never showed 0.
    private fun roundStep(v: Double, step: Double): Double = (Math.round(v / step) * step).coerceAtLeast(0.0)

    /** The next-turn card for the [NavigationTemplate]: the next turn and the distance to it, as on
     *  the phone however far off it is, plus the following maneuver as the "then" step (Google's
     *  "then turn left" junction preview). The road you are on is the car map's pill
     *  ([CarRoadName]). */
    fun routingInfo(next: VelaManeuver?, then: VelaManeuver?, distanceToNext: Double, imperial: Boolean, carApiLevel: Int): RoutingInfo {
        val b = RoutingInfo.Builder()
        if (next == null) return b.setLoading(true).build()
        b.setCurrentStep(carStep(next, carApiLevel, lanes = distanceToNext <= app.vela.ui.nav.LANE_SHOW_M), carDistance(distanceToNext, imperial))
        if (then != null && thenShown(next, distanceToNext)) runCatching { b.setNextStep(carStep(then, carApiLevel, then = true)) }
        return b.build()
    }

    /** Up close, the turn after this one shows as "then" only when it follows within 500 m and this
     *  turn is within [app.vela.ui.nav.LANE_SHOW_M], the phone's rule and Google's car card's: a
     *  turn miles after the next one is not a "then". */
    internal fun thenShown(next: VelaManeuver, distanceToNext: Double): Boolean =
        app.vela.ui.nav.isCompoundNext(next.distanceMeters) && distanceToNext <= app.vela.ui.nav.LANE_SHOW_M

    /** The turn card's color: Google's car card is #006D6F on the Desktop Head Unit, and the host
     *  draws an app's card color about 20% darker, so this is that teal lifted to land on it. The
     *  host may still override it for contrast. */
    val TURN_CARD: CarColor = CarColor.createCustom(0xFF008A8B.toInt(), 0xFF008A8B.toInt())

    /** A per-STEP [TravelEstimate] (distance + time to the NEXT maneuver) for Trip.addStep — the host's
     *  navigation data channel (cluster/rail). Time is a rough proportional estimate; the host mainly
     *  uses the distance. */
    fun stepEstimate(distanceToStepMeters: Double, secondsToStep: Double, nowEpochMillis: Long, imperial: Boolean): TravelEstimate {
        val secs = secondsToStep.coerceAtLeast(0.0)
        val arrivalMs = nowEpochMillis + (secs * 1000).toLong()
        val arrival = androidx.car.app.model.DateTimeWithZone.create(arrivalMs, java.util.TimeZone.getDefault())
        return TravelEstimate.Builder(carDistance(distanceToStepMeters, imperial), arrival)
            .setRemainingTimeSeconds(secs.toLong())
            .build()
    }

    /** Destination ETA estimate: remaining distance, remaining time, and arrival wall-clock. */
    /** [tripText] is a line the host shows with the estimate ("To Davis Food Co-op" while a stop
     *  is ahead); it needs car API level 5, so the caller passes it only there. */
    /** [trafficRatio] is the route's live time over its typical time; it colors the time left
     *  as the phone colors the route line: green when traffic is light, yellow, then red. */
    fun destinationEstimate(remainingMeters: Double, remainingSeconds: Double, nowEpochMillis: Long, imperial: Boolean, tripText: String? = null, trafficRatio: Double? = null): TravelEstimate {
        // Clamp remaining ≥ 0 so a momentary NavEngine overshoot can't show a past arrival time.
        val remaining = remainingSeconds.coerceAtLeast(0.0)
        val arrivalMs = nowEpochMillis + (remaining * 1000).toLong()
        val zone = java.util.TimeZone.getDefault()
        val arrival = androidx.car.app.model.DateTimeWithZone.create(arrivalMs, zone)
        return TravelEstimate.Builder(carDistance(remainingMeters, imperial), arrival)
            .setRemainingTimeSeconds(remaining.toLong())
            .apply { if (!tripText.isNullOrBlank()) setTripText(androidx.car.app.model.CarText.create(tripText)) }
            .apply { trafficColor(trafficRatio)?.let { setRemainingTimeColor(it) } }
            .build()
    }

    /** The phone's route-line thresholds: over 1.4x the typical time is heavy, over 1.15x moderate. */
    private fun trafficColor(ratio: Double?): CarColor? = when {
        ratio == null -> null
        ratio > 1.4 -> CarColor.RED
        // The car API allows only its standard colors here; a custom amber throws.
        ratio > 1.15 -> CarColor.YELLOW
        else -> CarColor.GREEN
    }

}
