package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Modern map colors by zoom: what stands out from what, by day, by night and in a drive. */
class MapGroundTest {
    private fun rgb(hex: String) = hex.substring(1).toInt(16)
    private fun lin(c: Int): Double = (c / 255.0).let { if (it <= 0.04045) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
    private fun luma(c: Int) = 0.2126 * lin(c shr 16 and 0xFF) + 0.7152 * lin(c shr 8 and 0xFF) + 0.0722 * lin(c and 0xFF)
    private fun contrast(a: Int, b: Int): Double { val x = luma(a); val y = luma(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }

    private val ramps = listOf(
        LightGround.STREET, LightGround.MIDDLE, LightGround.MINOR, LightGround.MOTORWAY, LightGround.TRUNK, LightGround.PRIMARY,
        LightGround.SERVICE, LightGround.LANE, LightGround.COMMERCIAL,
        DarkGround.MOTORWAY, DarkGround.TRUNK, DarkGround.PRIMARY, DarkGround.MIDDLE, DarkGround.MINOR, DarkGround.SERVICE, DarkGround.RAIL,
        DarkGround.FIELD, DarkGround.COMMERCIAL, DarkGround.BUILDING_FILL, DarkGround.BUILDING_OUTLINE,
        DriveColors.DARK.land, DriveColors.DARK.water, DriveColors.DARK.park, DriveColors.DARK.motorway, DriveColors.DARK.street, DriveColors.DARK.rail,
    )

    @Test fun `every ramp climbs in zoom and holds real colors`() {
        for (r in ramps) {
            r.zipWithNext().forEach { (a, b) -> assertTrue("$r", a.first < b.first) }
            r.forEach { assertTrue(it.second, it.second.matches(Regex("#[0-9A-F]{6}"))) }
        }
    }

    @Test fun `a ramp blends between its stops and is flat outside them`() {
        assertEquals(rgb("#D8E0E7"), Ramps.at(LightGround.STREET, 10f))
        assertEquals(0xC3D1DF, Ramps.at(LightGround.STREET, 16.5f))
        assertEquals(rgb("#AAB9C9"), Ramps.at(LightGround.STREET, 21f))
    }

    @Test fun `streets stand out more the closer the map is`() {
        for ((minor, land) in listOf(LightGround.MINOR to LightGround.LAND, DarkGround.MINOR to DarkGround.LAND)) {
            var last = 0.0
            for (z in 12..20) {
                val c = contrast(Ramps.at(minor, z.toFloat()), rgb(land))
                assertTrue("z$z $c", c >= last - 0.02)
                last = c
            }
        }
    }

    @Test fun `a freeway stands out more than a street in every view`() {
        for (z in 10..20) {
            val zoom = z.toFloat()
            assertTrue(contrast(Ramps.at(LightGround.MOTORWAY, zoom), rgb(LightGround.LAND)) > contrast(Ramps.at(LightGround.MINOR, zoom), rgb(LightGround.LAND)))
            assertTrue(contrast(Ramps.at(DarkGround.MOTORWAY, zoom), rgb(DarkGround.LAND)) > contrast(Ramps.at(DarkGround.MINOR, zoom), rgb(DarkGround.LAND)))
        }
    }

    @Test fun `streets are easier to see in a drive than on the browse map`() {
        val z = 16.5f
        fun inDrive(c: DriveColors) = contrast(Ramps.at(c.street, z), Ramps.at(c.land, z))
        assertTrue(inDrive(DriveColors.LIGHT) > contrast(Ramps.at(LightGround.STREET, z), rgb(LightGround.LAND)))
        assertTrue(inDrive(DriveColors.DARK) > contrast(Ramps.at(DarkGround.MINOR, z), rgb(DarkGround.LAND)))
    }

    @Test fun `footprints come in as the block tint goes`() {
        assertEquals(MapGround.BUILDINGS_FROM, DarkGround.BUILDING_FILL.first().first, 0f)
        assertEquals(rgb(DarkGround.LAND), Ramps.at(DarkGround.COMMERCIAL, MapGround.BUILDINGS_FULL))
        assertEquals(rgb(LightGround.LAND), Ramps.at(LightGround.COMMERCIAL, 17f))
        assertEquals(DriveColors.DARK.building, MapGround.buildingFill(dark = true, drive = true))
        assertEquals(LightGround.BUILDING, MapGround.buildingFill(dark = false, drive = false))
    }

    @Test fun `the added ground has its place in the layer order`() {
        val order = MapLayerOrder.GROUPS
        assertTrue(order.single { it.name == "background" }.ids.contains(MapGround.FAR_LAYER))
        assertTrue(order.single { it.name == "land" }.ids.containsAll(MapGround.LAYERS))
    }
}
