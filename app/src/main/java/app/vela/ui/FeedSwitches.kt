package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.feed.Feed
import app.vela.core.feed.OpenFeeds

/** The person's switch for each open feed (Settings > Places > "Live numbers", SPEC 5.14). ON by default. */
object FeedSwitches {
    private val on = Feed.entries.associateWith { mutableStateOf(true) }

    /** What the cards ask; set by the view model. */
    @Volatile var feeds: OpenFeeds? = null

    fun init(context: Context) {
        Feed.entries.forEach { on.getValue(it).value = prefs(context).getBoolean(key(it), true) }
    }

    fun isOn(feed: Feed): Boolean = on.getValue(feed).value

    fun set(context: Context, feed: Feed, value: Boolean) {
        on.getValue(feed).value = value
        prefs(context).edit().putBoolean(key(feed), value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private fun key(f: Feed) = "feed_" + f.name.lowercase()
}
