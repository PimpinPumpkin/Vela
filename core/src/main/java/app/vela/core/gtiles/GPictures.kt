package app.vela.core.gtiles

/**
 * Google's own pictures for a place on its map, by the type chain of the place's tile record: the drawn landmarks (Notre-Dame, Big Ben: four layers, one color each)
 * and the signs of stations (a container and the system's own mark). The table (`/gtiles/pictures.tsv`) was read out of Google's style sheet (`maps/vt/sxforms`,
 * its second table) in December 2026: a type code to the layers it draws, with the layers' colors by day and night. Each code of a chain adds to the ones before it.
 * The pictures themselves are fetched from Google's icon address ([url]) and kept on the phone; none is in the app.
 */
object GPictures {
    class Layer(val name: String, val day: String, val night: String)
    /** [key]: the same for two places that draw the same picture. */
    class Picture(val landmark: Boolean, val layers: List<Layer>) {
        val key: String get() = layers.joinToString(",") { it.name.substringAfterLast('/') }
    }

    private const val RESOURCE = "/gtiles/pictures.tsv"
    private val LAND_DAY = listOf("FFFFFF", "BEC0C5", "83878C", "3E4144")
    private val LAND_NIGHT = listOf("FFFFFF", "6D7B98", "83878C", "3E4144")

    private val rows: Map<Int, Pair<String, String>> by lazy {
        val text = GPictures::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        text.lineSequence().mapNotNull { line ->
            val part = line.split('\t')
            val code = part.firstOrNull()?.toIntOrNull()
            if (code == null || part.size < 3) null else code to (part[1] to part[2])
        }.toMap()
    }

    private val known = java.util.concurrent.ConcurrentHashMap<String, Picture>()
    /** A picture [of] has given out, by its [Picture.key]: a place on the map carries only that. */
    fun byKey(key: String): Picture? = known[key]

    /** The picture of a type chain, or null when the style sheet gives it none of these. */
    fun of(type: IntArray): Picture? = make(type)?.also { known[it.key] = it }

    private fun make(type: IntArray): Picture? {
        for (i in type.indices.reversed()) {
            val (kind, spec) = rows[type[i]] ?: continue
            if (kind != "L") continue
            val base = spec.substringBefore('|')
            val count = spec.substringAfter('|').toIntOrNull()?.coerceIn(1, LAND_DAY.size) ?: continue
            return Picture(true, (0 until count).map { Layer("poi/iconic/${base}_layer_${it + 1}", LAND_DAY[it], LAND_NIGHT[it]) })
        }
        // A sign: `layer,name,day,night` entries, a later code of the chain over an earlier one, field by field.
        val at = sortedMapOf<Int, Array<String>>()
        for (code in type) {
            val (kind, spec) = rows[code] ?: continue
            if (kind != "T") continue
            for (entry in spec.split(';')) {
                val f = entry.split(',')
                val layer = f.firstOrNull()?.toIntOrNull() ?: continue
                if (f.size < 4) continue
                val have = at.getOrPut(layer) { arrayOf("", "", "") }
                for (k in 0..2) if (f[k + 1].isNotEmpty()) have[k] = f[k + 1]
            }
        }
        val drawn = at.values.filter { it[0].isNotEmpty() }
        // A container alone says nothing about the station.
        if (drawn.none { "container" !in it[0] }) return null
        return Picture(false, drawn.map { Layer("transit/${it[0]}", it[1], it[2]) })
    }

    /** Google's address of [p] as one image, [night] or day, at four pixels to a dp. */
    fun url(p: Picture, night: Boolean): String {
        val size = if (p.landmark) "2-medium" else "3-large"
        val names = p.layers.joinToString(",") { "assets/icons/${it.name}-$size.png" }
        // Six digits a layer, in the layers' order. With two more in front the tint came out wrong or not at all, and an empty place in the list is skipped, which
        // moves every color after it one layer down: a layer without a color of its own gets black (a tram stop's shadow is black anyway).
        val inks = p.layers.map { if (night) it.night else it.day }
        val last = inks.indexOfLast { it.isNotEmpty() }
        val colors = if (last < 0) "" else "&highlight=" + inks.take(last + 1).joinToString(",") { it.ifEmpty { "000000" } }
        return "https://www.google.com/maps/vt/icon/name=$names$colors&scale=4"
    }
}
