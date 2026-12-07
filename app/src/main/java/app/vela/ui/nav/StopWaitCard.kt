package app.vela.ui.nav

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.nav.NavSession
import app.vela.ui.CountdownPillButton
import app.vela.ui.PillColors
import app.vela.ui.icons.Sym
import app.vela.ui.rememberPromptCountdown

/**
 * The turn card while the drive waits at a stop it has reached ([NavSession.AtStop], SPEC 10.2):
 * the flag, "Arrived at <stop>", and Continue, which starts the next leg. Continue carries the
 * wait's clock as a fill across it ([CountdownPillButton]); the drive keeps the time
 * ([NavSession.AtStop.sinceMs]), so a card drawn partway through starts with what is left, and the
 * leg starts at zero with the screen off too. It sits where the turn card sits and wears its
 * colors ([turnCardColors]); on Vela's own green or teal, Continue takes its colors from the card
 * ([PillColors.onCard]), and with wallpaper colors the theme's.
 */
@Composable
fun StopWaitCard(at: NavSession.AtStop, onContinue: () -> Unit, modifier: Modifier = Modifier) {
    val (container, content) = turnCardColors()
    val title = if (at.label.isBlank()) stringResource(R.string.nav_arrived_at_your_stop)
    else stringResource(R.string.nav_arrived_at_stop, at.label)
    // Read once per wait: the clock runs on from here in frame time.
    val elapsed = remember(at) { (android.os.SystemClock.elapsedRealtime() - at.sinceMs).coerceAtLeast(0L) }
    val clock = rememberPromptCountdown(durationMs = at.waitMs, onTimeout = onContinue, restartKey = at, elapsedMs = elapsed)
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 14.dp, top = 16.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Sym.Flag, contentDescription = null, modifier = Modifier.size(54.dp))
            Spacer(Modifier.width(16.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            CountdownPillButton(
                label = stringResource(R.string.nav_stop_continue),
                onClick = onContinue,
                countdown = clock,
                colors = if (content == Color.White) PillColors.onCard(container) else null,
            )
        }
    }
}
