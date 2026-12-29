package app.vela.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import app.vela.core.data.transit.TransitStationBadges
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

/**
 * Google-style POI markers: a category-colored circle with a white Material
 * Icons glyph in the middle, generated at runtime and registered on the style as
 * `vela-poi-<group>` images. The bundled OpenFreeMap style (liberty-roboto.json)
 * references them from its POI layers via an `icon-image` match on `class`.
 * Keyless — the Material Icons font is bundled in assets.
 *
 * The group keys + colors here MUST stay in sync with the match expression baked
 * into the style asset (see the python transform that generates it).
 */
object PoiIcons {

    // group -> (Material Icons codepoint, circle color)
    private val GROUPS = listOf(
        Triple("food", 0xe56c, "#E8710A"),
        Triple("shop", 0xe8cc, "#4285F4"),
        Triple("lodging", 0xe53a, "#C2185B"),
        Triple("fuel", 0xe546, "#1967D2"),
        Triple("parking", 0xe54f, "#1A73E8"),
        Triple("park", 0xea63, "#188038"),
        Triple("health", 0xe548, "#D93025"),
        Triple("edu", 0xe80c, "#00897B"),
        Triple("civic", 0xe84f, "#5F6368"),
        Triple("culture", 0xea36, "#9334E6"),
        Triple("sport", 0xeb43, "#E37400"),
        Triple("transit", 0xe530, "#1A73E8"),
        Triple("bike", 0xe52f, "#007B8B"), // bike share and bike rental, the cycleways' teal
        Triple("default", 0xe55f, "#5F6368"),
    )

    /** The category color for a dot group (the ambient mini-dot tier tints circles with it). */
    fun colorFor(group: String): String = GROUPS.firstOrNull { it.first == group }?.third ?: "#5F6368"

    /** The map's own marker for [group] (the same glyph and color the ambient icon uses), for the
     *  car's list rows; null when the icon font is not available. */
    fun groupMarker(context: Context, group: String): Bitmap? {
        val tf = typeface(context) ?: return null
        val (_, codepoint, color) = GROUPS.firstOrNull { it.first == group } ?: GROUPS.first { it.first == "default" }
        return marker(tf, codepoint, color)
    }

    /** [colorFor] as a style expression over a feature's baked `group` property, for tile-sourced
     *  layers (the open places dots) that carry no per-feature `dotColor`. */
    fun groupColor(): Expression = Expression.match(
        Expression.get("group"),
        Expression.color(Color.parseColor("#5F6368")),
        *GROUPS.map { (key, _, color) -> Expression.stop(key, Expression.color(Color.parseColor(color))) }.toTypedArray(),
    )

    /** Set by VelaMapView at style load: over satellite imagery the teardrop backings render
     *  WHITE (Google hybrid's treatment) instead of the muted gray - gray sank into rooftops.
     *  A satellite toggle reloads the style (it's in the styleKey), so every bitmap regenerates
     *  through this flag; ensureResultIcon's on-demand pins pick it up live too. */
    @Volatile var satellite: Boolean = false

    /** Teardrop backing rim: pure white on both vector maps and satellite imagery, matching Google
     *  Maps' clean white-rimmed POI pins across light and dark themes. */
    private fun backing(@Suppress("UNUSED_PARAMETER") onImagery: Boolean = satellite): Int = Color.WHITE

    /**
     * The `vela-poi-<group>` markers for a map drawn at [densityDpi] that is not the phone's (the
     * car's): as large as the phone's map draws them, in dp, and drawn at that density, so they
     * stand beside the labels as on the phone and are not a phone-sized bitmap scaled down. Gray
     * backed, since that map shows no imagery. Empty when the icon font is missing.
     */
    fun mapMarkers(context: Context, densityDpi: Int): Map<String, Bitmap> {
        val tf = typeface(context) ?: return emptyMap()
        // The phone's markers are MARKER_W px at the phone's own density (a new bitmap's).
        val scale = densityDpi.toFloat() / android.util.DisplayMetrics.DENSITY_DEVICE_STABLE
        return GROUPS.associate { (key, codepoint, color) ->
            "vela-poi-$key" to marker(tf, codepoint, color, scale, onImagery = false).apply { density = densityDpi }
        }
    }

    fun addTo(context: Context, style: Style) {
        val tf = typeface(context) ?: return
        GROUPS.forEach { (key, codepoint, color) ->
            if (style.getImage("vela-poi-$key") == null) {
                style.addImage("vela-poi-$key", marker(tf, codepoint, color))
            }
        }
        style.addImages(buildTransitStationBadges(tf))
    }

    private const val SLATE_TRANSIT = 0xFF4A6276.toInt()

