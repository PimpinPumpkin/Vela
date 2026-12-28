package app.vela.core.i18n

import app.vela.core.model.LaneSide
import app.vela.core.voice.SpeechText
import java.util.Locale
import kotlin.math.roundToInt

/**
 * All Vela-GENERATED spoken/banner nav text for ONE language. Vela builds turn instructions itself
 * (from OSRM step geometry) rather than scraping them, so localizing navigation = translating this
 * small, bounded set of templates — NOT machine-translating prose. The road/dest NAME passed in is
 * DATA (already in the local language) and is never translated; each method decides the word ORDER
 * around it (which differs by language — "Turn left onto X" vs "Tournez à gauche sur X"), which is why
 * this is per-language templates, not per-word substitution.
 *
 * Resolved by [NavStringsRegistry] (set explicitly from the app locale, never `Locale.getDefault()`,
 * because these run off the main thread — the nav loop + the TTS worker). Part of the app localization
 * effort (see the `project_vela_i18n` memory note).
 */
interface NavStrings {
    val locale: Locale

    /** How many characters of a line in this language the voice says a second, for the engine's
     *  "is the line over before the turn" tests (`NavEngine.speechSeconds`): 13 for a language
     *  written in an alphabet. Chinese and Japanese say a syllable a character ([cjkSpeechCps]). */
    val speechCps: Double get() = SPEECH_CPS

    /**
     * The full instruction for an OSRM maneuver — mirrors `RouteGeometry.osrmPhrase`. [type] is the
     * OSRM maneuver type ("turn", "off ramp", "roundabout", …, language-independent); [mod] is the OSRM
     * modifier token ("left", "slight right", "straight", …, language-independent — each language maps
     * it); [road] is the road being entered; [dest] a ramp's sign destination; [exitNo] a ramp exit
     * number; [rbExit] a roundabout exit count.
     */
    fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String

    /** The words that put an exit on its side, after "Take the exit" or "Take exit 5": EN "on the
     *  left". Empty in a language that says it elsewhere in the line ([exitSide]). */
    fun exitSideWords(left: Boolean): String = ""

    /** [instruction], an exit as [phrase] words it, with the side it leaves on: "Take exit 5 on the
     *  left toward Newport". Anything else, or an exit that already says it, comes back as it is. */
    fun exitSide(instruction: String, left: Boolean): String {
        val words = exitSideWords(left).ifEmpty { return instruction }
        // The language's own words round an exit's number, else its words for an exit without one.
        val (before, after) = phrase("off ramp", null, null, null, "#", null).split('#', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val number = if (instruction.startsWith(before)) instruction.substring(before.length).substringBefore(' ') else ""
        val head = listOfNotNull(
            (before + number + after).takeIf { number.any(Char::isDigit) }, phrase("off ramp", null, null, null, null, null),
        ).firstOrNull { instruction == it || instruction.startsWith("$it ") } ?: return instruction
        val rest = instruction.substring(head.length)
        return if (rest.startsWith(" $words")) instruction else "$head $words$rest"
    }

    /** A ferry leg on a walk or a ride: EN "Take the ferry". Every language overrides it. */
    fun ferry(): String

    /** A GPX track ride (TrackRide, nav.TrackGuide), every language overrides each. The turn card
     *  and the voice before the rider has reached the line: EN "Go to the start of the route". */
    fun toTrackStart(): String
    /** The turn card after the rider has left the line: EN "Return to the route". */
    fun backToTrack(): String
    /** Said on reaching the line: EN "Route started." (on a drive begun on it, the first
     *  instruction follows). */
    fun trackStarted(): String
    /** Said on leaving the line: EN "Left the route." */
    fun trackLeft(): String
    /** Said on getting back on it: EN "Following the route." */
    fun trackFollowing(): String

    /** Landmark lead-in EN "Go past this light", prepended to a turn ("Go past this light, then turn left onto
     *  5th Ave"). Default "" = feature omitted for that language. Spoken for one light only
     *  (`NavEngine.lightCue`); [count] is kept for the languages that word it by number. */
    fun passLights(count: Int): String = ""

    /** The lights lead-in joined to the turn: "Pass the traffic light, then turn left". A language
     *  with a [passLights] phrase joins it in its own words. */
    fun lightThen(lead: String, instruction: String): String = "$lead, then " + instruction.replaceFirstChar { it.lowercaseChar() }

    /** A turn at a traffic light of its own: EN "At the light, turn left onto 5th Ave". Null = the
     *  language has no such phrase and the turn is said alone. */
    fun atLight(instruction: String): String? = null

    /** A turn at a stop sign the car stops at: EN "At the stop sign, turn right onto 5th Ave".
     *  Null = the language has no such phrase. */
    fun atStop(instruction: String): String? = null

    /** The same turn said further out, when no other stop sign comes first, in place of the
     *  distance: EN "At the next stop sign, turn right onto 5th Ave". Null = no such phrase. */
    fun atNextStop(instruction: String): String? = null

    /** A far line's cue for a turn at the next light, Google's: EN "At the next light, turn left
     *  onto ...". Null (the default) says the distance instead. */
    fun atNextLight(instruction: String): String? = null

    /** A turn at its own light with one light before it, on its far line: EN "Go past this light.
     *  Then, at the next one, turn left onto 5th Ave", as Google says it. Null = the language says
     *  the distance there. */
    fun pastThenNextLight(instruction: String): String? = null

    /** The SPOKEN form of a sign instruction: the secondary sign destinations after a colon are
     *  dropped ("Take the ramp toward I 5 North: Vancouver British Columbia" -> "... toward I 5
     *  North"). The full sign stays on the banner; speaking it all took so long the next prompt
     *  interrupted mid-sentence (real-drive report 2026-07-16 - Google speaks only the primary
     *  destination too). Default = unchanged; English overrides (the colon convention is
     *  osrmPhrase's own formatting, so per-language overrides are safe as tables adopt it). */
    fun spokenSign(instruction: String): String = instruction

    /** A repeated prompt's SHORT form: the instruction with its sign-destination tail ("toward X")
     *  dropped. Spoken for a step's second/third announcement — the first one already named the
     *  destination, and re-reading the whole sign at every band read as spam off an exit (real-drive
     *  report 2026-07-17). Default = unchanged (a language keeps full repeats until it overrides
     *  with its own destination marker, same English-first pattern as [passLights]). */
    fun repeatShort(instruction: String): String = instruction

    /** [repeatShort] for a ramp, fork or keep, keeping the first route number on its sign: "Keep
     *  slight right toward US 50 East". The voice then names the road the banner shows. Default =
     *  [repeatShort]; a language overrides with its own sign marker. */
    fun repeatWithRoute(instruction: String): String = repeatShort(instruction)

    /** The primary sign destinations of [instruction] (before any ":"), each as written:
     *  "toward I 80 West, Davis: San Francisco" gives ["I 80 West", "Davis"]. Empty when the
     *  language does not mark the sign. */
    fun signParts(instruction: String): List<String> = emptyList()

    /** [instruction], a fork or keep (or a numbered exit's head) that keeps the car on [route], the
     *  road it is already on, said as staying on it: "Keep left to stay on I 80 West", "Take exit
     *  52 to stay on I 80". Null when the language has no such line. */
    fun stayOn(instruction: String, route: String): String? = null

    /** The sign destinations of a ramp, exit, fork or merge step: the text after the language's
     *  destination marker ("Take exit 4A toward I 5 S: Los Angeles, Sacramento" -> "I 5 S: Los
     *  Angeles, Sacramento"), or null when the instruction has none. The turn card shows this in place of
     *  the sentence (`TurnCardText`). Default = null (the card keeps the sentence until a language
     *  overrides with its own marker, same English-first pattern as [repeatShort]). */
    fun signDestination(instruction: String): String? = null

    /** The direction beside a route shield ("N" in "I 5 N"), as the turn card writes it next to
     *  the shield: Google's card spells it out ("NORTH"). Default = the letter, for a language
     *  that has not given its words. */
    fun shieldDirection(letter: String): String = letter

    /** The on-screen SHORT form for places with one or two lines (the car's turn card and "then"
     *  strip, the phone's Then tab): the arrow already says which side, so the words lead with the
     *  exit number and the sign ("Take exit 72B toward CA 113 North: Woodland" -> "Exit 72B toward
     *  CA 113 N"). Default = [spokenSign]; a language overrides with its own phrase heads. */
    fun cue(instruction: String): String = spokenSign(instruction)

    /** A distance phrased for SPEECH, honoring the imperial/metric preference — "500 feet" / "150 mètres". */
    fun spokenDistance(meters: Double, imperial: Boolean): String

    /** The pre-turn frame combining a distance phrase and the instruction — EN "In X, Y" / FR "Dans X, Y". */
    fun inThen(distancePhrase: String, instruction: String): String

    /** [inThen] for a line that opens with a place's name ("In 500 feet, Davis Food Co-op will be
     *  on your right"): the name is kept as written. Default = [inThen]. */
    fun inThenName(distancePhrase: String, line: String): String = inThen(distancePhrase, line)

    /** The at-arrival spoken callout — EN "You have arrived". */
    fun arrived(): String

    /** Which side the destination is on — EN "Your destination is on the left/right". Used as
     *  the ARRIVE step's banner text and appended to the spoken arrival when OSRM sent a side. */
    fun destinationSide(left: Boolean): String

    /** Spoken when navigation begins. EN is the first instruction alone, as Google's ("Head
     *  northeast on Covell Boulevard"); the other languages lead with their "starting navigation". */
    fun startNav(firstInstruction: String): String

    /** A departure that names no road, worded by its compass direction ([cardinal]: "north",
     *  "northeast", ...): EN "Head west", as Google's. Null in a language without that form, which
     *  keeps its own bare departure phrase. */
    fun headCardinal(cardinal: String): String? = null

    /** The opener of a drive whose first spoken step comes within `NavEngine.CONTINUE_MIN_M`:
     *  EN none, as Google's (its first words are that step's own line); the others [startNav]. */
    fun openerNearStep(firstInstruction: String): String? = startNav(firstInstruction)
    /** The opener of a drive started while already rolling along its route, on [road]
     *  (NavSession.rollingOpener). A language without its own says its "continue onto" phrase. */
    fun continueOn(road: String): String = phrase("continue", null, road, null, null, null)

    /** Google's line on a highway with nothing to do for a while: EN "Continue on I 80 East for 9
     *  miles". [length] is from [spokenLength]. Null (the default) leaves it out. */
    fun continueFor(road: String, length: String): String? = null

    /** [continueFor] with no road, for a road that takes another name before the next step: EN
     *  "Continue for 10 miles", as Google says it. Null (the default) leaves it out. */
    fun continueAhead(length: String): String? = null

    /** A stretch of road for [continueFor]: EN whole miles from 1.5 miles ("9 miles"), else
     *  [spokenDistance] ("three quarters of a mile"). Default = [spokenDistance]. */
    fun spokenLength(meters: Double, imperial: Boolean): String = spokenDistance(meters, imperial)

    /** Google's second sentence for a fork whose sign names places only: EN "Follow signs for
     *  Sacramento and South Lake Tahoe". Null (the default) keeps the places on the line. */
    fun followSigns(places: List<String>): String? = null

    /** Spoken as each intermediate stop is passed — EN "You've reached <label>" (blank → "your stop"). */
    fun reachedStop(label: String): String

    /** A stop coming up, framed by [inThen] ("In 500 feet, <this>"). EN "<stop> will be on your
     *  right" (or left), or "<stop> will be ahead" when [left] is null (the side is not known). A
     *  blank [label] is "your stop". Built like [destinationAhead] and [destinationSide]. */
    fun stopAhead(label: String, left: Boolean?): String

    /** [instruction] (the last maneuver before a stop) with the stop after it. EN "Turn left onto
     *  Covell Boulevard, then <stop> will be on your right" (or "will be ahead"). */
    fun thenStop(instruction: String, label: String, left: Boolean?): String

    /** The last turn before a stop when it turns into the parking lot the stop sits in. EN "Turn
     *  left into the parking lot, then <stop> is on your right". [turnLeft] is the turn's
     *  direction, [left] the stop's side (null = ahead). */
    fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String

    /** Two turns too close together to say one at a time: [instruction] with the turn after it.
     *  EN "Turn right onto Elm Street, then turn left onto Oak Avenue". Default = [instruction]
     *  alone: a language leaves this out until it has a line of its own that reads right. */
    fun thenNext(instruction: String, next: String): String = instruction

    /** A drive's "then", Google's: the turn after said as its own short sentence once [instruction]
     *  ends. EN "Turn right onto Elm Street. Then at the next light, you'll turn left". [next] comes
     *  without its street when it is a turn, since its own line names it. Default = [thenNext]. */
    fun thenAfter(instruction: String, next: String): String = thenNext(instruction, next)

    /** The last turn of a trip when it turns into the destination's parking lot, as the step's own
     *  text. EN "Turn left into the parking lot". The clause [intoLotThen] opens with. */
    fun intoLot(turnLeft: Boolean): String

    /** [intoLot] cut to the place, for a turn card with no room for the sentence (the car beside
     *  media in split screen): EN "Parking lot". Null keeps the sentence: a language gives it
     *  once someone who reads it has checked the word. */
    fun intoLotShort(): String? = null

    /** Spoken when auto-switching to a faster route — EN "Taking the faster route. <first instruction>". */
    fun fasterRoute(firstInstruction: String): String

    /** The "Test voice" sample — a short nav-style phrase to hear the selected voice. */
    fun voiceTest(): String

    /** "Rerouting" — spoken when the driver leaves the route and a new one is being fetched. */
    fun rerouting(): String = "Rerouting"

    /** The faster-route OFFER ("Faster route available, saving about N minutes"). */
    fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Faster route available, saving about a minute"
        else "Faster route available, saving about $minutes minutes"

    /** A reroute landed but couldn't route through the remaining stops. */
    fun stopsNotIncluded(): String = "Couldn't include your stops in this route. I'll keep trying."
    /** The drive was on a saved route and has left it: it goes on by the fastest way. */
    fun leftYourRoute(): String = "You left your route. Taking the fastest way."

    /** Approach cue for the FINAL destination, framed by [inThen] ("In 400 meters, <this>"). */
    fun destinationAhead(): String = "Your destination will be ahead"

    /** The same cue when the destination's side is known: EN "Your destination will be on the
     *  right". A null [left] is [destinationAhead]. The arrival then says [destinationSide], so
     *  the two agree. */
    fun destinationWillBe(left: Boolean?): String

    /** A spoken lane recommendation — EN "Use the right 2 lanes" / "Use the left lane". */
    fun useLanes(side: LaneSide, count: Int): String

    /** Lane guidance spoken as a PREFACE to the maneuver (Google-style: "Use the right 2 lanes to take
     *  exit 172 toward Sacramento"), rather than appended after it. Default is a safe two-sentence,
     *  lanes-first form that works in every language; [EnNavStrings] overrides it with the smooth
     *  "…to <maneuver>" connective. */
    fun useLanesToDo(side: LaneSide, count: Int, instruction: String): String =
        useLanes(side, count) + ". " + instruction

    /**
     * Expand road abbreviations + numbers so the TTS engine SAYS them ("St"→"Street", "128th"→"one
     * twenty-eighth"). English-specific, so it's **opt-in**: the default is identity, and ONLY
     * [EnNavStrings] overrides it. Other languages must leave the text — including road-name DATA —
     * untouched, so an English rule can never mangle a foreign name (a French "Rue"/"Bd" is read
     * natively by the French voice).
     */
    fun expandForSpeech(text: String): String = text
}

/** English (source of truth) — byte-identical to the original `osrmPhrase`, so existing nav tests pass. */
object EnNavStrings : NavStrings {
    override fun ferry() = "Take the ferry"
    override fun toTrackStart() = "Go to the start of the route"
    override fun backToTrack() = "Return to the route"
    override fun trackStarted() = "Route started."
    override fun trackLeft() = "Left the route."
    override fun trackFollowing() = "Following the route."
    override val locale: Locale = Locale.US

