package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property

/**
 * The place pins and dots of the map: one look per kind of place ([LOOKS]), the pin and the dot drawn for it, where its label
 * sits, and which places get a pin first. A look is finer than the group the place logic works with (`PoiIcons.groupFor`): a
 * bank and a church are both "civic" there and two pins here. The style images are `vela-poi-<look>` and `vela-dot-<look>`.
 *
 * The signs are Vela's own vector drawings ([PoiGlyphs]), else letters of the bundled Material Icons font (Apache 2.0).
 */
internal object PlacePins {
    private const val LETTER_H = 0x48
    private const val DISC = 0x25CF
    /** Keys of [PoiGlyphs]: a church's cross, a practice's house with a cross, the Om sign, the manji of a Buddhist temple. */
    private const val CROSS_LATIN = 0x271D
    private const val DOCTOR = 41
    private const val OM = 0x950
    private const val MANJI = 18
    private const val PLANE = 0xe539

    /** [fill] and [ink] (the label): by day, then by night. By night fills are pastel with a dark glyph, so a pin stands out from a
     *  dark map without a bright white ring. */
    private class Ink(val fill: String, val fillDark: String, val ink: String, val inkDark: String)

    private val FOOD = Ink("#FF8126", "#F0B178", "#D65900", "#DFA46E")
    private val SHOP = Ink("#0597FF", "#74BCFF", "#1A73E8", "#68AFF0")
    private val BED = Ink("#F848C7", "#ED9ECF", "#E329AE", "#EB8FC6")
    private val MONEY = Ink("#697AD4", "#B3C8FF", "#5C6BC0", "#95A0DF")
    private val GREEN = Ink("#17A773", "#90C9A0", "#19865F", "#82B891")
    private val RED = Ink("#F74A55", "#FF8F97", "#DC3B45", "#FF8E95")
    private val PURPLE = Ink("#B56AFF", "#D998F7", "#8242D3", "#C493DB")
    private val SLATE = Ink("#78909C", "#9CBBC9", "#546E7A", "#859CA8")
    private val RIDE = Ink("#1A73E8", "#9CBBC9", "#1967D2", "#859CA8")
    /** The police and the post: a darker slate by night, in a black ring. */
    private val OFFICE = Ink("#78909C", "#859CA8", "#546E7A", "#859CA8")
    private val AIR = Ink("#1A73E8", "#93B6FF", "#1967D2", "#93B6FF")
    private val TRANSIT = Ink("#4A6276", "#C8C8C8", "#3B5162", "#C8C8C8")
    private val MILITARY = Ink("#7B9EB0", "#516974", "#546E7A", "#859CA8")
    /** The grounds of an airport or a campus, a name without a pin. */
    private val GROUNDS = Ink("#749DB3", "#9AA0A6", "#487585", "#BDC1C6")
    private val ZONE = Ink("#7EA5E1", "#185ABC", "#185ABC", "#AECBFA")
    private val BIKE = Ink("#007B8B", "#8CC9D1", "#007B8B", "#7DB7BF")

    /** A pin look. [kind]: the group the place logic calls it. [names]: the categories that wear it, lower case (Google's words and
     *  the open tiles' `class`). [classes]: the basemap's POI classes, where they differ from the group's own. [dot]: a
     *  place of this look that gets no pin is a dot. */
    private class Look(
        val key: String, val glyph: Int, val ink: Ink, val dot: Boolean, val kind: String = key,
        val names: Set<String> = emptySet(), val classes: List<String> = emptyList(),
    )

