package app.vela.offline

/**
 * What the phone map draws its basemap from (SPEC 7.2, Basemap, offline). The view model asks
 * [BasemapTileStore.installedFor] for a file, then this decides between that file, the streamed
 * map, and the streamed map held offline ([CACHED]).
 */
object BasemapPick {
    /**
     * The map's basemap value for the streamed map with no internet: the style keeps its streamed
     * `openmaptiles` source, so MapLibre's own tile cache draws what was seen online, and takes its
     * fonts and sprite from files (SPEC 7.5, rule 2). Never a file address.
     */
    const val CACHED = "vela-cached://openmaptiles"

    enum class Use { STREAM, MOUNT, CACHED }

    /** True when [value] names a downloaded file to mount, as opposed to null or [CACHED]. */
    fun mounts(value: String?): Boolean = value != null && value != CACHED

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

    enum class FileKind { NONE, REGION, WORLD }
}
