package app.vela.core.data.transit

/** Station icons and collision priority shared by the live and offline map layers. */
object TransitStationBadges {

    enum class Region(val metroIcon: String, val trainIcon: String = ICON_TRAIN) {
        DE(ICON_DE_U, ICON_DE_S),
        AT(ICON_AT_U, ICON_AT_S),
        CH(ICON_METRO),
        GB_LONDON(ICON_GB_TUBE, ICON_GB_RAIL),
        GB(ICON_EU_M, ICON_GB_RAIL),
        FR_PARIS(ICON_FR_M, ICON_FR_RER),
        FR(ICON_FR_M),
        DK(ICON_DK_M, ICON_DK_S),
        NORDIC_T(ICON_NORDIC_T),
        METRO_M_RED(ICON_EU_M),
        GLOBAL(ICON_METRO),
    }

    enum class Tier(val tag: String) {
        HUB("hub"),
        SUBURBAN("suburban"),
        METRO("metro"),
        TRAM("tram"),
        BUS("bus"),
    }

    data class Spec(val tier: Tier, val sortKey: Float, val iconId: String)

    // Universal icons
    const val ICON_HUB = "vela-transit-hub"
    const val ICON_TRAIN = "vela-transit-stop-train"
    const val ICON_METRO = "vela-transit-stop-metro"
    const val ICON_TRAM = "vela-transit-stop-tram"
    const val ICON_BUS = "vela-transit-stop"
    const val ICON_TRAIN_TRAM = "vela-transit-train-tram"

    // Regional icons drawn by PoiIcons
    const val ICON_DE_S = "vela-sign-de-s"
    const val ICON_DE_U = "vela-sign-de-u"
    const val ICON_DE_SU = "vela-sign-de-su"
    const val ICON_DE_S_TRAM = "vela-sign-de-s-tram"
    const val ICON_DE_TRAIN_S = "vela-sign-de-train-s"
    const val ICON_DE_TRAIN_U = "vela-sign-de-train-u"
    const val ICON_DE_TRAIN_SU = "vela-sign-de-train-su"
    const val ICON_DE_TRAIN_S_TRAM = "vela-sign-de-train-s-tram"
    const val ICON_DE_DB = "vela-sign-de-db"
    const val ICON_DE_S_DB = "vela-sign-de-sdb"
    const val ICON_DE_U_DB = "vela-sign-de-udb"

    const val ICON_AT_U = "vela-sign-at-u"
    const val ICON_AT_S = "vela-sign-at-s"
    const val ICON_AT_US = "vela-sign-at-us"
    const val ICON_AT_HUB_S = "vela-sign-at-hub-s"

    const val ICON_GB_TUBE = "vela-sign-gb-tube"
    const val ICON_GB_RAIL = "vela-sign-gb-rail"
    const val ICON_GB_TUBE_RAIL = "vela-sign-gb-tube-rail"

    const val ICON_FR_M = "vela-sign-fr-m"
    const val ICON_FR_RER = "vela-sign-fr-rer"
    const val ICON_FR_M_RER = "vela-sign-fr-m-rer"

    const val ICON_DK_S = "vela-sign-dk-s"
    const val ICON_DK_M = "vela-sign-dk-m"

    const val ICON_NORDIC_T = "vela-sign-nordic-t"
    const val ICON_EU_M = "vela-sign-eu-m"

    private data class Country(val polygon: String, val prefix: String, val region: Region)

    private val countries = listOf(
        Country("germany", "de", Region.DE),
        Country("austria", "at", Region.AT),
        Country("switzerland", "ch", Region.CH),
        Country("great-britain", "gb", Region.GB),
        Country("france", "fr", Region.FR),
        Country("denmark", "dk", Region.DK),
        Country("sweden", "se", Region.NORDIC_T),
        Country("norway", "no", Region.NORDIC_T),
        Country("italy", "it", Region.METRO_M_RED),
        Country("spain", "es", Region.METRO_M_RED),
        Country("netherlands", "nl", Region.METRO_M_RED),
        Country("belgium", "be", Region.METRO_M_RED),
        Country("poland", "pl", Region.METRO_M_RED),
        Country("czech-republic", "cz", Region.METRO_M_RED),
        Country("hungary", "hu", Region.METRO_M_RED),
        Country("portugal", "pt", Region.METRO_M_RED),
        Country("greece", "gr", Region.METRO_M_RED),
        Country("finland", "fi", Region.METRO_M_RED),
        Country("romania", "ro", Region.METRO_M_RED),
        Country("bulgaria", "bg", Region.METRO_M_RED),
    )

    /** Match specific metro regions before their containing country. */
    val POLYGON_REGIONS = listOf("france-ile-de-france" to Region.FR_PARIS) + countries.map { it.polygon to it.region }
    private val ISO_PREFIX_REGION = countries.associate { it.prefix to it.region } + ("uk" to Region.GB)

    /** Prefer the map polygon to a cross-border feed prefix. London and Paris have local signs. */
    fun resolveRegion(polygonRegion: Region?, stopIds: List<String>, lat: Double, lng: Double): Region =
        when (val base = polygonRegion ?: dominantPrefixRegion(stopIds)) {
            Region.GB -> if (lat in 51.28..51.70 && lng in -0.52..0.34) Region.GB_LONDON else base
            Region.FR -> if (lat in 48.55..49.12 && lng in 1.90..2.80) Region.FR_PARIS else base
            else -> base
        }

