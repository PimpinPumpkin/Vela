package app.vela.core.safety

import java.util.concurrent.ConcurrentHashMap

/**
 * One European country answered at municipality (or district) level from its statistics office's own table, bundled as an [AreaTable]
 *. [id] is the source id and the profile id; [iso] keeps a neighbor's place out of the profile's boxes;
 * [residents] is the country's population (profile display only).
 */
class EuMunicipalCountry(
    val id: String,
    val iso: String,
    val country: String,
    val resource: String,
    val attribution: String,
    val unit: AreaUnit,
    val levelLabel: String,
    val residents: Int,
)

/**
 * One generic loader over [AreaTable] plus one entry per country in [countries].
 * A place is read against the smallest bundled outline that holds it (an enclosed town inside its surrounding district reads as the
 * town), then within [SafetyHoods.EDGE_M] of an outline edge by the same eight-direction walk as [AreaEdge]; a point in no unit (the sea,
 * a neighbor) hands over to the Eurostat region table. The profiles go after the other area tables and before the Eurostat country boxes.
 */
object EuropeMunicipal {
    /**
     * Finland, Norway, Denmark and Poland keep the source ids their city profiles in [SafetyProfiles] already name (`fi-statfin`, `no-ssb`, `dk-statbank`, `pl-police`), so those
     * profiles, now shadowed by the national tables below, answer from the same bundled table; [FinlandSource], [NorwaySource], [DenmarkSource] and [PolandSource] stay as classes.
     */
    val countries: List<EuMunicipalCountry> = listOf(
        EuMunicipalCountry(
            "fi-statfin", "FI", "Finland", "fi_kunta.json",
            "Statistics Finland, StatFin recorded offences by municipality 2025, table 13ex, and population 11ra (CC BY 4.0); GISCO LAU 2023 municipality outlines (EuroGeographics)",
            AreaUnit.MUNICIPALITY, "municipality level", 5_600_000,
        ),
        EuMunicipalCountry(
            "no-ssb", "NO", "Norway", "no_kommune.json",
            "Statistics Norway",
            AreaUnit.MUNICIPALITY, "municipality level", 5_600_000,
        ),
        EuMunicipalCountry(
            "dk-statbank", "DK", "Denmark", "dk_kommune.json",
            "Statistics Denmark",
            AreaUnit.MUNICIPALITY, "municipality level", 6_000_000,
        ),
        EuMunicipalCountry(
            "de-kreis", "DE", "Germany", "de_kreise.json",
            "German Federal Criminal Police Office, police crime statistics 2025 by district; boundaries from EuroGeographics",
            AreaUnit.MUNICIPALITY, "district level", 83_000_000,
        ),
        EuMunicipalCountry(
            "pl-police", "PL", "Poland", "pl_powiaty.json",
            "Statistics Poland, offenses recorded by the police by district, 2025",
            AreaUnit.MUNICIPALITY, "district level", 37_500_000,
        ),
        EuMunicipalCountry(
            "pt-concelho", "PT", "Portugal", "pt_concelhos.json",
            "Statistics Portugal, crimes recorded by the police by municipality, 2025; boundaries from EuroGeographics",
            AreaUnit.MUNICIPALITY, "municipality level", 10_400_000,
        ),
        EuMunicipalCountry(
            "ie-cso", "IE", "Ireland", "ie_garda.json",
            "Central Statistics Office, Ireland (CC BY 4.0)",
            AreaUnit.MUNICIPALITY, "Garda station area level", 5_150_000,
        ),
        EuMunicipalCountry(
            "cz-policie", "CZ", "Czechia", "cz_obce.json",
            "Czech Police crime map (CC BY 4.0)",
            AreaUnit.MUNICIPALITY, "municipality level", 10_900_000,
        ),
        EuMunicipalCountry(
            "be-police", "BE", "Belgium", "be_communes.json",
            "Belgian Federal Police, police crime statistics 2025 by municipality; boundaries from EuroGeographics",
            AreaUnit.MUNICIPALITY, "municipality level", 11_900_000,
        ),
        EuMunicipalCountry(
            "lt-ird", "LT", "Lithuania", "lt_savivaldybes.json",
            "Lithuanian Ministry of the Interior, registered crimes by municipality, 2025; boundaries from EuroGeographics",
            AreaUnit.MUNICIPALITY, "municipality level", 2_860_000,
        ),
        EuMunicipalCountry(
            "si-police", "SI", "Slovenia", "si_upravne_enote.json",
            "Slovenian Police, criminal offenses reported by administrative unit, 2024; Statistical Office of Slovenia population",
            AreaUnit.MUNICIPALITY, "district level", 2_130_000,
        ),
    )

