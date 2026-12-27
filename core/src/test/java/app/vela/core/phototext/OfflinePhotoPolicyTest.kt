package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflinePhotoPolicyTest {
    @Test fun sizeAndThreadsFollowTheMemoryTier() {
        assertEquals(1280, OfflinePhotoPolicy.longSide(lowRam = false, strong = false))
        assertEquals(1600, OfflinePhotoPolicy.longSide(lowRam = false, strong = true))
        assertEquals(960, OfflinePhotoPolicy.longSide(lowRam = true, strong = true))
        assertEquals(6, OfflinePhotoPolicy.threads(lowRam = false, cores = 8))
        assertEquals(4, OfflinePhotoPolicy.threads(lowRam = false, cores = 4))
        assertEquals(4, OfflinePhotoPolicy.threads(lowRam = true, cores = 8))
        assertEquals(1, OfflinePhotoPolicy.threads(lowRam = false, cores = 0))
    }

    @Test fun scriptOfOneLine() {
        assertEquals(OfflineScript.JAPANESE, OfflinePhotoPolicy.scriptOf("生ビール"))
        assertEquals(OfflineScript.JAPANESE, OfflinePhotoPolicy.scriptOf("ﾋﾞｰﾙ")) // half-width katakana
        assertEquals(OfflineScript.CHINESE, OfflinePhotoPolicy.scriptOf("緑茶"))
        assertEquals(OfflineScript.LATIN, OfflinePhotoPolicy.scriptOf("Café crème 4,50 €"))
        assertEquals(OfflineScript.CYRILLIC, OfflinePhotoPolicy.scriptOf("Привет"))
        assertEquals(OfflineScript.OTHER, OfflinePhotoPolicy.scriptOf("שלום"))
    }

    @Test fun kanaAnywhereMakesThePhotoJapanese() {
        // A Japanese menu is mostly kanji-only lines; one kana line decides it.
        assertEquals(OfflineScript.JAPANESE, OfflinePhotoPolicy.photoScript(listOf("緑茶", "米焼酎", "麦焼酎", "ウーロン茶", "500円")))
        assertEquals(OfflineScript.CHINESE, OfflinePhotoPolicy.photoScript(listOf("绿茶", "牛肉面", "35元")))
        assertEquals(OfflineScript.LATIN, OfflinePhotoPolicy.photoScript(listOf("Menu du jour", "Plat 12 €", "緑")))
    }

    @Test fun packChoiceByScriptAndTarget() {
        val ja = OfflinePhotoManifest.default.translators.single()
        val installed = listOf(ja)
        assertEquals(ja, OfflinePhotoPolicy.packFor(OfflineScript.JAPANESE, "en", installed))
        assertEquals(ja, OfflinePhotoPolicy.packFor(OfflineScript.JAPANESE, "en-US", installed))
        // Latin text has no pair installed: "no offline translation for this language".
        assertNull(OfflinePhotoPolicy.packFor(OfflineScript.LATIN, "en", installed))
        assertNull(OfflinePhotoPolicy.packFor(OfflineScript.CHINESE, "en", installed))
        assertNull(OfflinePhotoPolicy.packFor(OfflineScript.JAPANESE, "de", installed))
        assertNull(OfflinePhotoPolicy.packFor(OfflineScript.JAPANESE, "en", emptyList()))
    }
}

class OfflineParagraphsTest {
    /** A horizontal box at (x, y) of size w x h. */
    private fun line(text: String, x: Float, y: Float, w: Float, h: Float = 20f) =
        OfflineLine(text, floatArrayOf(x, y, x + w, y, x + w, y + h, x, y + h), 0.9f)

    @Test fun wrappedSentenceLinesJoin() {
        val a = line("営業時間は月曜日から金曜日まで", 10f, 10f, 300f)
        val b = line("午前十一時から午後九時までです。", 10f, 34f, 290f)
        assertEquals(listOf(listOf(0, 1)), OfflineParagraphs.group(listOf(a, b)))
        assertEquals("営業時間は月曜日から金曜日まで午前十一時から午後九時までです。", OfflineParagraphs.joinText(listOf(a.text, b.text)))
    }

