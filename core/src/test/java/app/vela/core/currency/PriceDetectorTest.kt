package app.vela.core.currency

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PriceDetectorTest {
    /** "line:currency:amounts" for every match, in order, so a case reads as one comparison. */
    private fun found(lines: List<String>, country: String?, language: String? = null): List<String> =
        PriceDetector.detect(lines, country, language).flatMap { lp ->
            lp.matches.map { m -> "${lp.line}:${m.currency}:${m.amounts.joinToString(m.joiner.ifEmpty { "," }) { a -> a.toString() }}" }
        }

    @Test fun euroMenuWithDecimalComma() {
        assertEquals(listOf("0:EUR:12.5", "1:EUR:14.0"), found(listOf("Margherita 12,50 €", "Quattro Formaggi 14,00 €"), "IT"))
    }

    @Test fun symbolBeforeTheFigure() = assertEquals(listOf("0:EUR:12.0"), found(listOf("€12 Soup"), "FR"))

    @Test fun usDollarsWithDecimalPoint() = assertEquals(listOf("0:USD:12.5"), found(listOf("Burger $12.50"), "US"))

    @Test fun ambiguousDollarTakesThePlacesCurrency() {
        assertEquals(listOf("0:CAD:12.0"), found(listOf("Poutine $12"), "CA"))
        assertEquals(listOf("0:MXN:80.0"), found(listOf("Tacos $80"), "MX"))
    }

    @Test fun ambiguousDollarWithUnknownCountryIsNotConverted() = assertEquals(emptyList<String>(), found(listOf("Burger $12.50"), null))

    @Test fun ambiguousDollarInAPlaceThatDoesNotUseDollars() = assertEquals(emptyList<String>(), found(listOf("Burger $12.50"), "FR"))

    @Test fun yenWithThousandsComma() = assertEquals(listOf("0:JPY:1200.0"), found(listOf("Ramen ¥1,200"), "JP"))

    @Test fun yenSignInAPlaceThatDoesNotUseYenOrYuan() {
        assertEquals(emptyList<String>(), found(listOf("Ramen ¥1,200"), null))
        assertEquals(emptyList<String>(), found(listOf("Ramen ¥1,200"), "US"))
    }

    @Test fun forintWithSpaceThousands() = assertEquals(listOf("0:HUF:1200.0"), found(listOf("Gulyas 1 200 Ft"), "HU"))

    @Test fun swissDashPriceNeedsNoLookAlikes() = assertEquals(listOf("0:CHF:12.0"), found(listOf("Rosti 12.-"), "CH"))

    @Test fun twoSizesConvertBoth() = assertEquals(listOf("0:EUR:12.0/14.0"), found(listOf("Pizza 12/14 €"), "IT"))

    @Test fun rangeConvertsBothEnds() = assertEquals(listOf("0:EUR:12.0-15.0"), found(listOf("Lunch menu €12-15"), "DE"))

    @Test fun explicitCodeWinsOverTheCountry() = assertEquals(listOf("0:CHF:24.5"), found(listOf("Fondue CHF 24.50"), "FR"))

    @Test fun kronaNeedsAScandinavianCountry() {
        assertEquals(listOf("0:SEK:120.0"), found(listOf("Kanelbulle 120 kr"), "SE"))
        assertEquals(emptyList<String>(), found(listOf("Kanelbulle 120 kr"), null))
    }

    @Test fun languageNamesTheCountryWhenThePlaceIsUnknown() = assertEquals(listOf("0:JPY:800.0"), found(listOf("Udon ¥800"), null, "ja"))

    @Test fun phoneNumberBesidePrices() = assertEquals(listOf("1:EUR:9.5"), found(listOf("Tel 555-1234", "Pasta 9,50 €"), "IT"))

    @Test fun yearBesidePrices() = assertEquals(listOf("1:EUR:12.0"), found(listOf("Since 2019", "Pizza 12 €"), "IT"))

    @Test fun weightsAreNotPrices() = assertEquals(listOf("0:EUR:25.0"), found(listOf("Steak 300 g 25 €"), "DE"))

    @Test fun volumesAreNotPrices() {
        assertEquals(listOf("0:EUR:4.5"), found(listOf("Beer 0,5 l 4,50 €"), "DE"))
        assertEquals(listOf("0:EUR:6.0"), found(listOf("Wine 33 cl 6 €"), "FR"))
    }

    @Test fun percentagesTimesAndCountsAreNotPrices() {
        assertEquals(emptyList<String>(), found(listOf("20% off", "Open 12:30", "Open 12h", "3 pcs"), "FR"))
        assertEquals(listOf("0:EUR:12.0"), found(listOf("2x Pizza 12 €"), "IT"))
    }

    @Test fun addressesAreNotPrices() = assertEquals(emptyList<String>(), found(listOf("123 Main St", "Via Roma 5"), "US"))

    @Test fun datesAreNotPrices() = assertEquals(emptyList<String>(), found(listOf("12/03/2024", "12/03", "03/12"), "IT"))

    @Test fun bareDecimalMenuIsAccepted() =
        assertEquals(
            listOf("0:EUR:12.5", "1:EUR:9.0", "2:EUR:14.5", "3:EUR:7.0"),
            found(listOf("Pasta 12,50", "Pizza 9,00", "Salad 14,50", "Soup 7,00"), "IT"),
        )

    @Test fun bareIntegerMenuIsAccepted() = assertEquals(
        listOf("0:EUR:12.0", "1:EUR:14.0", "2:EUR:9.0"), found(listOf("Pasta 12", "Pizza 14", "Salad 9"), "ES"),
    )

    @Test fun aSingleStrayNumberIsRejected() = assertEquals(emptyList<String>(), found(listOf("Menu", "Soup 5"), "FR"))

    @Test fun twoBareNumbersAreStillNotEnough() = assertEquals(emptyList<String>(), found(listOf("Pasta 12", "Pizza 14"), "FR"))

    @Test fun numberingIsNotAMenu() = assertEquals(emptyList<String>(), found(listOf("Item 1", "Item 2", "Item 3"), "FR"))

    @Test fun roomsAreNotAMenu() = assertEquals(emptyList<String>(), found(listOf("Room 101", "Room 140", "Room 205"), "FR"))

    @Test fun bareMenuWithAnUnknownCountryIsNotConverted() =
        assertEquals(emptyList<String>(), found(listOf("Pasta 12,50", "Pizza 9,00", "Salad 14,50"), null))

    @Test fun thousandsSeparatorsFollowTheOtherNumbers() {
        assertEquals(listOf("0:EUR:1200.5"), found(listOf("Lobster 1.200,50 €"), "DE"))
        assertEquals(listOf("0:USD:1200.5"), found(listOf("Lobster $1,200.50"), "US"))
        // A comma menu that also writes "1,200" would read it as 1.2 thousandths: left alone rather than guessed.
        assertEquals(listOf("0:EUR:12.5"), found(listOf("Pasta 12,50 €", "Steak 1,200 €"), "FR"))
    }

    @Test fun twoPricesOnOneLineKeepTheirOwnMarks() {
        val lp = PriceDetector.detect(listOf("Small 9 € Large 12 €"), "IT").single().matches
        assertEquals(listOf(9.0, 12.0), lp.map { it.amounts[0] })
        assertTrue(lp[0].end <= lp[1].start)
    }

    @Test fun spanCoversTheFigureAndItsMark() {
        val text = "Margherita 12,50 €"
        val m = PriceDetector.detect(listOf(text), "IT").single().matches.single()
        assertEquals("12,50 €", text.substring(m.start, m.end))
    }

    @Test fun markFollowingThePreviousFigureIsNotStolen() {
        val text = "12,50 € 14,00 €"
        val ms = PriceDetector.detect(listOf(text), "IT").single().matches
        assertEquals(listOf("12,50 €", "14,00 €"), ms.map { text.substring(it.start, it.end).trim() })
    }

    @Test fun markedMenuIgnoresStrayBareIntegersLikeComboNumbersAndBills() {
        val lines = listOf("Select 5", "¥1,950", "¥1,180", "¥210", "5000", "2000", "1000")
        assertEquals(listOf("1:JPY:1950.0", "2:JPY:1180.0", "3:JPY:210.0"), found(lines, "JP"))
    }
}
