package app.vela.core.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/** The street paint's squares: the seams, the store on the phone, who is asked for what, and the servers' order. */
class PaintSquaresTest {
    @get:Rule val tmp = TemporaryFolder()
    private var clock = 1_800_000_000_000L

    @Before fun setUp() = OverpassEndpoints.clearHealth()
    @After fun tearDown() = OverpassEndpoints.clearHealth()

    /** Saved Overpass answers for 4 by 4 squares of each city (OpenStreetMap contributors, ODbL). */
    private fun saved(city: String) = PaintedRoads.parse(GZIPInputStream(checkNotNull(javaClass.getResourceAsStream("/streetpaint/$city.json.gz"))))

    private fun store(dir: File = tmp.root, max: Long = 80L shl 20) = PaintSquareStore(dir, max) { clock }

    /** The 4 by 4 squares from [x], [y]. */
    private fun block(x: Int, y: Int) = (0..3).flatMap { a -> (0..3).map { b -> PaintSquares.id(x + a, y + b) } }

    private fun box(ids: List<Long>): DoubleArray {
        val b = ids.map(PaintSquares::box)
        return doubleArrayOf(b.minOf { it[0] }, b.minOf { it[1] }, b.maxOf { it[2] }, b.maxOf { it[3] })
    }

    @Test fun `marks from the squares are the marks of one large answer, in three cities`() {
        for ((city, x, y, country) in listOf(
            listOf("davis", 10604, 25151, "US"), listOf("london", 32743, 21790, "GB"), listOf("tokyo", 58198, 25810, "JP"),
        )) {
            val large = saved(city as String)
            val ids = block(x as Int, y as Int)
            val dir = tmp.newFolder(city)
            store(dir).let { s -> for (id in ids) PaintSquares.box(id).let { b -> s.put(id, PaintSquares.cut(large, b[0], b[1], b[2], b[3])) } }
            val supply = PaintSupply(store(dir)) { null } // read back from the files
            val all = box(ids)
            // The whole block, and views whose edges run through squares.
            val views = listOf(doubleArrayOf(all[0] + 1e-7, all[1] + 1e-7, all[2] - 1e-7, all[3] - 1e-7)) + listOf(0.1, 0.33, 0.6).map { f ->
                val s = all[0] + f * (all[2] - all[0] - 0.009); val w = all[1] + (1 - f) * (all[3] - all[1] - 0.011)
                doubleArrayOf(s, w, s + 0.009, w + 0.011)
            }
            for (v in views) for (drive in listOf(false, true)) {
                val one = PaintSquares.cut(large, v[0], v[1], v[2], v[3])
                val many = checkNotNull(supply.view(v))
                assertEquals(0, many.missing)
                val want = PaintedRoads.build(one.ways.map { it.way }, one.nodes.map { it.node }, drive, country as String)
                val got = PaintedRoads.build(many.ways, many.nodes, drive, country)
                assertTrue(city, want.isNotEmpty())
                assertEquals("$city drive=$drive", want.size, got.size)
                want.indices.forEach { assertEquals("$city drive=$drive mark $it", want[it], got[it]) }
            }
        }
    }

    @Test fun `the marks are the same with every crossing read against all roads`() {
        for ((city, country) in listOf("davis" to "US", "london" to "GB", "tokyo" to "JP")) {
            val r = saved(city); val ways = r.ways.map { it.way }; val nodes = r.nodes.map { it.node }
            fun build() = PaintedRoads.build(ways, nodes, country = country)
            val fast = build()
            val all = try { PaintedRoads.indexed = false; build() } finally { PaintedRoads.indexed = true }
            assertEquals(city, all, fast)
        }
    }

