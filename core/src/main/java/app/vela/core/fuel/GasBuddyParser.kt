package app.vela.core.fuel

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant

/** Reads the `LocationBySearchTerm` reply. Null means "not a usable answer"; an empty list is a real "no stations". */
internal object GasBuddyParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val PLAUSIBLE = mapOf(FuelUnit.PER_GALLON to 0.5..25.0, FuelUnit.PER_LITER to 0.3..6.0)

    fun parse(body: String): List<FuelStation>? {
        val root = runCatching { json.parseToJsonElement(body).obj() }.getOrNull() ?: return null
        val results = root["data"].obj()?.get("locationBySearchTerm").obj()?.get("stations").obj()?.get("results").arr()
            ?: return null
        return results.mapNotNull { runCatching { station(it) }.getOrNull() }
    }

    private fun station(e: JsonElement): FuelStation? {
        val o = e.obj() ?: return null
        val id = o["id"].str()?.takeIf { it.isNotBlank() } ?: return null
        val name = o["name"].str()?.takeIf { it.isNotBlank() } ?: return null
        val a = o["address"].obj()
        val country = a?.get("country").str()
        val rawUnit = o["priceUnit"].str().orEmpty()
        val brands = o["brands"].arr()?.mapNotNull { it.obj()?.get("name").str() }.orEmpty()
        val location = o["latitude"].num()?.let { la -> o["longitude"].num()?.let { ln -> LatLng(la, ln) } }
        val city = listOfNotNull(a?.get("locality").str(), listOfNotNull(a?.get("region").str(), a?.get("postalCode").str()).joinToString(" ").ifBlank { null })
        val address = (listOfNotNull(a?.get("line1").str()) + city).joinToString(", ").ifBlank { null }
        val grades = o["prices"].arr().orEmpty().mapNotNull { grade(it.obj(), rawUnit, country) }
        return FuelStation(
            id = id, name = name, brand = brands.firstOrNull { it.equals(name, ignoreCase = true) } ?: brands.firstOrNull() ?: name,
            address = address, location = location, country = country, grades = grades,
        )
    }

    /** Credit price first, cash when there is no credit price; 0 and null mean "unknown". */
    private fun grade(p: JsonObject?, rawUnit: String, country: String?): FuelGrade? {
        p ?: return null
        val name = (p["longName"].str() ?: return null).trim().ifEmpty { return null }
        val side = listOf(p["credit"].obj(), p["cash"].obj()).firstOrNull { (it?.get("price").num() ?: 0.0) > 0.0 } ?: return null
        val raw = side["price"].num() ?: return null
        val (unit, major) = when (rawUnit) {
            "dollars_per_gallon" -> FuelUnit.PER_GALLON to raw
            "cents_per_liter" -> FuelUnit.PER_LITER to raw / 100.0
            else -> return null
        }
        if (major !in PLAUSIBLE.getValue(unit)) return null
        val currency = when (country) { "US" -> "USD"; "CA" -> "CAD"; "MX" -> "MXN"; else -> null }
        val posted = side["postedTime"].str()?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        return FuelGrade(name, major, unit, currency, raw, rawUnit, posted)
    }
}

private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
private fun JsonElement?.arr(): JsonArray? = this as? JsonArray
private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.doubleOrNull
