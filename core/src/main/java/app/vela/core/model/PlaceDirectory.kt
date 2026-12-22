package app.vela.core.model

import java.text.Normalizer

/** Google's "Directory" of a big place, an airport or a mall: the [places] inside it and the [groups] ("Food & Drink") over them, both in Google's order. */
data class PlaceDirectory(val groups: List<DirectoryGroup>, val places: List<DirectoryPlace>) {
    /**
     * The places in [group] (null for all) whose name or category holds every word of [query], accents and case folded. A name that holds
     * the whole query comes first; otherwise Google's order stands. Done on the phone.
     */
    fun matching(query: String, group: String? = null): List<DirectoryPlace> {
        val ids = group?.let { g -> groups.firstOrNull { it.label == g }?.featureIds.orEmpty().toSet() }
        val pool = if (ids == null) places else places.filter { it.featureId in ids }
        val q = fold(query)
        if (q.isEmpty()) return pool
        val words = q.split(' ')
        return pool.filter { p -> val text = fold(p.name + " " + p.category.orEmpty()); words.all { it in text } }
            .sortedBy { if (q in fold(it.name)) 0 else 1 }
    }

    companion object {
        private val HOST = Regex("airport|terminal|mall|shopping (cent|plaza)|outlet|department store|hospital|university|campus|stadium|arena|convention", RegexOption.IGNORE_CASE)

        /** A category whose places usually have a directory, so worth the details lookup even when the rest of the listing is there. English categories only. */
        fun likelyHost(category: String?): Boolean = category != null && HOST.containsMatchIn(category)

        private val MARKS = Regex("\\p{Mn}+")
        private val SPACES = Regex("\\s+")
        private fun fold(s: String): String = MARKS.replace(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD), "").replace(SPACES, " ").trim()
    }
}

/** One group of a directory: its label as Google wrote it and the places under it by feature id. A place can be in several. */
data class DirectoryGroup(val label: String, val featureIds: List<String>)

/** One place inside a bigger one. */
data class DirectoryPlace(
    val featureId: String,
    val name: String,
    val location: LatLng,
    val category: String? = null,
    val rating: Double? = null,
    val reviewCount: Int? = null,
    /** Google's thumbnail, on a few featured entries. */
    val photoUrl: String? = null,
)
