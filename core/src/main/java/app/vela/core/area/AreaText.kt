package app.vela.core.area

import app.vela.core.model.Place
import java.util.Locale

/**
 * Area header and card text (findings 8, 10, 12): pure, unit-tested, US
 * spelling, English only.
 */
object AreaText {
    /** Second-to-last address component spelled out ("BC" -> "British
     *  Columbia", "CA" -> "California"): the region line Google shows under a
     *  city's name. Null for a country (nothing under the name) and whenever
     *  the address carries no region of its own. */
    fun headerSubtitle(place: Place, kind: AreaKind): String? =
        regionSubtitle(place, kind) ?: nativeSubtitle(place, kind)

    /** The name in the place's own language under the title ("Ísland" under "Iceland"), when it differs and the sheet has no region line. */
    internal fun nativeSubtitle(place: Place, kind: AreaKind): String? =
        if (kind == AreaKind.OTHER || kind == AreaKind.NEIGHBORHOOD) null
        else place.nativeName?.trim()?.takeIf { it.isNotEmpty() && !it.equals(place.name, ignoreCase = true) }

    /** The lines under an area's title in Google's order: the name in the area's own script first, then the parent
     *  line ("Metro Manila, Philippines", "Kowloon, Hong Kong"). A country has the native line alone; neighborhoods carry both. */
    fun headerLines(place: Place, kind: AreaKind): List<String> {
        if (kind == AreaKind.OTHER) return emptyList()
        val native = place.nativeName?.trim()?.takeIf { it.isNotEmpty() && !it.equals(place.name, ignoreCase = true) }
        return listOfNotNull(native, parentLine(place, kind)).distinct()
    }

    /** Google's parent line under the title: the reply's own address components ([Place.parentLine]) when the reply carried them,
     *  else the line built from the address. A US state alone is written with the country ("Washington, USA"). */
    fun parentLine(place: Place, kind: AreaKind): String? {
        if (kind == AreaKind.COUNTRY || kind == AreaKind.CONTINENT || kind == AreaKind.OTHER) return null
        val own = place.parentLine?.trim()?.takeIf { it.isNotEmpty() && !it.equals(place.name, ignoreCase = true) }
        if (own != null) return if (inNorthAmerica(place) && own.length > 2 && usRegions[own.lowercase()] == own) "$own, USA" else own
        if (kind != AreaKind.NEIGHBORHOOD) return regionSubtitle(place, kind)
        val address = place.address?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return address.removePrefix(place.name).trimStart(',', ' ').takeIf { it.isNotEmpty() && !it.equals(place.name, ignoreCase = true) }
    }

    private fun inNorthAmerica(place: Place) = place.location.lat in 14.0..84.0 && place.location.lng in -170.0..-50.0

    private fun regionSubtitle(place: Place, kind: AreaKind): String? {
        if (kind == AreaKind.COUNTRY || kind == AreaKind.CONTINENT || kind == AreaKind.OTHER ||
            kind == AreaKind.NEIGHBORHOOD) return null // Google prints nothing under a neighborhood's name
        val all = place.address?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (kind == AreaKind.REGION) {
            // A region shows its country ("Bavaria" -> "Germany", "Delaware" -> "United States").
            // A US state's reply carries no address, only its `us_state` type.
            val country = all.lastOrNull()?.let { countryName(it) }
                ?: (if (place.areaType?.trim()?.lowercase() == "us_state") "United States" else null) ?: return null
            return country.takeUnless { it.equals(place.name, ignoreCase = true) }
        }
        // Google's line under a city that has no region of its own is the country: "Finland" under Helsinki, "Czechia" under
        // Prague. The reply's address is then the country alone, or the city's name and the country.
        if (all.size == 1 && !all[0].equals(place.name, ignoreCase = true)) {
            val one = all[0]
            // "CA" alone is a region code (spelled out in North America); anything longer is the country.
            val na = place.location.lat in 14.0..84.0 && place.location.lng in -170.0..-50.0
            return if (one.length <= 3 && na) (usRegions[one.lowercase()] ?: caRegions[one.lowercase()] ?: one) else countryName(one)
        }
        if (all.size == 2 && all[0].equals(place.name, ignoreCase = true) &&
            (all[1].length > 2 || countryName(all[1]) != all[1])) return countryName(all[1])
        val parts = all.takeIf { it.size >= 2 } ?: return null
        val region = when {
            parts.size >= 3 -> expandRegion(parts[parts.size - 2], parts.last())
            // "BC, Canada": the region code and its country, nothing else.
            parts[1].lowercase() in usCountryNames || parts[1].lowercase() in caCountryNames -> expandRegion(parts[0], parts[1])
            // "Metro Manila, Philippines": a district and a country, printed as they stand.
            parts.size == 2 && parts[1].length > 3 && !parts[0].equals(place.name, ignoreCase = true) ->
                parts[0] + ", " + (countryName(parts[1]) ?: parts[1])
            // "Fraser Valley, BC": a district and a region code with no country. The code is
            // spelled out only when the place itself lies in North America.
            !parts[0].equals(place.name, ignoreCase = true) -> {
                val code = parts[1]
                val na = place.location.lat in 14.0..84.0 && place.location.lng in -170.0..-50.0
                if (!na) code else (usRegions[code.lowercase()] ?: caRegions[code.lowercase()] ?: code)
            }
            else -> return null
        }
        return region.takeUnless { it.equals(place.name, ignoreCase = true) }?.takeIf { it.isNotBlank() }
    }

