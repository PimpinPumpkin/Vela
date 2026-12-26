package app.vela.core.data

import app.vela.core.data.google.parse.ReviewFeedParser
import app.vela.core.data.google.parse.SearchReviewParser
import app.vela.core.model.Review
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ReviewAgeTest {
    private val now = Instant.parse("2026-12-22T22:00:00Z").toEpochMilli()

    private fun res(name: String) = checkNotNull(javaClass.getResource("/google/reviews/$name")) { name }.readText()

    /** One line per language the app can be shown in, each the same ten ages. */
    private val written = """
        en|an hour ago|3 hours ago|a day ago|4 days ago|a week ago|2 weeks ago|a month ago|Edited 3 months ago|a year ago|5 years ago
        de|vor einer Stunde|vor 3 Stunden|vor einem Tag|vor 4 Tagen|vor einer Woche|vor 2 Wochen|vor einem Monat|Bearbeitet: vor 3 Monaten|vor einem Jahr|vor 5 Jahren
        es|Hace una hora|Hace 3 horas|Hace un día|Hace 4 días|Hace una semana|Hace 2 semanas|Hace un mes|Hace 3 meses|Hace un año|Hace 5 años
        fr|il y a une heure|il y a 3 heures|il y a un jour|il y a 4${'\u00a0'}jours|il y a une semaine|il y a 2 semaines|il y a un mois|Modifié il y a 3 mois|il y a un an|il y a 5 ans
        hu|egy órája|3 órája|egy napja|4 napja|egy hete|2 hete|egy hónapja|3 hónapja|egy éve|5 éve
        it|un'ora fa|3 ore fa|un giorno fa|4 giorni fa|una settimana fa|2 settimane fa|un mese fa|Ultima modifica: 3 mesi fa|un anno fa|5 anni fa
        he|לפני שעה|לפני 3 שעות|לפני יום|לפני 4 ימים|לפני שבוע|לפני שבועיים|לפני חודש|לפני 3 חודשים|לפני שנה|לפני 5 שנים
        ja|1 時間前|3 時間前|1 日前|4 日前|1 週間前|2 週間前|1 か月前|最終編集: 3 か月前|1 年前|5 年前
        nl|een uur geleden|3 uur geleden|een dag geleden|4 dagen geleden|een week geleden|2 weken geleden|een maand geleden|3 maanden geleden|een jaar geleden|5 jaar geleden
        pl|godzinę temu|3 godziny temu|dzień temu|4 dni temu|tydzień temu|2 tygodnie temu|miesiąc temu|3 miesiące temu|rok temu|5 lat temu
        pt|há uma hora|há 3 horas|há um dia|há 4 dias|há uma semana|há 2 semanas|há um mês|há 3 meses|há um ano|há 5 anos
        pt-BR|uma hora atrás|3 horas atrás|um dia atrás|4 dias atrás|uma semana atrás|2 semanas atrás|um mês atrás|3 meses atrás|um ano atrás|5 anos atrás
        ru|час назад|3 часа назад|день назад|4 дня назад|неделю назад|2 недели назад|месяц назад|3 месяца назад|год назад|5 лет назад
        sv|för en timme sedan|för 3 timmar sedan|för en dag sedan|för 4 dagar sedan|för en vecka sedan|för 2 veckor sedan|för en månad sedan|för 3 månader sedan|för ett år sedan|för 5 år sedan
        uk|годину тому|3 години тому|день тому|4 дні тому|тиждень тому|2 тижні тому|місяць тому|3 місяці тому|рік тому|5 років тому
        zh|1 小时前|3 小时前|1 天前|4 天前|1 周前|2 周前|1 个月前|3 个月前|1 年前|5 年前
        zh-TW|1 小時前|3 小時前|1 天前|4 天前|1 週前|2 週前|1 個月前|編輯時間：3 個月前|1 年前|5 年前
    """.trimIndent().lines().map { it.split('|') }

    @Test fun `the written age is read in every language of the app`() {
        val days = listOf(0L, 0L, 1L, 4L, 7L, 14L, 30L, 90L, 365L, 1825L)
        for (line in written) {
            assertEquals(line[0], days, line.drop(1).map { ReviewAge.written(it) })
            val shuffled = line.drop(1).map { Review(it, null, 5, it, null) }.reversed()
            // The two of today are equal and keep the order they came in.
            assertEquals(line[0], listOf(line[2], line[1]) + line.drop(3), ReviewAge.sorted(shuffled, now).map { it.author })
        }
        assertEquals(null, ReviewAge.written("someday"))
    }

    @Test fun `both of Google's feeds carry the real time, and it agrees with the words beside it`() {
        val feeds = listOf("de", "it", "fr", "ja", "en").associateWith { SearchReviewParser.parse(res("age_search_$it.txt")) } + ("en, Maps feed" to ReviewFeedParser.parse(res("age_maps_en.txt")))
        for ((name, feed) in feeds) {
            val dated = checkNotNull(feed).reviews.filter { it.relativeTime != null }
            assertTrue(name, dated.size >= 5)
            for (r in dated) {
                val real = ReviewAge.days(r, now); val said = checkNotNull(ReviewAge.written(r.relativeTime!!)) { "$name: ${r.relativeTime}" }
                assertTrue("$name: ${r.relativeTime} is $real days", r.postedAt != null && real >= said - 2 && real <= said * 2 + 7)
            }
        }
    }

    @Test fun `Google's times, other sites' days and written ages stand in one order`() {
        fun review(name: String, age: String?, at: String? = null) = Review(name, null, 5, age, name, postedAt = at?.let { Instant.parse(it).toEpochMilli() })
        val list = listOf(
            review("none", null), review("kayak", "Oct 2024"), review("page", "vor 2 Wochen"), review("iso", "2026-12-01"), review("bing", "Dec 20, 2026"),
            review("older", "a week ago", "2026-12-14T08:00:00Z"), review("newer", "a week ago", "2026-12-14T20:00:00Z"), review("odd", "someday"),
        )
        assertEquals(listOf("bing", "newer", "older", "page", "iso", "kayak", "none", "odd"), ReviewAge.sorted(list, now).map { it.author })
    }
}
