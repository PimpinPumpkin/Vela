package app.vela.ui.map.walker

import android.content.Context
import android.graphics.BitmapFactory
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** One frame of the walking person as the map camera sees it. */
internal data class WalkerPose(
    val headingDeg: Float,
    val tiltDeg: Float,
    val heightPx: Float,
    val mapHeightPx: Float,
    val dark: Boolean,
)

/**
 * Draws [WalkerModel] with GLES 2.0: GPU skinning (23 joint matrices as uniforms),
 * textured, Lambert + hemisphere + spec in linear light with the ACES fit, soft
 * contact shadow first. Lighting runs on unit vectors only: the eye is thousands of
 * px away, and squaring that in a mediump fragment normalize overflows on Adreno, so
 * the vertex shader normalizes in highp and the fragment takes highp where offered. 4x MSAA comes from the view. GL thread only.
 */
internal class WalkerRenderer(private val context: Context, private val model: WalkerModel, private val texName: String) {
    private var prog = 0
    private var shadowProg = 0
    private var tex = 0
    private var vPos = 0
    private var vNrm = 0
    private var vUv = 0
    private var vJ = 0
    private var vW = 0
    private var ibo = 0
    private var shadowVbo = 0

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val modelM = FloatArray(16)
    private val mvp = FloatArray(16)
    private val vp = FloatArray(16)
    private val normalM = FloatArray(9)

    private val joints = FloatArray(WalkerModel.BAKED * 16)
    private var walkPhase = 0.0
    private var idlePhase = 0.0
    private var lastMs = -1L
    private val wl = FloatArray(WalkerModel.BAKED * 16)
    private val tmp = FloatArray(16)

    fun init() {
        prog = program(VS, FS)
        shadowProg = program(GROUND_VS, SHADOW_FS)
        val ids = IntArray(7)
        GLES20.glGenBuffers(7, ids, 0)
        vPos = ids[0]; vNrm = ids[1]; vUv = ids[2]; vJ = ids[3]; vW = ids[4]; ibo = ids[5]; shadowVbo = ids[6]
        upload(vPos, model.positions)
        upload(vNrm, model.normals)
        upload(vUv, model.uvs)
        upload(vJ, model.jointF)
        upload(vW, model.weights)
        val ib = java.nio.ByteBuffer.allocateDirect(model.indices.size * 2).order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().put(model.indices)
        ib.flip()
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, model.indices.size * 2, ib, GLES20.GL_STATIC_DRAW)
        val sx = (model.halfWidth * 2.2f).coerceAtLeast(0.5f)
        val sy = (model.halfLength * 2.6f).coerceAtLeast(0.6f)
        upload(shadowVbo, floatArrayOf(-sx, -sy, sx, -sy, -sx, sy, sx, sy))
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        tex = t[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val bmp = context.assets.open(texName).use { BitmapFactory.decodeStream(it) }
        require(bmp != null) { "walker texture unreadable" }
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
    }

