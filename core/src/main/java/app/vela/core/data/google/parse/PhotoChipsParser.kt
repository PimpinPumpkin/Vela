package app.vela.core.data.google.parse

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * One chip of Google Search's photo browser: a tab ("All", "Latest", "Menu", "Food & drink", "Videos") or a dish
 * ("Ravioli"), with the thumbnail Google shows on it. [token] is the filter the pager (`wTe8We`) takes for it;
 * [dish] marks a dish chip (its token is built from the dish's knowledge-graph id, not a tab id).
 */
data class PhotoChip(val token: String, val label: String, val thumbUrl: String?, val dish: Boolean)

/**
 * The tabs of a place's photo browser on Google Search: one request (`Calibration.photoTabsUrl` with
 * `photoTabsProto`), about 6 KB. In the reply every tab is `[token, [thumbUrl], label]`. A tab's token starts
 * with `CgIg` or `CgIY`; any other token is a dish.
 */
object PhotoChipsParser {
    private val json = Json { ignoreUnknownKeys = true }
    private const val TAB_PREFIX_A = "CgIg"
    private const val TAB_PREFIX_B = "CgIY"

    /** Every chip in the reply, in Google's order; empty on anything unreadable. */
    fun parse(raw: String): List<PhotoChip> {
        val start = raw.indexOf('[').takeIf { it >= 0 } ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(raw.substring(start)) }.getOrNull() ?: return emptyList()
        val out = ArrayList<PhotoChip>()
        walk(root, out)
        return out.distinctBy { it.token }
    }

    private fun walk(e: JsonElement, out: MutableList<PhotoChip>) {
        val a = e as? JsonArray ?: return
        chipOf(a)?.let { out += it; return }
        a.forEach { walk(it, out) }
    }

    private fun chipOf(a: JsonArray): PhotoChip? {
        if (a.size != 3) return null
        val token = (a[0] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.startsWith("Cg") && it.length in 6..64 } ?: return null
        val label = (a[2] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } ?: return null
        val thumbs = a[1] as? JsonArray ?: return null
        val thumb = (thumbs.firstOrNull() as? JsonPrimitive)?.takeIf { it.isString }?.content
        return PhotoChip(token, label, thumb, dish = !(token.startsWith(TAB_PREFIX_A) || token.startsWith(TAB_PREFIX_B)))
    }
}
