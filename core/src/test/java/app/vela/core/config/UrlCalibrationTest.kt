package app.vela.core.config

import app.vela.core.data.google.RequestShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Google URLs that moved into calibration: compiled defaults, parsing, placeholders and hosts. */
class UrlCalibrationTest {
    private val d = Calibration.DEFAULT

    private fun bundle(vararg kv: Pair<String, String>): Calibration =
        CalibrationStore.parseBundle(
            kv.joinToString(",", prefix = """{"version": 99""" + (if (kv.isEmpty()) "" else ","), postfix = "}") { (k, v) ->
                "\"$k\": ${kotlinx.serialization.json.JsonPrimitive(v)}"
            },
        )!!

    @Test fun `the defaults build the same requests the literals did`() {
        assertEquals(
            "https://streetviewpixels-pa.googleapis.com/v1/tile?cb_client=maps_sv.tactile&panoid=AbC_d-123&x=3&y=1&zoom=4&nbt=1&fover=2",
            d.streetViewTile("AbC_d-123", 3, 1, 4),
        )
        assertEquals(
            "https://streetviewpixels-pa.googleapis.com/v1/thumbnail?panoid=AbC_d-123&cb_client=maps_sv.tactile.gps" +
                "&w=408&h=240&yaw=${212.5}&pitch=0&thumbfov=100",
            d.streetViewThumb("AbC_d-123", 212.5),
        )
        assertEquals(
            "https://streetviewpixels-pa.googleapis.com/v1/thumbnail?panoid=p&cb_client=maps_sv.tactile.gps&w=408&h=240&yaw=0.0&pitch=0&thumbfov=100",
            d.streetViewThumb("p", 0.0),
        )
        val o = app.vela.core.model.LatLng(38.5449, -121.7405)
        val de = app.vela.core.model.LatLng(38.5816, -121.4944)
        val data = "!4m5!4m4!2m2!5e0!7e2!3e3"
        assertEquals(
            "https://www.google.com/maps/dir/" + "${o.lat},${o.lng}/${de.lat},${de.lng}" + "/data=$data?hl=he&gl=us",
            d.transitPage("${o.lat},${o.lng}", "${de.lat},${de.lng}", data, "he"),
        )
        assertEquals("https://www.google.com/maps?cid=1234567890123&hl=en&gl=us", d.placePage("1234567890123", "en"))
        assertEquals("https://www.google.com/maps?cid=42&hl=zh-TW&gl=us", d.placePage("42", "zh-TW"))
        assertEquals("https://www.google.com/maps?cid=42&hl=en", d.cidPage("42"))
        assertEquals("https://www.google.com/maps/d/kml?mid=1a%2Bb&forcekml=1", d.myMapsKml("1a%2Bb"))
        assertEquals("https://www.google.com/maps/d/viewer?mid=1a%2Bb", d.myMapsViewer("1a%2Bb"))
        assertEquals("https://www.google.com/?hl=en&gl=us", d.homeWarmUrl)
        assertEquals("https://www.google.com/maps?hl=en", d.photoWarmUrl)
        assertEquals(
            "https://maps.googleapis.com/\$rpc/google.internal.maps.mapsjs.v1.MapsJsInternalService/SingleImageSearch",
            d.streetViewSearchUrl,
        )
        assertEquals(
            "https://www.google.com/maps/vt/pb=!1m4!1m3!1i{z}!2i{x}!3i{y}!2m9!1e2!2straffic!3i999999" +
                "!4m2!1sincidents!2s1!4m2!1sincidents_text!2s1!3m8!2sen!3sus!5e1105!12m4!1e68!2m2!1sset!2sRoadmap!4e0!5m1!1e0",
            d.trafficTileUrl,
        )
        assertEquals("https://mt1.google.com/vt/lyrs=s&x={x}&y={y}&z={z}", d.satelliteTileUrl)
        // The feed URL was the literal plus "&_reqid=<next>&rt=c".
        assertTrue(
            Regex("""https://www\.google\.com/maps/_/MapsWizUi/data/batchexecute\?rpcids=qv9Egd&source-path=%2Fmaps&hl=en&gl=us&_reqid=\d+&rt=c""")
                .matches(RequestShape.batchUrl(d.reviewFeedEndpoint)),
        )
        assertEquals(
            "https://www.google.com/httpservice/web/PrivateLocalSearchUiDataService/GetLocalBoqProxy?msc=gwsrpc&hl=fr&reqpld=abc",
            d.searchReviews("fr", "abc"),
        )
        assertEquals(
            "https://www.google.com/search?q=coffee+shop&hl=de&gl=de",
            d.searchPopularTimes("coffee+shop", "de", "de"),
        )
    }

