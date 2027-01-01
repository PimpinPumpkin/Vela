package app.vela.core.data.google

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Google's XHR responses begin with an XSSI guard (`)]}'` then a newline) and
 * then a deeply nested *positional* JSON array — no field names anywhere. This
 * object strips the guard and parses; the extension functions below give
 * null-safe positional access so a missing/reordered index returns null instead
 * of throwing. That defensiveness is the whole game: Google inserts elements
 * mid-array without notice and a hard-coded `[0][1][3]` path silently rots.
 */
object GoogleResponse {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val GUARDS = listOf(")]}'\n", ")]}',\n", ")]}'", ")]}", "while(1);", "for(;;);")

    /** Skip the XSSI guard in place. Only the fallback parser needs a stripped copy. */
    private fun offset(body: String): Int {
        val guard = GUARDS.firstOrNull { body.startsWith(it) } ?: return 0
        var i = guard.length
        while (i < body.length && (body[i] == '\n' || body[i] == '\r')) i++
        return i
    }

    fun strip(body: String): String = body.substring(offset(body))

    fun parse(body: String): JsonElement = app.vela.core.util.PlainJson.parse(body, json, offset(body))
}

// Avoid a vararg array for each field of every result.
fun JsonElement?.at(index: Int): JsonElement? = arr()?.getOrNull(index)
fun JsonElement?.at(row: Int, column: Int): JsonElement? = at(row).at(column)

/** Walk a positional path; any wrong/missing step yields null rather than throwing. */
fun JsonElement?.at(vararg path: Int): JsonElement? {
    var cur: JsonElement? = this
    for (i in path) cur = cur.at(i) ?: return null
    return cur
}

fun JsonElement?.arr(): JsonArray? = this as? JsonArray
fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull
fun JsonElement?.dbl(): Double? = (this as? JsonPrimitive)?.doubleOrNull
fun JsonElement?.int(): Int? = (this as? JsonPrimitive)?.let { p -> plainLong(p.content)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() ?: p.intOrNull }
fun JsonElement?.long(): Long? = (this as? JsonPrimitive)?.let { plainLong(it.content) ?: it.longOrNull }

/** A short run of digits, with or without a minus. The library builds a reader for each number,
 *  and a route's line is thousands of them. */
private fun plainLong(s: String): Long? {
    val from = if (s.startsWith('-')) 1 else 0
    if (s.length == from || s.length > 18) return null
    var v = 0L
    for (i in from until s.length) { val d = s[i] - '0'; if (d !in 0..9) return null; v = v * 10 + d }
    return if (from == 1) -v else v
}

/** Depth-first search for the first string matching [predicate]. Handy for
 *  locating a recognizable value (an encoded polyline, a "23 min" string)
 *  without committing to an exact index path. */
fun JsonElement?.findString(predicate: (String) -> Boolean): String? {
    when (this) {
        is JsonArray -> for (e in this) e.findString(predicate)?.let { return it }
        is JsonPrimitive -> contentOrNull?.let { if (predicate(it)) return it }
        else -> {}
    }
    return null
}
