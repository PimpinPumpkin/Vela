package app.vela.ui.map

/**
 * Which places are named at which zoom, how large, and how far apart (SPEC 6.3, Names). Plain tables and the style
 * expressions built from them, so the unit test holds every number and the map code only applies the strings.
 *
 * The numbers were read off screenshots of Google Maps (Android, 1.75 px per dp), each name fitted with the
 * same two faces. Zooms are Vela's, which are Google's minus one.
 */
internal object MapTypography {
    /** City size in sp by zoom, per OpenMapTiles rank band: rank 1 to 3, 4, 5, 6 and over. A city is sized by its
     *  importance, not its class: a rank 12 suburb beside a capital draws like a town. */
    val CITY_SP: List<Pair<Float, FloatArray>> = listOf(
        4f to floatArrayOf(14f, 14f, 11f, 11f),
        7f to floatArrayOf(18f, 18f, 15f, 12f),
        10f to floatArrayOf(26f, 15.7f, 15.5f, 12f),
        12f to floatArrayOf(23.3f, 18.5f, 15.8f, 13.7f),
        14f to floatArrayOf(22f, 22f, 16f, 16f),
    )

    /** Towns, villages and hamlets in the wide view. */
    const val TOWN_SP = 12f
    /** From this zoom the place on the screen is written large, whatever its class. */
    const val LARGE_FROM_ZOOM = 11
    fun townSizeJson(): String = zoomCurveJson(listOf(10f to TOWN_SP, 11f to 14f) + CITY_SP.takeLast(2).map { (z, s) -> z to s.last() })

    /** Google Sans Medium for the larger cities, Roboto Regular for rank 6 and over until [LARGE_FROM_ZOOM]. */
    fun cityFontJson(): String = "[\"step\",[\"zoom\"],[\"step\",[\"coalesce\",[\"get\",\"rank\"],10],$MEDIUM,$SMALL_FROM_RANK,$REGULAR],$LARGE_FROM_ZOOM,$MEDIUM]"
    fun townFontJson(): String = "[\"step\",[\"zoom\"],$REGULAR,$LARGE_FROM_ZOOM,$MEDIUM]"
    private const val REGULAR = "[\"literal\",[\"${LabelPolicy.FONT_REGULAR}\"]]"
    private const val MEDIUM = "[\"literal\",[\"${LabelPolicy.FONT_MEDIUM}\"]]"

    /** National capitals (`capital` 2), sp by zoom: larger than any other city at city zoom. */
    val CAPITAL_SP: List<Pair<Float, Float>> = listOf(4f to 14.5f, 7f to 18f, 10f to 27f, 13f to 26f)

    /** The lowest rank of each band after the first (OpenMapTiles `rank`, smaller = more important). */
    val RANK_STEPS = intArrayOf(4, 5, 6)
    /** A city from this rank on wears the town look (size, face, ink) in the wide view. */
    const val SMALL_FROM_RANK = 6

    /** Suburb, quarter and neighborhood names: spaced Google Sans Medium capitals that grow with the zoom. */
    const val NEIGHBORHOOD_SP = 11f
    val NEIGHBORHOOD_CURVE: List<Pair<Float, Float>> = listOf(10f to 8.9f, 11f to 9.1f, 12f to NEIGHBORHOOD_SP, 14f to 12.7f)
    fun neighborhoodSizeJson(): String = zoomCurveJson(NEIGHBORHOOD_CURVE)
    /** MapLibre sets letters without kerning, which adds about 0.03. */
    const val NEIGHBORHOOD_TRACKING_EM = 0.05f

    /** State and province names: Medium spaced capitals from zoom 3 to 9. */
    val REGION_SP: List<Pair<Float, Float>> = listOf(4f to 11f, 7f to 12f, 9f to 12f)
    const val REGION_TRACKING_EM = 0.09f
    /** `label_state` draws in the style's own zoom range. */
    const val REGION_MIN_ZOOM = 5f
    const val REGION_MAX_ZOOM = 8f

