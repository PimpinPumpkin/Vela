package app.vela.core.data.naming

import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.distanceTo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The steps for each stretch where Google's line leaves the open route ([HybridRoute]), from the
 * best source that answers before the route has to go out: the map matcher with the open
 * router's lane detail, then the map tiles, then the line's bends alone.
 *
 * The tiles are read beside the matcher, not after it: [hedgeAfterMs] into a match that has not
 * answered, or at once when it fails. A slow matcher then costs no names, because the tiles are
 * in hand when the deadline passes. A matcher that answers sooner costs no tile request.
 *
 * What a stretch has when the deadline passes is kept ([inHand]): a finished match stays when
 * its lanes did not come, and one slow stretch does not cost the others their names. A match
 * whose road pieces did not come ([Named.noEdges]) has no names on its turns. It keeps its own
 * steps, its forks, exits and signs, and the tiles only name its bare turns ([withTileNames]). It
 * stays [Named.noEdges], so the route is short of names and the drive asks for it again.
 */
class StretchNamer(
    /** The matcher's steps for the stretch, or null when it has none. */
    private val match: suspend (HybridRoute.Stretch) -> Named?,
    /** The matched steps with lane detail, or null to keep them as they are. */
    private val lanes: suspend (HybridRoute.Stretch, Named) -> Named?,
    /** The stretch named from the map tiles, bare where they have no name. With `fetch` false
     *  only tiles already read are used. Null when the stretch cannot be made into steps at all. */
    private val tiles: suspend (HybridRoute.Stretch, fetch: Boolean) -> Named?,
    private val hedgeAfterMs: Long,
) {
    enum class Source { MATCHED, TILES, BARE }

    /** One stretch's steps and what they came from. [names] counts the matcher's turn names kept,
     *  renamed and dropped. */
    class Named(
        val steps: List<Maneuver>, val source: Source,
        val lanes: Boolean = false, val names: IntArray = IntArray(3), val noEdges: Boolean = false,
    )

    private val best = ConcurrentHashMap<HybridRoute.Stretch, Named>()

    /** The best steps for [st]. Run under the route's deadline; what is finished when it passes
     *  is still there for [inHand]. */
    suspend fun name(st: HybridRoute.Stretch): Named? = coroutineScope {
        val failed = CompletableDeferred<Unit>()
        val hedge = async {
            withTimeoutOrNull(hedgeAfterMs) { failed.await() }
            tiles(st, true)
        }
        val m = match(st)
        if (m != null && m.noEdges) {
            // A match whose road pieces did not come back has no street name on any turn. Its
            // steps are still the road network's; the tiles add names to them.
            best[st] = m
            failed.complete(Unit)
            withoutEdges(m, hedge.await()).also { best[st] = it }
        } else if (m != null) {
            hedge.cancel()
            best[st] = m
            // The matcher's call blocks, so a deadline that passed during it is only seen here.
            currentCoroutineContext().ensureActive()
            val detailed = lanes(st, m)
            if (detailed != null) best[st] = detailed
            detailed ?: m
        } else {
            failed.complete(Unit)
            hedge.await()?.also { best[st] = it }
        }
    }

    /** After the deadline: what [name] finished for [st], else the stretch named from the tiles
     *  already read. No request is made. */
    suspend fun inHand(st: HybridRoute.Stretch): Named? {
        val have = best[st]
        if (have != null && !have.noEdges) return have
        val t = tiles(st, false)
        return (if (have == null) t else withoutEdges(have, t))?.also { best[st] = it }
    }

    /** [m], a match whose road pieces did not come, with what the tiles read for the stretch
     *  ([t]): its own steps with the tiles' names ([withTileNames]), or with the switch
     *  `matchKeepsSteps` off the tiles' steps when they have names. */
    private fun withoutEdges(m: Named, t: Named?): Named = when {
        t == null || t.source != Source.TILES -> m
        !NamingDials.matchKeepsSteps() -> t
        else -> Named(withTileNames(m.steps, t.steps, NamingDials.matchTileNameM()), Source.MATCHED, m.lanes, m.names, noEdges = true)
    }

    /** What each stretch ended up with. */
    fun result(st: HybridRoute.Stretch): Named? = best[st]

    companion object {
        /** A tile step this near a bare turn of a match gives it its name ([withTileNames]). */
        const val TILE_NAME_M = 40.0
        private val PLAIN_TURNS = setOf(
            ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
            ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT,
        )

        /**
         * [match] with each plain turn that has no street name and no sign named from the tiles:
         * the tiles' step of the same type within [nearM], nearest first, each used once. Every
         * other step of the match stays as it is: a fork, an exit or a ramp keeps its type, its
         * place, its number and its sign, which the tiles do not have.
         */
        internal fun withTileNames(match: List<Maneuver>, tiles: List<Maneuver>, nearM: Double): List<Maneuver> {
            val used = HashSet<Int>()
            return match.map { m ->
                if (m.type !in PLAIN_TURNS || m.road != null || m.instruction != m.instructionNoRoad) return@map m
                val k = tiles.indices.filter { it !in used && tiles[it].type == m.type && tiles[it].road != null && tiles[it].location.distanceTo(m.location) <= nearM }
                    .minByOrNull { tiles[it].location.distanceTo(m.location) } ?: return@map m
                used += k
                val t = tiles[k]
                m.copy(instruction = t.instruction, instructionNoRoad = t.instructionNoRoad ?: m.instructionNoRoad, road = t.road, ref = t.ref, refHeading = t.refHeading ?: m.refHeading)
            }
        }
    }
}
