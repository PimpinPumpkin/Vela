package app.vela.core.roadsurface

import app.vela.core.data.PaintedRoads

/**
 * The curb-to-curb width of an OpenStreetMap street from its tags, whether it has a sidewalk, and which ways have pavement ([RoadSurface]).
 * One rule for the whole world, fitted on the outlines Google Maps draws at 103 junctions and checked on 65 others: the width is
 * 1.75 m off there at the median and within 1.5 m on 47 percent of the streets.
 */
object PavementWidths {
    private val CLASSES = Regex("^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street)(_link)?$")
    private val GROUPED = setOf("primary", "secondary", "tertiary", "residential")
    private val NONE = setOf("no", "none")

    /** Meters a tagged lane adds, to a constant by class and direction ([BASE_M]). */
    private const val LANE_M = 2.25
    private const val BASE_DEFAULT_M = 6.75
    private val BASE_M = mapOf(
        "residential|ow" to 6.5, "residential|tw" to 5.25, "tertiary|tw" to 7.75, "secondary|tw" to 8.0, "primary|tw" to 6.25,
        "primary|ow" to 4.0, "tertiary|ow" to 7.0, "other|tw" to 4.75, "secondary|ow" to 5.25,
    )
    /** A street with no lane count: the median of its class and direction, at least [MIN_M]. */
    private const val UNTAGGED_DEFAULT_M = 9.0
    private const val MIN_M = 5.0
    private val UNTAGGED_M = mapOf(
        "residential|ow" to 8.0, "residential|tw" to 10.0, "tertiary|tw" to 12.0, "secondary|tw" to 16.75, "primary|tw" to 13.25,
        "tertiary|ow" to 5.0, "other|tw" to 5.25, "secondary|ow" to 11.75, "other|ow" to 2.5,
    )
    /** A service road or an alley. */
    const val SERVICE_M = 5.0
    /** A `width` tag is taken up to this much over the rule's own width: in some cities it counts more than the pavement. */
    private const val TAG_MAX = 1.15

    private fun oneway(t: Map<String, String>): Boolean =
        t["oneway"] in setOf("yes", "true", "1", "-1") || t["junction"] == "roundabout" || t["highway"] == "motorway"

    /** The `width` tag in meters, null when there is none that can be a street's. */
    private fun tagWidth(t: Map<String, String>): Double? {
        val raw = t["width"]?.trim() ?: return null
        val n = Regex("^[0-9]+([.,][0-9]+)?").find(raw)?.value?.replace(',', '.')?.toDoubleOrNull() ?: return null
        return (if ("'" in raw || "ft" in raw) n * 0.3048 else n).takeIf { it in 2.0..60.0 }
    }

    /** Curb to curb, meters. */
    fun widthM(t: Map<String, String>): Double {
        val hw = t["highway"].orEmpty().removeSuffix("_link")
        if (hw == "service") return SERVICE_M
        val key = (if (hw in GROUPED) hw else "other") + (if (oneway(t)) "|ow" else "|tw")
        val lanes = t["lanes"]?.let { Regex("[0-9]+").find(it)?.value?.toIntOrNull() }?.takeIf { it in 1..12 } ?: t["turn:lanes"]?.split('|')?.size?.takeIf { it in 1..12 }
        val rule = if (lanes != null) (BASE_M[key] ?: BASE_DEFAULT_M) + LANE_M * minOf(lanes, 8) else maxOf(UNTAGGED_M[key] ?: UNTAGGED_DEFAULT_M, MIN_M)
        return minOf(tagWidth(t) ?: return rule, TAG_MAX * rule)
    }

    /** False for freeways, service roads and a street whose tags say it has none on either side. */
    fun hasSidewalk(t: Map<String, String>): Boolean {
        val hw = t["highway"].orEmpty()
        if (hw == "motorway" || hw == "motorway_link" || hw == "service") return false
        if (t["sidewalk"] in NONE || t["sidewalk:both"] in NONE) return false
        return !(t["sidewalk:left"] in NONE && t["sidewalk:right"] in NONE)
    }

    /** Freeways and their ramps, which have a color of their own. */
    fun isFreeway(t: Map<String, String>): Boolean = t["highway"]?.removeSuffix("_link") in setOf("motorway", "trunk")

    /** Streets on the ground, and service roads that are no parking aisles, driveways or drive-throughs. A bridge is drawn by the paint
     *  above the map's own bridges, so it never grows into the street under it. */
    fun drawn(t: Map<String, String>): Boolean {
        val hw = t["highway"] ?: return false
        if (hw == "service") { if (t["service"] in setOf("parking_aisle", "driveway", "drive-through", "emergency_access")) return false }
        else if (!CLASSES.matches(hw)) return false
        return t["tunnel"].let { it == null || it == "no" } && t["bridge"].let { it == null || it == "no" } && PaintedRoads.paintLayer(t) == 0
    }
}
