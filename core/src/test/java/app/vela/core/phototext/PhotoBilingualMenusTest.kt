package app.vela.core.phototext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lines of four made-up menus with their languages, translations and boxes, each line its own paragraph. */
class PhotoBilingualMenusTest {
    private class R(val text: String, val lang: String, val tr: String, val l: Float, val t: Float, val r: Float, val b: Float)

    private val seoul = listOf(
        R("OUR MENU 메뉴", "ko", "OUR MENU menu", 0.33053246f, 0.03599847f, 0.7212888f, 0.07099847f),
        R("김치찌개", "ko", "kimchi soup", 0.07562632f, 0.1280115f, 0.242293f, 0.15701148f),
        R("Kimchi Jjigae", "", "", 0.074215956f, 0.16406533f, 0.25208712f, 0.18306533f),
        R("8500 won", "", "", 0.7534763f, 0.13311964f, 0.8949329f, 0.14811963f),
        R("순두부찌개", "ko", "Soft tofu stew", 0.0756293f, 0.23600346f, 0.28151166f, 0.26500344f),
        R("Sundubu Jjigae", "", "", 0.07702697f, 0.2720205f, 0.27590653f, 0.29102048f),
        R("9000 won", "", "", 0.7534642f, 0.23916924f, 0.8977219f, 0.25516924f),
        R("떡볶이", "ko", "tteokbokki", 0.07703026f, 0.3430012f, 0.19607787f, 0.37100118f),
        R("Tteokbokki", "", "", 0.07422949f, 0.379001f, 0.21428552f, 0.39400098f),
        R("9500 won", "", "", 0.7534441f, 0.34521985f, 0.890699f, 0.36321986f),
        R("비빔밥", "ko", "Bibimbap", 0.077011086f, 0.45104787f, 0.20586264f, 0.47804788f),
        R("Bibimbap", "", "", 0.07137095f, 0.48517665f, 0.19882193f, 0.50617665f),
        R("10000 won", "", "", 0.7548862f, 0.4540834f, 0.91174895f, 0.4690834f),
        R("불고기", "ko", "Bulgogi", 0.07421772f, 0.556025f, 0.19746701f, 0.586025f),
        R("Bulgogi", "", "", 0.0727976f, 0.5930818f, 0.1750385f, 0.61308175f),
        R("10500 won", "", "", 0.75487393f, 0.5601389f, 0.91173667f, 0.5761389f),
        R("해물파전", "ko", "Seafood and green onion pancake", 0.07562973f, 0.6640015f, 0.2422964f, 0.6920015f),
        R("Haemul Pajeon", "", "", 0.07281921f, 0.7000527f, 0.27169877f, 0.71905273f),
        R("11000 won", "", "", 0.7548745f, 0.66814494f, 0.91173726f, 0.6831449f),
        R("냉면", "ko", "cold noodles", 0.0742192f, 0.77101725f, 0.16105394f, 0.7980172f),
        R("Naengmyeon", "", "", 0.07135058f, 0.8073474f, 0.24922174f, 0.8273474f),
        R("11500 won", "", "", 0.7548987f, 0.7750163f, 0.91176146f, 0.79101634f),
        R("삼겹살", "ko", "pork belly", 0.072781466f, 0.87811494f, 0.20583469f, 0.90611494f),
        R("Pork Belly", "", "", 0.0727684f, 0.91623294f, 0.21002331f, 0.93423295f),
        R("12000 won", "", "", 0.75489664f, 0.8830276f, 0.9075577f, 0.8980276f),
    )

