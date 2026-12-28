package app.vela.ui.map.transit3d

/**
 * One frame for the GL thread, filled on the UI thread (three are pooled, nothing is allocated
 * per frame once the arrays have grown). Instances are 16 floats:
 * x, y (local meters), heading (radians clockwise from north), scale,
 * body r, g, b, dim (0 or 1), accent r, g, b, lamp code of the front end,
 * lamp code of the rear end, focus (0 none, 1 picked, 2 picked in Cyber), spare, spare.
 * Lamp codes: 0 off, 1 head lamps (white), 2 tail lamps (red).
 */
internal class T3Frame {
    val mvp = FloatArray(16)
    val eye = FloatArray(3)
    var width = 0
    var height = 0
    var night = false
    var density = 1f
    /** Ground shadow offset per meter of height (east, north). */
    var shadowX = 0f
    var shadowY = 0f
    var inst = Array(Transit3dPlace.MESHES) { FloatArray(16 * 8) }
    val count = IntArray(Transit3dPlace.MESHES)
    /** Seconds, for the band of light that climbs the picked vehicle in the Cyber style. */
    var timeS = 0f
    /** Instances from here to [count] are drawn faded (not on the picked line), or as dark ghosts ([cyberDim]). */
    val dimFrom = IntArray(Transit3dPlace.MESHES)
    var cyberDim = false

    var halo = false
    var haloX = 0f
    var haloY = 0f
    /** The ring's radius along the vehicle ([haloR]) and across it ([haloRy]) in meters, and the vehicle's heading in radians clockwise from north. */
    var haloR = 0f
    var haloRy = 0f
    var haloHd = 0f
    /** Margin of the ring's quad beyond its radii, meters (room for the stroke at this zoom). */
    var haloPad = 0f
    val haloRgb = FloatArray(3)

    var badgeN = 0
    /** Per badge: center x, center y (px), alpha. */
    var badgePos = FloatArray(3 * 64)
    var badgeSpec = arrayOfNulls<AtlasItem>(64)

    fun reset() {
        java.util.Arrays.fill(count, 0)
        java.util.Arrays.fill(dimFrom, 0)
        halo = false
        badgeN = 0
    }

    fun ensureInst(mesh: Int, n: Int) {
        val a = inst[mesh]
        if (a.size < n * 16) inst[mesh] = a.copyOf(Math.max(n * 16, a.size * 2))
    }

    fun ensureBadges(n: Int) {
        if (badgeSpec.size < n) {
            val m = Math.max(n, badgeSpec.size * 2)
            badgeSpec = badgeSpec.copyOf(m)
            badgePos = badgePos.copyOf(m * 3)
        }
    }
}

/** A picture the overlay's atlas holds: measured on the UI thread, drawn into the atlas once on the GL thread. Equal items share a cell. */
internal interface AtlasItem {
    val widthPx: Float
    val heightPx: Float
    /** Draws the item with its top left at ([ox], [oy]) of [c] (the atlas bitmap). */
    fun drawInto(c: android.graphics.Canvas, ox: Float, oy: Float)
}

/** A route badge's look; one per line and color, made on the UI thread (it measures itself there), drawn into the atlas on the GL thread. */
internal class BadgeSpec(val label: String, val color: Int, val textColor: Int, val big: Boolean, density: Float) : AtlasItem {
    val textPx = (if (big) 13.5f else 11f) * density
    override val heightPx = (if (big) 22f else 18f) * density
    val padPx = (if (big) 6f else 5f) * density
    val strokePx = 1.5f * density
    override val widthPx: Float

    init {
        val p = paint(textPx)
        widthPx = Math.max(heightPx, p.measureText(label) + 2 * padPx)
    }

    override fun drawInto(c: android.graphics.Canvas, ox: Float, oy: Float) {
        val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val rect = android.graphics.RectF(ox + strokePx / 2, oy + strokePx / 2, ox + widthPx - strokePx / 2, oy + heightPx - strokePx / 2)
        val r = heightPx * 0.32f
        fill.style = android.graphics.Paint.Style.FILL; fill.color = color
        c.drawRoundRect(rect, r, r, fill)
        fill.style = android.graphics.Paint.Style.STROKE; fill.strokeWidth = strokePx; fill.color = android.graphics.Color.WHITE
        c.drawRoundRect(rect, r, r, fill)
        val tp = paint(textPx)
        tp.style = android.graphics.Paint.Style.FILL
        tp.color = textColor
        val fm = tp.fontMetrics
        c.drawText(label, ox + widthPx / 2, oy + heightPx / 2 - (fm.ascent + fm.descent) / 2, tp)
    }

    companion object {
        private val tl = ThreadLocal<android.graphics.Paint>()
        fun paint(size: Float): android.graphics.Paint {
            var p = tl.get()
            if (p == null) {
                p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    textAlign = android.graphics.Paint.Align.CENTER
                }
                tl.set(p)
            }
            p.textSize = size
            return p
        }
    }
}
