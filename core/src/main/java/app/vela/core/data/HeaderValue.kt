package app.vela.core.data

/**
 * A header may hold plain ASCII only: OkHttp throws on anything else, and the app dies with it (a Restaurant Guru page of a
 * Tokyo cafe as `Referer`, 2026-12-25). Letters outside ASCII go in percent encoded as in an address, control characters go out.
 */
fun headerValue(v: String): String {
    if (v.all { it == '\t' || it in ' '..'~' }) return v
    val out = StringBuilder(v.length + 16)
    for (b in v.toByteArray(Charsets.UTF_8)) {
        val c = b.toInt() and 0xff
        if (c in 0x20..0x7e) out.append(c.toChar()) else if (c >= 0x80) out.append('%').append("%02X".format(java.util.Locale.ROOT, c))
    }
    return out.toString()
}
