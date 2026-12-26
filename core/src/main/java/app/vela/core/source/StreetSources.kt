package app.vela.core.source

import app.vela.core.data.BingStreetside
import app.vela.core.data.BingWalk
import app.vela.core.model.LatLng
import app.vela.core.model.StreetViewPano
import app.vela.core.model.StreetViewLink
import app.vela.core.model.distanceTo
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.number
import app.vela.core.source.SourceText.rows
import app.vela.core.source.SourceText.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.roundToInt

/**
 * Street pictures of sites that cover a country Google and Bing leave out or show old (Naver and KakaoMap in South Korea, Yandex from Istanbul to
 * Almaty, Panoramax in France). Same form as [LiveDefaults].
 */
internal object StreetDefaults {
    val ALL = mapOf(
        "streetnaver" to mapOf("breaker" to "NAVERPANO", "switch" to "naver", "label" to "Naver", "hosts" to "map.naver.com,panorama.map.naver.com", "boxes" to "33,124.5,38.7,131.9", "digits" to "5",
            "zone" to "Asia/Seoul", "referer" to "https://map.naver.com/", "url" to "https://map.naver.com/p/api/panorama/nearby/{LNG}/{LAT}/3", "mark" to "\"features\"", "rows" to "features",
            "id" to "properties.id", "lng" to "geometry.coordinates.0", "lat" to "geometry.coordinates.1", "date" to "properties.photodate", "north" to "properties.camera_angle.1",
            "urlLinks" to "https://panorama.map.naver.com/metadataV3/basic/{ID}?lang=en", "markLinks" to "\"camera_angle\"", "links" to "links", "linkId" to "id", "linkLat" to "latitude", "linkLng" to "longitude",
            "strip" to "https://panorama.pstatic.net/image/{ID}/512/P", "tile" to "https://panorama.pstatic.net/image/{ID}/512/M/{FACE}/{X}/{Y}", "width" to "2048"),
        "streetkakao" to mapOf("breaker" to "KAKAOVIEW", "switch" to "kakao", "label" to "KakaoMap", "hosts" to "rv.map.kakao.com", "boxes" to "33,124.5,38.7,131.9", "digits" to "5",
            "zone" to "Asia/Seoul", "referer" to "https://map.kakao.com/", "mark" to "\"street_view\"", "rows" to "street_view.streetList",
            "url" to "https://rv.map.kakao.com/roadview-search/v2/nodes?PX={LNG}&PY={LAT}&RAD=50&PAGE_SIZE=50&INPUT=wgs&TYPE=w&SERVICE=glpano",
            "id" to "img_path", "lng" to "wgsx", "lat" to "wgsy", "date" to "shot_date", "north" to "angle", "turn" to "180", // the picture begins at that bearing
            "tile" to "https://map0.daumcdn.net/map_roadview{ID}.jpg", "width" to "1280"),
        "streetyandex" to mapOf("breaker" to "YANDEXPANO", "switch" to "yandex", "label" to "Yandex", "hosts" to "api-maps.yandex.ru", "boxes" to "35.8,25.6,42.2,44.9;41.2,37,77,180;50,27.5,70,60;37,55.5,56,88;51.2,23.1,56.2,32.8", "digits" to "5",
            "url" to "https://api-maps.yandex.ru/services/panoramas/1.x/?l=stv&lang=en_US&ll={LNG},{LAT}&origin=userAction&provider=streetview", "mark" to "\"status\"", "rows" to "data.Data", "none" to "\"code\":404",
            "id" to "panoramaId", "lng" to "Point.coordinates.0", "lat" to "Point.coordinates.1", "date" to "timestamp", "north" to "EquirectangularProjection.Origin.0", "turn" to "180",
            "middle" to "EquirectangularProjection.Origin.1", "zooms" to "Images.Zooms", "image" to "Images.imageId", "tile" to "https://pano.maps.yandex.net/{ID}/{Z}.{X}.{Y}",
            "links" to "data.Annotation.Graph.Nodes", "linkId" to "panoid", "linkLat" to "lat", "linkLng" to "lon", "width" to "1792"),
        "streetpanoramax" to mapOf("breaker" to "PANORAMAX", "switch" to "panoramax", "label" to "Panoramax", "hosts" to "api.panoramax.xyz", "boxes" to "41.3,-5.2,51.2,9.7", "digits" to "5",
            "url" to "https://api.panoramax.xyz/api/search?place_position={LNG},{LAT}&place_distance=0-60&limit=30", "mark" to "\"features\"", "rows" to "features", "ok" to "properties.pers:interior_orientation.field_of_view=360",
            "id" to "id", "lng" to "geometry.coordinates.0", "lat" to "geometry.coordinates.1", "date" to "properties.datetime", "north" to "properties.view:azimuth", "by" to "properties.geovisio:producer",
            "picture" to "assets.sd.href", "width" to "2048"),
    )
}

