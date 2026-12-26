package app.vela.car

import app.vela.car.CarStyleWatch.Stale
import app.vela.core.data.tiles.MapStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarStyleWatchTest {
    @Test fun `a look picked on the phone builds the car style again`() {
        assertEquals(Stale.LOOK, CarStyleWatch.stale(MapStyle.LIBERTY, true, MapStyle.FIORD, true))
        // The look wins over the patched file: the new look's own plan reads its file.
        assertEquals(Stale.LOOK, CarStyleWatch.stale(MapStyle.LIBERTY, false, MapStyle.DARK, true))
    }

    @Test fun `the same look with the file as planned is left alone`() {
        assertNull(CarStyleWatch.stale(MapStyle.FIORD, true, MapStyle.FIORD, true))
        assertNull(CarStyleWatch.stale(MapStyle.FIORD, false, MapStyle.FIORD, false))
    }

    @Test fun `nothing loaded yet is never stale`() {
        assertNull(CarStyleWatch.stale(null, false, MapStyle.LIBERTY, true))
    }

    @Test fun `a patched style written after the plan builds it again, also after an earlier one`() {
        // The plain URL, or the bundled Liberty offline, stood in; the network came back and
        // MapFonts wrote the file.
        assertEquals(Stale.PATCHED, CarStyleWatch.stale(MapStyle.POSITRON, false, MapStyle.POSITRON, true))
        // No once-per-session latch: a second look's file counts as well.
        assertEquals(Stale.PATCHED, CarStyleWatch.stale(MapStyle.BRIGHT, false, MapStyle.BRIGHT, true))
    }

    @Test fun `a patched style dropped for a dead font host goes back to the plain one`() {
        assertEquals(Stale.UNPATCHED, CarStyleWatch.stale(MapStyle.LIBERTY, true, MapStyle.LIBERTY, false))
    }

    @Test fun `a listed file that could not be read is not planned again`() {
        // The plan records the file as listed even when reading it failed, so the next check
        // compares listed with listed and stops.
        assertNull(CarStyleWatch.stale(MapStyle.LIBERTY, true, MapStyle.LIBERTY, true))
    }

    @Test fun `a look Vela does not paint is as dark as it comes, the theme decides the rest`() {
        assertNull(CarStyleWatch.lookDark(MapStyle.LIBERTY))
        assertEquals(true, CarStyleWatch.lookDark(MapStyle.FIORD))
        assertEquals(true, CarStyleWatch.lookDark(MapStyle.DARK))
        assertEquals(false, CarStyleWatch.lookDark(MapStyle.BRIGHT))
        assertEquals(false, CarStyleWatch.lookDark(MapStyle.POSITRON))
    }
}
