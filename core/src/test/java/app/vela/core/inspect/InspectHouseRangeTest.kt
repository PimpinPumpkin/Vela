package app.vela.core.inspect

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "38-40 High Street" on one side and "38 High Street" on the other are one address (pairs of the live lists of London, Manchester and Edinburgh against OpenStreetMap, 2026-12-25). */
class InspectHouseRangeTest {
    private fun same(a: String, b: String) {
        assertTrue("$a = $b", InspectionMatcher.sameAddress(a, b))
        assertTrue("$b = $a", InspectionMatcher.sameAddress(b, a))
    }

    private fun other(a: String, b: String) {
        assertFalse("$a, $b", InspectionMatcher.sameAddress(a, b))
        assertFalse("$b, $a", InspectionMatcher.sameAddress(b, a))
    }

    @Test fun aNumberInsideTheRangeIsTheSameAddress() {
        same("34 Villiers Street, London, WC2N 6NJ", "32-34 VILLIERS STREET, LONDON, WC2N 6NJ")
        same("39 Maiden Lane, London, WC2E 7LJ", "38-39 MAIDEN LANE, LONDON, WC2E 7LJ")
        same("7/8 Eccleston Yards, London, SW1W 9AZ", "7-8 Eccleston Yards, London, SW1W 9AZ")
        same("69-73 Shaftesbury Avenue, London, W1D 6LN", "71-73 SHAFTESBURY AVENUE, LONDON, W1D 6LN")
        same("18 Morrison Street, Edinburgh, EH3 8BJ", "18-20a Morrison Street, Edinburgh, EH3 8BJ")
        same("36-38 North Junction Street, Edinburgh", "38 North Junction Street, Edinburgh, EH6 6HP")
        same("38 & 40 High Street", "40 High Street")
        same("Grand-Place 24-25, 1000 Bruxelles", "Grand-Place 25, 1000 Bruxelles")
        same("1022 Webster Street, Oakland, CA 94607", "1020-22 WEBSTER ST, OAKLAND CA 94607")
    }

    /** The four new pairs in the pinned lists of Singapore and Hong Kong: same trading name, same street, and in Singapore the same postal code. */
    @Test fun singaporeAndHongKongWriteBothHouses() {
        same("7-9 Club St", "7/9 CLUB STREET")
        same("75 Pagoda St", "75/77 PAGODA STREET Singapore 059234")
        same("103 E Coast Rd", "103/105 EAST COAST ROAD Singapore 428797 1ST STOREY")
        same("56 Tonkin St", "56-58 TONKIN STREET")
    }

    @Test fun anotherNumberStreetOrAHyphenatedHouseNumberIsNot() {
        other("39 High Street", "38-40 High Street") // across the street
        other("42 High Street", "38-40 High Street")
        other("38 Station Road", "38-40 High Street")
        other("38-40 High Street", "40-42 High Street") // neither stands inside the other
        other("10 High Street", "10-60 High Street") // no premises is that wide
        other("42 Main St, Flushing, NY 11354", "40-46 Main St, Queens 11354") // one house number in Queens
        other("12 56th Street, Queens, NY 11377", "12-34 56th Street, Queens 11377")
        same("37-12 82nd St, Queens, NY 11372", "37-12 82 STREET, Queens 11372")
        other("#01-12 Club Street", "#01-04 Club Street") // floor and unit in Singapore
        other("Shop 1-3, G/F, 56 Tonkin Street", "Shop 2, G/F, 99 Nathan Road")
        other("62 Telliskivi", "60/5 Telliskivi") // flat 5
        other("116 3 Street SW", "116-751 3 Street SW") // unit 116 of number 751
    }

    @Test fun theNameStillDecides() {
        val list = listOf(Premises("Pizza Pilgrims Kings Cross", "280 Pentonville Road, London, N1 9NR", Double.NaN, Double.NaN, "1"), Premises("Cafe Nova", "278-280 Pentonville Road, London", Double.NaN, Double.NaN, "2"))
        val at = LatLng(51.5306, -0.1204)
        assertEquals("1", InspectionMatcher.match("Pizza Pilgrims", "278-280 Pentonville Road, London, N1 9NR", at, list)?.key)
        assertNull(InspectionMatcher.match("Honest Burgers", "278-280 Pentonville Road, London, N1 9NR", at, list))
    }
}