    @Test fun `a bundle without the fields keeps every compiled url`() {
        val c = bundle()
        assertEquals(d.requestUrls, c.requestUrls)
        assertEquals(d.streetViewPanoUrl, c.streetViewPanoUrl)
    }

    @Test fun `each url field is read from the bundle`() {
        val pushed = mapOf(
            "streetViewSearchUrl" to "https://maps.googleapis.com/\$rpc/x/SingleImageSearch2",
            "streetViewPanoUrl" to "https://www.google.com/maps/photometa/v2?pb=!2s{PANOID}",
            "streetViewTileUrl" to "https://streetviewpixels-pa.googleapis.com/v2/tile?panoid={PANOID}&x={X}&y={Y}&zoom={ZOOM}",
            "streetViewThumbUrl" to "https://streetviewpixels-pa.googleapis.com/v2/thumbnail?panoid={PANOID}&yaw={YAW}",
            "reviewFeedEndpoint" to "https://www.google.com/maps/_/MapsWizUi/data/batchexecute?rpcids=qv9Egd&hl=en&_reqid=1&rt=c&v=2",
            "searchReviewsUrl" to "https://www.google.com/httpservice/web/GetLocalBoqProxy2?hl={HL}&reqpld={REQPLD}",
            "searchPopularTimesUrl" to "https://www.google.com/search?q={QUERY}&hl={HL}&gl={GL}&v=2",
            "trafficTileUrl" to "https://www.google.com/maps/vt/pb=!1i{z}!2i{x}!3i{y}!2straffic2",
            "satelliteTileUrl" to "https://mt1.google.com/vt/lyrs=s&v=2&x={x}&y={y}&z={z}",
            "transitPageUrl" to "https://www.google.com/maps/dir/{ORIGIN}/{DESTINATION}/data={DATA}?hl={HL}",
            "placePageUrl" to "https://www.google.com/maps/place?cid={CID}&hl={HL}",
            "cidPageUrl" to "https://www.google.com/maps?cid={CID}",
            "homeWarmUrl" to "https://www.google.com/?hl=en",
            "photoWarmUrl" to "https://www.google.com/maps?hl=en&gl=us",
            "myMapsKmlUrl" to "https://www.google.com/maps/d/u/0/kml?mid={MID}",
            "myMapsViewerUrl" to "https://www.google.com/maps/d/u/0/viewer?mid={MID}",
            "searchPhotosUrl" to "https://www.google.com/wizrpcui/data/batchexecute?rpcids=x",
            "photoTabsUrl" to "https://www.google.com/httpservice/x?reqpld={REQPLD}",
            "translateUrl" to "https://translate.googleapis.com/translate_a/t?tl={TO}",
        )
        val c = bundle(*pushed.toList().toTypedArray())
        val read = mapOf(
            "streetViewSearchUrl" to c.streetViewSearchUrl,
            "streetViewPanoUrl" to c.streetViewPanoUrl,
            "streetViewTileUrl" to c.streetViewTileUrl,
            "streetViewThumbUrl" to c.streetViewThumbUrl,
            "reviewFeedEndpoint" to c.reviewFeedEndpoint,
            "searchReviewsUrl" to c.searchReviewsUrl,
            "searchPopularTimesUrl" to c.searchPopularTimesUrl,
            "trafficTileUrl" to c.trafficTileUrl,
            "satelliteTileUrl" to c.satelliteTileUrl,
            "transitPageUrl" to c.transitPageUrl,
            "placePageUrl" to c.placePageUrl,
            "cidPageUrl" to c.cidPageUrl,
            "homeWarmUrl" to c.homeWarmUrl,
            "photoWarmUrl" to c.photoWarmUrl,
            "myMapsKmlUrl" to c.myMapsKmlUrl,
            "myMapsViewerUrl" to c.myMapsViewerUrl,
            "searchPhotosUrl" to c.searchPhotosUrl,
            "photoTabsUrl" to c.photoTabsUrl,
            "translateUrl" to c.translateUrl,
        )
        assertEquals(pushed, read)
        assertTrue(CalibrationStore.isAllowed(c))
        // The fills use the pushed templates.
        assertEquals("https://www.google.com/maps/place?cid=7&hl=de", c.placePage("7", "de"))
        assertEquals("https://streetviewpixels-pa.googleapis.com/v2/tile?panoid=P&x=1&y=2&zoom=3", c.streetViewTile("P", 1, 2, 3))
        assertEquals("https://www.google.com/httpservice/web/GetLocalBoqProxy2?hl=es&reqpld=p1", c.searchReviews("es", "p1"))
        assertEquals("https://www.google.com/search?q=cafe&hl=es&gl=es&v=2", c.searchPopularTimes("cafe", "es", "es"))
        assertEquals("[[\"{FID}\"],{TOKEN}]", bundle("searchReviewsPayload" to "[[\"{FID}\"],{TOKEN}]").searchReviewsPayload)
    }

