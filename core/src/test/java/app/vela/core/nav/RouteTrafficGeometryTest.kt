package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TrafficSpan
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class RouteTrafficGeometryTest {
    private val davis = List(6) { LatLng(38.54, -121.75 + it * 0.0001) }
    private fun route(points: List<LatLng>, spans: List<TrafficSpan>) =
        Route(points, emptyList(), 50.0, 5.0, null, trafficSpans = spans)

    @Test fun `the first span containing the midpoint wins even at a repeated vertex`() {
        val points = listOf(davis.first()) + davis
        val meters = RouteProjection.cumulative(points)
        fun mid(i: Int) = (meters[i] + meters[i + 1]) / 2.0
        val spans = listOf(
            TrafficSpan(2, mid(2), 1.0),
            TrafficSpan(-1, 0.0, mid(3)),
            TrafficSpan(9, mid(4), 1.0),
            TrafficSpan(3, mid(5), 0.0),
        )
        val cache = RouteTrafficGeometry()
        assertArrayEquals(byteArrayOf(1, 1, 2, 0, 3, 0), cache.levelsFor(route(points, spans)))
    }

    @Test fun `the first lookup after a traffic edit or reroute uses the new inputs`() {
        val cache = RouteTrafficGeometry()
        val initial = route(davis, listOf(TrafficSpan(1, 0.0, 6.0)))
        assertArrayEquals(byteArrayOf(1, 0, 0, 0, 0), cache.levelsFor(initial))
        val meters = cache.metersFor(initial)
        val refresh = initial.copy(trafficSpans = listOf(TrafficSpan(3, 0.0, 6.0)))
        assertArrayEquals(byteArrayOf(3, 0, 0, 0, 0), cache.levelsFor(refresh))
        assertSame(meters, cache.metersFor(refresh))
        val longer = refresh.copy(polyline = davis.mapIndexed { i, p -> p.copy(lat = p.lat + i * 0.001) })
        assertArrayEquals(ByteArray(5), cache.levelsFor(longer))
        assertArrayEquals(ByteArray(5), cache.levelsFor(refresh.copy(trafficSpans = emptyList())))
    }

    @Test fun `heading and repeated draws reuse their inputs until the drive ends`() {
        val points = CountingList(davis)
        val spans = CountingList(listOf(TrafficSpan(3, 0.0, 6.0)))
        val route = route(points, spans)
        val cache = RouteTrafficGeometry()
        cache.retainOnly(route)
        assertEquals(0, points.reads)
        val meters = cache.metersFor(route)
        assertEquals(0, spans.reads)
        val levels = cache.levelsFor(route)
        val pointReads = points.reads
        val spanReads = spans.reads
        repeat(60) {
            cache.retainOnly(route)
            assertSame(meters, cache.metersFor(route))
            assertSame(levels, cache.levelsFor(route))
        }
        assertEquals(pointReads, points.reads)
        assertEquals(spanReads, spans.reads)
        cache.retainOnly(null)
        assertNotSame(meters, cache.metersFor(route))
        assertNotSame(levels, cache.levelsFor(route))
    }

    private class CountingList<T>(private val items: List<T>) : AbstractList<T>() {
        var reads = 0
        override val size get() = items.size
        override fun get(index: Int): T {
            reads++
            return items[index]
        }
    }
}
