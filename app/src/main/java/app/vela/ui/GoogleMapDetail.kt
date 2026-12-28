package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.gtiles.GTileSource
import java.io.File
import okhttp3.OkHttpClient

/**
 * "Detailed map from Google" (pref `google_map_detail`, on by default): what Vela draws from Google's vector tiles (SPEC 3.9), and the one place its tiles
 * come from. "Use Vela without Google" goes over it.
 */
object GoogleMapDetail {
    val on = mutableStateOf(true)

    /** The tiles on the phone and the requests for more, in the cache folder; made at the first use, because it reads its folder. */
    val source: GTileSource by lazy { make() }
    private lateinit var make: () -> GTileSource

    /** Allowed at all. Low data, a refusal and the network only stop new requests ([GTileSource.mayAsk]); kept tiles go on being drawn. */
    val active: Boolean get() = on.value && !GoogleFree.on.value

    fun init(context: Context, http: OkHttpClient) {
        on.value = prefs(context).getBoolean(KEY, true)
        val dir = File(context.cacheDir, "gtiles")
        make = { GTileSource(http, dir) }
        app.vela.ui.map.GooglePictures.init(context, http) // the landmark drawings and station signs, where they are kept
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "google_map_detail"
}
