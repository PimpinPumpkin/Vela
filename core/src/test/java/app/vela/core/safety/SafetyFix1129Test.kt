package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Point 1: VPD hides every violent row (X = 0, Y = 0, OFFSET TO PROTECT PRIVACY), so VIOLENCE must not be tracked. */
class VancouverPrivacyFixTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))

    private val header = "TYPE,YEAR,MONTH,DAY,HOUR,MINUTE,HUNDRED_BLOCK,NEIGHBOURHOOD,X,Y\n"
    // Real row shapes from dl/van/*.csv (invented block names); the located person-offence row
    // pins the tracked-filter: even with real coordinates a violence row must not load.
    private fun csv(): String = header +
        "Offence Against a Person,2026,6,3,23,10,OFFSET TO PROTECT PRIVACY,Downtown,0,0\n" +
        "Homicide,2026,5,1,22,15,OFFSET TO PROTECT PRIVACY,Downtown,0,0\n" +
        "Offence Against a Person,2026,6,4,21,5,\"10XX LOCATED ST, UNIT 2\",Sampletown,489520.0,5458520.0\n" +
        "Theft from Vehicle,2026,5,10,14,30,10XX TEST ST,Sampletown,489500.0,5458500.0\n" +
        "Theft of Bicycle,2026,7,3,10,0,20XX TEST AVE,Sampletown,489550.0,5458550.0\n" +
        "Other Theft,2026,6,3,12,0,30XX TEST BLVD,Sampletown,489600.0,5458600.0\n"

    private fun zipOf(csv: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("crimedata_csv.csv")); z.write(csv.toByteArray()); z.closeEntry()
        }
        return out.toByteArray()
    }

    @Test fun `violence is not a tracked category and untracked rows never parse`() {
        val src = VancouverSource(SafetyFetcher(WireHttp()))
        assertEquals(setOf(SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT), VancouverSource.TRACKED)
        val records = src.parse(csv())
        assertTrue(records.none { it.category == SafetyCategory.VIOLENCE })
        assertEquals(2, records.size) // vehicle + bike; the located person offence is untracked, the rest unmapped
        assertEquals(SafetyCategory.VEHICLE, records.single { it.hour == 14 }.category)
    }

    @Test fun `loads and city totals never mention violence`() = runBlocking {
        val csv25 = header + "Theft from Vehicle,2025,12,2,9,5,10XX TEST ST,Sampletown,489500.0,5458500.0\n" +
            "Offence Against a Person,2025,11,2,9,5,OFFSET TO PROTECT PRIVACY,Downtown,0,0\n"
        val http = WireHttp(binary = { url -> zipOf(if (url.contains("_2026")) csv() else csv25) })
        val src = VancouverSource(SafetyFetcher(http))
        val (lat, lng) = utm10ToLatLng(489500.0, 5458500.0)
        val d = src.load(SafetyRequest(LatLng(lat, lng), window)) as PointData
        assertEquals(setOf(SafetyCategory.VEHICLE, SafetyCategory.BIKE_THEFT), d.tracked)
        assertTrue(d.records.none { it.category == SafetyCategory.VIOLENCE })
        assertEquals(3, d.records.size) // two vehicle thefts (one prior year) + the bike theft
        val totals = src.cityTotals(window)!!
        assertNull(totals[SafetyCategory.VIOLENCE])
        assertEquals(2, totals[SafetyCategory.VEHICLE])
        assertEquals(1, totals[SafetyCategory.BIKE_THEFT])
    }
}

/** Minimal geobuf encoder mirroring the decoder's format (keys, precision 6, per-ring delta restart). */
private object Gb {
    fun varint(n0: Long): ByteArray {
        var n = n0
        val o = ByteArrayOutputStream()
        while (n and 0x7f.inv().toLong() != 0L) { o.write(((n and 0x7f) or 0x80).toInt()); n = n ushr 7 }
        o.write(n.toInt())
        return o.toByteArray()
    }
    fun tag(f: Int, w: Int) = varint(((f shl 3) or w).toLong())
    fun len(f: Int, b: ByteArray) = tag(f, 2) + varint(b.size.toLong()) + b
    fun zz(n: Long) = (n shl 1) xor (n shr 63)
    fun packed(f: Int, v: List<Long>) = len(f, v.fold(ByteArray(0)) { a, x -> a + varint(x) })
    fun str(s: String) = len(1, s.toByteArray())
    fun num(n: Long) = tag(3, 0) + varint(n)

