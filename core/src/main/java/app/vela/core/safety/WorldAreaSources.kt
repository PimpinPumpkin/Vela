package app.vela.core.safety

import app.vela.core.model.LatLngBounds

/**
 * The area-table sources (`AreaTableSource` over the bundled tables) and the profiles that route places to them. [SafetyProfiles] and [SafetySources] only splice these lists in,
 * so a new country is one entry here. Order inside [early] and [late] matters as in [SafetyProfiles]: first box wins.
 */
object WorldAreaProfiles {
    private fun b(s: Double, w: Double, n: Double, e: Double) = LatLngBounds(s, w, n, e)
    private fun p(id: String, name: String, residents: Int, box: LatLngBounds, source: String) =
        SafetyProfile(id, name, residents, listOf(box), source, fixedBaseline = true)

    /**
     * Victoria in three boxes that stay on the Victorian side of the Murray (the New South Wales box above them holds the
     * border strip, and a New South Wales town in a Victorian box would answer no data); placed before New South Wales.
     */
    val early: Array<SafetyProfile> = arrayOf(
        SafetyProfile(
            "au-vic", "Victoria", 6_700_000,
            listOf(b(-39.2, 141.1, -37.6, 150.05), b(-37.6, 141.1, -36.15, 147.9), b(-36.15, 141.1, -35.4, 143.5)),
            "au-vic-csa", fixedBaseline = true,
        ),
        // Queensland in two boxes that stay north of the New South Wales coastal border (Byron Bay and Tweed stay with nsw).
        SafetyProfile(
            "au-qld", "Queensland", 5_580_000,
            listOf(b(-28.16, 138.0, -10.0, 154.0), b(-29.2, 138.0, -28.16, 152.1)),
            "au-qld-qps", fixedBaseline = true,
        ),
        // The ACT sits inside the New South Wales box; its suburb outlines come first and a place outside them goes to the New South Wales source.
        SafetyProfile("au-act", "Australian Capital Territory", 450_000, AreaTables.load("au_act_suburbs.json").outlineBoxes(0.003), "au-act", fixedBaseline = true),
    )