    @Test fun `a template that drops a placeholder keeps the compiled one, field by field`() {
        val c = bundle(
            "streetViewTileUrl" to "https://streetviewpixels-pa.googleapis.com/v1/tile?panoid={PANOID}&x={X}&y={Y}", // no {ZOOM}
            "streetViewThumbUrl" to "https://streetviewpixels-pa.googleapis.com/v1/thumbnail?panoid={PANOID}", // no {YAW}
            "streetViewPanoUrl" to "https://www.google.com/maps/photometa/v1?pb=!2sFIXED",
            "trafficTileUrl" to "https://www.google.com/maps/vt/pb=!1i{z}!2i{x}!2straffic", // no {y}
            "satelliteTileUrl" to "https://mt1.google.com/vt/lyrs=s&x={X}&y={Y}&z={Z}", // wrong case: MapLibre fills lower case
            "transitPageUrl" to "https://www.google.com/maps/dir/{ORIGIN}/{DESTINATION}/data={DATA}?hl=en", // no {HL}
            "placePageUrl" to "https://www.google.com/maps?hl={HL}", // no {CID}
            "cidPageUrl" to "https://www.google.com/maps?hl=en",
            "myMapsKmlUrl" to "https://www.google.com/maps/d/kml?forcekml=1",
            "myMapsViewerUrl" to "https://www.google.com/maps/d/viewer",
            "searchReviewsUrl" to "https://www.google.com/httpservice/web/GetLocalBoqProxy?hl={HL}", // no {REQPLD}
            "searchReviewsPayload" to "[[\"{FID}\"]]", // no {TOKEN}
            "searchPopularTimesUrl" to "https://www.google.com/search?q={QUERY}&hl={HL}", // no {GL}
            // Plain endpoints have nothing to drop and are taken as pushed.
            "photoWarmUrl" to "https://www.google.com/maps?hl=en&gl=gb",
        )
        assertEquals(d.streetViewTileUrl, c.streetViewTileUrl)
        assertEquals(d.streetViewThumbUrl, c.streetViewThumbUrl)
        assertEquals(d.streetViewPanoUrl, c.streetViewPanoUrl)
        assertEquals(d.trafficTileUrl, c.trafficTileUrl)
        assertEquals(d.satelliteTileUrl, c.satelliteTileUrl)
        assertEquals(d.transitPageUrl, c.transitPageUrl)
        assertEquals(d.placePageUrl, c.placePageUrl)
        assertEquals(d.cidPageUrl, c.cidPageUrl)
        assertEquals(d.myMapsKmlUrl, c.myMapsKmlUrl)
        assertEquals(d.myMapsViewerUrl, c.myMapsViewerUrl)
        assertEquals(d.searchReviewsUrl, c.searchReviewsUrl)
        assertEquals(d.searchReviewsPayload, c.searchReviewsPayload)
        assertEquals(d.searchPopularTimesUrl, c.searchPopularTimesUrl)
        assertEquals("https://www.google.com/maps?hl=en&gl=gb", c.photoWarmUrl)
        // A field left whole beside a broken one is still taken.
        val mixed = bundle(
            "placePageUrl" to "https://www.google.com/maps?hl={HL}",
            "cidPageUrl" to "https://www.google.com/maps?cid={CID}&hl=fr",
        )
        assertEquals(d.placePageUrl, mixed.placePageUrl)
        assertEquals("https://www.google.com/maps?cid={CID}&hl=fr", mixed.cidPageUrl)
    }

