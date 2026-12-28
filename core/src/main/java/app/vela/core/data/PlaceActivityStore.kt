package app.vela.core.data

import android.content.Context
import app.vela.core.model.SavedPlace
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** One thing done with a place: looked at, got directions to, called, shared or saved ([kind], one of
 *  the [PlaceActivityStore] KIND_ constants), at [at] epoch ms. Google's "You" page lists the same. */
@Serializable
data class PlaceActivity(val place: SavedPlace, val kind: String, val at: Long)

/**
 * What you did with places, most recent first (2026-10-05): the "You" page's Recent activity. Kept
 * on the phone only, never in a diagnostics export; Settings > Privacy > Clear history empties it.
 * The same place and kind within [MERGE_MS] is one entry (moved to the top), so looking at a place
 * twice in a minute is not two rows. Capped at [CAP] entries.
 */
@Singleton
class PlaceActivityStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("vela_place_activity", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun activity(): List<PlaceActivity> = prefs.getString(KEY, null)
        ?.let { raw -> runCatching { json.decodeFromString<List<PlaceActivity>>(raw) }.getOrNull() }
        .orEmpty()

    fun record(place: SavedPlace, kind: String, now: Long = System.currentTimeMillis()): List<PlaceActivity> {
        if (place.name.isBlank()) return activity()
        val updated = merged(activity(), PlaceActivity(place, kind, now))
        prefs.edit().putString(KEY, json.encodeToString(updated)).apply()
        return updated
    }

    fun remove(entry: PlaceActivity): List<PlaceActivity> {
        val updated = activity().filterNot { it.place.id == entry.place.id && it.kind == entry.kind && it.at == entry.at }
        prefs.edit().putString(KEY, json.encodeToString(updated)).apply()
        return updated
    }

    fun clear() = prefs.edit().remove(KEY).apply()

    companion object {
        const val KIND_VIEWED = "viewed"
        const val KIND_DIRECTIONS = "directions"
        const val KIND_CALLED = "called"
        const val KIND_SHARED = "shared"
        const val KIND_SAVED = "saved"
        private const val KEY = "activity"
        const val CAP = 300
        const val MERGE_MS = 30 * 60_000L

        /** [entry] on top of [list]: an entry for the same place and kind within [MERGE_MS] is
         *  replaced, not repeated; the result is capped at [CAP]. */
        fun merged(list: List<PlaceActivity>, entry: PlaceActivity): List<PlaceActivity> =
            (listOf(entry) + list.filterNot { it.place.id == entry.place.id && it.kind == entry.kind && entry.at - it.at < MERGE_MS })
                .take(CAP)
    }
}
