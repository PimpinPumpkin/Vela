package app.vela.ui.map.transit3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Transit3dMeshTest {
    private fun asset(name: String): ByteArray {
        // Unit tests run in the module directory.
        val f = listOf(File("src/main/assets/transit3d/$name.bin"), File("app/src/main/assets/transit3d/$name.bin")).first { it.exists() }
        return f.readBytes()
    }

    @Test
    fun `every shipped vehicle mesh parses with sane size anchors and indices`() {
        for (name in Transit3dPlace.NAMES.filter { !it.startsWith("x_") }) {
            val m = VehicleMesh.parse(name, asset(name))
            assertTrue("$name length ${m.length}", m.length in 6f..40f)
            assertTrue("$name width ${m.width}", m.width in 2f..12f)
            assertTrue("$name height ${m.height}", m.height in 2.5f..8f)
            assertTrue("$name anchors", m.anchorFront > m.anchorRear)
            assertTrue("$name triangles ${m.indexCount / 3}", m.indexCount / 3 in 500..20000)
            val vCount = m.vertices.capacity() / VehicleMesh.STRIDE
            m.indices.position(0)
            val sb = m.indices.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
            for (i in 0 until m.indexCount) assertTrue("$name index", (sb.get(i).toInt() and 0xFFFF) < vCount)
        }
    }

    @Test
    fun `real lengths a 40 ft bus a light rail car and a metro car`() {
        assertEquals(12.2f, VehicleMesh.parse("bus", asset("bus")).length, 0.3f)
        assertEquals(24.0f, VehicleMesh.parse("lrv", asset("lrv")).length, 1.0f)
        assertEquals(20.4f, VehicleMesh.parse("metro", asset("metro")).length, 1.0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a file that is not VTR1 is refused`() {
        VehicleMesh.parse("x", "NOPE0000000000000000000000000000000000000000".toByteArray())
    }
}
