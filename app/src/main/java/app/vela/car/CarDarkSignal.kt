package app.vela.car

/**
 * Tracks the head unit's day/night signal for one Android Auto session. Some head units report
 * day at launch even after sundown and only resync once their headlight/ambient sensor changes.
 * Returns null (keeping the phone's theme, such as Day and night) until [carDark] changes from
 * its initial reading in this session, then returns [carDark] for the rest of the session.
 */
internal class CarDarkSignal {
    private var initial: Boolean? = null
    private var synced = false

    fun observe(carDark: Boolean): Boolean? {
        val first = initial
        if (first == null) {
            initial = carDark
            return null
        }
        if (!synced && carDark != first) {
            synced = true
        }
        return if (synced) carDark else null
    }

    fun reset() {
        initial = null
        synced = false
    }
}
