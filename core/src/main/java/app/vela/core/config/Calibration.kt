package app.vela.core.config

import app.vela.core.data.google.DirectionsPb
import app.vela.core.data.google.SearchPb

/**
 * Remotely-updatable scraper calibration — the brittle bits that drift when
 * Google reshapes things: the `pb` templates and the endpoint URLs. Ships as
 * [DEFAULT]; [CalibrationStore] fetches a newer version from the public repo at
 * runtime so a fix lands without an app update ("push out the scraping").
 *
 * Phase 1 covers pb templates + endpoints; Phase 2 externalized the positional field-index paths
 * the parsers read (the `paths` object — `[1][39]`, `[1][10]`, …), so a moved field is also just an
 * edit + version bump. Genuinely new parsing *logic* still needs an app release (or a signed
 * transforms.js, phase 3); this fixes path/pb/endpoint drift.
 */
data class Calibration(
    val version: Int,
    val searchEndpoint: String,
    val searchPb: String,
    val directionsEndpoint: String,
    val directionsPb: String,
    // A destination that is a Google place: replaces the template's destination group
    // (DirectionsPb.withPlace). `{DTEXT}` the place's text, `{DFID}` its feature id.
    val directionsPlaceGroup: String = DirectionsPb.DEFAULT_PLACE_GROUP,
    val reviewsEndpoint: String,
    val reviewsPb: String,
    val sessionWarmUrl: String,
    // Full place gallery: the batchexecute `hspqX` (/MapsPhotoService.ListEntityPhotos)
    // POST — keyless (no `at` token, just the warmed session cookies). `{FID}` is the
    // place feature id, `{COUNT}` the page size. Returns ~40+ photos vs the search
    // preview's ~10. (Calibrated live 2026-06-17.)
    val photosEndpoint: String = DEFAULT_PHOTOS_ENDPOINT,
    val photosProto: String = DEFAULT_PHOTOS_PROTO,
    // The ONE header Google's Maps web app sends on its batchexecute RPCs that a bare request
    // lacked (found 2026-09-23): without `x-maps-diversion-context-bin` the review feed answers
    // empty and the photo RPC answers zero photos; with it both answer a plain request, no page,
    // no BotGuard token. Blank = don't send. Remote so a changed value is a config push.
    val rpcContext: String = DEFAULT_RPC_CONTEXT,
    /** The review feed (`qv9Egd`) inner proto: {FID} the feature id, {TOKEN} the page token. */
    val reviewFeedProto: String = DEFAULT_REVIEW_FEED_PROTO,
    // Street View metadata by location: a POST of this JSON body ({LAT}/{LNG} the point, {RADIUS}
    // meters) to [streetViewSearchUrl], the lookup Google's own web library makes. The reply is the
    // nearest pano's node (id, tile pyramid, true heading). It asks for Google's own imagery only
    // ([2,1,2]): with user photo spheres allowed ([10,1,2]) the nearest answer beside a store was
    // often one of those, which the tile loader cannot show.
    val streetViewSearchUrl: String = DEFAULT_STREETVIEW_SEARCH_URL,
    val streetViewSearchBody: String = DEFAULT_STREETVIEW_SEARCH_BODY,
    // Street View metadata BY PANO ID (walking to a neighbor / a historical capture): the
    // consumer photometa/v1 RPC, keyless. `{PANOID}` is the target pano; returns the SAME node
    // shape as the lat/lng search (nested one level deeper, )]}' guarded - the parser handles both).
    val streetViewPanoUrl: String = DEFAULT_STREETVIEW_PANO,
    // Street View equirect tiles ({PANOID} {X} {Y} {ZOOM}) and the map's preview picture of an open
    // place ({PANOID} {YAW}). Both keyless; the thumbnail answers only with the full parameter set.
    val streetViewTileUrl: String = DEFAULT_STREETVIEW_TILE,
    val streetViewThumbUrl: String = DEFAULT_STREETVIEW_THUMB,
    // The review feed (`qv9Egd`) batchexecute URL. `_reqid` is replaced per call and `hl` localized,
    // as for [photosEndpoint].
    val reviewFeedEndpoint: String = DEFAULT_REVIEW_FEED_ENDPOINT,
    // Google Search's 20-per-page place reviews GET ({HL}, {REQPLD}) and its `reqpld` JSON body
    // template ({FID}, {TOKEN}). Tried before [reviewFeedEndpoint] (dial `searchReviews`, default 1)
    // because Maps serves signed-out sessions its limited view while Search pages 20 at a time.
    val searchReviewsUrl: String = DEFAULT_SEARCH_REVIEWS_URL,
    val searchReviewsPayload: String = DEFAULT_SEARCH_REVIEWS_PAYLOAD,
    // Google Search's result page for one place ({QUERY}, {HL}, {GL}), read by the hidden
    // popular-times fetcher when Maps leaves the histogram out (dial `searchPopularTimes`, default 1).
    val searchPopularTimesUrl: String = DEFAULT_SEARCH_POPULAR_TIMES_URL,
    // Raster tiles MapLibre fills itself ({z} {x} {y}): the live traffic overlay (phone and car
    // map) and the satellite close-ups past Esri's last level.
    val trafficTileUrl: String = DEFAULT_TRAFFIC_TILES,
    val satelliteTileUrl: String = DEFAULT_SATELLITE_TILES,
    // Pages the hidden WebViews load. [transitPageUrl]: Google's transit directions ({ORIGIN} and
    // {DESTINATION} as "lat,lng", {DATA} the `!4m` block, {HL}). [placePageUrl]: a place's own page
    // ({CID} {HL}) for photos, reviews and departure boards. [cidPageUrl]: the page a `?cid=` link
    // opens to learn its place. [homeWarmUrl] and [photoWarmUrl]: the first page of the details and
    // photo pages' warm-up.
    val transitPageUrl: String = DEFAULT_TRANSIT_PAGE,
    val placePageUrl: String = DEFAULT_PLACE_PAGE,
    val cidPageUrl: String = DEFAULT_CID_PAGE,
    // Google Search's photo browser of a place (SPEC 3.7): the pager's batchexecute URL and proto
    // ({FID} {TOKEN} {FILTER}), and the tab list's URL and proto ({FID}).
    val searchPhotosUrl: String = DEFAULT_SEARCH_PHOTOS_URL,
    val searchPhotosProto: String = DEFAULT_SEARCH_PHOTOS_PROTO,
    val photoTabsUrl: String = DEFAULT_PHOTO_TABS_URL,
    val photoTabsProto: String = DEFAULT_PHOTO_TABS_PROTO,
    // The same URL with this proto gives the place's menu as text.
    val placeMenuProto: String = DEFAULT_PLACE_MENU_PROTO,
    // Google's public text translator, for the Order and Reserve pages (SPEC 7): {TO} the language.
    val translateUrl: String = DEFAULT_TRANSLATE_URL,
    // Bing's, without its host, which is compiled in: {IG} {IID} from the translator's own page.
    val bingTranslatePath: String = app.vela.core.placedata.BingTranslator.DEFAULT_PATH,
    val homeWarmUrl: String = DEFAULT_HOME_WARM,
    val photoWarmUrl: String = DEFAULT_PHOTO_WARM,
    // A shared My Maps map ({MID}, URL-encoded): its KML and the viewer page that names its icons.
    val myMapsKmlUrl: String = DEFAULT_MY_MAPS_KML,
    val myMapsViewerUrl: String = DEFAULT_MY_MAPS_VIEWER,
    // Phase 2: the positional field-index paths the search parser reads. A missing
    // key falls back to [DEFAULT_PATHS], so a remote file can override just the one
    // that drifted. Paths are relative to a result entry (whose place node is [1]),
    // except `results`/`single` which are relative to the response root.
    val paths: Map<String, List<Int>> = DEFAULT_PATHS,
    // Phase 3: user-facing notices pushed through the same signed channel (alerts
    // like "search is down, fix coming"), and an optional JavaScript bundle of
    // parse-transform overrides ([transformsJs]) run in a sandbox when a response
    // reshape needs new *logic*, not just a moved field — compiled Kotlin is the
    // fallback. Both arrive only on a signature-verified bundle.
    val notices: List<Notice> = emptyList(),
    val transformsJs: String? = null,
    // Default speaker number for the multi-speaker neural voice (libritts_r has 904 voices), used
    // until the user picks one in Settings → Voice. Remotely pushable via the signed bundle, so a
    // good-sounding speaker can be set as the default without an app release. A user's explicit pick
    // (the `voice_speaker` pref) always wins over this.
    val defaultVoiceSpeaker: Int = DEFAULT_VOICE_SPEAKER,
    // Default spoken-directions speed multiplier (1.0 = normal, <1 = slower/clearer, >1 = faster),
    // used until the user adjusts it in Settings → Voice. Also remote-pushable; a user's explicit
    // `voice_speed` pref wins. 0.8 is the user's preferred nav cadence. Settings slider goes to 0.5.
    val defaultVoiceSpeed: Float = DEFAULT_VOICE_SPEED,
    // The fleet default neural voice id (a Piper voice from PiperCatalog) — what onboarding downloads
    // and a fresh install activates. Remote-pushable via the signed bundle so a favorite voice can be
    // made everyone's default without an app release; a user's own pick (voice_model) always wins.
    val defaultVoiceId: String = DEFAULT_VOICE_ID,
    // The fleet default map color set ("modern" = the Google-sampled palette, "classic" = the
    // archived pre-sample look; the app ships both compiled). Remote-pushable so the default can
    // flip without an app release; a user's explicit pick (map_palette pref) always wins.
    val defaultMapPalette: String = "modern",
    // The fleet default for Settings > Data source & privacy > "Places come from": "open" (Vela
    // data alone, nothing about browsing reaches Google), "both" (the open layer plus one Google
    // request per settled view for what it lacks) or "google". Remote-pushable so the default can
    // flip without an app release (the user wanted the call kept on the signed channel,
    // 2026-09-16); a user's explicit pick (map_places_source pref) always wins.
    val defaultPlacesSource: String = "open",
    // Fleet switch for the route picker (Settings > Navigation). The Google-style picker is the
    // default; flipping this true in the signed bundle puts everyone who never touched the toggle
    // back on the classic panel, without an app release (their own choice always wins).
    val classicRoutePicker: Boolean = false,
    // Fleet-tunable NUMBERS: a flat name -> value map so a new dial is a config edit, never a
    // schema change. Read through [tune]; a missing key means the compiled default passed at the
    // call site, so an old bundle can never break a new app (and vice versa). SPEC 11.5 lists
    // every dial; `TuningDialsTest` keeps that table and the code in step.
    val tuning: Map<String, Double> = emptyMap(),
    /** Dials for canary builds only ([TuneOverride.canaryBuild]), read ahead of [tuning] there and
     *  never elsewhere, so a pushed value reaches canary builds alone. */
    val tuningCanary: Map<String, Double> = emptyMap(),
    // Remote overrides for the LANGUAGE-KEYWORD tables - the one part of the localized scrape that
    // reads localized TEXT to make a decision, so a bad or missing word in some language is exactly
    // the kind of thing that should be a config edit, not an app release (the transit gate had no
    // Hebrew at all until issue #71). Null = the compiled tables; a present map/list REPLACES the
    // compiled one wholesale (per language for the status maps).
    val statusClosedWords: Map<String, List<String>>? = null,
    val statusOpenWords: Map<String, List<String>>? = null,
    // Alternation terms for the transit-category gate (each becomes part of one case-insensitive
    // regex; plain words or small regex fragments both work).
    val transitCategoryWords: List<String>? = null,
    // Positional anchors of the Google-page departure-board parse (the transit fallback where
    // Transitous has no coverage) - the ONE scrape that had no remote-repair handle. Keys the
    // parser reads: "node" (the transit node's index in the place array, compiled 62), "groups",
    // "entries", "name". Null/missing keys = compiled defaults; the parser's shape search still
    // runs after the anchor, so this only needs pushing when BOTH drift.
    val stopBoardIndices: Map<String, Int>? = null,
    // Categories the transit gate must REJECT even when a word above matches - "Gas station"
    // contains "station", and boards now fetch by proximity, so a fuel stop next to a bus stop
    // showed that stop's departures (device report 2026-07-13). Multilingual like the gate itself.
    val transitExcludeWords: List<String>? = null,
    // Category words of a transit stop that is not a station (bus, coach, ferry): its board comes
    // from the nearest stop of its own kind, never a station beside it. Multilingual like the gate.
    val transitNotStationWords: List<String>? = null,
    // Bike-share operators never drawn as stations, by provider id or group name
    // (`Transitous.bikeShareSkip`): the escape hatch for a free-floating operator whose parking
    // spots get past the spacing and return rules. Absent or empty: none.
    val bikeShareSkip: List<String>? = null,
    // Dishes and drinks that count as describing words in a search along a route
    // (`QueryNameFilter`): "boba" or "pho" there is a kind of place, never a brand to narrow to.
    // A present list REPLACES the compiled one; singular forms, any language.
    val nameFilterFoodWords: List<String>? = null,
    // Colors for transit lines whose feed has none (`LineColors`, SPEC 8): agency name, then line
    // name (`*` for the agency's other lines), then "rrggbb" or "rrggbb/rrggbb" (fill, then text).
    // A remote agency replaces that agency's compiled lines; the others stay.
    val transitLineColors: Map<String, Map<String, String>> = DEFAULT_TRANSIT_LINE_COLORS,
    // Field-index paths of the DIRECTIONS response (2026-09-13): the route list, the per-route
    // summary and its distance / typical / in-traffic / typical-range / endpoint fields, and
    // the congestion spans. Remote keys merge over [DEFAULT_DIRECTIONS_PATHS] one at a time, like
    // [paths] does for search, so a moved traffic field is a config edit, not an app release.
    val directionsPaths: Map<String, List<Int>> = DEFAULT_DIRECTIONS_PATHS,
    // Google's search-as-you-type answer (2026-10-03; compiled-only from 2026-09-22): the endpoint
    // (everything before `&pb=`), the pb template ({SPAN} {LNG} {LAT} {W} {H}) and the positions
    // SuggestParser reads, relative to the response root for "rows" and to a row's content block
    // for the rest. Remote paths merge over [DEFAULT_SUGGEST_PATHS] one key at a time.
    val suggestEndpoint: String = DEFAULT_SUGGEST_ENDPOINT,
    val suggestPb: String = DEFAULT_SUGGEST_PB,
    val suggestPaths: Map<String, List<Int>> = DEFAULT_SUGGEST_PATHS,
    // The address at a point, the request Google Maps' dropped-pin card makes (2026-12-05): the
    // endpoint (everything before `&pb=`), the pb template ({SPAN} the view's span in meters, {VLNG}
    // {VLAT} its center, {W} {H} the window, {LNG} {LAT} the point) and the positions RevealParser
    // reads. Remote paths merge over [DEFAULT_REVEAL_PATHS] one key at a time.
    val revealEndpoint: String = DEFAULT_REVEAL_ENDPOINT,
    val revealPb: String = DEFAULT_REVEAL_PB,
    val revealPaths: Map<String, List<Int>> = DEFAULT_REVEAL_PATHS,
    // The review scrape's two levers that Google actually moves (2026-09-13): the WORD
    // alternations that find the reviews tab ("review") and the more-reviews button ("more"),
    // and the CSS SELECTORS of the review card and its parts ("card", "id", "moreToggle",
    // "author", "text", "date"). Null / missing keys = the compiled values in ReviewWords and
    // WebReviewsFetcher. Selectors are class names Google rotates; a rotation used to be an
    // app release.
    val reviewWords: Map<String, String>? = null,
    val reviewSelectors: Map<String, String>? = null,
    // The project's own addresses (repository, releases, site, this file), by the names
    // `VelaLinks` knows, so a renamed account or a moved repository reaches installed apps
    // through the signed channel. Https only; an unknown name or another scheme rejects the bundle.
    val links: Map<String, String> = emptyMap(),
    // The Android Auto replacements Settings > Android Auto names and links, in order (SPEC 10.6).
    // Remote because these apps are forks that come and go. Missing in the bundle: the compiled
    // [CarApp.DEFAULTS].
    val carApps: List<CarApp> = CarApp.DEFAULTS,
    // The community services' addresses (SPEC 11, Community services), so a moved or refusing
    // server is a push, not a release. Https only; a bad entry is dropped and the compiled value
    // stands. Overpass mirrors are tried in order, at most eight.
    val overpassMirrors: List<String> = app.vela.core.data.OverpassEndpoints.ENDPOINTS,
    val osrmBaseUrl: String = app.vela.core.data.RouteGeometry.OSRM_BASE,
    val valhallaBaseUrl: String = app.vela.core.data.ValhallaRouter.DEFAULT_BASE,
    val transitousBaseUrl: String = app.vela.core.data.transit.Transitous.BASE,
    // The browser identity the keyless scrape presents (2026-09-14). Chrome ships a stable release
    // every ~4 weeks, so a compiled constant is stale by construction - the shipped UA was Chrome
    // 124 (April 2024) well into 2026. Stale is a CORRECTNESS risk before a fingerprinting one:
    // Google serves different response shapes to different browser generations, so an old UA can
    // pin the scrape to a legacy code path that gets retired with no warning, arriving as
    // indistinguishable-from-ordinary calibration drift. [secChUa]'s major version MUST match
    // [userAgent]'s - they are pushed together for that reason. Both are sanitized on parse
    // (BrowserHeaders.sanitize): OkHttp throws on a control character inside a runCatching that
    // swallows it, so one stray newline in a pushed bundle would silently kill every scrape.
    val userAgent: String = DEFAULT_USER_AGENT,
    val secChUa: String = DEFAULT_SEC_CH_UA,
    /** Full Chrome build for the client hints; see VelaConfig.CHROME_FULL_VERSION. */
    val chromeFullVersion: String = app.vela.core.VelaConfig.CHROME_FULL_VERSION,
) {
    /** A fleet tuning dial (SPEC 11.5): the phone's adb override ([TuneOverride]) first, then in a
     *  canary build the bundle's [tuningCanary], then the bundle's [tuning], then [def]. A value
     *  that is not a finite number is skipped. */
    fun tune(key: String, def: Double): Double =
        TuneOverride.reader?.invoke(key)?.takeIf { it.isFinite() }
            ?: (if (TuneOverride.canaryBuild) tuningCanary[key]?.takeIf { it.isFinite() } else null)
            ?: tuning[key]?.takeIf { it.isFinite() }
            ?: def

    /** Every request URL and URL template in the bundle. [CalibrationStore.isAllowed] checks each
     *  one's host, so a new URL field goes in this list. */
    val requestUrls: List<String>
        get() = listOf(
            searchEndpoint, directionsEndpoint, reviewsEndpoint, photosEndpoint, sessionWarmUrl, suggestEndpoint,
            reviewFeedEndpoint, searchReviewsUrl, searchPopularTimesUrl, streetViewSearchUrl, streetViewPanoUrl,
            streetViewTileUrl, streetViewThumbUrl, trafficTileUrl, satelliteTileUrl, transitPageUrl, placePageUrl,
            cidPageUrl, homeWarmUrl, photoWarmUrl, myMapsKmlUrl, myMapsViewerUrl, revealEndpoint, searchPhotosUrl, photoTabsUrl, translateUrl,
        )

    // The fills below put the numbers in before the ids, so an id is never scanned for a placeholder.
    fun streetViewTile(panoId: String, x: Int, y: Int, zoom: Int): String =
        streetViewTileUrl.replace("{X}", x.toString()).replace("{Y}", y.toString()).replace("{ZOOM}", zoom.toString())
            .replace("{PANOID}", panoId)

    fun streetViewThumb(panoId: String, yawDeg: Double): String =
        streetViewThumbUrl.replace("{YAW}", yawDeg.toString()).replace("{PANOID}", panoId)

    /** [origin] and [destination] as "lat,lng"; [data] the `!4m` block. */
    fun transitPage(origin: String, destination: String, data: String, hl: String): String =
        transitPageUrl.replace("{ORIGIN}", origin).replace("{DESTINATION}", destination).replace("{HL}", hl)
            .replace("{DATA}", data)

    fun placePage(cid: String, hl: String): String = placePageUrl.replace("{HL}", hl).replace("{CID}", cid)

    fun cidPage(cid: String): String = cidPageUrl.replace("{CID}", cid)

    /** [mid] already URL-encoded. */
    fun myMapsKml(mid: String): String = myMapsKmlUrl.replace("{MID}", mid)

    fun myMapsViewer(mid: String): String = myMapsViewerUrl.replace("{MID}", mid)

    /** [hl] and [reqpld] already URL-encoded. */
    fun searchReviews(hl: String, reqpld: String): String =
        searchReviewsUrl.replace("{HL}", hl).replace("{REQPLD}", reqpld)

    /** [query] and [hl] already URL-encoded; [gl] a two-letter lower-case region code. */
    fun searchPopularTimes(query: String, hl: String, gl: String): String =
        searchPopularTimesUrl.replace("{HL}", hl).replace("{GL}", gl).replace("{QUERY}", query)

    companion object {
        // libritts_r speaker 14 — picked by ear as the clearest default (2026-07-02).
        // Browser identity for the scrape. Mirrors VelaConfig's compiled fallback; the live value
        // arrives in the signed bundle. Bump BOTH together - a hint advertising a different version
        // than the UA string is worse than sending no hint.
        const val DEFAULT_USER_AGENT = app.vela.core.VelaConfig.USER_AGENT
        const val DEFAULT_SEC_CH_UA = app.vela.core.VelaConfig.SEC_CH_UA

        const val DEFAULT_VOICE_SPEAKER = 14
        // 0.8× — the user's preferred nav cadence. (Briefly 0.72 on 2026-07-06 for consonant clarity,
        // reverted 2026-07-07 — the fragment-punctuation + 152nd fixes handle articulation directly.)
        const val DEFAULT_VOICE_SPEED = 0.8f
        // HFC Female — the user's pick for the fleet default voice (2026-07-03). Kept in sync with
        // VelaPiper.DEFAULT_VOICE_ID (the compiled fallback used where calibration isn't handy).
        const val DEFAULT_VOICE_ID = app.vela.core.voice.VelaPiper.DEFAULT_VOICE_ID
        const val DEFAULT_PHOTOS_ENDPOINT =
            "https://www.google.com/maps/_/MapsWizUi/data/batchexecute?rpcids=hspqX&source-path=/maps&hl=en&_reqid=1&rt=c"

        // Street View nearest-pano search (MapsJsInternalService/SingleImageSearch).
        const val DEFAULT_STREETVIEW_SEARCH_URL =
            "https://maps.googleapis.com/\$rpc/google.internal.maps.mapsjs.v1.MapsJsInternalService/SingleImageSearch"
        const val DEFAULT_STREETVIEW_SEARCH_BODY =
            "[[\"apiv3\",null,null,null,\"US\",null,null,null,null,null,[[0]]],[[null,null,{LAT},{LNG}],{RADIUS}]," +
                "[null,[\"en\",\"US\"],null,null,null,null,null,null,[2],null,[[[2,1,2]]]],[[1,2,3,4,8,6]]]"
        const val DEFAULT_STREETVIEW_TILE =
            "https://streetviewpixels-pa.googleapis.com/v1/tile?cb_client=maps_sv.tactile&panoid={PANOID}&x={X}&y={Y}&zoom={ZOOM}&nbt=1&fover=2"
        const val DEFAULT_STREETVIEW_THUMB =
            "https://streetviewpixels-pa.googleapis.com/v1/thumbnail?panoid={PANOID}&cb_client=maps_sv.tactile.gps" +
                "&w=408&h=240&yaw={YAW}&pitch=0&thumbfov=100"
        const val DEFAULT_REVIEW_FEED_ENDPOINT =
            "https://www.google.com/maps/_/MapsWizUi/data/batchexecute?rpcids=qv9Egd&source-path=%2Fmaps&hl=en&gl=us&_reqid=1&rt=c"
        const val DEFAULT_SEARCH_REVIEWS_URL =
            "https://www.google.com/httpservice/web/PrivateLocalSearchUiDataService/GetLocalBoqProxy?msc=gwsrpc&hl={HL}&reqpld={REQPLD}"
        const val DEFAULT_SEARCH_REVIEWS_PAYLOAD =
            "[null,[null,null,null,null,null,null,null,null,null,[null,1,null,null,null,null,null,null,null,null,null," +
                "[\"{FID}\"],null,null,null,null,[1,1,null,[[3],[4],[5],[6],[7]]],null,null,{TOKEN},null,null,null,0]]]"
        const val DEFAULT_SEARCH_POPULAR_TIMES_URL = "https://www.google.com/search?q={QUERY}&hl={HL}&gl={GL}"
        // The web map's own `/maps/vt` traffic tile, trimmed: no map version epoch, so it does not
        // rot. `!2straffic` the traffic layer, `!1e2` overlay, `!1i{z}!2i{x}!3i{y}` the tile.
        const val DEFAULT_TRAFFIC_TILES =
            "https://www.google.com/maps/vt/pb=!1m4!1m3!1i{z}!2i{x}!3i{y}!2m9!1e2!2straffic!3i999999" +
                "!4m2!1sincidents!2s1!4m2!1sincidents_text!2s1!3m8!2sen!3sus!5e1105!12m4!1e68!2m2!1sset!2sRoadmap!4e0!5m1!1e0"
        const val DEFAULT_SATELLITE_TILES = "https://mt1.google.com/vt/lyrs=s&x={x}&y={y}&z={z}"
        const val DEFAULT_TRANSIT_PAGE = "https://www.google.com/maps/dir/{ORIGIN}/{DESTINATION}/data={DATA}?hl={HL}&gl=us"
        const val DEFAULT_PLACE_PAGE = "https://www.google.com/maps?cid={CID}&hl={HL}&gl=us"
        const val DEFAULT_CID_PAGE = "https://www.google.com/maps?cid={CID}&hl=en"
        const val DEFAULT_HOME_WARM = "https://www.google.com/?hl=en&gl=us"
        const val DEFAULT_PHOTO_WARM = "https://www.google.com/maps?hl=en"
        const val DEFAULT_MY_MAPS_KML = "https://www.google.com/maps/d/kml?mid={MID}&forcekml=1"
        const val DEFAULT_SEARCH_PHOTOS_URL =
            "https://www.google.com/wizrpcui/_/WizRpcUi/data/batchexecute?rpcids=wTe8We&source-path=%2Fsearch&hl=en&gl=us&rt=c"
        const val DEFAULT_SEARCH_PHOTOS_PROTO =
            "[\"{FID}\",null,{TOKEN},\"{FILTER}\",null,null,null,null,null,null,\"LU_PHOTO_GALLERY\",null,null,0]"
        const val DEFAULT_PHOTO_TABS_URL =
            "https://www.google.com/httpservice/web/PrivateLocalSearchUiDataService/GetPlaceAttributeServiceBoqProxy?msc=gwsrpc&hl=en&gl=us&reqpld={REQPLD}"
        const val DEFAULT_PLACE_MENU_PROTO =
            "[null,[[[\"{FID}\"]],[[32]],[\"local-photo-browser\"],[null,null,[[\"en\"],[\"US\"]]]]]"
        const val DEFAULT_PHOTO_TABS_PROTO =
            "[null,[[[\"{FID}\"]],[[21],[35],[4]],[\"local-photo-browser\"],[null,null,[[\"en\"],[\"US\"]]]]]"
        const val DEFAULT_TRANSLATE_URL = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl={TO}&dt=t"
        const val DEFAULT_MY_MAPS_VIEWER = "https://www.google.com/maps/d/viewer?mid={MID}"

        /** The placeholders the code fills in each URL or pb template. A pushed template missing one
         *  keeps the compiled value (`CalibrationStore.parseBundle`). */
        val TEMPLATE_PLACEHOLDERS: Map<String, List<String>> = mapOf(
            "revealPb" to listOf("{SPAN}", "{VLNG}", "{VLAT}", "{LNG}", "{LAT}"),
            "searchReviewsUrl" to listOf("{HL}", "{REQPLD}"),
            "searchReviewsPayload" to listOf("{FID}", "{TOKEN}"),
            "searchPopularTimesUrl" to listOf("{QUERY}", "{HL}", "{GL}"),
            "streetViewPanoUrl" to listOf("{PANOID}"),
            "streetViewTileUrl" to listOf("{PANOID}", "{X}", "{Y}", "{ZOOM}"),
            "streetViewThumbUrl" to listOf("{PANOID}", "{YAW}"),
            "trafficTileUrl" to listOf("{z}", "{x}", "{y}"),
            "satelliteTileUrl" to listOf("{z}", "{x}", "{y}"),
            "transitPageUrl" to listOf("{ORIGIN}", "{DESTINATION}", "{DATA}", "{HL}"),
            "placePageUrl" to listOf("{CID}", "{HL}"),
            "cidPageUrl" to listOf("{CID}"),
            "myMapsKmlUrl" to listOf("{MID}"),
            "myMapsViewerUrl" to listOf("{MID}"),
            "searchPhotosProto" to listOf("{FID}", "{TOKEN}", "{FILTER}"),
            "photoTabsUrl" to listOf("{REQPLD}"),
            "photoTabsProto" to listOf("{FID}"),
            "placeMenuProto" to listOf("{FID}"),
            "translateUrl" to listOf("{TO}"),
        )

        // By-panoid metadata (photometa/v1). `!3m3!1m2!1e2!2s{PANOID}` selects the pano.
        const val DEFAULT_STREETVIEW_PANO =
            "https://www.google.com/maps/photometa/v1?authuser=0&hl=en&gl=us&pb=" +
                "!1m4!1smaps_sv.tactile!11m2!2m1!1b1!2m2!1sen!2sus!3m3!1m2!1e2!2s{PANOID}" +
                "!4m57!1e1!1e2!1e3!1e4!1e5!1e6!1e8!1e12!2m1!1e1!4m1!1i48!5m1!1e1!5m1!1e2!6m1!1e1!6m1!1e2" +
                "!9m36!1m3!1e2!2b1!3e2!1m3!1e2!2b0!3e3!1m3!1e3!2b1!3e2!1m3!1e3!2b0!3e3!1m3!1e8!2b0!3e3" +
                "!1m3!1e1!2b0!3e3!1m3!1e4!2b0!3e3!1m3!1e10!2b1!3e2!1m3!1e10!2b0!3e3"

        // hspqX request proto: feature id at [2][0], page size at [4][2][1].
        const val DEFAULT_RPC_CONTEXT = "CAE="
        const val DEFAULT_REVIEW_FEED_PROTO = "[[[\"{FID}\"],null,null,null,null,[null,null,null,[[1],[3]]]],[10,\"{TOKEN}\"],null,null," +
            "[null,null,null,null,null,null,81],null,null,[null,1,1,null,1,null,1,null,null,null,null,[1,1,null,[[1]]]],null,null," +
            "[3,1,null,null,null,[2]],null,[1]]"
        const val DEFAULT_PHOTOS_PROTO =
            "[2,null,[\"{FID}\",null,null,null,null,null,null,null,0],null," +
                "[null,[1200,1000],[null,{COUNT},null,null,1],null,null,null," +
                "[[[1,0,3],[2,1,2],[2,0,3],[8,0,3],[10,0,3],[10,1,2],[10,0,4],[9,1,2]],1],null,0]," +
                "null,null,null,null,null,null,null,null,null,null,[null,1,null,1]]"

        /** Directions response anchors (see DirectionsParser's header for the shape). Relative to
         *  the response root for routes/geometries, to the route node for summary/spans, and to
         *  the summary node for the rest. */
        val DEFAULT_DIRECTIONS_PATHS: Map<String, List<Int>> = mapOf(
            "routes" to listOf(0, 1),
            "geometries" to listOf(0, 7),
            "summary" to listOf(0),
            "legs" to listOf(1),
            "legSummary" to listOf(0),
            "distance" to listOf(2, 0),
            "typical" to listOf(3, 0),
            "traffic" to listOf(10, 0, 0),
            "typicalLow" to listOf(10, 4, 0),
            "typicalHigh" to listOf(10, 4, 1),
            "start" to listOf(7, 3, 2),
            "end" to listOf(7, 3, 3),
            "summaryText" to listOf(1),
            "spans" to listOf(3, 5, 0),
            // The summary's notes ("This route has tolls."), each with its icon (DirectionsParser.tolls).
            "advisories" to listOf(9),
            // A leg's end block (its address first) and, inside it, the code of the destination's
            // side: 1 left, 2 right (DirectionsParser.legSides).
            "legEnd" to listOf(4),
            "legEndSide" to listOf(3, 0, 15),
        )

        const val DEFAULT_SUGGEST_ENDPOINT = "https://www.google.com/s?tbm=map&gs_ri=maps&suggest=p&authuser=0&hl=en&gl=us"
        const val DEFAULT_SUGGEST_PB = "!2i{CURSOR}!4m12!1m3!1d{SPAN}!2d{LNG}!3d{LAT}!2m3!1f0!2f0!3f0!3m2!1i{W}!2i{H}!4f13.1" +
            "!7i20!10b1!12m6!1m2!18b1!30b1!2m2!1i203!2i100!19m4!1m3!1i1!2i1!3i1!20m1!1e1"
        /** Suggest response anchors (see SuggestParser's header). "lat2"/"lng2" are the fallback
         *  position inside the place node when the row has no top-level one. */
        val DEFAULT_SUGGEST_PATHS: Map<String, List<Int>> = mapOf(
            "rows" to listOf(0, 1),
            "title" to listOf(0, 0),
            "primary" to listOf(1, 0),
            "secondary" to listOf(2, 0),
            "lat" to listOf(11, 2),
            "lng" to listOf(11, 3),
            "lat2" to listOf(13, 0, 3, 2),
            "lng2" to listOf(13, 0, 3, 3),
            "featureId" to listOf(13, 0, 0),
            "kind" to listOf(3),
        )

        const val DEFAULT_REVEAL_ENDPOINT = "https://www.google.com/maps/preview/reveal?authuser=0&hl=en&gl=us"
        // Google's own request also carries `!4m2!1s<token>!7e81` after the point; the answers
        // were the same without it.
        const val DEFAULT_REVEAL_PB = "!2m9!1m3!1d{SPAN}!2d{VLNG}!3d{VLAT}!2m0!3m2!1i{W}!2i{H}!4f13.1" +
            "!3m2!2d{LNG}!3d{LAT}!5m5!2m4!1i800!2i600!3i1!4i8"
        /** Reveal response anchors (see RevealParser's header). Relative to the response root, except
         *  "parts", which is relative to the value under the key "partsKey" (a number, written as a
         *  one-element path) of the first JSON object found under "details", and "street", which
         *  is relative to the parts list. */
        val DEFAULT_REVEAL_PATHS: Map<String, List<Int>> = mapOf(
            "line1" to listOf(0, 0),
            "line2" to listOf(0, 1),
            "address" to listOf(1, 0),
            "lat" to listOf(1, 2, 2),
            "lng" to listOf(1, 2, 3),
            "details" to listOf(2),
            "partsKey" to listOf(184),
            "parts" to listOf(1),
            "street" to listOf(1),
        )

        val DEFAULT_PATHS: Map<String, List<Int>> = mapOf(
            "results" to listOf(64),
            // The query as Google read it: "neptune oyster" for "nepture oyster" (SearchResult.corrected).
            "echo" to listOf(0, 0),
            "single" to listOf(0, 1, 0, 14),
            // "At this place": the business(es) Google lists at a searched ADDRESS
            // (a sub-field of the single geocoded node). Lets an address snap to the
            // business there. Each entry's place node is at [i][0].
            "atThisPlace" to listOf(0, 1, 0, 14, 68),
            // "People also search for": a root-level list of similar places shown when a
            // search focuses on one result. Each entry is [featureId, name, [[_,_,lat,lng],
            // …, rating@6]] — see SearchParser.parseSimilarPlaces.
            "similar" to listOf(2, 11, 0),
            "name" to listOf(1, 11),
            "lat" to listOf(1, 9, 2),
            "lng" to listOf(1, 9, 3),
            "address" to listOf(1, 39),
            "addressComponents" to listOf(1, 2),
            "category" to listOf(1, 13, 0),
            "rating" to listOf(1, 4, 7),
            "reviewCount" to listOf(1, 4, 8),
            // The review counts by stars, 1-star first: [n1, n2, n3, n4, n5].
            "ratingHistogram" to listOf(1, 175, 3),
            "priceText" to listOf(1, 4, 2),
            // Gas stations: the live fuel price string ("$5.34/Regular") — pinned from a live
            // "gas stations" capture 2026-07-10 ([88] also carries the station type marker +
            // chain name; [0] is the price). Null on every non-fuel place.
            "fuelPrice" to listOf(1, 88, 0),
            // The same block's language-independent type ("SearchResult.TYPE_GAS_STATION") and the
            // place's country ("GB"), from captures of a London and a French search 2026-10-08:
            // [88] = [label, type, [type, country, ...], name, ...]. In the UK [88][0] is a fuel
            // label ("Diesel fuel"), which fuelPrice's digit gate keeps out.
            "placeType" to listOf(1, 88, 1),
            "countryCode" to listOf(1, 88, 2, 1),
            // The place's country as two letters ("US"); absent on a business that hides its address.
            "region" to listOf(1, 243),
            "website" to listOf(1, 7, 0),
            // The listing's text menus ([sections] at [1] of each) and the dishes marked popular
            // (name [4], photo [6][0][6][0]).
            "menus" to listOf(1, 125, 0),
            "menuHighlights" to listOf(1, 120, 4, 0, 1),
            // Action link (Google's "Book online" / "Reserve a table" / "Order online"
            // button): the primary action node at [1][75][0][0][5] — label [0], URL [1][2][0].
            // The label adapts per business type (booking salon, reservations restaurant, …).
            // Every action button of the place, "actions" [1][75][0]: type [0], partners [2], label [5][0],
            // link [5][1][2][0], short label [5][10].
            "actions" to listOf(1, 75, 0),
            "actionLabel" to listOf(1, 75, 0, 0, 5, 0),
            "actionUrl" to listOf(1, 75, 0, 0, 5, 1, 2, 0),
            "phone" to listOf(1, 178, 0, 0),
            "featureId" to listOf(1, 10),
            "placeId" to listOf(1, 78),
            // Preview photos. Google MOVED this block [105]→[72] (drift caught 2026-06-27:
            // every place lost its hero strip); the photo array is now [1][72][0], each
            // photo's FIFE URL still at [6][0]. Verified live (Taco Bell / Starbucks / a salon).
            "photos" to listOf(1, 72, 0),
            "featuredReview" to listOf(1, 142, 1, 0, 1, 0, 0),
            "about" to listOf(1, 100, 1),
            // The business's posts: [1][122][1], each [1][0][0][0] text, [2][0] posted epoch,
            // [4][1]/[4][2] link and label, [5][0][0] photo (captured 2026-09-27).
            "updates" to listOf(1, 122, 1),
            // Editorial one-liner ([32][1][1] = the fuller "Classic burger chain
            // serving…"; [32][0][1] is the shorter category subtitle) and the
            // owner-written "From the owner" blurb ([154][0][0]).
            "editorialSummary" to listOf(1, 32, 1, 1),
            "ownerDescription" to listOf(1, 154, 0, 0),
            "openStatus" to listOf(1, 203, 1, 8, 0),
            "statusRich" to listOf(1, 203, 1, 4, 0),
            // RETIRED (2026-07-04) — kept only so an older installed app reading a NEWER remote
            // bundle still finds the keys it expects. These ints were pinned from an hl=fr capture
            // as an open/closed code (6=open/5=closed/13=soon), but a live EN capture DISPROVED
            // that: closed pharmacies carried 6 and an Open-24-hours business carried 13/4 —
            // they're span/style markers, and the fr agreement was a coincidence. The parser no
            // longer reads them; open/closed is parsed from the localized status TEXT
            // (SearchParser.parseOpenNow's per-language keyword table). Do not resurrect.
            "statusCodeRich" to listOf(1, 203, 1, 4, 1, 0, 1),
            "statusCodeSimple" to listOf(1, 203, 1, 8, 1, 0, 1),
            "status118" to listOf(1, 118, 0, 3, 1, 4, 0),
            "hours203" to listOf(1, 203, 0),
            "hours118" to listOf(1, 118, 0, 3, 0),
            // The whole [118] list: named in-store departments ("Safeway Pharmacy", "Delivery"),
            // one entry each — name@[0], weekly hours@[3][0] (readHours shape), status@[3][1][4][0].
            // status118/hours118 above read its FIRST entry; kept for older remote bundles.
            "departments" to listOf(1, 118),
            // Permanently-closed flag: place node `[23]` == 1 (null on an open place).
            // It's how Google marks dead POIs that carry no open/closed status text,
            // and — unlike popular times — it survives the keyless degraded response.
            "closedFlag" to listOf(1, 23),
            // The "Suggest an edit" menu: entries with their kind at [6]. A place Google has marked
            // closed carries kind 3, "Reopen this place" (SearchParser.hasReopenAction).
            "editMenu" to listOf(1, 96, 5),
            // Popular-times histogram: [84][0] = 7 days, each [d][0]=day-of-week,
            // [d][1]=hourly [hour, occupancy%, …]. Relative to the place node [1].
            "popularTimes" to listOf(1, 84),
            // "People also search for" under a FOCUSED result (root-relative, 2026-10-03): entries are
            // [_, placeNode] like the results list, so they parse with the same paths. A chain's other
            // branches sit here when a name search focuses one branch (discussion #656).
            "alsoSearched" to listOf(0, 1, 0, 14, 99, 0, 0, 1),
        )

        /**
         * London's lines in TfL's own colors, for the feeds that leave them out (#1025): the RGB
         * values of TfL's color standard, Issue 11 (August 2026, content.tfl.gov.uk). Keyed by the
         * agency names Transitous gives: the UK bus and light rail feed has no color for the
         * Underground, the DLR, Tramlink or the cable car. The Overground and the Elizabeth line
         * come from the national rail feed with colors of their own and are here in case it drops
         * them. The standard names no text colors, so `LineColors.textOn` picks black or white, except
         * on the Bakerloo, where the two are nearly tied and TfL's signs use white.
         */
        val DEFAULT_TRANSIT_LINE_COLORS: Map<String, Map<String, String>> = mapOf(
            "London Underground (TfL)" to mapOf(
                "Bakerloo" to "b26300/ffffff",
                "Central" to "dc241f",
                "Circle" to "ffc80a",
                "District" to "007d32",
                "Hammersmith & City" to "f589a6",
                "Jubilee" to "838d93",
                "Metropolitan" to "9b0058",
                "Northern" to "000000",
                "Piccadilly" to "0019a8",
                "Victoria" to "039be5",
                "Waterloo & City" to "76d0bd",
            ),
            "London Overground" to mapOf(
                "Liberty" to "5d6061",
                "Lioness" to "faa61a",
                "Mildmay" to "0077ad",
                "Suffragette" to "5bbd72",
                "Weaver" to "823a62",
                "Windrush" to "ed1b00",
                "*" to "fa7b05",
            ),
            "Elizabeth line" to mapOf("*" to "60399e"),
            "London Docklands Light Railway - TfL" to mapOf("*" to "00afad"),
            "London Tramlink" to mapOf("*" to "5fb526"),
            "IFS Cloud Cable Car" to mapOf("*" to "dc241f"),
        )

        val DEFAULT = Calibration(
            version = 1,
            searchEndpoint = "https://www.google.com/search?tbm=map&authuser=0&hl=en&gl=us",
            searchPb = SearchPb.DEFAULT_TEMPLATE,
            directionsEndpoint = "https://www.google.com/maps/preview/directions?authuser=0&hl=en&gl=us",
            directionsPb = DirectionsPb.DEFAULT_TEMPLATE,
            reviewsEndpoint = "https://www.google.com/maps/preview/review/listentitiesreviews?authuser=0&hl=en&gl=us",
            reviewsPb = "!1m2!1y{HIGH}!2y{LOW}!2m2!2i0!3i20!3e1!5m2!1svela!7e81",
            sessionWarmUrl = "https://www.google.com/maps?hl=en&gl=us",
            photosEndpoint = DEFAULT_PHOTOS_ENDPOINT,
            photosProto = DEFAULT_PHOTOS_PROTO,
            streetViewPanoUrl = DEFAULT_STREETVIEW_PANO,
            paths = DEFAULT_PATHS,
            directionsPaths = DEFAULT_DIRECTIONS_PATHS,
        )
    }
}

/**
 * The per-phone override every [Calibration.tune] read takes first, in `:core` as in `:app`.
 * The app installs its `adb shell setprop debug.vela.tune.<key> <n>` reader (`AppTune.install`)
 * before anything is injected. Null in unit tests: a dial then reads the bundle, then its default.
 */
object TuneOverride {
    @Volatile var reader: ((String) -> Double?)? = null

    /** This build is a canary (its version name ends in `-canary`), set by `:app` at start:
     *  [Calibration.tuningCanary] applies. */
    @Volatile var canaryBuild = false
}