    @Test fun shortMenuItemsStayApart() {
        val lines = listOf(line("生ビール", 10f, 10f, 80f), line("コーラ", 10f, 34f, 60f), line("ウーロン茶", 10f, 58f, 100f))
        assertEquals(listOf(listOf(0), listOf(1), listOf(2)), OfflineParagraphs.group(lines))
    }

    @Test fun sentenceEndPriceGapAndSizeBreakParagraphs() {
        // Ends a sentence.
        assertEquals(2, OfflineParagraphs.group(listOf(line("本日のおすすめは焼き魚定食です。", 10f, 10f, 300f), line("お一人様一品までのご注文になります", 10f, 34f, 300f))).size)
        // Ends in a price.
        assertEquals(2, OfflineParagraphs.group(listOf(line("特製ラーメン味玉入り大盛 1200円", 10f, 10f, 300f), line("つけ麺味玉入り大盛り特製版です", 10f, 34f, 300f))).size)
        // Too far below.
        assertEquals(2, OfflineParagraphs.group(listOf(line("営業時間は月曜日から金曜日まで", 10f, 10f, 300f), line("午前十一時から午後九時までです", 10f, 60f, 300f))).size)
        // A heading twice the height of the body.
        assertEquals(2, OfflineParagraphs.group(listOf(line("営業時間は月曜日から金曜日まで", 10f, 10f, 300f, 40f), line("午前十一時から午後九時までです", 10f, 54f, 300f))).size)
        // Short line above: not wrapped.
        assertEquals(2, OfflineParagraphs.group(listOf(line("営業時間は月曜日から金曜日まで", 10f, 10f, 120f), line("午前十一時から午後九時までです", 10f, 34f, 300f))).size)
    }

    @Test fun latinWrapsByWords() {
        val a = line("Our kitchen closes thirty minutes", 10f, 10f, 300f)
        val b = line("before the last order.", 10f, 34f, 200f)
        assertEquals(listOf(listOf(0, 1)), OfflineParagraphs.group(listOf(a, b)))
        assertEquals("Our kitchen closes thirty minutes before the last order.", OfflineParagraphs.joinText(listOf(a.text, b.text)))
        // Three words is a label, not a wrapped sentence.
        assertEquals(2, OfflineParagraphs.group(listOf(line("Draft beer small", 10f, 10f, 300f), line("Draft beer large", 10f, 34f, 300f))).size)
    }

    @Test fun groupsFollowReadingOrderNotInputOrder() {
        val a = line("営業時間は月曜日から金曜日まで", 10f, 10f, 300f)
        val b = line("午前十一時から午後九時までです。", 10f, 34f, 290f)
        assertEquals(listOf(listOf(1, 0)), OfflineParagraphs.group(listOf(b, a)))
    }

    @Test fun translationIsDealtBackByLength() {
        assertEquals(listOf("Fresh beer"), OfflineParagraphs.splitTranslation(" Fresh beer ", listOf("生ビール")))
        val parts = OfflineParagraphs.splitTranslation(
            "Open Monday to Friday from eleven in the morning to nine at night.",
            listOf("営業時間は月曜日から金曜日まで", "午前十一時から午後九時までです。"),
        )
        assertEquals(2, parts.size)
        assertEquals("Open Monday to Friday from eleven in the morning to nine at night.", parts.joinToString(" "))
        assertEquals(listOf("Open", "Monday", ""), OfflineParagraphs.splitTranslation("Open Monday", listOf("あいう", "えお", "か")))
        assertEquals(listOf("", ""), OfflineParagraphs.splitTranslation("  ", listOf("あ", "い")))
    }
}

