package app.vela.ui

import android.content.Context
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.transit.LineLabel
import app.vela.core.transit.ZipDirectory
import app.vela.ui.LiveVehicles.Feed
import app.vela.ui.LiveVehicles.RouteInfo
import app.vela.ui.LiveVehicles.ShapeTrack
import app.vela.ui.LiveVehicles.TripInfo
import app.vela.ui.VehicleColors.normColor
import app.vela.ui.VehicleColors.routeColor
import app.vela.ui.VehicleFeedReader.open
import app.vela.ui.VehicleFeedReader.readCapped
import app.vela.ui.VehicleTrack.decodeTrack
import app.vela.ui.VehicleTrack.simplifyShape
import app.vela.ui.VehicleTrack.trackLengths
import java.io.File
import java.util.zip.ZipInputStream

/**
 * What an agency's schedule says about the trips its live feed names: the line, its color and the route's shape. The zip is large, so only
 * routes.txt, trips.txt and shapes.txt are read, streamed, into three small files per feed in the app's files (`live_vehicles/`), once a week.
 */
internal object VehicleSchedule {
    internal const val INDEX_MAX_AGE_MS = 7L * 24 * 3600 * 1000
    internal const val INDEX_RETRY_MS = 24L * 3600 * 1000
    internal const val INDEX_FAIL_RETRY_MS = 30L * 60 * 1000 // a failed refresh tries again after this
    internal const val STATIC_ZIP_MAX_BYTES = 50L * 1024 * 1024 // a bigger schedule zip is refused

    /** A schedule zip refused on mobile data for being past [METERED_ZIP_MAX_BYTES], so it is not asked again until the phone is on an unmetered link. */
    internal class ZipTooBig(message: String) : java.io.IOException(message)
    /** A schedule over the full download cap. */
    internal class OverCap(message: String) : IllegalStateException(message)

    internal const val METERED_ZIP_MAX_BYTES = 5L * 1024 * 1024
    internal val meteredTooBig = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    internal val buildFailedMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * The biggest schedule zip (and catalog) that may download now, 0 for none. Offline: none.
     * Under Low data on a metered link: only up to [METERED_ZIP_MAX_BYTES] (about three in four
     * schedules). Otherwise the full cap. Live positions use any link.
     */
    internal fun zipCapBytes(online: Boolean, metered: Boolean, lowData: Boolean): Long = when {
        !online -> 0L
        lowData && metered -> METERED_ZIP_MAX_BYTES
        else -> STATIC_ZIP_MAX_BYTES
    }

    // ---- When a copy is behind, and how soon it may be fetched again ----

    /**
     * Whether the index no longer fits what the live feed says. Only trip ids count: a new schedule period renumbers the trips and keeps the
     * route ids, so a route match says nothing about the copy's age. A feed that names no trips is judged by its routes. Under half matched,
     * or with [onMirror] (the catalog's copy, with the agency's own address at hand) under 98 percent. Fewer than 5 such vehicles decide nothing.
     */
    internal fun scheduleStale(fixes: List<LiveVehicles.Fix>, index: Map<String, TripInfo>, routes: Map<String, RouteInfo>?, onMirror: Boolean): Boolean {
        val byTrip = fixes.filter { !it.tripId.isNullOrEmpty() }
        val judged = byTrip.ifEmpty { fixes.filter { !it.routeId.isNullOrEmpty() } }
        if (judged.size < 5) return false
        val matched = judged.count { if (byTrip.isEmpty()) routes?.containsKey(it.routeId) == true else index.containsKey(it.tripId) }
        return matched * 2 < judged.size || (onMirror && matched * 100 < judged.size * 98)
    }

    /**
     * The wait after a fetch out of turn: half an hour when nothing was [built]; a week when the address asked first answered with a copy that
     * still does not fit (the feed numbers its trips differently, so the same download again would not help); else a day.
     */
    internal fun refreshWaitMs(built: Boolean, fromFirstAddress: Boolean, stillStale: Boolean): Long = when {
        !built -> INDEX_FAIL_RETRY_MS
        fromFirstAddress && stillStale -> INDEX_MAX_AGE_MS
        else -> INDEX_RETRY_MS
    }

    /** Holds the earliest time of the next fetch out of turn, so the wait outlives the app. Its being there also says the mirror was found behind. */
    internal fun refreshMark(context: Context, feed: Feed) = File(File(context.filesDir, "live_vehicles"), "${feed.id}.retry")

