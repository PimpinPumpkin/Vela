package app.vela.ui.place

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.BingPlaceShot
import app.vela.core.data.BingStreetside
import app.vela.core.model.Place
import app.vela.ui.MemoryPressure
import app.vela.ui.dpadHighlight

/** One large picture of the street in front of a place, on the page of an address, a dropped pin or a stop (SPEC 10.7). */
class StreetStill(val picture: Bitmap?, val bing: Boolean = false)

internal object StreetStills {
    const val W = 760
    const val H = 640
    val HEIGHT = 320.dp

    /** Set by the view model: Bing's picture where it has one close by, else Google's. */
    @Volatile var load: (suspend (Place) -> StreetStill)? = null

    // About 2 MB a picture. A miss is kept too, so a dragged sheet does not ask again.
    private val kept by lazy {
        LruCache<String, StreetStill>(4).also { c -> MemoryPressure.register { if (MemoryPressure.isSevere(it)) c.evictAll() } }
    }

    fun known(place: Place): StreetStill? = kept.get(key(place))

    suspend fun get(place: Place): StreetStill =
        known(place) ?: (load?.invoke(place) ?: StreetStill(null)).also { kept.put(key(place), it) }

    private fun key(p: Place) = "${p.id} ${p.location.lat} ${p.location.lng}"

    private val STOP = Regex("""\b(transit|bus|train|subway|metro|tram|light rail|railway|ferry) (stop|station|terminal)\b""", RegexOption.IGNORE_CASE)

    /** An address or a dropped pin (no category), and a stop or station without photos. No parked car, no drawn shape, no area
     *  and nothing whose kind is still being looked up ([resolving]), which may turn out to be a business. */
    fun wanted(p: Place, resolving: Boolean): Boolean {
        if (p.id.startsWith("parking:") || p.id.startsWith("shape:") || BingPlaceShot.isArea(p.placeType, p.category)) return false
        val point = p.id.startsWith("pin:") || p.id.startsWith("addr:")
        if (resolving && !point) return false
        return isStop(p) && p.photoUrls.isEmpty() || p.category.isNullOrBlank() && p.rating == null
    }

    fun isStop(p: Place): Boolean = p.category?.let { STOP.containsMatchIn(it) } == true
}

/** The picture for [place], null while it is looked for. Nothing is asked with photos off or on tap, or in low data mode. */
@Composable
internal fun rememberStreetStill(place: Place, resolving: Boolean): StreetStill? {
    val ask = StreetStills.wanted(place, resolving) && app.vela.ui.LoadPhotos.on.value && !app.vela.ui.PhotosOnTap.on.value &&
        !app.vela.core.data.LowDataMode.enabled && (app.vela.ui.BingStreetPref.on.value || !app.vela.ui.GoogleFree.on.value)
    val still by produceState(if (ask) StreetStills.known(place) else StreetStill(null), place.id, place.location, ask) {
        value = if (ask) StreetStills.get(place) else StreetStill(null)
    }
    return still
}

/** The picture itself; a tap opens Street View. */
@Composable
internal fun StreetStillImage(still: StreetStill, onOpen: () -> Unit, modifier: Modifier) {
    val picture = still.picture ?: return
    val shape = RoundedCornerShape(16.dp)
    val label = stringResource(R.string.place_street_view)
    Box(modifier.clip(shape).background(Color(0xFF3C4043)).dpadHighlight(shape).clickable(onClickLabel = label, onClick = onOpen)) {
        Image(picture.asImageBitmap(), contentDescription = label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Text(
            if (still.bing) BingStreetside.COPYRIGHT else "\u00a9 Google", color = Color.White, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Color(0x66000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
        )
    }
}