    /** After every entry of [SafetyProfiles] but the Eurostat country boxes. */
    val late: List<SafetyProfile> = listOf(
        // South Korea before Japan: the Japan box also holds the peninsula, and the first box wins.
        SafetyProfile("kr-district", "South Korea", 51_000_000, AreaTables.load("kr_districts.json").outlineBoxes(0.03), "kr-district", fixedBaseline = true),
        p("jp-prefecture", "Japan", 124_000_000, b(24.0, 122.9, 45.6, 146.0), "jp-prefecture"),
        SafetyProfile(
            "ca-cma", "Canada", 40_000_000, AreaTables.load("ca_cma.json").outlineBoxes(), "ca-cma", fixedBaseline = true,
        ),
        // A municipal police service outside every CMA (its own box gate; the CMA source above chains to it for a place in a CMA box).
        SafetyProfile("ca-police", "Canada", 40_000_000, AreaTables.load("ca_police.json").outlineBoxes(), "ca-police", fixedBaseline = true),
        // Sweden in three boxes that keep off Finland's west coast, Estonia and Latvia (a box point in Norway or the Torne valley goes to the Eurostat table through `otherwise`).
        SafetyProfile(
            "se-kommun", "Sweden", 10_500_000,
            listOf(b(55.35, 11.0, 62.0, 19.2), b(62.0, 11.9, 65.8, 21.0), b(65.8, 11.9, 69.1, 24.17)),
            "se-kommun", fixedBaseline = true,
        ),
        // Uruguay before Brazil: the Rio Grande do Sul outline box holds most of it.
        SafetyProfile("uy-department", "Uruguay", 3_400_000, AreaTables.load("uy_departments.json").outlineBoxes(0.02), "uy-department", fixedBaseline = true),
        SafetyProfile(
            "br-municipality", "Brazil", 213_000_000, AreaTables.load("br_municipalities.json").outlineBoxes(0.1), "br-municipality", fixedBaseline = true,
        ),
        SafetyProfile("in-state", "India", 1_400_000_000, AreaTables.load("in_states.json").outlineBoxes(0.05), "in-state", fixedBaseline = true),
        SafetyProfile("mx-state", "Mexico", 126_000_000, AreaTables.load("mx_states.json").outlineBoxes(0.05), "mx-state", fixedBaseline = true),
        // Singapore before Malaysia: the Johor district boxes reach the island.
        SafetyProfile("sg-npc", "Singapore", 3_700_000, AreaTables.load("sg_npc.json").outlineBoxes(0.005), "sg-npc", fixedBaseline = true),
        SafetyProfile("my-district", "Malaysia", 33_000_000, AreaTables.load("my_districts.json").outlineBoxes(0.02), "my-district", fixedBaseline = true),
        SafetyProfile("cr-canton", "Costa Rica", 5_200_000, AreaTables.load("cr_cantons.json").outlineBoxes(0.02), "cr-canton", fixedBaseline = true),
        // Ceuta and Melilla sit south of the Spain country box; two small boxes route them to the Eurostat source, whose Spain hook answers from the municipal table.
        p("es-ceuta", "Ceuta", 83_000, b(35.84, -5.40, 35.93, -5.26), "eurostat-region"),
        p("es-melilla", "Melilla", 87_000, b(35.26, -3.00, 35.34, -2.90), "eurostat-region"),
        SafetyProfile("co-municipality", "Colombia", 53_000_000, AreaTables.load("co_municipalities.json").outlineBoxes(0.03), "co-municipality", fixedBaseline = true),
        SafetyProfile("pe-district", "Peru", 34_000_000, AreaTables.load("pe_districts.json").outlineBoxes(0.03), "pe-district", fixedBaseline = true),
        SafetyProfile("cl-comuna", "Chile", 20_000_000, AreaTables.load("cl_comunas.json").outlineBoxes(0.03), "cl-comuna", fixedBaseline = true),
        SafetyProfile("au-wa", "Western Australia", 2_980_000, listOf(b(-35.5, 112.8, -13.5, 129.0)), "au-wa", fixedBaseline = true),
        SafetyProfile("ar-ba-comuna", "Buenos Aires", 3_100_000, AreaTables.load("ar_ba_comunas.json").outlineBoxes(0.003), "ar-ba-comuna", fixedBaseline = true),
        SafetyProfile("au-nt", "Northern Territory", 260_000, AreaTables.load("au_nt_areas.json").outlineBoxes(0.0), "au-nt", fixedBaseline = true),
        p("tw-township", "Taiwan", 23_400_000, b(21.8, 119.3, 25.4, 122.1), "tw-township"),
    ) + EuropeMunicipal.profiles() + AfricaSubnational.profiles()
}

object WorldAreaSources {
    /** Spain by municipality: not a profile of its own (a test pins Madrid to the Eurostat profile), asked first by the Eurostat source for a place in Spain. */
    fun spain(fetcher: SafetyFetcher): SafetySource = AreaTableSource(
        "es-municipality", "Ministerio del Interior, Balance de Criminalidad by municipality (Ley 37/2007 reuse); Wikidata population (CC0); geoBoundaries outlines (CC BY 4.0)",
        "es_municipalities.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher,
    )

    /**
     * Canada's levels behind the census metropolitan area: a municipal police service outside every CMA, then the province or territory.
     * The `ca-cma` source answers through this chain, so a place in a CMA box but outside the CMA outline still gets the finest level there is.
     */
    private fun canadaPolice(fetcher: SafetyFetcher): SafetySource = AreaTableSource(
        "ca-police", "Statistics Canada, crime statistics by police department (Open Government License, Canada)",
        "ca_police.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, levelLabel = "police service level",
        otherwise = canadaProvince(fetcher),
    )

