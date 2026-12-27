package app.vela.core.util

import app.vela.core.safety.SafetyCountryOutlines

/**
 * The clock of a point in a country that keeps ONE time zone, from the app's own country outlines
 * ([SafetyCountryOutlines.isoAt]): what answers for a
 * place no reply has described (a saved place, a downloaded one). A country with several zones (United States, Canada, Mexico, Brazil, Russia, Australia, Indonesia,
 * Kazakhstan, Mongolia, Chile, Ecuador, Papua New Guinea, China, Ukraine), or whose outline also holds a far island group on
 * another clock (Spain's Canaries, Portugal's Azores), is not in [TABLE], so those points answer null and keep the phone's clock.
 */
object SingleZoneCountry {
    /** ISO 3166 code to the IANA zone of every country (or territory the outlines tell apart) with one clock. */
    val TABLE: Map<String, String> = mapOf(
        // Europe
        "AD" to "Europe/Andorra", "AL" to "Europe/Tirane", "AT" to "Europe/Vienna", "BA" to "Europe/Sarajevo", "BE" to "Europe/Brussels",
        "BG" to "Europe/Sofia", "BY" to "Europe/Minsk", "CH" to "Europe/Zurich", "CZ" to "Europe/Prague", "DE" to "Europe/Berlin",
        "DK" to "Europe/Copenhagen", "EE" to "Europe/Tallinn", "FI" to "Europe/Helsinki", "FR" to "Europe/Paris", "GB" to "Europe/London",
        "GG" to "Europe/Guernsey", "GI" to "Europe/Gibraltar", "GR" to "Europe/Athens", "HR" to "Europe/Zagreb", "HU" to "Europe/Budapest",
        "IE" to "Europe/Dublin", "IM" to "Europe/Isle_of_Man", "IS" to "Atlantic/Reykjavik", "IT" to "Europe/Rome", "JE" to "Europe/Jersey",
        "LI" to "Europe/Vaduz", "LT" to "Europe/Vilnius", "LU" to "Europe/Luxembourg", "LV" to "Europe/Riga", "MC" to "Europe/Monaco",
        "MD" to "Europe/Chisinau", "ME" to "Europe/Podgorica", "MK" to "Europe/Skopje", "MT" to "Europe/Malta", "NL" to "Europe/Amsterdam",
        "NO" to "Europe/Oslo", "PL" to "Europe/Warsaw", "RO" to "Europe/Bucharest", "RS" to "Europe/Belgrade", "SE" to "Europe/Stockholm",
        "SI" to "Europe/Ljubljana", "SK" to "Europe/Bratislava", "SM" to "Europe/San_Marino", "VA" to "Europe/Vatican", "XK" to "Europe/Belgrade",
        // Asia and the Middle East
        "AE" to "Asia/Dubai", "AF" to "Asia/Kabul", "AM" to "Asia/Yerevan", "AZ" to "Asia/Baku", "BD" to "Asia/Dhaka", "BH" to "Asia/Bahrain",
        "BN" to "Asia/Brunei", "BT" to "Asia/Thimphu", "CY" to "Asia/Nicosia", "GE" to "Asia/Tbilisi", "HK" to "Asia/Hong_Kong",
        "IL" to "Asia/Jerusalem", "IN" to "Asia/Kolkata", "IQ" to "Asia/Baghdad", "IR" to "Asia/Tehran", "JO" to "Asia/Amman",
        "JP" to "Asia/Tokyo", "KG" to "Asia/Bishkek", "KH" to "Asia/Phnom_Penh", "KP" to "Asia/Pyongyang", "KR" to "Asia/Seoul",
        "KW" to "Asia/Kuwait", "LA" to "Asia/Vientiane", "LB" to "Asia/Beirut", "LK" to "Asia/Colombo", "MM" to "Asia/Yangon",
        "MO" to "Asia/Macau", "MY" to "Asia/Kuala_Lumpur", "NP" to "Asia/Kathmandu", "OM" to "Asia/Muscat", "PH" to "Asia/Manila",
        "PK" to "Asia/Karachi", "QA" to "Asia/Qatar", "SA" to "Asia/Riyadh", "SG" to "Asia/Singapore", "SY" to "Asia/Damascus",
        "TH" to "Asia/Bangkok", "TJ" to "Asia/Dushanbe", "TM" to "Asia/Ashgabat", "TR" to "Europe/Istanbul", "TW" to "Asia/Taipei",
        "UZ" to "Asia/Tashkent", "VN" to "Asia/Ho_Chi_Minh", "YE" to "Asia/Aden",
        // Oceania
        "FJ" to "Pacific/Fiji", "GU" to "Pacific/Guam", "NC" to "Pacific/Noumea", "NZ" to "Pacific/Auckland", "PW" to "Pacific/Palau",
        "SB" to "Pacific/Guadalcanal", "TO" to "Pacific/Tongatapu", "VU" to "Pacific/Efate", "WS" to "Pacific/Apia",
        // Africa
        "AO" to "Africa/Luanda", "BW" to "Africa/Gaborone", "CI" to "Africa/Abidjan", "CM" to "Africa/Douala", "DZ" to "Africa/Algiers",
        "EG" to "Africa/Cairo", "ET" to "Africa/Addis_Ababa", "GH" to "Africa/Accra", "KE" to "Africa/Nairobi", "LY" to "Africa/Tripoli",
        "MA" to "Africa/Casablanca", "MG" to "Indian/Antananarivo", "MU" to "Indian/Mauritius", "MW" to "Africa/Blantyre",
        "MZ" to "Africa/Maputo", "NA" to "Africa/Windhoek", "NG" to "Africa/Lagos", "RW" to "Africa/Kigali", "SD" to "Africa/Khartoum",
        "SN" to "Africa/Dakar", "SO" to "Africa/Mogadishu", "SS" to "Africa/Juba", "TN" to "Africa/Tunis", "TZ" to "Africa/Dar_es_Salaam",
        "UG" to "Africa/Kampala", "ZA" to "Africa/Johannesburg", "ZM" to "Africa/Lusaka", "ZW" to "Africa/Harare",
        // Americas
        "AR" to "America/Argentina/Buenos_Aires", "BB" to "America/Barbados", "BO" to "America/La_Paz", "BS" to "America/Nassau",
        "BZ" to "America/Belize", "CO" to "America/Bogota", "CR" to "America/Costa_Rica", "CU" to "America/Havana",
        "DO" to "America/Santo_Domingo", "GT" to "America/Guatemala", "GY" to "America/Guyana", "HN" to "America/Tegucigalpa",
        "HT" to "America/Port-au-Prince", "JM" to "America/Jamaica", "NI" to "America/Managua", "PA" to "America/Panama",
        "PE" to "America/Lima", "PR" to "America/Puerto_Rico", "PY" to "America/Asuncion", "SR" to "America/Paramaribo",
        "SV" to "America/El_Salvador", "TT" to "America/Port_of_Spain", "UY" to "America/Montevideo", "VE" to "America/Caracas",
    )

    private class Memo(val key: Long, val zone: PlaceZone?)

    @Volatile private var last: Memo? = null

    /** The zone of the one-clock country that holds the point, or null (several zones, open sea, no outline). */
    fun zoneFor(lat: Double, lng: Double): PlaceZone? {
        // Rows of a list ask for the same point many times a second; the outline walk is not free.
        val key = (Math.round(lat * 1000.0) shl 32) xor (Math.round(lng * 1000.0) and 0xFFFFFFFFL)
        last?.let { if (it.key == key) return it.zone }
        val zone = SafetyCountryOutlines.isoAt(lat, lng)?.let { TABLE[it] }?.let { PlaceZone(it, null) }
        last = Memo(key, zone)
        return zone
    }
}