    @Test fun `every template default carries its placeholders`() {
        val byKey = mapOf(
            "streetViewPanoUrl" to d.streetViewPanoUrl, "streetViewTileUrl" to d.streetViewTileUrl,
            "streetViewThumbUrl" to d.streetViewThumbUrl, "trafficTileUrl" to d.trafficTileUrl,
            "satelliteTileUrl" to d.satelliteTileUrl, "transitPageUrl" to d.transitPageUrl,
            "placePageUrl" to d.placePageUrl, "cidPageUrl" to d.cidPageUrl,
            "myMapsKmlUrl" to d.myMapsKmlUrl, "myMapsViewerUrl" to d.myMapsViewerUrl,
            "searchReviewsUrl" to d.searchReviewsUrl, "searchReviewsPayload" to d.searchReviewsPayload,
            "searchPopularTimesUrl" to d.searchPopularTimesUrl,
            "revealPb" to d.revealPb, "searchPhotosProto" to d.searchPhotosProto,
            "photoTabsUrl" to d.photoTabsUrl, "photoTabsProto" to d.photoTabsProto,
            "placeMenuProto" to d.placeMenuProto,
            "translateUrl" to d.translateUrl,
        )
        assertEquals(Calibration.TEMPLATE_PLACEHOLDERS.keys, byKey.keys)
        for ((k, needs) in Calibration.TEMPLATE_PLACEHOLDERS) for (p in needs) assertTrue("$k lacks $p", p in byKey.getValue(k))
    }

    @Test fun `the compiled urls and the repository's bundle pass the host check`() {
        assertTrue(CalibrationStore.isAllowed(d))
        val f = listOf(java.io.File("../calibration.json"), java.io.File("calibration.json")).first { it.exists() }
        assertTrue(CalibrationStore.isAllowed(CalibrationStore.parseBundle(f.readText())!!))
        // Each compiled host is on the list, and the list names no host the compiled urls do not use.
        assertEquals(
            CalibrationStore.ALLOWED_HOSTS - "google.com",
            d.requestUrls.map { CalibrationStore.hostOf(it) }.toSet(),
        )
    }

