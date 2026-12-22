package app.vela.core.hotel

import java.time.LocalDate

/**
 * The request Google Maps' own page sends when a hotel's check-in or check-out is changed:
 * `/maps/preview/placeupdate?pb=...` focused on the hotel by `!5m1!1s<feature id>`, the stay as two
 * year, month, day groups (`!17m10`) and the guest count at `!15m1!1i`. It needs no session token and no
 * viewport. The answer is read by [HotelRatesParser.parseUpdate].
 */
object HotelRatesRequest {
    /** `Calibration.hotelRatesPb`: {GUESTS}, the stay's {Y1} {M1} {D1} and {Y2} {M2} {D2}, and {FID}. */
    const val DEFAULT_PB =
        "!2m45!4e2!13m9!2b1!3b1!4b1!6i1!8b1!9b1!14b1!20b1!25b1!15m1!1i{GUESTS}!17m10!1m3!1i{Y1}!2i{M1}!3i{D1}" +
            "!2m3!1i{Y2}!2i{M2}!3i{D2}!4i0!6i0!18m17!3b1!4b1!5b1!6b1!9b1!13b1!14b1!17b1!20b1!21b1!22b1!30b1!32b1" +
            "!33m1!1b1!34b1!36e2!19b0!23m1!1b1!3m1!7e81!5m1!1s{FID}"

    fun pb(featureId: String, checkIn: LocalDate, checkOut: LocalDate, guests: Int = 2, template: String = DEFAULT_PB): String = template
        .replace("{GUESTS}", guests.coerceIn(1, 20).toString())
        .replace("{Y1}", checkIn.year.toString()).replace("{M1}", checkIn.monthValue.toString()).replace("{D1}", checkIn.dayOfMonth.toString())
        .replace("{Y2}", checkOut.year.toString()).replace("{M2}", checkOut.monthValue.toString()).replace("{D2}", checkOut.dayOfMonth.toString())
        .replace("{FID}", featureId.filter { it.isLetterOrDigit() || it == ':' })
}
