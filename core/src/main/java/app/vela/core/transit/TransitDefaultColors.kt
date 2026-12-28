package app.vela.core.transit

/**
 * The colors a network's vehicles get when its feed sends none (pure JVM, tested by TransitDefaultColorsTest). Transitous serves Greater London's buses and Tube
 * from the national BODS feed (`gb-dft-bods`, every operator in Great Britain), and that feed carries no route color, so a vehicle fell to its mode's default
 * (bus blue, metro teal). A network is told apart by the NaPTAN code of the leg's first stop, never by a route name alone: the Tube's stops start `9400ZZLU`
 * (DLR `9400ZZDL`) and a London bus stop starts `490` (ATCO area 490, Transport for London).
 */
object TransitDefaultColors {
    /** The feed id inside a Transitous trip id ("20261204_14:08_gb-dft-bods_VJ..."). */
    const val BODS_FEED = "gb-dft-bods"
    /** TfL's bus red (the Tube map's own `DC241F`). */
    const val TFL_BUS = "#DC241F"
    private const val LONDON_BUS_STOP = "490"
    private const val TUBE_STOP = "9400ZZLU"
    private const val DLR_STOP = "9400ZZDL"

    /** TfL's published line colors, by lower-case line name. */
    internal val TFL_LINES: Map<String, String> = mapOf(
        "bakerloo" to "#B36305", "central" to "#E32017", "circle" to "#FFD300", "district" to "#00782A",
        "hammersmith & city" to "#F3A9BB", "jubilee" to "#A0A5A9", "metropolitan" to "#9B0056", "northern" to "#000000",
        "piccadilly" to "#003688", "victoria" to "#0098D4", "waterloo & city" to "#95CDBA", "dlr" to "#00A4A7",
    )

    /**
     * The default color of a Transitous leg that came with none: [mode] and [shortName] are its wire values, [tripId] and [fromStopId] tell the feed and the network
     * (the stop id is the feed's own, "gb-dft-bods_490000235V"). Null when no table entry applies: the caller keeps its mode default.
     */
    fun of(mode: String, shortName: String, tripId: String?, fromStopId: String?): String? {
        if (tripId == null || !tripId.contains("_${BODS_FEED}_")) return null
        val naptan = fromStopId?.substringAfter("${BODS_FEED}_", "").orEmpty()
        if (mode == "BUS" && naptan.startsWith(LONDON_BUS_STOP)) return TFL_BUS
        if (naptan.startsWith(TUBE_STOP) || naptan.startsWith(DLR_STOP)) return TFL_LINES[shortName.trim().lowercase()]
        return null
    }
}
