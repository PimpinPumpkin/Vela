package app.vela.ui

// D-pad-first menu (docs/dpad.md). A Compose `DropdownMenu` Popup can't be pre-focused (~8
// approaches proven to fail), so on a D-pad-first device this renders the menu as a raw `Dialog`
// chooser instead — which DOES auto-focus its first item (the gallery/VelaDialog pattern). Under
// TOUCH it renders an anchored popup with the menu motion of VelaMotion.
// Same call shape as DropdownMenu: `VelaMenu(expanded, onDismissRequest) { item("A") { .. }; item("B") { .. } }`.
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.vela.ui.motion.VelaMotion
import app.vela.ui.motion.growLayer
import app.vela.ui.motion.rememberGrowIn

/** Scope for [VelaMenu] content — call [item] once per menu entry (same order as it should show). */
class VelaMenuScope internal constructor(internal val dpad: Boolean) {
    internal var index = 0
}

/**
 * Drop-in `DropdownMenu` replacement that is **D-pad-first**: on a D-pad device it shows a raw
 * `Dialog` chooser whose FIRST item is focused on open (so no wasted "enter the menu" press);
 * under touch it shows a menu anchored to its button. Fully navigable either way: OK selects,
 * DOWN/UP walk, BACK/outside dismiss.
 */
@Composable
fun VelaMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable VelaMenuScope.() -> Unit) {
    val dpadFirst = rememberDpadFirstDevice()
    if (dpadFirst) {
        if (expanded) {
            Dialog(onDismissRequest = onDismissRequest) {
                val grow = rememberGrowIn(VelaMotion.MENU_IN_MS, VelaMotion.STANDARD_IN)
                Surface(
                    shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 6.dp,
                    modifier = Modifier.growLayer(grow, VelaMotion.MENU_SCALE, VelaMotion.MENU_ALPHA),
                ) {
                    // Cap to 85% of the screen and scroll — a long menu (many items) must not run off
                    // a small screen with the bottom items unreachable. Focus follows into view as
                    // DOWN walks past the fold.
                    Column(
                        Modifier
                            .width(IntrinsicSize.Max)
                            .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.85f).dp)
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 8.dp),
                    ) {
                        VelaMenuScope(dpad = true).content()
                    }
                }
            }
        }
    } else {
        // An anchored popup that plays the menu motion from the corner at the button, not the stock DropdownMenu's own.
        var mounted by remember { mutableStateOf(expanded) }
        if (expanded && !mounted) mounted = true
        if (mounted) TouchMenuPopup(expanded, onDismissRequest, { mounted = false }, content)
    }
}

/** Room around the touch menu's surface for its shadow; the position provider takes it back, so the surface hangs from the button. */
private val MENU_SHADOW_PAD = 8.dp

/** The gap between the button and its menu (issue #771). */
private val MENU_GAP = 6.dp

/**
 * [gapPx] below the anchor, start edges aligned; above it, or end edges aligned, where the window has no room. The popup is
 * [padPx] larger than its surface on every side. [origin] is the surface's corner at the anchor.
 */
internal class MenuPositionProvider(private val padPx: Int, private val gapPx: Int) : PopupPositionProvider {
    var origin = TransformOrigin(0f, 0f)
        private set

    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val w = popupContentSize.width - 2 * padPx
        val h = popupContentSize.height - 2 * padPx
        val left = anchorBounds.left
        val right = anchorBounds.right - w
        val fromLeft = if (layoutDirection == LayoutDirection.Ltr) left + w <= windowSize.width else right < 0
        val x = (if (fromLeft) left else right).coerceIn(0, (windowSize.width - w).coerceAtLeast(0))
        val below = anchorBounds.bottom + gapPx
        val above = anchorBounds.top - gapPx - h
        val down = below + h <= windowSize.height || above < 0
        val y = (if (down) below else above).coerceIn(0, (windowSize.height - h).coerceAtLeast(0))
        origin = TransformOrigin(if (fromLeft) 0f else 1f, if (down) 0f else 1f)
        return IntOffset(x - padPx, y - padPx)
    }
}

