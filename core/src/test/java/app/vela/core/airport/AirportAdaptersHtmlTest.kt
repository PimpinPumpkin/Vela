package app.vela.core.airport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun htmlFixture(name: String): String =
    checkNotNull(AirportAdaptersHtmlTest::class.java.getResource("/airport/$name")) { "missing fixture $name" }.readText()

class AirportAdaptersHtmlTest {
    @Test fun `SFO reads General and PreCheck lanes from the table`() {
        val list = SfoParser.parse(htmlFixture("sfo-html.html"))
        assertEquals(12, list.size)
        val byName = list.associateBy { it.name }
        val a = byName.getValue("Checkpoint A")
        assertEquals(CheckpointKind.SECURITY, a.kind)
        assertEquals(21 to 21, a.minMinutes to a.maxMinutes)
        assertEquals(CheckpointStatus.OPEN, a.status)
        val aPre = byName.getValue("Checkpoint A PreCheck")
        assertEquals(CheckpointKind.SECURITY_PRECHECK, aPre.kind)
        assertEquals(0 to 0, aPre.minMinutes to aPre.maxMinutes)
        val fPre = byName.getValue("Checkpoint F PreCheck")
        assertEquals(7 to 7, fPre.minMinutes to fPre.maxMinutes)
        val bDepPre = byName.getValue("Checkpoint B - Departure Level PreCheck")
        assertEquals(CheckpointStatus.UNKNOWN, bDepPre.status)
        assertTrue(!bDepPre.hasMinutes)
        val bMezz = byName.getValue("Checkpoint B - Mezzanine Level")
        assertEquals(CheckpointStatus.UNKNOWN, bMezz.status)
        val g = byName.getValue("Checkpoint G")
        assertEquals(0 to 0, g.minMinutes to g.maxMinutes)
    }

    @Test fun `SFO closed text maps to closed and garbage is empty`() {
        val closed = SfoParser.parse(
            """<table class="flysfo-checkpoints-table"><tbody>""" +
                """<tr><td>Checkpoint A</td><td>Closed</td><td>2 mins</td></tr></tbody></table>""",
        )
        assertEquals(CheckpointStatus.CLOSED, closed.first { it.name == "Checkpoint A" }.status)
        assertTrue(SfoParser.parse("<html>maintenance</html>").isEmpty())
        assertTrue(SfoParser.parse("").isEmpty())
    }

    @Test fun `NRT reads numeric ranges closed hours and English names`() {
        val list = NrtParser.parse(htmlFixture("nrt-nextdata.json"))
        assertEquals(10, list.size)
        val byName = list.groupBy { it.name }
        val d = byName.getValue("Terminal 1 D").single()
        assertEquals(CheckpointKind.SECURITY, d.kind)
        assertEquals(0 to 5, d.minMinutes to d.maxMinutes)
        assertEquals(CheckpointStatus.OPEN, d.status)
        assertEquals("Terminal 1", d.serves)
        val g = byName.getValue("Terminal 1 G").single()
        assertEquals(CheckpointStatus.CLOSED, g.status)
        assertTrue(!g.hasMinutes)
        assertTrue(list.all { it.kind == CheckpointKind.SECURITY })
        assertTrue(list.none { Regex("""[\u3040-\u30FF\u4E00-\u9FFF]""").containsMatchIn(it.name) })
        assertTrue(list.count { it.status == CheckpointStatus.OPEN && it.hasMinutes } >= 2)
    }

    @Test fun `NRT accepts the full page script and rejects garbage`() {
        val inner = htmlFixture("nrt-nextdata.json")
        val page = """<html><head><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"pfmDetail":$inner}}}</script></head></html>"""
        assertEquals(10, NrtParser.parse(page).size)
        assertTrue(NrtParser.parse("<html>no data</html>").isEmpty())
        assertTrue(NrtParser.parse("").isEmpty())
        assertTrue(NrtParser.parse("{not json").isEmpty())
    }

