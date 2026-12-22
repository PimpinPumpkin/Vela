package app.vela.core.data.transit

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A GTFS-Realtime message built byte by byte. */
internal object AlertBytes {
    fun varint(o: ByteArrayOutputStream, v: Long) {
        var x = v
        while (x >= 0x80) { o.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }
        o.write(x.toInt())
    }
    fun field(o: ByteArrayOutputStream, f: Int, bytes: ByteArray) { varint(o, (f shl 3 or 2).toLong()); varint(o, bytes.size.toLong()); o.write(bytes) }
    fun num(o: ByteArrayOutputStream, f: Int, v: Long) { varint(o, (f shl 3).toLong()); varint(o, v) }
    fun msg(build: ByteArrayOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().also(build).toByteArray()

    /** TranslatedString with (language, text) pairs. */
    fun tr(vararg t: Pair<String, String>) = msg { t.forEach { (l, x) -> field(this, 1, msg { field(this, 1, x.toByteArray()); if (l.isNotEmpty()) field(this, 2, l.toByteArray()) }) } }

    /** EntitySelector: agency, route, stop, trip (trip id, route id) in that order, each optional. */
    fun sel(agency: String? = null, route: String? = null, stop: String? = null, trip: String? = null, tripRoute: String? = null, type: Int? = null) = msg {
        agency?.let { field(this, 1, it.toByteArray()) }
        route?.let { field(this, 2, it.toByteArray()) }
        type?.let { num(this, 3, it.toLong()) }
        if (trip != null || tripRoute != null) field(this, 4, msg { trip?.let { field(this, 1, it.toByteArray()) }; tripRoute?.let { field(this, 5, it.toByteArray()) } })
        stop?.let { field(this, 5, it.toByteArray()) }
    }

    fun alert(
        id: String, header: ByteArray? = null, desc: ByteArray? = null, url: ByteArray? = null, effect: Int? = null, cause: Int? = null,
        periods: List<Pair<Long, Long>> = emptyList(), sels: List<ByteArray> = emptyList(), deleted: Boolean = false,
    ) = msg {
        field(this, 1, id.toByteArray())
        if (deleted) num(this, 2, 1)
        field(this, 5, msg {
            periods.forEach { (s, e) -> field(this, 1, msg { if (s != 0L) num(this, 1, s); if (e != 0L) num(this, 2, e) }) }
            sels.forEach { field(this, 5, it) }
            cause?.let { num(this, 6, it.toLong()) }
            effect?.let { num(this, 7, it.toLong()) }
            url?.let { field(this, 8, it) }
            header?.let { field(this, 10, it) }
            desc?.let { field(this, 11, it) }
        })
    }

    fun feed(ts: Long, vararg entities: ByteArray) = msg {
        field(this, 1, msg { field(this, 1, "2.0".toByteArray()); num(this, 3, ts) })
        entities.forEach { field(this, 2, it) }
    }
}

/** What the alert reader keeps and which language it picks. */
class ServiceAlertsTest {
    private fun one(vararg entities: ByteArray, language: String = "en") = ServiceAlerts.parse(AlertBytes.feed(0L, *entities), language)

    @Test fun aFullAlertKeepsTextLinkPeriodAndEverySelector() {
        val a = one(
            AlertBytes.alert(
                "a1", header = AlertBytes.tr("en" to "Route 22 detour"), desc = AlertBytes.tr("en" to "Buses skip Main St until Friday."),
                url = AlertBytes.tr("en" to "https://transit.example/alerts/a1"), effect = 4, cause = 9, periods = listOf(500L to 2_000L),
                sels = listOf(AlertBytes.sel(agency = "DT", route = "22"), AlertBytes.sel(route = "22", stop = "S9"), AlertBytes.sel()),
            ),
        ).single()
        assertEquals("Route 22 detour", a.header)
        assertEquals("Buses skip Main St until Friday.", a.body)
        assertEquals("https://transit.example/alerts/a1", a.url)
        assertEquals(listOf(ServiceAlerts.Selector(agencyId = "DT", routeId = "22"), ServiceAlerts.Selector(routeId = "22", stopId = "S9")), a.selectors)
        assertTrue(a.activeAt(600L))
        assertFalse(a.activeAt(2_500L))
        assertFalse(a.activeAt(100L))
    }

