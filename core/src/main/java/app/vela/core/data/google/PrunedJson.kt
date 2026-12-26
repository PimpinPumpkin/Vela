package app.vela.core.data.google

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * A reader for Google's largest positional replies that builds only what a parser reads. The route of
 * a drive across a continent is a text of tens of megabytes, almost all of it step text and coordinates, and
 * a [JsonElement] for each value of it takes several times the size of the text.
 *
 *  - `keep` lists the index paths the caller reads (`[0, 1]` the routes, `[0, 7]` the geometries). A
 *    value neither on the way to one of them nor inside one is stepped over and reads as null, so
 *    every kept value still sits at its own index.
 *  - A run of [PACK_MIN] or more integers (a route's coordinates) is kept as one `LongArray` behind the
 *    ordinary [JsonArray], which makes each number as it is read.
 *
 * Text this reader does not accept throws a [RuntimeException], and the caller takes the plain parse.
 */
internal object PrunedJson {
    /** Arrays of at least this many integers are packed. */
    const val PACK_MIN = 64

    fun parse(text: String, keep: List<List<Int>>, from: Int = 0): JsonElement {
        val r = Reader(text, keep)
        r.i = from
        r.ws()
        val v = r.value(emptyList(), keep.isEmpty() || keep.any { it.isEmpty() })
        r.ws()
        require(r.i >= text.length) { "trailing text" }
        return v
    }

    internal class PackedLongs(private val a: LongArray, override val size: Int) : AbstractList<JsonElement>() {
        override fun get(index: Int): JsonElement {
            if (index !in 0 until size) throw IndexOutOfBoundsException("$index of $size")
            return JsonPrimitive(a[index])
        }
    }

    private class Reader(val s: String, val keep: List<List<Int>>) {
        var i = 0

        fun ws() { while (i < s.length && s[i].let { it == ' ' || it == '\n' || it == '\r' || it == '\t' }) i++ }

        /** True when [path] is inside a kept value (a kept path is its prefix) or leads to one (it is a prefix of a kept path). */
        private fun wanted(path: List<Int>): Boolean = keep.any { k ->
            val n = minOf(k.size, path.size)
            (0 until n).all { k[it] == path[it] }
        }

        private fun inside(path: List<Int>): Boolean = keep.any { k -> k.size <= path.size && k.indices.all { k[it] == path[it] } }

        /** The value at [path]; [built] = it lies inside a kept value, so everything under it is built. */
        fun value(path: List<Int>, built: Boolean): JsonElement {
            ws()
            require(i < s.length) { "eof" }
            if (!built && !wanted(path)) { skip(); return JsonNull }
            return when (s[i]) {
                '[' -> array(path, built || inside(path))
                '{' -> obj()
                '"' -> JsonPrimitive(string())
                else -> literal()
            }
        }

        private fun array(path: List<Int>, built: Boolean): JsonElement {
            i++ // [
            ws()
            if (s[i] == ']') { i++; return JsonArray(emptyList()) }
            var ints = LongArray(16)
            var nInts = 0
            var mixed: ArrayList<JsonElement>? = null
            var idx = 0
            while (true) {
                ws()
                val c = s[i]
                if (mixed == null && (c == '-' || c in '0'..'9') && intEnd(i) > 0) {
                    val e = intEnd(i)
                    if (nInts == ints.size) ints = ints.copyOf(ints.size * 2)
                    ints[nInts++] = s.substring(i, e).toLong()
                    i = e
                } else {
                    if (mixed == null) {
                        mixed = ArrayList(maxOf(nInts + 1, 8))
                        for (k in 0 until nInts) mixed.add(JsonPrimitive(ints[k]))
                        ints = LongArray(0)
                    }
                    mixed.add(value(if (built) path else path + idx, built))
                }
                idx++
                ws()
                val d = s[i++]
                if (d == ']') break
                require(d == ',') { "expected , at ${i - 1}" }
            }
            if (mixed != null) return JsonArray(mixed)
            if (nInts >= PACK_MIN) return JsonArray(PackedLongs(ints, nInts))
            return JsonArray((0 until nInts).map { JsonPrimitive(ints[it]) })
        }

        /** End index of an integer literal starting at [from] (digits only after an optional minus), or -1 when the token is not one. */
        private fun intEnd(from: Int): Int {
            var j = from
            if (s[j] == '-') j++
            val start = j
            while (j < s.length && s[j] in '0'..'9') j++
            if (j == start || j - start > 18) return -1
            if (j < s.length && (s[j] == '.' || s[j] == 'e' || s[j] == 'E')) return -1
            return j
        }

        private fun obj(): JsonElement {
            i++ // {
            val m = LinkedHashMap<String, JsonElement>()
            ws()
            if (s[i] == '}') { i++; return kotlinx.serialization.json.JsonObject(m) }
            while (true) {
                ws()
                require(s[i] == '"') { "object key" }
                val k = string()
                ws()
                require(s[i++] == ':') { "colon" }
                m[k] = value(listOf(-1), true)
                ws()
                val d = s[i++]
                if (d == '}') break
                require(d == ',') { "expected , in object" }
            }
            return kotlinx.serialization.json.JsonObject(m)
        }

        private fun literal(): JsonElement {
            val st = i
            while (i < s.length && s[i].let { it != ',' && it != ']' && it != '}' && it != ' ' && it != '\n' && it != '\r' && it != '\t' }) i++
            val t = s.substring(st, i)
            return when (t) {
                "null" -> JsonNull
                "true" -> JsonPrimitive(true)
                "false" -> JsonPrimitive(false)
                else -> {
                    t.toLongOrNull()?.let { return JsonPrimitive(it) }
                    val d = t.toDoubleOrNull() ?: throw IllegalArgumentException("literal $t")
                    JsonPrimitive(d)
                }
            }
        }

        private fun string(): String {
            i++ // opening quote
            val st = i
            while (i < s.length && s[i] != '"' && s[i] != '\\') i++
            if (i < s.length && s[i] == '"') { val out = s.substring(st, i); i++; return out }
            val sb = StringBuilder(s.substring(st, i))
            while (true) {
                require(i < s.length) { "unterminated string" }
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        val e = s[i++]
                        when (e) {
                            'n' -> sb.append('\n')
                            't' -> sb.append('\t')
                            'r' -> sb.append('\r')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000c')
                            'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> sb.append(e) // quote, backslash, slash
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        /** Steps over one value without building it. */
        fun skip() {
            ws()
            if (s[i] == '"') {
                i++
                while (true) {
                    val c = s[i++]
                    if (c == '\\') i++ else if (c == '"') return
                }
            }
            if (s[i] == '[' || s[i] == '{') {
                var depth = 0
                while (true) {
                    val c = s[i]
                    if (c == '"') { skip(); continue }
                    if (c == '[' || c == '{') depth++ else if (c == ']' || c == '}') depth--
                    i++
                    if (depth == 0) return
                }
            }
            while (i < s.length && s[i].let { it != ',' && it != ']' && it != '}' }) i++
        }
    }
}
