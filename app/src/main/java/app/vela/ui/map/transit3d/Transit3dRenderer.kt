package app.vela.ui.map.transit3d

import android.graphics.Bitmap
import android.graphics.Canvas
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Draws every live vehicle of a [T3Frame] on the overlay's GL thread (OpenGL ES 3.0): soft ground
 * shadows, the focus halo, the vehicles instanced (one draw per mesh), faded vehicles through a
 * depth prepass so a faded model never shows its own inside, and the route badges from an atlas.
 * Output is premultiplied alpha over the map (blend ONE, ONE_MINUS_SRC_ALPHA on color and alpha).
 * Lighting follows the 3D car's rules: vectors to the eye are normalized in highp in the vertex
 * shader, the fragment shader is mediump.
 */
internal class Transit3dRenderer(private val meshes: Array<VehicleMesh?>) {
    private var prog = 0
    /** The textured variant of [prog] (VTR2 meshes), made on the first textured draw so a run of VTR1 vehicles never compiles it. */
    private var texProg = 0
    private var texProgFailed = false
    private val texId = IntArray(Transit3dPlace.MESHES)
    /** Per mesh slot: 0 not tried, 1 mesh and texture on the GPU, 2 failed (the slot then draws untextured in its body color). */
    private val texState = IntArray(Transit3dPlace.MESHES)
    /** GL texture per texture file: the sections of one textured model share its atlas. */
    private val texByFile = HashMap<String, Int>()
    private val meshUp = BooleanArray(Transit3dPlace.MESHES)
    /** GPU bytes of the textures uploaded so far (test and report). */
    var texBytes = 0
        private set
    private var shadowProg = 0
    private var haloProg = 0
    private var badgeProg = 0
    private val vao = IntArray(Transit3dPlace.MESHES)
    private val vbo = IntArray(Transit3dPlace.MESHES)
    private val ibo = IntArray(Transit3dPlace.MESHES)
    private val instBuf = IntArray(Transit3dPlace.MESHES)
    private val instCap = IntArray(Transit3dPlace.MESHES)
    private var quadVbo = 0
    private var quadVao = 0
    private var badgeVao = 0
    private var badgeVbo = 0
    private var badgeCap = 0
    private var atlasTex = 0
    private var upload: FloatBuffer = ByteBuffer.allocateDirect(16 * 4 * 64).order(ByteOrder.nativeOrder()).asFloatBuffer()
    val atlas = BadgeAtlas()
    private var badgeData = FloatArray(9 * 64)

    /** Uniform locations of one vehicle program. */
    private class VLoc(p: Int) {
        val mvp = loc(p, "uMvp"); val eye = loc(p, "uEye"); val base = loc(p, "uBase"); val matP = loc(p, "uMatP"); val sun = loc(p, "uSun")
        val sunK = loc(p, "uSunK"); val sky = loc(p, "uSky"); val gnd = loc(p, "uGnd"); val night = loc(p, "uNight")
        val time = loc(p, "uTime"); val ghost = loc(p, "uGhost"); val alpha = loc(p, "uAlpha"); val height = loc(p, "uHeight")
        val tex = loc(p, "uTex"); val paintLum = loc(p, "uPaintLum"); val lampBox = loc(p, "uLampBox")
    }
    private var plainLoc: VLoc? = null
    private var texLoc: VLoc? = null
    /** The program set up by the last [useVehicles]: [drawRange] reads its height and texture uniforms. */
    private var curLoc: VLoc? = null

    // Uniform locations
    private var sMvp = 0; private var sHalf = 0; private var sOff = 0; private var sH = 0; private var sA = 0
    private var hMvp = 0; private var hCenter = 0; private var hR = 0; private var hColor = 0; private var hHd = 0; private var hPx = 0; private var hPad = 0
    private var bView = 0; private var bTex = 0

