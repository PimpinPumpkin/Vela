package app.vela.ui.place

import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.VelaConfig
import app.vela.core.data.DriveEta
import app.vela.core.data.LowDataMode
import app.vela.core.data.OpenServiceDials
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.TravelMode
import app.vela.ui.formatDuration
import app.vela.ui.icons.Sym
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * "Drive time on a place's page" (Settings > Places, on by default; SPEC 3.7, Place sheet): how long the drive takes from where you are, in the
 * line under the rating; the walk when walking is the way last picked in the directions. One small request to the open router per place, none
 * under Low data. The view model lends its client and your position.
 */
object DriveTime {
    val on = mutableStateOf(true)
    private var http: OkHttpClient? = null
    private var here: () -> LatLng? = { null }

    /** A page flicked past asks nothing. */
    private const val SETTLED_MS = 400L

    fun init(context: Context) { on.value = prefs(context).getBoolean(KEY, true) }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    fun bind(client: OkHttpClient, position: () -> LatLng?) { http = client; here = position }

    /** The line's figure: [minutes] of driving, or of walking with [onFoot]. */
    data class Travel(val minutes: Int, val onFoot: Boolean)

    /** The way to [place], null until it is known and where there is none. */
    @Composable
    fun travel(place: Place, wanted: Boolean): Travel? {
        val context = LocalContext.current
        // Both taken once per place: the page's figure does not count down while you walk.
        val from = remember(place.id, place.location) { here() }
        // The way last picked in the directions; a ride and transit show the car.
        val onFoot = remember(place.id, place.location) { prefs(context).getString("travel_mode", null) == TravelMode.WALK.name }
        val key = from?.let { DriveEta.key(place.id, it, onFoot) }
        var seconds by remember(place.id, place.location, onFoot) { mutableStateOf(key?.let(DriveEta::kept)) }
        LaunchedEffect(place.id, place.location, onFoot, wanted, on.value) {
            val client = http ?: return@LaunchedEffect
            if (!wanted || !on.value || seconds != null || from == null || LowDataMode.enabled || !DriveEta.worthAsking(from, place.location, onFoot)) return@LaunchedEffect
            delay(SETTLED_MS)
            ask(client, from, place.location, onFoot)?.let { DriveEta.keep(key!!, it); seconds = it }
        }
        return if (wanted && on.value) DriveEta.minutes(seconds)?.let { Travel(it, onFoot) } else null
    }

    private suspend fun ask(client: OkHttpClient, from: LatLng, to: LatLng, onFoot: Boolean): Double? = withContext(Dispatchers.IO) {
        try {
            val backend = if (onFoot) "routed-foot" else "routed-car"
            val url = "${OpenServiceDials.osrmBase()}/$backend/route/v1/driving/${from.lng},${from.lat};${to.lng},${to.lat}?overview=false&alternatives=false&steps=false"
            client.newCall(Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()).execute()
                .use { DriveEta.parse(it.code, it.body?.string().orEmpty()) }?.let { DriveEta.accepted(from, to, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private const val CAR = "car"
    private const val WALK = "walk"

    /** The car or the walker and the minutes for the header's line. */
    @Composable
    fun text(travel: Travel): AnnotatedString {
        val cd = stringResource(if (travel.onFoot) R.string.place_walk_time_cd else R.string.place_drive_time_cd)
        return buildAnnotatedString {
            appendInlineContent(if (travel.onFoot) WALK else CAR, cd)
            append(" ")
            append(app.vela.ui.nav.bidiIsolate(formatDuration(travel.minutes * 60.0)))
        }
    }

    fun glyph(tint: Color): Map<String, InlineTextContent> = mapOf(CAR to icon(Sym.DirectionsCar, tint), WALK to icon(Sym.DirectionsWalk, tint))

    private fun icon(image: ImageVector, tint: Color) = InlineTextContent(Placeholder(16.sp, 16.sp, PlaceholderVerticalAlign.TextCenter)) {
        Icon(image, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "drive_time_on_place"
}
