package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bundled list of Quebec. */
class InspectQuebecTest {
    @Test fun quebecNeedsThePostalCodeOrTheWholeStreet() = runBlocking {
        val list = listOf(
            "AU PETIT CHALET - GRANDE ALLEE\t601\tGRANDE ALLEE EST QUEBEC\tG1R2K4\t2026-08-03\t500\tT", "TIM HORTONS\t40\tRUE PRINCIPALE GRANBY\tJ2G2T4\t2026-02-02\t1000\tI",
            "TIM HORTONS\t40\tRUE PRINCIPALE GRANBY\tJ2G2T4\t2026-02-02\t500\tP",
        ).joinToString("\n")
        val s = QuebecConvictionsSource({ val o = java.io.ByteArrayOutputStream(); java.util.zip.GZIPOutputStream(o).use { it.write(list.toByteArray()) }; o.toByteArray().inputStream() }, { java.time.LocalDate.of(2026, 12, 25) })
        val r = s.lookup("Tim Hortons", "40 Rue Principale, Granby, QC J2G 2T4, Canada", 45.40, -72.73)!!
        assertEquals("Convicted of a food hygiene offense", r.headline)
        assertEquals("Convicted of a food hygiene offense: unsanitary premises or equipment, insects, rodents or their droppings (fine \$1500)", r.history.single().result)
        assertNotNull(s.lookup("Tim Hortons", "40 Rue Principale, Granby, QC", 45.40, -72.73))
        assertNull(s.lookup("Tim Hortons", "40 Rue Saint-Germain, Rimouski, QC G5L 1A2, Canada", 48.45, -68.52)) // the same chain at another "40 rue"
        assertNull(s.lookup("Tim Hortons", "40 Rue Principale, Gatineau, QC", 45.40, -75.85))
        for ((lat, lng) in listOf(45.5088 to -73.5542, 45.4286 to -75.7131, 46.7221 to -79.0995, 48.4488 to -68.5239)) assertTrue("$lat", s.covers(lat, lng, null)) // Montreal, Hull, Temiscaming, Rimouski
        for ((lat, lng) in listOf(45.0213 to -74.7303, 45.4215 to -75.6972, 47.3737 to -68.3251, 44.4759 to -73.2121)) assertFalse("$lat", s.covers(lat, lng, null)) // Cornwall, Ottawa, Edmundston, Burlington
        val shipped = QuebecConvictionsSource(today = { java.time.LocalDate.of(2026, 12, 25) })
        assertNotNull(shipped.lookup("Arahova Souvlaki", "8051 Bd Newman, LaSalle, QC H8N 2N9, Canada", 45.43, -73.66))
    }
}
