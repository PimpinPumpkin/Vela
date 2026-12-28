package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lists whose addresses are words (InspectionListed.kt), on the tables that ship; the restaurants and their streets are OpenStreetMap's, the address form is the map's. */
class InspectListedTest {
    private val ecuador = listedSources().first { it.id == "ec-arcsa" } as ListedSource
    private fun ask(name: String, address: String?) = runBlocking { ecuador.lookup(name, address, 0.0, -85.0) }

    @Test fun ecuadorsRatedRestaurantsAreFoundByNameTownAndStreet() {
        assertTrue(ecuador.size() > 500)
        val cases = listOf(
            Triple("Forno di Fango", "Avenida 24 de Mayo, Loja, Ecuador", "2025-07-10"),
            Triple("Caf\u00e9 Paris", "Avenida Daniel Le\u00f3n Borja, Riobamba 060104, Ecuador", "2025-03-28"),
            Triple("McDonald's", "Circunvalaci\u00f3n Sur, Cuenca, Ecuador", "2025-03-13"),
            Triple("Chifa Bangkok", "Antonio Jos\u00e9 de Sucre, Catamayo, Ecuador", "2025-03-14"),
            Triple("Chesco Pizzeria", "Pichincha, Machala, Ecuador", "2025-10-27"),
        )
        for ((name, address, date) in cases) {
            val r = ask(name, address)!!
            assertEquals(name, date, r.lastDate)
            assertEquals("Rated A for hygiene", r.headline)
            assertEquals("CERTIFIED", r.kind)
            assertEquals(InspectionStatus.PASS, r.status)
        }
        // the zone of Galapagos and Guayas gives the year only; a map says Puerto Ayora for the canton Santa Cruz
        val darwin = ask("El Muelle de Darwin", "Av. Charles Darwin, Puerto Ayora, Ecuador")!!
        assertEquals("Rated A for hygiene in 2025", darwin.headline)
        assertEquals("", darwin.lastDate)
    }

    @Test fun aBranchOnAnotherStreetOrInAnotherTownShowsNothing() {
        assertNull(ask("KFC", "Avenida Quito, Santo Domingo, Ecuador"))
        assertNull(ask("Forno di Fango", "Avenida 24 de Mayo, Cuenca, Ecuador"))
        // words every address holds are no street, and one letter is another business
        assertNull(ask("Toffee", "Avenida General Enr\u00edquez, Sangolqu\u00ed, Ecuador"))
        assertNull(ask("Pap\u00e1 Pizza", "General Rumi\u00f1ahui, Sangolqu\u00ed, Ecuador"))
    }

    /** The map gives some places no street, and no town either: the whole name decides there, by the town in the address or by the position, and only when it stands there once. */
    @Test fun aPlaceWithoutAStreetIsFoundByItsWholeNameInItsTown() = runBlocking {
        val puyo = -1.4860 to -77.9980
        for (address in listOf("Calle Azuay, Puyo, Ecuador", "GXXX+5V, Puyo, Ecuador", "Puyo 160101, Ecuador", "Ecuador", null)) {
            assertEquals("$address", "2025-08-04", ecuador.lookup("Victorino's Restaurante", address, puyo.first, puyo.second)?.lastDate)
        }
        assertEquals("2025-08-04", ecuador.lookup("Victorino's Restaurante", "Esmeraldas, Puyo, Ecuador", 0.0, -85.0)?.lastDate) // a street the list breaks in two
        assertEquals("2025-07-10", ecuador.lookup("Forno di Fango", "Loja, Ecuador", 0.0, -85.0)?.lastDate)
        assertNull(ecuador.lookup("Victorino's Restaurante", "Ecuador", -2.9000, -79.0050)) // Cuenca
        assertNull(ecuador.lookup("Victorino's Bar y Karaoke Amazonas", "Puyo, Ecuador", puyo.first, puyo.second))
        assertNull(ecuador.lookup("KFC", "Cuenca, Ecuador", -2.9000, -79.0050)) // several houses
        assertNull(ecuador.lookup("Forno di Fango", null, 0.0, -85.0))
    }

    /** One reading of the listed names: no stray blank at an apostrophe, no broken word, no company ending, no doubled blank. */
    @Test fun ecuadorsNamesAreReadClean() {
        val names = javaClass.getResourceAsStream("/app/vela/core/inspect/listed_ec.tsv.gz")!!.let { java.util.zip.GZIPInputStream(it) }.bufferedReader(Charsets.UTF_8).readLines().map { it.split('\t') }
        for (f in names) {
            assertEquals(f[0], 6, f.size)
            assertFalse(f[0], Regex("' S\\b|[\u00b4`\u2018\u2019\u201c\u201d]|  |S\\.A\\.|LTDA").containsMatchIn(f[0]))
            assertTrue(f[0], f[5].isNotEmpty())
        }
        for (n in listOf("VICTORINO'S", "EMBUTIDOS LA ANDALUZA DELI", "MCDONALD'S MACHALA")) assertTrue(n, names.any { it[0] == n })
    }

