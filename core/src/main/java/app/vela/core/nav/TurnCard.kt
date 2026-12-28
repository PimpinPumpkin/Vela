package app.vela.core.nav

import app.vela.core.i18n.NavStrings
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.Lane
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.util.RoadNameShort

/** A highway shield or exit tab on the turn card ([TurnCard.roadSigns]). */
data class CardSign(val isExit: Boolean, val label: String)

/**
 * What a turn card showed: a trip's `C` line ([app.vela.core.replay.TripLog.cardPayload]). [screen]
 * is [PHONE] or [CAR], [step] the shown step's index in the route block it belongs to, [band] the
 * distance to it as a band ([app.vela.core.replay.TripLog.band]), [flags] from [FLAGS]. [words] is
 * the card's text as shown ([TurnCard.words] on the phone, the first cue text on the car), [signs]
 * its badges in order (an exit tab as "Exit 4A"), [lanes] the lane picture ([TurnCard.lanePicture],
 * or `hint:` and Google's lane words), [then] the "Then" row ([TurnCard.thenRow]) and [cur] the
 * shield of the road being driven. Empty means not shown.
 */
data class CardFace(
    val screen: String,
    val step: Int,
    val type: ManeuverType,
    val band: String,
    val flags: List<String>,
    val words: String,
    val signs: List<String>,
    val lanes: String,
    val then: String,
    val cur: String,
) {
    companion object {
        const val PHONE = "phone"
        const val CAR = "car"

        /** The flags a card can carry: a swiped-ahead step, the "Rerouting" or "No signal" card,
         *  the banned-turn warning, the way to a GPX track, a car card that leads with the place, a
         *  car card with the lane diagram switched off, and the car's paused card. */
        val FLAGS = listOf("preview", "rerouting", "nosignal", "banned", "track", "narrow", "lanesoff", "paused")
    }
}

/**
 * The turn card's rules that decide what it shows: its badges, its lane picture, its "Then" row
 * and its words, for the phone's card (`ui/nav/NavOverlays.ManeuverBanner`), the car's
 * (`car/ManeuverMapper`) and the replay of a trip's card lines (DriveReplay), so all three use the
 * same code. Pure: no Compose, no car API.
 */
object TurnCard {

    /** Lanes and the "Then" row show within this distance of the turn (about half a mile), or the
     *  speed-scaled [laneShowM] at highway speed, on the phone and the car. */
    const val LANE_SHOW_M = 800.0

    /** A "Then" row only for a next turn this close after the shown one, as Google's compound turns. */
    const val COMPOUND_M = 500.0

    /** True when the next maneuver follows closely enough to show the compound "Then" row. */
    fun isCompoundNext(nextDistanceMeters: Double?): Boolean = nextDistanceMeters != null && nextDistanceMeters <= COMPOUND_M

    /** The car's approach gate for lanes and the "Then" row: [LANE_SHOW_M] at town speeds, 30 s of
     *  travel at highway speed. The phone's is [phoneLaneShowM]. */
    fun laneShowM(speedMps: Double?): Double = maxOf(LANE_SHOW_M, (speedMps ?: 0.0) * 30.0)

    /** The phone's lanes come this long before the turn, and never later than [PHONE_LANE_MIN_M] from it. */
    const val PHONE_LANE_S = 30.0
    const val PHONE_LANE_MIN_M = 450.0
    /** From this posted limit (55 mph) a slower car goes by the limit: in heavy traffic a freeway exit needs its lanes as early. */
    private const val FREEWAY_LIMIT_KMH = 88.0
    /** The phone's "Then" tab: a next step this close after the shown one, and in town the shown one this near. */
    const val PHONE_THEN_M = 300.0
    /** The arrival as the next step shows this far from the last turn, however long the way after it is. */
    const val PHONE_THEN_ARRIVE_M = 700.0

    fun phoneLaneShowM(speedMps: Double?, limitKmh: Double?): Double {
        val limit = limitKmh?.takeIf { it >= FREEWAY_LIMIT_KMH }?.div(3.6) ?: 0.0
        return maxOf(PHONE_LANE_MIN_M, maxOf(speedMps ?: 0.0, limit) * PHONE_LANE_S)
    }

    // ---- Badges ----

