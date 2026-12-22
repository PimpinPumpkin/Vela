package app.vela.ui.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import app.vela.ui.icons.Sym

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.VelaSwitch
import app.vela.ui.dpadClickable // D-pad-only operation (docs/dpad.md)
import app.vela.ui.dpadHighlight
import androidx.compose.foundation.shape.RoundedCornerShape as DpadShape

// The shared row/heading vocabulary for every Settings page (the hub and each sub-screen).
// Moved verbatim out of the old single-page SettingsScreen so all section files share one copy.


/** The row label a settings-search result asked for (issue #426). A section reads it through
 *  [settingsAnchor]: the matching row scrolls into view and glows for a moment, then the glow
 *  fades. Null when the spoke was opened from the hub rows. */
internal val LocalSettingsHighlight = androidx.compose.runtime.compositionLocalOf<String?> { null }

/** Marks a row or title by its visible [label]. When that label is the search result the user
 *  tapped, the element is brought into view (the scaffold's scroll column honors the request)
 *  and painted with a primary tint that fades after a beat. A no-op for every other row. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.settingsAnchor(label: String, glow: Boolean = true): Modifier {
    val target = LocalSettingsHighlight.current
    if (target == null || !target.equals(label, ignoreCase = true)) return this
    if (!glow) {
        // Scroll only: a titled group brings its WHOLE card into view (a title alone would
        // land on the bottom edge with the rows below the fold); the title paints the glow.
        val req = androidx.compose.runtime.remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
        androidx.compose.runtime.LaunchedEffect(label) {
            kotlinx.coroutines.delay(150)
            runCatching { req.bringIntoView() }
        }
        return this.bringIntoViewRequester(req)
    }
    val requester = androidx.compose.runtime.remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    val glow = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(label) {
        kotlinx.coroutines.delay(150)
        runCatching { requester.bringIntoView() }
        kotlinx.coroutines.delay(250)
        glow.snapTo(1f)
        kotlinx.coroutines.delay(1400)
        glow.animateTo(0f, androidx.compose.animation.core.tween(900))
    }
    val tint = MaterialTheme.colorScheme.primary
    return this
        .bringIntoViewRequester(requester)
        .drawBehind {
            if (glow.value > 0f) drawRoundRect(
                color = tint.copy(alpha = 0.18f * glow.value),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()),
            )
        }
}

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.settingsAnchor(text).padding(vertical = 8.dp),
    )
}

/** A [SectionTitle] that toggles a collapsible body - tap the whole row; a chevron shows the state. */
@Composable
internal fun CollapsibleSectionTitle(text: String, expanded: Boolean, modifier: Modifier = Modifier, onToggle: () -> Unit) {
    Row(
        modifier.fillMaxWidth().settingsAnchor(text).dpadHighlight(DpadShape(6.dp)).dpadClickable(onClick = onToggle).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        Icon(
            if (expanded) Sym.ExpandLess else Sym.ExpandMore,
            contentDescription = if (expanded) stringResource(R.string.settings_collapse) else stringResource(R.string.settings_expand),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
internal fun SelectableRow(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(
        modifier.fillMaxWidth().settingsAnchor(label).dpadHighlight(DpadShape(10.dp)).dpadClickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // onClick = null: the RadioButton is display-only so the ROW is the single focus stop. A
        // separately-focusable RadioButton made the row TWO focus stops, and a horizontal (LEFT/
        // RIGHT) D-pad move into that nested target cleared focus with no way back (dpad audit
        // 2026-07-08) - the Material "clickable row + indicator" pattern.
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        androidx.compose.foundation.layout.Spacer(Modifier.width(14.dp))
        // Disabled: grayed with Material's disabled content alpha, and the row is no focus stop.
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) androidx.compose.ui.graphics.Color.Unspecified else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        )
    }
}

/**
 * A settings section group: an optional accent [SubHead] over a FILLED rounded container of rows -
 * the modern M3 grouped-card treatment (user 2026-07-23: the fork's outlined boxes and hairlines
 * read dated). Structure comes from the container fill, not borders or dividers. The fill is the
 * surfaceContainer TOKEN so it themes itself: Material You tints it from the wallpaper, light/dark
 * pick their own step, and the AMOLED scheme's near-black container roles keep the layering on
 * true black. Purely structural: no focus behavior of its own.
 */
@Composable
internal fun SettingsGroup(
    title: String? = null,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    androidx.compose.foundation.layout.Column(if (title != null) Modifier.settingsAnchor(title, glow = false) else Modifier) {
    if (title != null) SubHead(title)
    androidx.compose.material3.Surface(
        // A row that a switch reveals or hides grows and shrinks its group.
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).animateContentSize(),
        shape = DpadShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        androidx.compose.foundation.layout.Column(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            content = content,
        )
    }
    }
}

/** A lighter heading for sub-parts within a section (e.g. "Map area" / "Routing regions" under
 * "Offline") and for [SettingsGroup] titles - brand-colored so it reads as the same accent system
 * as the hub and the collapsible headers. */
@Composable
internal fun SubHead(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.settingsAnchor(text).padding(top = 10.dp, bottom = 4.dp, start = 16.dp),
    )
}

/** The page-level "what this page is" caption. Plain small text (standard layout, no container). */
@Composable
internal fun PageIntro(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
internal fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

/**
 * The stock segmented-card gap: a full-bleed band in the PAGE background color that visually
 * splits a [SettingsGroup] into segments, exactly how the Pixel Settings app separates grouped
 * rows (no drawn hairlines - user 2026-07-23). Works because the group has no inner horizontal
 * padding; rows carry their own inset instead.
 */
@Composable
internal fun GroupDivider() {
    androidx.compose.foundation.layout.Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp)
            .height(3.dp)
            .background(MaterialTheme.colorScheme.surface),
    )
}

/**
 * A "label + switch" settings row, hub-styled: the hint renders as a supporting line UNDER the
 * label inside the row (the old page drew it as a separate full-width paragraph below). One focus
 * stop: the ring lives on the [VelaSwitch] track (docs/dpad.md - a menu toggle row rings the
 * switch, not the row). [switchModifier] exists so a page can attach its top-row focus bridge to
 * its first switch.
 */
@Composable
internal fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    hint: String? = null,
    switchModifier: Modifier = Modifier,
    /** A marker the row stands for, drawn before the label: the map badge a camera setting turns on. */
    leading: (@Composable () -> Unit)? = null,
) {
    Row(
        // One stop for a screen reader: the label, the hint and the state, switched by a double tap.
        Modifier.fillMaxWidth().settingsAnchor(label)
            .semantics(mergeDescendants = true) {
                role = androidx.compose.ui.semantics.Role.Switch
                toggleableState = androidx.compose.ui.state.ToggleableState(checked)
                onClick { onCheckedChange(!checked); true }
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            androidx.compose.foundation.layout.Box(Modifier.padding(end = 12.dp)) { leading() }
        }
        androidx.compose.foundation.layout.Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (hint != null) {
                Text(
                    hint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        VelaSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = switchModifier.clearAndSetSemantics { },
        )
    }
}

/**
 * The Settings filled-field look: no outline, soft container, matching the hub search pill (an
 * outlined field reads dated - user 2026-07-23). Token colors so every theme and Material You
 * tint it. Pass with `shape = CircleShape` for single-line fields, a 20dp round rect for
 * multi-line ones.
 */
@Composable
internal fun settingsFieldColors() = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
    focusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
    unfocusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
)