    /** Below zoom 5 a second layer draws the regions that are large enough to read there: rank 1 and 2 (US, Canada, India,
     *  China, Brazil), and every state inside the Mexico, Australia and Argentina boxes, whose states are rank 3 to 5. No
     *  tile field names the country, so the boxes stand in for it. */
    const val EARLY_REGION_MIN_ZOOM = 3f
    const val EARLY_REGION_MAX_RANK = 2
    /** (west, south, east, north) degrees. */
    val EARLY_REGION_BOXES: List<DoubleArray> = listOf(
        doubleArrayOf(-118.5, 14.0, -86.5, 32.8), // Mexico
        doubleArrayOf(112.0, -44.0, 154.5, -10.0), // Australia
        doubleArrayOf(-74.0, -55.5, -53.5, -21.5), // Argentina
    )

    /** The gate the early layer's filter evaluates, as a pure function for the test. */
    fun earlyRegion(rank: Int?, lat: Double, lng: Double): Boolean =
        (rank != null && rank <= EARLY_REGION_MAX_RANK) ||
            EARLY_REGION_BOXES.any { b -> lng >= b[0] && lat >= b[1] && lng <= b[2] && lat <= b[3] }
    const val REGION_INK_LIGHT = "#4E5256"
    const val REGION_INK_DARK = "#909EB2"

    const val AIRPORT_INK_LIGHT = "#1967D2"
    const val AIRPORT_INK_DARK = "#93B6FF"

    const val COUNTRY_INK_LIGHT = "#1A1D1D"
    const val COUNTRY_INK_DARK = "#D6D9DD"

    /** The second line in the local script under the English name, at this share of the size. */
    const val LOCAL_LINE_SCALE = 0.9f

    /** Which cities draw, by TILE zoom (a filter is evaluated per tile at its integer zoom): the highest OpenMapTiles
     *  `rank` of a city that is no capital, as (from tile zoom, max rank). Every rank draws from tile zoom 6; collision and
     *  [CITY_PAD_DP] thin them from there. */
    val CITY_MAX_RANK: List<Pair<Int, Int>> = listOf(0 to 2, 3 to 4, 5 to 5, 6 to 99)

    /** The same for national capitals (`capital` 2). */
    val CAPITAL_MAX_RANK: List<Pair<Int, Int>> = listOf(0 to 3, 5 to 5, 6 to 99)

    fun maxRank(table: List<Pair<Int, Int>>, tileZoom: Int): Int = table.last { it.first <= tileZoom }.second

    /** Country names, sp by zoom, one curve for every rank: the Netherlands and Andorra are written like France and Spain,
     *  where the style has three sizes. */
    val COUNTRY_SP: List<Pair<Float, Float>> = listOf(2f to 12f, 4f to 16f, 7f to 22f)
    fun countrySizeJson(): String = zoomCurveJson(COUNTRY_SP)

    /** From this zoom a country name has its own layer UNDER the city and town names (`vela-country-late`), small and
     *  Regular with the local script under it: as a large bold name above them it took the room of the cities inside a
     *  small country. The style's three country layers end here. */
    const val COUNTRY_LATE_FROM_ZOOM = 5.5f
    val COUNTRY_LATE_SP: List<Pair<Float, Float>> = listOf(5.5f to 13f, 7f to 11f)
    fun countryLateSizeJson(): String = zoomCurveJson(COUNTRY_LATE_SP)

    /** City collision in the wide view: a sort key in four bands places the capitals' layer first, then ranks 1 and 2, 3, 4
     *  and 5, 6 and over, and a wider padding keeps lower ranks off the room a more important name has. */
    fun citySortKeyJson(): String = "[\"step\",[\"coalesce\",[\"get\",\"rank\"],10],0,3,1,4,2,6,3]"
    const val CITY_PAD_DP = 8f
    /** `text-padding` while the ranks are thinned (below zoom 7); the style's own 2 from there. */
    fun cityPaddingJson(padDp: Float): String = "[\"step\",[\"zoom\"],${num(padDp)},7,2]"

    private fun rankFilterJson(capital: Boolean, maxRank: Int): String {
        val cap = if (capital) "[\"==\",[\"get\",\"capital\"],2]" else "[\"!=\",[\"get\",\"capital\"],2]"
        val rank = if (maxRank >= 99) "" else ",[\"<=\",[\"coalesce\",[\"get\",\"rank\"],10],$maxRank]"
        return "[\"all\",[\"==\",[\"get\",\"class\"],\"city\"],$cap$rank]"
    }

