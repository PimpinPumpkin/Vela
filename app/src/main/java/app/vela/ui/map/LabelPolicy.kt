package app.vela.ui.map

import org.json.JSONArray
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.expressions.Expression

/**
 * How every name on the Vela look is drawn: size, face, ink, halo and pitch (SPEC 6.3, Names). [apply] runs over
 * every text layer at the end of `applyMapTheme`, after the palettes, on the phone and on the car's map.
 * Other map looks keep their own lettering.
 *
 *  1. PITCH   names stand upright in a tilted view. MapLibre lays a name along a line flat on the ground by
 *             default and tilts it with the road, a stretched and blurred picture of the letters. Names along
 *             a line still turn with the road.
 *  2. SIZE    nothing is smaller than [MIN_TEXT_SP].
 *  3. HALO    [HALO_DP] all round, opaque, no blur. The style's halo is white at 0.7, so the road showed through.
 *  4. FACES   two: Roboto Regular for small towns, parks, water, places, house numbers and streets far out,
 *             Google Sans Medium for streets from [STREET_MEDIUM_FROM_ZOOM], larger cities, regions and
 *             neighborhoods. The app answers for both under the names "Noto Sans Regular" and
 *             "Noto Sans Medium" (`GlyphFallback`).
 *  5. INK     streets, places and water by theme and zoom. Contrast by night keeps its palette's inks and halos,
 *             Classic and AMOLED keep the land color as the halo.
 *
 * The sizes, inks and zoom steps were read off screenshots of Google Maps (Android, light and dark, zoom 5 to
 * 19, 1.75 px per dp), each name fitted with the same two faces. Vela's zoom is Google's minus one.
 * [violations] is the same rule set as a check, for the unit test.
 */
object LabelPolicy {
    const val MIN_TEXT_SP = 10f
    const val HALO_MIN = 1f
    const val HALO_MAX = 1.5f
    const val STREET_LIGHT = "#44566D"
    const val STREET_DARK = "#C4CCD7"
    /** The quieter names. A street without cars ([WALK_WAYS]) is gray Roboto from [WALK_FROM_ZOOM] in both themes. An alley ([LANES]) is gray
     *  on the light map below that zoom only. Gray at every zoom made a street with one piece tagged `service` change its ink on the way. */
    const val STREET_LESSER_LIGHT = "#70757A"
    const val WALK_LIGHT = "#505E6C"
    const val WALK_DARK = "#9AA0A6"
    const val WALK_FROM_ZOOM = 16
    /** Up close the light map turns its street names over: white letters in the slate that was the ink, an alley's a step lighter. */
    const val STREET_REVERSED_FROM_ZOOM = 17
    const val STREET_REVERSED_HALO = "#4D5F77"
    const val LANE_REVERSED_HALO = "#5D7086"
    const val FONT_REGULAR = "Noto Sans Regular" // Roboto Regular letters
    const val FONT_MEDIUM = "Noto Sans Medium" // Google Sans Medium letters
    /** Rivers, lakes and seas. */
    const val WATER_DARK = "#8AB4F8"
    const val WATER_LIGHT = "#0A8699"
    /** City and town names: the large ones, and the place the screen shows. */
    const val PLACE_INK_LIGHT = "#2F3034"
    const val PLACE_INK_DARK = "#F0F2F5"
    /** The small names of the wide view, a step quieter. */
    const val PLACE_INK_SMALL_LIGHT = "#424448"
    const val PLACE_INK_SMALL_DARK = "#DDE0E3"
    /** The halo of every name, whatever the ground under it. */
    const val HALO_INK_LIGHT = "#FFFFFF"
    const val HALO_INK_DARK = "#1B2026"
    val PLACE_NAME_LAYERS = setOf("label_city_capital", "label_city", "label_town", "label_village", "label_other", MapLayerOrder.TOWN_AHEAD)
    /** The ink of a place layer as style JSON: small names wear the quiet one until [MapTypography.LARGE_FROM_ZOOM]. */
    fun placeInkJson(id: String, dark: Boolean): String {
        val large = "\"${if (dark) PLACE_INK_DARK else PLACE_INK_LIGHT}\""
        val small = "\"${if (dark) PLACE_INK_SMALL_DARK else PLACE_INK_SMALL_LIGHT}\""
        val wide = when (id) {
            "label_city_capital" -> return "[\"to-color\",$large]"
            "label_city" -> "[\"step\",[\"coalesce\",[\"get\",\"rank\"],10],[\"to-color\",$large],${MapTypography.SMALL_FROM_RANK},[\"to-color\",$small]]"
            else -> "[\"to-color\",$small]"
        }
        return "[\"step\",[\"zoom\"],$wide,${MapTypography.LARGE_FROM_ZOOM},[\"to-color\",$large]]"
    }
    /** The style spaces water names 0.2 em, which reads as single letters. A creek's name along its line keeps
     *  `applyWaterLabels`' spacing and wide halo, which break the line under it. */
    const val WATER_LETTER_SPACING = 0f