    fun init() {
        prog = program(VS, FS)
        plainLoc = VLoc(prog)
        shadowProg = program(SHADOW_VS, SHADOW_FS)
        sMvp = loc(shadowProg, "uMvp"); sHalf = loc(shadowProg, "uHalf"); sOff = loc(shadowProg, "uOff"); sH = loc(shadowProg, "uH"); sA = loc(shadowProg, "uA")
        haloProg = program(HALO_VS, HALO_FS)
        hMvp = loc(haloProg, "uMvp"); hCenter = loc(haloProg, "uCenter"); hR = loc(haloProg, "uRad"); hColor = loc(haloProg, "uColor")
        hHd = loc(haloProg, "uHd"); hPx = loc(haloProg, "uStrokePx"); hPad = loc(haloProg, "uPad")
        badgeProg = program(BADGE_VS, BADGE_FS)
        bView = loc(badgeProg, "uView"); bTex = loc(badgeProg, "uTex")

        val ids = IntArray(Transit3dPlace.MESHES * 4)
        GLES30.glGenVertexArrays(Transit3dPlace.MESHES, vao, 0)
        GLES30.glGenBuffers(Transit3dPlace.MESHES, vbo, 0)
        GLES30.glGenBuffers(Transit3dPlace.MESHES, ibo, 0)
        GLES30.glGenBuffers(Transit3dPlace.MESHES, instBuf, 0)
        for (m in 0 until Transit3dPlace.MESHES) {
            val mesh = meshes[m] ?: continue
            if (!mesh.textured) uploadMesh(m, mesh) // a textured mesh goes up with its texture when its first vehicle is drawn
        }
        // A unit quad (-1..1) for shadows and the halo, with the instance attributes of any mesh.
        val q = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val qb = ByteBuffer.allocateDirect(q.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(q).also { it.position(0) }
        GLES30.glGenBuffers(1, ids, 0); quadVbo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, q.size * 4, qb, GLES30.GL_STATIC_DRAW)
        GLES30.glGenVertexArrays(1, ids, 0); quadVao = ids[0]
        GLES30.glGenVertexArrays(1, ids, 0); badgeVao = ids[0]
        GLES30.glGenBuffers(1, ids, 0); badgeVbo = ids[0]
        GLES30.glGenTextures(1, ids, 0); atlasTex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlasTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, atlas.bitmap, 0)
        val err = GLES30.glGetError()
        check(err == GLES30.GL_NO_ERROR) { "init gl error $err" }
    }

    /** Vertex, index and instance buffers of mesh slot [m] (VTR2: the UV attribute 7 too). */
    private fun uploadMesh(m: Int, mesh: VehicleMesh) {
        if (meshUp[m]) return
        meshUp[m] = true
        GLES30.glBindVertexArray(vao[m])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[m])
        val vb = mesh.vertices.duplicate().also { it.position(0) }
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vb.capacity(), vb, GLES30.GL_STATIC_DRAW)
        val st = mesh.stride
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, st, 0)
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 3, GLES30.GL_BYTE, true, st, 12)
        GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 4, GLES30.GL_UNSIGNED_BYTE, false, st, 15)
        if (mesh.textured) { GLES30.glEnableVertexAttribArray(7); GLES30.glVertexAttribPointer(7, 2, GLES30.GL_UNSIGNED_SHORT, true, st, 20) }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo[m])
        val ib = mesh.indices.duplicate().also { it.position(0) }
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, ib.capacity(), ib, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instBuf[m])
        instCap[m] = 64
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 64 * 64, null, GLES30.GL_DYNAMIC_DRAW)
        for (k in 0 until 4) { GLES30.glEnableVertexAttribArray(3 + k); GLES30.glVertexAttribDivisor(3 + k, 1) }
        GLES30.glBindVertexArray(0)
    }

    /**
     * Makes a textured slot ready for its first vehicle: the mesh buffers, the program variant and the ETC2 atlas with its
     * mip chain. Any failure leaves the slot drawing with the plain program (UV ignored, body color), never an error.
     */
    private fun ensureTextured(m: Int, mesh: VehicleMesh) {
        if (texState[m] != 0) return
        uploadMesh(m, mesh)
        texState[m] = 2
        if (texProg == 0 && !texProgFailed) {
            runCatching { texProg = program(texSrc(VS), texSrc(FS)); texLoc = VLoc(texProg) }
                .onFailure { texProgFailed = true; android.util.Log.w("VelaTransit3d", "textured program: ${it.message}") }
        }
        if (texProg == 0) return
        val t0 = System.nanoTime()
        val shared = mesh.textureFile?.let { texByFile[it] }
        if (shared != null) { texId[m] = shared; texState[m] = 1; return } // another section of the same model: one atlas on the GPU
        val tex = mesh.readTexture() ?: return
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        for (i in tex.levels.indices) {
            val lw = Math.max(1, tex.width shr i); val lh = Math.max(1, tex.height shr i)
            val b = tex.levels[i]; b.position(0)
            GLES30.glCompressedTexImage2D(GLES30.GL_TEXTURE_2D, i, GLES30.GL_COMPRESSED_RGBA8_ETC2_EAC, lw, lh, 0, b.capacity(), b)
        }
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_BASE_LEVEL, 0)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, tex.levels.size - 1)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, if (tex.levels.size > 1) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        // Anisotropic filtering (tilted views stretch the side of a bus along the view): up to 8x where the extension exists.
        val aniso = if ((GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: "").contains("GL_EXT_texture_filter_anisotropic")) {
            val mx = FloatArray(1); GLES30.glGetFloatv(0x84FF, mx, 0)
            val a = Math.min(mx[0], 8f).coerceAtLeast(1f)
            GLES30.glTexParameterf(GLES30.GL_TEXTURE_2D, 0x84FE, a); a
        } else 1f
        val err = GLES30.glGetError()
        if (err != GLES30.GL_NO_ERROR) {
            GLES30.glDeleteTextures(1, ids, 0)
            android.util.Log.w("VelaTransit3d", "texture ${mesh.name}: gl error $err, drawn untextured")
            return
        }
        texId[m] = ids[0]
        texState[m] = 1
        mesh.textureFile?.let { texByFile[it] = ids[0] }
        texBytes += tex.gpuBytes
        android.util.Log.i("VelaTransit3d", "texture ${mesh.name}: ${tex.width}x${tex.height} levels=${tex.levels.size} gpuBytes=${tex.gpuBytes} meshGpuBytes=${mesh.vertices.capacity() + mesh.indices.capacity()} aniso=$aniso ms=${(System.nanoTime() - t0) / 1_000_000}")
    }

    private fun drawsTextured(m: Int) = meshes[m]?.textured == true && texState[m] == 1

    /** Uses the plain or the textured vehicle program and sets the scene uniforms of frame [f] on it. */
    private fun useVehicles(f: T3Frame, textured: Boolean) {
        val l = (if (textured) texLoc else plainLoc) ?: return
        curLoc = l
        GLES30.glUseProgram(if (textured) texProg else prog)
        GLES30.glUniformMatrix4fv(l.mvp, 1, false, f.mvp, 0)
        GLES30.glUniform3f(l.eye, f.eye[0], f.eye[1], f.eye[2])
        GLES30.glUniform3fv(l.base, 16, BASE, 0)
        GLES30.glUniform3fv(l.matP, 16, MATP, 0)
        if (f.night) {
            GLES30.glUniform3f(l.sun, 0.20f, 0.30f, 0.933f); GLES30.glUniform1f(l.sunK, 0.35f)
            GLES30.glUniform3f(l.sky, 0.27f, 0.30f, 0.40f); GLES30.glUniform3f(l.gnd, 0.13f, 0.12f, 0.12f)
        } else {
            GLES30.glUniform3f(l.sun, -0.34f, -0.44f, 0.83f); GLES30.glUniform1f(l.sunK, 1f)
            GLES30.glUniform3f(l.sky, 0.80f, 0.86f, 0.95f); GLES30.glUniform3f(l.gnd, 0.42f, 0.40f, 0.38f)
        }
        GLES30.glUniform1f(l.night, if (f.night) 1f else 0f)
        GLES30.glUniform1f(l.time, f.timeS)
        GLES30.glUniform1f(l.ghost, if (f.cyberDim) 1f else 0f)
        GLES30.glUniform1f(l.alpha, curAlpha)
        if (textured) { GLES30.glUniform1i(l.tex, 0) }
    }
    private var curAlpha = 1f

    /** Draws instances [from, to) of mesh slot [m] with the program [useVehicles] set up (binding its atlas when textured). */
    private fun drawMesh(m: Int, from: Int, to: Int, textured: Boolean) {
        val mesh = meshes[m] ?: return
        if (to <= from) return
        val l = curLoc ?: return
        GLES30.glUniform1f(l.height, mesh.height)
        if (textured) {
            GLES30.glUniform3f(l.lampBox, mesh.length / 2, mesh.width / 2, mesh.height)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId[m])
            GLES30.glUniform1f(l.paintLum, mesh.paintLum)
        }
        GLES30.glBindVertexArray(vao[m])
        bindInstances(m, from)
        GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_SHORT, 0, to - from)
    }

    /** Draws [f]; returns the number of vehicle instances drawn. */
    fun draw(f: T3Frame): Int {
        GLES30.glViewport(0, 0, f.width, f.height)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glDepthMask(true)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFuncSeparate(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        var total = 0
        // Instances up.
        for (m in 0 until Transit3dPlace.MESHES) {
            val n = f.count[m]
            if (n == 0 || meshes[m] == null) continue
            meshes[m]?.let { if (it.textured) ensureTextured(m, it) }
            total += n
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instBuf[m])
            if (n > instCap[m]) instCap[m] = Math.max(n, instCap[m] * 2)
            // Orphan the buffer every frame: the GPU may still read last frame's instances.
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, instCap[m] * 64, null, GLES30.GL_STREAM_DRAW)
            val fb = buffer(n * 16)
            fb.put(f.inst[m], 0, n * 16); fb.position(0)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, n * 64, fb)
        }
        // 1. Soft ground shadows (no depth).
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        if (total > 0) {
            GLES30.glUseProgram(shadowProg)
            GLES30.glUniformMatrix4fv(sMvp, 1, false, f.mvp, 0)
            GLES30.glUniform2f(sOff, f.shadowX, f.shadowY)
            GLES30.glUniform1f(sA, if (f.night) 0.42f else 0.30f)
            GLES30.glBindVertexArray(quadVao)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
            for (m in 0 until Transit3dPlace.MESHES) {
                val mesh = meshes[m] ?: continue
                val n = f.count[m]
                if (n == 0) continue
                GLES30.glUniform2f(sHalf, mesh.width / 2f, mesh.length / 2f)
                GLES30.glUniform1f(sH, mesh.height)
                bindInstances(m, 0)
                GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, n)
            }
        }
        // 2. The focus halo on the ground.
        if (f.halo) {
            GLES30.glUseProgram(haloProg)
            GLES30.glUniformMatrix4fv(hMvp, 1, false, f.mvp, 0)
            GLES30.glUniform2f(hCenter, f.haloX, f.haloY)
            GLES30.glUniform2f(hR, f.haloRy, f.haloR)
            GLES30.glUniform1f(hHd, f.haloHd)
            GLES30.glUniform1f(hPad, f.haloPad)
            GLES30.glUniform1f(hPx, HALO_STROKE_DP * f.density)
            GLES30.glUniform3f(hColor, f.haloRgb[0], f.haloRgb[1], f.haloRgb[2])
            GLES30.glBindVertexArray(quadVao)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
            for (k in 0 until 4) GLES30.glDisableVertexAttribArray(3 + k)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
        // 3. Vehicles, opaque (the plain program for VTR1 meshes, then the textured one for VTR2 meshes).
        if (total > 0) {
            var anyTex = false
            for (m in 0 until Transit3dPlace.MESHES) if (f.count[m] > 0 && drawsTextured(m)) anyTex = true
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            GLES30.glDepthFunc(GLES30.GL_LESS)
            GLES30.glDepthMask(true)
            GLES30.glDisable(GLES30.GL_BLEND)
            curAlpha = 1f
            useVehicles(f, false)
            for (m in 0 until Transit3dPlace.MESHES) {
                if (meshes[m] == null || drawsTextured(m)) continue
                drawMesh(m, 0, f.dimFrom[m], false)
            }
            if (anyTex) {
                useVehicles(f, true)
                for (m in 0 until Transit3dPlace.MESHES) if (drawsTextured(m)) drawMesh(m, 0, f.dimFrom[m], true)
            }
            // 4. Faded vehicles: depth first, then color over the nearest surface only.
            var anyDim = false
            for (m in 0 until Transit3dPlace.MESHES) if (f.count[m] > f.dimFrom[m]) anyDim = true
            if (anyDim) {
                GLES30.glColorMask(false, false, false, false)
                useVehicles(f, false)
                for (m in 0 until Transit3dPlace.MESHES) if (!drawsTextured(m)) drawMesh(m, f.dimFrom[m], f.count[m], false)
                if (anyTex) { useVehicles(f, true); for (m in 0 until Transit3dPlace.MESHES) if (drawsTextured(m)) drawMesh(m, f.dimFrom[m], f.count[m], true) }
                GLES30.glColorMask(true, true, true, true)
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glDepthFunc(GLES30.GL_LEQUAL)
                GLES30.glDepthMask(false)
                curAlpha = if (f.cyberDim) 0.62f else 0.5f
                useVehicles(f, false)
                for (m in 0 until Transit3dPlace.MESHES) if (!drawsTextured(m)) drawMesh(m, f.dimFrom[m], f.count[m], false)
                if (anyTex) { useVehicles(f, true); for (m in 0 until Transit3dPlace.MESHES) if (drawsTextured(m)) drawMesh(m, f.dimFrom[m], f.count[m], true) }
                GLES30.glDepthFunc(GLES30.GL_LESS)
            }
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glDepthMask(false)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        }
        // 5. Route badges, screen-aligned.
        if (f.badgeN > 0) drawBadges(f)
        GLES30.glBindVertexArray(0)
        return total
    }

    /** Points the instance attributes (locations 3..6) at [m]'s instance buffer, starting at instance [first] (ES 3.0 has no base instance). */
    private fun bindInstances(m: Int, first: Int) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instBuf[m])
        val base = first * 64
        for (k in 0 until 4) {
            GLES30.glEnableVertexAttribArray(3 + k)
            GLES30.glVertexAttribPointer(3 + k, 4, GLES30.GL_FLOAT, false, 64, base + k * 16)
            GLES30.glVertexAttribDivisor(3 + k, 1)
        }
    }

    internal fun drawBadges(f: T3Frame) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlasTex)
        var n = 0
        if (badgeData.size < f.badgeN * 9) badgeData = FloatArray(f.badgeN * 9 * 2)
        for (i in 0 until f.badgeN) {
            val spec = f.badgeSpec[i] ?: continue
            val e = atlas.entry(spec) ?: continue
            val o = n * 9
            badgeData[o] = f.badgePos[i * 3]; badgeData[o + 1] = f.badgePos[i * 3 + 1]
            badgeData[o + 2] = e.w; badgeData[o + 3] = e.h
            badgeData[o + 4] = e.u0; badgeData[o + 5] = e.v0; badgeData[o + 6] = e.u1; badgeData[o + 7] = e.v1
            badgeData[o + 8] = f.badgePos[i * 3 + 2]
            n++
        }
        atlas.flush()
        if (n == 0) return
        GLES30.glUseProgram(badgeProg)
        GLES30.glUniform2f(bView, f.width.toFloat(), f.height.toFloat())
        GLES30.glUniform1i(bTex, 0)
        GLES30.glBindVertexArray(badgeVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, badgeVbo)
        if (n > badgeCap) badgeCap = Math.max(n, badgeCap * 2)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, badgeCap * 36, null, GLES30.GL_STREAM_DRAW)
        val fb = buffer(n * 9)
        fb.put(badgeData, 0, n * 9); fb.position(0)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, n * 36, fb)
        GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, 36, 0); GLES30.glVertexAttribDivisor(3, 1)
        GLES30.glEnableVertexAttribArray(4); GLES30.glVertexAttribPointer(4, 4, GLES30.GL_FLOAT, false, 36, 16); GLES30.glVertexAttribDivisor(4, 1)
        GLES30.glEnableVertexAttribArray(5); GLES30.glVertexAttribPointer(5, 1, GLES30.GL_FLOAT, false, 36, 32); GLES30.glVertexAttribDivisor(5, 1)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, n)
    }

    private fun buffer(floats: Int): FloatBuffer {
        if (upload.capacity() < floats) upload = ByteBuffer.allocateDirect(floats * 4 * 2).order(ByteOrder.nativeOrder()).asFloatBuffer()
        upload.clear()
        return upload
    }

    fun release() {
        runCatching {
            for (p in intArrayOf(prog, texProg, shadowProg, haloProg, badgeProg)) if (p != 0) GLES30.glDeleteProgram(p)
            for (t in texId.toSet()) if (t != 0) GLES30.glDeleteTextures(1, intArrayOf(t), 0)
            GLES30.glDeleteVertexArrays(Transit3dPlace.MESHES, vao, 0)
            GLES30.glDeleteBuffers(Transit3dPlace.MESHES, vbo, 0)
            GLES30.glDeleteBuffers(Transit3dPlace.MESHES, ibo, 0)
            GLES30.glDeleteBuffers(Transit3dPlace.MESHES, instBuf, 0)
            GLES30.glDeleteBuffers(2, intArrayOf(quadVbo, badgeVbo), 0)
            GLES30.glDeleteVertexArrays(2, intArrayOf(quadVao, badgeVao), 0)
            GLES30.glDeleteTextures(1, intArrayOf(atlasTex), 0)
        }
        atlas.bitmap.recycle()
    }

    /** Route badges rasterized once into one texture (shelf packing; a full atlas starts over). */
    inner class BadgeAtlas {
        val size = 1024
        val bitmap: Bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(bitmap)
        private val map = HashMap<AtlasItem, Entry>()
        private var shelfY = 0
        private var shelfH = 0
        private var x = 0
        private var dirty = false
        private var dirtyY0 = Int.MAX_VALUE
        private var dirtyY1 = 0
        private var full = false

        inner class Entry(val u0: Float, val v0: Float, val u1: Float, val v1: Float, val w: Float, val h: Float)

        /** Bumped every time a full atlas starts over (entries looked up before then point at erased cells). */
        var gen = 0
            private set

        fun entry(spec: AtlasItem): Entry? {
            map[spec]?.let { return it }
            val w = Math.ceil(spec.widthPx.toDouble()).toInt() + 4
            val h = Math.ceil(spec.heightPx.toDouble()).toInt() + 4
            if (w > size || h > size) return null
            if (x + w > size) { x = 0; shelfY += shelfH; shelfH = 0 }
            if (shelfY + h > size) {
                // Full: start over (the next frame re-adds what it shows).
                map.clear(); bitmap.eraseColor(0); x = 0; shelfY = 0; shelfH = 0; dirty = true; full = true; gen++
            }
            val ox = x + 2f; val oy = shelfY + 2f
            spec.drawInto(canvas, ox, oy)
            val e = Entry(ox / size, oy / size, (ox + spec.widthPx) / size, (oy + spec.heightPx) / size, spec.widthPx, spec.heightPx)
            map[spec] = e
            x += w; shelfH = Math.max(shelfH, h)
            dirty = true
            dirtyY0 = Math.min(dirtyY0, shelfY); dirtyY1 = Math.max(dirtyY1, shelfY + h)
            return e
        }

        fun flush() {
            if (!dirty) return
            dirty = false
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlasTex)
            if (full || dirtyY1 <= dirtyY0) {
                GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bitmap)
            } else {
                // Only the rows new badges went into (a whole 4 MB upload per new badge would stall the GL thread).
                val y0 = dirtyY0.coerceIn(0, size - 1); val y1 = dirtyY1.coerceIn(y0 + 1, size)
                val strip = Bitmap.createBitmap(bitmap, 0, y0, size, y1 - y0)
                GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, y0, strip)
                strip.recycle()
            }
            full = false; dirtyY0 = Int.MAX_VALUE; dirtyY1 = 0
        }
    }

    companion object {
        // Base colors per material (Transit3d materials; BODY and ACCENT come from the instance).
        private val BASE = floatArrayOf(
            0.93f, 0.93f, 0.92f, 0f, 0f, 0f, 0.80f, 0.81f, 0.82f, 0.05f, 0.07f, 0.09f, // body, accent, roof, glass
            0.05f, 0.05f, 0.055f, 0.30f, 0.30f, 0.31f, 0.045f, 0.045f, 0.05f, 0.70f, 0.71f, 0.73f, // black, metal, tire, rim
            0.85f, 0.86f, 0.88f, 0.45f, 0.03f, 0.03f, 0.04f, 0.04f, 0.04f, 0.66f, 0.68f, 0.70f, // head, tail, sign, steel
            0.10f, 0.10f, 0.11f, 0.03f, 0.04f, 0.05f, 0.62f, 0.63f, 0.64f, 0.5f, 0.5f, 0.5f, // bellows, cab, gray, interior
        )
        // Specular strength, shininess, environment reflection per material.
        private val MATP = floatArrayOf(
            0.35f, 40f, 0.10f, 0.35f, 40f, 0.10f, 0.10f, 12f, 0.02f, 0.9f, 120f, 0.55f,
            0.25f, 24f, 0.04f, 0.5f, 40f, 0.15f, 0.08f, 8f, 0f, 0.8f, 60f, 0.3f,
            0.9f, 90f, 0.4f, 0.8f, 80f, 0.3f, 0.6f, 60f, 0.2f, 0.7f, 30f, 0.30f,
            0.05f, 8f, 0f, 1.0f, 140f, 0.65f, 0.2f, 16f, 0.04f, 0f, 1f, 0f,
        )

        private fun loc(p: Int, name: String) = GLES30.glGetUniformLocation(p, name)

        /** The textured variant of a vehicle shader: the same source with `TEXTURED` defined. */
        private fun texSrc(src: String) = src.replaceFirst("#version 300 es\n", "#version 300 es\n#define TEXTURED 1\n")

        private fun shader(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) { val log = GLES30.glGetShaderInfoLog(s); GLES30.glDeleteShader(s); error("shader: $log") }
            return s
        }

        private fun program(vs: String, fs: String): Int {
            val p = GLES30.glCreateProgram()
            val v = shader(GLES30.GL_VERTEX_SHADER, vs); val f = shader(GLES30.GL_FRAGMENT_SHADER, fs)
            GLES30.glAttachShader(p, v); GLES30.glAttachShader(p, f)
            GLES30.glLinkProgram(p)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
            GLES30.glDeleteShader(v); GLES30.glDeleteShader(f)
            if (ok[0] == 0) { val log = GLES30.glGetProgramInfoLog(p); GLES30.glDeleteProgram(p); error("link: $log") }
            return p
        }

        private const val VS = """#version 300 es
precision highp float;
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNrm;
layout(location=2) in vec4 aMat;
layout(location=3) in vec4 iA;
layout(location=4) in vec4 iB;
layout(location=5) in vec4 iC;
layout(location=6) in vec4 iD;
#ifdef TEXTURED
layout(location=7) in vec2 aUv;
out highp vec2 vUv;
out highp vec3 vLoc;
out mediump vec3 vNl;
#endif
uniform mat4 uMvp;
uniform vec3 uEye;
out mediump vec3 vN;
out mediump vec3 vV;
out mediump float vZ;
out mediump float vAo;
flat out mediump int vMat;
flat out mediump int vFlag;
flat out mediump vec3 vBody;
flat out mediump vec3 vAccent;
flat out mediump vec4 vInst;
void main() {
    float c = cos(iA.z), s = sin(iA.z);
    vec3 p = aPos * iA.w;
    vec3 w = vec3(iA.x + p.x * c + p.y * s, iA.y - p.x * s + p.y * c, p.z);
    vN = vec3(aNrm.x * c + aNrm.y * s, -aNrm.x * s + aNrm.y * c, aNrm.z);
    vV = normalize(uEye - w);
    vZ = aPos.z;
    vAo = aMat.y / 255.0;
    vMat = int(aMat.x + 0.5);
    vFlag = int(aMat.z + 0.5);
    vBody = iB.rgb;
    vAccent = iC.rgb;
    vInst = vec4(iC.w, iD.x, iD.y, iB.w);
#ifdef TEXTURED
    vUv = aUv;
    vLoc = aPos;
    vNl = aNrm;
#endif
    gl_Position = uMvp * vec4(w, 1.0);
}
"""

        private const val FS = """#version 300 es
precision mediump float;
in vec3 vN;
in vec3 vV;
in float vZ;
in float vAo;
flat in int vMat;
flat in int vFlag;
flat in vec3 vBody;
flat in vec3 vAccent;
flat in vec4 vInst;
#ifdef TEXTURED
in highp vec2 vUv;
in highp vec3 vLoc;
in mediump vec3 vNl;
uniform highp vec3 uLampBox;
uniform sampler2D uTex;
uniform float uPaintLum;
#endif
uniform vec3 uBase[16];
uniform vec3 uMatP[16];
uniform vec3 uSun;
uniform float uSunK;
uniform vec3 uSky;
uniform vec3 uGnd;
uniform float uNight;
uniform highp float uTime;
uniform float uGhost;
uniform float uAlpha;
uniform float uHeight;
out vec4 o;
void main() {
    vec3 n = normalize(vN);
    vec3 v = normalize(vV);
    int mi = clamp(vMat, 0, 15);
    vec3 base = mi == 0 ? vBody : (mi == 1 ? vAccent : uBase[mi]);
#ifdef TEXTURED
    float tl = 1.0; float pm = 0.0;
    // A VTR2 mesh: the atlas gives the surface. Alpha 0 = cutout, about 0.5 = opaque with its own color, 1 = body paint, which
    // takes the operator color keeping the texture's own light and dark detail (luma over the paint texels' mean luma).
    if (mi != 3) {
        vec4 t = texture(uTex, vUv);
        if (t.a < 0.25) discard;
        pm = smoothstep(0.62, 0.82, t.a);
        tl = dot(t.rgb, vec3(0.3, 0.59, 0.11));
        // The paint keeps the texture's light and dark at 55 percent of its range, around the operator color (uPaintLum is solved
        // in the converter so the mean over the painted body is the operator color), and a very dark operator color is lifted to a
        // luma of 0.30 so the unpainted glass and parts stay darker than the body (the glass itself is never darkened).
        float rr = clamp(tl / max(uPaintLum, 0.05), 0.35, 1.7);
        vec3 paint = vBody * (1.0 + 0.55 * (rr - 1.0));
        paint += max(0.0, 0.30 - dot(paint, vec3(0.3, 0.59, 0.11)));
        base = mix(t.rgb, paint, pm);
    }
#endif
    // The side of a tram or train is mostly window: the roof takes the body color and the glass a little of it (lighter by day),
    // so a red vehicle reads red from above and from the side, not as a gray roof over black glass.
    if (mi == 2) base = mix(base, vBody, 0.6);
    if (mi == 3) base = mix(base + vec3(0.11, 0.13, 0.16) * (1.0 - uNight), vBody * 0.42, 0.35);
    vec3 mp = uMatP[mi];
    float nv = clamp(dot(n, v), 0.0, 1.0);
    vec3 hemi = mix(uGnd, uSky, n.z * 0.5 + 0.5);
    float dif = max(dot(n, uSun), 0.0);
    vec3 col = base * (hemi * 0.55 * vAo + dif * 0.75 * uSunK * (0.6 + 0.4 * vAo));
    vec3 h = normalize(uSun + v + vec3(0.0, 0.0, 1e-3));
    col += vec3(mp.x * uSunK * pow(max(dot(n, h), 0.0), mp.y) * 0.6);
    float fres = mp.z * (0.25 + 0.75 * pow(1.0 - nv, 3.0));
    vec3 r = reflect(-v, n);
    vec3 env = mix(uGnd, uSky, 0.5 + 0.5 * r.z) * (1.0 - 0.5 * uNight);
    col = mix(col, env, fres);
#ifdef TEXTURED
    if (mi != 3) {
        // Night, textured: the atlas paints its windows and dark lower body, which the untextured meshes get as lit glass and a
        // body-colored hull. Dark texels on the side of the body between 22 and 90 percent of its height glow warm like glass
        // (mi 3), and everything gets an ambient floor, so the vehicle reads at night as the untextured one does.
        float zr = vZ / max(uHeight, 0.1);
        float win = (1.0 - smoothstep(0.10, 0.26, tl)) * smoothstep(0.20, 0.30, zr) * (1.0 - smoothstep(0.80, 0.92, zr))
            * (1.0 - smoothstep(0.4, 0.7, abs(n.z))) * (1.0 - pm);
        col += vec3(1.0, 0.86, 0.62) * 0.55 * uNight * win;
        col += (vec3(0.05, 0.055, 0.07) + base * 0.30) * uNight * (0.4 + 0.6 * vAo);
    }
#endif
#ifdef TEXTURED
    {
        // The textured models carry no lamp data: head and tail lamps are discs on the nose and the tail, found from the model
        // position. The lamp code of the instance says what each end shows (1 head lamps white, 2 tail lamps red, 0 none: the
        // middle sections of a train show nothing); by day they are faint, at night they glow.
        float endY = vLoc.y > 0.0 ? uLampBox.x : -uLampBox.x;
        float code = vLoc.y > 0.0 ? vInst.x : vInst.y;
        float faceY = vLoc.y > 0.0 ? vNl.y : -vNl.y;
        if (code > 0.5 && abs(vLoc.y - endY) < 0.5 && faceY > 0.25) {
            float lz = uLampBox.z < 3.5 ? 0.80 : 1.00;
            float lx = uLampBox.y * 0.66;
            float d = length(vec2(abs(vLoc.x) - lx, vLoc.z - lz));
            float disc = 1.0 - smoothstep(0.17, 0.27, d);
            float halo = (1.0 - smoothstep(0.25, 0.65, d)) * uNight;
            vec3 lc = code < 1.5 ? vec3(1.3, 1.25, 1.1) : vec3(1.0, 0.07, 0.04);
            col = mix(col, lc, disc * (code < 1.5 ? 0.30 + 0.70 * uNight : 0.40 + 0.60 * uNight));
            col += lc * halo * 0.25;
        }
    }
#endif
    float lamp = vFlag == 1 ? vInst.x : (vFlag == 2 ? vInst.y : 0.0);
    if (vMat == 8 && lamp > 0.5 && lamp < 1.5) col = mix(col, vec3(1.25, 1.2, 1.05), 0.35 + 0.65 * uNight);
    if (vMat == 9 && lamp > 1.5) col = mix(col, vec3(1.0, 0.08, 0.05), 0.3 + 0.7 * uNight);
    if (vMat == 10) col += vec3(1.0, 0.55, 0.05) * (0.10 + 0.7 * uNight);
    if (vMat == 3) col += vec3(1.0, 0.86, 0.62) * 0.55 * uNight;
    if (vInst.z > 1.5) {
        float rim = (1.0 - nv) * (1.0 - nv);
        col += vec3(0.25, 0.9, 1.0) * rim * 0.9;
        highp float band = fract(uTime * 0.5);
        float zz = vZ / max(uHeight, 0.1);
        col += vec3(0.4, 1.0, 1.0) * (1.0 - smoothstep(0.0, 0.07, abs(zz - float(band)))) * 0.8;
    }
    if (vInst.w > 0.5) {
        float lum = dot(col, vec3(0.3, 0.59, 0.11));
        col = uGhost > 0.5 ? mix(vec3(lum) * 0.35, vec3(0.05, 0.15, 0.2), 0.4) : mix(col, vec3(lum), 0.7);
    }
    o = vec4(clamp(col, 0.0, 1.0) * uAlpha, uAlpha);
}
"""

        private const val SHADOW_VS = """#version 300 es
precision highp float;
layout(location=0) in vec2 aQ;
layout(location=3) in vec4 iA;
layout(location=4) in vec4 iB;
uniform mat4 uMvp;
uniform vec2 uHalf;
uniform vec2 uOff;
uniform float uH;
out mediump vec2 vQ;
flat out mediump float vDim;
void main() {
    float c = cos(iA.z), s = sin(iA.z);
    vec2 m = uHalf + vec2(0.9);
    vec2 p = aQ * m * iA.w;
    vec2 w = vec2(iA.x + p.x * c + p.y * s, iA.y - p.x * s + p.y * c) + uOff * uH * iA.w * 0.45;
    vQ = aQ * m;
    vDim = iB.w;
    gl_Position = uMvp * vec4(w, 0.0, 1.0);
}
"""

        private const val SHADOW_FS = """#version 300 es
precision mediump float;
in vec2 vQ;
flat in float vDim;
uniform highp vec2 uHalf;
uniform float uA;
out vec4 o;
void main() {
    float d = length(max(abs(vQ) - uHalf + 0.35, 0.0)) - 0.35;
    float a = (1.0 - smoothstep(-0.45, 0.85, d)) * uA * (vDim > 0.5 ? 0.35 : 1.0);
    o = vec4(0.0, 0.0, 0.0, a);
}
"""

        /** The focus ring's stroke on screen, dp: the same at every zoom and tilt. */
        private const val HALO_STROKE_DP = 2.5f

        private const val HALO_VS = """#version 300 es
precision highp float;
layout(location=0) in vec2 aQ;
uniform mat4 uMvp;
uniform vec2 uCenter;
uniform vec2 uRad;
uniform float uHd;
uniform float uPad;
out highp vec2 vM;
void main() {
    vec2 pad = uRad + vec2(uPad);
    vM = aQ * pad;
    float c = cos(uHd), s = sin(uHd);
    vec2 w = vec2(uCenter.x + vM.x * c + vM.y * s, uCenter.y - vM.x * s + vM.y * c);
    gl_Position = uMvp * vec4(w, 0.0, 1.0);
}
"""

        // A thin ring around the vehicle (across radius x, along radius y): no fill, so the ground keeps its own color.
        // The stroke is a fixed number of screen pixels: the distance to the ellipse is in meters and fwidth turns it to pixels.
        private const val HALO_FS = """#version 300 es
precision highp float;
in highp vec2 vM;
uniform vec2 uRad;
uniform vec3 uColor;
uniform float uStrokePx;
out vec4 o;
void main() {
    vec2 q = vM / uRad;
    float k0 = length(q);
    float k1 = length(vM / (uRad * uRad));
    float d = k0 * (k0 - 1.0) / max(k1, 1e-6);
    float w = max(fwidth(d), 1e-5);
    float half_ = 0.5 * uStrokePx * w;
    float a = (1.0 - smoothstep(half_ - 0.75 * w, half_ + 0.75 * w, abs(d))) * 0.85;
    o = vec4(uColor * a, a);
}
"""

        private const val BADGE_VS = """#version 300 es
precision highp float;
layout(location=0) in vec2 aQ;
layout(location=3) in vec4 iPos;
layout(location=4) in vec4 iUv;
layout(location=5) in float iAlpha;
uniform vec2 uView;
out highp vec2 vUv;
out mediump float vA;
void main() {
    vec2 t = aQ * 0.5 + 0.5;
    vec2 px = iPos.xy + (t - 0.5) * iPos.zw;
    vUv = mix(iUv.xy, iUv.zw, t); // t.y = 0 is the badge's top, the bitmap's first row
    vA = iAlpha;
    gl_Position = vec4(px.x / uView.x * 2.0 - 1.0, 1.0 - px.y / uView.y * 2.0, 0.0, 1.0);
}
"""

        private const val BADGE_FS = """#version 300 es
precision mediump float;
in highp vec2 vUv;
in float vA;
uniform sampler2D uTex;
out vec4 o;
void main() {
    o = texture(uTex, vUv) * vA;
}
"""
    }
}