    override fun exitSideWords(left: Boolean) = if (left) "on the left" else "on the right"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val onto = if (road != null) " onto $road" else ""
        val m = (mod ?: "").trim()
        val toward = when {
            dest != null -> " toward $dest"
            road != null -> " onto $road"
            else -> ""
        }
        val exitTab = if (exitNo != null) " $exitNo" else ""
        return when (type) {
            "depart" -> if (road != null) "Head out on $road" else "Start your route"
            "arrive" -> "Arrive at your destination"
            "turn", "end of road" -> ("Turn $m").trim() + onto
            "continue", "new name" -> if (m.isNotBlank() && m != "straight") ("Bear $m").trim() + onto else "Continue$onto"
            "merge" -> "Merge$toward"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Take the ramp on the right$toward"
                mod?.contains("left") == true -> "Take the ramp on the left$toward"
                else -> "Take the ramp$toward"
            }
            "off ramp" -> if (exitNo != null) "Take exit$exitTab$toward" else "Take the exit$toward"
            // Google says "Keep left" at a fork, whatever its angle.
            "fork" -> ("Keep ${m.removePrefix("slight ").removePrefix("sharp ")}").trim() + toward
            // Ordinal, like every other language here and like Google ("take the 2nd exit"): "take
            // exit 2" read as a numbered motorway exit (user 2026-09-05). Straight through is named
            // as such, with the exit count kept as the confirmation.
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> when {
                rbExit == null -> "Enter the roundabout$onto"
                mod == "straight" -> "At the roundabout, go straight through$onto, the ${enOrdinal(rbExit)} exit"
                else -> "At the roundabout, take the ${enOrdinal(rbExit)} exit$onto"
            }
            "roundabout turn" -> ("At the roundabout, turn $m").trim() + onto
            "uturn" -> "Make a U-turn$onto"
            else -> if (m.isNotBlank()) ("Turn $m").trim() + onto else "Continue$onto"
        }
    }

    // Feet under ~0.15 mi, else miles; meters under ~1 km, else kilometers (unchanged from NavEngine).
    // On a UK phone yards take the feet's place, in tens under 100 and then fifties.
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        val british = app.vela.core.nav.RegionRules.ukEnglish()
        val yards = meters * 1.09361
        if (british && feet < 1150) "${if (yards < 100) maxOf(10, (yards / 10).roundToInt() * 10) else (yards / 50).roundToInt() * 50} yards"
        else if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} feet"
        // "A quarter mile" is 1,320 feet: nearer than about 1,150 it says too much. Google says
        // "800 feet" and "1,000 feet" here. No comma: SpeechText splits a line at commas.
        else if (feet < 1150) "${(feet / 100).roundToInt().coerceAtMost(10) * 100} feet"
        else {
            // Sub-mile distances SPEAK at quarter-mile granularity (user 2026-07-16: the voice
            // read "zero point five miles"; a human says "half a mile"). Google phrases the
            // whole band this way; the banner keeps the exact figure. Above a mile, decimals
            // read fine ("1.2 miles").
            when ((meters / 402.336).roundToInt().coerceAtLeast(1)) {
                1 -> if (british) "a quarter of a mile" else "a quarter mile"
                2 -> "half a mile"
                3 -> "three quarters of a mile"
                else -> {
                    val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
                    if (miles == 1.0) "1 mile" else "$miles miles"
                }
            }
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} meters"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 kilometer" else "$km kilometers"
        }
    }

    // One sentence, as Google's: "In 500 feet, turn right onto Elm Street". Only the words a line
    // of Vela's own opens with are lowered ([EN_LEAD_WORDS]), so a route number or a name at the
    // start keeps its capital. Dial `lowerAfterDistance` (on); off keeps the instruction as written.
    override fun inThen(distancePhrase: String, instruction: String): String =
        "In $distancePhrase, " + (if ((app.vela.core.config.CalibrationStore.latest.tune("lowerAfterDistance", 1.0).takeIf { it.isFinite() } ?: 1.0) >= 0.5) lowerLead(instruction) else instruction)

    override fun inThenName(distancePhrase: String, line: String): String = "In $distancePhrase, $line"

    /** [text] with its first letter lowered when its first word is one a line of Vela's own opens
     *  with ("Turn", "At", "Your", ...): "Turn right onto Elm Street" -> "turn right onto Elm
     *  Street". Anything else, a route number or a name, is left as written. */
    internal fun lowerLead(text: String): String {
        val first = text.substringBefore(' ').trimEnd(',', '.')
        return if (first in EN_LEAD_WORDS) text.replaceFirstChar { it.lowercaseChar() } else text
    }

    override fun passLights(count: Int): String = if (count <= 1) "Go past this light" else "Go past $count lights"

    override fun atLight(instruction: String): String = "At the light, " + instruction.replaceFirstChar { it.lowercaseChar() }

    override fun atStop(instruction: String): String = "At the stop sign, " + instruction.replaceFirstChar { it.lowercaseChar() }

    override fun atNextStop(instruction: String): String = "At the next stop sign, " + instruction.replaceFirstChar { it.lowercaseChar() }

    override fun atNextLight(instruction: String): String = "At the next light, " + instruction.replaceFirstChar { it.lowercaseChar() }

    override fun pastThenNextLight(instruction: String): String = "Go past this light. Then, at the next one, " + instruction.replaceFirstChar { it.lowercaseChar() }

    // Trailing SEMICOLON on purpose (spoken-only string — NavEngine Speak, never displayed): bare text
    // gives the Piper voice no final prosody contour and the callout ended oddly; the user A/B'd
    // punctuation and the semicolon's contour sounds best (period OK, semicolon better). 2026-07-06.
    override fun arrived(): String = "You have arrived;"

    override fun destinationSide(left: Boolean): String = if (left) "Your destination is on the left" else "Your destination is on the right"
    override fun destinationWillBe(left: Boolean?): String = left?.let { if (it) "Your destination will be on the left" else "Your destination will be on the right" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = firstInstruction.ifBlank { "Starting navigation" }
    override fun headCardinal(cardinal: String): String = "Head $cardinal"
    override fun openerNearStep(firstInstruction: String): String? = null
    override fun continueOn(road: String) = "Continue on $road"

    override fun continueFor(road: String, length: String): String = "Continue on $road for $length"
    override fun continueAhead(length: String): String = "Continue for $length"

    override fun followSigns(places: List<String>): String? = when (places.size) {
        0 -> null
        1 -> "Follow signs for ${places[0]}"
        else -> "Follow signs for " + places.dropLast(1).joinToString(", ") + " and " + places.last()
    }

    // Google's: "In 600 feet, you will arrive at your destination", "Then you will arrive at your
    // destination".
    override fun destinationAhead(): String = "You will arrive at your destination"

    override fun spokenLength(meters: Double, imperial: Boolean): String {
        val whole = if (imperial) meters / 1609.34 else meters / 1000.0
        return when {
            imperial && whole >= 1.5 -> "${whole.roundToInt()} miles"
            !imperial && whole >= 2.0 -> "${whole.roundToInt()} kilometers"
            else -> spokenDistance(meters, imperial)
        }
    }

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "You've reached $label" else "You've reached your stop"

    override fun stopAhead(label: String, left: Boolean?): String {
        val who = label.ifBlank { "Your stop" }
        return when (left) { true -> "$who will be on your left"; false -> "$who will be on your right"; null -> "$who will be ahead" }
    }

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, then " + stopAhead(label.ifBlank { "your stop" }, left)

    override fun intoLot(turnLeft: Boolean): String = "Turn ${if (turnLeft) "left" else "right"} into the parking lot"

    override fun intoLotShort(): String = "Parking lot"

    override fun thenNext(instruction: String, next: String): String = "$instruction, then " + next.replaceFirstChar { it.lowercase() }

    override fun thenAfter(instruction: String, next: String): String {
        // Google's wording: the light or stop sign becomes "the next" one, and a turn or a lane is
        // what "you'll" do ("Then at the next stop sign, you'll turn left"); a ramp or an exit is
        // said as it is ("Then take exit 4A").
        val (cue, rest) = when {
            next.startsWith("At the light, ") -> "at the next light, " to next.removePrefix("At the light, ")
            next.startsWith("At the stop sign, ") -> "at the next stop sign, " to next.removePrefix("At the stop sign, ")
            else -> "" to next
        }
        val lower = rest.replaceFirstChar { it.lowercase() }
        val verb = if (lower.startsWith("turn ") || lower.startsWith("use ") || lower.startsWith("make ")) "you'll $lower" else lower
        return "$instruction. Then $cue$verb"
    }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String {
        val where = when (left) { true -> "is on your left"; false -> "is on your right"; null -> "is ahead" }
        return "Turn ${if (turnLeft) "left" else "right"} into the parking lot, then ${label.ifBlank { "your stop" }} $where"
    }

    override fun fasterRoute(firstInstruction: String): String = "Taking the faster route. $firstInstruction"

    override fun voiceTest(): String = "Voice guidance is on. In a quarter mile, turn right."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "left"; LaneSide.RIGHT -> "right"; LaneSide.CENTER -> "center" }
        return if (count > 1) "Use the $sideWord $count lanes" else "Use the $sideWord lane"
    }

    // Drop the secondary sign destinations: the colon only ever comes from osrmPhrase's own
    // "ref: cities" sign formatting, and only after a " toward " - so a plain colon elsewhere
    // (times, addresses) can never be touched.
    override fun spokenSign(instruction: String): String {
        val t = instruction.indexOf(" toward ")
        if (t < 0) return instruction
        val colon = instruction.indexOf(':', startIndex = t)
        return if (colon > 0) instruction.substring(0, colon) else instruction
    }

    // "Take the ramp on the right toward CA-99 North, Downtown" -> "Take the ramp on the right".
    // The exit number stays ("Take exit 172"); only the sign-destination tail drops. The " toward "
    // marker is exactly what osrmPhrase/ghPhrase emit for EN ramp/exit/fork steps.
    override fun repeatShort(instruction: String): String = instruction.substringBefore(" toward ")

    override fun repeatWithRoute(instruction: String): String {
        val head = repeatShort(instruction)
        val route = signParts(instruction).firstOrNull { app.vela.core.nav.routeKey(it) != null } ?: return head
        return "$head toward $route"
    }

    override fun signParts(instruction: String): List<String> {
        val t = instruction.indexOf(" toward ")
        if (t < 0) return emptyList()
        return spokenSign(instruction).substring(t + " toward ".length).split(", ").map { it.trim() }.filter { it.isNotEmpty() }
    }

    override fun stayOn(instruction: String, route: String): String? = "${repeatShort(instruction)} to stay on $route"

    override fun signDestination(instruction: String): String? =
        instruction.indexOf(" toward ").takeIf { it >= 0 }?.let { instruction.substring(it + " toward ".length).trim().ifEmpty { null } }

    override fun shieldDirection(letter: String): String = when (letter.uppercase()) {
        "N" -> "NORTH"; "S" -> "SOUTH"; "E" -> "EAST"; "W" -> "WEST"; else -> letter
    }

    // "Take the ramp on the right toward I 80 East: Sacramento" -> "Ramp toward I 80 E". Only the
    // ramp and exit heads phrase() writes are shortened; Google's English ("Take exit 72B toward
    // CA-113 N", "Take the ramp onto I-80 E") uses the same heads. Any other head ("Keep right",
    // "Merge", "Turn left") stays, with only the compass words on route numbers shortened.
    override fun cue(instruction: String): String {
        val text = spokenSign(instruction)
        val at = listOf(text.indexOf(" toward "), text.indexOf(" onto ")).filter { it > 0 }.minOrNull() ?: return text
        val head = text.substring(0, at)
        val word = if (text.startsWith(" toward ", at)) "toward" else "onto"
        val sign = text.substring(at + word.length + 2).split(", ").joinToString(", ") { app.vela.core.nav.signRef(it) }
        val short = when {
            head == "Take the exit" || head == "Take the exit on the left" || head == "Take the exit on the right" -> "Exit"
            head == "Take the ramp" || head == "Take the ramp on the right" || head == "Take the ramp on the left" -> "Ramp"
            else -> EN_EXIT_HEAD.matchEntire(head)?.let { "Exit " + it.groupValues[1] } ?: head
        }
        return "$short $word $sign"
    }

    override fun useLanesToDo(side: LaneSide, count: Int, instruction: String): String {
        val sideWord = when (side) { LaneSide.LEFT -> "left"; LaneSide.RIGHT -> "right"; LaneSide.CENTER -> "center" }
        val lanes = if (count > 1) "the $sideWord $count lanes" else "the $sideWord lane"
        // "Use the right 2 lanes to take exit 172 toward Sacramento" — lowercase the maneuver's first
        // word so it reads as one sentence after the "In <distance>, " frame. A ramp or an exit on the side
        // the lanes already name loses its side: "use the right lane to take the ramp toward".
        val said = instruction.replaceFirst("the ramp on the $sideWord", "the ramp")
        val exit = EN_SIDED_EXIT.find(said)?.takeIf { it.groupValues[2] == sideWord }
        val plain = if (exit != null) exit.groupValues[1] + said.substring(exit.range.last + 1) else said
        // A line that opens with where ("At the roundabout, take the 2nd exit") keeps that in
        // front: "At the roundabout, use the left lane to take the 2nd exit", not "use the left
        // lane to at the roundabout".
        val where = EN_AT_LEAD.find(plain)?.value
        if (where != null) return "${where}use $lanes to " + plain.substring(where.length).replaceFirstChar { it.lowercaseChar() }
        return "Use $lanes to " + plain.replaceFirstChar { it.lowercaseChar() }
    }

    /** "1st", "2nd", "3rd", "4th"... (11th-13th are "th"). TTS engines read these as the ordinal words. */
    private fun enOrdinal(n: Int): String {
        val suffix = when {
            n % 100 in 11..13 -> "th"
            n % 10 == 1 -> "st"
            n % 10 == 2 -> "nd"
            n % 10 == 3 -> "rd"
            else -> "th"
        }
        return "$n$suffix"
    }

    /** Whole-word road abbreviation → spoken form, route refs as drivers say them ("I 280" → "eye
     *  two eighty", "CA 113" → "State Route one thirteen"), and 3-digit street ordinals ("128th" → "one
     *  twenty eighth"). English-scoped; the display text keeps the written forms. */
    override fun expandForSpeech(text: String): String {
        var s = text
        // An Interstate, "I 80" or "I-80", is the letter I and its number everywhere, as Google
        // says it. It is written "eye": eSpeak reads a lone "I" as the unstressed pronoun, which
        // the voice ran into the word before it ("toward I 80" heard as "toward a 80"), and "eye"
        // as the stressed letter. With the dial `interstateEye` off it is "I 80", and "Interstate
        // 80" right after "toward", the older way.
        val eye = app.vela.core.config.CalibrationStore.latest.tune("interstateEye", 1.0) >= 0.5
        if (!eye) s = EN_TOWARD_INTERSTATE.replace(s) { "${it.groupValues[1]} Interstate ${it.groupValues[2]}" }
        s = EN_INTERSTATE.replace(s) { (if (eye) "eye " else "I ") + it.groupValues[1] }
        s = EN_US_HYPHEN.replace(s) { "US ${it.groupValues[1]}" }
        // A Canadian province's route is a highway, not a state route (dial `provinceHighway`):
        // "ON 401" is "Highway 401", and Quebec's numbered roads are routes ("Route 132").
        if (app.vela.core.config.CalibrationStore.latest.tune("provinceHighway", 1.0) >= 0.5) {
            s = EN_PROVINCE_ROUTE.replace(s) { (if (it.groupValues[1] == "QC") "Route " else "Highway ") + it.groupValues[2] }
        }
        // State/province highway refs (CA 99, CA-99, SR 99) → "State Route N". Reading the bare
        // 2-letter code (e.g. "CA") makes espeak's G2P mangle the K/C onset. Runs AFTER I/US so those keep
        // their spoken forms. With a space only a known code with up to four digits counts, so an
        // address's "CA 95616" is left alone.
        s = EN_STATE_ROUTE.replace(s) { "State Route ${it.groupValues[1]}" }
        // With a hyphen too only a known code counts (dial `stateRouteKnownCodes`): Spain's
        // "AP-7", Brazil's "BR-116" and India's "SH-17" are no American state routes.
        val known = app.vela.core.config.CalibrationStore.latest.tune("stateRouteKnownCodes", 1.0) >= 0.5
        s = (if (known) EN_STATE_ROUTE_HYPHEN_KNOWN else EN_STATE_ROUTE_HYPHEN).replace(s) { "State Route ${it.groupValues[1]}" }
        // A route number written as one capital, a space and the number, as OpenStreetMap writes
        // them in much of Europe ("E 4", "N 7", "A 100", "D 301"), is said as the letter and the
        // number (dial `letterRouteJoin`): written apart, a compass letter read as "East 4" and
        // an "A" as the article ("onto a hundred"). A capitalized word after the number makes it a
        // street ("W 7 Mile Road"), and an ordinal is a street's ("N 1st Street").
        if (app.vela.core.config.CalibrationStore.latest.tune("letterRouteJoin", 1.0) >= 0.5) {
            s = EN_LETTER_ROUTE.replace(s) { it.groupValues[1] + it.groupValues[2] }
        }
        // A comma before " toward " gives the sign destination its own beat, as Google pauses
        // there, and ends espeak's clause after "take the ramp": read through to the destination,
        // "take" came out as "tyke". The voice says the comma inside the phrase
        // (SpeechText.splitClauses, dial towardJoin): a phrase that opens with "toward" loses its
        // first sound. "toward" only appears on ramp, exit and highway-sign steps, so plain turns
        // ("... onto Main St") are untouched. Not before an Interstate: the I after the comma ran
        // into it ("toward I 80" heard as "or die 80"), and "toward eye 80" with no comma is heard
        // (SPEC 9.1 has the counts).
        s = (if (eye) EN_TOWARD_NOT_INTERSTATE else EN_TOWARD).replace(s, ", toward ")
        // On a UK phone a numbered exit is its junction, as the signs number it and Google's UK
        // steps say it ("At junction 9, exit toward Gatwick").
        if (app.vela.core.nav.RegionRules.ukEnglish()) {
            s = EN_TAKE_EXIT_JUNCTION.replace(s) {
                val (lead, then, before, t, num) = it.destructured
                val upper = (before.firstOrNull() ?: t.first()).isUpperCase()
                lead + then + (if (upper) "At" else "at") + " junction $num, " + before.replaceFirstChar { c -> c.lowercase() } + "take the exit"
            }
        }
        // "Take exit 186" mis-vowels the same way ("tacake") now that the short repeat forms can
        // end right after the number - "take the ..." is the onset espeak reliably gets right
        // (user ear-report 2026-07-16), so speak it as "take the 186 exit". Display keeps
        // "Take exit 186"; the exit-tab chip is unaffected (it reads the banner text).
        s = Regex("""\btake exit (\w+)""", RegexOption.IGNORE_CASE).replace(s) { "take the ${it.groupValues[1]} exit" }
        // "Take the 186 exit" is "one eighty six", as drivers and Google say it.
        s = SpeechText.spokenExitNumbers(s)
        // "St" and "Dr" that start a name are Saint and Doctor ("onto St Johns Road", "Dr Martin
        // Luther King Jr Boulevard"); after a name's own word they are Street and Drive below.
        s = EN_NAME_TITLE.replace(s) { it.groupValues[1] + (if (it.groupValues[2] == "St") "Saint " else "Doctor ") }
        // A compass letter with a period that starts a name: "at W. Capitol" is West Capitol.
        s = EN_DOTTED_DIRECTION.replace(s) { it.groupValues[1] + EN_COMPASS.getValue(it.groupValues[2]) + " " }
        EN_SPEECH_WORDS.forEach { (re, rep) -> s = re.replace(s, rep) }
        s = EN_LONE_DIRECTION.replace(s) { EN_COMPASS.getValue(it.value) }
        s = SpeechText.spokenNumbers(s) // "128th" → "one twenty eighth" (space, not hyphen — the compound got a mushy -ty), not a mangled "one hundred and 28th"
        // "I 505" -> "I five oh five", "US 101" -> "US one oh one", as drivers and Google say them.
        s = SpeechText.spokenRouteNumbers(s)
        // "5:49 PM" -> "five forty nine PM": the phonemizer reads a colon between numbers as a
        // measurement and said "five foot nine" for an arrival time (user 2026-09-18).
        s = SpeechText.spokenClock(s)
        return s
    }
}

/** An English line's opening "At the roundabout, " that [EnNavStrings.useLanesToDo] keeps in front. */
private val EN_AT_LEAD = Regex("""^At [^,]+, """)

/** The first words of Vela's own English lines and of Google's English steps, which
 *  [EnNavStrings.inThen] lowers after the distance. A word not here (a place's name, "I 80") is
 *  left as written. */
private val EN_LEAD_WORDS = setOf(
    "Arrive", "At", "Bear", "Board", "Continue", "Cross", "Drive", "Enter", "Exit", "Follow", "Get", "Go",
    "Head", "Keep", "Leave", "Make", "Merge", "Pass", "Proceed", "Return", "Ride", "Sharp", "Slight", "Start",
    "Stay", "Take", "Then", "Turn", "Use", "Walk", "You", "Your",
)

/** "Take exit 9" as [EnNavStrings.expandForSpeech] says it on a UK phone: the junction opens the
 *  clause ("At junction 9, take the exit", "At junction 7, use the left 2 lanes to take the exit"),
 *  after a "then" that starts it. */
private val EN_TAKE_EXIT_JUNCTION = Regex("""(^|[,.] )((?:[Tt]hen )?)([^,.]*?)\b([Tt])ake exit (\w+)""")

/** An exit with its side ([NavStrings.exitSide]): the words before the side, and the side. */
private val EN_SIDED_EXIT = Regex("""^(Take (?:the exit|exit \S+)) on the (left|right)\b""")

/** "Take exit 72B", with or without its side, the numbered-exit head [EnNavStrings.cue] shortens to "Exit 72B". */
private val EN_EXIT_HEAD = Regex("""Take exit (\S+)(?: on the (?:left|right))?""")

/** Route refs as [EnNavStrings.expandForSpeech] rewrites them: "toward I 80" (dial off), "I 80" or "I-80",
 *  "US-50", "CA 113" or "SR 99" (a known state or province code, up to four digits), "CA-99". */
private val EN_TOWARD_INTERSTATE = Regex("""\b([Tt]oward) I[ -](\d+)""")
/** " toward " where [EnNavStrings.expandForSpeech] puts a comma before it; the second form leaves
 *  out the one before an Interstate ("toward eye 80"). */
private val EN_TOWARD = Regex(" toward ", RegexOption.IGNORE_CASE)
private val EN_TOWARD_NOT_INTERSTATE = Regex(""" toward (?!eye \d)""", RegexOption.IGNORE_CASE)
private val EN_INTERSTATE = Regex("""\bI[ -](\d+)""")
private val EN_US_HYPHEN = Regex("""\bUS-(\d+)""")
private val EN_STATE_ROUTE = Regex("""\b(?:${(app.vela.core.nav.STATE_PROVINCE + "SR").joinToString("|")}) (\d{1,4})\b""")
private val EN_STATE_ROUTE_HYPHEN = Regex("""\b[A-Z]{2}-(\d{1,4})(?!\d)""")
private val EN_PROVINCE_ROUTE = Regex("""\b(ON|QC|BC|AB|MB|SK|NS|NB|NL|PE|NT|YT|NU)[ -](\d{1,4})\b""")
private val EN_STATE_ROUTE_HYPHEN_KNOWN = Regex("""\b(?:${(app.vela.core.nav.STATE_PROVINCE + "SR").joinToString("|")})-(\d{1,4})(?!\d)""")

/** One capital other than I, a space and a route number of up to four digits and a letter ("E 4",
 *  "A 100", "N 186b"), not inside a word or an abbreviation, not an ordinal, and not before a
 *  capitalized word. */
private val EN_LETTER_ROUTE = Regex("""(?<![\w.'’&-])([A-HJ-Z]) (\d{1,4}[A-Za-z]?)(?!\w)(?! [A-Z][a-z])""")

/** Where a name starts, for [EN_NAME_TITLE] and [EN_DOTTED_DIRECTION]: the start of the line, or
 *  after a lowercase word ("onto", "toward"), a number ("1451 St Johns Road") or a comma, colon,
 *  semicolon or '&'. A capitalized word before it is the name's own ("Main St", "James W."). */
private const val EN_NAME_START = """(^|\b[a-z]+ |\b\d+ |[,:;&] )"""

/** "St" or "Dr" at the start of a name, before a capitalized word: Saint and Doctor. */
private val EN_NAME_TITLE = Regex(EN_NAME_START + """(St|Dr)\.? (?=[A-Z])""")

/** A compass letter and a period at the start of a name, before a capitalized word ("at W.
 *  Capitol"). After a name's own word the letter is an initial ("James W. Childress"). */
private val EN_DOTTED_DIRECTION = Regex(EN_NAME_START + """([NSEW])\. (?=[A-Z])""")

