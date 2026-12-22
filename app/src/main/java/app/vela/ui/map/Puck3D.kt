package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** A nav icon model, drawn every frame from the camera's tilt and the heading relative to the camera. */
internal interface PuckModel {
    /**
     * Draw centered on ([cx], [cy]) (the ground point under the model), [sizePx] across, facing
     * [headingDeg] clockwise from screen-up, seen at [tiltDeg] from straight down.
     */
    fun draw(canvas: Canvas, cx: Float, cy: Float, sizePx: Float, headingDeg: Float, tiltDeg: Float)

    /** [draw] for a still (Settings, the picker): leaves alone what [draw] keeps for the live icon. */
    fun drawStill(canvas: Canvas, cx: Float, cy: Float, sizePx: Float, headingDeg: Float, tiltDeg: Float) =
        draw(canvas, cx, cy, sizePx, headingDeg, tiltDeg)
}

/** The box the 3D drive view's car is drawn in, dp. */
internal const val DRIVE_CAR_DP = 88f

/**
 * The car, UFO and pirate ship as small 3D meshes, so on a tilted nav map they stand on the road
 * instead of lying on it like a sticker. The default arrow stays flat (Google's does too); the duck
 * is [SmoothDuck]. Model space: x right, y forward, z up, roughly unit sized. Rendering is
 * orthographic with painter's-order faces (sorted by depth, back faces culled) and one fixed light,
 * drawn with a reused Path and Paint so a frame allocates nothing.
 */
internal class PuckMesh(private val faces: List<Face>, private val ambient: Float = 0.52f) : PuckModel {
    class Face(val pts: FloatArray, val color: Int, val doubleSided: Boolean, val nx: Float, val ny: Float, val nz: Float)

    /** Largest distance of any vertex from the model's ground center, for fitting to a size. */
    val radius: Float = faces.maxOf { f ->
        var m = 0f
        var i = 0
        while (i < f.pts.size) { m = max(m, sqrt(f.pts[i] * f.pts[i] + f.pts[i + 1] * f.pts[i + 1] + f.pts[i + 2] * f.pts[i + 2])); i += 3 }
        m
    }
    /** Footprint radius (x/y only), for the ground shadow. */
    private val footprint: Float = faces.maxOf { f ->
        var m = 0f
        var i = 0
        while (i < f.pts.size) { m = max(m, sqrt(f.pts[i] * f.pts[i] + f.pts[i + 1] * f.pts[i + 1])); i += 3 }
        m
    }

    private val order = IntArray(faces.size)
    private val depth = FloatArray(faces.size)
    private val visible = BooleanArray(faces.size)
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE // the thin stroke closes the anti-aliasing seams between faces
        strokeWidth = 1f
        strokeJoin = Paint.Join.ROUND
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = ShadowShader()

