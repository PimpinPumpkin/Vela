package app.vela.ui.place

import android.graphics.Bitmap
import android.net.ConnectivityManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.core.config.CalibrationStore
import app.vela.core.model.StreetViewPano
import app.vela.core.model.StreetViewTime
import app.vela.ui.dpadHighlight
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The dates of a spot as a row of pictures, newest first, each looking the way the view looked when the row was opened. The date on screen is cut
 * from the panorama at hand ([cutView]). The others are Google's small pictures of their panoramas, one request each, asked for when their card
 * comes onto the row; with photos off, on tap only, or on a constrained network the cards carry their date alone.
 */
@Composable
internal fun StreetViewDates(
    pano: StreetViewPano, bitmap: Bitmap?, shownYear: Int?, shownMonth: Int?, yawDeg: () -> Float, onPick: (StreetViewTime) -> Unit, onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val yaw = remember { yawDeg().toDouble() }
    val pictures = remember {
        app.vela.ui.LoadPhotos.on.value && !app.vela.ui.PhotosOnTap.on.value && !app.vela.ui.GoogleFree.on.value &&
            !app.vela.ui.ConstrainedNetwork.isConstrained(ctx.getSystemService(ConnectivityManager::class.java))
    }
    val own by produceState<Bitmap?>(null, bitmap, pano.headingDeg) {
        value = null
        val eq = bitmap ?: return@produceState
        value = withContext(Dispatchers.Default) { cutView(eq, pano.headingDeg, yaw, 0.0, 62.0, CARD_W * 2, CARD_H * 2) }
    }
    LazyRow(
        Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(pano.history) { t ->
            val isShown = t.year == shownYear && t.month == shownMonth
            val picture: Any? = if (isShown) own else if (pictures) remember(t.panoId) { CalibrationStore.latest.streetViewThumb(t.panoId, yaw) } else null
            DateCard(monthYear(t.year, t.month) ?: "", picture, isShown, onBack) { onPick(t) }
        }
    }
}

@Composable
private fun DateCard(date: String, picture: Any?, isShown: Boolean, onBack: () -> Unit, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        onClick = onClick, shape = shape, color = Color(0xFF292929),
        border = BorderStroke(if (isShown) 3.dp else 1.dp, if (isShown) Color.White else Color.White.copy(alpha = 0.25f)),
        modifier = Modifier
            .onKeyEvent { ev -> if (ev.type == KeyEventType.KeyDown && ev.key == Key.Back) { onBack(); true } else false }
            .dpadHighlight(shape).size(CARD_W.dp, CARD_H.dp),
    ) {
        Box(Modifier.fillMaxSize()) {
            if (picture != null) coil.compose.AsyncImage(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(SHADE))
            Text(
                date, color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                fontWeight = if (isShown) FontWeight.SemiBold else FontWeight.Medium, modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
            )
        }
    }
}

/** A card, in dp. */
private const val CARD_W = 140
private const val CARD_H = 100
/** The date stands on this, whatever the picture is. */
private val SHADE = Brush.verticalGradient(0.3f to Color.Transparent, 0.75f to Color.Black.copy(alpha = 0.58f), 1f to Color.Black.copy(alpha = 0.58f))

/**
 * A flat picture cut from the panorama on screen ([eq], its middle column at compass [headingDeg]), [vDeg] from top to bottom, without a request:
 * the card of the date on screen, and what the pane shows while it changes size. Null when the panorama was let go meanwhile.
 */
internal fun cutView(eq: Bitmap, headingDeg: Double, yawDeg: Double, pitchDeg: Double, vDeg: Double, w: Int, h: Int): Bitmap? = runCatching {
    val out = IntArray(w * h)
    for (j in 0 until h) for (i in 0 until w) {
        val (u, v) = panoramaPoint((i + 0.5) / w, (j + 0.5) / h, headingDeg, yawDeg, pitchDeg, vDeg, w.toDouble() / h)
        out[j * w + i] = eq.getPixel((u * eq.width).toInt().coerceIn(0, eq.width - 1), (v * eq.height).toInt().coerceIn(0, eq.height - 1))
    }
    Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
}.getOrNull()

/** Where the point ([x], [y]) of a flat view, 0 to 1 from its top left, lies on the panorama, 0 to 1 from its top left. */
internal fun panoramaPoint(x: Double, y: Double, headingDeg: Double, yawDeg: Double, pitchDeg: Double, vDeg: Double, aspect: Double): Pair<Double, Double> {
    val ty = tan(Math.toRadians(vDeg / 2))
    val right = (2 * x - 1) * ty * aspect
    val up = (1 - 2 * y) * ty
    val p = Math.toRadians(pitchDeg)
    val ahead = cos(p) - up * sin(p)
    val high = sin(p) + up * cos(p)
    val yaw = yawDeg + Math.toDegrees(atan2(right, ahead))
    val pitch = Math.toDegrees(atan2(high, sqrt(right * right + ahead * ahead)))
    return (((0.5 + (yaw - headingDeg) / 360) % 1 + 1) % 1) to 0.5 - pitch / 180
}

/** The angle from top to bottom of a view [acrossDeg] wide and [aspect] times as wide as tall. */
internal fun topToBottomDeg(acrossDeg: Float, aspect: Float): Double = Math.toDegrees(2 * kotlin.math.atan(tan(Math.toRadians(acrossDeg / 2.0)) / aspect))
