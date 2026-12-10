package app.vela.ui

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject

/**
 * When a downloaded region may update itself (Settings > Offline maps > Update downloaded regions).
 *
 * [Mode.WIFI] is the default. On an automatic setting, MapViewModel.maybeAutoPatch checks the
 * manifests at most once a day and brings every installed file with a newer bake up to date: a
 * published patch on any network the setting allows, the whole file only on an unmetered network
 * ([AutoUpdate]). [Mode.MOBILE] lets patches use mobile data; a whole file still waits for Wi-Fi.
 * [Mode.OFF] leaves every update to the Update button.
 */
object RegionUpdates {
    enum class Mode { OFF, WIFI, MOBILE }

    // Someone who picked "Never" keeps it; only an untouched setting follows the default.
    val mode = mutableStateOf(Mode.WIFI)

    fun init(context: Context) {
        mode.value = when (prefs(context).getString(KEY, "wifi")) {
            "off" -> Mode.OFF
            "mobile" -> Mode.MOBILE
            else -> Mode.WIFI
        }
    }

    fun set(context: Context, value: Mode) {
        mode.value = value
        prefs(context).edit().putString(KEY, value.name.lowercase()).apply()
    }

    /** True when an automatic patch may run right now. */
    fun allowedNow(context: Context): Boolean = when (mode.value) {
        Mode.OFF -> false
        Mode.MOBILE -> true
        Mode.WIFI -> unmeteredNow(context)
    }

    /** The active network is unmetered, the system's own answer: a metered Wi-Fi network counts as
     *  metered, the same as mobile data. A whole-file download runs only when this is true. */
    fun unmeteredNow(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm != null && !cm.isActiveNetworkMetered
    }.getOrDefault(false)

    /** What the last attempt did, for the Settings row and the diagnostics export. Kept in memory
     *  on purpose: it describes this session, and a stale line from last week explains nothing. */
    val lastResult = mutableStateOf<String?>(null)

    /** The failed automatic whole downloads of [key] (`<kind>:<id>`), or null. */
    fun tries(context: Context, key: String): AutoUpdate.Tries? = runCatching {
        JSONObject(prefs(context).getString(KEY_TRIES, "{}") ?: "{}").optJSONArray(key)
            ?.let { a -> AutoUpdate.Tries(a.getInt(0), a.getInt(1), a.getLong(2)) }
    }.getOrNull()

    /** Record an automatic whole download of [key] at [rev]: a success forgets the key, a failure
     *  (a cancel included) adds one try. */
    fun recordWhole(context: Context, key: String, rev: Int, ok: Boolean, now: Long) {
        val p = prefs(context)
        val all = runCatching { JSONObject(p.getString(KEY_TRIES, "{}") ?: "{}") }.getOrDefault(JSONObject())
        if (ok) all.remove(key)
        else all.put(key, JSONArray().put(rev).put(AutoUpdate.nextTries(tries(context, key), rev)).put(now))
        p.edit().putString(KEY_TRIES, all.toString()).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "region_update_mode"
    private const val KEY_TRIES = "region_autowhole_tries"
}

/**
 * What an automatic update pass does with one installed file (issue #1105). Pure, so the rule is
 * tested without a network.
 */
object AutoUpdate {
    enum class Step {
        /** Nothing newer is published. */
        NONE,
        /** A published patch starts from the installed revision. */
        PATCH,
        /** No patch fits and the network is unmetered: download the whole file. */
        WHOLE,
        /** No patch fits and the network is metered: the whole file waits for Wi-Fi. */
        WAIT_FOR_WIFI,
        /** Whole downloads of this revision failed lately: wait out [retryAfterMs]. */
        HELD,
    }

    /** Failed whole downloads of one file: [count] tries at [rev], the last at [lastAtMs]. */
    data class Tries(val rev: Int, val count: Int, val lastAtMs: Long)

    /** The first wait after a failed whole download. Each further failure doubles it. */
    const val RETRY_FIRST_MS = 24 * 60 * 60 * 1000L
    /** The longest wait between automatic tries at one revision. */
    const val RETRY_MAX_MS = 7 * 24 * 60 * 60 * 1000L
    /** Free space a whole download needs, as a multiple of the file's installed size. */
    const val ROOM_FACTOR = 1.3

    /**
     * The step for a file installed at [installedRev] whose manifest row is at [rev], with a patch
     * from [patchFromRev] (null when none is published). [tries] counts only when it is for [rev]:
     * a newer bake starts over.
     */
    fun step(
        installedRev: Int,
        rev: Int,
        patchFromRev: Int?,
        unmetered: Boolean,
        tries: Tries? = null,
        nowMs: Long = 0L,
    ): Step {
        val failed = tries?.takeIf { it.rev == rev && it.count > 0 }
        return when {
            rev <= installedRev -> Step.NONE
            patchFromRev != null && patchFromRev == installedRev -> Step.PATCH
            !unmetered -> Step.WAIT_FOR_WIFI
            failed != null && nowMs - failed.lastAtMs < retryAfterMs(failed.count) -> Step.HELD
            else -> Step.WHOLE
        }
    }

    /** The wait after [count] failed tries: 1, 2 and 4 days, then 7. */
    fun retryAfterMs(count: Int): Long =
        if (count <= 0) 0L else minOf(RETRY_FIRST_MS shl (count - 1).coerceAtMost(8), RETRY_MAX_MS)

    /** The try count after one more failure at [rev]. */
    fun nextTries(tries: Tries?, rev: Int): Int = if (tries != null && tries.rev == rev) tries.count + 1 else 1

    /** Whether [freeBytes] holds a whole download of [installedMb] with the margin. */
    fun hasRoom(freeBytes: Long, installedMb: Double): Boolean =
        freeBytes >= (installedMb * ROOM_FACTOR * 1024 * 1024).toLong()
}
