package app.vela.ui.map

/**
 * Formats the per-kind breakdown on `VelaPlaceLoad google requests: N (light|full)`: which kinds
 * of Google request ([app.vela.core.net.GoogleUsage]) grew between tap and settle, largest first.
 */
internal object PlaceLoadTally {
    /** ` [page resources 31, images 7, search 4]` for kinds that grew; empty when none did. */
    fun kindsSuffix(before: Map<String, Int>, after: Map<String, Int>, top: Int = 6): String {
        val grew = after.mapNotNull { (k, n) -> (n - (before[k] ?: 0)).takeIf { it > 0 }?.let { k to it } }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
        if (grew.isEmpty()) return ""
        return grew.take(top).joinToString(", ", prefix = " [", postfix = "]") { "${it.first} ${it.second}" }
    }
}
