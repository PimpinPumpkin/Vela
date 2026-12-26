package app.vela.core.incident

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A dense view keeps one area of each kind (A, C, R) before the size fill. */
class JarticAreaKindsTest {
    private val tokyo = IncidentBox(35.6, 139.6, 35.8, 139.9)

    @Test fun `a Tokyo view keeps an expressway block beside its prefecture and metro areas`() {
        val got = Jartic.areasFor(tokyo)
        assertTrue(got.toString(), got.any { it.startsWith("A") })
        assertTrue(got.toString(), got.any { it.startsWith("C") })
        assertTrue(got.toString(), got.any { it.startsWith("R") })
        assertTrue(got.size <= Jartic.maxAreas)
        assertEquals(got.size, got.toSet().size)
    }

    @Test fun `the smallest prefecture and metro areas still lead`() {
        val got = Jartic.areasFor(tokyo)
        assertTrue(got.contains("R13"))
        assertTrue(got.contains("C01"))
    }
}
