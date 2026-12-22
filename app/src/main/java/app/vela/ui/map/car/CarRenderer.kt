package app.vela.ui.map.car

import android.opengl.GLES20
import android.opengl.Matrix
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** One frame's worth of what the car looks like from the map camera. */
data class CarPose(
    /** Heading relative to the camera, degrees clockwise from screen-up. */
    val headingDeg: Float,
    /** Camera pitch, degrees from straight down (MapLibre's tilt). */
    val tiltDeg: Float,
    /** On-screen length of the car in pixels. */
    val lengthPx: Float,
    /** Height of the map view in pixels: sets the eye distance, as MapLibre's camera does. */
    val mapHeightPx: Float,
    val dark: Boolean,
)

/**
 * Draws a [CarModel] with GLES 2.0 into the car view's own surface, through a perspective camera like MapLibre's (36.87 degree vertical field
 * of view, the eye 1.5 map heights from the car, pitched by the map's tilt), so the car is seen from the same place as the road under it.
 * Shading is Blinn-Phong from one key light fixed to the screen, a sky and ground hemisphere and a sky reflection, in linear light and tone
 * mapped, with a dim set for a dark map. Order per frame: the contact shadow, the light the lamps throw on the road (added to the map under
 * it), the car, a glow over each lit lamp. Wheels turn on their own centers and steer by the path's curvature ahead, and the body pitches and
 * rolls a little ([CarDynamics]). GL thread only.
 */
class CarRenderer(private val model: CarModel, private val paint: CarPaint) {
    private var prog = 0
    private var shadowProg = 0
    private var lightProg = 0
    private var haloProg = 0
    private var vbo = 0
    private var ibo = 0
    private var shadowVbo = 0
    private var lightVbo = 0
    private var haloVbo = 0

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val modelM = FloatArray(16)
    private val mvp = FloatArray(16)
    private val vp = FloatArray(16)
    private val normalM = FloatArray(9)

    // Where the beams start and the washes sit, from the model's own lamps (meters).
    private val headX = model.lamps.filter { it.material == CarModel.HEAD_L || it.material == CarModel.HEAD_R }
        .map { kotlin.math.abs(it.x) }.average().toFloat().takeIf { !it.isNaN() } ?: (model.halfWidth * 0.56f)
    private val frontY = model.halfLength
    private val rearY = -model.halfLength

