package app.vela.ui.map

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every name on the map stands upright, has an opaque halo and is large enough to read (SPEC 6.3, Names). Checks the
 * bundled style as [LabelPolicy] leaves it, and that no code of the app lays text flat or draws it smaller.
 */
class LabelPolicyTest {
    private fun file(rel: String): File =
        listOf("src/main/$rel", "app/src/main/$rel").map(::File).first { it.exists() }

    private val style: JSONObject by lazy { JSONObject(file("assets/styles/liberty-roboto.json").readText()) }

    private fun textLayers(): List<JSONObject> {
        val layers = style.getJSONArray("layers")
        return (0 until layers.length()).map { layers.getJSONObject(it) }
            .filter { it.optString("type") == "symbol" && (it.optJSONObject("layout")?.has("text-field") == true) }
    }

    /** What MapLibre renders when nothing overrides it: pitch 'auto' follows the rotation alignment,
     *  and rotation 'auto' is 'map' for line placement, viewport for points. */
    private fun rawPitchedToMap(l: JSONObject): Boolean {
        val lo = l.optJSONObject("layout") ?: return false
        val pitch = lo.optString("text-pitch-alignment", "auto")
        if (pitch == "map") return true
        if (pitch == "viewport") return false
        val rot = lo.optString("text-rotation-alignment", "auto")
        return rot == "map" || (rot == "auto" && lo.optString("symbol-placement", "point") == "line")
    }

    private fun haloOf(l: JSONObject): Float? = (l.optJSONObject("paint")?.opt("text-halo-width") as? Number)?.toFloat()

    @Test fun styleHasTextLayers() {
        assertTrue("style should carry text layers", textLayers().size > 15)
    }

    @Test fun everyTextLayerIsUprightCrispAndAboveTheSizeFloor_inTiltedViews() {
        val bad = ArrayList<String>()
        var pitchedBefore = 0
        for (l in textLayers()) {
            if (rawPitchedToMap(l)) pitchedBefore++
            val t = LabelPolicy.effective(l.getString("id"), l.optString("source-layer").ifEmpty { null }, haloOf(l), l.getJSONObject("layout").opt("text-size"),
                (l.getJSONObject("layout").opt("text-letter-spacing") as? Number)?.toFloat())
            bad += LabelPolicy.violations(t)
        }
        assertTrue("label policy violated:\n" + bad.joinToString("\n"), bad.isEmpty())
        // The policy is only meaningful because the raw style DOES pitch labels to the map (the street and river names).
        assertTrue("expected the raw style to pitch line labels to the map ($pitchedBefore)", pitchedBefore >= 4)
    }

    @Test fun lineLabelsFollowTheRoadWhileStandingUp() {
        // A line label is allowed to rotate with the road (rotation 'map'); policy pins pitch to the viewport.
        val streets = textLayers().filter { it.getString("id").startsWith("highway-name") }
        assertEquals(3, streets.size)
        streets.forEach { assertEquals("map", it.getJSONObject("layout").optString("text-rotation-alignment")) }
    }

    @Test fun noTwoTextLayersDrawTheSameNameTheSameWay() {
        // "doubled/ghost" check: two layers with the same source layer, placement and text field would print one name twice.
        val seen = HashMap<String, String>()
        for (l in textLayers()) {
            val lo = l.getJSONObject("layout")
            val key = listOf(l.optString("source-layer"), lo.optString("symbol-placement", "point"), lo.opt("text-field").toString(), l.optString("filter")).joinToString("|")
            val prev = seen.put(key, l.getString("id"))
            assertTrue("${l.getString("id")} duplicates ${prev}", prev == null)
        }
    }