    @Test fun `squares last thirty days unasked, older ones stay to be shown, a damaged file is dropped`() {
        val ids = block(10604, 25151); val large = saved("davis")
        val a = store(); a.put(ids[5], PaintSquares.cut(large, -90.0, -180.0, 90.0, 180.0))
        clock += 29 * 24 * 3_600_000L
        assertTrue(store().fresh(ids[5]))
        clock += 2 * 24 * 3_600_000L
        val b = store()
        assertFalse(b.fresh(ids[5])); assertTrue(b.held(ids[5])); assertNotNull(b.get(ids[5]))
        val f = checkNotNull(tmp.root.listFiles()).single()
        f.writeBytes(f.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        val c = store()
        assertNull(c.get(ids[5])); assertFalse(f.exists())
        f.writeBytes(ByteArray(0)); assertNull(store().get(ids[5]))
    }

    @Test fun `over the limit the least recently used go, an area saved offline last`() {
        val empty = PaintSquares.Reply(emptyList(), emptyList())
        val s = store(max = 10 * 4096L)
        for (i in 0 until 10) { clock += 60_000; s.put(PaintSquares.id(i, 1), empty) }
        s.keep(PaintSquares.id(0, 1))
        clock += 60_000; store(max = 10 * 4096L).get(PaintSquares.id(1, 1)) // used again
        clock += 60_000; s.put(PaintSquares.id(10, 1), empty)
        val left = store()
        assertEquals(listOf(0, 1, 4, 5, 6, 7, 8, 9, 10), (0..10).filter { left.held(PaintSquares.id(it, 1)) })
    }

    @Test fun `an answer nobody backed is not kept and hides nothing`() {
        val s = store(); val id = PaintSquares.id(3, 3)
        s.put(id, PaintSquares.Reply(emptyList(), emptyList(), sure = false))
        assertTrue(s.fresh(id)); assertNull(store().get(id))
        clock += PaintSquareStore.UNSURE_MS; assertFalse(s.fresh(id))
        val large = saved("davis"); s.put(id, large)
        clock += PaintSquareStore.KEEP_MS; s.put(id, PaintSquares.Reply(emptyList(), emptyList(), sure = false))
        assertEquals(large.ways.size, checkNotNull(s.get(id)).ways.size)
    }

    private val asked = CopyOnWriteArrayList<List<DoubleArray>>()

    private fun squares(boxes: List<DoubleArray>): List<Long> =
        boxes.flatMap { b -> PaintSquares.of(doubleArrayOf(b[0] + 1e-7, b[1] + 1e-7, b[2] - 1e-7, b[3] - 1e-7)) }

    /** Answers at once, on the caller's thread. */
    private fun supply(s: PaintSquareStore, answer: (List<DoubleArray>) -> PaintSquares.Reply? = { PaintSquares.Reply(emptyList(), emptyList()) }) =
        PaintSupply(s, CoroutineScope(Dispatchers.Unconfined), { clock }) { asked += it; answer(it) }

    private fun view(lat: Double, lng: Double) = doubleArrayOf(lat - 0.0045, lng - 0.0055, lat + 0.0045, lng + 0.0055)

    @Test fun `neighbors come in one request, no square twice, and an app start asks nothing`() {
        val s = supply(store())
        // 2 km east in steps of 100 m: the browse map's rule for a new box, half a box from the last middle.
        var box = view(38.5449, -121.75); var from: DoubleArray? = null
        s.want(box)
        assertEquals(1, asked.size); assertEquals(1, asked[0].size)
        for (i in 1..20) {
            val lng = -121.75 + i * 0.00115
            if (lng > box[3] - 0.00275) { from = box; box = view(38.5449, lng) }
            s.want(box, listOfNotNull(PaintSquares.ahead(box, from, 0.5)), listOf(0.75, 1.0, 1.25, 1.5).mapNotNull { PaintSquares.ahead(box, from, it) })
            assertEquals(0, checkNotNull(s.view(box)).missing)
        }
        val all = asked.flatMap(::squares)
        assertEquals(all.size, all.distinct().size)
        assertTrue("${asked.size} requests", asked.size <= 3) // a box each 250 m took 7
        val n = asked.size
        supply(store()).want(box); supply(store()).want(view(38.5449, -121.75))
        assertEquals(n, asked.size)
    }

    @Test fun `while a request runs its squares are not asked for again`() {
        lateinit var s: PaintSupply
        val a = view(38.5449, -121.75); val b = view(38.5449, -121.745)
        s = supply(store()) { if (asked.size < 3) { s.want(a); s.want(b); s.want(b) }; PaintSquares.Reply(emptyList(), emptyList()) }
        s.want(a)
        val all = asked.flatMap(::squares)
        assertEquals(2, asked.size); assertEquals(all.size, all.distinct().size)
        assertEquals((PaintSquares.of(a) + PaintSquares.of(b)).toSet(), all.toSet())
    }

    @Test fun `what is held is drawn while the rest fails, and the next try waits and asks for less`() {
        val large = saved("davis"); val ids = block(10604, 25151); val st = store()
        val v = box(ids).let { doubleArrayOf(it[0] + 1e-7, it[1] + 1e-7, it[2] - 1e-7, it[3] - 1e-7) }
        for (id in ids.take(4)) PaintSquares.box(id).let { b -> st.put(id, PaintSquares.cut(large, b[0], b[1], b[2], b[3])) }
        val s = supply(st) { null }
        assertNull(s.view(view(10.0, 10.0)))
        s.want(v); s.want(v)
        assertEquals(1, asked.size); assertEquals(12, squares(asked[0]).size)
        s.view(v).let { assertEquals(12, checkNotNull(it).missing); assertTrue(it.ways.isNotEmpty()) }
        repeat(5) { clock += 20_000; s.want(v) }
        assertEquals(6, asked.size); assertEquals(4, squares(asked.last()).size)
    }

    // ---- the servers ----

    private val calls = CopyOnWriteArrayList<String>()
    private val bare = """{"elements":[]}"""
    private val street = """{"elements":[{"type":"way","id":1,"tags":{"highway":"primary"},"geometry":[{"lat":1.0,"lon":2.0},{"lat":1.001,"lon":2.0}]}]}"""

    /** A client whose servers answer with (status, body, Retry-After); a status of 0 stays silent. */
    private fun client(vararg answers: Triple<Int, String, String?>) = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).addInterceptor { chain ->
        val i = OverpassEndpoints.ENDPOINTS.indexOf(chain.request().url.toString()); calls += "$i"
        val (code, body, wait) = answers.getOrElse(i) { Triple(404, "", null) }
        if (code == 0) Thread.sleep(8_000)
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (code == 0) 200 else code).message("").apply { if (wait != null) header("Retry-After", wait) }
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()
    private fun ok(body: String) = Triple(200, body, null as String?)
    private val here = listOf(doubleArrayOf(0.0, 0.0, 1.0, 1.0))

