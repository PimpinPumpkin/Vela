package app.vela.ui.place

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.vela.ui.icons.SymOutlined
import coil.compose.AsyncImagePainter

/** The logo's picture, asked for only while pictures load by themselves; null before it has arrived and where there is none. */
@Composable
private fun logoPainter(logoUrl: String?): AsyncImagePainter? {
    val url = logoUrl?.takeIf { app.vela.ui.LoadPhotos.on.value && !app.vela.ui.PhotosOnTap.on.value } ?: return null
    // With its own size the picture loads before anything draws it.
    return coil.compose.rememberAsyncImagePainter(
        coil.request.ImageRequest.Builder(LocalContext.current).data(url.replace("/s44-", "/s120-").replace("=s44-", "=s120-")).size(120).build(),
    )
}

/** The business's logo as a circle beside its name; no room is taken until it has loaded. */
@Composable
internal fun PlaceLogo(logoUrl: String?, ring: Color, size: Dp = 32.dp) {
    val painter = logoPainter(logoUrl)?.takeIf { it.state is AsyncImagePainter.State.Success } ?: return
    Image(painter, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(CircleShape).border(1.dp, ring.copy(alpha = 0.25f), CircleShape))
}

/** The 32 dp picture on the business's reply: its logo, a shop on gray where it has none, and the blue tick ([page] is the color behind). */
@Composable
internal fun OwnerAvatar(logoUrl: String?, dark: Boolean, page: Color) {
    Box(Modifier.size(32.dp)) {
        Box(Modifier.matchParentSize().clip(CircleShape).background(if (dark) Color(0xFF3C4043) else Color(0xFFE3E9EA)), contentAlignment = Alignment.Center) {
            val painter = logoPainter(logoUrl)
            if (painter?.state !is AsyncImagePainter.State.Success) Icon(SymOutlined.Storefront, null, tint = if (dark) Color(0xFFDADCE0) else Color(0xFF3C4043), modifier = Modifier.size(18.dp))
            if (painter?.state is AsyncImagePainter.State.Success) Image(painter, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        }
        OwnerTick(page)
    }
}

/** The mark Google hangs on an owner's picture, 25 px wide with the gap to the picture: its center lies 2 dp in from the right edge and 6 dp over the foot. */
@Composable
private fun BoxScope.OwnerTick(page: Color) {
    val mark = remember(page) {
        ImageVector.Builder("Place.owner", 25.dp, 25.dp, 25f, 25f).apply {
            addPath(burst(12.56f, 10.41f), fill = SolidColor(page))
            addPath(burst(10.66f, 8.51f), fill = SolidColor(Color(0xFF1A73E8)))
            addPath(addPathNodes("M8.25,12.65L10.85,15.41L16.6,9.66"), stroke = SolidColor(Color.White), strokeLineWidth = 1.92f)
        }.build()
    }
    Image(mark, contentDescription = null, modifier = Modifier.align(Alignment.BottomEnd).offset(x = 5.2.dp, y = 1.2.dp).size(14.3.dp))
}

/** Ten points around the middle of a 25 px box, [outer] and [inner] px out, their corners cut a little. */
private fun burst(outer: Float, inner: Float): List<PathNode> {
    fun at(i: Int): Offset {
        val a = (i + 1) * Math.PI / 10
        val r = if (i % 2 == 0) outer else inner
        return Offset(12.5f + (r * kotlin.math.sin(a)).toFloat(), 12.5f - (r * kotlin.math.cos(a)).toFloat())
    }
    return PathBuilder().apply {
        for (i in 0 until 20) {
            val c = at(i)
            val from = c + (at(i + 19) - c).let { it * (0.78f / it.getDistance()) }
            val to = c + (at(i + 1) - c).let { it * (0.78f / it.getDistance()) }
            if (i == 0) moveTo(from.x, from.y) else lineTo(from.x, from.y)
            quadTo(c.x, c.y, to.x, to.y)
        }
        close()
    }.nodes
}
