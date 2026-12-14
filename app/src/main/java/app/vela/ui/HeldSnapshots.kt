package app.vela.ui

/**
 * The last snapshot under each key of an animated swap ([SheetTransition],
 * `NavigationChromeTransition`), so content on its way out keeps drawing what it showed. The
 * animation itself is handed the key alone: handed the snapshot, Compose's `AnimatedContent` kept
 * every snapshot it was ever given while the key stayed the same, each with the routes it held.
 *
 * One snapshot per key. A key's snapshot goes when its content has left the screen, unless that
 * key is the current one again. Composition only (main thread).
 */
internal class HeldSnapshots<K, V> {
    private val byKey = HashMap<K, V>()

    fun put(key: K, value: V) {
        byKey[key] = value
    }

    operator fun get(key: K): V? = byKey[key]

    /** [key]'s content has left the screen while [current] is the key shown. */
    fun left(key: K, current: K) {
        if (key != current) byKey.remove(key)
    }

    val size: Int get() = byKey.size
}