class OfflineOcrMathTest {
    @Test fun dbFindsOneBoxOnASyntheticMap() {
        // 40 x 20 map with a 20 x 6 block of text probability at x 10..29, y 7..12.
        val w = 40; val h = 20
        val prob = FloatArray(w * h)
        for (y in 7..12) for (x in 10..29) prob[y * w + x] = 0.9f
        val boxes = OfflineOcrMath.dbBoxes(prob, w, h)
        assertEquals(1, boxes.size)
        val b = boxes.single()
        val minX = minOf(b[0], b[6]); val maxX = maxOf(b[2], b[4]); val minY = minOf(b[1], b[3]); val maxY = maxOf(b[5], b[7])
        // The unclip grows the box past the block on every side.
        org.junit.Assert.assertTrue(minX < 10f && maxX > 29f && minY < 7f && maxY > 12f)
        // tl, tr, br, bl order.
        org.junit.Assert.assertTrue(b[0] < b[2] && b[1] < b[7])
        // Scaled to image pixels.
        val scaled = OfflineOcrMath.dbBoxes(prob, w, h, sx = 2f, sy = 2f).single()
        assertEquals(b[2] * 2f, scaled[2], 1e-3f)
    }

    @Test fun dbDropsNoiseAndWeakRegions() {
        val w = 30; val h = 20
        val prob = FloatArray(w * h)
        prob[5 * w + 5] = 0.9f; prob[5 * w + 6] = 0.9f // 2 pixels: under the minimum component size
        for (y in 10..14) for (x in 5..24) prob[y * w + x] = 0.35f // above the threshold, under the box score
        assertEquals(0, OfflineOcrMath.dbBoxes(prob, w, h).size)
    }

    @Test fun blockySignStaysLevelThinTiltedLineStaysTilted() {
        val w = 120; val h = 80
        // A level 60 x 30 block with a few ragged corners (merged big letters): upright box.
        val sign = FloatArray(w * h)
        for (y in 20..49) for (x in 20..79) sign[y * w + x] = 0.9f
        for (y in 20..24) for (x in 20..27) sign[y * w + x] = 0f
        for (y in 45..49) for (x in 72..79) sign[y * w + x] = 0f
        val b = OfflineOcrMath.dbBoxes(sign, w, h).single()
        assertEquals(b[1], b[3], 1e-3f) // top edge level
        // A thin line rising 20 degrees: keeps its angle.
        val line = FloatArray(w * h)
        for (t in 0..70) for (k in 0..3) {
            val x = (20 + t * Math.cos(Math.toRadians(20.0))).toInt(); val y = (60 - t * Math.sin(Math.toRadians(20.0))).toInt() - k
            line[y * w + x] = 0.95f
        }
        val l = OfflineOcrMath.dbBoxes(line, w, h).single()
        val ang = Math.toDegrees(Math.atan2((l[3] - l[1]).toDouble(), (l[2] - l[0]).toDouble()))
        assertEquals(-20.0, ang, 4.0)
    }

    @Test fun minAreaRectOfATiltedBar() {
        // A 10 x 1 bar tilted 30 degrees: the long side comes back as the width, along the tilt.
        val pts = listOf(floatArrayOf(0f, 0f), floatArrayOf(8.66f, 5f), floatArrayOf(8.16f, 5.866f), floatArrayOf(-0.5f, 0.866f))
        val r = OfflineOcrMath.minAreaRect(pts)!!
        assertEquals(Math.PI / 6, r[4].toDouble(), 0.02)
        org.junit.Assert.assertTrue(r[2] > r[3])
    }

