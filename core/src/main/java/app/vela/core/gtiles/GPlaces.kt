package app.vela.core.gtiles

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

/** What a point name of a [GTile] is on the map. AREA: a name without an icon (a park, a plaza, an airport's ground close in). */
enum class GNameKind { PLACE, STATION, CITY, HOOD, WATER, ISLAND, AREA }

/**
 * A point name ready for the map. [look]: its icon (see [GPlaces.lookOf]), "capital" for a national capital's name. [lines]: the text in the phone's language, broken where Google breaks it, [local]:
 * the lines in the place's own script; both empty where Google draws the icon alone. [title]: the whole name in one line. [size]: a town's importance as
 * the basemap ranks it (3 large to 10 small). [score]: how well known the place is among those that first show at the tile's zoom (from 0; 512 is a level).
 */
class GPlace(
    val kind: GNameKind, val look: String, val title: String, val lines: List<String>, val local: List<String>,
    val lat: Double, val lng: Double, val id: String?, val rank: Int, val size: Int = 0, val score: Int = 0,
    /** [GName.side]. */
    val side: Int = 0,
    /** Google's zoom from which this place has its pin, off its letter style (512 to a zoom): the better known, the further out; 0 when the tile says none. */
    val from: Float = 0f,
    /** A place Google steps back in this tile ([GName.back]). */
    val back: Boolean = false,
    /** Google's own picture for it, a key of [GPictures]: a landmark's drawing, a station's sign. Empty: none. */
    val pic: String = "",
)

/**
 * The places and names of a tile (SPEC 6.6). The type numbers are Google's own: the style sheet of its web map (`maps/vt/sxforms`) names an icon for every number,
 * and the 180 chains met in 1,676 tiles of 63 places on all continents were checked against their names.
 */
object GPlaces {
    /** Type number to look, for every number the style sheet gives an icon. The last one in a chain counts. */
    private const val LOOKS =
        "3064 mountain 3065 beach 3066 park 3068 camping 3069 garden 3070 boating 3071 fishing 3073 golf 3077 stadium 3078 hiking 3079 hotspring 3080 park " +
            "3082 zoo 3084 emergency 3085 fire 3086 doctor 3088 hospitaljp 3089 health 3090 hospitalcn 3091 hospitalil 3092 chemist 3094 casino 3095 film 3096 venue " +
            "3097 music 3098 fair 3099 art 3100 theater 3101 castle 3102 gate 3103 relic 3104 museum 3105 museumjp 3106 culture 3107 street 3108 aquarium " +
            "3109 monument 3110 relic 3114 food 3115 bakery 3116 dessert 3117 food 3118 cafe 3119 bar 3120 wine 3121 bar 3123 cart 3124 shop 3127 beauty " +
            "3128 bikeshop 3129 tee 3130 storefront 3131 device 3132 storefront 3137 salon 3148 atm 3149 cash 3150 bank 3151 euro 3152 bankjp 3153 pound " +
            "3154 yen 3155 won 3156 rental 3157 ev 3159 fuel 3162 parking 3166 parking 3169 restroom 3170 restroom 3174 lodging 3175 resort 3176 zone 3177 deal 3181 cemetery " +
            "3182 gravejp 3183 bridge 3184 civic 3185 star 3186 ring 3187 rings 3188 library 3189 lighthouse 3190 military 3191 homes 3201 police 3202 policejp " +
            "3203 post 3204 postjp 3207 crossing 3208 edu 3209 schooljp 3211 temple 3212 dharma 3213 buddhist 3214 church 3215 hindu 3216 temple " +
            "3217 jain 3218 synagogue 3219 temple 3220 shinto 3221 sikh 3224 airport " +
            // Families: the plain pin of their color until a finer number says more. 2242: the landmarks Google draws as a small building, an attraction's pin here.
            "2242 culture 3060 green 3083 red 3093 purple 3111 food 3122 shop 3134 money 3178 default 3205 default 3257 grounds"
    private val looks: Map<Int, String> = LOOKS.split(' ').chunked(2).associate { (n, look) -> n.toInt() to look }

    /** Every look a place can have; the app draws a pin for each (test). */
    val allLooks: Set<String> = looks.values.toSet()

