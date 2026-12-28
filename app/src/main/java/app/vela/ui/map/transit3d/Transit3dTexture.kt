package app.vela.ui.map.transit3d

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The texture of a VTR2 vehicle mesh, `assets/transit3d/<name>.tex` (format "VTX1"): one atlas, ETC2 RGBA8 blocks
 * (mandatory on OpenGL ES 3.0), the whole mip chain down to the level where the shorter side is 4 texels.
 * RGB = the model's own surface detail. Alpha: 0 = cutout (the shader discards), about 128 = opaque with the
 * model's own color, 255 = body paint (the shader tints it with the operator color).
 *
 * Little endian: "VTX1", u32 width, u32 height, u32 level count, u32 format (1 = ETC2 RGBA8), then per level u32 byte size + blocks.
 */
internal class VehicleTexture(val width: Int, val height: Int, val levels: List<ByteBuffer>) {
    /** Bytes the texture takes on the GPU (all levels). */
    val gpuBytes: Int get() = levels.sumOf { it.capacity() }

    companion object {
        /** Parses a VTX1 file (pure JVM, unit tested); the blocks go into direct buffers ready for glCompressedTexImage2D. */
        fun parse(bytes: ByteArray): VehicleTexture {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(bytes.size >= 20 && String(bytes, 0, 4, Charsets.US_ASCII) == "VTX1") { "not VTX1" }
            b.position(4)
            val w = b.int; val h = b.int; val n = b.int; val fmt = b.int
            require(fmt == 1 && w in 4..4096 && h in 4..4096 && n in 1..13) { "bad texture $w x $h levels $n format $fmt" }
            val out = ArrayList<ByteBuffer>(n)
            for (i in 0 until n) {
                require(b.remaining() >= 4) { "truncated" }
                val sz = b.int
                val lw = maxOf(1, w shr i); val lh = maxOf(1, h shr i)
                require(sz == ((lw + 3) / 4) * ((lh + 3) / 4) * 16 && b.remaining() >= sz) { "level $i size $sz" }
                val bb = ByteBuffer.allocateDirect(sz).order(ByteOrder.nativeOrder())
                bb.put(bytes, b.position(), sz); bb.flip()
                b.position(b.position() + sz)
                out.add(bb)
            }
            return VehicleTexture(w, h, out)
        }
    }
}
