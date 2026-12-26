package app.vela.ui.map

import app.vela.core.model.Place
import java.util.Locale

/** What stands under a search result's name on the map, and where the name may stand (SPEC 5.6). */
internal object ResultPinLabel {
    /** A note longer than this is cut, so that it takes two lines under the name. */
    const val MAX_NOTE = 48
    /** The note's size against the name's: Google's 11 sp under 13 sp. */
    const val NOTE_SCALE = 0.85
    /** The name's size, dp, and the width in em at which the name and the note wrap. */
    const val NAME_SP = 13f
    const val WRAP_EM = 11f
    private const val QUOTES = "\"\u201C\u201E\u00AB\u300C"

    /** The note in up to three pieces, the middle one bolder: the words of a quote that answer the search. */
    data class Under(val before: String, val bold: String, val after: String)

    /** A hotel's rating and class, a review that answers the search, else that the place is closed (the first words of its
     *  status). An open place without such a review has its name alone. */
    fun note(p: Place): String? {
        val note = p.mapNote
        val quoted = note != null && note.first() in QUOTES
        if (p.mapIcon == "lodging" && !quoted) {
            // The map's fonts have no star, so the rating stands with its count alone.
            val rating = p.rating?.let { String.format(Locale.getDefault(), "%.1f", it) + (p.reviewCount?.let { n -> " ($n)" } ?: "") }
            return listOfNotNull(rating, note).joinToString("\n").ifEmpty { null }
        }
        if (quoted && p.mapIcon != "transit") return note // stations have reviews too, Google leaves them out
        return p.statusText?.takeIf { p.openNow == false }?.substringBefore('\u00B7')?.trim()?.ifEmpty { null }
    }

    /** [note] as the map writes it: without emoji, cut at a word (inside its quotation marks) past [MAX_NOTE]. [bold] is the
     *  start and end of the bolder words in [note]. */
    fun under(note: String?, bold: List<Int> = emptyList()): Under? {
        val raw = note?.takeIf { it.isNotBlank() } ?: return null
        val t = plain(raw)
        val shown = if (t.length <= MAX_NOTE) t else {
            val cut = t.lastIndexOf(' ', MAX_NOTE - 4).takeIf { it > 0 } ?: (MAX_NOTE - 4)
            t.substring(0, cut).trimEnd() + "..." + if (raw.first() in QUOTES) t.last().toString() else ""
        }
        if (bold.size != 2 || bold[1] > raw.length) return Under(shown, "", "")
        // Counted in the text without emoji; a cut takes the bold words that lie past it.
        val from = plain(raw.take(bold[0])).length
        val to = minOf(plain(raw.take(bold[1])).length, shown.length)
        if (from >= to || !shown.regionMatches(from, t, from, to - from)) return Under(shown, "", "")
        return Under(shown.take(from), shown.substring(from, to), shown.substring(to))
    }

    /** Emoji and dingbats go: the map's letters have none, and each would fetch a glyph file of its own. */
    private fun plain(s: String): String = s.filterNot { it.isSurrogate() || it.code in 0x2190..0x2BFF || it.code in 0xFE00..0xFE0F || it.code == 0x200D }

    /** Which picture a result wears, by its icon key: a pin, a rating bubble or the wider fuel price bubble. */
    fun bodyOf(iconKey: String): String = when {
        !iconKey.startsWith("vela-resb-") -> "pin"
        iconKey.startsWith("vela-resb-fuel-") -> "fuel"
        else -> "rating"
    }

    /**
     * Where the name may stand, in this order: right of the picture, left, below, above (`text-variable-anchor-offset`, em).
     * The pictures are bitmaps drawn at [iconSize] times their pixels (`PoiIcons.resultPin`, `ratingBubble`), the text is
     * in dp, so the em of an offset depends on the screen's [density].
     */
    fun slots(body: String, density: Float, iconSize: Float): Array<Any> {
        // Half the picture's width, the height of its middle and of its top over the anchor, in bitmap pixels.
        val (half, middle, top) = when (body) {
            "rating" -> Triple(64f, 54f, 85f)
            "fuel" -> Triple(82f, 54f, 85f)
            else -> Triple(28f, 39.5f, 67f)
        }
        val em = NAME_SP * density
        val side = (half * iconSize + 3f * density) / em
        val rise = -middle * iconSize / em
        return arrayOf(
            "left", arrayOf(side, rise), "right", arrayOf(-side, rise),
            "top", arrayOf(0f, 0.2f), "bottom", arrayOf(0f, -top * iconSize / em - 0.2f),
        )
    }
}