    @Test fun `a url field on another host rejects the bundle`() {
        val keys = listOf(
            "searchEndpoint", "directionsEndpoint", "reviewsEndpoint", "photosEndpoint", "sessionWarmUrl", "suggestEndpoint",
            "streetViewSearchUrl", "streetViewPanoUrl", "streetViewTileUrl", "streetViewThumbUrl", "reviewFeedEndpoint",
            "searchReviewsUrl", "searchPopularTimesUrl",
            "trafficTileUrl", "satelliteTileUrl", "transitPageUrl", "placePageUrl", "cidPageUrl", "homeWarmUrl",
            "photoWarmUrl", "myMapsKmlUrl", "myMapsViewerUrl", "revealEndpoint", "searchPhotosUrl", "photoTabsUrl", "translateUrl",
        )
        assertEquals(d.requestUrls.size, keys.size)
        // Every placeholder a template may need, so the template check keeps the pushed value.
        val evil = "https://evil.example/x?{PANOID}{X}{Y}{ZOOM}{YAW}{z}{x}{y}{ORIGIN}{DESTINATION}{DATA}{HL}{CID}{MID}{REQPLD}{QUERY}{GL}{TO}"
        for (k in keys) {
            val c = bundle(k to evil)
            assertTrue("$k was not read", evil in c.requestUrls)
            assertFalse("$k on another host was allowed", CalibrationStore.isAllowed(c))
        }
        // Another Google host the compiled urls do not use is refused too.
        assertFalse(CalibrationStore.isAllowed(bundle("satelliteTileUrl" to "https://mt0.google.com/vt/lyrs=s&x={x}&y={y}&z={z}")))
        assertFalse(CalibrationStore.isAllowed(bundle("trafficTileUrl" to "https://maps.google.com/maps/vt/pb=!1i{z}!2i{x}!3i{y}")))
    }

    @Test fun `the host is read as written, placeholders and tricks included`() {
        assertEquals("www.google.com", CalibrationStore.hostOf("https://www.google.com/maps?cid={CID}"))
        assertEquals("www.google.com", CalibrationStore.hostOf("https://www.google.com"))
        assertEquals("mt{s}.google.com", CalibrationStore.hostOf("https://mt{s}.google.com/vt?x={x}"))
        assertEquals("{HOST}", CalibrationStore.hostOf("https://{HOST}/maps"))
        assertEquals("evil.example", CalibrationStore.hostOf("https://evil.example#@www.google.com/"))
        assertEquals("evil.example", CalibrationStore.hostOf("https://evil.example?@www.google.com/"))
        assertNull(CalibrationStore.hostOf("http://www.google.com/maps"))
        assertNull(CalibrationStore.hostOf("//www.google.com/maps"))
        assertNull(CalibrationStore.hostOf("https:///maps"))
        for (bad in listOf(
            "https://www.google.com@evil.example/maps",
            "https://www.google.com\\@evil.example/maps",
            "https://www.google.com:8443/maps",
            "https://user@www.google.com/maps",
            "https://WWW.GOOGLE.COM/maps",
            "https://www.google.com.evil.example/maps",
            "https://mt{s}.google.com/vt?x={x}",
            "http://www.google.com/maps",
        )) {
            assertFalse(bad, CalibrationStore.isAllowed(bundle("homeWarmUrl" to bad)))
        }
    }

