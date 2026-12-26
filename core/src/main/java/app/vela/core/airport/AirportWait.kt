package app.vela.core.airport

enum class CheckpointKind { SECURITY, SECURITY_PRECHECK, PASSPORT }

enum class CheckpointStatus { OPEN, CLOSED, UNKNOWN }

/** Traffic-light class for the sheet and the map chip; [UNKNOWN] draws gray (no data, closed). */
enum class WaitSeverity {
    GREEN, AMBER, RED, UNKNOWN;

    companion object {
        /** Green under 15 minutes, amber 15 to 30, red over 30; null is [UNKNOWN]. */
        fun ofMinutes(minutes: Int?): WaitSeverity = when {
            minutes == null -> UNKNOWN
            minutes < 15 -> GREEN
            minutes <= 30 -> AMBER
            else -> RED
        }

        /** Sources that only say "low" or "high" (no minutes). */
        fun ofNote(note: String?): WaitSeverity = when (note?.trim()?.lowercase()) {
            "low", "light", "short", "normal" -> GREEN
            "medium", "moderate", "busy" -> AMBER
            "high", "heavy", "long" -> RED
            else -> UNKNOWN
        }
    }
}

/**
 * One screening point. [serves] is who it is for as the source words it ("International", "Canada", "Concourse B",
 * a terminal), null when the source does not say. [minMinutes] and [maxMinutes] are the published range:
 * "10-20 min" is 10 and 20, a single estimate is the same number twice, "max. 5" is 0 and 5, "30+" or "min. of 30"
 * is 30 and null; both null when the source gave no number. [note] is a source's qualitative word ("low").
 * [hours] is the opening window as the source prints it, when it prints one.
 */
data class Checkpoint(
    val name: String,
    val serves: String? = null,
    val kind: CheckpointKind = CheckpointKind.SECURITY,
    val minMinutes: Int? = null,
    val maxMinutes: Int? = null,
    val status: CheckpointStatus = CheckpointStatus.UNKNOWN,
    val note: String? = null,
    val hours: String? = null,
) {
    val hasMinutes: Boolean get() = minMinutes != null || maxMinutes != null

    /** The top of the range, or the floor of an open-ended one ("30+"); the severity treats an open end as one more. */
    val peakMinutes: Int? get() = maxMinutes ?: minMinutes

    val severity: WaitSeverity
        get() = when {
            status == CheckpointStatus.CLOSED -> WaitSeverity.UNKNOWN
            hasMinutes -> WaitSeverity.ofMinutes(maxMinutes ?: minMinutes?.plus(1)) // "30+" is over 30
            else -> WaitSeverity.ofNote(note)
        }

    /** True when [note] explicitly marks this row as a model estimate or prediction rather than live telemetry. */
    val isEstimateNote: Boolean
        get() = note?.trim()?.lowercase(java.util.Locale.US) in ESTIMATE_NOTES

    /** "0-5 min", "19 min", "30+ min"; null when there is no number. */
    val label: String?
        get() = when {
            !hasMinutes -> null
            minMinutes != null && maxMinutes == null -> "$minMinutes+ min"
            minMinutes == null -> "$maxMinutes min"
            minMinutes == maxMinutes -> "$minMinutes min"
            else -> "$minMinutes\u2013$maxMinutes min"
        }
}

/** Airport [airport] (IATA) as read from [source] (a short host-like id) at [fetchedAtMs]. */
data class AirportWait(
    val airport: String,
    val checkpoints: List<Checkpoint>,
    val source: String,
    val fetchedAtMs: Long,
) {
    private val screening get() = checkpoints.filter { it.kind != CheckpointKind.PASSPORT && it.status != CheckpointStatus.CLOSED }

    /** Highest security figure over the open checkpoints, null when none has a number. */
    val worstSecurityMinutes: Int? get() = screening.mapNotNull { it.peakMinutes }.maxOrNull()

    /** The worst open security checkpoint's severity (map-pin chip color); [WaitSeverity.UNKNOWN] when nothing is known. */
    val severity: WaitSeverity
        get() = screening.map { it.severity }.filter { it != WaitSeverity.UNKNOWN }.maxByOrNull { it.ordinal } ?: WaitSeverity.UNKNOWN

    /** True when no checkpoint carries a figure or a qualitative word: the normal overnight state of some feeds. */
    val noData: Boolean get() = checkpoints.none { it.hasMinutes || it.note != null }

    /**
     * True when the feed represents modeled estimates or predictions rather than live checkpoint telemetry.
     * Checks screening checkpoints first so a live security feed paired with estimated passport control stays live.
     */
    val isEstimate: Boolean
        get() {
            val relevant = screening.filter { it.hasMinutes || it.note != null }
                .ifEmpty { checkpoints.filter { it.hasMinutes || it.note != null } }
            return relevant.isNotEmpty() && relevant.all { it.isEstimateNote }
        }
}

private val ESTIMATE_NOTES = setOf("estimate", "estimated", "predicted", "typical")

/** Reads the wait phrases airports print, in English. */
internal object WaitText {
    class Parsed(val min: Int?, val max: Int?, val closed: Boolean = false)

    // Whole numbers only (never the first three digits of a longer one, never the tail of a negative), and a clock
    // time is not a wait: "Last update 14:30" used to read as a 14 to 30 minute range.
    private val CLOCK = Regex("""\b\d{1,2}:\d{2}\b""")
    private val RANGE = Regex("""(?<![\d-])(\d+)\s*(?:to|[^\d\sA-Za-z.+<>:])\s*(\d+)(?!\d)""")
    private val MIN_OF = Regex("""(?:\bmin\.?\s*(?:of\s*)?|\bmore than\s+|\bover\s+|>\s*)(\d+)(?!\d)""")
    private val MAX_OF = Regex("""(?:\bmax\.?|up to|under|less than|<)\s*(?:of\s*)?(\d+)(?!\d)""")
    private val PLUS = Regex("""(?<![\d-])(\d+)\s*\+""")
    private val ONE = Regex("""(?<![\d-])(\d+)(?!\d)""")

    /** A figure in minutes, or null when it is not a number or longer than a day. */
    private fun mins(s: String): Int? = s.toIntOrNull()?.takeIf { it in 0..1440 }

    /** Null when the text holds no figure and no "closed" ("Not available"). */
    fun parse(raw: String): Parsed? {
        val t = CLOCK.replace(raw.replace('\u00A0', ' ').trim().lowercase(), " ")
        if ("closed" in t) return Parsed(null, null, closed = true)
        RANGE.find(t)?.let {
            val a = mins(it.groupValues[1])
            val b = mins(it.groupValues[2])
            if (a != null && b != null) return Parsed(minOf(a, b), maxOf(a, b))
        }
        MIN_OF.find(t)?.let { m -> mins(m.groupValues[1])?.let { return Parsed(it, null) } }
        MAX_OF.find(t)?.let { m -> mins(m.groupValues[1])?.let { return Parsed(0, it) } }
        PLUS.find(t)?.let { m -> mins(m.groupValues[1])?.let { return Parsed(it, null) } }
        ONE.find(t)?.let { m -> mins(m.groupValues[1])?.let { return Parsed(it, it) } }
        return null
    }
}