    @Test fun `a server that fails hands over at once and is left alone as long as it asks`() {
        val c = client(Triple(429, "", "120"), ok(street), ok(street))
        assertEquals(1, checkNotNull(PaintedRoads.fetch(c, here)).ways.size)
        assertEquals(listOf("0", "1"), calls.toList())
        assertFalse(OverpassEndpoints.ENDPOINTS[0] in OverpassEndpoints.askable())
        assertTrue(OverpassEndpoints.ENDPOINTS[0] in OverpassEndpoints.askable(System.currentTimeMillis() + 121_000))
        assertEquals(OverpassEndpoints.ENDPOINTS[1], OverpassEndpoints.askable().first())
    }

    @Test fun `a silent server does not hold the paint up`() {
        val t0 = System.nanoTime()
        assertNotNull(PaintedRoads.fetch(client(Triple(0, street, null), ok(street), ok(street)), here))
        assertTrue((System.nanoTime() - t0) / 1e9 < 6.0)
        assertEquals(OverpassEndpoints.ENDPOINTS[1], OverpassEndpoints.askable().first())
    }

    @Test fun `an empty answer needs a second server, an answer cut short is none`() {
        assertEquals(1, checkNotNull(PaintedRoads.fetch(client(ok(bare), ok(street), ok(street)), here)).ways.size)
        assertEquals(listOf("0", "1"), calls.toList())
        OverpassEndpoints.clearHealth()
        assertTrue(checkNotNull(PaintedRoads.fetch(client(ok(bare), ok(bare), ok(street)), here)).sure)
        OverpassEndpoints.clearHealth()
        assertFalse(checkNotNull(PaintedRoads.fetch(client(ok(bare), Triple(504, "", null), Triple(504, "", null)), here)).sure)
        OverpassEndpoints.clearHealth()
        val short = """{"elements":[],"remark":"runtime error: Query timed out in \"query\" at line 1 after 18 seconds."}"""
        assertNull(PaintedRoads.fetch(client(ok(short), ok(short), ok(short)), here))
    }
}
