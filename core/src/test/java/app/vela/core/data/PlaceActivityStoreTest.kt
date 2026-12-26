package app.vela.core.data

import app.vela.core.model.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the store keeps of what was done with places (made-up places at the Davis fixture). */
class PlaceActivityStoreTest {
    private fun did(id: String, kind: String, minute: Long) = PlaceActivity(SavedPlace(id, "Place $id", 38.5449, -121.7405), kind, minute * 60_000L)
    private fun seen(list: List<PlaceActivity>) = list.map { "${it.place.id} ${it.kind} ${it.at / 60_000L}" }

    @Test fun `the same thing done again within half an hour moves up instead of repeating`() {
        val list = PlaceActivityStore.merged(listOf(did("a", "viewed", 10), did("b", "viewed", 5)), did("a", "viewed", 30))
        assertEquals(listOf("a viewed 30", "b viewed 5"), seen(list))
    }

    @Test fun `later, or another thing, is an entry of its own`() {
        val first = listOf(did("a", "viewed", 10))
        assertEquals(listOf("a viewed 40", "a viewed 10"), seen(PlaceActivityStore.merged(first, did("a", "viewed", 40))))
        assertEquals(listOf("a called 11", "a viewed 10"), seen(PlaceActivityStore.merged(first, did("a", "called", 11))))
    }

    @Test fun `the oldest entries go`() {
        var list = emptyList<PlaceActivity>()
        repeat(PlaceActivityStore.CAP + 5) { list = PlaceActivityStore.merged(list, did("p$it", "viewed", it.toLong())) }
        assertEquals(PlaceActivityStore.CAP, list.size)
        assertEquals("p5", list.last().place.id)
    }
}