/** One piece of a panorama and where its corner lies; [whole] = it is the whole picture, whatever its size. */
class StreetTile(val url: String, val x: Int, val y: Int, val whole: Boolean = false)

/**
 * A panorama of one of these sites. [tiles] make up the full picture, [width] wide and half as high, its middle at the pano's heading; with a [strip] they make up
 * six cube faces side by side instead (left, front, right, back, down, up; [FACE] px each), and [strip] is the same small in one file.
 */
class StreetShot(val pano: StreetViewPano, val referer: String, val width: Int, val tiles: List<StreetTile>, val strip: String? = null) {
    companion object {
        const val PREFIX = "local:"; const val FACE = 1024; const val TILE = 512

        /** Whether a pano came from here: such an id is never asked of Google or Bing. */
        fun isLocal(panoId: String): Boolean = panoId.startsWith(PREFIX)

        private const val NEWER_MONTHS = 24
        private const val NEWER_WITHIN_M = 30.0

        private fun month(p: StreetViewPano): Int? = p.captureYear?.let { y -> p.captureMonth?.let { y * 12 + it - 1 } }

        /** Google's picture is old enough that another could be more than two years newer ([nowMonth] = year * 12 + month from 0): only then is a site asked. */
        fun isOld(google: StreetViewPano, nowMonth: Int): Boolean = month(google)?.let { nowMonth - it > NEWER_MONTHS } == true

        /** [local] opens instead of [google]: more than two years newer, both dated, and within 30 m of the point asked for. */
        fun goesFirst(local: StreetViewPano, google: StreetViewPano, at: LatLng): Boolean {
            val a = month(local); val b = month(google)
            return a != null && b != null && a - b > NEWER_MONTHS && LatLng(local.lat, local.lng).distanceTo(at) <= NEWER_WITHIN_M
        }
    }
}

/** The best panorama around [at] on the first of these sites that has one within 60 m; [id] = the one a walk link names. */
suspend fun LiveSources.street(at: LatLng, id: String?, enabled: (String) -> Boolean): StreetShot? = withContext(Dispatchers.IO) {
    val site = id?.removePrefix(StreetShot.PREFIX)?.substringBefore(':')
    StreetDefaults.ALL.keys.filter { (site == null || it == site) && serves(it, at, enabled) }.firstNotNullOfOrNull { key -> ask(key) { StreetReaders.shot(this, at, id) } }
}

internal object StreetReaders {
    private const val DAY_MS = 86_400_000L
    private const val YEAR_MS = 365.0 * DAY_MS

    private class Seen(val name: String, val e: JsonElement, val at: LatLng, val taken: Long)

    /** A picture around the one shown; [taken] where the site says when. */
    private class Step(val name: String, val at: LatLng, val taken: Long?)

    /** The arrows, chosen as for Bing's pictures ([BingWalk]): from where the pictures around stand. */
    private fun walk(from: Seen, heading: Double, near: List<Step>): List<StreetViewLink> {
        val steps = near.filter { it.name != from.name }
        fun bubble(id: Int, at: LatLng, taken: Long?) = BingStreetside.Bubble(id.toLong(), at, heading, null, null, taken)
        val by = steps.mapIndexed { i, s -> bubble(i, s.at, s.taken) }
        return BingWalk.links(bubble(-1, from.at, from.taken.takeIf { steps.any { it.taken != null } }), by).mapNotNull { l ->
            by.indexOfFirst { BingStreetside.id(it) == l.panoId }.takeIf { it >= 0 }?.let { l.copy(panoId = steps[it].name) }
        }
    }

