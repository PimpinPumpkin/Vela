package app.vela.ui.place

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

/**
 * A place photo in a tile (the sheet's strip, the Photos and Menu tabs). A photo that fails to
 * load is asked for again after about [PHOTO_RETRY_MS] each, so a tile that failed on a slow or
 * dropped link does not stay an empty gray box for as long as the sheet is open (SPEC 3.7).
 */
@Composable
internal fun PlacePhoto(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    deferOffScreen: Boolean = false,
) {
    var attempt by remember(url) { mutableIntStateOf(0) }
    var failed by remember(url) { mutableIntStateOf(-1) }
    LaunchedEffect(url, failed) {
        if (url == null || failed < 0 || failed >= PHOTO_RETRY_MS.size) return@LaunchedEffect
        delay(app.vela.core.util.Jitter.around(PHOTO_RETRY_MS[failed]))
        attempt = failed + 1
    }
    // A new key is a new request: Coil keeps no failed result, so the photo is fetched again.
    key(attempt) {
        if (deferOffScreen) {
            OnScreenAsyncImage(
                model = url,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onError = { failed = attempt },
                modifier = modifier,
            )
        } else {
            AsyncImage(
                model = url,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onError = { failed = attempt },
                modifier = modifier,
            )
        }
    }
}

/** The waits before each new try of a photo that failed (jittered). */
internal val PHOTO_RETRY_MS = longArrayOf(4_000L, 12_000L)

/**
 * The width in pixels to ask Google for a photo drawn cropped in a tile [tileWidth] wide: the
 * tile's own width times [PHOTO_TILE_COVER], so a 16:9 photo still covers a tile of the strip's
 * shape, and no more than the 1024 the gallery reply's URLs carry.
 */
@Composable
internal fun photoWidthPx(tileWidth: Dp): Int {
    val density = LocalDensity.current
    return remember(density, tileWidth) { photoWidthPx(tileWidth.value, density.density) }
}

internal fun photoWidthPx(tileWidthDp: Float, density: Float): Int =
    (tileWidthDp * density * PHOTO_TILE_COVER).toInt().coerceIn(PHOTO_MIN_PX, PHOTO_MAX_PX)

internal const val PHOTO_TILE_COVER = 1.3f
internal const val PHOTO_MIN_PX = 200
internal const val PHOTO_MAX_PX = 1024