    private fun dominantPrefixRegion(stopIds: List<String>): Region {
        if (stopIds.isEmpty()) return Region.GLOBAL
        val counts = IntArray(Region.entries.size)
        var best = Region.GLOBAL
        for (id in stopIds) {
            if (id.indexOf('-') != 2) continue
            val r = ISO_PREFIX_REGION[id.substring(0, 2).lowercase()] ?: continue
            if (++counts[r.ordinal] > counts[best.ordinal]) best = r
        }
        return best
    }

    /** Skip dense bus stops during city-level fetches. */
    fun isStationStop(modes: List<String>, includeTrams: Boolean): Boolean = modes.any {
        when (Transitous.tierOf(it)) {
            null -> false
            Transitous.Tier.TRAM -> includeTrams
            else -> true
        }
    }

    /** Choose the badge and its placement priority for a GTFS stop complex. */
    fun classifyStop(modes: List<String>, region: Region): Spec {
        var hasMainline = false
        var hasRegionalRail = false
        var hasSuburban = false
        var hasSubway = false
        var hasTram = false
        for (m in modes) {
            when (m) {
                "HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL" -> hasMainline = true
                "REGIONAL_RAIL", "REGIONAL_FAST_RAIL", "RAIL", "TRANSIT" -> hasRegionalRail = true
                "SUBURBAN" -> hasSuburban = true
                "SUBWAY", "METRO" -> hasSubway = true
                "TRAM", "LIGHT_RAIL", "FUNICULAR", "CABLE_CAR", "AERIAL_LIFT" -> hasTram = true
            }
        }
        val hasRail = hasMainline || hasRegionalRail
        val icon = when {
            !hasRail && !hasSuburban && !hasSubway -> if (hasTram) ICON_TRAM else ICON_BUS
            region == Region.DE -> when {
                // Only true long-distance/high-speed/night-rail hubs wear the red DB mainline box.
                hasMainline && hasSuburban -> ICON_DE_S_DB
                hasMainline && hasSubway -> ICON_DE_U_DB
                hasMainline -> ICON_DE_DB
                // Regional rail + urban rapid transit combinations (no DB box).
                hasRegionalRail && hasSuburban && hasSubway -> ICON_DE_TRAIN_SU
                hasRegionalRail && hasTram -> ICON_DE_TRAIN_S_TRAM
                hasRegionalRail && hasSuburban -> ICON_DE_TRAIN_S
                hasRegionalRail && hasSubway -> ICON_DE_TRAIN_U
                hasRegionalRail -> ICON_TRAIN
                // Urban S-Bahn / U-Bahn / Tram interchanges.
                hasSuburban && hasSubway -> ICON_DE_SU
                hasSuburban && hasTram -> ICON_DE_S_TRAM
                hasSuburban -> ICON_DE_S
                else -> ICON_DE_U
            }
            region == Region.AT -> when {
                hasMainline && hasSuburban -> ICON_AT_HUB_S
                hasMainline -> ICON_HUB
                hasRegionalRail && hasTram -> ICON_TRAIN_TRAM
                hasRegionalRail && hasSuburban -> ICON_AT_HUB_S
                hasRegionalRail -> ICON_TRAIN
                hasSubway && hasSuburban -> ICON_AT_US
                hasSubway -> ICON_AT_U
                hasSuburban && hasTram -> ICON_TRAIN_TRAM
                else -> ICON_AT_S
            }
            region == Region.GB_LONDON && hasSubway -> if (hasRail) ICON_GB_TUBE_RAIL else ICON_GB_TUBE
            region == Region.GB_LONDON || region == Region.GB -> if (hasRail || hasSuburban) ICON_GB_RAIL else ICON_EU_M
            region == Region.FR_PARIS && hasSubway && hasSuburban -> ICON_FR_M_RER
            hasMainline -> ICON_HUB
            hasRegionalRail || hasSuburban && (region == Region.CH || region == Region.GLOBAL) ->
                if (hasTram) ICON_TRAIN_TRAM else ICON_TRAIN
            region == Region.DK && hasSuburban -> ICON_DK_S
            hasSubway -> region.metroIcon
            else -> region.trainIcon
        }
        // A tram-train stop yields to intercity hubs and keeps its regional badge.
        return when {
            hasMainline -> Spec(Tier.HUB, 0f, icon)
            hasRegionalRail && !hasTram -> Spec(Tier.HUB, 1f, icon)
            hasSuburban -> Spec(Tier.SUBURBAN, 2f, icon)
            hasRegionalRail -> Spec(Tier.SUBURBAN, 2.5f, icon)
            hasSubway -> Spec(Tier.METRO, 3f, icon)
            hasTram -> Spec(Tier.TRAM, 4f, icon)
            else -> Spec(Tier.BUS, 5f, icon)
        }
    }

    fun osmStationIcon(subclass: String, region: Region): String = when (subclass) {
        "tram_stop" -> ICON_TRAM
        "subway", "light_rail", "monorail" -> region.metroIcon
        else -> region.trainIcon
    }
}