    enum class Cls { STREET, WATER, PLACE, POI, OTHER }

    fun classOf(id: String, sourceLayer: String?): Cls = when {
        id.startsWith("highway-name") -> Cls.STREET
        sourceLayer == "waterway" || sourceLayer == "water_name" -> Cls.WATER
        sourceLayer == "place" -> Cls.PLACE
        sourceLayer == "poi" || sourceLayer == "aerodrome_label" -> Cls.POI
        else -> Cls.OTHER
    }

    /** 0 stays 0 (an icon bubble backs the text); anything else lands in [HALO_MIN]..[HALO_MAX]. */
    fun clampHalo(w: Float): Float = if (w <= 0f) 0f else w.coerceIn(HALO_MIN, HALO_MAX)

    /** Reaches about 2.4 px past the letter at 1.75 px per dp. */
    const val HALO_DP = 1.35f

    /** On the black theme and the Classic palettes the halo stays the land color. */
    fun haloInk(dark: Boolean, classic: Boolean, land: String?): String? =
        if (classic || land == "#000000") land else if (dark) HALO_INK_DARK else HALO_INK_LIGHT

    fun streetInk(dark: Boolean) = if (dark) STREET_DARK else STREET_LIGHT

    fun waterInk(dark: Boolean) = if (dark) WATER_DARK else WATER_LIGHT

    /** Street-name size in sp by zoom: (zoom, local street, primary and secondary road). */
    internal val STREET_SIZE = listOf(Triple(12f, 10.8f, 10.8f), Triple(14f, 11f, 12.5f), Triple(15f, 12.6f, 13f),
        Triple(16f, 14f, 14f), Triple(17f, 15.3f, 16.1f))
    /** Alleys and pedestrian streets stop growing here. */
    const val LESSER_MAX_SP = 13.1f
    /** Streets without cars, where their size is not the local streets'. */
    internal val WALK_SIZE = mapOf(15f to 12f, 16f to 11.6f, 17f to 12.4f)
    fun streetSize(): Expression = Expression.interpolate(Expression.linear(), Expression.zoom(),
        *STREET_SIZE.map { (z, local, main) -> Expression.stop(z, Expression.match(Expression.get("class"), Expression.literal(local),
            *(MAIN_ROADS.map { it to main } + LANES.map { it to minOf(local, if (z == 15f) 12f else LESSER_MAX_SP) } + (WALK_WAYS to (WALK_SIZE[z] ?: local)))
                .map { (c, sp) -> Expression.stop(c, Expression.literal(sp)) }.toTypedArray())) }.toTypedArray())
    /** MapLibre sets letters without kerning, which leaves a street name 3 to 5 percent wide. */
    const val STREET_TRACKING_EM = -0.03f
    private val MAIN_ROADS = arrayOf("motorway", "trunk", "primary", "secondary")
    private val LANES = arrayOf("service", "track")
    private const val WALK_WAYS = "path"
    /** Roboto below, Google Sans Medium from here. */
    const val STREET_MEDIUM_FROM_ZOOM = 14
    fun streetFontJson(): String =
        "[\"step\",[\"zoom\"],[\"literal\",[\"$FONT_REGULAR\"]],$STREET_MEDIUM_FROM_ZOOM,[\"literal\",[\"$FONT_MEDIUM\"]]," +
            "$WALK_FROM_ZOOM,[\"match\",[\"get\",\"class\"],\"$WALK_WAYS\",[\"literal\",[\"$FONT_REGULAR\"]],[\"literal\",[\"$FONT_MEDIUM\"]]]]"

