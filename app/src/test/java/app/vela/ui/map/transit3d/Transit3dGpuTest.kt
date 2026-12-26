package app.vela.ui.map.transit3d

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Transit3dGpuTest {
    @Test fun adreno5xxHasNoTextures() {
        assertFalse(Transit3dGpu.texturesOn("Adreno (TM) 540"))
        assertFalse(Transit3dGpu.texturesOn("Adreno (TM) 530"))
    }

    @Test fun otherGpusKeepTextures() {
        assertTrue(Transit3dGpu.texturesOn("Adreno (TM) 740"))
        assertTrue(Transit3dGpu.texturesOn("Adreno (TM) 650"))
        assertTrue(Transit3dGpu.texturesOn("Mali-G78"))
        assertTrue(Transit3dGpu.texturesOn(null))
    }
}
