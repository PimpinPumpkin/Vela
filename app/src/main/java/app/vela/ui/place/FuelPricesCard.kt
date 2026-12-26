package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.fuel.FuelCard
import app.vela.core.model.Place

/**
 * A gas station's prices at the top of its page: up to four grades side by side, Google's own first and
 * GasBuddy's for the rest, a star on one reported over a day ago, and when GasBuddy's newest was reported.
 * True when there was something to draw.
 */
@Composable
internal fun FuelPricesCard(place: Place, ink: Color, dim: Color): Boolean {
    val station = GasBuddyFuel.open.value?.takeIf { it.first == place.id && GasBuddyFuel.on.value }?.second
    val now = System.currentTimeMillis()
    val cells = remember(place.fuelPrice, station) { FuelCard.cells(FuelCard.pricesOf(place.fuelPrice), station, now) }
    if (cells.isEmpty()) return false
    Column(
        Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(16.dp)).background(ink.copy(alpha = 0.06f)).padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            cells.forEach { c ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    c.grade?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = dim, maxLines = 1) }
                    Text(if (c.stale) c.price + " *" else c.price, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1)
                }
            }
        }
        val posted = station?.let(GasBuddyFuel::newestPosted)
        if (posted != null || cells.any { it.stale }) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp, start = 8.dp, end = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    if (posted == null) "" else stringResource(R.string.place_fuel_from_gasbuddy, reportedAgo(now - posted)),
                    style = MaterialTheme.typography.bodySmall, color = dim, modifier = Modifier.weight(1f),
                )
                if (cells.any { it.stale }) Text(stringResource(R.string.place_fuel_price_stale), style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = dim)
            }
        }
    }
    return true
}

@Composable
private fun reportedAgo(ms: Long): String {
    val hours = (ms / 3_600_000L).toInt()
    return when {
        hours < 1 -> stringResource(R.string.place_fuel_reported_hour)
        hours < 24 -> pluralStringResource(R.plurals.place_fuel_reported_hours, hours, hours)
        else -> pluralStringResource(R.plurals.place_fuel_reported_days, hours / 24, hours / 24)
    }
}
