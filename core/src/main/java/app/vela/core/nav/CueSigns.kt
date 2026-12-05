package app.vela.core.nav

import app.vela.core.i18n.NavStrings
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.util.RoadNameShort

/** Signs that can replace their exact words in a car cue. A null [Badge.type] is an exit tab. */
object CueSigns {
    data class Badge(val label: String, val type: ShieldType? = null, val direction: String? = null)
    data class Cue(val text: String, val signs: List<Pair<IntRange, Badge>>)

    private const val ID = ExitLabel.NUMBER_PATTERN
    private val id = Regex("""(?<![\p{L}\p{N}])$ID\b""")
    private val exit = Regex("""(?:^|\b(?:take|past)\h+(?:the\h+)?)(exit\h+$ID)\b""", RegexOption.IGNORE_CASE)
    private val exitTail = Regex("""(?:\h*[-\u2013/;]|[.]\d|\h+(?:or|and)\h+(?:exit\h+)?\d)""", RegexOption.IGNORE_CASE)

    private const val MODIFIER = """(?:Hist(?:oric)?|Bus(?:iness)?|Alt(?:ernate)?|Bypass|Spur|Truck|Loop)"""
    private const val CARDINAL = """(?:North(?:bound)?|South(?:bound)?|East(?:bound)?|West(?:bound)?|[NSEW])"""
    private const val PREFIX = """(?:(?i:Interstate|I|(?:U\.S\.|US)(?:[ -]?(?:Hwy|Highway|Route))?|State Route|SR|Highway|Hwy)|[A-Z]{2})"""
    private val route = Regex(
        """(?<![\w-])(?:((?i:$MODIFIER|exit))\.?\h+)?($PREFIX)[ \u2010\u2011-]?([0-9]{1,4}[A-Za-z]?)\b(?:\h+((?i:$CARDINAL))\b)?""",
    )
    private val modifiedAfter = Regex(
        """(?:\h+(?:$MODIFIER|[NS][EW]|[NSEW]B)\b|[-\u2010\u2011]|[.]\d|\h*(?:/|\bor\b)\h*(?:$CARDINAL\b|[0-9]))""",
        RegexOption.IGNORE_CASE,
    )

    private val MatchResult.letter get() = groups[4]?.value?.first()?.uppercaseChar()

    private fun MatchResult.shape(): ShieldType? = when (routeFamily(groupValues[2])) {
        "I" -> ShieldType.INTERSTATE
        "US" -> ShieldType.US_ROUTE
        "S" -> ShieldType.STATE
        else -> null
    }

    fun cue(text: String, maneuver: Maneuver, strings: NavStrings): Cue =
        signedContinue(text, maneuver, strings) ?: Cue(text, inText(text, maneuver, strings))

    /** A number alone in a Continue cue can name the signed road this step enters. Confirm the
     *  whole road operand, so an exit, town or second number never gains the step's heading. */
    private fun signedContinue(text: String, maneuver: Maneuver, strings: NavStrings): Cue? {
        if (maneuver.type != ManeuverType.CONTINUE && maneuver.type != ManeuverType.STRAIGHT) return null
        val ref = route.matchEntire(maneuver.ref?.trim() ?: return null) ?: return null
        if (ref.groups[1] != null) return null
        val shape = ref.shape() ?: return null
        val number = ref.groupValues[3]
        val heading = maneuver.refHeading?.let {
            it.singleOrNull()?.uppercaseChar()?.takeIf { c -> c in "NSEW" } ?: return null
        } ?: ref.letter
        if (ref.letter != null && ref.letter != heading) return null
        fun agrees(m: MatchResult) = m.groups[1] == null && m.shape() == shape &&
            (shape != ShieldType.STATE || m.groupValues[2].equals(ref.groupValues[2], ignoreCase = true)) &&
            m.groupValues[3].equals(number, ignoreCase = true) &&
            (m.letter == null || m.letter == heading)
        val road = maneuver.road?.trim()
        if (!road.isNullOrEmpty() && !road.equals(number, ignoreCase = true) && route.matchEntire(road)?.let(::agrees) != true) return null

        val unsigned = ref.groups[4]?.let { ref.value.take(it.range.first).trimEnd() } ?: ref.value
        for (operand in listOfNotNull(route.find(text)?.value, road, unsigned, number).distinct()) {
            val printed = route.matchEntire(operand)
            if (!operand.equals(number, ignoreCase = true) && (printed == null || !agrees(printed))) continue
            val base = printed?.value ?: unsigned
            val signed = if (heading == null || printed?.letter != null) base else "$base $heading"
            val full = when (text) {
                operand -> signed
                strings.continueOn(operand) -> strings.continueOn(signed)
                strings.phrase("continue", null, operand, null, null, null) -> strings.phrase("continue", null, signed, null, null, null)
                else -> continue
            }
            // A localized road can touch the preceding word. Its known range needs no word boundary.
            val at = full.indexOf(signed)
            if (at >= 0) return Cue(full, listOf((at until at + signed.length) to Badge(number.uppercase(), shape, heading?.toString())))
        }
        return null
    }

    fun inText(text: String, maneuver: Maneuver, strings: NavStrings): List<Pair<IntRange, Badge>> = buildList {
        val street = maneuver.road?.takeIf { it.isNotBlank() }?.let { RoadNameShort.inText(it, it) }
        val at = street?.let { text.indexOf(it, ignoreCase = true) } ?: -1
        fun insideStreet(range: IntRange): Boolean = at >= 0 && street != null && range.first >= at &&
            range.last < at + street.length && range.last - range.first + 1 < street.length
        if (maneuver.instruction.isNotBlank() && maneuver.type != ManeuverType.ROUNDABOUT && maneuver.type != ManeuverType.EXIT_ROUNDABOUT) {
            exitIn(text, strings)?.takeUnless { insideStreet(it.first) }?.let { add(it) }
        }
        for (m in route.findAll(text)) {
            if (size == 3) break
            if (m.groups[1] != null || modifiedAfter.matchesAt(text, m.range.last + 1) || insideStreet(m.range)) continue
            val shape = m.shape() ?: continue
            add(m.range to Badge(m.groupValues[3].uppercase(), shape, m.letter?.toString()))
        }
    }

    private fun exitIn(text: String, strings: NavStrings): Pair<IntRange, Badge>? {
        exit.find(text)?.groups?.get(1)?.let { m ->
            if (exitTail.matchesAt(text, m.range.last + 1)) return null
            return m.range to Badge(m.value.replaceFirstChar { it.uppercaseChar() })
        }
        // The translated off-ramp clause confirms the number, including in number-first languages.
        val number = id.find(text) ?: return null
        if (exitTail.matchesAt(text, number.range.last + 1)) return null
        val clause = strings.phrase("off ramp", null, null, null, number.value, null)
        if (number.range.last >= clause.length || !text.startsWith(clause, ignoreCase = true)) return null
        return number.range to Badge(number.value)
    }
}
