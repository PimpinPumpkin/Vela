package app.vela.core.source

import app.vela.core.model.Place
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray

/**
 * City business licenses that end shop by shop. Why only these two: France's register called a living restaurant closed because its company
 * had changed (1 of 7 well-known ones), Norway's does not list closed shops (0 of 50), New York's has no restaurants, others record no closing.
 */
internal object RegisterDefaults {
    val ALL = mapOf(
        "registerus" to mapOf("breaker" to "REGISTERUS", "label" to "San Francisco business register", "hosts" to "data.sfgov.org", "boxes" to "37.7,-122.53,37.84,-122.35", "digits" to "4", "timeoutMs" to "8000",
            "url" to "https://data.sfgov.org/resource/g8m3-pdis.json?\$select=dba_name,full_business_address,location_end_date,dba_end_date,location&\$where=within_circle(location,{LAT},{LNG},80)&\$q={NAME}&\$limit=200", "mark" to "^[",
            "name" to "dba_name", "address" to "full_business_address", "lng" to "location.coordinates.0", "lat" to "location.coordinates.1", "end" to "location_end_date|dba_end_date", "zone" to "America/Los_Angeles"),
        "registerca" to mapOf("breaker" to "REGISTERCA", "label" to "City of Vancouver licenses", "hosts" to "opendata.vancouver.ca", "boxes" to "49.19,-123.27,49.32,-123.02", "digits" to "4",
            "url" to "https://opendata.vancouver.ca/api/explore/v2.1/catalog/datasets/business-licences/records?where=within_distance(geom,geom%27POINT({LNG}%20{LAT})%27,80m)%20and%20search(businesstradename,%22{NAME}%22)%20and%20expireddate%3E%3Dnow()&order_by=issueddate%20desc&limit=100",
            "mark" to "\"results\"", "rows" to "results", "name" to "businesstradename", "address" to "house+street", "lng" to "geo_point_2d.lon", "lat" to "geo_point_2d.lat", "state" to "status", "gone" to "Gone Out of Business,Cancelled"),
    )
}

/** The register that says [place] has closed, or null: not listed, or any license under the same name at the same spot still runs (a new owner). A hint for a place nothing else says anything about, never a fact beside another source. */
suspend fun LiveSources.closedBy(place: Place, enabled: (String) -> Boolean): String? = withContext(Dispatchers.IO) {
    RegisterDefaults.ALL.keys.firstOrNull { serves(it, place.location, enabled) }?.let { key ->
        ask(key, place.category) {
            val r = rules
            reply(url("url", place.location, "NAME" to place.name.replace("\"", "").take(60)), 7 * 86_400_000L) { body, _ ->
                val all = SourceText.json(body).let { if (r.text("rows").isEmpty()) it else it.at(r.text("rows")) } as? JsonArray ?: return@reply null
                val mine = all.filter { e -> e.text(r.text("name"))?.let { SourceMatch.score(place, SourceHit(it, LiveText.point(e, r), LiveText.joined(e, r.text("address")))) > 0.0 } == true }
                val ended = mine.count { e -> if (r.text("gone").isNotEmpty()) e.text(r.text("state")) in r.list("gone") else LiveText.time(e.at(r.text("end")), r.text("zone"), local = false)?.let { it < now() } == true }
                listOf(r.text("label").takeIf { mine.isNotEmpty() && ended == mine.size })
            }?.first()
        }
    }
}
