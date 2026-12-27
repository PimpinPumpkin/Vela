package app.vela.core.model

object PlaceNaming {
    /**
     * The details reply's full name when the name showing is its first words ("Hotel Fasano" for "Hotel Fasano Rio de
     * Janeiro"), else null (keep what shows). Part of a word does not count ("Work" is not "Workshop Cafe").
     */
    fun fuller(showing: String, reply: String?): String? {
        val r = reply?.trim().orEmpty()
        val s = showing.trim()
        return r.takeIf { s.isNotEmpty() && r.length > s.length && r.startsWith(s, ignoreCase = true) && !r[s.length].isLetterOrDigit() }
    }
}
