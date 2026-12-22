package app.vela.core.config

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class CanaryTuningTest {
    private val cal = CalibrationStore.parseBundle(
        """{"version": 99, "tuning": {"a": 2, "b": 3}, "tuningCanary": {"a": 5, "c": 7, "bad": "x"}}""",
    )!!

    @After fun reset() {
        TuneOverride.canaryBuild = false
        TuneOverride.reader = null
    }

    @Test fun otherBuildsReadTuningAlone() {
        TuneOverride.canaryBuild = false
        assertEquals(2.0, cal.tune("a", 0.0), 0.0)
        assertEquals(0.0, cal.tune("c", 0.0), 0.0)
    }

    @Test fun aCanaryBuildReadsTuningCanaryFirst() {
        TuneOverride.canaryBuild = true
        assertEquals(5.0, cal.tune("a", 0.0), 0.0)
        assertEquals(3.0, cal.tune("b", 0.0), 0.0)
        assertEquals(7.0, cal.tune("c", 0.0), 0.0)
        assertEquals(1.0, cal.tune("bad", 1.0), 0.0)
    }

    @Test fun theAdbOverrideStillWins() {
        TuneOverride.canaryBuild = true
        TuneOverride.reader = { k -> if (k == "a") 9.0 else null }
        assertEquals(9.0, cal.tune("a", 0.0), 0.0)
    }

    @Test fun aBundleWithoutTheMapReadsAsBefore() {
        TuneOverride.canaryBuild = true
        val plain = CalibrationStore.parseBundle("""{"version": 99, "tuning": {"a": 2}}""")!!
        assertEquals(2.0, plain.tune("a", 0.0), 0.0)
    }
}
