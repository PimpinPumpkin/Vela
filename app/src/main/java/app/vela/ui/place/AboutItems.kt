package app.vela.ui.place

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.AboutSection
import app.vela.ui.icons.Sym

/** A label longer than this gets the whole width. */
private const val WIDE_LABEL = 40

/** What one About section draws, two to a row and in full width when a label needs it: each label with whether the place offers it, what it has first. */
internal fun aboutRows(section: AboutSection): List<List<Pair<String, Boolean>>> {
    val all = section.items.map { it to true } + section.missing.map { it to false }
    return all.chunked(if (all.any { it.first.length > WIDE_LABEL }) 1 else 2)
}

/** The items of one About section: a check for what the place offers, a cross and quiet text for what it does not. */
@Composable
internal fun AboutItems(section: AboutSection, ink: Color, dim: Color) {
    aboutRows(section).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { (label, offered) ->
                val spoken = if (offered) label else stringResource(R.string.place_not_offered, label)
                Row(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = spoken }, verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (offered) Sym.Check else Sym.Close, contentDescription = null, tint = dim, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(label, style = MaterialTheme.typography.bodyMedium, color = if (offered) ink else dim)
                }
            }
            if (row.size == 1 && aboutRows(section).first().size == 2) Spacer(Modifier.weight(1f))
        }
    }
}