    private fun canadaProvince(fetcher: SafetyFetcher): SafetySource = AreaTableSource(
        "ca-prov", "Statistics Canada, police-reported crime by province and territory, table 35-10-0177 (OGL Canada); province and territory boundaries (Esri Canada copy)",
        "ca_prov.json", AreaUnit.REGION, AreaTableSource.POLYGONS, fetcher, levelLabel = "province level",
    )

    fun all(fetcher: SafetyFetcher): List<SafetySource> = listOf(
        canadaPolice(fetcher), canadaProvince(fetcher),
        AreaTableSource(
            "au-vic-csa", "Crime Statistics Agency Victoria, recorded offences by local government area (CC BY 4.0); ABS ASGS 2021 boundaries",
            "au_vic_lga.json", AreaUnit.MUNICIPALITY, AreaTableSource.australiaLga(setOf("2")), fetcher,
        ),
        QueenslandPoliceSource(fetcher),
        AreaTableSource(
            "jp-prefecture", "National Police Agency recorded offences by prefecture via the e-Stat Statistics Dashboard; GSI reverse geocoder",
            "jp_prefectures.json", AreaUnit.REGION, AreaTableSource.JAPAN_PREFECTURE, fetcher,
        ),
        AreaTableSource(
            "ca-cma", "Statistics Canada, police-reported crime by census metropolitan area, table 35-10-0177 (OGL Canada); Esri Canada copy of the 2021 CMA boundaries",
            "ca_cma.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, otherwise = canadaPolice(fetcher),
        ),
        // Northern Ireland by district: built and tested, not routed by a profile (the England, Wales and Northern Ireland profile gives street points there, which are finer).
        AreaTableSource(
            "gb-ni-district", "Police Service of Northern Ireland (Open Government Licence)",
            "gb_ni_districts.json", AreaUnit.MUNICIPALITY, AreaTableSource.onsDistrict("N09"), fetcher,
        ),
        AreaTableSource(
            "se-kommun", "Brottsförebyggande rådet via Kolada (RKA), reported offences by municipality (CC BY 4.0); SCB municipality outlines",
            "se_kommun.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher, otherwise = EurostatRegionSource(fetcher),
        ),
        AreaTableSource(
            "br-municipality", "Ministerio da Justica e Seguranca Publica, Sinesp VDE occurrences by municipality; IBGE population and boundaries",
            "br_municipalities.json", AreaUnit.MUNICIPALITY, BrazilMunicipalityLocator(), fetcher,
        ),
        AreaTableSource(
            "in-state", "National Crime Records Bureau, Crime in India 2022 (Table 1A.4, Government Open Data License - India); geoBoundaries (CC BY 2.5 IN)",
            "in_states.json", AreaUnit.REGION, AreaTableSource.POLYGONS, fetcher,
        ),
        AreaTableSource(
            "mx-state", "Mexico's National Public Security System",
            "mx_states.json", AreaUnit.REGION, AreaTableSource.POLYGONS, fetcher,
        ),
        AreaTableSource(
            "my-district", "PDRM police-recorded crime by police district via DOSM (CC BY 4.0), mapped to administrative districts; DOSM Census 2020 population and boundaries",
            "my_districts.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher,
        ),
        AreaTableSource(
            "cr-canton", "Poder Judicial de Costa Rica, OIJ police-recorded offenses by canton (CC BY); Wikidata population (INEC Census 2022); geoBoundaries outlines",
            "cr_cantons.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher,
        ),
        AreaTableSource(
            "co-municipality", "Policia Nacional de Colombia, datos.gov.co (CC BY-SA 4.0) by municipality; DANE population projections; geoBoundaries outlines (CC BY 4.0)",
            "co_municipalities.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher,
        ),
        AreaTableSource(
            "pe-district", "Peruvian Ministry of the Interior, police reports by district (Open Data Commons Attribution License)",
            "pe_districts.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher,
        ),
        AreaTableSource(
            "kr-district", "Korean National Police Agency; Statistics Korea",
            "kr_districts.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher,
        ),
        AreaTableSource(
            "cl-comuna", "Biblioteca del Congreso Nacional, Estadisticas Territoriales (denuncias from the Subsecretaria de Prevencion del Delito) by comuna; INE population projections; geoBoundaries outlines (CC BY 3.0 IGO)",
            "cl_comunas.json", AreaUnit.MUNICIPALITY, AreaTableSource.POLYGONS, fetcher,
        ),
        AreaTableSource(
            "sg-npc", "Singapore Police Force, offences by neighbourhood police centre (Singapore Open Data Licence); SingStat population by planning area overlaid on the centre boundaries",
            "sg_npc.json", AreaUnit.NEIGHBOURHOOD, AreaTableSource.POLYGONS, fetcher,
        ),
        WaPoliceSource(fetcher),
        AreaTableSource(
            "au-act", "ACT Policing crime statistics by suburb (CC BY 4.0); ABS Census 2021 population and suburb boundaries",
            "au_act_suburbs.json", AreaUnit.NEIGHBOURHOOD, AreaTableSource.POLYGONS, fetcher, otherwise = NswBocsSource(fetcher),
        ),
        buenosAiresComuna(fetcher),
        AreaTableSource(
            "au-nt", "Northern Territory Police crime statistics by police region and SA2 (CC BY); ABS ERP and ASGS 2021 SA2 boundaries (urban regions are unions of SA2s)",
            "au_nt_areas.json", AreaUnit.REGION, AreaTableSource.POLYGONS, fetcher,
        ),
        AreaTableSource(
            "uy-department", "Ministerio del Interior de Uruguay, delitos denunciados by department (Licencia de DAG); INE Census 2023 population via Wikidata (CC0); geoBoundaries outlines (ODbL)",
            "uy_departments.json", AreaUnit.REGION, AreaTableSource.POLYGONS, fetcher,
        ),
        AreaTableSource(
            "tw-township", "Taiwan National Police Agency",
            "tw_townships.json", AreaUnit.MUNICIPALITY, AreaTableSource.TAIWAN_TOWNSHIP, fetcher,
        ),
    ) + AfricaSubnational.sources(fetcher) + EuropeMunicipal.sources(fetcher) + fineLevels(fetcher)