    /** The address each feed's index was last built from in this run. */
    internal val builtFrom = java.util.concurrent.ConcurrentHashMap<String, String>()

    // ---- Static trip index ----

    internal fun indexFile(context: Context, feed: Feed) = File(File(context.filesDir, "live_vehicles"), "${feed.id}.tsv")

    /** Reads the trip index, downloading it first when missing, stale, or [force]d, as long as the zip is no bigger than [maxZipBytes] (0 = no download now). [unmetered]: one over that may be read whole. */
    internal fun loadIndex(context: Context, feed: Feed, force: Boolean, maxZipBytes: Long, unmetered: Boolean): Map<String, TripInfo> {
        val f = indexFile(context, feed)
        val fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < INDEX_MAX_AGE_MS
        // An index whose shapes or routes file went missing rebuilds on the next allowed download.
        val auxMissing = !shapesFile(context, feed).exists() || !routesFile(context, feed).exists()
        val nowMs = System.currentTimeMillis()
        // A download that just failed is not repeated on every poll: a feed with a dead schedule link would pull up to the cap each time.
        val coolingDown = nowMs - (buildFailedMs[feed.id] ?: 0L) < INDEX_FAIL_RETRY_MS
        // An earlier run found this feed's mirror behind: the weekly fetch asks the agency first too, not the old copy.
        if (refreshMark(context, feed).exists()) preferDirect += feed.id
        if ((force || !fresh || auxMissing) && maxZipBytes > 0L && !coolingDown) runCatching { builtFrom[feed.id] = buildIndexFromAny(feed, f, maxZipBytes, unmetered) }
            .onFailure {
                buildFailedMs[feed.id] = nowMs
                if (it is ZipTooBig) meteredTooBig += feed.id
                android.util.Log.w("VelaLive", "trip index download failed for ${feed.id}", it)
            }
        if (!f.exists()) return emptyMap()
        val out = HashMap<String, TripInfo>(32_768)
        // A national feed repeats the same route, headsign, shape and route id on hundreds of thousands of trips: one shared String per
        // distinct value (a 643,000-trip index held 3.9 million Strings, about 105 MB, and pushed the launch heap near its limit).
        val pool = HashMap<String, String>(4_096)
        fun shared(s: String): String = pool.getOrPut(s) { s }
        f.forEachLine { line ->
            parseTripLine(line)?.let { (tripId, info) ->
                out[tripId] = TripInfo(shared(info.route), info.type, shared(info.headsign), info.shapeId?.let { shared(it) }, shared(info.routeId))
            }
        }
        return out
    }

    /** One index line: trip_id TAB route TAB type TAB headsign [TAB shape_id [TAB route_id]]. Old files omit the last two. */
    internal fun parseTripLine(line: String): Pair<String, TripInfo>? {
        val p = line.split('\t')
        if (p.size < 4 || p[0].isEmpty()) return null
        val shapeId = p.getOrNull(4)?.takeIf { it.isNotEmpty() }
        return p[0] to TripInfo(p[1], p[2].toIntOrNull() ?: 3, p[3], shapeId, p.getOrNull(5).orEmpty())
    }

    internal fun shapesFile(context: Context, feed: Feed) = File(File(context.filesDir, "live_vehicles"), "${feed.id}-shapes.tsv")
    internal fun routesFile(context: Context, feed: Feed) = File(File(context.filesDir, "live_vehicles"), "${feed.id}-routes.tsv")

    // ---- Routes: label, type and colors by route_id (vehicles without a trip id are labeled from here) ----

    /** One routes.txt line of the routes file: route_id TAB label TAB type TAB color TAB text color (colors `#rrggbb` or empty). */
    internal fun routeLine(id: String, r: RouteInfo): String {
        fun clean(x: String) = x.replace('\t', ' ').replace('\n', ' ')
        return clean(id) + "\t" + clean(r.label) + "\t" + r.type + "\t" + (r.color ?: "") + "\t" + (r.textColor ?: "")
    }

    internal fun parseRouteLine(line: String): Pair<String, RouteInfo>? {
        val p = line.split('\t')
        if (p.size < 3 || p[0].isEmpty()) return null
        return p[0] to RouteInfo(p[1], p[2].toIntOrNull() ?: 3, p.getOrNull(3)?.let { routeColor(it) }, p.getOrNull(4)?.let { normColor(it) })
    }

