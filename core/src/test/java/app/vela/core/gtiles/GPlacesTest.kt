package app.vela.core.gtiles

import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.PlaceById
import app.vela.core.data.google.parse.PopularTimesParser
import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [GPlaces] on tiles the test writes itself ([TileWriter]). */
class GPlacesTest {
    private val davis = TileWriter(15, 5302, 12577, extent = 4096)
        .name(0, 2123, 2185, 3178, 3223, 3224, 3233, 3787, at = intArrayOf(500, 900), first = listOf("" to 40), second = listOf("University" to 9, "Airport" to 9, "\u7a7a\u6e2f" to 11), rank = 21000, style = 9000, id = "0x1:0x1")
        .name(0, 581, 1805, 1811, 1817, at = intArrayOf(2000, 2000), first = listOf("Davis" to 5), rank = 19000, id = "0x1:0x2")
        .name(0, 581, 1805, 1832, at = intArrayOf(2100, 2500), first = listOf("CENTRAL DAVIS" to 6), rank = 9000, plain = "Central Davis")
        .name(0, 581, 1853, 1856, 1962, at = intArrayOf(2500, 2500), first = listOf("" to 41), second = listOf("Davis Station" to 9), rank = 15000, id = "0x1:0x3")
        .name(0, 2123, 2185, 3178, 3180, 3208, 3210, at = intArrayOf(300, 300), first = listOf("" to 42), rank = 12000, id = "0x1:0x4", hidden = "School of Law")
        .name(0, 2123, 2185, 3060, 3062, at = intArrayOf(700, 700), first = listOf("Central Park" to 9), rank = 8000, id = "0x1:0x5")
        .name(at = intArrayOf(900, 100), first = listOf("Putah Creek" to 19550), rank = 5000)
        .name(0, 2123, 2185, 3111, 3118, at = intArrayOf(4200, 10), first = listOf("" to 43), second = listOf("Over the border" to 9), rank = 12000, id = "0x1:0x6")
        .name(1700, path = intArrayOf(0, 0, 100, 0), first = listOf("F St" to 2))
    private val places = GPlaces.of(davis.tile())

    @Test fun `places, towns, neighborhoods, stations, parks and waters are told apart, the first placed first`() {
        assertEquals(
            listOf(GNameKind.PLACE to "airport", GNameKind.CITY to "", GNameKind.STATION to "train", GNameKind.PLACE to "edu", GNameKind.HOOD to "", GNameKind.AREA to "green", GNameKind.WATER to ""),
            places.map { it.kind to it.look },
        )
        val airport = places.first()
        assertEquals("University Airport", airport.title); assertEquals(listOf("University", "Airport"), airport.lines)
        assertEquals("the local script stands apart", listOf("\u7a7a\u6e2f"), airport.local)
        assertEquals("0x1:0x1", airport.id); assertEquals(4, places[1].size)
        assertEquals("drawn in capitals, named as spelled", "Central Davis", places[4].title)
        assertEquals("known two levels further out already", 9000 - 512 * 16, airport.score)
        assertEquals(38.55, airport.lat, 0.05); assertEquals(-121.75, airport.lng, 0.05)
    }

    /** The pictures before a station's name, in their order; a picture nobody has met is left out, and a row without the station's own kind is not believed. */
    @Test fun `a station wears the marks of its operators in one row`() {
        fun look(kind: Int, vararg icons: Int) = GPlaces.of(TileWriter(15, 5302, 12577, extent = 4096).name(0, 581, 1853, 1856, kind, at = intArrayOf(9, 9),
            first = icons.map { "" to it }, second = listOf("Cross" to 9), rank = 9, id = "0x1:0x9").tile()).single().look
        assertEquals("mark-rail+train+mark-underground", look(1953, 5367, 2158, 2163))
        assertEquals("mark-rail+mark-underground", look(1953, 5367, 77, 5349))
        assertEquals("mark-jr", look(2002, 5341)); assertEquals("train", look(1962, 41))
        assertEquals("the numbers have moved", "mark-underground", look(1953, 5341, 2218))
    }

