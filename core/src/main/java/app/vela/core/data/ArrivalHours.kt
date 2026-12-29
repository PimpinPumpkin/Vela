package app.vela.core.data

import app.vela.core.model.Place
import app.vela.core.util.OpeningHours
import java.time.LocalDateTime

/**
 * Whether a drive reaches [Place] while it is closed, or less than an hour before it closes (SPEC
 * 4.4). Everything is read on the place's own clock: the caller passes its wall clock as `now`.
 *
 * The weekly hours answer (holiday hours are in them, and ranges that run past midnight). Where they
 * do not parse (another language), Google's status text does. Google's status also wins when it says
 * closed during hours the week calls open, which is a closure the week does not show. A place with
 * neither answers null: nothing is said about unknown hours.
 */
object ArrivalHours {
    enum class Kind { PERMANENTLY_CLOSED, TEMPORARILY_CLOSED, CLOSED_TODAY, CLOSED_NOW, CLOSES_BEFORE_ARRIVAL, CLOSES_SOON }

    /** [arriveMinute] and [closeMinute] are minutes of day; [closeMinute] is set for the two "closes" kinds. */
    data class Finding(val kind: Kind, val arriveMinute: Int, val closeMinute: Int? = null)

    private const val DAY = 1440
    private const val SOON_MIN = 60

    fun check(p: Place, now: LocalDateTime, etaSec: Double): Finding? {
        val nowMin = now.hour * 60 + now.minute
        // Minutes from the start of today; past 1440 is tomorrow.
        val arrive = nowMin + (etaSec / 60.0).toInt()
        fun found(kind: Kind, close: Int? = null) = Finding(kind, arrive % DAY, close?.rem(DAY))
        if (p.permanentlyClosed) return found(Kind.PERMANENTLY_CLOSED)
        if (p.temporarilyClosed) return found(Kind.TEMPORARILY_CLOSED)

        val week = OpeningHours.week(p.hours)
        val arriveDay = arrive / DAY
        val today = now.dayOfWeek
        // A day missing from the week is a day nothing is known about.
        val known = week != null && (0..arriveDay).all { today.plus(it.toLong()) in week }
        if (known) {
            val spans = spans(week!!, now, arriveDay + 1)
            val openNow = spans.firstOrNull { nowMin >= it.first && nowMin < it.second }
            if (p.openNow == false && openNow != null) {
                // A status read before the doors opened names the opening now behind us: the week is right.
                val said = ClosingTime.openingMinuteOfDay(p.statusText, p.openNow)
                if (said == null || ClosingTime.namesAnotherDay(p.statusText) || said != Math.floorMod(openNow.first, DAY)) {
                    return found(Kind.CLOSED_NOW)
                }
            }
            if (p.openNow != true || openNow != null) {
                spans.firstOrNull { arrive >= it.first && arrive < it.second }?.let { at ->
                    return if (at.second - arrive < SOON_MIN) found(Kind.CLOSES_SOON, at.second) else null
                }
                spans.lastOrNull { it.second > nowMin && it.second <= arrive }
                    ?.let { return found(Kind.CLOSES_BEFORE_ARRIVAL, it.second) }
                val closedAllDay = arriveDay == 0 && week.getValue(today).isEmpty()
                return found(if (closedAllDay) Kind.CLOSED_TODAY else Kind.CLOSED_NOW)
            }
        }
        return fromStatus(p, nowMin, arrive, ::found)
    }

    private fun fromStatus(p: Place, nowMin: Int, arrive: Int, found: (Kind, Int?) -> Finding): Finding? {
        when (p.openNow) {
            true -> {
                val closing = ClosingTime.closingMinuteOfDay(p.statusText, true) ?: return null
                // A closing that reads earlier than now is past midnight.
                val close = if (closing < nowMin) closing + DAY else closing
                return when {
                    close < arrive -> found(Kind.CLOSES_BEFORE_ARRIVAL, close)
                    close - arrive < SOON_MIN -> found(Kind.CLOSES_SOON, close)
                    else -> null
                }
            }
            false -> {
                val said = ClosingTime.openingMinuteOfDay(p.statusText, false)
                if (said != null && !ClosingTime.namesAnotherDay(p.statusText)) {
                    val opens = if (said < nowMin) said + DAY else said
                    if (opens <= arrive) return null
                }
                return found(Kind.CLOSED_NOW, null)
            }
            null -> return null
        }
    }

    /** The open stretches from yesterday to [lastDay] days ahead, in minutes from the start of today,
     *  touching ones joined so that round-the-clock days never read as closing at midnight. */
    private fun spans(week: Map<java.time.DayOfWeek, List<Pair<Int, Int>>>, now: LocalDateTime, lastDay: Int): List<Pair<Int, Int>> {
        val all = (-1..lastDay).flatMap { d ->
            week[now.dayOfWeek.plus(d.toLong())].orEmpty().map { d * DAY + it.first to d * DAY + it.second }
        }.sortedBy { it.first }
        val joined = ArrayList<Pair<Int, Int>>(all.size)
        for (s in all) {
            val last = joined.lastOrNull()
            if (last != null && s.first <= last.second) joined[joined.size - 1] = last.first to maxOf(last.second, s.second)
            else joined.add(s)
        }
        return joined
    }
}
