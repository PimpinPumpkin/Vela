package app.vela.core

import app.vela.core.location.PlusCode
import app.vela.core.location.PlusCodeLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlusCodeLabelTest {
    private val lat = 38.5449
    private val lon = -121.7405
    private val sacLat = 38.5816
    private val sacLon = -121.4944

    @Test fun townFromFourParts() {
        assertEquals("Davis", PlusCodeLabel.townFromAddress("1 Main St, Davis, CA 95616, USA"))
    }

    @Test fun townFromFourPartsSacramento() {
        assertEquals("Sacramento", PlusCodeLabel.townFromAddress("1 Main St, Sacramento, California, USA"))
    }

    @Test fun townFromThreePartsWithZip() {
        assertEquals("Davis", PlusCodeLabel.townFromAddress("Main St, Davis, California 95616"))
    }

    @Test fun townFromThreePartsWithState() {
        assertNull(PlusCodeLabel.townFromAddress("Main St, Davis, California"))
    }

    @Test fun townFromTwoParts() {
        assertNull(PlusCodeLabel.townFromAddress("Davis, California"))
        assertNull(PlusCodeLabel.townFromAddress("Sacramento, California"))
    }

    @Test fun townFromTwoPartsWithDigit() {
        assertNull(PlusCodeLabel.townFromAddress("95616, California"))
    }

    @Test fun townFromZipOnly() {
        assertNull(PlusCodeLabel.townFromAddress("95616"))
    }

    @Test fun townFromNull() {
        assertNull(PlusCodeLabel.townFromAddress(null))
    }

    @Test fun townFromEmpty() {
        assertNull(PlusCodeLabel.townFromAddress(""))
    }

    @Test fun townFromPlainStreet() {
        assertNull(PlusCodeLabel.townFromAddress("Main St"))
    }

    @Test fun labelWithTown() {
        val full = PlusCode.encode(lat, lon)
        assertEquals("${PlusCode.localPart(full)} Davis", PlusCodeLabel.label(lat, lon, "1 Main St, Davis, CA 95616, USA"))
    }

    @Test fun labelWithSacramento() {
        val full = PlusCode.encode(sacLat, sacLon)
        assertEquals(full, PlusCodeLabel.label(sacLat, sacLon, "Main St, Sacramento, California"))
    }

    @Test fun labelWithoutTown() {
        val full = PlusCode.encode(lat, lon)
        assertEquals(full, PlusCodeLabel.label(lat, lon, "95616"))
        assertEquals(full, PlusCodeLabel.label(lat, lon, null))
        assertEquals(full, PlusCodeLabel.label(lat, lon, ""))
        assertEquals(full, PlusCodeLabel.label(lat, lon, "Main St"))
    }

    @Test fun fullCodeMatchesEncode() {
        assertEquals(PlusCode.encode(lat, lon), PlusCodeLabel.fullCode(lat, lon))
        assertEquals(PlusCode.encode(sacLat, sacLon), PlusCodeLabel.fullCode(sacLat, sacLon))
    }

    @Test fun labelOfANonFinitePointIsEmpty() {
        assertEquals("", PlusCodeLabel.label(Double.NaN, 0.0, "1 Main St, Davis, CA 95616, USA"))
    }
}