    private fun buildTransitStationBadges(tf: Typeface): LinkedHashMap<String, Bitmap> {
        val b = TransitStationBadges
        fun glyph(code: Int, size: Int, textSize: Float, fill: Int = SLATE_TRANSIT, radius: Float = 0f) =
            stationBadge(String(Character.toChars(code)), size, fill, textSize, tf, inset = 3.2f, radius = radius)

        val hubSmall = glyph(0xe534, 40, 22f)
        val trainSmall = glyph(0xe534, 36, 20f)
        val tramSmall = glyph(0xe571, 32, 18f)

        val deSSmall = stationBadge("S", 30, 0xFF008B44.toInt(), 17.5f)
        val deUSmall = stationBadge("U", 32, 0xFF005293.toInt(), 18.5f, radius = 8f)
        val deDb = dbBoxBadge(40, 32)

        val atU = stationBadge("U", 36, 0xFF0072B8.toInt(), 20.5f)
        val atSSmall = stationBadge("S", 32, 0xFF0066B3.toInt(), 18.5f)

        val gbTube = londonRoundelBadge(42, 36)
        val gbRail = britishRailBadge(40, 34)

        val frM = ringedLetterBadge("M", 36, 36, 0xFF003CA6.toInt(), 19f)
        val frRer = ringedLetterBadge("RER", 46, 36, 0xFF003CA6.toInt(), 13.5f)

        return LinkedHashMap<String, Bitmap>().apply {
            put(b.ICON_HUB, glyph(0xe534, 46, 25f))
            put(b.ICON_TRAIN, glyph(0xe534, 38, 21f))
            put(b.ICON_METRO, glyph(0xe533, 38, 22f, 0xFF1967D2.toInt(), radius = 9.5f))
            put(b.ICON_TRAM, glyph(0xe571, 36, 20f))
            put(b.ICON_TRAIN_TRAM, composeRow(trainSmall, tramSmall))
            put(b.ICON_DE_S, stationBadge("S", 36, 0xFF008B44.toInt(), 21f))
            put(b.ICON_DE_U, stationBadge("U", 36, 0xFF005293.toInt(), 21f, radius = 8f))
            put(b.ICON_DE_SU, composeRow(deSSmall, deUSmall))
            put(b.ICON_DE_S_TRAM, composeRow(deSSmall, tramSmall))
            put(b.ICON_DE_TRAIN_S, composeRow(trainSmall, deSSmall))
            put(b.ICON_DE_TRAIN_U, composeRow(trainSmall, deUSmall))
            put(b.ICON_DE_TRAIN_SU, composeRow(trainSmall, deSSmall, deUSmall))
            put(b.ICON_DE_TRAIN_S_TRAM, composeRow(trainSmall, deSSmall, tramSmall))
            put(b.ICON_DE_DB, composeRow(hubSmall, deDb))
            put(b.ICON_DE_S_DB, composeRow(hubSmall, deSSmall, deDb))
            put(b.ICON_DE_U_DB, composeRow(hubSmall, deUSmall, deDb))
            put(b.ICON_AT_U, atU)
            put(b.ICON_AT_S, stationBadge("S", 36, 0xFF0066B3.toInt(), 20.5f))
            put(b.ICON_AT_US, composeRow(atU, atSSmall))
            put(b.ICON_AT_HUB_S, composeRow(hubSmall, atSSmall))
            put(b.ICON_GB_TUBE, gbTube)
            put(b.ICON_GB_RAIL, gbRail)
            put(b.ICON_GB_TUBE_RAIL, composeRow(gbTube, gbRail))
            put(b.ICON_FR_M, frM)
            put(b.ICON_FR_RER, frRer)
            put(b.ICON_FR_M_RER, composeRow(frM, frRer))
            put(b.ICON_DK_S, stationBadge("S", 36, 0xFFD9252A.toInt(), 20.5f))
            put(b.ICON_DK_M, stationBadge("M", 36, 0xFF003A70.toInt(), 19.5f))
            put(b.ICON_NORDIC_T, stationBadge("T", 36, 0xFF005B9A.toInt(), 20.5f))
            put(b.ICON_EU_M, stationBadge("M", 36, 0xFFD9252A.toInt(), 20f, radius = 8f))
        }
    }