    @Test fun `JAX reads Standard Military and PreCheck as no wait`() {
        val list = JaxParser.parse(htmlFixture("jax-html.html"))
        assertEquals(3, list.size)
        val byName = list.associateBy { it.name }
        assertEquals(0 to 0, byName.getValue("Standard").let { it.minMinutes to it.maxMinutes })
        assertEquals(CheckpointKind.SECURITY, byName.getValue("Standard").kind)
        assertEquals(CheckpointKind.SECURITY, byName.getValue("Military").kind)
        assertEquals(0 to 0, byName.getValue("Military").let { it.minMinutes to it.maxMinutes })
        val pre = byName.getValue("TSA PreCheck")
        assertEquals(CheckpointKind.SECURITY_PRECHECK, pre.kind)
        assertEquals(0 to 0, pre.minMinutes to pre.maxMinutes)
        assertTrue(list.all { it.status == CheckpointStatus.OPEN })
    }

    @Test fun `JAX reads minutes and closed and rejects garbage`() {
        val html = """<div class="checkpoint-container">""" +
            """<div class="label">Standard</div><div class="time"><span class="bold ml-1">5 min</span></div>""" +
            """<div class="label">TSA Pre</div><div class="time"><span class="bold ml-1">Closed</span></div></div>"""
        val list = JaxParser.parse(html)
        assertEquals(5, list.first { it.name == "Standard" }.minMinutes)
        assertEquals(CheckpointStatus.CLOSED, list.first { it.name == "TSA PreCheck" }.status)
        assertTrue(JaxParser.parse("<html>parking</html>").isEmpty())
        assertTrue(JaxParser.parse("").isEmpty())
    }

    @Test fun `OMA reads one range per concourse`() {
        val list = OmaParser.parse(htmlFixture("oma-html.html"))
        assertEquals(2, list.size)
        val byName = list.associateBy { it.name }
        assertEquals(0 to 5, byName.getValue("Concourse A (South)").let { it.minMinutes to it.maxMinutes })
        assertEquals(0 to 5, byName.getValue("Concourse B (North)").let { it.minMinutes to it.maxMinutes })
        assertTrue(list.all { it.kind == CheckpointKind.SECURITY && it.status == CheckpointStatus.OPEN })
    }

    @Test fun `OMA garbage is empty`() {
        assertTrue(OmaParser.parse("<html>hello</html>").isEmpty())
        assertTrue(OmaParser.parse("").isEmpty())
    }

    @Test fun `STL reads the single estimate range`() {
        val list = StlParser.parse(htmlFixture("stl-html.html"))
        assertEquals(1, list.size)
        val s = list.single()
        assertEquals("Security", s.name)
        assertEquals(CheckpointKind.SECURITY, s.kind)
        assertEquals(0 to 1, s.minMinutes to s.maxMinutes)
        assertEquals(CheckpointStatus.OPEN, s.status)
        assertEquals("Estimate", s.note)
    }

    @Test fun `STL garbage is empty`() {
        assertTrue(StlParser.parse("<html>no meter</html>").isEmpty())
        assertTrue(StlParser.parse("").isEmpty())
    }

    @Test fun `BLQ reads up to ten minutes`() {
        val list = BlqParser.parse(htmlFixture("blq-html.html"))
        assertEquals(1, list.size)
        val s = list.single()
        assertEquals("Security", s.name)
        assertEquals(CheckpointKind.SECURITY, s.kind)
        assertEquals(0 to 10, s.minMinutes to s.maxMinutes)
        assertEquals(CheckpointStatus.OPEN, s.status)
    }

    @Test fun `BLQ garbage is empty`() {
        assertTrue(BlqParser.parse("<html>departures</html>").isEmpty())
        assertTrue(BlqParser.parse("").isEmpty())
    }

    @Test fun `JAX closed lane does not steal the next lanes minutes`() {
        val html = """<div class="checkpoint-container"><div class="label">Standard</div><div class="time">Closed</div><div class="label">TSA PreCheck</div><div class="time"><span class="bold">5 mins</span></div></div>"""
        val list = JaxParser.parse(html)
        assertEquals(2, list.size)
        val std = list.first { it.name == "Standard" }
        assertEquals(CheckpointStatus.CLOSED, std.status)
        assertTrue(!std.hasMinutes)
        val pre = list.first { it.name == "TSA PreCheck" }
        assertEquals(CheckpointStatus.OPEN, pre.status)
        assertEquals(5 to 5, pre.minMinutes to pre.maxMinutes)
    }

    @Test fun `BLQ clock stamp is never a wait and minutes word is required`() {
        val closed = """<div class="waiting-time">Waiting time at security: Closed. Last update 14:30</div>"""
        assertTrue(BlqParser.parse(closed).isEmpty())
        val upTo = """<div class="waiting-time">Waiting time at security. Last update 14:30. Up to 5 Min.</div>"""
        val list = BlqParser.parse(upTo)
        assertEquals(1, list.size)
        assertEquals(0 to 5, list.single().minMinutes to list.single().maxMinutes)
    }

