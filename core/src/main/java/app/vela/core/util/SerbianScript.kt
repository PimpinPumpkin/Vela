package app.vela.core.util

/** Serbian Latin letters as the Cyrillic ones they stand for: the two alphabets of one language
 *  map letter for letter, so a street typed "Kneza Miloša" finds "Кнеза Милоша" in map data. */
object SerbianScript {
    private val PAIRS = mapOf("lj" to 'љ', "nj" to 'њ', "dž" to 'џ')
    private val LETTERS = "abvgdđežzijklmnoprstćufhcčš".zip("абвгдђежзијклмнопрстћуфхцчш").toMap()

    /** [text], lowercase, in Cyrillic; null when it holds a letter Serbian Latin does not have, or
     *  no letter at all. */
    fun cyrillic(text: String): String? {
        val s = text.lowercase()
        if (s.none { it.isLetter() }) return null
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val pair = if (i + 1 < s.length) PAIRS[s.substring(i, i + 2)] else null
            if (pair != null) { out.append(pair); i += 2; continue }
            val c = s[i++]
            out.append(LETTERS[c] ?: if (c.isLetter()) return null else c)
        }
        return out.toString()
    }
}
