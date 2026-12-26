package app.vela.core.phototext

import java.util.concurrent.ConcurrentHashMap

/**
 * Menu words the translators get wrong, by what the menu prints. The table is `menu-glossary.tsv`, built by `tools/menu-glossary/build.py`
 * from Open Food Facts (ODbL), JMdict and CC-CEDICT (CC BY-SA 4.0) and a hand-made list: `lang <tab> printed <tab> English` replaces the translation of a line that is exactly that name;
 * a fourth column, a pattern, marks a mend: where the line holds the printed word, what the pattern finds in the translation is really the English.
 */
object MenuGlossary {
    private class Mend(val printed: String, val wrong: Regex, val right: String)
    private class Table(val names: Map<String, String>, val mends: List<Mend>)

    private val rows: List<List<String>> by lazy {
        runCatching {
            MenuGlossary::class.java.getResourceAsStream("/app/vela/core/data/menu-glossary.tsv")!!.bufferedReader(Charsets.UTF_8).useLines { l ->
                l.filter { it.isNotEmpty() && it[0] != '#' }.map { it.split('\t') }.filter { it.size >= 3 }.toList()
            }
        }.getOrDefault(emptyList())
    }
    private val tables = ConcurrentHashMap<String, Table>()

    private fun table(lang: String): Table = tables.getOrPut(lang) {
        val mine = rows.filter { it[0] == lang }
        Table(
            mine.filter { it.size == 3 }.associate { key(it[1]) to it[2] },
            mine.filter { it.size > 3 }.map { Mend(key(it[1]), Regex("(?i)(?<!\\p{L})(?:${it[3]})(?!\\p{L})"), it[2]) },
        )
    }

    private val NOT_FOOD = ("menu cold hot dry large small half raw plain special regular grilled fried roasted boiled steamed mixed assorted extra starters appetizers courses meals choice included charge fee day portion glass bottle jug board plate " +
        "horse serving style white black red green yellow blue order set single double water fruit seeds seed leaves leaf root roots parts part other others with and service domestic imported yellow sweet sour bitter salted cured").split(' ').toSet()

    /** The last words of the English names of one or two words: what foods and drinks are called. */
    val heads: Set<String> by lazy {
        rows.filter { it.size == 3 }.mapNotNull { r -> r[2].lowercase().split(' ').takeIf { it.size <= 2 }?.last()?.takeIf { w -> w.length >= 3 && w.all { it.isLetter() } } }.toSet() - NOT_FOOD
    }

    /** Letters alone, lower case: spaces, dots, bullets and brackets of a printed line do not matter. */
    private fun key(s: String): String = buildString { for (c in s) if (c.isLetter() || Character.getType(c) == Character.NON_SPACING_MARK.toInt() || Character.getType(c) == Character.COMBINING_SPACING_MARK.toInt()) append(c.lowercaseChar()) }

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}]+")).filter { it.length >= 3 }.map { it.take(5) }.toSet()

    private val pairs = ConcurrentHashMap<String, Set<String>>()

    /** How much of [original] is made of letter pairs that menu words of its language have, 0 to 1; null for a language the table lacks. */
    fun known(original: String, lang: String): Float? {
        val code = lang.lowercase().substringBefore('-').substringBefore('_')
        val seen = pairs.getOrPut(code) { rows.filter { it[0] == code }.flatMap { r -> key(r[1]).windowed(2) }.toSet() }
        val mine = key(original).windowed(2)
        return if (seen.isEmpty() || mine.isEmpty()) null else mine.count { it in seen }.toFloat() / mine.size
    }

    /** The English of a line that is exactly a known name, for a line that came back without a translation. */
    fun name(original: String, lang: String): String? = key(original).takeIf { it.isNotEmpty() }?.let { table(lang.lowercase().substringBefore('-').substringBefore('_')).names[it] }

    /** [translated] mended for the printed [original] in the reader's language code [lang] ("zh-Hant", "ja"). */
    fun apply(original: String, translated: String, lang: String): String {
        val t = table(lang.lowercase().substringBefore('-').substringBefore('_'))
        val k = key(original)
        if (k.isEmpty()) return translated
        var out = translated
        for (m in t.mends) if (m.printed in k) out = m.wrong.replace(out, Regex.escapeReplacement(m.right))
        val right = t.names[k] ?: return out
        // The translator's own wording stays when it already says the dish, and more than dots and capitals apart from the table's.
        return if (key(out) != key(right) && words(out).any { it in words(right) }) out else right
    }
}