    /** The groups first, then the finer looks. Offices, schools, churches, clinics and stations leave no dot: a dot says "something to
     *  go to here", and one per tenant of an office tower is a gray carpet. They come with their pins as you zoom in, and in search. */
    private val LOOKS = listOf(
        Look("food", 0xe56c, FOOD, true, names = setOf("tapas bar", "gastropub", "smoothie juice bar", "salad bar", "acai bowls", "delicatessen", "donuts", "desserts", "gelato", "doner kebab")),
        Look("shop", 0xf1cc, SHOP, true, names = setOf("cannabis dispensary", "arts and crafts")),
        Look("lodging", 0xe53a, BED, true),
        Look("fuel", 0xe546, MONEY, true),
        Look("parking", 0xe54f, Ink("#1A73E8", "#B3C8FF", "#3A69E0", "#95A0DF"), true),
        Look("park", 0xea63, GREEN, true),
        Look("health", LETTER_H, RED, false),
        Look("edu", 0xe80c, SLATE, false),
        Look("civic", 0xe84f, SLATE, false),
        Look("culture", 0xe412, PURPLE, true),
        Look("sport", 0xeb43, GREEN, true),
        Look("transit", 0xe530, RIDE, false),
        Look("bike", 0xe52f, BIKE, true),
        Look("default", DISC, SLATE, false),
        Look("cafe", 0xe541, FOOD, true, "food", setOf("coffee shop", "cafe", "coffee roastery", "coffee store", "tea house"), listOf("cafe")),
        Look("bar", 0xe540, FOOD, true, "food", setOf("cocktail bar", "wine bar", "beer bar", "sports bar", "whiskey bar", "irish pub", "speakeasy", "bar", "pub",
            "sake bar", "hotel bar", "hookah bar"), listOf("bar", "pub", "beer")),
        Look("cart", 0xe8cc, SHOP, true, "shop", setOf("grocery store", "supermarket", "grocery", "asian grocery store"), listOf("grocery", "supermarket")),
        Look("storefront", 0xe8d1, SHOP, true, "shop", setOf("convenience store"), listOf("convenience")),
        Look("bank", 0xe227, MONEY, true, "civic", setOf("bank", "credit union", "bank credit union", "banks"), listOf("bank")),
        Look("atm", 0xe53e, MONEY, true, "civic", setOf("atm", "atms"), listOf("atm")),
        Look("ev", 0xea0b, Ink("#C1E7CF", "#C1E7CF", "#19865F", "#82B891"), true, "fuel",
            setOf("electric vehicle charging station", "ev charging station", "charging station"), listOf("charging_station")),
        Look("film", 0xe54d, PURPLE, true, "culture", setOf("movie theater", "cinema", "film theater"), listOf("cinema")),
        Look("music", 0xe405, PURPLE, true, "culture", setOf("live music venue", "music venue", "concert hall")),
        Look("theater", 0xea66, PURPLE, true, "culture", setOf("performing arts theater", "theater", "theatre", "opera house"), listOf("theatre")),
        Look("museum", 0xea36, PURPLE, true, "culture", setOf("museum", "art museum", "history museum", "science museum", "childrens museum", "asian art museum",
            "contemporary art museum", "modern art museum"), listOf("museum")),
        Look("art", 0xe40a, PURPLE, true, "culture", setOf("art gallery"), listOf("art_gallery", "gallery")),
        Look("golf", 0xeb45, GREEN, true, "sport", setOf("golf course", "golf club", "public golf course"), listOf("golf")),
        // The red H is a hospital's alone. A drugstore is a shop, a practice has a house with a cross.
        Look("pharmacy", 0xf1cc, SHOP, false, "health", setOf("pharmacy", "drugstore"), listOf("pharmacy")),
        Look("doctor", DOCTOR, RED, false, "health", setOf("doctor", "dentist", "general dentistry", "cosmetic dentist", "pediatric dentist", "orthodontist",
            "dental clinic", "medical clinic", "medical center", "health and medical", "diagnostic services", "physical therapy", "physical therapist", "chiropractor",
            "optometrist", "eye care clinic", "walk in clinic", "walk-in clinic", "urgent care center", "public health clinic", "womens health clinic",
            "internal medicine", "medical service organizations", "medical spa", "dialysis clinic", "clinical laboratories", "veterinarian"),
            listOf("doctors", "dentist", "clinic", "veterinary")),
        Look("church", CROSS_LATIN, SLATE, false, "civic", setOf("church cathedral", "church", "cathedral", "catholic church", "christian church", "pentecostal church",
            "evangelical church", "baptist church", "anglican church", "episcopal church")),
        Look("mosque", 0xeab2, SLATE, false, "civic", setOf("mosque")),
        Look("synagogue", 0xeab0, SLATE, false, "civic", setOf("synagogue")),
        Look("buddhist", MANJI, SLATE, false, "civic", setOf("buddhist temple")),
        Look("hindu", OM, SLATE, false, "civic", setOf("hindu temple")),
        // A fire station is a red public building, never a cross.
        Look("emergency", 0xe84f, RED, false, "civic", setOf("fire station", "fire department"), listOf("fire_station")),
        Look("police", 0xef56, OFFICE, false, "civic", setOf("police station", "police department"), listOf("police")),
        Look("post", 0xe158, OFFICE, false, "civic", setOf("post office"), listOf("post")),
        Look("cemetery", 9, SLATE, false, "civic", setOf("cemetery", "cemeteries"), listOf("cemetery")),
        Look("library", 0xea19, SLATE, false, "edu", setOf("library", "public library"), listOf("library")),
        Look("stadium", 0xeb90, GREEN, true, "sport", setOf("stadium", "stadium arena", "arena", "baseball stadium", "soccer stadium"), listOf("stadium")),
        Look("venue", 0xea68, PURPLE, true, "default", setOf("event venue", "venue and event space", "convention center", "conference center")),
        Look("aquarium", 0xf1ea, PURPLE, true, "culture", setOf("aquarium"), listOf("aquarium")),
        Look("zoo", 0xe91d, GREEN, true, "culture", setOf("zoo"), listOf("zoo")),
        Look("airport", PLANE, AIR, false, "transit", setOf("airport", "international airport", "domestic airport")),
        Look("ferry", 50, TRANSIT, false, "transit", setOf("ferry terminal", "ferry service"), listOf("ferry_terminal")),
    )