    // An exit number after the word for exit, in English and in Romanian ("ieșirea"), the two
    // languages whose turn card drops the sentence for the sign (TurnCardText). The number has a
    // digit, so "the 1st exit onto" and "the exit toward" make no tab.
    private val EXIT_RE = Regex("""\b(?:exit|ie[șş]irea)\s+((?=[\w-]*\d)\w[\w-]*)""", RegexOption.IGNORE_CASE)
    // I / US / SR / Hwy (space or dash), plus any 2-letter-DASH-number for state/provincial routes
    // (TX-35, ON-401, CA-99): the dash keeps it route-like so it doesn't grab random "to 5" text;
    // parseRouteRef's state set then filters an unknown 2-letter prefix back to a plain chip.
    // The bare two-letter state alternative ("NV 28", "NV-28") is case-sensitive inside the otherwise
    // case-insensitive pattern ((?-i:...)): a case-blind "[a-z]{2} \d+" would turn "on 5" and "to 96"
    // into shields.
    // An ordinal ("12th") is a street's number, never a route's. A compass pair and a number with a
    // street word after it ("SW 3 Rd") is a street; without one, NE 2 is Nebraska's route 2.
    // A capital letter written against the number is part of it ("US 31W", "I-35E"); a direction
    // follows a space. A business, alternate, bypass, spur, loop, truck or connector route keeps its
    // banner word ("I 80 Business"), and a frontage road is no route.
    /** Street words that make "SW 3 Rd" a street ([ROUTE_RE]). */
    private const val STREET_WORDS = "St|Street|Ave|Av|Avenue|Rd|Road|Blvd|Boulevard|Dr|Drive|Ln|Lane|Ct|Court|Pl|Place|Way|Ter|Terrace|Cir|Circle|Pkwy|Parkway|Trl|Trail|Sq|Square"
    private val ROUTE_RE = Regex(
        """\b(?:(?:I|US|CA|SR|US-?Hwy|Hwy)[-\s]?\d+|(?-i:(?:NW|NE|SW|SE)[-\s]\d+(?!\s+(?i:$STREET_WORDS)\b)|(?!(?:NW|NE|SW|SE)\b)[A-Z]{2}[-\s]\d+))""" +
            """(?!\d|(?:st|nd|rd|th)\b)(?-i:[A-Z](?![A-Za-z]))?(?!\s+Frontage\b)(?:\s+(?:Business|Bus|Alternate|Alt|Bypass|Byp|Spur|Loop|Truck|Connector|Conn)\b)?(?:\s[NSEW]\b)?""",
        RegexOption.IGNORE_CASE,
    )

    /** A historic marker straight after a route number ("US 40 Hist"). */
    private val HIST_AFTER = Regex("""\s+Hist(oric)?\b""", RegexOption.IGNORE_CASE)

    /** The direction letter at the end of a route label ("I 5 N", "I 80 BUS E"). A letter written
     *  against the number ("I-35E") is part of the number. */
    private val ROUTE_DIR = Regex("""(?<=[0-9A-Z])\s([NSEW])$""")

    private val WS_RUN = Regex("\\s+")
    private val KEY_SPACES = Regex("[\\s-]")
    private val KEY_LEAD = Regex("^([A-Z]*?)\\d")

