package app.vela.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.SheetPalette
import app.vela.ui.icons.Sym
import app.vela.ui.icons.SymOutlined

/** Google's box over the first result on a holiday: "Christmas might affect these hours". */
@Composable
internal fun HolidayResultsNote(text: String, dark: Boolean) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().heightIn(min = 46.dp)
            .background(SheetPalette.row(dark), shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(SymOutlined.Info, contentDescription = null, tint = SheetPalette.ink(dark), modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = SheetPalette.ink(dark), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Results found with no connection say so over the list, as Google's do. */
@Composable
internal fun OfflineResultsNote(dark: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Sym.PublicOff, contentDescription = null, tint = SheetPalette.dim(dark), modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.search_offline_results_limited), style = MaterialTheme.typography.bodyMedium, color = SheetPalette.dim(dark))
    }
}