    @Test fun ctcDropsBlanksAndRepeats() {
        val dict = listOf("生", "ビ", "ー", "ル")
        // classes: 0 blank, 1..4 dict, 5 = past the dict (space)
        val steps = listOf(1, 1, 0, 2, 3, 3, 0, 4, 0, 0)
        val classes = 6
        val logits = FloatArray(steps.size * classes)
        steps.forEachIndexed { t, c -> logits[t * classes + c] = 0.8f; if (c != 0) logits[t * classes] = 0.1f }
        val (text, conf) = OfflineOcrMath.ctcDecode(logits, 0, steps.size, classes, dict)
        assertEquals("生ビール", text)
        assertEquals(0.8f, conf, 1e-6f)
        // A repeat separated by a blank is two characters; offset selects the strip in a batch.
        val two = FloatArray(2 * 3 * classes)
        listOf(1, 0, 1).forEachIndexed { t, c -> two[(3 + t) * classes + c] = 1f }
        assertEquals("生生", OfflineOcrMath.ctcDecode(two, 3 * classes, 3, classes, dict).first)
        assertEquals("" to 0f, OfflineOcrMath.ctcDecode(FloatArray(3 * classes), 0, 3, classes, dict))
    }

    @Test fun stripAndDetectionSizes() {
        assertEquals(480, OfflineOcrMath.stripWidth(200f, 20f))
        assertEquals(480, OfflineOcrMath.stripWidth(20f, 200f)) // vertical text is turned upright
        assertEquals(2560, OfflineOcrMath.stripWidth(10000f, 10f))
        assertEquals(listOf(1280, 960, 1280, 960), OfflineOcrMath.detInputSize(4000, 3000, 1280).toList())
        assertEquals(listOf(878, 1280, 864, 1280), OfflineOcrMath.detInputSize(1315, 1917, 1280).toList())
    }

    @Test fun mapsToThePhotoLineModel() {
        val l = OfflineLine("生ビール", floatArrayOf(100f, 50f, 300f, 50f, 300f, 90f, 100f, 90f), 0.9f)
        val p = OfflineOcrMath.toPhotoLine(l, "Draft beer", 1000, 500)
        assertEquals(0.2f, p.quad.centerX, 1e-5f)
        assertEquals(0.14f, p.quad.centerY, 1e-5f)
        assertEquals(0.2f, p.quad.width, 1e-5f)
        assertEquals(0.08f, p.quad.height, 1e-5f)
        assertEquals(0f, p.quad.angleDegrees, 1e-5f)
        assertEquals("生ビール", p.original); assertEquals("Draft beer", p.translated)
        assertEquals(PhotoTextAlignment.LEFT, p.alignment)
        assertNull(p.sampledBackgroundArgb)
        // Tilted 10 degrees clockwise (y down): positive angle, as the reader reports it.
        val c = Math.cos(Math.toRadians(10.0)).toFloat() * 100f; val s = Math.sin(Math.toRadians(10.0)).toFloat() * 100f
        val tilted = OfflineLine("x", floatArrayOf(0f, 0f, c, s, c, s + 20f, 0f, 20f), 0.9f)
        assertEquals(10f, OfflineOcrMath.toPhotoLine(tilted, "x", 1000, 1000).quad.angleDegrees, 0.01f)
        // A tall box keeps its upright frame.
        val vertical = OfflineLine("縦書き", floatArrayOf(10f, 10f, 40f, 10f, 40f, 210f, 10f, 210f), 0.9f)
        val v = OfflineOcrMath.toPhotoLine(vertical, "Vertical", 100, 400)
        assertEquals(0f, v.quad.angleDegrees, 0f)
        assertEquals(0.3f, v.quad.width, 1e-5f); assertEquals(0.5f, v.quad.height, 1e-5f)
    }

    @Test fun readingOrderIsRowsThenLeftToRight() {
        fun box(t: String, x: Float, y: Float) = OfflineLine(t, floatArrayOf(x, y, x + 50f, y, x + 50f, y + 20f, x, y + 20f), 0.9f)
        val out = OfflineOcrMath.readingOrder(listOf(box("c", 0f, 60f), box("b", 200f, 2f), box("a", 0f, 0f)))
        assertEquals(listOf("a", "b", "c"), out.map { it.text })
    }
}