    /** Pull route shields ("I-80 E") and the exit tab ("Exit 71") out of an instruction so they can
     *  be drawn as Google-style badges, at most three. [explicitRef] is the maneuver's own ref field
     *  (`Maneuver.shieldRef`): a highway can have a name in the text and a ref that never appears
     *  there ("Continue onto Yolo Causeway", ref "I 80"), so it still gets the shield. */
    fun roadSigns(text: String, explicitRef: String? = null): List<CardSign> {
        val seen = HashSet<String>()
        val bothWays = HashSet<String>()
        val out = ArrayList<CardSign>()
        EXIT_RE.find(text)?.let {
            val label = "Exit ${it.groupValues[1]}"
            if (seen.add(label.lowercase())) out.add(CardSign(isExit = true, label = label))
        }
        explicitRef?.trim()?.replace(WS_RUN, " ")?.uppercase()?.let { shortQualifiers(it) }?.takeIf { it.isNotBlank() && !isHistoricRef(it) && !isRouteId(it) }?.let {
            if (seen.add(routeKey(it))) out.add(CardSign(isExit = false, label = it))
        }
        ROUTE_RE.findAll(text).forEach { m ->
            // "US 40 Hist" is a historic route, not signed as US 40 today: no shield. A road's ID
            // ("CO 10000") is on no sign either.
            if (HIST_AFTER.matchesAt(text, m.range.last + 1) || isRouteId(m.value)) return@forEach
            val label = shortQualifiers(m.value.trim().replace(WS_RUN, " ").uppercase())
            val k = routeKey(label)
            // A bare "Hwy 71" in a name says no system: it is the route the card already shields with
            // that number ("SH 71", "US 50"), not a second one.
            val bareHwy = label.startsWith("HWY")
            val number = parseRouteRef(label).number
            if (bareHwy && number.isNotEmpty() && out.any { !it.isExit && parseRouteRef(it.label).number == number }) return@forEach
            if (seen.add(k)) out.add(CardSign(isExit = false, label = label))
            else {
                val i = out.indexOfFirst { !it.isExit && routeKey(it.label) == k }
                if (i >= 0 && k !in bothWays) {
                    val had = out[i].label
                    val dirHad = ROUTE_DIR.find(had)?.groupValues?.get(1)
                    val dirNew = ROUTE_DIR.find(label)?.groupValues?.get(1)
                    if (dirHad != null && dirNew != null && dirHad != dirNew) {
                        // "toward I 5 N, I 5 S": the ramp serves both ways, so the shield has none.
                        bothWays.add(k)
                        out[i] = CardSign(isExit = false, label = had.replace(ROUTE_DIR, "").trimEnd())
                    } else if (dirNew != null && dirHad == null) {
                        // The same route from the ref, without its direction: the text's "I 80 E" keeps the E.
                        out[i] = CardSign(isExit = false, label = label)
                    }
                }
            }
        }
        return out.take(3)
    }

    /** The step's own ref for its shields, or null for an exit whose ref is the road being driven
     *  ([currentRef]): an exit leaves that road, so its number is the road behind the exit, not the
     *  one ahead. A sign that names the road still gives its shield ("Take exit 52 to stay on I 80"). */
    fun aheadRef(type: ManeuverType?, ref: String?, currentRef: String?): String? {
        if (ref.isNullOrBlank() || currentRef.isNullOrBlank()) return ref
        if (type != ManeuverType.RAMP_LEFT && type != ManeuverType.RAMP_RIGHT) return ref
        return ref.takeUnless { routeKey(it.trim().uppercase()) == routeKey(currentRef.trim().uppercase()) }
    }

    /** One route however it is written: the maneuver's ref "I 5" and the sign text's "I-5 N" are one
     *  shield, and so are a state route's "SR 113", "CA 113" and the name's "Hwy 113" (the card
     *  shortens "State Highway 113" to "State Hwy 113"). The shield's kind and number, a trailing
     *  direction dropped; a label of no known kind keeps its letters and number. A letter written
     *  against the number is part of it ("I 35E" and "I 35W" are two routes), and so is a route's
     *  banner ("I 80 BUS" is not I 80). */
    fun routeKey(label: String): String {
        val ref = parseRouteRef(label)
        if (ref.number.isNotEmpty()) when (ref.type) {
            ShieldType.INTERSTATE -> return "I" + ref.number
            ShieldType.US_ROUTE -> return "US" + ref.number
            ShieldType.STATE -> return "S" + ref.number
            ShieldType.GENERIC -> Unit
        }
        val compact = label.uppercase().replace(KEY_SPACES, "")
        val lead = KEY_LEAD.find(compact)?.groupValues?.get(1) ?: return compact
        return lead + ref.number + (ref.qualifier?.let { "-$it" } ?: "")
    }

    /** The badges the card shows for a step of [type] whose own ref is [ref], with [currentRef] the
     *  road being driven ([aheadRef]): none while rerouting. */
    fun signs(text: String, ref: String?, type: ManeuverType?, currentRef: String?, rerouting: Boolean): List<CardSign> =
        if (rerouting) emptyList() else roadSigns(text, aheadRef(type, ref, currentRef))

