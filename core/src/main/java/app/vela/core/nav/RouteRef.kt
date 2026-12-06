package app.vela.core.nav

import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo

/** Which highway-shield SHAPE to draw for a route ref pulled out of a maneuver instruction. */
enum class ShieldType { INTERSTATE, US_ROUTE, STATE, GENERIC }

/** A parsed route reference: the shield kind, the number that goes inside it, and an optional
 *  trailing cardinal ("I-80 E" → INTERSTATE / "80" / "E"). [raw] is the original label, used as
 *  the fallback text for a [ShieldType.GENERIC] ref we don't have a shape for. */
data class RouteRef(val type: ShieldType, val number: String, val direction: String?, val raw: String)

/** US states (+ DC) and Canadian provinces/territories — a 2-letter prefix in this set is a
 *  state/provincial route and gets the generic state shield. (Country-specific shapes — a US
 *  state circle vs Ontario's crown, etc. — are the long-tail follow-up; v1 draws one neutral
 *  state marker for all of them.) */
private val STATE_PROVINCE: Set<String> = setOf(
    // US
    "AL", "AK", "AZ", "AR", "CA", "CO", "CT", "DE", "DC", "FL", "GA", "HI", "ID", "IL", "IN",
    "IA", "KS", "KY", "LA", "ME", "MD", "MA", "MI", "MN", "MS", "MO", "MT", "NE", "NV", "NH",
    "NJ", "NM", "NY", "NC", "ND", "OH", "OK", "OR", "PA", "RI", "SC", "SD", "TN", "TX", "UT",
    "VT", "VA", "WA", "WV", "WI", "WY",
    // Canada
    "ON", "QC", "BC", "AB", "MB", "SK", "NS", "NB", "NL", "PE", "NT", "YT", "NU",
)

/** Parse a route-shield label ("I-80 E", "US 50", "CA-99", "ON-401", "SR 1") into the shield
 *  kind + number + direction. Network is inferred from the prefix (+ the state set) — no OSM
 *  lookup. Anything unrecognized comes back [ShieldType.GENERIC] so the caller can fall back to
 *  the plain bordered chip. */
fun parseRouteRef(label: String): RouteRef {
    val t = label.trim()
    val dir = Regex("""\s([NSEW])$""", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1)?.uppercase()
    val core = (if (dir != null) t.dropLast(2) else t).trim()
    val number = Regex("""(\d+)""").find(core)?.value ?: ""
    val prefix = core.takeWhile { !it.isDigit() }.filter { it.isLetter() }.uppercase()
    val type = when {
        prefix == "I" -> ShieldType.INTERSTATE
        prefix == "US" || prefix == "USHWY" -> ShieldType.US_ROUTE
        prefix == "SR" || prefix == "HWY" || prefix in STATE_PROVINCE -> ShieldType.STATE
        else -> ShieldType.GENERIC
    }
    return RouteRef(type, number, dir, t)
}

/** True for a historic route's ref ("US 40 Hist", "Historic US 66"): the old road is not signed
 *  as the route today, so the turn card draws no shield for it, as Google's card draws none. */
fun isHistoricRef(label: String): Boolean = HISTORIC.containsMatchIn(label)
private val HISTORIC = Regex("""\bHist(oric)?\b""", RegexOption.IGNORE_CASE)

/** The route a sign part, a ref or a road name names, as (family, number): ("I", "5") for
 *  "I 80 West", "I-80" or "Interstate 80"; ("US", "50"); ("S", "99") for a state or provincial
 *  route ("CA 99", "SR 520", "Highway 1"). Null for a place name or a street ("NE 8th Street"). */
fun routeKey(label: String): Pair<String, String>? {
    val m = ROUTE_KEY.find(label.trim()) ?: return null
    val prefix = m.groupValues[1].uppercase().replace(".", "").replace(" ", "")
    val family = when (prefix) {
        "I", "INTERSTATE" -> "I"
        "US", "USHWY" -> "US"
        "SR", "STATEROUTE", "HWY", "HIGHWAY" -> "S"
        else -> if (prefix in STATE_PROVINCE) "S" else return null
    }
    return family to m.groupValues[2].uppercase()
}
private val ROUTE_KEY = Regex("""^(I|Interstate|US|U\.S\.|SR|State Route|Hwy|Highway|[A-Z]{2})[\s-]*(\d{1,4}[A-Za-z]?)\b""")

/** Words a road name is made of when it only says its route number again ("State Route 9"). */
private val ROUTE_WORDS: Set<String> = setOf(
    "state", "route", "rte", "rt", "highway", "hwy", "sr", "sh", "us", "interstate", "county", "road", "cr",
    "trunk", "provincial", "national", "nationale", "departementale", "bundesstrasse", "bundesstraße", "autobahn",
    "autoroute", "carretera", "strada", "statale", "rodovia", "north", "south", "east", "west", "n", "s", "e", "w",
)