    /** Reads the routes file; missing or unreadable is an empty map (labels then come from the trips index alone). */
    internal fun loadRoutes(file: File): Map<String, RouteInfo> {
        if (!file.exists()) return emptyMap()
        val out = HashMap<String, RouteInfo>()
        runCatching { file.forEachLine { line -> parseRouteLine(line)?.let { (id, info) -> out[id] = info } } }
        return out
    }

    /** routes.txt rows from [reader] (header first): label is the short name, else the long name. */
    internal fun parseRoutesCsv(reader: java.io.BufferedReader): Map<String, RouteInfo> {
        val header = csv(reader.readLine()?.removePrefix("\uFEFF").orEmpty())
        val id = header.indexOf("route_id"); val short = header.indexOf("route_short_name")
        val long = header.indexOf("route_long_name"); val type = header.indexOf("route_type")
        val color = header.indexOf("route_color"); val text = header.indexOf("route_text_color")
        val out = HashMap<String, RouteInfo>()
        var line = reader.readLine()
        while (line != null) {
            val r = csv(line)
            val rid = r.getOrNull(id)?.trim() // a padded route_id ("     17563") must still meet the live feed's "17563"
            if (rid != null) {
                val shortName = r.getOrNull(short).orEmpty(); val longName = r.getOrNull(long).orEmpty()
                // No short name: the long name stands whole (as it always has); a short name that is an identifier gives way to the long name, shortened.
                val label = if (shortName.isBlank()) longName else LineLabel.of(shortName, longName)
                out[rid] = RouteInfo(
                    label, r.getOrNull(type)?.toIntOrNull() ?: 3,
                    r.getOrNull(color)?.let { routeColor(it) }, r.getOrNull(text)?.let { normColor(it) },
                )
            }
            line = reader.readLine()
        }
        return out
    }

    /** Loads id TAB polyline shapes; a missing file means no prediction, not a crash. */
    internal fun loadShapes(file: File): Map<String, ShapeTrack> {
        if (!file.exists()) return emptyMap()
        val out = HashMap<String, ShapeTrack>()
        runCatching {
            file.forEachLine { line ->
                val tab = line.indexOf('\t')
                if (tab <= 0) return@forEachLine
                val id = line.substring(0, tab)
                val poly = line.substring(tab + 1)
                if (id.isEmpty() || poly.isEmpty()) return@forEachLine
                val pts = decodeTrack(poly)
                if (pts.isEmpty()) return@forEachLine
                val (cum, total) = trackLengths(pts)
                out[id] = ShapeTrack(pts, cum.toDoubleArray(), total)
            }
        }
        return out
    }

    internal fun loadShapes(context: Context, feed: Feed): Map<String, ShapeTrack> =
        loadShapes(shapesFile(context, feed))

    /** Streams the static GTFS zip and writes `trip_id \t route short name \t route_type \t headsign \t shape_id`,
     *  plus `<feed id>-shapes.tsv` beside it (one line per shape: id TAB encoded polyline, precision 5).
     *
     *  Memory: trips.txt is read first for the shape ids its trips use; shapes.txt is then streamed
     *  one run of rows at a time (the file is normally grouped by shape_id), so only the current
     *  shape's points are ever held - never the whole file as boxed Triples. A repeated shape id
     *  keeps its longer run. */
    /** Schedule addresses to try, in order: the mirror, then the agency's own file; the own file first once this session found the mirror stale. */
    internal fun staticUrls(feed: Feed, preferDirect: Boolean): List<String> {
        val urls = listOf(feed.staticGtfsUrl, feed.staticDirectUrl).filter { it.isNotEmpty() }
        return if (preferDirect) urls.reversed() else urls
    }

    /** Builds the index from the first address that gives one, and returns that address. */
    internal fun buildIndexFromAny(feed: Feed, out: File, maxZipBytes: Long, unmetered: Boolean): String {
        var last: Throwable? = null
        var tooBig: ZipTooBig? = null
        var overCapUrl: String? = null
        for (u in staticUrls(feed, feed.id in preferDirect)) {
            try { buildIndex(feed, out, maxZipBytes, u); return u } catch (e: ZipTooBig) {
                // A schedule over the cap: only routes.txt and trips.txt are fetched, by range request, where the server allows it.
                tooBig = e
                try { buildIndexRanged(feed, out, maxZipBytes, u); return u } catch (r: ZipTooBig) { tooBig = r } catch (r: Exception) { last = r }
            } catch (e: OverCap) {
                last = e
                if (overCapUrl == null) overCapUrl = u
                try { buildIndexRanged(feed, out, maxZipBytes, u); return u } catch (r: Exception) { last = r }
            } catch (e: Exception) { last = e }
        }
        // No address answers ranges: read the first over-cap archive forward and keep only routes and trips. Up to [STREAM_MAX_BYTES], so never on a metered link.
        overCapUrl?.takeIf { unmetered }?.let { try { buildIndexStreamed(feed, out, it); return it } catch (r: Exception) { last = r } }
        throw tooBig ?: last ?: IllegalStateException("no schedule address")
    }