    /** One look of the street names: ink and halo of a street, of an alley, of a street without cars. */
    internal data class StreetLook(val zoom: Int, val ink: String, val lane: String = ink, val walk: String = lane,
        val halo: String = HALO_INK_LIGHT, val laneHalo: String = halo)
    /** Street names by zoom, one look a whole level: it changes with the tiles' zoom, so ink and halo never meet halfway.
     *  Light: dark gray far out, slate from 14, reversed from [STREET_REVERSED_FROM_ZOOM]. Dark: quieter below 14, then one ink. */
    internal val STREET_LOOK_LIGHT = listOf(StreetLook(12, "#45474A", STREET_LESSER_LIGHT), StreetLook(13, "#454F5C", STREET_LESSER_LIGHT),
        StreetLook(14, STREET_LIGHT, STREET_LESSER_LIGHT), StreetLook(WALK_FROM_ZOOM, "#4D5D6F", walk = WALK_LIGHT),
        StreetLook(STREET_REVERSED_FROM_ZOOM, "#FFFFFF", walk = WALK_LIGHT, halo = STREET_REVERSED_HALO, laneHalo = LANE_REVERSED_HALO))
    internal val STREET_LOOK_DARK = listOf(StreetLook(12, "#AEB6C1"), StreetLook(14, STREET_DARK), StreetLook(WALK_FROM_ZOOM, STREET_DARK, walk = WALK_DARK))
    fun streetInkByZoom(dark: Boolean): Expression = byLook(if (dark) STREET_LOOK_DARK else STREET_LOOK_LIGHT) { Triple(it.ink, it.lane, it.walk) }
    /** The light map's halo; the dark one has one halo for every name. */
    fun streetHaloByZoom(): Expression = byLook(STREET_LOOK_LIGHT) { Triple(it.halo, it.laneHalo, HALO_INK_LIGHT) }
    private fun byLook(looks: List<StreetLook>, of: (StreetLook) -> Triple<String, String, String>): Expression {
        fun ink(hex: String) = Expression.color(android.graphics.Color.parseColor(hex))
        fun at(l: StreetLook): Expression = of(l).let { (street, lane, walk) -> Expression.match(Expression.get("class"), ink(street),
            *(LANES.map { Expression.stop(it, ink(lane)) } + Expression.stop(WALK_WAYS, ink(walk))).toTypedArray()) }
        return Expression.step(Expression.zoom(), at(looks[0]), *looks.drop(1).map { Expression.stop(it.zoom, at(it)) }.toTypedArray())
    }

    /** Raise every numeric size in a `text-size` expression (constant, interpolate, step) to the
     *  floor; other expression kinds are returned unchanged. [json] is the expression's JSON array. */
    fun floorSizeJson(json: String, floor: Float = MIN_TEXT_SP): String {
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return json
        val op = a.optString(0)
        fun fix(i: Int) { val n = a.opt(i); if (n is Number && n.toDouble() < floor) a.put(i, floor.toDouble()) }
        when (op) {
            "interpolate", "interpolate-hcl", "interpolate-lab" -> { var i = 4; while (i < a.length()) { fix(i); i += 2 } }
            "step" -> { fix(2); var i = 4; while (i < a.length()) { fix(i); i += 2 } }
        }
        return a.toString()
    }

    /** Smallest literal text size in a style `text-size` value (constant or the stop outputs). */
    fun minSizeOf(json: Any?): Float? = when (json) {
        is Number -> json.toFloat()
        is JSONArray -> {
            val op = json.optString(0)
            val idx = when (op) {
                "interpolate", "interpolate-hcl", "interpolate-lab" -> generateSequence(4) { it + 2 }.takeWhile { it < json.length() }.toList()
                "step" -> listOf(2) + generateSequence(4) { it + 2 }.takeWhile { it < json.length() }.toList()
                else -> emptyList()
            }
            idx.mapNotNull { (json.opt(it) as? Number)?.toFloat() }.minOrNull()
        }
        else -> null
    }

    /** Everything a text layer must satisfy, evaluated on its effective (post-[apply]) properties. */
    data class Traits(
        val id: String,
        val pitchViewport: Boolean,
        val haloWidth: Float,
        val haloBlur: Float,
        val minSize: Float?,
        val hasText: Boolean = true,
        val water: Boolean = false,
        val letterSpacing: Float = 0f,
    )

    fun violations(t: Traits): List<String> {
        if (!t.hasText) return emptyList()
        val out = ArrayList<String>()
        if (!t.pitchViewport) out += "${t.id}: text pitch-aligned to the map (blurry when tilted)"
        if (t.haloWidth != 0f && (t.haloWidth < HALO_MIN || t.haloWidth > HALO_MAX)) out += "${t.id}: halo width ${t.haloWidth} outside $HALO_MIN..$HALO_MAX"
        if (t.haloBlur != 0f) out += "${t.id}: halo blur ${t.haloBlur} (must be 0)"
        if (t.minSize != null && t.minSize < MIN_TEXT_SP) out += "${t.id}: text size ${t.minSize} under the ${MIN_TEXT_SP} floor"
        if (t.water && t.letterSpacing != WATER_LETTER_SPACING) out += "${t.id}: water name letter spacing ${t.letterSpacing} (must be $WATER_LETTER_SPACING)"
        return out
    }