/** True when [name] is the road's number in words: one number, the one in [ref], and nothing
 *  else but route words. "9th Street" on SR 9 has a name of its own. */
internal fun restatesRef(name: String, ref: String): Boolean {
    val tokens = name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    val numbers = tokens.filter { t -> t.any { it.isDigit() } }
    if (numbers.size != 1) return false
    val refNumber = Regex("""\d+\p{L}?""").find(ref.lowercase().replace(" ", ""))?.value ?: return false
    return numbers.single() == refNumber && tokens.all { it == refNumber || it in ROUTE_WORDS }
}

/** A compass word on a guide sign, to the letter shown after a route number. */
private val CARDINALS: Map<String, String> = mapOf(
    "north" to "N", "south" to "S", "east" to "E", "west" to "W",
    "nord" to "N", "sud" to "S", "est" to "E", "ouest" to "O",
    "norte" to "N", "sur" to "S", "este" to "E", "oeste" to "O",
)

/** A name that says the road is a freeway: its last word in English, its first elsewhere. */
private val FREEWAY_LAST: Set<String> = setOf("freeway", "fwy", "motorway")
private val FREEWAY_FIRST: Set<String> = setOf("autoroute", "autostrada", "autopista", "autovia", "autovía", "autobahn")

private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
/** A route number and nothing else: "I 80", "US-50", "CA 113", "A7". */
private val BARE_REF = Regex("""\p{L}{1,3}[ -]?\d+\p{L}?""")

/** Whether the whole label looks like a route number, even when supplied as the road's name. */
fun isBareRouteLabel(label: String): Boolean {
    val t = HISTORIC.replace(label, "").trim()
    val ref = if (t.substringAfterLast(' ') in CARDINALS.values) t.substringBeforeLast(' ') else t
    if (BARE_REF.matches(ref) || ROUTE_KEY.matches(ref)) return true
    val prefix = ref.substringBefore(' ')
    return prefix.length in 1..3 && prefix.all(Char::isUpperCase) && BARE_REF.matches(ref.substringAfter(' ', "")) // CR E6, US Hwy 50
}

private fun words(text: String): List<String> = text.lowercase().split(NOT_WORD).filter { it.isNotEmpty() }

/** True for "Capital City Freeway" and "Autoroute du Soleil". An expressway, a parkway or a
 *  turnpike is left out: many are known by the name alone ("Lawrence Expressway" is CR G2). */
internal fun isFreewayName(name: String): Boolean {
    val w = words(name)
    return w.size >= 2 && (w.last() in FREEWAY_LAST || w.first() in FREEWAY_FIRST)
}

/**
 * Settings > Navigation > Road numbers first (issue #836). On, a road that has a route number goes
 * by the number everywhere it is named: the pill under the arrow, the car's "Continue on", and
 * the turn directions built after the switch moved. Off, [roadLabel]'s own rule decides. Set by
 * the app's holder of the same name; a `:core` flag because `:core` never reaches up into the app.
 */
object RoadNumbers {
    @Volatile var preferred: Boolean = false
}

/** The road a turn direction names ("Turn right onto X"): the name, or the number where there is
 *  no name; the number wherever there is one with [RoadNumbers] on. */
fun instructionRoad(name: String?, ref: String?): String? =
    if (RoadNumbers.preferred && !ref.isNullOrBlank()) roadLabel(name, ref) else name ?: ref

/**
 * What to call the road being driven, from its [name] and its route number [ref]. The name when
 * the road has one of its own: that is what its street signs say, and what Google's road label
 * shows on a numbered road through a town. The number on an Interstate or a named freeway, which
 * are signed by number, and where the name only says the number again. A number is followed by
 * [heading], the compass letter a sign gave for this stretch ([signedHeading]), or by the one
 * the name itself ends in ("US Highway 50 East"). A name is never given a letter. With
 * [RoadNumbers] on, the number whenever there is one.
 */
fun roadLabel(name: String?, ref: String?, heading: String? = null): String? =
    selectRoadLabel(name, ref, heading) { text, _ -> text }

private inline fun <T> selectRoadLabel(name: String?, ref: String?, heading: String?, show: (text: String, fromRef: Boolean) -> T): T? {
    val n = name?.trim()?.takeIf { it.isNotEmpty() }
    val given = ref?.trim()?.takeIf { it.isNotEmpty() }
    // A router can send "I 80 East" as the number, as the name, or as both.
    if (given == null) {
        val (route, letter) = splitHeading(n)
        return if (letter != null) show("$route $letter", true) else n?.let { show(it, false) }
    }
    val (route, own) = splitHeading(given)
    val r = route ?: return n?.let { show(it, false) }
    val h = own ?: heading
    if (n == null || n == given || RoadNumbers.preferred || parseRouteRef(r).type == ShieldType.INTERSTATE || isFreewayName(n)) return show(numbered(r, h), true)
    return if (restatesRef(n, r)) show(numbered(r, h ?: CARDINALS[n.substringAfterLast(' ').lowercase()]), true) else show(n, false)
}

