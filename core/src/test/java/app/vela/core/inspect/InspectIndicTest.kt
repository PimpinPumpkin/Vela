package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bangladesh's and Nepal's graded restaurants, asked with the names the map gave on a phone on 2026-12-25 (drawn by lot from the lists). */
class InspectIndicTest {
    private val bangladesh = indicSources().first { it.id == "bd-bfsa" } as IndicSource
    private val nepal = indicSources().first { it.id == "np-dftqc" } as IndicSource
    private fun IndicSource.ask(name: String, lat: Double, lng: Double) = runBlocking { lookup(name, null, lat, lng) }

    /** The tables were built by the same reading in Python: 200 names in three scripts must sound the same here. */
    @Test fun everyNameSoundsAsItDidInTheBuilder() {
        val lines = javaClass.getResourceAsStream("/inspect/indic_sounds.tsv")!!.bufferedReader(Charsets.UTF_8).readLines()
        assertTrue(lines.size > 150)
        for (line in lines) {
            val (name, sound) = line.split('\t')
            assertEquals(name, sound, IndicWords.of(name).joinToString(" "))
        }
    }

    @Test fun nepalsHotelsAreFoundByTheMapsName() {
        assertTrue(nepal.size() > 200)
        val cases = listOf(
            Triple("Hotel Solti Ilam", 26.91 to 87.93, "B"), Triple("Rupakot Resort", 28.15 to 84.15, "B"), Triple("Gautam Hotel", 27.00 to 85.95, "A"),
            Triple("Grand central hotel Pvt Ltd", 26.66 to 87.27, "A"), Triple("Hotel Vrindavan", 27.01 to 84.88, "B"), Triple("Tavisha Inn", 28.04 to 82.49, "B"),
            Triple("Hotel Yatra", 26.69 to 88.00, "C"), Triple("Bhadrakali hotel", 27.78 to 84.89, "D"), Triple("Hotel Ruskin", 26.64 to 87.99, "D"),
        )
        for ((name, at, grade) in cases) assertEquals(name, grade, nepal.ask(name, at.first, at.second)?.grade)
        val d = nepal.ask("Bhadrakali hotel", 27.78, 84.89)!!
        assertEquals("Hygiene grade D: average (list of October 2026)", d.headline)
        assertEquals(InspectionStatus.CONDITIONAL, d.status)
        // the list's day is not the day of an inspection
        assertEquals("", d.lastDate)
    }

    @Test fun bangladeshsRestaurantsAreFoundInBothScripts() {
        assertTrue(bangladesh.size() > 1200)
        assertEquals("A", bangladesh.ask("\u09aa\u09bf\u0989\u09b0\u09bf\u09af\u09bc\u09be", 25.07, 91.40)?.grade)
        assertEquals("A+", bangladesh.ask("Hotel Zaman & Biryani House", 22.325, 91.81)?.grade)
        assertEquals("A", bangladesh.ask("Best Southern Hotel", 21.82, 90.12)?.grade)
        assertEquals("B", bangladesh.ask("Kolatoli Restaurant", 21.42, 91.98)?.grade)
        assertEquals("A", bangladesh.ask("Star Radisson Restaurant & Convention Hall", 22.91, 91.30)?.grade)
        val r = bangladesh.ask("Deshi Kitchen", 22.82, 89.55)!!
        assertEquals("Grade A+, score 94 of 100 (list of July 2026)", r.headline)
        assertEquals(InspectionStatus.PASS, r.status)
    }

    /** Seen on 2026-12-26: the list writes "party center" without its r, which is no name, and the house stands 3 km outside the outline of its town. */
    @Test fun aHouseJustOutsideItsTownIsFoundByItsWholeName() = runBlocking {
        val bd = indicSources().first { it.id == "bd-bfsa" }
        val name = "\u09b0\u09c1\u099a\u09bf \u09ac\u09bf\u09b2\u09be\u09b8 \u099a\u09be\u0987\u09a8\u09bf\u099c \u098f\u09a8\u09cd\u09a1 \u09aa\u09be\u09b0\u09cd\u099f\u09bf \u09b8\u09c7\u09a8\u09cd\u099f\u09be\u09b0"
        assertEquals("B", bd.lookup(name, "9XHQ+7Q5, Jhalam, Bangladesh", 23.3782, 90.9894)?.grade)
        assertNull(bd.lookup(name, "Bangladesh", 23.3782, 90.90)) // 12 km
        assertNull(bd.lookup("\u09b0\u09c1\u099a\u09bf \u099a\u09be\u0987\u09a8\u09bf\u099c", "Bangladesh", 23.3782, 90.9894)) // one word of it only
    }

    @Test fun theSameNameElsewhereOrAnotherHouseShowsNothing() {
        // Dhaka, far from the listed ones
        assertNull(bangladesh.ask("Hotel Zaman", 23.75, 90.38))
        assertNull(bangladesh.ask("KFC", 23.75, 90.38))
        // the list has "Kudus" in the same quarter
        assertNull(bangladesh.ask("Kudos", 23.772, 90.425))
        assertNull(nepal.ask("Hotel Solti", 27.70, 85.29))
        // Rupakot is a resort; the customs office stands beside a listed canteen
        assertNull(nepal.ask("Rupakot Cafe", 28.15, 84.15))
        assertNull(nepal.ask("Biratnagar Customs Office", 26.46, 87.28))
        assertNull(nepal.ask("Restaurant", 27.83, 84.60))
        assertFalse(bangladesh.covers(22.5726, 88.3639, null)) // Kolkata
        assertFalse(nepal.covers(26.7271, 88.3953, null)) // Siliguri
        assertTrue(nepal.covers(28.2096, 83.9856, null)) // Pokhara
        assertTrue(bangladesh.covers(21.4200, 91.9750, null)) // Cox's Bazar, on the beach
        assertTrue(bangladesh.covers(24.8949, 91.8687, null)) // Sylhet
    }

    /** Khyber Pakhtunkhwa: Latin names, a rating with its own day; restaurants and positions are OpenStreetMap's. */
    @Test fun peshawarNaranAndKalamShowTheirStars() {
        val khyber = indicSources().first { it.id == "pk-kpfsa-star" } as IndicSource
        assertTrue(khyber.size() > 140)
        val moon = khyber.ask("MOON Restaurant", 34.90, 73.65)!!
        assertEquals("Rating: 4 of 5 stars, good (score 79 of 100)", moon.headline)
        assertEquals(InspectionStatus.PASS, moon.status)
        assertTrue(moon.lastDate.startsWith("2026-"))
        assertEquals("5", khyber.ask("Hayat Hotel", 34.83, 71.84)?.grade)
        val cod = khyber.ask("Mr Cod", 34.00, 71.49)!!
        assertEquals("Rating: 0 of 5 stars, major improvement needed (score 52 of 100)", cod.headline)
        assertEquals(InspectionStatus.FAIL, cod.status)
        assertEquals("2", khyber.ask("Khurak Mahal", 34.63, 72.00)?.grade)
        assertEquals("the name as Google writes it", "0", khyber.ask("Mr Cod Peshawar Town", 33.9972, 71.4923)?.grade)
        assertNull(khyber.ask("Mr Cod", 33.70, 73.05)) // Islamabad
        assertNull(khyber.ask("Chief Burger", 34.00, 71.49)) // "Chief Grill" is rated there too
        assertFalse(khyber.covers(34.5281, 69.1723, null)) // Kabul
        assertTrue(khyber.covers(34.0151, 71.5249, null))
    }
}
