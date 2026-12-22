package app.vela.web

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Whether Google is giving this install's session its LIMITED view right now (2026-09-25).
 *
 * In the limited view the place sheet is quietly thinner: no popular times on places that have
 * them, five reviews and a "More reviews" that loads nothing, 10 photos per request instead of the
 * 50 asked for. None of that looks like Google's doing from the outside, so without a signal Vela
 * just looks broken (issue #602 was exactly this). Only strong evidence marks it:
 *
 * - the first photo page comes back with at most [LIMITED_PHOTO_PAGE_MAX] photos while a next page
 *   exists (a full session answers the 50 asked for; a limited one 10, measured on two phones on
 *   one connection, same query, same minute);
 * - "More reviews" on the full reviews page loads nothing.
 *
 * A photo page of at least [FULL_PHOTO_PAGE_MIN] clears it. The mark belongs to the current
 * session (stored against [SessionRotation]'s start stamp), so a new session starts unmarked.
 * A missing popular-times chart alone is never evidence: plenty of places have none.
 */
object GoogleStanding {
    val limited = mutableStateOf(false)

    const val LIMITED_PHOTO_PAGE_MAX = 20
    const val FULL_PHOTO_PAGE_MIN = 40

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)

    fun init(context: Context) {
        val p = prefs(context)
        limited.value = p.getLong(KEY_LIMITED_SESSION, -1L).let { it >= 0 && it == SessionRotation.sessionStarted(context) }
    }

    /** Called with the first photo page's size and whether a next page exists. */
    fun onPhotoPage(context: Context, count: Int, hasMore: Boolean) {
        when {
            count >= FULL_PHOTO_PAGE_MIN -> markFull(context)
            hasMore && count in 1..LIMITED_PHOTO_PAGE_MAX -> markLimited(context, "photos: $count per page with more waiting")
        }
    }

    fun markLimited(context: Context, why: String) {
        if (limited.value) return
        limited.value = true
        prefs(context).edit().putLong(KEY_LIMITED_SESSION, SessionRotation.sessionStarted(context)).apply()
        android.util.Log.i("VelaSession", "limited view: $why")
    }

    fun markFull(context: Context) {
        if (!limited.value) return
        limited.value = false
        prefs(context).edit().remove(KEY_LIMITED_SESSION).apply()
        android.util.Log.i("VelaSession", "full view again")
    }

    /** A new session: whatever the old one was marked, this one has not been judged yet. */
    fun reset(context: Context) {
        limited.value = false
        prefs(context).edit().remove(KEY_LIMITED_SESSION).apply()
    }

    // One line per place, so a session can be followed over days:
    //   VelaSession: place standing=limited photos=10+ reviews=5(limited) session=31h mode=never ua=android-chrome-157 jar=disk
    // Emitted once both the photo page and the review feed have answered for the place, or, when one
    // of them never runs (reviews off, a cache hit only), when the next place's first answer arrives.
    private class Obs(val fid: String) { var photos: String? = null; var reviews: String? = null }
    private var current: Obs? = null

    /** The first photo page for [fid] answered: [count] photos ([answered] false = no reply). */
    fun notePhotos(context: Context, fid: String, count: Int, hasMore: Boolean, answered: Boolean, cached: Boolean) =
        note(context, fid) { it.photos = photoText(count, hasMore, answered, cached) }

    /** The review feed for [fid] answered [count] reviews (-1 = no reply), [limited] as judged. */
    fun noteReviews(context: Context, fid: String, count: Int, limited: Boolean, cached: Boolean) =
        note(context, fid) { it.reviews = reviewText(count, limited, cached) }

    @Synchronized private fun note(context: Context, fid: String, set: (Obs) -> Unit) {
        val cur = current
        if (cur != null && cur.fid != fid) { log(context, cur); current = null }
        val obs = current ?: Obs(fid).also { current = it }
        set(obs)
        if (obs.photos != null && obs.reviews != null) { log(context, obs); current = null }
    }

    private fun log(context: Context, o: Obs) {
        val started = SessionRotation.sessionStarted(context)
        val ua = app.vela.core.data.google.BrowserHeaders.native?.ua
            ?: app.vela.core.config.CalibrationStore.latest.userAgent
        android.util.Log.i("VelaSession", placeLine(
            limited = limited.value, photos = o.photos, reviews = o.reviews,
            sessionAgeMs = if (started > 0) System.currentTimeMillis() - started else -1L,
            mode = SessionRotation.mode.value, ua = ua,
            persisted = app.vela.core.net.SessionCookieJar.shared.store != null,
        ))
    }

    internal fun photoText(count: Int, hasMore: Boolean, answered: Boolean, cached: Boolean): String = when {
        !answered -> "none"
        else -> "$count${if (hasMore) "+" else ""}${if (cached) "(cache)" else ""}"
    }

    internal fun reviewText(count: Int, limited: Boolean, cached: Boolean): String =
        if (count < 0) "none" else "$count${if (limited) "(limited)" else ""}${if (cached) "(cache)" else ""}"

    /** "android-chrome-157" / "desktop-chrome-155" / "other" for a UA string. */
    internal fun uaFamily(ua: String): String {
        val major = app.vela.core.data.google.BrowserHeaders.chromeMajor(ua) ?: return "other"
        return (if (ua.contains("Android") && ua.contains("Mobile")) "android-chrome-" else "desktop-chrome-") + major
    }

    internal fun placeLine(limited: Boolean, photos: String?, reviews: String?, sessionAgeMs: Long, mode: String, ua: String, persisted: Boolean): String =
        "place standing=${if (limited) "limited" else "full"} photos=${photos ?: "-"} reviews=${reviews ?: "-"}" +
            " session=${if (sessionAgeMs < 0) "?" else "${sessionAgeMs / 3600_000}h"} mode=$mode ua=${uaFamily(ua)} jar=${if (persisted) "disk" else "memory"}"

    private const val KEY_LIMITED_SESSION = "google_limited_session"
}
