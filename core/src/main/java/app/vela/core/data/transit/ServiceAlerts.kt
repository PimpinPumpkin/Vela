package app.vela.core.data.transit

/**
 * The service alerts of a GTFS-Realtime feed (`Alert`, field 5 of FeedEntity). Pure. An alert names what it is about in
 * `informed_entity` selectors: a route, a stop, both together ("this route at this stop"), a trip or a whole agency.
 */
object ServiceAlerts {
    /** One `EntitySelector`: every field that is set must match. A selector with none set matches nothing. */
    data class Selector(
        val agencyId: String? = null,
        val routeId: String? = null,
        val routeType: Int? = null,
        val tripId: String? = null,
        val stopId: String? = null,
    ) {
        val isEmpty get() = agencyId == null && routeId == null && routeType == null && tripId == null && stopId == null
    }

    /** One alert, in the agency's own words. [periods] are `active_period` ranges in epoch seconds, 0 = open end, none = always. */
    data class Alert(
        val id: String,
        val header: String,
        /** The longer text, null when there is none beyond the header. */
        val body: String?,
        val url: String?,
        val periods: List<LongArray>,
        val selectors: List<Selector>,
        /** The GTFS-Realtime `Effect` and `Cause` numbers, 0 when the feed gives none. */
        val effect: Int = 0,
        val cause: Int = 0,
        /** The words are tagged as another language than the reader's or English, so a title from [effect] and [cause] says more. */
        val foreign: Boolean = false,
    ) {
        fun activeAt(sec: Long): Boolean = periods.isEmpty() || periods.any { p -> (p[0] == 0L || p[0] <= sec) && (p[1] == 0L || p[1] >= sec) }
    }

    private const val MAX_ALERTS = 2000
    private const val MAX_TITLE = 120

    /** Every alert of a FeedMessage, its text in [language] where the feed has it, else in English, else as the feed wrote it. Throws when [bytes] is no feed. */
    fun parse(bytes: ByteArray, language: String): List<Alert> {
        val out = ArrayList<Alert>()
        var header = false
        ProtoReader(bytes).apply {
            each { f, w ->
                if (f == 1 && w == 2) header = true
                if (f != 2 || w != 2) return@each false
                entity(sub(), language)?.let { if (out.size < MAX_ALERTS) out += it }
                true
            }
        }
        require(header) { "no feed header" }
        return out
    }

    /**
     * A message of the whole entities at the end of [tail], the last bytes of a GTFS-Realtime message, which begin
     * somewhere inside an entity. For a feed whose alerts stand at its end (gtfs.de: trip updates first, then alerts
     * about single runs, then the ones about stops). Null when no run of entities ends where the bytes end.
     */
    fun wholeEnd(tail: ByteArray): ByteArray? {
        val start = tail.indices.firstOrNull { entitiesFrom(tail, it) >= 2 } ?: return null
        // An empty header: the real one is at the message's start.
        return byteArrayOf(0x0a, 0) + tail.copyOfRange(start, tail.size)
    }

    /** How many entities, each starting with its id, run from [at] to exactly the end of [b]; 0 when they do not. */
    private fun entitiesFrom(b: ByteArray, at: Int): Int {
        var i = at
        var n = 0
        while (i < b.size) {
            if (b[i++].toInt() != 0x12) return 0
            var length = 0
            var shift = 0
            do {
                if (i >= b.size || shift > 21) return 0
                val c = b[i++].toInt()
                length = length or ((c and 0x7f) shl shift)
                shift += 7
            } while (c and 0x80 != 0)
            if (length < 2 || length > b.size - i || b[i].toInt() != 0x0a) return 0
            i += length
            n++
        }
        return n
    }

    private fun entity(e: ProtoReader, language: String): Alert? {
        var id = ""
        var deleted = false
        var alert: ProtoReader? = null
        e.each { f, w ->
            when {
                f == 1 && w == 2 -> id = e.str()
                f == 2 && w == 0 -> deleted = e.varint() != 0L
                f == 5 && w == 2 -> alert = e.sub()
                else -> return@each false
            }
            true
        }
        return alert?.takeIf { !deleted }?.let { alert(id, it, language) }
    }