    private val FAMILY_DOTS = setOf("park", "culture", "food", "shop", "bank", "lodging")
    /** The looks only a place off Google's tiles has (`GPlaces.lookOf`), by family: name and sign. A pin is drawn when a map first needs it ([tilePin]). */
    private val TILE_LOOKS: List<Look> = listOf(
        "park" to "mountain 0xe3f7 beach 0xeb3e camping 1 garden 0xe3e3 boating 0xe532 fishing 0xead7 hiking 0xe50a hotspring 2 green 0x25cf",
        "health" to "fire 3 chemist 0xe550 hospitaljp 42 hospitalcn 0x2b hospitalil 46 red 0x25cf",
        "culture" to "casino 0xeb40 fair 0xea52 castle 4 gate 0xeab3 relic 5 street 6 monument 7 museumjp 45 purple 0x25cf",
        "food" to "bakery 0xea53 dessert 0xea69 wine 0xf1e8",
        "shop" to "beauty 0xe14e bikeshop 0xe52f tee 8 device 0xe1b1",
        "bank" to "salon 0xe14e cash 0xe57d bankjp 44 euro 0xea15 pound 0xeaf1 yen 0xeafb won 0x20a9 rental 0xea55 restroom 0xe63d deal 0xe54e money 0x25cf",
        "lodging" to "resort 0xeb3e",
        "civic" to "gravejp 10 bridge 11 star 0xe838 ring 12 rings 13 lighthouse 14 homes 0xea09 crossing 6 schooljp 0x6587 temple 0xeab2 dharma 15 jain 0xe764 shinto 16 sikh 17",
        "office" to "policejp 0x2297 postjp 0x3012", "military" to "military 0x25cf", "grounds" to "grounds 0x25cf", "zone" to "zone 0x25cf",
    ).flatMap { (family, list) ->
        val ink = when (family) { "park" -> GREEN; "health" -> RED; "culture" -> PURPLE; "food" -> FOOD; "shop" -> SHOP; "bank" -> MONEY; "lodging" -> BED; "civic" -> SLATE; "office" -> OFFICE; "military" -> MILITARY; "grounds" -> GROUNDS; else -> ZONE }
        val kind = when (family) { "bank" -> "shop"; "office" -> "civic"; "military", "grounds", "zone" -> "default"; else -> family }
        list.split(' ').chunked(2).map { (look, sign) -> Look(look, Integer.decode(sign), ink, family in FAMILY_DOTS, kind) }
    }
    private val TILE_DOTS: Map<Ink, String> = mapOf(GREEN to "park", PURPLE to "culture", FOOD to "food", SHOP to "shop", MONEY to "bank", BED to "lodging")
    private val BY_KEY = (TILE_LOOKS + LOOKS).associateBy { it.key }
    private val BY_NAME = buildMap { LOOKS.forEach { l -> l.names.forEach { put(it, l.key) } } }

    /** Google's language-independent type (`Place.placeType`) for the looks that are not a group: its category words come in the
     *  phone's language. */
    private val BY_TYPE = mapOf(
        "COFFEE" to "cafe", "CAFE" to "cafe", "TEA" to "cafe", "BAR" to "bar", "BEER" to "bar", "BREWERY" to "bar", "GROCERY" to "cart",
        "CONVENIENCE_STORE" to "storefront", "BANKING" to "bank", "CASH_MACHINE" to "atm", "MOVIE_THEATER" to "film", "PERFORMING_ARTS" to "theater",
        "MUSEUM" to "museum", "PHARMACY" to "pharmacy", "DENTIST" to "doctor", "DOCTOR" to "doctor", "CHURCH" to "church",
    ).mapKeys { "SearchResult.TYPE_" + it.key }