    override fun draw(canvas: Canvas, cx: Float, cy: Float, sizePx: Float, headingDeg: Float, tiltDeg: Float) {
        val s = sizePx * 0.46f / radius
        val psi = Math.toRadians(headingDeg.toDouble())
        val th = Math.toRadians(tiltDeg.coerceIn(0f, 80f).toDouble())
        val cp = cos(psi).toFloat(); val sp = sin(psi).toFloat()
        val ct = cos(th).toFloat(); val st = sin(th).toFloat()
        // Ground shadow: a soft disc under the footprint, flattened by the tilt like the road.
        val r = footprint * s * 1.05f
        if (r > 1f) {
            shadowPaint.shader = shadow.at(cx, cy, r)
            canvas.save()
            canvas.scale(1f, ct.coerceAtLeast(0.2f), cx, cy)
            canvas.drawCircle(cx, cy, r, shadowPaint)
            canvas.restore()
        }
        // Light fixed to the map (sun up and to the right), toward-camera vector for culling.
        val lx = 0.35f; val ly = 0.45f; val lz = 0.82f
        val camY = -st; val camZ = ct
        var n = 0
        for (k in faces.indices) {
            val f = faces[k]
            val nxr = f.nx * cp + f.ny * sp
            val nyr = -f.nx * sp + f.ny * cp
            val facing = nyr * camY + f.nz * camZ
            visible[k] = f.doubleSided || facing > 0.01f
            if (!visible[k]) continue
            var d = 0f
            var i = 0
            while (i < f.pts.size) {
                val y = -f.pts[i] * sp + f.pts[i + 1] * cp
                d += y * camY + f.pts[i + 2] * camZ
                i += 3
            }
            depth[k] = d / (f.pts.size / 3)
            order[n++] = k
            // Shade now, while the rotated normal is at hand: flat, with a floor so shadowed
            // sides stay colored.
            val lit = (nxr * lx + nyr * ly + f.nz * lz).let { if (f.doubleSided) kotlin.math.abs(it) else max(0f, it) }
            shades[k] = ambient + (1f - ambient) * lit
        }
        // Painter's order: far faces first (insertion sort; a few hundred faces, mostly in order).
        for (a in 1 until n) {
            val key = order[a]; var b = a - 1
            while (b >= 0 && depth[order[b]] > depth[key]) { order[b + 1] = order[b]; b-- }
            order[b + 1] = key
        }
        for (o in 0 until n) {
            val f = faces[order[o]]
            path.reset()
            var i = 0
            while (i < f.pts.size) {
                val x = f.pts[i] * cp + f.pts[i + 1] * sp
                val y = -f.pts[i] * sp + f.pts[i + 1] * cp
                val z = f.pts[i + 2]
                val px = cx + x * s
                val py = cy - (y * ct + z * st) * s
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                i += 3
            }
            path.close()
            paint.color = shade(f.color, shades[order[o]])
            canvas.drawPath(path, paint)
        }
    }

    private val shades = FloatArray(faces.size)

    companion object {
        /** The step the live icon's heading and tilt are drawn in, so a still model is not redrawn. */
        const val STEP_DEG = 0.25f

        fun step(deg: Float): Float = Math.round(deg / STEP_DEG) * STEP_DEG
    }

    private fun shade(c: Int, k: Float): Int {
        val r = ((c shr 16 and 0xff) * k).toInt().coerceIn(0, 255)
        val g = ((c shr 8 and 0xff) * k).toInt().coerceIn(0, 255)
        val b = ((c and 0xff) * k).toInt().coerceIn(0, 255)
        return (c and 0xff000000.toInt()) or (r shl 16) or (g shl 8) or b
    }
}

/** Builds the four models. Faces get outward normals from their part's center, so every builder
 *  can list vertices in any winding. */