    class F(
        val props: List<Pair<String, Any>>,
        val type: Int,
        val lengths: List<Int>,
        val xy: List<Pair<Double, Double>>,
        val restarts: Set<Int>? = null,
    )

    fun encode(features: List<F>): ByteArray {
        val keys = features.flatMap { f -> f.props.map { it.first } }.distinct()
        var out = ByteArray(0)
        for (k in keys) out += len(1, k.toByteArray())
        out += tag(2, 0) + varint(2) + tag(3, 0) + varint(6)
        var fc = ByteArray(0)
        for (f in features) {
            var g = tag(1, 0) + varint(f.type.toLong())
            if (f.lengths.isNotEmpty()) g += packed(2, f.lengths.map { it.toLong() })
            val starts = f.restarts ?: if (f.type in 3..4 && f.lengths.isNotEmpty()) {
                var a = 0L
                val s = mutableSetOf(0)
                for (n in f.lengths) { a += n; s += a.toInt() }
                s
            } else emptySet()
            var px = 0L
            var py = 0L
            val deltas = ArrayList<Long>()
            f.xy.forEachIndexed { i, (x, y) ->
                if (i in starts) { px = 0L; py = 0L }
                val ix = Math.round(x * 1e6); val iy = Math.round(y * 1e6)
                deltas += zz(ix - px); deltas += zz(iy - py); px = ix; py = iy
            }
            g += packed(3, deltas)
            var feat = len(1, g)
            val idx = ArrayList<Long>()
            f.props.forEachIndexed { i, (k, v) ->
                feat += len(13, if (v is String) str(v) else num((v as Int).toLong()))
                idx += keys.indexOf(k).toLong(); idx += i.toLong()
            }
            feat += packed(14, idx)
            fc += len(1, feat)
        }
        val raw = out + len(4, fc)
        val o = ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(o).use { it.write(raw) }
        return o.toByteArray()
    }

    fun box(id: Int, label: String, w: Double, s: Double, e: Double, n: Double) =
        F(listOf("objectid" to id, "label" to label, "type" to "Suburb"), 1, emptyList(), listOf(e to n, w to s))

    fun square(w: Double, s: Double, e: Double, n: Double) =
        F(listOf("name" to "x"), 4, emptyList(), listOf(w to s, w to n, e to n, e to s))

    fun offence(code: Int, t: Long, lng: Double, lat: Double) =
        F(listOf("date" to (t / 1000).toInt(), "o_code" to code), 0, emptyList(), listOf(lng to lat))
}

/** Points 2+3: Geobuf part-list must survive hostile lengths and zero-length rings. */
class GeobufPartsFixTest {
    @Test fun `a huge length overflows nothing and never throws`() {
        // lengths [1, Int.MAX_VALUE, 2] with 2 points: old code wrapped at + n into a negative
        // range and inside() indexed coords with a negative index.
        val f = Geobuf.decode(
            Gb.encode(listOf(Gb.F(emptyList(), 4, listOf(1, Int.MAX_VALUE, 2), listOf(145.0 to -20.0, 145.001 to -20.001), setOf(0)))),
        )!!.single()
        assertTrue(f.parts.isEmpty())
        assertFalse(QueenslandSource(SafetyFetcher(WireHttp())).inside(f, -20.0005, 145.0005))
    }

    @Test fun `a zero-length part does not shift later rings`() {
        val ring1 = listOf(145.0 to -20.02, 145.0 to -20.0, 145.02 to -20.0, 145.02 to -20.02)
        val ring2 = listOf(145.005 to -20.015, 145.005 to -20.005, 145.015 to -20.005, 145.015 to -20.015)
        val ring3 = listOf(145.008 to -20.012, 145.008 to -20.008, 145.012 to -20.008, 145.012 to -20.012)
        // The empty second part is skipped, so every part is non-empty with a strictly increasing start.
        val f = Geobuf.decode(Gb.encode(listOf(Gb.F(listOf("name" to "x"), 4, listOf(4, 0, 4, 4), ring1 + ring2 + ring3))))!!.single()
        assertEquals(3, f.parts.size)
        assertTrue(f.parts.zipWithNext().all { (a, b) -> a.first < b.first })
        assertEquals(145.008, f.coords[2 * 8], 1e-9) // third ring's first point is exact, not shifted by ring 2
        assertEquals(-20.012, f.coords[2 * 8 + 1], 1e-9)
    }
}