    val keys: List<String> get() = LOOKS.map { it.key }
    /** Whether [look] has a pin: every look of `GPlaces` does (test). */
    fun has(look: String): Boolean = look in BY_KEY
    fun signOf(look: String): Int = BY_KEY.getValue(look).glyph
    /** The dot image of a tile place without room for its pin, in its family's color; "" for the kinds that leave none. */
    fun tileDot(look: String): String = BY_KEY[look]?.takeIf { it.dot }?.let { l -> "vela-dot-" + if (l in TILE_LOOKS) TILE_DOTS.getValue(l.ink) else l.key }.orEmpty()
    fun hasDot(look: String): Boolean = BY_KEY[look]?.dot == true
    /** The group behind a look: "cafe" is food, "bank" civic. */
    fun kindOf(look: String): String = BY_KEY[look]?.kind ?: look

    /** The look of a place with [category] and Google's [type], whose group is [group]. The type only refines its own group: a gas
     *  station's shop is typed as a convenience store and keeps the pump. */
    fun lookFor(category: String?, type: String?, group: String): String {
        val c = category?.trim()?.lowercase()
        c?.let { BY_NAME[it] }?.let { return it }
        BY_TYPE[type]?.takeIf { kindOf(it) == group }?.let { return it }
        if (c == null) return group
        if (group == "food" && listOf("coffee", "cafe", "caf\u00e9", "espresso", "teahouse").any { it in c }) return "cafe"
        if (group == "health" && "hospital" !in c && "emergency" !in c) return "doctor"
        return group
    }

    fun ink(look: String, dark: Boolean): String = (BY_KEY[look] ?: BY_KEY.getValue("default")).ink.let { if (dark) it.inkDark else it.ink }
    fun airportInk(dark: Boolean): String = if (dark) "#93B6FF" else "#1967D2"

    /** The basemap's classes by look: the finer looks' own, then what is left of each group's in [groups]. */
    fun basemapClasses(groups: Map<String, List<String>>): Map<String, List<String>> {
        val own = LOOKS.filter { it.classes.isNotEmpty() }.associate { it.key to it.classes }
        val taken = own.values.flatten().toSet()
        return own + groups.mapValues { (_, c) -> c - taken }.filterValues { it.isNotEmpty() }
    }

    /** The image name of an open place: the look of the tile's `class` ("Supermarket"), else the baked `icon` ("vela-poi-<group>"). */
    fun image(): Expression = Expression.raw(imageJson())
    fun imageJson(): String {
        val sb = StringBuilder("[\"match\",[\"to-string\",[\"get\",\"class\"]]")
        LOOKS.filter { it.names.isNotEmpty() }.forEach { l ->
            sb.append(',').append(l.names.joinToString(",", "[", "]") { "\"" + it.replaceFirstChar { c -> c.uppercase() } + "\"" })
            sb.append(",\"vela-poi-").append(l.key).append('"')
        }
        return sb.append(",[\"to-string\",[\"get\",\"icon\"]]]").toString()
    }

    /** The dot's image by the place's own look; no image for the looks that leave none. A place off Google's tiles names its own (`gdot`). */
    fun dotImage(): Expression = Expression.raw("[\"case\",[\"has\",\"gdot\"],[\"get\",\"gdot\"],${dotImageJson()}]")
    fun dotImageJson(): String = LOOKS.filter { it.dot }.joinToString(",", "[\"match\",${imageJson()},", ",\"\"]") { "\"vela-poi-${it.key}\",\"vela-dot-${it.key}\"" }

    /** The label's color by the place's look. */
    fun labelInk(dark: Boolean): Expression = Expression.raw(
        // `gink`: a place off Google's tiles brings its own.
        "[\"case\",[\"has\",\"gink\"],[\"string\",[\"get\",\"gink\"]]," +
            LOOKS.joinToString(",", "[\"match\",${imageJson()},", ",\"${ink("default", dark)}\"]") { "\"vela-poi-${it.key}\",\"${ink(it.key, dark)}\"" } + "]",
    )