/** A lone compass letter: "N Main Street" is North Main Street. It stays a letter before a street
 *  word (a lettered street: "E Street", "N St NW"), touching a '.', an apostrophe or a '&' ("U.S.",
 *  "AT&T"), and right after "Take" or "take", where the transit guidance names its line ("Take N towards
 *  Ocean Beach"). Run after [EN_SPEECH_WORDS], so the street word is already spelled out. */
private val EN_LONE_DIRECTION = Regex(
    """(?<![.'’&])(?<![Tt]ake )\b[NSEW]\b(?![.'’&])(?! (?:Street|Avenue|Boulevard|Road|Drive|Lane|Court|""" +
        """Place|Terrace|Circle|Square|Trail|Way|Alley|Parkway|Highway|Expressway|Freeway|Plaza|Loop|Row|Path|Walk)\b)"""
)

private val EN_COMPASS = mapOf("N" to "North", "S" to "South", "E" to "East", "W" to "West")

/** Whole-word road-abbreviation → spoken form, applied only by [EnNavStrings.expandForSpeech]. Road-type
 *  suffixes are case-insensitive, except "Ct" ("CT Imaging" is not a court); the two-letter
 *  directionals are uppercase (as they appear in road names) and come LAST so they can't chew into a
 *  word an earlier rule expanded. */
private val EN_SPEECH_WORDS: List<Pair<Regex, String>> = listOf(
    Regex("\\bSt\\b", RegexOption.IGNORE_CASE) to "Street",
    Regex("\\bAve\\b", RegexOption.IGNORE_CASE) to "Avenue",
    Regex("\\bBlvd\\b", RegexOption.IGNORE_CASE) to "Boulevard",
    Regex("\\bRd\\b", RegexOption.IGNORE_CASE) to "Road",
    Regex("\\bDr\\b", RegexOption.IGNORE_CASE) to "Drive",
    Regex("\\bLn\\b", RegexOption.IGNORE_CASE) to "Lane",
    Regex("\\bCt\\b") to "Court",
    Regex("\\bPkwy\\b", RegexOption.IGNORE_CASE) to "Parkway",
    Regex("\\bHwy\\b", RegexOption.IGNORE_CASE) to "Highway",
    Regex("\\bPl\\b", RegexOption.IGNORE_CASE) to "Place",
    Regex("\\bTer\\b", RegexOption.IGNORE_CASE) to "Terrace",
    Regex("\\bCir\\b", RegexOption.IGNORE_CASE) to "Circle",
    Regex("\\bSq\\b", RegexOption.IGNORE_CASE) to "Square",
    Regex("\\bTrl\\b", RegexOption.IGNORE_CASE) to "Trail",
    Regex("\\bExpy\\b", RegexOption.IGNORE_CASE) to "Expressway",
    Regex("\\bFwy\\b", RegexOption.IGNORE_CASE) to "Freeway",
    // Google's exit signs ("toward Bush Intercont'l Arpt").
    Regex("\\bArpt\\b", RegexOption.IGNORE_CASE) to "Airport",
    Regex("\\bInt'?l\\b", RegexOption.IGNORE_CASE) to "International",
    Regex("\\bIntercont'?l\\b", RegexOption.IGNORE_CASE) to "Intercontinental",
    // eSpeak spells "Jr" out as the letters J R.
    Regex("\\bJr\\b\\.?") to "Junior",
    Regex("\\bNE\\b") to "Northeast",
    Regex("\\bNW\\b") to "Northwest",
    Regex("\\bSE\\b") to "Southeast",
    Regex("\\bSW\\b") to "Southwest",
)

/**
 * French — the first non-English NavStrings, proving the per-language-template design (note the word
 * order: "à gauche **sur** X", the modifier folded into the verb phrase, roundabout ordinals "2e
 * sortie"). Road/dest names are passed through untranslated.
 */
object FrNavStrings : NavStrings {
    override fun ferry() = "Prenez le ferry"
    override fun toTrackStart() = "Rejoignez le début de l'itinéraire"
    override fun backToTrack() = "Revenez sur l'itinéraire"
    override fun trackStarted() = "Itinéraire commencé."
    override fun trackLeft() = "Vous avez quitté l'itinéraire."
    override fun trackFollowing() = "Vous suivez l'itinéraire."
    override val locale: Locale = Locale.FRANCE

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "à gauche"
        "right" -> "à droite"
        "slight left" -> "légèrement à gauche"
        "slight right" -> "légèrement à droite"
        "sharp left" -> "franchement à gauche"
        "sharp right" -> "franchement à droite"
        "straight" -> "tout droit"
        "uturn" -> "demi-tour"
        else -> ""
    }

    override fun exitSideWords(left: Boolean) = if (left) "à gauche" else "à droite"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val sur = if (road != null) " sur $road" else ""
        val vers = when {
            dest != null -> " vers $dest"
            road != null -> " sur $road"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Prenez $road" else "Démarrez votre itinéraire"
            "arrive" -> "Vous êtes arrivé à destination"
            "turn", "end of road" -> ("Tournez $m").trim() + sur
            "continue", "new name" -> if (m.isNotBlank() && m != "tout droit") ("Serrez $m").trim() + sur else "Continuez$sur"
            "merge" -> "Insérez-vous$vers"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Prenez la bretelle à droite$vers"
                mod?.contains("left") == true -> "Prenez la bretelle à gauche$vers"
                else -> "Prenez la bretelle$vers"
            }
            "off ramp" -> if (exitNo != null) "Prenez la sortie $exitNo$vers" else "Prenez la sortie$vers"
            "fork" -> ("Restez $m").trim() + vers
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "Au rond-point, prenez la ${rbExit}e sortie$sur" else "Engagez-vous sur le rond-point$sur"
            "roundabout turn" -> ("Au rond-point, tournez $m").trim() + sur
            "uturn" -> "Faites demi-tour$sur"
            else -> if (m.isNotBlank()) ("Tournez $m").trim() + sur else "Continuez$sur"
        }
    }

    // France is metric; the imperial branch is kept for parity. French uses a decimal COMMA ("1,2 km").
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} pieds"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 mile" else "${frNum(miles)} miles"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} mètres"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 kilomètre" else "${frNum(km)} kilomètres"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "Dans $distancePhrase, $instruction"

    override fun arrived(): String = "Vous êtes arrivé"

    override fun destinationSide(left: Boolean): String = if (left) "Votre destination est à gauche" else "Votre destination est à droite"
    override fun destinationWillBe(left: Boolean?): String = left?.let { if (it) "Votre destination sera sur votre gauche" else "Votre destination sera sur votre droite" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Démarrage de la navigation. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Vous êtes arrivé à $label" else "Vous êtes arrivé à votre étape"

    override fun stopAhead(label: String, left: Boolean?): String {
        val who = label.ifBlank { "Votre étape" }
        return when (left) { true -> "$who sera sur votre gauche"; false -> "$who sera sur votre droite"; null -> "$who sera devant vous" }
    }

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, puis " + stopAhead(label.ifBlank { "votre étape" }, left)

    override fun intoLot(turnLeft: Boolean): String = "Tournez à ${if (turnLeft) "gauche" else "droite"} dans le parking"

    override fun thenNext(instruction: String, next: String): String = "$instruction, puis " + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String {
        val where = when (left) { true -> "est sur votre gauche"; false -> "est sur votre droite"; null -> "est devant vous" }
        return "Tournez à ${if (turnLeft) "gauche" else "droite"} dans le parking, puis ${label.ifBlank { "votre étape" }} $where"
    }

    override fun fasterRoute(firstInstruction: String): String = "Itinéraire plus rapide. $firstInstruction"
    override fun rerouting(): String = "Recalcul de l'itinéraire"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Itinéraire plus rapide disponible, environ une minute de gagnée"
        else "Itinéraire plus rapide disponible, environ $minutes minutes de gagnées"
    override fun stopsNotIncluded(): String = "Impossible d'inclure vos étapes dans cet itinéraire. Je continue d'essayer."
    override fun leftYourRoute(): String = "Vous avez quitté votre itinéraire. Je prends le chemin le plus rapide."
    override fun destinationAhead(): String = "Votre destination sera devant vous"

    override fun voiceTest(): String = "Le guidage vocal est activé. Tournez à droite dans 400 mètres."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "de gauche"; LaneSide.RIGHT -> "de droite"; LaneSide.CENTER -> "du milieu" }
        return if (count > 1) "Empruntez les $count voies $sideWord" else "Empruntez la voie $sideWord"
    }

    // expandForSpeech is left as the interface default (identity) — French road names are read natively.

    private fun frNum(x: Double): String = x.toString().replace('.', ',')
}

/** The head of German's destination lines, which [DeNavStrings.thenNext] turns round after "dann". */
private const val DE_DEST_LIES = "Ihr Ziel liegt "

object DeNavStrings : NavStrings {
    override fun ferry() = "Nehmen Sie die Fähre"
    override fun toTrackStart() = "Fahren Sie zum Start der Route"
    override fun backToTrack() = "Kehren Sie zur Route zurück"
    override fun trackStarted() = "Route gestartet."
    override fun trackLeft() = "Route verlassen."
    override fun trackFollowing() = "Sie folgen der Route."
    override val locale: Locale = Locale.GERMANY

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "links"
        "right" -> "rechts"
        "slight left" -> "leicht links"
        "slight right" -> "leicht rechts"
        "sharp left" -> "scharf links"
        "sharp right" -> "scharf rechts"
        "straight" -> "geradeaus"
        "uturn" -> "wenden"
        else -> ""
    }

    override fun exitSideWords(left: Boolean) = if (left) "links" else "rechts"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val auf = if (road != null) " auf $road" else ""
        val richtung = when {
            dest != null -> " Richtung $dest"
            road != null -> " auf $road"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Fahren Sie los auf $road" else "Fahren Sie los"
            "arrive" -> "Sie haben Ihr Ziel erreicht"
            "turn", "end of road" -> if (m.isNotBlank()) "Biegen Sie $m ab$auf" else "Biegen Sie ab$auf"
            "continue", "new name" -> if (m.isNotBlank() && m != "geradeaus") "Halten Sie sich $m$auf" else "Fahren Sie geradeaus weiter$auf"
            "merge" -> "Fädeln Sie sich ein$richtung"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Nehmen Sie die Auffahrt rechts$richtung"
                mod?.contains("left") == true -> "Nehmen Sie die Auffahrt links$richtung"
                else -> "Nehmen Sie die Auffahrt$richtung"
            }
            "off ramp" -> if (exitNo != null) "Nehmen Sie die Ausfahrt $exitNo$richtung" else "Nehmen Sie die Ausfahrt$richtung"
            "fork" -> ("Halten Sie sich $m").trim() + richtung
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "Nehmen Sie im Kreisverkehr die ${deOrd(rbExit)} Ausfahrt$auf" else "Fahren Sie in den Kreisverkehr ein$auf"
            "roundabout turn" -> if (m.isNotBlank()) "Biegen Sie im Kreisverkehr $m ab$auf" else "Fahren Sie im Kreisverkehr$auf"
            "uturn" -> "Bitte wenden$auf"
            else -> if (m.isNotBlank()) "Biegen Sie $m ab$auf" else "Fahren Sie geradeaus weiter$auf"
        }
    }

    // Germany is metric; the imperial branch is kept for parity. German uses a decimal COMMA ("1,2 km").
    // Unit words are DATIVE, because the phrase is always spoken inside inThen ("In 400 Metern, …"),
    // and so is one of them: "In einem Kilometer", "In einer Meile", not "In 1 Kilometer".
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} Fuß"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "einer Meile" else "${deNum(miles)} Meilen"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} Metern"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "einem Kilometer" else "${deNum(km)} Kilometern"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "In $distancePhrase, $instruction"

    override fun arrived(): String = "Sie haben Ihr Ziel erreicht"

    override fun destinationSide(left: Boolean): String = if (left) "Ihr Ziel befindet sich links" else "Ihr Ziel befindet sich rechts"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "$DE_DEST_LIES${deStopSide(it)}" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Navigation wird gestartet. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Sie haben $label erreicht" else "Sie haben Ihren Zwischenstopp erreicht"

    private fun deStopSide(left: Boolean?) = when (left) { true -> "links"; false -> "rechts"; null -> "voraus" }

    override fun stopAhead(label: String, left: Boolean?): String =
        "${label.ifBlank { "Ihr Zwischenstopp" }} liegt ${deStopSide(left)}"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, dann liegt ${label.ifBlank { "Ihr Zwischenstopp" }} ${deStopSide(left)}"

    override fun intoLot(turnLeft: Boolean): String = "Biegen Sie ${if (turnLeft) "links" else "rechts"} auf den Parkplatz ab"

    // The verb comes right after "dann": an instruction already starts with it ("dann biegen Sie
    // links ab"), the destination line does not ("Ihr Ziel liegt links" is "dann liegt Ihr Ziel
    // links"), and "Ihr" keeps its capital.
    override fun thenNext(instruction: String, next: String): String =
        next.removePrefix(DE_DEST_LIES).takeIf { it != next }?.let { "$instruction, dann liegt Ihr Ziel $it" }
            ?: ("$instruction, dann " + next.replaceFirstChar { it.lowercase() })

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Biegen Sie ${if (turnLeft) "links" else "rechts"} auf den Parkplatz ab, dann liegt ${label.ifBlank { "Ihr Zwischenstopp" }} ${deStopSide(left)}"

    override fun fasterRoute(firstInstruction: String): String = "Schnellere Route wird genommen. $firstInstruction"
    override fun rerouting(): String = "Route wird neu berechnet"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Schnellere Route verfügbar, spart etwa eine Minute"
        else "Schnellere Route verfügbar, spart etwa $minutes Minuten"
    override fun stopsNotIncluded(): String = "Ihre Zwischenstopps konnten nicht aufgenommen werden. Ich versuche es weiter."
    override fun leftYourRoute(): String = "Sie haben Ihre Route verlassen. Ich nehme den schnellsten Weg."
    override fun destinationAhead(): String = "${DE_DEST_LIES}voraus"

    override fun voiceTest(): String = "Die Sprachausgabe ist aktiviert. Biegen Sie in 400 Metern rechts ab."

    override fun useLanes(side: LaneSide, count: Int): String {
        return if (count > 1) {
            val sideWordPl = when (side) { LaneSide.LEFT -> "linken"; LaneSide.RIGHT -> "rechten"; LaneSide.CENTER -> "mittleren" }
            "Benutzen Sie die $count $sideWordPl Spuren"
        } else {
            val sideWord = when (side) { LaneSide.LEFT -> "linke"; LaneSide.RIGHT -> "rechte"; LaneSide.CENTER -> "mittlere" }
            "Benutzen Sie die $sideWord Spur"
        }
    }

    // expandForSpeech is left as the interface default (identity) — German road names are read natively.

    private fun deNum(x: Double): String = x.toString().replace('.', ',')

    // Roundabout exit ordinal — feminine, agreeing with "die … Ausfahrt"; spelled out for the common
    // low counts a native driver hears, "N." otherwise.
    private fun deOrd(n: Int): String = when (n) {
        1 -> "erste"
        2 -> "zweite"
        3 -> "dritte"
        4 -> "vierte"
        5 -> "fünfte"
        6 -> "sechste"
        7 -> "siebte"
        8 -> "achte"
        9 -> "neunte"
        else -> "$n."
    }
}

object EsNavStrings : NavStrings {
    override fun ferry() = "Tome el ferri"
    override fun toTrackStart() = "Diríjase al inicio de la ruta"
    override fun backToTrack() = "Vuelva a la ruta"
    override fun trackStarted() = "Ruta iniciada."
    override fun trackLeft() = "Ha salido de la ruta."
    override fun trackFollowing() = "Siguiendo la ruta."
    override val locale: Locale = Locale("es", "ES")

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "a la izquierda"
        "right" -> "a la derecha"
        "slight left" -> "ligeramente a la izquierda"
        "slight right" -> "ligeramente a la derecha"
        "sharp left" -> "cerrado a la izquierda"
        "sharp right" -> "cerrado a la derecha"
        "straight" -> "recto"
        "uturn" -> "cambio de sentido"
        else -> ""
    }

    override fun exitSideWords(left: Boolean) = if (left) "a la izquierda" else "a la derecha"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val por = if (road != null) " por $road" else ""
        val hacia = when {
            dest != null -> " hacia $dest"
            road != null -> " por $road"
            else -> ""
        }
        // Merges/incorporations take "a"/"en dirección a", never "hacia".
        val incorp = when {
            dest != null -> " en dirección a $dest"
            road != null -> " a $road"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Circule por $road" else "Inicie su ruta"
            "arrive" -> "Ha llegado a su destino"
            "turn", "end of road" -> ("Gire $m").trim() + por
            "continue", "new name" -> if (m.isNotBlank() && m != "recto") ("Manténgase $m").trim() + por else "Continúe$por"
            "merge" -> "Incorpórese$incorp"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Tome el acceso a la derecha$hacia"
                mod?.contains("left") == true -> "Tome el acceso a la izquierda$hacia"
                else -> "Tome el acceso$hacia"
            }
            "off ramp" -> if (exitNo != null) "Tome la salida $exitNo$hacia" else "Tome la salida$hacia"
            "fork" -> ("Manténgase $m").trim() + hacia
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "En la rotonda, tome la $rbExit.ª salida$por" else "Incorpórese a la rotonda$por"
            "roundabout turn" -> ("En la rotonda, gire $m").trim() + por
            "uturn" -> "Haga un cambio de sentido$por"
            else -> if (m.isNotBlank()) ("Gire $m").trim() + por else "Continúe$por"
        }
    }

    // Spain is metric; the imperial branch is kept for parity. Spanish uses a decimal COMMA ("1,2 km").
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} pies"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 milla" else "${esNum(miles)} millas"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} metros"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 kilómetro" else "${esNum(km)} kilómetros"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "En $distancePhrase, $instruction"

    override fun arrived(): String = "Ha llegado"

    override fun destinationSide(left: Boolean): String = if (left) "Su destino está a la izquierda" else "Su destino está a la derecha"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "Su destino estará ${esStopSide(it)}" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Iniciando la navegación. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Ha llegado a $label" else "Ha llegado a su parada"

    private fun esStopSide(left: Boolean?) = when (left) { true -> "a su izquierda"; false -> "a su derecha"; null -> "más adelante" }

    override fun stopAhead(label: String, left: Boolean?): String =
        "${label.ifBlank { "Su parada" }} estará ${esStopSide(left)}"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, y luego " + stopAhead(label.ifBlank { "su parada" }, left)

    override fun intoLot(turnLeft: Boolean): String = "Gire a la ${if (turnLeft) "izquierda" else "derecha"} hacia el aparcamiento"

    override fun thenNext(instruction: String, next: String): String = "$instruction, y luego " + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Gire a la ${if (turnLeft) "izquierda" else "derecha"} hacia el aparcamiento, y luego ${label.ifBlank { "su parada" }} está ${esStopSide(left)}"

    override fun fasterRoute(firstInstruction: String): String = "Tomando la ruta más rápida. $firstInstruction"
    override fun rerouting(): String = "Recalculando la ruta"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Ruta más rápida disponible, ahorra alrededor de un minuto"
        else "Ruta más rápida disponible, ahorra unos $minutes minutos"
    override fun stopsNotIncluded(): String = "No se pudieron incluir tus paradas en esta ruta. Seguiré intentándolo."
    override fun leftYourRoute(): String = "Has dejado tu ruta. Tomo el camino más rápido."
    override fun destinationAhead(): String = "Tu destino estará más adelante"

    override fun voiceTest(): String = "La guía por voz está activada. Dentro de 400 metros, gire a la derecha."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "de la izquierda"; LaneSide.RIGHT -> "de la derecha"; LaneSide.CENTER -> "del centro" }
        return if (count > 1) "Use los $count carriles $sideWord" else "Use el carril $sideWord"
    }

    // expandForSpeech is left as the interface default (identity) — Spanish road names are read natively.

    private fun esNum(x: Double): String = x.toString().replace('.', ',')
}

