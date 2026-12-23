package app.vela.ui.place

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.AboutSection
import app.vela.core.model.MenuSection
import app.vela.core.phototext.TranslatedLines
import app.vela.core.placedata.BingTranslator
import app.vela.ui.AppLocale
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.SymOutlined
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** Whether a menu in another language is translated as soon as it is opened (Settings > Places, on by default). Off, a tap does it. */
object AutoTranslateMenus {
    val on = mutableStateOf(true)
    private const val KEY = "auto_translate_menus"

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
}

/** What the text of a page is translated with and where the answers are kept; the view model sets both at start. */
internal object TextTranslator {
    @Volatile var http: OkHttpClient? = null
    @Volatile var kept: TranslatedLines? = null

    fun engine(): PageEngine? = http?.let { h -> PageTranslation.engine(h) { android.util.Log.i("VelaTextTr", it) } }
}

/**
 * Which lines of a menu are translated, and whether a menu reads as another language. Unlike a page of prose
 * ([PageTranslatePolicy]), a menu is mostly headings and dish names of a few capitalized words, often without a sentence.
 */
internal object MenuTranslatePolicy {
    const val MAX_STRINGS = 200
    private val URLISH = Regex("""^(https?://|www\.)\S+$|^\S+@\S+\.\S+$""", RegexOption.IGNORE_CASE)
    /** Enough text to tell a menu's language; a real one had 144,000 characters. */
    internal const val SAMPLE_CHARS = 12_000

    private val MENU_FOREIGN_WORDS = setOf(
        // French
        "de", "du", "des", "au", "aux", "et", "en", "avec", "sans", "le", "la", "les", "une", "pour", "nous", "vous",
        "entrées", "entrees", "plats", "boissons", "végétal", "vegetal", "services", "déjeuner", "dîner", "gastronomiques",
        // Spanish
        "el", "los", "las", "con", "sin", "del", "al", "para", "por", "entrantes", "postres", "bebidas", "platos", "calientes", "fríos",
        // Italian
        "il", "di", "da", "alla", "ai", "agli", "per", "antipasti", "primi", "secondi", "contorni", "dolci", "bevande", "piatti",
        // German
        "der", "die", "das", "mit", "und", "vom", "zum", "zur", "aus", "für", "vorspeisen", "hauptgerichte", "nachspeisen", "getränke", "beilagen",
        // Portuguese
        "com", "sem", "dos", "das", "entradas", "pratos", "sobremesas", "bebidas",
        // Dutch
        "het", "een", "van", "met", "voorgerechten", "hoofdgerechten", "nagerechten", "dranken",
    )

    private val MENU_ENGLISH_WORDS = setOf(
        "the", "and", "with", "for", "from", "served", "choice", "fresh", "grilled", "roasted", "fried", "baked",
        "chicken", "beef", "pork", "salad", "soup", "sides", "drinks", "beverages", "appetizers", "starters",
        "mains", "entrees", "sandwiches", "burgers", "breakfast", "lunch", "dinner", "cheese", "sauce",
        "your", "our", "or", "in", "on", "of", "to",
    )

    /** True when [raw] is a dish name, section title, or description worth translating (never prices, numbers, or URLs). */
    fun translatable(raw: String): Boolean {
        val s = raw.trim()
        if (s.length < 2 || s.length > PageTranslatePolicy.MAX_LINE_CHARS) return false
        val letters = s.count { it.isLetter() }
        if (letters < 2) return false
        if (URLISH.matches(s)) return false
        if (letters * 2 < s.count { !it.isWhitespace() }) return false
        return true
    }

    /** The lines worth translating, each once; for an English reader, not those that already read as English. */
    fun select(all: List<String>, to: String = "en"): List<String> =
        all.map { it.trim() }.filter { translatable(it) && !(to == "en" && BingTranslator.looksEnglish(it)) }.distinct().take(MAX_STRINGS)

    /** The first [SAMPLE_CHARS] of the menu's texts, whole strings, joined by spaces. */
    internal fun sampleOf(texts: List<String>): String = buildString {
        for (t in texts) {
            val s = t.trim()
            if (s.isEmpty()) continue
            if (isNotEmpty()) append(' ')
            append(s)
            if (length >= SAMPLE_CHARS) break
        }
    }

    /**
     * Whether the menu reads as another language than [to]. For an English reader:
     * - Passes [PageTranslatePolicy.looksForeign], OR
     * - Contains >= 15% non-Latin script letters (at least 4 letters), OR
     * - Contains accented Latin words (>= 2 distinct accented words and >= 4% accented letters) without English dominating, OR
     * - Contains >= 2 foreign menu/culinary words and at least as many foreign hits as English hits.
     */
    fun looksForeign(texts: List<String>, to: String = "en"): Boolean {
        val sample = sampleOf(texts)
        if (sample.isEmpty()) return false
        if (PageTranslatePolicy.looksForeign(sample, "", to)) return true
        if (to != "en") return false
        val letters = sample.filter { it.isLetter() }
        if (letters.length < 4) return false
        val nonLatin = letters.count { it.code > 0x24F && it.code !in 0x1E00..0x1EFF }
        if (nonLatin * 100 >= letters.length * 15) return true

        val words = PageTranslatePolicy.letterRuns(sample.lowercase())
        if (words.isEmpty()) return false
        val foreign = words.count { it in MENU_FOREIGN_WORDS }
        val english = words.count { it in MENU_ENGLISH_WORDS }
        if (foreign >= 2 && foreign >= english) return true

        val accentedLetters = letters.count { it.code in 0x00C0..0x024F }
        val accentedWords = words.filter { w -> w.any { it.code in 0x00C0..0x024F } }.toSet().size
        return accentedWords >= 2 && accentedLetters * 100 >= letters.length * 4 && english * 2 <= words.size
    }
}