/** One part of a guide sign with its compass word as a letter: "US 50 West" -> "US 50 W". A
 *  place name stays whole, even one that ends in a compass word ("Sacramento North"). */
fun signRef(part: String): String {
    val (route, letter) = splitHeading(part.trim())
    return if (route != null && letter != null) "$route $letter" else part
}

/** "I 80 East" as the route "I 80" and the letter "E"; anything else unchanged, with no letter. */
private fun splitHeading(ref: String?): Pair<String?, String?> {
    if (ref == null) return null to null
    val letter = CARDINALS[ref.substringAfterLast(' ').lowercase()]
    val route = ref.substringBeforeLast(' ', "").trim()
    return if (letter != null && BARE_REF.matches(route)) route to letter else ref to null
}

private fun numbered(ref: String, heading: String?): String =
    if (heading == null || parseRouteRef(ref).direction != null) ref else "$ref $heading"

/** How far back from a step a sign is looked for, in steps. */
private const val SIGN_LOOKBACK = 8
/** A signed direction is dropped when the stretch runs more than this far from it, in degrees. */
private const val HEADING_MAX_OFF_DEG = 135.0
/** ...measured only on a stretch at least this long. */
private const val HEADING_CHECK_MIN_M = 300.0
/** Between two signed directions, the leg has to run within this of one, in degrees. */
private const val HEADING_PICK_DEG = 60.0

/** The compass letters [text] puts after route number [number]: "E" for 80 in "toward I 80
 *  East: Sacramento", both for "I 5 North, I 5 South". The word before the number must be a
 *  route prefix, so "exit 80 east" is not read as one. */
private fun headingsIn(text: String, number: String): Set<String> {
    val w = words(text)
    val found = LinkedHashSet<String>()
    for (i in 1 until w.size - 1) {
        if (w[i] != number) continue
        val prefix = w[i - 1]
        if (!(prefix in ROUTE_WORDS || (prefix.length <= 3 && prefix.all { it.isLetter() }))) continue
        CARDINALS[w[i + 1]]?.let { found += it }
    }
    return found
}

private fun compassDeg(letter: String): Double = when (letter) { "N" -> 0.0; "E" -> 90.0; "S" -> 180.0; else -> 270.0 }
private fun degOff(a: Double, b: Double): Double = kotlin.math.abs(((a - b + 540.0) % 360.0) - 180.0)

/**
 * The compass letter a guide sign gave for route [ref], entered by `maneuvers[k]`: read from that
 * step's text, else from the steps before it that are unnamed (the ramp, the fork) or already on
 * the route. Router sign text is the only source. The letter is never worked out from the map
 * alone, because a route signed east can run north for miles. A sign that names one direction
 * is taken unless the leg runs the opposite way. A sign that names both ("I 5 North, I 5 South")
 * is settled by the leg's own bearing, which has to be within [HEADING_PICK_DEG] of one of them.
 * Null with no sign, or when the leg is too short to tell.
 */
fun signedHeading(maneuvers: List<app.vela.core.model.Maneuver>, k: Int, ref: String): String? {
    val refWords = words(ref)
    val number = refWords.firstOrNull { w -> w.any { it.isDigit() } }
    if (number == null || k !in maneuvers.indices) return null
    var signed: Set<String> = emptySet()
    var j = k
    while (j >= 0 && k - j <= SIGN_LOOKBACK) {
        val m = maneuvers[j]
        val onRoute = m.ref?.let { words(it) == refWords } == true
        if (j < k && m.road != null && !onRoute) break
        signed = headingsIn(m.instruction, number)
        if (signed.isNotEmpty()) break
        j--
    }
    if (signed.isEmpty() || signed.size > 2) return null
    val from = maneuvers[k].location
    val to = maneuvers.getOrNull(k + 1)?.location
    val bearing = to?.takeIf { from.distanceTo(it) >= HEADING_CHECK_MIN_M }?.let { from.bearingTo(it) }
    if (signed.size == 1) {
        val letter = signed.first()
        return letter.takeIf { bearing == null || degOff(bearing, compassDeg(letter)) <= HEADING_MAX_OFF_DEG }
    }
    if (bearing == null) return null
    return signed.firstOrNull { degOff(bearing, compassDeg(it)) <= HEADING_PICK_DEG }
}