    /** Numbers met that change nothing about the icon. */
    private val PLAIN = setOf(
        2185, 3055, 3056, 3057, 3058, 3061, 3062, 3063, 3074, 3076, 3087, 3112, 3113, 3125, 3126, 3161, 3167, 3168, 3171, 3172, 3173, 3180, 3195, 3198, 3206, 3210,
        3223, 3227, 3233, 3787, 3788, 3790, 3791, 3793,
    )
    private const val PLACES = 2185
    /** A town that is its country's capital. */
    private const val NATIONAL_CAPITAL = 1812
    private const val STATIONS = 1853
    /** Garages and lots Google's app does not show: none of 7 that had room, against 3 of 4 of the others. */
    private const val MINOR_PARKING = 3167
    /** Rest stops, smoking corners and private houses people have added, first in rank on the web's tiles. Google's app draws none. */
    private const val MINOR_BUILDING = 3205
    /** An airport's terminals, marked where the airport itself is a name without a pin. Google's app marks those with 3422, and piers, from its zoom 15 on; the
     *  tiles hold both a level earlier. */
    private const val TERMINALS = 3407
    private const val LATE_TERMINAL = 3422
    private const val PIER = 2111
    private const val MARK_ZOOM = 15
    /** Station families: metro (2119 has Google's plain M, the others an operator's mark), light rail and tram, train, monorail, ferry (2111 plain, 2086 of an
     *  operator), funicular, cable car, an airport's terminals, and the operators whose mark Vela draws. Bus stops and bike docks stay with Vela's own layers. */
    private val RAIL = mapOf(1965 to "mark-rail", 1963 to "mark-overground", 2012 to "mark-elizabeth", 1931 to "mark-mta", 2023 to "mark-path", 2002 to "mark-jr",
        1942 to "mark-tokyometro", 1943 to "mark-toei", 2045 to "train",
        1875 to "subway", 1941 to "subway", 2116 to "train", 2119 to "metro", 2120 to "tram", 2046 to "tram", 1962 to "train", 2079 to "monorail",
        2086 to "ferry", 2111 to "ferry", 2112 to "funicular", 2113 to "gondola", 2114 to "monorail", 3407 to "terminal", 1953 to "mark-underground", 2027 to "mark-amtrak")
    /** Every look a [GNameKind.STATION] can have; the app has a badge for each (test). */
    val stationLooks: Set<String> get() = RAIL.values.toSet() + ICONS.values
    /** The pictures in front of a station's name, by letter style, both kinds the tiles hold: a large station has one for each of its operators (Shinjuku: JR,
     *  the train square, Tokyo Metro, Toei). From 1,100 stations; the numbers can move with the format, see [stationLook]. */
    private val ICONS = mapOf(2163 to "mark-underground", 5349 to "mark-underground", 2262 to "mark-elizabeth", 8034 to "mark-elizabeth", 2528 to "mark-overground",
        5367 to "mark-rail", 14296 to "mark-rail", 19361 to "mark-mta", 19390 to "mark-mta", 18169 to "mark-path", 25244 to "mark-amtrak", 25430 to "mark-amtrak",
        5341 to "mark-jr", 14241 to "mark-jr", 2211 to "mark-tokyometro", 6738 to "mark-tokyometro", 2218 to "mark-toei", 6771 to "mark-toei",
        2158 to "train", 5340 to "train", 6802 to "train", 15627 to "train", 4789 to "metro", 12158 to "metro", 6826 to "tram", 16527 to "tram")

    /** A station's look by its own type, and the whole row ("mark-rail+train") where the pictures are known and its own is among them: numbers that moved say nothing. */
    private fun stationLook(n: GName): String {
        val own = RAIL.getValue(n.type.last { it in RAIL })
        val row = n.main.filter { it.text.isEmpty() }.mapNotNull { ICONS[it.style] }.distinct()
        return if (row.size > 1 && own in row) row.joinToString("+") else own
    }
    /** Water and island names carry no type, only a letter style. These numbers can move with the format; then Vela's own water names stay. */
    private val WATER_INK = setOf(19550, 19551, 19552, 19569, 19571)
    private val ISLAND_INK = setOf(20340, 20351, 20353)

    /** Told once for each type number nobody has met; its place wears the neutral pin of its family. */
    @Volatile var onUnknown: ((Int) -> Unit)? = null
    private val told = ConcurrentHashMap.newKeySet<Int>()

    /** The look of a place's type chain: the finest known number decides, "default" when none is known. */
    fun lookOf(type: IntArray): String {
        for (t in type) if (t > PLACES && t !in looks && t !in PLAIN && !(2242 in type && t < 3055) && told.add(t)) onUnknown?.invoke(t)
        return type.lastOrNull { it in looks }?.let { looks[it] } ?: "default"
    }

