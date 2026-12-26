package app.vela.ui.map

import app.vela.core.data.PlaceActivity
import app.vela.core.data.PlaceActivityStore
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.placedata.AmbientSubLabel

/**
 * What the map remembers of places the user opened, for the ambient labels' second line
 * ([AmbientSubLabel]). Two inputs, both already in memory: the place a closed sheet held (its live
 * busyness included), and the "You" page activity log ([PlaceActivityStore], kind viewed) the view model
 * already keeps in its state. Written when a sheet closes or the log changes (the same moments the view
 * model updates it), read when the ambient features are built; never per frame, and it never fetches.
 */
object AmbientSubMemory {
    @Volatile private var seen: List<AmbientSubLabel.Seen> = emptyList()
    @Volatile private var viewed: List<AmbientSubLabel.Viewed> = emptyList()

    private val changes = androidx.compose.runtime.mutableIntStateOf(0)
    /** Bumped whenever either set changes; the map reads it in composition, so a changed set is drawn once. */
    var revision: Int
        get() = changes.intValue
        private set(v) { changes.intValue = v }

    fun noteClosed(place: Place, nowMs: Long = System.currentTimeMillis()) {
        val next = AmbientSubLabel.remember(seen, AmbientSubLabel.Seen(place.name, place.location, place.popularTimes?.live, nowMs, place.category), nowMs)
        if (next != seen) revision++
        seen = next
    }

    /** Replaces the opened-places set from the activity log (an empty log, as after Clear history, empties it). */
    fun setActivity(log: List<PlaceActivity>, nowMs: Long = System.currentTimeMillis()) {
        val next = AmbientSubLabel.newestViewed(
            log.filter { it.kind == PlaceActivityStore.KIND_VIEWED }.map { AmbientSubLabel.Viewed(it.place.id, it.place.name, LatLng(it.place.lat, it.place.lng), it.at) },
            nowMs,
        )
        if (next != viewed) revision++
        viewed = next
    }

    /** Clear history: nothing is remembered any more. */
    fun clear() {
        if (seen.isNotEmpty() || viewed.isNotEmpty()) revision++
        seen = emptyList()
        viewed = emptyList()
    }

    /** The second-line lookup for one upload, or null while nothing is remembered (the common case costs nothing). */
    fun lookup(nowMs: Long, recentlyViewedText: String): ((String, LatLng) -> String?)? {
        val s = seen
        val v = viewed
        if (s.isEmpty() && v.isEmpty()) return null
        return { name, at -> AmbientSubLabel.lineFor(s, v, name, at, nowMs, recentlyViewedText) }
    }

    /** The remembered places by second line for the open places layers' text-field (see [AmbientSubLabel.placeKeys]); empty while nothing is remembered. */
    fun placeKeys(nowMs: Long, recentlyViewedText: String): List<AmbientSubLabel.LineKeys> {
        val s = seen
        val v = viewed
        if (s.isEmpty() && v.isEmpty()) return emptyList()
        return AmbientSubLabel.placeKeys(s, v, nowMs, recentlyViewedText)
    }

}
