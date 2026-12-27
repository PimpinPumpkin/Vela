package app.vela.core.data.google.parse

import app.vela.core.model.MenuItem
import app.vela.core.model.MenuSection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * A place's menu as text from Google Search: the request of the photo tabs (`Calibration.photoTabsUrl`)
 * with `placeMenuProto`, 7 to 55 KB.
 *
 * The reply holds one `[32, node]` pair; `node[11][0][0]` lists the place's menus, each
 * `[null, sections, ..]`; a section is `[[title, ""], [items]]` (items at `[1][0]`); an item is
 * `[[name, description], [null, price]]`, the price as the listing wrote it. A listing without a menu has no
 * pair or an empty list.
 */
object PlaceMenuParser {
    private val json = Json { ignoreUnknownKeys = true }

    /** The attribute kind of the menu. */
    private const val KIND_MENU = 32

    /** Every section of every menu, in Google's order; an item with no name and a section with no title or items are dropped. Empty on anything unreadable. */
    fun parse(raw: String): List<MenuSection> {
        val start = raw.indexOf('[').takeIf { it >= 0 } ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(raw.substring(start)) }.getOrNull() ?: return emptyList()
        val node = findNode(root) ?: return emptyList()
        val menus = node.at(11, 0, 0) as? JsonArray ?: return emptyList()
        return menus.flatMap { menu ->
            (menu.at(1) as? JsonArray)?.mapNotNull { section(it) }.orEmpty()
        }
    }

    /** The `node` of the `[32, node]` pair, wherever the envelope put it. */
    private fun findNode(e: JsonElement): JsonArray? {
        val a = e as? JsonArray ?: return null
        val kind = a.getOrNull(0) as? JsonPrimitive
        if (a.size == 2 && kind != null && !kind.isString && kind.content == KIND_MENU.toString() && a[1] is JsonArray) return a[1] as JsonArray
        return a.firstNotNullOfOrNull { findNode(it) }
    }

    private fun section(s: JsonElement): MenuSection? {
        val title = s.at(0, 0).text() ?: return null
        val items = (s.at(1, 0) as? JsonArray)?.mapNotNull { item(it) }.orEmpty()
        return if (items.isEmpty()) null else MenuSection(title, items)
    }

    private fun item(i: JsonElement): MenuItem? {
        val name = i.at(0, 0).text() ?: return null
        // The price rides [1][1]; an older shape had it at [1][0].
        val price = i.at(1, 1).text() ?: i.at(1, 0).text()
        return MenuItem(name = name, description = i.at(0, 1).text(), price = price)
    }

    private fun JsonElement?.at(vararg path: Int): JsonElement? {
        var cur: JsonElement? = this
        for (p in path) cur = (cur as? JsonArray)?.getOrNull(p) ?: return null
        return cur
    }

    private fun JsonElement?.text(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifBlank { null }
}
