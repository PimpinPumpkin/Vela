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

    /** The browse map, dark or light. */
    fun browse(kind: String, dark: Boolean): Ramp = if (dark) when (kind) {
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
        "TOWN" -> listOf(12f to "#F6F5F5", 14f to "#F5F3F3", 15f to "#F7F5F5", 16f to LightGround.LAND)
        "WOOD" -> one(LightGround.FIELD)
        "DRY" -> one("#F5F0E5")
        "THICK" -> listOf(15f to "#AFEFCA", 16f to LightGround.FIELD)
        "BARE" -> one("#F2E7D4")
        GAreaJson.BORDER, GAreaJson.BORDER_OPEN -> one("#282A2D")
        GAreaJson.PROVINCE, GAreaJson.PROVINCE_LONG -> one("#5F6368")
        GAreaJson.WARD -> one("#A0A0A0")
        "BUSINESS" -> LightGround.COMMERCIAL
        "CAMPUS" -> one(LightGround.CAMPUS)
        "HOSPITAL" -> listOf(15f to "#FCE8E6", 16f to "#FFFAF9")
        "AIRPORT" -> listOf(11f to "#CBD9F5", 13f to "#E6EDF7")
        "PARK", "CEMETERY" -> one(LightGround.PARK)
        "PITCH" -> one("#A9EAC2")
        "PARKING", "PAVED" -> one("#FFFFFF")
        "WATER", GAreaJson.STREAM -> one(LightGround.WATER)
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
            "WOOD", "THICK" -> one(c.grass)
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
        "WOOD", "THICK", "BARE", "PARK", "CEMETERY", "PITCH" -> green
        "WATER", GAreaJson.STREAM -> water
        "HOME", "SHOP", EDGE_HOME, EDGE_SHOP -> building
        else -> land
    })
}
