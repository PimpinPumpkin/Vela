package app.vela.ui.map

import app.vela.core.gtiles.GAreaJson

/**
 * The colors of [GoogleAreas]. What the map already paints takes the map's own values ([DarkGround], [LightGround], [DriveColors]), so a delivered tile and
 * the ground beside it are one color. The kinds the map has no layer for (hospital, airport ground, runway, parking lots, dry ground) were read off Google's
 * map under the same shapes, the most frequent pixel; the light airport, runway and dry ground come from the style sheet of its web map.
 */
internal object AreaInk {
    private fun one(c: String): Ramp = listOf(0f to c)
    private const val EDGE_HOME = GAreaJson.EDGE + "HOME"
    private const val EDGE_SHOP = GAreaJson.EDGE + "SHOP"

    /** By day water is stronger far out. */
    private val FAR_WATER: Ramp = listOf(4f to "#72D4E9", 7f to "#84D8EC")

    /** How much of a veil's color lies over the ground, by zoom; only the browse map wears them. */
    fun veil(kind: String): List<Pair<Float, Float>>? = when (kind) {
        "ZONE" -> listOf(0f to 0.3f)
        "LIT" -> listOf(6.9f to 0.055f, 7f to 0.035f)
        "SHADE" -> listOf(6.9f to 0.25f, 7f to 0.19f)
        "DARK" -> listOf(6.9f to 0.44f, 7f to 0.31f)
        else -> null
    }

    /** The browse map, dark or light. */
    fun browse(kind: String, dark: Boolean): Ramp = if (dark) when (kind) {
        "STEPPE" -> one("#2F364C")
        "FOREST" -> one("#122F3B")
        "GRASS" -> listOf(8.9f to "#1C4854", 9f to DarkGround.FIELD.last().second)
        "SHRUB" -> one("#143D48")
        "SAND" -> one("#292F42")
        "BARREN" -> one("#1D2A33")
        "SNOW" -> one("#485876")
        "ZONE" -> one("#374255")
        "LIT" -> one("#FFFFFF")
        "SHADE", "DARK" -> one("#111110")
        "WOOD" -> DarkGround.FIELD
        "DRY" -> one("#32394E")
        "THICK" -> listOf(15f to "#12313A", 16f to "#154043")
        "BARE" -> listOf(10.9f to "#31374A", 11f to "#394156")
        GAreaJson.BORDER, GAreaJson.BORDER_OPEN -> one("#9AA0A6")
        GAreaJson.PROVINCE, GAreaJson.PROVINCE_LONG -> one("#80868B")
        GAreaJson.WARD -> one("#6C6C6C")
        "BUSINESS" -> DarkGround.COMMERCIAL
        "CAMPUS" -> one(DarkGround.CAMPUS)
        "HOSPITAL" -> listOf(15f to "#3D3D57", 16f to "#2B3A55")
        "AIRPORT" -> one("#2E476D")
        "PARK" -> one(DarkGround.PARK)
        "CEMETERY", "PITCH" -> one(DarkGround.PITCH)
        "PARKING" -> one("#2C4258")
        "PAVED" -> one(DarkGround.PLAZA)
        "WATER", GAreaJson.STREAM -> one(DarkGround.WATER)
        "RUNWAY" -> one("#273F62")
        "HOME" -> DarkGround.BUILDING_FILL
        "SHOP" -> listOf(MapGround.BUILDINGS_FROM to "#202C4C", MapGround.BUILDINGS_FULL to "#313E6E")
        EDGE_HOME, EDGE_SHOP -> DarkGround.BUILDING_OUTLINE
        else -> one(DarkGround.LAND)
    } else when (kind) {
        // By day built-up ground is a breath darker than open land until the streets are close.
        "TOWN" -> listOf(10f to "#F7F7F7", 12f to "#F6F5F5", 14f to "#F5F3F3", 15f to "#F7F5F5", 16f to LightGround.LAND)
        "STEPPE" -> one("#FBF8F3")
        "FOREST" -> listOf(6.9f to "#90E0BE", 7f to "#AFEFCA", 8.9f to "#AFEFCA", 9f to LightGround.FIELD)
        "GRASS" -> listOf(6.9f to "#BBECD8", 7f to "#CFF6E0", 8.9f to "#CFF6E0", 9f to LightGround.FIELD)
        "SHRUB" -> listOf(6.9f to "#A7E6CC", 7f to "#BFF2D5", 8.9f to "#BFF2D5", 9f to LightGround.FIELD)
        "SAND" -> one("#F5F0E4")
        "BARREN" -> one("#CCD0CB")
        "SNOW" -> one("#FFFFFF")
        "ZONE" -> one("#D6D9D6")
        "LIT" -> one("#000000")
        "SHADE", "DARK" -> one("#FFFDEB")
        "WOOD" -> one(LightGround.FIELD)
        "DRY" -> one("#F5F0E5")
        "THICK" -> listOf(6.9f to "#8BD5BA", 7f to "#AFEFCA", 15f to "#AFEFCA", 16f to LightGround.FIELD)
        "BARE" -> one("#F2E7D4")
        GAreaJson.BORDER, GAreaJson.BORDER_OPEN -> one("#282A2D")
        GAreaJson.PROVINCE, GAreaJson.PROVINCE_LONG -> one("#5F6368")
        GAreaJson.WARD -> one("#A0A0A0")
        "BUSINESS" -> LightGround.COMMERCIAL
        "CAMPUS" -> one(LightGround.CAMPUS)
        "HOSPITAL" -> listOf(15f to "#FCE8E6", 16f to "#FFFAF9")
        "AIRPORT" -> listOf(11f to "#CBD9F5", 13f to "#E6EDF7")
        "PARK" -> listOf(6.9f to "#8BD5BA", 7f to "#AFEFCA", 9.9f to "#AFEFCA", 10f to LightGround.PARK)
        "CEMETERY" -> one(LightGround.PARK)
        "PITCH" -> one("#A9EAC2")
        "PARKING", "PAVED" -> one("#FFFFFF")
        "WATER", GAreaJson.STREAM -> FAR_WATER + (10f to LightGround.WATER)
        "RUNWAY" -> one("#F3F6FF")
        "HOME" -> one(LightGround.BUILDING)
        "SHOP" -> one("#FDF9EF")
        EDGE_HOME -> one(LightGround.BUILDING_EDGE)
        EDGE_SHOP -> one("#EFE8D6")
        else -> one(LightGround.LAND)
    }

    /** A drive has one ground, green, water and buildings. */
    fun drive(kind: String, dark: Boolean): Ramp {
        val c = DriveColors.of(dark)
        return when (kind) {
            "WOOD", "FOREST", "GRASS", "SHRUB", "THICK" -> one(c.grass)
            "PARK", "CEMETERY", "BARE" -> c.park
            "PITCH" -> one(if (dark) "#0D4956" else "#A9EAC2")
            "WATER", GAreaJson.STREAM -> c.water
            "HOME", "SHOP" -> one(c.building)
            EDGE_HOME, EDGE_SHOP -> one(c.buildingEdge)
            else -> c.land
        }
    }

    /** The looks with flat colors of their own (Classic, Black, Contrast by night): four colors, as the caller reads them off the map's layers. */
    fun flat(kind: String, land: String, green: String, water: String, building: String): Ramp = one(when (kind) {
        "WOOD", "FOREST", "GRASS", "SHRUB", "THICK", "BARE", "PARK", "CEMETERY", "PITCH" -> green
        "WATER", GAreaJson.STREAM -> water
        "HOME", "SHOP", EDGE_HOME, EDGE_SHOP -> building
        else -> land
    })
}