    /** The `label_city` / `label_city_capital` filter: a top-level step on the zoom (the only place MapLibre allows it
     *  in a filter), one rank cut per tile zoom. Set once at style load. */
    fun cityFilterJson(capital: Boolean, table: List<Pair<Int, Int>>? = null): String {
        val t = table ?: if (capital) CAPITAL_MAX_RANK else CITY_MAX_RANK
        val sb = StringBuilder("[\"step\",[\"zoom\"],").append(rankFilterJson(capital, t[0].second))
        t.drop(1).forEach { (z, r) -> sb.append(',').append(z).append(',').append(rankFilterJson(capital, r)) }
        return sb.append(']').toString()
    }

    /** A city's dot before its name: a dark ring with a light center, a national capital's a double ring. Diameters in dp. */
    const val RING_CITY_DP = 5.95f
    const val RING_CAPITAL_DP_Z4 = 7.1f
    const val RING_CAPITAL_DP_Z7 = 8.25f
    /** The ring is drawn below this zoom. */
    const val RING_MAX_ZOOM = 9
    /** From the ring's edge to the name's text box (the glyph's own side bearing adds ~1 px). */
    const val RING_TEXT_GAP_DP = 4.0f
    /** The ring sits this far above the text box center . */
    const val RING_DY_DP = 0.8f
    const val RING_CITY_IMG = "vela-city-ring"
    const val RING_CAPITAL_IMG = "vela-city-ring-capital"

    private fun lerp(stops: List<Pair<Float, Float>>, z: Float): Float {
        if (z <= stops.first().first) return stops.first().second
        for (i in 1 until stops.size) if (z <= stops[i].first) {
            val (z0, v0) = stops[i - 1]; val (z1, v1) = stops[i]
            return v0 + (v1 - v0) * (z - z0) / (z1 - z0)
        }
        return stops.last().second
    }

    fun citySizeAt(zoom: Float, band: Int): Float = lerp(CITY_SP.map { it.first to it.second[band] }, zoom)
    fun capitalSizeAt(zoom: Float): Float = lerp(CAPITAL_SP, zoom)
    fun capitalRingDpAt(zoom: Float): Float = lerp(listOf(4f to RING_CAPITAL_DP_Z4, 7f to RING_CAPITAL_DP_Z7), zoom)

    private fun offsetLit(radiusDp: Float, sizeSp: Float): String {
        val x = (radiusDp + RING_TEXT_GAP_DP) / sizeSp
        val y = RING_DY_DP / sizeSp
        return "[\"literal\",[${em(x)},${em(y)}]]"
    }

    private fun em(v: Float): String = (Math.round(v * 1000f) / 1000f).toString()

    /** `text-offset` while the ring draws: the name sits right of the ring (anchor left), the offset in ems of the
     *  size the label has at that tile zoom (per rank band for cities). Below [RING_MAX_ZOOM] only; the style's own
     *  offset returns from there. */
    fun ringOffsetJson(capital: Boolean, ownOffset: List<Float>): String {
        val sb = StringBuilder("[\"step\",[\"zoom\"],")
        for (tz in 3..RING_MAX_ZOOM - 1) {
            val z = tz + 0.5f
            if (tz > 3) sb.append(',').append(tz).append(',')
            if (capital) sb.append(offsetLit(capitalRingDpAt(z) / 2f, capitalSizeAt(z)))
            else {
                sb.append("[\"step\",[\"coalesce\",[\"get\",\"rank\"],10],").append(offsetLit(RING_CITY_DP / 2f, citySizeAt(z, 0)))
                RANK_STEPS.forEachIndexed { i, r -> sb.append(',').append(r).append(',').append(offsetLit(RING_CITY_DP / 2f, citySizeAt(z, i + 1))) }
                sb.append(']')
            }
        }
        return sb.append(',').append(RING_MAX_ZOOM).append(",[\"literal\",[").append(num(ownOffset[0])).append(',').append(num(ownOffset[1])).append("]]]").toString()
    }

    /** [ringOffsetJson] for a town name, one size at every ring zoom. */
    fun townRingOffsetJson(ownOffset: List<Float>): String = "[\"step\",[\"zoom\"],${offsetLit(RING_CITY_DP / 2f, TOWN_SP)}," +
        "$RING_MAX_ZOOM,[\"literal\",[${num(ownOffset[0])},${num(ownOffset[1])}]]]"

