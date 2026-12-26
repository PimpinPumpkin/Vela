package app.vela.ui.place

import app.vela.core.guide.GaultMillau
import app.vela.core.guide.GaultMillauAward
import app.vela.core.guide.LaListe
import app.vela.core.guide.LaListeAward

/**
 * The pure half of the restaurant guide award card (SPEC, Restaurant guide awards): which lines the card holds, where the guide year goes and the
 * card's colors per theme. The drawing is `GuideAwardUi.kt`; nothing here touches Compose or Android, so the year rule and the contrast
 * of every text color are pinned by `GuideAwardCardTest`.
 */
internal object GuideAwardCard {
    enum class Guide { GAULT_MILLAU, LA_LISTE }

    /** What the guide gave the restaurant beside its score. */
    sealed interface Honor {
        data class Toques(val count: Int) : Honor
        data object GoldToques : Honor
        data class Crowns(val count: Int) : Honor
        data object CrownsPlus : Honor
    }

    /** One tap target of the card: the guide, its score text ("15.5" or "97.0"), the honor (null for none), the year to print on
     *  the line itself (null when the footer carries it or none is known) and the page the tap opens (null with Hide external links). */
    data class Line(val guide: Guide, val score: String, val honor: Honor?, val year: Int?, val url: String?)

    /** The lines in card order (Gault&Millau, then La Liste) and the footer year; [footerYear] is null when no footer is drawn. */
    data class Plan(val lines: List<Line>, val footerYear: Int?) {
        /** "2027 guides" for two lines, "2027 guide" for one. */
        val footerPlural: Boolean get() = lines.size > 1
    }

    /** The card for the guides that matched; null when none did (no card at all). [linksOn] false drops every link. */
    fun plan(gm: GaultMillauAward?, ll: LaListeAward?, linksOn: Boolean = true): Plan? {
        val raw = buildList {
            if (gm != null) {
                val honor = when {
                    gm.toques >= 6 -> Honor.GoldToques
                    gm.toques > 0 -> Honor.Toques(gm.toques)
                    else -> null
                }
                add(Line(Guide.GAULT_MILLAU, GaultMillau.markText(gm.mark), honor, gm.year, gm.url?.takeIf { linksOn }))
            }
            if (ll != null) {
                val crowns = LaListe.crowns(ll.crown)
                val honor = when {
                    crowns == null -> null
                    crowns.second -> Honor.CrownsPlus
                    else -> Honor.Crowns(crowns.first)
                }
                add(Line(Guide.LA_LISTE, LaListe.scoreText(ll.score), honor, ll.year, ll.url?.takeIf { linksOn }))
            }
        }
        if (raw.isEmpty()) return null
        return placeYears(raw)
    }

    /**
     * The year rule: when every line has a year and they are all the same, one footer carries it and no line prints
     * a year; when the years differ (or only some lines have one), each line prints its own and there is no footer; with no year known
     * there is no year text.
     */
    internal fun placeYears(lines: List<Line>): Plan {
        val years = lines.map { it.year }
        val shared = years.firstOrNull()?.takeIf { y -> years.all { it == y } }
        return if (shared != null) Plan(lines.map { it.copy(year = null) }, shared) else Plan(lines, null)
    }

    /** One line of the card from its resolved pieces: "Gault&Millau 15.5/20 · 3 toques · 2026 guide". */
    fun lineText(title: String, honor: String?, year: String?): String = listOfNotNull(title, honor, year).joinToString(" · ")

    /** Card colors as ARGB ints. Dark serves the dark and the AMOLED theme (the fill is its own, so the black page behind changes nothing). */
    data class Palette(val fill: Int, val border: Int, val text: Int, val footer: Int, val icon: Int)

    val light = Palette(
        fill = 0xFFFBF3DF.toInt(), border = 0xFFE3C77A.toInt(), text = 0xFF6B4E12.toInt(), footer = 0xFF7A5C1A.toInt(), icon = 0xFFB07F0A.toInt(),
    )
    val dark = Palette(
        fill = 0xFF2B2310.toInt(), border = 0xFF6E5A26.toInt(), text = 0xFFF0DDA8.toInt(), footer = 0xFFCDB57A.toInt(), icon = 0xFFE0B23A.toInt(),
    )

    fun palette(dark: Boolean): Palette = if (dark) this.dark else light
}
