package app.vela.ui.place

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vela.R
import app.vela.core.data.LowDataMode
import app.vela.core.guide.GaultMillau
import app.vela.core.guide.GaultMillauAward
import app.vela.core.guide.GaultMillauClient
import app.vela.core.guide.GaultMillauStore
import app.vela.core.guide.LaListeAward
import app.vela.core.guide.LaListeClient
import app.vela.core.guide.LaListeStore
import app.vela.core.guide.Michelin
import app.vela.core.guide.MichelinEntry
import app.vela.core.model.Place
import app.vela.ui.HideExternalLinks
import app.vela.ui.dpadHighlight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Restaurant guide awards on a restaurant's page (SPEC, Restaurant guide awards): the MICHELIN distinction from a table on the
 * phone, Gault&Millau's score and La Liste's. Each guide has its own switch (Settings > Places, on by default), and the two that
 * are asked have their cache on the phone and their gate: nothing is asked offline, in low data mode, for a place that is no
 * restaurant, or where the guide has no restaurants.
 */
object GuideAwards {
    val michelin = mutableStateOf(true)
    val gaultMillau = mutableStateOf(true)
    val laListe = mutableStateOf(true)
    private var dir: File? = null

    private val gmClient: GaultMillauClient by lazy { GaultMillauClient(store = GaultMillauStore(dir?.let { File(it, "guide_awards.json") })) }
    private val llClient: LaListeClient by lazy { LaListeClient(store = LaListeStore(dir?.let { File(it, "laliste_cities.json") })) }

    fun init(context: Context) {
        michelin.value = prefs(context).getBoolean(KEY_MI, true)
        gaultMillau.value = prefs(context).getBoolean(KEY_GM, true)
        laListe.value = prefs(context).getBoolean(KEY_LL, true)
        dir = context.cacheDir
    }

    fun setMichelin(context: Context, value: Boolean) {
        michelin.value = value
        prefs(context).edit().putBoolean(KEY_MI, value).apply()
    }

    fun setGaultMillau(context: Context, value: Boolean) {
        gaultMillau.value = value
        prefs(context).edit().putBoolean(KEY_GM, value).apply()
    }

