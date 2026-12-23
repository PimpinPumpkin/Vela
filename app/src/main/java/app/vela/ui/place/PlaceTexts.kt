package app.vela.ui.place

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.LowDataMode
import app.vela.core.phototext.TranslatedLines
import app.vela.core.placedata.BingTranslator
import app.vela.ui.AppLocale
import app.vela.ui.dpadHighlight
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Whether a place's description, the owner's text and the posts in another language are translated by themselves (Settings > Places, on by
 *  default). Off, a tap does it. */
object TranslateDescriptions {
    val on = mutableStateOf(true)
    private const val KEY = "translate_descriptions"

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
}

/** Which lines of a place's text are sent to the translator. */
internal object DescriptionPolicy {
    /** Fewer letters than this tell no language. */
    private const val MIN_LETTERS = 8

    /** None unless the whole [text] reads as another language than [to]; then its lines, by the menu translator's rules. */
    fun lines(text: String, to: String = "en"): List<String> {
        if (text.count { it.isLetter() } < MIN_LETTERS) return emptyList()
        val english = BingTranslator.looksEnglish(text)
        val foreign = if (to == "en") !english && MenuTranslatePolicy.looksForeign(listOf(text), to) else english || MenuTranslatePolicy.looksForeign(listOf(text), to)
        return if (foreign) MenuTranslatePolicy.select(text.lines(), to) else emptyList()
    }
}

/**
 * The texts of one place (its description, From the owner, the posts) in the app's language [to]. Every text the page draws asks here,
 * and the lines asked within [settleMs] go out together to the engines of [PageEngine]. An answer is kept, so a place is translated once.
 * [choice] is the reader's tap (null = follow the setting); it holds for the place while the app lives.
 */
internal class PlaceTexts(
    private val scope: CoroutineScope,
    private val to: String,
    private val newEngine: ((String) -> Unit) -> PageEngine? = TextTranslator::engine,
    private val kept: () -> TranslatedLines? = { TextTranslator.kept },
    private val scrolling: () -> Boolean = { PlaceDescriptions.scrolling() },
    private val settleMs: Long = SETTLE_MS,
) {
    /** [text] null: the engine found nothing to change. */
    class Line(val text: String?, val language: String?)
    class Shown(val text: String, val language: String?)

    var choice by mutableStateOf<Boolean?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    private val done = mutableStateMapOf<String, Line>()
    private val pending = LinkedHashSet<String>()
    private val flying = HashSet<String>()
    private val failed = HashSet<String>()
    private var job: Job? = null

    /** True when the page draws translations: the tap first, else [auto]. */
    fun showing(auto: Boolean): Boolean = choice ?: auto

    /** [text] with its lines translated, or null while one is missing or when there is nothing to change. */
    fun translation(text: String): Shown? {
        val hits = DescriptionPolicy.lines(text, to).associateWith { done[it] ?: return null }
        if (hits.values.none { it.text != null }) return null
        return Shown(text.lines().joinToString("\n") { hits[it.trim()]?.text ?: it }, hits.values.firstNotNullOfOrNull { it.language })
    }

    /** False once every line came back unchanged: such a text has no line under it. */
    fun offers(text: String): Boolean {
        val lines = DescriptionPolicy.lines(text, to)
        return lines.isNotEmpty() && (lines.any { it !in done } || translation(text) != null)
    }

    /** Asks for what [text] still lacks. A line that failed is asked again only after a tap. */
    fun want(text: String, auto: Boolean) {
        if (!showing(auto)) return
        val fresh = DescriptionPolicy.lines(text, to).filter { it !in flying && it !in done && (choice == true || it !in failed) }
        if (!pending.addAll(fresh) || job?.isActive == true) return
        busy = true
        job = scope.launch {
            delay(if (choice == true) 0 else settleMs)
            send()
        }
    }

    /** The line under a text was tapped: back to the original, or translate. */
    fun toggle(text: String, auto: Boolean) {
        choice = !(showing(auto) && translation(text) != null)
        want(text, auto)
    }

    private suspend fun send() {
        while (pending.isNotEmpty()) {
            val lines = pending.toList()
            pending.clear()
            flying.addAll(lines)
            val got = LinkedHashMap<String, Line>()
            withContext(Dispatchers.IO) { kept()?.let { k -> for (l in lines) k.get(l, to)?.let { got[l] = Line(it, k.get(l + LANGUAGE, to)) } } }
            val missing = lines.filter { it !in got }
            if (missing.isNotEmpty()) {
                var language: String? = null
                val answers = LinkedHashMap<String, String?>()
                try {
                    newEngine { code -> if (code != to) language = language ?: code }?.run(missing) { answers.putAll(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // What did not arrive stays in the original, and the line under it offers Translate again.
                }
                for ((k, v) in answers) got[k] = Line(v, language)
                val save = answers.mapNotNull { (k, v) -> v?.let { k to it } }
                withContext(Dispatchers.IO) { kept()?.putAll(save + save.mapNotNull { (k, _) -> language?.let { k + LANGUAGE to it } }, to) }
            }
            // Never swap text under a scrolling finger.
            while (scrolling()) delay(SCROLL_WAIT_MS)
            done.putAll(got)
            failed.addAll(lines.filter { it !in got })
            flying.removeAll(lines.toSet())
        }
        busy = false
    }

    internal suspend fun awaitDone() { job?.join() }

    private companion object {
        /** Long enough for a place's details to land after the sheet opens, so they share the request. */
        const val SETTLE_MS = 600L
        const val SCROLL_WAIT_MS = 100L
        /** Beside a kept line, under the line and this: the language it was in. */
        const val LANGUAGE = "\n#language"
    }
}

/** The [PlaceTexts] of the places opened lately. */
internal object PlaceDescriptions {
    /** Set by the sheet: true while its body is moving. */
    @Volatile var scrolling: () -> Boolean = { false }

    private const val KEPT = 20
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main) }
    private val places = object : LinkedHashMap<String, PlaceTexts>(KEPT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlaceTexts>?) = size > KEPT
    }

    fun of(placeId: String, to: String): PlaceTexts = places.getOrPut("$to|$placeId") { PlaceTexts(scope, to) }
}

