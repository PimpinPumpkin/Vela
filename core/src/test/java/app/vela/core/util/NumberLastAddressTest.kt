package app.vela.core.util

import app.vela.core.data.OfflineAddressStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A street and a number with no word for "street" (issue #1210), from the phone's own addresses. */
class NumberLastAddressTest {
    @Test fun `a street name then a number is read, in either script`() {
        assertEquals("12" to "Кнеза Милоша", AddressQuery.numberLast("Кнеза Милоша 12"))
        assertEquals("12" to "Kneza Miloša", AddressQuery.numberLast("Kneza Miloša 12, Beograd"))
        // It may be a name, so it is still no address to the online search.
        assertNull(AddressQuery.parse("Кнеза Милоша 12"))
        assertFalse(OfflineAddressStore.looksLikeAddress("Kneza Miloša 12"))
    }

    @Test fun `an address read as one already, a highway and a bare word are not`() {
        assertNull(AddressQuery.numberLast("12 Кнеза Милоша"))
        assertNull(AddressQuery.numberLast("Hauptstraße 42"))
        assertNull(AddressQuery.numberLast("Route 66"))
        assertNull(AddressQuery.numberLast("coffee"))
    }

    @Test fun `only the street of exactly that name counts`() {
        assertTrue(OfflineAddressStore.isStreet("Кнеза Милоша", listOf("кнеза", "милоша")))
        assertTrue(OfflineAddressStore.isStreet("улица Кнеза Милоша", listOf("кнеза", "милоша")))
        assertTrue(OfflineAddressStore.isStreet("Antioch Drive", listOf("antioch")))
        assertFalse("39 Pierce Street is not Pier 39", OfflineAddressStore.isStreet("Pierce Street", listOf("pier")))
        assertFalse(OfflineAddressStore.isStreet("Кнеза Михаила", listOf("кнеза", "милоша")))
        assertFalse(OfflineAddressStore.isStreet("Studio Park Drive", listOf("studio")))
    }

    @Test fun `the house leads unless a place has that very name`() {
        fun place(name: String) = app.vela.core.model.Place(id = name, name = name, location = app.vela.core.model.LatLng(44.8066, 20.4590))
        assertTrue(OfflineAddressStore.leads("Кнеза Милоша 12", listOf(place("Кафе Кнеза Милоша"))))
        assertFalse(OfflineAddressStore.leads("Pier 39", listOf(place("Pier 39"))))
        assertFalse(OfflineAddressStore.leads("pier 39", listOf(place("Aquarium at Pier 39"))))
        assertTrue(OfflineAddressStore.leads("12 Кнеза Милоша", listOf(place("12 Кнеза Милоша"))))
        assertFalse(OfflineAddressStore.leads("coffee", emptyList()))
    }

    @Test fun `Serbian Latin becomes Cyrillic letter for letter`() {
        assertEquals("кнеза милоша", SerbianScript.cyrillic("Kneza Miloša"))
        assertEquals("љубе недића", SerbianScript.cyrillic("Ljube Nedića"))
        assertEquals("џона кенедија", SerbianScript.cyrillic("Džona Kenedija"))
        assertEquals("његошева", SerbianScript.cyrillic("Njegoševa"))
        assertNull("w is not a Serbian letter", SerbianScript.cyrillic("West Covell"))
        assertNull(SerbianScript.cyrillic("12"))
        assertEquals(listOf("кнеза", "милоша"), OfflineAddressStore.cyrillicWords("Kneza Miloša"))
    }
}
