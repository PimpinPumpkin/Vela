package app.vela.ui.place

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.vela.R
import app.vela.ui.PuckStyle
import app.vela.ui.SheetPalette
import app.vela.ui.VelaMenu
import app.vela.ui.VelaSwitch
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.item
import app.vela.ui.map.PuckPicker
import app.vela.ui.rememberDpadAutoFocus
import app.vela.ui.theme.isAppInDarkTheme

/**
 * "Trip options" of a drive (book 5, Avoid tolls, highways and ferries): what the round options button of the route sheet opens. One switch for each
 * thing to avoid, the same choices as the sheet's chips, and the icon the drive shows. Each change acts at once; the sheet behind
 * already has the new routes when the page closes.
 */
@Composable
internal fun TripOptionsPage(
    tolls: Boolean, highways: Boolean, ferries: Boolean,
    onTolls: (Boolean) -> Unit, onHighways: (Boolean) -> Unit, onFerries: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val dark = isAppInDarkTheme()
    val context = LocalContext.current
    val first = rememberDpadAutoFocus()
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = if (dark) SheetPalette.Dark else SheetPalette.Light) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose, modifier = Modifier.size(48.dp).focusRequester(first).dpadHighlight(CircleShape)) {
                        Icon(Sym.Close, contentDescription = stringResource(R.string.place_close))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.trip_options_title), style = MaterialTheme.typography.titleLarge)
                }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OptionSwitch(stringResource(R.string.trip_options_tolls), tolls, onTolls)
                    OptionSwitch(stringResource(R.string.trip_options_highways), highways, onHighways)
                    OptionSwitch(stringResource(R.string.trip_options_ferries), ferries, onFerries)
                    OptionSwitch(stringResource(R.string.trip_options_cameras), app.vela.ui.FlockRouteAlert.on.value) { toggleAvoidCameras(context, it) }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    PuckRow()
                }
            }
        }
    }
}

/** The icon the drive shows: its name, and a tap lists the ones Settings has. */
@Composable
private fun PuckRow() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val now = PuckPicker.SHAPES.firstOrNull { it.first == PuckStyle.shape.value } ?: PuckPicker.SHAPES.first()
    Box(
        Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { open = true }
            .heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Column {
            Text(stringResource(R.string.settings_puck_shape), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(now.second), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        VelaMenu(expanded = open, onDismissRequest = { open = false }) {
            PuckPicker.SHAPES.forEach { (id, name) -> item(stringResource(name)) { open = false; PuckStyle.setShape(context, id) } }
        }
    }
}

@Composable
private fun OptionSwitch(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().dpadHighlight(RoundedCornerShape(8.dp)).toggleable(on, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 56.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        VelaSwitch(checked = on, onCheckedChange = null)
    }
}