    @Test fun runtimeCodeCannotPitchLabelsToTheMapOrShrinkThem() {
        val dir = file("java/app/vela")
        val problems = ArrayList<String>()
        dir.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "LabelPolicy.kt" }.forEach { f ->
            if (f.name == "RoadShields.kt") return@forEach // a number is fitted to its sign
            f.readLines().forEachIndexed { i, line ->
                val code = line.substringBefore("//")
                if (Regex("TEXT_PITCH_ALIGNMENT_MAP|textPitchAlignment\\(\"map\"\\)").containsMatchIn(code)) {
                    problems += "${f.name}:${i + 1} pitches text to the map"
                }
                val m = Regex("textSize\\(([^()]*(?:\\([^()]*\\)[^()]*)*)\\)").find(code)
                if (m != null && !m.groupValues[1].contains("Expression")) {
                    Regex("(\\d+(?:\\.\\d+)?)f").findAll(m.groupValues[1]).forEach { n ->
                        val v = n.groupValues[1].toFloat()
                        if (v < LabelPolicy.MIN_TEXT_SP) problems += "${f.name}:${i + 1} text size ${v} under the ${LabelPolicy.MIN_TEXT_SP} floor"
                    }
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun policyRunsLastOverEveryPalette() {
        // At the end of applyMapTheme, which the car's map runs too.
        val theme = file("java/app/vela/ui/map/VelaMapView.kt").readText().substringAfter("internal fun applyMapTheme(").substringBefore("\n}\n")
        assertTrue(theme.trimEnd().lines().last().trim().startsWith("LabelPolicy.apply(style"))
    }

    @Test fun sizeFloorRewritesZoomCurves() {
        val j = LabelPolicy.floorSizeJson("[\"interpolate\",[\"linear\"],[\"zoom\"],1,9,4,17]")
        val a = JSONArray(j)
        assertEquals(10.0, a.getDouble(4), 0.0)
        assertEquals(17.0, a.getDouble(6), 0.0)
        assertEquals(1.0, a.getDouble(3), 0.0) // zoom key untouched
        val s = JSONArray(LabelPolicy.floorSizeJson("[\"step\",[\"zoom\"],8,10,9.5]"))
        assertEquals(10.0, s.getDouble(2), 0.0)
        assertEquals("[\"get\",\"size\"]", LabelPolicy.floorSizeJson("[\"get\",\"size\"]"))
    }

    @Test fun theHaloIsTheLandColorOnBlackAndOnClassic() {
        assertEquals("#1B2026", LabelPolicy.haloInk(dark = true, classic = false, land = "#162640"))
        assertEquals("#FFFFFF", LabelPolicy.haloInk(dark = false, classic = false, land = "#F8F7F7"))
        assertEquals("#000000", LabelPolicy.haloInk(dark = true, classic = false, land = "#000000"))
        assertEquals("#2B2F36", LabelPolicy.haloInk(dark = true, classic = true, land = "#2B2F36"))
        assertTrue(LabelPolicy.HALO_DP in LabelPolicy.HALO_MIN..LabelPolicy.HALO_MAX)
    }

    @Test fun streetsTurnMediumAtOneZoomAndMainRoadsAreNeverSmaller() {
        val f = JSONArray(LabelPolicy.streetFontJson())
        assertEquals(LabelPolicy.FONT_REGULAR, f.getJSONArray(2).getJSONArray(1).getString(0))
        assertEquals(LabelPolicy.FONT_MEDIUM, f.getJSONArray(4).getJSONArray(1).getString(0))
        LabelPolicy.STREET_SIZE.forEach { (_, local, main) -> assertTrue(local >= LabelPolicy.MIN_TEXT_SP && main >= local) }
    }

    /** Up close only a street without cars is gray; an alley is, below that and by day only. */
    @Test fun onlyAStreetWithoutCarsIsGrayUpClose() {
        fun look(l: List<LabelPolicy.StreetLook>, z: Int) = l.last { it.zoom <= z }
        val day = LabelPolicy.STREET_LOOK_LIGHT; val night = LabelPolicy.STREET_LOOK_DARK
        assertEquals("#70757A", look(day, 15).lane); assertEquals("#70757A", look(day, 15).walk)
        assertEquals(look(day, 16).ink, look(day, 16).lane); assertEquals("#505E6C", look(day, 16).walk)
        for (z in 12..20) assertEquals(look(night, z).ink, look(night, z).lane)
        assertEquals("#C4CCD7", look(night, 15).walk); assertEquals("#9AA0A6", look(night, 16).walk)
    }

    /** By day a street name is slate on white and turns over to white on slate at zoom 17. */
    @Test fun streetNamesTurnOverUpClose() {
        val near = LabelPolicy.STREET_LOOK_LIGHT.last(); val before = LabelPolicy.STREET_LOOK_LIGHT.dropLast(1).last()
        assertEquals(17, near.zoom)
        assertEquals("#FFFFFF", near.ink); assertEquals("#4D5F77", near.halo); assertEquals("#505E6C", near.walk)
        assertEquals("#4D5D6F", before.ink); assertEquals("#FFFFFF", before.halo)
    }

    @Test fun haloClamp() {
        assertEquals(0f, LabelPolicy.clampHalo(0f), 0f)
        assertEquals(1f, LabelPolicy.clampHalo(0.5f), 0f)
        assertEquals(1.5f, LabelPolicy.clampHalo(1.9f), 0f)
        assertEquals(1.2f, LabelPolicy.clampHalo(1.2f), 0f)
    }

    @Test fun violationsCatchTheOldBlurryLayer() {
        val v = LabelPolicy.violations(LabelPolicy.Traits("river", pitchViewport = false, haloWidth = 1.5f, haloBlur = 0.5f, minSize = 9f))
        assertEquals(3, v.size)
        assertTrue(LabelPolicy.violations(LabelPolicy.Traits("river", true, 1.5f, 0f, 14f)).isEmpty())
    }

    @Test fun waterNamesAreBlueWithoutTracking() {
        // A creek's name keeps the wide halo and the spacing that break the line under it.
        val water = textLayers().filter { it.getString("id") != LabelPolicy.CREEK_LAYER }.filter { LabelPolicy.classOf(it.getString("id"), it.optString("source-layer").ifEmpty { null }) == LabelPolicy.Cls.WATER }
        assertTrue("expected the style's water label layers (${water.size})", water.size >= 2)
        for (l in water) {
            val lo = l.getJSONObject("layout")
            // the raw style spaces them out (the reason the policy must override it) and keeps the italic stack
            assertTrue("${l.getString("id")} should be italic in the style", lo.getJSONArray("text-font").getString(0).contains("Italic"))
            assertTrue("${l.getString("id")} raw style tracking", (lo.opt("text-letter-spacing") as Number).toFloat() > 0f)
            val t = LabelPolicy.effective(l.getString("id"), l.optString("source-layer"), haloOf(l), lo.opt("text-size"), (lo.opt("text-letter-spacing") as Number).toFloat())
            assertTrue(t.water)
            assertEquals(0f, t.letterSpacing, 0f)
        }
        assertEquals("#8AB4F8", LabelPolicy.waterInk(true))
        assertEquals("#0A8699", LabelPolicy.waterInk(false))
        // blue, not gray or white: blue channel leads by a clear margin in both themes
        for (hex in listOf(LabelPolicy.waterInk(true), LabelPolicy.waterInk(false))) {
            val c = hex.removePrefix("#").toInt(16)
            val r = c shr 16 and 255; val b = c and 255
            assertTrue("$hex is not blue", b - r > 60)
        }
        assertTrue(LabelPolicy.violations(LabelPolicy.Traits("water_name_line_label", true, 1.2f, 0f, 14f, water = true, letterSpacing = 0.2f)).size == 1)
        assertTrue(LabelPolicy.violations(LabelPolicy.Traits("water_name_line_label", true, 1.2f, 0f, 14f, water = true, letterSpacing = 0f)).isEmpty())
    }
}
