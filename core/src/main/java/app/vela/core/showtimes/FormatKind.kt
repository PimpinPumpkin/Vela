package app.vela.core.showtimes

/**
 * Premium-format badge kind normalized from the panel's exact format labels.
 *
 * Labels seen in the panel: Standard, IMAX, IMAX 3D, 3D, Dolby Cinema,
 * ScreenX, AMC Prime, 3D 4DX, 4DX, DBOX UltraAVX, UltraAVX, VIP, Atmos, IMAX-L, MX4D. Also read:
 * IMAX with Laser, Dolby Atmos, RealD 3D, Prime, and language tags ("English subtitles", "Dubbed"). Unknown labels are kept verbatim as [OTHER] (never dropped).
 */
enum class FormatKind {
    IMAX,
    DOLBY,
    FOUR_DX,
    SCREENX,
    LARGE_FORMAT,
    THREE_D,
    VIP,
    DBOX,
    OTHER,
    STANDARD,
}

/** A normalized label: the badge [kind] plus extra [tags] ("3D", "Laser", "Subtitles", ...). */
data class FormatNorm(val kind: FormatKind, val tags: List<String> = emptyList())

/** Normalizer from the panel's exact label strings to badge kinds. Pure; fully unit-tested. */
object FormatKinds {
    /**
     * Ordering rank for a film's formats: premium kinds first, Standard last, unknown labels
     * ([OTHER]) just before Standard so a new label still shows above the plain shows.
     */
    fun rank(kind: FormatKind): Int = when (kind) {
        FormatKind.IMAX -> 0
        FormatKind.DOLBY -> 1
        FormatKind.FOUR_DX -> 2
        FormatKind.SCREENX -> 3
        FormatKind.LARGE_FORMAT -> 4
        FormatKind.THREE_D -> 5
        FormatKind.VIP -> 6
        FormatKind.DBOX -> 7
        FormatKind.OTHER -> 8
        FormatKind.STANDARD -> 9
    }

    fun normalize(label: String): FormatNorm {
        val l = label.trim().lowercase()
        val tags = ArrayList<String>(2)
        if ("dub" in l) tags.add("Dubbed")
        if ("subtit" in l) tags.add("Subtitles")
        if ("english" in l && "Subtitles" !in tags) tags.add("English")
        if ("imax" in l) {
            if ("3d" in l) tags.add("3D")
            if ("laser" in l || l.endsWith("-l")) tags.add("Laser")
            return FormatNorm(FormatKind.IMAX, tags)
        }
        if ("dolby" in l || "atmos" in l) {
            if ("atmos" in l) tags.add("Atmos")
            return FormatNorm(FormatKind.DOLBY, tags)
        }
        if ("4dx" in l || "mx4d" in l) {
            if ("3d" in l) tags.add("3D")
            return FormatNorm(FormatKind.FOUR_DX, tags)
        }
        if ("screenx" in l) return FormatNorm(FormatKind.SCREENX, tags)
        if ("dbox" in l) {
            if ("ultraavx" in l) tags.add("UltraAVX")
            return FormatNorm(FormatKind.DBOX, tags)
        }
        if ("ultraavx" in l || "prime" in l) return FormatNorm(FormatKind.LARGE_FORMAT, tags)
        if ("vip" in l) return FormatNorm(FormatKind.VIP, tags)
        if ("3d" in l || "reald" in l) {
            if ("3D" !in tags) tags.add("3D")
            return FormatNorm(FormatKind.THREE_D, tags)
        }
        if (l.isEmpty() || "standard" in l) return FormatNorm(FormatKind.STANDARD, tags)
        return FormatNorm(FormatKind.OTHER, tags)
    }
}
