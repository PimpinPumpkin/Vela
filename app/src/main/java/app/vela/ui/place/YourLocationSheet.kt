package app.vela.ui.place

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.location.PlusCode
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.formatDistance
import app.vela.ui.icons.Sym
import app.vela.ui.map.CompassSensor
import app.vela.ui.map.LocationDotTap
import app.vela.ui.map.MapUiState
import app.vela.ui.map.MapViewModel
import app.vela.ui.theme.isAppInDarkTheme
import java.util.Locale
import kotlin.math.roundToInt

/** How far the fix moves before the sheet asks for the address again. */
private const val ADDRESS_REFRESH_M = 50.0

/** True on opening ([last] null) and once [now] is [ADDRESS_REFRESH_M] or more from the last lookup. */
internal fun needsAddressLookup(last: LatLng?, now: LatLng): Boolean =
    last == null || last.distanceTo(now) >= ADDRESS_REFRESH_M

/** Which of the eight compass points [deg] is nearest to: 0 north, then clockwise. */
internal fun compassPoint(deg: Float): Int = Math.floorMod((deg / 45f).roundToInt(), 8)

/** The "Your location" sheet, opened by a tap on the location dot ([LocationDotTap]). */
@Composable
internal fun YourLocationSheetHost(state: MapUiState, vm: MapViewModel) {
    val here = state.myLocation
    if (!LocationDotTap.open.value) return
    // A drive that starts under it, or a lost position, closes it.
    if (here == null || state.navigating) { LaunchedEffect(Unit) { LocationDotTap.open.value = false }; return }
    YourLocationSheet(here, state.myAccuracyM, state.parkingSpot != null, vm)
}

/** What is around the phone: the address, the plus code, how exact the fix is, and what one does
 *  with a spot (save it as parking, share it, look around it, go somewhere, copy it), with a card
 *  that shows the compass live while it is being calibrated. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun YourLocationSheet(here: LatLng, accuracyM: Float?, parked: Boolean, vm: MapViewModel) {
    val context = LocalContext.current
    val dark = isAppInDarkTheme()
    val dim = SheetPalette.dim(dark)
    var address by remember { mutableStateOf<String?>(null) }
    var compassMode by remember { mutableStateOf(false) }
    val close = { LocationDotTap.open.value = false }

    // Collected, not keyed on the fix: a lookup in flight finishes, and the old address stays up,
    // where a key would start it again on every fix. Closing the sheet cancels it.
    val latest by rememberUpdatedState(here)
    LaunchedEffect(Unit) {
        var askedAt: LatLng? = null
        snapshotFlow { latest }.collect { at ->
            if (needsAddressLookup(askedAt, at)) {
                askedAt = at
                address = vm.addressOfMyLocation()
            }
        }
    }
    val plusCode = remember(here) { PlusCode.encode(here.lat, here.lng) }
    val coordinates = remember(here) { String.format(Locale.US, "%.5f, %.5f", here.lat, here.lng) }

    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = SheetPalette.bg(dark),
        contentColor = SheetPalette.ink(dark),
    ) {
        val first = app.vela.ui.rememberDpadAutoFocus()
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = 20.dp).padding(bottom = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(40.dp)) {
                    Icon(Sym.MyLocation, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(9.dp))
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(stringResource(R.string.your_location), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
                    Text(
                        address?.let { stringResource(R.string.your_location_near, it) } ?: coordinates,
                        style = MaterialTheme.typography.bodyMedium, color = dim, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = close, modifier = Modifier.dpadHighlight(CircleShape)) {
                    Icon(Sym.Close, contentDescription = stringResource(R.string.place_close))
                }
            }
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tag(plusCode.ifBlank { coordinates })
                accuracyM?.let { Tag(stringResource(R.string.your_location_accuracy, formatDistance(it.coerceAtLeast(1f).toDouble()))) }
            }
            HorizontalDivider(Modifier.padding(top = 14.dp, bottom = 12.dp), color = dim.copy(alpha = 0.25f))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Action(
                    Sym.LocalParking, stringResource(if (parked) R.string.your_location_update_parking else R.string.your_location_save_parking),
                    Modifier.focusRequester(first), primary = true,
                ) {
                    val saved = vm.saveParkingSpot()
                    Toast.makeText(context, if (saved) R.string.map_parking_saved else R.string.map_parking_no_fix, Toast.LENGTH_SHORT).show()
                    close()
                }
                val shareTitle = stringResource(R.string.your_location_share)
                Action(Sym.Share, shareTitle) {
                    val link = String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", here.lat, here.lng)
                    val text = listOfNotNull(address, plusCode.ifBlank { null }, link).joinToString("\n")
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    runCatching { context.startActivity(Intent.createChooser(send, shareTitle)) }
                }
                Action(Sym.Search, stringResource(R.string.your_location_nearby)) { close(); vm.searchNearbyMe() }
                Action(Sym.Navigation, stringResource(if (compassMode) R.string.your_location_hide_compass else R.string.your_location_calibrate)) {
                    compassMode = !compassMode
                }
                Action(Sym.Directions, stringResource(R.string.place_directions)) { close(); vm.beginPickDestination() }
                Action(Sym.ContentCopy, stringResource(R.string.your_location_copy)) {
                    val text = if (plusCode.isBlank()) coordinates else "$plusCode ($coordinates)"
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("location", text))
                    Toast.makeText(context, context.getString(R.string.your_location_copied, text), Toast.LENGTH_SHORT).show()
                }
            }
            AnimatedVisibility(visible = compassMode) { CompassCard(here) }
        }
    }
}

@Composable
private fun Tag(text: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

@Composable
private fun Action(icon: ImageVector, label: String, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    AssistChip(
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
        colors = if (!primary) AssistChipDefaults.assistChipColors() else AssistChipDefaults.assistChipColors(
            containerColor = scheme.primaryContainer, labelColor = scheme.onPrimaryContainer, leadingIconContentColor = scheme.onPrimaryContainer,
        ),
        modifier = modifier.dpadHighlight(RoundedCornerShape(8.dp)),
    )
}

/** The compass as the map reads it, live, while the phone is moved in a figure 8. */
@Composable
private fun CompassCard(here: LatLng) {
    val context = LocalContext.current
    var heading by remember { mutableFloatStateOf(0f) }
    // The sensor is held for the card's lifetime. A new fix only moves the declination.
    LaunchedEffect(here) { CompassSensor.setLocation(here.lat, here.lng) }
    DisposableEffect(context) {
        CompassSensor.start(context)
        onDispose { CompassSensor.stop() }
    }
    LaunchedEffect(Unit) {
        while (true) {
            CompassSensor.azimuth.let { if (!it.isNaN()) heading = it }
            kotlinx.coroutines.delay(50)
        }
    }
    val points = stringArrayResource(R.array.your_location_compass_points)
    Surface(
        shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                stringResource(R.string.your_location_heading, heading.roundToInt() % 360, points[compassPoint(heading)]),
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.your_location_calibrate_hint), style = MaterialTheme.typography.bodySmall)
        }
    }
}
