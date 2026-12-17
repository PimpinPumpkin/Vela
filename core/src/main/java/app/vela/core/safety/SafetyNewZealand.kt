package app.vela.core.safety

/**
 * New Zealand by territorial authority (67): NZ Police's victimisations of the 12 months November 2025 to October 2026 from the policedata.nz "Victimisations
 * Time and Place" dashboard (Map sheet crosstab, area unit known), against the New Zealand rate, with the Stats NZ estimated resident population at 30 June 2025
 * and the Stats NZ 2025 territorial authority outlines bundled (`nz_territorial.json`, built by `tools/crimeworld/nz_tableau_export.py` and `build_nz.py`).
 * The place's authority comes from the outlines, no request, with the same 600 m edge rule as [ScotlandAreas] ([AreaEdge]); a point in none is no data.
 * Kinds: Violence = assault, Robbery, Vehicle theft, Theft from a person (shown as Pickpocketing).
 */
object NewZealandAreas {
    const val RESOURCE = "nz_territorial.json"
    const val ID = "nz-territorial"

    fun source(fetcher: SafetyFetcher): SafetySource = AreaTableSource(
        ID, "New Zealand Police, victimisations by territorial authority (policedata.nz, CC BY 4.0); Stats NZ estimated resident population and territorial authority boundaries 2025 (CC BY 4.0)",
        RESOURCE, AreaUnit.MUNICIPALITY, ScotlandAreas.LOCATOR, fetcher, levelLabel = "territorial authority level",
    )

    fun profile(): SafetyProfile =
        SafetyProfile(ID, "New Zealand", 5_300_000, AreaTables.load(RESOURCE).outlineBoxes(0.02), ID, fixedBaseline = true, iso = "NZ")
}
