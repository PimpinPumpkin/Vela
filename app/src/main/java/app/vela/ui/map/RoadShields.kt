package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import app.vela.core.data.DrivingConvention
import app.vela.core.nav.RouteShields
import app.vela.core.nav.ShieldType
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

/**
 * The three road number layers of the basemap (`highway-shield-us-interstate`, `road_shield_us`, `highway-shield-non-us`), the
 * driven road's own signs on the route line ([signs]) and the exit numbers.
 *
 * A badge is one image, number included, named by what the tile says of the road ([image]): the map asks for a name it does not
 * have, and [missing] draws it from the table in [RoadBadges]. So only the badges on the screen cost anything, and the number
 * stands in its badge to the pixel. An image a road has no use for (its zoom not reached, a county road in a drive) is one clear
 * pixel, because a layer filter would lay out every tile again.
 *
 * The tile does not say which country a road is in. [BadgeCountry] reads it off the outlines the app has and writes it into
 * the names: one word where the map shows one country, a few boxes near a border.
 *
 * `vela-exit_N` is the exit-number badge of [EXIT_LAYER], a layer this object also adds.
 */
internal object RoadShields {
    /** Exit-number badge width per ref length, dp (9.5 pt bold). */
    private val EXIT_WIDTHS = mapOf(1 to 18f, 2 to 23f, 3 to 29f, 4 to 35f)
    const val EXIT_LAYER = MapLayerOrder.EXIT_SHIELD // "shield" in the id: satellite's white-text pass skips it

    /** The name of a basemap badge: `vela-badge|<look>|<country>|<zoom>|<network>|<class>|<route network>|<ref>`. */
    private const val BADGE_PREFIX = "vela-badge|"
    /** The name of a sign on the route line: `vela-sign|<form>|<number>`. */
    private const val SIGN_PREFIX = "vela-sign|"

    private const val INTERSTATE_LAYER = "highway-shield-us-interstate"
    private val LAYERS = listOf("highway-shield-non-us", INTERSTATE_LAYER, MapLayerOrder.ROAD_SHIELD_US)
    /** Which roads each layer has: the style's own split, which places the three in order (US and state routes, interstates, the rest). */
    private val NETWORK = mapOf(
        "highway-shield-non-us" to """["match", ["get", "network"], ["us-highway", "us-interstate", "us-state"], false, true]""",
        INTERSTATE_LAYER to """["==", ["get", "network"], "us-interstate"]""",
        MapLayerOrder.ROAD_SHIELD_US to """["match", ["get", "network"], ["us-highway", "us-state"], true, false]""",
    )
    /** A `ref` longer than this is no road number ("MEX 180D" and "A 1;E 40" are). */
    private const val MAX_REF = 24
    /** Every class of road has its own first zoom ([RoadBadges.minZoom]); the layers start at the lowest of them in every view,
     *  or the overview of a route at zoom 9.7 would have no badge. */
    private const val FLOOR = 8f

    /** Lines that carry a `ref` without being a road: a station platform's number is no route number. */
    val NON_ROAD_CLASSES = listOf("path", "rail", "transit", "pedestrian", "track", "service")
    const val PLATFORM_SUBCLASS = "platform"
    private val ROAD_ONLY = """["all", ["!", ["in", ["get", "class"], ["literal", [${NON_ROAD_CLASSES.joinToString(",") { "\"$it\"" }}]]]], ["!=", ["get", "subclass"], "$PLATFORM_SUBCLASS"]]"""

    /** The pure form of [ROAD_ONLY]. */
    fun isShieldRoad(cls: String?, subclass: String?): Boolean = cls !in NON_ROAD_CLASSES && subclass != PLATFORM_SUBCLASS

    /** A drive's badges against the browse map's. */
    private const val DRIVE_SCALE = 1.22f
    /** The interstate beside the car, from tile zoom 15. The route's overview, farther out, has it at [DRIVE_SCALE]. */
    private const val NEAR_SCALE = 1.5f
    /** Tile zooms at which a name changes: [RoadBadges.minZoom]'s steps, and 15 for [NEAR_SCALE]. */
    private val ZOOMS = listOf(8, 9, 10, 12, 14, 15)

