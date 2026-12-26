package app.vela.ui.map.walker

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject

/**
 * The walking person's mesh and motions, `assets/walker` (its README has the format and the license). Y up, facing +Z.
 *
 * The file has 81 joints; the GPU gets [BAKED] of them (body, legs, arms, head). The others (fingers, face) do not move in either motion,
 * so their weights go to the nearest joint kept and nothing is lost. 23 matrices fit the vertex uniforms every GPU has.
 */
internal class WalkerModel(
    val verts: Int,
    val tris: Int,
    val walkFrames: Int,
    val idleFrames: Int,
    val walkDurationS: Double,
    val idleDurationS: Double,
    val strideM: Double,
    val height: Float,
    val halfWidth: Float,
    val halfLength: Float,
    val positions: FloatArray,
    val normals: FloatArray,
    val uvs: FloatArray,
    val jointF: FloatArray,
    val weights: FloatArray,
    val indices: ShortArray,
    val invBind: FloatArray,
    val parents: IntArray,
    val walkT: FloatArray,
    val walkR: FloatArray,
    val idleT: FloatArray,
    val idleR: FloatArray,
) {
    val joints: Int get() = BAKED

    companion object {
        const val BAKED = 23
        /** Body joints kept; fingers + face fold onto these. Same rig both sexes. */
        val KEPT = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 41, 42, 47, 48, 49, 50)

        /** Reads the figure [sex]; null when the files cannot be read. Off the main thread. */
        fun load(context: Context, sex: String): WalkerModel? = runCatching {
            fun bytes(ext: String) = context.assets.open("walker/$sex.$ext").use { it.readBytes() }
            parse(bytes("bin"), bytes("json").toString(Charsets.UTF_8))
        }.onFailure { android.util.Log.w("VelaWalker", "figure $sex unreadable", it) }.getOrNull()

        fun textureName(sex: String): String = "walker/$sex.webp"

        fun parse(bin: ByteArray, json: String): WalkerModel {
            val j = JSONObject(json)
            require(j.getString("magic") == "WLK1") { "not a WLK1 file" }
            val verts = j.getInt("verts")
            val tris = j.getInt("tris")
            val srcJoints = j.getInt("joints")
            val walkFrames = j.getInt("walk_frames")
            val idleFrames = j.getInt("idle_frames")
            val walkDur = j.getDouble("walk_duration_s")
            val idleDur = j.getDouble("idle_duration_s")
            val stride = j.getDouble("stride_m")
            val sec = j.getJSONObject("sections")
            fun off(name: String): Int = sec.getJSONObject(name).getInt("offset")
            val b = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
            fun floats(name: String, n: Int): FloatArray {
                val o = off(name)
                val out = FloatArray(n)
                for (i in 0 until n) out[i] = b.getFloat(o + i * 4)
                return out
            }
            val pos = floats("positions", verts * 3)
            val nrm = floats("normals", verts * 3)
            val uv = floats("uvs", verts * 2)
            val wgt = floats("weights", verts * 4)
            val inv = floats("invBind", srcJoints * 16)
            val walkT0 = floats("walkT", walkFrames * srcJoints * 3)
            val walkR0 = floats("walkR", walkFrames * srcJoints * 4)
            val idleT0 = floats("idleT", idleFrames * srcJoints * 3)
            val idleR0 = floats("idleR", idleFrames * srcJoints * 4)
            val jOff = off("joints")
            val joints0 = IntArray(verts * 4) { k -> b.getShort(jOff + k * 2).toInt() and 0xFFFF }
            val iOff = off("indices")
            val idx0 = IntArray(tris * 3) { k ->
                val v = b.getInt(iOff + k * 4)
                require(v in 0 until verts) { "index out of range" }
                v
            }
            val pOff = off("parents")
            val par0 = IntArray(srcJoints) { k -> b.getInt(pOff + k * 4) }
            val oldToNew = IntArray(srcJoints) { -1 }
            KEPT.forEachIndexed { ni, oi -> oldToNew[oi] = ni }
            fun keptAncestor(o: Int): Int {
                var c = o
                while (c >= 0 && c < srcJoints) {
                    if (oldToNew[c] >= 0) return oldToNew[c]
                    c = par0[c]
                }
                return 0
            }
            val parents = IntArray(BAKED) { ni ->
                val o = KEPT[ni]
                var p = par0[o]
                while (p >= 0 && oldToNew[p] < 0) p = par0[p]
                if (p < 0) -1 else oldToNew[p]
            }
            val jointF = FloatArray(verts * 4)
            val weights = FloatArray(verts * 4)
            for (v in 0 until verts) {
                val acc = HashMap<Int, Float>()
                for (k in 0 until 4) {
                    val w = wgt[v * 4 + k]
                    if (w <= 0f) continue
                    val n = keptAncestor(joints0[v * 4 + k])
                    acc[n] = (acc[n] ?: 0f) + w
                }
                var sum = acc.values.sum()
                if (sum <= 0f) acc[0] = 1f
                sum = acc.values.sum()
                val sorted = acc.entries.sortedByDescending { it.value }
                for (k in 0 until 4) {
                    if (k < sorted.size) {
                        jointF[v * 4 + k] = sorted[k].key.toFloat()
                        weights[v * 4 + k] = sorted[k].value / sum
                    } else {
                        jointF[v * 4 + k] = 0f
                        weights[v * 4 + k] = 0f
                    }
                }
            }
            fun pickT(src: FloatArray, frames: Int): FloatArray {
                val out = FloatArray(frames * BAKED * 3)
                for (f in 0 until frames) for (ni in 0 until BAKED) {
                    val o = KEPT[ni]
                    for (c in 0 until 3) out[(f * BAKED + ni) * 3 + c] = src[(f * srcJoints + o) * 3 + c]
                }
                return out
            }
            fun pickR(src: FloatArray, frames: Int): FloatArray {
                val out = FloatArray(frames * BAKED * 4)
                for (f in 0 until frames) for (ni in 0 until BAKED) {
                    val o = KEPT[ni]
                    for (c in 0 until 4) out[(f * BAKED + ni) * 4 + c] = src[(f * srcJoints + o) * 4 + c]
                }
                return out
            }
            val invBind = FloatArray(BAKED * 16)
            for (ni in 0 until BAKED) {
                val src = KEPT[ni] * 16
                val dst = ni * 16
                for (r in 0 until 4) for (c in 0 until 4) invBind[dst + c * 4 + r] = inv[src + r * 4 + c]
            }
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
            for (v in 0 until verts) {
                val x = pos[v * 3]; val y = pos[v * 3 + 1]; val z = pos[v * 3 + 2]
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
            }
            val indices = ShortArray(tris * 3) { k -> idx0[k].toShort() }
            return WalkerModel(
                verts, tris, walkFrames, idleFrames, walkDur, idleDur, stride,
                maxY - minY, (maxX - minX) / 2f, (maxZ - minZ) / 2f,
                pos, nrm, uv, jointF, weights, indices, invBind, parents,
                pickT(walkT0, walkFrames), pickR(walkR0, walkFrames),
                pickT(idleT0, idleFrames), pickR(idleR0, idleFrames),
            )
        }
    }
}
