package app.vela.core.nav

import app.vela.core.i18n.NavStrings
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType

/**
 * What the turn card says about a road when the step itself says too little or too much: which number stands on the sign, and which
 * street a nameless fork leads to. Nothing here changes a step: the voice, the step list and the car say what they said.
 */
object CardRoad {
    private val COUNTY = Regex("^(CR|CTH|CSAH|CO RD|COUNTY)\\b", RegexOption.IGNORE_CASE)
    private val INTERSTATE = Regex("^I[- ]?\\d", RegexOption.IGNORE_CASE)
    private const val CITY_WORDS = "street|st|avenue|ave|boulevard|blvd|road|rd|drive|dr|lane|ln|court|ct|place|pl|way"
    private const val STREET_WORDS = "$CITY_WORDS|parkway|pkwy|trail|trl|terrace|ter|circle|cir|highway|expressway|freeway|turnpike"
    private const val WAY_AFTER = "(\\s+(n|s|e|w|ne|nw|se|sw|north|south|east|west|northeast|northwest|southeast|southwest))?\\s*$"
    private val STREET_END = Regex("\\b($STREET_WORDS)$WAY_AFTER", RegexOption.IGNORE_CASE)
    /** A name that closes with a city street's word; a highway, trail or parkway can be a freeway. */
    private val CITY_END = Regex("\\b($CITY_WORDS)$WAY_AFTER", RegexOption.IGNORE_CASE)
    private val STREET = Regex("\\b($STREET_WORDS)\\b", RegexOption.IGNORE_CASE)
    /** All of a sign's branch is a route: "301 West", "US 101 S", "22X". */
    private val BRANCH = Regex("^((?:[A-Za-z]{1,3}[- ]?)?\\d+[A-Za-z]?)(?:\\s+(north|south|east|west|[NSEW]))?$", RegexOption.IGNORE_CASE)
    private val SILENT = setOf(ManeuverType.CONTINUE, ManeuverType.STRAIGHT)
    private val FREEWAY_ENTRY = setOf(
        ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.MERGE, ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT,
        ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT, ManeuverType.DEPART,
    )
    private val FORKS = FREEWAY_ENTRY - ManeuverType.DEPART

    /** The arrival's card takes over from a last fork ([held]) this close to the destination. */
    const val ARRIVE_M = 150.0

    /** A county road's number ("CR E6"): no sign for a road that has a name. */
    fun isCounty(ref: String?): Boolean = ref != null && COUNTY.containsMatchIn(ref.trim())

    /** The step's number for the card's shield: none for a named county road, and a merge with no sign of its own takes the route the
     *  sign before it led to ([mergeRef]). */
    fun ref(steps: List<Maneuver>, i: Int, strings: NavStrings = NavStringsRegistry.current()): String? {
        val m = steps.getOrNull(i) ?: return null
        if (isCounty(m.ref) && !m.road.isNullOrBlank()) return null
        return m.shieldRef ?: mergeRef(steps, i, strings)
    }

    /** "301 W" for a merge onto a named road after a step signed "toward 301 West": the driver followed that sign and looks for it here.
     *  Only a sign that is a bare route, not one with towns of its own ("I 80 E: Sacramento"), which was that step's. */
    fun mergeRef(steps: List<Maneuver>, i: Int, strings: NavStrings = NavStringsRegistry.current()): String? {
        val m = steps.getOrNull(i)?.takeIf { it.type == ManeuverType.MERGE && it.ref.isNullOrBlank() && !it.road.isNullOrBlank() } ?: return null
        if (strings.signDestination(m.instruction) != null) return null
        val sign = steps.getOrNull(i - 1)?.let { strings.signDestination(it.instruction) }?.takeIf { ':' !in it } ?: return null
        val branch = sign.split(',', ';', '/').first().trim()
        if (STREET.containsMatchIn(branch)) return null
        val (route, way) = BRANCH.find(branch)?.destructured ?: return null
        return route.uppercase() + if (way.isEmpty()) "" else " " + way.first().uppercase()
    }