    private inline fun badge(w: Int, h: Int, draw: Canvas.() -> Unit): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).draw() }

    /** Center the smaller signs vertically and leave two pixels between adjacent signs. */
    private fun composeRow(vararg parts: Bitmap): Bitmap {
        val gap = 2
        val w = parts.sumOf { it.width } + gap * (parts.size - 1)
        val h = parts.maxOf { it.height }
        return badge(w, h) {
            var x = 0f
            for (part in parts) {
                drawBitmap(part, x, (h - part.height) / 2f, null)
                x += part.width + gap
            }
        }
    }

    private fun Canvas.roundBox(inset: Float, radius: Float, fill: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
        drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, paint)
    }

    private fun Canvas.centerLabel(label: String, size: Float, ink: Int, font: Typeface? = null, scaleX: Float = 1f) {
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = font ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            color = ink
            textSize = size
            textScaleX = scaleX
            textAlign = Paint.Align.CENTER
        }
        val fm = text.fontMetrics
        drawText(label, width / 2f, height / 2f - (fm.ascent + fm.descent) / 2f, text)
    }

    /** Zero corner radius selects the circular badge. */
    private fun stationBadge(
        label: String,
        size: Int,
        fill: Int,
        textSize: Float,
        font: Typeface? = null,
        inset: Float = 3f,
        radius: Float = 0f,
    ): Bitmap = badge(size, size) {
        if (radius == 0f) {
            val cx = size / 2f
            drawCircle(cx, cx, cx - 1f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            drawCircle(cx, cx, cx - inset, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
        } else {
            roundBox(1f, radius, Color.WHITE)
            roundBox(inset, radius - 2f, fill)
        }
        centerLabel(label, textSize, Color.WHITE, font)
    }

    private fun dbBoxBadge(w: Int, h: Int): Bitmap = badge(w, h) {
        val red = 0xFFEC0016.toInt()
        roundBox(0.5f, 6.5f, Color.WHITE)
        roundBox(2f, 5.5f, red)
        roundBox(4.4f, 3.4f, Color.WHITE)
        centerLabel("DB", 17f, red, scaleX = 0.94f)
    }

    private fun ringedLetterBadge(label: String, w: Int, h: Int, ringColor: Int, size: Float): Bitmap = badge(w, h) {
        val r = h / 2f
        roundBox(0.5f, r, Color.WHITE)
        roundBox(2.5f, r - 2f, ringColor)
        roundBox(5.5f, r - 5f, Color.WHITE)
        centerLabel(label, size, ringColor)
    }

    private fun londonRoundelBadge(w: Int, h: Int): Bitmap = badge(w, h) {
        val cx = w / 2f
        val cy = h / 2f
        val outerR = h * 0.44f
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        drawCircle(cx, cy, outerR + 2f, white)
        drawRoundRect(0.5f, cy - 5.8f, w - 0.5f, cy + 5.8f, 2.5f, 2.5f, white)
        drawCircle(cx, cy, outerR, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFDC241F.toInt() })
        drawCircle(cx, cy, outerR * 0.54f, white)
        drawRoundRect(
            2.2f, cy - 4.0f, w - 2.2f, cy + 4.0f,
            1.6f, 1.6f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0019A8.toInt() },
        )
    }

    private fun britishRailBadge(w: Int, h: Int): Bitmap = badge(w, h) {
        roundBox(0.5f, 7f, Color.WHITE)
        roundBox(2.5f, 5.2f, 0xFFE41F13.toInt())
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2.6f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val yTop = h * 0.37f
        val yBot = h * 0.63f
        val xL = w * 0.22f
        val xR = w * 0.78f
        drawLine(xL, yTop, xR, yTop, stroke)
        drawLine(xL, yBot, xR, yBot, stroke)
        val diag = Path().apply {
            moveTo(w * 0.40f, h * 0.23f)
            lineTo(w * 0.60f, yTop)
            lineTo(w * 0.40f, yBot)
            lineTo(w * 0.60f, h * 0.77f)
        }
        drawPath(diag, stroke)
    }

    private var cachedTf: Typeface? = null
    private fun typeface(context: Context): Typeface? {
        cachedTf?.let { return it }
        return runCatching {
            Typeface.createFromAsset(context.assets, "fonts/MaterialIcons-Regular.ttf")
        }.getOrNull()?.also { cachedTf = it }
    }

    // ── Search-result markers (Google's result treatment) ─────────────────────────────────────
    // Every result is RED but KEEPS its category glyph (a red pin with the fork/mug/bed on it);
    // food results with a rating instead get a wide "speech bubble" with the rating baked into
    // the bitmap, like Google does for restaurants. Results that lose the collision fight render
    // as a small red dot (their own layer in VelaMapView) that expands into the pin on zoom-in.
    private const val RESULT_RED = "#DB4437"
    private const val START_GREEN = "#1E8E3E"
    const val RESULT_DOT_IMG = "vela-res-dot"

    /** The style-image key for a search result: a rating bubble for rated FOOD places
     *  ("vela-resb-food-45"), a fuel-PRICE bubble for gas stations that carry one
     *  ("vela-resb-fuel-534"), a red category pin for everything else ("vela-res-shop").
     *  Bubble keys only need uniqueness - the drawn label is passed to [ensureResultIcon]. */
    fun resultIconKey(name: String?, category: String?, rating: Double?, fuelPrice: String? = null, placeType: String? = null): String {
        val price = fuelShort(fuelPrice)
        val group = resultGroup(name, category, price, placeType)
        return when {
            group == "fuel" && price != null ->
                "vela-resb-$group-" + price.filter(Char::isLetterOrDigit).lowercase()
            group == "food" && rating != null ->
                "vela-resb-$group-${(rating * 10).toInt().coerceIn(10, 50)}"
            else -> "vela-res-$group"
        }
    }

    /** The label a result's bubble should carry, or null for a plain pin: the rating ("4.5") or
     *  the short fuel price ("$5.34" from "$5.34/Regular"). */
    fun resultBubbleLabel(name: String?, category: String?, rating: Double?, fuelPrice: String?, placeType: String? = null): String? {
        val group = resultGroup(name, category, fuelShort(fuelPrice), placeType)
        return when {
            group == "fuel" -> fuelShort(fuelPrice)
            group == "food" && rating != null -> String.format(java.util.Locale.getDefault(), "%.1f", rating)
            else -> null
        }
    }

    /** A place with a fuel price is a gas station, whatever its category or type says: a UK
     *  price is filled from Google's own station type (SPEC 5.8). */
    private fun resultGroup(name: String?, category: String?, price: String?, placeType: String?): String =
        if (price != null) "fuel" else groupFor(name, category, placeType)

    /** "$5.34/Regular" → "$5.34" (the map bubble only has room for the number; the grade shows
     *  on the list row + place sheet). */
    fun fuelShort(fuelPrice: String?): String? =
        fuelPrice?.substringBefore('/')?.trim()?.ifBlank { null }

    /** Generate + register the bitmap behind [key] (from [resultIconKey]) if this style doesn't
     *  have it yet. Rating bubbles are theme-dependent, so a theme flip (= a style reload) simply
     *  re-registers them for the new [dark].
     *  AUDIT FIX 12 (2026-07-15): rasterized bitmaps survive style reloads in a small process
     *  LRU keyed (key, dark, satellite) - a theme flip or a re-search used to re-rasterize every
     *  visible bubble on the main thread. Rasterization stays synchronous on this thread
     *  (off-thread pre-generation was audited and rejected: the readiness race renders pins
     *  invisible); the cache only skips repeat work. Small bitmaps, 64 entries ≈ well under 2 MB. */
    private val resultIconCache = android.util.LruCache<String, Bitmap>(64)

    fun ensureResultIcon(context: Context, style: Style, key: String, dark: Boolean, bubbleLabel: String? = null) {
        if (style.getImage(key) != null) return
        val cacheKey = "$key|$dark|$satellite"
        resultIconCache.get(cacheKey)?.let { style.addImage(key, it); return }
        val tf = typeface(context) ?: return
        val bubble = key.startsWith("vela-resb-")
        val rest = key.removePrefix(if (bubble) "vela-resb-" else "vela-res-")
        val group = if (bubble) rest.substringBeforeLast('-') else rest
        val codepoint = (GROUPS.firstOrNull { it.first == group } ?: GROUPS.last()).second
        val bmp = if (bubble) {
            val label = bubbleLabel ?: (rest.substringAfterLast('-').toIntOrNull() ?: 40).let {
                String.format(java.util.Locale.getDefault(), "%.1f", it / 10.0)
            }
            ratingBubble(tf, codepoint, label, dark)
        } else resultPin(tf, codepoint)
        resultIconCache.put(cacheKey, bmp)
        style.addImage(key, bmp)
    }

    /**
     * Register the bubble of a place found for a stop during a drive ([StopFinder]): its category
     * glyph and [label], the time it adds ("+3 min"). The one being looked at ([picked]) is filled
     * with the route's blue. Returns the image's name.
     */
    fun ensureStopBubble(context: Context, style: Style, name: String?, category: String?, placeType: String?, label: String, picked: Boolean, dark: Boolean): String {
        val group = groupFor(name, category, placeType)
        val key = "vela-stopb-$group-${if (picked) 1 else 0}-$label"
        if (style.getImage(key) != null) return key
        val cacheKey = "$key|$dark|$satellite"
        val bmp = resultIconCache.get(cacheKey) ?: run {
            val tf = typeface(context) ?: return "vela-res-$group"
            val codepoint = (GROUPS.firstOrNull { it.first == group } ?: GROUPS.last()).second
            ratingBubble(tf, codepoint, label, dark, picked).also { resultIconCache.put(cacheKey, it) }
        }
        style.addImage(key, bmp)
        return key
    }

    /** Register a NUMBERED STOP pin ("vela-stopnum-<n>"): brand-teal circle, white ring and
     *  number, a short tail so the tip marks the spot - the trip's intermediate stops drawn in
     *  visit order (theme-independent; the teal is VelaTeal, bitmaps can't read the theme). */
    /** The DESTINATION pin: the same teardrop as a numbered stop, wearing a flag instead of a
     *  number, so the end of a trip reads as the end and not as "one more stop" (user 2026-09-17). */
    fun ensureDestinationPin(style: Style, context: Context): String = ensureStopNumberIcon(style, DESTINATION_PIN, context)

    /** Sentinel [n] for [ensureStopNumberIcon]: draw the flag glyph rather than a digit. */
    const val DESTINATION_PIN = -1

    /** Sentinel [n] for [ensureStopNumberIcon]: the place a tap has OFFERED as a stop mid-drive.
     *  Same teardrop as a real stop so it reads as the same kind of thing, in the result red with
     *  a plus rather than the stops' teal and a number - it is not on the trip until the card's
     *  button says so. */
    const val CANDIDATE_PIN = -2

    /** Sentinel [n] for [ensureStopNumberIcon]: the start of a GPX track being ridden (TrackRide),
     *  the same teardrop and flag glyph as the destination, in green. */
    const val START_PIN = -3

    fun ensureStopNumberIcon(style: Style, n: Int, context: Context? = null): String {
        val key = when (n) {
            DESTINATION_PIN -> "vela-stop-dest"
            CANDIDATE_PIN -> "vela-stop-candidate"
            START_PIN -> "vela-stop-start"
            else -> "vela-stopnum-$n"
        }
        if (style.getImage(key) != null) return key
        val w = 84
        val h = 100
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = w / 2f
        val bodyCy = h * 0.38f
        val bodyR = w * 0.36f
        val tipY = h - 6f
        val d = tipY - bodyCy
        val sin = (bodyR / d).coerceAtMost(0.985f)
        val cos = kotlin.math.sqrt(1f - sin * sin)
        val teardrop = Path().apply {
            addCircle(cx, bodyCy, bodyR, Path.Direction.CW)
            op(
                Path().apply {
                    moveTo(cx - bodyR * sin, bodyCy + bodyR * cos)
                    lineTo(cx, tipY)
                    lineTo(cx + bodyR * sin, bodyCy + bodyR * cos)
                    close()
                },
                Path.Op.UNION,
            )
        }
        canvas.save()
        canvas.translate(0f, w * 0.02f)
        canvas.drawPath(teardrop, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x40000000
            maskFilter = BlurMaskFilter(w * 0.05f, BlurMaskFilter.Blur.NORMAL)
        })
        canvas.restore()
        // White outline so the pin separates from any basemap/imagery, then the teal body.
        canvas.drawPath(teardrop, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            setStyle(Paint.Style.STROKE) // explicit setter - `style` resolves to the fn param
            strokeWidth = w * 0.06f
        })
        canvas.drawPath(
            teardrop,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor(when (n) { CANDIDATE_PIN -> RESULT_RED; START_PIN -> START_GREEN; else -> "#14857A" })
            },
        )
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD // plain sans - the class typeface() is the ICON font
            color = Color.WHITE
            textSize = w * 0.40f
            textAlign = Paint.Align.CENTER
        }
        if (n == CANDIDATE_PIN) {
            val fm = text.fontMetrics
            canvas.drawText("+", cx, bodyCy - (fm.ascent + fm.descent) / 2f, text)
        } else if (n == DESTINATION_PIN || n == START_PIN) {
            // The icon font's flag glyph, same white-on-teal as the numbers.
            val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = context?.let { typeface(it) }
                color = Color.WHITE
                textSize = w * 0.46f
                textAlign = Paint.Align.CENTER
            }
            val gfm = glyph.fontMetrics
            canvas.drawText(String(Character.toChars(0xe153)), cx, bodyCy - (gfm.ascent + gfm.descent) / 2f, glyph)
        } else {
            val fm = text.fontMetrics
            canvas.drawText("$n", cx, bodyCy - (fm.ascent + fm.descent) / 2f, text)
        }
        style.addImage(key, bmp)
        return key
    }

    /** Register the collapsed-result dot (theme-independent, one image). */
    fun addResultDot(style: Style) {
        if (style.getImage(RESULT_DOT_IMG) != null) return
        val s = 34
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val c = s / 2f
        canvas.drawCircle(c, c + 1f, s * 0.30f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x38000000
            maskFilter = BlurMaskFilter(s * 0.09f, BlurMaskFilter.Blur.NORMAL)
        })
        canvas.drawCircle(c, c, s * 0.30f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        canvas.drawCircle(c, c, s * 0.24f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(RESULT_RED) })
        return style.addImage(RESULT_DOT_IMG, bmp)
    }

    /** A GRAY teardrop pin with a RED circle holding the white category glyph — the app's own
     *  marker language (gray backing, colored dot) with red standing in for the category color,
     *  which is how a result reads as a result (user 2026-07-10). Pin TIP at bottom-center, for a
     *  bottom-anchored layer (the tip marks the place, Google-style). The GEOMETRY is [marker]'s
     *  exact proportions scaled to 0.86 — an earlier taller-tailed variant read as a different
     *  species of pin next to the ambient icons (user 2026-07-10); keep the two in lockstep. */
    private fun resultPin(tf: Typeface, codepoint: Int): Bitmap {
        val w = 86
        val h = 79
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = w / 2f
        val bodyCy = h / 2f
        val bodyR = w * 0.32f
        val tipY = h - 4f
        val d = tipY - bodyCy
        val sin = (bodyR / d).coerceAtMost(0.985f)
        val cos = kotlin.math.sqrt(1f - sin * sin)
        val teardrop = Path().apply {
            addCircle(cx, bodyCy, bodyR, Path.Direction.CW)
            op(
                Path().apply {
                    moveTo(cx - bodyR * sin, bodyCy + bodyR * cos)
                    lineTo(cx, tipY)
                    lineTo(cx + bodyR * sin, bodyCy + bodyR * cos)
                    close()
                },
                Path.Op.UNION,
            )
        }
        canvas.save()
        canvas.translate(0f, w * 0.02f)
        canvas.drawPath(teardrop, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x40000000
            maskFilter = BlurMaskFilter(w * 0.05f, BlurMaskFilter.Blur.NORMAL)
        })
        canvas.restore()
        canvas.drawPath(teardrop, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = backing() })
        canvas.drawCircle(cx, bodyCy, w * 0.27f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(RESULT_RED) })
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf
            color = Color.WHITE
            textSize = w * 0.32f
            textAlign = Paint.Align.CENTER
        }
        val glyph = String(Character.toChars(codepoint))
        val fm = text.fontMetrics
        canvas.drawText(glyph, cx, bodyCy - (fm.ascent + fm.descent) / 2f, text)
        return bmp
    }

    /** Google's restaurant-result marker: a wide speech-bubble with a bottom tail, holding the
     *  white category glyph in a RED CIRCLE (the same circle language as the pins) beside the
     *  rating in plain ink - no star glyph, the number in a place bubble reads as a rating on its
     *  own (user 2026-07-10). Theme-surfaced (white in light, gray in dark); tail tip at
     *  bottom-center for a bottom-anchored layer. */
    private fun ratingBubble(tf: Typeface, codepoint: Int, label: String, dark: Boolean, picked: Boolean = false): Bitmap {
        val fill = Color.parseColor(if (picked) "#1A73E8" else if (dark) "#3C4043" else "#FFFFFF")
        val edge = Color.parseColor(if (picked) "#FFFFFF" else if (dark) "#5F6368" else "#DADCE0")
        val ink = Color.parseColor(if (picked) "#FFFFFF" else if (dark) "#E8EAED" else "#3C4043")
        val bodyH = 62f
        val tailH = 16f
        val pad = 13f
        val gap = 9f
        val circleR = 21f
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            textSize = 32f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val textW = textPaint.measureText(label)
        val w = (pad + circleR * 2 + gap + textW + pad + 4f).toInt() + 8
        val h = (bodyH + tailH).toInt() + 10
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = w / 2f
        val left = 4f
        val right = w - 4f
        val top = 3f
        val bottom = top + bodyH
        val r = bodyH / 2f
        val bubble = Path().apply {
            addRoundRect(left, top, right, bottom, r, r, Path.Direction.CW)
            // The comic-bubble tail: a small triangle to the tip at bottom-center.
            op(
                Path().apply {
                    moveTo(cx - 13f, bottom - 6f)
                    lineTo(cx, top + bodyH + tailH)
                    lineTo(cx + 13f, bottom - 6f)
                    close()
                },
                Path.Op.UNION,
            )
        }
        canvas.save()
        canvas.translate(0f, 3f)
        canvas.drawPath(bubble, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x40000000
            maskFilter = BlurMaskFilter(5f, BlurMaskFilter.Blur.NORMAL)
        })
        canvas.restore()
        canvas.drawPath(bubble, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
        canvas.drawPath(bubble, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = edge
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        })
        val cyText = (top + bottom) / 2f
        // Red circle + white glyph, matching the pins.
        val circleCx = left + pad + circleR
        canvas.drawCircle(circleCx, cyText, circleR, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(RESULT_RED) })
        val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf
            color = Color.WHITE
            textSize = circleR * 1.3f
            textAlign = Paint.Align.CENTER
        }
        var fm = glyphPaint.fontMetrics
        canvas.drawText(String(Character.toChars(codepoint)), circleCx, cyText - (fm.ascent + fm.descent) / 2f, glyphPaint)
        fm = textPaint.fontMetrics
        canvas.drawText(label, circleCx + circleR + gap, cyText - (fm.ascent + fm.descent) / 2f, textPaint)
        return bmp
    }

    // class -> group, for OpenFreeMap Liberty's rank-tiered poi layers
    // (poi_r1/r7/r20 mix all categories, so they need a class match).
    private val CLASS_GROUPS = linkedMapOf(
        "food" to listOf("restaurant", "fast_food", "cafe", "bar", "pub", "food_court", "ice_cream", "bakery", "food", "beer", "deli", "confectionery"),
        "shop" to listOf("shop", "grocery", "supermarket", "convenience", "clothing_store", "mall", "department_store", "jewelry", "gift", "books", "furniture", "hardware", "florist", "mobile_phone", "optician", "hairdresser", "laundry", "butcher", "greengrocer", "marketplace", "car", "bicycle", "outdoor", "chemist", "shoes", "toys"),
        "lodging" to listOf("lodging"),
        "fuel" to listOf("fuel"),
        "parking" to listOf("parking", "bicycle_parking"),
        "park" to listOf("park", "garden", "nature_reserve", "golf", "pitch", "playground", "dog_park", "picnic_site"),
        "health" to listOf("hospital", "pharmacy", "doctors", "dentist", "veterinary", "clinic"),
        "edu" to listOf("school", "college", "university", "library", "kindergarten"),
        "civic" to listOf("bank", "atm", "post", "police", "fire_station", "town_hall", "courthouse", "place_of_worship", "cemetery", "community_centre"),
        "culture" to listOf("museum", "art_gallery", "cinema", "theatre", "attraction", "gallery", "information", "artwork", "viewpoint", "aquarium", "zoo"),
        "sport" to listOf("stadium", "sports", "sports_centre", "fitness_centre", "swimming_pool"),
        "transit" to listOf("bus", "railway", "aerodrome", "station", "subway", "tram", "ferry_terminal", "airport"),
    )

    /** Best dot group for a Google place's category phrase ("Pizza restaurant", "Gas station",
     *  "Coffee shop") so an ambient Google POI gets the SAME colored dot as the equivalent OSM
     *  POI. Keyword match over the same vocabulary as [CLASS_GROUPS]; order matters (more specific
     *  first). The image to use is `vela-poi-<returned group>`. */
    fun groupForCategory(category: String?): String {
        val c = category?.lowercase() ?: return "default"
        fun any(vararg k: String) = k.any { it in c }
        return when {
            any("gas station", "gas ", "fuel", "petrol", "charging station", "ev charg") -> "fuel"
            any("coffee", "cafe", "café", "espresso", "tea ", "teahouse") -> "food"
            any("restaurant", "pizza", "burger", "steak", "sushi", "diner", "bakery", "deli", "bistro",
                "eatery", "barbecue", "bbq", "taco", "sandwich", "ice cream", "donut", "brewery", "brewpub",
                "grill", " bar", "pub", "food", "buffet", "ramen", "noodle", "pho", "creamery") -> "food"
            any("hotel", "motel", "inn", "lodging", "resort", "hostel", "bed & breakfast") -> "lodging"
            any("hospital", "clinic", "pharmacy", "drugstore", "dentist", "doctor", "medical", "health",
                "veterinar", "urgent care", "physician", "chiropract", "optometr") -> "health"
            any("parking", "parking garage", "parking lot") -> "parking" // before "park" — "parking".contains("park")
            any("park", "garden", "trail", "playground", "campground", "nature") -> "park"
            any("school", "university", "college", "academy", "education", "library", "kindergarten", "preschool") -> "edu"
            any("museum", "theater", "theatre", "gallery", "cinema", "movie", "art ", "cultural", "historical", "aquarium", "zoo") -> "culture"
            any("gym", "fitness", "stadium", "sport", "golf", "bowling", "yoga", "arena", "athletic",
                "climbing", "recreation cent", "rec cent", "ice rink", "skating") -> "sport"
            // Bike share before TRANSIT: "Bike-share station" and "Bike sharing station" say
            // "station", which drew them as bus stops.
            any("bike share", "bike-share", "bike sharing", "bicycle sharing", "bike rental", "bicycle rental") -> "bike"
            // CIVIC before TRANSIT (user 2026-07-15): a fire station's category IS "Fire station",
            // and the transit branch's bare "station" caught it first - fire houses drew as bus
            // stops. Anything here that contains "station" is deliberately non-transit.
            any("bank", "atm", "credit union", "post office", "police", "fire station", "city hall",
                "courthouse", "church", "mosque", "temple", "synagogue", "place of worship", "cemetery",
                "government", "community cent") -> "civic"
            // ...and the bare "station" keyword excludes the non-transit station flavors that
            // aren't already claimed above (gas/charging went to "fuel" at the top).
            any("station", "transit", "airport", "bus ", "train", "subway", "metro", "light rail", "ferry") &&
                !any("power station", "pumping station", "radio station", "television station", "tv station",
                    "weigh station", "polling station", "ranger station", "lifeguard station", "comfort station",
                    "research station", "weather station") -> "transit"
            any("store", "shop", "grocery", "supermarket", "market", "mall", "retail", "boutique", "outlet",
                "dealer", "salon", "barber", "hardware", "florist", "laundr", "jewelr", "furniture", "pharmacy",
                "auto parts", "tire", "nail", "spa") -> "shop"
            else -> "default"
        }
    }

    /** Best dot group for a Google place — its category FIRST, then a NAME fallback. Google's keyless
     *  data sometimes returns a generic administrative category ("Non-profit organization",
     *  "Establishment", "Corporate office") that themes to [default] even though the place is really a
     *  gym, church, or school — and the OSM basemap DOES classify it (so the gray ambient dot turns into
     *  a themed OSM icon the moment the ambient layer clears on select, the "gray on the map / orange
     *  weight when I tap it" YMCA inconsistency). When the category is inconclusive, the NAME usually
     *  carries the real signal ("…YMCA", "…Community Church", "…Elementary"), so the ambient dot gets the
     *  SAME icon Google and our OSM POIs give it. Category stays authoritative; the name only breaks a
     *  [default] tie. */
    fun groupFor(name: String?, category: String?, placeType: String? = null): String {
        groupForType(placeType)?.let { return it }
        val byCat = groupForCategory(category)
        if (byCat != "default") return byCat
        BROAD_TYPES[placeType]?.let { return it }
        return groupForName(name)
    }

    fun groupFor(p: app.vela.core.model.Place): String = groupFor(p.name, p.category, p.placeType)

    /** The group for Google's language-independent place type (`Place.placeType`,
     *  "SearchResult.TYPE_PARKING"), or null when the type is missing, unknown or too broad to
     *  decide. The category words [groupForCategory] reads are English, and Google answers a phone
     *  set to another language in that language, so the type decides first. */
    fun groupForType(placeType: String?): String? {
        val t = placeType?.removePrefix("SearchResult.TYPE_") ?: return null
        return TYPE_GROUPS[t] ?: if (t.endsWith("_RESTAURANT")) "food" else null
    }

    private val TYPE_GROUPS: Map<String, String> = buildMap {
        fun add(group: String, vararg types: String) = types.forEach { put(it, group) }
        add("fuel", "GAS_STATION")
        add("parking", "PARKING")
        add("food", "RESTAURANT", "FAST_FOOD", "COFFEE", "CAFE", "BAR", "BAKERY", "DESSERT", "TEA", "BEER",
            "BREWERY", "WINERY", "FOOD_AND_DRINK")
        add("lodging", "LODGING")
        add("health", "HOSPITAL", "PHARMACY", "DENTIST", "DOCTOR", "EMERGENCY")
        add("park", "PARK", "BOTANICAL_GARDEN")
        add("edu", "SCHOOL", "LIBRARY", "DAYCARE")
        add("culture", "MUSEUM", "MOVIE_THEATER", "PERFORMING_ARTS", "HISTORICAL")
        add("sport", "SPORTS_COMPLEX", "FITNESS")
        add("civic", "CHURCH", "TEMPLE", "BANKING", "CASH_MACHINE", "POST_OFFICE", "GOVERNMENT")
        add("transit", "BUS_STATION", "TRANSIT_STATION")
        add("shop", "GROCERY", "SHOPPING_CENTER", "APPAREL", "GIFTS", "MARKET")
    }

    /** Types that cover several groups ("Beauty salon" and "Medical clinic" are both
     *  PERSONAL_CARE, and a station's store can be CONVENIENCE_STORE with the category "Gas
     *  station"): the English category words decide, and this group is the fallback when they do
     *  not. */
    private val BROAD_TYPES: Map<String, String> = mapOf(
        "SearchResult.TYPE_PERSONAL_CARE" to "shop",
        "SearchResult.TYPE_SHOPPING" to "shop",
        "SearchResult.TYPE_CONVENIENCE_STORE" to "shop",
    )

    /** Category group inferred from a place NAME alone — only strong, unambiguous signals, used as the
     *  fallback in [groupFor] when the category didn't resolve. Conservative on purpose (a café named
     *  "The Gym" is a rarity; a place literally named "…YMCA" is a gym) so it can't mis-theme a place
     *  whose category was simply missing. */
    private fun groupForName(name: String?): String {
        val n = name?.lowercase() ?: return "default"
        fun any(vararg k: String) = k.any { it in n }
        return when {
            any("ymca", "ywca", "crossfit", " gym", "fitness", "athletic club", "health club", "rec center", "recreation center") -> "sport"
            any("church", "chapel", "cathedral", "parish", " mosque", "synagogue", "temple", "gurdwara",
                "kingdom hall", "ministries", "worship center") -> "civic"
            any("elementary", "middle school", "high school", " academy", "university", " college",
                "montessori", "preschool", "day school") -> "edu"
            any("hospital", "medical center", "medical centre", " clinic", "pharmacy", "urgent care",
                "dental", "dentist") -> "health"
            any(" museum", "theatre", " theater", "art gallery") -> "culture"
            else -> "default"
        }
    }

    /** Remap OpenFreeMap Liberty's poi_r1/r7/r20 layers to our colored markers,
     *  and color the POI label text by category like Google — saturated in light, PASTEL TINTS in
     *  dark (Google's dark labels are lightened category colors, not the full-saturation ones,
     *  which vanish against a dark map — ground-truthed vs the Maps app; see [labelColor]). */
    fun applyToLiberty(style: StyleLayers, dark: Boolean) {
        runCatching {
            val icon = Expression.raw(match("\"vela-poi-default\"") { "\"vela-poi-$it\"" })
            val fallback = if (dark) "#C8CDD4" else "#5F6368"
            val textColor = Expression.raw(match("\"$fallback\"") { "\"${labelColor(it, dark)}\"" })
            listOf("poi_r1", "poi_r7", "poi_r20").forEach { id ->
                val layer = style.getLayer(id) as? SymbolLayer ?: return@forEach
                layer.setProperties(
                    PropertyFactory.iconImage(icon),
                    PropertyFactory.iconSize(0.8f),
                    // Rank the collision by the tile's `rank` (lower = more prominent), which matches
                    // symbol-sort-key order (lower is placed first = wins the slot). So a Safeway (low
                    // rank) beats a tiny tenant inside it (high rank) instead of arbitrary tile order.
                    PropertyFactory.symbolSortKey(SymbolSort.byRank()),
                    // Label placement MATCHES the ambient Google-POI layer exactly (variable anchor:
                    // prefer left-of-icon at a tight 1.4-em gap, fall back to under-icon on collision).
                    // These OSM layers show whenever ambient ISN'T (fresh area pre-fetch, offline, nav,
                    // search) — the old fixed -2.6 offset here was the "state where labels are too far
                    // from the icon until they re-render" (the re-render = ambient taking over).
                    PropertyFactory.textVariableAnchor(
                        // Two slots (matching vela-places): halves symbol collision work per POI
                        // during active zooms while keeping left/right fallback on crowded blocks.
                        arrayOf(
                            Property.TEXT_ANCHOR_RIGHT, Property.TEXT_ANCHOR_LEFT,
                        ),
                    ),
                    PropertyFactory.textRadialOffset(1.4f),
                    PropertyFactory.textJustify(Property.TEXT_JUSTIFY_AUTO),
                    // UPRIGHT font, matching the ambient Google-POI layer. Liberty's default POI face is
                    // Noto Sans ITALIC, so when ambient clears (search / a place selected / nav) these OSM
                    // labels slanted — an inconsistent "everything goes italic mid-search" flicker. Google's
                    // labels are upright everywhere; pin the same regular face the ambient layer uses.
                    PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                )
                // Category-colored labels (Google-style) in light mode; the dark
                // theme keeps light-gray labels for contrast.
                layer.setProperties(PropertyFactory.textColor(textColor)) // per-category in BOTH modes (dark = pastel tints)
                // Only show POIs that have a NAME — the nameless ones can't be opened
                // (they'd just drop an address pin) and read as junk/duplicate icons.
                // AND with the layer's existing rank filter so the rank gating stays.
                hideNameless(layer)
            }
            // Liberty only shows rank 1-6 POIs at z15 (sparse vs Google). Pull the
            // next tier (poi_r7 = rank 7-19) down to z15 too so more businesses
            // show; MapLibre's label collision keeps it from cluttering.
            style.getLayer("poi_r7")?.setMinZoom(15f)
            // Transit (bus/rail/airport) is its own always-on layer in Liberty, so
            // bus stops clutter every zoom level. Push it to z16+ like Google, and
            // give it our marker + category color for consistency.
            (style.getLayer("poi_transit") as? SymbolLayer)?.let { layer ->
                layer.setProperties(
                    PropertyFactory.iconImage(icon),
                    PropertyFactory.iconSize(0.8f),
                    PropertyFactory.symbolSortKey(SymbolSort.byRank()),
                    // Same tight variable-anchor placement as the poi_r* layers above / the ambient layer.
                    PropertyFactory.textVariableAnchor(
                        // Two slots (matching vela-places): halves symbol collision work per POI
                        // during active zooms while keeping left/right fallback on crowded blocks.
                        arrayOf(
                            Property.TEXT_ANCHOR_RIGHT, Property.TEXT_ANCHOR_LEFT,
                        ),
                    ),
                    PropertyFactory.textRadialOffset(1.4f),
                    PropertyFactory.textJustify(Property.TEXT_JUSTIFY_AUTO),
                    PropertyFactory.textFont(arrayOf("Noto Sans Regular")), // upright, like ambient (Liberty's default is italic)
                )
                layer.setProperties(PropertyFactory.textColor(textColor)) // per-category in BOTH modes (dark = pastel tints)
                layer.setMinZoom(16f)
                hideNameless(layer)
            }
        }
    }

    /** Restrict a POI symbol layer to features that have a `name`, preserving the
     *  layer's existing (rank) filter by AND-ing the two. */
    private fun hideNameless(layer: SymbolLayer) {
        val named = Expression.has("name")
        val existing = layer.filter
        layer.setFilter(if (existing != null) Expression.all(existing, named) else named)
    }

    /** Build a MapLibre `match` on the POI `class` → a value per group. */
    private fun match(default: String, value: (String) -> String): String {
        val sb = StringBuilder("""["match",["get","class"]""")
        CLASS_GROUPS.forEach { (group, classes) ->
            sb.append(',').append(classes.joinToString(",", "[", "]") { "\"$it\"" })
            sb.append(',').append(value(group))
        }
        return sb.append(',').append(default).append(']').toString()
    }

    /** Blend [hex] toward white by [f] — Google's DARK-mode POI labels are pastel TINTS of the
     *  category color (ground-truthed against the Maps app in Davis: restaurants read light
     *  peach, shopping light blue, lodging light pink), not the saturated light-mode color. */
    private fun lighten(hex: String, f: Float): String {
        val c = hex.removePrefix("#").toLong(16)
        fun ch(shift: Int): Int {
            val v = ((c shr shift) and 0xFF).toInt()
            return (v + ((255 - v) * f)).toInt().coerceIn(0, 255)
        }
        return String.format("#%02X%02X%02X", ch(16), ch(8), ch(0))
    }

    /** The label color for a category [group] per theme: the icon color in light, its pastel
     *  tint in dark (Google's own dark-mode treatment — full saturation vanishes on a dark map). */
    /** Public single-group variant of [labelColor] for layers styled outside this file
     *  (the canonical GTFS stop labels take the transit category color per theme). */
    fun labelColorFor(group: String, dark: Boolean): String = labelColor(group, dark)

    private fun labelColor(group: String, dark: Boolean): String {
        val base = GROUPS.first { it.first == group }.third
        return if (dark) lighten(base, 0.55f) else base
    }

    /** Data-driven text color for the AMBIENT Google-POI layer: match the feature's `icon`
     *  property ("vela-poi-<group>") to the category label color, Google-style — the label
     *  reads as part of the icon. Default = the plain per-theme label gray. */
    fun ambientLabelColor(dark: Boolean): Expression {
        val sb = StringBuilder("""["match",["get","icon"]""")
        GROUPS.forEach { (group, _, _) ->
            sb.append(",\"vela-poi-").append(group).append("\",\"").append(labelColor(group, dark)).append('"')
        }
        sb.append(",\"").append(if (dark) "#C8CDD4" else "#3C4043").append("\"]")
        return Expression.raw(sb.toString())
    }

    // The list-icon keys a saved-place map pin can carry (PlaceList.icon), as classic
    // Material Icons codepoints (the bundled MaterialIcons-Regular.ttf).
    private val SAVED_CODEPOINTS = mapOf(
        "bookmark" to 0xe866, "star" to 0xe838, "favorite" to 0xe87d, "flag" to 0xe153,
        "place" to 0xe55f, "restaurant" to 0xe56c, "car" to 0xe531, "home" to 0xe88a,
        "work" to 0xe8f9, "shopping" to 0xe8cc,
    )

    /**
     * Saved-place map pin (issue #171): the list's color as a small ringed disc with a white
     * glyph, Google's saved-icon look. An "emoji:X" key draws the emoji itself on a white disc
     * (emoji carry their own colors, a tinted disc clashed).
     */
    fun savedPin(context: Context, iconKey: String, colorArgb: Long): Bitmap {
        val w = 64
        val bmp = Bitmap.createBitmap(w, w, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = w / 2f
        val r = w * 0.36f
        val emoji = iconKey.startsWith("emoji:")
        canvas.drawCircle(cx, cx + w * 0.03f, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x38000000
            maskFilter = BlurMaskFilter(w * 0.05f, BlurMaskFilter.Blur.NORMAL)
        })
        canvas.drawCircle(cx, cx, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (emoji) Color.WHITE else colorArgb.toInt()
        })
        canvas.drawCircle(cx, cx, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = w * 0.055f
            color = if (emoji) 0xFFBDC1C6.toInt() else Color.WHITE
        })
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = w * 0.42f
            if (!emoji) {
                typeface = typeface(context) ?: Typeface.DEFAULT
                color = Color.WHITE
            }
        }
        val text = if (emoji) iconKey.removePrefix("emoji:")
        else String(Character.toChars(SAVED_CODEPOINTS[iconKey] ?: 0xe866))
        val fm = paint.fontMetrics
        canvas.drawText(text, cx, cx - (fm.ascent + fm.descent) / 2f, paint)
        return bmp
    }

    // Glyphs a home-screen trip shortcut can wear: the travel modes plus the saved-place set.
    private val SHORTCUT_CODEPOINTS = SAVED_CODEPOINTS + mapOf(
        "drive" to 0xe531, "transit" to 0xe530, "bike" to 0xe52f, "walk" to 0xe536,
    )
    val SHORTCUT_ICON_KEYS = listOf("drive", "transit", "bike", "walk", "home", "work", "star", "favorite", "flag", "place", "restaurant", "shopping")

    /**
     * The icon of a home-screen trip shortcut (issue #675): an adaptive-icon bitmap, a glyph on a
     * full-bleed ground. [themed] copies the look the launcher gives themed app icons (the
     * wallpaper's own tones, Android 12+), because a launcher does not theme a shortcut by
     * itself and a full-color one stands out in a row of themed icons; otherwise Vela's own
     * teal with a white glyph. The colors are read once, when the shortcut is made.
     */
    fun shortcutIcon(context: Context, iconKey: String, themed: Boolean): Bitmap {
        val w = 324 // 108 dp at 3x: the adaptive icon canvas, of which the launcher shows the middle
        val bmp = Bitmap.createBitmap(w, w, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val night = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        var fg = Color.WHITE
        if (themed && android.os.Build.VERSION.SDK_INT >= 31) {
            val bg = context.getColor(if (night) android.R.color.system_accent2_800 else android.R.color.system_accent1_100)
            fg = context.getColor(if (night) android.R.color.system_accent1_200 else android.R.color.system_accent1_700)
            canvas.drawColor(bg)
        } else if (themed) {
            canvas.drawColor(if (night) 0xFF2B2F36.toInt() else 0xFFE3E6EA.toInt())
            fg = if (night) 0xFFC8CDD4.toInt() else 0xFF3C4043.toInt()
        } else {
            canvas.drawRect(0f, 0f, w.toFloat(), w.toFloat(), Paint().apply {
                shader = android.graphics.LinearGradient(0f, 0f, w.toFloat(), w.toFloat(), 0xFF0D3D43.toInt(), 0xFF149387.toInt(), android.graphics.Shader.TileMode.CLAMP)
            })
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = w * 0.34f
            typeface = typeface(context) ?: Typeface.DEFAULT
            color = fg
        }
        val text = String(Character.toChars(SHORTCUT_CODEPOINTS[iconKey] ?: 0xe531))
        val fm = paint.fontMetrics
        canvas.drawText(text, w / 2f, w / 2f - (fm.ascent + fm.descent) / 2f, paint)
        return bmp
    }

    private const val MARKER_W = 100
    private const val MARKER_H = 92

    private fun marker(tf: Typeface, codepoint: Int, colorHex: String, scale: Float = 1f, onImagery: Boolean = satellite): Bitmap {
        // Google-style POI: a category-colored dot with a white glyph sitting in front of a
        // muted-gray TEARDROP/pin backing whose point extends below the dot (NO white ring), with a
        // soft drop shadow. The dot is the BITMAP CENTER — so with the layer's default center anchor
        // the dot marks the place and the gray teardrop reads as a pin behind it (no placement shift).
        // [scale] draws the same marker on a bitmap that many times the size.
        val w = MARKER_W
        val h = MARKER_H
        val bmp = Bitmap.createBitmap(
            kotlin.math.ceil(w * scale).toInt().coerceAtLeast(1),
            kotlin.math.ceil(h * scale).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        val canvas = Canvas(bmp)
        if (scale != 1f) canvas.scale(scale, scale)
        val cx = w / 2f
        val bodyCy = h / 2f          // gray body + colored dot centered → the dot IS the anchor point
        val bodyR = w * 0.32f        // gray teardrop body radius
        val dotR = w * 0.27f         // colored dot (gray shows as a thin ring + the point below)
        val tipY = h - 4f            // teardrop point near the bottom
        // Teardrop = gray body circle unioned with a triangle down to the point (tangent sides).
        val d = tipY - bodyCy
        val sin = (bodyR / d).coerceAtMost(0.985f)
        val cos = kotlin.math.sqrt(1f - sin * sin)
        val teardrop = Path().apply {
            addCircle(cx, bodyCy, bodyR, Path.Direction.CW)
            op(
                Path().apply {
                    moveTo(cx - bodyR * sin, bodyCy + bodyR * cos)
                    lineTo(cx, tipY)
                    lineTo(cx + bodyR * sin, bodyCy + bodyR * cos)
                    close()
                },
                Path.Op.UNION,
            )
        }
        // Soft drop shadow (teardrop, nudged down a hair, blurred).
        canvas.save()
        canvas.translate(0f, w * 0.02f)
        canvas.drawPath(teardrop, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x40000000
            maskFilter = BlurMaskFilter(w * 0.05f, BlurMaskFilter.Blur.NORMAL)
        })
        canvas.restore()
        // Gray teardrop backing.
        canvas.drawPath(teardrop, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = backing(onImagery) })
        // Category-colored dot.
        canvas.drawCircle(cx, bodyCy, dotR, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(colorHex) })
        // White Material glyph centered on the dot.
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf
            color = Color.WHITE
            textSize = w * 0.32f
            textAlign = Paint.Align.CENTER
        }
        val glyph = String(Character.toChars(codepoint))
        val fm = text.fontMetrics
        canvas.drawText(glyph, cx, bodyCy - (fm.ascent + fm.descent) / 2f, text)
        return bmp
    }
}