    /** `["step",["zoom"], img, 9, ""]` and the capital's size curve. */
    fun ringImageJson(img: String): String = "[\"step\",[\"zoom\"],\"$img\",$RING_MAX_ZOOM,\"\"]"
    fun ringAnchorJson(): String = "[\"step\",[\"zoom\"],\"left\",$RING_MAX_ZOOM,\"bottom\"]"
    fun capitalRingSizeJson(): String = "[\"interpolate\",[\"linear\"],[\"zoom\"],4,${em(RING_CAPITAL_DP_Z4 / RING_CAPITAL_DP_Z7)},7,1]"

    private fun num(f: Float): String = if (f == f.toInt().toFloat()) f.toInt().toString() else f.toString()

    /** `["step", rank, s0, 5, s1, 9, s2, 12, s3]` with a missing rank read as 10. */
    fun rankStepJson(sizes: FloatArray): String {
        val sb = StringBuilder("[\"step\",[\"coalesce\",[\"get\",\"rank\"],10],").append(num(sizes[0]))
        RANK_STEPS.forEachIndexed { i, r -> sb.append(',').append(r).append(',').append(num(sizes[i + 1])) }
        return sb.append(']').toString()
    }

    /** City text size: linear in zoom, a rank step at every zoom stop. */
    fun citySizeJson(): String = "[\"interpolate\",[\"linear\"],[\"zoom\"]," +
        CITY_SP.joinToString(",") { (z, s) -> num(z) + "," + rankStepJson(s) } + "]"

    fun capitalSizeJson(): String = zoomCurveJson(CAPITAL_SP)

    /** City and capital letter spacing in ems by zoom: MapLibre sets letters without kerning, which leaves a city name 2
     *  to 4 percent wide, and this takes it back. */
    val CITY_TRACKING_EM: List<Pair<Float, Float>> = listOf(4f to -0.02f, 7f to -0.025f, 10f to -0.02f)
    val CAPITAL_TRACKING_EM: List<Pair<Float, Float>> = listOf(4f to -0.02f, 7f to -0.02f, 10f to -0.02f)

    fun regionSizeJson(): String = zoomCurveJson(REGION_SP)

    fun zoomCurveJson(stops: List<Pair<Float, Float>>): String = "[\"interpolate\",[\"linear\"],[\"zoom\"]," +
        stops.joinToString(",") { (z, s) -> num(z) + "," + num(s) } + "]"

    /** Region names drop the generic word ("Gunma Prefecture" reads GUNMA). */
    val REGION_SUFFIXES = listOf(" Prefecture", " Province")

    /** Neighborhood words in their short form ("19th Arrondissement" reads 19TH ARR.). */
    val NEIGHBORHOOD_SHORT = listOf("Arrondissement" to "Arr.")

    private fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /** [baseJson] with the first listed word that occurs replaced, as ONE flat `case` over one `let` (never a let per
     *  word: MapLibre re-evaluates every nested var, see shortRoadNameField). */
    fun replaceFirstJson(baseJson: String, pairs: List<Pair<String, String>>): String {
        val b = "[\"var\",\"b\"]"
        val sb = StringBuilder("[\"let\",\"b\",").append(baseJson).append(",[\"case\",")
        pairs.forEach { (word, abbr) ->
            val i = "[\"index-of\",${q(word)},$b]"
            sb.append("[\">=\",$i,0],")
            sb.append("[\"concat\",[\"slice\",$b,0,$i],${q(abbr)},[\"slice\",$b,[\"+\",$i,${word.length}]]],")
        }
        return sb.append(b).append("]]").toString()
    }

    /** English name over the local script, where the tiles carry a non-Latin `name:nonlatin` that differs from the English
     *  line; else the English line alone. */
    fun withLocalLineJson(baseJson: String): String {
        val local = "[\"get\",\"name:nonlatin\"]"
        return "[\"let\",\"p\",$baseJson,[\"case\",[\"all\",[\"has\",\"name:nonlatin\"],[\"!=\",$local,[\"var\",\"p\"]]]," +
            "[\"format\",[\"var\",\"p\"],{},\"\\n\",{},$local,{\"font-scale\":${num(LOCAL_LINE_SCALE)}}],[\"format\",[\"var\",\"p\"],{}]]]" // both branches formatted: a case needs one type
    }
}
