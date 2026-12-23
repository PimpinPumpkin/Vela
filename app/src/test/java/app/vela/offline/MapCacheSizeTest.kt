package app.vela.offline

import org.junit.Assert.assertEquals
import org.junit.Test

class MapCacheSizeTest {
    @Test fun theMapCacheTakesATwentiethOfTheFreeSpaceWithinItsLimits() {
        val mb = 1024L * 1024
        assertEquals(50 * mb, LocalBasemapTiles.cacheBytes(0))
        assertEquals(50 * mb, LocalBasemapTiles.cacheBytes(400 * mb))
        assertEquals(100 * mb, LocalBasemapTiles.cacheBytes(2_000 * mb))
        assertEquals(256 * mb, LocalBasemapTiles.cacheBytes(64_000 * mb))
    }
}
