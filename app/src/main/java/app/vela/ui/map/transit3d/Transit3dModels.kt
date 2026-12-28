package app.vela.ui.map.transit3d

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The transit vehicle meshes, `assets/transit3d/<name>.bin` (format "VTR1"): built for Vela from real dimensions (a 40 ft bus, a
 * light rail car, a metro car, a two-deck coach and its locomotive, a low-floor tram, a small ferry). Model frame: x right, y forward (the front at +y), z up, meters,
 * ground at z = 0. Vertex: 3 floats position, 3 signed bytes normal, material byte, AO byte, flags
 * byte (lamp end: 1 front, 2 rear), 2 pad bytes = 20 bytes; 16-bit indices.
 */
internal class VehicleMesh(
    val name: String,
    val vertices: ByteBuffer,
    val indices: ByteBuffer,
    val indexCount: Int,
    val length: Float,
    val width: Float,
    val height: Float,
    /** The two points of the body that ride on the track (axles or bogie centers), model y, front first. */
    val anchorFront: Float,
    val anchorRear: Float,
    /** Space to the next car of a consist (couplers), meters. */
    val gap: Float,
    /** Bytes per vertex: 20 for VTR1, 24 for VTR2 (adds a u16 x 2 atlas UV at byte 20). */
    val stride: Int = STRIDE,
    /** VTR2: the texture file next to the mesh (`assets/transit3d/<file>`), read when the first vehicle of this mesh is drawn. */
    val textureFile: String? = null,
    /** VTR2: mean luma of the paint-mask texels, the shader's reference for tinting the body paint with the operator color. */
    val paintLum: Float = 0.5f,
) {
    /** Set by [load]: how to read the texture file (a parsed mesh in a unit test has none). */
    var textureReader: (() -> ByteArray?)? = null
    val textured: Boolean get() = textureFile != null

    /** Reads and parses the texture file (null when this mesh has none or it is unreadable). */
    fun readTexture(): VehicleTexture? = runCatching { textureReader?.invoke()?.let { VehicleTexture.parse(it) } }
        .onFailure { android.util.Log.w("VelaTransit3d", "texture $name: ${it.message}") }.getOrNull()

    companion object {
        const val STRIDE = 20
        const val STRIDE2 = 24

        fun load(context: Context, name: String): VehicleMesh? = runCatching {
            val bytes = context.assets.open("transit3d/$name.bin").use { it.readBytes() }
            parse(name, bytes).also { m ->
                val tf = m.textureFile ?: return@also
                m.textureReader = { runCatching { context.assets.open("transit3d/$tf").use { it.readBytes() } }.getOrNull() }
            }
        }.onFailure { android.util.Log.w("VelaTransit3d", "mesh $name: ${it.message}") }.getOrNull()

        /** Parses a VTR1 or VTR2 file (pure JVM, unit tested). VTR2 = VTR1 with 24-byte vertices (UV) and a texture named in the meta. */
        fun parse(name: String, bytes: ByteArray): VehicleMesh {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = String(bytes, 0, 4, Charsets.US_ASCII)
            require(magic == "VTR1" || magic == "VTR2") { "not VTR1: $magic" }
            val v2 = magic == "VTR2"
            val stride = if (v2) STRIDE2 else STRIDE
            b.position(4)
            val vCount = b.int
            val iCount = b.int
            val bbox = FloatArray(6) { b.float }
            val metaLen = b.int
            val meta = org.json.JSONObject(String(bytes, b.position(), metaLen, Charsets.UTF_8))
            b.position(b.position() + metaLen)
            require(vCount in 1..65535 && iCount % 3 == 0 && iCount > 0) { "bad counts $vCount $iCount" }
            val vBytes = vCount * stride
            require(b.remaining() >= vBytes + iCount * 2) { "truncated" }
            val vb = ByteBuffer.allocateDirect(vBytes).order(ByteOrder.nativeOrder())
            // Positions are little-endian floats in the file: copy field by field into native order.
            for (i in 0 until vCount) {
                vb.putFloat(b.float); vb.putFloat(b.float); vb.putFloat(b.float)
                for (k in 0 until stride - 12) vb.put(b.get())
            }
            vb.flip()
            val ib = ByteBuffer.allocateDirect(iCount * 2).order(ByteOrder.nativeOrder())
            for (i in 0 until iCount) ib.putShort(b.short)
            ib.flip()
            val anchors = meta.optJSONArray("anchors")
            val len = meta.optDouble("length", (bbox[4] - bbox[1]).toDouble()).toFloat()
            return VehicleMesh(
                name, vb, ib, iCount, len,
                meta.optDouble("width", (bbox[3] - bbox[0]).toDouble()).toFloat(),
                meta.optDouble("height", bbox[5].toDouble()).toFloat(),
                anchors?.optDouble(0, len / 4.0)?.toFloat() ?: (len / 4f),
                anchors?.optDouble(1, -len / 4.0)?.toFloat() ?: (-len / 4f),
                meta.optDouble("gap", 0.0).toFloat(),
                stride,
                if (v2) meta.optString("texture", "").ifEmpty { null } else null,
                meta.optDouble("paintLum", 0.5).toFloat(),
            )
        }
    }
}
