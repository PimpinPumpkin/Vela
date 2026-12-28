package app.vela.core.location

object PlusCodeLabel {
    /** Town for the short form, from a one-line address such as "1 Main St, Davis, CA 95616, USA". Null when unsure. */
    fun townFromAddress(address: String?): String? {
        if (address.isNullOrBlank()) return null
        val original = address.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (original.size <= 2) return null
        val cleaned = original.map { part ->
            part.split(Regex("\\s+")).filter { w -> w.none { it.isDigit() } }.joinToString(" ").trim()
        }
        val n = original.size
        val hasDigitPart = original.any { p -> p.any { it.isDigit() } }
        val candidate: String = when {
            n >= 4 -> cleaned[n - 3]
            n == 3 -> if (hasDigitPart) cleaned[1] else return null
            else -> return null
        }
        if (candidate.length <= 2 || candidate.none { it.isLetter() }) return null
        return candidate
    }

    /** "9G8F+6X Davis" when town != null, else the full 10-character code. */
    fun label(lat: Double, lon: Double, address: String?): String {
        val full = fullCode(lat, lon)
        if (full.isEmpty()) return ""
        val town = townFromAddress(address)
        return if (town != null) "${PlusCode.localPart(full)} $town" else full
    }

    fun fullCode(lat: Double, lon: Double): String = PlusCode.encode(lat, lon)
}
