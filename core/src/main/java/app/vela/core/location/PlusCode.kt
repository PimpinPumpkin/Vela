package app.vela.core.location

// Open Location Code (Plus Codes) converter, per https://github.com/google/open-location-code/blob/main/Documentation/Specification/specification.md
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round

data class PlusCodeArea(val south: Double, val west: Double, val north: Double, val east: Double, val length: Int) {
    val centerLat: Double get() = min((south + north) / 2.0, 90.0)
    val centerLon: Double get() = min((west + east) / 2.0, 180.0)
}

object PlusCode {
    private const val ALPHABET = "23456789CFGHJMPQRVWX"
    private const val BASE = 20
    private const val SEP = '+'
    private const val SEP_POS = 8
    private const val PAD = '0'
    private const val MIN_DIGITS = 2
    private const val MAX_DIGITS = 15
    private const val PAIR_LEN = 10
    private const val PAIR_FIRST_PV = 160000
    private const val PAIR_PREC = 8000
    private val PAIR_RES = doubleArrayOf(20.0, 1.0, 0.05, 0.0025, 0.000125)
    private const val GRID_COLS = 4
    private const val GRID_ROWS = 5
    private const val GRID_CODE_LEN = MAX_DIGITS - PAIR_LEN
    private const val GRID_LAT_FIRST = 625
    private const val GRID_LNG_FIRST = 256
    private const val FINAL_LAT_PREC = 25000000L
    private const val FINAL_LNG_PREC = 8192000L
    private const val MIN_TRIM_LEN = 6

    fun isValid(code: String): Boolean {
        if (code.length == 1) return false
        val sep = code.indexOf(SEP)
        if (code.count { it == SEP } > 1) return false
        if (sep == -1 || sep > SEP_POS || sep % 2 == 1) return false
        val pad = code.indexOf(PAD)
        if (pad != -1) {
            if (sep < SEP_POS) return false
            if (pad == 0) return false
            if (pad % 2 == 1) return false
            if (!code.endsWith(SEP)) return false
            for (i in pad until sep) {
                if (code[i] != PAD) return false
            }
        }
        if (code.length - sep - 1 == 1) return false
        for (ch in code) {
            val u = ch.uppercaseChar()
            if (u != SEP && u != PAD && ALPHABET.indexOf(u) == -1) return false
        }
        return true
    }

    fun isShort(code: String): Boolean {
        if (!isValid(code)) return false
        val sep = code.indexOf(SEP)
        return sep in 0 until SEP_POS
    }

    fun isFull(code: String): Boolean {
        if (!isValid(code)) return false
        if (isShort(code)) return false
        val firstLat = ALPHABET.indexOf(code[0].uppercaseChar()) * BASE
        if (firstLat >= 90 * 2) return false
        if (code.length > 1) {
            val firstLng = ALPHABET.indexOf(code[1].uppercaseChar()) * BASE
            if (firstLng >= 180 * 2) return false
        }
        return true
    }

    private fun clipLat(lat: Double): Double = if (!java.lang.Double.isFinite(lat)) 0.0 else lat.coerceIn(-90.0, 90.0)

    private fun normLon(lon: Double): Double {
        if (!java.lang.Double.isFinite(lon)) return 0.0
        if (lon >= -180.0 && lon < 180.0) return lon
        var l = (lon + 180.0) % 360.0
        if (l < 0) l += 360.0
        // A longitude a hair under -180 rounds `l` up to 360, which would come back as +180 (outside [-180, 180)).
        val r = l - 180.0
        return if (r >= 180.0) -180.0 else r
    }

    private fun toIntegers(lat: Double, lon: Double): Pair<Long, Long> {
        var latVal = floor(lat * FINAL_LAT_PREC.toDouble()).toLong() + 90L * FINAL_LAT_PREC
        val maxLat = 2L * 90L * FINAL_LAT_PREC
        if (latVal < 0) latVal = 0
        else if (latVal >= maxLat) latVal = maxLat - 1
        var lngVal = floor(lon * FINAL_LNG_PREC.toDouble()).toLong() + 180L * FINAL_LNG_PREC
        val maxLng = 2L * 180L * FINAL_LNG_PREC
        if (lngVal < 0) {
            lngVal = ((lngVal % maxLng) + maxLng) % maxLng
        } else if (lngVal >= maxLng) {
            lngVal %= maxLng
        }
        return latVal to lngVal
    }

