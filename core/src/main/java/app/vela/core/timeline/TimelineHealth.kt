package app.vela.core.timeline

import java.io.File

/** One line of the recorder's own log: when, what kind ([TimelineHealth] tags), and a short text. */
data class HealthEntry(val tMs: Long, val tag: String, val text: String)

/**
 * The recorder's status ring log (TL-3): arming, movement events, service starts and refusals, stays
 * confirmed, fixes written. A phone job and the Timeline settings status line read it, because a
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

        const val ARM = "arm"            // activity transitions requested (or refused)
        const val BOOT = "boot"          // boot or app-update re-arm
        const val EVENT = "event"        // a transition or geofence event arrived
        const val START = "start"        // the recorder service started, or was refused
        const val STAY = "stay"          // a stay was confirmed (anchor + geofence)
        const val DEPART = "depart"      // a departure anchor was written
        const val STOP = "stop"          // the recorder service stopped
        const val FIX = "fix"            // fixes written (a count, not positions)
        const val PERM = "perm"          // a permission step the recorder is missing
        const val DEBUG = "debug"        // a simulated event from a phone test
    }
}

/** The steps of the recorder's permission chain, in the order they are asked (TL-3). */
enum class SetupStep { FINE_LOCATION, ACTIVITY_RECOGNITION, BACKGROUND_LOCATION, BATTERY_EXEMPTION, DONE }

object TimelineSetup {
    /**
     * The next thing the Timeline settings asks for. With Play services the recorder needs precise
     * location, activity recognition (the movement events) and "Allow all the time" (so the event can
     * start it with Vela closed), then the battery exemption (so a sleeping-apps list cannot defer the
     * events). Without Play services it is fine location, then the battery exemption: the motion
     * sensors need no permission and the recorder is only ever started from the foreground.
     */
    fun nextStep(fine: Boolean, activity: Boolean, background: Boolean, batteryExempt: Boolean, play: Boolean): SetupStep = when {
        !fine -> SetupStep.FINE_LOCATION
        play && !activity -> SetupStep.ACTIVITY_RECOGNITION
        play && !background -> SetupStep.BACKGROUND_LOCATION
        !batteryExempt -> SetupStep.BATTERY_EXEMPTION
        else -> SetupStep.DONE
    }
}

/** What the status line shows: the newest of each kind of recorder event, and an unresolved problem if any. */
data class RecorderStatus(val armedMs: Long?, val lastRecordingMs: Long?, val lastStayMs: Long?, val problem: HealthEntry?) {
    companion object {
        fun of(entries: List<HealthEntry>): RecorderStatus {
            val armed = entries.lastOrNull { it.tag == TimelineHealth.ARM && it.text.startsWith("transitions armed") }?.tMs
            val recording = entries.lastOrNull { it.tag == TimelineHealth.START && it.text.startsWith("sampling") }?.tMs
            val stay = entries.lastOrNull { it.tag == TimelineHealth.STAY && it.text.startsWith("stay confirmed") }?.tMs
            // Each kind of problem is cleared only by its own kind of success: arming problems by an
            // arm, a refused start by a recording or a stay.
            val armProblem = entries.lastOrNull {
                it.tMs > (armed ?: 0L) && (it.tag == TimelineHealth.PERM ||
                    (it.tag == TimelineHealth.ARM && (it.text.contains("failed") || it.text.contains("threw"))))
            }
            val startProblem = entries.lastOrNull {
                it.tMs > maxOf(recording ?: 0L, stay ?: 0L) && it.tag == TimelineHealth.START && it.text.contains("refused")
            }
            val problem = listOfNotNull(armProblem, startProblem).maxByOrNull { it.tMs }
            return RecorderStatus(armed, recording, stay, problem)
        }
    }
}