    @Test fun noPeriodMeansAlwaysAndAnOpenEndUntilFurtherNotice() {
        val (always, open) = one(
            AlertBytes.alert("x", header = AlertBytes.tr("en" to "Always")),
            AlertBytes.alert("y", header = AlertBytes.tr("en" to "Open"), periods = listOf(100L to 0L)),
        )
        assertTrue(always.activeAt(5L))
        assertFalse(open.activeAt(50L))
        assertTrue(open.activeAt(10_000_000L))
    }

    @Test fun theAppsLanguageIsPickedThenEnglishThenWhatThereIs() {
        val both = AlertBytes.alert("t", header = AlertBytes.tr("en-html" to "<b>Detour</b> line 4", "en" to "Detour line 4", "fr-FR" to "D\u00e9viation ligne 4"))
        assertEquals("Detour line 4", one(both).single().header)
        assertEquals("D\u00e9viation ligne 4", one(both, language = "fr").single().header)
        assertEquals("Detour line 4", one(both, language = "de").single().header)
        assertEquals("Umleitung", one(AlertBytes.alert("t", header = AlertBytes.tr("de" to "Umleitung"))).single().header)
        assertEquals("No tag", one(AlertBytes.alert("t", header = AlertBytes.tr("de" to "Umleitung", "" to "No tag"))).single().header)
    }

    @Test fun onlyWordsTaggedAsAnotherLanguageAreForeign() {
        fun of(vararg words: Pair<String, String>, language: String = "en") = one(AlertBytes.alert("t", header = AlertBytes.tr(*words), effect = 4, cause = 10), language = language).single()
        val german = of("de" to "Umleitung wegen Bauarbeiten")
        assertTrue(german.foreign)
        assertEquals(4 to 10, german.effect to german.cause)
        assertEquals("Umleitung wegen Bauarbeiten", german.header)
        assertFalse(of("de" to "Umleitung", language = "de").foreign)
        assertFalse(of("de" to "Umleitung", "en" to "Detour").foreign)
        assertFalse(of("" to "Umleitung").foreign)
    }

    @Test fun aBodyWithoutATitleGivesItsFirstLine() {
        val a = one(AlertBytes.alert("t", desc = AlertBytes.tr("en" to "<p>Stop closed &amp; moved.</p><p>Use the next one.</p>"))).single()
        assertEquals("Stop closed & moved.", a.header)
        assertEquals("Stop closed & moved.\nUse the next one.", a.body)
        assertTrue(ServiceAlerts.titleOf("word ".repeat(60)).length <= 121)
    }

    @Test fun deletedAndWordlessAlertsAreDroppedAndOnlyWebLinksKept() {
        assertTrue(one(AlertBytes.alert("d", header = AlertBytes.tr("en" to "Gone"), deleted = true), AlertBytes.alert("w", effect = 1)).isEmpty())
        assertNull(one(AlertBytes.alert("l", header = AlertBytes.tr("en" to "Hi"), url = AlertBytes.tr("en" to "intent://x"))).single().url)
    }

    @Test fun aPageOrACutReplyIsAFailureNotAnEmptyFeed() {
        assertThrows(Exception::class.java) { ServiceAlerts.parse("<html>".toByteArray(), "en") }
        assertThrows(Exception::class.java) { ServiceAlerts.parse(ByteArray(0), "en") }
        val whole = AlertBytes.feed(0L, AlertBytes.alert("a", header = AlertBytes.tr("en" to "Hello")))
        assertThrows(Exception::class.java) { ServiceAlerts.parse(whole.copyOf(whole.size - 4), "en") }
    }
}
