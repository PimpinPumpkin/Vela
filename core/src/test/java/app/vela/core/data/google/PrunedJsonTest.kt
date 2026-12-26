package app.vela.core.data.google

import app.vela.core.data.google.parse.DirectionsParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PrunedJsonTest {
    private val ints = (1..100).joinToString(",") { (it * 37 - 1500).toString() }
    private val body = "[[null,[[\"a\",[3,4.5,\"x\\\"y\u00e9\",null,true],[1,2,\"m\",5]],[\"b\",[]]],\"skip\",[" + ints + "],[[9,9],[8,8]],{\"k\":[1,2]}],\"tail\"]"

    private val keep = listOf(listOf(0, 1), listOf(0, 3))
    private val plain = Json.parseToJsonElement(body)

    private fun at(e: kotlinx.serialization.json.JsonElement, vararg p: Int): kotlinx.serialization.json.JsonElement? {
        var c: kotlinx.serialization.json.JsonElement? = e
        for (i in p) c = (c as? JsonArray)?.getOrNull(i)
        return c
    }

    @Test fun keptPathsEqualThePlainParse() {
        val r = PrunedJson.parse(body, keep)
        assertEquals(at(plain, 0, 1), at(r, 0, 1))
        assertEquals(at(plain, 0, 3), at(r, 0, 3))
    }

    @Test fun otherValuesReadAsNullAtTheirOwnIndex() {
        val r = PrunedJson.parse(body, keep)
        assertEquals(JsonNull, at(r, 0, 2))
        assertEquals(JsonNull, at(r, 0, 4))
        assertEquals(JsonNull, at(r, 1))
        assertEquals((at(plain, 0) as JsonArray).size, (at(r, 0) as JsonArray).size)
    }

    @Test fun aLongIntegerRunIsPackedAndReadsTheSame() {
        val whole = PrunedJson.parse(body, listOf(listOf(0, 3)))
        val run = at(whole, 0, 3) as JsonArray
        assertEquals(100, run.size)
        assertEquals(at(plain, 0, 3), run)
    }

    @Test fun aShortOrMixedRunIsAnOrdinaryArray() {
        val r = PrunedJson.parse(body, keep)
        val mixed = at(r, 0, 1, 0, 2) as JsonArray
        assertEquals(at(plain, 0, 1, 0, 2), mixed)
    }

    @Test fun textItDoesNotAcceptThrows() {
        try { PrunedJson.parse("[1,,2]", listOf(emptyList())); fail() } catch (e: IllegalArgumentException) {}
        try { PrunedJson.parse("[1,2", listOf(emptyList())); fail() } catch (e: RuntimeException) {}
    }

    /** A directions reply in the compiled shape: two routes, their coordinates, and [filler] beside them. */
    private fun reply(points: Int, filler: String): String {
        fun route(name: String) = "[[null,\"$name\",[1000.0,\"1 km\"],[600.0,\"10 min\"],null,null,null," +
            "[null,null,null,[null,null,38.5,-121.7]],null,null,[[720.0,\"12 min\"]],null]]"
        fun line(first: Int) = "[[$first" + ",100".repeat(points - 1) + "],[-1217000000" + ",-100".repeat(points - 1) + "]]"
        return ")]}'\n[[\"$filler\",[${route("I-80")},${route("CA-113")}],null,null,null,null,\"$filler\"," +
            "[${line(385000000)},${line(385100000)}]]]"
    }

    @Test fun aLongDirectionsReplyGivesTheSameRoutes() {
        val body = reply(5_000, "z".repeat(GoogleResponse.BIG_BODY))
        val pruned = GoogleResponse.parse(body, DirectionsParser.keepPaths())
        assertEquals(JsonNull, at(pruned, 0, 0)) // it did take the short way
        val routes = DirectionsParser.parse(pruned)
        assertEquals(DirectionsParser.parse(GoogleResponse.parse(body)), routes)
        assertEquals(listOf("I-80", "CA-113"), routes.map { it.summary })
    }

    @Test fun aShortReplyIsParsedWhole() {
        val body = reply(100, "step text")
        assertEquals(GoogleResponse.parse(body), GoogleResponse.parse(body, DirectionsParser.keepPaths()))
    }

    @Test fun aLongReplyThatCannotBePrunedIsParsedWhole() {
        // A bare word, which the lenient plain parse takes.
        val body = "[[0,[1]],abc,\"" + "z".repeat(GoogleResponse.BIG_BODY) + "\"]"
        assertEquals(GoogleResponse.parse(body), GoogleResponse.parse(body, listOf(listOf(1))))
    }

    @Test fun aBigBodyWithTheGuardGoesThroughTheKeptPaths() {
        val big = ")]}'\n[[0,[[\"r\"]],\"" + "z".repeat(GoogleResponse.BIG_BODY) + "\"]]"
        val r = GoogleResponse.parse(big, listOf(listOf(0, 1)))
        assertEquals(at(Json.parseToJsonElement("[[0,[[\"r\"]]]]"), 0, 1), at(r, 0, 1))
        assertEquals(JsonNull, at(r, 0, 2))
    }

    /**
     * What the short way is for: the objects both ways hold for one long reply. The made-up reply has the
     * make-up of a real one: two lines of coordinates and, beside them, some 60 bytes of step text per value.
     */
    @Test fun aLongReplyHoldsAFractionOfTheMemory() {
        val step = "[null,\"Continue onto the highway for the next few miles\",[1200,\"0.7 mi\"],[45,\"1 min\"],[null,[38.54,-121.74]]]"
        val body = reply(60_000, "z").replace("\"z\",[[[null,\"I-80\"", "[" + List(40_000) { step }.joinToString(",") + "],[[[null,\"I-80\"")
        fun held(make: () -> Any): Long {
            fun used(): Long { repeat(4) { System.gc(); Thread.sleep(40) }; return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } }
            val before = used()
            val kept = make()
            val after = used()
            check(kept.hashCode() != 1) // keeps it alive until here
            return after - before
        }
        val whole = held { GoogleResponse.parse(body) }
        val short = held { GoogleResponse.parse(body, DirectionsParser.keepPaths()) }
        println("PrunedJson: ${body.length} characters, whole $whole bytes, short $short bytes")
        assertTrue("whole $whole, short $short", short * 5 < whole)
        assertEquals(DirectionsParser.parse(GoogleResponse.parse(body)), DirectionsParser.parse(GoogleResponse.parse(body, DirectionsParser.keepPaths())))
    }
}