    private val tokyo = listOf(
        R("お品書き", "ja", "menu", 0.37817496f, 0.029929817f, 0.58685845f, 0.065929815f),
        R("焼き鳥盛り合わせ", "ja", "Yakitori Moriawase (Assorted", 0.070051774f, 0.12086305f, 0.38517785f, 0.14886305f),
        R("Yakitori moriawase", "ja", "Grilled Chicken Skewers)", 0.06302745f, 0.158985f, 0.2871171f, 0.175985f),
        R("50 yen", "", "", 0.38517705f, 0.12096105f, 0.4748129f, 0.14796105f),
        R("生ビール", "ja", "draft beer", 0.5476225f, 0.12198864f, 0.7072864f, 0.14698865f),
        R("350 yen", "", "", 0.841682f, 0.12415309f, 0.9579285f, 0.14515309f),
        R("冷やしトマト", "ja", "chilled tomatoes", 0.065825425f, 0.26700428f, 0.30111954f, 0.29200426f),
        R("450 yen", "", "", 0.35994303f, 0.26700255f, 0.47759008f, 0.28900257f),
        R("焼きおにぎり", "ja", "grilled rice balls", 0.5476189f, 0.2650004f, 0.78011197f, 0.2920004f),
        R("450 yen", "", "", 0.8417343f, 0.26700673f, 0.95938134f, 0.28800675f),
        R("だし巻き玉子", "ja", "Dashimaki tamago", 0.07002512f, 0.41001457f, 0.3067198f, 0.43401456f),
        R("Dashimaki tamago", "ja", "", 0.064419664f, 0.44803992f, 0.28290707f, 0.46503994f),
        R("550 yen", "", "", 0.36274055f, 0.4100128f, 0.47898707f, 0.43101284f),
        R("緑茶ハイ", "ja", "Green tea", 0.5462169f, 0.40900484f, 0.70448023f, 0.43500486f),
        R("Ryokucha hai", "ja", "highball (Ryokucha hai)", 0.54201645f, 0.44700152f, 0.7044814f, 0.46500152f),
        R("550 yen", "", "", 0.8445232f, 0.41004005f, 0.9579686f, 0.43104008f),
        R("枝豆", "ja", "Edamame", 0.06582734f, 0.55099845f, 0.14986096f, 0.5779984f),
        R("650 yen", "", "", 0.3613438f, 0.5520021f, 0.48319256f, 0.5730021f),
        R("鶏皮ポン酢", "ja", "chicken skin ponzu sauce", 0.54901505f, 0.5510167f, 0.7492951f, 0.5790167f),
        R("650 yen", "", "", 0.8417361f, 0.5530018f, 0.9607837f, 0.57400185f),
        R("唐揚げ定食", "ja", "Karaage Teishoku", 0.06583171f, 0.69198006f, 0.26891294f, 0.71998006f),
        R("Karaage teishoku", "ja", "(Fried Chicken Set Meal)", 0.064425446f, 0.73300195f, 0.26610613f, 0.7500019f),
        R("750 yen", "", "", 0.36134154f, 0.6950085f, 0.4789886f, 0.71600854f),
        R("豚バラ串", "ja", "Pork belly", 0.5448184f, 0.6929986f, 0.7044823f, 0.7209986f),
        R("Butabara kushi", "ja", "skewers (Butabara kushi)", 0.5434167f, 0.73200405f, 0.71708614f, 0.74700403f),
        R("750 yen", "", "", 0.84173125f, 0.6950155f, 0.9579777f, 0.7160155f),
    )

    private val taipei = listOf(
        R("菜單 Menu", "zh-Hant", "Menu", 0.29688576f, 0.038130827f, 0.56999505f, 0.07313082f),
        R("Braised Pork Rice", "", "", 0.054621547f, 0.12500258f, 0.31652632f, 0.14100258f),
        R("滷肉飯", "zh-Hant", "Braised Rice with Pork and Soy Sauce", 0.05462281f, 0.15599781f, 0.1568637f, 0.17899781f),
        R("蔥油餅", "zh-Hant", "Scallion pancake", 0.5545826f, 0.14209093f, 0.6778319f, 0.16909094f),
        R("Beef Noodle Soup", "", "", 0.05462058f, 0.23300846f, 0.31932646f, 0.25300846f),
        R("豆花", "zh-CN", "Douhua", 0.55462223f, 0.22899933f, 0.63865584f, 0.25399932f),
        R("牛肉麵", "zh-Hant", "Beef noodles", 0.057422895f, 0.2640002f, 0.152661f, 0.2840002f),
        R("Oyster Omelette", "", "", 0.056021906f, 0.33900288f, 0.29411715f, 0.3600029f),
        R("蚵仔煎", "zh-CN", "Oyster Omelette", 0.056021873f, 0.37100127f, 0.1540611f, 0.3920013f),
        R("鹹酥雞", "zh-Hant", "Salty Crispy Chicken", 0.55602175f, 0.3150016f, 0.67647f, 0.34000158f),
        R("地瓜球", "zh-CN", "sweet potato balls", 0.5574295f, 0.40098393f, 0.6778777f, 0.4259839f),
        R("Bubble Milk Tea", "", "", 0.053220354f, 0.44600666f, 0.28851447f, 0.46300668f),
        R("珍珠奶茶", "zh-CN", "Pearl milk tea", 0.056022227f, 0.47900063f, 0.18627433f, 0.4990006f),
        R("芋圓冰", "zh-Hant", "Taro ball ice", 0.5560223f, 0.4860004f, 0.6792716f, 0.5110004f),
        R("牛肉麵", "zh-Hant", "Beef noodles", 0.05742261f, 0.57700086f, 0.14845903f, 0.5960009f),
        R("Niu Rou Mian", "", "", 0.056021877f, 0.60500306f, 0.2282908f, 0.62000304f),
        R("滷肉飯 Lu Rou Fan", "zh-Hant", "Lu Rou Fan (braised pork rice)", 0.056021735f, 0.6610039f, 0.3109237f, 0.68300384f),
    )

