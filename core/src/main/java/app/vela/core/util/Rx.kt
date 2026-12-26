package app.vela.core.util

import java.util.concurrent.ConcurrentHashMap

private val made = ConcurrentHashMap<String, Regex>()

/**
 * A regex from a fixed pattern, made once. `Regex("...")` inside a function compiles it at every call: 106 ms of the main thread in
 * twelve seconds on a place's tabs, some of it in every step of the review list's scroll (Moto, 2026-12-25). For patterns written in the
 * code only; one built from data would stay here for good.
 */
fun rx(pattern: String, option: RegexOption? = null): Regex {
    val key = if (option == null) pattern else "${option.name}\u0000$pattern"
    return made[key] ?: (if (option == null) Regex(pattern) else Regex(pattern, option)).also { made[key] = it }
}