    /** The effective state [apply] leaves a layer in, given its style-JSON properties. */
    fun effective(id: String, sourceLayer: String?, haloWidthJson: Float?, textSizeJson: Any?, letterSpacingJson: Float? = null): Traits {
        val cls = classOf(id, sourceLayer)
        if (id == CREEK_LAYER) return Traits(id, true, 0f, 0f, null, hasText = false) // its halo and spacing are applyWaterLabels'
        val halo = if (haloWidthJson == null || haloWidthJson <= 0f) 0f else if (sourceLayer != null) HALO_DP else clampHalo(haloWidthJson)
        val size = minSizeOf(textSizeJson)?.let { maxOf(it, MIN_TEXT_SP) }
        val water = cls == Cls.WATER
        return Traits(id, pitchViewport = true, haloWidth = halo, haloBlur = 0f, minSize = size,
            water = water, letterSpacing = if (water) WATER_LETTER_SPACING else letterSpacingJson ?: 0f)
    }

    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    /** Every text layer of [style]. [ownInk] keeps the palette's own colors and halos (Contrast by night); size, face and
     *  pitch apply always. A few property sets per layer, safe to repeat. */
    fun apply(style: StyleLayers, dark: Boolean, classic: Boolean, ownInk: Boolean) {
        val land = (style.getLayer("background") as? BackgroundLayer)?.backgroundColorAsInt?.let(::hex)
        val halo = haloInk(dark, classic, land)
        for (layer in style.layers) {
            val l = layer as? SymbolLayer ?: continue
            runCatching {
                val basemap = !l.sourceLayer.isNullOrEmpty()
                val cls = classOf(l.id, l.sourceLayer)
                l.setProperties(PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT))
                if (l.symbolPlacement.value == Property.SYMBOL_PLACEMENT_LINE) {
                    l.setProperties(PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_MAP))
                }
                if (l.id !in NeighborhoodColors.LAYERS && "shield" !in l.id) floorSize(l)
                // A layer with no halo has a shield or a bubble behind its text.
                val own = l.textHaloWidth.value
                val haloed = own != null && own > 0f
                val creek = l.id == CREEK_LAYER
                if (haloed && !creek && !ownInk) l.setProperties(PropertyFactory.textHaloWidth(if (basemap) HALO_DP else clampHalo(own!!)))
                l.setProperties(PropertyFactory.textHaloBlur(0f))
                if (!basemap) return@runCatching
                if (cls == Cls.STREET) l.setProperties(
                    PropertyFactory.textFont(Expression.raw(streetFontJson())),
                    PropertyFactory.textSize(streetSize()),
                    PropertyFactory.textLetterSpacing(STREET_TRACKING_EM))
                if (cls == Cls.WATER && !creek) l.setProperties(PropertyFactory.textLetterSpacing(WATER_LETTER_SPACING))
                if (creek) l.setProperties(PropertyFactory.textFont(arrayOf(FONT_REGULAR)))
                if (l.id in PLACE_NAME_LAYERS) placeFace(l)
                if (ownInk) return@runCatching
                if (haloed && !creek && halo != null) l.setProperties(
                    if (cls == Cls.STREET && halo == HALO_INK_LIGHT) PropertyFactory.textHaloColor(streetHaloByZoom()) else PropertyFactory.textHaloColor(halo))
                when {
                    cls == Cls.STREET -> l.setProperties(PropertyFactory.textColor(streetInkByZoom(dark)))
                    cls == Cls.WATER -> l.setProperties(PropertyFactory.textColor(waterInk(dark)))
                    l.id in PLACE_NAME_LAYERS -> l.setProperties(PropertyFactory.textColor(Expression.raw(placeInkJson(l.id, dark))))
                }
            }
        }
    }

    internal const val CREEK_LAYER = "waterway_line_label"

    private fun floorSize(l: SymbolLayer) {
        val size = l.textSize
        if (size.isExpression) {
            val raw = size.expression?.toString() ?: return
            val fixed = floorSizeJson(raw)
            if (fixed != raw) l.setProperties(PropertyFactory.textSize(Expression.raw(fixed)))
        } else size.value?.let { if (it < MIN_TEXT_SP) l.setProperties(PropertyFactory.textSize(MIN_TEXT_SP)) }
    }

    private fun placeFace(l: SymbolLayer) = when (l.id) {
        "label_city_capital" -> l.setProperties(PropertyFactory.textFont(arrayOf(FONT_MEDIUM)))
        "label_city" -> l.setProperties(PropertyFactory.textFont(Expression.raw(MapTypography.cityFontJson())))
        "label_town", "label_village", "label_other" -> l.setProperties(PropertyFactory.textFont(Expression.raw(MapTypography.townFontJson())),
            PropertyFactory.textSize(Expression.raw(MapTypography.townSizeJson())))
        else -> l.setProperties(PropertyFactory.textFont(arrayOf(FONT_REGULAR)), PropertyFactory.textSize(MapTypography.TOWN_SP))
    }
}
