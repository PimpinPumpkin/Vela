package app.vela.ui.place

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import coil.compose.AsyncImage
import app.vela.ui.dpadHighlight
import app.vela.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.Icon
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.vela.core.area.AreaKind
import app.vela.core.area.VelaAreaContent
import app.vela.core.area.VelaAreaFact
import app.vela.core.model.Place
import kotlinx.coroutines.CancellationException

/**
 * Wikimedia answers 403 to Coil's default "okhttp/4.12.0" agent (its policy asks for a descriptive one), so a picture on its hosts is asked for
 * with Vela's own User-Agent; every other URL is the plain string.
 */
internal fun areaImageModel(ctx: android.content.Context, url: String): Any =
    if (url.substringAfter("://").substringBefore('/').endsWith("wikimedia.org"))
        coil.request.ImageRequest.Builder(ctx).data(url).addHeader("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()
    else url

/** The photos of the open Vela-only area sheet, for the full-screen gallery (PlaceSheet reads them; the sheet's own place has none). */
object VelaAreaHolder {
    val photos = mutableStateOf<Pair<String, List<String>>?>(null)

    fun photosFor(placeId: String): List<String> = photos.value?.takeIf { it.first == placeId }?.second.orEmpty()
}

/** What the sections have delivered for one open place; read in composition, written from the loader's coroutines. */
class VelaAreaState {
    var content by mutableStateOf(VelaAreaContent())
        private set

    @Synchronized fun update(f: (VelaAreaContent) -> VelaAreaContent) { content = f(content) }
}

/** The area's content while "Use Vela without Google" is on (loaded once per place, never blocking the sheet); null otherwise. */
@Composable
internal fun rememberVelaArea(place: Place, kind: AreaKind): VelaAreaState? {
    val on = app.vela.ui.GoogleFree.on.value
    if (!on) return null
    val ctx = LocalContext.current.applicationContext
    val state = remember(place.id) { VelaAreaState() }
    LaunchedEffect(place.id) {
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                app.vela.data.VelaAreaLoader.load(ctx, place, kind, java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) + 1, state::update)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.update { it.copy(done = true) }
        }
    }
    LaunchedEffect(state.content.photos) {
        val urls = state.content.photos
        if (urls.isEmpty()) return@LaunchedEffect
        VelaAreaHolder.photos.value = place.id to urls
        // The full-screen gallery asks for the same URLs with Coil's default agent, which Wikimedia refuses: warm the disk cache (keyed by URL) with Vela's.
        if (!app.vela.ui.LoadPhotos.on.value) return@LaunchedEffect
        val loader = coil.Coil.imageLoader(ctx)
        urls.forEach { loader.enqueue(coil.request.ImageRequest.Builder(ctx).data(it).addHeader("User-Agent", app.vela.core.VelaConfig.VELA_UA)
            .memoryCachePolicy(coil.request.CachePolicy.DISABLED).build()) }
    }
    return state
}

/** The sizes of a photo strip: one tall picture, then pairs stacked at its height, running off the edge. */
private class MosaicSize(w: Int) {
    val big = ((w - 40) * 0.69f).dp
    val bigH = big * 1.25f
    val pairW = bigH * 0.62f
    val pairH = (bigH - 8.dp) / 2
}

@Composable
internal fun VelaAreaMosaic(urls: List<String>, dim: Color, onPhotoTap: (Int) -> Unit) {
    val ctx = LocalContext.current
    val m = MosaicSize(LocalConfiguration.current.screenWidthDp)
    @Composable fun tile(i: Int, w: androidx.compose.ui.unit.Dp, h: androidx.compose.ui.unit.Dp) {
        Box(Modifier.size(width = w, height = h).clip(RoundedCornerShape(12.dp)).background(dim.copy(alpha = 0.2f))
            .dpadHighlight(RoundedCornerShape(12.dp)).clickable { onPhotoTap(i) }) {
            if (app.vela.ui.LoadPhotos.on.value) AsyncImage(model = areaImageModel(ctx, urls[i]), contentDescription = stringResource(R.string.place_photo_number, i + 1),
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
    LazyRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "big") { Box(Modifier.animateItem()) { tile(0, m.big, m.bigH) } }
        val rest = (1 until urls.size).toList().chunked(2)
        items(rest.size, key = { "pair$it" }) { k ->
            Column(Modifier.animateItem(), verticalArrangement = Arrangement.spacedBy(8.dp)) { rest[k].forEach { i -> tile(i, m.pairW, if (rest[k].size == 1) m.bigH else m.pairH) } }
        }
    }
}

/** The mosaic's size while the pictures load, so nothing below it moves when they arrive. */
@Composable
internal fun VelaAreaPhotoPlaceholder(dim: Color) {
    val m = MosaicSize(LocalConfiguration.current.screenWidthDp)
    val fill = dim.copy(alpha = 0.12f)
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(width = m.big, height = m.bigH).clip(RoundedCornerShape(12.dp)).background(fill))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { repeat(2) { Box(Modifier.size(width = m.pairW, height = m.pairH).clip(RoundedCornerShape(12.dp)).background(fill)) } }
    }
}

/** A full-width pill under About. */
@Composable
internal fun VelaAreaPill(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, ink: Color, dark: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).height(40.dp).clip(androidx.compose.foundation.shape.CircleShape)
        .background(areaCardFill(dark)).dpadHighlight(androidx.compose.foundation.shape.CircleShape).clickable(onClick = onClick),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        androidx.compose.foundation.layout.Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = ink)
    }
}

private fun areaFactLabel(kind: VelaAreaFact.Kind): Int = when (kind) {
    VelaAreaFact.Kind.CAPITAL -> R.string.area_fact_capital
    VelaAreaFact.Kind.POPULATION -> R.string.area_fact_population
    VelaAreaFact.Kind.AREA -> R.string.area_fact_area
    VelaAreaFact.Kind.CURRENCY -> R.string.area_fact_currency
    VelaAreaFact.Kind.LANGUAGES -> R.string.area_fact_languages
    VelaAreaFact.Kind.CALLING_CODE -> R.string.area_fact_calling_code
}

/** The facts under About: a label in the dim ink and its value, one row each, in the card the other About rows use. */
@Composable
internal fun VelaAreaFactsCard(facts: List<VelaAreaFact>, ink: Color, dim: Color, dark: Boolean, top: Boolean) {
    if (facts.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(top = if (top) 12.dp else 2.dp).clip(RoundedCornerShape(16.dp)).background(areaCardFill(dark))
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        facts.forEach { f ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(stringResource(areaFactLabel(f.kind)), style = MaterialTheme.typography.bodyMedium, color = dim, modifier = Modifier.weight(0.38f))
                Text(f.value, style = MaterialTheme.typography.bodyMedium, color = ink, modifier = Modifier.weight(0.62f))
            }
        }
    }
}
