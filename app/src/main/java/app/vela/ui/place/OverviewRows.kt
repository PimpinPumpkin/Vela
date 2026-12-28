package app.vela.ui.place

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.model.AboutSection
import app.vela.core.model.CustomerParking
import app.vela.core.model.Place
import app.vela.core.model.PlaceRows
import app.vela.core.model.PlaceRowsStore
import app.vela.core.model.SimilarHotel
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.theme.isAppInDarkTheme
import java.util.Locale

/*
 * Rows and cards of the place page that come from the place record beside its main fields ([PlaceRowsStore]): the booking page, the
 * address in the place's own language with a speaker, parking, a hotel's amenities and the hotels near it.
 */

/** What the replies said about [place] so far; empty until one has answered. */
@Composable
internal fun rememberPlaceRows(place: Place): PlaceRows {
    val version by PlaceRowsStore.version.collectAsState()
    return remember(place.featureId, version) { PlaceRowsStore.of(place.featureId) ?: PlaceRows() }
}

// ---- the speaker ----

/** Says a foreign name or address with the phone's own voice; the engine lives only as long as it speaks. */
internal object PlaceSpeaker {
    /** Countries where English is everyday: no speaker for a reader of English. */
    private val ENGLISH = setOf("US", "GB", "CA", "AU", "NZ", "IE", "IN", "SG", "PH", "ZA", "NG", "KE", "GH", "PK", "MY", "HK", "JM", "TT", "MT")
    /** Countries with more languages than the one the system names first. */
    private val ALSO = setOf("fr-BE", "de-BE", "fr-CH", "it-CH", "fr-CA", "de-LU", "fr-LU", "es-US")
    private var engine: TextToSpeech? = null

    /** The main language of [country], or null when the reader's own is spoken there. */
    fun foreign(country: String?, reader: Locale = Locale.getDefault()): Locale? {
        val cc = country ?: return null
        val own = reader.language
        if ((own == "en" && cc in ENGLISH) || "$own-$cc" in ALSO) return null
        val lang = android.icu.util.ULocale.addLikelySubtags(android.icu.util.ULocale("und_$cc")).language
        return if (lang.isNullOrEmpty() || lang == "und" || lang == own) null else Locale(lang, cc)
    }

    fun say(context: Context, text: String, language: Locale) {
        stop()
        val app = context.applicationContext
        fun silent() { stop(); Toast.makeText(app, app.getString(R.string.place_speak_no_voice), Toast.LENGTH_SHORT).show() }
        engine = TextToSpeech(app) { status ->
            val e = engine
            if (e == null || status != TextToSpeech.SUCCESS || e.setLanguage(language) < TextToSpeech.LANG_AVAILABLE) { silent(); return@TextToSpeech }
            e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = e.shutdown()
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) = e.shutdown()
            })
            e.speak(text, TextToSpeech.QUEUE_FLUSH, null, "place")
        }
    }

    private fun stop() { runCatching { engine?.shutdown() }; engine = null }
}

/** The speaker of a name or an address: [size] is the symbol's box; the tap area reaches past it without moving the line it stands in. */
@Composable
internal fun SpeakerButton(text: String, language: Locale, size: Dp, tint: Color, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Box(modifier.size(size, 20.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.requiredSize(40.dp).clip(CircleShape).dpadHighlight(CircleShape).clickable { PlaceSpeaker.say(context, text, language) },
            contentAlignment = Alignment.Center,
        ) { Icon(Sym.VolumeUp, stringResource(R.string.place_speak), tint = tint, modifier = Modifier.size(size)) }
    }
}

/** The language the page's title is spoken in; null where the reader's own is spoken, and for a pin or an address. */
@Composable
internal fun rememberTitleSpeech(place: Place): Locale? {
    val country = rememberPlaceRows(place).country
    return remember(place.id, place.category, country) { if (place.id.startsWith("pin:") || !place.isListing()) null else PlaceSpeaker.foreign(country) }
}

