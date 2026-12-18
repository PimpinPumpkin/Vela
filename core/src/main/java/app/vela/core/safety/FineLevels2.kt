package app.vela.core.safety

/**
 * The second round of finer rows, tried before the level the city already answers at ([FineFirstSource] falls through for a point in no unit):
 * Sao Paulo by police district (SSP-SP occurrence records of the newest 12 statistical months, counted per district of jurisdiction), Sydney by
 * suburb (BOCSAR monthly suburb counts of the newest 12 months over ABS suburb outlines and 2021 census residents) and Buenos Aires by barrio (BA Data
 * delitos of 2025 over 2022 census residents). The tables are baked by `tools/crimeworld/build_br_sp_dp.py`, `build_au_nsw_suburb.py` and
 * `build_ar_barrio.py` (layout in [FineTables]); the counts stay under the source's own offence text and the text is mapped here with [OffenceMapper],
 * so the "mostly ..." wording reads the same words the city-level rows do. A unit under [FineLevels.MIN_RESIDENTS] residents is a count-only row.
 */
object FineLevels2 {
    const val SAO_PAULO_RESOURCE = "br_sp_dp.json"
    const val SYDNEY_RESOURCE = "au_nsw_suburbs.json"
    const val BUENOS_AIRES_RESOURCE = "ar_ba_barrios.json"

    const val SAO_PAULO_ATTRIBUTION = "Sao Paulo State Public Security Department"
    const val SYDNEY_ATTRIBUTION = "NSW Bureau of Crime Statistics and Research, recorded criminal incidents by suburb (CC BY 4.0); ABS Suburbs and Localities 2021 outlines and Census 2021 residents (CC BY 4.0)"
    const val BUENOS_AIRES_ATTRIBUTION = "Gobierno de la Ciudad de Buenos Aires, BA Data delitos 2025 by barrio (CC BY); barrio outlines (BA Data); Instituto de Estadistica y Censos de la Ciudad (IDECBA), Censo 2022 residents by barrio (INDEC data, private households)"

    /** Each offence text of a table to its category, or nothing for text the mapper does not track. [generalTheft] reads a text starting "hurto" as general theft too (the comuna row's rule). */
    private fun mapCounts(c: Map<String, Int>, generalTheft: Boolean): Map<SafetyCategory, Int> {
        val out = HashMap<SafetyCategory, Int>()
        for ((text, n) in c) {
            OffenceMapper.map(text)?.category?.let { out.merge(it, n, Int::plus) }
            if (generalTheft && text.startsWith("Hurto", ignoreCase = true)) out.merge(SafetyCategory.THEFT_PERSON, n, Int::plus)
        }
        return out
    }

    private fun answer(
        resource: String, sourceId: String, unit: AreaUnit, refName: String, level: String, generalTheft: Boolean, lat: Double, lng: Double,
    ): AreaData? {
        val t = FineTables.load(resource)
        if (t.units.isEmpty() || t.refResidents <= 0) return null
        val u = t.unitNear(lat, lng) ?: return null
        val tracked = mapCounts(t.ref, generalTheft).filterValues { it > 0 }
        if (tracked.isEmpty()) return null
        val mine = mapCounts(u.counts, generalTheft)
        val counts = tracked.keys.associateWith { mine[it] ?: 0 }
        val ref = tracked.mapValues { it.value * 1000.0 / t.refResidents }
        return AreaData(
            sourceId, u.name, unit, counts, u.residents.takeIf { it >= FineLevels.MIN_RESIDENTS }, ref, refName, t.period, tracked.keys,
            generalTheft = generalTheft && SafetyCategory.THEFT_PERSON in tracked, compare = true, levelLabel = level,
        )
    }

    fun saoPaulo(lat: Double, lng: Double): AreaData? =
        answer(SAO_PAULO_RESOURCE, "br-ssp-dp", AreaUnit.PRECINCT, "the Sao Paulo state rate", "police district level", false, lat, lng)

    fun sydney(lat: Double, lng: Double): AreaData? =
        answer(SYDNEY_RESOURCE, "nsw-bocsar-suburb", AreaUnit.NEIGHBOURHOOD, "the New South Wales rate", "suburb level", false, lat, lng)

    fun buenosAires(lat: Double, lng: Double): AreaData? =
        answer(BUENOS_AIRES_RESOURCE, "ar-ba-barrio", AreaUnit.NEIGHBOURHOOD, "the Buenos Aires city rate", "barrio level", true, lat, lng)
}
