package app.vela.core.data

import app.vela.core.data.PaintedRoads.CrossStyle

/**
 * Which paint a country puts on its roads where OpenStreetMap does not say, like [DrivingConvention] for the traffic side. A pure table,
 * seeded only from aerial pictures of 60 junctions in 20 countries and from well-known national practice for the United
 * States and Canada; a country that is not in it (or no country at all) gets no stop lines and zebra crossings. Tags always win over the table.
 */
object PaintConvention {
    /**
     * [stopAtSignals]: a stop line behind the crosswalk at a signalized junction. [stopAtStopSigns]: a stop line at a `highway=stop` sign.
     * [crossing]: the style of a painted crossing whose `crossing:markings` is absent and whose `crossing` value is a signal type.
     * [untaggedResidentialCenter]: a two-way residential or unclassified road without lane tags still gets a center line (measured
     * in the US; every other country needs a tag) and a tertiary road gets one without tags.
     */
    class Entry(
        val stopAtSignals: Boolean,
        val stopAtStopSigns: Boolean,
        val crossing: CrossStyle = CrossStyle.ZEBRA,
        val untaggedResidentialCenter: Boolean = false,
    )

    /** Stop lines at signals were really there at JP, AU, DE, PL and IE junctions and nowhere in the ES, SE, IT, TW, IN, KR, NZ, MX, ZA and FR samples; the US and Canada paint them. */
    private val SIGNAL_STOP = setOf("JP", "AU", "DE", "PL", "IE", "US", "CA")
    /** Stop signs carry a stop line under the Vienna convention and in North America; TW had no line at its stop signs in the sample. */
    private val STOP_SIGN_STOP = setOf("US", "CA", "JP", "AU", "NZ", "DE", "FR", "GB", "IE", "PL", "SE", "ES", "IT", "NL", "MX", "BR", "ZA", "IN", "KR", "SG", "AE")
    /** Crossings at signals in GB, AU and NZ are two lines (studs in London), in the Netherlands dashed blocks; every other country draws zebra bars. */
    private val LINES = setOf("GB", "AU", "NZ")
    private val DASHES = setOf("NL")
    private val STUDIED = SIGNAL_STOP + STOP_SIGN_STOP + LINES + DASHES

    private val NONE = Entry(stopAtSignals = false, stopAtStopSigns = false)
    /** Every country as before the world pass: stop lines at every signal and sign, zebra crossings, the measured center rule. */
    private val LEGACY = Entry(stopAtSignals = true, stopAtStopSigns = true, untaggedResidentialCenter = true)

    /** Dial for A/B scoring only (the paint export test turns it off for its "world0" variant): false restores the paint of before this pass. Always true in the app. */
    @Volatile var enabled = true

    /** The conventions of [country] (ISO 3166 alpha-2, any case); an unknown or null country is [NONE]: no stop lines, zebra, tags only. */
    fun of(country: String?): Entry {
        if (!enabled) return LEGACY
        val c = country?.uppercase() ?: return NONE
        if (c !in STUDIED) return NONE
        return Entry(
            stopAtSignals = c in SIGNAL_STOP,
            stopAtStopSigns = c in STOP_SIGN_STOP,
            crossing = when (c) { in LINES -> CrossStyle.LINES; in DASHES -> CrossStyle.DASHES; else -> CrossStyle.ZEBRA },
            untaggedResidentialCenter = c == "US" || c == "CA",
        )
    }

    private val PAINTED_CROSSING = setOf("marked", "zebra", "uncontrolled", "traffic_signals", "pelican", "toucan", "pedestrian_signals", "yes")
    private val UNPAINTED_CROSSING = setOf("no", "unmarked", "informal")

    /** True when a crossing's tags say it is painted: `crossing:markings` other than "no"/"unmarked",
     *  a marked `crossing` value, or an untagged mapped crossing way (`footway=crossing`, `cycleway=crossing`, `highway=crossing`). */
    fun crossingPainted(t: Map<String, String>): Boolean {
        val markings = t["crossing:markings"]?.lowercase()?.trim()
        if (markings != null) return markings != "no" && markings != "unmarked"
        val c = t["crossing"]?.lowercase()?.trim()
        if (c != null) return c !in UNPAINTED_CROSSING && c in PAINTED_CROSSING
        return t["footway"] == "crossing" || t["cycleway"] == "crossing" || t["highway"] == "crossing"
    }

    /**
     * The style a painted crossing is drawn in. `crossing:markings` decides when it names a style (zebra and ladder are zebra bars, yes says only that it is painted, lines
     * and dots are two lines, dashes are dashed blocks, "surface" says nothing about paint); otherwise `crossing=zebra`, `marked` and
     * `uncontrolled` are zebra bars anywhere and a signal type takes the [country]'s default. A cycle crossing (`bicycle=yes`) in the
     * Netherlands is dashed.
     */
    fun crossingStyle(t: Map<String, String>, country: String?): CrossStyle {
        if (!enabled) return CrossStyle.ZEBRA
        val m = t["crossing:markings"]?.lowercase()?.split(';')?.first()?.trim()
        when {
            m == null -> {}
            m == "zebra" || m == "ladder" || m.startsWith("ladder") || m == "bar" -> return CrossStyle.ZEBRA
            m == "lines" || m == "dots" || m == "line" || m == "lines;surface" -> return CrossStyle.LINES
            m == "dashes" || m == "dash" || m == "dashes;surface" -> return CrossStyle.DASHES
            else -> {} // yes (painted, style unsaid), surface, other: the country default below
        }
        val c = t["crossing"]
        if ((m == null || m == "yes") && (c == "zebra" || c == "marked" || c == "uncontrolled")) return CrossStyle.ZEBRA
        val d = of(country).crossing
        return if (d == CrossStyle.ZEBRA) CrossStyle.ZEBRA else if (country?.uppercase() == "NL" && t["bicycle"] == "yes") CrossStyle.DASHES else d
    }
}
