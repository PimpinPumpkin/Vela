package app.vela.ui.place

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import app.vela.ui.VelaMenu
import app.vela.ui.dpadHighlight
import app.vela.ui.item
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The photo viewer's buttons: menu and close as dark circles at the top right, share and save as bare white glyphs
// with a soft shadow of their own at the right edge, the credit pill at the bottom left.
private val CHROME_SCRIM = Color.Black.copy(alpha = 0.55f)
private val PILL_SCRIM = Color.Black.copy(alpha = 0.58f)
private val GLYPH_SHADOW = androidx.compose.ui.graphics.Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.3f), Color.Transparent))

/** A 40 dp translucent circle holding an 18 dp glyph (the viewer's kebab and close buttons). */
@Composable
internal fun ViewerCircleButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    // The circle is 40 dp; the touch target around it is 48 dp, so a near miss never turns the page behind it.
    Box(
        Modifier
            .size(48.dp)
            .semantics { contentDescription = description }
            .dpadHighlight(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(CHROME_SCRIM), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}

/** The dark halo of a bare glyph (26.36: 70 percent black on its edge, half of that 6 px out, gone at 12): the glyph itself in black, blurred, its alpha raised. */
@Composable
private fun GlyphHalo(icon: ImageVector) {
    if (Build.VERSION.SDK_INT < 31) return
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { 3.5.dp.toPx() }
    val soft = remember(px) {
        val raise = android.graphics.ColorMatrixColorFilter(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1.5f, 0f))
        android.graphics.RenderEffect.createColorFilterEffect(raise, android.graphics.RenderEffect.createBlurEffect(px, px, android.graphics.Shader.TileMode.DECAL))
            .asComposeRenderEffect()
    }
    // The layer is the whole 48 dp target, so the blur is not cut at the glyph's own bounds.
    Box(Modifier.size(48.dp).graphicsLayer { renderEffect = soft }, contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = Color.Black, modifier = Modifier.size(COLUMN_GLYPH))
    }
}

/** Google's share is 24 x 27 px and its bookmark 19 x 23. */
private val COLUMN_GLYPH = 18.9.dp

/** A bare white glyph over a soft shadow of its own shape in a 48 dp touch target (the viewer's right-hand column); [fill] marks
 *  one of Vela's toggles that is on. */
@Composable
internal fun ViewerColumnButton(icon: ImageVector, description: String, fill: Color? = null, onClick: () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .semantics { contentDescription = description }
            .dpadHighlight(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (fill == null) GlyphHalo(icon)
        Box(
            Modifier.size(40.dp).clip(CircleShape).then(if (fill != null) Modifier.background(fill) else if (Build.VERSION.SDK_INT < 31) Modifier.background(GLYPH_SHADOW) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(COLUMN_GLYPH))
        }
    }
}

/** The kebab button with its menu. Only real actions: open the photo's page, copy its link. */
@Composable
internal fun ViewerKebab(url: String, expanded: Boolean, onExpanded: (Boolean) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Box {
        ViewerCircleButton(app.vela.ui.icons.Sym.MoreVert, androidx.compose.ui.res.stringResource(R.string.place_viewer_more)) { onExpanded(true) }
        VelaMenu(expanded = expanded, onDismissRequest = { onExpanded(false) }) {
            item(androidx.compose.ui.res.stringResource(R.string.place_viewer_open_browser)) { onExpanded(false); openPhotoInBrowser(context, url) }
            item(androidx.compose.ui.res.stringResource(R.string.place_viewer_copy_link)) { onExpanded(false); copyPhotoLink(context, url) }
        }
    }
}

/** The credit pill: "Name · 4 months ago" (name in 14 sp Medium, the rest 12 sp) or a source credit such as "Photo: Bing",
 *  32 dp tall. A photo's author with a profile picture gets it as a 16 dp circle before the name. */