@Composable
private fun TouchMenuPopup(open: Boolean, onDismissRequest: () -> Unit, onClosed: () -> Unit, content: @Composable VelaMenuScope.() -> Unit) {
    val shown = remember { Animatable(0f) }
    val closed by rememberUpdatedState(onClosed)
    // Closing (a pick, a tap outside, Back: the caller flips [open]) plays the exit with the items intact, then unmounts.
    LaunchedEffect(open) {
        if (open) shown.animateTo(1f, tween(VelaMotion.MENU_IN_MS, easing = VelaMotion.STANDARD_IN))
        else {
            shown.animateTo(0f, tween(VelaMotion.MENU_OUT_MS, easing = VelaMotion.STANDARD_IN))
            closed()
        }
    }
    val density = LocalDensity.current
    val provider = remember(density) { with(density) { MenuPositionProvider(MENU_SHADOW_PAD.roundToPx(), MENU_GAP.roundToPx()) } }
    // On its way out it takes no touch and no focus: a second pick during the exit would act twice.
    Popup(popupPositionProvider = provider, onDismissRequest = onDismissRequest, properties = PopupProperties(focusable = open, clippingEnabled = false)) {
        Box(Modifier.padding(MENU_SHADOW_PAD)) {
            Surface(
                shape = RoundedCornerShape(20.dp), // the cards' corner (issue #771)
                color = MaterialTheme.colorScheme.surfaceContainer,
                shadowElevation = 3.dp,
                modifier = Modifier.growLayer(shown, VelaMotion.MENU_SCALE, VelaMotion.MENU_ALPHA) { provider.origin },
            ) {
                Column(
                    Modifier
                        .then(if (open) Modifier else Modifier.pointerInput(Unit) {
                            awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
                        })
                        .width(IntrinsicSize.Max)
                        .widthIn(min = 112.dp, max = 280.dp)
                        // Capped at 70% of the screen height so a long menu scrolls: uncapped it fills the window and
                        // runs under the navigation bar on some phones (issue #923).
                        .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.7f).dp)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp),
                ) {
                    VelaMenuScope(dpad = false).content()
                }
            }
        }
    }
}

/** A TOGGLE menu entry: label + trailing Switch, the layers-panel row. Same dual rendering as
 *  [item] (plain row under touch, focusable auto-focused chooser row under D-pad, OK flips) but
 *  it does NOT dismiss - toggles are browse-several controls, the user flips a few then leaves. */
@Composable
fun VelaMenuScope.toggleItem(text: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    if (!dpad) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .dpadHighlight(RoundedCornerShape(8.dp))
                .clickable { onToggle(!checked) }
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .fillMaxWidth(),
        ) {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(16.dp))
            Switch(checked = checked, onCheckedChange = onToggle)
        }
        return
    }
    val autoFocus = index == 0
    index++
    val fr = remember { FocusRequester() }
    val dpadFirst = rememberDpadFirstDevice()
    if (autoFocus) {
        LaunchedEffect(dpadFirst) {
            if (dpadFirst) repeat(30) {
                if (runCatching { fr.requestFocus() }.isSuccess) return@LaunchedEffect
                kotlinx.coroutines.delay(50)
            }
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(fr)
            .dpadHighlight(RoundedCornerShape(8.dp))
            .onKeyEvent { ev ->
                if ((ev.key == Key.DirectionCenter || ev.key == Key.Enter) && ev.type == KeyEventType.KeyUp) {
                    onToggle(!checked); true
                } else {
                    false
                }
            }
            .focusable()
            .pointerInput(checked) { detectTapGestures { onToggle(!checked) } }
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = onToggle)
    }
}

/** A single menu entry. Renders a `DropdownMenuItem` under touch, or a focusable chooser row
 *  (auto-focused if it's the first) under D-pad. [onClick] should also dismiss the menu, exactly
 *  as it did for the DropdownMenuItem it replaces. */
@Composable
fun VelaMenuScope.item(text: String, icon: ImageVector? = null, onClick: () -> Unit) {
    if (!dpad) {
        // Explicit themed ink: the popup's default let some items render full black next
        // to the app's softer text (the results Price/Sort menus, user 2026-07-11).
        DropdownMenuItem(
            text = { Text(text, color = MaterialTheme.colorScheme.onSurface) },
            leadingIcon = icon?.let { { Icon(it, contentDescription = null) } },
            onClick = onClick,
        )
        return
    }
    val autoFocus = index == 0
    index++
    val fr = remember { FocusRequester() }
    val dpadFirst = rememberDpadFirstDevice()
    if (autoFocus) {
        LaunchedEffect(dpadFirst) {
            if (dpadFirst) repeat(30) {
                if (runCatching { fr.requestFocus() }.isSuccess) return@LaunchedEffect
                kotlinx.coroutines.delay(50)
            }
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(fr)
            .dpadHighlight(RoundedCornerShape(8.dp))
            // Single focus target = the explicit .focusable() (the only thing requestFocus lands
            // on in a raw Dialog); OK fires the action; touch tap via pointerInput (not .clickable,
            // which would add a 2nd focus target).
            .onKeyEvent { ev ->
                if ((ev.key == Key.DirectionCenter || ev.key == Key.Enter) && ev.type == KeyEventType.KeyUp) {
                    onClick(); true
                } else {
                    false
                }
            }
            .focusable()
            .pointerInput(Unit) { detectTapGestures { onClick() } }
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