    // The drawing. Units are 1 / 1.74 dp: a pin is 32 dp wide with its shadow, 25 dp across the ring. One size at every zoom and
    // for every place: size says nothing a reader can use, and big pins took their neighbors' room.
    private const val UNIT = 1f / 1.74f
    private const val W = 56
    private const val H = 58
    private const val CENTER_Y = 31f
    private const val RING_R = 21.5f
    private const val FILL_R = 17.5f
    /** Units to a dp of [PoiGlyphs]' grid, whose disc is 20 dp. */
    private const val SIGN_DP = 1.75f
    private const val RING_DARK = "#6D7B98"
    private const val GLYPH_DARK = "#191A1C"

    /** Every image at [density]: pins, dots and the airport. [imagery]: over a satellite photo the day look reads best. */
    fun images(tf: Typeface, density: Float, dark: Boolean, imagery: Boolean = false): Map<String, Bitmap> = buildMap {
        val night = dark && !imagery
        for (l in LOOKS) {
            put("vela-poi-${l.key}", pin(tf, l, night, density))
            if (l.dot) put("vela-dot-${l.key}", dot(if (night) l.ink.fillDark else l.ink.fill, density * UNIT))
        }
        put(AIRPORT, pin(tf, PLANE, if (night) "#93B6FF" else "#1A73E8", if (night) RING_DARK else "#FFFFFF", if (night) GLYPH_DARK else "#FFFFFF", density * UNIT))
    }
    const val AIRPORT = "vela-airport"

    /** The pin of a look that only Google's tiles have, or null when every map has it already ([images]). */
    fun tilePin(tf: Typeface, look: String, density: Float, night: Boolean): Bitmap? = BY_KEY[look]?.takeIf { it in TILE_LOOKS }?.let { pin(tf, it, night, density) }

    private fun pin(tf: Typeface, l: Look, night: Boolean, density: Float): Bitmap {
        val glyph = if (l.key == "ev" && !night) "#218C80" else if (night) GLYPH_DARK else "#FFFFFF"
        val ring = if (!night) "#FFFFFF" else if (l.ink === OFFICE) GLYPH_DARK else RING_DARK
        return pin(tf, l.glyph, if (night) l.ink.fillDark else l.ink.fill, ring, glyph, density * UNIT)
    }

