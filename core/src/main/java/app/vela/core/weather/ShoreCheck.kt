package app.vela.core.weather

import java.util.concurrent.ConcurrentHashMap

/**
 * The shore decision for a beach known only by its name: within [SeaPolicy.NAME_SHORE_M] of a coast or lake shore. It is made once per place id
 * and remembered for the session, so a reopen never depends on where the camera happens to be. The map's water layer answers when its tiles are
 * resident (null = not yet); after [FALLBACK_AFTER_MS] [resolve]'s second opinion answers instead.
 */
object ShoreCheck {
    const val FALLBACK_AFTER_MS = 1500L
    const val STEP_MS = 250L

    private val memory = ConcurrentHashMap<String, Boolean>()

    fun remembered(id: String): Boolean? = memory[id]
    fun forgetAll() = memory.clear()

    /**
     * [id]'s decision: remembered, else [probe] retried every [STEP_MS] until it answers, else [coast] once [FALLBACK_AFTER_MS] has passed.
     * A water-layer answer (either way) and a coast confirmation are remembered; a coast refusal is not, so a later open can still ask the map.
     */
    suspend fun resolve(id: String, probe: () -> Boolean?, coast: () -> Boolean, wait: suspend (Long) -> Unit): Boolean {
        memory[id]?.let { return it }
        var waited = 0L
        while (waited < FALLBACK_AFTER_MS) {
            probe()?.let { memory[id] = it; return it }
            wait(STEP_MS); waited += STEP_MS
        }
        probe()?.let { memory[id] = it; return it }
        val c = coast()
        if (c) memory[id] = true
        return c
    }
}