    fun init() {
        prog = program(VS, FS)
        shadowProg = program(GROUND_VS, SHADOW_FS)
        lightProg = program(GROUND_VS, LIGHT_FS)
        haloProg = program(HALO_VS, HALO_FS)
        val ids = IntArray(5)
        GLES20.glGenBuffers(5, ids, 0)
        vbo = ids[0]; ibo = ids[1]; shadowVbo = ids[2]; lightVbo = ids[3]; haloVbo = ids[4]
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, model.vertices.capacity(), model.vertices, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, model.indices.capacity(), model.indices, GLES20.GL_STATIC_DRAW)
        // Shadow quad in model meters, a little past the footprint so the falloff fits.
        val sx = model.halfWidth * 1.7f
        val sy = model.halfLength * 1.35f
        upload(shadowVbo, floatArrayOf(-sx, -sy, sx, -sy, -sx, sy, sx, sy))
        // The lit ground: wide enough for the beams' spread, from behind the red wash to the beams' end.
        val lx = model.halfWidth + BEAM_REACH_M * 0.55f
        val back = rearY - 3.2f
        val ahead = frontY + BEAM_REACH_M * 1.2f
        upload(lightVbo, floatArrayOf(-lx, back, lx, back, -lx, ahead, lx, ahead))
        upload(haloVbo, floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun upload(buf: Int, a: FloatArray) {
        val fb = java.nio.ByteBuffer.allocateDirect(a.size * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().put(a)
        fb.flip()
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buf)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, a.size * 4, fb, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    /**
     * Draws one frame into a [widthPx] x [heightPx] viewport; the car's ground point is its center.
     * [glow] is the headlights' level, 0 to 1 (the view fades it in and out at dusk); the beams,
     * the tail lamps and the tail wash follow it, but the BRAKE lamps and wash do not: braking
     * reads at day too.
     */
    fun draw(pose: CarPose, lights: CarLights, glow: Float, widthPx: Int, heightPx: Int) {
        GLES20.glViewport(0, 0, widthPx, heightPx)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        // Camera, in screen pixels: the eye sits D from the car along the map camera's line of
        // sight, and a focal length of D maps one pixel at the car to one pixel on screen.
        val d = (0.5f * pose.mapHeightPx / tan(FOV_Y / 2.0)).toFloat().coerceAtLeast(400f)
        val th = Math.toRadians(pose.tiltDeg.coerceIn(0f, 85f).toDouble())
        val ey = (-d * sin(th)).toFloat()
        val ez = (d * cos(th)).toFloat()
        val upY = cos(th).toFloat()
        val upZ = sin(th).toFloat()
        Matrix.setLookAtM(view, 0, 0f, ey, ez, 0f, 0f, 0f, 0f, upY, upZ)
        val scale = pose.lengthPx / model.length
        // Deep enough for the beams' far end, not only the car.
        val reach = (model.length * scale).coerceAtLeast(50f) * 4f
        val near = (d - reach).coerceAtLeast(1f)
        val far = d + reach
        val hw = widthPx / 2f * near / d
        val hh = heightPx / 2f * near / d
        Matrix.frustumM(proj, 0, -hw, hw, -hh, hh, near, far)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)

        // Model: meters -> pixels, turned clockwise by the heading, then the suspension
        // (braking dips the nose, a turn leans the body out, up to 2 degrees).
        val anim = CarDynamics.poll(android.os.SystemClock.uptimeMillis(), model.wheels.tireR, model.wheels.wheelbase)
        Matrix.setIdentityM(modelM, 0)
        Matrix.rotateM(modelM, 0, -pose.headingDeg, 0f, 0f, 1f)
        Matrix.rotateM(modelM, 0, Math.toDegrees(anim.pitch.toDouble()).toFloat(), 1f, 0f, 0f)
        Matrix.rotateM(modelM, 0, Math.toDegrees(anim.roll.toDouble()).toFloat(), 0f, 1f, 0f)
        Matrix.scaleM(modelM, 0, scale, scale, scale)
        Matrix.multiplyMM(mvp, 0, vp, 0, modelM, 0)
        val c = cos(Math.toRadians(-pose.headingDeg.toDouble())).toFloat()
        val s = sin(Math.toRadians(-pose.headingDeg.toDouble())).toFloat()
        // Column-major rotation about z, for the lamp halo facing test below.
        // Normals come from the model matrix itself (rotations plus one uniform scale, pitch
        // and roll included): its columns over the scale are the rotation.
        normalM[0] = modelM[0] / scale; normalM[1] = modelM[1] / scale; normalM[2] = modelM[2] / scale
        normalM[3] = modelM[4] / scale; normalM[4] = modelM[5] / scale; normalM[5] = modelM[6] / scale
        normalM[6] = modelM[8] / scale; normalM[7] = modelM[9] / scale; normalM[8] = modelM[10] / scale

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA) // premultiplied
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)

        // Contact shadow first, no depth write, so the tires sit in it.
        GLES20.glUseProgram(shadowProg)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(shadowProg, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(shadowProg, "uBox"), model.halfWidth * 0.92f, model.halfLength * 0.96f, 0.35f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(shadowProg, "uStrength"), if (pose.dark) 0.62f else 0.5f)
        drawQuad(shadowProg, shadowVbo)