    private fun alert(id: String, p: ProtoReader, language: String): Alert? {
        val periods = ArrayList<LongArray>()
        val selectors = ArrayList<Selector>()
        var url: Text? = null
        var header: Text? = null
        var body: Text? = null
        var effect = 0
        var cause = 0
        p.each { f, w ->
            if (w == 0 && (f == 6 || f == 7)) { p.varint().toInt().let { if (f == 6) cause = it else effect = it }; return@each true }
            if (w != 2) return@each false
            when (f) {
                1 -> periods += period(p.sub())
                5 -> selectors += selector(p.sub())
                8 -> url = text(p.sub(), language)
                10 -> header = text(p.sub(), language)
                11 -> body = text(p.sub(), language)
                else -> return@each false
            }
            true
        }
        val long = body?.words?.let(::plain)?.ifBlank { null }
        val title = header?.words?.let(::plain)?.ifBlank { null } ?: long?.let(::titleOf) ?: return null
        val link = url?.words?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        return Alert(id, title, long?.takeIf { it != title }, link, periods, selectors.filter { !it.isEmpty }, effect, cause, (header ?: body)?.foreign == true)
    }

    private fun period(r: ProtoReader): LongArray {
        val out = LongArray(2)
        r.each { f, w -> if (w == 0 && f in 1..2) { out[f - 1] = r.varint(); true } else false }
        return out
    }

    private fun selector(p: ProtoReader): Selector {
        var agency: String? = null; var route: String? = null; var type: Int? = null; var trip: String? = null; var stop: String? = null
        p.each { f, w ->
            when {
                f == 1 && w == 2 -> agency = p.str().ifBlank { null }
                f == 2 && w == 2 -> route = p.str().ifBlank { null }
                f == 3 && w == 0 -> type = p.varint().toInt()
                f == 4 && w == 2 -> p.sub().let { t -> // TripDescriptor: trip_id 1, route_id 5
                    t.each { tf, tw ->
                        if (tw != 2 || (tf != 1 && tf != 5)) return@each false
                        val s = t.str().ifBlank { null }
                        if (tf == 1) trip = s else route = route ?: s
                        true
                    }
                }
                f == 5 && w == 2 -> stop = p.str().ifBlank { null }
                else -> return@each false
            }
            true
        }
        return Selector(agency, route, type, trip, stop)
    }

    private class Text(val words: String, val foreign: Boolean)

    /** A TranslatedString's text for [language]: that language, then English, then untagged, then any. An "-html" copy comes after the plain one. */
    private fun text(p: ProtoReader, language: String): Text? {
        var best: Text? = null
        var bestRank = Int.MAX_VALUE
        p.each { f, w ->
            if (f != 1 || w != 2) return@each false
            val t = p.sub()
            var text = ""; var tag = ""
            t.each { tf, tw -> if (tw == 2 && tf == 1) { text = t.str(); true } else if (tw == 2 && tf == 2) { tag = t.str().trim().lowercase(); true } else false }
            val lang = tag.substringBefore('-').substringBefore('_')
            val rank = 2 * (if (lang == language.lowercase()) 0 else if (lang == "en") 1 else if (lang.isEmpty()) 2 else 3) + (if (tag.endsWith("html")) 1 else 0)
            if (text.isNotBlank() && rank < bestRank) { best = Text(text, foreign = rank >= 6); bestRank = rank }
            true
        }
        return best
    }

    /** The agency's text as plain lines: tags gone, entities decoded, runs of blanks collapsed. */
    internal fun plain(text: String): String = text
        .replace(Regex("(?i)<br\\s*/?>|</p>|</li>|</div>"), "\n").replace(Regex("<[^>]*>"), " ")
        .replace(Regex("&nbsp;|&#160;"), " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        .lines().joinToString("\n") { it.replace(Regex("[ \\t\u00a0]+"), " ").trim() }.replace(Regex("\n{3,}"), "\n\n").trim()

    /** A one-line title out of a body: its first line, cut at a space under [MAX_TITLE] characters. */
    internal fun titleOf(body: String): String {
        val first = body.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        if (first.length <= MAX_TITLE) return first
        val cut = first.lastIndexOf(' ', MAX_TITLE).let { if (it < MAX_TITLE / 2) MAX_TITLE else it }
        return first.substring(0, cut).trimEnd(',', ';', ' ') + "\u2026"
    }
}