    /** A disc of the look's color in a ring that runs into a short tail. The tail's tip is the bottom edge of the bitmap, so the
     *  layers anchor it at the bottom and the tip stands on the place. */
    private fun pin(tf: Typeface, glyph: Int, fill: String, ring: String, glyphHex: String, scale: Float): Bitmap {
        val bmp = Bitmap.createBitmap(Math.round(W * scale).coerceAtLeast(1), Math.round(H * scale).coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(scale, scale)
        val cx = W / 2f
        val tipY = CENTER_Y + RING_R + 5f
        fun paint(hex: String) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(hex) }
        val body = Path().apply {
            addCircle(cx, CENTER_Y, RING_R, Path.Direction.CW)
            op(
                Path().apply {
                    val a = Math.toRadians(38.0)
                    val sx = (RING_R * Math.sin(a)).toFloat()
                    val sy = (RING_R * Math.cos(a)).toFloat()
                    moveTo(cx - sx, CENTER_Y + sy)
                    quadTo(cx - 5f, tipY - 1f, cx, tipY)
                    quadTo(cx + 5f, tipY - 1f, cx + sx, CENTER_Y + sy)
                    close()
                },
                Path.Op.UNION,
            )
        }
        c.save()
        c.translate(0f, 1.5f)
        c.drawPath(body, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59000000; maskFilter = BlurMaskFilter(2f, BlurMaskFilter.Blur.NORMAL) })
        c.restore()
        c.drawPath(body, paint(ring))
        c.drawCircle(cx, CENTER_Y, FILL_R, paint(fill))
        val ink = paint(glyphHex)
        if (glyph == DISC) c.drawCircle(cx, CENTER_Y, 7f, ink)
        else if (!PoiGlyphs.draw(c, glyph, cx, CENTER_Y, SIGN_DP, ink.color)) {
            val letter = glyph !in 0xe000..0xf8ff // a sign of the phone's own font: the Japanese post's and police's
            ink.typeface = if (letter) Typeface.create(Typeface.DEFAULT, Typeface.BOLD) else tf
            ink.textSize = if (letter) 25f else 22.5f
            ink.textAlign = Paint.Align.CENTER
            val fm = ink.fontMetrics
            c.drawText(String(Character.toChars(glyph)), cx, CENTER_Y - (fm.ascent + fm.descent) / 2f, ink)
        }
        return bmp
    }

    /** A plain disc, 7 dp across, in its pin's color. An icon and not a map circle, so the collision pass that draws the pin
     *  leaves out the dot under its own tip, and two dots never touch. */
    private fun dot(fill: String, scale: Float): Bitmap {
        val w = 14 * scale
        val bmp = Bitmap.createBitmap(Math.ceil(w.toDouble()).toInt().coerceAtLeast(1), Math.ceil(w.toDouble()).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawCircle(bmp.width / 2f, bmp.height / 2f, 6.1f * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(fill) })
        return bmp
    }
    const val DOT_PADDING_DP = 3f

    /** Where a label sits beside a pin that stands on its tip, ems from the place's point: left and right of the disc and level with
     *  it, under the tip, over the ring. The first that fits wins. */
    val LABEL_SLOTS: Array<Any> = arrayOf(
        Property.TEXT_ANCHOR_RIGHT, arrayOf(-1.4f, -1.2f),
        Property.TEXT_ANCHOR_LEFT, arrayOf(1.4f, -1.2f),
        Property.TEXT_ANCHOR_TOP, arrayOf(0f, 0.3f),
        Property.TEXT_ANCHOR_BOTTOM, arrayOf(0f, -2.4f),
    )

    // Which places get their pin first.

    /** Kinds that yield to a landmark, a hotel or a restaurant, as the open tiles name them. The tiles score exactly these high (a brand, a
     *  website, listed hours), so a drugstore took the place of the tower it is in. */
    val MINOR_CLASSES = listOf(
        "Fast food restaurant", "Coffee shop", "Sandwich shop", "Grocery store", "Convenience store", "Pharmacy", "Bank", "Banks",
        "Bank credit union", "Credit union", "Atms", "Gym", "Fitness trainer", "Yoga studio", "College university", "Private school",
        "Dentist", "Diagnostic services", "Health and medical", "Medical center", "Physical therapy", "Chiropractor", "Optometrist",
        "Eye care clinic", "Medical service organizations", "Hair salon", "Beauty salon", "Nail salon", "Barber", "Mobile phone store",
        "Car dealer", "Professional services", "Corporate office", "Mortgage broker", "Parking",
    )
    private const val MINOR_CELL_TOP = 8

    /** A minor kind of place. A "Hospital" counts as one unless OpenStreetMap maps it: the business listings call any practice a hospital. */
    fun minor(cls: String?, origin: String?): Boolean = cls in MINOR_CLASSES || (cls == "Hospital" && origin != "osm")

    /** The order pins are placed in: 0 landmarks and hotels, 1 places of note, 2 minor kinds and the long tail. Three steps and not one per
     *  score: every distinct key is a separate draw of icons, names and halos in every tile. */
    fun band(prominence: Double, landmark: Boolean, group: String?, cls: String?, origin: String?): Int = when {
        minor(cls, origin) -> 2
        prominence >= 6.0 && (landmark || group == "lodging") -> 0
        else -> if (prominence >= 4.5) 1 else 2
    }

    private fun prop(name: String, default: Any) = Expression.coalesce(Expression.get(name), Expression.literal(default))
    private fun minorExpr(): Expression = Expression.any(
        Expression.`in`(prop("class", ""), Expression.literal(MINOR_CLASSES.toTypedArray<Any>())),
        Expression.all(Expression.eq(prop("class", ""), Expression.literal("Hospital")), Expression.neq(prop("origin", ""), Expression.literal("osm"))),
    )

    /** [band] over a tile's own properties. */
    fun bandKey(): Expression = Expression.switchCase(
        minorExpr(), Expression.literal(2),
        Expression.all(
            Expression.gte(prop("prominence", 0), Expression.literal(6)),
            Expression.any(Expression.eq(prop("landmark", 0), Expression.literal(1)), Expression.eq(prop("group", ""), Expression.literal("lodging"))),
        ), Expression.literal(0),
        Expression.step(prop("prominence", 0), Expression.literal(2), Expression.stop(4.5f, 1)),
    )

    /** Under zoom 17 a minor kind has a pin only as the best of its 400 m cell or among the first eight of its 1.6 km cell, which is all
     *  there is in a small town. */
    fun heldBack(): Expression = Expression.all(
        minorExpr(),
        Expression.gt(prop("rank", 0), Expression.literal(1)),
        Expression.gt(prop("crank", 0), Expression.literal(MINOR_CELL_TOP)),
    )
}
