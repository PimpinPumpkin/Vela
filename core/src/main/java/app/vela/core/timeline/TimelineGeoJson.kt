package app.vela.core.timeline

import java.time.Instant

/**
 * GeoJSON (RFC 7946) for one day: the whole track as one LineString plus one feature per visit
 * (a Point at its center) and per trip (a LineString sliced from the day's fixes). Coordinates
 * are [lng, lat] per the spec. Names and modes are the day view's effective values, so a rename
 * or a mode correction shows in the export; the trip path still comes from the detected
 * (startMs, endMs) range in the CSV, like the day map draws it.
 */
object TimelineGeoJson {
    fun of(points: List<TimelinePoint>, visits: List<StoredVisit>, trips: List<StoredTrip>, name: String): String = buildString {
        append("{\"type\":\"FeatureCollection\",\"features\":[")
        var first = true
        fun emit(feature: String) {
            if (!first) append(',')
            first = false
            append(feature)
        }
        val sorted = points.sortedBy { it.t }
        if (sorted.size >= 2) {
            emit("{\"type\":\"Feature\",\"properties\":{\"kind\":\"track\",\"name\":" + str(name) + "}," +
                "\"geometry\":{\"type\":\"LineString\",\"coordinates\":[" + sorted.joinToString(",") { coord(it.lat, it.lng) } + "]}}")
        }
        for (v in visits.sortedBy { it.effectiveStartMs() }) {
            emit("{\"type\":\"Feature\",\"properties\":{\"kind\":\"visit\"" +
                ",\"name\":" + (v.effectiveLabel()?.let { str(it) } ?: "null") +
                ",\"start\":" + str(Instant.ofEpochMilli(v.effectiveStartMs()).toString()) +
                ",\"end\":" + str(Instant.ofEpochMilli(v.effectiveEndMs()).toString()) + "}" +
                ",\"geometry\":{\"type\":\"Point\",\"coordinates\":[" + coord(v.lat, v.lng) + "]}}")
        }
        for (t in trips.sortedBy { it.effectiveStartMs() }) {
            val path = sorted.filter { it.t in t.startMs..t.endMs }
            if (path.size < 2) continue
            emit("{\"type\":\"Feature\",\"properties\":{\"kind\":\"trip\"" +
                ",\"mode\":" + str(t.effectiveMode().name.lowercase()) +
                ",\"distance_m\":" + String.format(java.util.Locale.US, "%.1f", t.distanceM) +
                ",\"start\":" + str(Instant.ofEpochMilli(t.effectiveStartMs()).toString()) +
                ",\"end\":" + str(Instant.ofEpochMilli(t.effectiveEndMs()).toString()) + "}" +
                ",\"geometry\":{\"type\":\"LineString\",\"coordinates\":[" + path.joinToString(",") { coord(it.lat, it.lng) } + "]}}")
        }
        append("]}")
    }

    private fun coord(lat: Double, lng: Double) =
        "[" + String.format(java.util.Locale.US, "%.6f", lng) + "," + String.format(java.util.Locale.US, "%.6f", lat) + "]"

    private fun str(s: String) = buildString(s.length + 2) {
        append('"')
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u" + c.code.toString(16).padStart(4, '0')) else append(c)
            }
        }
        append('"')
    }
}