/** The speaker after the last word of the title: 11 dp on, a 26 dp symbol in the accent. */
internal fun titleSpeaker(title: String, language: Locale) = androidx.compose.foundation.text.InlineTextContent(
    androidx.compose.ui.text.Placeholder(37.sp, 20.sp, androidx.compose.ui.text.PlaceholderVerticalAlign.TextCenter),
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) { SpeakerButton(title, language, 26.dp, PlaceLook.accent(isAppInDarkTheme())) }
}

// ---- rows of the info group ----

/** "Find a table · example.com": the words, then the site in gray. */
@Composable
internal fun SiteRow(icon: ImageVector, label: String, url: String, dark: Boolean) {
    val context = LocalContext.current
    PlaceInfoRow(icon, dark, Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }) {
        Text(
            buildAnnotatedString {
                append(label)
                withStyle(SpanStyle(color = PlaceLook.hint(dark))) { append(" · " + websiteLabel(url)) }
            },
            style = PlaceType.body, color = PlaceLook.rowInk(dark), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The address in the place's own language, one line without an icon, 46 dp high. */
@Composable
internal fun LocalAddressRow(address: String, language: Locale?, dark: Boolean) {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(start = PlaceLook.ICON + PlaceLook.ICON_GAP), verticalAlignment = Alignment.CenterVertically) {
        Text(address, style = PlaceType.body, color = PlaceLook.rowInk(dark), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = if (language != null) 26.dp else 0.dp))
        if (language != null) SpeakerButton(address, language, 17.dp, PlaceLook.fine(dark))
    }
}

/** Parking named in the place's features when the record itself has none: a lot or garage, never the street, valets or bicycles. */
internal fun parkingOf(rows: PlaceRows, about: List<AboutSection>): CustomerParking? {
    rows.parking?.let { return it }
    val labels = about.flatMap { it.items }
        .map { it.lowercase(Locale.ROOT) }.filter { "parking" in it && NOT_CUSTOMER.none { w -> w in it } }
    if (labels.isEmpty()) return null
    val free = labels.any { "free" in it }
    val paid = labels.any { "paid" in it }
    return CustomerParking(if (free == paid) null else free)
}

private val NOT_CUSTOMER = listOf("street", "valet", "bike", "bicycle", "wheelchair", "accessible", "disabled", "no ", "difficult", "plenty")

/** "Customer parking" and whether it is free, when that is known. */
@Composable
internal fun OverviewParking(place: Place, dark: Boolean) {
    val rows = rememberPlaceRows(place)
    val parking = remember(rows, place.about) { parkingOf(rows, place.about) } ?: return
    val ink = PlaceLook.rowInk(dark)
    InfoCard(CardSlot(first = true, last = true), dark) {
        PlaceInfoRow(Sym.LocalParking, dark) {
            Column {
                Text(stringResource(R.string.place_customer_parking), style = PlaceType.header, color = ink)
                parking.free?.let { Text(stringResource(if (it) R.string.place_parking_free else R.string.place_parking_paid), style = PlaceType.header, color = PlaceLook.hint(dark)) }
            }
        }
    }
}

@Composable
private fun ArrowText(text: String, dark: Boolean) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(text, style = PlaceType.body, color = PlaceLook.rowInk(dark), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    Icon(Sym.ChevronRight, null, tint = PlaceLook.fine(dark), modifier = Modifier.padding(end = 4.dp).size(24.dp))
}

/** A hotel's amenities, the four most asked for first: "Pool · Breakfast · Wi-Fi · Air conditioning". A tap lists all of them. */
@Composable
internal fun HotelAmenitiesCard(place: Place, dark: Boolean) {
    val all = rememberPlaceRows(place).amenities
    if (all.isEmpty()) return
    var open by remember(place.id) { mutableStateOf(false) }
    val own = mapOf(21 to R.string.hotel_amenity_pool, 10 to R.string.hotel_amenity_breakfast, 22 to R.string.hotel_amenity_wifi, 2 to R.string.hotel_amenity_ac)
    val first = own.filterKeys { id -> all.any { it.first == id } }.values.map { stringResource(it) }
    val shown = (first + all.filter { it.first !in own && it.first != WHEELCHAIR_AMENITY }.map { it.second }).take(4)
    if (shown.isEmpty()) return
    InfoCard(CardSlot(first = true, last = true), dark) {
        PlaceInfoRow(Sym.AwardStar, dark, Modifier.dpadHighlight(RoundedCornerShape(8.dp)).clickable { open = !open }) {
            if (open) Text(all.filter { it.first != WHEELCHAIR_AMENITY }.joinToString(" · ") { it.second }, style = PlaceType.body, color = PlaceLook.rowInk(dark))
            else ArrowText(shown.joinToString(" · "), dark)
        }
    }
}