    /** The second route of the sign a merge takes its number from ("99 North, 70"): it shares the sign, so it stands beside the first,
     *  as a bare number. Null for a sign with one route. */
    fun mergeExtraRef(steps: List<Maneuver>, i: Int, strings: NavStrings = NavStringsRegistry.current()): String? {
        val first = mergeRef(steps, i, strings) ?: return null
        val sign = steps.getOrNull(i - 1)?.let { strings.signDestination(it.instruction) } ?: return null
        return sign.split(',', ';', '/').drop(1).map { it.trim() }.filterNot { STREET.containsMatchIn(it) }
            .firstNotNullOfOrNull { BRANCH.find(it)?.groupValues?.get(1)?.uppercase() }
            ?.takeUnless { first == it || first.startsWith("$it ") }
    }

    /** Whether the road ([name], [ref]) of the leg that starts at step [i] goes by its number: an Interstate, a road with no name, and a
     *  named one entered as a freeway is (over a ramp, a merge, a fork). A street that also carries a number goes by its name. */
    fun byNumber(steps: List<Maneuver>, i: Int, name: String?, ref: String?): Boolean {
        if (ref.isNullOrBlank()) return false
        if (name.isNullOrBlank() || INTERSTATE.containsMatchIn(ref.trim())) return true
        if (isCounty(ref) || CITY_END.containsMatchIn(name)) return false
        var k = i
        while (k > 0 && steps.getOrNull(k)?.type in SILENT) k--
        return steps.getOrNull(k)?.type in FREEWAY_ENTRY
    }

    /** The shield of the road being driven, [traveledM] into the leg that starts at step [i]. */
    fun driven(steps: List<Maneuver>, i: Int, traveledM: Double): String? {
        val m = steps.getOrNull(i) ?: return null
        val (name, ref) = m.roadAt(traveledM)
        return m.shieldRefAt(traveledM).takeIf { byNumber(steps, i, name, ref) }
    }

    /** [ref] with the way it runs ("I 80 E"), where the number says it: one and two digit Interstates and US routes run east and west with
     *  an even number, north and south with an odd one. From the first step's point to the next one's. */
    fun withWay(ref: String, steps: List<Maneuver>): String {
        val n = Regex("^(?:I|US)[- ]?(\\d{1,2})$", RegexOption.IGNORE_CASE).find(ref.trim())?.groupValues?.get(1)?.toInt() ?: return ref
        val a = steps.getOrNull(0)?.location ?: return ref
        val b = steps.getOrNull(1)?.location ?: return ref
        return ref.trim() + if (n % 2 == 0) (if (b.lng >= a.lng) " E" else " W") else if (b.lat >= a.lat) " N" else " S"
    }

    private fun nameless(m: Maneuver) = m.type in FORKS && m.road.isNullOrBlank() && m.ref.isNullOrBlank()

    /** The destination's street, for a fork, ramp or merge that names nothing and leads straight to the arrival, over one more such step at
     *  most: the last road of the trip is the one the address stands on. Null when the address does not begin with a street. */
    fun lastStreet(steps: List<Maneuver>, i: Int, address: String?): String? {
        val m = steps.getOrNull(i)?.takeIf(::nameless) ?: return null
        if (NavStringsRegistry.current().signDestination(m.instruction) != null) return null
        val next = steps.getOrNull(i + 1) ?: return null
        val last = next.type == ManeuverType.ARRIVE || nameless(next) && steps.getOrNull(i + 2)?.type == ManeuverType.ARRIVE
        val street = address?.substringBefore(',')?.trim()?.replace(Regex("^\\d+[A-Za-z]?\\s+"), "") ?: return null
        return street.takeIf { last && it.length in 4..48 && STREET_END.containsMatchIn(it) }
    }

    /** The step whose card shows while the arrival at step [i] is still over [ARRIVE_M] away: a last nameless fork ends at its point, and
     *  the card went over to "Arrive" up to a kilometer early. [i] when nothing is held. */
    fun held(steps: List<Maneuver>, i: Int, remainingM: Double): Int =
        if (steps.getOrNull(i)?.type == ManeuverType.ARRIVE && remainingM > ARRIVE_M && steps.getOrNull(i - 1)?.let(::nameless) == true) i - 1 else i
}
