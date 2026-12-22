package app.vela.core.indoor

/**
 * Overpass answers a query that ran out of memory or time with HTTP 200, whatever elements it had gathered
 * (usually none) and a `remark`. Read as a normal reply that is "no venue here", which the repository then
 * remembers for a week; a big station complex hit it with the old 30 MB `maxsize` and showed no floors at all.
 * Such a reply is a failed attempt: the next mirror may answer, and nothing is cached.
 */
internal object IndoorReplyCheck {
    private val FAILURE = Regex("runtime error|out of memory|timed out|too many requests|rate_limited", RegexOption.IGNORE_CASE)

    /** True when [remark] says the reply is partial or empty because the query did not finish. */
    fun isFailure(remark: String?): Boolean = !remark.isNullOrBlank() && FAILURE.containsMatchIn(remark)

    /** An area database older than this cannot answer "no venue here" (`is_in` and `map_to_area` read it). */
    const val STALE_AREAS_MS = 30L * 24 * 3600 * 1000

    /**
     * True when [areasBase] (`osm3s.timestamp_areas_base`, ISO 8601 UTC) is more than [STALE_AREAS_MS] before
     * [nowMs]. One public mirror answered from a half-year-old database with an empty, remark-free reply. A
     * missing or unreadable stamp is not stale.
     */
    fun isStale(areasBase: String?, nowMs: Long): Boolean {
        val t = areasBase?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val ms = runCatching { java.time.Instant.parse(t).toEpochMilli() }.getOrNull() ?: return false
        return nowMs - ms > STALE_AREAS_MS
    }
}