    private fun upload(buf: Int, a: FloatArray) {
        val fb = java.nio.ByteBuffer.allocateDirect(a.size * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().put(a)
        fb.flip()
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buf)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, a.size * 4, fb, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    fun draw(pose: WalkerPose, speedMps: Double, nowMs: Long, widthPx: Int, heightPx: Int) {
        updateAnim(speedMps, nowMs)
        GLES20.glViewport(0, 0, widthPx, heightPx)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val d = (0.5f * pose.mapHeightPx / tan(FOV_Y / 2.0)).toFloat().coerceAtLeast(400f)
        val th = Math.toRadians(pose.tiltDeg.coerceIn(0f, 85f).toDouble())
        val ey = (-d * sin(th)).toFloat()
        val ez = (d * cos(th)).toFloat()
        val upY = cos(th).toFloat()
        val upZ = sin(th).toFloat()
        Matrix.setLookAtM(view, 0, 0f, ey, ez, 0f, 0f, 0f, 0f, upY, upZ)
        val scale = pose.heightPx / model.height
        val reach = (model.height * scale).coerceAtLeast(50f) * 4f
        val near = (d - reach).coerceAtLeast(1f)
        val far = d + reach
        val hw = widthPx / 2f * near / d
        val hh = heightPx / 2f * near / d
        Matrix.frustumM(proj, 0, -hw, hw, -hh, hh, near, far)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        Matrix.setIdentityM(modelM, 0)
        // Y-up model facing +Z into the Z-up map world: +90 about X (up stays up,
        // +Z then faces south), +180 yaw so bearing 0 (north) faces away up the screen
        // (the camera sits south and must see the back).
        Matrix.rotateM(modelM, 0, WalkerAnim.HEADING_OFFSET_DEG - pose.headingDeg, 0f, 0f, 1f)
        Matrix.rotateM(modelM, 0, WalkerAnim.MODEL_TILT_X_DEG, 1f, 0f, 0f)
        // Normal = the rotation part (the scale below is uniform, so normals stay unit).
        normalM[0] = modelM[0]; normalM[1] = modelM[1]; normalM[2] = modelM[2]
        normalM[3] = modelM[4]; normalM[4] = modelM[5]; normalM[5] = modelM[6]
        normalM[6] = modelM[8]; normalM[7] = modelM[9]; normalM[8] = modelM[10]
        Matrix.scaleM(modelM, 0, scale, scale, scale)
        Matrix.multiplyMM(mvp, 0, vp, 0, modelM, 0)

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)

        GLES20.glUseProgram(shadowProg)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(shadowProg, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(shadowProg, "uBox"), model.halfWidth * 0.9f, model.halfLength * 1.1f, 0.3f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(shadowProg, "uStrength"), if (pose.dark) 0.62f else 0.5f)
        drawQuad(shadowProg, shadowVbo)

        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDepthMask(true)
        GLES20.glUseProgram(prog)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uModel"), 1, false, modelM, 0)
        GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(prog, "uNormal"), 1, false, normalM, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uJoints"), WalkerModel.BAKED, false, joints, 0)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uEye"), 0f, ey, ez)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uLight"), LIGHT[0], LIGHT[1], LIGHT[2])
        val set = if (pose.dark) NIGHT_SET else DAY_SET
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uKey"), set[0], set[1], set[2])
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uSky"), set[3], set[4], set[5])
        GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uGround"), set[6], set[7], set[8])
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uHeight"), model.height, set[9])
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0)
        bindAttr(prog, vPos, "aPos", 3)
        bindAttr(prog, vNrm, "aNrm", 3)
        bindAttr(prog, vUv, "aUv", 2)
        bindAttr(prog, vJ, "aJoints", 4)
        bindAttr(prog, vW, "aWeights", 4)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, model.tris * 3, GLES20.GL_UNSIGNED_SHORT, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        for (a in arrayOf("aPos", "aNrm", "aUv", "aJoints", "aWeights")) GLES20.glDisableVertexAttribArray(GLES20.glGetAttribLocation(prog, a))
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
    }

    private fun bindAttr(p: Int, buf: Int, name: String, n: Int) {
        val a = GLES20.glGetAttribLocation(p, name)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buf)
        GLES20.glEnableVertexAttribArray(a)
        GLES20.glVertexAttribPointer(a, n, GLES20.GL_FLOAT, false, n * 4, 0)
    }

    private fun updateAnim(speedMps: Double, nowMs: Long) {
        val dt = if (lastMs < 0L) 0.016 else ((nowMs - lastMs) / 1000.0).coerceIn(0.0, 0.1)
        lastMs = nowMs
        walkPhase = WalkerAnim.advancePhase(walkPhase, dt, speedMps, model.strideM)
        idlePhase = WalkerAnim.advanceTimed(idlePhase, dt, model.idleDurationS)
        val w = WalkerAnim.walkWeight(speedMps)
        val wt = model.walkT; val wr = model.walkR; val it = model.idleT; val ir = model.idleR
        val wf = model.walkFrames; val inf = model.idleFrames
        val b = WalkerModel.BAKED
        val tq = FloatArray(3); val rq = FloatArray(4)
        for (j in 0 until b) {
            sampleClip(wt, wr, wf, b, walkPhase, j, tq, rq)
            val txW = tq[0]; val tyW = tq[1]; val tzW = tq[2]
            val rxW = rq[0]; val ryW = rq[1]; val rzW = rq[2]; val rwW = rq[3]
            sampleClip(it, ir, inf, b, idlePhase, j, tq, rq)
            val bx = tq[0] + (txW - tq[0]) * w
            val by = tq[1] + (tyW - tq[1]) * w
            val bz = tq[2] + (tzW - tq[2]) * w
            var qx = rq[0] + (rxW - rq[0]) * w
            var qy = rq[1] + (ryW - rq[1]) * w
            var qz = rq[2] + (rzW - rq[2]) * w
            var qw = rq[3] + (rwW - rq[3]) * w
            val l = kotlin.math.sqrt((qx * qx + qy * qy + qz * qz + qw * qw).toDouble()).toFloat().coerceAtLeast(1e-6f)
            qx /= l; qy /= l; qz /= l; qw /= l
            quatTransToMat(bx, by, bz, qx, qy, qz, qw, tmp)
            val p = model.parents[j]
            if (p < 0) System.arraycopy(tmp, 0, wl, j * 16, 16)
            else mul(wl, p * 16, tmp, wl, j * 16)
        }
        for (j in 0 until b) mul(wl, j * 16, model.invBind, j * 16, joints, j * 16)
    }

    private fun sampleClip(t: FloatArray, r: FloatArray, frames: Int, stride: Int, phase: Double, j: Int, outT: FloatArray, outR: FloatArray) {
        val f = (phase * frames) % frames
        val i0 = f.toInt() % frames
        val i1 = (i0 + 1) % frames
        val a = (f - f.toInt()).toFloat()
        for (c in 0 until 3) outT[c] = t[(i0 * stride + j) * 3 + c] + (t[(i1 * stride + j) * 3 + c] - t[(i0 * stride + j) * 3 + c]) * a
        var qx = r[(i0 * stride + j) * 4] + (r[(i1 * stride + j) * 4] - r[(i0 * stride + j) * 4]) * a
        var qy = r[(i0 * stride + j) * 4 + 1] + (r[(i1 * stride + j) * 4 + 1] - r[(i0 * stride + j) * 4 + 1]) * a
        var qz = r[(i0 * stride + j) * 4 + 2] + (r[(i1 * stride + j) * 4 + 2] - r[(i0 * stride + j) * 4 + 2]) * a
        var qw = r[(i0 * stride + j) * 4 + 3] + (r[(i1 * stride + j) * 4 + 3] - r[(i0 * stride + j) * 4 + 3]) * a
        if (qx * r[(i0 * stride + j) * 4] + qy * r[(i0 * stride + j) * 4 + 1] + qz * r[(i0 * stride + j) * 4 + 2] + qw * r[(i0 * stride + j) * 4 + 3] < 0f) {
            qx = -qx; qy = -qy; qz = -qz; qw = -qw
        }
        val l = kotlin.math.sqrt((qx * qx + qy * qy + qz * qz + qw * qw).toDouble()).toFloat().coerceAtLeast(1e-6f)
        outR[0] = qx / l; outR[1] = qy / l; outR[2] = qz / l; outR[3] = qw / l
    }

    private fun quatTransToMat(tx: Float, ty: Float, tz: Float, x: Float, y: Float, z: Float, w: Float, out: FloatArray) {
        val xx = x * x; val yy = y * y; val zz = z * z
        val xy = x * y; val xz = x * z; val yz = y * z
        val wx = w * x; val wy = w * y; val wz = w * z
        out[0] = 1f - 2f * (yy + zz); out[1] = 2f * (xy + wz); out[2] = 2f * (xz - wy); out[3] = 0f
        out[4] = 2f * (xy - wz); out[5] = 1f - 2f * (xx + zz); out[6] = 2f * (yz + wx); out[7] = 0f
        out[8] = 2f * (xz + wy); out[9] = 2f * (yz - wx); out[10] = 1f - 2f * (xx + yy); out[11] = 0f
        out[12] = tx; out[13] = ty; out[14] = tz; out[15] = 1f
    }

    private fun mul(a: FloatArray, ao: Int, b: FloatArray, bo: Int, out: FloatArray, oo: Int) {
        for (r in 0 until 4) for (c in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += a[ao + k * 4 + r] * b[bo + c * 4 + k]
            tmp16[r + c * 4] = s
        }
        System.arraycopy(tmp16, 0, out, oo, 16)
    }

    private fun mul(a: FloatArray, ao: Int, b: FloatArray, out: FloatArray, oo: Int) {
        mul(a, ao, b, 0, out, oo)
    }

    private val tmp16 = FloatArray(16)

    private fun drawQuad(p: Int, buf: Int) {
        val a = GLES20.glGetAttribLocation(p, "aPos")
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buf)
        GLES20.glEnableVertexAttribArray(a)
        GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 8, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(a)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    fun release() {
        for (p in intArrayOf(prog, shadowProg)) if (p != 0) GLES20.glDeleteProgram(p)
        GLES20.glDeleteBuffers(7, intArrayOf(vPos, vNrm, vUv, vJ, vW, ibo, shadowVbo), 0)
        val t = intArrayOf(tex)
        GLES20.glDeleteTextures(1, t, 0)
        prog = 0; shadowProg = 0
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
        check(ok[0] != 0) { "walker shader link: " + GLES20.glGetProgramInfoLog(p) }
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
        check(ok[0] != 0) { "walker shader compile: " + GLES20.glGetShaderInfoLog(s) }
        return s
    }

    companion object {
        const val FOV_Y = 0.6435011087932844
        private val LIGHT = floatArrayOf(0.35f, -0.55f, 0.76f).let { v ->
            val l = kotlin.math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); floatArrayOf(v[0] / l, v[1] / l, v[2] / l)
        }
        // Linear light by day and by night: key, sky, ground, exposure.
        private val DAY_SET = floatArrayOf(1.05f, 1.01f, 0.95f, 0.34f, 0.37f, 0.43f, 0.11f, 0.105f, 0.10f, 1.15f)
        private val NIGHT_SET = floatArrayOf(0.20f, 0.23f, 0.32f, 0.10f, 0.125f, 0.19f, 0.03f, 0.035f, 0.05f, 1.0f)

        private const val VS = """
uniform mat4 uMvp;
uniform mat4 uModel;
uniform mat3 uNormal;
uniform mat4 uJoints[23];
uniform vec3 uEye;
attribute vec3 aPos;
attribute vec3 aNrm;
attribute vec2 aUv;
attribute vec4 aJoints;
attribute vec4 aWeights;
varying vec3 vN;
varying vec3 vV;
varying vec2 vUv;
varying vec3 vM;
void main() {
  vec4 p = vec4(aPos, 1.0);
  vec4 sk = aWeights.x * (uJoints[int(aJoints.x + 0.5)] * p)
          + aWeights.y * (uJoints[int(aJoints.y + 0.5)] * p)
          + aWeights.z * (uJoints[int(aJoints.z + 0.5)] * p)
          + aWeights.w * (uJoints[int(aJoints.w + 0.5)] * p);
  vec3 ns = aWeights.x * (mat3(uJoints[int(aJoints.x + 0.5)]) * aNrm)
          + aWeights.y * (mat3(uJoints[int(aJoints.y + 0.5)]) * aNrm)
          + aWeights.z * (mat3(uJoints[int(aJoints.z + 0.5)]) * aNrm)
          + aWeights.w * (mat3(uJoints[int(aJoints.w + 0.5)]) * aNrm);
  vec4 w = uModel * sk;
  vec3 nn = uNormal * ns;
  vN = nn * inversesqrt(max(dot(nn, nn), 1e-8));
  vec3 vv = uEye - w.xyz;
  vV = vv * inversesqrt(max(dot(vv, vv), 1e-8));
  vUv = aUv;
  vM = sk.xyz;
  gl_Position = uMvp * sk;
}"""

        private const val FS = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uTex;
