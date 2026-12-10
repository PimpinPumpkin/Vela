package app.vela.core.data.transit

import java.util.Locale

/**
 * Colors for transit lines whose feed publishes none (#1025). The UK feed Transitous serves for
 * London has no route colors for the Underground, the DLR, the trams or the cable car, so their
 * pills fell back to the theme color like a bus.
 *
 * The table is the remote settings' `transitLineColors` ([app.vela.core.config.Calibration]):
 * agency name, then line name, then `rrggbb` or `rrggbb/rrggbb` (fill, then text). The line name
 * `*` stands for every other line of that agency. A line is found by its agency's name first, so
 * a "Central" or "Circle" line in another city never takes London's color. A value with no text
 * color gets black or white, whichever has the higher contrast on the fill ([textOn]).
 *
 * The feed's own color always wins: the table is read only for a line with no fill.
 */
object LineColors {

    /** A line's fill and text color, `#rrggbb` each. */
    data class Colors(val fill: String, val text: String)

    /**
     * The colors to show for one line, as (fill, text), each `#rrggbb` or null. With a fill from
     * the feed, the feed's fill and text as they are. Without one, the table's colors for
     * [agency] and the first of [names] it lists, else that agency's `*` entry; with no entry
     * either, no fill and the feed's text.
     */
    fun pick(
        feedFill: String?,
        feedText: String?,
        agency: String?,
        names: List<String?>,
        table: Map<String, Map<String, String>> = current(),
    ): Pair<String?, String?> {
        val fill = hex(feedFill)
        if (fill != null) return fill to hex(feedText)
        val c = lookup(agency, names, table) ?: return null to hex(feedText)
        return c.fill to c.text
    }

    /** The table's colors for a line of [agency] named by one of [names], else the agency's `*`
     *  entry. Null when the agency is not in the table or has neither. */
    fun lookup(agency: String?, names: List<String?>, table: Map<String, Map<String, String>> = current()): Colors? {
        val a = agency?.let { agencyKey(it) }?.takeIf { it.isNotEmpty() } ?: return null
        val lines = index(table)[a] ?: return null
        for (n in names) {
            val k = n?.let { lineKey(it) }?.takeIf { it.isNotEmpty() && it != ANY } ?: continue
            lines[k]?.let { return it }
        }
        return lines[ANY]
    }

    /** A table value, `rrggbb` or `rrggbb/rrggbb` (a leading `#` on either is fine), as colors.
     *  Null for anything else, so the remote settings can skip a bad entry. */
    fun parse(value: String): Colors? {
        val parts = value.split('/')
        if (parts.size !in 1..2) return null
        val fill = rgb(parts[0]) ?: return null
        val text = if (parts.size == 2) (rgb(parts[1]) ?: return null) else textOn(fill)
        return Colors(fill, text)
    }

    /** Black or white for text on [fill] (`#rrggbb`): whichever has the higher contrast ratio
     *  (WCAG 2), black on a tie. */
    fun textOn(fill: String): String {
        val v = fill.removePrefix("#").toInt(16)
        fun lin(c: Int): Double {
            val s = c / 255.0
            return if (s <= 0.04045) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        val l = 0.2126 * lin(v shr 16 and 0xff) + 0.7152 * lin(v shr 8 and 0xff) + 0.0722 * lin(v and 0xff)
        val onBlack = (l + 0.05) / 0.05
        val onWhite = 1.05 / (l + 0.05)
        return if (onBlack >= onWhite) "#000000" else "#ffffff"
    }

    private const val ANY = "*"

    private fun current(): Map<String, Map<String, String>> =
        app.vela.core.config.CalibrationStore.latest.transitLineColors

    /** A feed color as `#rrggbb`-style text, or null when blank. */
    private fun hex(s: String?): String? = s?.trim()?.takeIf { it.isNotEmpty() }?.let { "#" + it.removePrefix("#") }

    private fun rgb(s: String): String? {
        val h = s.trim().removePrefix("#").lowercase(Locale.ROOT)
        return if (h.length == 6 && h.all { it in '0'..'9' || it in 'a'..'f' }) "#$h" else null
    }

    private fun agencyKey(s: String): String = s.trim().lowercase(Locale.ROOT).split(' ').filter { it.isNotEmpty() }.joinToString(" ")

    /** Case and spacing do not count, nor a trailing "line" ("Victoria line" is "Victoria"). */
    private fun lineKey(s: String): String {
        val words = s.trim().lowercase(Locale.ROOT).split(' ').filter { it.isNotEmpty() }
        return (if (words.size > 1 && words.last() == "line") words.dropLast(1) else words).joinToString(" ")
    }

    @Volatile private var indexed: Pair<Map<String, Map<String, String>>, Map<String, Map<String, Colors>>>? = null

    /** The table with its keys folded and its values parsed, built once per table. */
    private fun index(table: Map<String, Map<String, String>>): Map<String, Map<String, Colors>> {
        indexed?.let { (t, built) -> if (t === table) return built }
        val built = HashMap<String, Map<String, Colors>>()
        for ((agency, lines) in table) {
            val parsed = HashMap<String, Colors>()
            for ((name, value) in lines) {
                val c = parse(value) ?: continue
                val k = if (name.trim() == ANY) ANY else lineKey(name)
                if (k.isNotEmpty()) parsed[k] = c
            }
            val a = agencyKey(agency)
            if (a.isNotEmpty() && parsed.isNotEmpty()) built[a] = parsed
        }
        indexed = table to built
        return built
    }
}
