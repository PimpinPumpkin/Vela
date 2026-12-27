package app.vela.ui.nav

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.media.NowPlaying
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.coversMap
import app.vela.ui.theme.isAppInAmoled

/**
 * What another app is playing, above the drive's bar (SPEC 10.2, Drive chrome): the cover, the
 * title and the artist, which open the player, then speed, previous, play or pause and next, each
 * only when the player takes it. Shows while Settings > Navigation > "Media controls during a
 * drive" is on and a player has a session ([NowPlaying]); it wears the bar's colors.
 */
@Composable
internal fun MediaStrip() {
    if (!NowPlaying.on.value) return
    val track by NowPlaying.track.collectAsState()
    val t = track ?: return
    val context = LocalContext.current
    val look = navBarLook()
    Card(
        Modifier.padding(horizontal = 8.dp).coversMap().fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        border = if (isAppInAmoled()) BorderStroke(1.dp, SheetPalette.BorderAmoled) else null,
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        colors = CardDefaults.cardColors(containerColor = look.bg, contentColor = look.ink),
    ) {
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            val openLabel = stringResource(R.string.media_open)
            Row(
                Modifier
                    .weight(1f)
                    .dpadHighlight(RoundedCornerShape(20.dp))
                    .clip(RoundedCornerShape(20.dp))
                    .clickable(onClickLabel = openLabel) { NowPlaying.open(context) }
                    .padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val art = t.art
                val image = remember(art) { art?.asImageBitmap() }
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(look.dim.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (image != null) Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(44.dp))
                    else Icon(Sym.MusicNote, contentDescription = null, tint = look.dim)
                }
                Column(Modifier.weight(1f)) {
                    Text(t.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    t.subtitle?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = look.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (t.buttons.speed) {
                val label = stringResource(R.string.media_speed, speedText(t.speed))
                val desc = stringResource(R.string.media_speed_desc, label)
                TextButton(
                    onClick = NowPlaying::nextSpeed,
                    modifier = Modifier.dpadHighlight(CircleShape).semantics { contentDescription = desc },
                ) { Text(label, color = look.ink, style = MaterialTheme.typography.labelLarge) }
            }
            if (t.buttons.previous) MediaButton(Sym.SkipPrevious, stringResource(R.string.media_previous), NowPlaying::skipPrevious)
            MediaButton(
                if (t.playing) Sym.Pause else Sym.PlayArrow,
                stringResource(if (t.playing) R.string.media_pause else R.string.media_play),
                NowPlaying::playPause,
            )
            if (t.buttons.next) MediaButton(Sym.SkipNext, stringResource(R.string.media_next), NowPlaying::skipNext)
        }
    }
}

@Composable
private fun MediaButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.dpadHighlight(CircleShape)) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(28.dp))
    }
}

/** 1.5 as "1.5" in English and "1,5" in French: the in-app language's decimal mark, no trailing zero. */
private fun speedText(speed: Float): String =
    java.text.NumberFormat.getNumberInstance(java.util.Locale.getDefault()).apply { maximumFractionDigits = 2 }.format(speed.toDouble())
