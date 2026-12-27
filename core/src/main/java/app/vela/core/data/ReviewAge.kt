package app.vela.core.data

import app.vela.core.model.Review
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * How old a review is, for "Newest" ([sorted]): the time in Google's reply where there is one (both of its review feeds have it), else the day another
 * site states, else the written age in any language the app can be shown in ("2 weeks ago", "vor einem Monat", "לפני שבועיים", "3 か月前").
 */
object ReviewAge {
    private const val DAY_MS = 86_400_000L
    private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
    private val MARKS = Regex("\\p{Mn}+")
    private val WORD = Regex("\\p{L}+")
    private val NUMBER = Regex("\\d+")

    /** Chinese and Japanese write no spaces: the unit is what stands behind the number ("最終編集: 3 か月前", "編輯時間：3 個月前"). */
    private val HAN = Regex("(\\d+)\\s*(秒|分|時間|小時|小时|日|天|週|周|か月|ヶ月|カ月|ヵ月|個月|个月|年)")

    /** Beginnings of the words for each unit without accents, `=` for a whole word, smallest unit first: "an hour ago" is no French "an" (year), and Ukrainian "годину" (hour) no Russian "год". */
    private val UNITS: List<Pair<Long, List<String>>> = listOf(
        0L to words("second sekund segund seconde szekund masodperc minut perc минут хвилин секунд דק שניות שנייה hour stunde hora =ora =ore heure oraja orav godzin =uur =uren timm час годин שע"),
        1L to words("=day =days tag =dia =dias jour giorn nap =dag =dagar =dagen dzien =dni =ден день =дня дне =дні днів ימים יום יומיים"),
        7L to words("week weken woche semana semaine settiman hete =het vecka veckor tydzien tygod недел тижн тижд שבוע"),
        30L to words("month monat =mes =meses =mois mese mesi honap maand miesi mies manad месяц місяц חודש"),
        365L to words("year jahr =ano =anos =an =ans annee =anno =anni =eve jaar =rok =roku =lat =lata =ar =год =года =году =лет =рік рок שנה שנים שנת"),
    )

    /** Hebrew says "two weeks" in one word. */
    private val PAIRS = setOf("שעתיים", "יומיים", "שבועיים", "חודשיים", "שנתיים", "דקותיים")

    private fun words(s: String) = s.split(' ').map { plain(it) }
    private fun plain(s: String) = MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "")

    /** Days since [r] was written or last edited; [Long.MAX_VALUE] when nothing says so. */
    fun days(r: Review, nowMs: Long): Long {
        r.postedAt?.let { return ((nowMs - it) / DAY_MS).coerceAtLeast(0) }
        val said = r.relativeTime ?: return Long.MAX_VALUE
        val day = ReviewOrder.dateOf(said) ?: runCatching { YearMonth.parse(said.trim(), MONTH).atDay(1) }.getOrNull()
        return day?.let { ChronoUnit.DAYS.between(it, today(nowMs)).coerceAtLeast(0) } ?: written(said) ?: Long.MAX_VALUE
    }

    /** "il y a 2 semaines" as 14; null for words without a unit of time. A missing number is one ("rok temu"). */
    fun written(said: String): Long? {
        HAN.find(said)?.let { m ->
            val unit = when (m.groupValues[2].last()) { '秒', '分', '間', '時', '时' -> 0L; '日', '天' -> 1L; '週', '周' -> 7L; '月' -> 30L; else -> 365L }
            return m.groupValues[1].toLongOrNull()?.times(unit)
        }
        val tokens = WORD.findAll(plain(said.lowercase(Locale.ROOT))).map { it.value }.toList()
        val unit = UNITS.firstOrNull { (_, starts) -> tokens.any { t -> starts.any { if (it.startsWith("=")) t == it.drop(1) else t.startsWith(it) } } }?.first ?: return null
        val n = NUMBER.find(said)?.value?.toLongOrNull() ?: if (tokens.any { it in PAIRS }) 2L else 1L
        return n * unit
    }

    /** Newest first. Equal ages keep the order they came in, a review without an age goes last. The time decides within a day. */
    fun sorted(reviews: List<Review>, nowMs: Long): List<Review> =
        reviews.map { it to days(it, nowMs) }.sortedWith(compareBy<Pair<Review, Long>> { it.second }.thenByDescending { it.first.postedAt ?: Long.MIN_VALUE }).map { it.first }

    private fun today(nowMs: Long): LocalDate = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate()
}
