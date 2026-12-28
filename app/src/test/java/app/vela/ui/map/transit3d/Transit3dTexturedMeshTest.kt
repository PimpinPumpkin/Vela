package app.vela.ui.map.transit3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.vela.ui.VehicleKind
import java.io.File

class Transit3dTexturedMeshTest {
    private fun asset(file: String): ByteArray {
        val f = listOf(File("src/main/assets/transit3d/$file"), File("app/src/main/assets/transit3d/$file")).first { it.exists() }
        return f.readBytes()
    }

    @Test
    fun `the textured meshes parse as VTR2 with 24 byte vertices and a texture file`() {
        for (name in listOf("x_bus", "x_rail", "x_metro")) {
            val m = VehicleMesh.parse(name, asset("$name.bin"))
            assertTrue("$name textured", m.textured)
            assertEquals("$name stride", 24, m.stride)
            assertEquals("$name file", "$name.tex", m.textureFile)
            assertTrue("$name paintLum ${m.paintLum}", m.paintLum in 0.1f..1f)
            assertTrue("$name anchors", m.anchorFront > m.anchorRear)
            val vCount = m.vertices.capacity() / m.stride
            assertTrue("$name vertices $vCount", vCount in 1000..65535)
            m.indices.position(0)
            val sb = m.indices.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
            for (i in 0 until m.indexCount) assertTrue("$name index", (sb.get(i).toInt() and 0xFFFF) < vCount)
            // Every UV is inside the atlas (u16 normalized, 0..65535 by construction): the vertices carry them at byte 20.
            val vb = m.vertices.duplicate().order(java.nio.ByteOrder.nativeOrder())
            var uSpan = 0; var vSpan = 0
            for (v in 0 until vCount) { uSpan = maxOf(uSpan, vb.getShort(v * 24 + 20).toInt() and 0xFFFF); vSpan = maxOf(vSpan, vb.getShort(v * 24 + 22).toInt() and 0xFFFF) }
            assertTrue("$name uv span $uSpan $vSpan", uSpan > 1000 && vSpan > 1000)
        }
    }

    @Test
    fun `each atlas is ETC2 RGBA8 at most 1024 with a full mip chain`() {
        for (name in listOf("x_bus", "x_rail", "x_metro")) {
            val t = VehicleTexture.parse(asset("$name.tex"))
            assertTrue("$name ${t.width}x${t.height}", t.width <= 1024 && t.height <= 1024 && t.width % 4 == 0 && t.height % 4 == 0)
            assertEquals("$name chain ends at 4 texels", 4, minOf(t.width, t.height) shr (t.levels.size - 1))
            assertEquals("$name level 0 bytes", t.width / 4 * (t.height / 4) * 16, t.levels[0].capacity())
        }
    }

    @Test
    fun `VTR1 meshes keep their 20 byte layout and have no texture`() {
        val m = VehicleMesh.parse("bus", asset("bus.bin"))
        assertFalse(m.textured)
        assertEquals(20, m.stride)
        assertNull(m.textureFile)
        assertNull(m.readTexture())
    }

    @Test
    fun `buses, trains and the metro take the textured models only when asked, the others never do`() {
        fun meshes(kind: Int, textured: Boolean) = Transit3dPlace.consist(kind, textured).map { it.mesh }
        assertEquals(listOf(Transit3dPlace.M_X_BUS), meshes(VehicleKind.BUS, true))
        assertEquals(listOf(Transit3dPlace.M_BUS), meshes(VehicleKind.BUS, false))
        assertEquals(listOf(Transit3dPlace.M_X_RAIL), meshes(VehicleKind.RAIL, true))
        assertEquals(6, meshes(VehicleKind.RAIL, false).size)
        assertEquals(List(4) { Transit3dPlace.M_X_METRO }, meshes(VehicleKind.METRO, true))
        assertTrue(Transit3dPlace.consist(VehicleKind.METRO, true).last().reversed)
        for (k in listOf(VehicleKind.LRV, VehicleKind.TRAM, VehicleKind.FERRY)) assertEquals(meshes(k, false), meshes(k, true))
        assertTrue(Transit3dPlace.consist(VehicleKind.TRAM).last().reversed)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a texture file that is not VTX1 is refused`() {
        VehicleTexture.parse(ByteArray(64))
    }
}