    /** A server that ignores Range (it answers 200), or an archive whose directory cannot be read (zip64). */
    internal class NoRanges : java.io.IOException("range requests not usable")
    /** Trip rows written by a ranged build; a longer trips.txt keeps its first rows (a vehicle with a route id still gets its line from the routes file). */
    internal const val RANGED_MAX_TRIP_ROWS = 2_000_000
    internal const val RANGED_DIR_MAX = 4_000_000

    internal fun rangeBytes(url: String, range: String, maxBytes: Int): ByteArray {
        val c = open(url, range)
        try {
            if (c.responseCode != 206) throw NoRanges()
            return readCapped(c.inputStream, maxBytes)
        } finally { c.disconnect() }
    }

    /** Streams one stored or deflated zip member, fetched by range request, to [block] as lines of text. */
    internal fun <T> withMember(url: String, m: ZipDirectory.Member, block: (java.io.BufferedReader) -> T): T {
        if (m.compressed <= 0L) error("empty ${m.name}")
        val skip = ZipDirectory.dataOffset(rangeBytes(url, "bytes=${m.localOffset}-${m.localOffset + ZipDirectory.LOCAL_FIXED - 1}", 64))
        if (skip < 0) error("bad local header")
        val start = m.localOffset + skip
        val c = open(url, "bytes=$start-${start + m.compressed - 1}")
        try {
            if (c.responseCode != 206) throw NoRanges()
            val raw: java.io.InputStream = when (m.method) {
                8 -> java.util.zip.InflaterInputStream(c.inputStream.buffered(), java.util.zip.Inflater(true))
                0 -> c.inputStream
                else -> error("zip method ${m.method}")
            }
            return block(raw.bufferedReader())
        } finally { c.disconnect() }
    }

    /**
     * The index of a schedule over the size cap: the zip's directory from its last 64 KB, then routes.txt and trips.txt only (measured on five
     * feeds of 66 to 559 MB: 0.7 to 8.5 MB compressed, 9 to 83 MB of text). The trips are written as they are read, so memory holds the routes
     * map alone; the shapes file stays empty (no shape prediction for such a feed). The download is capped by [maxZipBytes] like a whole zip.
     */
    internal fun buildIndexRanged(feed: Feed, out: File, maxZipBytes: Long, url: String) {
        out.parentFile?.mkdirs()
        val tail = rangeBytes(url, "bytes=-${ZipDirectory.TAIL_BYTES}", ZipDirectory.TAIL_BYTES + 16)
        val eocd = ZipDirectory.eocd(tail) ?: throw NoRanges()
        if (eocd.dirSize <= 0L || eocd.dirSize > RANGED_DIR_MAX) throw NoRanges()
        val dir = rangeBytes(url, "bytes=${eocd.dirOffset}-${eocd.dirOffset + eocd.dirSize - 1}", RANGED_DIR_MAX)
        val members = ZipDirectory.members(dir, eocd.entries)
        val rm = members.firstOrNull { it.name.substringAfterLast('/') == "routes.txt" } ?: error("no routes.txt")
        val tm = members.firstOrNull { it.name.substringAfterLast('/') == "trips.txt" } ?: error("no trips.txt")
        if (rm.compressed + tm.compressed > maxZipBytes) throw ZipTooBig("routes and trips over $maxZipBytes bytes")
        val stamp = System.nanoTime()
        val tmp = File(out.path + "." + stamp + ".tmp")
        val routesOut = File(out.parentFile, "${feed.id}-routes.tsv")
        val routesTmp = File(routesOut.path + "." + stamp + ".tmp")
        try {
            val routes = withMember(url, rm) { parseRoutesCsv(it) }
            if (routes.isEmpty()) error("static GTFS had no routes")
            val rows = withMember(url, tm) { writeLightTrips(it, routes, tmp) }
            finishLight(feed, out, routes, tmp, rows, routesTmp, routesOut)
            runCatching { android.util.Log.i("VelaLive", "ranged index ${feed.id}: fetched ${tail.size + dir.size + rm.compressed + tm.compressed} bytes (routes ${rm.compressed}, trips ${tm.compressed}), ${routes.size} routes, $rows trips indexed") }
        } finally { tmp.delete(); routesTmp.delete() }
    }