    /** Smallest-outline-first index of one table's rings, with the edge walk. */
    internal class Index(table: AreaTable) {
        private class Box(val key: String, val south: Double, val west: Double, val north: Double, val east: Double, val rings: List<DoubleArray>) {
            val size get() = (north - south) * (east - west)
        }

        private val boxes: List<Box> = table.rings.map { (key, rs) ->
            var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
            for (r in rs) for (i in r.indices step 2) {
                s = minOf(s, r[i]); n = maxOf(n, r[i]); w = minOf(w, r[i + 1]); e = maxOf(e, r[i + 1])
            }
            Box(key, s, w, n, e, rs)
        }.sortedBy { it.size }

        fun keyAt(lat: Double, lng: Double): String? =
            boxes.firstOrNull { b -> lat in b.south..b.north && lng in b.west..b.east && b.rings.any { SafetyCities.inRing(it, lat, lng) } }?.key

        /** The unit within [SafetyHoods.EDGE_M] of the point (eight directions, 100 m steps); null when none is that close. */
        fun keyNear(lat: Double, lng: Double): String? {
            val mLat = 1.0 / 111_320.0
            val mLng = 1.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(lat)))
            var best: String? = null
            var bestD = Double.MAX_VALUE
            for ((dy, dx) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 1, 1 to -1, -1 to 1, -1 to -1)) {
                val k = if (dy != 0 && dx != 0) 0.7071 else 1.0
                var d = 100.0
                while (d <= SafetyHoods.EDGE_M && d < bestD) {
                    val hit = keyAt(lat + dy * k * d * mLat, lng + dx * k * d * mLng)
                    if (hit != null) { best = hit; bestD = d; break }
                    d += 100.0
                }
            }
            return best
        }
    }

    private val indexes = ConcurrentHashMap<AreaTable, Index>()

    /** The unit holding the point, else the nearest within the 600 m edge rule. */
    val LOCATOR = AreaLocator { _, table, lat, lng -> unitAt(table, lat, lng)?.let { AreaKey(it) } }

    internal fun unitAt(table: AreaTable, lat: Double, lng: Double): String? {
        val ix = indexes.getOrPut(table) { Index(table) }
        return ix.keyAt(lat, lng) ?: ix.keyNear(lat, lng)
    }

    fun profiles(): List<SafetyProfile> = countries.map {
        SafetyProfile(it.id, it.country, it.residents, AreaTables.load(it.resource).outlineBoxes(0.02), it.id, fixedBaseline = true, iso = it.iso)
    }

    /**
     * What a place no unit of its own country's table holds is handed to: the table of a neighbor that does hold it (a profile box of Norway
     * reaches Finland's Utsjoki, one of Germany reaches Strasbourg's side of the Rhine only in the sea of boxes), else the Eurostat region table.
     */
    private class Handover(
        override val id: String, private val self: String, private val others: List<Pair<EuMunicipalCountry, SafetySource>>, private val eurostat: SafetySource,
    ) : SafetySource {
        override val attribution: String = eurostat.attribution

        override suspend fun load(req: SafetyRequest): SafetyData? {
            for ((c, src) in others) {
                if (c.id == self) continue
                val table = AreaTables.load(c.resource)
                if (indexes.getOrPut(table) { Index(table) }.keyAt(req.center.lat, req.center.lng) != null) return src.load(req)
            }
            return eurostat.load(req)
        }
    }

    fun sources(fetcher: SafetyFetcher): List<SafetySource> {
        fun plain(c: EuMunicipalCountry, otherwise: SafetySource?) =
            AreaTableSource(c.id, c.attribution, c.resource, c.unit, LOCATOR, fetcher, otherwise = otherwise, levelLabel = c.levelLabel)
        val bare = countries.map { it to plain(it, null) as SafetySource }
        return countries.map { plain(it, Handover(it.id + "-handover", it.id, bare, EurostatRegionSource(fetcher))) }
    }
}