/** A text of a place as the page draws it now, with what [PlaceTextLine] under it needs ([offer] false = no line). */
internal class PlaceText(
    val text: String,
    val offer: Boolean = false,
    val translated: Boolean = false,
    val language: String? = null,
    val busy: Boolean = false,
    val swappedBack: Boolean = false,
    val toggle: () -> Unit = {},
)

@Composable
internal fun rememberPlaceText(placeId: String, text: String): PlaceText {
    val to = AppLocale.effective().language
    val lines = remember(text, to) { DescriptionPolicy.lines(text, to) }
    if (lines.isEmpty()) return PlaceText(text)
    val texts = PlaceDescriptions.of(placeId, to)
    val auto = TranslateDescriptions.on.value && !LowDataMode.enabled
    val showing = texts.showing(auto)
    LaunchedEffect(texts, text, showing) { texts.want(text, auto) }
    if (!texts.offers(text)) return PlaceText(text)
    val translation = if (showing) texts.translation(text) else null
    return PlaceText(
        translation?.text ?: text, offer = true, translated = translation != null,
        language = translation?.language?.let { Locale.forLanguageTag(it).getDisplayLanguage(AppLocale.effective()) }?.takeIf { it.isNotBlank() },
        busy = showing && texts.busy, swappedBack = texts.choice == false,
    ) { texts.toggle(text, auto) }
}

/** The line under a text that was in another language: "Translated from Japanese · See original", else "Translate". */
@Composable
internal fun PlaceTextLine(t: PlaceText, dim: Color, modifier: Modifier = Modifier) {
    if (!t.offer) return
    val style = MaterialTheme.typography.bodySmall
    val shape = RoundedCornerShape(4.dp)
    Row(modifier.heightIn(min = 48.dp).clip(shape).dpadHighlight(shape).clickable(onClick = t.toggle), verticalAlignment = Alignment.CenterVertically) {
        if (t.translated) {
            Text(t.language?.let { stringResource(R.string.place_text_translated_from, it) } ?: stringResource(R.string.partner_page_translated), style = style, color = dim)
            Text(" \u00B7 ", style = style, color = dim)
        }
        val action = when {
            t.translated -> R.string.place_text_original
            t.busy -> R.string.partner_page_translating
            t.swappedBack -> R.string.place_text_translation
            else -> R.string.text_translate
        }
        Text(stringResource(action), style = style, fontWeight = FontWeight.Medium, color = dim)
    }
}