internal object PuckModels {
    private class Builder {
        val faces = mutableListOf<PuckMesh.Face>()
        fun face(pts: List<FloatArray>, color: Int, center: FloatArray, doubleSided: Boolean = false) {
            val a = pts[0]; val b = pts[1]; val c = pts[2]
            var nx = (b[1] - a[1]) * (c[2] - a[2]) - (b[2] - a[2]) * (c[1] - a[1])
            var ny = (b[2] - a[2]) * (c[0] - a[0]) - (b[0] - a[0]) * (c[2] - a[2])
            var nz = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])
            val len = sqrt(nx * nx + ny * ny + nz * nz)
            if (len < 1e-6f) return
            nx /= len; ny /= len; nz /= len
            val mx = pts.sumOf { it[0].toDouble() }.toFloat() / pts.size
            val my = pts.sumOf { it[1].toDouble() }.toFloat() / pts.size
            val mz = pts.sumOf { it[2].toDouble() }.toFloat() / pts.size
            if ((mx - center[0]) * nx + (my - center[1]) * ny + (mz - center[2]) * nz < 0f) { nx = -nx; ny = -ny; nz = -nz }
            val flat = FloatArray(pts.size * 3)
            pts.forEachIndexed { i, p -> flat[i * 3] = p[0]; flat[i * 3 + 1] = p[1]; flat[i * 3 + 2] = p[2] }
            faces += PuckMesh.Face(flat, color, doubleSided, nx, ny, nz)
        }

        /** A solid between two rings of the same vertex count: side quads plus both caps. */
        fun loft(a: List<FloatArray>, b: List<FloatArray>, color: Int, sideColors: List<Int>? = null, topColor: Int = color, capBottom: Boolean = true) {
            val all = a + b
            val center = floatArrayOf(all.map { it[0] }.average().toFloat(), all.map { it[1] }.average().toFloat(), all.map { it[2] }.average().toFloat())
            for (i in a.indices) {
                val j = (i + 1) % a.size
                face(listOf(a[i], a[j], b[j], b[i]), sideColors?.getOrNull(i) ?: color, center)
            }
            face(b, topColor, center)
            if (capBottom) face(a, color, center)
        }

        fun box(x0: Float, x1: Float, y0: Float, y1: Float, z0: Float, z1: Float, color: Int) =
            loft(rect(x0, x1, y0, y1, z0), rect(x0, x1, y0, y1, z1), color)

        /** A surface of revolution about the z axis from a (radius, z) profile. */
        fun revolve(profile: List<Pair<Float, Float>>, segments: Int, color: Int, oy: Float = 0f, oz: Float = 0f) {
            val center = floatArrayOf(0f, oy, profile.map { it.second }.average().toFloat() + oz)
            for (p in 0 until profile.size - 1) {
                val (r0, z0) = profile[p]; val (r1, z1) = profile[p + 1]
                for (s in 0 until segments) {
                    val a0 = 2.0 * Math.PI * s / segments; val a1 = 2.0 * Math.PI * (s + 1) / segments
                    fun pt(r: Float, z: Float, a: Double) = floatArrayOf((r * cos(a)).toFloat(), oy + (r * sin(a)).toFloat(), z + oz)
                    val quad = mutableListOf(pt(r0, z0, a0), pt(r0, z0, a1), pt(r1, z1, a1), pt(r1, z1, a0))
                    if (r0 < 1e-4f) quad.removeAt(1) else if (r1 < 1e-4f) quad.removeAt(3)
                    face(quad, color, center)
                }
            }
        }

        fun ellipsoid(cx: Float, cy: Float, cz: Float, rx: Float, ry: Float, rz: Float, color: Int, slices: Int = 10, stacks: Int = 6) {
            val center = floatArrayOf(cx, cy, cz)
            for (i in 0 until stacks) {
                val t0 = Math.PI * i / stacks - Math.PI / 2; val t1 = Math.PI * (i + 1) / stacks - Math.PI / 2
                for (j in 0 until slices) {
                    val p0 = 2 * Math.PI * j / slices; val p1 = 2 * Math.PI * (j + 1) / slices
                    fun pt(t: Double, p: Double) = floatArrayOf(
                        cx + rx * (cos(t) * cos(p)).toFloat(), cy + ry * (cos(t) * sin(p)).toFloat(), cz + rz * sin(t).toFloat(),
                    )
                    val quad = mutableListOf(pt(t0, p0), pt(t0, p1), pt(t1, p1), pt(t1, p0))
                    if (i == 0) quad.removeAt(1) else if (i == stacks - 1) quad.removeAt(3)
                    face(quad, color, center)
                }
            }
        }

        fun quad(pts: List<FloatArray>, color: Int) = face(pts, color, floatArrayOf(0f, 0f, -10f), doubleSided = true)

        fun build(ambient: Float = 0.52f) = PuckMesh(faces, ambient)
    }

    private fun rect(x0: Float, x1: Float, y0: Float, y1: Float, z: Float) =
        listOf(floatArrayOf(x0, y0, z), floatArrayOf(x1, y0, z), floatArrayOf(x1, y1, z), floatArrayOf(x0, y1, z))

    private fun ring(xy: List<Pair<Float, Float>>, z: Float) = xy.map { floatArrayOf(it.first, it.second, z) }

    private fun c(hex: String) = android.graphics.Color.parseColor(hex)

    private val cache = HashMap<String, PuckModel>()

    /** The 3D drive view's car: a small white hatchback seen from behind, lit softly so its sides stay light. */
    fun driveCar(): PuckModel = cache.getOrPut("drive-car") { buildDriveCar() }

    private fun buildDriveCar(): PuckMesh = Builder().apply {
        val white = c("#F5F7FA"); val glass = c("#3E6A8C"); val black = c("#16181B"); val tire = c("#202225")
        for (y in listOf(0.56f, -0.58f)) {
            box(-0.47f, -0.37f, y - 0.17f, y + 0.17f, 0f, 0.28f, tire)
            box(0.37f, 0.47f, y - 0.17f, y + 0.17f, 0f, 0.28f, tire)
        }
        // Lower body with chamfered corners, then a rounded shoulder.
        val o = listOf(-0.40f to -0.98f, 0.40f to -0.98f, 0.48f to -0.86f, 0.48f to 0.74f, 0.40f to 0.96f, -0.40f to 0.96f, -0.48f to 0.74f, -0.48f to -0.86f)
        val shoulder = o.map { (x, y) -> x * 0.94f to y * 0.97f }
        loft(ring(o, 0.10f), ring(o, 0.38f), white, capBottom = true)
        loft(ring(o, 0.38f), ring(shoulder, 0.47f), white, capBottom = false)
        // Cabin: tinted glass all round, a white roof.
        val cabBase = ring(listOf(-0.42f to -0.82f, 0.42f to -0.82f, 0.42f to 0.30f, -0.42f to 0.30f), 0.47f)
        val roof = ring(listOf(-0.35f to -0.64f, 0.35f to -0.64f, 0.35f to 0.04f, -0.35f to 0.04f), 0.77f)
        loft(cabBase, roof, glass, topColor = white, capBottom = false)
        // Spoiler over the rear window.
        box(-0.37f, 0.37f, -0.70f, -0.60f, 0.75f, 0.81f, black)
        // The black band across the tail with two round taillights.
        face(listOf(
            floatArrayOf(-0.38f, -0.99f, 0.22f), floatArrayOf(0.38f, -0.99f, 0.22f),
            floatArrayOf(0.38f, -0.99f, 0.36f), floatArrayOf(-0.38f, -0.99f, 0.36f),
        ), black, floatArrayOf(0f, 0f, 0.3f))
        for (x in listOf(-0.27f, 0.27f)) {
            val disc = (0 until 8).map { k ->
                val a = Math.PI * 2 * k / 8
                floatArrayOf(x + 0.065f * cos(a).toFloat(), -1.0f, 0.29f + 0.065f * sin(a).toFloat())
            }
            face(disc, c("#E53935"), floatArrayOf(x, 0f, 0.29f))
        }
        // Headlights and mirrors.
        box(-0.34f, -0.18f, 0.955f, 0.975f, 0.28f, 0.34f, c("#FFF6D8"))
        box(0.18f, 0.34f, 0.955f, 0.975f, 0.28f, 0.34f, c("#FFF6D8"))
        box(0.46f, 0.56f, 0.18f, 0.28f, 0.46f, 0.54f, black)
        box(-0.56f, -0.46f, 0.18f, 0.28f, 0.46f, 0.54f, black)
    }.build(ambient = 0.74f)

    /** The model for a shape, or null for the flat arrow. */
    fun forShape(shape: String, carColor: String): PuckModel? = when (shape) {
        app.vela.ui.PuckStyle.SHAPE_CAR -> cache.getOrPut("car/$carColor") { car(carColor) }
        app.vela.ui.PuckStyle.SHAPE_UFO -> cache.getOrPut("ufo") { ufo() }
        app.vela.ui.PuckStyle.SHAPE_SHIP -> cache.getOrPut("ship") { ship() }
        app.vela.ui.PuckStyle.SHAPE_DUCK -> cache.getOrPut("duck") { SmoothDuck() }
        else -> null
    }

    /** A model of its own for a second screen (the car's map), or null for the flat arrow: the
     *  duck keeps the last render at one size, and the phone's and the car's sizes differ. */
    fun create(shape: String, carColor: String): PuckModel? = when (shape) {
        app.vela.ui.PuckStyle.SHAPE_CAR -> car(carColor)
        app.vela.ui.PuckStyle.SHAPE_UFO -> ufo()
        app.vela.ui.PuckStyle.SHAPE_SHIP -> ship()
        app.vela.ui.PuckStyle.SHAPE_DUCK -> SmoothDuck()
        else -> null
    }

    fun carBody(colorName: String) = c(
        when (colorName) {
            "blue" -> "#1a46e5"
            "white" -> "#F4F5F7"
            "green" -> "#1E9E5A"
            "yellow" -> "#F2C230"
            else -> "#D93025"
        },
    )

    private fun car(colorName: String): PuckMesh = Builder().apply {
        val body = carBody(colorName)
        val glass = c("#2B3440")
        val tire = c("#1B1B1B")
        // Wheels first (they sit partly inside the body; the depth sort keeps the body over them).
        for (y in listOf(0.55f, -0.6f)) {
            box(-0.49f, -0.37f, y - 0.19f, y + 0.19f, 0f, 0.32f, tire)
            box(0.37f, 0.49f, y - 0.19f, y + 0.19f, 0f, 0.32f, tire)
        }
        // Lower body: rounded nose, square tail, a slightly lower hood line than the flanks.
        val outline = listOf(-0.45f to -0.96f, 0.45f to -0.96f, 0.45f to 0.78f, 0.36f to 0.98f, -0.36f to 0.98f, -0.45f to 0.78f)
        loft(ring(outline, 0.12f), ring(outline, 0.44f), body)
        // Cabin: glass sides and windshield, body-colored roof.
        val cabBottom = ring(listOf(-0.40f to -0.64f, 0.40f to -0.64f, 0.40f to 0.28f, -0.40f to 0.28f), 0.44f)
        val cabTop = ring(listOf(-0.33f to -0.46f, 0.33f to -0.46f, 0.33f to 0.10f, -0.33f to 0.10f), 0.74f)
        loft(cabBottom, cabTop, glass, topColor = body, capBottom = false)
        // Headlights and taillights.
        box(-0.33f, -0.16f, 0.955f, 0.995f, 0.30f, 0.38f, c("#FFF6C8"))
        box(0.16f, 0.33f, 0.955f, 0.995f, 0.30f, 0.38f, c("#FFF6C8"))
        box(-0.40f, -0.22f, -0.99f, -0.95f, 0.30f, 0.38f, c("#C62828"))
        box(0.22f, 0.40f, -0.99f, -0.95f, 0.30f, 0.38f, c("#C62828"))
    }.build()

    private fun ufo(): PuckMesh = Builder().apply {
        val hover = 0.28f
        // Saucer hull, then the glass dome, then rim lights with a yellow one at the front.
        revolve(listOf(0f to 0.10f, 0.50f to 0.14f, 0.98f to 0.32f, 0.96f to 0.40f, 0.55f to 0.52f, 0.36f to 0.56f), 20, c("#9AA3AD"), oz = hover)
        revolve(listOf(0.36f to 0.56f, 0.32f to 0.72f, 0.20f to 0.85f, 0f to 0.90f), 16, c("#8FE3FF"), oz = hover)
        for (i in 0 until 8) {
            val a = Math.PI / 2 + 2 * Math.PI * i / 8
            val x = (0.93f * cos(a)).toFloat(); val y = (0.93f * sin(a)).toFloat()
            val col = if (i == 0) c("#FFE066") else if (i % 2 == 0) c("#4FC3F7") else c("#FF8A80")
            box(x - 0.06f, x + 0.06f, y - 0.06f, y + 0.06f, 0.33f + hover, 0.43f + hover, col)
        }
        // A little green passenger under the dome.
        ellipsoid(0f, 0f, 0.66f + hover, 0.14f, 0.14f, 0.13f, c("#7ED957"), slices = 8, stacks = 5)
    }.build()

    private fun ship(): PuckMesh = Builder().apply {
        val hullOutline = listOf(0f to 1.0f, 0.30f to 0.55f, 0.36f to 0.0f, 0.33f to -0.70f, 0.26f to -0.95f, -0.26f to -0.95f, -0.33f to -0.70f, -0.36f to 0.0f, -0.30f to 0.55f)
        val keel = hullOutline.map { (x, y) -> x * 0.55f to y * 0.88f }
        loft(ring(keel, 0.02f), ring(hullOutline, 0.40f), c("#8B5A2B"), topColor = c("#C08A55"))
        box(-0.26f, 0.26f, -0.93f, -0.58f, 0.40f, 0.62f, c("#6D4322")) // stern castle
        val mast = c("#4E3118")
        for (y in listOf(0.32f, -0.22f)) {
            box(-0.03f, 0.03f, y - 0.03f, y + 0.03f, 0.40f, 1.45f, mast)
            quad(listOf(floatArrayOf(-0.46f, y + 0.05f, 0.70f), floatArrayOf(0.46f, y + 0.05f, 0.70f), floatArrayOf(0.40f, y + 0.09f, 1.30f), floatArrayOf(-0.40f, y + 0.09f, 1.30f)), c("#F4EAD5"))
        }
        quad(listOf(floatArrayOf(0.03f, 0.32f, 1.30f), floatArrayOf(0.30f, 0.32f, 1.30f), floatArrayOf(0.30f, 0.32f, 1.45f), floatArrayOf(0.03f, 0.32f, 1.45f)), c("#1B1B1B"))
    }.build()
}

