package app.vela.core.nav

/**
 * Steps since a walk began, from a sensor that counts since the phone was switched on. The first reading of a walk is only where it starts
 * from. A reading under the one before means the phone was restarted: what was counted stays and the count goes on from there. After a
 * pause the steps made meanwhile count too, since the sensor went on counting them.
 */
class StepTally {
    private var last: Long? = null
    private var steps = 0L

    /** Null until the first reading of this walk. */
    val current: Long? get() = steps.takeIf { last != null }

    fun start() {
        last = null
        steps = 0L
    }

    fun read(sinceBoot: Long): Long {
        last?.let { if (sinceBoot > it) steps += sinceBoot - it }
        last = sinceBoot
        return steps
    }
}
