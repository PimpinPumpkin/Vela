package app.vela.core.timeline

import java.io.File

/** One line of the recorder's own log: when, what kind ([TimelineHealth] tags), and a short text. */
data class HealthEntry(val tMs: Long, val tag: String, val text: String)

/**
 * The recorder's status log: service starts and refusals, stays
 * confirmed, fixes written. The status line in Settings reads it, because a
 * recorder that dies silently in the background cannot be told apart from a quiet day otherwise.
 * One small text file (`t|tag|text` lines), trimmed to the newest [keep] lines; never any coordinates,
 * so it is safe to read aloud or paste. Writes never throw.
 */
class TimelineHealth(private val file: File, private val clock: () -> Long = { System.currentTimeMillis() }, private val keep: Int = 200) {
    fun log(tag: String, text: String) {
        synchronized(LOCK) {
            runCatching {
                file.parentFile?.mkdirs()
                file.appendText("${clock()}|$tag|${text.replace('\n', ' ').replace('\r', ' ').replace('|', '/')}\n")
                if (file.length() > MAX_BYTES) {
                    val lines = file.readLines()
                    file.writeText(lines.takeLast(keep).joinToString("\n", postfix = "\n"))
                }
            }
        }
    }

    /** The newest [n] entries, oldest first. */
    fun recent(n: Int = 30): List<HealthEntry> = synchronized(LOCK) {
        runCatching { file.readLines().takeLast(n).mapNotNull(::parse) }.getOrDefault(emptyList())
    }

    /** The newest entry with [tag], or null. */
    fun last(tag: String): HealthEntry? = synchronized(LOCK) {
        runCatching { file.readLines().asReversed().firstNotNullOfOrNull { l -> parse(l)?.takeIf { it.tag == tag } } }.getOrNull()
    }

    fun clear() {
        synchronized(LOCK) { runCatching { file.delete() } }
    }

    private fun parse(line: String): HealthEntry? {
        val c = line.split('|', limit = 3)
        if (c.size < 3) return null
        return HealthEntry(c[0].toLongOrNull() ?: return null, c[1], c[2])
    }

    companion object {
        private val LOCK = Any()
        private const val MAX_BYTES = 48_000L

        const val BOOT = "boot"          // the phone restarted or the app was updated
        const val START = "start"        // the recorder service started, or was refused
        const val STAY = "stay"          // a stay was confirmed (its anchor was written)
        const val DEPART = "depart"      // a departure anchor was written
        const val STOP = "stop"          // the recorder service stopped
        const val FIX = "fix"            // fixes written (a count, not positions)
        const val PERM = "perm"          // a permission step the recorder is missing
    }
}

/** What the recorder still needs, in the order it is asked for. */
enum class SetupStep { FINE_LOCATION, BACKGROUND_LOCATION, BATTERY_EXEMPTION, DONE }

object TimelineSetup {
    /**
     * The next thing the Timeline setting asks for: precise location, then "Allow all the time", so the recorder can start again after a
     * restart of the phone with Vela closed, then the battery exemption, so a phone that puts apps to sleep leaves it running.
     */
    fun nextStep(fine: Boolean, background: Boolean, batteryExempt: Boolean): SetupStep = when {
        !fine -> SetupStep.FINE_LOCATION
        !background -> SetupStep.BACKGROUND_LOCATION
        !batteryExempt -> SetupStep.BATTERY_EXEMPTION
        else -> SetupStep.DONE
    }
}

/** What the status line shows: when the recorder last recorded and last found the phone still, and an unresolved problem if any. */
data class RecorderStatus(val lastRecordingMs: Long?, val lastStayMs: Long?, val problem: HealthEntry?) {
    companion object {
        fun of(entries: List<HealthEntry>): RecorderStatus {
            val recording = entries.lastOrNull { it.tag == TimelineHealth.START && it.text.startsWith("sampling") }?.tMs
            val stay = entries.lastOrNull { it.tag == TimelineHealth.STAY && it.text.startsWith("stay confirmed") }?.tMs
            // A recording or a stay after it clears a refused start or a missing permission.
            val problem = entries.lastOrNull {
                it.tMs > maxOf(recording ?: 0L, stay ?: 0L) && (it.tag == TimelineHealth.PERM || (it.tag == TimelineHealth.START && "refused" in it.text))
            }
            return RecorderStatus(recording, stay, problem)
        }
    }
}