        val g = glow.coerceIn(0f, 1f)
        val brake = if (lights.brake) 1f else 0f
        // The road light: added to the map under it (alpha stays 0, so the composite is dst + src
        // and the lane paint shows through brighter), and none under the car. The tail wash
        // follows the headlights, but the BRAKE wash does not: a day stop must throw red behind
        // the car too, when the glow is 0.
        val rear = (TAIL_WASH * g + BRAKE_WASH * brake)
        if (g > 0f || rear > 0f) {
            GLES20.glBlendFuncSeparate(GLES20.GL_ONE, GLES20.GL_ONE, GLES20.GL_ZERO, GLES20.GL_ONE)
            GLES20.glUseProgram(lightProg)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(lightProg, "uMvp"), 1, false, mvp, 0)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(lightProg, "uHead"), headX, frontY, BEAM_LEVEL * g, BEAM_REACH_M)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(lightProg, "uRear"), rearY, rear, 1f + 0.45f * brake, model.halfWidth * 1.15f)
            GLES20.glUniform3f(GLES20.glGetUniformLocation(lightProg, "uBox"), model.halfWidth * 0.92f, model.halfLength * 0.96f, 0.35f)
            GLES20.glUniform3f(GLES20.glGetUniformLocation(lightProg, "uView"), widthPx.toFloat(), heightPx.toFloat(), EDGE_FADE_PX)
            drawQuad(lightProg, lightVbo)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        }

        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDepthMask(true)
        GLES20.glUseProgram(prog)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uModel"), 1, false, modelM, 0)
        GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(prog, "uNormal"), 1, false, normalM, 0)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uEye"), 0f, ey, ez)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uLight"), LIGHT[0], LIGHT[1], LIGHT[2])
        val set = if (pose.dark) NIGHT_SET else DAY_SET
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uKey"), set[0], set[1], set[2])
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uSky"), set[3], set[4], set[5])
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uGround"), set[6], set[7], set[8])
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uHeight"), model.height, set[9])
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uHalf"), model.halfWidth, model.halfLength)
        val w = model.wheels
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uWheelC"), w.trackHalf, w.frontY, w.rearY, w.centerZ)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uRearTrack"), w.rearTrackHalf)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uSpin"), anim.spin)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uSteer"), -anim.steer)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uEnv"), anim.dist % 84f, if (pose.dark) 1f else 0f)
        val uBase = GLES20.glGetUniformLocation(prog, "uBase")
        val uSpec = GLES20.glGetUniformLocation(prog, "uSpec")
        val uEmis = GLES20.glGetUniformLocation(prog, "uEmis")
        val uWheel = GLES20.glGetUniformLocation(prog, "uWheel")
        val uMatFX = GLES20.glGetUniformLocation(prog, "uMatFX")
        val uFlake = GLES20.glGetUniformLocation(prog, "uFlake")
        val aPos = GLES20.glGetAttribLocation(prog, "aPos")
        val aNrm = GLES20.glGetAttribLocation(prog, "aNrm")
        val aWheel = GLES20.glGetAttribLocation(prog, "aWheel")
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aNrm)
        if (aWheel >= 0) GLES20.glEnableVertexAttribArray(aWheel)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, CarModel.STRIDE, 0)
        GLES20.glVertexAttribPointer(aNrm, 3, GLES20.GL_BYTE, true, CarModel.STRIDE, 12)
        if (aWheel >= 0) GLES20.glVertexAttribPointer(aWheel, 1, GLES20.GL_BYTE, false, CarModel.STRIDE, 15)
        for (p in model.parts) {
            val m = MATERIALS.getOrNull(p.material) ?: MATERIALS[CarModel.TRIM]
            if (p.material == CarModel.PAINT) {
                GLES20.glUniform3f(uBase, paint.base[0], paint.base[1], paint.base[2])
                GLES20.glUniform4f(uSpec, paint.spec[0], paint.spec[1], paint.spec[2], 0f)
                GLES20.glUniform4f(uFlake, paint.flake[0], paint.flake[1], paint.flake[2], paint.flakeAmount)
            } else {
                GLES20.glUniform3f(uBase, m[0], m[1], m[2])
                GLES20.glUniform4f(uSpec, m[3], m[4], m[5], 0f)
                GLES20.glUniform4f(uFlake, 0f, 0f, 0f, 0f)
            }
            val e: FloatArray? = when (p.material) {
                CarModel.HEAD_L, CarModel.HEAD_R -> if (g > 0f) HEAD_ON else null
                CarModel.TAIL_L, CarModel.TAIL_R -> when {
                    lights.brake -> BRAKE_ON
                    g > 0f -> TAIL_ON
                    else -> null
                }
                else -> null
            }
            // A lamp lens fades with the headlights; the brake lamps are on or off.
            val ea = when {
                e == null -> 0f
                p.material == CarModel.HEAD_L || p.material == CarModel.HEAD_R -> g
                (p.material == CarModel.TAIL_L || p.material == CarModel.TAIL_R) && !lights.brake -> g
                else -> 1f
            }
            if (e != null) GLES20.glUniform4f(uEmis, e[0], e[1], e[2], ea) else GLES20.glUniform4f(uEmis, 0f, 0f, 0f, 0f)
            // The coupe carries wheel ids on every wheel piece and the front
            // calipers; its body vertices stay 0, which the shader leaves alone.
            GLES20.glUniform1f(uWheel, if (model.stampedWheels || p.material == CarModel.TIRE || p.material == CarModel.RIM) 1f else 0f)
            GLES20.glUniform4f(
                uMatFX,
                if (p.material == CarModel.GLASS) 1f else 0f,
                if (p.material == CarModel.MIRROR) 1f else 0f,
                if (p.material == CarModel.RIM || p.material == CarModel.RIM_DARK) 1f else 0f, anim.blur,
            )
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, p.indexCount, GLES20.GL_UNSIGNED_SHORT, p.firstIndex * 2)
        }
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aNrm)
        if (aWheel >= 0) GLES20.glDisableVertexAttribArray(aWheel)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)

        // A glow over each lit lamp that faces the camera, added like the road light.
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glBlendFuncSeparate(GLES20.GL_ONE, GLES20.GL_ONE, GLES20.GL_ZERO, GLES20.GL_ONE)
        GLES20.glUseProgram(haloProg)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(haloProg, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(haloProg, "uView"), widthPx.toFloat(), heightPx.toFloat(), EDGE_FADE_PX)
        val uCenter = GLES20.glGetUniformLocation(haloProg, "uCenter")
        val uSize = GLES20.glGetUniformLocation(haloProg, "uSize")
        val uColor = GLES20.glGetUniformLocation(haloProg, "uColor")
        val aCorner = GLES20.glGetAttribLocation(haloProg, "aCorner")
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, haloVbo)
        GLES20.glEnableVertexAttribArray(aCorner)
        GLES20.glVertexAttribPointer(aCorner, 2, GLES20.GL_FLOAT, false, 8, 0)
        val vl = kotlin.math.sqrt((ey * ey + ez * ez).toDouble()).toFloat()
        for (l in model.lamps) {
            val (col, level, radiusM) = when (l.material) {
                CarModel.HEAD_L, CarModel.HEAD_R -> Triple(HEAD_HALO, 0.55f * g, 0.55f)
                CarModel.TAIL_L, CarModel.TAIL_R ->
                    // The brake halo is full strength day and night (not scaled by the
                    // headlight glow): at day the lens emissive alone measured too small.
                    if (lights.brake) Triple(BRAKE_HALO, 1f, 0.75f) else Triple(TAIL_HALO, 0.6f * g, 0.45f)
                else -> continue
            }
            if (level <= 0f) continue
            // The lens normal turned by the heading, against the direction to the eye (0, ey, ez).
            val ny = s * l.nx + c * l.ny
            val f = smooth(-0.15f, 0.45f, (ny * ey + l.nz * ez) / vl)
            if (f <= 0f) continue
            val rPx = radiusM * scale
            GLES20.glUniform3f(uCenter, l.x, l.y, l.z)
            GLES20.glUniform2f(uSize, rPx * 2f / widthPx, rPx * 2f / heightPx)
            val k = level * f
            GLES20.glUniform3f(uColor, col[0] * k, col[1] * k, col[2] * k)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES20.glDisableVertexAttribArray(aCorner)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
    }

    private fun drawQuad(p: Int, buf: Int) {
        val a = GLES20.glGetAttribLocation(p, "aPos")
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buf)
        GLES20.glEnableVertexAttribArray(a)
        GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 8, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(a)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun release() {
        for (p in intArrayOf(prog, shadowProg, lightProg, haloProg)) if (p != 0) GLES20.glDeleteProgram(p)
        GLES20.glDeleteBuffers(5, intArrayOf(vbo, ibo, shadowVbo, lightVbo, haloVbo), 0)
        prog = 0; shadowProg = 0; lightProg = 0; haloProg = 0
    }

    private fun program(vs: String, fs: String): Int {
        val v = shader(GLES20.GL_VERTEX_SHADER, vs)
        val f = shader(GLES20.GL_FRAGMENT_SHADER, fs)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "car shader link: " + GLES20.glGetProgramInfoLog(p) }
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
        return p
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "car shader compile: " + GLES20.glGetShaderInfoLog(s) }
        return s
    }

    companion object {
        /** MapLibre Native's vertical field of view (radians). */
        const val FOV_Y = 0.6435011087932844

        /** How far the low beams carry past the bumper, in model meters (the car is drawn about
         *  five times life size, so this reads as some 30 to 40 m of road). */
        const val BEAM_REACH_M = 8.5f
        /** Peak added brightness of the beams and of the red wash behind (tail, extra for brake), as a fraction of white. */
        const val BEAM_LEVEL = 0.34f
        const val TAIL_WASH = 0.10f
        const val BRAKE_WASH = 0.26f
        /** Road light and glows fade out over this many pixels at the view's edge, never a seam. */
        const val EDGE_FADE_PX = 36f

        /** Key light in the screen-fixed world: from behind the camera, to its right, above. */
        private val LIGHT = floatArrayOf(0.35f, -0.55f, 0.76f).let { v ->
            val l = kotlin.math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); floatArrayOf(v[0] / l, v[1] / l, v[2] / l)
        }

        // Linear-light sets: key color, sky, ground, exposure. Night is moonlight and street glow,
        // dim enough that the white car sits in the dark map and its lamps carry it.
        private val DAY_SET = floatArrayOf(1.05f, 1.01f, 0.95f, 0.34f, 0.37f, 0.43f, 0.11f, 0.105f, 0.10f, 1.15f)
        private val NIGHT_SET = floatArrayOf(0.20f, 0.23f, 0.32f, 0.10f, 0.125f, 0.19f, 0.03f, 0.035f, 0.05f, 1.0f)

        // r, g, b (sRGB), specular strength, shininess, sky reflection; indexed by CarModel's material id.
        internal val MATERIALS = arrayOf(
            floatArrayOf(0.93f, 0.94f, 0.95f, 0.22f, 60f, 0.20f), // paint ([CarPaint] is used in its place)
            floatArrayOf(0.035f, 0.037f, 0.04f, 0.20f, 40f, 0.10f), // black trim
            floatArrayOf(0.16f, 0.16f, 0.17f, 0.12f, 20f, 0.05f), // plastic
            floatArrayOf(0.62f, 0.63f, 0.65f, 0.50f, 80f, 0.40f), // chrome / reverse lamp
            floatArrayOf(0.045f, 0.075f, 0.12f, 0.60f, 120f, 0.50f), // glass, dark cabin tint
            floatArrayOf(0.05f, 0.05f, 0.055f, 0.08f, 12f, 0.02f), // tire
            floatArrayOf(0.55f, 0.56f, 0.58f, 0.45f, 50f, 0.30f), // rim
            floatArrayOf(0.55f, 0.57f, 0.60f, 0.60f, 90f, 0.45f), // headlamp left
            floatArrayOf(0.55f, 0.57f, 0.60f, 0.60f, 90f, 0.45f), // headlamp right
            floatArrayOf(0.42f, 0.03f, 0.03f, 0.50f, 80f, 0.25f), // tail left
            floatArrayOf(0.42f, 0.03f, 0.03f, 0.50f, 80f, 0.25f), // tail right
            floatArrayOf(0.55f, 0.30f, 0.05f, 0.50f, 80f, 0.25f), // indicator left
            floatArrayOf(0.55f, 0.30f, 0.05f, 0.50f, 80f, 0.25f), // indicator right
            floatArrayOf(0.30f, 0.32f, 0.35f, 0.60f, 100f, 0.75f), // mirror glass, reflects more
            floatArrayOf(0.80f, 0.80f, 0.80f, 0.12f, 20f, 0.05f), // plate
            floatArrayOf(0.15f, 0.15f, 0.16f, 0.30f, 50f, 0.18f), // carbon
            floatArrayOf(0.80f, 0.06f, 0.05f, 0.45f, 70f, 0.20f), // brake calipers
            floatArrayOf(0.62f, 0.05f, 0.05f, 0.25f, 40f, 0.12f), // red pinstripe
            floatArrayOf(0.90f, 0.90f, 0.90f, 0.25f, 50f, 0.15f), // white lip strip
            floatArrayOf(0.16f, 0.17f, 0.18f, 0.55f, 80f, 0.35f), // gloss dark rims
        )
        private val HEAD_ON = floatArrayOf(1.0f, 0.97f, 0.88f)
        private val TAIL_ON = floatArrayOf(0.78f, 0.05f, 0.03f)
        private val BRAKE_ON = floatArrayOf(1.0f, 0.22f, 0.14f)
        private val HEAD_HALO = floatArrayOf(1.0f, 0.95f, 0.82f)
        private val TAIL_HALO = floatArrayOf(0.85f, 0.06f, 0.04f)
        private val BRAKE_HALO = floatArrayOf(1.0f, 0.12f, 0.07f)

        // Lighting runs on UNIT vectors only. The eye sits ~0.5 map heights / tan(fov/2) from the car in
        // screen pixels (about 4,400 px on a 2,960 px tall screen), so the raw eye-to-surface vector is
        // thousands long; squared inside normalize() it passes 65,504, the largest half-float, and a
        // mediump fragment shader on a GPU that runs mediump as fp16 (Adreno 540) drew the whole car as a
        // black silhouette (a NaN color).
        // So the vertex shader (highp) normalizes the view and normal vectors, the fragment shader asks
        // for highp where the GPU has it, and every pow() base is clamped to [0, 1].
        private const val VS = """
uniform mat4 uMvp;
uniform mat4 uModel;
uniform mat3 uNormal;
uniform vec3 uEye;
uniform vec4 uWheelC;
uniform float uRearTrack;
uniform float uSpin;
uniform float uSteer;
uniform float uWheel;
attribute vec3 aPos;
attribute vec3 aNrm;
attribute float aWheel;
varying vec3 vN;
varying vec3 vV;
varying vec3 vM;
void main() {
  vec3 p = aPos;
  vec3 nw = aNrm;
  if (uWheel > 0.5 && aWheel > 0.5) {
    // 1..4 = FL, FR, RL, RR; 5 / 6 = a front caliper: steers with its wheel, never spins.
    float cal = step(4.5, aWheel);
    float id = aWheel - 4.0 * cal;
    float front = 1.0 - step(2.5, id);
    float side = 1.0 - 2.0 * step(0.5, mod(id, 2.0));
    vec3 wc = vec3(mix(uRearTrack, uWheelC.x, front) * side, mix(uWheelC.z, uWheelC.y, front), uWheelC.w);
    vec3 d0 = p - wc;
    float cs = cos(uSteer * front);
    float ss = sin(uSteer * front);
    d0 = vec3(d0.x * cs - d0.y * ss, d0.x * ss + d0.y * cs, d0.z);
    nw = vec3(nw.x * cs - nw.y * ss, nw.x * ss + nw.y * cs, nw.z);
    float cp = cos(uSpin * (1.0 - cal));
    float sp = sin(uSpin * (1.0 - cal));
    d0 = vec3(d0.x, d0.y * cp - d0.z * sp, d0.y * sp + d0.z * cp);
    nw = vec3(nw.x, nw.y * cp - nw.z * sp, nw.y * sp + nw.z * cp);
    p = wc + d0;
  }
  vec4 w = uModel * vec4(p, 1.0);
  vec3 nn = uNormal * nw;
  vN = nn * inversesqrt(max(dot(nn, nn), 1e-8));
  vec3 vv = uEye - w.xyz;
  vV = vv * inversesqrt(max(dot(vv, vv), 1e-8));
  vM = aPos;
  gl_Position = uMvp * vec4(p, 1.0);
}"""

        // Linear light (sRGB squared), ACES-fitted tone map, back by a square root. A normal seen
        // edge-on is bent toward the eye, never flipped: flipping a smooth normal at the silhouette
        // shaded the rim pixels as the far side and left dark stair-steps along the sills.
        private const val FS = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform vec3 uBase;
