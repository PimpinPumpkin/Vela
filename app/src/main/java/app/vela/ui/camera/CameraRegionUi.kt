package app.vela.ui.camera

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.camera.CameraRegion
import app.vela.data.CameraRegionStatus
import app.vela.ui.icons.Sym
import java.util.Locale

/** The country [url]'s camera answers in only, when its server was found silent from here in this session, else null. */
@Composable
internal fun regionCcFor(url: String): String? {
    val marked by CameraRegionStatus.blocked.collectAsState()
    return CameraRegion.ccIn(marked, url)
}

/** "Only available in United States", in the app's language. */
@Composable
internal fun regionLine(cc: String): String =
    stringResource(R.string.camera_region_only, Locale("", cc).getDisplayCountry(Locale.getDefault()).ifBlank { cc })

/** Stands where the picture would be. */
@Composable
internal fun RegionNote(cc: String, compact: Boolean = false) {
    val dim = Color(0xFF8A9099)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 12.dp)) {
        Icon(Sym.Videocam, contentDescription = null, tint = dim, modifier = Modifier.size(if (compact) 20.dp else 34.dp))
        Text(regionLine(cc), fontSize = if (compact) 9.sp else 14.sp, color = Color(0xFFB0B6BE), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
        if (!compact) Text(stringResource(R.string.camera_region_why), fontSize = 12.sp, color = dim, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 2.dp))
    }
}