    private val paris = listOf(
        R("La Carte", "fr", "The Menu", 0.29972178f, 0.035991855f, 0.537817f, 0.06399186f),
        R("Soupe à l'oignon gratinée", "fr", "French Onion Soup", 0.0672293f, 0.14498204f, 0.40336376f, 0.16798204f),
        R("Salade de chèvre chaud", "fr", "Warm Goat Cheese Salad", 0.5406158f, 0.1460034f, 0.84733856f, 0.16300339f),
        R("9 €", "", "", 0.06172075f, 0.25386152f, 0.11494204f, 0.2728615f),
        R("12 €", "", "", 0.53361505f, 0.25399673f, 0.5966403f, 0.2699967f),
        R("Terrine de campagne", "fr", "Country Terrine", 0.06720829f, 0.35312116f, 0.35012147f, 0.37512118f),
        R("Escargots de Bourgogne", "fr", "Burgundy Snails", 0.5336f, 0.35310474f, 0.85712945f, 0.37410477f),
        R("11 €", "", "", 0.06442735f, 0.46099705f, 0.12325088f, 0.47699702f),
        R("14 €", "", "", 0.53222054f, 0.46098652f, 0.59804684f, 0.47998652f),
        R("Confit de canard maison", "fr", "Homemade Duck Confit", 0.06722665f, 0.5600025f, 0.39215663f, 0.57600254f),
        R("Filet de bœuf sauce poivre", "fr", "Beef Fillet with Pepper Sauce", 0.5364113f, 0.5610275f, 0.8865514f, 0.58202755f),
        R("22 €", "", "", 0.064426884f, 0.6689975f, 0.13025323f, 0.6839975f),
        R("28 €", "", "", 0.5350154f, 0.668997f, 0.6008417f, 0.683997f),
        R("Tarte Tatin et crème", "fr", "Tarte Tatin with Cream", 0.068626866f, 0.768005f, 0.33893502f, 0.78400505f),
        R("Mousse au chocolat noir", "fr", "Dark Chocolate Mousse", 0.53501457f, 0.7669941f, 0.8613451f, 0.7839941f),
        R("8 €", "", "", 0.06582584f, 0.87700087f, 0.11484545f, 0.8910009f),
        R("7€", "", "", 0.53647166f, 0.8759249f, 0.5826902f, 0.8939249f),
    )

    private fun page(rows: List<R>, src: String) = PhotoText(
        rows.map { PhotoLine(PhotoQuad((it.l + it.r) / 2f, (it.t + it.b) / 2f, it.r - it.l, it.b - it.t, 0f), it.text, it.tr, 0xFF000000L, 0xFFFFFFFFL, PhotoTextAlignment.LEFT, paragraph = -1, sourceLanguage = it.lang) },
        src, "en",
    )

    private fun run(rows: List<R>, src: String) = PhotoBilingual.apply(page(rows, src), "en", 1000f / 1400f)
    private fun translated(o: PhotoBilingual.Outcome) = o.text.lines.filter { it.translated.isNotBlank() }.map { it.original }

    @Test
    fun seoulEveryHangulNameWithOnlyItsRomanizationIsTranslated() {
        val o = run(seoul, "ko")
        val hangul = seoul.map { it.text }.filter { n -> n.any { it.code in 0xAC00..0xD7AF } && n != "OUR MENU 메뉴" }
        assertEquals(8, hangul.size)
        // seven names are drawn (a result that is the dish's own romanization, "tteokbokki", is drawn too)
        val shown = translated(o)
        for (n in hangul.filter { it != "삼겹살" }) assertTrue("$n not translated: $shown", n in shown)
        assertEquals(0, o.romanized)
        assertEquals(1, o.skippedBilingual) // "Pork Belly" under the pork belly is real English
    }

    @Test
    fun tokyoTheFirstNameWithItsRomajiUnderItIsTranslated() {
        val o = run(tokyo, "ja")
        assertTrue(translated(o).toString(), "焼き鳥盛り合わせ" in translated(o))
        assertTrue("生ビール" in translated(o)) // "50 yen" beside it is a price
    }

    @Test
    fun taipeiAndParisKeepTheirRoundTwoCounts() {
        val t = run(taipei, "zh")
        assertEquals(4, t.skippedBilingual); assertEquals(6, t.translated)
        val p = run(paris, "fr")
        assertEquals(0, p.skippedBilingual); assertEquals(9, p.translated)
    }
}
