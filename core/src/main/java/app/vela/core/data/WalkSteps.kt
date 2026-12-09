package app.vela.core.data

import app.vela.core.data.naming.LineNamer
import app.vela.core.data.naming.NamedLine
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.TravelMode

/**
 * The open foot router's walk made readable (SPEC 4.3, Walking). Where sidewalks and crossings are
 * mapped as ways of their own, the router walks them and has no street name for them: every turn
 * comes out bare, and each crossing between two sidewalks is a pair of turns a few meters apart
 * ("Turn right, then turn left"). [tidy] names the walk from the map tiles, as Google's walk is
 * named, and folds each such pair into the movement it is.
 */
object WalkSteps {
    private val TURNS = setOf(
        ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
        ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT,
    )
    /** The steps [LineNamer] can make again from the line's bends. A walk with any other (a ferry,
     *  a roundabout, a U-turn) keeps the router's steps. */
    private val PLAIN = TURNS + setOf(ManeuverType.DEPART, ManeuverType.ARRIVE, ManeuverType.CONTINUE, ManeuverType.STRAIGHT)

    /** The departure and the lefts and rights of [r] that name a road or a number. */
    fun namedSteps(r: Route): Int = r.maneuvers.count { (it.type in TURNS || it.type == ManeuverType.DEPART) && (it.road != null || it.ref != null) }

    /** True when naming [r] from the tiles could add a name: a single-leg walk of plain steps with
     *  a turn or a departure that names nothing. */
    fun nameable(r: Route): Boolean {
        if (r.legs.size != 1 || r.polyline.size < 2) return false
        val ferry = app.vela.core.i18n.NavStringsRegistry.current().ferry()
        if (r.maneuvers.any { it.type !in PLAIN || it.instruction == ferry }) return false
        return r.maneuvers.any { (it.type in TURNS || it.type == ManeuverType.DEPART) && it.road == null && it.ref == null }
    }

    /**
     * [r] named from [lines] (the tiles along it) by [LineNamer] on foot, and with each turn
     * followed within [jogM] meters by another taken as one movement ([TrackRide.withoutJogs]);
     * [lines] null skips the naming, [jogM] null the folding. The named steps replace the router's
     * only when they name more of the departure and the turns. The line, the source and the times
     * are the router's. [Route.made] says what changed: `walkNamed` and `walkJogs=<steps folded>`.
     */
    fun tidy(r: Route, lines: List<NamedLine>?, jogM: Double?): Route {
        var out = r
        val notes = ArrayList<String>()
        if (lines != null && nameable(r)) {
            val named = runCatching { LineNamer.name(r, lines, TravelMode.WALK) }.getOrNull()
            if (named != null && namedSteps(named) > namedSteps(r)) {
                out = named.copy(source = r.source, provisional = r.provisional, abbreviatedSteps = r.abbreviatedSteps, made = r.made)
                notes += "walkNamed"
            }
        }
        if (jogM != null) {
            val before = out.maneuvers.size
            val folded = TrackRide.withoutJogs(out, pairM = jogM)
            if (folded !== out) {
                notes += "walkJogs=${before - folded.maneuvers.size}"
                out = folded
            }
        }
        if (notes.isEmpty()) return r
        return out.copy(made = (listOf(r.made).filter { it.isNotBlank() } + notes).joinToString(" "))
    }
}