object ItNavStrings : NavStrings {
    override fun ferry() = "Prendi il traghetto"
    override fun toTrackStart() = "Raggiungi l'inizio del percorso"
    override fun backToTrack() = "Torna sul percorso"
    override fun trackStarted() = "Percorso iniziato."
    override fun trackLeft() = "Hai lasciato il percorso."
    override fun trackFollowing() = "Stai seguendo il percorso."
    override val locale: Locale = Locale.ITALY

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "a sinistra"
        "right" -> "a destra"
        "slight left" -> "leggermente a sinistra"
        "slight right" -> "leggermente a destra"
        "sharp left" -> "a gomito a sinistra"
        "sharp right" -> "a gomito a destra"
        "straight" -> "dritto"
        "uturn" -> "inversione a U"
        else -> ""
    }

    // The bare feminine side NOUN ("la sinistra"/"la destra") for the keep/bear/fork frames,
    // where modWord's full adverbial ("a sinistra") would produce broken "Tieni la a sinistra".
    private fun sideNoun(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left", "slight left", "sharp left" -> "sinistra"
        "right", "slight right", "sharp right" -> "destra"
        else -> ""
    }

    override fun exitSideWords(left: Boolean) = if (left) "a sinistra" else "a destra"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val su = if (road != null) " su $road" else ""
        val verso = when {
            dest != null -> " verso $dest"
            road != null -> " su $road"
            else -> ""
        }
        val m = modWord(mod)
        val side = sideNoun(mod)
        return when (type) {
            "depart" -> if (road != null) "Parti su $road" else "Avvia il percorso"
            "arrive" -> "Sei arrivato a destinazione"
            "turn", "end of road" -> ("Svolta $m").trim() + su
            "continue", "new name" -> if (side.isNotBlank()) "Tieni la $side$su" else "Prosegui$su"
            "merge" -> "Immettiti$verso"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Prendi la rampa a destra$verso"
                mod?.contains("left") == true -> "Prendi la rampa a sinistra$verso"
                else -> "Prendi la rampa$verso"
            }
            "off ramp" -> if (exitNo != null) "Prendi l'uscita $exitNo$verso" else "Prendi l'uscita$verso"
            "fork" -> if (side.isNotBlank()) "Tieni la $side$verso" else "Prosegui$verso"
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "Alla rotatoria, prendi la ${rbExit}ª uscita$su" else "Immettiti nella rotatoria$su"
            "roundabout turn" -> ("Alla rotatoria, svolta $m").trim() + su
            "uturn" -> "Fai inversione a U$su"
            else -> if (m.isNotBlank()) ("Svolta $m").trim() + su else "Prosegui$su"
        }
    }

    // Italy is metric; the imperial branch is kept for parity. Italian uses a decimal COMMA ("1,2 km").
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} piedi"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 miglio" else "${itNum(miles)} miglia"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} metri"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 chilometro" else "${itNum(km)} chilometri"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "Tra $distancePhrase, $instruction"

    override fun arrived(): String = "Sei arrivato"

    override fun destinationSide(left: Boolean): String = if (left) "La tua destinazione è a sinistra" else "La tua destinazione è a destra"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "La tua destinazione sarà ${itStopSide(it)}" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Avvio della navigazione. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Sei arrivato a $label" else "Sei arrivato alla tua tappa"

    private fun itStopSide(left: Boolean?) = when (left) { true -> "sulla tua sinistra"; false -> "sulla tua destra"; null -> "più avanti" }

    override fun stopAhead(label: String, left: Boolean?): String =
        "${label.ifBlank { "La tua tappa" }} sarà ${itStopSide(left)}"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, poi " + stopAhead(label.ifBlank { "la tua tappa" }, left)

    override fun intoLot(turnLeft: Boolean): String = "Svolta a ${if (turnLeft) "sinistra" else "destra"} nel parcheggio"

    override fun thenNext(instruction: String, next: String): String = "$instruction, poi " + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Svolta a ${if (turnLeft) "sinistra" else "destra"} nel parcheggio, poi ${label.ifBlank { "la tua tappa" }} è ${itStopSide(left)}"

    override fun fasterRoute(firstInstruction: String): String = "Percorso più veloce. $firstInstruction"
    override fun rerouting(): String = "Ricalcolo del percorso"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Percorso più veloce disponibile, risparmi circa un minuto"
        else "Percorso più veloce disponibile, risparmi circa $minutes minuti"
    override fun stopsNotIncluded(): String = "Impossibile includere le tue tappe in questo percorso. Continuerò a provare."
    override fun leftYourRoute(): String = "Hai lasciato il tuo percorso. Prendo la strada più veloce."
    override fun destinationAhead(): String = "La tua destinazione sarà più avanti"

    override fun voiceTest(): String = "La guida vocale è attiva. Tra 400 metri, svolta a destra."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "di sinistra"; LaneSide.RIGHT -> "di destra"; LaneSide.CENTER -> "centrale" }
        return if (count > 1) "Usa le $count corsie $sideWord" else "Usa la corsia $sideWord"
    }

    // expandForSpeech is left as the interface default (identity) — Italian road names are read natively.

    private fun itNum(x: Double): String = x.toString().replace('.', ',')
}

/**
 * Portuguese (Brazil) — mirrors [FrNavStrings] structurally (note the word order: "à esquerda **na**
 * X", the modifier folded into the verb phrase, roundabout ordinals "2ª saída"). Road/dest names are
 * passed through untranslated. Brazil is metric and uses a decimal COMMA ("1,2 km").
 */
object PtPtNavStrings : NavStrings {
    override fun ferry() = "Apanhe o ferry"
    override fun toTrackStart() = "Dirija-se ao início do percurso"
    override fun backToTrack() = "Volte ao percurso"
    override fun trackStarted() = "Percurso iniciado."
    override fun trackLeft() = "Saiu do percurso."
    override fun trackFollowing() = "A seguir o percurso."
    override val locale: Locale = Locale("pt", "PT")

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "à esquerda"
        "right" -> "à direita"
        "slight left" -> "ligeiramente à esquerda"
        "slight right" -> "ligeiramente à direita"
        "sharp left" -> "acentuadamente à esquerda"
        "sharp right" -> "acentuadamente à direita"
        "straight" -> "em frente"
        "uturn" -> "meia-volta"
        else -> ""
    }

    override fun exitSideWords(left: Boolean) = if (left) "à esquerda" else "à direita"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val na = if (road != null) " na $road" else ""
        val sentido = when {
            dest != null -> " sentido $dest"
            road != null -> " na $road"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Siga pela $road" else "Inicie a sua rota"
            "arrive" -> "Você chegou ao seu destino"
            "turn", "end of road" -> ("Vire $m").trim() + na
            "continue", "new name" -> if (m.isNotBlank() && m != "em frente") ("Mantenha-se $m").trim() + na else "Continue$na"
            "merge" -> "Entre$sentido"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Siga pelo acesso à direita$sentido"
                mod?.contains("left") == true -> "Siga pelo acesso à esquerda$sentido"
                else -> "Siga no acesso$sentido"
            }
            "off ramp" -> if (exitNo != null) "Siga pela saída $exitNo$sentido" else "Siga pela saída$sentido"
            "fork" -> ("Mantenha-se $m").trim() + sentido
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "Na rotunda, siga pela ${rbExit}ª saída$na" else "Entre na rotunda$na"
            "roundabout turn" -> ("Na rotunda, vire $m").trim() + na
            "uturn" -> "Faça a inversão de marcha$na"
            else -> if (m.isNotBlank()) ("Vire $m").trim() + na else "Continue$na"
        }
    }

    // Portugal is metric; the imperial branch is kept for parity. Portuguese uses a decimal COMMA ("1,2 km").
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} pés"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 milha" else "${ptNum(miles)} milhas"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} metros"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 quilómetro" else "${ptNum(km)} quilómetros"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "Em $distancePhrase, $instruction"

    override fun arrived(): String = "Você chegou"

    override fun destinationSide(left: Boolean): String = if (left) "O seu destino fica à esquerda" else "O seu destino fica à direita"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "O seu destino estará ${ptStopSide(it)}" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "A iniciar a navegação. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Você chegou a $label" else "Você chegou à sua paragem"

    private fun ptStopSide(left: Boolean?) = when (left) { true -> "à sua esquerda"; false -> "à sua direita"; null -> "adiante" }

    override fun stopAhead(label: String, left: Boolean?): String =
        "${label.ifBlank { "A sua paragem" }} estará ${ptStopSide(left)}"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, depois " + stopAhead(label.ifBlank { "a sua paragem" }, left)

    override fun intoLot(turnLeft: Boolean): String = "Vire à ${if (turnLeft) "esquerda" else "direita"} no estacionamento"

    override fun thenNext(instruction: String, next: String): String = "$instruction, depois " + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Vire à ${if (turnLeft) "esquerda" else "direita"} no estacionamento, depois ${label.ifBlank { "a sua paragem" }} está ${ptStopSide(left)}"

    override fun fasterRoute(firstInstruction: String): String = "A selecionar a rota mais rápida. $firstInstruction"
    override fun rerouting(): String = "A recalcular a rota"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Rota mais rápida disponível, economiza cerca de um minuto"
        else "Rota mais rápida disponível, economiza cerca de $minutes minutos"
    override fun stopsNotIncluded(): String = "Não foi possível incluir as suas paragens nesta rota. Vou continuar a tentar."
    override fun leftYourRoute(): String = "Você saiu da sua rota. Vou pelo caminho mais rápido."
    override fun destinationAhead(): String = "O seu destino estará adiante"

    override fun voiceTest(): String = "A orientação por voz está ativada. Em 400 metros, vire à direita."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "à esquerda"; LaneSide.RIGHT -> "à direita"; LaneSide.CENTER -> "do meio" }
        return if (count > 1) "Use as $count faixas $sideWord" else "Use a faixa $sideWord"
    }

    // expandForSpeech is left as the interface default (identity): Portuguese road names are read natively.

    private fun ptNum(x: Double): String = x.toString().replace('.', ',')
}

object PtBrNavStrings : NavStrings {
    override fun ferry() = "Pegue a balsa"
    override fun toTrackStart() = "Siga até o início do percurso"
    override fun backToTrack() = "Volte ao percurso"
    override fun trackStarted() = "Percurso iniciado."
    override fun trackLeft() = "Você saiu do percurso."
    override fun trackFollowing() = "Seguindo o percurso."
    override val locale: Locale = Locale("pt", "BR")

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "à esquerda"
        "right" -> "à direita"
        "slight left" -> "levemente à esquerda"
        "slight right" -> "levemente à direita"
        "sharp left" -> "acentuadamente à esquerda"
        "sharp right" -> "acentuadamente à direita"
        "straight" -> "em frente"
        "uturn" -> "meia-volta"
        else -> ""
    }

    override fun exitSideWords(left: Boolean) = if (left) "à esquerda" else "à direita"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val na = if (road != null) " na $road" else ""
        val sentido = when {
            dest != null -> " sentido $dest"
            road != null -> " na $road"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Siga pela $road" else "Inicie sua rota"
            "arrive" -> "Você chegou ao seu destino"
            "turn", "end of road" -> ("Vire $m").trim() + na
            "continue", "new name" -> if (m.isNotBlank() && m != "em frente") ("Mantenha-se $m").trim() + na else "Continue$na"
            "merge" -> "Entre$sentido"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Pegue o acesso à direita$sentido"
                mod?.contains("left") == true -> "Pegue o acesso à esquerda$sentido"
                else -> "Pegue o acesso$sentido"
            }
            "off ramp" -> if (exitNo != null) "Pegue a saída $exitNo$sentido" else "Pegue a saída$sentido"
            "fork" -> ("Mantenha-se $m").trim() + sentido
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "Na rotatória, pegue a ${rbExit}ª saída$na" else "Entre na rotatória$na"
            "roundabout turn" -> ("Na rotatória, vire $m").trim() + na
            "uturn" -> "Faça o retorno$na"
            else -> if (m.isNotBlank()) ("Vire $m").trim() + na else "Continue$na"
        }
    }

    // Brazil is metric; the imperial branch is kept for parity. Portuguese uses a decimal COMMA ("1,2 km").
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} pés"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 milha" else "${ptNum(miles)} milhas"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} metros"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 quilômetro" else "${ptNum(km)} quilômetros"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "Em $distancePhrase, $instruction"

    override fun arrived(): String = "Você chegou"

    override fun destinationSide(left: Boolean): String = if (left) "Seu destino está à esquerda" else "Seu destino está à direita"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "Seu destino estará ${ptStopSide(it)}" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Iniciando a navegação. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Você chegou a $label" else "Você chegou à sua parada"

    private fun ptStopSide(left: Boolean?) = when (left) { true -> "à sua esquerda"; false -> "à sua direita"; null -> "adiante" }

    override fun stopAhead(label: String, left: Boolean?): String =
        "${label.ifBlank { "Sua parada" }} estará ${ptStopSide(left)}"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, depois " + stopAhead(label.ifBlank { "sua parada" }, left)

    override fun intoLot(turnLeft: Boolean): String = "Vire à ${if (turnLeft) "esquerda" else "direita"} no estacionamento"

    override fun thenNext(instruction: String, next: String): String = "$instruction, depois " + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Vire à ${if (turnLeft) "esquerda" else "direita"} no estacionamento, depois ${label.ifBlank { "sua parada" }} está ${ptStopSide(left)}"

    override fun fasterRoute(firstInstruction: String): String = "Pegando a rota mais rápida. $firstInstruction"
    override fun rerouting(): String = "Recalculando a rota"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Rota mais rápida disponível, economiza cerca de um minuto"
        else "Rota mais rápida disponível, economiza cerca de $minutes minutos"
    override fun stopsNotIncluded(): String = "Não foi possível incluir suas paradas nesta rota. Vou continuar tentando."
    override fun leftYourRoute(): String = "Você saiu da sua rota. Vou pelo caminho mais rápido."
    override fun destinationAhead(): String = "Seu destino estará adiante"

    override fun voiceTest(): String = "A orientação por voz está ativada. Em 400 metros, vire à direita."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "à esquerda"; LaneSide.RIGHT -> "à direita"; LaneSide.CENTER -> "do meio" }
        return if (count > 1) "Use as $count faixas $sideWord" else "Use a faixa $sideWord"
    }

    // expandForSpeech is left as the interface default (identity): Portuguese road names are read natively.

    private fun ptNum(x: Double): String = x.toString().replace('.', ',')
}

object NlNavStrings : NavStrings {
    override fun ferry() = "Neem de veerboot"
    override fun toTrackStart() = "Ga naar het begin van de route"
    override fun backToTrack() = "Ga terug naar de route"
    override fun trackStarted() = "Route gestart."
    override fun trackLeft() = "Route verlaten."
    override fun trackFollowing() = "U volgt de route."
    override val locale: Locale = Locale("nl", "NL")

    // Plain directional phrase — the verb is folded into each template (Dutch "afslaan" is separable),
    // so modWord must NOT carry a verb. Mirrors the French approach.
    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "links"
        "right" -> "rechts"
        "slight left" -> "schuin naar links"
        "slight right" -> "schuin naar rechts"
        "sharp left" -> "scherp naar links"
        "sharp right" -> "scherp naar rechts"
        "straight" -> "rechtdoor"
        "uturn" -> "keer om"
        else -> ""
    }

    override fun exitSideWords(left: Boolean) = if (left) "links" else "rechts"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        // Turning ONTO a road reads "... de <road> op" in Dutch ("Sla linksaf de Hoofdstraat op").
        val deOp = if (road != null) " de $road op" else ""
        // Continue/depart use "op <road>" (staying on / setting off on a road).
        val op = if (road != null) " op $road" else ""
        val richting = when {
            dest != null -> " richting $dest"
            road != null -> " op $road"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Vertrek op $road" else "Start uw route"
            "arrive" -> "U bent op uw bestemming aangekomen"
            "turn", "end of road" -> when (m) {
                "links" -> "Sla linksaf$deOp"
                "rechts" -> "Sla rechtsaf$deOp"
                "rechtdoor", "" -> "Ga rechtdoor$op"
                else -> "Ga $m$deOp"
            }
            "continue", "new name" -> when {
                m == "links" || m == "rechts" -> "Houd $m aan$op"
                m.isNotBlank() && m != "rechtdoor" -> "Ga $m$op"
                else -> "Ga rechtdoor$op"
            }
            "merge" -> "Voeg in$richting"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Neem de oprit rechts$richting"
                mod?.contains("left") == true -> "Neem de oprit links$richting"
                else -> "Neem de oprit$richting"
            }
            "off ramp" -> if (exitNo != null) "Neem afrit $exitNo$richting" else "Neem de afrit$richting"
            // Derive the SIDE from the full modWord — OSRM forks are almost always "slight left"/
            // "slight right" (→ "schuin naar links/rechts"), which the old exact match on
            // "links"/"rechts" missed, falling to a hardcoded "Houd links aan" — KEEP-LEFT guidance
            // at a keep-RIGHT freeway split (audit 2026-07-06, safety bug). endsWith covers the
            // plain/schuin/scherp forms; a straight fork says "Ga rechtdoor" instead of a made-up left.
            "fork" -> when {
                m.endsWith("links") -> "Houd links aan$richting"
                m.endsWith("rechts") -> "Houd rechts aan$richting"
                m == "rechtdoor" -> "Ga rechtdoor$richting"
                else -> "Houd links aan$richting"
            }
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "Neem op de rotonde de ${rbExit}e afslag$op" else "Ga de rotonde op$op"
            "roundabout turn" -> when (m) {
                "links" -> "Sla op de rotonde linksaf$deOp"
                "rechts" -> "Sla op de rotonde rechtsaf$deOp"
                else -> if (m.isNotBlank()) "Ga op de rotonde $m$deOp" else "Ga de rotonde op$op"
            }
            "uturn" -> "Keer om$op"
            else -> when (m) {
                "links" -> "Sla linksaf$deOp"
                "rechts" -> "Sla rechtsaf$deOp"
                "" , "rechtdoor" -> "Ga rechtdoor$op"
                else -> "Ga $m$deOp"
            }
        }
    }

    // Nederland is metrisch; de imperiale tak blijft voor pariteit. Nederlands gebruikt een decimale KOMMA ("1,2 km").
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} voet"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 mijl" else "${nlNum(miles)} mijl"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} meter"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 kilometer" else "${nlNum(km)} kilometer"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "Over $distancePhrase, $instruction"

    override fun arrived(): String = "U bent aangekomen"

    override fun destinationSide(left: Boolean): String = if (left) "Uw bestemming is aan de linkerkant" else "Uw bestemming is aan de rechterkant"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "Uw bestemming ligt ${nlStopSide(it)}" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Navigatie wordt gestart. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "U hebt $label bereikt" else "U hebt uw tussenstop bereikt"

    private fun nlStopSide(left: Boolean?) = when (left) { true -> "aan de linkerkant"; false -> "aan de rechterkant"; null -> "verderop" }

    override fun stopAhead(label: String, left: Boolean?): String =
        "${label.ifBlank { "Uw tussenstop" }} ligt ${nlStopSide(left)}"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, daarna ligt ${label.ifBlank { "uw tussenstop" }} ${nlStopSide(left)}"

    override fun intoLot(turnLeft: Boolean): String = "Sla ${if (turnLeft) "linksaf" else "rechtsaf"} de parkeerplaats op"

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Sla ${if (turnLeft) "linksaf" else "rechtsaf"} de parkeerplaats op, daarna ligt ${label.ifBlank { "uw tussenstop" }} ${nlStopSide(left)}"

    override fun fasterRoute(firstInstruction: String): String = "Snellere route gekozen. $firstInstruction"
    override fun rerouting(): String = "Route wordt opnieuw berekend"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Snellere route beschikbaar, bespaart ongeveer een minuut"
        else "Snellere route beschikbaar, bespaart ongeveer $minutes minuten"
    override fun stopsNotIncluded(): String = "Je tussenstops konden niet in deze route worden opgenomen. Ik blijf het proberen."
    override fun leftYourRoute(): String = "Je hebt je route verlaten. Ik neem de snelste weg."
    override fun destinationAhead(): String = "Je bestemming ligt verderop"

    override fun voiceTest(): String = "Gesproken navigatie staat aan. Sla over 400 meter rechtsaf."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "linker"; LaneSide.RIGHT -> "rechter"; LaneSide.CENTER -> "middelste" }
        return if (count > 1) "Gebruik de $count ${sideWord}rijstroken" else "Gebruik de ${sideWord}rijstrook"
    }

    // expandForSpeech blijft de interface-standaard (identiteit) — Nederlandse straatnamen worden natief voorgelezen.

    private fun nlNum(x: Double): String = x.toString().replace('.', ',')
}