    /** Seen on 2026-12-26: a place in Bangladesh was asked of India's register first. A capital asks its own country's sources only. */
    @Test fun aCountryIsAskedOfItsOwnSourcesOnly() {
        val all = FoodInspections.catalog(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.OkHttpSafetyHttp()), InspectionHttp { null })
        fun at(lat: Double, lng: Double) = all.filter { it.covers(lat, lng, null) }.map { it.id }
        assertEquals(listOf("bd-bfsa"), at(23.7806, 90.4070)) // Dhaka
        assertEquals(listOf("bd-bfsa"), at(24.8949, 91.8687)) // Sylhet
        assertEquals(listOf("np-dftqc"), at(27.7089, 85.3206)) // Kathmandu
        assertEquals(listOf("pk-kpfsa-star", "pk-pfa-star"), at(34.0080, 71.5785)) // Peshawar, by the line to Punjab
        assertEquals(emptyList<String>(), at(6.9271, 79.8612)) // Colombo
        assertTrue("in-fssai-hygiene" !in at(31.5204, 74.3587)) // Lahore
        for ((lat, lng) in listOf(28.6139 to 77.2090, 22.5726 to 88.3639, 25.5788 to 91.8933)) assertEquals(listOf("in-fssai-hygiene"), at(lat, lng)) // New Delhi, Kolkata, Shillong
        assertEquals(listOf("ec-arcsa"), at(-0.2202, -78.5123))
        assertEquals(listOf("gu-dph"), at(13.4882, 144.7815)) // Tamuning
    }

    @Test fun theListAnswersForItsCountryOnly() {
        assertTrue(ecuador.covers(-0.2202, -78.5123, null)) // Quito
        assertTrue(ecuador.covers(-0.7432, -90.3138, null)) // Puerto Ayora, Galapagos
        assertTrue(ecuador.covers(-2.1900, -79.8800, null)) // Guayaquil, by the river
        assertFalse(ecuador.covers(-3.5669, -80.4515, null)) // Tumbes, Peru
        assertFalse(ecuador.covers(0.8285, -77.6413, null)) // Ipiales, Colombia
        assertTrue(FoodInspections.catalog(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.OkHttpSafetyHttp()), InspectionHttp { null }).any { it.id == "ec-arcsa" })
    }

    /** Guam gives a village and no street: the whole name must agree, and a permit given back stands above its suspension. */
    @Test fun guamsGradesAreFoundByWholeNameAndVillage() {
        val guam = listedSources().first { it.id == "gu-dph" } as ListedSource
        fun ask(name: String, address: String) = runBlocking { guam.lookup(name, address, 13.51, 144.80) }
        val olive = ask("Olive Garden", "Tamuning, 96913, Guam")!!
        assertEquals("Grade A, 0 demerits", olive.headline)
        assertEquals(listOf("2025-11-17", "2025-11-14"), olive.history.map { it.date })
        assertEquals("Sanitary permit suspended, 3 demerits", olive.history[1].result)
        assertEquals("Grade B, 16 demerits", ask("Arashi Bowl Guam", "Marine Corps Dr, Dededo, 96929, Guam")!!.headline)
        assertEquals("Grade A, 1 demerit", ask("Ruby Tuesday", "197 Chalan San Antonio, Tamuning, 96913, Guam")!!.headline)
        // the names as Google writes them, seen on a phone on 2026-12-25; the address may leave the village out
        for (a in listOf("Marine Corps Dr, Tamuning, 96913, Guam", "Marine Corps Dr, 96913, Guam", null)) {
            fun at(name: String) = runBlocking { guam.lookup(name, a, 13.4950, 144.7820) }?.headline
            assertEquals("$a", "Grade A, 0 demerits", at("Olive Garden Italian Restaurant"))
            assertEquals("$a", "Grade A, 1 demerit", at("Ruby Tuesday Restaurant"))
            assertEquals("$a", "Grade A, 5 demerits", at("Lone Star Steakhouse"))
            assertNull("$a", at("Lone Star Grill"))
            assertNull("$a", at("Olive Garden - Micronesia Mall"))
            assertNull("$a", at("Taste of India"))
            assertNull("$a", at("Taste Italian Restaurant"))
        }
        assertNull(runBlocking { guam.lookup("Olive Garden", "Merizo, 96916, Guam", 13.2660, 144.6700) })
        assertTrue(guam.covers(13.5139, 144.8070, null))
        assertFalse(guam.covers(15.2137, 145.7546, null)) // Saipan
    }

    @Test fun surabayasListKnowsTheBranchByStreetAndNumber() {
        val city = listedSources().first { it.id == "id-surabaya" } as ListedSource
        fun ask(name: String, address: String) = runBlocking { city.lookup(name, address, -7.27, 112.74) }
        val r = ask("Excelso Tidar", "Jl. Tidar No.350, Sawahan, Kec. Sawahan, Surabaya, Jawa Timur 60251, Indonesia")!!
        assertEquals("Meets the hygiene requirements (list of June 2026)", r.headline)
        assertEquals("CERTIFIED", r.kind)
        assertEquals("", r.lastDate)
        assertTrue(ask("Mie Gacoan Ambengan", "Jl. Ambengan No.49, Ketabang, Kec. Genteng, Surabaya, Jawa Timur 60272, Indonesia") != null)
        assertNull(ask("Pizza Hut", "Jl. Ahmad Yani No.21, Gayungan, Surabaya, Jawa Timur, Indonesia"))
        assertNull(ask("Pizza Hut", "Jl. Mulyosari No.300, Surabaya, Jawa Timur, Indonesia"))
        // the name as Google writes it: it says the branch, so neither the number nor the city's name in the address matters
        for (a in listOf("Jl. Ambengan No.51, Ketabang, Kec. Genteng, Surabaya, Jawa Timur 60272, Indonesia", "Jl. Ambengan, Kota SBY, Jawa Timur, Indonesia")) {
            assertEquals(a, "Meets the hygiene requirements (list of June 2026)", ask("Mie Gacoan - Ambengan", a)?.headline)
        }
        assertNull(ask("Mie Gacoan - Sidoarjo", "Jl. Pahlawan No.1, Sidoarjo, Jawa Timur, Indonesia"))
        assertNull(runBlocking { city.lookup("Excelso", "Jl. Tidar No.350, Malang, Jawa Timur, Indonesia", -7.9700, 112.6300) })
    }
}