/** The hotel list's "Accessible" is said with the place's other accessibility facts. */
private const val WHEELCHAIR_AMENITY = 11

/** "LGBTQ+ friendly", in Google's words, with a heart. */
@Composable
internal fun OverviewLgbtq(place: Place, dark: Boolean) {
    val label = rememberPlaceRows(place).lgbtqFriendly ?: return
    Row(Modifier.fillMaxWidth().padding(top = 20.dp).height(PlaceLook.ROW_MIN), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(18.dp)) {
            val s = size.width / 24f
            val heart = Path().apply {
                moveTo(12f * s, 21.35f * s)
                cubicTo(5.4f * s, 15.36f * s, 2f * s, 12.28f * s, 2f * s, 8.5f * s)
                cubicTo(2f * s, 5.42f * s, 4.42f * s, 3f * s, 7.5f * s, 3f * s)
                cubicTo(9.24f * s, 3f * s, 10.91f * s, 3.81f * s, 12f * s, 5.09f * s)
                cubicTo(13.09f * s, 3.81f * s, 14.76f * s, 3f * s, 16.5f * s, 3f * s)
                cubicTo(19.58f * s, 3f * s, 22f * s, 5.42f * s, 22f * s, 8.5f * s)
                cubicTo(22f * s, 12.28f * s, 18.6f * s, 15.36f * s, 12f * s, 21.35f * s)
                close()
            }
            clipPath(heart) {
                HEART_LEFT.forEachIndexed { i, c -> drawRect(Color(c), Offset((2f + 2f * i) * s, 0f), Size(2.1f * s, size.height)) }
                HEART_RIGHT.forEachIndexed { i, c -> drawRect(Color(c), Offset(12f * s, (3f + 3.06f * i) * s), Size(12f * s, 3.2f * s)) }
            }
        }
        Spacer(Modifier.width(PlaceLook.ICON_GAP))
        Text(label, style = PlaceType.body, color = PlaceLook.rowInk(dark))
    }
}

private val HEART_LEFT = listOf(0xFFFFFFFF, 0xFFF5A9B8, 0xFF5BCEFA, 0xFF613915, 0xFF000000)
private val HEART_RIGHT = listOf(0xFFE40303, 0xFFFF8C00, 0xFFFFED00, 0xFF008026, 0xFF004CFF, 0xFF732982)