    /** Badge spacing along a road, dp by tile zoom, as (zoom, dp) steps. A drive shows one or two on the road ahead: a freeway is
     *  driven at tile zoom 15, a town and the close-up before an exit at 16 and up. A planned route repeats its number a little
     *  more often than the browse map. */
    fun spacingSteps(drive: Boolean, route: Boolean, interstate: Boolean): List<Pair<Float, Float>> = when {
        drive -> listOf(0f to 200f, 15f to 1000f, 16f to if (interstate) 1600f else 800f)
        route -> listOf(0f to 200f, 15f to 400f)
        else -> listOf(0f to 200f, 11f to 400f)
    }

    /** The US roads that already carry their number on the route line ([RouteShields]), by shield layer. */
    data class Driven(val interstate: Set<String> = emptySet(), val us: Set<String> = emptySet())

    /** [signs] (kind and number) as the tile spells them, so the basemap leaves those roads' badges out in a drive. */
    fun driven(signs: Collection<Pair<ShieldType, String>>): Driven = Driven(
        interstate = signs.filter { it.first == ShieldType.INTERSTATE }.map { it.second }.toSet(),
        us = signs.mapNotNull { (t, n) -> when (t) { ShieldType.US_ROUTE -> "us-highway:$n"; ShieldType.STATE -> "us-state:$n"; else -> null } }.toSet(),
    )

    /** Whether the phone's route line carries [sign] itself. A road of no US system is left to the basemap's layers when the style
     *  has them ([basemapSigns]): the tile knows its class and its network, a step only its number. */
    fun onRouteLine(sign: RouteShields.Shield, country: String, basemapSigns: Boolean): Boolean =
        !basemapSigns || sign.county || sign.type == ShieldType.INTERSTATE || sign.type == ShieldType.US_ROUTE ||
            sign.type == ShieldType.STATE && country == "US"

    /** Whether [style] has the basemap's shield layers (the plainest looks have none). */
    fun hasLayers(style: Style): Boolean = style.getLayer(LAYERS[0]) != null

    /** The badge of a sign on the route line, from the step's number and the [country] it stands in. */
    fun badge(sign: RouteShields.Shield, country: String): RoadBadges.Badge? = when {
        sign.type == ShieldType.INTERSTATE -> RoadBadges.Badge("int.b", sign.text)
        sign.type == ShieldType.US_ROUTE -> RoadBadges.Badge("us.w", sign.text)
        sign.county -> RoadBadges.Badge("rect.w", sign.text)
        sign.type == ShieldType.STATE && country == "US" -> RoadBadges.Badge("round.w", sign.text)
        sign.type == ShieldType.STATE && country == "CA" ->
            RoadBadges.of(country, "ca-provincial", null, "CA:${sign.ref.trim().take(2).uppercase()}:primary", sign.text)
        else -> RoadBadges.of(country, null, null, null, sign.ref)
    }

    /** [shields] with the country each stands in. Reads the outlines, a point per tenth of a degree, so call it off the main
     *  thread the first time. A road of a US system needs none. */
    fun countries(shields: List<RouteShields.Shield>): List<Pair<RouteShields.Shield, String>> {
        val seen = HashMap<Pair<Int, Int>, String>()
        return shields.map { s ->
            s to if (s.county || s.type == ShieldType.INTERSTATE || s.type == ShieldType.US_ROUTE) "US"
            else seen.getOrPut(Math.floor(s.at.lat * 10).toInt() to Math.floor(s.at.lng * 10).toInt()) { DrivingConvention.countryAt(s.at.lat, s.at.lng) }
        }
    }

    /** The image name of a sign on the route line. */
    fun signName(badge: RoadBadges.Badge): String = "$SIGN_PREFIX${badge.form}|${badge.text}"

    /** A route line's sign at density [d]. */
    fun signImage(badge: RoadBadges.Badge, look: RoadBadges.Look, d: Float): Bitmap =
        RoadBadges.bitmap(badge, look, d * if (badge.form == "int.b") NEAR_SCALE else DRIVE_SCALE, large = true)

