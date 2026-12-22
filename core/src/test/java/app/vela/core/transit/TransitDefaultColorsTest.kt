package app.vela.core.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Real shapes from a Transitous map/trips reply over central London (the BODS feed sends no route color): the Tube is brown and red by line, London buses red. */
class TransitDefaultColorsTest {
    private val bods = "20261204_13:59_gb-dft-bods_VJc27a19b106c493e2432a6d11173372b20baf4a40"

    @Test fun `Bakerloo is brown not the metro default`() {
        assertEquals("#B36305", TransitDefaultColors.of("SUBWAY", "Bakerloo", bods, "gb-dft-bods_9400ZZLUPCC1"))
    }

    @Test fun `every Tube line has its published color`() {
        for ((name, color) in TransitDefaultColors.TFL_LINES) {
            val short = name.split(' ').joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
            assertEquals(color, TransitDefaultColors.of("SUBWAY", short, bods, "gb-dft-bods_9400ZZLUOXC4"))
        }
        assertEquals("#E32017", TransitDefaultColors.of("SUBWAY", "Central", bods, "gb-dft-bods_9400ZZLUOXC3"))
        assertEquals("#0098D4", TransitDefaultColors.of("SUBWAY", "Victoria", bods, "gb-dft-bods_9400ZZLUOXC1"))
    }

    @Test fun `a bus that starts at a London stop is red`() {
        assertEquals("#DC241F", TransitDefaultColors.of("BUS", "73", "20261204_14:08_gb-dft-bods_VJ3ee6dd9fcd63292b2c6da6da5b1079e9fec52848", "gb-dft-bods_490010689OJ"))
    }

    @Test fun `a bus outside London keeps the default`() {
        assertNull(TransitDefaultColors.of("BUS", "7", "20261204_14:08_gb-dft-bods_VJ1", "gb-dft-bods_2900W0310"))
        assertNull(TransitDefaultColors.of("BUS", "7", "20261204_14:08_gb-dft-bods_VJ1", null))
    }

    @Test fun `a coach is not a London bus`() {
        assertNull(TransitDefaultColors.of("COACH", "727", "20261204_12:40_gb-dft-bods_VJ0", "gb-dft-bods_490008016CS"))
    }

    @Test fun `another feed with the same stop numbers is not touched`() {
        assertNull(TransitDefaultColors.of("BUS", "73", "20261204_14:08_gb-flixbus_VJ1", "gb-flixbus_490010689OJ"))
        assertNull(TransitDefaultColors.of("SUBWAY", "Bakerloo", null, "gb-dft-bods_9400ZZLUPCC1"))
    }

    @Test fun `a line name alone is not enough`() {
        assertNull(TransitDefaultColors.of("SUBWAY", "Central", bods, "gb-dft-bods_9400ZZMAPIC")) // not a Tube stop
        assertNull(TransitDefaultColors.of("SUBWAY", "Bakerloo", bods, "gb-dft-bods_940GZZLUPCC")) // another code space
        assertNull(TransitDefaultColors.of("SUBWAY", "Gold", bods, "gb-dft-bods_9400ZZLUPCC1")) // a line the table does not know
    }
}
