package app.vela.core.search

import app.vela.core.model.Place
import java.util.concurrent.ConcurrentHashMap

/**
 * The businesses a search found hiding their address ([Place.locationHidden]), by Google feature
 * id, for the life of the process. A place's details, a list row or a recent entry made from it
 * later is a new [Place] without the flag; [has] still knows it, so it gets no pin and no
 * Directions wherever it shows up. Nothing is stored.
 */
object UnlocatedPlaces {
    private const val MAX = 500
    private val ids: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Remembers [p] when it hides its location. */
    fun note(p: Place) {
        if (!p.locationHidden) return
        val key = p.featureId ?: return
        if (ids.size >= MAX) ids.clear()
        ids += key
    }

    /** [p] hides its location: flagged itself, or the same Google place was. */
    fun has(p: Place): Boolean = p.locationHidden || has(p.featureId)

    /** The place with this Google feature id hides its location. */
    fun has(featureId: String?): Boolean = featureId != null && featureId in ids

    internal fun clear() = ids.clear()
}
