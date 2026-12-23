package app.vela.core.placedata

import app.vela.core.config.CalibrationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bing's web translator. Its page hands every visitor a token that is good for a while; a POST of the
 * text with that token answers with the translation. Text only, several lines joined by a newline.
 */
class BingTranslator(
    private val http: OkHttpClient,
    // Monotonic, so a change of the phone's clock does not stretch a session.
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    internal class Session(val ig: String, val iid: String, val key: String, val token: String, val at: Long)

    @Volatile private var session: Session? = null
    private val seq = AtomicInteger()

    /** [text] in the language [to] ("en"), or null when it is longer than [MAX_CHARS] or Bing did not answer. [onLanguage] hears the code
     *  of the language it was in. */
    suspend fun translate(text: String, to: String, onLanguage: (String) -> Unit = {}): String? {
        if (text.isBlank() || text.length > MAX_CHARS) return null
        return withContext(Dispatchers.IO) {
            try { ask(text, code(to), onLanguage) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        }
    }

    private fun ask(text: String, to: String, onLanguage: (String) -> Unit): String? {
        // A token Bing ended early gets one fresh session and one more try.
        repeat(2) {
            val s = session?.takeIf { clock() - it.at < SESSION_MS } ?: openSession()?.also { session = it } ?: return null
            val path = CalibrationStore.latest.bingTranslatePath.replace("{IG}", s.ig).replace("{IID}", s.iid + "." + seq.incrementAndGet())
            val form = FormBody.Builder().add("fromLang", "auto-detect").add("text", text).add("to", to).add("token", s.token).add("key", s.key).build()
            val reply = send(Request.Builder().url(HOST + path).header("Referer", "$HOST/translator").post(form))
            reply?.let { parseReply(it) }?.let { t -> parseLanguage(reply)?.let(onLanguage); return t }
            session = null
        }
        return null
    }

    private fun openSession(): Session? = send(Request.Builder().url("$HOST/translator"))?.let { parsePage(it, clock()) }

    private fun send(request: Request.Builder): String? =
        http.newCall(request.header("User-Agent", CalibrationStore.latest.userAgent).build()).execute()
            .use { if (it.isSuccessful) it.body?.string() else null }

    companion object {
        /** Bing answers 400 to a text much longer than this. */
        const val MAX_CHARS = 1000
        private const val HOST = "https://www.bing.com"
        const val DEFAULT_PATH = "/ttranslatev3?isVertical=1&IG={IG}&IID={IID}"
        private const val SESSION_MS = 25 * 60_000L
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        private val IG = Regex("""IG:"([A-F0-9]+)"""")
        private val IID = Regex("""data-iid="([^"]+)"""")
        private val TOKEN = Regex("""params_AbusePreventionHelper\s*=\s*\[(\d+),\s*"([^"]+)"""")

        /** Whether a pushed path is one this class can fill, on Bing's own host. */
        fun usablePath(path: String): Boolean = path.startsWith("/") && !path.startsWith("//") && "{IG}" in path && "{IID}" in path

        /** Bing's name of a language where it differs from the app's code. */
        internal fun code(language: String): String = when (val l = language.lowercase()) {
            "iw" -> "he"
            "zh" -> "zh-Hans"
            "no" -> "nb"
            "sr" -> "sr-Cyrl"
            "in" -> "id"
            else -> l
        }

        /** The three values the translator's page holds for its own script: the page's id, the box's id, and the key and token. */
        internal fun parsePage(html: String, now: Long): Session? {
            val ig = IG.find(html)?.groupValues?.get(1) ?: return null
            val iid = IID.find(html)?.groupValues?.get(1) ?: return null
            val token = TOKEN.find(html) ?: return null
            return Session(ig, iid, token.groupValues[1], token.groupValues[2], now)
        }

        /** The text of `[{"translations":[{"text":".."}],..}]`; null for anything else (an error object, a check page). */
        internal fun parseReply(reply: String): String? = runCatching {
            val first = (json.parseToJsonElement(reply) as? JsonArray)?.firstOrNull() as? JsonObject
            val text = ((first?.get("translations") as? JsonArray)?.firstOrNull() as? JsonObject)?.get("text")
            text?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()

        /** The language the text was in, `"detectedLanguage":{"language":"fr"}` beside the translations. */
        internal fun parseLanguage(reply: String): String? = runCatching {
            val first = (json.parseToJsonElement(reply) as? JsonArray)?.firstOrNull() as? JsonObject
            (first?.get("detectedLanguage") as? JsonObject)?.get("language")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        }.getOrNull()

        private val WORD = Regex("""[A-Za-z']+""")
        private val ENGLISH_WORDS = setOf(
            "the", "and", "is", "was", "were", "are", "a", "an", "to", "of", "it", "in", "for", "with", "very", "good", "great", "i", "we", "you",
            "this", "that", "my", "our", "but", "not", "had", "have", "has", "be", "so", "on", "at", "they", "their", "food", "place", "service",
            "staff", "nice", "best", "love", "loved", "friendly", "would", "will", "just", "here", "there", "as", "from", "all", "can", "if", "me",
        )

        /** The [ENGLISH_WORDS] that French, Spanish, Italian, Portuguese, German or Dutch also write: they prove nothing
         *  about the language ("On a adore ce service" is three of them out of five words). */
        private val SHARED_WORDS = setOf(
            "a", "an", "on", "in", "as", "me", "so", "i", "all", "at", "of", "we", "was", "had", "is", "will", "best", "but",
            "service", "place", "for", "be", "to", "it", "can", "if", "just", "has",
        )

        /** A cheap check that spares a request: no non-ASCII letter (code-point aware, so supplementary-plane scripts
         *  count), at least half the words are common English words, and at least one of them is a word other European
         *  languages do not share. Wrong in the safe direction: a doubtful text is sent, and comes back
         *  unchanged. Short foreign notes ("Muy bueno", "On a adore ce service") are sent; a lone English word
         *  ("Nice!") does not. */
        fun looksEnglish(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                // A combining accent counts too: decomposed text ("The" + U+0301) would otherwise read as plain ASCII words.
                if (cp > 0x7F && (Character.isLetter(cp) || Character.getType(cp) == Character.NON_SPACING_MARK.toInt())) return false
                i += Character.charCount(cp)
            }
            val words = WORD.findAll(text).map { it.value.lowercase() }.toList()
            if (words.isEmpty()) return true
            if (words.count { it in ENGLISH_WORDS } * 100 < words.size * 50) return false
            return words.any { it in ENGLISH_WORDS && it !in SHARED_WORDS }
        }
    }
}
