package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.TrafficSpan
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A car crawling where the route expected it to move asks for the route again sooner (issue
 * #973): a jam the route does not show yet. A queue at a light, a stop sign or a turn, a town
 * street, and a jam already shown do not count.
 */
class CrawlRecheckTest {
    private val p = LatLng(38.5449, -121.7405)

    /** A 10 km route: a 9 km step at [pace] m/s, then a 1 km step, then the arrival. */
    private fun route(
        pace: Double = 25.0,
        spans: List<TrafficSpan> = emptyList(),
        lightsBefore: List<Double> = emptyList(),
        stopsBefore: List<Double> = emptyList(),
    ): Route {
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head out", p, 9000.0, 9000.0 / pace),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right", p, 1000.0, 100.0, lightsBeforeM = lightsBefore, stopsBeforeM = stopsBefore),
            Maneuver(ManeuverType.ARRIVE, "Arrive", p, 0.0, 0.0),
        )
        return Route(listOf(p, p), listOf(RouteLeg(10_000.0, 460.0, 460.0, ms)), 10_000.0, 460.0, 460.0, trafficSpans = spans)
    }

    @Test fun `a minute at walking pace on a freeway is a crawl`() {
        // 25 m/s expected, 90 m in 60 s.
        assertTrue(NavSession.crawling(route(), 3000.0, 3090.0, 60.0))
    }

    @Test fun `moving at a third of the pace or more is not`() {
        assertFalse(NavSession.crawling(route(), 3000.0, 3000.0 + 0.36 * 25.0 * 60.0, 60.0))
    }

    @Test fun `a town street with lights is never a crawl`() {
        assertFalse(NavSession.crawling(route(pace = 10.0), 3000.0, 3030.0, 60.0))
    }

    @Test fun `heavy traffic already on the line is not a new jam`() {
        assertFalse(NavSession.crawling(route(spans = listOf(TrafficSpan(2, 2500.0, 1000.0))), 3000.0, 3090.0, 60.0))
        // Moderate traffic shown, crawling anyway: worse than shown.
        assertTrue(NavSession.crawling(route(spans = listOf(TrafficSpan(1, 2500.0, 1000.0))), 3000.0, 3090.0, 60.0))
    }

    @Test fun `the car's own crawl counts where the jam is shown, for the hold`() {
        val jam = route(spans = listOf(TrafficSpan(2, 2500.0, 1000.0)))
        assertTrue(NavSession.crawling(jam, 3000.0, 3090.0, 60.0, whereShown = true))
        // The rest of the rules still apply: moving, or a queue at a light, is no crawl.
        assertFalse(NavSession.crawling(jam, 3000.0, 3000.0 + 0.36 * 25.0 * 60.0, 60.0, whereShown = true))
        assertFalse(NavSession.crawling(route(spans = jam.trafficSpans, lightsBefore = listOf(5900.0)), 3000.0, 3050.0, 60.0, whereShown = true))
    }

    @Test fun `the watch keeps the crawl in a shown jam for the hold`() {
        val s = newSession()
        val crawlNow = NavSession::class.java.getDeclaredMethod("crawlNow", Long::class.java, Double::class.java, Route::class.java)
            .apply { isAccessible = true }
        val slow = NavSession::class.java.getDeclaredField("slowNow").apply { isAccessible = true }
        val r = route(spans = listOf(TrafficSpan(2, 2500.0, 1000.0)))
        var m = 3000.0
        for (t in 0..59) crawlNow.invoke(s, t * 1000L, m, r).also { m += 1.5 }
        // No early ask (the jam is shown), but the car's crawl is noted.
        assertFalse(crawlNow.invoke(s, 60_000L, m, r) as Boolean)
        assertTrue(slow.getBoolean(s))
        // Moving again: not slow.
        for (t in 61..121) crawlNow.invoke(s, t * 1000L, m, r).also { m += 25.0 }
        assertFalse(slow.getBoolean(s))
    }

    @Test fun `a queue at a light, a stop sign or the turn is not a jam`() {
        // The light 9000 - 5900 = 3100 m along, just ahead of the car.
        assertFalse(NavSession.crawling(route(lightsBefore = listOf(5900.0)), 3000.0, 3050.0, 60.0))
        assertFalse(NavSession.crawling(route(stopsBefore = listOf(5900.0)), 3000.0, 3050.0, 60.0))
        // The right turn at 9000 m.
        assertFalse(NavSession.crawling(route(), 8800.0, 8850.0, 60.0))
        // A light far ahead does not excuse it.
        assertTrue(NavSession.crawling(route(lightsBefore = listOf(1000.0)), 3000.0, 3050.0, 60.0))
    }

    @Test fun `the watch needs a full minute of fixes, and a gap voids it`() {
        val s = newSession()
        val crawlNow = NavSession::class.java.getDeclaredMethod("crawlNow", Long::class.java, Double::class.java, Route::class.java)
            .apply { isAccessible = true }
        val r = route()
        fun at(ms: Long, m: Double) = crawlNow.invoke(s, ms, m, r) as Boolean
        var m = 3000.0
        // One fix a second, 1.5 m a second.
        for (t in 0..59) assertFalse("at $t s", at(t * 1000L, m).also { m += 1.5 })
        assertTrue(at(60_000L, m))
        assertTrue(at(61_000L, m + 1.5))
        // Moving again at 20 m/s for a minute ends it.
        var t = 62_000L
        repeat(60) { m += 20.0; t += 1000L; at(t, m) }
        assertFalse(at(t + 1000L, m + 20.0))
        // A 2 minute gap in the fixes: no judgment until a full minute is seen again.
        val s2 = newSession()
        fun at2(ms: Long, mm: Double) = crawlNow.invoke(s2, ms, mm, r) as Boolean
        at2(0L, 3000.0)
        assertFalse(at2(120_000L, 3010.0))
    }

    private fun newSession(): NavSession {
        val ctx = object : android.content.ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): android.content.SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): android.content.Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(
            app.vela.core.data.MapDataSource::class.java.classLoader, arrayOf(app.vela.core.data.MapDataSource::class.java),
        ) { _, _, _ -> throw AssertionError("no fetch") } as app.vela.core.data.MapDataSource
        return NavSession(
            data, app.vela.core.voice.VoiceGuide(ctx).apply { muted = true },
            app.vela.core.feedback.Haptics(ctx), app.vela.core.diag.DiagLog(ctx),
        )
    }

    private object NoPrefs : android.content.SharedPreferences {
        override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
        override fun getString(key: String?, defValue: String?) = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String?, defValue: Int) = defValue
        override fun getLong(key: String?, defValue: Long) = defValue
        override fun getFloat(key: String?, defValue: Float) = defValue
        override fun getBoolean(key: String?, defValue: Boolean) = defValue
        override fun contains(key: String?) = false
        override fun edit(): android.content.SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
