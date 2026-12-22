package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The line under an area's name: the region spelled out for a city, the country for a region, nothing for a country. */
class AreaHeaderSubtitleTest {
    private fun place(name: String, lat: Double, lng: Double, address: String?) =
        Place(id = "g:$name", name = name, location = LatLng(lat, lng), address = address)

    @Test fun cityWithDistrictAndCodeOnly() {
        val city = place("Abbotsford", 49.05, -122.30, "Fraser Valley, BC")
        assertEquals("British Columbia", AreaText.headerSubtitle(city, AreaKind.CITY))
        val davis = place("Davis", 38.5449, -121.7405, "Sacramento Valley, CA")
        assertEquals("California", AreaText.headerSubtitle(davis, AreaKind.CITY))
        // The suggestion row's own address ("Abbotsford / BC, Canada").
        assertEquals("British Columbia", AreaText.headerSubtitle(place("Abbotsford", 49.05, -122.30, "BC, Canada"), AreaKind.CITY))
    }

    @Test fun codeOutsideNorthAmericaStaysACode() {
        val perth = place("Perth", -31.95, 115.86, "Perth Metro, WA")
        assertEquals("WA", AreaText.headerSubtitle(perth, AreaKind.CITY))
    }

    @Test fun regionShowsItsCountry() {
        assertEquals("United States", AreaText.headerSubtitle(place("Delaware", 39.0, -75.5, "Delaware, USA"), AreaKind.REGION))
        assertEquals("United States", AreaText.headerSubtitle(place("Delaware", 39.0, -75.5, "United States"), AreaKind.REGION))
        assertEquals("Germany", AreaText.headerSubtitle(place("Bavaria", 48.8, 11.5, "Germany"), AreaKind.REGION))
        assertEquals("Canada", AreaText.headerSubtitle(place("Ontario", 50.0, -85.0, "Ontario, Canada"), AreaKind.REGION))
        assertNull(AreaText.headerSubtitle(place("Delaware", 39.0, -75.5, null), AreaKind.REGION))
    }

    @Test fun countryHasNone() {
        assertNull(AreaText.headerSubtitle(place("Germany", 51.2, 10.4, "Germany"), AreaKind.COUNTRY))
    }
}

/** The native-language name under a country's title ("Ísland" under "Iceland"), read from real replies. */
class NativeNameTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun search(q: String, n: String) = app.vela.core.data.google.parse.SearchParser.parse(
        q, app.vela.core.data.google.GoogleResponse.parse(javaClass.getResource("/area/cityfirst/$n.txt")!!.readText()), davis,
    ).places

    @Test fun icelandCarriesItsLocalNameAndTheHeaderShowsIt() {
        val p = search("Iceland", "search_Iceland_davis").first()
        assertEquals("Ísland", p.nativeName)
        assertEquals("Ísland", AreaText.headerSubtitle(p, AreaKind.COUNTRY))
    }

    @Test fun japanAndTokyoCarryTheirLocalNames() {
        assertEquals("日本", search("Japan", "search_Japan_davis").first().nativeName)
        assertEquals("東京都", search("Tokyo", "search_Tokyo_davis").first().nativeName)
    }

    @Test fun aNameThatIsAlreadyLocalHasNoSecondLine() {
        val p = search("London", "search_London_davis").first()
        assertNull(p.nativeName)
        assertNull(AreaText.nativeSubtitle(p.copy(nativeName = "london"), AreaKind.CITY))
        assertNull(AreaText.nativeSubtitle(p.copy(nativeName = "x"), AreaKind.NEIGHBORHOOD))
    }
}

class FavoriteAttractionsGateTest {
    private fun p(n: String, reviews: Int) = Place(id = n, name = n, location = LatLng(1.0, 1.0), reviewCount = reviews)

    @Test fun aCountryWithCrowdFavoritesKeepsTheBlock() {
        val iceland = listOf(p("Thingvellir", 25096), p("Kerid", 21552), p("Fjadrargljufur", 7170), p("Viking Park", 183))
        assertEquals(iceland, AreaSearchWindow.favoritesOnly(iceland, AreaKind.COUNTRY))
    }

    @Test fun aCountryWithOnlyObscureResultsDropsTheBlock() {
        val southSudan = listOf(p("Southern National Park", 87), p("Antonov Crash Site", 17), p("Bandingilo", 50))
        assertEquals(emptyList<Place>(), AreaSearchWindow.favoritesOnly(southSudan, AreaKind.COUNTRY))
        val chad = listOf(p("Aloba Arch", 62), p("National Museum of Chad", 197), p("Grand Mosque", 442), p("Zakouma", 144))
        assertEquals(emptyList<Place>(), AreaSearchWindow.favoritesOnly(chad, AreaKind.COUNTRY))
    }

    @Test fun otherKindsAreNotGated() {
        val few = listOf(p("a", 3))
        assertEquals(few, AreaSearchWindow.favoritesOnly(few, AreaKind.CITY))
        assertEquals(few, AreaSearchWindow.favoritesOnly(few, AreaKind.NEIGHBORHOOD))
    }
}