/** "Similar hotels nearby": the hotels the hotel's own record names, with the price on the picture. */
@Composable
internal fun OverviewSimilarHotels(place: Place, dark: Boolean, onOpenPlace: (Place) -> Unit) {
    val hotels = rememberPlaceRows(place).similarHotels
    if (hotels.isEmpty()) return
    Text(
        stringResource(R.string.hotel_similar), style = PlaceType.areaTitle.copy(fontWeight = FontWeight.Normal), color = PlaceLook.rowInk(dark),
        modifier = Modifier.padding(top = 32.dp),
    )
    Row(
        Modifier.bleed(20.dp).fillMaxWidth().padding(top = 17.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { hotels.forEach { h -> SimilarHotelCard(h, dark) { onOpenPlace(h.asPlace()) } } }
    app.vela.ui.SearchActions.moreHotels?.let { more ->
        // Google's words alone in a 48 dp row under the cards: a search for the hotels around this one.
        Box(
            Modifier.padding(top = 3.dp).fillMaxWidth().height(48.dp).clip(CircleShape).dpadHighlight(CircleShape).clickable(onClick = more),
            contentAlignment = Alignment.Center,
        ) { Text(stringResource(R.string.hotel_more_hotels), style = PlaceType.button, color = PlaceLook.accent(dark)) }
    }
}

/**
 * Google's last row, "About data sources": one rounded row with the teal words. Google's opens a help page about its listings; Vela
 * opens a short note of its own saying where its data comes from, with a button to that help page.
 */
@Composable
internal fun OverviewDataSources(place: Place) {
    val dark = isAppInDarkTheme()
    val context = LocalContext.current
    var open by remember(place.id) { mutableStateOf(false) }
    val shape = RoundedCornerShape(PlaceLook.CARD_CORNER)
    Text(
        stringResource(R.string.place_data_sources), style = PlaceType.button, color = PlaceLook.accent(dark),
        modifier = Modifier.fillMaxWidth().padding(horizontal = PlaceLook.CARD_INSET).padding(top = PlaceLook.CARD_GAP).clip(shape).background(PlaceLook.card(dark))
            .dpadHighlight(shape).clickable { open = true }.height(48.dp).padding(start = 20.dp, end = 16.dp, top = 14.dp),
    )
    if (!open) return
    val google = !app.vela.ui.GoogleFree.on.value
    val link = google && !app.vela.ui.HideExternalLinks.on.value
    app.vela.ui.VelaDialog(
        onDismissRequest = { open = false },
        title = stringResource(R.string.place_data_sources),
        confirmText = stringResource(if (link) R.string.place_data_sources_help else R.string.place_close),
        onConfirm = {
            open = false
            if (link) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GOOGLE_SOURCES_HELP_URL))) }
        },
        dismissText = stringResource(R.string.place_close),
        onDismiss = { open = false },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(if (google) R.string.place_data_sources_body else R.string.place_data_sources_body_free))
            if (google) Text(stringResource(R.string.place_data_sources_map))
            if (link) Text(stringResource(R.string.place_data_sources_link))
        }
    }
}

/** Google's help article behind its own "About data sources" row. */
internal const val GOOGLE_SOURCES_HELP_URL = "https://support.google.com/local-listings/answer/9851099"

@Composable
private fun SimilarHotelCard(h: SimilarHotel, dark: Boolean, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(PlaceLook.PHOTO_CORNER)
    Column(Modifier.width(232.dp).clip(shape).background(PlaceLook.tile(dark)).dpadHighlight(shape).clickable(onClick = onOpen)) {
        // No picture and no price: no empty box.
        if (h.price != null || (h.photoUrl != null && app.vela.ui.LoadPhotos.on.value)) Box(Modifier.fillMaxWidth().height(122.dp).background(PlaceLook.pill(dark))) {
            if (h.photoUrl != null && app.vela.ui.LoadPhotos.on.value) coil.compose.AsyncImage(model = h.photoUrl, contentDescription = h.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            h.price?.let {
                Text(
                    it, fontSize = 16.sp, lineHeight = 20.sp, color = if (dark) Color.White else Color(0xFF202124),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp).clip(RoundedCornerShape(8.dp)).background(if (dark) Color(0xFF131314) else Color.White).padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
        Column(Modifier.fillMaxWidth().heightIn(min = 126.dp).padding(start = 16.dp, end = 16.dp, top = 15.dp, bottom = 12.dp)) {
            Text(h.name, style = PlaceType.button.copy(fontSize = 16.sp, lineHeight = 18.9.sp), color = PlaceLook.rowInk(dark), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            h.rating?.let { stars ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(String.format(Locale.US, "%.1f", stars), style = PlaceType.header, color = PlaceLook.fine(dark))
                    app.vela.ui.RatingStars(stars, modifier = Modifier.padding(horizontal = 2.dp), starSize = 13.dp)
                    h.reviewCount?.let { Text("($it)", style = PlaceType.header, color = PlaceLook.fine(dark)) }
                }
            }
            h.line?.let { Text(it, style = PlaceType.header, color = PlaceLook.fine(dark), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private fun SimilarHotel.asPlace() = Place(
    id = featureId, name = name, location = location, rating = rating, reviewCount = reviewCount, featureId = featureId,
)