    /**
     * Cities answered one level finer than their old source, in front of it (later entries of the source map win by id): Tokyo by cho-chome, Rio de Janeiro by
     * police precinct. Each falls through to the old source for a point in no unit.
     */
    fun fineLevels(fetcher: SafetyFetcher): List<SafetySource> = listOf(
        FineFirstSource(TokyoMpdSource(fetcher), FineLevels.TOKYO_ATTRIBUTION, FineLevels::tokyo),
        FineFirstSource(RioSource(fetcher), FineLevels.RIO_ATTRIBUTION, FineLevels::rio),
        // Sao Paulo by police district, Sydney by suburb, Buenos Aires by barrio.
        FineFirstSource(SaoPauloSource(fetcher), FineLevels2.SAO_PAULO_ATTRIBUTION, FineLevels2::saoPaulo),
        FineFirstSource(NswBocsSource(fetcher), FineLevels2.SYDNEY_ATTRIBUTION, FineLevels2::sydney),
        FineFirstSource(buenosAiresComuna(fetcher), FineLevels2.BUENOS_AIRES_ATTRIBUTION, FineLevels2::buenosAires),
    )

    /** Buenos Aires by comuna: the level a point outside every barrio outline still answers at. */
    private fun buenosAiresComuna(fetcher: SafetyFetcher): SafetySource = AreaTableSource(
        "ar-ba-comuna", "Gobierno de la Ciudad de Buenos Aires, delitos 2025 by comuna (open data); Census 2022 population via Wikidata (CC0); comuna boundaries",
        "ar_ba_comunas.json", AreaUnit.NEIGHBOURHOOD, AreaTableSource.POLYGONS, fetcher,
    )
}
