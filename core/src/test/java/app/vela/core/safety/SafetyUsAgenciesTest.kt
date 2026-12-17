package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-crimeus-1201: the bundled US agency table, its resolution from a view center, and its agreement with the place sheet's classifier. */
class SafetyUsAgenciesTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)
    private val sanFrancisco = LatLng(37.7749, -122.4194)
    private val seattle = LatLng(47.6062, -122.3321)
    private val ruralYolo = LatLng(38.70, -121.95)
    private val ruralAlpine = LatLng(38.60, -119.80)

    @Test fun `the bundle holds the newest full year with cities, sheriffs and states`() {
        val t = UsAgencies.table
        assertTrue(t.year >= 2025)
        assertTrue(t.larcenyPeer in 500.0..3000.0)
        assertTrue(t.agencies.count { it.kind == 'C' } > 8000)
        assertTrue(t.agencies.count { it.kind == 'K' } > 2400)
        assertTrue(t.agencies.count { it.kind == 'S' } >= 50)
        assertTrue(t.agencies.filter { it.kind != 'N' }.all { it.population > 0 || it.kind == 'K' })
    }

    @Test fun `davis resolves to its own city agency`() {
        val p = UsAgencies.at(davis)!!
        assertEquals(UsScope.CITY, p.scope)
        assertEquals("Davis", p.name)
        assertEquals("Davis, CA", p.row.name)
        assertEquals("US", p.row.iso2)
        assertEquals(2025, p.row.year)
        assertTrue(p.row.population in 60_000..75_000)
    }

    @Test fun `sacramento san francisco and seattle keep their bundled city rows`() {
        assertEquals("Sacramento", SafetyWorld.cityAt(sacramento)?.name)
        assertEquals("San Francisco", SafetyWorld.cityAt(sanFrancisco)?.name)
        assertEquals("Seattle", SafetyWorld.cityAt(seattle)?.name)
    }

    @Test fun `a rural point resolves to its county sheriff`() {
        val yolo = UsAgencies.at(ruralYolo)!!
        assertEquals(UsScope.COUNTY, yolo.scope)
        assertEquals("Yolo County", yolo.name)
        val alpine = UsAgencies.at(ruralAlpine)!!
        assertEquals(UsScope.COUNTY, alpine.scope)
        assertEquals("Alpine County", alpine.name)
        // The sheet's world lookup reaches the same row, so the sheet and the map name one place.
        assertEquals("Yolo County, CA", SafetyWorld.cityAt(ruralYolo)?.name)
    }

    @Test fun `a county with no agency row reads its state and a point outside the country reads nothing`() {
        val t = UsAgencies.parse(
            "#us-agencies v1 year=2025 larceny_peer=1100.0\n" +
                "N\tZZ\tQuiet County\t40.000\t-100.000\t30.0\n" +
                "K\tZZ\tBusy County\t40.000\t-99.000\t30.0\t50000\t2025\t100\t2\t10\t60\t900\t100\t700\t90\n" +
                "S\tZZ\tZZ\t0.000\t0.000\t0.0\t900000\t2025\t2000\t30\t300\t1200\t20000\t3000\t15000\t2000\n",
        )
        assertEquals(3, t.agencies.size)
        val quiet = UsAgencies.at(LatLng(40.0, -100.1), t)!!
        assertEquals(UsScope.STATE, quiet.scope)
        assertEquals("ZZ", quiet.name)
        assertEquals(900_000L, quiet.row.population)
        assertEquals(UsScope.COUNTY, UsAgencies.at(LatLng(40.0, -98.95), t)!!.scope)
        assertNull(UsAgencies.at(LatLng(10.0, 10.0), t))
        assertNull(SafetyUsLocal.at(LatLng(51.5074, -0.1278)))
    }

    @Test fun `chips follow the real categories and car break-ins stays off for vehicle theft`() {
        val l = SafetyUsLocal.at(davis)!!
        assertTrue(SafetyCategory.VIOLENCE in l.chipCategories)
        assertTrue(SafetyCategory.THEFT_PERSON in l.chipCategories)
        // Motor vehicle theft is not theft from a vehicle: it counts toward the level but never enables the Car break-ins chip.
        assertFalse(SafetyCategory.VEHICLE in l.chipCategories)
        assertTrue(SafetyCategory.VEHICLE in l.item.byCategory)
        assertTrue(l.item.local)
        assertEquals("Davis", l.item.name)
    }

    @Test fun `the map label is the label the place sheet shows for the same place`() {
        for (p in listOf(davis, ruralYolo, ruralAlpine, sacramento, seattle)) {
            val sheet = SafetyClassifier.at(p)
            assertNotNull(sheet)
            assertTrue(sheet!!.label != CrimeLabel.NONE)
        }
        for (p in listOf(davis, ruralYolo, ruralAlpine)) {
            assertEquals(SafetyClassifier.at(p)!!.label, SafetyUsLocal.at(p)!!.label)
            assertEquals(SafetyClassifier.at(p)!!.areaName, SafetyWorld.cityAt(p)!!.name)
        }
    }

    @Test fun `larceny reads against the national larceny rate on the same source`() {
        val peer = SafetyWorld.peers["US"]!!
        assertEquals(UsAgencies.table.larcenyPeer, peer.ratesPer100k[SafetyCategory.THEFT_PERSON]!!, 0.001)
        // The existing violence, robbery and vehicle peer lines are untouched.
        assertTrue(SafetyCategory.VIOLENCE in peer.ratesPer100k && SafetyCategory.ROBBERY in peer.ratesPer100k)
    }

    @Test fun `general larceny is a Theft kind and never theft from the person`() {
        assertEquals("Theft", SafetyClassifier.kind("theft")!!.name)
        assertEquals("Theft from the person", SafetyClassifier.kind("theft_person")!!.name)
        val cls = SafetyClassifier.at(davis)!!
        val theft = cls.categories.first { it.key == "theft" }
        assertEquals("Theft", theft.name)
        assertTrue(theft.included && (theft.count ?: 0) > 1000)
        assertTrue(cls.categories.none { it.key == "theft_person" })
    }
}
