package app.vela.ui.place

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap

/**
 * The topic chips the hidden reviews page showed ("wait time ×139"), by feature id: the Reviews tab
 * uses them when the place's own search reply named none. They are not written into the place, where
 * they would outrank the reply's chips.
 */
object ReviewTopicsSink {
    val scraped: SnapshotStateMap<String, List<String>> = mutableStateMapOf()
    private const val MAX_PLACES = 50

    /** Main thread. */
    fun offer(featureId: String, chips: List<String>) {
        if (chips.isEmpty()) return
        scraped[featureId] = chips
        while (scraped.size > MAX_PLACES) scraped.remove(scraped.keys.firstOrNull { it != featureId } ?: break)
    }
}