    /** Trips of a trips.txt as index lines, one at a time (no shape column), at most [RANGED_MAX_TRIP_ROWS]; returns the rows written. */
    internal fun writeLightTrips(reader: java.io.BufferedReader, routes: Map<String, RouteInfo>, tmp: File): Int {
        var rows = 0
        val header = csv(reader.readLine()?.removePrefix("\uFEFF").orEmpty())
        val trip = header.indexOf("trip_id"); val route = header.indexOf("route_id"); val head = header.indexOf("trip_headsign")
        tmp.bufferedWriter().use { w ->
            var line = reader.readLine()
            while (line != null && rows < RANGED_MAX_TRIP_ROWS) {
                val r = csv(line)
                val tid = r.getOrNull(trip)?.trim(); val rid = r.getOrNull(route).orEmpty().trim()
                val ri = routes[rid]
                if (tid != null && ri != null) {
                    w.append(tid).append('\t').append(ri.label.replace('\t', ' ')).append('\t').append(ri.type.toString())
                        .append('\t').append(r.getOrNull(head).orEmpty().replace('\t', ' ')).append('\t').append('\t').append(rid.replace('\t', ' ')).append('\n')
                    rows++
                }
                line = reader.readLine()
            }
        }
        return rows
    }

    internal fun finishLight(feed: Feed, out: File, routes: Map<String, RouteInfo>, tmp: File, rows: Int, routesTmp: File, routesOut: File) {
        if (rows == 0) error("static GTFS had no trips")
        routesTmp.bufferedWriter().use { w -> for ((id, r) in routes) w.append(routeLine(id, r)).append('\n') }
        val shapesOut = File(out.parentFile, "${feed.id}-shapes.tsv")
        if (!shapesOut.exists()) shapesOut.writeText("")
        replaceFile(routesTmp, routesOut)
        replaceFile(tmp, out)
    }

    /** Bytes a streamed read may take from the network; the archive itself is never stored. */
    internal const val STREAM_MAX_BYTES = 300L * 1024 * 1024

