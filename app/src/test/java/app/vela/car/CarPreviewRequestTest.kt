package app.vela.car

import app.vela.car.screen.CarPreviewRequest
import app.vela.core.data.MapDataSource
import app.vela.core.data.RoutingPrefs
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CarPreviewRequestTest {
    @Test fun goNamesOnlyTheSelectedAlternateWithItsOriginalRequest() = runBlocking {
        val from = LatLng(38.5449, -121.7405)
        val to = LatLng(38.5816, -121.4944)
        val first = Route(listOf(from, to), emptyList(), 25_000.0, 1800.0, null)
        val alternate = first.copy(provisional = true)
        val named = alternate.copy(provisional = false)
        val calls = mutableListOf<List<Any?>>()
        val data = Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, method, args ->
            calls += args.dropLast(1) // the suspend call's continuation
            when (method.name) {
                "directions" -> listOf(first, alternate)
                "nameRoute" -> named
                else -> error("Unexpected request: ${method.name}")
            }
        } as MapDataSource

        fun avoids(tolls: Boolean, highways: Boolean, ferries: Boolean) {
            RoutingPrefs.avoidTolls = tolls
            RoutingPrefs.avoidHighways = highways
            RoutingPrefs.avoidFerries = ferries
        }
        val saved = Triple(RoutingPrefs.avoidTolls, RoutingPrefs.avoidHighways, RoutingPrefs.avoidFerries)
        try {
            for (i in 0..2) {
                val tolls = i == 0; val highways = i == 1; val ferries = i == 2
                avoids(tolls, highways, ferries)
                val request = CarPreviewRequest(data, from, to)
                val routes = request.routes()
                avoids(!tolls, !highways, !ferries)
                assertSame(first, request.name(routes[0]))
                assertSame(named, request.name(routes[1]))
                assertEquals(listOf(
                    listOf(from, to, TravelMode.DRIVE, emptyList<LatLng>(), tolls, highways, ferries, false, null, null, emptyList<LatLng>(), null),
                    listOf(alternate, from, to, TravelMode.DRIVE, tolls, highways, ferries, null),
                ), calls)
                calls.clear()
            }
        } finally {
            avoids(saved.first, saved.second, saved.third)
        }
    }
}
