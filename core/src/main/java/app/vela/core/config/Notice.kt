package app.vela.core.config

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A user-facing notice pushed through the signed calibration channel, so users can be told
 * "search is down, a fix is on the way" without a release. Dismissal is kept per [id] on the
 * device. [title], [body] and [url] are English; [text] holds the other languages, keyed by
 * language ("de", "pt-br", "zh-tw"), and [inLanguage] picks one.
 */
data class Notice(
    val id: String,
    val level: String = LEVEL_INFO, // info | warn | error | urgent: the card's tone (urgent is a dialog)
    val title: String,
    val body: String,
    val url: String? = null, // an optional "Learn more" link
    val text: Map<String, Text> = emptyMap(),
) {
    /** The notice in one language. A null [url] keeps the English one. */
    data class Text(val title: String, val body: String, val url: String? = null)

    /**
     * This notice in the language [tag] (`NavStringsRegistry.tagOf`: "de", "pt-br", "zh-tw"): the
     * entry for the whole tag, else for its language ("pt" for "pt-br"), else any entry in that
     * language ("pt-br" for "pt"), else English. Keys match without case, with `_` read as `-`,
     * and Hebrew and Indonesian under either code ("he" or "iw", "id" or "in").
     */
    fun inLanguage(tag: String): Notice {
        if (text.isEmpty()) return this
        val keyed = text.entries.associate { norm(it.key) to it.value }
        val t = norm(tag)
        val lang = t.substringBefore('-')
        val hit = keyed[t] ?: keyed[lang] ?: ALIASES[lang]?.let { keyed[it] }
            ?: keyed.entries.firstOrNull { it.key.substringBefore('-') == lang }?.value
            ?: return this
        return copy(title = hit.title, body = hit.body, url = hit.url ?: url)
    }

    companion object {
        const val LEVEL_INFO = "info"
        /** A modal dialog instead of a map card, for an announcement that must be seen. */
        const val LEVEL_URGENT = "urgent"
        const val LEVEL_WARN = "warn"
        const val LEVEL_ERROR = "error"

        private val ALIASES = mapOf("he" to "iw", "iw" to "he", "id" to "in", "in" to "id")

        private fun norm(key: String) = key.trim().lowercase().replace('_', '-')

        /**
         * One entry of calibration's `notices` list, or null without an `id` and a `title`. `text`
         * is an object of languages, each with a `title` and optionally a `body` and a `url`; an
         * entry without a title is skipped.
         */
        /** [fromJson] on a JSON text, null when it is not an object. */
        fun parse(json: String): Notice? =
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) as? JsonObject }.getOrNull()?.let { fromJson(it) }

        fun fromJson(n: JsonObject): Notice? {
            fun s(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            val id = s(n, "id") ?: return null
            val title = s(n, "title") ?: return null
            val text = (n["text"] as? JsonObject)?.mapNotNull { (lang, v) ->
                val o = v as? JsonObject ?: return@mapNotNull null
                val t = s(o, "title") ?: return@mapNotNull null
                lang to Text(t, s(o, "body").orEmpty(), s(o, "url"))
            }?.toMap().orEmpty()
            return Notice(id, s(n, "level") ?: LEVEL_INFO, title, s(n, "body").orEmpty(), s(n, "url"), text)
        }
    }
}
