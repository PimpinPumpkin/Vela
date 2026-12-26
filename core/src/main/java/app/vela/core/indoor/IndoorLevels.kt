package app.vela.core.indoor

import kotlin.math.abs
import kotlin.math.floor

/**
 * OSM `level` tag handling. Pure, no I/O.
 *
 * Accepted `level` syntax (Simple Indoor Tagging): a number ("0", "-1", "1.5"), a `;` list ("0;1"),
 * and an `a-b` integer range ("1-3"). `repeat_on` (a `;` list of extra levels the same element is
 * repeated on) is merged in; the bare token "repeat_on" and any non-numeric token ("B1", "G") are dropped.
 */
object IndoorLevels {
    private val NUM = Regex("^-?\\d+(\\.\\d+)?$")
    private val RANGE = Regex("^(-?\\d+)\\s*-\\s*(-?\\d+)$")
    private val L_PREFIX = Regex("^[Ll](-?\\d+)$")
    private const val MAX_RANGE = 40

    /** Canonical form of one level number: "1.0" -> "1", "-0" -> "0", "1.50" -> "1.5". Null when [raw] is not a number. */
    fun canonical(raw: String): String? {
        val t = raw.trim()
        if (!NUM.matches(t)) return null
        val v = t.toDouble()
        if (v == 0.0) return "0"
        return if (v == floor(v) && abs(v) < 1e6) v.toLong().toString() else v.toString()
    }

    /** Every level a raw `level` / `repeat_on` value names, canonical, de-duplicated, ascending. */
    fun parse(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = LinkedHashSet<String>()
        for (tok in raw.split(';')) {
            val t = tok.trim()
            if (t.isEmpty()) continue
            val range = RANGE.matchEntire(t)
            if (range != null) {
                val lo = range.groupValues[1].toInt()
                val hi = range.groupValues[2].toInt()
                if (lo <= hi && hi - lo < MAX_RANGE) for (v in lo..hi) out.add(canonical(v.toString())!!)
                continue
            }
            canonical(t)?.let { out.add(it) }
        }
        return out.sortedBy { it.toDouble() }
    }

    /** The levels an element sits on: its `level` tag plus `repeat_on`. Empty when it names none. */
    fun levelsOf(tags: Map<String, String>): List<String> {
        val all = LinkedHashSet<String>()
        all.addAll(parse(tags["level"]))
        all.addAll(parse(tags["repeat_on"]))
        return all.sortedBy { it.toDouble() }
    }

    /** The floor label an element carries for itself: `level:ref`, else `level:name`, else `level_name`
     *  (null when none). A bare "L<n>" is normalized to "<n>" so a venue tagging "L1/L2" shows Google-style "1/2". */
    fun nameTag(tags: Map<String, String>): String? {
        val raw = (tags["level:ref"] ?: tags["level:name"] ?: tags["level_name"])?.trim()
        if (raw.isNullOrEmpty()) return null
        return L_PREFIX.matchEntire(raw)?.groupValues?.get(1) ?: raw
    }
}

/**
 * Floor labels. Google shows floors as e.g. "2 / 1 / -1" where OSM's levels are "1 / 0 / -1": in North
 * America the ground floor is 1, so OSM level 0 is labeled "1".
 */
object IndoorLevelNames {
    /** Countries whose OSM level 0 is labeled 1 (ground = 1). */
    private val GROUND_IS_ONE = setOf("US", "CA")

    /** [ref] shifted by one when it is >= 0 ("0" -> "1", "1" -> "2", "1.5" -> "2.5"); negatives keep. */
    internal fun shifted(ref: String): String {
        val v = ref.toDoubleOrNull() ?: return ref
        if (v < 0) return ref
        return IndoorLevels.canonical((v + 1).toString()) ?: ref
    }

    /**
     * Label for every ref in [refs]. A tag name from [tagNames] (see [IndoorLevels.nameTag]) wins; else,
     * when the venue has a level "0" and [countryCode] is US/CA, levels >= 0 are shifted up by one; else
     * the OSM value. If the result would label two floors the same, the venue's tag names are dropped,
     * and failing that the plain OSM values are used, so a selector never shows two identical chips.
     */
    fun displayNames(refs: List<String>, tagNames: Map<String, String>, countryCode: String?): Map<String, String> {
        val offset = "0" in refs && countryCode?.uppercase() in GROUND_IS_ONE
        fun numeric(ref: String) = if (offset) shifted(ref) else ref
        val withTags = refs.associateWith { tagNames[it]?.takeIf { n -> n.isNotBlank() } ?: numeric(it) }
        if (withTags.values.toSet().size == refs.size) return withTags
        val numeric = refs.associateWith(::numeric)
        if (numeric.values.toSet().size == refs.size) return numeric
        return refs.associateWith { it }
    }
}