/**
 * The label of the road being driven: `maneuvers[stepIndex]` is the next maneuver and
 * [toNextM] the distance to it. The leg's road, following its silent renames. A number takes the
 * letter a sign gave ([signedHeading]), else the one Google's step gave (`Maneuver.refHeading`). On an unnamed
 * stretch such as a ramp, with [orNext], the road the next maneuver enters; else null.
 */
fun roadLabelAt(maneuvers: List<app.vela.core.model.Maneuver>, stepIndex: Int, toNextM: Double, orNext: Boolean = false): String? =
    roadLabelAt(maneuvers, stepIndex, toNextM, orNext) { text, _ -> text }

/** [show] also receives whether the selected label came from a route number. */
fun <T : Any> roadLabelAt(
    maneuvers: List<app.vela.core.model.Maneuver>, stepIndex: Int, toNextM: Double, orNext: Boolean,
    show: (text: String, fromRef: Boolean) -> T,
): T? {
    maneuvers.getOrNull(stepIndex - 1)?.let { m ->
        val (name, ref) = m.roadAt(m.distanceMeters - toNextM)
        val google = m.shieldRefAt(m.distanceMeters - toNextM)?.let { parseRouteRef(it).direction }
        selectRoadLabel(name, ref, ref?.let { signedHeading(maneuvers, stepIndex - 1, it) ?: google }, show)?.let { return it }
    }
    if (!orNext) return null
    return maneuvers.getOrNull(stepIndex)?.let { next -> selectRoadLabel(next.road, next.ref, next.ref?.let { signedHeading(maneuvers, stepIndex, it) ?: next.refHeading }, show) }
}

private val FORK_NUMBER = Regex("""(?:Take\s+)?(\d{1,4}[A-Z]?)""", RegexOption.IGNORE_CASE)
private val FORK_REF = Regex("""${ROUTE_KEY.pattern}(?:\s+((?i:Business(?: Loop| Spur)?|Bus\.?)))?(?:\s+((?i:[NSEW]|North|South|East|West)))?""")
private fun forkNumber(text: String) = FORK_NUMBER.matchEntire(text.trim())?.groupValues?.get(1)?.uppercase()

/** The cue and, when needed, the road/ref labels that reproduce it in the existing trip format. */
internal class SparseFork(val text: String, val tripRef: String? = null, val tripRoad: String? = null)

/** A number-only fork cue gets its side from the maneuver and its route from the road entered. */
internal fun resolveSparseFork(m: Maneuver): SparseFork? {
    val side = when (m.type) {
        ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT -> "left"
        ManeuverType.FORK_RIGHT, ManeuverType.KEEP_RIGHT -> "right"
        else -> return null
    }
    val number = forkNumber(m.instruction) ?: return null
    val nav = NavStringsRegistry.current()
    val bare = m.instructionNoRoad
    if (!bare.isNullOrBlank() && forkNumber(bare) != number && bare != nav.phrase("fork", side, null, null, null, null)) return null
    fun phrase(target: String?) = nav.phrase("fork", side, target, null, null, null)
    val refs = mutableMapOf<String, Pair<String, Char?>>()
    for (label in listOfNotNull(m.ref, m.road)) {
        val text = label.trim()
        if (text.isEmpty() || text.equals(number, ignoreCase = true)) continue
        val key = routeKey(text)
        if (key == null) {
            // A separate street name is fine. An unrecognized ref or a different number is not.
            if (label == m.ref || FORK_NUMBER.matches(text)) return SparseFork(phrase(null))
            continue
        }
        val match = FORK_REF.matchEntire(text) ?: return SparseFork(phrase(null))
        if (key.second != number) return SparseFork(phrase(null))
        val base = when (key.first) {
            "I" -> "I-$number"
            "US" -> "US $number"
            else -> "${match.groupValues[1]} $number"
        } + match.groups[3]?.let { " ${it.value}" }.orEmpty()
        refs[label] = base to match.groups[4]?.value?.first()?.uppercaseChar()
    }
    val base = refs.values.map { it.first }.distinctBy { it.lowercase() }.singleOrNull() ?: return SparseFork(phrase(null))
    // refHeading belongs to the entered ref, never to a number or road name on its own.
    val separate = m.refHeading?.singleOrNull()?.takeIf { it in "NSEW" && m.ref in refs }
    val direction = (refs.values.mapNotNull { it.second } + listOfNotNull(separate)).distinct().singleOrNull()
    val target = if (direction == null) base else "$base $direction"
    if (separate == null) return SparseFork(phrase(target))
    // A replay has no separate heading. If the sources disagreed, neither saved route label may
    // put the discarded direction back. A street name that isn't a route label stays untouched.
    return SparseFork(phrase(target),
        tripRef = target.takeIf { direction != refs[m.ref]?.second },
        tripRoad = base.takeIf { direction == null && refs[m.road]?.second != null })
}
