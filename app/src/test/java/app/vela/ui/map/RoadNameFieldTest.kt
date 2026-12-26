package app.vela.ui.map

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One form of a street name on the map: the style expression is run by a small interpreter of the operators it uses. */
class RoadNameFieldTest {
    private val NAME = """["coalesce",["get","name:en"],["get","name:latin"],["get","name"]]"""

    private fun ev(e: Any?, name: String, v: Any?): Any? {
        if (e !is JSONArray) return e
        fun a(i: Int) = ev(e.get(i), name, v)
        fun s(i: Int) = a(i) as String
        fun n(i: Int) = (a(i) as Number).toInt()
        return when (val op = e.getString(0)) {
            "let" -> ev(e.get(3), name, ev(e.get(2), name, v))
            "var" -> v
            "get" -> if (e.getString(1) == "name") name else null
            "coalesce" -> (1 until e.length()).firstNotNullOfOrNull { a(it) }
            "case" -> { var i = 1; while (i + 1 < e.length()) { if (a(i) == true) return a(i + 1); i += 2 }; a(i) }
            "match" -> {
                val x = a(1); var i = 2
                while (i + 1 < e.length()) {
                    val k = e.get(i)
                    if (if (k is JSONArray) (0 until k.length()).any { k.get(it) == x } else k == x) return a(i + 1)
                    i += 2
                }
                a(i)
            }
            "all" -> (1 until e.length()).all { a(it) == true }
            ">=" -> n(1) >= n(2)
            ">" -> n(1) > n(2)
            "<" -> n(1) < n(2)
            "==" -> a(1) == a(2)
            "+" -> n(1) + n(2)
            "index-of" -> s(2).indexOf(s(1))
            "slice" -> { val t = s(1); if (e.length() > 3) t.substring(n(2).coerceAtMost(t.length), n(3).coerceAtMost(t.length)) else t.substring(n(2)) }
            "concat" -> (1 until e.length()).joinToString("") { a(it).toString() }
            else -> error("operator $op")
        }
    }

    private fun short(name: String) = ev(JSONArray(shortRoadNameJson(NAME)), name, null)

    @Test fun oneFormOfEveryName() {
        mapOf(
            "East 8th Street" to "E 8th St", "5th Street" to "5th St", "West Covell Boulevard" to "W Covell Blvd",
            "East 8th St" to "E 8th St", "North Street" to "North St", "North Ave" to "North Ave", "North Broadway" to "N Broadway",
            "7 Avenue Southwest" to "7 Ave SW", "Main Street North" to "Main St N", "Streetsville Way" to "Streetsville Way",
            "Broadway" to "Broadway", "Eastlake Avenue" to "Eastlake Ave", "West Way" to "West Way",
        ).forEach { (from, to) -> assertEquals(to, short(from)) }
    }

    @Test fun freewaysAndTrailsAreShortenedToo() {
        mapOf(
            "East Camelback Road" to "E Camelback Rd", "Capital City Freeway" to "Capital City Fwy",
            "Dan Ryan Expressway" to "Dan Ryan Expy", "Sacramento River Trail" to "Sacramento River Trl",
            "North Trail" to "North Trail", "Trailside Drive" to "Trailside Dr",
        ).forEach { (from, to) -> assertEquals(to, short(from)) }
    }

    /** Every `var` runs its bound expression again, so the size must stay flat. */
    @Test fun theExpressionStaysSmall() {
        val json = shortRoadNameJson(NAME)
        assertEquals(1, Regex("\"let\"").findAll(json).count())
        assertTrue("${json.length} characters", json.length < 30_000)
    }
}
