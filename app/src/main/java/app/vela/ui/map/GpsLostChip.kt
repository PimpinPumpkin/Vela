package app.vela.ui.map

import android.Manifest
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.vela.R
import app.vela.ui.dpadHighlight
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Why a drive gets no fix it can steer by ("Searching for GPS"). */
internal enum class GpsLost {
    SEARCHING, APPROXIMATE, OFF;

    companion object {
        /** [precise]: ACCESS_FINE_LOCATION is granted. [gpsOn]: the phone's GPS provider is on. */
        fun why(precise: Boolean, gpsOn: Boolean): GpsLost = when {
            !precise -> APPROXIMATE
            !gpsOn -> OFF
            else -> SEARCHING
        }

        fun now(context: Context): GpsLost = why(
            precise = precise(context),
            gpsOn = runCatching {
                context.getSystemService(LocationManager::class.java)?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true
            }.getOrDefault(true),
        )

        fun precise(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }
}

/**
 * The chip over the arrow while a drive has no usable fix: the distance and the ETA stand still
 * then, and a confident arrow gives no hint of it. Guidance takes GPS fixes only, so with
 * approximate location, or with the phone's location off, no wait brings one: the chip says that
 * instead, and a tap asks for it or opens the setting.
 */
@Composable
internal fun BoxScope.GpsLostChip(state: MapUiState, puckScreen: PuckScreen, clearance: Dp) {
    if (!state.navigating || !(state.myLocationStale || state.navStarved)) return
    val context = LocalContext.current
    var why by remember { mutableStateOf(GpsLost.SEARCHING) }
    // The grant and the switch can change behind the app, so they are read again while it shows.
    LaunchedEffect(state.replaying) {
        while (true) {
            why = if (state.replaying) GpsLost.SEARCHING else GpsLost.now(context)
            delay(2_000)
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Refused before, Android answers without asking: the app's own settings page has the switch.
        if (!GpsLost.precise(context)) open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        why = GpsLost.now(context)
    }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shadowElevation = 4.dp,
        // Above the arrow: the arrow is what has gone gray, and the bottom of the screen holds the
        // mute button and the speed. The road name's pill has the space under it. Bottom center is
        // the fallback for the frames before the arrow has a position.
        modifier = if (puckScreen.have.value) Modifier
            .widthIn(max = 260.dp)
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    val at = puckScreen.at.value ?: Offset(constraints.maxWidth / 2f, 0f)
                    val margin = 8.dp.roundToPx()
                    val maxX = (constraints.maxWidth - placeable.width - margin).coerceAtLeast(margin)
                    placeable.place(
                        (at.x - placeable.width / 2f).roundToInt().coerceIn(margin, maxX),
                        (at.y - NavFraming.ARROW_BELOW_PX - placeable.height).roundToInt().coerceAtLeast(margin),
                    )
                }
            }
        else Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(bottom = clearance + 68.dp, start = 90.dp, end = 90.dp),
    ) {
        Text(
            stringResource(
                when (why) {
                    GpsLost.SEARCHING -> R.string.nav_gps_lost
                    GpsLost.APPROXIMATE -> R.string.nav_gps_precise
                    GpsLost.OFF -> R.string.nav_gps_off
                },
            ),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = (
                if (why == GpsLost.SEARCHING) Modifier
                else Modifier.clip(CircleShape).dpadHighlight(CircleShape).clickable {
                    if (why == GpsLost.OFF) open(context, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                    else ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }
            ).padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

private fun open(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
