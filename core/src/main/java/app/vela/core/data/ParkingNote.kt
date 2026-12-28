package app.vela.core.data

/** Where in a car park a note says the car is: "Level B2, Zone C, Stall 214". A pattern that does
 *  not match leaves its part empty, since a guess would send somebody to the wrong floor. */
data class ParkingNote(val level: String? = null, val zone: String? = null, val stall: String? = null) {
    companion object {
        private val LEVEL = Regex("""(?i)\b(?:level|floor|lvl|fl|storey)\s*[-#]?([A-Z]?\d{1,2}[A-Z]?)\b""")
        private val ZONE = Regex("""(?i)\b(?:zone|area|section|row)\s*[-#]?([A-Z]{1,3}\d?)\b""")
        private val STALL = Regex("""(?i)(?:\b(?:stall|space|spot|bay|no)\b\.?|#)\s*[-#]?(\d{1,4}[A-Z]?)\b""")

        fun parse(note: String): ParkingNote {
            fun part(re: Regex) = re.find(note)?.groupValues?.get(1)
            return ParkingNote(part(LEVEL), part(ZONE), part(STALL))
        }
    }
}