    private fun encodeInts(latValIn: Long, lngValIn: Long, lengthIn: Int): String {
        if (lengthIn < MIN_DIGITS || (lengthIn < PAIR_LEN && lengthIn % 2 == 1)) {
            throw IllegalArgumentException("Invalid Plus Code length: $lengthIn")
        }
        val length = min(lengthIn, MAX_DIGITS)
        var latVal = latValIn
        var lngVal = lngValIn
        var code = ""
        if (length > PAIR_LEN) {
            for (i in 0 until MAX_DIGITS - PAIR_LEN) {
                val latDigit = (latVal % GRID_ROWS).toInt()
                val lngDigit = (lngVal % GRID_COLS).toInt()
                code = ALPHABET[latDigit * GRID_COLS + lngDigit] + code
                latVal /= GRID_ROWS
                lngVal /= GRID_COLS
            }
        } else {
            latVal /= GRID_ROWS.toDouble().pow(GRID_CODE_LEN).toLong()
            lngVal /= GRID_COLS.toDouble().pow(GRID_CODE_LEN).toLong()
        }
        repeat(PAIR_LEN / 2) {
            code = ALPHABET[(lngVal % BASE).toInt()] + code
            code = ALPHABET[(latVal % BASE).toInt()] + code
            latVal /= BASE
            lngVal /= BASE
        }
        code = code.substring(0, SEP_POS) + SEP + code.substring(SEP_POS)
        return if (length >= SEP_POS) {
            code.substring(0, length + 1)
        } else {
            code.substring(0, length) + PAD.toString().repeat(SEP_POS - length) + SEP
        }
    }

    fun encode(lat: Double, lon: Double, length: Int = 10): String {
        if (!java.lang.Double.isFinite(lat) || !java.lang.Double.isFinite(lon)) return ""
        val cLat = clipLat(lat)
        val cLon = normLon(lon)
        val (latVal, lngVal) = toIntegers(cLat, cLon)
        return encodeInts(latVal, lngVal, length)
    }

    fun decode(code: String): PlusCodeArea? {
        if (!isFull(code)) return null
        var c = code.replace("+", "").replace("0", "").uppercase()
        if (c.length > MAX_DIGITS) c = c.substring(0, MAX_DIGITS)
        var normalLat = -90 * PAIR_PREC
        var normalLng = -180 * PAIR_PREC
        var gridLat = 0
        var gridLng = 0
        val digits = min(c.length, PAIR_LEN)
        var pv = PAIR_FIRST_PV
        var i = 0
        while (i < digits) {
            normalLat += ALPHABET.indexOf(c[i]) * pv
            normalLng += ALPHABET.indexOf(c[i + 1]) * pv
            if (i < digits - 2) pv /= BASE
            i += 2
        }
        var latPrec = pv.toDouble() / PAIR_PREC
        var lngPrec = pv.toDouble() / PAIR_PREC
        if (c.length > PAIR_LEN) {
            var rowPv = GRID_LAT_FIRST
            var colPv = GRID_LNG_FIRST
            val total = min(c.length, MAX_DIGITS)
            for (j in PAIR_LEN until total) {
                val d = ALPHABET.indexOf(c[j])
                val row = d / GRID_COLS
                val col = d % GRID_COLS
                gridLat += row * rowPv
                gridLng += col * colPv
                if (j < total - 1) {
                    rowPv /= GRID_ROWS
                    colPv /= GRID_COLS
                }
            }
            latPrec = rowPv.toDouble() / FINAL_LAT_PREC.toDouble()
            lngPrec = colPv.toDouble() / FINAL_LNG_PREC.toDouble()
        }
        var south = normalLat.toDouble() / PAIR_PREC + gridLat.toDouble() / FINAL_LAT_PREC.toDouble()
        var west = normalLng.toDouble() / PAIR_PREC + gridLng.toDouble() / FINAL_LNG_PREC.toDouble()
        south = round(south * 1e14) / 1e14
        west = round(west * 1e14) / 1e14
        val north = round((south + latPrec) * 1e14) / 1e14
        val east = round((west + lngPrec) * 1e14) / 1e14
        return PlusCodeArea(south, west, north, east, min(c.length, MAX_DIGITS))
    }

