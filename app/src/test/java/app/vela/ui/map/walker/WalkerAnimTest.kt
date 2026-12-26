package app.vela.ui.map.walker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WalkerAnimTest {
    @Test fun speedOverStrideGivesCyclesPerSecond() {
        assertEquals(1.0 / 1.26907, WalkerAnim.cyclesPerSec(1.0, 1.26907), 1e-9)
        assertEquals(0.0, WalkerAnim.cyclesPerSec(0.0, 1.26907), 0.0)
        assertEquals(0.0, WalkerAnim.cyclesPerSec(-1.0, 1.26907), 0.0)
        assertEquals(0.0, WalkerAnim.cyclesPerSec(1.0, 0.0), 0.0)
    }

    @Test fun stoppedIsIdleAndFastIsWalk() {
        assertEquals(0f, WalkerAnim.walkWeight(0.0), 0f)
        assertEquals(0f, WalkerAnim.walkWeight(0.05), 0f)
        assertEquals(1f, WalkerAnim.walkWeight(0.3), 1e-6f)
        assertEquals(1f, WalkerAnim.walkWeight(1.4), 0f)
        val mid = WalkerAnim.walkWeight(0.2)
        assertTrue("blend $mid", mid > 0.3f && mid < 0.7f)
    }

    @Test fun phaseAdvancesAndWraps() {
        val stride = 1.26907
        val p = WalkerAnim.advancePhase(0.9, 0.5, 1.26907, stride)
        assertEquals(0.4, p, 1e-9)
        assertEquals(0.25, WalkerAnim.advancePhase(0.25, 0.0, 1.0, stride), 0.0)
        assertEquals(0.25, WalkerAnim.advancePhase(0.25, 0.1, 0.0, stride), 0.0)
    }

    @Test fun shippedBinsParseAndBakeTo23() {
        for (sex in listOf("male", "female")) {
            val dir = listOf("src/main/assets/walker", "app/src/main/assets/walker").map(::File).first { File(it, "$sex.bin").exists() }
            val m = WalkerModel.parse(File(dir, "$sex.bin").readBytes(), File(dir, "$sex.json").readText())
            assertEquals(23, m.joints)
            assertTrue("stride ${m.strideM}", m.strideM > 1.0 && m.strideM < 1.6)
            assertTrue("height ${m.height}", m.height > 1.6f && m.height < 2.0f)
            assertEquals(-1, m.parents[0])
            for (v in 0 until m.verts) {
                var s = 0f
                for (k in 0 until 4) {
                    val j = m.jointF[v * 4 + k].toInt()
                    assertTrue("joint $j", j in 0 until 23)
                    s += m.weights[v * 4 + k]
                }
                assertEquals(1f, s, 1e-4f)
            }
        }
    }

    @Test fun bearingZeroPutsModelForwardOnMapNorth() {
        val n = WalkerAnim.forwardWorld(0f)
        assertEquals(0f, n[0], 1e-6f)
        assertEquals(1f, n[1], 1e-6f)
        assertEquals(0f, n[2], 1e-6f)
        val e = WalkerAnim.forwardWorld(90f)
        assertEquals(1f, e[0], 1e-6f)
        assertEquals(0f, e[1], 1e-6f)
        val s = WalkerAnim.forwardWorld(180f)
        assertEquals(-1f, s[1], 1e-6f)
        val u = WalkerAnim.upWorld()
        assertEquals(1f, u[2], 0f)
        assertEquals(180f, WalkerAnim.yawForHeading(0f), 0f)
    }

    @Test fun bothFiguresHaveTheirOwnStride() {
        val dir = listOf("src/main/assets/walker", "app/src/main/assets/walker").map(::File).first { File(it, "male.bin").exists() }
        val male = WalkerModel.parse(File(dir, "male.bin").readBytes(), File(dir, "male.json").readText())
        val female = WalkerModel.parse(File(dir, "female.bin").readBytes(), File(dir, "female.json").readText())
        assertEquals(1.26907, male.strideM, 1e-4)
        assertEquals(1.31029, female.strideM, 1e-4)
        assertEquals(33, male.walkFrames)
        assertEquals(38, female.walkFrames)
    }

    @Test fun theWalkCameraEasesOutForATurnWithoutAStep() {
        val far = app.vela.ui.map.DriveCamera3d.walkZoom(500.0)
        assertEquals(far, app.vela.ui.map.DriveCamera3d.walkZoom(Double.NaN), 0.0)
        assertEquals(far - 0.5, app.vela.ui.map.DriveCamera3d.walkZoom(20.0), 1e-9)
        for (m in 0..100) assertTrue(Math.abs(app.vela.ui.map.DriveCamera3d.walkZoom(m + 1.0) - app.vela.ui.map.DriveCamera3d.walkZoom(m.toDouble())) < 0.03)
    }
}
