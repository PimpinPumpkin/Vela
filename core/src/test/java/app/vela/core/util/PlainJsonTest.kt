package app.vela.core.util

import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.at
import app.vela.core.data.google.int
import app.vela.core.data.google.long
import app.vela.core.data.google.str
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

/** Replies read by [PlainJson]: the library's own tree, or nothing. */
class PlainJsonTest {
    private val library = Json { ignoreUnknownKeys = true; isLenient = true }

    @Test
    fun `reads what the library reads`() {
        listOf(
            """[]""", """ [ ] """, """{}""", """[null,true,false,0,7,42,-3,007.5,1.5e-7,123456789012345678]""",
            """[[[],[null,[1,2]],"a"],{"k":[1,{"n":null}],"é":"ü"}]""",
            """["",":",",]","quote \" back \\ slash \/ tab \t line \n \r \b \f","\u0041\u00e9\ud83d\ude00","日本語 £"]""",
            "[1 ,\n 2\t,\r\n3 ]", "\"alone\"", "17", "null",
        ).forEach { s -> assertEquals(s, library.parseToJsonElement(s), PlainJson.parse(s, library)) }
    }

    @Test fun guardedArraysAndFallbackObjects() {
        val guard = ")]}'\r\n"
        for (payload in listOf("""["prefix\n東京",null,42]""", """[{"x":true}]""")) {
            assertEquals(payload, GoogleResponse.strip(guard + payload))
            assertEquals(library.parseToJsonElement(payload), GoogleResponse.parse(guard + payload))
        }
    }

    @Test fun googleArraysUseTheFastPath() {
        val array = """[[1,23,-4.5e-3,true,false,null],"a\nb"]"""
        assertEquals(library.parseToJsonElement(array), PlainJson.read(array))
        assertNull(PlainJson.read("""[{"k":1}]"""))
    }

    @Test
    fun `random trees come out the same`() {
        val r = Random(7)
        fun any(depth: Int): String = when (if (depth > 5) r.nextInt(5) else r.nextInt(8)) {
            0 -> "null"
            1 -> r.nextInt(-200, 200).toString()
            2 -> r.nextDouble(-1e9, 1e9).toString()
            3 -> JsonPrimitive(String(CharArray(r.nextInt(12)) { "ab\"\\\n\u00e9\u65e5,]}[{: ".random(r) })).toString()
            4 -> r.nextBoolean().toString()
            5 -> (0 until r.nextInt(4)).joinToString(",", "{", "}") { "\"k$it\":${any(depth + 1)}" }
            else -> (0 until r.nextInt(7)).joinToString(",", "[", "]") { any(depth + 1) }
        }
        repeat(500) { val s = any(0); assertEquals(s, library.parseToJsonElement(s), PlainJson.parse(s, library)) }
    }

    @Test
    fun `anything but plain JSON is left to the library`() {
        listOf("", "[", "[1", "[1,]", "[,1]", "[1 2]", "{a:1}", "[tru]", "[nullx]", "[1]x", "\"open", "[\"\\x\"]", "[\"\\u12g4\"]", "{\"a\" 1}", "[-]", "[0x1]", "<html>", "[".repeat(5_000))
            .forEach { assertNull(it.take(20), PlainJson.read(it)) }
        assertEquals(JsonPrimitive("a"), GoogleResponse.parse("a").let { JsonPrimitive(it.str()) }) // lenient still
    }

    @Test
    fun `numbers read off a value`() {
        fun p(s: String) = GoogleResponse.parse("[$s]").at(0)
        assertEquals(-8223L, p("-8223").long())
        assertEquals(377955123L, p("377955123").long())
        assertEquals(12L, p("\"12\"").long())
        assertEquals(12, p("12").int())
        assertNull(p("9999999999").int())
        assertEquals(9999999999L, p("9999999999").long())
        assertNull(p("1.5").long())
        assertNull(p("\"-\"").int())
        assertNull(p("\"\"").int())
        assertNull(p("null").long())
        assertNull(p("9223372036854775808").long())
    }
}
