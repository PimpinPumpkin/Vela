package app.vela.parking

/**
 * Reads what a parking sign says out of its OCR text: the time limit, no-parking / permit / pay
 * flags, time-of-day windows ("08:00-18:00", 24 h) and the days named. Pure JVM. Conservative on
 * purpose: a miss leaves the field empty, and a window needs a meridiem, an "h" or minutes so
 * stray numbers (zone and phone numbers) never read as hours.
 */
object SignParser {
    /** What a sign says. [windows] are "08:00-18:00", [days] "MON" to "SUN". */
    data class SignInfo(
        val limitMin: Int? = null,
        val noParking: Boolean = false,
        val permit: Boolean = false,
        val pay: Boolean = false,
        val windows: List<String> = emptyList(),
        val days: List<String> = emptyList(),
    )

    /** The days in the order [SignInfo.days] lists them. */
    val WEEK = listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")
    private const val DAY =
        """(?:MON(?:DAYS?)?|TUES?(?:DAYS?)?|WED(?:NESDAYS?)?|THU(?:RS?(?:DAYS?)?)?|FRI(?:DAYS?)?|SAT(?:URDAYS?)?|SUN(?:DAYS?)?|LUN|VEN)"""
    private val numWords = mapOf(
        "ONE" to 1, "TWO" to 2, "THREE" to 3, "FOUR" to 4, "FIVE" to 5, "SIX" to 6,
        "EIGHT" to 8, "TEN" to 10, "TWELVE" to 12,
    )

    private val hourRe = Regex("""(?<![\d:./])(\d{1,3}|ONE|TWO|THREE|FOUR|FIVE|SIX|EIGHT|TEN|TWELVE)\s*[- ]?\s*(?:HOURS?|HRS?)\b""")
    private val halfRe = Regex("""\b(?:1/2|HALF)\s*[- ]?\s*(?:HOURS?|HRS?)\b""")
    private val minRe = Regex("""(?<![\d:.])(\d{1,3})\s*[- ]?\s*(?:MINUTES?|MINS?)\b""")
    private val noParkRe = Regex("""\bN[O0]\s*(?:PARKING|STOPPING|STANDING)\b|\bPARKING\s+PROHIBITED\b|\bSTATIONNEMENT\s+INTERDIT\b""")
    private val permitRe = Regex("""\bPERMITS?\b|\bRESIDENT(?:S|IAL)?\s+PARKING\b""")
    private val payRe = Regex("""\bPAY\b|\bP\s?[$]|\bPARK\s?CHICAGO\b|\bPARKING\s+RATES?\b""")
    private const val T = """(?<!\d)(\d{1,2})(?:[:.](\d{2}))?\s*(A\.?\s?M\.?|P\.?\s?M\.?|H(?!\w))?"""
    private val rangeRe = Regex(
        T + """\s*(?:-|–|\bTO\b|\bTHRU\b|\bAND\b|À)\s*(?:$DAY\s*-?\s*)?""" + T,
    )
    private val dayRe = Regex("""\b($DAY)\b""")
    private val dayRangeRe = Regex("""\b($DAY)\s*(?:-|–|\bTHRU\b|\bTHROUGH\b|\bTO\b|À|\bA\b)\s*($DAY)\b""")
    private val glueH = Regex("""\b(\d{1,2})H(\d{2})\b""")

    private fun norm(text: String) = text.uppercase().replace(Regex("""\s+"""), " ")

    fun limit(text: String): Int? {
        val t = norm(text)
        if (halfRe.containsMatchIn(t)) return 30
        for (m in hourRe.findAll(t)) {
            val g = m.groupValues[1]
            val v = numWords[g] ?: g.toIntOrNull() ?: continue
            if (v in 1..12) return v * 60
        }
        for (m in minRe.findAll(t)) {
            val v = m.groupValues[1].toIntOrNull() ?: continue
            if (v in 1..720) return v
        }
        return null
    }

    private fun mer(s: String): Char? = when {
        s.isEmpty() -> null
        s[0] == 'A' -> 'A'
        s[0] == 'P' -> 'P'
        else -> 'H'
    }

    private fun hm(h: Int, m: Int, mer: Char?): String? {
        var hh = h
        if (mer == 'A') hh = if (hh == 12) 0 else hh
        else if (mer == 'P') hh = if (hh == 12) 12 else hh + 12
        if (hh > 24 || m > 59) return null
        if (hh == 24) hh = 0
        return "%02d:%02d".format(hh, m)
    }

    fun windows(text: String): List<String> {
        val t = glueH.replace(norm(text)) { "${it.groupValues[1]}:${it.groupValues[2]}H" }
            .replace("12 MIDNIGHT", "12AM").replace("12MIDNIGHT", "12AM")
            .replace("MIDNIGHT", "12AM").replace("NOON", "12PM")
        val out = ArrayList<String>()
        for (m in rangeRe.findAll(t)) {
            val g = m.groupValues
            var a = mer(g[3])
            var b = mer(g[6])
            if (a == null && b == null && g[2].isEmpty() && g[5].isEmpty()) continue
            val h1 = g[1].toInt()
            val h2 = g[4].toInt()
            if (a == 'H' || b == 'H') {
                a = 'H'; b = 'H'
            } else if (a == null && b != null) {
                a = b
                if (h1 % 12 > h2 % 12 && h1 != 12) a = if (b == 'P') 'A' else 'P'
            } else if (b == null && a != null) {
                b = a
            }
            val x = hm(h1, g[2].toIntOrNull() ?: 0, a) ?: continue
            val y = hm(h2, g[5].toIntOrNull() ?: 0, b) ?: continue
            if (x == y) continue
            val w = "$x-$y"
            if (w !in out) out.add(w)
        }
        return out
    }

    private fun day(s: String): String? = when {
        s == "LUN" -> "MON"
        s == "VEN" -> "FRI"
        s.take(3) in WEEK -> s.take(3)
        else -> null
    }

    fun days(text: String): List<String> {
        val t = norm(text)
        val found = LinkedHashSet<String>()
        for (m in dayRangeRe.findAll(t)) {
            val a = day(m.groupValues[1]) ?: continue
            val b = day(m.groupValues[2]) ?: continue
            val i = WEEK.indexOf(a)
            val j = WEEK.indexOf(b)
            found.addAll(if (i <= j) WEEK.subList(i, j + 1) else WEEK.subList(i, 7) + WEEK.subList(0, j + 1))
        }
        for (m in dayRe.findAll(t)) day(m.groupValues[1])?.let { found.add(it) }
        if (Regex("""\bWEEKDAYS?\b""").containsMatchIn(t)) found.addAll(WEEK.subList(0, 5))
        if (Regex("""\bWEEKENDS?\b""").containsMatchIn(t)) found.addAll(WEEK.subList(5, 7))
        return found.sortedBy { WEEK.indexOf(it) }
    }

    fun parse(text: String): SignInfo {
        val t = norm(text)
        return SignInfo(
            limitMin = limit(t),
            noParking = noParkRe.containsMatchIn(t),
            permit = permitRe.containsMatchIn(t),
            pay = payRe.containsMatchIn(t),
            windows = windows(t),
            days = days(t),
        )
    }
}
