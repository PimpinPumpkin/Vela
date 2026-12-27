package app.vela.web

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one pause after Google refuses a hidden page (HTTP 429 or its unusual-traffic page): for [HOLD_MS] no
 * Search page (popular times, showtimes) and no hidden reviews page is asked, a restart included. Nothing is
 * solved or retried.
 */
@Singleton
class GooglePagePause @Inject constructor() {
    @Volatile private var memUntil = 0L

    /** The end of the pause, stored so a restart keeps it; tests keep it in memory. */
    internal var read: () -> Long = { memUntil }
    internal var write: (Long) -> Unit = { memUntil = it }

    @Inject
    fun keep(@ApplicationContext context: Context) {
        val prefs = context.getSharedPreferences("vela_showtimes", Context.MODE_PRIVATE)
        read = { prefs.getLong("googleHeldUntil", 0L) }
        write = { prefs.edit().putLong("googleHeldUntil", it).apply() }
    }

    /** A stored end further off than a whole pause means the phone's clock moved: not kept. */
    fun held(now: Long = System.currentTimeMillis()): Boolean = read() - now in 1..HOLD_MS

    fun refused(now: Long = System.currentTimeMillis()) = write(now + HOLD_MS)

    companion object {
        const val HOLD_MS = 30L * 60 * 1_000

        /** How long a card must stay open before a Search page is asked for it. */
        const val ASK_AFTER_MS = 1_000L

        /** What a hidden page's script hands over for a reply that is Google's refusal. */
        const val REFUSED = "vela:refused"
    }
}
