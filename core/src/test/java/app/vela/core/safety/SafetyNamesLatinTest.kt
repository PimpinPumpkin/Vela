package app.vela.core.safety

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No safety area name shown on screen is in a non-Latin script, and Japanese names are plain Hepburn. Every bundled table is read;
 * the only non-Latin text allowed is the official native name a bake keeps as a never-shown field (area-table row field 8 and later,
 * the Tokyo block row's fourth field) and the keys a point query returns (Taiwan's township key).
 */
class SafetyNamesLatinTest {
    private val dir: File = File(SafetyNamesLatinTest::class.java.getResource("/app/vela/core/safety/country_centers.json")!!.toURI()).parentFile

    private fun tables(): List<File> = dir.walkTopDown().filter { it.isFile && (it.extension == "json" || it.extension == "tsv") }.toList()

    /** Every string that can reach the screen: all strings of the file, but not the native-name field of a table row nor any object key. */
    private fun shownStrings(e: JsonElement, out: MutableList<String>) {
        when (e) {
            is JsonPrimitive -> if (e.isString) out += e.content
            is JsonArray -> e.forEach { shownStrings(it, out) }
            is JsonObject -> e.forEach { (k, v) ->
                if (k == "u" && v is JsonObject) v.values.forEach { row -> shownRow(row, out) } else shownStrings(v, out)
            }
        }
    }

    /** Tokyo block rows carry the Japanese name as their 4th field; the other area tables (7 count fields) as their 8th. */
    private fun shownRow(row: JsonElement, out: MutableList<String>) {
        if (row !is JsonArray) return shownStrings(row, out)
        val native = when (row.size) { 4 -> 3; 8 -> 7; else -> -1 }
        row.forEachIndexed { i, x -> if (i != native) shownStrings(x, out) }
    }

    @Test fun `every bundled safety table has Latin display names only`() {
        val files = tables()
        assertTrue("tables found: ${files.size}", files.size > 40)
        val bad = ArrayList<String>()
        for (f in files) {
            if (f.extension == "tsv") {
                f.readLines().filter { AdminNames.hasNonLatinLetter(it) }.take(3).forEach { bad += "${f.name}: $it" }
                continue
            }
            val strings = ArrayList<String>()
            shownStrings(Json.parseToJsonElement(f.readText()), strings)
            strings.filter { AdminNames.hasNonLatinLetter(it) }.take(3).forEach { bad += "${f.name}: $it" }
        }
        assertTrue("non-Latin names on screen: $bad", bad.isEmpty())
    }

    @Test fun `no bundled table spells a Japanese long vowel as letters`() {
        for (name in listOf("jp_tokyo_chome.json", "jp_prefectures.json")) {
            val u = (Json.parseToJsonElement(File(dir, name).readText()) as JsonObject)["u"] as JsonObject
            val shown = u.values.map { ((it as JsonArray)[0] as JsonPrimitive).content }
            val bad = shown.filter { Regex("(?i)(ou|oo|uu)").containsMatchIn(it.substringBefore(",")) }
            assertTrue("$name long-vowel letters: ${bad.take(5)}", bad.isEmpty())
        }
    }

    @Test fun `the Seoul district reads in Latin and the Tokyo blocks in plain Hepburn`() {
        val kr = AreaTables.load("kr_districts.json")
        assertEquals("Songpa-gu, Seoul", kr.rows["11240"]!!.name)
        assertEquals("Haeundae-gu, Busan", kr.rows["21090"]!!.name)
        assertEquals("Suwon-si, Gyeonggi-do", kr.rows["31010"]!!.name)
        val tw = AreaTables.load("tw_townships.json")
        assertEquals("Xinyi District, Taipei City", tw.rows["臺北市信義區"]!!.name)
        val tokyo = FineTables.load(FineLevels.TOKYO_RESOURCE)
        assertTrue(tokyo.units.any { it.name == "Kasugacho 3-chome, Nerima" })
        assertTrue(tokyo.units.any { it.name.endsWith(", Taito") })
        assertTrue(tokyo.units.any { it.name.endsWith(", Koto") })
        assertFalse(tokyo.units.any { it.name.contains("chou", ignoreCase = true) || it.name.endsWith("Taitou") })
    }

    @Test fun `the display seam never lets another script through`() {
        assertTrue(AdminNames.hasNonLatinLetter("서울 송파구"))
        assertTrue(AdminNames.hasNonLatinLetter("千代田区"))
        assertTrue(AdminNames.hasNonLatinLetter("Москва"))
        assertTrue(AdminNames.hasNonLatinLetter("Αθήνα"))
        assertTrue(AdminNames.hasNonLatinLetter("תל אביב"))
        assertFalse(AdminNames.hasNonLatinLetter("Valparaíso"))
        assertFalse(AdminNames.hasNonLatinLetter("São Paulo, København, Łódź, Göteborg"))
        assertFalse(AdminNames.hasNonLatinLetter("Kasugacho 3-chome, Nerima"))
        assertEquals("Seoul", AdminNames.display("서울 송파구", "Seoul"))
        assertEquals("", AdminNames.display("서울 송파구", null))
        assertEquals("Songpa-gu, Seoul", AdminNames.display("Songpa-gu, Seoul", "Seoul"))
        assertEquals("Taito", AdminNames.plainHepburn("Taitō"))
        assertEquals("Ota", AdminNames.plainHepburn("Ōta"))
        // a macron is part of a Maori name: only the Japanese path strips it
        assertEquals("Ōtara", AdminNames.display("Ōtara", null))
    }
}