/**
 * The translation of one page of text, the menu, About or the updates, into the app's language [to]. Nothing is asked before
 * [translate]; the lines go out in batches to the engines of [PageEngine], and each answer is kept, so the page is translated
 * once. A second tap puts the original back.
 */
internal class TextTranslation(
    private val scope: CoroutineScope,
    val texts: List<String>,
    private val to: String,
    menu: Boolean,
    private val newEngine: () -> PageEngine? = TextTranslator::engine,
    private val kept: TranslatedLines? = TextTranslator.kept,
) {
    var on by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    /** The user pressed the row, so the page no longer translates by itself. */
    var touched = false
        private set
    private val done = mutableStateMapOf<String, String>()
    private var job: Job? = null
    private val wanted: List<String> = if (menu) MenuTranslatePolicy.select(texts, to) else PageTranslatePolicy.select(texts, to)

    /** The text reads as another language than the app's; the row shows only then. */
    val foreign: Boolean = if (menu) MenuTranslatePolicy.looksForeign(texts, to) else PageTranslatePolicy.looksForeign(texts.joinToString(" "), "", to)

    /** [s] as the page shows it now. */
    fun show(s: String): String = if (on) done[s.trim()] ?: s else s

    fun menu(sections: List<MenuSection>): List<MenuSection> =
        if (!on) sections
        else sections.map { s -> s.copy(title = show(s.title), items = s.items.map { it.copy(name = show(it.name), description = it.description?.let(::show)) }) }

    fun about(sections: List<AboutSection>): List<AboutSection> =
        if (!on) sections else sections.map { s -> s.copy(title = show(s.title), items = s.items.map(::show)) }

    fun toggle() {
        touched = true
        if (on) original() else translate()
    }

    fun translate() {
        on = true
        failed = false
        if (busy) return
        busy = true
        job = scope.launch {
            try {
                withContext(Dispatchers.IO) { wanted.mapNotNull { t -> kept?.get(t, to)?.let { t to it } } }.forEach { (t, v) -> done[t] = v }
                val missing = wanted.filter { it !in done }
                val fresh = ArrayList<Pair<String, String>>()
                if (missing.isNotEmpty()) newEngine()?.run(missing) { part ->
                    val got = part.mapNotNull { (k, v) -> v?.takeIf { it.isNotBlank() }?.let { k to it } }
                    done.putAll(got)
                    fresh += got
                }
                withContext(Dispatchers.IO) { kept?.putAll(fresh, to) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                busy = false
            }
            if (done.isEmpty() && wanted.isNotEmpty()) { on = false; failed = true }
        }
    }

    private fun original() {
        job?.cancel()
        busy = false
        on = false
    }

    internal suspend fun awaitDone() { job?.join() }
}

/** The translation of [texts] for the page [key]; a menu translates by itself when that is switched on. */
@Composable
internal fun rememberTextTranslation(key: Any, texts: List<String>, menu: Boolean = false): TextTranslation {
    val scope = rememberCoroutineScope()
    val to = AppLocale.effective().language
    val tt = remember(key, texts, to) { TextTranslation(scope, texts, to, menu) }
    val auto = menu && AutoTranslateMenus.on.value && !app.vela.core.data.LowDataMode.enabled
    LaunchedEffect(tt, auto) { if (auto && tt.foreign && !tt.touched && !tt.on && !tt.failed) tt.translate() }
    return tt
}

/** The line above a page in another language: "Translate", then "Translated · Show original". Nothing for a page in the app's own. */
@Composable
internal fun TextTranslateRow(tt: TextTranslation, dim: Color, modifier: Modifier = Modifier) {
    if (!tt.foreign && !tt.on) return
    val style = MaterialTheme.typography.bodyMedium
    val accent = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier.fillMaxWidth().height(48.dp).clip(shape).dpadHighlight(shape).clickable { tt.toggle() }.padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(SymOutlined.Language, contentDescription = null, tint = if (tt.on) dim else accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        when {
            tt.on && tt.busy -> {
                Text(stringResource(R.string.partner_page_translating), style = style, color = dim)
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = dim)
            }
            tt.on -> {
                Text(stringResource(R.string.partner_page_translated), style = style, color = dim)
                Text(" · ", style = style, color = dim)
                Text(stringResource(R.string.text_translate_original), style = style, fontWeight = FontWeight.Medium, color = accent)
            }
            tt.failed -> {
                Text(stringResource(R.string.text_translate_failed), style = style, color = dim)
                Text(" · ", style = style, color = dim)
                Text(stringResource(R.string.text_translate_retry), style = style, fontWeight = FontWeight.Medium, color = accent)
            }
            else -> Text(stringResource(R.string.text_translate), style = style, fontWeight = FontWeight.Medium, color = accent)
        }
    }
}