    @Test fun `STL single quoted aria label is read`() {
        val html = """<div role='meter' class='circle' aria-label='Wait time is approximately 15 minutes'></div>"""
        val list = StlParser.parse(html)
        assertEquals(1, list.size)
        assertEquals(15 to 15, list.single().minMinutes to list.single().maxMinutes)
    }

    @Test fun `STL range in aria label is read`() {
        val html = """<div role="meter" class="circle" aria-label="Wait time is approximately 0 - 15 minutes"></div>"""
        val list = StlParser.parse(html)
        assertEquals(1, list.size)
        assertEquals(0 to 15, list.single().minMinutes to list.single().maxMinutes)
    }

    @Test fun `STL skips an earlier non wait meter`() {
        val html = """<div role="meter" class="circle" aria-label="Parking 80%">80%</div><div role="meter" class="circle" aria-label="Wait time is approximately 15 minutes">15</div>"""
        val list = StlParser.parse(html)
        assertEquals(1, list.size)
        assertEquals(15 to 15, list.single().minMinutes to list.single().maxMinutes)
    }

    @Test fun `oversized and negative figures are never truncated waits`() {
        val sfo = """<table class="flysfo-checkpoints-table"><tbody><tr><td>Checkpoint A</td><td>1500 mins</td><td>2000 mins</td></tr></tbody></table>"""
        assertTrue(SfoParser.parse(sfo).isEmpty())
        val sfoInRange = """<table class="flysfo-checkpoints-table"><tbody><tr><td>Checkpoint A</td><td>1500 mins</td><td>1000 mins</td></tr></tbody></table>"""
        val inRange = SfoParser.parse(sfoInRange)
        assertEquals(1, inRange.size)
        assertEquals("Checkpoint A PreCheck", inRange.single().name)
        assertEquals(1000 to 1000, inRange.single().minMinutes to inRange.single().maxMinutes)
        val sfoNeg = """<table class="flysfo-checkpoints-table"><tbody><tr><td>Checkpoint A</td><td>-5 mins</td><td>-5 mins</td></tr></tbody></table>"""
        assertTrue(SfoParser.parse(sfoNeg).all { it.status == CheckpointStatus.UNKNOWN && !it.hasMinutes })
        val sfoHuge = """<table class="flysfo-checkpoints-table"><tbody><tr><td>Checkpoint A</td><td>99999999999999999999 mins</td><td>99999999999999999999 mins</td></tr></tbody></table>"""
        assertTrue(SfoParser.parse(sfoHuge).none { it.status == CheckpointStatus.OPEN })
        val oma = """<li class="tsa-wait-times-element_concourse-list_concourse-info"><span class="concourse-list_concourse-info_title">Concourse A (South)</span><span class="concourse-info_time">10-2000</span><span>minutes</span></li>"""
        assertTrue(OmaParser.parse("""<div class="tsa-wait-times-element">$oma</div>""").isEmpty())
        val stl = """<div role="meter" class="circle" aria-label="Wait time is approximately 10 minutes">10-2000</div>"""
        assertTrue(StlParser.parse(stl).isEmpty())
        val blq = """<div class="waiting-time">Waiting time at security. Last update 12:00. Up to 1500 Min.</div>"""
        assertTrue(BlqParser.parse(blq).isEmpty())
        val nrt = """{"securityDetails":[{"name":"A","location":{"terminalKey":"T1"},"congestion":{"text":"1500〜20分"}}]}"""
        assertTrue(NrtParser.parse(nrt).isEmpty())
    }

    @Test fun `NRT terminal wording is not duplicated in the name`() {
        val jp = """{"securityDetails":[{"name":"第1ターミナル A","location":{"terminalKey":"T1"},"congestion":{"text":"5〜10分"}}]}"""
        val a = NrtParser.parse(jp).single()
        assertEquals("Terminal 1 A", a.name)
        assertEquals(5 to 10, a.minMinutes to a.maxMinutes)
        val en = """{"securityDetails":[{"name":"Terminal 1 A","location":{"terminalKey":"T1"},"congestion":{"text":"5〜10分"}}]}"""
        assertEquals("Terminal 1 A", NrtParser.parse(en).single().name)
    }
}
