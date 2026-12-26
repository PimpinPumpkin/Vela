package app.vela.core.inspect

import app.vela.core.model.LatLng

/** Sources that stand after the older official feeds and before the aggregators, in the order they are asked. */
internal fun regionSources(http: InspectionHttp): List<FoodInspectionSource> =
    listOf(MhdNetSource(http)) + tylerPortalSources(http) + stateFormSources(http) + countyVendorSources(http) + bigCountySources(http) + WisconsinSource(http) + HoustonSource(http)

/**
 * [InspectionMatcher.match], but none when a neighbor at the same address explains the name better: "Cochon Butcher" at 930 Tchoupitoulas Street is not the listed "Cochon
 * Restaurant" there, because "Butcher/Calcasieu" stands beside it with the very word the first one lacks. A wrong restaurant's record is worse than none.
 */
internal fun matchAlone(name: String, address: String?, lat: Double, lng: Double, list: List<Premises>): Premises? {
    val p = InspectionMatcher.match(name, address, LatLng(lat, lng), list) ?: return null
    val missing = InspectionMatcher.nameTokens(name).filter { it.length >= 5 }.toSet() - InspectionMatcher.nameTokens(p.name).toSet()
    if (missing.isEmpty()) return p
    return p.takeIf { list.none { o -> o.key != p.key && InspectionMatcher.sameAddress(address, o.address) && InspectionMatcher.nameTokens(o.name).any { it in missing } } }
}

/**
 * "1427 SE 30th Street" is "1427 SE 30 Street": some departments write a numbered street without its ending, so both sides are compared without it. The Hawaiian glottal mark goes
 * too: the map's "150 Ka\u02BBiulani Avenue" is the department's "150 Kaiulani Ave".
 */
internal fun plainOrdinals(address: String): String = address.replace("\u02BB", "").replace(ORDINAL, "$1")

private val ORDINAL = Regex("""\b(\d+)(?:st|nd|rd|th)\b""", RegexOption.IGNORE_CASE)