    /** Whether the quick-category chips stay over the map while this area is open: Google keeps them for a city and a neighborhood
     *  and not for a country, region or a business. */
    fun keepsMapChips(place: Place, kind: AreaKind = AreaClassifier.classify(place)): Boolean =
        kind == AreaKind.CITY || kind == AreaKind.NEIGHBORHOOD

    /** A trailing address part as the country name Google prints ("USA" -> "United States"). */
    internal fun countryName(part: String): String? {
        val t = part.trim().takeIf { it.isNotEmpty() } ?: return null
        return when (t.lowercase()) {
            in usCountryNames -> "United States"
            "uk", "u.k." -> "United Kingdom"
            else -> t
        }
    }

    /** The About card's region row: the address without its trailing country
     *  ("Fraser Valley, BC, Canada" -> "Fraser Valley, BC"). */
    fun regionLineFor(place: Place): String? {
        val address = place.address?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parts = splitAddress(address) ?: return address
        if (parts.size < 3) return address
        return parts.dropLast(1).joinToString(", ")
    }

    /** Review-count abbreviation for attraction cards ("3.2K", "39K"). */
    fun countShort(n: Int): String {
        if (n < 1000) return n.toString()
        val v = n / 1000.0
        val one = (kotlin.math.round(v * 10) / 10.0)
        return if (one >= 100.0) "${one.toInt()}K"
        else {
            val s = one.toString()
            (if (s.endsWith(".0")) s.dropLast(2) else s) + "K"
        }
    }

    /** Hotel check-in/out ("2026-12-06", "2026-12-07") as the card's date
     *  words ("Dec 6", "7"): same month names the month once, else both. A
     *  pair Google cannot parse passes through unchanged. */
    fun priceRangeWords(checkIn: String?, checkOut: String?): Pair<String, String>? {
        val a = parseIsoDate(checkIn) ?: return null
        val b = parseIsoDate(checkOut) ?: return null
        val monthFmt = java.time.format.DateTimeFormatter.ofPattern("MMM", Locale.US)
        return if (a.month == b.month && a.year == b.year) {
            "${a.format(monthFmt)} ${a.dayOfMonth}" to "${b.dayOfMonth}"
        } else {
            "${a.format(monthFmt)} ${a.dayOfMonth}" to "${b.format(monthFmt)} ${b.dayOfMonth}"
        }
    }

