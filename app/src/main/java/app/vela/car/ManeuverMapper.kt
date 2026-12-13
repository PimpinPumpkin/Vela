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

    /** The arrival's glyph, the flag the turn card showed for it, for the car's arrival card. */
    fun arrivalIcon(): androidx.car.app.model.CarIcon? = glyph(ManeuverType.ARRIVE)

    private const val GLYPH_PX = 128

    /** "may not be allowed", in the car's language; set when the car session starts. */
    @Volatile var bannedNote: String = ""

    /**
     * A map whose visible area is narrower than this, in dp, leads its turn card with the place
     * ([app.vela.core.nav.TurnCard.CueTexts.forMap]). Beside media in split screen the host draws the card one line high, the
     * distance and the cue side by side, and cuts the cue at the card's edge without picking a
     * shorter variant. In split screen the host keeps the surface full width and narrows the
     * visible area: on the Desktop Head Unit at 800 by 480 the surface stays 750 px and the visible
     * area is 394 px, at 1280 by 720 it is 414 px of a 1190 px surface; full width there, 754 to
     * 834 px. 600 sits between them.
     */
    const val NARROW_CUE_DP = 600

    /** True when a map whose visible area is [widthDp] wide leads its turn card with the place.
     *  False while the width is not known yet (0). */
    fun narrowCue(widthDp: Int): Boolean = widthDp in 1 until NARROW_CUE_DP

    /**
     * The [narrowCue] rule a step's card takes: decided when the step first shows, then changed
     * at most once while it stays. A host that sizes its card to the words and leaves the card out
     * of the visible area narrows the map for the long text and widens it for the short one, and
     * the card would swap texts at every update.
     */
    class NarrowLatch {
        private var key: Any? = null
        private var changed = false
        var narrow = false
            private set

        /** The rule for the step [key] (a route and step index) when the map asks for [want]. */
        fun of(key: Any?, want: Boolean): Boolean {
            if (key != this.key) {
                this.key = key
                changed = false
                narrow = want
            } else if (want != narrow && !changed) {
                changed = true
                narrow = want
            }
            return narrow
        }
    }

    /** A car [Step] for the current maneuver: the short on-screen cue (`NavStrings.cue`, issue
     *  #851) with its street words abbreviated as on the phone's pill (`RoadNameShort`, issue #837),
     *  and the road name being entered. The host gives the cue two lines on the turn card and one
     *  on the "then" strip. [narrow] (a map under [NARROW_CUE_DP]) leads with the place
     *  ([app.vela.core.nav.TurnCard.CueTexts.forMap]). With [variants] the cue also carries the shorter texts after the first,
     *  for a host that picks the longest that fits (car API 2). [lanes] false leaves the lane
     *  diagram off: the phone shows it only within its speed-scaled gate
     *  ([app.vela.core.nav.TurnCard.laneShowM]). */
    fun carStep(m: VelaManeuver, lanes: Boolean = true, variants: Boolean = true, narrow: Boolean = false): Step {
        val short = app.vela.core.util.RoadNameShort
        val texts = cueTexts(m).forMap(narrow)
        val cue = CarText.Builder(texts.first())
            .apply { if (variants) texts.drop(1).forEach { addVariant(it) } }
            .build()
        return Step.Builder(cue)
            .setManeuver(carManeuver(m))
            .apply { (m.road?.let(short::shorten) ?: app.vela.core.nav.signedRef(m.ref))?.takeIf { it.isNotBlank() }?.let { setRoad(it as CharSequence) } }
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

    /** A step's cue texts, longest first ([app.vela.core.nav.TurnCard.CueTexts]). */
    internal fun cueTexts(
        m: VelaManeuver,
        note: String = bannedNote,
        strings: app.vela.core.i18n.NavStrings = app.vela.core.i18n.NavStringsRegistry.current(),
    ): app.vela.core.nav.TurnCard.CueTexts = app.vela.core.nav.TurnCard.carCueTexts(m, note, strings)

    /** Meters as a car [Distance] in the user's unit system: feet (yards on a UK phone,
     *  `RegionRules.ukEnglish`) under 1,000 ft and meters under 1,000 m, to the nearest 10 under
     *  100 and the nearest 50 above, 0 allowed at the turn so the
     *  host can say "now"; then miles or kilometers to a tenth, sent as the `_P1` units, which
     *  always show the tenth. A host may draw a plain [Distance.UNIT_MILES] without its decimal,
     *  and a turn a quarter mile off read "0 mi" (issue #1091). */
    fun carDistance(meters: Double, imperial: Boolean): Distance {
        val m = meters.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        return if (imperial) {
            val feet = m * 3.28084
            val yards = m * 1.09361
            if (feet < 1000 && app.vela.core.nav.RegionRules.ukEnglish()) Distance.create(roundStep(yards, if (yards >= 100) 50.0 else 10.0), Distance.UNIT_YARDS)
            else if (feet < 1000) Distance.create(roundStep(feet, if (feet >= 100) 50.0 else 10.0), Distance.UNIT_FEET)
            else Distance.create(tenth(m / 1609.344), Distance.UNIT_MILES_P1)
        } else {
            if (m < 1000) Distance.create(roundStep(m, if (m >= 100) 50.0 else 10.0), Distance.UNIT_METERS)
            else Distance.create(tenth(m / 1000.0), Distance.UNIT_KILOMETERS_P1)
        }
    }

    // Round to the nearest step, but allow 0 (at the turn / arrival the host renders "Now"). The old
    // coerceAtLeast(step) floored every distance to 10 ft/10 m so it never showed 0.
    private fun roundStep(v: Double, step: Double): Double = (Math.round(v / step) * step).coerceAtLeast(0.0)

    private fun tenth(v: Double): Double = Math.round(v * 10) / 10.0

    /** The next-turn card for the [NavigationTemplate]: the next turn and the distance to it, as on
     *  the phone however far off it is, plus the following maneuver as the "then" step (Google's
     *  "then turn left" junction preview), [thenGapM] after the next turn (`CardSteps`: past a
     *  roundabout's own exit step). The road you are on is the car map's pill ([CarRoadName]).
     *  [narrow] leads both cues with the place, and [variants] gives each its shorter texts
     *  ([carStep]). The lanes and the "then" step show within [laneShow], the phone's speed-scaled
     *  gate ([app.vela.core.nav.TurnCard.laneShowM]). */
    fun routingInfo(
        next: VelaManeuver?, then: VelaManeuver?, distanceToNext: Double, imperial: Boolean, variants: Boolean = true,
        narrow: Boolean = false, thenGapM: Double = next?.distanceMeters ?: 0.0, laneShow: Double = app.vela.ui.nav.LANE_SHOW_M,
    ): RoutingInfo {
        val b = RoutingInfo.Builder()
        if (next == null) return b.setLoading(true).build()
        b.setCurrentStep(carStep(next, lanes = distanceToNext <= laneShow, variants = variants, narrow = narrow), carDistance(distanceToNext, imperial))
        if (then != null && thenShown(thenGapM, distanceToNext, laneShow)) runCatching { b.setNextStep(carStep(then, variants = variants, narrow = narrow)) }
        return b.build()
    }

    /**
     * The step the car's card shows and the meters to it, for what the phone's card leads with
     * ([lead], `CardSteps.lead`): the next step of [maneuvers] ([stepIndex]); away from a GPX track
     * the way to it, as a departure whose text is the session's ([trackText], "Go to the start of
     * the route") at the distance to the track, since the track's own turns count from the track;
     * with the next step waiting for the stop before it, the stop, as an arrival named for it at
     * the distance to it; none off the route, where the card says why.
     */
    fun shownStep(lead: app.vela.core.nav.CardSteps.Lead, stepIndex: Int, maneuvers: List<VelaManeuver>?, trackText: String): Pair<VelaManeuver, Double>? =
        when (lead) {
            is app.vela.core.nav.CardSteps.Lead.Off -> null
            is app.vela.core.nav.CardSteps.Lead.ToTrack -> {
                val at = maneuvers?.firstOrNull()?.location ?: app.vela.core.model.LatLng(0.0, 0.0)
                VelaManeuver(ManeuverType.DEPART, trackText, at, 0.0, 0.0) to lead.meters
            }
            is app.vela.core.nav.CardSteps.Lead.Stop -> {
                val at = maneuvers?.getOrNull(stepIndex)?.location ?: app.vela.core.model.LatLng(0.0, 0.0)
                VelaManeuver(ManeuverType.ARRIVE, lead.label, at, 0.0, 0.0) to lead.meters
            }
            is app.vela.core.nav.CardSteps.Lead.Step -> maneuvers?.getOrNull(stepIndex)?.let { it to lead.meters }
        }

    /** The car's "then" step for [lead] and the meters from what the card leads with to it
     *  (`CardSteps.then`): behind a stop the step waiting for it, else the step after the next. */
    fun thenStep(lead: app.vela.core.nav.CardSteps.Lead, stepIndex: Int, maneuvers: List<VelaManeuver>?): Pair<VelaManeuver, Double>? =
        maneuvers?.let { ms -> app.vela.core.nav.CardSteps.then(lead, ms, stepIndex)?.let { (i, gap) -> ms[i] to gap } }

    /** Up close, the turn after this one shows as "then" only when it follows within 500 m
     *  ([gapM]) and this turn is within [laneShow] (the speed-scaled gate), the phone's rule and
     *  Google's car card's: a turn miles after the next one is not a "then". */
    internal fun thenShown(gapM: Double, distanceToNext: Double, laneShow: Double = app.vela.ui.nav.LANE_SHOW_M): Boolean =
        app.vela.core.nav.TurnCard.carThenShown(gapM, distanceToNext, laneShow)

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
    /** [traffic] is the grade of the trip ahead (`NavSession.State.tripTraffic`, the phone's drive
     *  bar's too); it colors the time left as the bar does: green when traffic is light, yellow,
     *  then red. */
    fun destinationEstimate(remainingMeters: Double, remainingSeconds: Double, nowEpochMillis: Long, imperial: Boolean, tripText: String? = null, traffic: app.vela.core.model.TrafficGrade? = null): TravelEstimate {
        // Clamp remaining ≥ 0 so a momentary NavEngine overshoot can't show a past arrival time.
        val remaining = remainingSeconds.coerceAtLeast(0.0)
        val arrivalMs = nowEpochMillis + (remaining * 1000).toLong()
        val zone = java.util.TimeZone.getDefault()
        val arrival = androidx.car.app.model.DateTimeWithZone.create(arrivalMs, zone)
        return TravelEstimate.Builder(carDistance(remainingMeters, imperial), arrival)
            .setRemainingTimeSeconds(remaining.toLong())
            .apply { if (!tripText.isNullOrBlank()) setTripText(androidx.car.app.model.CarText.create(tripText)) }
            .apply { trafficColor(traffic)?.let { setRemainingTimeColor(it) } }
            .build()
    }

    /** The phone's colors for a traffic grade. */
    fun trafficColor(grade: app.vela.core.model.TrafficGrade?): CarColor? = when (grade) {
        null -> null
        app.vela.core.model.TrafficGrade.HEAVY -> CarColor.RED
        // The car API allows only its standard colors here; a custom amber throws.
        app.vela.core.model.TrafficGrade.MODERATE -> CarColor.YELLOW
        app.vela.core.model.TrafficGrade.LIGHT -> CarColor.GREEN
    }

}
