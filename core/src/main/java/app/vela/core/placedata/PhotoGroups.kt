package app.vela.core.placedata

import app.vela.core.util.PhotoAge

/** One chip of the Photos tab: [indices] are positions in the place's photo list, in the order the chip shows them. */
data class PhotoGroup(val token: String, val label: String, val indices: List<Int>)

object PhotoGroups {
    const val LATEST = "latest"

    /** These two come first. */
    private val FIRST = listOf("Food & drink", "Vibe")

    /**
     * The chips of a gallery whose photos carry categories ([categories] and [dates] line up with the photo list of [count]): Latest
     * (the photos with a readable date, newest first) when any, then each category that holds a photo, Food & drink and Vibe first
     * and the rest in the order they first appear. A photo shows under the one category it was filed in. No categories gives no chips,
     * so a flat gallery stays flat.
     */
    fun chips(categories: List<String?>, dates: List<String?>, count: Int): List<PhotoGroup> {
        val byCategory = LinkedHashMap<String, MutableList<Int>>()
        for (i in 0 until count) categories.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { byCategory.getOrPut(it) { ArrayList() } += i }
        if (byCategory.isEmpty()) return emptyList()
        val out = ArrayList<PhotoGroup>()
        val dated = (0 until count).filter { PhotoAge.parts(dates.getOrNull(it)) != null }.sortedByDescending { dates[it] }
        if (dated.isNotEmpty()) out += PhotoGroup(LATEST, "Latest", dated)
        byCategory.entries.sortedBy { e -> FIRST.indexOf(e.key).let { if (it < 0) FIRST.size else it } }
            .mapTo(out) { PhotoGroup(it.key, it.key, it.value) }
        return out
    }
}