object RuNavStrings : NavStrings {
    override fun ferry() = "Сядьте на паром"
    override fun toTrackStart() = "Двигайтесь к началу маршрута"
    override fun backToTrack() = "Вернитесь на маршрут"
    override fun trackStarted() = "Маршрут начат."
    override fun trackLeft() = "Вы покинули маршрут."
    override fun trackFollowing() = "Вы снова на маршруте."
    override val locale: Locale = Locale("ru", "RU")

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "налево"
        "right" -> "направо"
        "slight left" -> "левее"
        "slight right" -> "правее"
        "sharp left" -> "резко налево"
        "sharp right" -> "резко направо"
        "straight" -> "прямо"
        "uturn" -> "разворот"
        else -> ""
    }

    override fun exitSideWords(left: Boolean) = if (left) "слева" else "справа"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val na = if (road != null) " на $road" else ""
        val vStoronu = when {
            dest != null -> " в сторону $dest"
            road != null -> " на $road"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Начните движение по $road" else "Начните движение"
            "arrive" -> "Вы прибыли в пункт назначения"
            "turn", "end of road" -> ("Поверните $m").trim() + na
            "continue", "new name" -> if (m.isNotBlank() && m != "прямо") ("Держитесь $m").trim() + na else "Продолжайте движение$na"
            "merge" -> "Перестройтесь$vStoronu"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Выезжайте на автомагистраль справа$vStoronu"
                mod?.contains("left") == true -> "Выезжайте на автомагистраль слева$vStoronu"
                else -> "Выезжайте на автомагистраль$vStoronu"
            }
            "off ramp" -> if (exitNo != null) "Съезжайте на съезде $exitNo$vStoronu" else "Уходите на съезд$vStoronu"
            "fork" -> ("Держитесь $m").trim() + vStoronu
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "На кольце — ${rbOrdinal(rbExit)} съезд$na" else "Выезжайте на круговое движение$na"
            "roundabout turn" -> ("На кольце поверните $m").trim() + na
            "uturn" -> "Выполните разворот$na"
            else -> if (m.isNotBlank()) ("Поверните $m").trim() + na else "Продолжайте движение$na"
        }
    }

    // Russia is metric; the imperial branch is kept for parity. Russian uses a decimal COMMA ("1,2 км").
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) ruFeet((if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50))
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            ruMiles(miles)
        }
    } else {
        if (meters < 950) ruMeters((meters / 10).roundToInt() * 10)
        else {
            val km = (meters / 100).roundToInt() / 10.0
            ruKm(km)
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "Через $distancePhrase $instruction"

    override fun arrived(): String = "Вы на месте"

    override fun destinationSide(left: Boolean): String = if (left) "Пункт назначения слева" else "Пункт назначения справа"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "Пункт назначения будет ${ruStopSide(it)}" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Начинаю навигацию. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Вы прибыли в $label" else "Вы прибыли к остановке"

    private fun ruStopSide(left: Boolean?) = when (left) { true -> "слева"; false -> "справа"; null -> "впереди" }

    override fun stopAhead(label: String, left: Boolean?): String =
        "${label.ifBlank { "Остановка" }} будет ${ruStopSide(left)}"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, затем " + stopAhead(label.ifBlank { "остановка" }, left)

    override fun intoLot(turnLeft: Boolean): String = "Поверните ${if (turnLeft) "налево" else "направо"} на парковку"

    override fun thenNext(instruction: String, next: String): String = "$instruction, затем " + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Поверните ${if (turnLeft) "налево" else "направо"} на парковку, затем ${label.ifBlank { "остановка" }} будет ${ruStopSide(left)}"

    override fun fasterRoute(firstInstruction: String): String = "Перехожу на более быстрый маршрут. $firstInstruction"
    override fun rerouting(): String = "Перестроение маршрута"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Доступен более быстрый маршрут, экономия около минуты"
        else "Доступен более быстрый маршрут, экономия около $minutes минут"
    override fun stopsNotIncluded(): String = "Не удалось включить остановки в маршрут. Продолжаю попытки."
    override fun leftYourRoute(): String = "Вы съехали со своего маршрута. Веду самым быстрым путём."
    override fun destinationAhead(): String = "Пункт назначения будет впереди"

    override fun voiceTest(): String = "Голосовые подсказки включены. Через 400 метров поверните направо."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "левую"; LaneSide.RIGHT -> "правую"; LaneSide.CENTER -> "центральную" }
        return if (count > 1) {
            val sideWordPl = when (side) { LaneSide.LEFT -> "левые"; LaneSide.RIGHT -> "правые"; LaneSide.CENTER -> "центральные" }
            "Займите $count $sideWordPl ${lanePlural(count)}"
        } else {
            "Займите $sideWord полосу"
        }
    }

    // expandForSpeech is left as the interface default (identity) — Russian road names are read natively.

    // Russian ordinal for the roundabout exit, agreeing with masculine "съезд" ("первый/второй/…").
    // Falls back to the numeric "N-й" form beyond the common range.
    private fun rbOrdinal(n: Int): String = when (n) {
        1 -> "первый"
        2 -> "второй"
        3 -> "третий"
        4 -> "четвёртый"
        5 -> "пятый"
        6 -> "шестой"
        7 -> "седьмой"
        8 -> "восьмой"
        9 -> "девятый"
        10 -> "десятый"
        11 -> "одиннадцатый"
        12 -> "двенадцатый"
        else -> "$n-й"
    }

    // Russian decimal comma with a bare-integer shortcut ("2.0" → "2", "1.2" → "1,2").
    private fun ruNum(x: Double): String {
        val s = x.toString().replace('.', ',')
        return if (s.endsWith(",0")) s.dropLast(2) else s
    }

    // Russian noun pluralization: one / few (2-4) / many (0, 5-20, …).
    private fun pluralForm(n: Int): Int {
        val mod100 = n % 100
        val mod10 = n % 10
        return when {
            mod100 in 11..14 -> 2
            mod10 == 1 -> 0
            mod10 in 2..4 -> 1
            else -> 2
        }
    }

    private fun ruMeters(n: Int): String {
        val unit = when (pluralForm(n)) { 0 -> "метр"; 1 -> "метра"; else -> "метров" }
        return "$n $unit"
    }

    private fun ruFeet(n: Int): String {
        val unit = when (pluralForm(n)) { 0 -> "фут"; 1 -> "фута"; else -> "футов" }
        return "$n $unit"
    }

    // Whole km take full noun agreement; fractional km read genitive-singular ("1,2 километра").
    private fun ruKm(x: Double): String {
        val whole = x % 1.0 == 0.0
        return if (whole) {
            val n = x.toInt()
            val unit = when (pluralForm(n)) { 0 -> "километр"; 1 -> "километра"; else -> "километров" }
            "$n $unit"
        } else {
            "${ruNum(x)} километра"
        }
    }

    private fun ruMiles(x: Double): String {
        val whole = x % 1.0 == 0.0
        return if (whole) {
            val n = x.toInt()
            val unit = when (pluralForm(n)) { 0 -> "миля"; 1 -> "мили"; else -> "миль" }
            "$n $unit"
        } else {
            "${ruNum(x)} мили"
        }
    }

    private fun lanePlural(n: Int): String = when (pluralForm(n)) { 0 -> "полосу"; 1 -> "полосы"; else -> "полос" }
}

/**
 * Polish — mirrors [FrNavStrings] structurally. The modifier folds into the imperative verb
 * ("Skręć w lewo w X"); roundabout ordinals are "1. zjazdem / 2. zjazdem" (instrumental of "zjazd").
 * Road/dest names are passed through untranslated. Register is the Google-Maps-PL informal
 * 2nd-person imperative ("Skręć", "Jedź"). Number-noun agreement follows Polish rules (see [plUnit]).
 */
object PlNavStrings : NavStrings {
    override fun ferry() = "Wsiądź na prom"
    override fun toTrackStart() = "Jedź do początku trasy"
    override fun backToTrack() = "Wróć na trasę"
    override fun trackStarted() = "Trasa rozpoczęta."
    override fun trackLeft() = "Opuszczono trasę."
    override fun trackFollowing() = "Jedziesz trasą."
    override val locale: Locale = Locale("pl", "PL")

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "w lewo"
        "right" -> "w prawo"
        "slight left" -> "lekko w lewo"
        "slight right" -> "lekko w prawo"
        "sharp left" -> "ostro w lewo"
        "sharp right" -> "ostro w prawo"
        "straight" -> "prosto"
        "uturn" -> "zawróć"
        else -> ""
    }

    override fun exitSideWords(left: Boolean) = if (left) "po lewej" else "po prawej"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val w = if (road != null) " w $road" else ""
        val ku = when {
            dest != null -> " w kierunku $dest"
            road != null -> " w $road"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Jedź drogą $road" else "Rozpocznij trasę"
            "arrive" -> "Dojazd do celu"
            "turn", "end of road" -> ("Skręć $m").trim() + w
            "continue", "new name" -> if (m.isNotBlank() && m != "prosto") ("Trzymaj się $m").trim() + w else "Jedź dalej$w"
            "merge" -> "Włącz się do ruchu$ku"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Wjedź na łącznicę po prawej$ku"
                mod?.contains("left") == true -> "Wjedź na łącznicę po lewej$ku"
                else -> "Wjedź na łącznicę$ku"
            }
            "off ramp" -> if (exitNo != null) "Zjedź zjazdem $exitNo$ku" else "Zjedź zjazdem$ku"
            "fork" -> ("Trzymaj się $m").trim() + ku
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "Na rondzie zjedź ${rbExit}. zjazdem$w" else "Wjedź na rondo$w"
            "roundabout turn" -> ("Na rondzie skręć $m").trim() + w
            "uturn" -> "Zawróć$w"
            else -> if (m.isNotBlank()) ("Skręć $m").trim() + w else "Jedź dalej$w"
        }
    }

    // Poland is metric; the imperial branch is kept for parity. Polish uses a decimal COMMA ("1,2 km").
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} stóp"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 mila" else "${plNum(miles)} ${plUnit(miles, "mila", "mile", "mil", "mili")}"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} metrów"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 kilometr" else "${plNum(km)} ${plUnit(km, "kilometr", "kilometry", "kilometrów", "kilometra")}"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "Za $distancePhrase $instruction"

    override fun arrived(): String = "Dotarłeś do celu"

    override fun destinationSide(left: Boolean): String = if (left) "Cel znajduje się po lewej stronie" else "Cel znajduje się po prawej stronie"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "Cel podróży będzie ${plStopSide(it)}" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Rozpoczynam nawigację. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Dotarłeś do $label" else "Dotarłeś do przystanku"

    private fun plStopSide(left: Boolean?) = when (left) { true -> "po lewej stronie"; false -> "po prawej stronie"; null -> "przed tobą" }

    override fun stopAhead(label: String, left: Boolean?): String =
        "${label.ifBlank { "Przystanek" }} będzie ${plStopSide(left)}"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, a potem " + stopAhead(label.ifBlank { "przystanek" }, left)

    override fun intoLot(turnLeft: Boolean): String = "Skręć ${if (turnLeft) "w lewo" else "w prawo"} na parking"

    override fun thenNext(instruction: String, next: String): String = "$instruction, a potem " + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Skręć ${if (turnLeft) "w lewo" else "w prawo"} na parking, a potem ${label.ifBlank { "przystanek" }} będzie ${plStopSide(left)}"

    override fun fasterRoute(firstInstruction: String): String = "Wybieram szybszą trasę. $firstInstruction"
    override fun rerouting(): String = "Przeliczanie trasy"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Dostępna szybsza trasa, oszczędność około minuty"
        else "Dostępna szybsza trasa, oszczędność około $minutes minut"
    override fun stopsNotIncluded(): String = "Nie udało się uwzględnić przystanków na tej trasie. Będę próbować dalej."
    override fun leftYourRoute(): String = "Opuszczono twoją trasę. Wybieram najszybszą drogę."
    override fun destinationAhead(): String = "Cel podróży będzie przed tobą"

    override fun voiceTest(): String = "Nawigacja głosowa jest włączona. Za 400 metrów skręć w prawo."

    override fun useLanes(side: LaneSide, count: Int): String {
        val laneInst = when (side) { LaneSide.LEFT -> "lewym"; LaneSide.RIGHT -> "prawym"; LaneSide.CENTER -> "środkowym" }
        val lanesInst = when (side) { LaneSide.LEFT -> "lewymi"; LaneSide.RIGHT -> "prawymi"; LaneSide.CENTER -> "środkowymi" }
        return if (count > 1) "Jedź $count $lanesInst pasami" else "Jedź $laneInst pasem"
    }

    // expandForSpeech is left as the interface default (identity) — Polish road names are read natively.

    private fun plNum(x: Double): String = x.toString().replace('.', ',')

    /**
     * Polish quantity agreement. A decimal (fractional part ≠ 0) always takes the genitive-singular
     * [gsg] ("1,2 kilometra", "2,5 mili"). Whole numbers: 1 → [one]; 2–4 (but not 12–14) → [few];
     * everything else → [many] (genitive plural).
     */
    private fun plUnit(x: Double, one: String, few: String, many: String, gsg: String): String {
        if (x != kotlin.math.floor(x)) return gsg
        val n = x.toInt()
        val u = n % 10
        val t = n % 100
        return when {
            n == 1 -> one
            u in 2..4 && t !in 12..14 -> few
            else -> many
        }
    }
}

object SvNavStrings : NavStrings {
    override fun ferry() = "Ta färjan"
    override fun toTrackStart() = "Ta dig till början av rutten"
    override fun backToTrack() = "Återvänd till rutten"
    override fun trackStarted() = "Rutten har startat."
    override fun trackLeft() = "Du har lämnat rutten."
    override fun trackFollowing() = "Du följer rutten."
    override val locale: Locale = Locale("sv", "SE")

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "vänster"
        "right" -> "höger"
        "slight left" -> "svagt vänster"
        "slight right" -> "svagt höger"
        "sharp left" -> "skarpt vänster"
        "sharp right" -> "skarpt höger"
        "straight" -> "rakt fram"
        "uturn" -> "U-sväng"
        else -> ""
    }

    // Swedish ordinals: 1:a, 2:a, 3:e, 4:e … — Google Maps Sweden speaks them out
    // ("ta första/andra/tredje avfarten"), so give the small counts their word forms
    // and fall back to the "N:a/N:e" digit-ordinal for larger exit numbers.
    private fun svOrd(n: Int): String = when (n) {
        1 -> "första"
        2 -> "andra"
        3 -> "tredje"
        4 -> "fjärde"
        5 -> "femte"
        6 -> "sjätte"
        7 -> "sjunde"
        8 -> "åttonde"
        9 -> "nionde"
        10 -> "tionde"
        else -> if (n % 100 in 1..2) "$n:a" else "$n:e"
    }

    override fun exitSideWords(left: Boolean) = if (left) "till vänster" else "till höger"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val pa = if (road != null) " in på $road" else ""
        val mot = when {
            dest != null -> " mot $dest"
            road != null -> " in på $road"
            else -> ""
        }
        // A merge/ramp connects TO a road or heads TOWARD a sign — "till"/"mot", never "in på".
        val till = when {
            dest != null -> " mot $dest"
            road != null -> " till $road"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Kör ut på $road" else "Starta rutten"
            "arrive" -> "Du är framme vid din destination"
            "turn", "end of road" -> ("Sväng $m").trim() + pa
            "continue", "new name" -> if (m.isNotBlank() && m != "rakt fram") ("Håll $m").trim() + pa else "Fortsätt$pa"
            "merge" -> "Anslut$till"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Ta påfarten till höger$till"
                mod?.contains("left") == true -> "Ta påfarten till vänster$till"
                else -> "Ta påfarten$till"
            }
            "off ramp" -> if (exitNo != null) "Ta avfart $exitNo$mot" else "Ta avfarten$mot"
            "fork" -> ("Håll $m").trim() + mot
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "Ta ${svOrd(rbExit)} avfarten i rondellen$pa" else "Kör in i rondellen$pa"
            "roundabout turn" -> ("Sväng $m i rondellen").trim() + pa
            "uturn" -> "Gör en U-sväng$pa"
            else -> if (m.isNotBlank()) ("Sväng $m").trim() + pa else "Fortsätt$pa"
        }
    }

    // Sweden is metric; the imperial branch is kept for parity. Swedish uses a decimal COMMA ("1,2 km").
    // NB "mil" in Swedish is the 10 km Scandinavian mile, so an English mile is disambiguated as
    // "engelsk mil"; "mil" is invariant in the plural ("två engelska mil").
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} fot"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 engelsk mil" else "${svNum(miles)} engelska mil"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} meter"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 kilometer" else "${svNum(km)} kilometer"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "Om $distancePhrase, $instruction"

    override fun arrived(): String = "Du är framme"

    override fun destinationSide(left: Boolean): String = if (left) "Din destination är till vänster" else "Din destination är till höger"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "Din destination ligger ${svStopSide(it)}" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Startar navigeringen. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Du är framme vid $label" else "Du är framme vid ditt stopp"

    private fun svStopSide(left: Boolean?) = when (left) { true -> "till vänster"; false -> "till höger"; null -> "framför dig" }

    override fun stopAhead(label: String, left: Boolean?): String =
        "${label.ifBlank { "Ditt stopp" }} ligger ${svStopSide(left)}"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, sedan ligger ${label.ifBlank { "ditt stopp" }} ${svStopSide(left)}"

    override fun intoLot(turnLeft: Boolean): String = "Sväng ${if (turnLeft) "vänster" else "höger"} in på parkeringen"

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Sväng ${if (turnLeft) "vänster" else "höger"} in på parkeringen, sedan ligger ${label.ifBlank { "ditt stopp" }} ${svStopSide(left)}"

    override fun fasterRoute(firstInstruction: String): String = "Byter till en snabbare rutt. $firstInstruction"
    override fun rerouting(): String = "Räknar om rutten"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Snabbare rutt tillgänglig, sparar cirka en minut"
        else "Snabbare rutt tillgänglig, sparar cirka $minutes minuter"
    override fun stopsNotIncluded(): String = "Kunde inte ta med dina stopp på denna rutt. Jag fortsätter försöka."
    override fun leftYourRoute(): String = "Du har lämnat din rutt. Jag tar den snabbaste vägen."
    override fun destinationAhead(): String = "Din destination ligger framför dig"

    override fun voiceTest(): String = "Röstvägledningen är på. Om 400 meter, sväng höger."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "vänstra"; LaneSide.RIGHT -> "högra"; LaneSide.CENTER -> "mittersta" }
        return if (count > 1) "Använd de $count $sideWord filerna" else "Använd den $sideWord filen"
    }

    // expandForSpeech is left as the interface default (identity) — Swedish road names are read natively.

    private fun svNum(x: Double): String = x.toString().replace('.', ',')
}

