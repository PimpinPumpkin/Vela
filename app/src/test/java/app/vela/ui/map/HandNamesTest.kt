package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Street names on a drive's map moved by hand: few, beside the route, none over another (SPEC, The drive's look). */
class HandNamesTest {
    // The route runs up the middle of a 720 x 1600 screen.
    private val route = listOf(360f to 1600f, 360f to 0f)

    private fun across(name: String, y: Float, rank: Int = 0) = NamedStreet(name, rank, listOf(listOf(0f to y, 720f to y)))

    private fun place(streets: List<NamedStreet>, max: Int = 20) =
        placeNames(streets, route, 8f, 300f, 712f, 1300f, max, 1.75f)

    @Test fun `a street crossing the route is named on both sides of it, never on it`() {
        val spots = place(listOf(across("8th St", 700f)))
        assertEquals(2, spots.size)
        assertTrue(spots.all { kotlin.math.abs(it.x - 360f) >= 30f * 1.75f })
        assertTrue(spots[0].x < 360f != spots[1].x < 360f)
        assertEquals(0f, spots[0].angle, 0.01f)
    }

    @Test fun `every street is named once before any is named twice, up to the count`() {
        val streets = listOf(across("5th St", 500f), across("6th St", 700f), across("7th St", 900f))
        val spots = place(streets, max = 4)
        assertEquals(4, spots.size)
        assertEquals(3, spots.map { it.name }.toSet().size)
    }

    @Test fun `names do not cover one another, and the larger street comes first`() {
        val spots = place(listOf(across("Small Way", 700f, rank = 2), across("Big Ave", 706f, rank = 0)), max = 1)
        assertEquals("Big Ave", spots.single().name)
        val two = place(listOf(across("A St", 700f), across("B St", 704f)))
        assertEquals(two.size, two.map { Triple(it.x, it.y, it.name) }.toSet().size)
        for (a in two) for (b in two) if (a !== b) assertTrue(kotlin.math.abs(a.x - b.x) > 20f || kotlin.math.abs(a.y - b.y) > 20f)
    }

    @Test fun `close in only the largest streets, around zoom 14 all, farther out the main ones again`() {
        assertTrue("tertiary" !in nameBand(16.0).classes)
        assertTrue("minor" !in nameBand(15.0).classes)
        assertTrue("minor" in nameBand(14.0).classes)
        assertTrue("minor" !in nameBand(13.0).classes)
        assertTrue(nameBand(14.0).max > nameBand(16.0).max)
    }

    @Test fun `no name under the drive's buttons`() {
        // A box over the right half: the street is named on the left only.
        val spots = placeNames(listOf(across("8th St", 700f)), route, 8f, 300f, 712f, 1300f, 20, 1.75f,
            covered = listOf(floatArrayOf(540f, 700f, 180f, 60f)))
        assertTrue(spots.isNotEmpty() && spots.all { it.x < 360f })
    }

    @Test fun `around zoom 14 the streets by the route come first`() {
        val far = NamedStreet("Far Ave", 0, listOf(listOf(600f to 700f, 720f to 700f)))
        val near = NamedStreet("9th St", 4, listOf(listOf(250f to 900f, 330f to 900f)))
        assertEquals("9th St", placeNames(listOf(far, near), route, 8f, 300f, 712f, 1300f, 1, 1.75f, nearFirst = true).single().name)
    }

    @Test fun `screen projector round-trips a tilted rotated view`() {
        // Simulated trapezoidal perspective (tilted ground plane over Davis).
        val ground = arrayOf(
            38.555 to -121.755,
            38.556 to -121.730,
            38.540 to -121.752,
            38.541 to -121.733,
        )
        val screen = arrayOf(
            144f to 320f,
            576f to 320f,
            144f to 1280f,
            576f to 1280f,
        )
        val proj = ScreenProjector.fit(ground, screen)!!
        for (i in ground.indices) {
            val (sx, sy) = proj.toScreen(ground[i].first, ground[i].second)!!
            assertEquals(screen[i].first, sx, 0.05f)
            assertEquals(screen[i].second, sy, 0.05f)
        }
        val (lat, lng) = proj.toLatLng(360f, 800f)!!
        val (rx, ry) = proj.toScreen(lat, lng)!!
        assertEquals(360f, rx, 0.05f)
        assertEquals(800f, ry, 0.05f)
    }
}