    /** Theme of the badges made on demand ([missing]). */
    @Volatile private var dark = false
    /** The last [look], so that a new country ([setCountry]) repeats it. */
    private class Last(val drive: Boolean, val route: Boolean, val driven: Driven)
    private var last = Last(false, false, Driven())
    /** The country of the roads on the map, as an expression. */
    private var country = "\"US\""

    fun install(style: Style, d: Float, basemapSource: String?, drive: Boolean = false, dark: Boolean = false) {
        this.dark = dark
        for ((n, w) in EXIT_WIDTHS) {
            style.addImage("vela-exit_$n", pill(w, d, 16f, fill = 0xFF1E7B45.toInt(), edge = 0xFFFFFFFF.toInt()))
        }
        for (id in LAYERS) (style.getLayer(id) as? SymbolLayer)?.let { l ->
            l.minZoom = FLOOR
            l.setFilter(
                Expression.all(
                    Expression.has("ref"), Expression.lte(Expression.get("ref_length"), Expression.literal(MAX_REF)),
                    Expression.match(
                        Expression.geometryType(), Expression.literal(false),
                        Expression.stop("LineString", true), Expression.stop("MultiLineString", true),
                    ),
                    Expression.raw(NETWORK.getValue(id)), Expression.raw(ROAD_ONLY),
                ),
            )
        }
        look(style, drive, last.route, last.driven)
        // Exit numbers: OpenMapTiles carries
        // motorway junctions as `subclass=junction` points with the exit number in `ref`
        // (junction NAMES, the European and Japanese kind, have no ref and are skipped). A small
        // green badge, the US exit-sign color, from z12.5 so the freeway reads as a list of
        // exits the way Google draws it; stays up in nav (an exit number is nav information).
        if (basemapSource != null && style.getLayer(EXIT_LAYER) == null) {
            val layer = SymbolLayer(EXIT_LAYER, basemapSource).withSourceLayer("transportation_name")
                .withFilter(
                    Expression.all(
                        Expression.eq(Expression.get("subclass"), Expression.literal("junction")),
                        Expression.has("ref"),
                        Expression.lte(Expression.get("ref_length"), Expression.literal(4)),
                    ),
                )
                .withProperties(
                    PropertyFactory.iconImage(Expression.concat(Expression.literal("vela-exit_"), Expression.toString(Expression.get("ref_length")))),
                    PropertyFactory.iconSize(1f),
                    PropertyFactory.textField(Expression.toString(Expression.get("ref"))),
                    PropertyFactory.textSize(9.5f),
                    PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                    PropertyFactory.textColor("#FFFFFF"),
                    PropertyFactory.textHaloWidth(0f),
                    PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_POINT),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                    PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconPadding(4f),
                ).apply { minZoom = 12.5f }
            style.place(layer, MapLayerOrder.exitShields(StyleStack(style)))
        }
    }

    /**
     * The three layers' look: the browse badges, or a drive's larger ones. Layout writes on three layers, so a drive's start and
     * end call it and nothing per frame. [route]: a planned route is up. [driven]: roads whose number is on the route line already.
     */
    fun look(style: Style, drive: Boolean, route: Boolean = false, driven: Driven = Driven()) {
        last = Last(drive, route, driven)
        for (id in LAYERS) {
            val layer = style.getLayer(id) as? SymbolLayer ?: continue
            val interstate = id == INTERSTATE_LAYER
            val hidden = if (interstate) onRoute(FIRST, driven.interstate) else onRoute("""["concat", ["get", "network"], ":", $FIRST]""", driven.us)
            val steps = spacingSteps(drive, route, interstate)
            layer.setProperties(
                PropertyFactory.iconImage(Expression.raw(image(drive, interstate, country, hidden))),
                PropertyFactory.iconSize(1f),
                PropertyFactory.textField(""), // the number is in the image
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE), // the style puts one on every piece of road below 11
                PropertyFactory.symbolSpacing(Expression.step(Expression.zoom(), Expression.literal(steps[0].second), *steps.drop(1).map { Expression.stop(it.first, it.second) }.toTypedArray())),
            )
        }
    }

    private const val REF = """["to-string", ["get", "ref"]]"""
    /** The first (or only) route number of a `ref`: a way with two has "4;5". */
    private const val FIRST = """["case", ["!=", ["index-of", ";", $REF], -1], ["slice", $REF, 0, ["index-of", ";", $REF]], $REF]"""

    /** The condition "the route line has this road's number" for a layer, or null when no road of it does. */
    private fun onRoute(key: String, refs: Set<String>): String? = if (refs.isEmpty()) null else
        """["in", $key, ["literal", [${refs.sorted().joinToString(",") { r -> "\"" + r.filter { it.isLetterOrDigit() || it in " -:" } + "\"" }}]]]"""

    /** The name of a road's badge as an expression, a step for each zoom at which another class of road gets its own. A road for
     *  which [hidden] holds has none. */
    internal fun image(drive: Boolean, interstate: Boolean, country: String, hidden: String? = null): String {
        fun tag(key: String) = """["to-string", ["coalesce", ["get", "$key"], ""]]"""
        fun name(z: Int): String {
            val look = if (!drive) "b" else if (interstate && z >= NEAR_FROM) "n" else "d"
            val n = """["concat", "$BADGE_PREFIX$look|", $country, "|$z|", ${tag("network")}, "|", ${tag("class")}, "|", ${tag("route_1_network")}, "|", ${tag("ref")}]"""
            return if (hidden == null) n else """["case", $hidden, "", $n]"""
        }
        return """["step", ["zoom"], ${name(ZOOMS[0])}, ${ZOOMS.drop(1).joinToString(", ") { "$it, ${name(it)}" }}]"""
    }

    private const val NEAR_FROM = 15

    /** What the name of a basemap badge asks for: its look letter and the badge, null when that road has none there. */
    internal fun asked(id: String): Pair<String, RoadBadges.Badge?>? {
        if (!id.startsWith(BADGE_PREFIX)) return null
        val p = id.removePrefix(BADGE_PREFIX).split('|', limit = 7)
        if (p.size < 7) return null
        val (look, iso, zoom, network, cls) = p
        val shown = (zoom.toIntOrNull() ?: 0) >= RoadBadges.minZoom(network, cls, p[6])
        return look to if (shown) RoadBadges.of(iso, network, cls, p[5], p[6], drive = look != "b") else null
    }

    /** The image for a name the map asks for, or null when it is not a badge's. */
    fun missing(id: String, d: Float): Bitmap? {
        if (id.startsWith(GoogleNumbers.PICTURE)) return GoogleNumbers.picture(id, d, dark)
        val night = if (dark) RoadBadges.Look.DRIVE_NIGHT else RoadBadges.Look.DAY
        if (id.startsWith(SIGN_PREFIX)) {
            val (form, text) = id.removePrefix(SIGN_PREFIX).split('|', limit = 2).takeIf { it.size == 2 } ?: return null
            return if (RoadBadges.known(form)) signImage(RoadBadges.Badge(form, text), night, d) else null
        }
        val (look, badge) = asked(id) ?: return null
        if (badge == null) return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val scale = when (look) { "d" -> DRIVE_SCALE; "n" -> NEAR_SCALE; else -> 1f }
        return RoadBadges.bitmap(badge, if (dark && look == "b") RoadBadges.Look.NIGHT else night, d * scale, large = look != "b")
    }

    /** Writes a new country into the names. Lays the basemap's tiles out anew, so [BadgeCountry] calls it only when the answer changes. */
    fun setCountry(style: Style?, expression: String) {
        if (expression == country) return
        country = expression
        if (style != null && style.isFullyLoaded) runCatching { look(style, last.drive, last.route, last.driven) }
    }

    /** An exit number's badge. */
    internal fun pill(wDp: Float, d: Float, hDp: Float, fill: Int, edge: Int, rDp: Float = 4f): Bitmap {
        val w = wDp * d; val h = hDp * d; val r = rDp * d; val inset = 0.9f * d
        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rect = RectF(inset, inset, w - inset, h - inset)
        c.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = fill })
        c.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.1f * d; color = edge })
        return bmp
    }
}