/** Point 4: cutting the neighbour list must mark the answer truncated (a lower bound). */
class QueenslandTruncationFixTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val place = LatLng(-20.010, 145.0108)

    private fun at(day: LocalDate) = day.atStartOfDay().toEpochSecond(ZoneOffset.UTC) * 1000

    @Test fun `five neighbours with room for three is truncated`() = runBlocking {
        val lut = Gb.encode(
            listOf(
                Gb.box(200, "Ownville", 145.0100, -20.0110, 145.0115, -20.0090),
                Gb.box(201, "North One", 145.005, -20.015, 145.016, -20.005),
                Gb.box(202, "North Two", 145.008, -20.013, 145.014, -20.007),
                Gb.box(203, "North Three", 145.009, -20.012, 145.013, -20.008),
                Gb.box(204, "North Four", 145.006, -20.014, 145.015, -20.006),
                Gb.box(205, "North Five", 145.007, -20.0135, 145.0145, -20.0065),
            ),
        )
        val ownPoly = Gb.encode(listOf(Gb.square(145.0100, -20.0110, 145.0115, -20.0090)))
        // Robbery needs 8 reports to clear its minimum and 15 to read above the typical level;
        // the prior year carries 12, so without truncation a trend would show.
        val cur = List(15) { Gb.offence(150, at(LocalDate.of(2026, 6, 1)) + 12 * 3600_000, 145.0108, -20.010) }
        val prior = List(12) { Gb.offence(150, at(LocalDate.of(2025, 6, 1)) + 12 * 3600_000, 145.0108, -20.010) }
        val ownOffences = Gb.encode(cur + prior)
        val nearOffences = Gb.encode(listOf(Gb.offence(150, at(LocalDate.of(2026, 6, 1)) + 12 * 3600_000, 145.0108, -20.010)))
        val http = WireHttp(
            binary = { url ->
                when {
                    url.endsWith("/dev/lut") -> lut
                    url.endsWith("/dev/lut/200") -> ownPoly
                    url.contains("/dev/offences/") && url.endsWith("/200") -> ownOffences
                    url.contains("/dev/offences/") -> nearOffences
                    else -> null
                }
            },
        )
        val src = QueenslandSource(SafetyFetcher(http), clock = { 1_700_000_000_000L })
        val d = src.load(SafetyRequest(place, window)) as PointData
        assertEquals(4, http.urls.count { it.contains("/dev/offences/") }) // own + the 3 kept neighbours
        assertEquals(15 + 12 + 3, d.records.size)
        assertTrue(d.truncated) // two neighbours were cut, so the counts are lower bounds
        // The scorer reads truncated as "at least N" and withholds the trend.
        val a = SafetyScorer.scorePoints(d, SafetyRequest(place, window), CityBaseline("Queensland", emptyMap()), null, src.attribution, 0L)
        assertTrue(a.truncated)
        assertTrue(a.notices.single().text, a.notices.single().text.contains("at least 18"))
        assertNull(a.notices.single().trendPct)
    }
}

/** Point 5: baseline failures must be visible to every tile and stop the rest. */
class CrimeMappingBaselineRaceFixTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val center = LatLng(38.5450, -121.7400)

    private fun xy(lat: Double, lng: Double) = (lng * 20037508.34 / 180) to (Math.log(Math.tan((90 + lat) * Math.PI / 360)) / (Math.PI / 180) * 20037508.34 / 180)

    private fun pin(lat: Double, lng: Double, l: Int): String {
        val (x, y) = xy(lat, lng)
        return """{"x":$x,"y":$y,"l":$l,"i":["0_1"]}"""
    }

    private fun reply(nr: Int, vararg pins: String) = ok("""{"result":{"nr":$nr,"rs":[${pins.joinToString(",")}]}}""")

    @Test fun `an uncapped split failure stops the other tiles`() = runBlocking {
        var calls = 0
        // The first tile and its first split hit the cap (the split is past the one allowed
        // split, so the baseline is unknown); every other tile would answer normally.
        val http = WireHttp(
            text = { _, _ ->
                calls++
                if (calls <= 2) reply(1000, pin(38.54, -121.74, 2)) else reply(3, pin(38.54, -121.74, 2))
            },
        )
        assertNull(CrimeMappingSource(SafetyFetcher(http)).localBaseline(center, window, null))
        // Old code kept all 9 tiles plus the split going (10 requests); the fix stops the
        // siblings once the failure is known: the first batch of 3 plus the one split.
        assertTrue(http.urls.size.toString(), http.urls.size <= 6)
        assertNotNull(CrimeMappingSource(SafetyFetcher(WireHttp(text = { _, _ -> reply(3, pin(38.54, -121.74, 2)) }))).localBaseline(center, window, null))
    }
}