    /**
     * A schedule over the cap from a server that ignores Range: the archive is read forward off the connection, routes.txt first and then
     * trips.txt (a trips.txt before routes.txt cannot be written without the routes, and is an error), every other member skipped, and the read
     * stops when both are done. Unmetered links only. Measured on a 177 MB schedule: 174 MB read in 12.7 s,
     * memory the routes map alone; routes.txt came 0.7 MB in and trips.txt last.
     */
    internal fun buildIndexStreamed(feed: Feed, out: File, url: String) {
        out.parentFile?.mkdirs()
        val stamp = System.nanoTime()
        val tmp = File(out.path + "." + stamp + ".tmp")
        val routesOut = File(out.parentFile, "${feed.id}-routes.tsv")
        val routesTmp = File(routesOut.path + "." + stamp + ".tmp")
        val conn = open(url)
        try {
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
            if (conn.contentLengthLong > STREAM_MAX_BYTES) throw OverCap("schedule over $STREAM_MAX_BYTES bytes")
            var routes: Map<String, RouteInfo> = emptyMap()
            var rows = -1
            var read = 0L
            val counted = object : java.io.FilterInputStream(conn.inputStream) {
                override fun read(): Int = super.read().also { if (it >= 0) read++ }
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) read += it }
            }
            ZipInputStream(java.io.BufferedInputStream(counted, 64 * 1024)).use { zip ->
                var e = zip.nextEntry
                while (e != null && rows < 0) {
                    val name = e.name.substringAfterLast('/')
                    if (name == "routes.txt") routes = parseRoutesCsv(zip.bufferedReader())
                    else if (name == "trips.txt") {
                        if (routes.isEmpty()) error("trips.txt before routes.txt")
                        rows = writeLightTrips(zip.bufferedReader(), routes, tmp)
                    }
                    if (rows < 0) e = zip.nextEntry
                }
            }
            finishLight(feed, out, routes, tmp, rows.coerceAtLeast(0), routesTmp, routesOut)
            runCatching { android.util.Log.i("VelaLive", "streamed index ${feed.id}: read $read bytes, ${routes.size} routes, ${rows.coerceAtLeast(0)} trips indexed") }
        } finally { conn.disconnect(); tmp.delete(); routesTmp.delete() }
    }

    /** Feeds whose catalog mirror matched too few live trips: their schedule comes from the agency's own file. */
    internal val preferDirect: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    internal fun buildIndex(feed: Feed, out: File, maxZipBytes: Long, url: String = feed.staticGtfsUrl) {
        out.parentFile?.mkdirs()
        // The zip goes to a temp file (never the heap) and is read from there for both passes; the
        // name is unique per call so two overlapping builds of one feed cannot share a file.
        val stamp = System.nanoTime()
        val zipFile = File(out.path + "." + stamp + ".zip")
        val tmp = File(out.path + "." + stamp + ".tmp")
        val shapesOut = File(out.parentFile, "${feed.id}-shapes.tsv")
        val shapesTmp = File(shapesOut.path + "." + stamp + ".tmp")
        val routesOut = File(out.parentFile, "${feed.id}-routes.tsv")
        val routesTmp = File(routesOut.path + "." + stamp + ".tmp")
        try {
            val conn = open(url)
            try {
                if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
                // The size is read off the answer's header before one byte of the body is taken (no separate HEAD request), then enforced while streaming.
                if (conn.contentLengthLong > maxZipBytes) {
                    val why = "schedule over $maxZipBytes bytes"
                    throw if (maxZipBytes < STATIC_ZIP_MAX_BYTES) ZipTooBig(why) else OverCap(why)
                }
                try {
                    conn.inputStream.use { input -> zipFile.outputStream().use { copyCapped(input, it, maxZipBytes) } }
                } catch (e: IllegalStateException) {
                    if (maxZipBytes < STATIC_ZIP_MAX_BYTES) throw ZipTooBig(e.message.orEmpty()) else throw OverCap(e.message.orEmpty())
                }
            } finally { conn.disconnect() }
            buildIndexFrom(feed, zipFile, out, tmp, shapesOut, shapesTmp, routesOut, routesTmp)
        } finally {
            zipFile.delete(); tmp.delete(); shapesTmp.delete(); routesTmp.delete()
        }
    }

    internal fun buildIndexFrom(
        feed: Feed, zipFile: File, out: File, tmp: File, shapesOut: File, shapesTmp: File, routesOut: File, routesTmp: File,
    ) {
        var routes: Map<String, RouteInfo> = emptyMap()
        val trips = ArrayList<Array<String>>(32_768)
        // Pass 1: routes and trips (small); shapes are streamed in pass 2 below.
        ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
            var e = zip.nextEntry
            while (e != null) {
                val name = e.name.substringAfterLast('/')
                if (name == "routes.txt" || name == "trips.txt") {
                    // Not closed: closing the reader would close the zip stream under it.
                    val reader = zip.bufferedReader()
                    if (name == "routes.txt") {
                        routes = parseRoutesCsv(reader)
                    } else { // trips.txt
                        val header = csv(reader.readLine()?.removePrefix("\uFEFF").orEmpty())
                        val trip = header.indexOf("trip_id"); val route = header.indexOf("route_id"); val head = header.indexOf("trip_headsign")
                        val shape = header.indexOf("shape_id")
                        var line = reader.readLine()
                        while (line != null) {
                            val r = csv(line)
                            val tid = r.getOrNull(trip)?.trim()
                            if (tid != null) trips += arrayOf(tid, r.getOrNull(route).orEmpty().trim(), r.getOrNull(head).orEmpty(), r.getOrNull(shape).orEmpty())
                            line = reader.readLine()
                        }
                    }
                }
                e = zip.nextEntry
            }
        }
        if (trips.isEmpty() || routes.isEmpty()) error("static GTFS had no trips/routes")
        val usedShapes = HashSet<String>(trips.size.coerceAtLeast(16))
        for (t in trips) {
            val shapeId = t.getOrElse(3) { "" }
            if (shapeId.isNotEmpty()) usedShapes += shapeId
        }
        tmp.bufferedWriter().use { w ->
            for (t in trips) {
                val trip = t[0]; val route = t[1]; val head = t[2]; val shapeId = t.getOrElse(3) { "" }
                val ri = routes[route] ?: continue
                w.append(trip).append('\t').append(ri.label.replace('\t', ' ')).append('\t').append(ri.type.toString())
                    .append('\t').append(head.replace('\t', ' ')).append('\t').append(shapeId.replace('\t', ' '))
                    .append('\t').append(route.replace('\t', ' ')).append('\n')
            }
        }
        // The routes file carries every route (a vehicle with no trip id is labeled and colored from here).
        routesTmp.bufferedWriter().use { w -> for ((id, r) in routes) w.append(routeLine(id, r)).append('\n') }
        replaceFile(routesTmp, routesOut)
        replaceFile(tmp, out)
        // Pass 2: shapes.txt, one grouped run of rows at a time; unused shape ids are skipped
        // outright and each run's points are sorted by sequence before simplifying.
        runCatching {
            val encoded = HashMap<String, String>(usedShapes.size.coerceAtLeast(16))
            val encodedPts = HashMap<String, Int>(usedShapes.size.coerceAtLeast(16))
            ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    if (e.name.substringAfterLast('/') == "shapes.txt") {
                        // Not closed: closing the reader would close the zip stream under it.
                        val reader = zip.bufferedReader()
                        val cleanHeader = csv(reader.readLine()?.removePrefix("﻿").orEmpty())
                        val sid = cleanHeader.indexOf("shape_id")
                        val slat = cleanHeader.indexOf("shape_pt_lat"); val slng = cleanHeader.indexOf("shape_pt_lon")
                        val sseq = cleanHeader.indexOf("shape_pt_sequence")
                        var lastId: String? = null
                        val cur = ArrayList<Triple<Int, Double, Double>>(256)
                        fun flushRun() {
                            val id = lastId
                            if (id != null && id in usedShapes && cur.isNotEmpty()) {
                                cur.sortBy { it.first }
                                val pts = ArrayList<LatLng>(cur.size)
                                for ((_, lat, lng) in cur) pts += LatLng(lat, lng)
                                val simplified = simplifyShape(pts)
                                // A shape id seen in two separate runs keeps the longer one. A single point
                                // is no shape (an interleaved shapes.txt cuts every shape to one).
                                if (simplified.size >= 2 && simplified.size > (encodedPts[id] ?: -1)) {
                                    val poly = PolylineCodec.encode(simplified)
                                    if (poly.isNotEmpty()) {
                                        encoded[id] = poly
                                        encodedPts[id] = simplified.size
                                    }
                                }
                            }
                            cur.clear()
                        }
                        var line = reader.readLine()
                        while (line != null) {
                            val r = csv(line)
                            val id = r.getOrNull(sid)
                            val lat = r.getOrNull(slat)?.toDoubleOrNull()
                            val lng = r.getOrNull(slng)?.toDoubleOrNull()
                            if (!id.isNullOrEmpty() && lat != null && lng != null && lat.isFinite() && lng.isFinite()) {
                                if (id != lastId) { flushRun(); lastId = id }
                                if (id in usedShapes) {
                                    val seq = r.getOrNull(sseq)?.toIntOrNull() ?: 0
                                    cur += Triple(seq, lat, lng)
                                }
                            }
                            line = reader.readLine()
                        }
                        flushRun()
                    }
                    e = zip.nextEntry
                }
            }
            shapesTmp.bufferedWriter().use { w ->
                for ((shapeId, poly) in encoded) {
                    w.append(shapeId.replace('\t', ' ').replace('\n', ' ')).append('\t').append(poly).append('\n')
                }
            }
            replaceFile(shapesTmp, shapesOut)
        }.onFailure {
            android.util.Log.w("VelaLive", "shapes write failed for ${feed.id}", it)
            // The shapes of the previous schedule do not belong to the trips just written.
            shapesOut.delete()
        }
    }

    /** Moves [from] over [to]; the old [to] is replaced in one step, never deleted first. */
    internal fun replaceFile(from: File, to: File) {
        java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    /** Copies [input] to [output], failing as soon as more than [maxBytes] have come in. */
    internal fun copyCapped(input: java.io.InputStream, output: java.io.OutputStream, maxBytes: Long): Long {
        val buf = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) error("response over $maxBytes bytes")
            output.write(buf, 0, n)
        }
        return total
    }

    /** One CSV row (RFC 4180 quotes, no embedded newlines - GTFS rows are single-line). */
    internal fun csv(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var q = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                q && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> q = !q
                !q && c == ',' -> { out += sb.toString(); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }
}
