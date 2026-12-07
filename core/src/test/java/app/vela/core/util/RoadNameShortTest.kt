package app.vela.core.util

import org.junit.Assert.assertEquals
import org.junit.Test

class RoadNameShortTest {
    @Test fun typesAndTrailingDirections() {
        assertEquals("Covell Blvd", RoadNameShort.shorten("Covell Boulevard"))
        assertEquals("W Covell Blvd", RoadNameShort.shorten("West Covell Boulevard"))
        assertEquals("Rhode Island Ave NE", RoadNameShort.shorten("Rhode Island Avenue Northeast"))
        assertEquals("E 8th St", RoadNameShort.shorten("East 8th Street"))
    }

    @Test fun theNameItselfIsKept() {
        assertEquals("North Ave", RoadNameShort.shorten("North Avenue"))
        assertEquals("Court St", RoadNameShort.shorten("Court Street"))
        assertEquals("Broadway", RoadNameShort.shorten("Broadway"))
        assertEquals("I 80", RoadNameShort.shorten("I 80"))
    }

    @Test fun theRoadInsideAnInstruction() {
        assertEquals("Turn right onto Court St", RoadNameShort.inText("Turn right onto Court Street", "Court Street"))
        assertEquals("Continue onto Rhode Island Ave NE", RoadNameShort.inText("Continue onto Rhode Island Avenue Northeast", "Rhode Island Avenue Northeast"))
        assertEquals("Turn left", RoadNameShort.inText("Turn left", null))
        assertEquals("Turn left onto Broadway", RoadNameShort.inText("Turn left onto Broadway", "Broadway"))
        // The text names the road another way: untouched.
        assertEquals("Continue onto CA 113", RoadNameShort.inText("Continue onto CA 113", "Richards Boulevard"))
        assertEquals("Elm Jct", RoadNameShort.shorten("Elm Junction"))
    }

    @Test fun aSignDestinationIsShortenedOnlyWhenItIsAStreet() {
        assertEquals("J St", RoadNameShort.destination("J Street"))
        assertEquals("Russell Blvd", RoadNameShort.destination("Russell Boulevard"))
        assertEquals("South Lake Tahoe", RoadNameShort.destination("South Lake Tahoe"))
        assertEquals("North Highlands", RoadNameShort.destination("North Highlands"))
        assertEquals("Downtown", RoadNameShort.destination("Downtown"))
    }

    @Test fun aStreetIsKnownByItsStreetWordLongOrShort() {
        assertEquals(true, RoadNameShort.isStreet("J Street"))
        assertEquals(true, RoadNameShort.isStreet("J St"))
        assertEquals(false, RoadNameShort.isStreet("Downtown"))
        assertEquals(false, RoadNameShort.isStreet("Street"))
        assertEquals(false, RoadNameShort.isStreet("South Lake Tahoe"))
    }

    @Test fun theClosingStreetWordIsFound() {
        assertEquals("Blvd", RoadNameShort.trailingType("Russell Blvd"))
        assertEquals("St", RoadNameShort.trailingType("1st St"))
        assertEquals(null, RoadNameShort.trailingType("Rhode Island Ave NE"))
        assertEquals(null, RoadNameShort.trailingType("St"))
        assertEquals(null, RoadNameShort.trailingType("Sacramento"))
    }

    @Test fun aCompassWordAfterARouteNumberIsItsLetter() {
        assertEquals("Take the ramp on the right toward US 169 N: I 44, Tulsa",
            RoadNameShort.inText("Take the ramp on the right toward US 169 North: I 44, Tulsa", null))
        assertEquals("Merge onto I-44 W", RoadNameShort.inText("Merge onto I-44 Westbound", null))
        assertEquals("Take exit 18 toward CA 113 S", RoadNameShort.inText("Take exit 18 toward CA 113 South", null))
        // A direction in a place's name, or with no route number before it, stays.
        assertEquals("Keep left toward North Highlands", RoadNameShort.inText("Keep left toward North Highlands", null))
        assertEquals("Turn right onto W Covell Blvd", RoadNameShort.inText("Turn right onto West Covell Boulevard", "West Covell Boulevard"))
    }

    @Test fun otherLanguagesPassThrough() {
        assertEquals("Rue de la Paix", RoadNameShort.shorten("Rue de la Paix"))
        assertEquals("Hauptstraße", RoadNameShort.shorten("Hauptstraße"))
        // An English street word in another language's name is that language's word.
        assertEquals("Rue de la Place", RoadNameShort.shorten("Rue de la Place"))
        assertEquals("Turn right onto Rue de la Place", RoadNameShort.inText("Turn right onto Rue de la Place", "Rue de la Place"))
        // English small words do not make a name foreign.
        assertEquals("Avenue of the Stars", RoadNameShort.shorten("Avenue of the Stars"))
        assertEquals("Isle of Palms Ct", RoadNameShort.shorten("Isle of Palms Court"))
    }

    @Test fun onlyTheStreetWordThatClosesTheNameIsShortened() {
        assertEquals("Supreme Court Dr", RoadNameShort.shorten("Supreme Court Drive"))
        assertEquals("Lake Boulevard Ext", RoadNameShort.shorten("Lake Boulevard Ext"))
        // Before a route number it is the street word of a numbered road.
        assertEquals("County Rd 98", RoadNameShort.shorten("County Road 98"))
        assertEquals("County Rd E8", RoadNameShort.shorten("County Road E8"))
        assertEquals("Old Hwy 40", RoadNameShort.shorten("Old Highway 40"))
    }
}
