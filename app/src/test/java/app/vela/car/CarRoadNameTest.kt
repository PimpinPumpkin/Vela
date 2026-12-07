package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.nav.NavSession
import app.vela.core.nav.RoadNumbers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarRoadNameTest {
    private fun state(name: String? = null, ref: String? = null): NavSession.State {
        val step = Maneuver(ManeuverType.CONTINUE, "", LatLng(38.55, -121.75), 100.0, 10.0, road = name, ref = ref)
        val leg = RouteLeg(100.0, 10.0, null, listOf(step))
        return NavSession.State(route = Route(emptyList(), listOf(leg), 100.0, 10.0, null))
    }

    private fun fit(s: NavSession.State, room: Int, refRoom: Int = room) =
        CarRoadName.forPill(s)!!.fit(room.toFloat(), refRoom.toFloat(), { it.length.toFloat() }) { "cut name" }

    @Test fun `a full sign can use the space left of center at the narrow panel cutoff`() {
        val advances = mapOf("I-5 N" to 31f, "I-80" to 24f, "I-80 W" to 41f, "US 50" to 39f, "CA 113 N" to 63f)
        for ((text, width) in advances) for (s in listOf(state(ref = text), state(name = text))) {
            val label = CarRoadName.forPill(s)!!
            assertEquals(text, label.fit(35.246f, 151f, advances::getValue) { error("cut sign") })
            assertEquals(text, label.fit(width, width, advances::getValue) { error("cut sign") })
        }
    }

    @Test fun `beside the arrow a branch letter and a signed direction stay distinct`() {
        assertEquals("I35W", fit(state(ref = "I-35W"), 4))
        assertEquals("I35 W", fit(state(ref = "I-35 W"), 5))
        assertNull(fit(state(ref = "I-35 W"), 4))
        assertEquals("US50", fit(state(ref = "US 50"), 4))
        assertNull(fit(state(ref = "US 50"), 3))
    }

    @Test fun `concurrent signs fit whole or as an independently signed member`() {
        for (sep in listOf(" / ", "; ", ", ")) {
            val text = "CA 113 N${sep}I-5 N"
            val s = state(ref = text)
            assertEquals(text, fit(s, 4, text.length))
            assertEquals("CA113 N${sep}I5 N", fit(s, text.length - 2))
            assertEquals("I-5 N", fit(s, 5))
            assertNull(fit(s, 3))
            assertEquals(text, CarRoadName.of(s))
        }
    }

    @Test fun `opaque and historic refs keep their full meaning or are hidden`() {
        for (text in listOf("US 40 Hist", "Historic US 66", "ZZ 19", "CR E6", "US 50 / 99", "US 50 / US 40 Hist")) {
            for (s in listOf(state(ref = text), state(name = text))) {
                assertEquals(text, fit(s, 4, text.length))
                assertNull(fit(s, minOf(5, text.length - 1)))
            }
        }
    }

    @Test fun `street names including numbers still use the ordinary centered ellipsis`() {
        for (name in listOf("NE 2nd Avenue", "US 50 Frontage Road", "Russell Boulevard")) {
            val s = state(name, "CA 113")
            assertEquals("cut name", fit(s, 4, 100))
            assertEquals(CarRoadName.of(s), fit(s, 100))
        }
    }

    @Test fun `the selected ref stays whole even when its qualifier has no compact form`() {
        val s = state(name = "Russell Boulevard", ref = "US 50 Business")
        val preferred = RoadNumbers.preferred
        try {
            RoadNumbers.preferred = false
            assertEquals("cut name", fit(s, 5, 20))
            RoadNumbers.preferred = true
            assertEquals("US 50 Business", fit(s, 5, 20))
            assertNull(fit(s, 5))
            assertEquals("US 50 Business", CarRoadName.of(s))
        } finally {
            RoadNumbers.preferred = preferred
        }
    }
}