    /** The shield of the road being driven, beside the distance: none while rerouting, on a
     *  swiped-ahead step ([previewing], whose card is about a turn down the road and not where the
     *  car is), for a historic route, for a road's ID ([isRouteId]), or for one the turn's own
     *  badges already show. */
    fun currentShield(currentRef: String?, rerouting: Boolean, signs: List<CardSign>, previewing: Boolean = false): String? =
        if (rerouting || previewing) null else currentRef?.trim()?.replace(WS_RUN, " ")?.uppercase()?.takeIf { c ->
            c.isNotBlank() && !isHistoricRef(c) && !isRouteId(c) && signs.none { routeKey(it.label) == routeKey(c) }
        }

    // ---- Lanes ----

    /** One lane's arrows ([kinds], each drawn once) and the ones lit for the turn being made. */
    class LaneArrows(val kinds: List<String>, val lit: Set<String>)

    /**
     * The arrows [lane] draws for [maneuver], on the phone and on the car. In a valid lane only the
     * arrow nearest the maneuver's direction lights, so a straight-or-right lane at a right turn lights
     * its right arrow and leaves the straight one dim; and only when that arrow is within a step of
     * the maneuver's direction (a slight or sharp one for a turn), so a lane the data marks valid with
     * no arrow that way lights nothing: a straight arrow never lights for a left turn. When the
     * maneuver's type does not say which side it goes (a merge, a roundabout, arriving), every arrow
     * of a valid lane lights. Lanes that are not valid light nothing.
     *
     * With [unmarkedTurn] (see the list form) a valid lane also draws the maneuver's own arrow, and
     * that one is lit.
     */
    fun laneArrows(lane: Lane, maneuver: ManeuverType, unmarkedTurn: Boolean = false): LaneArrows {
        val kinds = laneKinds(lane)
        val target = maneuverBucket(maneuver)
        if (unmarkedTurn && lane.valid && target != null) {
            val turn = turnKind(target)
            return LaneArrows((kinds + turn).distinct(), setOf(turn))
        }
        val lit = when {
            !lane.valid -> emptySet()
            target == null -> kinds.toSet()
            else -> setOfNotNull(
                kinds.minByOrNull { kotlin.math.abs(laneBucket(it) - target) }
                    ?.takeIf { kotlin.math.abs(laneBucket(it) - target) <= 1 },
            )
        }
        return LaneArrows(kinds, lit)
    }

    /**
     * The arrows of each of [lanes] for [maneuver]. When the maneuver turns and no lane has an arrow
     * within a step of its direction, the data never marked the lane the turn is made from (an
     * unmarked lane, or a straight-only marking on a lane that also turns): each valid lane then
     * draws the turn's arrow too, lit, so the diagram shows the lane the voice names ("use the right
     * lane"). Otherwise each lane as [laneArrows] draws it.
     */
    fun laneArrows(lanes: List<Lane>, maneuver: ManeuverType): List<LaneArrows> {
        val target = maneuverBucket(maneuver)
        val unmarked = target != null && target != 0 && lanes.any { it.valid } &&
            lanes.none { l -> laneKinds(l).any { kotlin.math.abs(laneBucket(it) - target) <= 1 } }
        return lanes.map { laneArrows(it, maneuver, unmarked) }
    }

    /** The glyph an indication draws: anything unknown is straight. */
    fun laneKind(indication: String): String = when (indication) {
        "slight right", "slight left", "right", "left", "sharp right", "sharp left", "uturn" -> indication
        else -> "straight"
    }

    /**
     * The lane picture as a card line writes it: lanes left to right, split by `|`, each lane's
     * arrows by `+`, an arrow as its code ([KIND_CODES]: `s` straight, `l` left, `sr` slight right,
     * `hl` sharp left, `u` U-turn), upper case when lit. "L|L|s|s+r" is two lit left lanes, a
     * straight lane and a straight-or-right lane. Empty for no lanes. Every lane is in it, as the
     * phone's diagram and the car's lane image draw every lane, and the arrows are lit over all of
     * them ([laneArrows]).
     */
    fun lanePicture(lanes: List<Lane>, maneuver: ManeuverType): String {
        if (lanes.isEmpty()) return ""
        val sets = laneArrows(lanes, maneuver)
        val sb = StringBuilder()
        sets.forEachIndexed { i, a ->
            if (i > 0) sb.append('|')
            a.kinds.forEachIndexed { k, kind ->
                if (k > 0) sb.append('+')
                val code = KIND_CODES[kind] ?: "s"
                sb.append(if (kind in a.lit) code.uppercase() else code)
            }
        }
        return sb.toString()
    }

