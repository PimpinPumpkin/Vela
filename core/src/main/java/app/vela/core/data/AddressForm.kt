package app.vela.core.data

/**
 * An OpenStreetMap address written the way its country writes it, as Google shows it: "2309 Glacier Place, Davis, CA 95616",
 * "Unter den Linden 77, 10117 Berlin", "10 Downing Street, London SW1A 2AA". For the points Google has no line for.
 */
object AddressForm {
    /** The house number stands behind the street name. */
    private val NUMBER_LAST = ("at be bg br ch cl cz de dk ec ee es fi gr hr hu is it lt lv mk nl no pe pl pt ro rs ru se si sk tr ua uy ar bo co mx me ba al by cy").split(' ').toSet()
    /** "10117 Berlin". */
    private val ZIP_FIRST = ("at be bg ch cz de dk ee es fi fr gr hr hu is it lt lu mc mk mx nl no pl pt ro rs se si sk tr me ba al cy il ma tn").split(' ').toSet()
    /** The state by its code: "Davis, CA 95616", "Sydney NSW 2000". */
    private val STATE_CODE = setOf("us", "ca", "au")
    /** "London SW1A 2AA": no state or county line. */
    private val CITY_ZIP = setOf("gb", "ie", "nz", "sg", "za")

    fun street(country: String?, number: String?, road: String?): String? {
        val r = road?.ifBlank { null } ?: return number?.ifBlank { null }
        val n = number?.ifBlank { null } ?: return r
        return if (country in NUMBER_LAST) "$r $n" else "$n $r"
    }

    /** City, state and postal code. [stateIso] is the ISO 3166-2 code ("US-CA"). */
    fun locality(country: String?, city: String?, state: String?, stateIso: String?, zip: String?): String? {
        fun line(vararg p: String?) = p.filterNot { it.isNullOrBlank() }.joinToString(" ").ifBlank { null }
        val code = stateIso?.substringAfter('-')?.takeIf { country in STATE_CODE && it.length in 2..3 && it.all { c -> c in 'A'..'Z' } }
        return when {
            country == "au" -> line(city, code ?: state, zip)
            country in ZIP_FIRST -> line(zip, city ?: state)
            country in CITY_ZIP -> line(city ?: state, zip)
            else -> listOfNotNull(city?.ifBlank { null }, line((code ?: state).takeIf { it != city }, zip)).joinToString(", ").ifBlank { null }
        }
    }
}