/** A still of the model for Settings: three-quarter view at a nav-like tilt. */
internal fun puck3DPreviewBitmap(model: PuckModel, sizePx: Int): Bitmap {
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    model.drawStill(Canvas(bmp), sizePx / 2f, sizePx * 0.58f, sizePx * 0.9f, 25f, 50f)
    return bmp
}

/**
 * The rubber duck, smooth and glossy ([DuckRender] ray casts it per pixel). A render takes 7 to
 * 9 ms at 202 px on a Pixel 4a, too long for the main thread in a turn, so the live icon renders
 * on a worker thread when the heading or tilt moves half a degree, and the frame shows the last
 * finished render (one render behind, about 10 ms). The main thread only copies pixels into its
 * bitmap. The first frame, and a new size, render inline so the icon is never blank.
 */
internal class SmoothDuck : PuckModel {
    private class Job(val n: Int, val heading: Float, val tilt: Float)
    private class Done(val n: Int, val heading: Float, val tilt: Float, val px: IntArray)

    // Main thread.
    private var bmp: Bitmap? = null
    private var bmpHeading = Float.NaN
    private var bmpTilt = Float.NaN
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowShader = ShadowShader()
    /** Read in [draw] so a finished render redraws the overlay. */
    private val landed = androidx.compose.runtime.mutableIntStateOf(0)