    @Test fun `a national capital's name is marked`() {
        val tile = TileWriter(6, 10, 24, extent = 4096)
            .name(0, 581, 1805, 1811, 1812, at = intArrayOf(100, 100), first = listOf("Capital" to 5), rank = 19000, id = "0x4:0x1")
            .name(0, 581, 1805, 1811, 1815, at = intArrayOf(900, 900), first = listOf("Other" to 5), rank = 18000, id = "0x4:0x2")
            .tile()
        assertEquals(listOf("capital", ""), GPlaces.of(tile).map { it.look })
    }

    @Test fun `far out the better known town is placed first, whatever its rank`() {
        fun tile(z: Int) = GPlaces.of(
            TileWriter(z, 10, 24, extent = 4096)
                .name(0, 581, 1805, 1811, 1817, at = intArrayOf(100, 100), first = listOf("Small" to 5), rank = 19001, style = 512 * 24, id = "0x3:0x1")
                .name(0, 581, 1805, 1811, 1815, at = intArrayOf(900, 900), first = listOf("Large" to 5), rank = 19000, style = 512 * 27, id = "0x3:0x2")
                .tile(),
        )
        assertEquals(listOf("Large" to 3, "Small" to 5), tile(6).map { it.title to it.size })
        assertEquals("near, the rank and the second size stand", listOf("Small" to 4, "Large" to 3), tile(12).map { it.title to it.size })
    }

    @Test fun `a place without text is its icon, and keeps its name for the tap`() {
        val school = places.single { it.look == "edu" }
        assertEquals("School of Law", school.title); assertTrue(school.lines.isEmpty())
    }

    @Test fun `the side of a name, the zoom of its pin and the stepping back come with the place`() {
        // A place that begins at zoom 13 has the number 512 * (31 - 13).
        val t = TileWriter(13, 1325, 3144, extent = 4096)
            .name(0, 2123, 2185, 3178, at = intArrayOf(100, 100), first = listOf("" to 40), second = listOf("Old Museum" to 9), style = 512 * 18, id = "0x2:0x1", side = 3, back = true)
        val p = GPlaces.of(t.tile()).single()
        assertEquals(3, p.side); assertEquals(13f, p.from, 0.001f); assertTrue(p.back)
        assertEquals("stepped back up to tile 13", emptyList<GPlace>(), GPlaces.standing(listOf(p), listOf(p), 13))
        assertEquals(listOf(p), GPlaces.standing(listOf(p), listOf(p), 14))
    }

    @Test fun `places of the finer tiles join from their own zoom on, once each`() {
        fun p(id: String, title: String, from: Float, rank: Int = 1, lng: Double = 20.0) =
            GPlace(GNameKind.PLACE, "food", title, listOf(title), emptyList(), 10.0, lng, id, rank, from = from)
        val own = listOf(p("a", "Market", 14f))
        val next = listOf(p("a", "Market", 14f), p("b", "Market", 15f), p("c", "Gallery", 15f, rank = 5), p("d", "Kiosk", 16f), p("e", "Unknown", 0f), p("f", "Market", 15f, lng = 20.5))
        assertEquals(listOf("c", "f"), GPlaces.finer(own, next, 15).map { it.id })
    }

    @Test fun `a landmark brings its drawing and a station its system's sign`() {
        val t = TileWriter(15, 5302, 12577, extent = 4096)
            .name(0, 2123, 2185, 2242, 2245, at = intArrayOf(100, 100), first = listOf("" to 40), second = listOf("Old Tower" to 9), id = "0x3:0x1")
            .name(0, 581, 1853, 1855, 1875, 1888, 1940, at = intArrayOf(2000, 2000), first = listOf("" to 41), second = listOf("Central" to 9), id = "0x3:0x2")
            .name(0, 2123, 2185, 3111, 3118, at = intArrayOf(3000, 3000), first = listOf("" to 43), second = listOf("Cafe" to 9), id = "0x3:0x3")
        val by = GPlaces.of(t.tile()).associateBy { it.title }
        assertTrue(by.getValue("Old Tower").pic.startsWith("notre_dame_2_layer_1"))
        assertEquals("transit-container-round-outline,paris-metro_v2", by.getValue("Central").pic)
        assertEquals("", by.getValue("Cafe").pic)
    }