    suspend fun shot(ask: LiveAsk, at: LatLng, want: String?): StreetShot? {
        val r = ask.rules
        val (seen, listed) = ask.reply(ask.url("url", at), DAY_MS) { body, _ ->
            val top = SourceText.json(body) ?: return@reply null
            val list = top.at(r.text("rows")) ?: return@reply null
            val all = (if (list is JsonArray) list else listOf(list)).filter { LiveText.holds(it, r.text("ok")) }.mapNotNull { e ->
                val p = LiveText.point(e, r); val taken = LiveText.time(e.at(r.text("date")), r.text("zone"), local = false)
                val name = LiveText.plain(e, r.text("id"))
                if (p == null || taken == null || name == null || taken > ask.now() + DAY_MS || p.distanceTo(at) > 60) null else Seen("${StreetShot.PREFIX}${r.key}:$name", e, p, taken)
            }
            all to links(top, r)
        } ?: return null
        // Newer counts like nearer: a year is worth five meters.
        val best = seen.firstOrNull { it.name == want } ?: seen.minByOrNull { it.at.distanceTo(at) + (ask.now() - it.taken) / YEAR_MS * 5 } ?: return null
        val id = LiveText.plain(best.e, r.text("id")).orEmpty()
        val near = when {
            r.text("urlLinks").isNotEmpty() -> ask.reply(r.url("urlLinks", "ID" to id), DAY_MS, r.text("markLinks")) { b, _ -> SourceText.json(b)?.let { links(it, r) } }.orEmpty()
            else -> listed + seen.map { Step(it.name, it.at, it.taken) }
        }
        val heading = ((best.e.number(r.text("north")) ?: return null) + r.number("turn", 0L) + 360.0) % 360.0
        val width = r.number("width", 2048L).toInt()
        val date = Instant.ofEpochMilli(best.taken).atZone(ZoneOffset.UTC)
        val pano = StreetViewPano(
            panoId = best.name, lat = best.at.lat, lng = best.at.lng, headingDeg = heading, copyright = listOfNotNull(r.text("label"), best.e.text(r.text("by"))).joinToString(", "),
            captureYear = date.year, captureMonth = date.monthValue, neighbors = walk(best, heading, near),
        )
        fun url(rule: String, vararg p: Pair<String, Any>) = p.fold(r.text(rule)) { u, (k, v) -> u.replace("{$k}", "$v") }
        val strip = if (r.text("strip").isEmpty()) null else url("strip", "ID" to id)
        val tiles = when {
            strip != null -> "lfrbdu".flatMapIndexed { i, f -> (0..3).map { t -> StreetTile(url("tile", "ID" to id, "FACE" to f, "X" to t % 2 + 1, "Y" to t / 2 + 1), i * StreetShot.FACE + t % 2 * StreetShot.TILE, t / 2 * StreetShot.TILE) } }
            r.text("zooms").isNotEmpty() -> pyramid(best.e, r, width) { z, x, y -> url("tile", "ID" to best.e.text(r.text("image")).orEmpty(), "Z" to z, "X" to x, "Y" to y) } ?: return null
            else -> listOf(StreetTile(if (r.text("picture").isEmpty()) url("tile", "ID" to id) else SourceCheck.link(best.e.text(r.text("picture"))) ?: return null, 0, 0, whole = true))
        }
        return StreetShot(pano, r.text("referer"), width, tiles, strip)
    }

    private fun links(top: JsonElement, r: SourceRules): List<Step> = top.rows(r.text("links")).mapNotNull { n ->
        val lat = n.number(r.text("linkLat")); val lng = n.number(r.text("linkLng")); val id = LiveText.plain(n, r.text("linkId"))
        if (lat == null || lng == null || id == null) null else Step("${StreetShot.PREFIX}${r.key}:$id", LatLng(lat, lng), null)
    }

    /** The level of the pyramid that is [width] wide, laid where it belongs on a whole sphere: these pictures end some way above the ground. */
    private fun pyramid(e: JsonElement, r: SourceRules, width: Int, url: (Int, Int, Int) -> String): List<StreetTile>? {
        val level = e.rows(r.text("zooms")).firstOrNull { it.number("width")?.toInt() == width } ?: return null
        val height = level.number("height")?.toInt()?.takeIf { it in width / 8..width / 2 } ?: return null
        val z = level.number("level")?.toInt() ?: return null; val middle = e.number(r.text("middle"))?.takeIf { it in -60.0..60.0 } ?: return null
        val top = ((90 - middle) / 360 * width - height / 2.0).roundToInt().coerceIn(0, width / 2 - height)
        return (0..(height - 1) / 256).flatMap { y -> (0..(width - 1) / 256).map { x -> StreetTile(url(z, x, y), x * 256, top + y * 256) } }
    }
}
