package app.vela.core.area

import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.parse.PopularTimesParser
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every way a city opens ends in the same sheet with the "When to visit" card. Real replies (resources/area/whenpath):
 * the search reply of Lyon and Sacramento and the focused details reply the sheet asks for. Each open path is replayed as the state the
 * view model sees: what the pick carries, then what the replies add, and what [AreaOpenPolicy] decides at each stage.
 */
class AreaOpenPolicyTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun res(n: String) = javaClass.getResource("/area/whenpath/$n.txt")!!.readText()
    private fun hit(name: String) = SearchParser.parse(name, GoogleResponse.parse(res("search_$name")), davis).places.first()
    private fun details(name: String) = PopularTimesParser.parse(res("details_$name"), hit(name).featureId)!!

    private val climate = ClimateTable((1..12).map { MonthlyClimate(it, ClimateOrder.labelFor(it), 10.0, 2.0) }, ClimateSource.OPEN_METEO)
    private fun sections(p: Place, travel: TravelSeasons? = null) =
        AreaSheetPolicy.sections(AreaSheetBuilder.build(p, openMeteoClimate = climate, currentMonth = 11, travel = travel))

    /** A suggestion row: id and feature id, the name and the country line, no type and no category (SuggestParser). */
    private fun suggestionRow(name: String): Place = hit(name).let {
        Place(id = it.featureId!!, name = it.name, location = it.location, address = it.address, featureId = it.featureId)
    }

    /** A recent or saved place keeps only id, name, point and address (SavedPlace). */
    private fun recent(name: String): Place = SavedPlace.of(suggestionRow(name)).toPlace()

    private fun step(p: Place?, loadedFor: String? = null, loading: Boolean = false, prechecked: String? = null) =
        AreaOpenPolicy.step(p, loadedFor, loading, prechecked)

    @Test fun suggestionRowLoadsTheSheetWhenTheSearchReplyNamesTheType() {
        for (n in listOf("Lyon", "Sacramento")) {
            val row = suggestionRow(n)
            assertFalse(AreaClassifier.isArea(row))
            assertEquals(AreaOpenPolicy.Step.NONE, step(row, loading = true)) // details still coming: wait
            val typed = row.copy(areaType = hit(n).areaType) // mergeDetails with the search hit's type
            assertEquals(AreaOpenPolicy.Step.LOAD, step(typed))
            assertTrue(AreaSection.CLIMATE in sections(typed))
            assertEquals(AreaOpenPolicy.Step.NONE, step(typed, loadedFor = typed.id)) // one load per open
        }
    }

    @Test fun recentAndSavedPlacesLoadTheSheetWhenTheDetailsReplyNamesTheType() {
        for (n in listOf("Lyon", "Sacramento")) {
            val saved = recent(n) // nothing but id, name, point and address
            assertEquals(AreaOpenPolicy.Step.NONE, step(saved, loading = true))
            val typed = saved.copy(areaType = details(n).areaType)
            assertEquals("locality", typed.areaType)
            assertEquals(AreaOpenPolicy.Step.LOAD, step(typed))
            assertTrue(AreaSection.CLIMATE in sections(typed))
        }
    }

    @Test fun mapLabelResultsListAndRestoreArriveTypedAndLoadOnce() {
        for (n in listOf("Lyon", "Sacramento")) {
            val typed = hit(n) // a label tap and a results row resolve to the search hit; a restore stores its type
            assertEquals(AreaOpenPolicy.Step.LOAD, step(typed))
            assertTrue(AreaSection.CLIMATE in sections(typed))
            assertEquals(AreaOpenPolicy.Step.NONE, step(typed, loadedFor = typed.id))
        }
    }

    @Test fun anUntypedPlaceThatNeverGetsATypeIsAskedOnceAfterTheDetailsSettle() {
        val row = suggestionRow("Lyon")
        assertEquals(AreaOpenPolicy.Step.TRAVEL_PRECHECK, step(row))
        assertEquals(AreaOpenPolicy.Step.NONE, step(row, prechecked = row.id))
        val city = row.copy(areaType = AreaOpenPolicy.CITY_TYPE)
        assertEquals(AreaKind.CITY, AreaClassifier.classify(city))
        assertTrue(AreaSection.CLIMATE in sections(city))
    }

    @Test fun onlyAPlainPlaceNamePassesThePrecheck() {
        val base = Place(id = "g:x", name = "Turin", location = LatLng(45.07, 7.69), address = "Metropolitan City of Turin, Italy")
        assertTrue(AreaOpenPolicy.isUntypedCandidate(base))
        assertFalse(AreaOpenPolicy.isUntypedCandidate(base.copy(rating = 4.5)))
        assertFalse(AreaOpenPolicy.isUntypedCandidate(base.copy(category = "Restaurant")))
        assertFalse(AreaOpenPolicy.isUntypedCandidate(base.copy(hours = listOf("Mon 9-5"))))
        assertFalse(AreaOpenPolicy.isUntypedCandidate(base.copy(address = "12 Main St, Turin")))
        assertFalse(AreaOpenPolicy.isUntypedCandidate(base.copy(name = "1451 W Covell Blvd")))
        assertFalse(AreaOpenPolicy.isUntypedCandidate(base.copy(id = "pin:1,2", name = "Dropped pin")))
        assertFalse(AreaOpenPolicy.isUntypedCandidate(base.copy(areaType = "locality")))
    }

    @Test fun turinFixtureResolvesAsACityAndGetsTheCard() {
        val turin = Place(id = "g:turin", name = "Turin", location = LatLng(45.07, 7.69), address = "Metropolitan City of Turin, Italy")
        val d = TravelWhenToVisit.destinations(javaClass.getResource("/area/travel/world-ac-Turin.txt")!!.readText())
        val where = TravelWhenToVisit.whereIs(turin.name, turin.address, turin.location)
        assertTrue(TravelWhenToVisit.pick(d, where, cityOnly = true) != null)
        assertTrue(AreaSection.CLIMATE !in sections(turin)) // as a plain place: no card
        assertTrue(AreaSection.CLIMATE in sections(turin.copy(areaType = AreaOpenPolicy.CITY_TYPE)))
    }

    @Test fun aRegionTypedCityCarriesTheCardOnlyWithItsTravelPage() {
        val tokyo = SearchParser.parse("Tokyo", GoogleResponse.parse(javaClass.getResource("/area/whenvisit/Tokyo.txt")!!.readText()), davis).places.first()
        val seasons = TravelWhenToVisit.parse(javaClass.getResource("/area/travel/world-when-Tokyo.txt")!!.readText())!!
        assertEquals(AreaKind.REGION, AreaClassifier.classify(tokyo))
        assertTrue(AreaSection.CLIMATE in sections(tokyo, seasons))
        assertTrue(AreaSection.CLIMATE !in sections(tokyo))
    }

    @Test fun aCountryAndANeighborhoodNeverCarryTheCard() {
        val country = Place(id = "g:c", name = "Japan", location = LatLng(36.0, 138.0), areaType = "country")
        val hood = Place(id = "g:h", name = "Midtown", location = LatLng(38.57, -121.48), areaType = "neighborhood")
        assertTrue(AreaSection.CLIMATE !in sections(country, TravelSeasons(emptyMap(), listOf(1), listOf(2))))
        assertTrue(AreaSection.CLIMATE !in sections(hood, TravelSeasons(emptyMap(), listOf(1), listOf(2))))
        assertEquals(AreaOpenPolicy.Step.LOAD, step(country)) // the sheet still loads: description, region line
    }

    @Test fun aBusinessOrNothingNeverLoads() {
        val shop = Place(id = "g:s", name = "Lyon Bakery", location = davis, category = "Bakery", rating = 4.4, address = "1 Main St")
        assertEquals(AreaOpenPolicy.Step.NONE, step(shop))
        assertEquals(AreaOpenPolicy.Step.NONE, step(null))
    }
}
