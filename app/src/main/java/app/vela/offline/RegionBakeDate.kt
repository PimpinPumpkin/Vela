package app.vela.offline

/**
 * The "updated <date>" at the end of an installed region's row in Settings > Offline maps (SPEC
 * 7.3): the newest bake date among the files the row's Update brings up to date. Those are the
 * routing file, the place pack, and the places and basemap archives that belong to the region, so
 * the date moves when any of them is updated, by a patch or a whole download.
 *
 * Routing, places and basemap revs are the UTC bake date as yyyymmdd. A place pack's rev counts
 * up, so its date is the manifest's `updatedAt`, kept at install ([PoiPackStore.installedDate]).
 */
object RegionBakeDate {
    /** [rev] when it is a yyyymmdd date, else 0: a routing file installed before revs were kept
     *  is 0, and a counter is not a date. */
    fun date(rev: Int): Int = if (rev in 20000101..29991231) rev else 0

    /** The UTC date of an ISO 8601 time ("2026-12-02T07:45:32Z") as yyyymmdd, 0 when it is not one. */
    fun fromIso(iso: String?): Int {
        val m = ISO_DATE.matchEntire(iso?.trim().orEmpty()) ?: return 0
        val (y, mo, d) = m.destructured.let { (a, b, c) -> Triple(a.toInt(), b.toInt(), c.toInt()) }
        if (mo !in 1..12 || d !in 1..31) return 0
        return date(y * 10000 + mo * 100 + d)
    }

    /** [region]'s date from the installed files: its routing file's rev, the bake date of the pack
     *  [packId] (its own or a shared parent's, null when none), and the newest archive of
     *  [archives] that belongs to it. [skip] names grid cells, which have their own row. 0 when no
     *  installed file carries a date. */
    fun of(
        region: RoutingRegion,
        obf: ObfStore,
        packs: PoiPackStore,
        packId: String?,
        archives: List<PmtilesRegionStore>,
        skip: Set<String> = emptySet(),
    ): Int = maxOf(
        date(obf.installedRev(region.id)),
        packId?.takeIf { it in packs.installedIds() }?.let { date(packs.installedDate(it)) } ?: 0,
        archives.maxOfOrNull { date(it.newestRevFor(region, skip)) } ?: 0,
    )

    private val ISO_DATE = Regex("(\\d{4})-(\\d{2})-(\\d{2})(?:[T ].*)?")
}
