package app.vela.ui.map

/**
 * The results sheet's title. A category CHIP search ("Parks", the chip's own stable query) shows the category's display
 * name; typed text stays exactly as typed. [categoryLabel] is the localized label of the chip whose query equals the text CHARACTER FOR
 * CHARACTER (null when none does, which is every typed search).
 */
internal fun resultSheetTitle(query: String, categoryLabel: String?): String {
    val q = query.trim()
    return if (q.isNotEmpty() && !categoryLabel.isNullOrBlank()) categoryLabel else q
}

/** What to do with the results list's scroll when the sheet mounts: [savedKey] is the search the position was saved for,
 *  [key] the one mounting now. The same search restores the saved (index, offset); anything else starts at the top. */
internal fun resultsScrollRestore(savedKey: Any?, savedIndex: Int, savedOffset: Int, key: Any?): Pair<Int, Int> =
    if (savedKey != null && savedKey == key) savedIndex to savedOffset else 0 to 0

/** The position the results list had when its sheet unmounted for a place visit (a file-level holder: the sheet's own state dies with it). */
internal object ResultsScroll {
    private var key: Any? = null
    private var index = 0
    private var offset = 0
    fun save(k: Any, i: Int, o: Int) { key = k; index = i; offset = o }
    fun restore(k: Any): Pair<Int, Int> = resultsScrollRestore(key, index, offset, k)
}

/** The street line of a card without photos, and of every gas station: the address before its first comma, null for none. */
internal fun resultStreetLine(address: String?, fuelStation: Boolean, hasPhotoStrip: Boolean): String? {
    if (hasPhotoStrip && !fuelStation) return null
    return address?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() }
}

private val PRICELESS_KIND = Regex("\\b(parks?|gas( stations?)?|petrol( stations?)?)\\b", RegexOption.IGNORE_CASE)

/** Whether the filter row carries Price for this search: parks and gas stations have none to show. */
internal fun resultChipHasPrice(searchKey: String?): Boolean = searchKey.isNullOrBlank() || !PRICELESS_KIND.containsMatchIn(searchKey)