    private fun kindOf(n: GName, z: Int): GNameKind? {
        val t = n.type
        val ink = n.main.firstOrNull()?.style ?: -1
        return when {
            MINOR_PARKING in t || MINOR_BUILDING in t || (z < MARK_ZOOM && (LATE_TERMINAL in t || PIER in t)) -> null
            PLACES in t -> if (n.main.any { it.text.isEmpty() }) GNameKind.PLACE else GNameKind.AREA
            STATIONS in t || TERMINALS in t -> if (t.any { it in RAIL }) GNameKind.STATION else null
            1811 in t -> GNameKind.CITY
            1832 in t || 1837 in t || 1845 in t -> GNameKind.HOOD
            t.isEmpty() && ink in WATER_INK -> GNameKind.WATER
            t.isEmpty() && ink in ISLAND_INK -> GNameKind.ISLAND
            else -> null // streets, shields, house numbers, building names, countries and states: Vela's own
        }
    }

    /** Every place and name of a tile that stands at a point inside it, the first placed first. A name over the border comes with the tile it stands in. */
    fun of(t: GTile): List<GPlace> = t.names.mapNotNull { n ->
        val at = n.at ?: return@mapNotNull null
        if (at[0] !in 0 until t.extent || at[1] !in 0 until t.extent) return@mapNotNull null
        val kind = kindOf(n, t.z) ?: return@mapNotNull null
        // Google writes the local script with a letter style of its own, so the two are told apart by it.
        val text = (n.main + n.second).filter { it.text.isNotBlank() }
        val (own, local) = text.partition { it.style == text[0].style }
        val lines = own.map { it.text.trim() }
        // The mark of a terminal stands without a name too; its page brings it.
        val oneLine = title(lines, n.plain, n.hidden) ?: if (TERMINALS in n.type) "Terminal" else return@mapNotNull null
        val world = (1L shl t.z).toDouble()
        // A landmark's drawing on a place, a system's sign on a station; neither on anything else.
        val picture = if (kind != GNameKind.PLACE && kind != GNameKind.STATION) null else GPictures.of(n.type)?.takeIf { it.landmark == (kind == GNameKind.PLACE) }
        val far = kind == GNameKind.CITY && t.z <= FAR_TILES
        GPlace(
            kind, when (kind) { GNameKind.STATION -> stationLook(n); GNameKind.PLACE, GNameKind.AREA -> lookOf(n.type); else -> if (kind == GNameKind.CITY && NATIONAL_CAPITAL in n.type) "capital" else "" },
            oneLine, lines, local.map { it.text.trim() },
            Math.toDegrees(atan(sinh(PI * (1 - 2 * (t.y + at[1] / t.extent.toDouble()) / world)))), (t.x + at[0] / t.extent.toDouble()) / world * 360 - 180,
            // Far out every town has nearly one rank; how well known it is (the style's number) says which name gets the room, and the second size is a step smaller.
            n.placeId, if (far) n.style else n.rank,
            if (kind != GNameKind.CITY) 0 else if (1815 in n.type) 3 else if (1817 in n.type) (if (far) 5 else 4) else if (1825 in n.type && !far) 5 else 10,
            n.style - 512 * (31 - t.z),
            n.side,
            (31f - n.style / 512f).takeIf { it in 2f..22f } ?: 0f, // outside that the number is no zoom: entries Google does not draw
            n.back && kind == GNameKind.PLACE,
            picture?.key.orEmpty(),
        )
    }.sortedByDescending { it.rank }

    /** Up to this tile zoom the towns are ranked by their style's number. */
    const val FAR_TILES = 9

    /** Up to this tile zoom Google draws nothing of a place it steps back: 0 of 9 such landmarks of its stills, 14 of 16 of the others. */
    const val BACK_TILES = 13

    /** [all] without the places the view's own tiles [own] step back, at tile zoom [z]. They stay in [all] for the dots, so that no finer tile brings them back. */
    fun standing(own: List<GPlace>, all: List<GPlace>, z: Int): List<GPlace> {
        if (z > BACK_TILES) return all
        val back = own.filterTo(HashSet()) { it.back }
        return if (back.isEmpty()) all else all.filterNot { it in back }
    }

