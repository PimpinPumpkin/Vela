package app.vela.core.data.transit

import app.vela.core.data.transit.TransitStationBadges.Region
import app.vela.core.data.transit.TransitStationBadges.Tier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitStationBadgesTest {
    private fun station(region: Region, tier: Tier, priority: Float, icon: String, vararg modes: String) {
        val expected = TransitStationBadges.Spec(tier, priority, icon)
        assertEquals("$region ${modes.toList()}", expected, TransitStationBadges.classifyStop(modes.toList(), region))
    }

    @Test fun berlinStationsClassifyIntoGoogleHierarchyAndGermanSigns() = with(TransitStationBadges) {
        station(Region.DE, Tier.HUB, 0f, ICON_DE_DB, "HIGHSPEED_RAIL", "LONG_DISTANCE", "REGIONAL_RAIL")
        station(Region.DE, Tier.HUB, 0f, ICON_DE_S_DB, "HIGHSPEED_RAIL", "LONG_DISTANCE", "REGIONAL_RAIL", "SUBURBAN", "SUBWAY")
        station(Region.DE, Tier.SUBURBAN, 2f, ICON_DE_TRAIN_SU, "REGIONAL_RAIL", "SUBURBAN", "SUBWAY", "TRAM")
        station(Region.DE, Tier.HUB, 1f, ICON_DE_TRAIN_S, "REGIONAL_RAIL", "SUBURBAN")
        station(Region.DE, Tier.SUBURBAN, 2f, ICON_DE_S_TRAM, "SUBURBAN", "TRAM")
        station(Region.DE, Tier.SUBURBAN, 2f, ICON_DE_S, "SUBURBAN")
        station(Region.DE, Tier.METRO, 3f, ICON_DE_U, "SUBWAY")
        station(Region.DE, Tier.SUBURBAN, 2f, ICON_DE_SU, "SUBURBAN", "SUBWAY")
        station(Region.DE, Tier.TRAM, 4f, ICON_TRAM, "TRAM", "BUS")
        station(Region.DE, Tier.BUS, 5f, ICON_BUS, "BUS")
    }

    @Test fun karlsruheTramTrainGetsTrainSBahnTramInsteadOfDbLogo() = with(TransitStationBadges) {
        station(Region.DE, Tier.HUB, 0f, ICON_DE_S_DB, "HIGHSPEED_RAIL", "LONG_DISTANCE", "REGIONAL_RAIL", "SUBURBAN")
        station(Region.DE, Tier.SUBURBAN, 2.5f, ICON_DE_TRAIN_S_TRAM, "REGIONAL_RAIL", "TRAM")
        station(Region.DE, Tier.HUB, 1f, ICON_TRAIN, "REGIONAL_RAIL")
    }

    @Test fun regionalSignFamiliesMatchAustriaUkFranceNordicsAndGlobal() = with(TransitStationBadges) {
        station(Region.AT, Tier.METRO, 3f, ICON_AT_U, "SUBWAY")
        station(Region.AT, Tier.HUB, 1f, ICON_AT_HUB_S, "REGIONAL_RAIL", "SUBURBAN")
        station(Region.CH, Tier.HUB, 0f, ICON_HUB, "HIGHSPEED_RAIL", "SUBURBAN")
        station(Region.GB_LONDON, Tier.METRO, 3f, ICON_GB_TUBE, "SUBWAY")
        station(Region.GB_LONDON, Tier.HUB, 1f, ICON_GB_TUBE_RAIL, "REGIONAL_RAIL", "SUBWAY")
        station(Region.FR_PARIS, Tier.SUBURBAN, 2f, ICON_FR_M_RER, "SUBWAY", "SUBURBAN")
        station(Region.NORDIC_T, Tier.METRO, 3f, ICON_NORDIC_T, "SUBWAY")
        station(Region.METRO_M_RED, Tier.METRO, 3f, ICON_EU_M, "SUBWAY")
        station(Region.DK, Tier.SUBURBAN, 2f, ICON_DK_S, "SUBURBAN")
        station(Region.GLOBAL, Tier.HUB, 0f, ICON_HUB, "LONG_DISTANCE")
    }

    @Test fun polygonRegionBeatsCrossBorderFeedPrefixAndRefinesLondonParis() = with(TransitStationBadges) {
        val crossBorder = listOf("hu-mav_1:008065969_0", "sk-zsr_8011160")
        assertEquals(Region.DE, resolveRegion(Region.DE, crossBorder, 52.525, 13.369))
        assertEquals(Region.GB_LONDON, resolveRegion(null, listOf("gb-dft_940GZZLUKSX"), 51.5308, -0.1238))
        assertEquals(Region.GB, resolveRegion(Region.GB, emptyList(), 53.4808, -2.2426))
        assertEquals(Region.FR_PARIS, resolveRegion(Region.FR, emptyList(), 48.8566, 2.3522))
    }

    @Test fun isStationStopFiltersOutBusesForCityZooms() = with(TransitStationBadges) {
        for (mode in listOf("HIGHSPEED_RAIL", "SUBURBAN", "SUBWAY")) assertTrue(isStationStop(listOf(mode), includeTrams = false))
        assertFalse(isStationStop(listOf("TRAM"), includeTrams = false))
        assertTrue(isStationStop(listOf("TRAM"), includeTrams = true))
        assertFalse(isStationStop(listOf("BUS"), includeTrams = true))
    }
}