@Composable
internal fun ViewerCreditPill(caption: String, modifier: Modifier = Modifier, avatarUrl: String? = null) {
    val plainPrefix = androidx.compose.ui.res.stringResource(R.string.place_photo_caption, "").trimEnd()
    val text: AnnotatedString = remember(caption, plainPrefix) { creditText(caption, plainPrefix) }
    // A picture that fails to load (offline, gone) takes no room, so the pill never shows an empty hole before the name.
    var avatarFailed by remember(avatarUrl) { mutableStateOf(false) }
    val avatar = !avatarUrl.isNullOrBlank() && !avatarFailed
    Row(
        modifier
            .background(PILL_SCRIM, RoundedCornerShape(50))
            .heightIn(min = 32.dp)
            .padding(start = if (avatar) 8.dp else 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (avatar) {
            coil.compose.AsyncImage(
                model = avatarUrl, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                onError = { avatarFailed = true },
                modifier = Modifier.size(16.dp).clip(CircleShape),
            )
            androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
        }
        Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = Color.White)
    }
}

private fun creditText(caption: String, plainPrefix: String): AnnotatedString {
    val cut = caption.indexOf(" · ")
    // "Photo · Mar 2026" (a place photo with only a date) and "Photo: Bing" stay plain; "Ele Campbell · a year ago"
    // (a person's photo) sets the name in Medium.
    if (cut <= 0 || (plainPrefix.isNotEmpty() && caption.startsWith(plainPrefix))) return AnnotatedString(caption)
    return buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(caption.substring(0, cut)) }
        withStyle(SpanStyle(fontSize = 12.sp)) { append(caption.substring(cut)) }
    }
}

/** The row of kebab + close at the top right. */
@Composable
internal fun ViewerTopButtons(url: String, menuOpen: Boolean, onMenu: (Boolean) -> Unit, onClose: () -> Unit, closeLabel: String) {
    Row {
        ViewerKebab(url, menuOpen, onMenu)
        ViewerCircleButton(app.vela.ui.icons.Sym.Close, closeLabel, onClose)
    }
}

internal fun openPhotoInBrowser(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(photoFullUrl(url))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

internal fun copyPhotoLink(context: Context, url: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("photo", photoFullUrl(url)))
        Toast.makeText(context, R.string.place_viewer_link_copied, Toast.LENGTH_SHORT).show()
    }
}

/** The Android share sheet with the photo's URL. */
internal fun sharePhotoUrl(context: Context, url: String) {
    runCatching {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, photoFullUrl(url))
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** The photo at a large size: Google's resizable URLs are asked for 2048 px, anything else is used as it is. */
internal fun photoFullUrl(url: String): String = url.atWidth(2048)

/** The file type for a response content type; null when it is not an image. */
internal fun photoExtension(contentType: String?): Pair<String, String>? = when (contentType?.substringBefore(';')?.trim()?.lowercase()) {
    "image/jpeg", "image/jpg" -> "jpg" to "image/jpeg"
    "image/png" -> "png" to "image/png"
    "image/webp" -> "webp" to "image/webp"
    else -> null
}

/**
 * Saves the photo to the device's Pictures (Pictures/Vela) through MediaStore, and tells the user how it went.
 * Android 10+ needs no storage permission for this; older devices get a notice instead of a silent failure.
 */
internal suspend fun savePhotoToPictures(context: Context, url: String) {
    val ok = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext false
        runCatching {
            val conn = (java.net.URL(photoFullUrl(url)).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching false
                val (ext, mime) = photoExtension(conn.contentType) ?: ("jpg" to "image/jpeg")
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "Vela_${System.currentTimeMillis()}.$ext")
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Vela")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val target = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
                try {
                    resolver.openOutputStream(target)?.use { out -> conn.inputStream.use { it.copyTo(out) } } ?: error("no stream")
                    resolver.update(target, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                    true
                } catch (e: Exception) {
                    runCatching { resolver.delete(target, null, null) }
                    false
                }
            } finally {
                conn.disconnect()
            }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrDefault(false)
    }
    val msg = when {
        ok -> R.string.place_viewer_saved
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> R.string.place_viewer_save_old_android
        else -> R.string.place_viewer_save_failed
    }
    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
}
