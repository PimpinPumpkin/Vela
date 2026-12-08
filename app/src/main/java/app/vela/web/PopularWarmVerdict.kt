package app.vela.web

import android.content.Context

/**
 * The popular-times blank-vs-home warm verdict, kept across app restarts.
 *
 * Without persistence, the first place open of every process would re-run the home-page warm
 * comparison (~35 subresource requests). Storing the answer in `vela_settings` alongside
 * [SessionRotation] and [GoogleStanding] reuses it for [WEEK_MS] within the same Google session
 * (keyed to [SessionRotation.sessionStarted]). A failed or canceled comparison stores nothing and
 * retries next time.
 */
object PopularWarmVerdict {
    /** The comparison runs again at most once per this long per Google session. */
    const val WEEK_MS = 7L * 24 * 3600_000

    /** A past comparison's answer: whether the blank document warm is enough. */
    data class Stored(
        val useBlank: Boolean,
        val checkedAtMs: Long,
        val sessionStarted: Long,
    )

    /** Pure decision, unit-tested: whether the home-page comparison must run again. */
    fun shouldRecheck(stored: Stored?, nowMs: Long, sessionNow: Long): Boolean {
        if (stored == null) return true
        if (stored.sessionStarted != sessionNow) return true
        if (nowMs < stored.checkedAtMs) return false
        return nowMs - stored.checkedAtMs >= WEEK_MS
    }

    /** The stored verdict, or null when never checked (or checked with a clock that reads 0). */
    fun load(context: Context): Stored? {
        val p = context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
        if (!p.contains(KEY_USE_BLANK) || !p.contains(KEY_AT) || !p.contains(KEY_SESSION)) return null
        val at = p.getLong(KEY_AT, 0L)
        if (at <= 0L) return null
        return Stored(
            useBlank = p.getBoolean(KEY_USE_BLANK, true),
            checkedAtMs = at,
            sessionStarted = p.getLong(KEY_SESSION, -1L),
        )
    }

    /** Keep a decided comparison's answer ([WebPopularTimesFetcher] calls this only when decided). */
    fun save(context: Context, useBlank: Boolean, nowMs: Long, sessionNow: Long) {
        context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_USE_BLANK, useBlank)
            .putLong(KEY_AT, nowMs)
            .putLong(KEY_SESSION, sessionNow)
            .apply()
    }

    private const val KEY_USE_BLANK = "popular_blank_verdict"
    private const val KEY_AT = "popular_blank_checked_at"
    private const val KEY_SESSION = "popular_blank_session"
}
