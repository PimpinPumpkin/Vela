package app.vela.core.source

import java.util.Locale

/**
 * One line per question to an outside source, tag `VelaSource`: which source, for what kind of place, what came, how long it took, how many
 * requests; and one line for the sources a card leaves out, with the reason. Never a name, an address or a position.
 */
object SourceLog {
    const val TAG = "VelaSource"

    /** Where the lines go; tests read them here. */
    @Volatile internal var out: (String) -> Unit = { android.util.Log.i(TAG, it) }

    private fun of(kind: String?, need: Collection<SourceNeed>): String =
        " kind=${kind?.ifBlank { null } ?: "-"}" + if (need.isEmpty()) "" else " need=" + need.joinToString(",") { it.name.lowercase(Locale.ROOT) }

    /** [outcome]: found, nothing, kept, kept nothing, paused, or failed with the reason. */
    fun asked(source: String, kind: String?, need: Collection<SourceNeed>, outcome: String, ms: Long, requests: Int) =
        out("asked $source${of(kind, need)} $outcome ms=$ms requests=$requests")

    /** [why] = "wanderlog=Google has it"; nothing is written when nobody was left out. */
    fun skipped(card: String, kind: String?, why: List<String>) { if (why.isNotEmpty()) out("skipped $card${of(kind, emptyList())} ${why.joinToString("; ")}") }
}
