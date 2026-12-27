package app.vela.core.data

import app.vela.core.model.StreetViewLink
import app.vela.core.model.StreetViewPano
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pictures built ahead of the walker (SPEC 10.7), on a straight street running north. */
class BingAheadTest {
    private class Picture(val id: String, var freed: Boolean = false)

    private val listed = mutableListOf<String>()
    private val built = mutableListOf<String>()
    private val kept = mutableListOf<Picture>()

    private fun id(n: Int) = "bing:$n"

    /** Picture [n] of the drive, with the arrows to the ones before and after it. */
    private fun pano(n: Int, last: Int = 40) = StreetViewPano(
        panoId = id(n), lat = 38.5 + n * 0.0001, lng = -121.74, headingDeg = 0.0,
        neighbors = listOfNotNull(
            if (n < last) StreetViewLink(id(n + 1), 38.5 + (n + 1) * 0.0001, -121.74, 0.0, 11.0) else null,
            if (n > 1) StreetViewLink(id(n - 1), 38.5 + (n - 1) * 0.0001, -121.74, 180.0, 11.0) else null,
        ),
    )

    private fun ahead(scope: CoroutineScope, keep: Int = 8, gate: CompletableDeferred<Unit>? = null) = BingAhead<Picture>(
        scope,
        list = { _, panoId -> listed += panoId; pano(panoId.removePrefix("bing:").toInt()) },
        build = { panoId -> built += panoId; gate?.await(); Picture(panoId).also { kept += it } },
        copy = { Picture(it.id) },
        free = { it.freed = true },
        keep = keep,
    )

    private suspend fun CoroutineScope.settle() {
        while (coroutineContext.job.children.any()) coroutineContext.job.children.toList().joinAll()
    }

    @Test fun openingBuildsThreeEachWayAndAStepNeedsNoRequest() = runBlocking {
        val a = ahead(this)
        a.walk(pano(10), null)
        settle()
        assertEquals(listOf(11, 12, 13, 9, 8, 7).map(::id), built)
        assertEquals(id(11), a.pano(id(11))!!.panoId)
        assertEquals(id(11), a.ready(id(11))!!.id)
    }

    @Test fun aStepBuildsSixTheWayYouFaceAndOnlyTheNewOnes() = runBlocking {
        val a = ahead(this)
        a.walk(pano(10), 5.0)
        settle()
        assertEquals((11..16).map(::id), built)
        listed.clear(); built.clear()
        a.walk(a.pano(id(11))!!, 0.0)
        settle()
        assertEquals(listOf(id(17)), listed)
        assertEquals(listOf(id(17)), built)
        built.clear()
        // Facing the other way, the chain runs back down the street.
        a.walk(pano(10), 180.0)
        settle()
        assertEquals((9 downTo 4).map(::id), built)
    }

    @Test fun theDriveDecidesWhenNoArrowIsAheadAndTheChainEndsWithTheStreet() = runBlocking {
        val a = ahead(this)
        a.walk(pano(38), 90.0)
        settle()
        assertEquals(listOf(id(39), id(40)), built)
    }

    @Test fun aStepOntoAPictureBeingBuiltWaitsForIt() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val a = ahead(this, gate = gate)
        a.walk(pano(10), 0.0)
        repeat(20) { yield() }
        val waiting = async { a.picture(id(11)) }
        yield()
        gate.complete(Unit)
        assertEquals(id(11), waiting.await()!!.id)
        settle()
        assertEquals(1, built.count { it == id(11) })
    }

    @Test fun aLongWalkAlwaysFindsTheNextPictureReady() = runBlocking {
        val a = ahead(this)
        a.picture(id(10))
        a.walk(pano(10), 0.0)
        settle()
        for (n in 11..30) {
            assertEquals("step $n", id(n), a.ready(id(n))?.id)
            a.walk(a.pano(id(n))!!, 0.0)
            settle()
        }
    }

    @Test fun onlyTheNewestPicturesAreKept() = runBlocking {
        val a = ahead(this, keep = 2)
        for (n in 1..3) a.picture(id(n))
        assertNull(a.ready(id(1)))
        assertEquals(listOf(true, false, false), kept.map { it.freed })
    }

    @Test fun closingFreesEverythingAndAFailureIsNoPicture() = runBlocking {
        val a = ahead(this)
        a.walk(pano(10), 0.0)
        settle()
        a.release()
        assertTrue(kept.all { it.freed })
        assertNull(a.ready(id(11)))
        assertNull(a.pano(id(11)))
        val broken = BingAhead<Picture>(this, { _, _ -> error("no list") }, { error("no tiles") }, { it }, {})
        assertNull(broken.picture(id(1)))
        broken.walk(pano(10), 0.0)
        settle()
    }
}
