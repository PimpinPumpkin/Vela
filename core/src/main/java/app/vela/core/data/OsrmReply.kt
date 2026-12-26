package app.vela.core.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.Reader

/**
 * Reads the open router's reply straight from the connection into the tree [RouteGeometry] parses.
 * A walk or a ride across a continent is a reply of 6 to 8 MB, and the plain way holds all of it as
 * text and then as several times its size in objects, most of them the bearings of every junction
 * passed. Here:
 *
 *  - the text is never held;
 *  - what no reader looks at is stepped over: each step's own line and a leg's annotation;
 *  - a short value that comes again (a bearing, `true`, a road class) is the same object each time,
 *    and so is a key.
 *
 * Everything else is kept as the plain parse gives it. Throws [IllegalArgumentException] on text that
 * is not JSON, which the caller takes for a failed attempt, as before.
 */
internal object OsrmReply {
    fun parse(reader: Reader): JsonObject {
        val r = R(reader)
        val v = r.value(emptyList())
        return v as? JsonObject ?: throw IllegalArgumentException("the reply is not an object")
    }

    fun parse(text: String): JsonObject = parse(java.io.StringReader(text))

    private const val SHARED_MAX_CHARS = 12
    private const val SHARED_MAX = 4_096

    private class R(private val src: Reader) {
        private val buf = CharArray(32 * 1024)
        private var at = 0
        private var end = 0

        private fun peek(): Int {
            if (at == end) {
                end = src.read(buf)
                at = 0
                if (end <= 0) { end = 0; return -1 }
            }
            return buf[at].code
        }

        private fun next(): Int = peek().also { if (it >= 0) at++ }

        private fun ws() {
            while (true) when (peek()) {
                ' '.code, '\n'.code, '\r'.code, '\t'.code -> at++
                else -> return
            }
        }

        private fun expect(c: Char) { require(next() == c.code) { "expected $c" } }

        private val keys = HashMap<String, String>()
        private val words = HashMap<String, JsonPrimitive>()
        private val numbers = HashMap<String, JsonElement>()

        private fun <T> shared(m: HashMap<String, T>, key: String, make: () -> T): T =
            if (key.length > SHARED_MAX_CHARS) make() else m[key] ?: make().also { if (m.size < SHARED_MAX) m[key] = it }

        /** [path]: the keys down to this value, "[]" for an array. */
        fun value(path: List<String>): JsonElement {
            ws()
            return when (peek()) {
                '{'.code -> obj(path)
                '['.code -> arr(path)
                '"'.code -> string().let { s -> shared(words, s) { JsonPrimitive(s) } }
                else -> token().let { t -> shared(numbers, t) { literal(t) } }
            }
        }

        private fun unread(path: List<String>, key: String): Boolean = when {
            path.size == 6 -> key == "geometry" && path[0] == "routes" && path[2] == "legs" && path[4] == "steps"
            path.size == 4 -> key == "annotation" && path[0] == "routes" && path[2] == "legs"
            else -> false
        }

        private fun obj(path: List<String>): JsonElement {
            expect('{')
            val m = LinkedHashMap<String, JsonElement>()
            ws()
            if (peek() == '}'.code) { at++; return JsonObject(m) }
            while (true) {
                ws()
                val k = string().let { s -> keys.getOrPut(s) { s } }
                ws()
                expect(':')
                if (unread(path, k)) skip() else m[k] = value(path + k)
                ws()
                val d = next()
                if (d == '}'.code) return JsonObject(m)
                require(d == ','.code) { "expected , in an object" }
            }
        }

        private fun arr(path: List<String>): JsonElement {
            expect('[')
            ws()
            if (peek() == ']'.code) { at++; return JsonArray(emptyList()) }
            val out = ArrayList<JsonElement>(4)
            val inner = path + "[]"
            while (true) {
                out += value(inner)
                ws()
                val d = next()
                if (d == ']'.code) { out.trimToSize(); return JsonArray(out) }
                require(d == ','.code) { "expected , in an array" }
            }
        }

        private fun token(): String {
            val sb = StringBuilder()
            while (true) {
                val c = peek()
                if (c < 0 || c == ','.code || c == ']'.code || c == '}'.code || c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code) break
                sb.append(c.toChar())
                at++
            }
            return sb.toString()
        }

        private fun literal(t: String): JsonElement = when (t) {
            "null" -> JsonNull
            "true" -> JsonPrimitive(true)
            "false" -> JsonPrimitive(false)
            else -> t.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(t.toDoubleOrNull() ?: throw IllegalArgumentException("not a value: ${t.take(20)}"))
        }

        private fun string(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                val c = next()
                require(c >= 0) { "an unfinished string" }
                when (c) {
                    '"'.code -> return sb.toString()
                    '\\'.code -> when (val e = next()) {
                        'n'.code -> sb.append('\n')
                        't'.code -> sb.append('\t')
                        'r'.code -> sb.append('\r')
                        'b'.code -> sb.append('\b')
                        'f'.code -> sb.append('\u000c')
                        'u'.code -> {
                            var h = 0
                            repeat(4) { h = h * 16 + Character.digit(next(), 16).also { d -> require(d >= 0) { "a bad escape" } } }
                            sb.append(h.toChar())
                        }
                        else -> { require(e >= 0) { "an unfinished string" }; sb.append(e.toChar()) }
                    }
                    else -> sb.append(c.toChar())
                }
            }
        }

        /** Steps over one value and builds nothing. */
        private fun skip() {
            ws()
            when (peek()) {
                '"'.code -> skipString()
                '['.code, '{'.code -> {
                    var depth = 0
                    while (true) {
                        val c = peek()
                        require(c >= 0) { "an unfinished value" }
                        if (c == '"'.code) { skipString(); continue }
                        at++
                        if (c == '['.code || c == '{'.code) depth++ else if (c == ']'.code || c == '}'.code) { if (--depth == 0) return }
                    }
                }
                else -> token()
            }
        }

        private fun skipString() {
            at++
            while (true) {
                val c = next()
                require(c >= 0) { "an unfinished string" }
                if (c == '\\'.code) next() else if (c == '"'.code) return
            }
        }
    }
}
