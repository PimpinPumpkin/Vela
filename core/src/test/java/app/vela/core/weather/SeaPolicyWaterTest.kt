package app.vela.core.weather

import app.vela.core.weather.SeaPolicy.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

/** The water-row category rule: beaches and on-water places, shore-only pools, never businesses or indoor pools. */
class SeaPolicyWaterTest {

    @Test fun beachAndOnWaterCategoriesAreWater() {
        for (c in listOf("Beach", "Lido", "Public beach", "Bathing area", "Swimming area", "Surf spot", "Dive site", "Strand", "Plage", "Seebad",
            "Marina", "Harbor", "Harbour", "Fishing pier", "Ferry terminal", "Boat ramp", "Lake", "Fjord", "Bay", "Waterfront park")) {
            assertEquals(c, Kind.WATER, SeaPolicy.kind(c))
        }
    }

    @Test fun poolsAndBathsNeedTheShore() {
        for (c in listOf("Public bath", "Swimming pool", "Public swimming pool", "Bathhouse")) assertEquals(c, Kind.SHORE, SeaPolicy.kind(c))
    }

    @Test fun businessesAndIndoorPoolsGetNothing() {
        for (c in listOf(null, "", "Indoor swimming pool", "Yacht club", "Boat rental", "Marina hotel", "Beach resort", "Bar", "Restaurant",
            "Surf school", "Park", "Hotel", "Ferry service", "Tourist attraction")) {
            assertEquals(c.toString(), Kind.NONE, SeaPolicy.kind(c))
        }
    }

    @Test fun appliesToIsWaterOnly() {
        assertEquals(true, SeaPolicy.appliesTo("Ferry terminal"))
        assertEquals(false, SeaPolicy.appliesTo("Swimming pool"))
    }
}