    /** Each arrow glyph's code in [lanePicture]. */
    val KIND_CODES = mapOf(
        "straight" to "s", "left" to "l", "right" to "r", "slight left" to "sl", "slight right" to "sr",
        "sharp left" to "hl", "sharp right" to "hr", "uturn" to "u",
    )

    private fun laneKinds(lane: Lane): List<String> =
        lane.indications.map { laneKind(laneIndication(it)) }.ifEmpty { listOf("straight") }.distinct()

    /** A lane indication as the diagram draws it: "none" is straight and a merge is a slight turn. */
    private fun laneIndication(raw: String): String = when (val k = raw.trim().lowercase().replace('_', ' ')) {
        "", "none", "through" -> "straight"
        "merge to left" -> "slight left"
        "merge to right" -> "slight right"
        "reverse" -> "uturn"
        else -> k
    }

    /** The glyph for a maneuver's direction ([maneuverBucket]). */
    private fun turnKind(bucket: Int): String = when {
        bucket <= -4 -> "uturn"
        bucket == -3 -> "sharp left"
        bucket == -2 -> "left"
        bucket == -1 -> "slight left"
        bucket == 1 -> "slight right"
        bucket == 2 -> "right"
        bucket >= 3 -> "sharp right"
        else -> "straight"
    }

    /** Coarse signed direction level for a lane indication (straight 0, right +, left -); used to
     *  match a lane's allowed directions against the maneuver being taken. A U-turn is a hard LEFT
     *  (-4), so it matches a "uturn" indication and, absent one, the left-most arrow. */
    private fun laneBucket(indication: String): Int = when (indication.trim().lowercase().replace('_', ' ')) {
        "uturn" -> -4
        "sharp left" -> -3
        "left" -> -2
        "slight left", "merge to left" -> -1
        "slight right", "merge to right" -> 1
        "right" -> 2
        "sharp right" -> 3
        else -> 0 // straight / none / ""
    }

    /** The maneuver's signed direction, or null when the type doesn't pin a side (a valid lane then
     *  lights all its arrows rather than guessing wrong). */
    private fun maneuverBucket(type: ManeuverType): Int? = when (type) {
        ManeuverType.UTURN -> -4
        ManeuverType.SHARP_LEFT -> -3
        ManeuverType.TURN_LEFT -> -2
        ManeuverType.SLIGHT_LEFT, ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.RAMP_LEFT -> -1
        ManeuverType.SLIGHT_RIGHT, ManeuverType.FORK_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.RAMP_RIGHT -> 1
        ManeuverType.TURN_RIGHT -> 2
        ManeuverType.SHARP_RIGHT -> 3
        ManeuverType.STRAIGHT, ManeuverType.CONTINUE, ManeuverType.DEPART -> 0
        // MERGE / ROUNDABOUT / EXIT_ROUNDABOUT / ARRIVE / UNKNOWN: side not encoded in the type.
        else -> null
    }

    // ---- What the phone's card shows ----

    /** Off the route the old route's next step and lanes are stale: neither shows while it asks
     *  for a new one, nor with no signal to ask with. A swiped-ahead step still shows them. */
    fun offLine(offRoute: Boolean, noSignal: Boolean, previewing: Boolean): Boolean = (offRoute || noSignal) && !previewing

    /** The lane strip shows approaching the turn ([laneShow] meters out), always for a swiped-ahead
     *  step, never off the route, and only with lanes or Google's lane words. */
    fun lanesShown(distanceM: Double, laneShow: Double, previewing: Boolean, offLine: Boolean, lanes: List<Lane>, laneHint: String?): Boolean =
        (previewing || distanceM <= laneShow) && !offLine && (lanes.isNotEmpty() || laneHint != null)