object UkNavStrings : NavStrings {
    override fun ferry() = "Сядьте на пором"
    override fun toTrackStart() = "Рухайтеся до початку маршруту"
    override fun backToTrack() = "Поверніться на маршрут"
    override fun trackStarted() = "Маршрут розпочато."
    override fun trackLeft() = "Ви залишили маршрут."
    override fun trackFollowing() = "Ви знову на маршруті."
    override val locale: Locale = Locale("uk", "UA")

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "ліворуч"
        "right" -> "праворуч"
        "slight left" -> "трохи ліворуч"
        "slight right" -> "трохи праворуч"
        "sharp left" -> "різко ліворуч"
        "sharp right" -> "різко праворуч"
        "straight" -> "прямо"
        "uturn" -> "у зворотному напрямку"
        else -> ""
    }

    // For "keep"/"bear" maneuvers Ukrainian nav uses comparative forms: правіше/лівіше.
    private fun keepWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left", "slight left", "sharp left" -> "ліворуч"
        "right", "slight right", "sharp right" -> "праворуч"
        else -> ""
    }

    override fun exitSideWords(left: Boolean) = if (left) "ліворуч" else "праворуч"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val na = if (road != null) " на $road" else ""
        val vers = when {
            dest != null -> " у напрямку $dest"
            road != null -> " на $road"
            else -> ""
        }
        val m = modWord(mod)
        val keep = keepWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Рушайте по $road" else "Почніть маршрут"
            "arrive" -> "Ви прибули до пункту призначення"
            "turn", "end of road" -> ("Поверніть $m").trim() + na
            "continue", "new name" -> if (keep.isNotBlank()) "Тримайтеся $keep$na" else "Продовжуйте рух$na"
            "merge" -> "Приєднайтеся до потоку$vers"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Виїжджайте на з'їзд праворуч$vers"
                mod?.contains("left") == true -> "Виїжджайте на з'їзд ліворуч$vers"
                else -> "Виїжджайте на з'їзд$vers"
            }
            "off ramp" -> if (exitNo != null) "З'їжджайте на з'їзд $exitNo$vers" else "З'їжджайте зі з'їзду$vers"
            "fork" -> if (keep.isNotBlank()) "Тримайтеся $keep$vers" else "Продовжуйте рух$vers"
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "На кільцевій розв'язці зверніть на ${rbExit}-й з'їзд$na" else "В'їжджайте на кільцеву розв'язку$na"
            "roundabout turn" -> ("На кільцевій розв'язці поверніть $m").trim() + na
            "uturn" -> "Розверніться$na"
            else -> if (m.isNotBlank()) ("Поверніть $m").trim() + na else "Продовжуйте рух$na"
        }
    }

    // Ukraine is metric; the imperial branch is kept for parity. Ukrainian uses a decimal COMMA ("1,2 км").
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} футів"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            "${ukNum(miles)} ${ukPlural(miles, "миля", "милі", "миль", "милі")}"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} метрів"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            "${ukNum(km)} ${ukPlural(km, "кілометр", "кілометри", "кілометрів", "кілометра")}"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "Через $distancePhrase $instruction"

    override fun arrived(): String = "Ви прибули"

    override fun destinationSide(left: Boolean): String = if (left) "Пункт призначення ліворуч" else "Пункт призначення праворуч"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "Пункт призначення буде ${ukStopSide(it)}" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Починаємо навігацію. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Ви прибули до $label" else "Ви прибули до зупинки"

    private fun ukStopSide(left: Boolean?) = when (left) { true -> "ліворуч"; false -> "праворуч"; null -> "попереду" }

    override fun stopAhead(label: String, left: Boolean?): String =
        "${label.ifBlank { "Зупинка" }} буде ${ukStopSide(left)}"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, потім " + stopAhead(label.ifBlank { "зупинка" }, left)

    override fun intoLot(turnLeft: Boolean): String = "Поверніть ${if (turnLeft) "ліворуч" else "праворуч"} на парковку"

    override fun thenNext(instruction: String, next: String): String = "$instruction, потім " + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Поверніть ${if (turnLeft) "ліворуч" else "праворуч"} на парковку, потім ${label.ifBlank { "зупинка" }} буде ${ukStopSide(left)}"

    override fun fasterRoute(firstInstruction: String): String = "Переходимо на швидший маршрут. $firstInstruction"
    override fun rerouting(): String = "Перебудова маршруту"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Доступний швидший маршрут, економія близько хвилини"
        else "Доступний швидший маршрут, економія близько $minutes хвилин"
    override fun stopsNotIncluded(): String = "Не вдалося включити зупинки в маршрут. Продовжую спроби."
    override fun leftYourRoute(): String = "Ви з'їхали зі свого маршруту. Веду найшвидшим шляхом."
    override fun destinationAhead(): String = "Пункт призначення буде попереду"

    override fun voiceTest(): String = "Голосові підказки увімкнено. Через 400 метрів поверніть праворуч."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "лівою"; LaneSide.RIGHT -> "правою"; LaneSide.CENTER -> "центральною" }
        val sideWordPl = when (side) { LaneSide.LEFT -> "лівими"; LaneSide.RIGHT -> "правими"; LaneSide.CENTER -> "центральними" }
        return if (count > 1) "Рухайтеся $count $sideWordPl смугами" else "Рухайтеся $sideWord смугою"
    }

    // expandForSpeech is left as the interface default (identity) — Ukrainian road names are read natively.

    private fun ukNum(x: Double): String {
        val s = if (x == x.toLong().toDouble()) x.toLong().toString() else x.toString()
        return s.replace('.', ',')
    }

    // Ukrainian 3-form plural: one / few (2-4) / many (0, 5-20, …). Non-integers (decimals) take
    // the genitive-singular "few" form — spoken "1,2 кілометра", "5,5 милі".
    // 4th param = the GENITIVE-SINGULAR form for fractional values ("1,2 кілометрА"), the same
    // 4-form shape as plUnit — the old 3-form version returned the nominative-plural `few`
    // ("кілометри") for decimals, which is wrong Ukrainian (audit 2026-07-06; RU/PL had it right).
    private fun ukPlural(x: Double, one: String, few: String, many: String, gsg: String): String {
        if (x != x.toLong().toDouble()) return gsg
        val n = x.toLong()
        val mod100 = (n % 100).toInt()
        val mod10 = (n % 10).toInt()
        return when {
            mod100 in 11..14 -> many
            mod10 == 1 -> one
            mod10 in 2..4 -> few
            else -> many
        }
    }
}


/**
 * Simplified Chinese (Mandarin) — phrasing follows Google Maps' zh-CN guidance style
 * ("500 米后，向左转，进入中山路"). Road/dest names pass through untranslated.
 */
object ZhNavStrings : NavStrings {
    override val speechCps: Double get() = cjkSpeechCps()
    override fun ferry() = "乘坐渡轮"
    override fun toTrackStart() = "前往路线起点"
    override fun backToTrack() = "返回路线"
    override fun trackStarted() = "路线已开始。"
    override fun trackLeft() = "已离开路线。"
    override fun trackFollowing() = "正在沿路线行驶。"
    override val locale: Locale = Locale.SIMPLIFIED_CHINESE

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "向左转"
        "right" -> "向右转"
        "slight left" -> "稍向左转"
        "slight right" -> "稍向右转"
        "sharp left" -> "向左急转"
        "sharp right" -> "向右急转"
        "straight" -> "直行"
        "uturn" -> "掉头"
        else -> ""
    }

    private fun sideWord(mod: String?): String = when {
        (mod ?: "").contains("left") -> "靠左"
        (mod ?: "").contains("right") -> "靠右"
        else -> ""
    }

    override fun exitSide(instruction: String, left: Boolean): String =
        if (instruction.startsWith("从左侧") || instruction.startsWith("从右侧") || !instruction.startsWith("从") || !instruction.contains("出口驶出")) instruction
        else "从" + (if (left) "左侧" else "右侧") + instruction.substring(1)

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val onto = if (road != null) "，进入$road" else ""
        val toward = when {
            dest != null -> "，前往$dest"
            road != null -> "，进入$road"
            else -> ""
        }
        val m = modWord(mod)
        val side = sideWord(mod)
        return when (type) {
            "depart" -> if (road != null) "沿${road}出发" else "开始行程"
            "arrive" -> "到达目的地"
            "turn", "end of road" -> (m.ifBlank { "转弯" }) + onto
            "continue", "new name" -> if (side.isNotBlank() && m != "直行") "${side}行驶$onto" else "继续直行$onto"
            "merge" -> "并入道路$toward"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "靠右走匝道$toward"
                mod?.contains("left") == true -> "靠左走匝道$toward"
                else -> "走匝道$toward"
            }
            "off ramp" -> if (exitNo != null) "从 $exitNo 号出口驶出$toward" else "从出口驶出$toward"
            "fork" -> "在岔路口${side.ifBlank { "直行" }}$toward"
            "roundabout", "rotary", "exit roundabout", "exit rotary" ->
                if (rbExit != null) "进入环岛，从第 $rbExit 个出口驶出$onto" else "进入环岛$onto"
            "roundabout turn" -> "在环岛${m.ifBlank { "转弯" }}$onto"
            "uturn" -> "掉头$onto"
            else -> if (m.isNotBlank()) m + onto else "继续直行$onto"
        }
    }

    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} 英尺"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 英里" else "$miles 英里"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} 米"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 公里" else "$km 公里"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "${distancePhrase}后，$instruction"

    override fun arrived(): String = "您已到达目的地"

    override fun destinationSide(left: Boolean): String = if (left) "目的地在左侧" else "目的地在右侧"
    override fun destinationWillBe(left: Boolean?): String = left?.let { if (it) "目的地在左侧" else "目的地在右侧" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "开始导航。$firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "已到达$label" else "已到达途经点"

    override fun stopAhead(label: String, left: Boolean?): String {
        val who = label.ifBlank { "途经点" }
        return when (left) { true -> "${who}在左侧"; false -> "${who}在右侧"; null -> "${who}就在前方" }
    }

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "${instruction}，然后" + stopAhead(label, left)

    override fun intoLot(turnLeft: Boolean): String = "${if (turnLeft) "向左转" else "向右转"}进入停车场"

    override fun thenNext(instruction: String, next: String): String = "$instruction，然后" + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "${if (turnLeft) "向左转" else "向右转"}进入停车场，然后" + stopAhead(label, left)

    override fun fasterRoute(firstInstruction: String): String = "已切换到更快的路线。$firstInstruction"
    override fun rerouting(): String = "正在重新规划路线"
    override fun fasterRouteAvailable(minutes: Int): String = "发现更快的路线，约可节省 $minutes 分钟"
    override fun stopsNotIncluded(): String = "无法在此路线中包含您的途经点，将继续尝试。"
    override fun leftYourRoute(): String = "您已离开自己的路线，将按最快路线行驶。"
    override fun destinationAhead(): String = "目的地就在前方"

    override fun voiceTest(): String = "语音导航已开启。400 米后，向右转。"

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "左侧"; LaneSide.RIGHT -> "右侧"; LaneSide.CENTER -> "中间" }
        return if (count > 1) "请走$sideWord $count 条车道" else "请走${sideWord}车道"
    }

    override fun useLanesToDo(side: LaneSide, count: Int, instruction: String): String =
        useLanes(side, count) + "，" + instruction

    // expandForSpeech stays the interface default (identity) — road names are read natively.
}

/**
 * Traditional Chinese, Taiwan wording (issue #55) — 迴轉 not 掉頭-北方 mixes, 公尺 not 米,
 * 圓環 not 环岛. Shares the "zh" spoken-voice pairing with [ZhNavStrings] (a Mandarin voice
 * reads both scripts). Road/dest names pass through untranslated.
 */
object ZhTwNavStrings : NavStrings {
    override val speechCps: Double get() = cjkSpeechCps()
    override fun ferry() = "搭乘渡輪"
    override fun toTrackStart() = "前往路線起點"
    override fun backToTrack() = "返回路線"
    override fun trackStarted() = "路線已開始。"
    override fun trackLeft() = "已離開路線。"
    override fun trackFollowing() = "正在沿路線前進。"
    override val locale: Locale = Locale.TAIWAN

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "向左轉"
        "right" -> "向右轉"
        "slight left" -> "稍向左轉"
        "slight right" -> "稍向右轉"
        "sharp left" -> "向左急轉"
        "sharp right" -> "向右急轉"
        "straight" -> "直行"
        "uturn" -> "迴轉"
        else -> ""
    }

    private fun sideWord(mod: String?): String = when {
        (mod ?: "").contains("left") -> "靠左"
        (mod ?: "").contains("right") -> "靠右"
        else -> ""
    }

    override fun exitSide(instruction: String, left: Boolean): String =
        if (instruction.startsWith("從左側") || instruction.startsWith("從右側") || !instruction.startsWith("從") || !instruction.contains("出口駛出")) instruction
        else "從" + (if (left) "左側" else "右側") + instruction.substring(1)

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val onto = if (road != null) "，進入$road" else ""
        val toward = when {
            dest != null -> "，前往$dest"
            road != null -> "，進入$road"
            else -> ""
        }
        val m = modWord(mod)
        val side = sideWord(mod)
        return when (type) {
            "depart" -> if (road != null) "沿${road}出發" else "開始行程"
            "arrive" -> "到達目的地"
            "turn", "end of road" -> (m.ifBlank { "轉彎" }) + onto
            "continue", "new name" -> if (side.isNotBlank() && m != "直行") "${side}行駛$onto" else "繼續直行$onto"
            "merge" -> "匯入道路$toward"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "靠右走匝道$toward"
                mod?.contains("left") == true -> "靠左走匝道$toward"
                else -> "走匝道$toward"
            }
            "off ramp" -> if (exitNo != null) "從 $exitNo 號出口駛出$toward" else "從出口駛出$toward"
            "fork" -> "在岔路口${side.ifBlank { "直行" }}$toward"
            "roundabout", "rotary", "exit roundabout", "exit rotary" ->
                if (rbExit != null) "進入圓環，從第 $rbExit 個出口駛出$onto" else "進入圓環$onto"
            "roundabout turn" -> "在圓環${m.ifBlank { "轉彎" }}$onto"
            "uturn" -> "迴轉$onto"
            else -> if (m.isNotBlank()) m + onto else "繼續直行$onto"
        }
    }

    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} 英尺"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 英里" else "$miles 英里"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} 公尺"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 公里" else "$km 公里"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "${distancePhrase}後，$instruction"

    override fun arrived(): String = "您已到達目的地"

    override fun destinationSide(left: Boolean): String = if (left) "目的地在左側" else "目的地在右側"
    override fun destinationWillBe(left: Boolean?): String = left?.let { if (it) "目的地在左側" else "目的地在右側" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "開始導航。$firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "已到達$label" else "已到達途經點"

    override fun stopAhead(label: String, left: Boolean?): String {
        val who = label.ifBlank { "途經點" }
        return when (left) { true -> "${who}在左側"; false -> "${who}在右側"; null -> "${who}就在前方" }
    }

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "${instruction}，然後" + stopAhead(label, left)

    override fun intoLot(turnLeft: Boolean): String = "${if (turnLeft) "向左轉" else "向右轉"}進入停車場"

    override fun thenNext(instruction: String, next: String): String = "$instruction，然後" + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "${if (turnLeft) "向左轉" else "向右轉"}進入停車場，然後" + stopAhead(label, left)

    override fun fasterRoute(firstInstruction: String): String = "已切換到更快的路線。$firstInstruction"
    override fun rerouting(): String = "正在重新規劃路線"
    override fun fasterRouteAvailable(minutes: Int): String = "找到更快的路線，約可節省 $minutes 分鐘"
    override fun stopsNotIncluded(): String = "無法在此路線中包含您的途經點，將繼續嘗試。"
    override fun leftYourRoute(): String = "您已離開自己的路線，將按最快路線行駛。"
    override fun destinationAhead(): String = "目的地就在前方"

    override fun voiceTest(): String = "語音導航已開啟。400 公尺後，向右轉。"

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "左側"; LaneSide.RIGHT -> "右側"; LaneSide.CENTER -> "中間" }
        return if (count > 1) "請走$sideWord $count 條車道" else "請走${sideWord}車道"
    }

    override fun useLanesToDo(side: LaneSide, count: Int, instruction: String): String =
        useLanes(side, count) + "，" + instruction

    // expandForSpeech stays the interface default (identity) — road names are read natively.
}

/**
 * Japanese — Google-Maps-style guidance ("500 メートル先、左方向です" register, imperative-neutral
 * です/ます). No Piper voice exists for Japanese yet, so spoken guidance routes through the
 * system TTS fallback in VoiceGuide; these strings also feed the banner. Road/dest names pass
 * through untranslated.
 */
object JaNavStrings : NavStrings {
    override val speechCps: Double get() = cjkSpeechCps()
    override fun ferry() = "フェリーに乗ります"
    override fun toTrackStart() = "ルートの始点に向かってください"
    override fun backToTrack() = "ルートに戻ってください"
    override fun trackStarted() = "ルートを開始しました。"
    override fun trackLeft() = "ルートから外れました。"
    override fun trackFollowing() = "ルートに戻りました。"
    override val locale: Locale = Locale.JAPAN

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "左"
        "right" -> "右"
        "slight left" -> "斜め左"
        "slight right" -> "斜め右"
        "sharp left" -> "大きく左"
        "sharp right" -> "大きく右"
        "straight" -> "直進"
        "uturn" -> "Uターン"
        else -> ""
    }

    override fun exitSide(instruction: String, left: Boolean): String =
        if (!instruction.startsWith("出口") || !instruction.contains("を出ます")) instruction
        else (if (left) "左側の" else "右側の") + instruction

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val onto = if (road != null) "、$road に入ります" else ""
        val toward = when {
            dest != null -> "、$dest 方面へ進みます"
            road != null -> "、$road に入ります"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "$road から出発します" else "ルートを開始します"
            "arrive" -> "目的地に到着"
            "turn", "end of road" -> if (m.isNotBlank() && m != "直進") "${m}に曲がります$onto" else "直進します$onto"
            "continue", "new name" -> if (m.isNotBlank() && m != "直進") "${m}方向に進みます$onto" else if (road != null) "$road を直進します" else "直進します"
            "merge" -> "合流します$toward"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "右側のランプに入ります$toward"
                mod?.contains("left") == true -> "左側のランプに入ります$toward"
                else -> "ランプに入ります$toward"
            }
            "off ramp" -> if (exitNo != null) "出口 $exitNo を出ます$toward" else "出口を出ます$toward"
            "fork" -> if (m.isNotBlank()) "分岐を${m}方向へ進みます$toward" else "分岐を直進します$toward"
            "roundabout", "rotary", "exit roundabout", "exit rotary" ->
                if (rbExit != null) "ラウンドアバウトで $rbExit 番目の出口を出ます$onto" else "ラウンドアバウトに入ります$onto"
            "roundabout turn" -> if (m.isNotBlank()) "ラウンドアバウトで${m}に曲がります$onto" else "ラウンドアバウトを直進します$onto"
            "uturn" -> "Uターンします$onto"
            else -> if (m.isNotBlank()) "${m}に曲がります$onto" else "直進します$onto"
        }
    }

    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} フィート"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 マイル" else "$miles マイル"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} メートル"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 キロメートル" else "$km キロメートル"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "${distancePhrase}先、$instruction"

    override fun arrived(): String = "目的地に到着しました"

    override fun destinationSide(left: Boolean): String = if (left) "目的地は左側です" else "目的地は右側です"
    override fun destinationWillBe(left: Boolean?): String = left?.let { if (it) "目的地は左側です" else "目的地は右側です" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "ナビを開始します。$firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "$label に到着しました" else "経由地に到着しました"

    override fun stopAhead(label: String, left: Boolean?): String {
        val who = label.ifBlank { "経由地" }
        return when (left) { true -> "${who}は左側です"; false -> "${who}は右側です"; null -> "${who}はこの先です" }
    }

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "${instruction}。その先、" + stopAhead(label, left)

    override fun intoLot(turnLeft: Boolean): String = "${if (turnLeft) "左" else "右"}に曲がって駐車場に入ります"

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "${if (turnLeft) "左" else "右"}に曲がって駐車場に入ると、" + stopAhead(label, left)

    override fun fasterRoute(firstInstruction: String): String = "より速いルートに切り替えます。$firstInstruction"
    override fun rerouting(): String = "ルートを再検索しています"
    override fun fasterRouteAvailable(minutes: Int): String = "より速いルートが見つかりました。約 $minutes 分短縮できます"
    override fun stopsNotIncluded(): String = "このルートに経由地を含められませんでした。引き続き試します。"
    override fun leftYourRoute(): String = "保存したルートを外れました。最速のルートで案内します。"
    override fun destinationAhead(): String = "この先に目的地があります"

    override fun voiceTest(): String = "音声案内が有効です。400 メートル先、右方向です。"

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "左側"; LaneSide.RIGHT -> "右側"; LaneSide.CENTER -> "中央" }
        return if (count > 1) "${sideWord}の $count 車線を進んでください" else "${sideWord}の車線を進んでください"
    }

    override fun useLanesToDo(side: LaneSide, count: Int, instruction: String): String =
        useLanes(side, count) + "。" + instruction

    // expandForSpeech stays the interface default (identity) — road names are read natively.
}

/**
 * Hebrew (עברית) — RTL. Spoken/banner nav text uses masculine-singular imperatives, the register
 * Israeli drivers hear from Waze/Google Maps ("פנה ימינה", "המשך ישר"). Road/dest NAMES are DATA and
 * never translated; the templates only decide the word ORDER around them ("פנה שמאלה אל <רחוב>").
 * Metric only in practice, but the imperial branch is kept for parity.
 */