    internal fun splitAddress(address: String?): List<String>? =
        address?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.size >= 2 }

    private fun parseIsoDate(raw: String?): java.time.LocalDate? {
        val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { java.time.LocalDate.parse(t, java.time.format.DateTimeFormatter.ISO_LOCAL_DATE) }.getOrNull()
    }

    /** US states + Canadian provinces spelled out, gated on the address's own
     *  country: a non-US/CA region code passes through untouched, so "Perth,
     *  WA, Australia" never becomes "Washington". */
    internal fun expandRegion(code: String, country: String): String {
        val key = code.trim().lowercase()
        val hit = when (country.trim().lowercase()) {
            in usCountryNames -> usRegions[key]
            in caCountryNames -> caRegions[key]
            else -> null
        }
        return hit ?: code.trim()
    }

    private val usCountryNames: Set<String> = setOf(
        "united states", "united states of america", "usa", "us", "u.s.", "u.s.a.",
    )
    private val caCountryNames: Set<String> = setOf("canada")

    private val usRegions: Map<String, String> = buildMap {
        put("alabama", "Alabama"); put("al", "Alabama")
        put("alaska", "Alaska"); put("ak", "Alaska")
        put("arizona", "Arizona"); put("az", "Arizona")
        put("arkansas", "Arkansas"); put("ar", "Arkansas")
        put("california", "California"); put("ca", "California")
        put("colorado", "Colorado"); put("co", "Colorado")
        put("connecticut", "Connecticut"); put("ct", "Connecticut")
        put("delaware", "Delaware"); put("de", "Delaware")
        put("florida", "Florida"); put("fl", "Florida")
        put("georgia", "Georgia"); put("ga", "Georgia")
        put("hawaii", "Hawaii"); put("hi", "Hawaii")
        put("idaho", "Idaho"); put("id", "Idaho")
        put("illinois", "Illinois"); put("il", "Illinois")
        put("indiana", "Indiana"); put("in", "Indiana")
        put("iowa", "Iowa"); put("ia", "Iowa")
        put("kansas", "Kansas"); put("ks", "Kansas")
        put("kentucky", "Kentucky"); put("ky", "Kentucky")
        put("louisiana", "Louisiana"); put("la", "Louisiana")
        put("maine", "Maine"); put("me", "Maine")
        put("maryland", "Maryland"); put("md", "Maryland")
        put("massachusetts", "Massachusetts"); put("ma", "Massachusetts")
        put("michigan", "Michigan"); put("mi", "Michigan")
        put("minnesota", "Minnesota"); put("mn", "Minnesota")
        put("mississippi", "Mississippi"); put("ms", "Mississippi")
        put("missouri", "Missouri"); put("mo", "Missouri")
        put("montana", "Montana"); put("mt", "Montana")
        put("nebraska", "Nebraska"); put("ne", "Nebraska")
        put("nevada", "Nevada"); put("nv", "Nevada")
        put("new hampshire", "New Hampshire"); put("nh", "New Hampshire")
        put("new jersey", "New Jersey"); put("nj", "New Jersey")
        put("new mexico", "New Mexico"); put("nm", "New Mexico")
        put("new york", "New York"); put("ny", "New York")
        put("north carolina", "North Carolina"); put("nc", "North Carolina")
        put("north dakota", "North Dakota"); put("nd", "North Dakota")
        put("ohio", "Ohio"); put("oh", "Ohio")
        put("oklahoma", "Oklahoma"); put("ok", "Oklahoma")
        put("oregon", "Oregon"); put("or", "Oregon")
        put("pennsylvania", "Pennsylvania"); put("pa", "Pennsylvania")
        put("rhode island", "Rhode Island"); put("ri", "Rhode Island")
        put("south carolina", "South Carolina"); put("sc", "South Carolina")
        put("south dakota", "South Dakota"); put("sd", "South Dakota")
        put("tennessee", "Tennessee"); put("tn", "Tennessee")
        put("texas", "Texas"); put("tx", "Texas")
        put("utah", "Utah"); put("ut", "Utah")
        put("vermont", "Vermont"); put("vt", "Vermont")
        put("virginia", "Virginia"); put("va", "Virginia")
        put("washington", "Washington"); put("wa", "Washington")
        put("west virginia", "West Virginia"); put("wv", "West Virginia")
        put("wisconsin", "Wisconsin"); put("wi", "Wisconsin")
        put("wyoming", "Wyoming"); put("wy", "Wyoming")
        put("district of columbia", "District of Columbia"); put("dc", "District of Columbia")
    }

    private val caRegions: Map<String, String> = buildMap {
        put("alberta", "Alberta"); put("ab", "Alberta")
        put("british columbia", "British Columbia"); put("bc", "British Columbia")
        put("manitoba", "Manitoba"); put("mb", "Manitoba")
        put("new brunswick", "New Brunswick"); put("nb", "New Brunswick")
        put("newfoundland and labrador", "Newfoundland and Labrador"); put("nl", "Newfoundland and Labrador")
        put("nova scotia", "Nova Scotia"); put("ns", "Nova Scotia")
        put("ontario", "Ontario"); put("on", "Ontario")
        put("prince edward island", "Prince Edward Island"); put("pe", "Prince Edward Island")
        put("quebec", "Quebec"); put("qc", "Quebec")
        put("saskatchewan", "Saskatchewan"); put("sk", "Saskatchewan")
        put("northwest territories", "Northwest Territories"); put("nt", "Northwest Territories")
        put("nunavut", "Nunavut"); put("nu", "Nunavut")
        put("yukon", "Yukon"); put("yt", "Yukon")
    }
}
