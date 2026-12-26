package app.vela.offline

/**
 * What the phone map draws its basemap from (SPEC 7.2, Basemap, offline). The view model asks
 * [BasemapTileStore.installedFor] for a file, then this decides between that file, the streamed
 * map, and the streamed map held offline ([CACHED]). The car map asks [forCar].
 */
object BasemapPick {
    /**
     * The map's basemap value for the streamed map with no internet: the style keeps its streamed
     * `openmaptiles` source, so MapLibre's own tile cache draws what was seen online, and takes its
     * fonts and sprite from files (SPEC 7.5, rule 2). Never a file address.
     */
    const val CACHED = "vela-cached://openmaptiles"

    enum class Use { STREAM, MOUNT, CACHED }

    /** True when [value] names downloaded data to mount (a file or [joined] files), as opposed to
     *  null or [CACHED]. */
    fun mounts(value: String?): Boolean = value != null && value != CACHED

    private const val JOINED = "vela-files://"

    /**
     * The map's basemap value for several downloaded regions on screen at once (#902): the style's
     * source takes its tiles from [tiles] (`LocalBasemapTiles.fileTiles`), which answers each tile
     * from the region that holds it and joins a tile across a border from both, down to [maxZoom].
     */
    fun joined(tiles: String, maxZoom: Int): String = "$JOINED$maxZoom/$tiles"

    /** The tile template and max zoom of a [joined] value, or null for any other value. */
    fun joinedParts(value: String?): Pair<String, Int>? {
        if (value == null || !value.startsWith(JOINED)) return null
        val rest = value.removePrefix(JOINED)
        val z = rest.substringBefore('/').toIntOrNull() ?: return null
        return rest.substringAfter('/') to z
    }

    /**
     * @param cantStream offline, or on a network that never reached the internet
     * @param file what `installedFor` answered: [FileKind.NONE], a region, or the world file
     * @param shallow that file is baked under `FULL_MAP_ZOOM`
     * @param onStrip a drive whose view is on the map saved along its route
     * @param zoom the camera zoom of the view being picked for
     * @param cachedOn the `offlineCachedStreets` dial
     * @param worldBelowZoom the `offlineCachedStreetsZoom` dial: under it the world file still mounts
     * @param filesReady the glyph pack is installed and the streamed style is on disk, so a style
     *   that keeps the streamed source can load with no network
     */
    fun use(
        cantStream: Boolean,
        file: FileKind,
        shallow: Boolean,
        onStrip: Boolean,
        zoom: Double,
        cachedOn: Boolean,
        worldBelowZoom: Double,
        filesReady: Boolean,
    ): Use {
        if (!cantStream) return Use.STREAM
        val held = cachedOn && filesReady
        val streamed = if (held) Use.CACHED else Use.STREAM
        return when {
            file == FileKind.NONE -> streamed
            // A shallow file has no streets at drive zoom; the strip saved along the route does.
            shallow && onStrip -> streamed
            // The world file has no roads. Past its depth the tiles seen online beat it.
            file == FileKind.WORLD && held && zoom >= worldBelowZoom -> Use.CACHED
            else -> Use.MOUNT
        }
    }

    /**
     * The car map's pick (SPEC 10.6), the same arguments as [use]. With no internet the car never
     * streams the remote style where it has a file: a snapshot that needs the network fails whole
     * and leaves the car screen black, so where the phone would stream the car draws the file.
     */
    fun forCar(
        cantStream: Boolean,
        file: FileKind,
        shallow: Boolean,
        onStrip: Boolean,
        zoom: Double,
        cachedOn: Boolean,
        worldBelowZoom: Double,
        filesReady: Boolean,
    ): Use {
        val u = use(cantStream, file, shallow, onStrip, zoom, cachedOn, worldBelowZoom, filesReady)
        return if (u == Use.STREAM && cantStream && file != FileKind.NONE) Use.MOUNT else u
    }

    enum class FileKind { NONE, REGION, WORLD }
}