object HeNavStrings : NavStrings {
    override fun ferry() = "עלה על המעבורת"
    override fun toTrackStart() = "סע אל תחילת המסלול"
    override fun backToTrack() = "חזור אל המסלול"
    override fun trackStarted() = "המסלול התחיל."
    override fun trackLeft() = "יצאת מהמסלול."
    override fun trackFollowing() = "ממשיך במסלול."
    override val locale: Locale = Locale("he", "IL")

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "שמאלה"
        "right" -> "ימינה"
        "slight left" -> "קלות שמאלה"
        "slight right" -> "קלות ימינה"
        "sharp left" -> "בחדות שמאלה"
        "sharp right" -> "בחדות ימינה"
        "straight" -> "ישר"
        "uturn" -> "פניית פרסה"
        else -> ""
    }

    // Feminine ordinals for roundabout exits ("ביציאה השלישית"); falls back to "ה-N".
    private fun exitOrdinal(n: Int): String = when (n) {
        1 -> "הראשונה"; 2 -> "השנייה"; 3 -> "השלישית"; 4 -> "הרביעית"
        5 -> "החמישית"; 6 -> "השישית"; 7 -> "השביעית"; 8 -> "השמינית"
        else -> "ה-$n"
    }

    override fun exitSideWords(left: Boolean) = if (left) "משמאל" else "מימין"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val onto = if (road != null) " אל $road" else ""
        val toward = when {
            dest != null -> " לכיוון $dest"
            road != null -> " אל $road"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "צא לדרך על $road" else "התחל את המסלול"
            "arrive" -> "הגעת ליעד"
            "turn", "end of road" -> ("פנה $m").trim() + onto
            "continue", "new name" -> if (m.isNotBlank() && m != "ישר") ("סטה $m").trim() + onto else "המשך$onto"
            "merge" -> "השתלב$toward"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "עלה ברמפה מימין$toward"
                mod?.contains("left") == true -> "עלה ברמפה משמאל$toward"
                else -> "עלה ברמפה$toward"
            }
            "off ramp" -> if (exitNo != null) "צא ביציאה $exitNo$toward" else "צא ביציאה$toward"
            "fork" -> ("היצמד $m").trim() + toward
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "בכיכר, צא ביציאה ${exitOrdinal(rbExit)}$onto" else "היכנס לכיכר$onto"
            "roundabout turn" -> ("בכיכר, פנה $m").trim() + onto
            "uturn" -> "בצע פניית פרסה$onto"
            else -> if (m.isNotBlank()) ("פנה $m").trim() + onto else "המשך$onto"
        }
    }

    // Israel is metric; the imperial branch is kept for parity. Colloquial nav register keeps the unit
    // singular after a number ("300 מטר", "2 קילומטר"), as Waze/Google Maps Hebrew speak it.
    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} רגל"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "מייל" else "$miles מייל"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} מטר"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "קילומטר" else "$km קילומטר"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "בעוד $distancePhrase, $instruction"

    override fun arrived(): String = "הגעת"

    override fun destinationSide(left: Boolean): String = if (left) "היעד שלך מצד שמאל" else "היעד שלך מצד ימין"
    override fun destinationWillBe(left: Boolean?): String = left?.let { if (it) "היעד שלך יהיה מצד שמאל" else "היעד שלך יהיה מצד ימין" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "מתחיל ניווט. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "הגעת ל$label" else "הגעת לעצירה שלך"

    override fun stopAhead(label: String, left: Boolean?): String {
        val side = when (left) { true -> "מצד שמאל"; false -> "מצד ימין"; null -> "לפניך" }
        return if (label.isNotBlank()) "$label יהיה $side" else "העצירה שלך תהיה $side"
    }

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, ואז " + stopAhead(label, left)

    override fun intoLot(turnLeft: Boolean): String = "פנה ${if (turnLeft) "שמאלה" else "ימינה"} לחניון"

    override fun thenNext(instruction: String, next: String): String = "$instruction, ואז " + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "פנה ${if (turnLeft) "שמאלה" else "ימינה"} לחניון, ואז " + stopAhead(label, left)

    override fun fasterRoute(firstInstruction: String): String = "עובר למסלול המהיר יותר. $firstInstruction"
    override fun rerouting(): String = "מחשב מסלול מחדש"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "מסלול מהיר יותר זמין, חוסך בערך דקה"
        else "מסלול מהיר יותר זמין, חוסך בערך $minutes דקות"
    override fun stopsNotIncluded(): String = "לא הצלחתי לכלול את העצירות שלך במסלול הזה. אמשיך לנסות."
    override fun leftYourRoute(): String = "יצאת מהמסלול שלך. ממשיכים בדרך המהירה ביותר."
    override fun destinationAhead(): String = "היעד שלך יהיה לפניך"

    override fun voiceTest(): String = "ההנחיה הקולית מופעלת. פנה ימינה בעוד ארבע מאות מטר."

    override fun useLanes(side: LaneSide, count: Int): String {
        val one = when (side) { LaneSide.LEFT -> "השמאלי"; LaneSide.RIGHT -> "הימני"; LaneSide.CENTER -> "האמצעי" }
        val many = when (side) { LaneSide.LEFT -> "השמאליים"; LaneSide.RIGHT -> "הימניים"; LaneSide.CENTER -> "האמצעיים" }
        return if (count > 1) "השתמש ב-$count הנתיבים $many" else "השתמש בנתיב $one"
    }

    // expandForSpeech is left as the interface default (identity) — Hebrew road names are read natively.
}

/**
 * Holds the active [NavStrings] for the process. Set explicitly from the resolved app locale on startup
 * and on every language change — do NOT read `Locale.getDefault()` at the leaf, because nav/TTS text is
 * assembled off the main thread. Defaults to [EnNavStrings] so nothing (and no test) depends on the
 * device locale until a language is chosen.
 */
/** Hungarian (Magyar): contributed by Zsolt Laszlo Kaiser (kaiser-app fork), ported 2026-09-13. */
object HuNavStrings : NavStrings {
    override fun ferry() = "Szállj fel a kompra"
    override fun toTrackStart() = "Menj az útvonal elejére"
    override fun backToTrack() = "Térj vissza az útvonalra"
    override fun trackStarted() = "Az útvonal elkezdődött."
    override fun trackLeft() = "Letértél az útvonalról."
    override fun trackFollowing() = "Követed az útvonalat."
    override val locale: Locale = Locale("hu", "HU")

    override fun passLights(count: Int): String =
        if (count <= 1) "Menj el a közlekedési lámpa mellett" else "Menj el $count közlekedési lámpa mellett"
    override fun lightThen(lead: String, instruction: String): String = "$lead, majd " + instruction.replaceFirstChar { it.lowercaseChar() }

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "balra"
        "right" -> "jobbra"
        "slight left" -> "enyhén balra"
        "slight right" -> "enyhén jobbra"
        "sharp left" -> "élesen balra"
        "sharp right" -> "élesen jobbra"
        "straight" -> "egyenesen"
        "uturn" -> "fordulj vissza"
        else -> ""
    }

    /** Hungarian definite article helper: "a" or "az" based on the first letter or number. */
    private fun det(text: String?): String {
        if (text == null || text.isBlank()) return ""
        val trimmed = text.trim().lowercase()
        val first = trimmed.firstOrNull() ?: return "a"

        // A number takes "az" when its spoken form starts with a vowel: every number led by a 5
        // (öt, ötven, ötszáz), and a 1 that is said "egy", "első" or "ezer" (1, 1000 to 1999,
        // 1000000 and on). 10 to 19 ("tíz", "tizen") and 100 to 199 ("száz") take "a": "a 13".
        if (first.isDigit()) {
            val lead = trimmed.takeWhile { it.isDigit() }
            val vowel = first == '5' || (first == '1' && (lead.length - 1) % 3 == 0)
            return if (vowel) "az $text" else "a $text"
        }

        return if (first in "aeiouáéíóöőúüű") "az $text" else "a $text"
    }

    /**
     * Hungarian road name helper: handles suffixes like "utca", "út" to avoid "utca útra".
     * [onto] = true for "onto <road>" (suffix -ra/-re/-ba/-be), false for "on <road>" (suffix -n/-on/-en/-ön).
     */
    private fun huRoad(road: String?, onto: Boolean): String {
        if (road == null || road.isBlank()) return ""
        val r = road.trim()
        val low = r.lowercase()
        return when {
            low.endsWith(" utca") || low.endsWith("utca") -> if (onto) r.substring(0, r.length - 1) + "ára" else r.substring(0, r.length - 1) + "án"
            low.endsWith(" u.") || low.endsWith("u.") -> {
                val base = if (low.endsWith(" u.")) r.dropLast(3) else r.dropLast(2)
                if (onto) base + "utcára" else base + "utcán"
            }
            low.endsWith(" út") || low.endsWith("út") -> if (onto) r + "ra" else r + "on"
            low.endsWith(" útja") || low.endsWith("útja") -> if (onto) r.substring(0, r.length - 2) + "ára" else r.substring(0, r.length - 2) + "án"
            low.endsWith(" tér") || low.endsWith("tér") -> if (onto) r + "re" else r + "en"
            low.endsWith(" tere") || low.endsWith("tere") -> if (onto) r.substring(0, r.length - 1) + "ére" else r.substring(0, r.length - 1) + "én"
            low.endsWith(" körút") || low.endsWith("körút") -> if (onto) r + "ra" else r + "on"
            low.endsWith(" krt.") || low.endsWith("krt.") -> {
                val base = if (low.endsWith(" krt.")) r.dropLast(4) else r.dropLast(3)
                if (onto) base + "körútra" else base + "körúton"
            }
            low.endsWith(" sétány") || low.endsWith("sétány") -> if (onto) r + "ra" else r + "on"
            low.endsWith(" köz") || low.endsWith("köz") -> if (onto) r + "be" else r + "ben"
            low.endsWith(" rakpart") || low.endsWith("rakpart") -> if (onto) r + "ra" else r + "on"
            low.endsWith(" dűlő") || low.endsWith("dűlő") -> if (onto) r + "re" else r + "n"
            // Default: if it doesn't end with a known suffix, only THEN append "útra" / "úton"
            else -> if (onto) "$r útra" else "$r úton"
        }
    }

    override fun exitSide(instruction: String, left: Boolean): String =
        if (instruction.contains("oldali ") || !instruction.contains("kijáratnál")) instruction
        else instruction.replaceFirst(Regex("^Hajts ki az? "), "Hajts ki a " + (if (left) "bal" else "jobb") + " oldali ")

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val onto = if (road != null) " ${det(huRoad(road, onto = true))}" else ""
        val onRoad = if (road != null) " ${det(huRoad(road, onto = false))}" else ""
        val toward = when {
            dest != null -> " $dest felé"
            road != null -> " ${det(road)} irányába"
            else -> ""
        }
        val m = modWord(mod)
        return when (type) {
            "depart" -> if (road != null) "Indulj el $onRoad" else "Kezdődik az útvonal"
            "arrive" -> "Megérkeztél az úti célodhoz"
            "turn", "end of road" -> ("Fordulj $m").trim() + onto
            "continue", "new name" -> if (m.isNotBlank() && m != "egyenesen") ("Tarts $m").trim() + onto else "Haladj tovább$onRoad"
            "merge" -> "Sorolj be$toward"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Hajts fel a pályára jobbra$toward"
                mod?.contains("left") == true -> "Hajts fel a pályára balra$toward"
                else -> "Hajts fel a pályára$toward"
            }
            "off ramp" -> if (exitNo != null) "Hajts ki ${det(exitNo)} kijáratnál$toward" else "Hajts ki a kijáratnál$toward"
            "fork" -> ("Tarts $m").trim() + toward
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> if (rbExit != null) "A körforgalomnál hajts ki ${det(rbExit.toString() + ".")} kijáratnál$onto" else "Hajts be a körforgalomba$onto"
            "roundabout turn" -> ("A körforgalomnál fordulj $m").trim() + onto
            "uturn" -> "Fordulj vissza$onto"
            else -> if (m.isNotBlank()) ("Fordulj $m").trim() + onto else "Haladj tovább$onRoad"
        }
    }

    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} láb"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 mérföld" else "${huNum(miles)} mérföld"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} méter"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 kilométer" else "${huNum(km)} kilométer"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "$distancePhrase múlva $instruction"

    override fun arrived(): String = "Megérkeztél"

    override fun destinationSide(left: Boolean): String = if (left) "Az úti célod a bal oldalon lesz" else "Az úti célod a jobb oldalon lesz"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "Az úti célod ${huStopSide(it)} lesz" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Navigáció indítása. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Megérkeztél ide: $label" else "Megérkeztél a köztes megállóhoz"

    private fun huStopSide(left: Boolean?) = when (left) { true -> "a bal oldalon"; false -> "a jobb oldalon"; null -> "előtted" }

    override fun stopAhead(label: String, left: Boolean?): String =
        "${label.ifBlank { "A köztes megálló" }} ${huStopSide(left)} lesz"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, majd " + stopAhead(label.ifBlank { "a köztes megálló" }, left)

    override fun intoLot(turnLeft: Boolean): String = "Fordulj ${if (turnLeft) "balra" else "jobbra"} a parkolóba"

    override fun thenNext(instruction: String, next: String): String = "$instruction, majd " + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Fordulj ${if (turnLeft) "balra" else "jobbra"} a parkolóba, majd " + stopAhead(label.ifBlank { "a köztes megálló" }, left)

    override fun fasterRoute(firstInstruction: String): String = "Gyorsabb útvonalra váltás. $firstInstruction"
    override fun rerouting(): String = "Újratervezés"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Gyorsabb útvonal érhető el, amivel körülbelül egy percet takaríthatsz meg"
        else "Gyorsabb útvonal érhető el, amivel körülbelül $minutes percet takaríthatsz meg"
    override fun stopsNotIncluded(): String = "Nem sikerült beilleszteni a megállóidat ebbe az útvonalba. Továbbra is próbálkozom."
    override fun leftYourRoute(): String = "Letértél az útvonaladról. A leggyorsabb utat választom."
    override fun destinationAhead(): String = "Az úti célod előtted lesz"

    override fun voiceTest(): String = "A hangos navigáció be van kapcsolva. Négyszáz méter múlva fordulj jobbra."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "bal"; LaneSide.RIGHT -> "jobb"; LaneSide.CENTER -> "középső" }
        return if (count > 1) "Használd a $sideWord $count sávot" else "Használd a $sideWord sávot"
    }


    private fun huNum(x: Double): String {
        val s = x.toString().replace('.', ',')
        return if (s.endsWith(",0")) s.dropLast(2) else s
    }
}

/**
 * Romanian (issue #759). The polite imperative Google uses ("Virați la dreapta pe Strada X"),
 * "În 200 de metri" (a number from 20 up takes "de" before its noun), roundabout exits as feminine
 * ordinals ("a doua ieșire"), sign destinations with "spre". Road names pass through untouched.
 */
object RoNavStrings : NavStrings {
    override fun ferry() = "Luați feribotul"
    override fun toTrackStart() = "Mergeți la începutul traseului"
    override fun backToTrack() = "Reveniți pe traseu"
    override fun trackStarted() = "Traseul a început."
    override fun trackLeft() = "Ați părăsit traseul."
    override fun trackFollowing() = "Urmați traseul."
    override val locale: Locale = Locale("ro", "RO")

    override fun passLights(count: Int): String = if (count <= 1) "Treceți de semafor" else "Treceți de $count semafoare"
    override fun lightThen(lead: String, instruction: String): String = "$lead, apoi " + instruction.replaceFirstChar { it.lowercaseChar() }

