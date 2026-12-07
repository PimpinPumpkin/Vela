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

    /**
     * A map whose visible area is narrower than this, in dp, leads its turn card with the place
     * ([CueTexts.forMap]). Beside media in split screen the host draws the card one line high, the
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

    /** A car [Step] for the current maneuver: the short on-screen cue (`NavStrings.cue`, issue
     *  #851) with its street words abbreviated as on the phone's pill (`RoadNameShort`, issue #837),
     *  and the road name being entered. The host gives the cue two lines on the turn card and one
     *  on the "then" strip. [narrow] (a map under [NARROW_CUE_DP]) leads with the place
     *  ([CueTexts.forMap]). With [variants] the cue also carries the shorter texts after the first,
     *  for a host that picks the longest that fits (car API 2). [lanes] false leaves the lane
     *  diagram off: the phone shows it only within [app.vela.ui.nav.LANE_SHOW_M]. */
    fun carStep(m: VelaManeuver, lanes: Boolean = true, variants: Boolean = true, narrow: Boolean = false): Step {
        val short = app.vela.core.util.RoadNameShort
        val texts = cueTexts(m).forMap(narrow)
        val cue = CarText.Builder(texts.first())
            .apply { if (variants) texts.drop(1).forEach { addVariant(it) } }
            .build()
        return Step.Builder(cue)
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

    /** A step's cue texts, longest first, and [place], the index of the first one that leads with
     *  where the turn goes (the road, the sign's destinations, the parking lot), or -1 when none
     *  does. */
    internal class CueTexts(val texts: List<String>, val place: Int) {
        /** The texts to send, the first one shown: from [place] on for a narrow map, else all. */
        fun forMap(narrow: Boolean): List<String> = if (narrow && place > 0) texts.drop(place) else texts
    }

    /**
     * The car cue's texts, longest first (issue #1090). The arrow already shows the turn, so a
     * narrow card shows where it goes in place of a sentence cut off before it.
     *
     * The first is the short cue. A cue that names the road entered then gives the text from the
     * road on and the road alone: "Turn right onto Elm St" gives "Elm St". A cue with a sign and no
     * road name ("Exit 72B toward CA 113 N, Woodland") gives the cue with fewer destinations, then
     * the destinations alone joined as the phone's card joins them ("CA 113 N / Woodland", "CA 113
     * N"). Failing both, the route number entered leads ("CA 1 N"). A turn into the destination's
     * parking lot gives the language's short form ("Parking lot", `NavStrings.intoLotShort`).
     * Depart and arrival keep the sentence, as the phone's card does, and so does a roundabout,
     * whose exit count is in its words and not in the car's arrow. Each text is shorter than the
     * one before, and a banned turn's [note] follows every one.
     */
    internal fun cueTexts(
        m: VelaManeuver,
        note: String = bannedNote,
        strings: app.vela.core.i18n.NavStrings = app.vela.core.i18n.NavStringsRegistry.current(),
    ): CueTexts {
        val short = app.vela.core.util.RoadNameShort
        val said = short.inText(strings.cue(m.instruction), m.road)
            .ifBlank { m.road?.takeIf { it.isNotBlank() }?.let(short::shorten) ?: m.ref?.takeIf { it.isNotBlank() } ?: " " }
        // A turn OpenStreetMap bans that Google's route keeps (TurnBans) says so on the car too.
        val noted = { s: String -> if (m.mayBeBanned && note.isNotBlank()) "$s ($note)" else s }
        val keepsSentence = m.type == ManeuverType.DEPART || m.type == ManeuverType.ARRIVE ||
            m.type == ManeuverType.ROUNDABOUT || m.type == ManeuverType.EXIT_ROUNDABOUT
        if (keepsSentence) return CueTexts(listOf(noted(said)), -1)
        val t = said.trim()
        // Shorter texts, each with whether it leads with the place.
        val shorter = ArrayList<Pair<String, Boolean>>()
        var cueLeads = false
        fun roadLed(road: String?): Boolean {
            val r = road?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val parts = app.vela.core.nav.TurnCardText.split(t, r) ?: return false
            cueLeads = parts.lead.isEmpty()
            // split() found the road's first whole-word place, and its lead ends before it.
            shorter += t.substring(t.indexOf(parts.main, parts.lead.length)) to true
            shorter += parts.main to true
            return true
        }
        // The parking lot; the road's name; a sign, which keeps an exit's number longest; then
        // the route number.
        val lot = strings.intoLotShort()?.takeIf { m.instruction == strings.intoLot(true) || m.instruction == strings.intoLot(false) }
        val sign = strings.signDestination(t)?.takeIf { t.endsWith(it) }
        when {
            lot != null -> shorter += lot to true
            roadLed(m.road?.let(short::shorten)) -> Unit
            sign != null -> {
                val head = t.substring(0, t.length - sign.length)
                val dests = sign.split(", ").map { it.trim() }.filter { it.isNotEmpty() }
                for (k in dests.size - 1 downTo 1) shorter += head + dests.take(k).joinToString(", ") to false
                for (k in dests.size downTo 1) shorter += dests.take(k).joinToString(" / ") to true
            }
            else -> roadLed(m.ref)
        }
        val texts = arrayListOf(said)
        var place = if (cueLeads) 0 else -1
        for ((s, leads) in shorter) if (s.isNotBlank() && s.length < texts.last().length) {
            texts += s
            if (leads && place < 0) place = texts.lastIndex
        }
        return CueTexts(texts.map(noted), place)
    }

    /** Meters as a car [Distance] in the user's unit system: feet under 1,000 ft and meters under
     *  1,000 m, to the nearest 10 under 100 and the nearest 50 above, 0 allowed at the turn so the
     *  host can say "now"; then miles or kilometers to a tenth, sent as the `_P1` units, which
     *  always show the tenth. A host may draw a plain [Distance.UNIT_MILES] without its decimal,
     *  and a turn a quarter mile off read "0 mi" (issue #1091). */
    fun carDistance(meters: Double, imperial: Boolean): Distance {
        val m = meters.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        return if (imperial) {
            val feet = m * 3.28084
            if (feet < 1000) Distance.create(roundStep(feet, if (feet >= 100) 50.0 else 10.0), Distance.UNIT_FEET)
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
     *  "then turn left" junction preview). The road you are on is the car map's pill
     *  ([CarRoadName]). [narrow] leads both cues with the place, and [variants] gives each its
     *  shorter texts ([carStep]). */
    fun routingInfo(next: VelaManeuver?, then: VelaManeuver?, distanceToNext: Double, imperial: Boolean, variants: Boolean = true, narrow: Boolean = false): RoutingInfo {
        val b = RoutingInfo.Builder()
        if (next == null) return b.setLoading(true).build()
        b.setCurrentStep(carStep(next, lanes = distanceToNext <= app.vela.ui.nav.LANE_SHOW_M, variants = variants, narrow = narrow), carDistance(distanceToNext, imperial))
        if (then != null && thenShown(next, distanceToNext)) runCatching { b.setNextStep(carStep(then, variants = variants, narrow = narrow)) }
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
