package app.vela.ui.map

import androidx.compose.runtime.mutableIntStateOf
import app.vela.core.model.Review

/**
 * Who took a photo and when, for the viewer's credit ("Name · 4 months ago"). Google's photo pages name no
 * author, but a photo that is also in a loaded review has one, so the reviewers are remembered here by image
 * id as the reviews land. No request of its own.
 */
internal object PhotoCredits {
    private const val MAX = 600
    data class Credit(val author: String, val whenText: String?, val avatarUrl: String?) {
        /** The pill text: "Name · age", or the bare name when no age is known. */
        val caption: String get() = captionWith(null)

        /** The pill text with [fallbackAge] (the gallery's own date for the photo) standing in when the credit has no age. */
        fun captionWith(fallbackAge: String?): String {
            val age = whenText?.takeIf { it.isNotBlank() } ?: fallbackAge?.takeIf { it.isNotBlank() }
            return if (age == null) author else "$author · $age"
        }
    }

    /** Bumped on every change so a viewer that is already open (reviews still arriving) redraws its pill. */
    private val version = mutableIntStateOf(0)

    private val map = object : LinkedHashMap<String, Credit>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Credit>?): Boolean = size > MAX
    }

    fun put(url: String, credit: Credit) {
        if (credit.author.isBlank()) return
        synchronized(map) { map[imageKey(url)] = credit }
        version.intValue++
    }

    /** The reviewers of [reviews] credit their photos; a fresher load of the same review replaces its older credit ("2 hours ago" goes stale). */
    fun addReviews(reviews: List<Review>) {
        val entries = ArrayList<Pair<String, Credit>>()
        for (r in reviews) {
            if (r.photos.isEmpty() || r.author.isBlank()) continue
            val credit = Credit(r.author, r.relativeTime, r.authorPhoto?.takeIf { it.isNotBlank() })
            for (u in r.photos) entries.add(imageKey(u) to credit)
        }
        if (entries.isEmpty()) return
        synchronized(map) { for ((k, c) in entries) map[k] = c }
        version.intValue++
    }

    fun of(url: String): Credit? {
        version.intValue // read in composition: a credit that lands later redraws the pill
        return synchronized(map) { map[imageKey(url)] }
    }

    /** The pill caption for [url], or null when the photo has no known author. */
    fun caption(url: String): String? = of(url)?.caption

    fun clear() { synchronized(map) { map.clear() }; version.intValue++ }
}