    fun shorten(code: String, refLat: Double, refLon: Double): String {
        if (!isFull(code)) throw IllegalArgumentException("Not a full code: $code")
        if (code.indexOf(PAD) != -1) throw IllegalArgumentException("Cannot shorten padded codes: $code")
        val upper = code.uppercase()
        val area = decode(upper) ?: throw IllegalArgumentException("Not a full code: $code")
        if (area.length < MIN_TRIM_LEN) throw IllegalArgumentException("Code length must be at least $MIN_TRIM_LEN")
        val lat = clipLat(refLat)
        val lon = normLon(refLon)
        // The longitude difference wraps at the antimeridian: 179.9999 and -179.9999 are 0.0002 degrees apart.
        var dLon = kotlin.math.abs(area.centerLon - lon)
        if (dLon > 180.0) dLon = 360.0 - dLon
        val range = maxOf(kotlin.math.abs(area.centerLat - lat), dLon)
        for (idx in PAIR_RES.size - 2 downTo 1) {
            if (range < PAIR_RES[idx] * 0.3) {
                // An 8-digit code trimmed by 8 characters would leave a bare "+", which is not a code.
                val short = upper.substring((idx + 1) * 2)
                if (isValid(short)) return short
            }
        }
        return upper
    }

    fun recoverNearest(shortCode: String, refLat: Double, refLon: Double): String {
        if (isFull(shortCode)) return shortCode.uppercase()
        if (!isShort(shortCode)) throw IllegalArgumentException("Not a valid short code: $shortCode")
        val lat = clipLat(refLat)
        val lon = normLon(refLon)
        val code = shortCode.uppercase()
        val padLen = SEP_POS - code.indexOf(SEP)
        val resolution = 20.0.pow(2.0 - padLen / 2.0)
        val half = resolution / 2.0
        val prefix = encode(lat, lon).substring(0, padLen)
        val area = decode(prefix + code) ?: throw IllegalArgumentException("Cannot decode: $shortCode")
        var cLat = area.centerLat
        var cLon = area.centerLon
        if (lat + half < cLat && cLat - resolution >= -90.0) {
            cLat -= resolution
        } else if (lat - half > cLat && cLat + resolution <= 90.0) {
            cLat += resolution
        }
        if (lon + half < cLon) {
            cLon -= resolution
        } else if (lon - half > cLon) {
            cLon += resolution
        }
        return encode(cLat, cLon, area.length)
    }

    /** Local display form: a full code of length >= 10 minus its first 4 characters. */
    fun localPart(code: String): String {
        val u = code.uppercase()
        if (!isFull(u)) return u
        val digits = u.replace("+", "").replace("0", "").length
        if (digits < 10) return u
        return u.substring(4)
    }

    data class Found(val code: String, val rest: String)

    /** First Plus Code token in free text, upper-cased, plus the rest trimmed of commas and spaces. */
    fun find(text: String): Found? {
        if (text.isEmpty()) return null
        val alphabet = "23456789CFGHJMPQRVWX0"
        var idx = 0
        while (idx < text.length) {
            val plus = text.indexOf('+', idx)
            if (plus == -1) return null
            var start = plus
            while (start > 0 && alphabet.indexOf(text[start - 1].uppercaseChar()) != -1) start--
            var end = plus + 1
            while (end < text.length && alphabet.indexOf(text[end].uppercaseChar()) != -1) end++
            val candidate = text.substring(start, end)
            val beforeOk = start == 0 || !text[start - 1].isLetterOrDigit() && text[start - 1] != '_'
            val afterOk = end >= text.length || !text[end].isLetterOrDigit() && text[end] != '_'
            if (beforeOk && afterOk && candidate.isNotEmpty() && isValid(candidate) && (isFull(candidate) || isShort(candidate))) {
                val sepIdx = candidate.indexOf(SEP)
                val longEnough = isFull(candidate) || (sepIdx >= 4 && candidate.length - sepIdx - 1 >= 2)
                if (longEnough) {
                    val rest = (text.substring(0, start) + " " + text.substring(end))
                        .replace(Regex("\\s+"), " ")
                        .replace(Regex(",(\\s*,)+"), ",")
                        .trim(' ', ',', '+', '\t', '\n', '\r')
                    return Found(candidate.uppercase(), rest)
                }
            }
            idx = if (end > plus) end else plus + 1
            if (candidate.isEmpty()) idx = plus + 1
        }
        return null
    }
}