    @Test fun `of two of one rank the better known is placed first`() {
        fun p(id: String, rank: Int, score: Int) = GPlace(GNameKind.PLACE, "food", id, listOf(id), emptyList(), 1.0, 2.0, id, rank, score = score)
        assertEquals(listOf("c", "b", "a"), GPlaces.merge(listOf(listOf(p("a", 5, 10), p("b", 5, 90)), listOf(p("c", 7, 0)))).map { it.id })
    }

    private fun chain(s: String) = s.split('/').map { it.toInt() }.toIntArray()

    /** Google's chains as met on the tiles, with a place of each. */
    @Test fun `every kind of place has its look`() {
        val want = mapOf(
            "3111/3113/3114/3233/3787" to "food", "3111/3112/3118/3233/3787" to "cafe", "3111/3113/3119/3233/3787" to "bar", "3122/3123/3233/3787/3791" to "cart",
            "3122/3124/3126/3233/3787" to "shop", "3122/3124/3126/3130/3233/3787" to "storefront", "3060/3062/3066/3069/3233/3787" to "garden",
            "3060/3062/3065/3788" to "beach", "3174/3175/3233/3787" to "resort", "3174/3233/3787" to "lodging", "3060/3062/3073/3233/3787" to "golf",
            "3060/3062/3076/3233/3787" to "green", "3060/3062/3076/3077/3233/3787" to "stadium", "3083/3086/3087/3089/3233/3787" to "health",
            "3083/3092/3233/3787" to "chemist", "3083/3201/3233/3787" to "police", "3093/3094/3233/3787" to "casino", "3093/3104/3233/3787" to "museum",
            "3134/3159/3161/3233/3787" to "fuel", "3134/3162/3167/3233/3787" to "parking", "3134/3157/3233/3787" to "ev", "3134/3149/3150/3233/3787" to "bank",
            "3178/3180/3208/3210/3233/3787" to "edu", "3178/3180/3211/3214/3233/3787" to "church", "3178/3180/3211/3216/3233/3787" to "temple",
            "3178/3180/3211/3212/3213/3233/3787" to "buddhist", "3178/3180/3211/3215/3233/3787" to "hindu", "3178/3180/3211/3218/3233/3787" to "synagogue",
            "3178/3180/3211/3220/3233/3787" to "shinto", "3178/3180/3211/3221/3233/3787" to "sikh", "3178/3180/3227/3233/3787" to "default",
            "3178/3223/3224/3233/3787/3790" to "airport", "2242/2243" to "culture",
        )
        val told = ArrayList<Int>()
        GPlaces.onUnknown = { told += it }
        for ((c, look) in want) assertEquals(c, look, GPlaces.lookOf(chain("0/2123/2185/$c")))
        assertTrue("known: $told", told.isEmpty())
        repeat(2) { assertEquals("culture kinds stay culture", "purple", GPlaces.lookOf(chain("0/2123/2185/3093/4999/3233/3787"))) }
        assertEquals(listOf(4999), told) // told once
        assertEquals("default", GPlaces.lookOf(chain("0/2123/2185/4999")))
        GPlaces.onUnknown = null
    }

