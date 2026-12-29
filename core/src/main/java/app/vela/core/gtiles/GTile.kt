package app.vela.core.gtiles

/** One tile of Google's plain vector map, decoded. Coordinates are tile units, 0..[extent] from the tile's top left corner, y down (shapes overshoot the edge by about one percent). */
class GTile(
    val z: Int, val x: Int, val y: Int, val extent: Int,
    val areas: List<GArea>, val lines: List<GLine>, val names: List<GName>,
)

/** A tile's place in the world grid. */
data class GTileKey(val z: Int, val x: Int, val y: Int)

/**
 * A filled shape. [type] is Google's chain of type numbers from the general to the exact (`0/581/903` = built-up, business streets), empty when
 * the tile gives none. A polygon is its outer ring first, then its holes; a ring is x, y, x, y ... and not closed. [full]: it fills the whole tile.
 */
class GArea(val type: IntArray, val style: Int, val full: Boolean, val polygons: List<List<IntArray>>, /** 0 on the ground, above it on a bridge, under it in a tunnel. */ val level: Int = 0)

/** A line shape: a stream, a road, a rail, a border. Each path is x, y, x, y ... */
class GLine(val type: IntArray, val style: Int, val paths: List<IntArray>, /** As [GArea.level]. */ val level: Int = 0)

/** One piece of a name's text; an empty [text] is an icon, and [style] says which. */
class GText(val text: String, val style: Int)

/**
 * A name on the map: a place, an area, a street, a stop. [main] and [second] are its two text blocks (a place has its icon in the first and its name,
 * one piece a line, in the second). It stands at [at] or runs along [path]. [placeId] is Google's feature id (`0x..:0x..`), [hidden] the name of a
 * place whose text Google leaves out, [plain] the drawn text in its own spelling and one line. A higher [rank] is placed first. [style]: how well known
 * it is, 512 to a zoom level. [GPlaces] reads them.
 */
class GName(
    val type: IntArray, val style: Int, val rank: Int, val main: List<GText>, val second: List<GText>,
    val at: IntArray?, val path: IntArray?, val placeId: String?, val hidden: String?, val plain: String? = null,
    /** Field 4 of the second text block: the side of its mark Google writes a place's name on, 2 right and 3 left; 0 when the tile says none. */
    val side: Int = 0,
    /** Field 12 is 4: Google steps the name back in this tile. It is set per zoom: a landmark may have it at tile 12 and not at 13, where Google draws it. */
    val back: Boolean = false,
    /** Carries field 379780825: on the white arrow of a trunk road it means that Google does not draw it. */
    val marked: Boolean = false,
) {
    /** The words, line by line, without the icons. */
    val lines: List<String> get() = (main + second).map { it.text }.filter { it.isNotBlank() }
}