    /**
     * The phone's "Then" tab for a card of [type]: a next step to do something at within [PHONE_THEN_M]
     * of this one, once this one is near; the arrival from [PHONE_THEN_ARRIVE_M]; and after a merge the
     * exit that follows it, however far. Not beside the lane strip ([lanesOn]), which says more, nor on a
     * swiped-ahead step (Google's has none) nor off the route.
     */
    fun thenShown(
        type: ManeuverType, nextText: String?, nextType: ManeuverType?, nextDistanceM: Double?, distanceM: Double, laneShow: Double,
        lanesOn: Boolean, previewing: Boolean, offLine: Boolean,
    ): Boolean {
        if (nextText == null || nextType == null || lanesOn || previewing || offLine) return false
        if (nextType == ManeuverType.ARRIVE && distanceM <= PHONE_THEN_ARRIVE_M) return true
        if (type == ManeuverType.MERGE && (nextType == ManeuverType.RAMP_LEFT || nextType == ManeuverType.RAMP_RIGHT)) return true
        val near = if (laneShow <= PHONE_LANE_MIN_M) PHONE_THEN_M else laneShow
        return nextType != ManeuverType.STRAIGHT && nextType != ManeuverType.CONTINUE && nextDistanceM != null && nextDistanceM <= PHONE_THEN_M && distanceM <= near
    }

    /** The "Then" row's text: the next step's short form ("Exit 72B toward CA 113 N"). */
    fun thenRow(nextText: String, strings: NavStrings = NavStringsRegistry.current()): String = strings.cue(nextText)

    /** The glance layout's lines ([TurnCardText]), or null for the sentence layout: while
     *  rerouting, at the start and the arrival, and for a step the language cannot take apart. */
    fun textParts(full: String, road: String?, type: ManeuverType, rerouting: Boolean, signs: List<CardSign>, strings: NavStrings = NavStringsRegistry.current()): TurnCardText? =
        if (rerouting || type == ManeuverType.ARRIVE || type == ManeuverType.DEPART) null
        else TurnCardText.of(full, road, strings.signDestination(full), signs.map { it.label })

    private fun isRoundabout(type: ManeuverType) = type == ManeuverType.ROUNDABOUT || type == ManeuverType.EXIT_ROUNDABOUT

    /** The card's words in reading order, split by " | ": in the glance layout the sign's streets,
     *  a roundabout's exit phrase, the large line and the line under it; in the sentence layout the
     *  sentence (the sign's first destination) and the sign's other towns. Empty while rerouting.
     *  The arrival's place name and address are not part of it. */
    fun words(full: String, parts: TurnCardText?, type: ManeuverType, rerouting: Boolean, strings: NavStrings = NavStringsRegistry.current()): String {
        if (rerouting) return ""
        val pieces = if (parts != null) {
            listOf(parts.signRoads, if (isRoundabout(type)) parts.lead else "", parts.main, parts.sub)
        } else {
            val headline = strings.spokenSign(full)
            val rest = if (headline.length < full.length) full.substring(headline.length).trim(':', ' ') else ""
            listOf(headline, rest)
        }
        return pieces.filter { it.isNotBlank() }.joinToString(" | ")
    }

    /**
     * The phone's turn card as a [CardFace], from what `MapScreen`'s card is handed: [text] is the
     * instruction as the card gets it (shortened, romanized), [road] the road entered in the same
     * form, [ref] the step's `shieldRef`, [laneShow] the speed-scaled gate ([phoneLaneShowM]).
     */
    fun phoneFace(
        step: Int, type: ManeuverType, text: String, road: String?, ref: String?, lanes: List<Lane>, laneHint: String?,
        nextText: String?, nextType: ManeuverType?, nextDistanceM: Double?, currentRef: String?,
        distanceM: Double, laneShow: Double, previewing: Boolean, offRoute: Boolean, noSignal: Boolean,
        track: Boolean, banned: Boolean, band: String, strings: NavStrings = NavStringsRegistry.current(),
    ): CardFace {
        val rerouting = (offRoute || noSignal) && !previewing
        val off = offLine(offRoute, noSignal, previewing)
        val signs = signs(text, ref, type, currentRef, rerouting)
        val parts = textParts(text, road, type, rerouting, signs, strings)
        val lanesOn = lanesShown(distanceM, laneShow, previewing, off, lanes, laneHint)
        val thenOn = thenShown(type, nextText, nextType, nextDistanceM, distanceM, laneShow, lanesOn, previewing, off)
        return CardFace(
            CardFace.PHONE, step, type, band,
            flags = buildList {
                if (previewing) add("preview")
                if (offRoute && !previewing && !noSignal) add("rerouting")
                if (noSignal && !previewing) add("nosignal")
                if (banned && !rerouting) add("banned")
                if (track) add("track")
            },
            words = words(text, parts, type, rerouting, strings),
            signs = signs.map { it.label },
            lanes = if (!lanesOn) "" else if (lanes.isNotEmpty()) lanePicture(lanes, type) else "hint:" + laneHint.orEmpty(),
            then = if (thenOn) "${nextType!!.name} ${thenRow(nextText!!, strings)}" else "",
            cur = currentShield(currentRef, rerouting, signs, previewing).orEmpty(),
        )
    }

