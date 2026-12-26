package app.vela.core.data.google

import app.vela.core.model.LatLng

/**
 * The search-as-you-type request's pb (`suggestPb`, SPEC 11). Its leading `!2i` is the cursor's
 * place in the typed text, and Google suggests for the text as if the cursor stood there. A cursor
 * short of the end gets suggestions for the wrong words, in another state. It is always the
 * text's length in UTF-16 units, as a browser counts it, written over `{CURSOR}` or over a
 * template's fixed leading `!2i<n>`.
 */
object SuggestPb {
    private val LEADING_CURSOR = Regex("^!2i\\d+")

    fun build(template: String, query: String, at: LatLng, span: String, width: Int, height: Int): String {
        val cursor = query.length.toString()
        val filled = template.replace("{CURSOR}", cursor).replace("{SPAN}", span)
            .replace("{LNG}", at.lng.toString()).replace("{LAT}", at.lat.toString())
            .replace("{W}", width.toString()).replace("{H}", height.toString())
        return if ("{CURSOR}" in template) filled else filled.replaceFirst(LEADING_CURSOR, "!2i$cursor")
    }
}