uniform vec3 uLight;
uniform vec3 uKey;
uniform vec3 uSky;
uniform vec3 uGround;
uniform vec2 uHeight;
varying vec3 vN;
varying vec3 vV;
varying vec2 vUv;
varying vec3 vM;
vec3 unit(vec3 a) { return a * inversesqrt(max(dot(a, a), 1e-4)); }
vec3 env(vec3 r) {
  vec3 hor = uSky * 1.8;
  if (r.z > 0.0) return mix(hor, uSky * 1.1, smoothstep(0.0, 0.75, r.z));
  return mix(hor * 0.55, uGround, smoothstep(0.0, 0.3, -r.z));
}
void main() {
  vec4 tex = texture2D(uTex, vUv);
  if (tex.a < 0.5) discard;
  vec3 n = unit(vN);
  vec3 v = unit(vV);
  float d = dot(n, v);
  if (d < -0.3) { n = -n; d = -d; }
  else if (d < 0.05) { n = unit(n + v * (0.05 - d)); d = 0.05; }
  vec3 alb = tex.rgb * tex.rgb;
  float ndl = clamp(dot(n, uLight), 0.0, 1.0);
  vec3 hemi = mix(uGround, uSky, 0.5 + 0.5 * n.z);
  float ao = mix(0.55, 1.0, smoothstep(0.05, uHeight.x * 0.8, vM.y));
  vec3 lit = alb * (hemi + uKey * ndl) * ao;
  vec3 h = unit(uLight + v);
  lit += uKey * (0.12 * pow(clamp(dot(n, h), 0.0, 1.0), 24.0) * ndl);
  // A little sky on the head and shoulders, so the figure reads at night.
  lit += 0.3 * uSky * smoothstep(0.55, 0.95, n.z) * smoothstep(0.4, 0.9, vM.y / uHeight.x);
  float fres = 0.04 + 0.96 * pow(clamp(1.0 - d, 0.0, 1.0), 5.0);
  lit += 0.12 * (0.3 + 0.7 * fres) * env(reflect(-v, n)) * ao;
  vec3 x = lit * uHeight.y;
  vec3 col = sqrt(clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0));
  gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}"""

        private const val GROUND_VS = """
uniform mat4 uMvp;
attribute vec2 aPos;
varying vec2 vP;
void main() {
  vP = aPos;
  gl_Position = uMvp * vec4(aPos.x, 0.0, aPos.y, 1.0); // the model stands on its x-z plane
}"""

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
    }
}