uniform vec4 uSpec;
uniform vec4 uEmis;
uniform vec3 uLight;
uniform vec3 uKey;
uniform vec3 uSky;
uniform vec3 uGround;
uniform vec2 uHeight;
uniform vec2 uHalf;
uniform vec2 uEnv;
uniform vec4 uMatFX;
uniform vec4 uFlake;
varying vec3 vN;
varying vec3 vV;
varying vec3 vM;
vec3 unit(vec3 a) { return a * inversesqrt(max(dot(a, a), 1e-4)); }
vec3 env(vec3 r) {
  vec3 hor = uSky * 1.8;
  if (r.z > 0.0) return mix(hor, uSky * 1.1, smoothstep(0.0, 0.75, r.z));
  return mix(hor * 0.55, uGround, smoothstep(0.0, 0.3, -r.z));
}
float hash1(float n) { return fract(sin(n) * 43758.5453); }
// The street going by, for the glass and the mirrors: a soft blurred row of fronts above
// the horizon and lane dashes below it, both scrolling with the meters traveled (uEnv.x
// wraps every 84 m, a multiple of the 14 m fronts and the 6 m dashes, so never a jump),
// dimmer at night with lit windows and street-light glints. All inputs are unit vectors
// or small wrapped phases, like the rest of the lighting math.
vec3 streetEnv(vec3 r) {
  float dst = uEnv.x;
  float ngt = uEnv.y;
  if (r.z > 0.0) {
    vec3 sky = env(r);
    float az = atan(r.x, r.y);
    float ph = az * 2.8648 + dst * 0.07143;
    float id = floor(ph);
    float f = fract(ph);
    float top = 0.04 + hash1(id * 1.37 + 0.5) * 0.30;
    float inB = smoothstep(0.0, 0.06, r.z) * (1.0 - smoothstep(top * 0.8, top, r.z));
    float gap = smoothstep(0.0, 0.12, f) * (1.0 - smoothstep(0.88, 1.0, f));
    float win = step(0.55, fract(r.z * 34.0)) * step(0.4, fract(ph * 2.0 + hash1(id * 3.1) * 9.0));
    vec3 facade = mix(uSky * 1.15 + vec3(0.10), uGround * 2.2 + vec3(0.02), ngt);
    vec3 lamp = mix(vec3(1.0, 0.75, 0.42) * 0.9, vec3(0.75, 0.85, 1.0) * 0.5, step(0.7, hash1(id * 2.3)));
    vec3 bcol = facade + lamp * (win * ngt * 0.9);
    float g = step(0.965, hash1(id * 7.13 + 3.0)) * (1.0 - smoothstep(0.0, 0.10, r.z));
    bcol += vec3(1.0, 0.8, 0.55) * g * (0.25 + 0.75 * ngt);
    vec3 band = mix(bcol, bcol * 0.45 + vec3(1.0, 0.8, 0.55) * g * 0.9, ngt);
    return mix(sky, band, inB * gap * 0.85);
  }
  vec3 gnd = env(r);
  float az = atan(r.x, r.y);
  float along = max(1.0 - smoothstep(0.2, 0.6, abs(az)), 1.0 - smoothstep(0.2, 0.6, abs(abs(az) - 3.1416)));
  float s = fract(dst * 0.1667 + r.y / max(-r.z + 0.25, 0.15) * 0.35);
  float dash = smoothstep(0.35, 0.45, s) * (1.0 - smoothstep(0.55, 0.65, s));
  gnd += vec3(0.55) * dash * along * (1.0 - ngt * 0.4);
  gnd += vec3(1.0, 0.8, 0.5) * dash * along * ngt * 0.5;
  return gnd * (1.0 - ngt * 0.35);
}
void main() {
  vec3 n = unit(vN);
  vec3 v = unit(vV);
  float d = dot(n, v);
  if (d < -0.3) { n = -n; d = -d; }
  else if (d < 0.05) { n = unit(n + v * (0.05 - d)); d = 0.05; }
  vec3 alb = uBase * uBase;
  // Pearl paint (CarPaint): the color shifts toward the flake's at grazing angles.
  vec3 flk = uFlake.rgb * uFlake.rgb;
  float graze = clamp(1.0 - d, 0.0, 1.0);
  alb = mix(alb, flk, uFlake.a * 0.45 * graze * graze);
  float ndl = clamp(dot(n, uLight), 0.0, 1.0);
  vec3 hemi = mix(uGround, uSky, 0.5 + 0.5 * n.z);
  float ao = mix(0.5, 1.0, smoothstep(0.05, uHeight.x * 0.8, vM.z));
  vec3 lit = alb * (hemi + uKey * ndl) * ao;
  vec3 h = unit(uLight + v);
  lit += uKey * (uSpec.x * pow(clamp(dot(n, h), 0.0, 1.0), uSpec.y) * ndl);
  // The metallic flake as a broad highlight in its own color, and on a dark map a faint rim.
  lit += flk * uKey * (uFlake.a * 0.9 * pow(clamp(dot(n, h), 0.0, 1.0), 16.0) * ndl);
  lit += flk * (uFlake.a * uEnv.y * 0.35 * graze * graze * graze);
  float fres = 0.04 + 0.96 * pow(clamp(1.0 - d, 0.0, 1.0), 5.0);
  vec3 rr = reflect(-v, n);
  vec3 eref = (uMatFX.x + uMatFX.y > 0.5) ? streetEnv(rr) : env(rr);
  lit += uSpec.z * (0.3 + 0.7 * fres) * (1.0 + 0.35 * uMatFX.y) * eref * ao;
  lit = mix(lit, vec3(dot(lit, vec3(0.3333))), uMatFX.z * uMatFX.w * 0.55);
  vec2 q = vM.xy / vec2(uHalf.x * 0.8, uHalf.y * 0.6) - vec2(0.0, 0.15);
  lit += uSpec.z * 3.0 * uSky * smoothstep(0.55, 0.95, n.z) * exp(-dot(q, q) * 1.4);
  vec3 x = lit * uHeight.y;
  vec3 col = sqrt(clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0));
  col = mix(col, col * 0.2 + uEmis.rgb, uEmis.a);
  gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}"""

        private const val GROUND_VS = """