    /** Chains met in 176 cities whose finest number is the rarer kind. */
    @Test fun `the rarer kinds have a look of their own`() {
        val want = mapOf(
            "3083/3084/3233/3787" to "emergency", "3083/3086/3233/3787" to "doctor", "3083/3086/3087/3088/3233/3787" to "hospitaljp",
            "3083/3086/3087/3089/3090/3233/3787" to "hospitalcn", "3083/3086/3087/3089/3091/3233/3787" to "hospitalil", "3093/3104/3105/3233/3787" to "museumjp",
            "3134/3149/3152/3233/3787" to "bankjp", "3134/3168/3170/3172/3233/3787" to "restroom", "3178/3180/3190/3233/3787" to "military",
            "3134/3205/3206/3233/3787" to "default", "3055/3056/3057/3257" to "grounds", "3055/3058/3257" to "grounds", "3176/3233/3787" to "zone",
        )
        val told = ArrayList<Int>()
        GPlaces.onUnknown = { told += it }
        for ((c, look) in want) assertEquals(c, look, GPlaces.lookOf(chain("0/2123/2185/$c")))
        // Every number of the 157 chains met there.
        val met = "3055 3056 3057 3058 3060 3061 3062 3063 3064 3065 3066 3069 3070 3071 3073 3074 3076 3077 3078 3079 3080 3082 3083 3084 3085 3086 3087 3088 3089 3090 " +
            "3091 3092 3093 3094 3095 3096 3097 3098 3099 3100 3101 3102 3103 3104 3105 3106 3107 3108 3109 3110 3111 3112 3113 3114 3118 3119 3120 3121 3122 3123 3124 " +
            "3125 3126 3128 3130 3134 3148 3149 3150 3151 3152 3154 3155 3156 3159 3161 3162 3168 3169 3170 3172 3174 3175 3176 3178 3180 3181 3182 3183 3184 3185 3186 " +
            "3187 3188 3190 3195 3198 3201 3203 3205 3206 3208 3209 3210 3211 3212 3213 3214 3215 3216 3217 3218 3220 3221 3223 3224 3227 3233 3257 3787 3788 3790 3791 3793"
        for (n in met.split(' ')) GPlaces.lookOf(chain("2185/$n"))
        GPlaces.onUnknown = null
        assertTrue("known: $told", told.isEmpty())
    }

    @Test fun `ferry terminals and the other marks are there, each once`() {
        fun name(type: String, text: String, i: Int) =
            GName(chain(type), 0, 100 - i, listOf(GText("", 1)), listOf(GText(text, 2)), intArrayOf(100 * i, 100), null, "0x1:0x$i", null)
        val types = listOf("0/581/1853/1856/2111/2121", "0/581/1853/1856/2112/2121", "0/581/1853/1856/2113/2121", "0/581/1853/1856/2114/2121",
            "0/581/3287/3407/3408/3413/3419/3422/3423/3426", "0/581/1853/1856/2119/2121", "0/581/1853/1856/2109/2121", "0/2123/2185/3134/3162/3167/3233/3787",
            "0/2123/2185/3134/3205/3206/3233/3787")
        fun at(z: Int) = GPlaces.of(GTile(z, 100, 100, 4096, emptyList(), emptyList(), types.mapIndexed { i, t -> name(t, "Terminal $i", i + 1) }))
        val got = at(15)
        assertEquals("no bike dock, no garage, no rest stop", listOf("ferry", "funicular", "gondola", "monorail", "terminal", "metro"), got.map { it.look })
        assertTrue(got.all { it.kind == GNameKind.STATION && it.look in GPlaces.stationLooks }); assertEquals("Terminal 4", got[4].title)
        assertEquals("neither piers nor terminals of 3422 at 14", listOf("funicular", "gondola", "monorail", "metro"), at(14).map { it.look })
        val bare = GPlaces.of(GTile(14, 100, 100, 4096, emptyList(), emptyList(), listOf(name("0/581/3287/3407/3408/3410/3419/3423/3426", "", 1)))).single()
        assertEquals("a mark without a name", listOf("terminal", "Terminal", emptyList<String>()), listOf(bare.look, bare.title, bare.lines))
    }

