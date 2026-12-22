package app.vela.ui

import app.vela.core.config.CalibrationStore
import app.vela.core.config.TuneOverride

/**
 * A calibration `tuning` dial as the app reads it (SPEC 11.5): an
 * `adb shell setprop debug.vela.tune.<key> <n>` override first (for testing a dial on a device
 * without a signed calibration push), then the adopted bundle, then [default]. debug.* properties
 * can only be set from adb, so nothing in the field can change them.
 */
object AppTune {
    /** Makes [local] the override every `Calibration.tune` read takes first, `:core`'s included.
     *  `VelaApp` calls it before anything is injected. */
    fun install() {
        TuneOverride.reader = ::local
        TuneOverride.canaryBuild = app.vela.BuildConfig.VERSION_NAME.endsWith("-canary")
    }

    fun value(key: String, default: Double): Double = CalibrationStore.latest.tune(key, default)

    /** The adb override alone, never the bundle: for a dial that must stay a device-only test hook.
     *  Cheap enough for a frame loop: each key's property is read at most once a second. */
    fun local(key: String): Double? = prop(key)?.number

    /** A device-only test hook that carries text (`adb shell setprop debug.vela.tune.<key> ja`). */
    fun text(key: String): String? = prop(key)?.text?.takeIf { it.isNotBlank() }

    fun on(key: String, default: Boolean): Boolean = value(key, if (default) 1.0 else 0.0) >= 0.5

    /** A switch only adb can turn on. Anything that opens the app up for inspection (the WebView
     *  inspector, raw reply dumps, the network log) reads this, never [on]: a settings bundle must
     *  not be able to switch those on for the fleet. */
    fun localOn(key: String): Boolean = (local(key) ?: 0.0) >= 0.5

    @Suppress("PrivateApi")
    private val sysGet by lazy {
        runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java) }.getOrNull()
    }

    private class Prop(val atNs: Long, val text: String?, val number: Double?)

    private val props = java.util.concurrent.ConcurrentHashMap<String, Prop>()

    /** Every dial read goes through here, some once a frame (the turn zoom floor), so a reflective
     *  property read is reused for a second per key. A setprop takes effect within that second. */
    private fun prop(key: String): Prop? {
        val get = sysGet ?: return null
        val now = System.nanoTime()
        props[key]?.let { if (now - it.atNs < PROP_FRESH_NS) return it }
        val text = runCatching { get.invoke(null, "debug.vela.tune.$key") as? String }.getOrNull()
        return Prop(now, text, text?.toDoubleOrNull()).also { props[key] = it }
    }

    private const val PROP_FRESH_NS = 1_000_000_000L
}