    @Test fun `every https string in the compiled calibration is a checked request url`() {
        val urls = Calibration::class.java.declaredFields
            .filter { it.type == String::class.java && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .filter { it.name !in COMMUNITY_SERVICE_FIELDS }
            .mapNotNull { f -> f.isAccessible = true; (f.get(d) as? String)?.takeIf { it.startsWith("https://") }?.let { f.name to it } }
        assertTrue(urls.size >= d.requestUrls.size)
        for ((name, url) in urls) assertTrue("$name is not in requestUrls", url in d.requestUrls)
    }

    @Test fun `the dropped-pin request and its positions are read from the bundle`() {
        assertEquals("https://www.google.com/maps/preview/reveal?authuser=0&hl=en&gl=us", d.revealEndpoint)
        assertEquals(
            "!2m9!1m3!1d{SPAN}!2d{VLNG}!3d{VLAT}!2m0!3m2!1i{W}!2i{H}!4f13.1!3m2!2d{LNG}!3d{LAT}!5m5!2m4!1i800!2i600!3i1!4i8",
            d.revealPb,
        )
        assertEquals(listOf(184), d.revealPaths["partsKey"])
        // Nothing pushed: the compiled request and positions.
        val none = bundle()
        assertEquals(d.revealEndpoint, none.revealEndpoint)
        assertEquals(d.revealPb, none.revealPb)
        assertEquals(Calibration.DEFAULT_REVEAL_PATHS, none.revealPaths)
        // Pushed: the endpoint and the template as written, and paths key by key over the defaults.
        val body = """{"version": 99,
            "revealEndpoint": "https://www.google.com/maps/preview/reveal?authuser=0&hl=en&gl=us&v=2",
            "revealPb": "!2m9!1m3!1d{SPAN}!2d{VLNG}!3d{VLAT}!3m2!2d{LNG}!3d{LAT}",
            "revealPaths": {"partsKey": [190], "street": [2], "line1": "x", "line2": []}}"""
        val c = CalibrationStore.parseBundle(body)!!
        assertEquals("https://www.google.com/maps/preview/reveal?authuser=0&hl=en&gl=us&v=2", c.revealEndpoint)
        assertEquals("!2m9!1m3!1d{SPAN}!2d{VLNG}!3d{VLAT}!3m2!2d{LNG}!3d{LAT}", c.revealPb)
        assertEquals(listOf(190), c.revealPaths["partsKey"])
        assertEquals(listOf(2), c.revealPaths["street"])
        // A path that is not a list of numbers keeps the compiled one.
        assertEquals(d.revealPaths["line1"], c.revealPaths["line1"])
        assertEquals(d.revealPaths["line2"], c.revealPaths["line2"])
        assertEquals(d.revealPaths["address"], c.revealPaths["address"])
        assertTrue(CalibrationStore.isAllowed(c))
        // A template without the point, the view or the span keeps the compiled one.
        for (drop in listOf("{LAT}", "{LNG}", "{VLAT}", "{VLNG}", "{SPAN}")) {
            assertEquals(drop, d.revealPb, bundle("revealPb" to d.revealPb.replace(drop, "1")).revealPb)
        }
        // The window is filled when the template has it, and is not required.
        assertEquals("!1d{SPAN}!2d{VLNG}!3d{VLAT}!3d{LAT}!2d{LNG}", bundle("revealPb" to "!1d{SPAN}!2d{VLNG}!3d{VLAT}!3d{LAT}!2d{LNG}").revealPb)
    }

    @Test fun `the dropped-pin template fills the point, the view and the window`() {
        app.vela.core.data.google.BrowserViewport.set(1920, 945)
        try {
            val pb = app.vela.core.data.google.RevealPb.build(d.revealPb, app.vela.core.model.LatLng(51.5007, -0.0009))
            assertTrue(pb, Regex("""^!2m9!1m3!1d15\d\d\.\d+!2d-0\.0009!3d51\.5007!2m0!3m2!1i1920!2i945!4f13\.1!3m2!2d-0\.0009!3d51\.5007!5m5!2m4!1i800!2i600!3i1!4i8$""").matches(pb))
            // The span moves a little from one request to the next.
            val spans = (1..20).map { app.vela.core.data.google.RevealPb.build("{SPAN}", app.vela.core.model.LatLng(0.0, 0.0)) }.toSet()
            assertTrue(spans.size > 1)
        } finally {
            app.vela.core.data.google.BrowserViewport.set(1024, 768)
        }
    }

    /** The open services' addresses are not Google requests: `CalibrationStore.serviceUrl` checks
     *  them, not the Google host list (SPEC 11, Community services). */
    private val COMMUNITY_SERVICE_FIELDS = setOf("osrmBaseUrl", "valhallaBaseUrl", "transitousBaseUrl")
}
