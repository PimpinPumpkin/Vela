package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** sp-safetyhead-1201: a device-free sweep of the headline for a business district and a residential district in 12 cities, through the repository's bundled tiers. */
class SafetyHeadlineSweepTest {
    private class Case(val city: String, val kind: String, val lat: Double, val lng: Double)

    private val cases = listOf(
        Case("Singapore", "business", 1.2807, 103.8505), Case("Singapore", "residential", 1.3236, 103.9273),
        Case("Tokyo", "business", 35.6812, 139.7671), Case("Tokyo", "residential", 35.6464, 139.6532),
        Case("Seoul", "business", 37.5636, 126.9976), Case("Seoul", "residential", 37.6542, 127.0568),
        Case("Hong Kong", "business", 22.2820, 114.1588), Case("Hong Kong", "residential", 22.3817, 114.1887),
        Case("Zurich", "business", 47.3769, 8.5392), Case("Zurich", "residential", 47.4180, 8.5160),
        Case("Oslo", "business", 59.9139, 10.7522), Case("Oslo", "residential", 59.9610, 10.8820),
        Case("Toronto", "business", 43.6487, -79.3817), Case("Toronto", "residential", 43.7731, -79.2578),
        Case("Seattle", "business", 47.6062, -122.3321), Case("Seattle", "residential", 47.6896, -122.2870),
        Case("London", "business", 51.5155, -0.0922), Case("London", "residential", 51.3762, -0.0982),
        Case("Sao Paulo", "business", -23.5505, -46.6333), Case("Sao Paulo", "residential", -23.5400, -46.4560),
        Case("Johannesburg", "business", -26.1076, 28.0567), Case("Johannesburg", "residential", -26.2485, 27.8540),
        Case("Montevideo", "business", -34.9058, -56.2020), Case("Montevideo", "residential", -34.8860, -56.0580),
    )

    @Test fun `sweep the headline for twelve cities`() = runBlocking {
        val repo = SafetyRepository(SafetySources.default(SafetyFetcher(FakeHttp { null })), world = SafetyWorldSource(null), today = { LocalDate.of(2026, 12, 1) })
        var shown = 0
        for (c in cases) {
            val p = LatLng(c.lat, c.lng)
            val a = repo.assess(p)
            val m = a?.let { SafetyPageModels.of(it) }
            if (a == null || m == null) { println("SWEEP|${c.city}|${c.kind}|no answer"); continue }
            shown++
            val cls = a.classification
            // The absolute rule: a red High headline only where the absolute (classifier) level is High; a higher-reading district is a comparison title.
            if (m.leveled && m.scope != FigureScope.COUNTRY && cls != null) {
                assertTrue("${c.city} ${c.kind}: headline ${m.level} over absolute ${cls.label}", m.level == cls.label)
                assertTrue("${c.city} ${c.kind}: High headline with absolute ${cls.label}", m.level != CrimeLabel.HIGH || cls.label == CrimeLabel.HIGH)
            }
            val top = m.figures.filter { it.included }.maxByOrNull { it.level?.ordinal ?: -1 }
            val iso = a.classification?.let { cl -> SafetyWorld.countries().values.firstOrNull { it.name == cl.areaName }?.iso2 } ?: "-"
            println(
                "SWEEP|${c.city}|${c.kind}|src=${a.sourceId}|tier=${a.tier}|scope=${m.scope}|area=${m.area}|headline=${if (m.leveled) m.level else "none"}|title=${m.relativeTitle ?: "-"}|cls=${a.classification?.label}/${a.classification?.tier}|" +
                    "top=${top?.name} n=${top?.count} rate=${top?.ratePer100k?.let { "%.1f".format(it) }} ratio=${top?.ratio?.let { "%.2f".format(it) }} lvl=${top?.level}|kinds=${m.kinds}|res=${(a.counts.values.sum())}",
            )
        }
        assertTrue(shown > 0)
        val sg = repo.assess(LatLng(1.2807, 103.8505))!!
        val sgModel = SafetyPageModels.of(sg)!!
        assertTrue("Singapore business district reads High: ${sgModel.level} ${sgModel.relativeTitle}", !sgModel.leveled || sgModel.level != CrimeLabel.HIGH)
    }
}
