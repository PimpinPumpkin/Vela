package app.vela.core.data.google.parse

import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Trips where several lines make one ride. The badge rows are Google's own, as captured. */
class TransitChoicesTest {
    private fun row(raw: String) = Json.parseToJsonElement(raw)
    private fun icon(file: String) = """[4,null,[3,"$file",null,"x",[["${at(file)}",1,[44,44],null,0]]]]"""
    private fun at(file: String) = "//maps.gstatic.com/mapfiles/transit/iw2/svg/${file.removeSuffix(".png")}.svg"
    private fun sign(file: String) = "https:" + at(file)
    private val walk = """[1,null,[3,"walk.png",null,"Walk",null,"4"]]"""
    private fun ride(name: String, mode: TransitMode = TransitMode.TRAIN) = TransitStep(mode = mode, line = TransitLine(name, mode))

    // Munich: the icon is sent once, for five lines.
    private val munich = row(
        """[${icon("de-sbahn.png")},[5,["S5",1,"#005293","#ffffff"]],[10],[5,["S1",1,"#1eb5e8","#ffffff"]],[10],[5,["S2",1,"#76b82a","#ffffff"]],[10],[5,["S6",1,"#00965e","#ffffff"]],[10],[5,["S8",1,"#ffffff","#f2c200"]],[9],$walk]""",
    )

    @Test fun `every line keeps its own color`() {
        val line = TransitParser.ridesOnBadges(munich, listOf(ride("S5")))!!.single()
        assertEquals("S5 / S1 / S2 / S6 / S8", line.name)
        assertEquals("the ridden line's", "#005293", line.colorHex)
        assertEquals(listOf("#005293", "#1eb5e8", "#76b82a", "#00965e", "#ffffff"), line.choices.map { it.colorHex })
        assertEquals(setOf(sign("de-sbahn.png")), line.choices.map { it.networkIcon }.toSet())
        assertEquals(setOf(TransitMode.TRAIN), line.choices.map { it.mode }.toSet())
    }

    // Hamburg: three kinds of train for one ride.
    @Test fun `each line takes the icon before it`() {
        val hamburg = row(
            """[$walk,[9],${icon("de-db.png")},[5,["ICE 1284",1,"#f01414","#ffffff"]],[10],${icon("de-sbahn.png")},[5,["S2",1,"#b62750","#ffffff"]],[10],${icon("rail2.png")},[5,["ICE 106",1,"#ffffff"]]]""",
        )
        val line = TransitParser.ridesOnBadges(hamburg, listOf(ride("ICE 1284")))!!.single()
        assertEquals("a generic train has no sign", listOf(sign("de-db.png"), sign("de-sbahn.png"), null), line.choices.map { it.networkIcon })
        assertEquals(setOf(TransitMode.TRAIN), line.choices.map { it.mode }.toSet())
    }

    // Vienna: a tram, then one of three trains, then the U-Bahn.
    @Test fun `a change of vehicle starts the next ride`() {
        val vienna = row(
            """[${icon("tram2.png")},[5,["O",1,"#c00808","#ffffff"]],[9],${icon("rail2.png")},[5,["S 3",1,"#46b04c","#000000"]],[10],[5,["S 1",1,"#b62841","#ffffff"]],[9],${icon("at-wiener-linien-metro.png")},[5,["U6",1,"#986a39","#ffffff"]]]""",
        )
        val lines = TransitParser.ridesOnBadges(vienna, listOf(ride("O", TransitMode.TRAM), ride("S 3"), ride("U6", TransitMode.SUBWAY)))!!
        assertEquals(listOf("O", "S 3 / S 1", "U6"), lines.map { it.name })
        assertEquals(listOf(TransitMode.TRAM, TransitMode.TRAIN, TransitMode.SUBWAY), lines.map { it.mode })
        assertEquals(sign("at-wiener-linien-metro.png"), lines[2].networkIcon)
        assertEquals(emptyList<TransitLine>(), lines[0].choices)
    }

    // New York: each line is its operator's bullet, and only the leg names the vehicle.
    @Test fun `bullet lines are choices too`() {
        val nyc = row("[" + listOf("A", "C", "E").joinToString(",[10],") { icon("us-ny-mta/$it.png").replaceFirst("[4", "[5") } + "]")
        val line = TransitParser.ridesOnBadges(nyc, listOf(ride("A", TransitMode.SUBWAY)))!!.single()
        assertEquals(listOf("A", "C", "E"), line.choices.map { it.name })
        assertEquals(setOf(TransitMode.SUBWAY), line.choices.map { it.mode }.toSet())
        assertEquals(listOf("A", "C", "E").map { sign("us-ny-mta/$it.png") }, line.choices.map { it.lineIcon })
    }

    // Tokyo: the line's sign, then its name.
    @Test fun `an icon with a name after it is that line's sign`() {
        val tokyo = row("""[${icon("jp2ltr/JC.png").replaceFirst("[4", "[5")},[5,["Chuo Line",1,"#f25210","#000000"]],[9],$walk]""")
        val line = TransitParser.ridesOnBadges(tokyo, listOf(ride("Chuo Line")))!!.single()
        assertEquals(null, line.lineIcon)
        assertEquals("#f25210", line.colorHex)
        assertEquals(TransitMode.TRAIN, line.mode)
    }

    @Test fun `only Google's static host is ever loaded`() {
        val odd = row("""[[4,null,[3,"de-sbahn.png",null,"x",[["//example.com/de-sbahn.svg",1]]]],[5,["S1",1,"#111111"]]]""")
        assertNull(TransitParser.badgeRides(odd)!!.single().single().networkIcon)
    }

    @Test fun `a row that does not line up with the rides is left to the older reading`() {
        assertNull(TransitParser.ridesOnBadges(munich, listOf(ride("S5"), ride("U6"))))
        assertNull(TransitParser.ridesOnBadges(munich, listOf(ride("U6"))))
        assertNull(TransitParser.badgeRides(row("""[["S5",1,"#005293"]]""")))
    }

    @Test fun `a network's own icon is a ride, not the walk beside it`() {
        fun mode(file: String) = TransitParser.guessModeForTest(row("""[$walk,[9],${icon(file)}]"""))
        assertEquals(TransitMode.TRAIN, mode("de-sbahn.png"))
        assertEquals(TransitMode.TRAIN, mode("de-db.png"))
        for (f in listOf("de-metro.png", "at-wiener-linien-metro.png", "fr-paris-metro.png", "uk-london-underground.png", "us-sf-bart.png")) {
            assertEquals(f, TransitMode.SUBWAY, mode(f))
        }
        assertEquals("an icon nobody can classify", TransitMode.GENERIC, mode("xx-cable.png"))
    }
}