    private fun modWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "la stânga"
        "right" -> "la dreapta"
        "slight left" -> "ușor la stânga"
        "slight right" -> "ușor la dreapta"
        "sharp left" -> "brusc la stânga"
        "sharp right" -> "brusc la dreapta"
        "straight" -> "înainte"
        else -> ""
    }

    /** "prima", "a doua", "a treia" ... for "ieșire" (feminine). */
    private fun roOrdinal(n: Int): String = when (n) {
        1 -> "prima"
        2 -> "a doua"
        3 -> "a treia"
        4 -> "a patra"
        5 -> "a cincea"
        6 -> "a șasea"
        7 -> "a șaptea"
        8 -> "a opta"
        9 -> "a noua"
        10 -> "a zecea"
        else -> "a $n-a"
    }

    override fun exitSideWords(left: Boolean) = if (left) "din stânga" else "din dreapta"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val onto = if (road != null) " pe $road" else ""
        val toward = when {
            dest != null -> " spre $dest"
            road != null -> " pe $road"
            else -> ""
        }
        val m = modWord(mod)
        val uturn = (mod ?: "").trim().lowercase() == "uturn"
        return when (type) {
            "depart" -> if (road != null) "Porniți pe $road" else "Începeți traseul"
            "arrive" -> "Ați ajuns la destinație"
            "turn", "end of road" -> if (uturn) "Întoarceți-vă$onto" else ("Virați $m").trim() + onto
            "continue", "new name" -> if (m.isNotBlank() && m != "înainte") ("Virați $m").trim() + onto else "Continuați$onto"
            "merge" -> "Încadrați-vă$toward"
            "on ramp", "ramp" -> when {
                mod?.contains("right") == true -> "Luați rampa din dreapta$toward"
                mod?.contains("left") == true -> "Luați rampa din stânga$toward"
                else -> "Luați rampa$toward"
            }
            "off ramp" -> if (exitNo != null) "Luați ieșirea $exitNo$toward" else "Luați ieșirea$toward"
            "fork" -> when {
                mod?.contains("left") == true -> "Țineți stânga$toward"
                mod?.contains("right") == true -> "Țineți dreapta$toward"
                else -> "Continuați$toward"
            }
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> when {
                rbExit == null -> "Intrați în sensul giratoriu$onto"
                mod == "straight" -> "La sensul giratoriu, mergeți înainte$onto, ${roOrdinal(rbExit)} ieșire"
                else -> "La sensul giratoriu, luați ${roOrdinal(rbExit)} ieșire$onto"
            }
            "roundabout turn" -> ("La sensul giratoriu, virați $m").trim() + onto
            "uturn" -> "Întoarceți-vă$onto"
            else -> if (uturn) "Întoarceți-vă$onto" else if (m.isNotBlank()) ("Virați $m").trim() + onto else "Continuați$onto"
        }
    }

    /** Romanian puts "de" between a number of 20 or more and its noun ("200 de metri", "15 metri"),
     *  except a number whose last two digits are 1 to 19 ("110 metri", "1.015 metri"). */
    private fun de(n: Double): String {
        if (n < 20.0) return ""
        val whole = n.toLong()
        val isWhole = n == whole.toDouble()
        return if (isWhole && (whole % 100) in 1..19) "" else "de "
    }

    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) {
            val n = if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50
            "$n ${de(n.toDouble())}picioare"
        } else when ((meters / 402.336).roundToInt().coerceAtLeast(1)) {
            1 -> "un sfert de milă"
            2 -> "o jumătate de milă"
            3 -> "trei sferturi de milă"
            else -> {
                val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
                if (miles == 1.0) "o milă" else "${roNum(miles)} ${de(miles)}mile"
            }
        }
    } else {
        if (meters < 950) {
            val n = (meters / 10).roundToInt() * 10
            "$n ${de(n.toDouble())}metri"
        } else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "un kilometru" else "${roNum(km)} ${de(km)}kilometri"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "În $distancePhrase, $instruction"

    override fun arrived(): String = "Ați ajuns la destinație"

    override fun destinationSide(left: Boolean): String = if (left) "Destinația este pe stânga" else "Destinația este pe dreapta"
    override fun destinationWillBe(left: Boolean?): String = left?.let { "Destinația va fi ${roSide(it)}" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "Începe navigarea. $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "Ați ajuns la $label" else "Ați ajuns la oprire"

    private fun roSide(left: Boolean?) = when (left) { true -> "pe stânga"; false -> "pe dreapta"; null -> "în față" }

    override fun stopAhead(label: String, left: Boolean?): String = "${label.ifBlank { "Oprirea" }} va fi ${roSide(left)}"

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction, apoi " + stopAhead(label.ifBlank { "oprirea" }, left)

    override fun intoLot(turnLeft: Boolean): String = "Virați ${if (turnLeft) "la stânga" else "la dreapta"} în parcare"

    override fun thenNext(instruction: String, next: String): String = "$instruction, apoi " + next.replaceFirstChar { it.lowercase() }

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String =
        "Virați ${if (turnLeft) "la stânga" else "la dreapta"} în parcare, apoi ${label.ifBlank { "oprirea" }} este ${roSide(left)}"

    override fun fasterRoute(firstInstruction: String): String = "Trecem pe traseul mai rapid. $firstInstruction"
    override fun rerouting(): String = "Se recalculează traseul"
    override fun fasterRouteAvailable(minutes: Int): String =
        if (minutes == 1) "Este disponibil un traseu mai rapid, cu aproximativ un minut mai scurt"
        else "Este disponibil un traseu mai rapid, cu aproximativ $minutes ${de(minutes.toDouble())}minute mai scurt"
    override fun stopsNotIncluded(): String = "Nu am putut include opririle în acest traseu. Voi încerca în continuare."
    override fun leftYourRoute(): String = "Ați părăsit traseul. Mergem pe drumul cel mai rapid."
    override fun destinationAhead(): String = "Destinația va fi în față"

    override fun voiceTest(): String = "Ghidarea vocală este activată. În 400 de metri, virați la dreapta."

    override fun useLanes(side: LaneSide, count: Int): String {
        val sideWord = when (side) { LaneSide.LEFT -> "din stânga"; LaneSide.RIGHT -> "din dreapta"; LaneSide.CENTER -> "din mijloc" }
        return if (count > 1) "Folosiți cele $count benzi $sideWord" else "Folosiți banda $sideWord"
    }

    // " spre " is the sign marker phrase() emits, so the secondary destinations after a colon and
    // the whole sign tail can be dropped the way English does.
    override fun spokenSign(instruction: String): String {
        val t = instruction.indexOf(" spre ")
        if (t < 0) return instruction
        val colon = instruction.indexOf(':', startIndex = t)
        return if (colon > 0) instruction.substring(0, colon) else instruction
    }

    override fun repeatShort(instruction: String): String = instruction.substringBefore(" spre ")

    override fun signDestination(instruction: String): String? =
        instruction.indexOf(" spre ").takeIf { it >= 0 }?.let { instruction.substring(it + " spre ".length).trim().ifEmpty { null } }

    private fun roNum(x: Double): String {
        val s = x.toString().replace('.', ',')
        return if (s.endsWith(",0")) s.dropLast(2) else s
    }
}

/**
 * Thai (ไทย). The register of Thai navigation apps ("เลี้ยวซ้ายเข้าสู่ <ถนน>", "อีก 300 เมตร
 * เลี้ยวขวา", "ชิดซ้ายที่ทางแยก"). Thai writes no spaces between words; a space marks a clause or
 * phrase break, so the templates put one before a road name or a sign destination and between
 * the distance and the instruction. Road/dest NAMES are DATA and never translated.
 */
object ThNavStrings : NavStrings {
    override fun toTrackStart() = "ไปที่จุดเริ่มต้นของเส้นทาง"
    override fun backToTrack() = "กลับไปที่เส้นทาง"
    override fun trackStarted() = "เริ่มเส้นทางแล้ว"
    override fun trackLeft() = "ออกนอกเส้นทางแล้ว"
    override fun trackFollowing() = "กำลังไปตามเส้นทาง"
    override fun ferry() = "ขึ้นเรือข้ามฟาก"
    override val locale: Locale = Locale("th", "TH")

    private fun turnWord(mod: String?): String = when ((mod ?: "").trim().lowercase()) {
        "left" -> "เลี้ยวซ้าย"
        "right" -> "เลี้ยวขวา"
        "slight left" -> "เบี่ยงซ้าย"
        "slight right" -> "เบี่ยงขวา"
        "sharp left" -> "เลี้ยวซ้ายหักศอก"
        "sharp right" -> "เลี้ยวขวาหักศอก"
        "uturn" -> "กลับรถ"
        else -> ""
    }

    private fun sideWord(mod: String?): String = when {
        mod?.contains("left") == true -> "ซ้าย"
        mod?.contains("right") == true -> "ขวา"
        else -> ""
    }

    override fun exitSideWords(left: Boolean) = if (left) "ด้านซ้าย" else "ด้านขวา"

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val onto = if (road != null) "เข้าสู่ $road" else ""
        val ontoSp = if (road != null) " เข้าสู่ $road" else ""
        val toward = when {
            dest != null -> " มุ่งหน้า $dest"
            road != null -> " เข้าสู่ $road"
            else -> ""
        }
        val t = turnWord(mod)
        val side = sideWord(mod)
        return when (type) {
            "depart" -> if (road != null) "มุ่งหน้าไปตาม $road" else "เริ่มเส้นทาง"
            "arrive" -> "ถึงจุดหมาย"
            "turn", "end of road" -> if (t.isNotBlank()) "$t$onto" else "ตรงไป$ontoSp"
            "continue", "new name" -> when {
                side.isNotBlank() -> "เบี่ยง$side$onto"
                road != null -> "ตรงต่อไปที่ $road"
                else -> "ตรงต่อไป"
            }
            "merge" -> "ขับเข้าร่วมช่องทาง$toward"
            "on ramp", "ramp" -> if (side.isNotBlank()) "ใช้ทางลาดด้าน$side$toward" else "ใช้ทางลาด$toward"
            "off ramp" -> if (exitNo != null) "ใช้ทางออก $exitNo$toward" else "ใช้ทางออก$toward"
            "fork" -> if (side.isNotBlank()) "ชิด${side}ที่ทางแยก$toward" else "ตรงไปที่ทางแยก$toward"
            "roundabout", "rotary", "exit roundabout", "exit rotary" -> when {
                rbExit == null -> "เข้าวงเวียน$ontoSp"
                mod == "straight" -> "ที่วงเวียน ตรงไปทางออกที่ $rbExit$ontoSp"
                else -> "ที่วงเวียน ใช้ทางออกที่ $rbExit$ontoSp"
            }
            "roundabout turn" -> if (t.isNotBlank()) "ที่วงเวียน $t$onto" else "ที่วงเวียน ตรงไป$ontoSp"
            "uturn" -> "กลับรถ$onto"
            else -> if (t.isNotBlank()) "$t$onto" else "ตรงไป$ontoSp"
        }
    }

    override fun spokenDistance(meters: Double, imperial: Boolean): String = if (imperial) {
        val feet = meters * 3.28084
        if (feet < 800) "${(if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50)} ฟุต"
        else {
            val miles = (meters / 1609.34 * 10).roundToInt() / 10.0
            if (miles == 1.0) "1 ไมล์" else "$miles ไมล์"
        }
    } else {
        if (meters < 950) "${(meters / 10).roundToInt() * 10} เมตร"
        else {
            val km = (meters / 100).roundToInt() / 10.0
            if (km == 1.0) "1 กิโลเมตร" else "$km กิโลเมตร"
        }
    }

    override fun inThen(distancePhrase: String, instruction: String): String = "อีก $distancePhrase $instruction"

    override fun arrived(): String = "คุณมาถึงจุดหมายแล้ว"

    override fun destinationSide(left: Boolean): String = if (left) "จุดหมายของคุณอยู่ทางซ้าย" else "จุดหมายของคุณอยู่ทางขวา"
    override fun destinationWillBe(left: Boolean?): String =
        left?.let { if (it) "จุดหมายของคุณจะอยู่ทางซ้าย" else "จุดหมายของคุณจะอยู่ทางขวา" } ?: destinationAhead()

    override fun startNav(firstInstruction: String): String = "เริ่มการนำทาง $firstInstruction"

    override fun reachedStop(label: String): String =
        if (label.isNotBlank()) "คุณมาถึง $label แล้ว" else "คุณมาถึงจุดแวะแล้ว"

    override fun stopAhead(label: String, left: Boolean?): String {
        val who = label.ifBlank { "จุดแวะของคุณ" }
        return when (left) { true -> "$who จะอยู่ทางซ้าย"; false -> "$who จะอยู่ทางขวา"; null -> "$who จะอยู่ข้างหน้า" }
    }

    override fun thenStop(instruction: String, label: String, left: Boolean?): String =
        "$instruction จากนั้น " + stopAhead(label, left)

    override fun intoLot(turnLeft: Boolean): String = "${if (turnLeft) "เลี้ยวซ้าย" else "เลี้ยวขวา"}เข้าที่จอดรถ"

    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String {
        val who = label.ifBlank { "จุดแวะของคุณ" }
        val where = when (left) { true -> "อยู่ทางซ้าย"; false -> "อยู่ทางขวา"; null -> "อยู่ข้างหน้า" }
        return intoLot(turnLeft) + " จากนั้น $who $where"
    }

    override fun thenNext(instruction: String, next: String): String = "$instruction จากนั้น$next"

    override fun fasterRoute(firstInstruction: String): String = "เปลี่ยนไปใช้เส้นทางที่เร็วกว่า $firstInstruction"
    override fun rerouting(): String = "กำลังคำนวณเส้นทางใหม่"
    override fun fasterRouteAvailable(minutes: Int): String = "มีเส้นทางที่เร็วกว่า ประหยัดเวลาได้ประมาณ $minutes นาที"
    override fun stopsNotIncluded(): String = "รวมจุดแวะของคุณไว้ในเส้นทางนี้ไม่ได้ จะลองต่อไป"
    override fun leftYourRoute(): String = "คุณออกจากเส้นทางที่บันทึกไว้แล้ว จะนำทางด้วยเส้นทางที่เร็วที่สุด"
    override fun destinationAhead(): String = "จุดหมายของคุณจะอยู่ข้างหน้า"

    override fun voiceTest(): String = "เปิดเสียงนำทางแล้ว อีก 400 เมตร เลี้ยวขวา"

    override fun useLanes(side: LaneSide, count: Int): String {
        val where = when (side) { LaneSide.LEFT -> "ด้านซ้าย"; LaneSide.RIGHT -> "ด้านขวา"; LaneSide.CENTER -> "ตรงกลาง" }
        return if (count > 1) "ใช้ $count ช่องทาง$where" else "ใช้ช่องทาง$where"
    }

    override fun useLanesToDo(side: LaneSide, count: Int, instruction: String): String =
        useLanes(side, count) + " แล้ว$instruction"

    // The sign destinations after a colon are dropped from speech; the colon only follows " มุ่งหน้า ".
    override fun spokenSign(instruction: String): String {
        val t = instruction.indexOf(" มุ่งหน้า ")
        if (t < 0) return instruction
        val colon = instruction.indexOf(':', startIndex = t)
        return if (colon > 0) instruction.substring(0, colon) else instruction
    }

    override fun repeatShort(instruction: String): String = instruction.substringBefore(" มุ่งหน้า ")
}

/** Persian navigation prompts. Road and destination labels remain source data. A line with no
 *  Persian phrase takes the interface default, which leaves it out, never English's. */
object FaNavStrings : NavStrings {
    override val locale: Locale = Locale.forLanguageTag("fa-IR")
    override fun toTrackStart(): String = "به ابتدای مسیر بروید"
    override fun backToTrack(): String = "به مسیر بازگردید"
    override fun trackStarted(): String = "مسیر آغاز شد."
    override fun trackLeft(): String = "از مسیر خارج شدید."
    override fun trackFollowing(): String = "مسیر را دنبال می‌کنید."
    private fun digits(value: String): String = value
        .replace('0', '۰').replace('1', '۱').replace('2', '۲').replace('3', '۳')
        .replace('4', '۴').replace('5', '۵').replace('6', '۶').replace('7', '۷')
        .replace('8', '۸').replace('9', '۹')
    private fun side(mod: String?): String = when (mod?.lowercase()) {
        "left", "slight left", "sharp left" -> "چپ"
        "right", "slight right", "sharp right" -> "راست"
        "straight" -> "مستقیم"
        else -> ""
    }
    private fun exitOrdinal(number: Int): String = when (number) {
        1 -> "اولین خروجی"
        2 -> "دومین خروجی"
        3 -> "سومین خروجی"
        else -> "خروجی شماره " + digits(number.toString())
    }
    override fun ferry(): String = "با کشتی عبور کنید"
    override fun exitSide(instruction: String, left: Boolean): String {
        val exit = "از خروجی"
        if (!instruction.startsWith("$exit ") || instruction.startsWith("$exit سمت ")) return instruction
        return exit + (if (left) " سمت چپ" else " سمت راست") + instruction.substring(exit.length)
    }

    override fun phrase(type: String, mod: String?, road: String?, dest: String?, exitNo: String?, rbExit: Int?): String {
        val direction = side(mod)
        val roadText = road?.takeIf { it.isNotBlank() }?.let { " و وارد مسیر «" + it + "» شوید" }.orEmpty()
        val destination = dest?.takeIf { it.isNotBlank() }?.let { " به سمت «" + it + "»" }.orEmpty()
        val exit = exitNo?.let { " شماره " + digits(it) }.orEmpty()
        return when (type) {
            "depart" -> road?.takeIf { it.isNotBlank() }?.let { "از مسیر «" + it + "» حرکت کنید" } ?: "مسیر را آغاز کنید"
            "arrive" -> "به مقصد رسیدید"
            "turn", "end of road" -> if (direction.isNotBlank()) "به سمت " + direction + " بپیچید" + roadText else "به مسیر ادامه دهید" + roadText
            "continue", "new name" -> road?.takeIf { it.isNotBlank() }?.let { "در مسیر «" + it + "» به حرکت ادامه دهید" } ?: "به مسیر ادامه دهید"
            "merge" -> road?.takeIf { it.isNotBlank() }?.let { "به مسیر «" + it + "» بپیوندید" } ?: "به مسیر اصلی بپیوندید"
            "on ramp" -> "وارد رمپ" + exit + " شوید" + destination
            "off ramp" -> "از خروجی" + exit + destination + " خارج شوید"
            "fork" -> when {
                direction.isNotBlank() && dest.isNullOrBlank() -> "در دوراهی، مسیر سمت " + direction + " را انتخاب کنید"
                direction.isNotBlank() -> "در دوراهی، مسیر سمت " + direction + " را به‌سوی «" + dest + "» انتخاب کنید"
                dest.isNullOrBlank() -> "در دوراهی مسیر را ادامه دهید"
                else -> "در دوراهی مسیر به‌سوی «" + dest + "» را انتخاب کنید"
            }
            "roundabout", "rotary" -> "وارد میدان شوید" + (rbExit?.let { " و از " + exitOrdinal(it) + " خارج شوید" }.orEmpty())
            "roundabout turn" -> "از میدان خارج شوید" + roadText
            "notification" -> road?.takeIf { it.isNotBlank() }?.let { "در مسیر «" + it + "» به حرکت ادامه دهید" } ?: "به مسیر ادامه دهید"
            "exit roundabout", "exit rotary" -> "از میدان خارج شوید" + roadText
            "uturn" -> "دور بزنید" + roadText
            else -> if (direction.isNotBlank()) "به سمت " + direction + " بروید" + roadText else "به مسیر ادامه دهید" + roadText
        }
    }
    // Rounded as the other tables round: feet to 10 under 100 and to 50 under 800, then miles to a
    // tenth; meters to 10 under 950, then kilometers to a tenth. Unrounded, the voice read "1312 feet".
    override fun spokenDistance(meters: Double, imperial: Boolean): String {
        fun tenth(x: Double) = digits(String.format(Locale.US, "%.1f", x).trimEnd('0').trimEnd('.'))
        if (imperial) {
            val feet = meters * 3.28084
            if (feet < 800) return digits((if (feet < 100) maxOf(10, (feet / 10).roundToInt() * 10) else (feet / 50).roundToInt() * 50).toString()) + " فوت"
            return tenth(meters / 1609.34) + " مایل"
        }
        if (meters < 950) return digits(((meters / 10).roundToInt() * 10).toString()) + " متر"
        return tenth(meters / 1000.0) + " کیلومتر"
    }
    override fun inThen(distancePhrase: String, instruction: String): String = distancePhrase + " دیگر، " + instruction
    override fun arrived(): String = "به مقصد رسیدید"
    override fun destinationSide(left: Boolean): String = if (left) "مقصد در سمت چپ شماست" else "مقصد در سمت راست شماست"
    override fun destinationWillBe(left: Boolean?): String = when (left) {
        true -> "مقصد در سمت چپ شما خواهد بود"
        false -> "مقصد در سمت راست شما خواهد بود"
        null -> "مقصد در پیش روی شماست"
    }
    override fun startNav(firstInstruction: String): String = "مسیریابی آغاز شد. " + firstInstruction
    override fun reachedStop(label: String): String = if (label.isBlank()) "به ایستگاه رسیدید" else "به " + label + " رسیدید"
    override fun stopAhead(label: String, left: Boolean?): String {
        val name = label.ifBlank { "ایستگاه شما" }
        return when (left) {
            true -> name + " در سمت چپ شما خواهد بود"
            false -> name + " در سمت راست شما خواهد بود"
            null -> name + " در پیش روی شما خواهد بود"
        }
    }
    override fun thenStop(instruction: String, label: String, left: Boolean?): String = instruction + "، سپس " + stopAhead(label, left)
    override fun intoLot(turnLeft: Boolean): String = if (turnLeft) "به سمت چپ وارد پارکینگ شوید" else "به سمت راست وارد پارکینگ شوید"
    override fun intoLotThen(turnLeft: Boolean, label: String, left: Boolean?): String = intoLot(turnLeft) + "، سپس " + stopAhead(label, left)
    override fun fasterRoute(firstInstruction: String): String = "مسیر سریع‌تر انتخاب شد. " + firstInstruction
    override fun fasterRouteAvailable(minutes: Int): String = "مسیر سریع‌تری با حدود " + digits(minutes.toString()) + " دقیقه صرفه‌جویی در دسترس است"
    override fun rerouting(): String = "در حال محاسبه دوباره مسیر"
    override fun stopsNotIncluded(): String = "امکان افزودن توقف‌ها به این مسیر نبود. دوباره تلاش می‌کنم."
    override fun leftYourRoute(): String = "از مسیر خارج شدید. مسیر سریع‌تر را دنبال می‌کنیم."
    override fun destinationAhead(): String = "مقصد در پیش روی شماست"
    override fun voiceTest(): String = "راهنمای صوتی فعال است. پس از چهارصد متر، به راست بپیچید."
    override fun useLanes(side: LaneSide, count: Int): String {
        val direction = when (side) { LaneSide.LEFT -> "چپ"; LaneSide.RIGHT -> "راست"; LaneSide.CENTER -> "میانی" }
        val n = digits(count.toString())
        return if (count > 1) "از " + n + " خط سمت " + direction + " استفاده کنید" else "از خط سمت " + direction + " استفاده کنید"
    }
    override fun passLights(count: Int): String =
        if (count <= 1) "از چراغ راهنمایی عبور کنید"
        else "از ${digits(count.toString())} چراغ راهنمایی عبور کنید"

    override fun lightThen(lead: String, instruction: String): String =
        if (lead.isBlank()) instruction else "$lead، سپس $instruction"

    override fun thenNext(instruction: String, next: String): String = "$instruction، سپس $next"
    // No Persian phrase yet for a turn at a light or a stop sign: the English ones would be
    // spoken in English.
    override fun atLight(instruction: String): String? = null
    override fun atStop(instruction: String): String? = null
    override fun atNextStop(instruction: String): String? = null

    override fun spokenSign(instruction: String): String = instruction
    override fun repeatShort(instruction: String): String = instruction
    override fun repeatWithRoute(instruction: String): String = instruction
    override fun signParts(instruction: String): List<String> = emptyList()
    override fun stayOn(instruction: String, route: String): String? = null

    override fun useLanesToDo(side: LaneSide, count: Int, instruction: String): String =
        useLanes(side, count) + ". " + instruction

    override fun expandForSpeech(text: String): String = text

}

/** The voice's pace in an alphabet, characters a second ([NavStrings.speechCps]). */
const val SPEECH_CPS = 13.0
/** The pace of Chinese and Japanese speech, characters a second: a character is a syllable, said
 *  at about 4 to 6 a second, where 13 read a 20-character line as 2 s and it took 4 to 5. */
const val CJK_SPEECH_CPS = 5.0

/** [CJK_SPEECH_CPS], or the dial `cjkSpeechCps` (2 to 20; 13 measures as an alphabet does). */
fun cjkSpeechCps(): Double = app.vela.core.config.CalibrationStore.latest.tune("cjkSpeechCps", CJK_SPEECH_CPS).coerceIn(2.0, 20.0)

object NavStringsRegistry {
    @Volatile
    private var active: NavStrings = EnNavStrings

    fun current(): NavStrings = active

    fun setLocale(locale: Locale) { active = forLanguage(tagOf(locale)) }

    /** Language key for a locale — plain language code, except Chinese where the SCRIPT matters:
     *  Traditional-script regions (TW/HK/MO, or an explicit Hant script) map to "zh-tw", and
     *  Portuguese, where Brazil ("pt-br") has its own guidance beside Portugal's ("pt"). */
    fun tagOf(locale: Locale): String {
        val lang = locale.language.lowercase()
        if (lang == "pt") return if (locale.country.equals("BR", ignoreCase = true)) "pt-br" else "pt"
        if (lang != "zh") return lang
        val hant = locale.script.equals("Hant", ignoreCase = true) ||
            locale.country.uppercase() in setOf("TW", "HK", "MO")
        return if (hant) "zh-tw" else "zh"
    }

    /** The NavStrings for a language code ("fr", "en", …); English for anything not yet translated. */
    fun forLanguage(language: String): NavStrings = when (language.lowercase()) {
        "fr" -> FrNavStrings
        "de" -> DeNavStrings
        "es" -> EsNavStrings
        "it" -> ItNavStrings
        "pt","pt-pt" -> PtPtNavStrings
        "pt-br" -> PtBrNavStrings
        "nl" -> NlNavStrings
        "ru" -> RuNavStrings
        "pl" -> PlNavStrings
        "sv" -> SvNavStrings
        "uk" -> UkNavStrings
        "hu" -> HuNavStrings
        "ro" -> RoNavStrings
        "zh" -> ZhNavStrings
        "zh-tw" -> ZhTwNavStrings
        "ja" -> JaNavStrings
        "th" -> ThNavStrings
        "he", "iw" -> HeNavStrings // JDK 17+ normalizes the old code "iw" → "he"; accept both
        "fa" -> FaNavStrings
        else -> EnNavStrings
    }
}
