package app.vela.ui.map

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bundled county label points (Natural Earth admin-1, type County). */
class CountyLabelsTest {
    private val asset = File("src/main/assets/${CountyLabels.ASSET}")

    @Test fun bundledTableParsesAndStaysSmall() {
        assertTrue(asset.length() < 400_000)
        val rows = CountyLabels.parse(asset.readText())
        assertTrue(rows.size > 200)
        assertTrue(rows.all { it.name.endsWith(" County") && it.lat in -90.0..90.0 && it.lng in -180.0..180.0 })
    }

    @Test fun taiwanCountiesSitOnTheIsland() {
        val rows = CountyLabels.parse(asset.readText()).associateBy { it.name }
        listOf("Miaoli County", "Yilan County", "Changhua County", "Yunlin County", "Chiayi County", "Taitung County").forEach { n ->
            val r = rows[n]!!
            assertTrue(n, r.lat in 21.8..25.4 && r.lng in 120.0..122.1)
        }
    }

    @Test fun countiesHaveAZoomRangeAndAReadableSize() {
        assertTrue(CountyLabels.MIN_ZOOM < CountyLabels.MAX_ZOOM)
        assertTrue(CountyLabels.SIZE_SP >= LabelPolicy.MIN_TEXT_SP)
    }
}
