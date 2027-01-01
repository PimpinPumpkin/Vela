package app.vela.core.util

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral

/** Google's positional arrays. Leave objects, deep trees and unfamiliar syntax to the caller's JSON library. */
@OptIn(ExperimentalSerializationApi::class)
object PlainJson {
    private val small = Array<JsonPrimitive>(100) { JsonUnquotedLiteral("$it") }
    private val yes = JsonPrimitive(true)
    private val no = JsonPrimitive(false)
    private val empty = JsonArray(emptyList())
    private val blank = JsonPrimitive("")

    fun parse(text: String, library: Json = Json, start: Int = 0): JsonElement =
        read(text, start) ?: library.parseToJsonElement(text.substring(start))

    internal fun read(text: String, start: Int = 0): JsonElement? {
        if (text.getOrNull(start) != '[') return null
        val reader = Reader(text, start)
        val value = reader.value(0) ?: return null
        return if (reader.atEnd()) value else null
    }

    private class Reader(private val text: String, private var i: Int) {
        private val c = text.toCharArray()
        private val n = c.size

        private fun space() {
            while (i < n) when (c[i]) {
                ' ', '\t', '\r', '\n' -> i++
                else -> break
            }
        }

        fun atEnd(): Boolean { space(); return i == n }

        fun value(depth: Int): JsonElement? {
            space()
            if (i >= n || depth > 200) return null
            return when (c[i]) {
                '[' -> array(depth)
                '"' -> string()?.let { if (it.isEmpty()) blank else JsonPrimitive(it) }
                'n' -> word("null", JsonNull)
                't' -> word("true", yes)
                'f' -> word("false", no)
                '-', in '0'..'9' -> number()
                else -> null
            }
        }

        private fun word(word: String, value: JsonPrimitive): JsonElement? {
            if (!text.startsWith(word, i)) return null
            i += word.length
            return value
        }

        private fun array(depth: Int): JsonElement? {
            i++
            space()
            if (i < n && c[i] == ']') { i++; return empty }
            val out = ArrayList<JsonElement>()
            while (true) {
                out.add(value(depth + 1) ?: return null)
                space()
                if (i >= n) return null
                when (c[i++]) {
                    ',' -> continue
                    ']' -> return JsonArray(out)
                    else -> return null
                }
            }
        }

        private fun number(): JsonElement? {
            val from = i
            if (c[i] == '-') {
                i++
                if (i == n || c[i] !in '0'..'9') return null
            }
            while (i < n) when (c[i]) {
                in '0'..'9', '.', '-', '+', 'e', 'E' -> i++
                else -> break
            }
            if (c[from] != '-') {
                if (i - from == 1) return small[c[from] - '0']
                if (i - from == 2 && c[from] != '0' && c[from + 1] in '0'..'9') return small[(c[from] - '0') * 10 + (c[from + 1] - '0')]
            }
            return JsonUnquotedLiteral(text.substring(from, i))
        }

        private fun string(): String? {
            val from = ++i
            while (i < n) {
                val x = c[i]
                if (x == '"') return text.substring(from, i++)
                if (x == '\\') return escaped(from)
                i++
            }
            return null
        }

        private fun escaped(from: Int): String? {
            val out = StringBuilder(i - from + 32).append(c, from, i - from)
            while (i < n) {
                val x = c[i++]
                if (x == '"') return out.toString()
                if (x != '\\') { out.append(x); continue }
                if (i >= n) return null
                when (val e = c[i++]) {
                    '"', '\\', '/' -> out.append(e)
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000C')
                    'u' -> {
                        if (i + 4 > n) return null
                        var code = 0
                        repeat(4) {
                            val d = Character.digit(c[i++], 16)
                            if (d < 0) return null
                            code = code * 16 + d
                        }
                        out.append(code.toChar())
                    }
                    else -> return null
                }
            }
            return null
        }
    }
}