    /**
     * Google's screen at its zoom [z] also writes places that only the tiles one finer hold, from their start zoom ([GPlace.from]) on: of 81 names of Google's that
     * ours lacked in ten views, 20 were such. Of the places [next] of those tiles, the ones [own] has not: by their id, and not under a name that stands within
     * its own width already. The best known first, [FINER_MAX] at most.
     */
    fun finer(own: List<GPlace>, next: List<GPlace>, z: Int): List<GPlace> {
        val there = own.mapNotNullTo(HashSet()) { it.id }
        val named = HashMap<String, MutableList<GPlace>>()
        for (p in own) named.getOrPut(p.title.lowercase()) { ArrayList() } += p
        val world = 256.0 * (1 shl z) // dp the world is wide at this zoom
        fun y(lat: Double) = Math.toRadians(lat).let { kotlin.math.ln(kotlin.math.tan(it) + 1 / kotlin.math.cos(it)) } / (2 * PI) * world
        fun close(a: GPlace, b: GPlace): Boolean {
            val reach = maxOf(FINER_REACH, a.title.length * LETTER_DP) // about as wide as its name is drawn
            return kotlin.math.hypot((a.lng - b.lng) / 360 * world, y(a.lat) - y(b.lat)) < reach
        }
        val out = ArrayList<GPlace>()
        for (p in next.sortedWith(compareBy({ -it.rank }, { -it.score }))) {
            val id = p.id ?: continue
            if (p.kind != GNameKind.PLACE || p.from <= 0f || p.from > z || id in there) continue
            val same = named.getOrPut(p.title.lowercase()) { ArrayList() }
            if (same.any { close(it, p) }) continue
            there += id
            same += p
            out += p
            if (out.size == FINER_MAX) break
        }
        return out
    }
    private const val FINER_MAX = 60
    private const val FINER_REACH = 40.0
    private const val LETTER_DP = 7.0

    /** One line of the drawn text; a name drawn in capitals ("OLIVE DRIVE") gets its own spelling back from the plain one. */
    internal fun title(lines: List<String>, plain: String?, hidden: String?): String? {
        val drawn = lines.joinToString(" ").removeSuffix("\u2026") // Google cuts a long name on the map
        val t = if (drawn.isEmpty()) hidden.orEmpty() else if (plain?.startsWith(drawn, ignoreCase = true) == true) plain.take(drawn.length) else drawn
        return t.trim().ifEmpty { null }
    }

    /** The name of an icon without text, broken as Google breaks names (95 of 100 drawn ones come out the same): Google's app writes it where it has room. */
    fun broken(name: String): List<String> {
        val words = name.split(' ').filter { it.isNotEmpty() }
        if (name.length <= LINE_CHARS || words.size < 2) return listOf(name)
        fun part(from: Int, to: Int) = words.subList(from, to).joinToString(" ")
        val even = (1 until words.size).minBy { maxOf(part(0, it).length, part(it, words.size).length) }
        if (maxOf(part(0, even).length, part(even, words.size).length) <= LINE_CHARS) return listOf(part(0, even), part(even, words.size))
        val first = (1 until words.size).lastOrNull { part(0, it).length <= LINE_CHARS } ?: 1
        val end = (first + 1..words.size).lastOrNull { part(first, it).length < LINE_CHARS } ?: return listOf(part(0, first) + "\u2026")
        return listOf(part(0, first), part(first, end) + "\u2026")
    }
    private const val LINE_CHARS = 24

    /**
     * The small dots between the pins of [own]: the best known places of the next zoom ([next], by its tiles), as in Google's app. Fitted to seven views of
     * Davis, San Francisco and London at its zoom 16 to 18: only places near the top of their level are dots, and the more of them a tile has, the fewer it shows.
     */
    fun dots(own: List<GPlace>, next: Map<GTileKey, List<GPlace>>, leavesDot: (String) -> Boolean): List<GPlace> {
        val there = own.mapNotNullTo(HashSet()) { it.id }
        return next.entries.groupBy({ it.key.x / 2 to it.key.y / 2 }, { it.value }).values.flatMap { quarters ->
            val good = quarters.flatten().filter { it.kind == GNameKind.PLACE && it.score >= DOT_SCORE && it.id != null && it.id !in there && it.look != "parking" && leavesDot(it.look) }
            good.sortedByDescending { it.score }.take(maxOf(1, (DOT_ROOM + good.size / 2) / maxOf(1, good.size)))
        }
    }
    private const val DOT_SCORE = 280
    private const val DOT_ROOM = 28

    /** The names of several tiles as one list: a place on two tiles, or as two marks (a station's logo and its letter), is one, the one with its text drawn.
     *  Of two of one rank the better known is placed first. */
    fun merge(tiles: List<List<GPlace>>): List<GPlace> =
        tiles.flatten().sortedWith(compareBy<GPlace>({ it.lines.isEmpty() }, { -it.rank })).distinctBy { it.id ?: "${it.title}|${(it.lat * 2000).toInt()}|${(it.lng * 2000).toInt()}" }
            .sortedWith(compareBy({ -it.rank }, { -it.score }))
}
