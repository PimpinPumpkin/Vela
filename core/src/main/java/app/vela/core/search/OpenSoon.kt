package app.vela.core.search

import app.vela.core.data.ClosingTime
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.OpeningHours
import app.vela.core.util.PlaceZones
import java.time.LocalDateTime

/**
 * What the results list's Open now filter keeps (SPEC 5.6): a place open now, and with Settings >
 * Search "Include places opening soon" on (#1027) one that opens within the next few minutes.
 *
 * Open or closed is Google's status text ([Place.openNow], read through the word tables), else
 * the weekly hours when the reply has no status. The opening time comes from the weekly hours
 * ([OpeningHours.minutesUntilOpen]), which read English lines and the lines Vela's own places
 * carry. Google's hours in another language do not parse there, so for those the status text's
 * own opening time is taken ([ClosingTime.openingMinuteOfDay]) when today's hours line, the first
 * of the seven Google sends, holds the same time: "Ouvre lun. à 07:00" on a Sunday is not today.
 * A status with a word after its time names another day ("Opens 7 AM Tue") and does not pass. A
 * place with neither a status nor hours is left out, as is a closed one whose status names a
 * later opening than its hours do.
 *
 * The time passed in is the phone's; hours and status are the place's, so each place is judged on its
 * own clock where a reply described its zone ([PlaceZones.localClock]).
 */
object OpenSoon {
    /** Whether the Open now filter keeps [p] at [now], counting a place that opens within
     *  [windowMin] minutes (0 for open now only). */
    fun keeps(p: Place, now: LocalDateTime, windowMin: Int): Boolean =
        isOpen(p, now) || opensWithin(p, now, windowMin)

    /** Open at [now]: the status text, else the weekly hours. */
    fun isOpen(p: Place, now: LocalDateTime): Boolean =
        p.openNow ?: (OpeningHours.statusAt(p.hours, PlaceZones.localClock(p, now))?.open == true)

    /** Closed at [phoneNow] and opening within [windowMin] minutes. */
    fun opensWithin(p: Place, phoneNow: LocalDateTime, windowMin: Int): Boolean {
        if (windowMin <= 0 || p.openNow == true || p.permanentlyClosed || p.temporarilyClosed) return false
        val now = PlaceZones.localClock(p, phoneNow)
        val nowMin = now.hour * 60 + now.minute
        val said = ClosingTime.openingMinuteOfDay(p.statusText, p.openNow)
        // "Opens 7 AM Tue": another day, whatever the hours say about today.
        if (said != null && ClosingTime.namesAnotherDay(p.statusText)) return false
        val saidSoon = said != null && ahead(nowMin, said) in 1..windowMin
        // The status names a later opening: it knows a closure the weekly hours do not.
        if (said != null && !saidSoon) return false
        OpeningHours.minutesUntilOpen(p.hours, now)?.let { wait ->
            // 0: the hours say open while the status says closed, a closure they do not show.
            return wait in 1..windowMin
        }
        // Hours in a language the weekly parser does not read: the status text's time, when the
        // day's line holds it (tomorrow's for an opening after midnight). Only a whole week of
        // lines says which line is today: a day with no hours is left out of the reply's list.
        if (said == null || !saidSoon || p.hours.size != WEEK) return false
        return said in ClosingTime.minutesIn(p.hours[if (said < nowMin) 1 else 0])
    }

    /**
     * Google's open now answer [extra] joined to the plain answer [plain] a list holds, when too
     * few of the plain one pass the filter. Only [extra]'s places inside [view] (south, west,
     * north, east, with [AreaNarrow]'s margin) join when the list was narrowed to a view, and none
     * already listed. With [rank], the two are ordered nearest first by the distances both carry
     * from the point the searches ranked from (`SearchParser.rankByDistance`): a kind of place or a
     * chain. Without it the new places follow the list, which keeps its order. [after] (the
     * nearby places a search appends) stays last, less any place that joined.
     */
    fun join(plain: List<Place>, extra: List<Place>, view: DoubleArray?, rank: Boolean, after: List<Place> = emptyList()): List<Place> {
        val seen = plain.mapTo(HashSet(), ::key)
        val fresh = (AreaNarrow.inside(extra, view) ?: extra).filter { seen.add(key(it)) }
        val listed = if (rank) SearchParser.rankByDistance(plain + fresh) else plain + fresh
        return listed + after.filterNot { a -> fresh.any { same(it, a) } }
    }

    private const val WEEK = 7

    private fun key(p: Place) = p.featureId ?: p.id

    /** The same business from two answers: its feature id, else its name within 150 m. */
    private fun same(a: Place, b: Place) =
        (a.featureId != null && a.featureId == b.featureId) ||
            (a.name.equals(b.name, ignoreCase = true) && a.location.distanceTo(b.location) < 150.0)

    /** Minutes from [from] forward to [to], both minutes of day. */
    private fun ahead(from: Int, to: Int): Int = ((to - from) % 1440 + 1440) % 1440
}