    /** Called on the main thread when a render lands, for a screen outside Compose (the car's map),
     *  which draws again only when told. */
    var onLanded: (() -> Unit)? = null

    // Shared with the worker.
    private val lock = Any()
    private var running = false
    private var next: Job? = null
    private val done = java.util.concurrent.atomic.AtomicReference<Done?>(null)
    private var workerIds = IntArray(0) // worker thread only

    override fun draw(canvas: Canvas, cx: Float, cy: Float, sizePx: Float, headingDeg: Float, tiltDeg: Float) {
        landed.intValue
        val n = sizePx.toInt().coerceAtLeast(8)
        val h = Math.round(((headingDeg % 360f) + 360f) % 360f * 2f) / 2f
        val t = Math.round(tiltDeg.coerceIn(0f, 80f) * 2f) / 2f
        shadow(canvas, cx, cy, n, t)
        var b = bmp
        done.getAndSet(null)?.let { d ->
            if (b != null && b.width == d.n) {
                b.setPixels(d.px, 0, d.n, 0, 0, d.n, d.n)
                bmpHeading = d.heading; bmpTilt = d.tilt
            }
        }
        if (b == null || b.width != n) {
            b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).also { bmp = it }
            b.setPixels(DuckRender.render(n, n, n / 2f, n / 2f, scale(n), h, t), 0, n, 0, 0, n, n)
            bmpHeading = h; bmpTilt = t
        } else if (h != bmpHeading || t != bmpTilt) {
            request(Job(n, h, t))
        }
        canvas.drawBitmap(b, cx - n / 2f, cy - n / 2f, paint)
    }

    private fun request(j: Job) {
        synchronized(lock) {
            next = j
            if (running) return
            running = true
        }
        WORKER.execute(::work)
    }

    /** Renders the newest request until none is left; older ones are skipped. */
    private fun work() {
        while (true) {
            val j = synchronized(lock) {
                val x = next
                next = null
                if (x == null) { running = false; return }
                x
            }
            if (workerIds.size != j.n * j.n) workerIds = IntArray(j.n * j.n)
            val px = DuckRender.render(j.n, j.n, j.n / 2f, j.n / 2f, scale(j.n), j.heading, j.tilt, IntArray(j.n * j.n), workerIds)
            done.set(Done(j.n, j.heading, j.tilt, px))
            MAIN.post { landed.intValue++; onLanded?.invoke() }
        }
    }

    override fun drawStill(canvas: Canvas, cx: Float, cy: Float, sizePx: Float, headingDeg: Float, tiltDeg: Float) {
        val n = sizePx.toInt().coerceAtLeast(8)
        shadow(canvas, cx, cy, n, tiltDeg)
        val px = DuckRender.render(n, n, n / 2f, n / 2f, scale(n), headingDeg, tiltDeg)
        canvas.drawBitmap(Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888), cx - n / 2f, cy - n / 2f, paint)
    }

    private fun scale(n: Int) = n * 0.46f / DuckRender.radius

    /** A soft disc under the duck, flattened by the tilt like the road (as [PuckMesh] draws it). */
    private fun shadow(canvas: Canvas, cx: Float, cy: Float, n: Int, tiltDeg: Float) {
        val r = DuckRender.FOOTPRINT * scale(n) * 1.05f
        shadowPaint.shader = shadowShader.at(cx, cy, r)
        canvas.save()
        canvas.scale(1f, cos(Math.toRadians(tiltDeg.toDouble())).toFloat().coerceAtLeast(0.2f), cx, cy)
        canvas.drawCircle(cx, cy, r, shadowPaint)
        canvas.restore()
    }

    companion object {
        private val WORKER = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "VelaDuck").apply { isDaemon = true } }
        private val MAIN = android.os.Handler(android.os.Looper.getMainLooper())

        /** The duck seen from straight above, nose up, for the flat icon (map symbol, notification,
         *  car screen): [sizePx] square, larger in its square than the live icon, which leaves
         *  room for the tilted view. */
        fun flat(sizePx: Int): Bitmap {
            val px = DuckRender.render(sizePx, sizePx, sizePx / 2f, sizePx / 2f, sizePx * 0.56f / DuckRender.radius, 0f, 0f)
            return Bitmap.createBitmap(px, sizePx, sizePx, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
        }
    }
}

/** The soft ground shadow under a 3D icon, built once per center and radius: the overlay draws the
 *  icon every frame the heading or tilt changes, and a new gradient each time was an allocation a
 *  frame. */
internal class ShadowShader {
    private var shader: RadialGradient? = null
    private var cx = Float.NaN
    private var cy = Float.NaN
    private var r = Float.NaN

    fun at(cx: Float, cy: Float, r: Float): RadialGradient {
        shader?.let { if (cx == this.cx && cy == this.cy && r == this.r) return it }
        this.cx = cx; this.cy = cy; this.r = r
        return RadialGradient(
            cx, cy, r, intArrayOf(0x55000000, 0x33000000, 0x00000000), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP,
        ).also { shader = it }
    }
}