uniform mat4 uMvp;
attribute vec2 aPos;
varying vec2 vP;
void main() {
  vP = aPos;
  gl_Position = uMvp * vec4(aPos, 0.0, 1.0);
}"""

        // Rounded-rectangle distance in meters around the footprint, faded over 0.75 m.
        private const val SHADOW_FS = """
precision mediump float;
uniform vec3 uBox;
uniform float uStrength;
varying vec2 vP;
void main() {
  vec2 q = abs(vP) - (uBox.xy - vec2(uBox.z));
  float sdf = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uBox.z;
  float a = uStrength * pow(1.0 - clamp((sdf + 0.25) / 0.75, 0.0, 1.0), 1.5);
  gl_FragColor = vec4(0.0, 0.0, 0.0, a);
}"""

        // The light the lamps throw on the road, in model meters on the ground (y forward). Each
        // low beam is a soft cone from its lamp, splayed 3 degrees out, brightest a little past the
        // bumper and gone at uHead.w, the right one carrying 15% further; the two add through
        // 1 - e^-x so the overlap does not burn out. The red wash sits behind the rear bumper. All of it is masked by the footprint's soft edge, so
        // nothing is lit under the car, and faded at the view's edge.
        private const val LIGHT_FS = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform vec4 uHead;
uniform vec4 uRear;
uniform vec3 uBox;
uniform vec3 uView;
varying vec2 vP;
float beam(vec2 p, float sx, float reach) {
  vec2 dir = vec2(sx * 0.0523, 0.9986);
  vec2 d = p - vec2(sx * uHead.x, uHead.y);
  float a = dot(d, dir);
  float t = abs(d.x * dir.y - d.y * dir.x) / (a + 0.55);
  float spread = 1.0 - smoothstep(0.14, 0.44, t);
  float core = 1.0 - smoothstep(0.02, 0.13, t);
  float near = smoothstep(-0.1, 0.7, a);
  float far = 1.0 - smoothstep(0.3 * reach, reach, a);
  return (0.7 * spread + 0.45 * core) * near * far * exp(-a / reach);
}
void main() {
  vec2 p = vP;
  vec2 q = abs(p) - (uBox.xy - vec2(uBox.z));
  float sdf = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uBox.z;
  float open = smoothstep(0.0, 0.6, sdf);
  vec3 c = vec3(0.0);
  if (uHead.z > 0.0) {
    float i = beam(p, -1.0, uHead.w) + beam(p, 1.0, uHead.w * 1.15);
    c += vec3(1.0, 0.93, 0.78) * ((1.0 - exp(-1.6 * i)) * uHead.z);
  }
  if (uRear.y > 0.0) {
    vec2 r = vec2(p.x / uRear.w, (p.y - uRear.x + 0.9 * uRear.z) / (1.3 * uRear.z));
    float behind = 1.0 - smoothstep(uRear.x - 0.3, uRear.x + 0.2, p.y);
    c += vec3(0.9, 0.07, 0.04) * (exp(-dot(r, r) * 1.7) * behind * uRear.y);
  }
  c *= open;
  vec2 e = min(gl_FragCoord.xy, uView.xy - gl_FragCoord.xy);
  gl_FragColor = vec4(c * smoothstep(0.0, uView.z, min(e.x, e.y)), 0.0);
}"""

        // A camera-facing quad over a lamp: the center is projected, the corners are pushed out in
        // clip space (times w, so the size is in pixels at the car).
        private const val HALO_VS = """
uniform mat4 uMvp;
uniform vec3 uCenter;
uniform vec2 uSize;
attribute vec2 aCorner;
varying vec2 vC;
void main() {
  vec4 c = uMvp * vec4(uCenter, 1.0);
  vC = aCorner;
  gl_Position = c + vec4(aCorner * uSize * c.w, 0.0, 0.0);
}"""

        private const val HALO_FS = """
precision mediump float;
uniform vec3 uColor;
uniform vec3 uView;
varying vec2 vC;
void main() {
  float r2 = dot(vC, vC);
  float g = (exp(-r2 * 5.0) + 0.5 * exp(-r2 * 30.0)) * (1.0 - smoothstep(0.55, 1.0, r2));
  vec2 e = min(gl_FragCoord.xy, uView.xy - gl_FragCoord.xy);
  gl_FragColor = vec4(uColor * (g * smoothstep(0.0, uView.z, min(e.x, e.y))), 0.0);
}"""
    }
}