    fun setLaListe(context: Context, value: Boolean) {
        laListe.value = value
        prefs(context).edit().putBoolean(KEY_LL, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_MI = "guide_michelin"
    private const val KEY_GM = "guide_gault_millau"
    private const val KEY_LL = "guide_la_liste"

    /** Restaurants only; parked cars and dropped pins never. */
    fun eligible(place: Place): Boolean =
        !place.id.startsWith("pin:") && !place.id.startsWith("parking:") && !place.permanentlyClosed && GaultMillau.isRestaurant(place.category, place.placeType)

    /** The log line has the outcome and the number of requests, never a name or a position. */
    /** Looked for in the table on the phone, so it needs no network. */
    suspend fun lookupMichelin(place: Place): MichelinEntry? = withContext(Dispatchers.IO) {
        if (app.vela.core.config.CalibrationStore.latest.tune("guideMichelin", 1.0) <= 0.0) return@withContext null
        Michelin.pick(listOf(place.name), place.location.lat, place.location.lng)
    }

    suspend fun lookupGaultMillau(place: Place): GaultMillauAward? = withContext(Dispatchers.IO) {
        if (LowDataMode.enabled || app.vela.core.config.CalibrationStore.latest.tune("guideGaultMillau", 1.0) <= 0.0) return@withContext null
        val country = GaultMillau.countryOf(place.address, app.vela.ui.AppLocale.effective().toLanguageTag())
        val r = gmClient.lookup(place.id, listOf(place.name), place.location.lat, place.location.lng, country)
        android.util.Log.i("VelaGuides", "gault millau: ${r.outcome} requests=${r.requests}")
        r.award
    }

    suspend fun lookupLaListe(place: Place): LaListeAward? = withContext(Dispatchers.IO) {
        if (LowDataMode.enabled || app.vela.core.config.CalibrationStore.latest.tune("guideLaListe", 1.0) <= 0.0) return@withContext null
        val r = llClient.lookup(listOf(place.name), place.location.lat, place.location.lng)
        android.util.Log.i("VelaGuides", "la liste: ${r.outcome} requests=${r.requests}")
        r.award
    }
}

/** One card with a line per guide that knows the restaurant, and nothing when none does. */
@Composable
internal fun GuideAwardRow(place: Place, dark: Boolean) {
    val miOn = GuideAwards.michelin.value
    val gmOn = GuideAwards.gaultMillau.value && !LowDataMode.enabled
    val llOn = GuideAwards.laListe.value && !LowDataMode.enabled
    if ((!miOn && !gmOn && !llOn) || !GuideAwards.eligible(place)) return
    var mi by remember(place.id) { mutableStateOf<MichelinEntry?>(null) }
    var gm by remember(place.id) { mutableStateOf<GaultMillauAward?>(null) }
    var ll by remember(place.id) { mutableStateOf<LaListeAward?>(null) }
    LaunchedEffect(place.id, place.location, miOn) { mi = if (miOn) GuideAwards.lookupMichelin(place) else null }
    LaunchedEffect(place.id, place.address, gmOn) { gm = if (gmOn) GuideAwards.lookupGaultMillau(place) else null }
    LaunchedEffect(place.id, llOn) { ll = if (llOn) GuideAwards.lookupLaListe(place) else null }
    val linksOn = !HideExternalLinks.on.value
    val plan = remember(mi, gm, ll, linksOn) { GuideAwardCard.plan(gm, ll, linksOn, mi, mi?.let { Michelin.table.asOf }.orEmpty()) }
    AnimatedVisibility(visible = plan != null, exit = ExitTransition.None) { if (plan != null) GuideAwardCardBody(plan, dark) }
}

/** The card: a medal, the lines, the edition under them and a faint laurel behind the right edge. */
@Composable
private fun GuideAwardCardBody(plan: GuideAwardCard.Plan, dark: Boolean) {
    val pal = GuideAwardCard.palette(dark)
    val shape = RoundedCornerShape(16.dp)
    val context = LocalContext.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            .animateContentSize()
            .clip(shape)
            .background(Color(pal.fill))
            .border(1.dp, Color(pal.border), shape),
    ) {
        LaurelWatermark(Color(pal.icon), Modifier.matchParentSize())
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MedalIcon(Color(pal.icon), Color(pal.fill))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                plan.lines.forEachIndexed { i, line ->
                    GuideAwardLine(line, first = i == 0, color = Color(pal.text), context = context)
                }
                if (plan.footerYear != null) {
                    val footer = stringResource(if (plan.footerPlural) R.string.guide_award_footer_many else R.string.guide_award_footer_one, plan.footerYear.toString())
                    Text(footer, color = Color(pal.footer), fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** One tap target: "Gault&Millau 15.5/20 · 3 toques" (the first line medium, the next regular); a tap opens the guide's page. */
@Composable
private fun GuideAwardLine(line: GuideAwardCard.Line, first: Boolean, color: Color, context: Context) {
    val guideName = stringResource(
        when (line.guide) {
            GuideAwardCard.Guide.MICHELIN -> R.string.guide_award_name_michelin
            GuideAwardCard.Guide.GAULT_MILLAU -> R.string.guide_award_name_gm
            GuideAwardCard.Guide.LA_LISTE -> R.string.guide_award_name_ll
        },
    )
    val title = when (line.guide) {
        GuideAwardCard.Guide.MICHELIN -> guideName
        GuideAwardCard.Guide.GAULT_MILLAU -> stringResource(R.string.guide_award_mark, line.score)
        GuideAwardCard.Guide.LA_LISTE -> stringResource(R.string.guide_award_laliste, line.score)
    }
    val honor = when (val h = line.honor) {
        is GuideAwardCard.Honor.Toques -> pluralStringResource(R.plurals.guide_award_toques, h.count, h.count)
        GuideAwardCard.Honor.GoldToques -> stringResource(R.string.guide_award_gold_toques)
        is GuideAwardCard.Honor.Crowns -> pluralStringResource(R.plurals.guide_award_crowns, h.count, h.count)
        GuideAwardCard.Honor.CrownsPlus -> stringResource(R.string.guide_award_crowns_plus)
        is GuideAwardCard.Honor.Stars -> if (h.count > 0) pluralStringResource(R.plurals.guide_award_michelin_stars, h.count, h.count) else stringResource(R.string.guide_award_michelin_starred)
        GuideAwardCard.Honor.BibGourmand -> stringResource(R.string.guide_award_michelin_bib)
        GuideAwardCard.Honor.Selected -> stringResource(R.string.guide_award_michelin_selected)
        null -> null
    }
    val origin = line.origin
    val year = when {
        line.year != null -> stringResource(if (origin?.since == true) R.string.guide_award_since else R.string.guide_award_line_year, line.year.toString())
        origin != null -> stringResource(R.string.guide_award_no_year)
        else -> null
    }
    val text = GuideAwardCard.lineText(title, honor, year)
    // How old the MICHELIN figure is: its source and the month the table was built.
    val note = origin?.let {
        stringResource(R.string.guide_award_as_of, if (it.openStreetMap) "OpenStreetMap" else "Wikidata", GuideAwardCard.monthText(it.asOf, app.vela.ui.AppLocale.effective()))
    }
    val url = line.url
    val shape = RoundedCornerShape(8.dp)
    val openLabel = stringResource(R.string.guide_award_open, guideName)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 30.dp)
            .clip(shape)
            .then(if (url != null) Modifier.dpadHighlight(shape).clickable(onClickLabel = openLabel) { runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) } } else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(text, note).joinToString(", ") },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(
                text, color = color, fontSize = 15.sp, lineHeight = 22.sp,
                fontWeight = if (first) FontWeight.Medium else FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (note != null) Text(note, color = color.copy(alpha = 0.8f), fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A gold medal: a disc with a ring on two ribbon tails, in a 24 unit box; [cut] is the card fill the ring is drawn in. */
@Composable
private fun MedalIcon(c: Color, cut: Color) {
    Canvas(Modifier.size(24.dp)) {
        val k = size.minDimension / 100f
        val left = Path().apply {
            moveTo(22f * k, 62f * k); lineTo(44f * k, 72f * k); lineTo(30f * k, 98f * k); lineTo(24f * k, 86f * k); lineTo(10f * k, 90f * k); close()
        }
        val right = Path().apply {
            moveTo(78f * k, 62f * k); lineTo(56f * k, 72f * k); lineTo(70f * k, 98f * k); lineTo(76f * k, 86f * k); lineTo(90f * k, 90f * k); close()
        }
        drawPath(left, c)
        drawPath(right, c)
        drawCircle(c, 36f * k, Offset(50f * k, 38f * k))
        drawCircle(cut, 22f * k, Offset(50f * k, 38f * k), style = Stroke(5f * k))
    }
}

/** The laurel wreath at the card's right edge, about 12 percent opacity, drawn as one offscreen layer so overlapping leaves do not double up. */
@Composable
private fun LaurelWatermark(c: Color, modifier: Modifier) {
    Canvas(modifier.graphicsLayer { alpha = 0.12f; compositingStrategy = CompositingStrategy.Offscreen }) {
        val side = size.height
        val inset = 8.dp.toPx()
        translate(left = size.width - side - inset, top = 0f) {
            drawLaurel(c, side)
        }
    }
}

/** Two branches of seven leaf pairs on a stem each, opening upward, inside a [side] px square. */
private fun DrawScope.drawLaurel(c: Color, side: Float) {
    val u = side / 100f
    val r = 38f
    val cx = 50f
    val cy = 50f
    for (sd in intArrayOf(-1, 1)) {
        val stem = Path()
        var a = 0
        while (a < 140) {
            val rad = Math.toRadians(a.toDouble())
            val x = (cx + sd * r * sin(rad)).toFloat() * u
            val y = (cy + r * cos(rad)).toFloat() * u
            if (a == 0) stem.moveTo(x, y) else stem.lineTo(x, y)
            a += 4
        }
        drawPath(stem, c, style = Stroke(1.6f * u, cap = StrokeCap.Round))
        val la = r * 0.22f
        val lb = r * 0.085f
        for (i in 0 until 7) {
            val th = Math.toRadians(8.0 + i * (125.0 / 6.0))
            val px = cx + sd * r * sin(th).toFloat()
            val py = cy + r * cos(th).toFloat()
            val tx = sd * cos(th).toFloat()
            val ty = -sin(th).toFloat()
            val tang = Math.toDegrees(atan2(ty.toDouble(), tx.toDouble())).toFloat()
            for (off in intArrayOf(-1, 1)) {
                val ox = (px - off * (-ty) * r * 0.07f + tx * la * 0.55f) * u
                val oy = (py - off * tx * r * 0.07f + ty * la * 0.55f) * u
                rotate(tang + off * 32f, Offset(ox, oy)) {
                    drawOval(c, Offset(ox - la * u, oy - lb * u), Size(2f * la * u, 2f * lb * u))
                }
            }
        }
    }
}