    @Test fun `one place on two tiles is one, with its text`() {
        fun p(id: String?, text: String, rank: Int, lat: Double = 1.0) = GPlace(GNameKind.PLACE, "food", "Cafe", if (text.isEmpty()) emptyList() else listOf(text), emptyList(), lat, 2.0, id, rank)
        val m = GPlaces.merge(listOf(listOf(p("a", "", 9), p(null, "x", 3)), listOf(p("a", "Cafe", 5), p(null, "x", 3), p("b", "Cafe", 7, 1.5))))
        assertEquals(listOf("b", "a", null), m.map { it.id }); assertEquals(listOf("Cafe"), m[1].lines)
    }

    @Test fun `a long name is broken as on Google's map`() {
        for (want in listOf("Woodstock's Pizza Davis", "Good Friends|Hawaiian Poke", "Raising Cane's|Chicken Fingers", "Trilho \u00e0 Beira-Mar de|Long Chao Kok de Hac S\u00e1"))
            assertEquals(want.split('|'), GPlaces.broken(want.replace('|', ' ')))
        assertEquals(listOf("South Campus of the", "University of\u2026"), GPlaces.broken("South Campus of the University of California, Davis"))
        assertEquals(listOf("\u6fb3\u9580\u570b\u969b\u6a5f\u5834"), GPlaces.broken("\u6fb3\u9580\u570b\u969b\u6a5f\u5834"))
    }

    @Test fun `dots are the best known places of the next zoom, fewer where many crowd`() {
        fun p(id: Int, score: Int, look: String = "food") = GPlace(GNameKind.PLACE, look, "P$id", emptyList(), emptyList(), 1.0, 2.0, "0x$id:0x1", 12136, score = score)
        val own = listOf(p(1, 900))
        val quiet = mapOf(GTileKey(18, 4, 6) to listOf(p(1, 900), p(2, 300), p(3, 279), p(4, 400, "parking")), GTileKey(18, 5, 7) to listOf(p(5, 320), p(6, 330, "doctor")))
        assertEquals(listOf("P5", "P2"), GPlaces.dots(own, quiet) { it != "doctor" }.map { it.title })
        val crowded = mapOf(GTileKey(18, 4, 6) to (10..29).map { p(it, 300 + it) })
        assertEquals(listOf("P29"), GPlaces.dots(own, crowded) { true }.map { it.title })
        assertTrue(GPlaces.dots(own, emptyMap()) { true }.isEmpty())
    }

    @Test fun `a place asked by its id is read like a focused search`() {
        val id = "0x1a:0x2b"; val template = Calibration.DEFAULT_PLACE_BY_ID_PB
        val pb = checkNotNull(PlaceById.pb(template, id, LatLng(38.5449, -121.7405)))
        assertTrue(pb, pb.startsWith("!1m14!1s$id!3m12!1m3!1d") && "!2d-121.7405!3d38.5449!" in pb && pb.endsWith("!37i${GTileRequest.format}") && '{' !in pb)
        assertNull(PlaceById.pb(template, "ChIJ123", LatLng(0.0, 0.0)))
        // The reply's frame with a few fields.
        val record = arrayOfNulls<String>(40).apply {
            this[4] = "[null,null,null,null,null,null,null,3.8,2578]"; this[9] = "[null,null,38.5816,-121.4944]"; this[10] = "\"$id\""
            this[11] = "\"Example Airport\""; this[13] = "[\"International airport\",\"Airport\"]"; this[39] = "\"Sacramento, CA\""
        }.joinToString(",", "[", "]")
        val reply = checkNotNull(PlaceById.asSearchReply(GoogleResponse.parse(")]}'\n[null,[],null,null,[],null,$record]")))
        val d = checkNotNull(PopularTimesParser.parse(reply, id, Calibration.DEFAULT_PATHS))
        assertEquals(listOf("Example Airport", "International airport", 3.8, 2578, "Sacramento, CA"), listOf(d.name, d.category, d.rating, d.reviewCount, d.address))
        assertNull(PlaceById.asSearchReply(GoogleResponse.parse("[null,[],null]")))
    }
}