    // ---- What the car's card shows ----

    /** A step's car cue texts, longest first, and [place], the index of the first one that leads
     *  with where the turn goes, or -1 when none does ([carCueTexts]). */
    class CueTexts(val texts: List<String>, val place: Int) {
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
    fun carCueTexts(m: Maneuver, note: String, strings: NavStrings = NavStringsRegistry.current()): CueTexts {
        val said = RoadNameShort.inText(strings.cue(m.instruction), m.road)
            .ifBlank { m.road?.takeIf { it.isNotBlank() }?.let(RoadNameShort::shorten) ?: signedRef(m.ref)?.takeIf { it.isNotBlank() } ?: " " }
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
            val parts = TurnCardText.split(t, r) ?: return false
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
            roadLed(m.road?.let(RoadNameShort::shorten)) -> Unit
            sign != null -> {
                val head = t.substring(0, t.length - sign.length)
                val dests = sign.split(", ").map { it.trim() }.filter { it.isNotEmpty() }
                for (k in dests.size - 1 downTo 1) shorter += head + dests.take(k).joinToString(", ") to false
                for (k in dests.size downTo 1) shorter += dests.take(k).joinToString(" / ") to true
            }
            else -> roadLed(signedRef(m.ref))
        }
        val texts = arrayListOf(said)
        var place = if (cueLeads) 0 else -1
        for ((s, leads) in shorter) if (s.isNotBlank() && s.length < texts.last().length) {
            texts += s
            if (leads && place < 0) place = texts.lastIndex
        }
        return CueTexts(texts.map(noted), place)
    }

    /** Up close, the turn after this one shows as "then" on the car only when it follows within
     *  [COMPOUND_M] ([gapM], `CardSteps.gapM`: past a roundabout's own exit step) and this turn is
     *  within [laneShow] (the speed-scaled [laneShowM]), the phone's rule and Google's car card's. */
    fun carThenShown(gapM: Double, distanceToNext: Double, laneShow: Double = LANE_SHOW_M): Boolean =
        isCompoundNext(gapM) && distanceToNext <= laneShow

    /**
     * The car's turn card as a [CardFace]: the step [m] at [step], the cue text the host is handed
     * first (the banned-turn note left out, the flag says it), the lanes within [laneShow] (the
     * speed-scaled [laneShowM]) unless the driver turned the car's lanes off ([lanesOn]), and [then]
     * as the "Then" step when [carThenShown]. [paused] is the car's paused message in place of the card.
     */
    fun carFace(
        step: Int, m: Maneuver, then: Maneuver?, distanceM: Double, narrow: Boolean, lanesOn: Boolean, paused: Boolean,
        band: String, strings: NavStrings = NavStringsRegistry.current(), thenGapM: Double = m.distanceMeters,
        laneShow: Double = LANE_SHOW_M,
    ): CardFace {
        if (paused) return CardFace(CardFace.CAR, step, m.type, band, listOf("paused"), "", emptyList(), "", "", "")
        val lanes = lanesOn && distanceM <= laneShow && m.lanes.isNotEmpty()
        val thenOn = then != null && carThenShown(thenGapM, distanceM, laneShow)
        return CardFace(
            CardFace.CAR, step, m.type, band,
            flags = buildList {
                if (m.mayBeBanned) add("banned")
                if (narrow) add("narrow")
                if (!lanesOn) add("lanesoff")
            },
            words = carCueTexts(m, "", strings).forMap(narrow).first(),
            signs = emptyList(),
            lanes = if (lanes) lanePicture(m.lanes, m.type) else "",
            then = if (thenOn) "${then!!.type.name} ${carCueTexts(then, "", strings).forMap(narrow).first()}" else "",
            cur = "",
        )
    }
}
