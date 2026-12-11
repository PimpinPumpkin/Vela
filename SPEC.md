# Vela Maps - technical specification

The technical reference: rules, contracts, constants and thresholds, stated as what the code
does now. Where this file and the code disagree, the code is right. `docs/book/` explains each
subsystem in prose; section 16 lists the other documents.

**Contents**

- [1. Product definition](#1-product-definition)
- [2. Architecture](#2-architecture)
- [3. The Google extractor](#3-the-google-extractor)
- [4. Routing and navigation](#4-routing-and-navigation)
- [5. Places](#5-places)
- [6. Map rendering](#6-map-rendering)
- [7. Offline data](#7-offline-data)
- [8. Transit](#8-transit)
- [9. Voice, dictation and language](#9-voice-dictation-and-language)
- [10. User interface](#10-user-interface)
- [11. Remote resilience](#11-remote-resilience)
- [12. Degoogled constraints](#12-degoogled-constraints)
- [13. Performance model](#13-performance-model)
- [14. Privacy, diagnostics and location hygiene](#14-privacy-diagnostics-and-location-hygiene)
- [15. Build, release and distribution](#15-build-release-and-distribution)
- [16. Where the rest lives](#16-where-the-rest-lives)

---

## 1. Product definition

### 1.1 What it is

Vela Maps (`app.vela`) is a maps and navigation app for Android phones without Google Play
services: search, places, routing, traffic-aware ETAs and turn-by-turn navigation. It targets
GrapheneOS and other ROMs with no GMS. License GPLv3. Distribution is F-Droid and Obtainium.

### 1.2 Non-negotiables

- No Vela backend. Each install talks to its sources directly from the user's own IP, like one
  logged-out browser. There is no shared API key and no server tier.
- No static shared Google credential. Sessions bootstrap per install (`GoogleSession`). The
  project's legal footing rests on this.
- Open data draws the map: open vector tiles, and by default Vela's own bake of open datasets
  for places. Section 1.4 lists what Google is asked for.
- Degoogled at runtime (section 12): AOSP location and TTS only; no FCM, Firebase, Play
  Integrity or fused location.
- Recalibratable without a release. Field indices, pb templates, endpoints, word tables,
  tuning dials and parse logic ship over a signed remote channel (section 11), because Google
  reshapes its endpoints.

### 1.3 Non-goals

- Account sync of any kind.
- Anything that needs a Google sign-in, such as review "helpful" counts (section 3.4).
- A Vela-hosted tile, routing or search service.

### 1.4 Capability and source matrix

| Capability | Source | Reaches Google | Works offline |
| --- | --- | --- | --- |
| Basemap | OpenFreeMap Liberty vector tiles, or a downloaded PMTiles region | No | With a downloaded region |
| Place icons while browsing | Vela data by default (Overture, AllThePlaces and OpenStreetMap, baked in this repo); Google's ambient places or both by setting (section 5.1) | Only in Google or Both mode | Vela data, with a downloaded region |
| Opening a place | Google listing, correlated to the tapped feature | Yes, unless the lookup toggle is off | Tile data, or a saved copy |
| Search | Google autocomplete per typing pause (`suggest`), Google `search?tbm=map` on submit, Photon beside them for house-number text; offline, the place packs and the downloaded places archives (`PlacesArchiveSearch`, ranked with the packs in `OfflineRank`) | Yes | Region packs, places archives |
| Reviews, photos, popular times, About | Photos: one `hspqX` request. Popular times and details: the search reply or one focused search. Reviews: a hidden WebView scrape. The page walk only as fallback or for More photos | Yes | Saved copy only |
| Driving route | Google's line with open-data steps (`HybridRoute`, section 4.1): FOSSGIS OSRM's where both routes share the road, else a Valhalla map match, map-tile street names, then bare turns. Without Google: the OSRM route. Without OSRM: the on-phone router where a region answers, else Google's line with map-tile street names | Yes | Downloaded `.obf` region |
| Traffic and live ETA | Google directions | Yes | No |
| Walking, cycling | Walk: OSRM foot; Google's walk only when 15% shorter (`WALK_GOOGLE_SHORTER`). Bike: safety-weighted by default, on-phone profile, else Valhalla | Walk: to compare. Bike: not by default | Downloaded region |
| Traffic layer; satellite past Esri's imagery (z17 to z19 outside towns) | Google raster tiles, both off by default | Yes | No |
| Traffic controls (lights, stops, crossings, humps) | Per-region road-features bake, Overpass only where no region exists | No | Yes |
| Surveillance and speed cameras | Bundled and hosted DeFlock dataset; OSM speed cameras | No | Yes |
| Fuel prices on gas stations | US: Google's search reply. UK: the government's Fuel Finder, trimmed and hosted on the `fuel-gb` release (5.8) | US: in the search. UK: no | UK: the last file downloaded |
| Bridge openings (Netherlands) | NDW open data, `planningsfeed_brugopeningen` | No | No |
| Transit boards and stop icons | Transitous (open GTFS + GTFS-Realtime); a Google-listed stop Transitous does not cover falls back to the stop's Google page | Only as the fallback | Last board seen, cached areas |
| Transit directions | Google's transit page; Transitous' planner (`/api/v1/plan`) when Google is off, answers nothing, or answers with walking only | Yes, unless Google is off | No |
| Bike-share stations | Transitous (`/api/v1/rentals`, the operators' GBFS feeds), behind a layer that is off by default (section 8) | No | No |
| Bike-share trips | Transitous' planner (`/api/v1/plan` with `RENTAL`), behind the Bike tab's "Bike share" chip, off by default (section 8) | No | No |
| Street View | Google keyless pano metadata and tiles, rendered in-app | Yes | Viewed panoramas |
| Reverse geocoding (pins, house-number and building taps) | The phone's earlier answers, then Google's dropped-pin lookup, the downloaded address packs, and Nominatim (3.1) | Yes, unless Google is off or the phone already has the answer | Earlier answers and the address packs; with neither the pin reads "Dropped pin" |

---

## 2. Architecture

### 2.1 Modules and boundaries

Two Gradle modules.

- `:core` is the UI-agnostic extractor: data sources, parsers, routers, the navigation engine,
  offline stores, remote config, diagnostics. No MapLibre type and no Android UI type appears
  in it; coordinates convert at the view boundary. Compile-time switches are in `VelaConfig`.
- `:app` is the Compose UI, MapLibre Native 13.6.1, the foreground navigation service, the
  Android Auto service and the six hidden WebView pages. Root package `app.vela`,
  application class `VelaApp`.

`:app` reads `:core`; `:core` cannot read `:app`. A setting that must act inside `:core` is
written by `:app` into a plain flag there: `CategoryFilter.enabled`, `LowRamMode`,
`LowDataMode`, `NoGoogle`, `RoutingPrefs`, `RoadNumbers`, `SpokenRoadNames`, `SpokenDetail`.

#### Use Vela without Google

`GoogleFree` (Settings > Privacy, pref `google_free`, default off) mirrors into
`NoGoogle.enabled`. With it on:

- Search answers from Photon, two requests run together: 20 results softly biased toward the
  user, and 10 inside a hard box around the view for partial addresses. Vela's own places lead
  the list (place packs plus the places archive, downloaded or streamed by HTTP range,
  `PlacesArchiveSearch`). Photon is skipped when they answer a category query, or a name query
  with a hit within the view span of its center, at least `GOOGLE_FREE_NEAR_M` (3 km) and at
  most `GOOGLE_FREE_NEAR_CAP_M` (25 km).
- The page-2 search, the ambient fan-out, reviews and photos answer empty. Street View
  answers null.
- The map's place icons come from Vela data whatever "Place icons" holds, and the pick is kept
  (5.1).
- The Google directions call answers empty, so every route is the open router's: no traffic, no
  Google alternates, no abbreviated fallback. Transit directions come from Transitous' planner.
- A point's address (a dropped pin, a tapped house number or building) comes from the phone's
  earlier answers, the downloaded address packs or Nominatim (3.1, Reverse geocoding).
- In `:app`, `HiddenWebView.request` returns null, the traffic raster is not added, the
  satellite Google fallback draws no deep layer, the tap lookup is skipped, and the Street View
  pill and the full-screen reviews page are hidden.
- A short Google Maps link (`maps.app.goo.gl`) is resolved by a cookieless request to Google's
  shortener that reads the redirect and stops (`ShortLinks.resolve`), only while "Open shared
  Google Maps links" (`GoogleFree.resolveLinks`, pref `google_free_resolve_links`, default on)
  is on. Off, it is refused with a toast. A short link opened from another app takes the same
  path (`MainActivity.handleIntent` hands it to `openSharedText`). The shortener's usual target
  is a place link with no coordinate, only the place's feature id (`MapLink.featureId`): the
  name is searched near the id's S2 cell (`MapLinkParser.featureCell`), the map moves there,
  and the hit whose id matches opens (`pickLinkHit`). A `maps.google.com/?cid=<id>` link
  carries only the id's second half and no name, and Google answers it with a page, not a
  redirect; it is not opened (ROADMAP). The target is parsed on the phone and searched
  through the open sources.
- A shared list is refused (`importList` returns null): its places exist only on Google's
  servers.

### 2.2 Module tree

The main classes by package. Parentheses name a class inside the preceding file.

```
:core  (app.vela.core)
  VelaConfig, di/CoreModule
  model/          LatLng, Place, Route, Maneuver, Transit types
  data/
    MapDataSource, MockMapDataSource
    google/
      GoogleSession, GoogleMapsDataSource
      GoogleRefusal, SearchRefusal   Google refusing a client; search's hold after one (5.6)
      PbBuilder, SearchPb, DirectionsPb, RevealPb   request protobuf grammar
      GoogleResponse        XSSI strip and positional-array navigator
      PolylineCodec, StreetViewParser
      parse/                Search, Directions, Transit, Photos, Reviews, EntityList,
                            PopularTimes, Reveal (a point's address) parsers
    naming/               HybridRoute, LineNamer, RoadNameTiles
    RouteGeometry         OSRM steps, lanes, via snapping
    RouteEngine           on-phone routing interface
    ObfRouteEngine        OsmAnd router over .obf files
    ValhallaRouter        bicycle routing, map matching
    RouteCorridor         search along a route; ahead() during a drive
    PhotonGeocoder, ShortLinks, PlaceCache, StreetViewCache
    PinAddressCache       earlier answers of the reverse geocode (3.1)
    OverpassPois, OverpassEndpoints, OverpassTrafficSignals, OverpassAlprCameras
    OpenServiceDials, NominatimGate   remote limits of the open services (11)
    NdwBridgeOpenings     Dutch bridge openings (NDW open data); BridgeAlerts
    OfflinePoiStore, OfflineAddressStore, OfflinePacks, OfflineRank
    transit/Transitous    MOTIS client: stops, boards, trips, plans, bike-share stations and trips
    transit/OsmStations   OSM's stations from the baked station table; which stops are one station
    CategoryFilter        content gating
    tiles/                map style catalog
  net/            GoogleTransport (the Cronet hook, AgedSession)
  location/       LocationProvider (AOSP), HeadingProvider, MotionProvider, SpeedKalman,
                  AlongRouteFilter, DemoTrace
  nav/            NavEngine (pure), NavSession, NavReplay, RouteProjection, RouteBar,
                  CameraAlerts, CameraFacing, CameraDetour, DetourEstimate, SpeedingAlerts,
                  AheadAlerts, LimitDrops, ExitLabel
  voice/          VoiceGuide, NeuralSynth, SpokenScript, SpeechText
  feedback/       Haptics
  config/         Calibration, CalibrationStore, BundleSignature, JsSandbox, JsTransforms
  search/         QueryIntents, VoiceCommandExamples
  replay/         TripLog, TripScrub, TripShareBatch
  i18n/           NavStrings
  util/           SunTimes, NameScript, PlaceNames, OpeningHours, Jitter, OsmHours (lines()
                  is the one entry point for OSM opening_hours)
  diag/           DiagLog, DiagEvent

:app  (app.vela)
  MainActivity, VelaApp
  ui/map/         MapScreen, VelaMapView, MapViewModel, NavController, SearchGates, HouseNumberPin,
                  PoiIcons, AmbientStability, FollowEstimator, RoadShields, MapFonts,
                  StyleLayers, MapDpadController
  ui/place/       PlaceSheet (DirectionsPanel), GoogleChooser, RouteTopCard, StopsEditor,
                  PlaceOrigin, StreetViewScreen
  ui/nav/         NavOverlays (ManeuverBanner, NavControls), StepsSheet, RouteBarStrip,
                  RoundaboutGlyph, RouteShield
  ui/search/      SearchBar
  ui/settings/    SettingsScreen, SettingsHub, SettingsScaffold, sections/
  ui/theme/       AppTheme, Theme
  ui/             settings holders (section 2.3), SheetPalette, Format (Units), VelaMenu,
                  VelaDialog, DpadFocus, AdaptiveDensity, QuickCategories
  web/            HiddenWebView and its six pages (WebCidResolver, WebDirectionsFetcher,
                  WebPhotoFetcher, WebPopularTimesFetcher, WebReviewsFetcher,
                  WebStopDeparturesFetcher), ReviewsPanel, WebViewIdentity,
                  WebViewCookieJar, WebProxy, SessionRotation, GoogleStanding,
                  GoogleTelemetry
  net/            CronetTransport, SearchRefusalSim
  offline/        ObfStore, RegionCatalog, RegionPolys, PoiPackStore, PlacesTileStore
                  (PmtilesRegionStore, BasemapTileStore), PlacesArchiveSearch,
                  PmtilesReader, PmtilesPatch, PmtilesCompact, OverlayTileStore,
                  MaxspeedOverlayStore, GlyphPackStore, OfflineMaps, LegacyGraphs
                  (removes old GraphHopper graphs)
  car/            VelaCarAppService, VelaCarSession, CarMapRenderer, CarBridge,
                  ManeuverMapper, screen/
  data/           RoadFeatures, FlockCameras, ContactAddresses, TransitStopCache,
                  TransitBoardCache, OsmStationFiles
  voice/          AsrRecognizer, AsrEngine, PiperSynth, VoiceInstaller, KokoroInstaller
  service/        NavigationService, NavGlyphs
  download/       DownloadService (DownloadWork)
  update/         SelfUpdater, ApkChoice, InstallSource, KeepUpdating
  diag/           DiagExporter, DiagScrub, NavTrace, CrashCatcher
  replay/         TripStore
  streetview/     PanoramaView, StreetViewTiles
```

### 2.3 Seams and process-wide state

- `MapDataSource` is the only interface the UI depends on. `GoogleMapsDataSource` is the real
  scraper; `MockMapDataSource` keeps the app usable with no network. `CoreModule` binds one by
  `VelaConfig.USE_GOOGLE_SOURCE`.
- `GoogleSession` bootstraps a logged-out session. The in-memory cookie jar pre-seeds Google's
  `SOCS` and `CONSENT` cookies so an EU session is not sent to `consent.google.com`, and drops
  any `Set-Cookie` that would downgrade `CONSENT`.
- Settings are process-wide holders, a `mutableStateOf` mirror over `SharedPreferences`,
  started in `VelaApp.onCreate`. A holder not started there reads its default on every launch.
  They are `AppFont`, `AppLocale`, `AppTheme`, `BikeSafe`, `BuildingDebug`, `BuildingOverlay`,
  `Buildings3d`, `CategoryChipsPref`, `ContactsSearch`, `DetailsRetry`, `DynamicColor`,
  `FasterRouteAuto`, `Flock`, `FlockDetour`, `FlockNavAlert`, `FlockRouteAlert`,
  `FullPlaceLoad`, `GoogleFree`, `HideAdult`, `HideExternalLinks`, `HouseNumbers`,
  `LayersButton`, `LimitDropAlert`, `LinkAction`, `LiveReviews`, `LoadPhotos`, `LockScreenNav`,
  `MapColors`, `MapPoiPrefs`, `MapTilt`, `NavEndConfirm`, `NavNorthUp`, `NorthLock`, `OfflinePlaces`, `Onboarding`,
  `OpenNowDefault`, `OtherLocationsAuto`, `PageTransitions`, `ParkingButton`, `PauseInBar`, `PhotosOnTap`,
  `PipTurnCard`, `PreferButtons`, `PuckStyle`, `QuickChipsPref`, `RegionUpdates`, `ResultTapZoom`, `ReviewsOnTap`, `RoadLabel`,
  `RoadNumbers`, `RouteLineWidth`, `RoutePicker`, `RouteTrafficOnTap`, `RouteTrail`, `SatelliteLayer`, `ShowReviews`,
  `SimLocation`, `SmoothZoom`, `SpeechPreload`, `SpeedCamWarn`, `SpeedCams`, `SpeedDisplay`,
  `SpeedingAlert`, `SpokenDetail`, `SpokenRoadNames`, `StartView`, `TollWarning`, `Topography`, `Traffic`,
  `TransitLayer`, `TurnDeclutterPref`, `UiScale`, `Units`, `VoiceSearch`, `WhatsNew`.
- `MemoryPressure`, `PipMode`, `ConstrainedNetwork` and `DriveAlerts` hold runtime state, not a
  pref. `DriveAlerts` starts on first use (4.7, Alerts from the fixes).
- One view model. `MapViewModel` owns `MapUiState` and delegates navigation to `NavController`
  through `NavController.Host`. Nav code never reaches into the view model. Anything an
  init-time collector touches is declared above `init`: `viewModelScope` is `Main.immediate`,
  so a collector's first pass runs inline, before properties declared below `init` exist.

### 2.4 Data flow, search example

`MapScreen` calls `MapViewModel.search()`, which calls `GoogleMapsDataSource.search()`. That
builds the `pb` with `SearchPb`, issues the GET, and parses the body with a remote JS transform
when one is pushed (`JsTransforms.searchOverride`, section 11), otherwise with `GoogleResponse`
plus `SearchParser` over the calibrated index paths. The list passes through a second JS hook
(`refineSearch`) and returns to the view model, which publishes it into `MapUiState`.

---

## 3. The Google extractor

Google's field numbers and array indices move when it reshapes a response. The live values are
in `calibration.json` (section 11). `Calibration.DEFAULT` is the compiled fallback and is
brought in step at each release. The `PbBuilder` grammar and `PolylineCodec` need no
calibration. A response that no longer matches throws `CalibrationNeededException`, which the
UI shows as a notice.

### 3.1 Endpoints

No request carries a key or an account. A bundle is rejected unless every Google address in it
is on one of the hosts the compiled addresses use (`CalibrationStore.ALLOWED_HOSTS`, section 11).

| Purpose | Request |
| --- | --- |
| Session cookies | `GET /maps?hl=en&gl=us` (`sessionWarmUrl`), once per session before the first data call: at launch and after a new session (`GoogleSession.ensure`) |
| Search | `GET /search?tbm=map&authuser=0&hl=en&gl=us&q=<q>&pb=<SearchPb>` |
| Ambient places | the search endpoint, one request per category term (5.4) |
| Autocomplete | `GET /s?tbm=map&gs_ri=maps&suggest=p&authuser=0&hl=en&gl=us&pb=<suggestPb>&q=<q>&tch=1&ech=<n>` (`suggest`, `SuggestParser`) |
| Driving line, traffic, alternates | `GET /maps/preview/directions?authuser=0&hl=en&gl=us&pb=<DirectionsPb>` (4.1) |
| Steps | FOSSGIS OSRM, `routing.openstreetmap.de/<backend>/route/v1/driving/<coords>?overview=full&geometries=polyline6&steps=true`, backend `routed-car`, `routed-bike` or `routed-foot` |
| Map match; safety-weighted bicycle | FOSSGIS Valhalla, `valhalla1.openstreetmap.de`: `/trace_route` and `/trace_attributes`; `/route` with costing `bicycle`, `use_roads` 0.1 |
| Photos | `POST .../batchexecute?rpcids=hspqX` (3.7); the page walk as fallback and for photo categories |
| Reviews | hidden scrape of the place's `?cid=` page; the `qv9Egd` feed behind `nativeReviewFeed` (3.7) |
| Place details | the search endpoint with name plus address (`placeDetails`); the details page as last resort |
| Shared list | `/maps/preview/entitylist/getlist`, the request built from the list id in the share link, or lifted from the share page for a link without one (3.5) |
| My Maps | `GET /maps/d/kml?mid=<id>&forcekml=1` (`myMapsKmlUrl`), then the viewer page (`myMapsViewerUrl`) (5.6) |
| Transit directions | hidden WebView on `/maps/dir/<o>/<d>/data=!4m2!4m1!3e3` (`transitPageUrl`, section 8) |
| Street View metadata | `POST` to `streetViewSearchUrl`; by pano id `photometa/v1` (`streetViewPanoUrl`) (10.7) |
| Street View tiles | `streetviewpixels-pa.googleapis.com/v1/tile` (`streetViewTileUrl`) |
| Reverse geocoding | `GET /maps/preview/reveal?authuser=0&hl=en&gl=us&pb=<revealPb>` (`revealEndpoint`, the request Google Maps' dropped-pin card makes; Reverse geocoding, below), when the phone has no earlier answer. Nominatim `/reverse` through `NominatimGate`, which the remote settings can space a second or more apart, comes after it and the address packs |

The OSRM, Valhalla, Transitous and Overpass addresses are bundle fields, and each open service
has an off switch and its limits there (11, Community services).

A bare `q=` returns an empty envelope; results come from the viewport in the `pb`. `hl=en` is
rewritten to the app language when `SearchParser.STATUS_LANGS` has it (Chinese as `zh-CN` or
`zh-TW`), and `gl=us` to the phone's region.

#### Reverse geocoding

`GoogleMapsDataSource.reverseGeocode` answers a dropped pin, a tapped house number, building or
unnamed icon, the crosshair pick and a link's bare coordinate. It asks each source only when the
ones before it have no answer:

1. The phone's earlier answers (`PinAddressCache`, below).
2. Google, with Google on and "Look up dropped pins on Google" on (`GooglePinLookup`, pref
   `google_pin_addresses`, default on, mirrored to `:core` as `GooglePinAddresses`):
   `googleReverse`, after `GoogleSession.ensure`, at most `REVEAL_AT_ONCE` (3) at a time so a
   link's many bare points do not go out together. Any failure, refusal, or reply that names
   nothing goes on. With the switch off the point never reaches Google.
3. The downloaded address packs (`OfflineAddressStore.reverseHit`, below). A house-number
   answer ends the search.
4. Nominatim (`nominatimReverse`).

Offline (the app's `offlineNow()`) only 1 and 3 are asked. A pack answer that names only the
street is used when Nominatim is not asked or has nothing; online, Nominatim's answer wins, since
it usually has the house number. A pack's estimated number (below) is used offline and when
Nominatim fails. Online it gives way only to a Nominatim house number matched within
`REV_ADDR_M` (60 m) of the point, or given with no point: Nominatim reads OSM's interpolation
lines, which the packs lack, while a farther house is one the packs passed over. The app sets the cache, the packs and the offline test on the
data source at startup (`pinCache`, `addressPacks`, `online`). `fillUnlinkedAddress` asks the
packs itself and passes `packs = false`.

- Request: `revealPb` (`RevealPb`) is a view `SPAN_M` (1560 m, through `RequestShape.span`)
  tall centered on the point, in the install's window (`BrowserViewport`), then the point.
  Google's own request also carries `!4m2!1s<token>!7e81` after the point; the answers were the
  same without it. Counted as "pin addresses" (`GoogleUsage`).
- Reply (`RevealParser`, positions in `revealPaths`): `[0]` the card's two lines, `[1][0]` the
  full address, `[1][2]` `[_, _, lat, lng]` the matched point, and under `[2]` one JSON object
  whose key `184` (`partsKey`) holds `[[kinds], [neighborhood, street, street, city, postal
  code, state, country]]`. The object's position in `[2]` varies (90, 111 and 114 in the
  recorded replies), so it is found by its key.
- Line 1 is the street address, a range between houses ("501-555 Antioch Dr"), or what is at
  the point: a business or landmark ("Big Ben"), a water body ("San Francisco Bay", with a
  matched point kilometers off). A business or landmark has its street in the parts when Google
  has one. London, Paris and Tokyo answer in local format.
- The pin (`id` `pin:<lat>,<lng>`, at the pressed point): the name is the street part, less a
  leading place name (Tokyo writes "JR Tokyo Station, 1-chōme-9-1 Marunouchi"), else line 1,
  else "Dropped pin". The address is the full address less a leading place name, so a tap that
  borrows a pin's address never takes another business's name. `addressAt` is the matched point
  when the street starts with one house number (not a range) and the point is
  `ADDRESS_AT_MIN_M` to `ADDRESS_AT_MAX_M` (5 to 150 m) off, as for Nominatim. A range, a
  landmark without a street and water never set it. A reply without the parts keeps line 1 and
  the full address and sets no `addressAt`.
- Earlier answers (`PinAddressCache`): one JSON file, `cacheDir/pin_addresses.json`, a list of
  `{key, savedAtMs, name, address, atLat, atLng}`. The key is the point rounded to 0.0001°
  (`CELLS_PER_DEG`, 11 m north to south). An answer is kept `MAX_AGE_MS` (30 days), at most
  `MAX_ENTRIES` (2000) with the oldest dropped first; the file is rewritten whole on each new
  answer (`AtomicFiles`). Answers from Google, a pack house number, Nominatim, and a pack
  estimate chosen over Nominatim's answer are kept. A failure, and a street-only or estimated
  pack answer used for want of Nominatim, are not, so the next look online asks again. A kept
  answer comes back as a pin at the pressed point, its `addressAt` checked against that point.
  "Clear history", "Clear map cache" and Android's Clear cache empty it.
- The packs (`OfflineAddressStore.reverseHit`): the nearest mapped house within `REV_ADDR_M`
  (60 m), else an estimated number between two mapped houses (below), else the nearest street
  centerline point within `REV_STREET_M` (150 m), from the store's own index and every
  installed pack, with the city, state and ZIP filled in (`completeAddress`). It reads a box
  `HouseNumberEstimate.REACH_M` (250 m) each way. It is a house-number answer when the row has
  a number and a street. The pin: `id` `pin:<lat>,<lng>`, the name the street line, the address
  the whole line, and `addressAt` the house's own point under the same 5 to 150 m rule.
  `reverseGeocode`, which fills a business's missing address, keeps its 0.0016° box and never
  estimates.
- The estimate (`HouseNumberEstimate`, rows within `REACH_M`): each street name is its own
  group, so houses around a corner are never mixed. A line is fitted through the street's
  centerline points, with its houses too when the points span under `LINE_SPAN_M` (60 m). The
  point and each house with a plain number ("1451", "1451A") are placed along it and to one
  side. A side whose houses, two or more, are at least `PARITY_SHARE` (80%) odd or even keeps
  that parity; a side with at most one house takes the other parity of the far side. The
  neighbors are the nearest houses before and after the point along the street, of the point's
  side and parity when that side has both, else of either side. They are blended by distance
  along the street and rounded to the nearest whole number of the side's parity strictly
  between theirs. Among streets with an estimate, the one nearest the point wins.
- No estimate when the street has under two centerline points in reach or bends more than
  `STRAIGHT_M` (25 m) off the line; the point is over `OFF_STREET_M` (50 m) from the
  centerline, or another street passes nearer; a neighbor is missing; the neighbors are over
  `MAX_GAP_M` (300 m, as `INTERP_MAX_GAP_M`) apart; another street meets the line between them
  (a point within `CROSS_NEAR_M`, 20 m, of it, or two points under `CHORD_M`, 250 m, apart on
  either side of it), since numbers jump or restart at a corner; the numbers turn back past a
  neighbor (the next house of its parity on the same block); or no number is left between
  them.
- An estimate's name is the plain number and street ("1459 W Covell Blvd"), as Google's card
  writes an estimated number. No word marks it: the text is saved, shared and geocoded again,
  and is never translated. It sets no `addressAt`, since no house stands at that point.

### 3.2 Search response

Results are at `root[64][i]`, and each entry's place node is `[1]`. The keys are
`Calibration.DEFAULT_PATHS`; a bundle's `paths` overrides them one at a time.

| Key | Path | Field |
| --- | --- | --- |
| `results` | `root[64]` | result list |
| `echo` | `root[0][0]` | the query as Google read it; differs from the typed one when Google corrected it (`SearchResult.corrected`) |
| `single` | `root[0][1][0][14]` | the one place node of a focused or geocoded reply |
| `atThisPlace` | `root[0][1][0][14][68]` | businesses at a searched address, node at `[i][0]` |
| `similar` | `root[2][11][0]` | "People also search for": `[featureId, name, [[_,_,lat,lng], ..., rating@6]]` |
| `alsoSearched` | `root[0][1][0][14][99][0][0][1]` | related places under a focused result, entries `[_, placeNode]` |
| `name` | `[1][11]` | |
| `address` | `[1][39]` | fallback: `addressComponents` `[1][2]` joined |
| `rating`, `reviewCount` | `[1][4][7]`, `[1][4][8]` | |
| `lat`, `lng` | `[1][9][2]`, `[1][9][3]` | |
| `category` | `[1][13][0]` | |
| `website` | `[1][7][0]` | |
| `phone` | `[1][178][0][0]` | |
| `priceText` | `[1][4][2]` | a range such as "$10-20"; `SearchParser.priceLevelOf` derives the 1 to 4 level |
| `fuelPrice` | `[1][88][0]` | "$5.34/Regular" on US stations; on UK ones a label ("Diesel fuel") the digit gate rejects, and 5.8 fills the price. Kept only when `placeType` is `TYPE_GAS_STATION`, or with no type when it has a currency sign (`fuelPriceOf`): a vacation rental has "Sleeps 6" there |
| `placeType` | `[1][88][1]` | `SearchResult.TYPE_<KIND>`, language-independent; null when the block is empty |
| `countryCode` | `[1][88][2][1]` | two letters ("GB", "FR") |
| `actionLabel`, `actionUrl` | `[1][75][0][0][5][0]`, `[1][75][0][0][5][1][2][0]` | the Book, Reserve or Order link |
| `featureId` | `[1][10]` | `0xHIGH:0xLOW` |
| `placeId` | `[1][78]` | |
| `photos` | `[1][72][0]` | FIFE URL at `[i][6][0]`, resized with `=w500-h350`. Landmark extras at `[1][204][0][i][1][2][0][0]` (compiled) |
| `featuredReview` | `[1][142][1][0][1][0][0]` | |
| `about` | `[1][100][1]` | title `[s][1]`, items `[s][2][j][1]`. The wheelchair filter reads attribute id `has_wheelchair_accessible_entrance` at `[s][2][j][0]` |
| `updates` | `[1][122][1]` | business posts: text `[1][0][0][0]`, posted epoch `[2][0]`, link `[4][1]`, link label `[4][2]`, photo `[5][0][0]` |
| `editorialSummary` | `[1][32][1][1]` | |
| `ownerDescription` | `[1][154][0][0]` | |
| `statusRich`, `openStatus` | `[1][203][1][4][0]`, `[1][203][1][8][0]` | status text |
| `status118` | `[1][118][0][3][1][4][0]` | the first department's status text |
| `hours203`, `hours118` | `[1][203][0]`, `[1][118][0][3][0]` | weekly hours (3.3) |
| `departments` | `[1][118]` | per entry: name `[0]`, hours `[3][0]`, status `[3][1][4][0]` |
| `closedFlag` | `[1][23]` | 1 = permanently closed |
| `editMenu` | `[1][96][5]` | "Suggest an edit" entries, kind at `[6]`; kind 3 ("Reopen this place") on a closed place. A place's own reply only, not a list |
| `popularTimes` | `[1][84]` | `[0]` holds 7 days, each `[dow, [[hour, percent, ...], ...]]` |
| none | regex over the entry | Street View thumbnail pano id and yaw (`SearchParser.svThumb`) |

Shape rules:

- A specific or far address answers with no `[64]` list, only the `single` node, which has the
  same schema. `singleResultEntry`, `atThisPlaceEntries` and `findResultsArray` validate
  through `paths.name`, so recalibrating `name` reaches them.
- `similar` and `alsoSearched` exist only on a focused reply (empty `[64]`).
- A list reply carries no popular times. The details request (3.7) returns them.
  `PopularTimesParser` takes rating, count, hours, address and the other backfill fields only
  from the entry whose feature id matches, and `mergeDetails` fills blank fields only.
- The status text is `statusRich`, else `status118`, else `openStatus`, and the hours come from
  the same block. `[203]` is the main entity's schedule and `[118]` a department's. Mixing them
  reports a department's closing time against the store's hours.
- Open or closed is parsed from the status text by `SearchParser.parseOpenNow(status, lang)`,
  a prefix match against per-language word tables (replaceable through `statusClosedWords` and
  `statusOpenWords`). Closed words are tested first, because several languages' opening phrases
  start like their open words. The integers beside the text (`statusCodeRich`,
  `statusCodeSimple`) are style markers and are not read: reading them colors closed places
  green.
- A temporary closure usually sends no status text and no hours. `SearchParser.hasReopenAction`
  reads it from `editMenu`: open places carried kinds 1 and 2, a closed one 3 in place of 1
  (San Francisco and Davis listings). The status words ("Temporarily closed" and its
  translations) still count. `closedFlag` wins: a permanently closed place also carries kind 3.
  `PlaceDetails` carries the closure and the category, so a place opened from a map label, whose
  first reply is a summary without them, gets both through `mergeDetails`. A closed place's sheet
  says so in red and not "Hours not listed".

#### Other locations of a business

A business name focuses one branch. Entries of `alsoSearched` whose normalized name contains
the normalized query (3 or more characters) and that sit more than 30 m from the focused place
join the results (`SearchParser.otherBranches`). They carry no address and the list is partial.
`MapDataSource.searchBranches` fetches the rest. None of this runs when the focused place is an
area or a street address (`Place.isAreaOrAddress`: no category, or "Postal code", and no rating),
which has no branches: Google's site shows "paris" as the city alone, and the "near me" request
had listed bakeries named for it. That answer also skips the nearby page (5.6) and carries no
`SearchResult.focus`, so it is shown alone.

1. One page-one request for `<query> near me` over a 30 km window (`BRANCH_SPAN_M`). Google
   answers with a list of branches with full cards. The list is capped and its contents change
   with the window, so the window is centered on the focused place when that place is inside the
   searched window: within half the search span of the user (`rankFrom`, else the view's
   center), and never less than half of `BRANCH_SPAN_M`. A focus farther out is a branch Google
   picked outside the area searched, and the window is centered on the user or the view instead
   (`SearchParser.branchCenter`). Without this, the whole list moves to the far branch's city.
2. The plain query again when the first reply had no `[99]` block
   (`SearchResult.strippedFocus`, a new session's first seconds).
3. Rows that pass `SearchParser.isBranch` (the name contains the query, the query contains the
   name, or it is the focus's own name) are merged by `mergeBranches`: the same name within
   50 m is one row, and the copy with an address is kept.
4. The merged rows are ordered from the user, or the view's center without a fix
   (`SearchParser.rankNearest`): 120 m distance buckets, more reviews first within a bucket,
   then exact distance, the same order a results page gets. A focus far away stays in the list,
   after the near branches. That holds for a chain with a branch near the user: a row of the
   focus's exact name, more than 50 m from it and within the search's reach of the user
   (`SearchParser.hasBranchNear`, `searchReach`, at least 15 km). Otherwise the focus is the place
   that was typed and leads (`focusFirst`), as on Google's site: "neptune oyster" from Atlanta is
   the Boston restaurant first, before any local place whose name holds the words, and "golden gate
   bridge" is the bridge, though Google lists a second entry of that name beside it.
5. Up to 3 rows (`BRANCH_FILL_MAX`) still without an address, nearest first, are looked up by
   name at their own point (`searchOnce`, nearest within 60 m).

This runs with the search when Settings > Search "Find other locations automatically" is on
(`OtherLocationsAuto`, pref `other_locations_auto`, default on, mirrored into
`core/data/OtherLocations.auto`). It costs 1 to 5 Google requests per focused name search. Off,
the reply returns `SearchResult.focus`, the list ends in a "Show other locations" row
(`MapUiState.resultsBranches`), and the tap calls `searchBranches` and frames every branch
(`resultsBranchesLoaded` lifts the hold-view rule).

### 3.3 Hours node

Each entry of `[1][203][0]` is `[name, dow (1 = Mon .. 7 = Sun), [Y,M,D], ranges, flag, flag,
special?]`. The list is the next seven days by date, so holiday hours are already in it.
`ranges` is `[[text, [[openH],[closeH]]], ...]`, with several entries on a split-shift day, and
`special[1]` is a holiday label. `readHours` joins the ranges and appends the label,
collapsing a label that repeats itself across a separator to one;
`OpeningHours` strips the label before it parses the times. Google's live status string stays
primary, because only it reflects an owner's one-off closure.

### 3.4 Directions response

The keys are `Calibration.DEFAULT_DIRECTIONS_PATHS`; a bundle's `directionsPaths` overrides
them one at a time.

| Key | Path | Field |
| --- | --- | --- |
| `routes` | `root[0][1]` | one node per route |
| `geometries` | `root[0][7][i]` | index-aligned with the routes: `[0]` latitude deltas, `[1]` longitude deltas, E7, first element absolute |
| `summary` | `route[0]` | |
| `distance` | `summary[2][0]` | meters |
| `typical` | `summary[3][0]` | seconds without traffic |
| `traffic` | `summary[10][0][0]` | seconds in traffic, per route; absent without live traffic |
| `typicalLow`, `typicalHigh` | `summary[10][4][0]`, `summary[10][4][1]` | the typical spread, seconds |
| `start`, `end` | `summary[7][3][2]`, `summary[7][3][3]` | `[_, _, lat, lng]` |
| `summaryText` | `summary[1]` | |
| `spans` | `route[3][5][0]` | `[level, startMeters, lengthMeters]`, congested stretches only |
| `advisories` | `summary[9]` | the route's notes, each `[1, text, ..., [_, _, _, _, [[iconUrl, ...], ...]]]`; null with none. A note whose icon is `.../directions/advisory/svg/toll2.svg` ("This route has tolls.") sets `Route.tolls` `MAY_HAVE_TOLLS` (`DirectionsParser.tolled`, read by the icon so any language works). The live health probe's `directions-tolls` asks a Wilmington, DE to Baltimore trip and fails when no route carries it |

Steps are `<step maneuver='..' meters='..'>` markup strings under the route node. The
turn side and severity are in the child `<turn side='..' type='..'>`; `type='KEEP'` is a keep.
An exit's markup often has no `<turn>` ("Take exit 4A to merge onto I-5 N"): it takes the side
of the ramp icon beside its step (`dir-tt-ramp-left`/`-right`, as `exitSigns` reads it), and with
none it is a merge. A leading "Use the ... lanes to" clause becomes `Maneuver.laneHint`. Only some steps carry markup, so the list is
short, it has no arrival, and its step meters do not add up to the line.

Each markup string sits at `[1]` of a step array whose `[7][2]` is the step's own point (the
arrays `exitSigns` reads, below). `placeAtPoints` puts each step at its point on the line, in
order: the pass of the line nearest the point from the step before it on, where a pass farther on
must be nearer by 2 cm per meter to win (`STEP_POINT_ANCHOR`). It adds a start at the line's first
point and an arrival at its last, and each step's distance is the line from it to the next. A step
with no point, or one more than `STEP_POINT_OFF_M` (60 m) from the line, goes by its share of the
step meters, kept between its placed neighbors. Placed by their share of the meters, a freeway
exit is said a kilometer before its gore, and the list's last real step, often a turn far from
the end, is pinned to the destination and never said where it is. With switch `googleStepPoints`
off, or no step with a point, `placeManeuvers` puts each maneuver at the fraction given by the
summed distance of the steps before it over the sum of all step distances, and pins the last one
to the route end.

Request side: the mode is `!1e{MODE}` (0 drive, 1 bicycle, 2 walk, 3 transit). Avoid options
apply to driving and sit in the `!6m` feature block: inside its `!2m` submessage `!1b1` avoids
highways and `!2b1` avoids tolls, and `!7b1` avoids ferries as a direct child of the outer
block. `DirectionsPb.withAvoid` places them by pattern and fixes the `m` group counts, so a
recalibrated template still works. A stop is one more `!1m4!3m2!3d<lat>!4d<lng>!6e2` group
before the destination's (`withWaypoints`).

A destination that is a Google place is asked for the way Google's web client asks:
`!1m6!1s<text>!2s<feature id>!3m2!3d<lat>!4d<lng>!6e0` in place of the destination's bare-point
group (`DirectionsPb.withPlace`, calibration `directionsPlaceGroup`), with `!` and `*` in the
text escaped as `*21` and `*2A`. The text is the place's name and address. Google's route then
ends at the place's own entrance point instead of the road nearest the pin. On twelve Davis and
Sacramento stores the end moved by 0 to 123 m. `MapViewModel.route`, and the car's route
preview for a search or nearby result (`RoutePreviewCarScreen`), record the place by its point
(`DestinationPlaces.rememberPlace`, 16 kept, a point within 2 m is the same), so a reroute or a
recheck to that point asks for the place too. A car destination from the saved places, the
recents or a navigation intent carries no feature id and is asked for as a point. An open-router snap through Google's course (the via-snap,
the stops snap and `nameRoute`) ends where Google's line ends, not at the pin, when that end is
within `DestinationPlaces.END_MAX_M` (400 m) of it (`DestinationPlaces.routeEnd`).
`VelaDirections` logs how far Google's line and each returned route end from the pin.

Not reachable without a key or a login. Each was probed and settled:

- A per-departure or time-of-day ETA curve. The response has none, and injected time fields are
  ignored or rejected. The typical spread stands in.
- The `listentitiesreviews` RPC. It answers 404. Its template stays in calibration
  (`reviewsEndpoint`, `reviewsPb`) and nothing sends it.
- Review "helpful" counts, which are zero for logged-out sessions.
- EV charger detail beyond the type marker, the recently-opened badge, and live incidents
  (Google serves binary vector tiles; Waze's feed is reCAPTCHA-gated).
- A full session's review feed from a native request (3.7).

### 3.5 Shared-list import

A `maps.app.goo.gl` link fetched logged out redirects to
`/maps/@/data=!4m3!11m2!2s<listId>!3e3`. `ShortLinks.listId` reads the id off that target
(or off the older `/maps/placelists/list/<id>` page), and `GoogleMapsDataSource.importList`
builds the getlist request from it: `pb=!1m4!1s<id>!2e1!3m1!1e1!2e2!3e2!4i<LIST_PAGE_SIZE>!28e2!16b1`,
with no token from the page; the endpoint answers from the id alone (971 of 971 at 5000,
2026-10-12). The share page carries only the id. A link's page is read only when its form
carries no id: an older page embeds the request as a link with a session token and the page's
own count (`!4i500`), lifted by regex, its `&amp;` unescaped and its count raised to
`LIST_PAGE_SIZE` (5000, issue #755). The reply rides
the large-reply client. The view model hands `importList` the resolved target, not the short
link. Response after the guard
(`EntityListParser`): `root[0][4]` title, `[5]` description, `[3][0]` author, `[8]` items.
Each item: `[2]` display name, `[3]` the owner's note, `[1][4]` address, `[1][5][2..3]`
coordinates, `[1][6]` feature id as a pair of decimal signed int64, whose two's-complement hex,
zero-padded to 16 digits, is the `0x..:0x..` form.

### 3.6 Browser identity

Two user agents, never mixed:

- Requests to Google send `calibration.current().userAgent` with Chrome's header set, built by
  `BrowserHeaders.browserHeaders` (a navigation) or `browserXhrHeaders` (a data call).
  `VelaConfig.USER_AGENT`, `SEC_CH_UA` and `CHROME_FULL_VERSION` are only the compiled
  fallbacks.
- Community services (FOSSGIS OSRM and Valhalla, Nominatim, Photon, Overpass, Transitous) and
  the calibration fetch send `VelaConfig.VELA_UA`, the contactable identifier their usage
  policies ask for.

#### Headers

| Request | `Accept` | `Sec-Fetch-Dest`, `-Mode`, `-Site` | `Referer` | `Downlink`, `RTT` |
| --- | --- | --- | --- | --- |
| Session warm-up | `BrowserHeaders.ACCEPT_DOCUMENT` | `document`, `navigate`, `none` | none | no |
| Data call | `*/*` | `empty`, `cors`, `same-origin` | `https://www.google.com/maps/` | yes |
| Image (`GoogleTransport.imageHeaders`, Street View tiles) | image types | `image`, `no-cors`, `cross-site` | `https://www.google.com/` | no |

All three also send `User-Agent`, `Accept-Language`, `Sec-CH-UA`, `Sec-CH-UA-Mobile: ?0` and
`Sec-CH-UA-Platform: "Windows"`.

- The UA is a desktop Windows Chrome string. Mobile web Maps serves different markup and
  endpoints and deep-links to `intent://`, so a mobile UA means recalibrating every parser.
  It tracks Chrome's current stable on Windows, never the next major
  (`scripts/check-chrome-ua.py` compares it with chromiumdash `fetch_releases`, channel Stable,
  platform Windows).
- `secChUa` is derived from the UA's major by `BrowserHeaders.secChUaFor`, Chromium's rule from
  `user_agent_utils.cc`: the GREASE brand's two characters, its version and the brand order are
  picked by the major modulo the table sizes. `CalibrationStore.parseBundle` uses a pushed
  `secChUa` only when the UA names no Chrome major. Older builds read the pushed value, so the
  bundle carries the derived string too. `BrowserHeadersTest` pins the rule against real Chrome
  120, 124 and 130 headers, and the compiled pair against the rule.
- `BrowserHeaders.sanitize` trims `userAgent`, `secChUa`, `chromeFullVersion` and `rpcContext`
  on parse and rejects a blank value, one over 400 characters, or any character outside 0x20 to
  0x7E. A rejected value falls back to the compiled default; a rejected `rpcContext` sends no
  header. OkHttp throws on a control character at request build, inside a `runCatching`, so one
  stray newline in a bundle would otherwise stop every request with no log.
- `Accept-Language` is `BrowserHeaders.acceptLanguage`, which the app sets from
  `LocaleList.getDefault()` (the list the WebViews read) through `acceptLanguageFor`: each tag,
  then its bare language unless the next tag shares it, q from 0.9 down by 0.1.
- `Downlink` and `RTT` go on data calls only. google.com asks for them in the document's
  `Accept-CH`, so a real session sends them after the document. Over Cronet the values come
  from its network-quality estimator, scaled by a per-host noise factor of 0.9 to 1.1 and
  rounded as Chrome rounds them (`rttHint`: 50 ms steps, capped at 3000; `downlinkHint`: 50
  kbps steps printed in Mbps, capped at 10). Until the estimator has a value, and on OkHttp,
  they are `10` and `50`.
- Data calls send the three low-entropy hints only. Chrome ignores a subresource's `Accept-CH`
  for the high-entropy set.
- Neither client sends `X-Client-Data` or the four `x-browser-*` headers that Chrome adds on
  Google requests. A shared fake `X-Client-Data` would be identical on every install, and
  `x-browser-validation` is a hash that needs Chrome's own key.

#### Transport

`GoogleTransport.hook` on the shared OkHttp client hands every request to a Google host
(`GoogleUsage.isGoogle`: google.com, googleapis.com, gstatic.com, googleusercontent.com,
ggpht.com) to `app/net/CronetTransport`, Chromium's network stack (dial `useCronet`, default
on). Everything else stays on OkHttp. So does a Google request when Cronet is off, cannot be
built, or throws before answering.

OkHttp's handshake identifies OkHttp whatever the user agent says. Measured 2026-09-23 on
tls.peet.ws (JA4, then the HTTP/2 fingerprint):

```
Chromium 152 desktop, Android WebView 153
  t13d1516h2_8daaf6152771_806a8c22fdea   1:65536;2:0;4:6291456;6:262144|15663105|0|m,a,s,p
OkHttp (no GREASE, ECH or ALPS)
  t13d1513h2_8daaf6152771_eca864cca44a   4:16777216|16711681|0|m,p,a,s
```

- `CronetHolder` builds one `ExperimentalCronetEngine` on first use: HTTP/2, QUIC, Brotli, the
  network-quality estimator, a 64 MB disk cache in `cacheDir/cronet`. A navigation goes at
  `REQUEST_PRIORITY_HIGHEST` (`Priority: u=0, i`). The OkHttp call timeout still bounds the
  wait. A client with no call timeout (`callTimeout(0)`) is bounded at 30 s there, so a Google
  reply that needs longer is asked through a client with a set deadline
  (`GoogleMapsDataSource.largeReplyHttp`).
- The library is Chromium's own prebuilt Release build for the Chrome for Android stable
  version pinned in `gradle.properties` `vela.cronetVersion`. `cronet-build.yml` moves the pin
  on canary to the newest build that has been Android stable for 7 days (section 15, Other
  workflows), so the pin runs a week or more behind Android stable and can be a major behind or
  ahead of the claimed UA. `scripts/check-chrome-ua.py` fails while the pin's major is more than
  one behind the claimed major (`CRONET_LAG`); a pin ahead passes. Maven's `cronet-embedded`
  stopped at 143.
- `scripts/build-cronet-aar.sh` packs the jars, the four ABIs' libraries, Chromium's ProGuard
  rules and its LICENSE from `storage.googleapis.com/chromium-cronet/android/<v>/Release/cronet/`
  into `app/libs/cronet-<v>.aar` (gitignored). `cronet-build.yml` publishes the newest Android
  stable build daily to the `cronet-runtime` release; CI fetches the pinned one from there, else
  packs it. The jars are
  Java 25 class files, which AGP 9.4's R8 reads and AGP 8.10's does not. Protobuf is shaded
  inside them (`org.chromium.net.internal`), so it does not clash with OsmAnd's. A platform class
  newer than compileSdk that Cronet only touches on devices that have it gets a `-dontwarn` in the
  packed rules and in `app/proguard-rules.pro` (from 159,
  `android.net.http.FinishedRequestTimings`); without one R8 stops the release build.
- A build made without the per-chip split (`-PabiSplits`, a local build) carries Cronet for
  arm64-v8a and armeabi-v7a only. On x86 and x86_64 the engine fails to load once and Google
  requests stay on OkHttp. Release builds are split, and every APK, the all-in-one included,
  carries Cronet for its chips.
- Cronet advertises `gzip, deflate, br` and strips `zstd` from a caller's `Accept-Encoding`, so
  `zstd` is not sent.
- Coil loads images through the shared client with `GoogleTransport.imageHeaders` in front, so
  photos carry the browser headers and ride Cronet.
- Redirects are followed, and the reply's `request` is the last hop's, as OkHttp reports it, so
  `GoogleRefusal` (4.1) sees a reply that landed on the sorry page or the consent wall.

#### WebViews

- Every WebView (the six hidden pages and the all-reviews page) calls
  `app/web/WebViewIdentity.apply`. It sets the calibrated `userAgent` and, through
  androidx.webkit where the feature exists, user-agent metadata built from `secChUa`: the
  brands, mobile false, platform Windows 15.0.0, x86, 64-bit, form factor Desktop, and the full
  version from `BrowserHeaders.fullVersionFor` (`Calibration.chromeFullVersion` when it is a
  build of the UA's major, else `<major>.0.0.0`; the GREASE brand keeps `<n>.0.0.0`). Without
  the metadata a WebView with an overridden UA still sends `"Android WebView"`, `?1` and
  `"Android"` hints. It also turns off file access, content access and geolocation. A `VelaWeb`
  `identity:` log line records the WebView package and which switches took.
- A WebView adds `X-Requested-With: <package name>` to every request it sends itself, and no
  app setting removes it: Chromium abandoned the header's removal, and the androidx allow-list
  API is disabled on Google's WebView and unsupported on Vanadium. `loadUrl(url, headers)`
  could replace it on the document request only.
- `app/web/WebProxy` removes the header by sending the page's requests over Cronet. Dial
  `webProxy`: compiled default off, on for every install through `calibration.json`
  `tuning.webProxy` = 1.
  - GETs are intercepted in `shouldInterceptRequest` and streamed (`WebStreamProxy`) with the
    WebView's own cookies (`WebViewCookieJar`), so the page keeps its session.
  - POSTs: a document-start script (`WebProxy.SHIM`, dial `webProxyPosts`, default 1) wraps
    XHR, fetch and sendBeacon on google.com, tags the URL with a one-time id and hands the body
    over a JS interface. Text goes as is; a Blob, ArrayBuffer, typed array or `Request` goes as
    base64 (`putB64`). The interface name and the tag parameter are random per process.
  - CORS preflights to a Google host go out over Cronet too. A 204 is answered to the page as
    200, because an intercepted 204 loses its CORS headers.
  - A body the shim cannot read (FormData) leaves from the WebView with the header and is
    logged `untagged POST body:`. Other `VelaWebProxy` lines: `carries:`, `answers locally:`,
    `passes through:`.
  - Any proxy failure returns null and the WebView loads the request itself.
  - Cost on a Pixel 9 place tap: about 0.2 s on the review page's load (2.15 s against 1.92 s).
- Ad, analytics and logging requests (`play.google.com/log`, `gen_204`, `log204`,
  `csi.gstatic.com`, the ad hosts) are always answered with an empty body on the hidden pages
  and All reviews (`BlockedHosts`, below). Settings > Privacy "Block Google's page telemetry"
  (`web/GoogleTelemetry`, pref `block_google_telemetry`, default off) adds the account bar's
  `ogads-pa.*` calls, answered locally with an empty 200. It works with the proxy on or off,
  and the dial `webProxyBlockLogs` overrides it when set.
- A bridge object is visible to the page's scripts, so bridge names are random per process.
  Scripts are written with `VelaBridge` and `VelaPanel` and pass through `JsNames.of`.

#### Values that differ per install or per request

A value every install sends identically would pick out Vela and nothing else. `RequestShape`
and `BrowserViewport` produce these:

| Value | Rule |
| --- | --- |
| batchexecute `_reqid` | random start per process, plus 100000 per call (`nextReqId`) |
| batchexecute URL and body | localized, a `gl` added, `source-path` encoded as `%2Fmaps`, body ending in `&` (`batchUrl`) |
| autocomplete `ech` | counts up per request (`nextEch`) |
| map span `!1d` | a long decimal within 0.2% of the asked value (`span`) |
| directions viewport | centered on the trip, spanning it at 1.35x, at least 1.5 km (`fitDirections`) |
| window size | one of `BrowserViewport.CHOICES` (maximized desktop Chrome sizes, weighted toward 1920x945), picked once per install (pref `browser_viewport`) |

`SearchPb.build`, `DirectionsPb.build`, `suggest`, `RevealPb.build` and the photo request write
the window size.
In search and directions that is `!3m2!1i<w>!2i<h>` and the four page-chrome rectangles
(`!30m28` in search, `!20m28` in directions). A recalibrated template without the captured
1024x768 shapes is left untouched. The health probe runs at 1920x945.

Every fixed wait before a Google request is drawn through `core/util/Jitter`: plus or minus 25%
by default (`DEFAULT_SPREAD`), 50% on retry backoffs. That covers the nav recheck, directions
retries, the slim-pool heal, neighbor prefetch gaps, the photo-load stagger, place retries and
the review retry. OSRM's retry backoff uses it too.

#### Sessions

- There are two cookie jars: the app's in-memory jar, new at every launch, and the WebView's,
  kept on disk. One phone is two sessions from one IP.
- The app's jar (`InMemoryCookieJar` in `CoreModule`) keeps one cookie per name and host. A
  cookie past its expiry is not sent, and a `Set-Cookie` that has already expired removes the
  cookie of that name. `GoogleSession.ensure` opens the start page (`sessionWarmUrl`) once per
  session: before the first Google request after launch, and again after a new session starts
  (`SessionHeal.epoch`). Only the start page sets the app session's cookies: `SEARCH_SAMESITE` and
  `__Secure-ENID`, 4 cookies and 417 bytes with the consent pair, the same after searches, place
  taps and directions (dev build on an emulator over Davis, 2026-12-09). Data calls set none.
- Per-place requests (details, photo pages, the review feed) carry the `AgedSession` tag, and
  `CronetTransport` sends them with the WebView's cookies (`WebViewCookieJar`; dial
  `agedSession`, default 1). Google gives a new session a limited view: five reviews, and
  popular times missing on busy places. Without Cronet the request keeps the app's session.
- `web/SessionRotation` (Settings > Privacy, pref `google_session_rotate`) discards the saved
  session every week (default), every day, or at every process start, and on "Start a new
  session now". A rotation clears the WebView's cookies and site storage, Cronet's disk cache
  when the engine has not opened it yet, and the WebView HTTP cache when the next Google
  WebView is built (`consumeCacheClear`). The button also empties the app's jar
  (`ResettableCookieJar`) and starts a new `SessionHeal.epoch`. Log tag `VelaSession`.
- Google answers a data call whose `__Secure-ENID` it cannot read with HTTP 400, while the start
  page with the same cookie answers 200 and sets a new one, so a browser heals at its next page
  load. The app's jar takes cookies from the start page alone, so without `SessionHeal` such a
  session fails every search and directions request for the life of the process. Measured
  2026-12-09 with the value reversed, over Cronet and from curl: `/search` 400, the start page 200
  with a new `__Secure-ENID`. The value cut in half, an empty `SEARCH_SAMESITE`, every cookie sent
  twice and a 20 KB Cookie header were each answered 200.
- `SessionHeal`: a search results page (other branches included), a suggestion request, a
  nearby-places search, place details, the dropped-pin lookup or directions that gets HTTP 400
  starts a new session the way "Start a new session now" does (`SessionRotation.startNewNow`,
  through `SessionHeal.startNew`; the WebView's cookies are removed before the request is asked
  again), opens the start page, and asks once more. Switch `sessionHeal400` (on); at most one new
  session per `sessionHealGapMin` (10 minutes, 1 to 1440). A 400 on the second ask, or within the
  gap, is drift as before. A request that got its 400 on the old session after another one started
  the new session asks once more without starting another. The batchexecute posts (photos, the
  review feed) never start one: their 400 is more often a changed request shape, and a WebView
  session Google stops answering gets its 400 on the same tap's place details. Each new session
  is a `session` diagnostics event naming the request's kind, the count this run and the old
  session's cookies by count and bytes, and a trip `K` note
  `google: new session after HTTP 400 (<kind>)`. Neither carries a URL, a query or a cookie value.
- `session400Sim` (adb only) answers the next 1 to 5 searches typed after it is set with HTTP 400
  on the phone and sends nothing: 1 is a session a new one heals, 2 one that stays drift. Set it to
  0, then the count again, to arm it again. `cookieLog` (adb only) logs each Google request's
  Cookie header by count and bytes, each cookie's name and value length, the reply's status, and
  the cookies the reply set (`VelaCookies`), never a value.
- `web/GoogleStanding` marks the session limited when the first `hspqX` page returns at most 20
  photos (`LIMITED_PHOTO_PAGE_MAX`) with a next page waiting, or when "More reviews" on the
  all-reviews page loads nothing. A first page of 40 or more (`FULL_PHOTO_PAGE_MIN`) clears it.
  50 are asked for; a full session answers 50 and a limited one 10. The mark is stored against
  the session's start stamp and reset by a rotation. A missing popular-times chart is not
  evidence. While marked, a Google place without a chart shows `place_limited_view` where the
  chart would be, and Settings > Privacy shows `settings_google_session_limited`.

#### Request counter

`core/net/GoogleUsage` counts every request to a Google host by purpose, on the phone only.
`GoogleTransport.hook` records each one from the caller's `GoogleUsage.Kind` tag or
`kindOf(url)`. A hidden page load counts at `HiddenWebView.request` or `ReviewsPanel`, and each
request a Google page makes afterward at `WebProxy.intercept`, with the proxy on or off.
`app/diag/GoogleUsageStore` keeps 14 days (`KEEP_DAYS`), Settings > Privacy shows today and the
week, and the diagnostics export carries `googleRequests`. MapLibre's own tile fetches (traffic
raster, the satellite fallback) are not counted. The hidden reviews page costs about 137
requests per load, measured on a Pixel 9.

#### Dials

- Any `tuning` dial can be overridden on one device with
  `adb shell setprop debug.vela.tune.<key> <n>`. 11.5 lists every dial and how it is read.
- `netLog` (Cronet's network log for 90 s and the WebView remote inspector) and `feedDump` (raw
  review-feed replies saved to the app's files) read the property alone (`AppTune.localOn`). A
  bundle cannot turn them on. Nor can it turn on `carReadiness`, the switch for the Android Auto
  readiness check that is built and not shipped (10.6).
- `demoClock <minutes since midnight>` is the screenshot clock (`ui/DemoClock`), property only.
  It pins "now" to that time's next occurrence: status lines are recomputed from the place's
  hours, the arrival clock counts from it, and transit boards and itineraries are fetched for
  it.

### 3.7 Hidden WebView scrapes

#### What a place tap loads

| Part | First source | Then |
| --- | --- | --- |
| Photos | one `hspqX` request for 50 (`MapDataSource.placePhotoPage`, `PHOTO_COUNT`), each photo dated | retried while empty. After the last empty answer the sheet keeps the search's hero photo and "More photos" walks the page |
| More photos | the next `hspqX` page, one request each | one retry, then the full page walk, which also brings the photo categories |
| Reviews | the page scrape, capped at `FIRST_REVIEWS` (10). `requestReviews` arms it and `ensureReviews` starts it when the Reviews tab's area is on screen, never during a drive | up to 2 more scrapes when fewer than min(4, review count) came back |
| Details | nothing when the search reply has popular times, a review count, an address and weekly hours. Else one plain request of the details search (`MapDataSource.placeDetails`, parsed by `PopularTimesParser`) | retried while popular times are missing. The details page only when no try returned popular times or a count, and not during a drive or with the route chooser up |

- A one-request load gets `placeTries()` tries (dial `placeTries`, default 3, range 1 to 5).
  The wait before retry n is `placeRetryMs` (2500) plus `placeRetryStepMs` (1000) per later
  try, jittered. A new Google session answers its first seconds stripped and the repeat in
  full.
- Each details reply is merged as it lands (`mergeDetails`). Only popular times wait on the
  retries.
- Photos and details start a jittered 700 ms after the tap resolves.
- Per-place cache, process lifetime, 80 places each: photos and the feed 6 hours
  (`PHOTOS_CACHE_MS`, `REVIEWS_CACHE_MS`), details 15 minutes (`DETAILS_CACHE_MS`). Dials
  `photosCacheSec`, `reviewsCacheSec` and `detailsCacheSec` (`PlaceCacheDials`), each 60 to
  86,400 s.
- Kill switches in `tuning` (1 = the one-request path, 0 = the page path): `nativePlacePhotos`
  (default 1), `nativeDetails` (default 1), `nativeReviewFeed` (default 0).
- With `nativePlacePhotos` 0 the first batch is a page walk stopped at `FIRST_PHOTOS` (6).
- The full walk also sends one `hspqX` request (`placePhotos`) and joins its dates by image id.
  `photoDatesRpc` 0 stops that request.
- No Google page is warmed. `warmWebViewsWhenQuiet` boots the WebView engine alone, with a
  throwaway view, at a quiet moment after the map settles, so Chromium's start does not land on
  the first place tap. Creating WebViews ahead of a cold search held results at 13 s against
  4 s.
- The ambient neighbor prefetch runs only when Google is the sole places source, on an
  unmetered network, and with dial `ambientPrefetch` on (the default).
- A place with no category, rating, review count or featured review (`isListing()` false: an
  address or a pin) gets no Reviews tab, no review scrape, no popular-times placeholder and no
  limited-view note.

#### The two RPCs

Both are form-encoded POSTs to
`https://www.google.com/maps/_/MapsWizUi/data/batchexecute?rpcids=<id>&source-path=%2Fmaps&hl=<hl>&gl=<gl>&_reqid=<n>&rt=c`
with body `f.req=[[["<id>","<proto>",null,"generic"]]]&` and the headers `X-Same-Domain: 1`
and `x-maps-diversion-context-bin: CAE=` (`Calibration.rpcContext`). Without the context header
the feed answers empty and the gallery answers zero photos. The reply is `)]}'` plus chunked
rows; the data row is `["wrb.fr","<id>","<payload JSON string>",...]`.

| | `hspqX` (photos) | `qv9Egd` (review feed) |
| --- | --- | --- |
| Template | `photosEndpoint`, `photosProto` | URL compiled, `reviewFeedProto` |
| Request | `{FID}` at `[2][0]`, `{COUNT}` at `[4][2][1]`, cursor at `[4][2][2]`, the window at `[4][1]` | `{FID}`, `{TOKEN}`, 10 per page |
| Payload | `[0]` photos, `[5]` next cursor. `[1]` is not the photo total and is not read | `[1]` next-page token, `[2]` reviews, `[5]` true at the end of the list |
| Entry | URL `[6][0]` (`googleusercontent` only, resized to `=w1024-h768`), date `[21][6][8]` = `[year, month, day, hour]` | under `[i][0]`: author `[1][4][5][0]`, avatar `[1][4][5][1]`, relative time `[1][6]`, stars `[2][0][0]`, text `[2][15][0][0]`, photos `[2][2][k][1][6][0]` |

The photo RPC tags no category, so the Menu tab comes only from the page walk.

The feed stays off. Google limits a new anonymous session to five reviews with no paging. A
full session answers a native request with an empty list and `[6] = [true]`: it requires the
single-use `X-maps-bgkey` BotGuard token that Google's page script mints for each request. The
page scrape on that session sends the token and gets the full list.

#### `HiddenWebView`

Six hidden pages run Google's own pages anonymously, because a rendered page is served data a bare
request is not. Each subclasses `app/web/HiddenWebView` and is its URL, its extractor script
and its parser.

| Fetcher (log tag) | Page | Timeout |
| --- | --- | --- |
| `WebReviewsFetcher` (`reviews`) | `/maps?cid=<cid>&hl=<reviewsHl()>&gl=us`, 1200x1000 CSS px | 45 s |
| `WebPhotoFetcher` (`photos`) | `/maps?hl=en` to warm, then `/maps?cid=<cid>&hl=en&gl=us`, 1200x3200 px | 55 s |
| `WebPopularTimesFetcher` (`popular`) | `google.com/?hl=en&gl=us`, then `sessionWarmUrl`, then a same-origin `fetch` of the details search URL | 22 s |
| `WebDirectionsFetcher` (`directions`) | `/maps/dir/<o>/<d>/data=!4m2!4m1!3e3?hl=<lang>&gl=us` | 20 s |
| `WebStopDeparturesFetcher` (`stops`) | `/maps?cid=<cid>&hl=en&gl=us` | 20 s |
| `WebCidResolver` | a `?cid=` link's page (`cidPageUrl`), read for the place it opens | see `WebCidResolver` |

`cid` is the low half of the feature id as unsigned decimal. The page addresses are calibration
fields (11): `placePageUrl` (`{CID}`, `{HL}`) for the reviews, photos and stops pages and the
reviews panel, `photoWarmUrl`, `homeWarmUrl`, `transitPageUrl` and `cidPageUrl` (`WebCidResolver`).

The base class owns:

- The view: JavaScript, DOM storage, `WebViewIdentity`, the proxy shim and the result bridge.
- A request id per page load, so a late poller can complete only its own request. A request
  that is given up on stops its page.
- `session { }`: fetches are serialized, with `onResume` before and `onPause` after. A loaded
  Google page otherwise keeps its compositor and timers running, measured at about 27% of app
  CPU during a map pan. `pauseTimers()` is process-wide and is not used.
- The reap after 120 s idle (`reapIdleMs`), and at once under severe memory pressure.
- Blocking non-http(s) schemes. A fetcher can refuse hosts through `allowNavigation`; the photo
  walk stays on google.com.
- Console errors logged under `VelaWeb`.

Rules for a fetcher:

- Use the `main` `Handler`, not `View.postDelayed`: a headless WebView never attaches.
- Size the view in CSS pixels times density. A raw 1200 physical pixels is about 450 CSS pixels
  on a 2.75x phone, which gets Google's narrow layout.
- In a Kotlin raw string `${'$'}{x}` emits the literal text and the script dies with a syntax
  error.

#### Reviews scrape

- Cards are `.jJc9Ad` with a unique `data-review-id`. They are accumulated across scroll
  windows and de-duped by id, keeping the longest text seen per id, because a card read on the
  tick its More toggle was clicked is still truncated. The selectors (`card`, `id`,
  `moreToggle`, `author`, `text`, `date`) can be replaced through calibration
  `reviewSelectors`.
- The Reviews tab is found by `[role="tab"]` and clicked until `aria-selected`. A selected tab
  whose list is still loading is never clicked again, because that restarts its render.
- Every text test on a tab or button runs through `STRIP_PLACE_NAME_JS` first. Google puts the
  place name in those labels, and a name can contain a review word in some language.
- The script ticks every 250 ms. It ends at the cap, or when cards are on screen and the list
  is idle: 13 ticks at the bottom and 18 without growth once the full list is open, 9 and 9
  before that. "Cards on screen" is tested per tick and never latched, because the overview's
  preview cards render just before the tab click blanks the panel. It stops at 130 ticks
  regardless.
- The star histogram comes from the same page (`onHistogram`, rows parsed by
  `ReviewWords.HISTOGRAM_ROW`).

#### All-reviews page

`ReviewsPanel` (`GoogleReviewsPanel`, used full screen only) shows Google's own reviews pane in
a visible WebView, carved by injected CSS. It opens from the Reviews tab's button; the inline
list is the scrape above.

- `vh` units are 0 in an embedded WebView, so everything is sized in pixels.
- The ancestor chain must be un-clipped and un-transformed, or nothing paints.
- Google's summary block is hidden with opacity first and collapsed with `display:none` only
  after the feed has shown cards for about 5 s. Removing it from layout while the virtualized
  list mounts unmounts every card.
- The feed watchdog keys on relative-date texts, not class names, because Google serves builds
  with rotated classes.
- A review's media buttons are found by `jsaction*="review.openPhoto"`, never the aria-label,
  which Google sometimes writes as a description.
- The sort menu is clicked by index, because several languages label the button with the
  current choice.
- All navigation is blocked once the page has loaded.
- A downward drag from the top edge is forwarded as raw deltas for pull-to-close. Otherwise the
  WebView scrolls itself.
- Ad, analytics and beacon requests are always answered with an empty body (`BlockedHosts`,
  shared with the hidden pages since issue #751: a tracker blocker on /e/OS counted
  googlesyndication every minute of use, from the pages the scrapes load).

#### Language

Both review paths load the page in the app language (`reviewsHl()`; English when the word
tables lack the language), because the page language decides which reviews Google serves.
Reviews are never translated. Every text test uses the per-language tables in `:core`
`ReviewWords` (keys `review`, `more`, `sort`, `star`, `ago`, `write`, `like`, `share`,
`actions`, `all`, `processed`), replaceable through calibration `reviewWords`. Ratings read the
leading number. The more-reviews button must match a review word and a more word, or a bare
match clicks the review composer.

#### Photo walk

The place page's gallery tabs are visited in turn (Menu, Food and drink, Vibe, By owner), each
tab's photos tagged, then "All" is swept for the rest. Tabs come from `role="tab"` only, because
the overview's Menu action link leads off the site. A photo is any element whose `src`, inline
background or computed background is a `googleusercontent` URL, de-duped by image id. Partial
results stream whenever the set grows. Per-photo dates are read from the page's
`APP_INITIALIZATION_STATE`.

#### Details page

`WebPopularTimesFetcher` needs a specific query, name plus address. A bare-name search returns
a 20-result list without `[84]`; name plus address resolves to one focused result that has it.

#### Transit directions

They go through the page because a keyless transit request is answered with a driving reply.
The payload is the longest `)]}'`-guarded string in `window.APP_INITIALIZATION_STATE`. The
script polls for it (up to 12 times, 600 ms apart, wanting more than 5000 characters) because
the page fills it after load, and a small stub sits beside it.

#### Place sheet

- The header holds the name and the X. Save and Share are pills in the action row with
  Directions, Start and Call, Google's layout (issue #830): Save opens the save menu (the quick
  save, Save to list, the note, the icon, the name, Set as home, Set as work; a drawn shape adds
  edit and delete), Share the share menu (open on the web, open in another app, copy the name
  or the link, send a pin, the coordinates or the address).
- Tabs sit under the action pills and open on Overview (info rows, popular times, a review
  summary card, About, related places). A long press on an info row (the address, the phone
  number, the website, a dropped pin's coordinates, the hours) copies it, with a tick and a
  toast, and OK held on a D-pad does the same (`copyOnLongPress`); a tap still dials, opens or
  expands. The website copies as the full link, the hours as the whole week. Selection is keyed by tab name. A pinned copy of
  the tab row shows once the in-flow row scrolls under the sheet top. Over three tabs the row
  scrolls.
- The tab set is decided from the first reply; a rated or reviewed place gets Photos up front.
  Placeholders hold the chart's and the histogram's height while those load. The popular-times
  placeholder is skipped while `GoogleStanding.limited` is set (that view has no charts) and
  after `PopularTimesHint.MISSES_OFF` (3) details answers in a row came back with no chart; a
  chart turns it back on (`popular_times_misses`, issue #904). This keeps a sheet from holding
  an empty block through a 10 to 20 second fetch that brings no chart.
- Reviews tab: a full-width button to the all-reviews page, then the loaded list, sorted
  (relevance, highest, lowest) and filtered locally.
- Photos tab: a grid filtered by Google's photo categories. With none yet, a food place offers
  a Menu chip (`loadPhotoCategories`, the full walk, once per place).
- Business posts from `paths.updates` land in `Place.updates` with no extra request. Overview
  shows the newest. The Updates tab exists when there are two or more, and then Overview's
  Updates heading ends in "Show all N updates", which opens it. The button drops under the
  heading when the two do not fit on one line.

#### Settings

| Setting | Holder, pref, default | Effect |
| --- | --- | --- |
| Performance > Load all photos and reviews | `FullPlaceLoad`, `place_full_load`, off | every tap runs the full photo walk and scrapes up to 50 reviews at once |
| Places > Load reviews only when I tap | `ReviewsOnTap`, `reviews_on_tap`, off | a Show reviews button replaces the scroll trigger (`reviewsAwaitingTapFor`, `loadReviewsNow`); the rating card's Show reviews on the overview counts as that tap and opens the tab loading (issue #845); overrides `FullPlaceLoad` for reviews |
| Places > Load photos only when I tap | `PhotosOnTap`, `photos_on_tap`, off | the photo request waits for a Show photos button (`photosAwaitingTapFor`, `loadPhotosNow`) |
| Places > Wait for popular times | `DetailsRetry`, `details_retry`, on | off makes `placeTries()` 1 |
| Privacy > Live traffic only when I tap | `RouteTrafficOnTap`, `route_traffic_on_tap`, off | clears `RoutingPrefs.googleTraffic` for each new trip, so directions, reroutes and rechecks skip Google and the transit chip is not prefetched. The chooser's Show traffic (`requestRouteTraffic`) sets it for that trip and refetches |
| Navigation > Start drives north-up | `NavNorthUp`, `nav_north_up`, off | sets `navNorthUp` at every drive start. The compass still toggles it per drive, and a tap while the camera is detached also re-centers |
| Map > Smooth zoom | `SmoothZoom`, `smooth_zoom`, on | off, the zoom gestures and the fling are MapLibre's, with the pinch speeds in `res/values/map_gestures.xml` (4.7, Nav camera). The map view's touch effect is keyed on it, so it switches at once |
| Map > Keep north up | `NorthLock`, `keep_north_up`, off | the rotation gesture is off (set after `setAllGesturesEnabled`, which turns it back on), a resting camera more than `NORTH_LOCK_SLACK_DEG` (0.05) off north is turned back at camera idle (a following drive camera is left to its ticker), drives start with `navNorthUp` and the compass toggle keeps it, `VelaMapView` treats `navNorthUp` as on whatever the state says, the free-drive follow stays north-up, the drive compass fades at north, and the car map is north-up, flat and centered while following |
| Map > Turn the map as you drive | `TurnWithTravel`, `free_heading_up`, on | off, the free-drive follow and the car's no-route view stay north-up at any speed (issue #905). The rotation gesture stays on and drives still turn heading-up. Hidden while Keep north up is on |
| Navigation > Navigation icon | `PuckStyle.shape`, `puck_shape`, arrow | see below |
| Appearance > Map | `AppTheme.mapMode`, `theme_map_mode`, `FOLLOW` | the map's light or dark apart from the app: the app's, Light, Dark, or Day and night by the sun under any app theme (`AUTO`, issue #874); 6.2 has the order of the rules |
| Appearance > Map buttons | `MapButtonShape.mode`, `map_button_shape`, `round` | the locate and parking buttons round, or with 16 dp corners (`square`); the FABs read it through `mapButtonShape`, a getter in place of `CircleShape`'s, so `MapScreen` grows no bytecode |
| Navigation > Road numbers first | `RoadNumbers`, `road_numbers`, off | mirrored into `core/nav/RoadNumbers.preferred`: `roadLabel` and `instructionRoad` put the number on every road that has one (issue #836) |
| Navigation > Zoom out as far as | `ZoomToTurn.floor`, `zoom_to_turn_floor`, 0 | the floor of Zoom to the next turn, 12, 10 or 8 (Town, Region, Far); 0 is no pick, and the `turnZoomMin` dial decides (4.7, Framing) |
| Navigation > FreeFused | `FreeFused.on`, `fused_position`, true | guidance steers by `PositionFilter`'s position; off, by the fix as it came, and the dot takes the low-pass while navigating (4.6, Fixes). The `freeFusedOff` dial turns it off for every install |
| Navigation > Show the drive on the lock screen | `LockScreenNav.on`, `nav_on_lock_screen`, true | `MainActivity` shows over the lock screen while a drive runs and is not paused (10.2, Over the lock screen) |
| Navigation > Wake the screen before each turn | `LockScreenNav.wake`, `nav_wake_for_turns`, true | lights the screen as a turn comes near during a drive with the screen off (10.2, Wake for turns) |
| Navigation > Turn arrows on the route | `TurnArrows.on`, `turn_arrows_on`, true | arrows on the route through the turns ahead during a drive (issue #804) |
| Navigation > Route line thickness | `RouteLineWidth.size`, `route_line_width`, `normal` | Normal, Thick or Extra thick: every route width on the phone and the car times 1, 1.35 or 1.7 (6.3, Route line) |
| Navigation > Your speed on the car screen | `CarSpeed.on`, `car_speed_on`, false | the car's speed badge; off, the limit sign alone |
| Navigation > Lane guidance on the car screen | `CarLanes.on`, `car_lanes_on`, true | lanes on the car's turn card and the cluster's step (10.6); the car's settings have the same switch |
| Navigation > Warn before a route with tolls | `TollWarning.on`, `toll_warning`, off | Start asks first on a drive with tolls: avoid them this trip or continue (4.3, Avoids, Toll warning) |
| Map > Where the map opens | `StartView.mode`, `start_view`, `here` | the view the map starts on: `here`, `last`, `home`, `place` or `drive`, which is `here` in driving mode (4.7, Where the map opens and Driving mode) |
| Map > Names on the map | `MapNames.mode`, `map_names`, `english_latin` | which name a road or place label shows for a Latin-script UI: English then the basemap's romanized name, English then the local name, the local name alone, or local and English (4.10, the label rules); rides `styleKey` |

The navigation icon is the arrow, a top-down car (`drawCarPuck`, color pref `puck_car_color`:
red, blue, white, green, yellow), a UFO, a pirate ship (`drawUfoPuck`, `drawShipPuck`) or a
rubber duck. Those are top-down bitmaps for the map symbol, the notification and the car
screen. In the nav follow overlay the four are 3D (`ui/map/Puck3D.kt`, `PuckModels`), drawn
orthographic from the heading relative to the camera and the camera's tilt
(`puckOverlayTilt`), over a ground shadow. The arrow stays flat.

- The car, UFO and ship are flat-shaded low-poly meshes drawn every frame, back faces culled,
  faces painted far to near. Pixel 4a demo drive: 60 fps, 0.17% janky frames.
- The duck (`SmoothDuck`, `DuckRender`) is ray cast per pixel from ellipsoids: body, a tilted
  rear, head, bill and eyes. Near a join the normal leans toward the other part's, so the
  pieces read as one molded body; a sky light, a light from the camera's side and a gloss
  highlight shade it, and pixels on an edge take four more samples. A 202 px render takes 7 to
  9 ms on a Pixel 4a, so the live duck renders on a worker thread when the heading or tilt
  moves half a degree and the overlay shows the last finished render; the first frame and a
  new size render inline. Its top-down bitmap is the same render from straight above. Pixel 4a
  demo drive: 0.22% janky frames.

A tap on the arrow while navigating opens the same choice (`ui/map/PuckPicker.kt`): the five
icons as tiles, drawn as the drive draws them, and the car's colors when the car is picked. A pick
shows at once. Done keeps it; Cancel, Back or a tap outside puts back the icon the dialog opened
with. The tap counts within 28 dp of the arrow or half its drawn size, whichever is larger,
measured to the follow overlay or, off follow, to the symbol at the last applied fix. It is
checked before any other tap on the map, and not in picture-in-picture. A new icon, size or
arrow color replaces the symbol's image (`vela-nav-puck`) on the loaded style and is not in
`styleKey`: a style reload mid-drive blanks the map and rebuilds every layer.

The nav Overview button is a toggle. With `inNavOverview` set (by Overview; cleared by
Re-center, a pan and the end of the drive) a press re-centers instead of fitting again. The fit
keeps the chrome clear: in portrait the turn card, the bar, the route bar strip and the button
column; in landscape the whole left column plus 28 dp, with 12% top and bottom.

### 3.8 Recalibration procedure

1. Capture the live request in browser devtools or a proxy. Mask the query and any coordinates
   before saving the capture anywhere.
2. For a moved field, edit the path in `calibration.json` `paths`, `directionsPaths` or
   `suggestPaths`. Each merges key by key over its compiled default (`DEFAULT_PATHS`,
   `DEFAULT_DIRECTIONS_PATHS`, `DEFAULT_SUGGEST_PATHS`).
3. For a moved endpoint or pb, edit the template. The host must stay on the allowlist.
4. For a reshaped response, ship a `transformsJs` bundle (section 11).
5. Raise `version`, run `./scripts/sign-calibration.sh`, and commit `calibration.json` with
   `calibration.json.sig` in the same commit.
6. Bring `Calibration.DEFAULT` in step at the next release. `DEFAULT.version` stays 1 so that
   any remote bundle is newer.

---

## 4. Routing and navigation

### 4.1 Which source answers

`GoogleMapsDataSource.directions` serves every route request from five sources.

| Source | What it is |
| --- | --- |
| Open router | FOSSGIS OSRM, `routing.openstreetmap.de/{routed-car,routed-bike,routed-foot}/route/v1`, `steps=true`, `geometries=polyline6`, `alternatives=3` on a trip without stops |
| Google | Keyless directions (3.4): the line, typical and in-traffic time, congestion spans, alternates. Its own steps are abbreviated on longer trips (a 6-mile route returned 2 of about 10 turns) |
| Matcher | FOSSGIS Valhalla `trace_route` and `trace_attributes` at `valhalla1.openstreetmap.de` (`ValhallaRouter`) |
| Tiles | Street names from the map's z14 vector tiles (`RoadNameTiles`, `LineNamer`) |
| On-device router | `ObfRouteEngine` over downloaded region files (4.5) |

Driving to one destination: the open router and Google are asked at once, three attempts each
with backoff on a planning request (the open router's capped by `osrmTries`, 11). The line driven is Google's, because Google knows closures
and traffic. The steps come from open data. A turn whose street cannot be confirmed goes out
without a name.

Google's tries are dials (`DirectionsDials`, SPEC 11): `directionsTries` (3, planning) and
`directionsRerouteTries` (1, a reroute), each 1 to 3, and `directionsRetryMs` (300, 200 to 5000):
the wait before retry n is that times n, jittered by half. An empty or failed reply is retried.
A refusal is not, since the next try gets the same answer and adds to the count that caused it:
HTTP 429, or a reply that landed on Google's sorry page (path `/sorry/`) or consent wall (host
`consent.google.*`) (`GoogleRefusal`, the rule the health probe reports as BLOCKED). Search
stops at one too and holds its requests for a while (5.6, When Google refuses a search).

| Situation | Line | Steps | `RouteSource` |
| --- | --- | --- | --- |
| Both answer, Google's line leaves the open route | Google's | Open router's on shared road. On each differing stretch: matcher, else tiles, else bare turns (4.2) | `GOOGLE_HYBRID` |
| Both answer, same road throughout | Open router's, with Google's times and spans | Open router's | `OSRM` |
| Google silent | Open router's, no traffic | Open router's | `OSRM` |
| Open router silent | On-device route when a region answers, else Google's | That source's own. Google's top route named from the tiles (`googleAlone`), the rest abbreviated | `OBF`, `GOOGLE_LINE_NAMED`, `GOOGLE_ABBREVIATED` |
| No network | On-device route, no traffic | On-device | `OBF` |
| Google off | As "Google silent". No Google request is made | | |
| Reroute during a drive | The same rules under a deadline, one attempt per source, with the on-device route taken early where a region covers the trip (4.6) | | |

With the open router silent and no region answering, Google's top route (or the one a reroute's
fallback leads with, or Google's route through the stops) has the turn bans found earlier in the
session applied (`TurnBans.check` with no open route, below) and its turns named from the map tiles
(`LineNamer`, as `nameRoute` does), within `LINE_NAME_WAIT_MS` (4 s) on a plan and the budget left
up to `LINE_NAME_WAIT_URGENT_MS` (1.5 s) on a reroute (dial `lineNamedFallback`). It is
`GOOGLE_LINE_NAMED` and marked `namesShort`, so the drive re-checks it on the fast cadence and
takes the full route once the open router answers (4.6, Rechecks and faster routes). When the tiles do not name it, Google's
abbreviated steps stand.

Google is off when `NoGoogle.enabled` is set ("Use Vela without Google") or
`RoutingPrefs.googleTraffic` is false ("Live traffic only when I tap", until Show traffic is
tapped).

Other modes:

- Walking: the open foot router. Google's walk is offered only when at least 15% shorter (4.3).
- Cycling: a safety-weighted route by default, from the on-device bicycle profile, else Valhalla
  (4.3).
- A trip with stops: 4.4. Transit: section 8.

The open router is asked for `polyline6` geometry. The default `polyline` is a 1.11 m latitude
grid, which scatters the vertices of a straight road. `TripLog` still writes 1e5 so existing trip
files read back.

### 4.2 The hybrid route, traffic and alternates

`HybridRoute` builds the `GOOGLE_HYBRID` route for DRIVE: the single-destination route, and each
leg of a trip with stops (4.4), both through `GoogleMapsDataSource.hybridOn`. Nothing is routed
through sampled points, so the result cannot loop, and it is Google's line exactly, except where
a turn on it is banned (below).

#### Turn bans

Google's line can take a turn that OpenStreetMap bans (issue #947). `TurnBans.check` runs before
the stretches, on Google's top line and the open route's top (on each leg of both, for a trip
with stops).

- A candidate is a corner of Google's line of at least `CORNER_DEG` (35 degrees), `END_CLEAR_M`
  (60 m) from either trip end, where some pass of the open route comes within `SAME_JUNCTION_M`
  (15 m), arriving within `SAME_HEADING_DEG` (30 degrees) of Google's approach and leaving more
  than that from Google's exit. At most `MAX_CANDIDATES` (3) per route, nearest the start.
- Each candidate is driven by FOSSGIS OSRM (`RouteGeometry.probeTurn`) from `PROBE_M` (40 m)
  before the corner to 40 m after it on Google's line, headings pinned within 30 degrees, snap
  radius `PROBE_RADIUS_M` (15 m). A road missing from OpenStreetMap fails the snap and is no ban.
- An answer at most 70 m longer than the line between the ends drove the turn. One at least
  120 m longer with both ends snapped within 12 m went round. Only when OSRM goes round is
  Valhalla asked the same (`ValhallaRouter.probeTurn`), and only when both go round is the turn
  banned.
- A banned turn whose way round adds at most `SPLICE_MAX_EXTRA_M` (1.5 km) and
  `SPLICE_MAX_EXTRA_S` (150 s) is replaced by OSRM's way round (`TurnBans.splice`): the length,
  times, the leg it is in and the traffic spans after it move with it. A dearer one leaves
  Google's line as it is and marks the turn (`TurnBans.mark`, `Maneuver.mayBeBanned`, a turn
  within `MARK_NEAR_M` (30 m) of the corner): the turn card, the step list and the glance screen
  say "This turn may not be allowed. Check the signs." and the car's step cue ends "(may not be
  allowed)". The stretches, the naming and the checks that follow (`viaReaches`,
  `spurWithTurn`, `applyTraffic`) all use the spliced line.
- A ban is remembered for the session with its corner and the headings in and out
  (`TurnBans.knownOn`, 32 at most). A later route that turns there the same way is caught
  without the open route or a probe: `TurnBans.check` with no open route applies only those, and
  runs on every Google line built without one (`withKnownBans`: the routes taken while the open
  router is silent, and `nameRoute`'s line named from the tiles). A replan during a drive (`urgent`, or with the car's
  heading) replaces a known or new ban up to `REROUTE_MAX_EXTRA_M` (10 km) whatever the time, so
  a driver who obeyed the sign is not sent back to it.
- The probes give up after `PROBE_TIMEOUT_MS` (1.5 s, 0.8 s on an urgent replan) and Google's
  line stands. Answers are kept for the session by junction and headings, so a reroute does not
  ask again. `Route.made` gets `bans=<banned>/<asked>`, `banKnown`, `banSplice`, `banExtra`,
  `banKept` and `banLate`.
- On #947's junction both routers went 866 and 869 m round for 82 m of line, and the phone's
  route replaced it (+778 m).
- `setprop debug.vela.tune.turnBansOff 1` keeps Google's turns, and
  `debug.vela.tune.turnBanSpliceMaxM <m>` sets the fresh-plan limit (0 keeps and marks every
  ban, to see the warning). Both adb-only, read at launch.

#### Stretches

`HybridRoute.stretchesFor` returns the parts of Google's line that leave the open route, or run
along it the other way, in meters along Google's line.

| Constant | Value | Rule |
| --- | --- | --- |
| `STEP_M` | 20 m | Sampling interval on Google's line |
| `OFF_M` | 15 m | A sample farther than this from the open route is off it |
| `SAME_WAY_DEG`, `WAY_M` | 90 degrees, 10 m | A sample near the open route is off it unless the two run within this of the same way, each read this far either side. A line that turns round in the road and comes back along the open route's street was read as on it, and its U-turn had no step |
| `JOIN_GAP_M` | 60 m | Off runs closer together than this are one |
| `MIN_RUN_M` | 40 m | A shorter run is drawing noise |
| `TIGHT_M`, `WALK_MAX_M` | 10 m, 600 m | Each end is walked out to where the lines are this close, at most this far |
| `PAD_M` | 90 m | Added at both ends, so the turn off the shared road and the turn back belong to the stretch |
| `EDGE_CLEAR_M`, `EDGE_BEND_DEG` | 60 m, 35 degrees | An edge keeps this clear of a corner this sharp |

Touching stretches merge. An open-router step outside every stretch is carried over only when
vouched: the open route's own path stays within `AGREE_OFF_M` (15 m) of Google's line for the
`AGREE_BACK_M` (80 m) before the step and for up to `AGREE_M` (400 m) of its leg after it,
sampled every 40 m and at the leg's end. A step that fails gets a stretch around it, so no
open-router step is dropped without a stretch covering its place. With no stretches the open
route goes out.

Google's own exits (`Route.exitSigns`) and turns (`Route.stepNames` with a side) are checked
against the open route's steps placed on Google's line (`HybridRoute.googleStepsWithout`). An
exit is covered by a step to its side (a merge, roundabout or U-turn counts for either, and any
step for an exit with no side) from `EXIT_SIGN_EARLY_M` (150 m) before Google's point to
`EXIT_SIGN_LATE_M` (400 m) after it, the window `numberOpenExits` reads, or by a step with its exit
number within `SAME_EXIT_NUMBER_M` (600 m) either side: Google's point is where the exit lane
starts, and on the captured Boston line it was 252 m past the router's step. A turn counts only where
Google's line bends at least `GOOGLE_TURN_DEG` (45 degrees) within 40 m of its point, and is
covered by a step to its side within `GOOGLE_TURN_M` (60 m). Where the line bends less, a keep or
slight turn off onto another road (`StepName.kind` `KEEP` or `SLIGHT`, and not `stays`: "Keep left
to continue on I-5 N", "Turn slightly right onto US-50 E") still counts, and is covered by a step
to its side in the exit's window: a split between two freeways bends a few degrees, and Google's
point for it is the gore (switch `googleKeepSteps`). One that is not covered gets a stretch,
unless a stretch already reaches round it: an exit or a keep from 150 + `PAD_M` m before its point
to 400 + `PAD_M` m after, a turn `PAD_M` either side. The stretch's naming then says it. Without
this, an exit whose ramp runs within `TIGHT_M` of the open route's freeway up to a fork on the
ramp got a stretch that began at the fork, and the exit itself was never said. The hybrid's own
steps are checked the same way after the stitch:
`Route.made` gets `gUnsaid=<n>` and the `VelaDirections` line the count of Google's exits,
turns and keeps still with no step. `HybridRouteTest`.

#### Steps for a stretch

The first source that answers:

1. The matcher (`ValhallaRouter.matchWithEdges`): `trace_route` over the slice, `shape_match:
   map_snap`, costing `auto`, 2.5 s (1.2 s on an urgent fetch). A stretch over `MATCH_MAX_M`
   (180 km) skips it; the server refuses 200 km.
2. `LineNamer.name(strict = true)` over the tiles.
3. `LineNamer` with no tile lines: bare turns from the line's bends.

Tiles come second because, measured on 90 routes in six areas, they named 1.4% of named turns
wrong. `StretchNamer` runs the three. (`debug.vela.tune.noMatch`, adb only and read at launch,
turns the matcher off so the other two can be seen on a phone.) The tiles under a stretch are read beside its match:
`TILE_HEDGE_MS` (1 s; `TILE_HEDGE_URGENT_MS` 0.3 s) into a match that has not answered, and at
once when it fails. The matcher answers a town stretch in 0.35 to 1.2 s, so a healthy one costs
no tile request. In low data mode the tiles are read only after the match fails.

When the stretches are not done within `HYBRID_WAIT_MS` (5.5 s; `HYBRID_WAIT_URGENT_MS` 1.5 s),
the hybrid is rebuilt from what each stretch has in hand (`StretchNamer.inHand`): its match if
that finished, without lanes if those were late; else the tiles already read
(`RoadNameTiles.linesAlong(fetchMissing = false)`, no request); else bare turns. A matched
stretch keeps its road shape for the drawn line. The open router's own route is never
substituted for a stretch. A match whose road pieces (`trace_attributes`) did not come back has
no name on any turn (`Named.noEdges`). It keeps its own steps: its forks, exits and signs are the
road network's, and the tiles have no step at a split between two freeways drawn without a link
road. The tiles read for the stretch only name its plain turns that have no name and no sign: a
tile step of the same type within `TILE_NAME_M` (40 m, dial `matchTileNameM`), nearest first,
each used once (`StretchNamer.withTileNames`). With switch `matchKeepsSteps` off, the tiles' steps
replace the match when they have names. A hybrid built past the deadline, with any stretch bare,
or with a match left without its road pieces is marked `namesShort`, and the drive's recheck asks
again on the degraded interval.

A match is accepted by `offLine`, which samples both paths every 30 m. A sample over
`MATCH_OFF_M` (22 m) from the other path is a stray. Strays within 90 m of each other join and
are padded 40 m. The match is refused when one stray run exceeds `OFF_RUN_MAX_M` (380 m), the
strays total more than `OFF_TOTAL_SHARE` (8% of the line, 400 m at least), or the lengths differ
by more than `MATCH_LENGTH_SLACK` (6%) plus 30 m, the end slack and the strays. On a stretch that
touches the trip's start or end, the first or last `MATCH_TRIP_END_SLACK_M` (150 m) is not
compared. A stretch touches the end when it runs to within 1 m of the measured length of
Google's line (`HybridRoute.tripEndSlack`), the scale stretches are cut on. Google's stated
distance is not that length and is not used. Accepted strays (`Match.off`) reach the stitch as
untrusted intervals.

Lanes come from the open router, because the matcher has none (`laneDetail`, planning fetches
only, and only when the edges came back). The open router is led along the matched path with a
via in the middle of every step of `LANE_VIA_MIN_STEP_M` (80 m) or more, at most `LANE_VIAS_MAX`
(20), headings pinned, within `LANE_TRY_MS` (1.8 s). When its path equals the matched path
within `LANE_SAME_PATH_M` (8 m), its steps replace the matcher's and its turn names pass
`recheck`. Otherwise, and always on a stretch at a trip end (where only the part past the end
slack is asked for), the matcher's steps stay and borrow lanes one step at a time: the same side
of turn within `LANE_BORROW_AT_M` (20 m), and the open path within `LANE_BORROW_PATH_M` (12 m)
of the matched path 30 and 60 m either side.

#### The name check

`trace_attributes` returns the edges under the matched path: names, length, and a soft flag for
pieces inside a junction (internal edges, turn channels). `ValhallaRouter.checkedRoad` tests
each turn's stated street against them. Ramps, merges and roundabouts are not tested; they name
where they lead. The turn's edge is the one beginning nearest it within `EDGE_AT_M` (12 m), and
edges are read for `LOOK_M` (300 m) past it.

The stated name is kept when all of these hold:

- It begins within `LEAD_MAX_M` (60 m; `SOFT_LEAD_MAX_M` 150 m when everything before it is
  soft) and within the step's first half.
- Only unnamed pieces, soft pieces and stubs up to `STUB_M` (19 m) come before it, with at most
  `NAMED_LEAD_MAX_M` (40 m) of them named.
- It holds for `HOLD_M` (20 m) or half the step.

Otherwise the turn takes the first street held for `RENAME_HOLD_M` (40 m) with only stubs
before it, or no name. A route number stands in for the street name only when the road has no
other. Without edges a turn carries no street name; exits and sign text are kept.

Related corrections:

- Unsaid turns (`withUnsaidTurns`): the matcher treats staying on a numbered route through a
  corner as going straight. Where the matched line turns `UNSAID_BEND_DEG` (60) or more with no
  step within `UNSAID_NEAR_M` (50 m), and the street name `UNSAID_SIDE_M` (45 m) before differs
  from the one after, a turn is inserted and named by the same rule. Not where a named street
  bends into another and no other road for cars meets the corner within `ROADS_NEAR_M` (20 m),
  whichever way it runs (`roadsNear`, dial `renameCurveOnly`): that is the road taking its new
  name. An unnamed side (a ramp's end bending onto a street) keeps the turn.
- Roundabouts: the enter step takes the exit step's street. The ring's own name is never said.
- A turn that keeps the street the car is already on is said without the name, "Turn right":
  "onto X" says the street changes. The step keeps its `road`. The street the car is on, for
  this rule, is the one the driver was last told (`toldRoad`): a rename with no turn is silent
  and tells nobody, the first step of a stretch cut from mid-trip is never said
  (`departSaid = false`), and a ramp or merge that says only its sign ("toward X") has not said
  the road. A long road that takes the cross street's name for its last block
  therefore gets "Turn right onto X" at that corner. `HybridRoute.stitch` applies the same rule
  across the seam, where an open step named the road and a stretch step turns onto it.
- A slight bend that keeps the road's name (Valhalla types 9 and 16, "Bear left to stay on X")
  stays a silent rename, told or not, on a bicycle or foot route. On a car route (costing `auto`:
  the matched stretches and `driveRoute`) it is judged as OSRM's same-street "continue slight" is
  (`ValhallaRouter.carSlight`, `RouteGeometry.curveSaid`, below): where a road the car may enter
  leaves the bend's node within `RIVAL_AHEAD_DEG` (55) degrees of straight on, or within
  `RIVAL_RATIO` (1.8) times the route's own angle (`NameCheck.rivalAhead`,
  `RouteGeometry.rivalWayOn`), it is a fork, said "Keep left to stay on X" (`stayOnForks`) or "Keep
  right toward" its sign when it has one: its exit sign, or else its guide sign
  (`guide_branch_elements`, `guide_toward_elements`), read for this keep only. So is one that bends `CURVE_QUIET_DEG` (45) degrees or
  more by its `bearing_before` and `bearing_after`, and one whose node cannot be read: no edges, a
  piece inside a junction on either side, a reply without headings or node data, and every
  `driveRoute` step, whose `/route` reply has none. Otherwise it is the street's own curve and
  stays silent. The node comes from `trace_attributes`, which also asks for `edge.begin_heading`,
  `edge.end_heading`, `node.intersecting_edge.begin_heading` and
  `node.intersecting_edge.driveability`: the way in is the edge that ends at the step's node (its
  end heading), the way out the edge that begins there, and the others are that node's
  intersecting edges a car may drive onto (`forward` or `both`; none given counts as yes). A reply
  with node data gives no other road at a node with none. Type 22 (stay straight) stays a
  continue, as OSRM's straight "continue" does. On the 46 stored Google lines
  (`NamingStudyTest.replayCapturedLines`) it adds three steps and changes no other: "Keep right to
  stay on Departures" at the terminal split of two San Francisco airport lines (no node data came
  back there, so the step is kept) and "Keep left to stay on Alma Street" on the Stanford line.
  `ValhallaSlightKeepTest`.
- `ValhallaRouter.recheck` runs the check on another router's turns. The open route's steps are
  checked against `ValhallaRouter.edges` for its own line, requested when the open router
  answers and waited for `OPEN_NAMES_WAIT_MS` (1.5 s; `OPEN_NAMES_WAIT_URGENT_MS` 0.3 s). This
  covers the steps carried into a hybrid and the plain open route when it goes out. No answer:
  the names stand. A turn not found on the edges keeps its name there and loses it in
  `laneDetail`.
- The same edges say what kind of road each piece is (`Edge.track`, the service's `use`).
  OSRM's car profile drives an unsigned farm or forest track as a slow road; in much of Europe
  it is closed to cars. When the open route drives through `THROUGH_TRACK_MIN_M` (30 m) or more
  of track (`ValhallaRouter.throughTrackM`: track with ordinary road both before and after, so a
  trip that starts or ends on one is left alone) and that route is among those offered, the
  other service's car route replaces it (`ValhallaRouter.driveRoute`, `use_tracks` 0, the same
  avoid options). It must answer within `OFF_TRACK_WAIT_MS` (4 s; 1.5 s on a reroute) and be at
  most 1.3 times as long plus 2 km, or the open route stands. On a reroute its first location
  carries the car's `heading` with `heading_tolerance` 65, as the open router's `bearings` do, and
  a stand-in it replaces (`Route.standIn`) stays one. A trip with stops gets the same
  check when the line offered is the open router's own (`offTrackRoute`, the other service
  asked through the same points). A line longer than the matcher's 200 km is not checked.
  With Google on the route follows Google's line and only an alternate can be replaced.

#### Stitch

`HybridRoute.stitch` merges the two step lists onto Google's line.

- An open step is kept when it projects within `SNAP_M` (40 m) of Google's line, lies outside
  every stretch and is vouched. The open router's first and last step are always kept, at 0 and
  at the end of the line.
- A stretch step is placed by projecting it onto Google's line inside a window around where the
  step lengths plus the drift so far put it: `PLACE_REACH_M` (40 m) or 8% of the step just
  driven, `PLACE_REACH_END_M` (150 m) within `TRIP_END_M` (400 m) of the trip's ends. It never
  lands before the previous step.
- A stretch's left, right or sharp turn is dropped where Google's line bends under `FLAT_DEG`
  (20) within `FLAT_REACH_M` (40 m), and a U-turn where the line turns under `UTURN_DEG` (100).
- A turn right after such a dropped U-turn, whose way back is at most `SPUR_M` (60 m, dial
  `uturnSpurM`), takes the side Google's line bends to within `FLAT_REACH_M`, worded by
  `LineNamer.classify` (a U-turn's angle as sharp). Where the map joins a cross street to a
  divided road's far carriageway only, the matcher drives past the junction and turns round, and
  its turn into the street is against the reversed heading: a left came out as "Turn right". On
  the 46 stored Google lines it changes no step.
- Inside an untrusted interval no stretch step is used. Each corner of Google's line of
  `UNTRUSTED_BEND_DEG` (50) or more there becomes a bare turn.
- An open step and a stretch step within `MERGE_M` (30 m) are one junction, and the open one is
  kept. Two steps from one source are never merged, except a ramp's two bends named for the same
  road within `SAME_ROAD_M` (150 m).
- Step lengths are re-measured along Google's line. Durations are Google's typical time by
  share of distance.
- A road's name changes (`Maneuver.renames`) outlive the steps that carried them. A stretch's own
  departure, dropped when the stretch begins mid-road, a dropped flat turn, and every open step
  (kept or not) hand their renames over at their place on Google's line; the open router's only
  where the two routes agree there. Each goes to the kept step whose leg runs past it
  (`withCarried`), less one to the name already in effect or a repeat within `RENAME_DUP_M`
  (60 m). The road-name pill reads them (`roadLabelAt`): dropped with their step, a road that
  changed its name partway along a stretch kept the old name on the pill for kilometers.
- The stitched steps then run `foldSameRoadMerges`, `foldTurnLanes`, `stayOnForks` and
  `exitTowardNext`, so a rule that reads the step before reads it across a seam too: a stretch's
  first step follows the open router's step.

A result that does not begin with a departure and end with an arrival is discarded, and the
via-snap below applies. The line drawn for a hybrid is `Route.drawPolyline` (4.8).

- `HybridRoute.splice`: a stretch whose matched road shape does not meet its ends is drawn on
  the shape where Google's line runs within 9 m of it, else on Google's line.

#### LineNamer

`LineNamer` (`core/data/naming`) keeps a route's line and derives its steps. It gives no lanes.
Google's keyless step list is not used, but its exits are (`Route.exitSigns`, below), and so
are its steps' street names for turns the tiles leave bare (`Route.stepNames`, below).

- Sampling: every 8 m, heading over 16 m either side.
- Turns: peaks of the heading change across 32 m either side, 35 degrees or more, at least 30 m
  apart. Classes: 55 degrees a turn, 135 sharp, 165 a U-turn, less is slight.
- Names: the nearest tile street within 30 m driving or 25 m walking that runs within 35 degrees
  of the line. Runs under 40 m are absorbed.
- A turn is announced when the name changes across it or it bends 70 degrees or more. A name
  change without a turn is a rename folded into the step before.
- A bend under 70 degrees that the line makes on the road it came from, going straight on
  where that road ends and the next begins, keeps the road: it is that road's curve, and the
  new name a rename, as in Google's directions, which give no step there
  (`LineNamer.curveThenRename`). Every test below must pass; one that fails, or cannot be read
  (no tile line there), leaves the bend said as before.
  - Both roads are streets: neither is a motorway or a trunk, and the line is on no link road.
  - From the bend's peak to within 16 m of where the name changes, at most 64 m past the peak,
    the line is on the old road's own tile line, within 35 degrees and `STRICT_MAX_OFF_M`
    (12 m). A corner where that road runs straight on fails at the peak.
  - Google's own step list has no step with a side within `CURVE_STEP_M` (40 m) of the peak or
    of where the old road ends. A step with no side ("Continue onto") does not count.
  - No other street comes within 12 m of the line from 16 m before the peak to the peak: a
    junction on the curve is a choice.
  - For 64 m past the name change every heading of the line is within
    `CURVE_RENAME_STRAIGHT_DEG` (25) of the old road's last heading. A fork off a straight road
    leaves at the whole bend, and a curve followed by a second bend past the rename, whose peaks
    can run together into one, is a turn.
  - The two roads meet end to end. No part of the old road is 16 to 32 m on past that point, on
    ahead or turned away up to 120 degrees (it runs on, forks or turns off there). No part of the
    new one is 16 to 32 m back (a road the line joins, a roundabout's ring). A carriageway
    running the old road's way is left out of both. No other street runs the line's way beside
    it within 30 m just past that point or just before.
  - Measured with `NamingStudyTest.tileStepCensus`, both modes: on the 46 lines in
    `google_lines` no step changes (983 steps). A junction on the curve keeps three slight turns
    a looser version dropped (`boston-2`, `hospital-1`: Causeway Street and Alhambra Boulevard
    meet the curve), and the straight-on test keeps a left made of two bends 32 m apart
    (`denver-1`, `denver-2`). `LineNamerTest` holds the rename (a 60 and a 68 degree curve 20 m
    before a straight crossing) and one case per test above that fails it.
- Driving phrases come from link roads (`ramp=1` in `transportation`, car classes only), said
  once each the way a router that reads junctions says them. A sample is on a link when a link
  running its way is within `LINK_OFF_M` (12 m) and no named street is more than `LINK_TIE_M`
  (1 m) nearer, so a numbered link, which is also in the names layer, counts. A run of such
  samples, gaps of `LINK_GAP` (2 samples) bridged, is a ramp when it is `RAMP_MIN_M` (80 m) long
  and a motorway or trunk is at one end; a shorter link is a slip lane. The roads at its ends are
  the nearest named runs off it within 128 m.
  - From a highway it is an exit ("Take the exit onto" the road it leads to), said where the
    line moves onto the link: at the bend there, else at the link's start. Back onto a highway
    of the same name it is a keep (express and local lanes), said "Keep right to stay on" it
    (`stayOnForks`, run on LineNamer's steps).
  - An exit, a ramp or a keep takes the route number of the road at the link's far end, the road
    it names; else that of the road a turn window on (a link with a number of its own), unless
    that road is the one it leaves, by name or number. An exit lane runs beside the highway it
    leaves, and took the highway's number, which the card drew as the exit's shield and road
    numbers first said as "Take the exit onto I 80"
    (`LineNamerTest.anExitTakesTheNumberOfTheRoadItLeadsToNotTheHighwayItLeaves`).
  - A link's side, for an exit, a ramp or a keep, is the side of the road it leaves that the
    line first moves `SIDE_MIN_M` (3 m) off to within 128 m of the link's start. That road's
    path is carried on past the start with its heading, and with its curve when the curve is
    steady: the same way in both 64 m halves before the start, each under `ROAD_CURVE_DEG`
    (20 degrees), at the lesser rate. A line that stays within 3 m takes the side the heading
    moves across 64 m either side. The heading change reads a lane that peels off and runs on
    beside the highway as about 0 degrees, either way, and a loop ramp that turns 270 degrees
    right as 90 left. On the 46 lines in `google_lines` this moves 10 links to the other side:
    8 to the side OSRM gives there, and 2 keeps to the side the line steps to where OSRM has
    no match. None goes against OSRM.
  - Onto a highway from anything else it is "Take the ramp onto" the highway, at the bend onto
    the link. When the road just past that bend is a named street, the bend is a turn onto it
    and the ramp is its own step where the line moves onto the link.
  - A bend with the line on the link both sides is a curve of the ramp and says nothing. A bend
    off its far end is a plain turn onto the street, and onto a highway only at `CURVE_DEG`
    (50 degrees) or more, under which it is a merge and quiet. A link onto a highway that ends
    in such a turn is a turn lane, and the turn is its only step.
- With no link, a bend onto or off a motorway or trunk is an at-grade turn ("Turn left onto"
  it). A bend under `CURVE_DEG` on a highway with no other named road after it is a curve and
  quiet (Organic Maps says nothing for one way out under 50 degrees). A split under 55 degrees
  between two highways is a keep.
- A split that bends too little for a turn and has no link road in the tiles (one freeway handing
  over to another) is a keep to the side Google gives, "Keep right onto" the road after, where
  Google's step at that point is a keep or slight turn off onto another road (`StepName.kind`
  `KEEP` or `SLIGHT`, not `stays`) and all of these hold: the road before and the road after (the
  nearest named runs within `LOOK_M`, 400 m) are motorways or trunks that differ in name or
  number, no step of the tiles is within `GOOGLE_KEEP_CLEAR_M` (150 m, dial
  `tileGoogleKeepClearM`), the point is a turn window from both ends of the line, and no exit of
  Google's is at the same point (that one is said as the exit, below). The new road's own name
  change just past the gore is then no rename. Google's step vouches for the split, so a highway
  that only changes its name on a curve stays quiet. Switch `tileGoogleKeeps`. On the 46 lines in
  `google_lines` no step changes (983 steps, `tileStepCensus`): their `.names` were written before
  step kinds were kept. `LineNamerTest` holds a split with no link road on a Davis fixture.
- A bend keeps the road when the name is the same; a change of ref or class alone is not a turn.
  A same-name bend of 70 degrees or more is a corner of that road, "Turn left to stay on" it.
- In a car, lines of classes a car does not drive (`path`, `rail`, `transit`, `aerialway`,
  `pier`, `raceway`, `busway`, `bus_guideway`, `bridleway`) never name the line, and a named
  footpath beside a road does not make strict naming unsure.
- Two plain turns the same way within `SPLIT_TURN_M` (50 m, OsmAnd's figure), the second onto the
  street the first went onto and at least one of them changing road, are one turn of their
  summed angle. Two bends that both keep the name are a hairpin and stay two.
- Measured with `NamingStudyTest.tileStepCensus` on 39 lines in `google_lines`, both modes,
  against the rule this replaced (any bend onto a motorway or trunk a ramp, off one an exit):
  exits 41 to 69 (the old count includes at-grade turns and second exits at a ramp's end),
  keeps 8 to 25, an exit said twice within 500 m 4 to 2, same-way turns onto one street within
  60 m 13 to 0, steps 780 to 841. The Davis line from Richards Boulevard onto I 80 and off at
  Chiles Road says the ramp, the exit, the left onto Chiles Road and the right onto Mace
  Boulevard, the four steps Google gives. Where the line runs under an elevated highway (FDR
  Drive in New York) the tiles cannot tell the two roads apart.
- Exit numbers and signs come from Google's own exits on the same reply (`Route.exitSigns`).
  `DirectionsParser.exitSigns` reads every step of the route, also the ones without `<step>`
  markup: `[7][2]` is the maneuver's own point, `[14]` the whole instruction as parts with the
  names flagged, and the array the step heads carries its icon. A step is an exit when its
  text says "exit" or "junction" or its icon is `dir-tt-ramp-left`/`-right` (the side), and it
  is no roundabout's: its words do not say "roundabout", take a numbered exit ("At Gatwick
  Interchange, take the 2nd exit onto M23", a roundabout named for its place) or leave a
  parking lot ("Exit the parking lot toward West St"). Switch `googleRingNotExit` leaves the last
  two in; on the 20 world lines (`google_lines/world`) they were 7 of 44 exits, each a false
  one. The words before each name say what it is: after "exit" or "junction"
  the number, after "toward", "signs for" or "ramp to" a sign, after "for" or "onto" the road.
  Signs are written as the open router's are: route numbers, a colon, places ("I-5 N:
  Redding"). A sign that repeats the number is dropped. The reply is always `hl=en`.
  - Each of Google's exits within `SIGN_OFF_M` (20 m) of the line goes to the tiles' exit
    nearest it along the line within `SIGN_ALONG_M` (150 m), which takes its number, its signs
    and its side ("Take exit 4A toward I-5 N: Redding").
  - With no step within 150 m, a tiles' exit up to `SIGN_LATE_M` (400 m) past it is the same
    exit seen late and moves back to Google's point. With none, Google's exit is added, unless
    it is within a turn window of an end of the line (a hybrid stretch's neighbor may say it).
    An added exit whose icon has no side takes the link side rule above from Google's point.
  - On 7 lines kept with their replies (`google_lines/<name>.exits`), all 16 of Google's exits
    are said once: 13 matched, 2 added where the tiles had no link (Denver exit 284, San
    Francisco exit 423A), 1 moved back 296 m. Two sides were wrong from the bend and are
    Google's now. The 39 lines without replies are unchanged.
  - On a hybrid route, an exit step the open router (the OSRM server) gives outside every
    stretch can come without a number: OSRM has one only where OpenStreetMap marks the junction
    on the way it takes. `HybridRoute.numberOpenExits` gives it the number of
    Google's exit from 150 m before it to 400 m after, and it keeps its own signs ("Take the
    exit toward X" becomes "Take exit 75 toward X"). A Google exit goes only to the ramp, fork
    or keep of either source nearest it along the line: an on-ramp a few hundred meters past the
    exit Google takes is not that exit (`HybridExitNumberTest`). A route the open router's steps
    go out on whole (Google's line along it the whole way, the open router's other routes, a
    snap, a trip through stops on the open route) gets the same from `applyTraffic`
    (`HybridRoute.numberRoute`, each step placed by the sum of the steps before it), beside the
    compass letters (`headRoute`); a Google exit off that route's line numbers nothing
    (`ExitNumberSameCourseTest`).
  - `HybridRoute.headRefs` gives a step onto a numbered road the compass letter Google's step
    signs that number with ("Turn left onto CA-1 N" sets `refHeading` "N" on the turn onto
    19th Avenue in San Francisco). Google's step counts from `HEADING_EARLY_M` (400 m) before the
    step to `HEADING_LATE_M` (150 m) after it, for the same route (`routeKey`). The map data has
    the number with no direction. A silent rename onto a number takes the letter the same way
    (`RoadRename.refHeading`), and an arrival on a numbered road gives its letter to the stretch
    leading into it when that stretch has the same number and no letter (`headIntoArrival`):
    Google signs the road at the destination but often has no step where a number begins with no
    turn. `shieldRefAt` reads the latest letter passed on the current number.
    `HybridRoute.headRoute` does the same for an open route that goes out with its own steps
    because Google's line runs along it the whole way (in
    `applyTraffic`, steps placed by their summed lengths), and for a drive named whole from the
    tiles (`LineNamer.name`). The turn card's shield and the step
    list read `shieldRef` ("CA 1 N"), so the card says "NORTH" beside the number as Google's does.
- Bare turns take Google's street (`Route.stepNames`, `DirectionsParser.stepNames`, the same
  `[7][2]` and `[14]` parts): every step's point, the name after "onto ", "stay on " or
  "becomes ", and the side from a name that is "left" or "right". The words outside the names
  also give what the step does (`StepName.kind`): "keep left" or "keep right" a `KEEP`, "slight"
  or "slightly" before a side a `SLIGHT`, "ramp" a `RAMP`; and "stay on" sets `stays`. A `.names`
  file beside a captured line carries both as two more columns. A plain turn with no name
  (strict mode leaves the short middle of a grid jog bare, since the street does not run
  `STRICT_RUN_M` past it) takes the street of the nearest unused step within `STEP_NAME_M`
  (25 m) that turns the same way or says no side. The route number then comes from the tiles
  only when they have the same street there.
  - A bare bend under 55 degrees with no step within `CURVE_STEP_M` (40 m), where the nearest
    street within 30 m a turn window either side has the same name (or none), is the road
    curving and is dropped. Google's silence alone is not enough: from Trafalgar Square its
    keyless reply has one "Head toward" step for 1.1 km past a real bear-left onto Pall Mall.
  - This runs before the same-way merge, which also joins two turns within `SPLIT_TURN_M` when
    one took a step's street and Google has no other step at the other one (a wide corner the
    tiles read as two bends).
  - Measured on the 7 lines kept with their replies (`google_lines/<name>.names`, written by
    `NamingStudyTest.tileStepCensus` from a `<name>.raw` reply beside a line; `-DvelaNoSteps`
    for the before side): in strict mode 8 bare turns named and 3 bare slight bends on curves
    dropped, in lenient mode 1 curve dropped. The other 32 lines are unchanged. A Davis to El
    Macero reply outside the set also had a corner said twice ("Turn right", then "Turn right
    onto Mace Boulevard" 32 m on), now said once.
- Walking ignores the name of a road bridge of tertiary class or higher, marked from
  `transportation` bridge segments within 6 m, since `transportation_name` has no bridge flag.
- Under `MIN_NAMED_SHARE` (60%) of the line named, or `MIN_NAMED_SHARE_WALK` (50%), the result
  is null.
- Strict mode, used for stretches, is never refused for a low named share. It matches within
  `STRICT_MAX_OFF_M` (12 m). A sample is unnamed when the nearest aligned street with another
  name is less than `AMBIGUOUS_M` (12 m) farther from it than the nearest street. That other
  street counts at any distance, past `STRICT_MAX_OFF_M` too. Both are found over every segment
  near the sample before either limit is applied, so the order the tiles list them in does not
  decide whether the other street is seen. A turn names its street only when the line stays on
  it `STRICT_RUN_M` (60 m), a ramp or rename `STRICT_FAR_RUN_M` (100 m). Refs containing
  "historic" are dropped.

The source is `GOOGLE_LINE_NAMED` when it names a whole route. Names come from `RoadNameTiles`:
the z14 tiles the line crosses (48 at most, 96 kept in an LRU), fetched by the app's
`RoadNameTileSource`, a downloaded basemap archive first, else live OpenFreeMap tiles (template
from its TileJSON, cached 6 h).

- The tiles give a route's number bare (`ref` "80") and its system apart (`network`
  "us-interstate", `route_1_network` "US:CA"). `RoadNameTiles.tileRef` writes it as a sign does:
  "I 80", "US 50", "CA 99" (the state from `route_1_network`, "SR" without one), "ON 401". A
  ref that already has letters ("CR J8", "I 80 Business") and other networks stay as they are. A
  bare number had no shield, no compass letter, and was spoken as a number alone. On the
  captured lines 18 of 983 steps changed, each a bare number taking its system.

#### Traffic times and calibration

`applyTraffic` puts Google's times on an open-router route.

- Traffic factor: Google's in-traffic over typical duration, clamped 0.5 to 4.0. The route's
  `durationInTrafficSeconds` is its duration times the factor.
- Calibration: OSRM's free-flow model has no signal timing and runs under Google's typical on
  arterials. Route, leg and step durations scale by Google's typical, times the ratio of the two
  distances, over the open router's duration, clamped 0.5 to 3.0.
- One calibration is computed per response and applied to every open-router route in it. The
  basis is the open top route when it is on Google's course (`offGoogle`, The via-snap below),
  else a via-snap. The hybrid is never the basis and takes no calibration: its times are Google's.
- A route that does not follow Google's course (a trip with stops where Google skipped a stop
  or took another way) uses `speedCal`: the ratio of the two average speeds, same clamp.
- On a same-course route Google's typical spread carries over, scaled by distance.

#### Traffic grade

`Route.trafficGrade` (`TrafficGrade.of`) grades a route with live traffic by its live time over
its typical time (`trafficRatio`) and by the seconds the traffic adds (`trafficDelaySeconds`,
live less typical):

```
HEAVY     ratio over 1.4 (HEAVY_RATIO)      and 300 s added or more (HEAVY_DELAY_S)
MODERATE  ratio over 1.15 (MODERATE_RATIO)  and 120 s added or more (MODERATE_DELAY_S)
LIGHT     anything else
```

A route without live traffic has no grade. The grade colors the route list's times and the
traffic word beside them (`trafficEtaColor`; "heavy traffic", "moderate traffic", "light
traffic"). The floors keep a short trip green until the traffic
costs real minutes: by the ratio alone a 3 minute trip 40 s slow (x1.21) is amber. The heavy
floor keeps the ratios' proportion (300 / 120 against 0.4 / 0.15), so both floors hand over to
the ratio near the same trip length: 800 s typical for moderate, 750 s for heavy. Both are
dials (11.5): `trafficModerateDelaySec`, 0 to 900, and `trafficHeavyDelaySec`, 0 to 1,800 and
never under the moderate one.

During a drive the time left (the drive bar's, red, amber, green or white with no grade, 10.2,
and the car's, `ManeuverMapper.trafficColor`, 10.6) takes the grade of the trip still ahead of
the car, by the same thresholds (`TripTraffic.grade`, one function for both,
`NavSession.State.tripTraffic`). The route's own figures describe the whole trip as it was
fetched, so a slow stretch the car had passed kept the time amber to the end. The figures, in
order:

- A re-check's: a same-course candidate with live traffic, or Google's alternate on the road
  being driven (4.6, Rechecks and faster routes), is a route from the car, so its live and
  typical times are the trip's ahead. Its ratio and added seconds are kept
  (`NavSession.State.tripAhead`, for the line they were read against, by identity) and graded for
  `TripTraffic.FRESH_MS` (180 s) after they came. The re-checks come every 120 s spread by a
  quarter, 150 s apart at most, so on a steady cadence the next figure lands before the last
  ages out, with 30 s for its fetch; past that a re-check failed or was skipped (off route, an
  offer on screen, re-checks off, the last 1.5 km) and the figure is for road the car may have
  passed (3 minutes is 5.4 km at 30 m/s).
- Otherwise the route's own: its ratio, with its added seconds scaled to the share of the route
  still ahead (remaining distance over the route's length), and never above light while no
  congestion stretch lies ahead of the car (`Route.stretchesAhead`).
- None while the traffic is stale (`NavSession.trafficStale`) or the route has no live traffic.

The trip's `eta:` note gives the figures graded and their source: `traffic x1.08, 40 s added,
light, from the re-check`, `from the route`, or `from the route, no stretches ahead`.

#### Congestion spans

Google's spans are `[level, startMeters, lengthMeters]` on its own line. A same-course route
maps them by fraction. Every other route goes through `RouteGeometry.transferSpans`: each span
is sampled every 25 m and projected onto the other route through a 0.005-degree cell grid
(`SegmentGrid`). Samples within 35 m mark that distance, and runs become spans with an 80 m gap
tolerance and a 40 m minimum. Road Google did not drive stays uncolored.

#### The via-snap

The older way to follow Google's course: `sampleVias` takes 12 interior points of Google's line
and `routeVia` routes OSRM through them (`OSRM_VIA_SNAP`). The code still uses it in four
places: a DRIVE route whose stitch failed, cycling on the general chain, a trip with stops not on
Google's line (4.4), and `nameRoute` when nothing else names the route. Between two samples the
open router takes its own fastest road, so in a car a via-snap is off Google's line
(`RouteHeal.offGoogleLine`) and the drive's re-check brings Google's line back (4.6, Rechecks and faster routes). The first three require the two routes to go different
ways (`offGoogle`), and a planning fetch or an avoid. Different ways is one of five points
sampled on Google's line over 700 m from the open route (`RouteGeometry.divergent`), or, with
the `divergeBack` dial on, a point of the open route, read every `divergeBackStepM` (100 m), over
`divergeBackM` (500 m) from every segment of Google's line (`RouteGeometry.strays`). Google's line
stays near an open route that runs out one exit the wrong way and back, so only the second test
sees that. The same test decides whether `applyTraffic` maps Google's spans by fraction.

- Twelve vias, because a via landing on a turn replaces the turn: at 60 vias about 1 in 10
  named turns is lost.
- The public OSRM `/match` caps at 10 coordinates, so it cannot do this job.
- Refused when an interior via snapped over `VIA_SNAP_MAX_M` (40 m), when the route ends over
  `SNAP_REACH_M` (500 m) from the destination, or when it is longer than Google's course times
  `SNAP_LENGTH_SLACK` (1.05) plus `SNAP_LENGTH_SLACK_M` (400 m).
- Refused on a spur (`RouteGeometry.spurAt`): at least `SPUR_MIN_M` (80 m) of route that
  advances under `SPUR_PROGRESS_FRACTION` (45%) of the distance traveled along Google's line.
  The stretch resets on progress of `SPUR_NORMAL_FRACTION` (80%). The first and last
  `SPUR_END_SLACK_M` (300 m) are exempt, and past `SPUR_LOCAL_M` (200 m) from the windowed match
  the whole course is searched. `spurWithTurn` refuses only when a turn or U-turn sits within
  `SPUR_TURN_NEAR_M` (150 m) of the spur, since a loop ramp has the same shape without one.
- It leads only when Google's live ETA is within `SNAP_ETA_MARGIN` (1.2) of the calibrated open
  free-flow best. With an avoid on the margin is skipped.

`nameRoute` names a provisional alternate when it is picked, or when it leads a drive's own
answer (`NavSession.driveable`). In a car it is built the way the top route is
(`pickedOnLine`, dial `pickedOnLine`): the turn-ban check, then `hybridOn` with `whole` on, so
the route is Google's line (`GOOGLE_HYBRID`) with the open router's steps where the two share
the road, each stretch where they part matched or named from the tiles, lanes, exit numbers and
Google's own exits as on the top route. The open route is the one of the answer that offered
the alternate (kept for the last `ALT_BASES_KEPT`, 24, answers, by the alternate's line) that
keeps to it furthest; with that answer gone the open router is asked again from the origin,
with the reroute's heading. The road pieces asked for under the answer's first open route check
its names when that route is the base, and `Route.made` ends `picked`. A reroute names with
the urgent waits (`urgent`). When
the line cannot be built: `LineNamer` over the tiles (`GOOGLE_LINE_NAMED`), else the via-snap
with the same refusals, else Google's abbreviated steps (`GOOGLE_ABBREVIATED`). With the dial
off, and for other modes, the via-snap comes before `LineNamer`. The route keeps its own Google
time figures through naming. A Google reply with no step list at all gets a start covering the
trip and an arrival (`DirectionsParser.bareSteps`): the nav engine does nothing on a route with
no steps.

#### Ordering and alternates

- Google's other routes are offered as provisional alternates (`GOOGLE_PROVISIONAL`), each with
  its own `duration_in_traffic`.
- Open-router routes offered beside a hybrid: none when the open top route is off Google's course
  (`offGoogle`), otherwise all but its top route. With an avoid on: none.
- The list sorts by `durationInTrafficSeconds ?: durationSeconds`, the figure the picker
  displays, with named routes ahead of provisional ones on a tie. Sort key and displayed value
  must stay the same expression, or the "fastest" tag lands on a row that is not first.
- A route whose four sampled points all lie within 150 m of an earlier route is dropped. At
  most `MAX_ROUTES` (4) are returned.
- A route's time beside the fastest one (`GoogleChooser.routeTimeWord`), in the list and under the
  picked route's time alike: under `SAME_TIME_S` (60 s) slower is "About the same time", more is
  "N min slower than the fastest route".

#### Step fixes on every router's output

- `RouteGeometry.consolidateExits` (OSRM and Valhalla) folds the merges right after a ramp, or
  after a fork on it, into that step when each gap is under `EXIT_COMPLEX_GAP_M` (500 m). The step
  keeps its line and takes their length, time, road and ref. A fork on the ramp stays its own
  step: folded into the ramp, the exit was said and the split never was. A ramp sign naming two
  directions of one route (`disambiguateDest`, read after the language's sign marker; the words
  before the sign stay) takes the direction the fork or merge after it names: that step's own
  sign, towns included, or with no sign of its own the taken direction's routes and no towns,
  since the towns after the ramp's colon go with either direction. A branch that names neither
  or both, and a language without a sign marker, leave the text as it is
  (`OsrmRouterTest.aTwoWayExitTakesTheForksDirectionAndTown`). A fork within `CHAIN_M` (130 m)
  of the exit is said on the exit's line ("Take the exit toward ..., then keep left"). A bare
  exit (the language's off-ramp phrase with no number or sign, `isBareExit`) followed in the
  complex by a fork or merge with a ref or road becomes "Take the ramp toward" that ref or road,
  both forms. A turn with no road or ref right after a ramp shorter than `RAMP_SPLIT_MAX_M`
  (200 m) is the ramp splitting inside its curve, and becomes a fork of the same side ("Keep
  right"). `ExitForkTest`, `OsrmRouterTest.aBareExitTakesTheRoadItLeadsTo`,
  `OsrmRouterTest.aBareTurnJustPastARampStartIsAKeep`.
- `foldRepeatedExits`, the last pass of `consolidateExits`: a ramp step whose line repeats the
  ramp step's just before it (the same number or sign, the same side, a signed line, within
  `REPEATED_EXIT_MAX_M`, 1,000 m) is the same exit and folds into the first, which keeps its place
  and takes the second's length and time. OpenStreetMap can sign an exit lane and the ramp past it
  alike, and the map matcher then gives two "Take exit 173" steps 419 m apart. The first takes the
  second's road, ref and letter when it has none, so the road pill and "Continue on" name the road
  the exit leads to; with a road of its own, the second's starts as a rename where the second
  began. A bare ramp line is never folded. `OsrmRouterTest.anExitSignedTwiceOnTheLaneAndTheRampIsOneExit`,
  `OsrmRouterTest.aRepeatedExitKeepsTheRoadTheSecondRampLeadsTo`.
- `RouteGeometry.rampReclass` (OSRM and Valhalla's straight ramp, type 17): an on-ramp with no
  sign and a straight modifier, or none, is a divided road's link where the road goes straight on
  and changes its name. It is a "new name", folded silently with its rename kept. An entrance
  with a sign or a side stays a ramp. `OsrmRouterTest`, `ValhallaRouterTest`.
- A "continue" that turns a corner (left, right or sharp) and keeps its street's own name says
  "Turn left to stay on Covell Boulevard" (`RouteGeometry.cornerStayOn`, `NavStrings.stayOn`), as
  Google says it, and "Turn left" without the street. "Bear left onto" the street being driven
  read as a new road. OSRM's continue counts when the step's name is the step before's, case
  aside; LineNamer's when the tiles give the same name across the bend. A slight bend, and a
  language without a "stay on" line, keep their words. `StreetCurveTest`,
  `LineNamerTest.aCornerOfOneStreetSaysToStayOnIt`.
- An OSRM road with several route numbers and no name ("US 50;I 80 Business") is said by its
  first number, the one its shield shows: "Merge onto US 50".
  `OsrmRouterTest.anUnnamedRoadWithTwoNumbersIsSaidByTheFirst`.
- `RouteGeometry.foldSameRoadMerges` folds a merge onto the road the driver is already on into
  the step before, which takes its length, road and ref. "Already on" means the road or ref the
  earlier steps entered is the merge's, or the step before pointed toward it and has run more
  than `EXIT_COMPLEX_GAP_M` (500 m). The merge at the end of a ramp is kept. `SameRoadMergeTest`.
- `RouteGeometry.roundaboutMod` words an OSRM roundabout from `RoundaboutGeometry.exitAngleDeg`
  ("straight" within 30 degrees), because OSRM's modifier is not the entry-to-exit turn. With
  no geometry a "straight" is dropped.
- `RouteGeometry.sharpMod` drops "sharp" from an OSRM modifier when the step's own
  `bearing_before` and `bearing_after` turn less than `SHARP_TURN_DEG` (135). OSRM and OsmAnd
  call a turn sharp from 120 degrees. Google, on 75 fixture trips (San Francisco 40, Sacramento
  25, Davis 10), said "Sharp" at 10 of about 600 turns, "Turn" at 14 of 15 turns between 115 and
  140 degrees, and "Turn" at all 7 corners OSRM called sharp. The same 135 is LineNamer's sharp
  class and `bentRenames`' (`SharpTurnTest`). Roundabouts, departures and arrivals keep theirs.
- `osrmPhrase` phrases "turn straight" as continue, and a `notification` step (a change of
  travel mode on the same way) as a continue, a silent CONTINUE when straight.
- `RouteGeometry.sameRouteReclass`: a "turn straight" whose ref shares a route number with the
  step before is a "new name", folded silently with its rename kept (CA 1 from Crossover Drive
  onto Park Presidio Bypass Drive in San Francisco, where Google says "Stay on CA-1 N" and has
  no step). Any other "turn straight" stays a spoken STRAIGHT, and a ferry stays a ferry.
  `SameRouteStraightTest`.
- `RouteGeometry.joinReclass`: a "turn" that is slight or straight, right after a ramp or a fork,
  onto the route number the ramp's sign named (whole words: "I 5" is not "I 580") or onto a
  numbered road OSRM classes as motorway, is a "merge". OSRM labels some freeway connectors'
  ends by angle alone, and a connector joining from the left was said "Turn slight left onto"
  the freeway, twice. As a merge it folds into the exit (`foldSameRoadMerges`), Google's one
  line ("take the exit to merge onto"). A left or right turn off a ramp stays a turn. On 60
  captured Google lines (`NamingStudyTest.replayCapturedLines`) no step changed.
  `RampJoinMergeTest`.
- `RouteGeometry.bentRenames`: a CONTINUE onto a road with another name, where the line turns
  `RENAME_TURN_DEG` (60) degrees or more within 10 m of the step (`StepAudit.bendAt`), is a turn,
  "Turn left onto 2nd Street" (sharp from 135). OSRM reads a rename's modifier at the node, so a
  street that turns a corner into another came out "straight" or "slight" and went unsaid. A
  road that keeps its name round a bend, or changes it and curves 30 m on, stays silent. On the
  54 stored Google lines it adds the Davis corner Google words "Turn left onto 2nd St" and, on
  OSRM's own route, a left from one street onto another in Boston, and nothing else. A rename at a
  node no other road meets, whichever way it runs (`intersections[0]` with bearings and nothing
  but the ways in and out, `junctionRoads`), stays a rename however the line bends: the road only
  bends there, and Google writes "X turns slightly left and becomes Y" with no turn. A node with
  no bearings, or a step after an unnamed one (a ramp's end), keeps the turn. Dial
  `renameCurveOnly`. `RenameCornerTest`.
- The map matcher's car steps onto a road of another name (`ValhallaRouter.carRenameBend`), read
  the same way: a slight bend (types 9 and 16) under `renameSlightMaxDeg` (`CURVE_QUIET_DEG`, 45)
  by its `bearing_before` and `bearing_after`, where no road the car may enter goes on ahead
  (`NameCheck.rivalAhead` false, the same test as `carSlight`), is a rename, Google's "Continue
  onto X" (dial `renameSlightQuiet`). A turn (types 10, 11, 14 and 15) where no other road for
  cars meets the path, whichever way it runs, at its node or at any node within `ROADS_NEAR_M`
  (20 m) before or after it (`NameCheck.roadsAt` empty: `driveability` other than `none`), is a
  rename too (dial `renameCurveOnly`): a name can change a few meters past the crossing. Both
  apply only from a step that names its road: a ramp's unnamed end keeps its turn. A node that cannot be read keeps the turn.
  `RenameBendTest`.
- `RouteGeometry.curveSaid`: a "continue" with a slight modifier where the street only curves is
  made a "new name", folded silently into the step before with its rename kept. OSRM's car
  profile counts names that differ only by a compass word as one name (its suffix list), so at a
  junction it does not call obvious, a street that bends as it goes from "West" to "East" is a
  "continue slight left", which read "Bear slight left onto East ..." where Google's directions
  have no step. Where a road goes on straight Google says "Slight left to stay on" the street,
  and the step stays. 45 covers OSRM's slight (20 to 40 degrees at its junction angle) and
  stays under `RENAME_TURN_DEG`. 60 is `RENAME_TURN_DEG`, under which Vela does not read a bend
  as a turn, so a driver may take such a road for the street. 1.8 (`RIVAL_RATIO`) sits under
  OSRM's own ratio for telling one turn from another (`DISTINCTION_RATIO`, 2): a fork whose
  branches bend about alike (45 degrees left, 60 right) is a choice, and a 30 degree curve with
  a road 60 degrees the other way is the street's curve. A "continue" said left or right, and every other step
  type, is left alone. The map matcher's car steps take the same tests (`carSlight`, above). The open router's routes for the 46 stored Google lines have six such
  junctions, each with another way on (a road 0 to 45 degrees off straight on, or that fork, in
  Chicago), so no step there changes (`NamingStudyTest.replayCapturedLines` lists them).
  `StreetCurveTest`. All of these must hold:
  - The road before and after is one (`sameStreet`): the same name apart from one compass word
    at its start or end (North, South, East, West, the four between, or their letters, with or
    without a period) in a name of three words or more, street words compared in short form
    (`streetCore`), or a route number both refs carry. "North Street" and "South Street" are
    two streets.
  - The line turns less than `CURVE_QUIET_DEG` (45) degrees within 10 m of the step, read as
    `bentRenames` reads it (`StepAudit.bendAt`).
  - No road the car may enter leaves the junction within `RIVAL_AHEAD_DEG` (55) degrees of
    straight on, nor within `RIVAL_RATIO` (1.8) times the route's own angle off straight on there
    (`rivalAhead`, from OSRM's `intersections[0]`: `bearings`, `in`, `out`, and `entry` false
    for a road the car may not take). A junction with no bearings keeps the step.
  - No lane that is not the route's goes straight on (`continueHasGenuineFork`).
- A ferry leg says the language's `ferry()` phrase ("Take the ferry") with a straight arrow: an
  OSRM step with mode `ferry` (foot) or the intersection class `ferry` (bicycle, where the mode
  is `pushing bike`), and Valhalla's ferry entry (type 28). Leaving the ferry is a continue.
  `FerryStepTest`.

`RouteGeometry.rampTurns`, all three routers. A turn whose road has no name or ref, followed
within `RAMP_TURN_MAX_M` (600 m) by a merge onto a named road, is the turn onto that road's
on-ramp. It takes the language's ramp phrase toward the merge's ref or name ("Take the ramp on
the left toward I 80"). Type, arrow and lanes are unchanged.

`RouteGeometry.stayOnForks`, all three routers, after the passes below, then again on
LineNamer's steps and on the stitched hybrid (`HybridRoute.stitch`), where a stretch's first
step follows a step of the open router's. A step that already says "stay on" is left alone, so a
second run changes nothing. The road the car is on is the end of the step before (its last
rename).

- A fork or keep whose sign's first route (`NavStrings.signParts`, `routeKey`: I, US or a state
  or provincial route and its number, however written) is that road, with the same words after
  the number (`routeKeyWithRest`: "I 80 West" is I 80, "I 80 Business" is not), says so: "Keep
  left to stay on I 80 West" (`NavStrings.stayOn`). Read as "toward" the same road it sounded like
  a road to join. A fork toward the business route of the road being driven keeps its sign
  (`ForkRouteNamesTest`). Only the instruction changes; the no-street form keeps "Keep left".
- A fork or keep with no sign, said "Keep right onto" the road the car is on (`stayOnKeep`),
  says "Keep right to stay on" it. LineNamer's link off a freeway and back onto it, and a
  router's fork with no sign, read as joining the road being driven. Only the language's plain
  fork line onto the step's road is rewritten; the type and the no-street form stay.
- A ramp onto that road (`stayOnRamp`) is the road leaving its own through lanes by a ramp. Said
  as a ramp ("Take the ramp on the left onto I 80") it named the road being driven as one to
  join. A nameless ramp enters the road of the merge `consolidateExits` folded into it. A sign
  toward places only, or with another route first, keeps the ramp. The step becomes a KEEP_LEFT
  or KEEP_RIGHT, "Keep left to stay on I 80", with "Keep left" as its no-street form. A keep is
  the type the Google parser gives a "KEEP" step and LineNamer a link off a highway and back
  onto it; it sends the car screen a keep instead of an on-ramp, and its lanes follow the fork
  rule (none said when more than half the lanes take it). Arrow, voice timing and placement are
  the same for ramps and keeps. The route said is the sign's first route when there is one, else
  the ramp's road, with the direction either gives ("I 80 West", "I 80 W"). A numbered exit
  keeps its type and number: "Take exit 52 to stay on I 80".

Whether the road a step enters is the car's (`enteredSame`): the road entered is the one the
step's line names, its road; a step with no road enters no known road. Its ref is not read on
its own. By route number when both have one, the same route with the same words after the
number (`routeKeyWithRest`: "I-80" and "I 80 West" are I 80; "I 80 Business", "I 80 BUS" and
"I 80 Frontage Road" are not), and the step's ref is said when it is that route;
else by name, case and punctuation aside, and the name is said whole. Only the road the step
itself enters counts: an exit off the road and a later ramp back onto it keep their words.
`ForkRouteNamesTest`,
`HybridRouteTest.aStretchThatStartsWithARampOntoTheRoadTheCarIsOnSaysToStayOnIt`,
`LineNamerTest.aLinkBackOntoTheSameHighwayIsAKeep`.

English only; a language without `stayOn` keeps its text, and its ramps their type.

`RouteGeometry.exitTowardNext`, all three routers and the hybrid, last. An exit, ramp, fork or
keep whose sign names both directions of one route ("Take exit 4A toward I 5 North, I 5 South:
Redding, Los Angeles") takes the sign of the next step when that step is a ramp, fork or keep
within `BOTH_WAYS_FORK_M` (2 km) naming one direction of the same route ("toward I 5 North:
Redding"). The card, the step list, the "Then" line and the voice then name the way the route
goes, as Google's do. A language without a sign marker (`NavStrings.signDestination`) keeps its
text.

On the stitched hybrid only, before that (`HybridRoute.stitch`), `RouteGeometry.foldSignedForks`
folds a fork that only follows the exit's own sign into the exit, as Google's steps do, where
Google's own steps have none within `GOOGLE_SILENT_M` (300 m) of the fork (`Route.stepPoints`,
the point of every step in Google's reply, `DirectionsParser.stepPoints`). The signs alone do not
tell such a fork from a ramp split Google says ("use the middle lane to take the ... ramp"), so
a route with no Google steps (OSRM, Valhalla, the on-phone router) keeps every fork, and so does
one where Google has a step near it. The fork: an exit, ramp, fork or keep
signed toward one direction of a route ("toward I 5 South: Stockton, Pocket Rd"), then a fork or
keep `EXIT_COMPLEX_GAP_M` (500 m) to `BOTH_WAYS_FORK_M` (2 km) on, signed toward that route the
same way and naming nothing the exit's sign did not ("Keep left toward I 5 South: Stockton"). The
fork's length, time and renames go to the exit, with a rename onto the fork's road where it
differs, so the steps still tile the line. Said on its own, such a fork got far and near lines
of its own where Google's steps have none. The fork stays when it is a choice: its sign names
places only (one of the exit's places, which Google's steps name too), a route the exit did not
name or named without that direction or both ways, not every route the exit named (it picks
between them), a place the exit did not name, or it has an exit number or says "stay on". One
under 500 m on stays too: it rides on the exit's line, and its lanes narrow the exit's
(`lanesToNextFork`). `ForkRouteNamesTest`,
`HybridRouteTest.aForkThatFollowsTheExitsSignFoldsOnlyWhereGooglesStepsHaveNone`.

`RouteGeometry.foldTurnLanes`, all three routers, and the hybrid's steps against Google's line.
A turn lane mapped as its own way
splits one turn in two: an unnamed slight turn where the lane leaves the road, then the turn
onto the street the same way ("Turn slight right, then turn slight right onto" a street, for one
right turn at a divided corner). A slip lane that joins the street going straight (a STRAIGHT
or CONTINUE second step) is the same turn: on the stored lines, Davis's "Turn right onto Mace
Blvd" and one in Tel Aviv. The pair becomes one TURN_LEFT or TURN_RIGHT at the first
step's place, onto the second step's road, with both lengths and times, the first step's lanes
and lights, and the second's renames moved by the first's length. Only when the first step runs
at most `TURN_LANE_MAX_M` (120 m), bends the line at most `TURN_LANE_PEEL_DEG` (45) degrees
(the 30 m before it against the lane; any angle for a slip lane, which holds the whole turn),
and the line turns `TURN_LANE_MIN_DEG` (60) to `TURN_LANE_MAX_DEG` (135) degrees across both.
A turn into a nameless way (a driveway or a parking lot) through a median's turn pocket folds
too, to a plain "Turn left" or "Turn right", when the pocket runs at most
`TURN_LANE_POCKET_MAX_M` (90 m) and bends the line at most `TURN_LANE_POCKET_PEEL_DEG` (25)
degrees; a nameless way joined straight on never folds. The open map draws such a pocket as its
own way, which made one left into a lot "Turn slight left", then "Turn left". On the 39 stored Google lines it folds three
pairs, each a turn lane on the map: a 29 m connector off a dual carriageway, a left-turn lane
mapped beside a one-way street, and a dual carriageway's approach to a junction
(`NamingStudyTest.turnLanesOnCapturedLines`, and `replayCapturedLines` lists them). Every folded
turn agrees with the line in `StepAudit`, and the simulated drives flag nothing new.
`TurnLaneFoldTest`.

A curving connector splits a turn in two the other way (`splitTurn`): an unnamed first step that
leaves the road straight ("Continue"), or a turn onto the connector (unnamed, or named as the
next step's road), then the turn or straight onto the street. Russell Boulevard into B Street on
a Davis fixture came out as "Continue" and "Continue onto B Street", or as "Turn right onto B
Street" twice 48 m apart, where Google says it once. The pair becomes one turn onto the street
at the second step's place, where the street begins; the step before runs on over the
connector. The same limits hold (first step at most 120 m and bending the line at most 45
degrees, 60 to 135 across both), the way out is read 30 to 60 m past the second step because
it can start mid-curve, and a turn the steps name must be to the line's side. On the stored
Google lines it folds two pairs (San Francisco's 11th Street, Tokyo's 浅草通り), each a turn
whose second half went unannounced, and the audit and simulated drives flag nothing new.

#### Steps on the line

`StepFit.fit` runs on every driving route with real steps, from every source, as the last step
before the parking-lot wording (`GoogleMapsDataSource.onLine`, from `directions` and
`nameRoute`; not on a GPX track ride). It checks each TURN or SHARP left or right where
`NavEngine.placeSteps` puts it (the same placement the engine counts from), by the line's turn
there: its heading over the `LEG_M` (12 m) after a point against the 12 m before.
`StepAudit.bendAt` reads 8 to 40 m out and sees a corner from 40 m away, so it is not used here.

- The line turns the step's way by `TURN_DEG` (30) or more within `OK_M` (20 m): kept.
- Else it moves onto the nearest point within `MOVE_M` (75 m) that turns its way, between the
  steps either side of it, with no other step within `CLAIM_M` (20 m), at the turn's strongest
  point within 6 m. The meters between go to or from the step before it.
- Else, naming no road or ref, it is dropped and its meters and seconds go to the step before,
  unless the line turns its way over `GENTLE_LEG_M` (25 m) either side within `OK_M`: a ramp's
  gentle curve is a turn too. A turn that names a road is kept. A bare turn a moved turn has
  passed is dropped. A turn may move past bare turns that are off their bend too, never past
  one on its bend or one that names a road.
- A bare turn that would be dropped, where the line turns the other way by `FLIP_DEG` (60, dial
  `fitFlipDeg`) or more within `OK_M`, takes the line's side instead, at that corner's strongest
  point (sharp from `RouteGeometry.SHARP_TURN_DEG`), unless a step other than a silent continue
  is said within `CLAIM_M` of it or a turn its way within `OK_M` plus 2 m. It is decided after
  every move, so a turn that moved onto the corner keeps it. A turn whose side was wrong would
  otherwise leave a real corner with no step; a gentle curve's phantom turn is still dropped.
  On the 46 stored Google lines and the recorded drives it changes nothing; on a captured Davis
  line it gives back a left at a 93 degree corner that the match had as a right.
- Two such turns within `JOG_M` (15 m), neither naming a road, whose headings `JOG_SIDE_M`
  (25 m) before the first and after the second are within `JOG_STRAIGHT_DEG` (30) are dropped
  together.
- A turn naming no road, followed within `ONTO_M` (60 m) by a STRAIGHT or CONTINUE onto a named
  road, takes that road (`osrmPhrase("turn", ...)`, "Turn right onto Elm Street") and the
  continue's length, time and renames.
- Turns within `END_M` (40 m) of either end are left alone, and the first step of every leg.

A match through a parking lot hops between aisles and can put a pair of turns a meter apart 30
to 60 m from the corners the line turns at, where it runs straight; the pass leaves one turn on
each corner. `Route.made` gains `fit=m<moved>d<dropped>j<jogs>o<onto>` (and `f<flipped>`) when it
changed anything, and `VelaDirections` logs the counts. `StepFitTest`;
`StepFitStudyTest.tripsThroughStepFit -DvelaTrips=<folder>` runs recorded trips through it and
prints counts and step types only; `NamingStudyTest.replayCapturedLines` prints what it changes
on the stored lines (`-DvelaOne` lists the steps before and after). On the 46 stored Google lines
it changes 6 routes: five turns placed 29 to 44 m short of their corner move onto it (Denver
twice, Houston, Tel Aviv, Tokyo), and one bare left in Prague where the line runs straight
(`StepAudit`'s one "no bend") is dropped; turns off their bend go from 10 to 4.

#### Checking a trip

Every hybrid logs its stretch sources and `steps vs line: N turns, N agree, ...` under
`VelaDirections`. `StepAudit` looks up each left or right where the step lengths put it and
expects the line to bend that way within 40 m, and expects a step within 60 m of every bend of
60 degrees or more. `adb shell setprop log.tag.VelaSteps DEBUG` adds the step list with each
step's source. `log.tag.VelaCapture DEBUG` logs Google's line for a trip. Captured lines live in
`core/src/test/resources/google_lines/`, and `NamingStudyTest.replayCapturedLines` rebuilds and
checks the route from each.

Twenty lines outside the US are in `google_lines/world`, each with Google's exits and step names
and every step's words and point (`google.steps`): Dublin, Sydney, Auckland, Mumbai, two in
Johannesburg, the M25 and Birmingham with left-hand traffic; Berlin, Munich, Lyon, Paris,
Amsterdam, Madrid, Rome, Toronto, Mexico City, Sao Paulo, Stockholm and Warsaw. They run between
airports, stations and city centers. `WorldLinesTest.captureWorldLines` (`-DvelaCapture=<folder>`)
asks for them the way the app does. Google gives no driving route in South Korea, so a trip in
Seoul is the open router's alone.

`WorldDrivesTest` (`-DvelaWorld=1`) runs those lines and the older ones outside the US through
`GoogleMapsDataSource.directions`, with Google's reply rebuilt from the capture and the open
services asked live, one request a second, their answers kept (`-DvelaWorldCache`). Then
`StepAudit`, the turn card's shields, and a simulated drive (`DemoTrace`, `NavReplay` with quiet
corners) in English and in the country's language where a `NavStrings` table has it, every line
printed as written and as spoken, with the phone's region set to the country. It fails on
Interstate wording outside the US, on miles or feet where the signs are metric and the reverse, on
feet or a numbered exit said on a UK phone, and on a roundabout drawn going round the wrong way
for the side of the road. It lists where the steps differ from Google's: a roundabout exit
counted differently, a turn the other way, a step missing, an exit without its number, Google's
"junction" wording, a street named differently. `WorldRulesTest` holds the country rules that need
no network: shields, units, roundabout direction and English route numbers abroad.

### 4.3 Avoids, walking and cycling

#### Avoids

`RoutingPrefs.avoidTolls`, `avoidHighways` and `avoidFerries` mirror the chooser's sticky
toggles and are seeded in `VelaApp`. Every fetch carries them, including the ones `NavSession`
makes for itself (reroute, recheck, changed stops, `nameRoute`), so a reroute cannot route back
through what the plan avoided. They apply to DRIVE.

- Google honors them through the pb (3.4), and its route is the avoiding one. The avoid counts
  as honored only when the pb template carries the feature block (`DirectionsPb.avoidSupported`).
- The public OSRM rejects `exclude=` for every value. `OSRM_SUPPORTS_EXCLUDE` is false and the
  parameter is never sent. With an avoid on, the open router's routes are not offered as
  alternates.
- Google answers but neither a hybrid nor a via-snap could be built on a divergent course:
  Google's own routes go out as `GOOGLE_ABBREVIATED`.
- Google silent and a region installed: the on-device router is tried for
  `AVOID_ONDEVICE_TIMEOUT_MS` (4 s). The attempt runs on an unstructured scope so the timeout
  can abandon the search.
- Google silent and no route on the phone in time: the FOSSGIS Valhalla car route with
  `use_tolls`, `use_highways` and `use_ferry` at 0 (`ValhallaRouter.driveRouteAvoiding`), within
  the same 4 s. Those are preferences, so the route is kept only when the trip summary's
  `has_toll`, `has_highway` and `has_ferry` are false for what was asked. Start and end only:
  a trip with stops does not take this path. On a reroute it is asked from the car's course
  (`heading`, as above) and weighed as one router's answer alone (`alone`).
- The on-device car profile takes `avoid_toll`, `avoid_motorway` and `avoid_ferries` as dynamic
  routing.xml parameters. `avoid_highway` there belongs to the horse-riding profile and does
  nothing for a car.
- Nothing honored the avoid: the normal route is tagged `avoidNotHonored`. The chooser shows the
  note only when every route carries it.
- No-toll option (`TollOption`, on by default). For a drive with the Avoid tolls chip off and no
  link plan, the chooser asks once more for the same trip with tolls avoided
  (`MapViewModel.offerNoTollRoute`), after the first routes are on screen. Google's reply marks a
  tolled route itself (`advisories`, 3.4) but names no way round, and its avoid flag changes the
  route only when the fastest one uses a toll road, so `TollCompare.plan` reads the answer. An
  avoiding route Google still marks as tolled could not avoid them and says nothing. The avoiding route running the same way as the fastest
  (`SavedRoutes.sameWay`, both ways) says nothing. Otherwise the fastest row says "May have tolls"
  (`Route.tolls`) and the avoiding row says "No tolls": an existing row when one runs the same way,
  else the avoiding route added at the END of the list, since other lists index into it, and the
  flock counts run again. A route set that changed while the request ran is left alone. An
  avoiding route tagged `avoidNotHonored` says nothing. A drive started on the "No tolls" row
  avoids tolls in its own reroutes and rechecks (`RoutingPrefs.tripAvoidsTolls`), as "Avoid tolls
  this trip" does, so a recheck never offers the tolled route back as faster. The open route's
  summary in the chooser carries its toll note too ("Fastest · via I-80 · May have tolls"), as
  Google's card does. The
  switch is in Settings > Navigation and in the list of Google uses under Settings > Privacy
  (`NoTollRouteRow`, 12).
- Toll prices (`Tolls`, `routeTollText`): a route on a road in the toll file shows "Toll about $A
  to $B + $C fee" in place of "May have tolls". Google's reply gives no toll price. The file
  (`tolls.json`, the table in 7.1) holds each road's OpenStreetMap lines in the direction of traffic and
  its rate periods: Highway 407 ETR, and the A-25 and A-30 toll bridges in Quebec. A `distance`
  road is priced by the kilometer, with the cheapest and dearest of its zones' rates for the
  direction, the kind of day and the time band, since the 407's zone boundaries are not in
  OpenStreetMap (its exits carry only numbers). A `crossing` road, a toll bridge, costs the same
  for each run however long it is: its bands hold cents per crossing.
  `Road.runs` samples the route every 50 m and counts a sample on the road when a piece of it
  going the same way (within 60 degrees) is within 25 m; the pieces are filed in a 0.01 degree
  grid. A run holds across a gap of 300 m and counts from 1 km, so an overpass is not a trip, and
  goes east or west by its ends. Each run is priced at the time the route reaches it (the leaving
  time plus its share of the route's time, in the road's own time zone) from the period in force
  that day, plus
  the period's trip toll, with its per-trip fee for a driver without a transponder beside it. A
  trip on a day no period covers gives the road no price. Before the day's first band is the
  overnight band. Saturday and Sunday are the weekend; a weekday holiday is priced as a weekday.
  A range under 25 cents or 5 percent reads "Toll about $B". "I have a toll transponder"
  (`TollTransponder`, off by default) drops the fee. The leaving time is now, the "Depart at"
  time, or the "Arrive by" time less the route's time (`DepartPick.timed`), and never before now.
  The toll is worked out off the main thread once per route, file and picked time
  (`TollFile.generation`, a `StateFlow`: a worker loads the file, and snapshot state first made
  there throws in a composition already under way). `routeTollPriced` reads the picked time
  (`DepartPick`, snapshot state) on the main thread for the same reason.
- The toll file: `{version, generated, note, roads: [...]}`, a road `{id, name, currency, zone,
  box: [S,W,N,E], kind, lines_source, lines, periods}` with `kind` `distance` or `crossing` and
  `currency` `CAD` (a road of another kind or currency is left out), and a period `{effective,
  valid_until, source, trip_cents, fee_cents, bands}`, bands keyed `east`, `west` or `any`, then
  `weekday` or `weekend`, as `[start minute, least cents/km, most cents/km]` (cents per crossing
  on a `crossing` road). A route is checked against a road only when one of its points is in the
  road's box, so a bridge's box reaches a few km past it. `scripts/build-tolls.py` builds
  it from `tools/tolls/roads.json`. A road with `fetch` has its rates read from its source page,
  and the run that reads it ends the period it shows `VOUCH_DAYS` (60) days later (or 60 days
  after its effective date when that is later); a period whose end is more than `RENEW_DAYS` (30)
  away and whose rates are unchanged is kept as it was, so a quiet week publishes nothing. A chart
  with a later effective date is a period of its own and ends the earlier one the day before. A
  page the script cannot read exits 1 (a red run: the parser needs fixing); no answer exits 3 and
  the published file stays. So a source that stops answering leaves no price after 60 days, never
  an old one. A road without `fetch` keeps the periods written for it. The 407 is read from
  `407etr.com/en/rate-chart-light`: four tables of 12 zones (westbound and eastbound tabs, each
  weekdays then weekends), the effective date, the $1 trip toll and the $5.30 camera charge. Its
  lines are the 477 mainline ways tagged `ref=407 ETR`, `toll=yes`, `oneway=yes` (queried
  2026-10-31). The A-25 and A-30 publish their grids as PDFs, so their periods are written in
  `roads.json` by hand, each with its source and its last day. A car (category B, under 230 cm)
  pays per crossing, both ways. A-25, Olivier-Charbonneau bridge, grid from 1 June 2026: $4.20 on
  a working day from 6:01 to 9:00 and from 15:01 to 18:00, $3.36 at other times, plus $6.50 for
  each crossing by a car with no account; the grids change each 1 June, so the period ends
  2027-05-31. A-30, St. Lawrence bridge, rates in force from 28 February 2026 to 31 January 2027:
  $4.40 at all hours, paid at the booth, no fee. Their lines are the ways tagged `toll=yes` and
  `bridge=yes` (queried 2026-11-23), the bridge only, so a route that joins the motorway past the
  river pays nothing. The A-25 grid prices a holiday as a weekend day; Vela prices a weekday
  holiday as a weekday. `TollFile` loads the newer of the bundled copy and the one downloaded
  from the `tolls` release, and loads a download before keeping it.
- Toll warning (`TollWarning`, off by default, issue #909). Start in either chooser goes through
  `tollCheckedStart`. It asks first when `TollWarning.shouldAsk` holds: the setting is on, the
  trip is a drive, the Avoid tolls chip is off, and the active route has `Route.tolls`
  `MAY_HAVE_TOLLS` or a price from the toll file (`routeTollText`). The `VelaDialog` title is "This
  route has tolls" with the price under it, or "This route may have tolls" when there is no price.
  "Avoid tolls this trip" is `MapViewModel.avoidTollsThisTrip`: the chip shows on
  (`MapUiState.avoidTollsTrip`), the trip is planned again and the chooser stays open, and the
  saved `avoid_tolls` pref is not written. `NavController.startNav` hands the choice to the drive
  as `RoutingPrefs.tripAvoidTolls`, which the drive's fetches read through
  `RoutingPrefs.avoidTollsNow`; `NavSession.stop` clears it, a drive resumed after the process is
  killed restores it from `trip_avoid_tolls`, and the next trip the chooser plans opens on the
  saved pref. Tapping the chip while the trip's choice is on turns it off; tapping it on saves it
  as before. Continue starts the drive through the usual location and notification gates. "Don't
  ask again" turns the setting off, whichever button is pressed. Its row is one focus stop whose
  ring encloses the box and the words. The place sheet's one-tap Start
  and a link set to start a drive ask too: once the route is in, MapScreen decides on the live
  state, Google's own toll note included, with the price worked out (`routeTollPriced`), and
  either starts or sets `TollWarning.askNow`, which makes the chooser's gate show the question;
  with no gate drawn within 1.5 s the drive starts. A Start tapped or directions closed
  meanwhile drops the pending start. The re-plan from here that a chooser Start sets off does not ask again
  (`autoStartAsksTolls`). A route with neither a note nor a price starts without asking: a toll
  Google does not mark, such as a charge zone. Android Auto starts
  without asking.

#### Walking

`walkRoutes` handles a walk without stops. Google is asked once, on planning fetches only, and
waited for `WALK_GOOGLE_WAIT_MS` (6 s). Its walk is offered, first, when it is at least
`WALK_GOOGLE_SHORTER` (15%) shorter than the open walk or the open router gave nothing, and
`LineNamer` can name it within `WALK_NAME_WAIT_MS` (8 s). It is never snapped: a foot route
forced through points on Google's line doubles back at each one (20 to 120% longer on Davis and
Sacramento walks). There is no traffic row for walking. The `walk:` line gives both lengths and
whether Google's walk was named, in logcat `VelaWalk` and as a `K` note on the trip.

The open walk is made readable before it is offered, on planning fetches and reroutes alike
(`WalkSteps.tidy`). Where sidewalks and crossings are mapped as ways of their own, the open router
walks them and has no street name for them: every turn is bare, and a crossing between two
sidewalks is two turns a few meters apart ("Turn right, then turn left").

- Named from the tiles (switch `walkOpenNamed`): a walk of plain steps with a bare turn or
  departure is named by `LineNamer` on foot, as Google's walk is, from the tiles along it, fetched
  on an unstructured scope within `walkOpenNameMs` (3 s) when planned and
  `walkOpenNameUrgentMs` (1.5 s) on a reroute. A sidewalk within 25 m of its street takes the
  street's name. The named steps replace the router's only when they name more of the departure
  and the turns. A walk with a ferry, a roundabout or a U-turn keeps the router's steps.
- Crossings folded (switch `walkJogs`): a turn followed within `walkJogM` (25 m, a four-lane
  street between its sidewalks) by another is one movement (`TrackRide.withoutJogs`, a GPX ride's
  rule with its 15 m): within 30 degrees of the way it began it is no turn, else one turn onto the
  second's road. A turn within 15 m of the arrival is dropped.
- The route's `made` says `walkNamed` and `walkJogs=<steps folded>`, and the `walk:` line the
  open walk's steps before and after.

A walk is planned from where the phone was before Start, often a corner or two from where the
walker is by then. Its first fix passes the turns the walker already stands past without a word
(switch `walkStartPass`, `NavEngine.passedAtStart`): the fix is looked for along the first
`walkStartPassM` (100 m) of the line, inside the walking corridor (4.6), and a turn counts as
passed when the fix is at least `walkStartPassMinM` (5 m) beyond it, so a walker at a corner is
still told to turn there. Without it the engine said the line at the turn for a corner behind
the walker. A `start:` note on the trip says how many turns were passed.

#### Cycling

`RoutingPrefs.bikeSafe` is on by default. `bikeSafeRoutes` tries the on-device bicycle profile
when a region is installed (`BIKE_ONDEVICE_TIMEOUT_MS` 6 s, `BIKE_ONDEVICE_URGENT_MS` 3 s),
then Valhalla `route` with `costing: bicycle`, `use_roads` 0.1, `use_hills` 0.5 and
`bicycle_type` Hybrid, two tries on a planning request (`valhallaTries`, 11) and one on a
reroute. Valhalla maneuver types map into the OSRM grammar (`osrmGrammar`) and are
phrased by `osrmPhrase`, so voice, banner and step list match every other route. These routes
carry no Google traffic. With the setting off, or when neither answers, `routed-bike` runs
through the driving chain without the hybrid.

#### Riding a GPX track

```
PIECE_M            5_000   track matched per trace_route request
SEAM_SEARCH_M        400   a piece ends at the straightest point within this of PIECE_M
SEAM_TURN_DEG         40   a seam that turns more than this keeps the next piece's departure as a turn
END_M                300   a bicycle request ends at the track within this of its last point
THIN_M                 5   track points closer than this are dropped before matching
SPEED_MS             4.2   riding speed (m/s) for a piece matched on foot, named from its bends, or bare
WINDOW_PAD_M         150   where the bicycle match leaves the track, the track this far either side is matched on foot
MATCH_TIMEOUT_MS  10_000   one match request's time limit; never retried
PIECES_AT_ONCE         3   pieces matched at once
REV_M                 20   the match turns back where the points this far before and after...
SPUR_GAP_M            15   ...are within this of each other
SPUR_MAX_M           400   an out-and-back is cut no longer than this each way
UTURN_TRACK_DEG      135   a turn-back is the track's own where the track turns this much...
UTURN_NEAR_M          40   ...within this of it
JOG_M                 15   a turn followed by another within this is one movement
JOG_STRAIGHT_DEG      30   a jog ending within this of its starting heading is no turn
JOG_SIDE_M            25   the heading before and after a jog is taken over this much line
LEAVE_FIXES            3   fixes in a row off the line before the route is left (TrackGuide)
REJOIN_FIXES           2   fixes in a row on the line before a left route is followed again
```

- A GPX file reaches Vela by a VIEW or SEND intent typed `application/gpx+xml` or
  `application/gpx` (content and file URIs), or a VIEW typed `application/octet-stream` whose
  content URI path ends in `.gpx`: file managers often label a `.gpx` that way, and the path
  keeps Vela off the chooser for every other binary file. `MainActivity.gpxUri` checks the
  resolved type, so shared text still goes to the link parser. A file over 20 MB
  (`GPX_MAX_BYTES`) is not read. The file is read on the IO thread and parsed off the main
  thread. `GpxTrack.parse` takes the `trkpt` points, or the `rtept` points when there is no
  track.
  `MapViewModel.openGpxFile` starts `TrackRide` and opens a bicycle trip from the track's first
  point ("Start of <name>") to its last point ("End of <name>"). Start begins the drive on the
  track from wherever the phone is: `startNav` skips its plan-from-here step (`START_FROM_ME_M`)
  for a track route.
- `TrackRide` lives in the process and is not saved. It holds one track at a time, until the
  drive ends (`NavController.stopNav`) or the trip is closed without one (`clearRoute`):
  `TrackRide.clear` then unloads it, so a later bike trip to the same place is routed as usual.
- On the first route request the track is matched piece by piece. Each piece goes to
  `ValhallaRouter.match` with `costing: bicycle` and `ignore_oneways` (the rider's own line rides
  a one-way street either way; obeying it, the matcher loops around the block and the match is
  refused). Where the bicycle match still leaves the track (`ValhallaRouter.offLine`, measured
  again after `withoutSpurs`; on bicycle costing a park path closed to bikes is detoured around
  the block), the track from `WINDOW_PAD_M` before to `WINDOW_PAD_M` after is matched with
  `pedestrian` costing, and that window is spliced in (`slice`, then `join`) when it leaves the
  track less. A piece the bicycle match fails is matched on foot whole. A piece both refuse is
  named by `LineNamer` in strict mode from the map tiles along it (turns from its bends); only
  when that fails too does it keep the track's line with a departure and an arrival.
- The pieces go out at once, as a driving route's stretches do (4.2), but at most
  `PIECES_AT_ONCE` at a time, so a long track is no bigger a burst on the FOSSGIS server (fair
  use) than an ordinary drive; a piece's walked windows follow its own match. Each match is 2
  requests (`trace_route` and `trace_attributes`, sent together) and is never retried; a match
  that fails waits for its `trace_attributes` to end (`settleOnFailure`) before the pedestrian
  one is sent, so a piece never has more than 2 in flight. A 12 km
  track is 3 pieces, 6 requests, plus 2 per walked window, and is matched once per app session:
  a track drive makes no rechecks. The route's `made` is
  `track matched M/N walked W bends B/N`.
- The matcher turns back where the track does not, around a divided road's median (a U-turn
  step, or two turns a few meters apart). `withoutSpurs` finds each such turn-back
  (`phantomTurnBacks`: the points `REV_M` before and after it within `SPUR_GAP_M`, and the track
  turning less than `UTURN_TRACK_DEG` within `UTURN_NEAR_M`), follows the line both ways while the
  sides stay within `SPUR_GAP_M` (at most `SPUR_MAX_M`), cuts that stretch, and puts the steps
  inside it as the one net turn, or none within `JOG_STRAIGHT_DEG` of straight on.
- A track drive's prompts are a cyclist's (`NavEngine.update` `trackRide`): the approach bands
  keep their 35 s and 10 s but with floors of `TRACK_FAR_MIN_M` (150 m) and `TRACK_NEAR_MIN_M`
  (50 m) in place of 400 m and 150 m, and turns are said together within `TRACK_CHAIN_M` (60 m)
  in place of `CHAIN_M` (130 m), and a turn further on is never said early as "then" for being
  due at once (`dueNext`): it is said on its own line with its distance. With a car's floors at riding speed, nearly every turn's first
  line was due the moment the turn before it was made, so it was said as "then". A walk takes
  the same distances (4.6, Guidance). Other bike routes keep a car's.
- After the pieces are joined, `withoutJogs` takes each turn followed within `JOG_M` by another
  as one movement, by the heading `JOG_SIDE_M` before the first and after the second. Within
  `JOG_STRAIGHT_DEG` of straight on both steps are dropped (a sidewalk jog across a road); else
  they become one turn onto the second's road. A TURN or SHARP step whose line heading
  `JOG_SIDE_M` before and after it differs by less than `JOG_STRAIGHT_DEG` is dropped: a short way
  drawn at an angle (a bridge) kinks the matched line, and the matcher says "Turn left" on a
  straight road. Slight turns, forks and keeps stay. A turn within `JOG_M` of the arrival is dropped.
  Without it a crossing read as "Turn right, then
  turn left" and "Turn left, then turn right" several times in a row.
  A piece matched with pedestrian costing or named from its bends is re-timed at `SPEED_MS`
  (`ridden`); a bicycle match keeps Valhalla's bicycle times. `TrackRide.join` joins the pieces:
  each piece's arrival is dropped, and the next piece's departure is folded into the step before
  it, or kept as a turn when the line turns more than `SEAM_TURN_DEG` at the seam.
- The steps the track makes itself (a turn at a seam, a bare piece's start and end) are phrased
  by `NavStrings.phrase`, so they are in the directions language like every other step.
- `GoogleMapsDataSource.directions` asks `TrackRide.routeFor` first for every bicycle request.
  It answers a request with no stops that ends within `END_M` of the track's end, from wherever
  it is asked, with the whole matched track. Vela never routes to the track.
- A drive on a track route (`TrackRide.isTrack`) is never off route in the rerouting sense.
  `NavSession` ignores the engine's `RerouteNeeded` and publishes `offRoute = false`, so no
  "Rerouting" shows on the phone or the car, and it skips the periodic recheck. `reroute`
  returns before the fetch, the chime, the voice and the buzz for its other callers (resume,
  a skipped stop). Guidance starts or resumes when the rider reaches the line, since the
  engine re-acquires progress ahead.
- `TrackGuide` keeps where the rider stands, fed on every fix whether it is inside the off-route
  corridor. A track drive has no opener at Start. The fix the route starts on (the first fix,
  when it is on the line, or the one that reaches it) says one line: `NavStrings.trackStarted`
  and the engine's own prompt for that fix ("Route started. In 40 meters, turn left"), or, when
  the engine says nothing there, the next step: a departure that names its road with its heading
  ("Route started. Head east on X"), else the turn after a bare departure with its distance. The
  engine's own `Speak` events on that fix are dropped; said apart, a near turn's prompt (which
  interrupts) came before "Route started". When the line names the turn itself, the approach
  bands that turn is already inside (`NavEngine.bandsWithin`) are recorded as said: in its
  `spoken` when the engine is on that turn, else as `chainedStep` and `chainedBands`. Unrecorded,
  the engine said the same approach line again on the next fix. A first fix off the line says `toTrackStart` ("Go to
  the start of the route"). After that, `LEAVE_FIXES` fixes in a row off the line say `trackLeft`
  ("Left the route") and `REJOIN_FIXES` back on it say `trackFollowing` ("Following the route"),
  so one stray fix says nothing. The status line is said before the fix's own prompts.
- While the rider is away (before reaching the line, or after leaving it), `NavState.toTrackM`
  is the distance to the track's start, or to the line, and the turn card shows `toTrackStart`
  or `backToTrack` ("Return to the route") with that distance and no turn, lanes or "then" row.
  The notification's title and status chip, the picture-in-picture card and the car's card lead
  the same way (`CardSteps.lead`, `Lead.ToTrack`; the car's card is a departure step,
  `ManeuverMapper.shownStep`): the track's next turn and its distance count from the track.
  The engine's `Speak` and `Haptic` events are dropped and its spoken bookkeeping is not kept, so
  the first prompt is still said on reaching the line. On the line `toTrackM` is set back to -1
  on every fix: the engine copies the state it is given, and a value left over kept the card on
  the last distance to the track for the rest of the drive.
- `VelaMapView.applyData` draws a route that ends at the loaded track with the solid line, not
  the walk and bike dots, and draws the whole track under it (`applyGpxTrack`: purple on a white
  casing) with a green pin at its first point (`PoiIcons.START_PIN`; the end has the destination
  pin) while a track is loaded, after arrival too, until the drive is ended.

### 4.4 Multi-stop

`directions(origin, dest, mode, waypoints)` returns one route for a trip with stops. Neither
router offers alternates for one.

- Google is asked for the trip through the stops. `DirectionsPb.withWaypoints` adds one
  top-level `!1m4!3m2!3d<lat>!4d<lng>!6e2` group per stop between the origin and destination
  groups, with no count to change.
- The open router is routed through the stops with `routeVia`. The arrive and depart at each
  via fold into the step before, so the trip reads as one leg (`RouteGeometry.foldVia`, also for
  Valhalla's legs and the on-device chain). A departure on another road than that step ends on
  becomes a name change at the via, with the departure's own name changes after it, so the road
  round the corner from a stop at a corner is not lost.
- `RouteGeometry.stopsOnLine` decides whether Google honored the stops: each within
  `STOP_ON_LINE_M` (250 m) of a vertex of its line, in trip order. A reply that missed one is
  the direct trip and only calibrates speed (`speedCal`).
- Both routers' answers go into a drive's trip file as `route answers` notes and `RC` lines
  (4.10), Google's reply flagged `aside` when it missed a stop or was set aside for turning the
  car round.
- A reroute (a heading or the car's track) weighs the two as a reroute without stops does
  (4.6, Rerouting): each route is ranked by how it turns the car round up to the first stop
  (`turnRank`, with `doublesBack` and `loopsBack` read only that far, since a stop off the road
  is driven to and back from), and Google's route through the stops is set aside for the open
  router's, asked with the heading, when that one turns round less and costs no more than the
  `forwardChoice` allowance (dial `stopsTurnRound`). The open route then takes Google's clock
  (`speedCal`), and the drive's `TurnRoundVerdict` is filled in.
- A bounded reroute that answers with the open router's route through the stops marks it
  `standIn` (`RouteHeal.reroutesStandIn`) when Google gave nothing in time, or when Google's line
  through the stops was not built in time (`stopsGoogleLine` on); not when Google's was set aside
  for turning the car round, unless the open route loops. A re-check's Google line through the
  stops then replaces it at once (4.6, Rechecks and faster routes).

| Case | Result |
| --- | --- |
| DRIVE, Google honored the stops, `stopsGoogleLine` on | Google's line leg by leg (`GOOGLE_HYBRID`, below). When a stop cannot be found on either line or a leg cannot be built, the rows below |
| Google honored the stops, same course | The open route with Google's time and spans |
| Google's course diverges (planning, or an avoid on) | The open router snapped along Google's line leg by leg (`sampleViasThrough`: 12 samples per leg with the real stop between them). Stops are exempt from the via-snap distance refusal (`looseVias`). Kept under the reach, length, spur and ETA-margin rules of 4.2 |
| Avoid on, no usable snap | Google's route through the stops, `GOOGLE_ABBREVIATED` |
| Detour not worth it, or Google missed a stop | The open route with `speedCal` and transferred spans |
| Open router silent | The legs chained on the device (`chainOnDevice`), else Google's route, named from the tiles (`googleAlone`, 4.1) or abbreviated |

#### Trips with stops on Google's line

`GoogleMapsDataSource.stopsOnGoogleLine` builds a trip with stops the way 4.2 builds a
single-destination route, one leg at a time (`StopLegs`). Cut whole, the open router's steps
would go on whichever pass of Google's line came nearest, and a trip out to a stop and back on
the same road has two.

- `StopLegs.cuts` finds each stop on a line, in order. On Google's line it looks within
  `CUT_WINDOW_M` (400 m, or `CUT_WINDOW_SHARE`, 3%, of the line) of where Google's own leg
  lengths (`Route.legTimes`, scaled onto the line) put the leg's end, for the point nearest the
  pin; with no leg lengths, or nothing within `STOP_ON_LINE_M` there but the window's edge, it
  takes the nearest point past the cut before. On a divided road with the pin across it, the nearest pass of Google's
  line is the far side after Google has turned round. The open route is cut at the point
  nearest each pin past the cut before: the open router snaps a stop to the nearest road, so
  that is where its leg ends. Cuts under `MIN_LEG_M` (5 m) apart are no cut.
- `StopLegs.googleLegs` gives each leg its slice of Google's line, the Google exits, named steps
  and step points on it, its traffic spans and its own times (Google's leg figures, else its
  share by length). `StopLegs.openLegs` gives each leg its slice of the open route with a
  departure, the steps that begin on it and an arrival. A step that runs through a stop ends
  there; the rest of it, later name changes included, is the next leg's departure, on the road
  the step is on `DEPART_NAME_SLACK_M` (5 m) past the stop: the via and the point of the open
  line nearest the pin are not quite the same.
- The two routers can put a stop on different roads: Google's line goes straight on past a stop
  beside a corner while the open router reaches it on the cross street, leaves along it and turns
  onto Google's road. With the `stopDepartOnLine` dial on, `StopLegs.departOnLine` checks each
  departure after a stop against Google's leg: its first `DEPART_CHECK_M` (25 m, at least 8 m,
  at most its own length) must end within 15 m of Google's line and run within 45 degrees of its
  way. When they do not, the steps up to the first one within `DEPART_REJOIN_M` (60 m) that is
  within 15 m of Google's line, where the line's heading over 12 m either side changes less than
  30 degrees within 10 m, go into the departure, which takes that step's road; with none, the
  departure names no road and the road the car arrived on carries on past the stop. Without it
  the road pill names the cross street, and the open router's turn onto Google's road is said
  where the car goes straight.
- Each leg goes through the turn-ban check and `hybridOn`, all legs at once under the hybrid's
  wait. The open route's names are checked once for its whole line (`ValhallaRouter.recheck`,
  the request sent as soon as the open router answers) and cut the same way. A leg whose line
  never leaves the open route still has the open router's steps put on Google's line
  (`whole`), so every leg is Google's line.
- `StopLegs.join` puts the legs back together: the line and drawn line joined, one `RouteLeg`
  per leg (its Google time and distance), Google's leg figures as `Route.legTimes`, the traffic
  spans in trip order. The arrival ending each leg and the departure starting the next are
  dropped, their length and time going to the step before; where the departure's road is not
  the road that step was on, it becomes a name change at the stop (`RoadRename`), or the road
  pill would keep the old road for the whole next leg. Distances are Google's stated scale.
- `made` reads `stopLegs=N` with the stretch counts summed over the legs. `VelaDirections` logs
  `stops on google line:` with the legs, steps, stretches per leg and time, or why not.

During a drive:

- `NavEngine.stopMarks(route, stops)` projects each stop onto the line in order. A stop over
  `STOP_ON_ROUTE_M` (150 m) from it has a null mark. With the `stopMarksByLeg` dial on, a route
  cut at its stops (one `RouteLeg` per leg, `StopLegs`) puts each mark at the end of the stop's
  leg, where Google's line arrives at it, when every pin is within `STOP_ON_LINE_M` of its leg's
  end: the point nearest the pin can be a pass round the next corner, after the turn the next
  leg starts with. A route with one leg time per leg (`Route.legTimes`) puts a
  stop's mark at the point nearest its pin within `STOP_LEG_WINDOW_M` (400 m, or 3% of the line)
  of where the legs put its leg's end, unless that point is the window's edge, else the nearest
  pass after the mark before: on a divided road with the pin across it, the nearest pass of the
  line is the far side, after the route has turned round past the stop.
- `NavSession` holds the stops, the marks and a passed counter, and speaks one cue per stop when
  progress comes within `STOP_ARRIVE_TOL_M` (25 m) of its mark. With each cue it calls
  `onStopReached` with the stop's label, and buzzes once (`Haptics.stopReached`, 120 ms, a 100 ms
  gap, 450 ms) when the mode's "Vibrate on turns" is on. The app shows the label in the status
  card for 8 s ("You've reached <stop>"), with the voice muted too. Neither happens for a silent
  stop or while a replay runs through fixes to reach a moment (`silent`). The label is a place
  name and goes into no log line or `K` note.
- Rechecks fetch with `stops.drop(passedStops)`, so a traffic re-check never pulls a drive off
  a saved route or a camera detour. A reroute after leaving the route drops the silent stops
  and fetches through the real ones only: the driver is taken on from here, not back to the
  stretch just left. For a saved route (`plannedWayName`) that is said once,
  `NavStrings.leftYourRoute`, with a status card naming it (`onLeftPlannedWay`).
- A stop with a null mark counts as passed only when a later stop with a mark is passed
  (`NavEngine.stopsPassed`). A stops edit, or a reroute that could not fit the stops, therefore
  keeps them all. With no later mark, it is reached when the car comes within
  `STOP_NEAR_PIN_M` (250 m) of its pin: the middle of a mall or a park gets no mark, and
  without this such a stop stays ahead for good. The rule is off between a stops edit and the
  route for the new list, and for a stop that had a mark on a route the drive followed
  (`markedPins`): its pin is on a road, and its mark is null only because a reroute could not
  fit the stops, so a route that passes near it on the way elsewhere does not drop it.
- The cues and the skip test act only while the engine's route is the very object the marks
  were measured on (`planRoute`). `applyEnrichedRoute(base, lit)` therefore replaces
  `_state.route`, `planRoute` and every other reference to `base` together, and only while both
  still are `base` and no reroute is in flight; otherwise it waits out the reroute and marks the
  route then on the same line, if any (4.6, Guidance).
- Progress that jumps more than `STOP_SKIP_JUMP_M` (250 m) past the next stop in one fix, faster
  than `STOP_SKIP_SPEED_MPS` (70 m/s), is a skip (`NavEngine.stopSkipped`). Ground covered over
  a pause or a GPS gap is slower than that and counts as driven. The session holds the stops
  and reroutes through them each fix until a new route lands. That reroute is not put through the back-on-course test, which
  would discard every answer, since the car never left the line. A jump that only passed
  silent stops is not a skip (`onlySilentSkipped`): the driver went another way round the
  stretch a saved route or a camera detour was built through, and those points count as passed.
- `NavSession.setStops` is the one replan entry; `addStop` delegates to it. It ignores the
  reroute cooldown, and the new list is the plan at once, so a failed fetch keeps it. It asks as
  a reroute does (`askReroute`): pinned to the car's course (`lastBearing`, else the course held
  at a stop), with the car's track for the turn-round tests, under the first reroute attempt's
  budget and deadline, with a provisional top named inside it. A first turn out of reach shows
  unsaid and is asked again past it (`lateQuiet`, `followLate`), and the new route's first road
  may say "Continue for" (`startContinue`). Asked as a planning fetch, a route from a two-way road
  can begin back the way the car came.
  `MapViewModel.applyStops` calls it only when the list differs from
  `NavSession.remainingStops()`.
- A drive resumed after its process died goes on through the stops it still had: the drive's
  resume record (`vela_nav_resume`, `NavController.persistNav`) keeps `NavSession.stopsAhead()`,
  the silent points of a saved route or a camera detour included (`ResumeStops`, written again
  whenever the list ahead changes), the place the destination stands for (`place_text`,
  `place_fid`, given back to `DestinationPlaces`) and the saved route's name (`way_name`). A
  silent point the car left behind while the app was gone is still asked through.
- `NavSession.State.nextStop` (`NextStop`: label, distance, seconds) is published with every fix,
  at `start`, and with every route swap (`seededNextStop`: a reroute, a faster route, a healed
  one, a stops edit), measured from the new route's start, so the figures never show the old
  route's stop. A stop added or the stops edited mid-drive clear it at once; the new one shows
  when its route lands. The stop is the first one not passed and not silent (`nextStopIndex`); null when
  there is none, when that stop has no mark, or when the engine's route is not `planRoute`. The
  distance is along the line to its mark. The time is the engine's remaining time less
  `NavEngine.secondsBeyond(route, mark)` (the same per-maneuver pro-rating and traffic ratio as
  the whole trip, so it reaches zero at the mark), times the leg's own scale, times `etaScale`;
  neither figure can exceed the trip's. The scale (`NavEngine.legScale`) is the leg's own time
  over the pro-rated time of the same leg, when the route carries its legs' times
  (`Route.legTimes`: Google answers a trip asked through stops with each leg's distance, typical
  and in-traffic time at `route[1][j][0]`, read by `DirectionsParser` and kept through the hybrid
  and the traffic overlay; the on-device chain keeps each leg's time) and a leg boundary lies
  within `NavEngine.LEG_MATCH_M` (250 m, or 1.5% of the line) of the mark (`legEndingAt`); the
  leg starts at the marked stop before, silent vias included, or at the route's start. So the
  countdown starts on Google's figure for that leg, traffic where it sits, and still counts
  down with the trip's own reckoning; a constant leg figure subtracted from the shrinking
  remaining time does neither. The scale is held to 0.25 to 4. The
  closing-time check's `stopArrivals` reads the legs up to the stop (`legSecondsTo`), else the
  pro-rating. The trip file's `RD` line says `legs=N` when the route had them.
- With a `nextStop` the bottom bar (`NavBarTop`, also the step sheet's header) shows the stop's
  time, distance and arrival clock as its main figures and "To <stop>" under them, and the step
  a line under that with the whole trip, "Trip <time> · <clock>", shrunk to fit. The stop's name
  keeps a line to itself: on one line the two cut each other off at large text. The step
  sheet's `NavStopsRow` adds "Whole trip: <time> · <distance> · arrive <clock>". The bar's figures
  carry one screen-reader description with both. `NavController` mirrors the value into
  `NavLegFigures`, a holder the two composables read, because MapScreen takes no new parameter.
- The ongoing notification and Android Auto show the same stop: the notification's line is the
  stop's time, distance and arrival with "To <stop>" after them, and the car's travel estimate is
  the stop's (named with `TravelEstimate.setTripText` from car API 5), its `Trip` listing the stop
  and then the trip's end as destinations in order of arrival.

Step sheet: `NavStopsRow` always leads it. With no stops ahead it reads "Edit route" and opens
the stops editor. With stops it also offers "Remove next", which after a `VelaDialog` confirm
calls `applyStops(stops.drop(1))`. Title and buttons share a line only when they fit, measured.
The mid-drive editor's Add stop applies pending edits, closes, and opens the along-route search
(`NavSearchChips`); a pick joins the drive through `addStopDuringNav`, which puts it LAST among
the stops still ahead (`NavSession.addStop(atEnd = true)`): the editor can drag it into place,
and a stop that jumped the queue could not be undone without it. The tapped-place card's
"adds N min" prices the drive with the place last too. The planning pick (`beginPickStop`) is
not used during a drive, because the search page is never drawn then.

Closing-soon warning (`NavController.maybeWarnClosingSoon`, at nav start): each stop ahead is
checked at its own arrival, then the destination. Only the first place that closes within 60
minutes after arrival, or before it, is spoken. A stop's arrival (`stopArrivals`) is Google's
time for the legs up to it (`NavEngine.legSecondsTo`), or, on a route with no leg times, the
trip's time less the time beyond the stop's mark (`secondsBeyond`). A stop added during the
drive is checked on the replanned route, waited for up to 20 s.

### 4.5 Offline routing

`ObfRouteEngine` runs OsmAnd's Java router and binary reader over `.obf` region files. The same
files answer the posted speed limit (`currentRoadLimit`) and supply romanized road names
(`Route.roadNamesLatin`). Profiles are `car`, `bicycle` and `pedestrian`.

Data and selection:

- Region files are baked off-device (`scripts/build-obf-region.sh`, `VelaObfShim`) and hosted as
  release assets with a manifest. The catalog is `tools/routing-regions.json`.
- The router gets every installed region whose box intersects the trip's padded box (a quarter
  of the span each way, 0.27 degrees at least). Both ends must fall inside a candidate's box, or
  the engine returns empty and the caller goes online. `covers` is that test without opening a
  file.
- A box can hold a trip its data does not. A trip is refused when either end has no road within
  `ENDPOINT_SNAP_M` (2 km), tested before the search and on the route found. Without the test
  the router joins the nearest roads it has, tens of kilometers from each end.
- `index.json` is parsed once and kept until the file changes. `covers` and `currentRoadLimit`
  are asked several times a second during a drive.

Memory and highway hierarchy (HH):

- `MEMORY_MB` is 256, because the app already runs near its `largeHeap` ceiling. Past its budget
  the plain search throws. Car profile on a desktop at 256 MB: 57 km in 5.65 s, 151 km fails.
  The threshold depends on the region.
- The bake adds OsmAnd's precomputed shortcuts to each region file (`bake_obf_hh` in
  `scripts/bake-lib.sh`: `hh-routing-prepare`, `hh-routing-shortcuts`, then `BinaryInspector -c`
  combines the section into the file). The manifest row carries `hh: true`. A region the step
  fails on ships without it (`hh: false`).
- `ObfRouteEngine` calls `setDefaultHHRoutingConfig()` for DRIVE and BICYCLE. The router falls
  back to the plain search when a file has no HH, when the trip spans two files, or when the HH
  answer is not correct.
- Measured on a dense 136 MB state file at 256 MB: a 256 km car trip runs out of memory after
  27 s on the plain search and takes 0.5 s in 32 MB with HH. On a Pixel 4a the Delaware file
  routes 148 km in 0.7 s using 71 MB.
- Car sets: default and `avoid_motorway` (`--routing_params=---avoid_motorway`). The router
  picks the set matching the avoids and filters it for tolls and ferries. A file with only the
  default set fails an avoid-highways trip on HH and falls back about a second later. The
  default set is about 3.5% of the file, the second about 2%.
- Bicycle set: `--routing_profile=bicycle`, best effort, about 9% of the file. A region it fails
  on keeps the car sets. Without it a bike route loses 0.1 to 0.6 s before the fallback.
- Walking has no set and stays on the plain search, which failed past about 28 km on that state
  file. Grid cells (`build-cells-region.sh`) get no HH.
- HH asks `OsmandRegions.getRegionsToDownload` which regions hold the trip's ends. Vela ships no
  world-regions index, so its stub returns an empty list, which HH reads as no restriction.

Engine rules:

- `ObfRouteEngine.spokenType` maps a turn OsmAnd marks `skipToSpeak` to CONTINUE, which folds
  into the previous maneuver as a rename. The router emits such a turn where a road only bends.
  A left or right with under `STRAIGHT_TURN_DEG` (20) of measured turn is a CONTINUE too, and a
  sharp turn with under `RouteGeometry.SHARP_TURN_DEG` (135) is a plain left or right (OsmAnd
  calls a turn sharp from 120). Roundabouts keep their type.
- The departure heading reaches the engine as `RoutingConfiguration.initialDirection`, in
  compass radians.
- A caller that waits a bounded time passes it as `route(maxMs =)`. Past it the engine sets
  `RouteCalculationProgress.isCancelled`, which both OsmAnd planners poll, and returns empty.
  Time spent waiting for the engine's lock counts. This keeps an abandoned search from holding
  the lock against the speed-limit lookup and the next reroute. Planning with no network passes
  no limit. `ObfStopProbeTest` (`-DvelaObf=<dir with delaware.obf>`).

Android runtime requirements, all set before any OsmAnd class loads:

- commons-logging is pinned to `SimpleLog`. R8 strips the implementation and its reflective
  discovery fails on ART.
- `kxml2-vela.jar` is upstream kxml2 without its bundled `org/xmlpull/**`, which duplicates
  platform interfaces and fails R8.
- `PlatformUtil.setOsmandRegions(OsmandRegions(false))` and
  `RoutePlannerFrontEnd.CALCULATE_MISSING_MAPS = false`. Otherwise `searchRoute` loads a
  world-regions index from the working directory, which is read-only on Android.
- The APK leaves out the jar's desktop files (`packaging.resources.excludes` in
  `app/build.gradle.kts`): the x86-64 Linux native library, `net/osmand/map/regions.ocbf` and the
  renderer styles under `net/osmand/render`. No code path from `ObfRouteEngine` loads them. The
  router reads `net/osmand/router/routing.xml` and `net/osmand/osm/poi_types.xml` by class
  loader at run time, so those folders stay. The exclusions take 15.2 MB off every APK.

### 4.6 The navigation loop

Each fix that reaches `NavSession.onLocation` runs in this order: project it onto the route
(`NavEngine.update`), advance the step, recompute remaining distance and time, act on the events
(speak, vibrate, arrived, reroute), announce a stop just passed, consider a recheck.

#### Fixes

- `LocationProvider` asks the GPS at 1 Hz. The network provider (Wi-Fi and cell) is asked only
  while `NetworkFixGate` wants it: from the start of the feed until good GPS fixes (25 m or
  better, `GOOD_M`, `DotFix`'s `NETWORK_GPS_POOR_M`) have come for `SETTLE_MS` (5 s) without a
  break, and again once no good GPS fix has come for `QUIET_MS` (5 s). While the GPS is good its
  fixes were thrown away below, and the provider scans and, on most phones, asks a server once
  a second for the whole drive. Every collector of `updates()` (the map's view model, the car
  screen's session and its map renderer) shares one registration (`shareIn`, while subscribed):
  on Android Auto each had registered both providers. Emulator with a test network provider, a
  drive in Davis: the network provider was asked for the drive's whole length before; after, for
  9 s at the start, again 5 s after the GPS went quiet, and let go 5 s after it came back.
- Guidance takes GPS fixes only, with accuracy of 50 m or better.
- A network fix moves the dot only when GPS has been quiet for `NETWORK_FIX_QUIET_MS` (12 s) and
  it beats the last fix aged (`FixRules.betterThanLast`: the last fix's accuracy radius grows by
  max(5 m/s, speed) per second of age).
- A fix at least twice as accurate as the one showing, itself 50 m or worse
  (`FixRules.isUpgrade`), skips the outlier hold and the low-pass, so the first GPS lock lands at
  once. A GPS fix that follows a GPS fix does so only when it lands within twice the shown fix's
  radius: under poor sky a receiver's accuracy figure halves and doubles from fix to fix, and a
  multipath leap taken as is becomes the position the outlier hold then keeps against the next
  good fixes. A first lock sharpening on a phone with no network location still lands at once.
- Guidance steers by FreeFused, Vela's own fused position (`core/location/PositionFilter`), run
  on every guidance fix: the phone's feed and the car screen's share one (`GuidanceFix`), and a replay of
  a file without `N` lines runs its own. While navigating the dot is the fused position too:
  the nav arrow is placed from the dot, and the speed-adaptive low-pass in `sanePosition`
  trailed a car slowing for a turn by 3 to 6 m (median 3.5 m at 2 to 8 m/s on a real drive),
  so turns showed late. With no drive on, the dot is the dot's own FreeFused (`DotFix`, below).
  - Settings > Navigation "FreeFused" (`FreeFused`, pref `fused_position`, on) off, or the
    calibration dial `freeFusedOff` at 1, steers by the fix as it came (`GuidanceFix.rawWhen`):
    the car screen's feed too, and the dot takes the low-pass (`sanePosition`, which trails a
    walker by about 9 m and a slow car by up to 12 m) whether navigating or not. The filter is still fed, so turning it back on mid-drive finds it current. A trip
    records those inputs as `N` kind `r` and notes `guidance: raw fix` at the start.
  - A Kalman filter over east, north and both velocities with a full 4x4 covariance. Each fix
    gives its position, with the accuracy taken as 1.5 standard deviations (at least 3 m), and
    its Doppler velocity: the speed's accuracy along the course (0.5 m/s when the fix has none)
    and speed times the course's accuracy across it (8 degrees when none). Acceleration noise is
    `Q_DRIVE` (4), `Q_STOPPED` (0.2) or `Q_REST` (0.02).
  - A fix past the 99.9 percent chi-square cut (`GATE`, 13.8) from the prediction is not taken:
    guidance steers with the model's position and `fromFix` is false. Moving, the third in a row
    (`MAX_REJECTED`, 2) re-anchors the model on it, and so does one in the first `WARMUP_S`
    (30 s) after the model starts, so a bad first fix in a garage does not pin it.
  - Stopped means a Doppler speed under `REST_MPS` (0.5 m/s) at both ends of the interval. Stopped
    with the phone at rest (`Stillness`), the velocity is set to zero before predicting, without
    the pull on the position a velocity correction makes, and no fix that leaps is ever taken: a
    reflection off a building at a red light is the GPS, not the car. Stopped by the Doppler
    alone, `MAX_REJECTED_STOPPED` (20) in a row give way. The accelerometer alone is not trusted:
    it reads at rest while a car creeps at walking pace.
  - The first fix that reads stopped raises the position variance to the fix's own, so the
    stop's fixes place the car in a few seconds instead of the model creeping from where the
    braking left it.
  - A Doppler velocity further from the model than `MAX_ACCEL_MPS2` (8 m/s²) × dt plus three
    times its noise is a glitch (0 at freeway speed for one fix): not taken, but the second in a
    row is.
  - A gap over `RESEED_S` (120 s) starts the model over. A shorter one grows its uncertainty, so
    the first fix after a tunnel is taken.
- The dot with no drive on is `core/location/DotFix`, one more `PositionFilter` the view model
  feeds on the main thread, while FreeFused is on. A drive's dot stays guidance's. A walk being
  navigated (travel mode WALK) takes the dot's: its dot, and the engine steers by it on each GPS
  fix (`N` kind `w`); the steps and the compass keep running through it, and each step is
  recorded as a `W` line. The engine is not called on steps.
  - Every GPS fix, any accuracy, as guidance takes one.
  - Wi-Fi and cell fixes (`network`), weighted by their own accuracy, under the fresh-GPS rule
    below. They re-anchor the model only after `NETWORK_REANCHOR_AFTER_S` (30 s) without GPS, so
    a biased Wi-Fi fix cannot pull a GPS-held dot away. The 12 s quiet rule and
    `FixRules.betterThanLast` apply to a drive only.
  - Steps (`core/location/StepDetector` through `WalkSense`): the accelerometer at game rate,
    gravity taken off by a 1 s running mean, smoothed at 40 ms, a peak over 1.2 m/s² after a dip
    under -0.6, at least 0.28 s and at most 1.5 s after the last, and its gap within 1.6 times the
    gap before (`RHYTHM_RATIO`). A step is reported from the third in rhythm, so a bump or a hand
    fidgeting while sitting counts for nothing. No permission. Registered only while the map shows in
    the foreground with FreeFused on and no drive or replay. Each step is a velocity measurement
    (`PositionFilter.step`): `stepLengthM` over the interval, toward the compass heading
    (`compassHeading`) plus a learned offset, 0.3 m/s along and the heading's accuracy across.
    The dot moves with each step.
  - Learned while walking from a GPS fix of 15 m or better at 0.6 to 3.5 m/s: the step length
    (GPS speed over the step rate of the last 4 s, 0.4 to 1.2 m, 0.72 m to start) and the
    compass-to-course angle (a weighted circular mean). Before 4 samples the compass alone is
    taken at 35 degrees; with samples that agree under 0.75 (a phone in a pocket) a step goes
    along the model's own course.
  - No step for `STOP_AFTER_S` (1.2 s) and the GPS under 0.6 m/s: the walker stopped, and the
    velocity is set to zero (`holdStill`), so the next fix does not carry the dot on.
  - Steps with no GPS fix for 3 s widen the circle to at least a tenth of the distance walked
    since the last fix of 20 m or better (`inflate`): on steps alone the error grows with the
    distance. The accuracy circle is the model's (`accuracyM`).
  - Steps are ignored for 5 s after a GPS fix whose speed is taken (below) at 4 m/s or more: a
    car's vibration is no walk.
  - The tuning is a walker's (`Q_WALK`) while steps land, a car's otherwise.
  - `setprop debug.vela.tune.dotLog 1` logs each fix's distance to the dot, the circle, the
    learned step and the satellites' signal under `VelaDot`, in meters only.
  - Three states. Walking: a step in the last 2.5 s; steps move the dot, with `WALK_POSITION_NOISE`
    (0.3 m²/s). Moving: no step but a trusted GPS speed of `MOVE_MPS` (0.8 m/s) or more in the
    last 10 s (a car, a bike, a phone in a bag); guidance's tuning. Stationary: neither. A
    stationary fix is taken as one at rest (speed 0, at rest), so the dot holds and averages the
    fixes and never jumps to a far one, so indoor fixes jumping tens of meters a second do not move
    it.
  - A stationary dot moves only on a held drift (`Drift`, one per source): a running mean of where
    the fixes land relative to the dot (rate 0.2). When its offset is over 6 m and over 0.75 of the
    fixes' whole spread for 3 fixes in a row, the dot's uncertainty is widened to it (`inflate`)
    and the next fixes move it there. Scatter averages out; a dot that started 40 m out comes back
    within about 6 s. A fix wider than 20 m (`DOPPLER_MAX_ACC_M`) gives no speed or course,
    unless it and the fix before it, under `VEHICLE_RUN_GAP_S` (3 s) apart, both read at least
    4 m/s with a speed accuracy of `WIDE_SPEED_MAX_ACC` (1.5 m/s) or better (or none given), on
    courses under `VEHICLE_RUN_TURN_DEG` (60 degrees) apart (`vehicleRun`). Indoor scatter does not
    hold that, and a car on 25 to 30 m fixes (a downtown street, a weak receiver) is then moving,
    not stationary: on a Davis fixture pulling away to 15 m/s on 25 m fixes the dot's worst lag is
    under 10 m, where taken as stationary it trailed by up to 80 m and moved only in jumps.
  - While a GPS fix is under `NETWORK_GPS_FRESH_S` (5 s) old, a network fix is taken only when the
    GPS is twice as wide and wider than 25 m, and a network drift moves the dot only after 10 s
    without GPS: indoors Wi-Fi and GPS often disagree by tens of meters, and taking both pulled the
    dot back and forth.
  - After a gap over `RESEED_S` (120 s), the app away or the screen off, the first fix back that
    agrees with the dot, inside both their uncertainties at the 95 percent chi-square cut
    (`CARRY_GATE` 5.99), carries the dot over (`PositionFilter.bridge`) and is averaged in as
    usual. The circle then shows at least that fix's accuracy, lowered by each GPS fix taken to its
    own. A fix that disagrees starts the dot over from it. Otherwise a Wi-Fi fix 11 m off after
    eight minutes sitting still moved the dot 11 m, and the returning GPS walked it back over 7 s
    in hops of 1 to 4 m.
  - Settings > Diagnostics > "Record a location test" (`startLocationTest`) records every fix as
    it came, GPS, Wi-Fi and cell, each step (`W`) and where the dot was put (`N` kind `w`, or `o`
    for the old smoothing), into a new trip named "Location test" for 1, 5 or 15 minutes, then
    stops by itself. The row counts down and has Stop. Started or stopped by key, focus moves to
    Stop or to the first length chip, whichever replaced the control pressed. A test does not
    start during a drive, and a drive that starts stops it first (a `K` note says so) and closes
    its trip, so a drive never records into a test's trip, which has no destination to trim
    around. The trip list leaves the test out until it stops, so a trip is never shared while it
    is still being written. A test is kept with any number of fixes, none included; a drive under
    5 is dropped. The end is checked against the wall clock each second, since a delay counts
    uptime and stalls while the phone sleeps.
    The bearing field of those `N` lines is the compass, and each GPS fix carries the satellites'
    signal (4.10). A trimmed share keeps the steps and dot positions beside the fixes it keeps (14.3).
- Time between fixes comes from `elapsedRealtimeNanos`. `loc.time` mixes GNSS UTC with the
  system clock.
- A fix wider than `Stillness.ACC_TRUST_M` (30 m) under `Stillness.SLOW_MPS` (3 m/s) says
  nothing about direction: its course and the course derived from the last fix are not taken,
  and the heading holds. On such a fix the course drifted 20 degrees on a straight approach to a
  light (issue #818).
- A speed under 3 m/s on a wide fix, or on any fix while the phone is at rest, reads as 0: a
  parked car's 0.7 m/s showed as 1.5 mph on the tile (issue #819). At rest is
  `core/location/Stillness`: the accelerometer, sampled every 100 ms over 15 samples while a
  drive is on (held by the view model for the phone's drive and by the car renderer for its
  own), with the magnitude's standard deviation under 0.25 m/s². It is only consulted below
  3 m/s: at speed a steady cruise and rest look alike to it.
- The provider registration keeps `minDistanceM = 0`. A distance filter delivers nothing at a
  standstill.
- A measured speed more than 8 m/s² × dt + 5 m/s from the last accepted one is rejected once.
  The second such fix in a row is accepted (`gateMeasuredSpeed`).

#### Progress and off route

Progress is the projection of the fix inside the window from 60 m behind to 600 m ahead of the
progress so far, scored by distance plus `ANCHOR_PENALTY` (2 cm per meter of along-route
distance from that progress), so on a road driven out and back the pass being driven wins. It is
accepted within `ON_ROUTE_M` (60 m). Outside that the whole route is searched with the same
penalty, and a jump over `REACQUIRE_JUMP_M` (1,500 m) must repeat for three fixes. Otherwise
progress holds. Off-route distance is the distance of that projection, never the whole route's
nearest point.

Moving with a bearing to trust (at `headingMinMps` or faster, a fix rated `HEADING_MAX_ACC_M` or better), a window match more than
`JUMP_COURSE_M` (80 m) ahead must run within `JUMP_COURSE_DEG` (60 degrees) of the car's course.
A loop ramp passes back beside its own entrance: without this its far side, 3 m from the fix
while the ramp the car is on is 10 m off, scores better, progress jumps 346 m, and the car reads
as driving against the route and is rerouted on the ramp it was told to take. A far match the
car's way, as after a GPS gap, is still taken. On a drive at `HEADING_MIN_MPS` (5 m/s) or more,
a window match on a pass of the line running more than `AGAINST_PASS_DEG` (120 degrees) against
the car's course scores `AGAINST_PASS_M` (20 m) worse (`projectAlong`), so on a route that drives
a road twice (a U-turn ahead and back, as a reroute out of a lot can give) a car going the way of
the pass back is placed on it, anywhere in the window: the anchor rule alone held it on the pass
out, where it read as driving against the route and was rerouted. A match that this moves more
than `JUMP_COURSE_M` ahead is taken only once it has won `AGAINST_PASS_FIXES` (2) fixes in a row
(`NavState.passHits`): progress never goes back, and one course turned round skipped the stretch
to the pass back and asked a reroute three fixes later. Walking and cycling, whose course counts
from 0.6 and 1 m/s, have no such rule. A pass the other way still wins where it is the only one,
so a car that turns round on a road the route drives once reads as against it as before. On a
Davis fixture route out 300 m, back 500 m and right, a car that turns round 100 m out and drives
back is on the route at the pass back with no reroute, and one fix with its course turned round
on the way out moves nothing (`AgainstPassTest`). Dials `againstPassM` (0 turns it off) and
`againstPassFixes`.

A route whose start lies within `ARRIVE_PROX_M` (40 m) of its end, and under a third of its
length from it, is a round trip (`NavEngine.loopGuardM`). Until progress is a third of the way
round, at most `DEST_ZONE_M` (150 m), neither search matches anything in the last stretch of
that length, not even the part of a segment that crosses into it. Without this, a 400 m and a
600 m square loop whose first fix sat 15 m up the road the trip comes back on arrived on that fix
(`NavEngineRoundTripTest`); loops longer than the window were not affected. Each step's mark is
found forward of the one before (`geomFor`), and the depart step's is scored from the start with
`ANCHOR_PENALTY`, so a depart point a meter nearer the way back does not put every step at the
end.

`NavEngine.offRouteCorridor(mode, accuracyM)` scales the corridor with the fix's accuracy,
clamped to 3 to 40 m and taken as `DEFAULT_ACC_M` (12 m) when absent. `farOffDistance` is twice
the corridor, capped.

| Mode | Corridor | Clamp | Far cap | Moving floor |
| --- | --- | --- | --- | --- |
| Drive | 18 + 2.0 × accuracy | 24 to 70 m | 110 m | 2.0 m/s |
| Bicycle | 12 + 1.9 × accuracy | 18 to 55 m | 75 m | 1.0 m/s |
| Walk | 8 + 1.8 × accuracy | 15 to 50 m | 60 m | 0.6 m/s |

At 12 m a car gets 42 m and 84 m. `OFF_ROUTE_M` (40 m) and `FAR_OFF_M` (90 m) are only the
`NavEngine.update` defaults that tests and replays use.

- `OFF_ROUTE_HITS` (3) hits request a reroute. A fix inside the corridor on the route's heading
  clears the count.
- A fix outside the corridor is one hit while moving. Below the moving floor it counts only
  beyond the far distance, so drift at a red light does not reroute and a crawl out of a parking
  lot does. A drive that started off its line counts no hits until it has reached it
  (Rerouting, `StartJoin`).
- A moving fix beyond the far distance is two hits.
- A moving fix whose course is more than `HEADING_OFF_DEG` (60) off the route's local bearing is
  a hit even inside the corridor, and two when it is also a quarter-corridor off the line. It
  never counts toward the on-route streak. Driving, the course counts only from
  `HEADING_MIN_MPS` (5 m/s) and from a fix rated `HEADING_MAX_ACC_M` (30 m) or better
  (`headingMinMps`; cycling keeps its moving floor). A walk counts no course
  (`NavEngine.update`'s `headingRule` false, switch `walkDistanceOnly`): it leaves its route by
  distance alone. A walker turns round in a step, and the foot router asked again from the
  walker, with no heading, answers with the same line the same way, so a walker going the other
  way along the line was off route within three fixes and rerouted to the same line every few
  seconds. A wrong path counts once the walker is a corridor's width off it (15 m with a good
  fix); a path that runs closer beside the route than that is not seen. A car pulling away from a
  light between tall buildings was read crawling backward along its own route at 2.7 to
  3.9 m/s for three fixes, on the line, and was rerouted three times in 50 s.
  A course within 60 degrees of the route's bearing `HEADING_NEAR_M` (25 m) ahead or behind is
  not against it: mid-turn the course has swung while the fix still projects before the corner,
  or not swung enough once it projects past it, and a turn the route makes, taken as told, would
  read as driving against it. A wrong turn points away from the road on both sides of the corner
  and still counts.
- Straight on where the route turns (not on a walk, as above): a moving fix (from `HEADING_MIN_MPS`) a quarter-corridor or
  more off the line, whose course is within `STRAIGHT_ON_DEG` (12) of the route's bearing
  `HEADING_NEAR_M` behind and against its bearing `HEADING_NEAR_M` ahead, and ahead of the point
  it projects to along the road behind by at least `STRAIGHT_AHEAD_SHARE` (0.5) of its distance
  off, is two hits. A car short of the corner sits beside the line: in its lane on a wide road it
  is a quarter-corridor off with a good fix (8 m against 6 m with a 3 m fix), and without the
  share every turn reads as straight on from 25 m before the corner. Past the corner the fix
  projects onto the corner, where the road behind still runs the car's way, so the heading rule
  above does not fire. Without this rule the car has to get 40 m off over three fixes (7 s at
  11 m/s past a Davis corner on a mock drive); with it the reroute comes about two fixes after
  the corner. A right turn from a stop with the fix lagging swings 17 degrees one fix past the
  corner, outside the 12. `NavEngineWrongTurnTest`, `NavEngineTurnFromStopTest`.
- No reroute fires while both the route left and the straight-line distance to the destination
  are under `DEST_ZONE_M` (150 m). The request is held until the car leaves that zone.
- Turn prompts are muted while off route.

#### Guidance

- Prompt distances scale with speed v: far `max(400 m, v × 35 s)`, near `max(150 m, v × 10 s)`,
  each rounded to 50 m, and turn-now `v × 2.5 s` clamped to 25 to 90 m. `spoken` stores band
  slots, so each prompt speaks the true distance.
- A walk takes a GPX ride's distances (`NavSession.shortBands`, switch `walkShortBands`): far and
  near floors of `TRACK_FAR_MIN_M` (150 m) and `TRACK_NEAR_MIN_M` (50 m), turns said together
  within `TRACK_CHAIN_M` (60 m), and no step further on said early as "then" for being due at once
  (`dueNext`). At walking pace a car's 400 m far floor made a turn 330 m past the one in hand,
  four minutes on foot, due at once, and it was said as that turn's "then" (a Davis fixture
  walk, `WalkBandsTest`).
- On a drive (`cornerQuiet`, not a track ride) the far band of an exit, ramp, fork or keep
  (`SpokenDetail.exitLike`, not a U-turn) holds: it is the
  largest far band of any fix within `NavEngine.FAR_HOLD_M` (2 km) of the step and past the step
  before it (the step's own leg: the freeway speed of the last fixes before an exit's gore put the
  line for the turn at the end of the ramp at the gore, where Google says nothing), capped at
  `FAR_HOLD_MAX_M` (1250 m, the band at 36 m/s), or the live one when that is larger
  (`NavState.farHeldM`, `farHeldStep`). A later step's band, `dueNext` and every other band are
  the live ones. Braking from 30 m/s to 4 m/s in the last 1.2 km before an exit (the Davis
  fixture in the test) shrinks the live band faster than the car closes on the exit, and the
  first line came at the 400 m floor; held, it comes at 1050 m. A route swap onto the same step carries the hold (`carrySaid`), and
  `upcomingPrompts` prepares the current step's lines at it (`heldFarM`). A car that crawls from
  the start of the step keeps the live band, and so does a town turn: held, a car slowing for
  lights before a turn said "In half a mile" where 41 of the 70 recorded drives
  (`DriveReplayTest`) had "In a quarter mile". `NavEngineFarHoldTest`.
- On a drive in the full voice a ramp (`RAMP_LEFT`, `RAMP_RIGHT`: a freeway exit, or a ramp off a
  fast road) says its first approach line no farther out than `EXIT_FAR_M` (850 m), held band or
  not (`NavEngine.exitFarM`): "In half a mile". The speed's far band put it at "three quarters of
  a mile" from 29 m/s. Google said "In half a mile" 800 to 900 m out on the Sacramento fixture
  drive. A band nearer than that (under 24 m/s, nothing held) stands.
- A ramp at the end of a long stretch also says Google's two-mile line, in the words of its first
  line: "In 2 miles, take exit 4 toward Covell Boulevard" (`NavEngine.earlyLine`, the distance
  from `spokenLength`, "3 kilometers" in metric). It is said once (`NavState.earlySaidStep`), at
  `EXIT_EARLY_M` (3200 m) or no more than 15% inside it, when the step before the ramp that the
  voice speaks is at least `EXIT_EARLY_STRETCH_M` (4.8 km) back and joined a freeway (a merge,
  ramp, fork or keep, or the route's start: `earlyStretch`), the car is at `EXIT_EARLY_MPS` (22.2
  m/s) or faster, and no other line is said on that fix. The far and near lines follow as before,
  and the far line keeps the sign and lanes of a first line. A route swap onto the same ramp
  carries the line, said or to come (`carrySaid`, `NavState.earlyKeptStep`): a re-check's route
  starts at the car, so its own stretch is only what was left. A resume inside it counts it said
  (`resumedAt`). `upcomingPrompts` prepares it, and `SpokenPieces` keeps its "In 2 miles," clause.
  Forks and keeps are left as they were. Google, on recorded freeway drives: "In 2 miles" 3.1 to
  3.2 km before exits reached by stretches of 3.3 miles and more, the same words again at half a
  mile, and the exit's own line near the gore; only "In half a mile" before exits 0.8 to 1 mile
  past the step before; no "In 1 mile" line before any exit; and none before the ramp off a state
  route joined at a stop sign, 5 miles on, which it called "the ramp". The route carries no road
  class: the step that joined the road and the car's speed stand in for one. The dials
  `exitEarly`, `exitEarlyM`, `exitEarlyStretchM`, `exitEarlyMps` and `exitFarM` (11.5) turn each
  rule off or move it. `NavEngineExitCadenceTest`.
- On a drive in the full voice a left or right (`NavEngine.townNear`: slight and sharp included)
  has its near band at `v × TOWN_NEAR_S` (9 s), at least `TOWN_NEAR_MIN_M` (60 m), rounded to
  10 m (`townNearBand`). That line is the last before the corner, and the 150 m floor put it 12 s
  ahead at 28 mph and 17 s at 20 mph. A near line with a "then" runs about 6 s; at 8 s out it
  ended at the corner on a Davis mock drive at 28 mph. Exits, forks, ramps and every walk or
  ride keep `near`.
- In `FULL`, any maneuver at `SpokenDetail.FAST_MPS` (22.2 m/s, 80 km/h) or more, and a ramp,
  fork, keep, U-turn (`SpokenDetail.exitLike`) or turn onto an on-ramp (`NavEngine.onRampTurn`: a
  nameless turn whose next spoken step, within 600 m, is a merge) at `EXIT_ONE_LINE_MPS` (15 m/s)
  or more, has one approach line instead of two (`oneApproach`): `bandsFor` gives both slots
  `max(near, v × FAST_APPROACH_S)`, `FAST_APPROACH_S` 15 s (a quarter mile at 60
  mph), so they are said together. Then comes the turn-now line. Far, near and turn-now made
  eight lines of one exit, the fork on its ramp and the merge after it, and a car near 50 mph got
  far, near and turn-now or one line by turns. Walking, cycling and track rides only: a drive
  says Google's two lines below at every speed.
- A drive follows Google's two lines (`cornerQuiet`, which `NavSession` sets for `DRIVE`;
  walking, cycling and track rides keep the line at the turn). A left or right (slight and sharp
  included), the turn onto an on-ramp, a ramp, an exit, a fork and a keep (`NavEngine.driveQuiet`)
  say a far line with the distance and a near line with none, at any speed ("At the light, turn
  left onto 5th Street"; "In 800 meters, take exit 10 toward El Camino Avenue", then "Take exit
  10"), and nothing at the turn or the gore once that near line is said: the buzz stays. U-turns,
  roundabouts and merges keep their lines. The near line names a step close after it, or one due
  at once (`chainedNext`, `dueNext`) within `QUIET_THEN_M` (350 m): "Take exit 4A. Then you'll
  use the left lane to keep left". Between two town turns it is `QUIET_THEN_TURN_M` (200 m): they
  take longer to drive, and a "then" takes the place of the line with the turn's distance. A step
  further on gets its own far and near lines. A far line that
  counts as the near one too (`BAND_MERGE_S`) keeps its distance, unless a light or stop sign in
  it already says where (`mergedNeedsDistance`): "In 250 meters, turn left onto Elm Street".
  Google, recorded at freeway speed on a Sacramento fixture drive: exits and forks far 800 to 900
  m out ("In half a mile"), near 200 to 280 m out with no distance and no sign tail ("Take exit
  4A."), nothing at the gore, and a "then" for a step 320 m on but not 400 or 460 m on. In town, on the Davis and Sacramento
  fixtures, it named a turn 65 and 148 m on, and gave a traffic circle 281 m on ("In 800 feet")
  and a turn 373 m on their own lines. A "then",
  on any line, counts only as that next step's far line, so its near line is still said, and
  past a quiet turn or gore it waits until the car is `CORNER_CLEAR_M` (15 m) past it. A quiet
  turn said as a "then" says its own line (near or at the turn) only when that line ends before
  the corner at the car's pace (`NavEngine.speechSeconds`: its characters / the language's
  `NavStrings.speechCps` + `SPEECH_LEAD_S` (0.6 s)). It
  waits while it would not, so a car slowing for the light hears it then; a car rolling through
  gets the buzz only. Google, on the Davis fixture: "Then at the
  next stop sign, you'll turn left", then "At the stop sign, turn left onto Sage Street" 63 m out,
  with time to end before the corner.
- On a numbered highway a drive says Google's "Continue on I 80 East for 9 miles" (English,
  `NavStrings.continueFor`, `spokenLength`: whole miles from 1.5 miles, whole kilometers from 2).
  A merge whose highway goes on at least `CONTINUE_MIN_M` (1.2 km) before the next step says it
  in place of its own line (`mergeContinue`), the length from the merge to that step; once 15 to
  300 m past a fork, keep or ramp onto a numbered highway (`continueAfter`), with that far to go
  and the next far line 8 s off, it is said once (`NavState.continuedStep`). The road is the sign
  on that step or the two before it that names the same route ("I 80 East"), else its ref
  (`highwayLabel`). Google, on a Davis to Sacramento fixture drive: "Continue on I-80 East for 9
  miles." at the on-ramp, "Continue on U.S. 50 East for 2 miles." past the fork, "Continue on I-5
  North for 3 quarters of a mile." before the next exit; nothing like it in town. So does the line
  at a turn close after the corner, which otherwise played inside the corner, and a line at a turn
  counts that turn's approach lines as said, so the near line never repeats it. Google, recorded
  on two Davis fixture drives: far 300 to 420 m out with the distance, near 93 to 160 m out with
  none ("Turn right onto F Street."), the next step's "Then ..." 88 to 113 m before the corner,
  and nothing at it; Vela's line at the turn started 12 to 30 m out and played through the
  corner. `NavReplay.analyze(cornerQuiet)` and the trip audit (`TripLog.recordedDrive`) replay a drive the
  same way, and do not flag a quiet corner as a missing line.
- "How much the voice says" (`SpokenDetail`, Settings, Voice) has three values. `FULL` is the
  lines above. `BRIEF` says each maneuver once, in its short form with no
  street name: a ramp, fork, keep or U-turn at the far distance and keeping its exit number, any
  other maneuver at the near distance, and nothing at the turn. `EXITS` is `BRIEF` for ramps,
  forks, keeps, U-turns and the arrival only; any other maneuver is spoken only at
  `SpokenDetail.FAST_MPS` (22.2 m/s, 80 km/h) or more, and roundabouts and merges never. The buzz
  at a turn is kept in every value, and `upcomingPrompts` prepares the same lines.
- The step advances at `v × 2.5 s` clamped to `ADVANCE_MIN_M` (5 m) to 90 m, so at a crawl or a
  standstill the card and the road name stay on the turn in hand until the car is at it. The
  turn-now line is still said 25 m out, once (`TURN_NOW_SLOT` in `spoken`). Advanced at 25 m
  too, the card would show a car waiting at a stop line 20 m short of a left turn the turn after
  it.
- A step's first prompt carries lane guidance. Its approach repeats speak
  `NavStrings.repeatShort`. Its line at the turn, and a "then" that names it, speak
  `repeatWithRoute` for a ramp, fork or keep: the head and the first route number on its sign
  ("Keep right toward US 50 East"), so the voice names the road the banner shows where
  the choice is made. A sign with places only says the head alone. English marks the sign with
  " toward "; the other languages have no override and say `repeatShort`. A "then" leaves out a
  route its own line just named ("Keep left toward I 80 West, then keep left").
  A merge is said once: its near-band line, or the "then" of the step before it. At the merge
  itself it only buzzes. Arrival gets one near-band cue.
- In English a lane clause on a ramp of the same side drops the ramp's side: "Use the right
  lane to take the ramp toward ...", not "... the ramp on the right toward ...". A line that
  opens with where keeps it in front: "At the roundabout, use the left lane to take the 2nd
  exit", not "use the left lane to at the roundabout".
- On a drive a step's lane phrase is not said while a ramp or fork branch leaves the freeway to
  the same side between the car and the step (`NavEngine.divergeBefore`): the line says the step
  without its lanes, and the next line after that branch is passed says them. At that moment the
  step's lane leads to the other branch: on a freeway-to-freeway exit, "Use the right lane" said
  well before the gore led to the ramp for the other direction of the same freeway, which split
  off first. The
  branches are `Route.diverges`, read from the open router's junctions between steps
  (`RouteGeometry.divergesOf`: OSRM `intersections[1..]` whose road out is a `motorway`, each other
  road the car may enter that leaves within 90 degrees of straight on, on its side of the road
  out). A hybrid route takes the open route's, and only those within `DIVERGE_ON_LINE_M` (15 m) of
  its line count; one within `DIVERGE_AT_STEP_M` (60 m) before the step is the step's own
  junction. Steps from the matcher, the tiles, the on-phone router or Valhalla's own routes have
  none, and say their lanes as before. The card keeps its lane picture: it shows the lanes at the
  step's own junction, as Google's card does near the split, and is read as where to be there,
  where a spoken "use the right lane" is read as a move to make now. `NavEngineLaneDivergeTest`.
- On a drive an exit's near line keeps its lanes, as Google's: "Use the right lane to take exit
  519B". A turn's near line says none: Google's "At the light, turn right onto El Camino Avenue"
  followed "At the next light, use the right two lanes to turn right."
- A step's lanes are OSRM's at its own intersection (`RouteGeometry.stepLanes`). Turning across
  a divided road, OSRM puts the step on the first carriageway, where every lane goes straight
  across and all are valid, and the turn's split at the second one: with every lane valid at the
  first, the first intersection within `DIVIDED_LANES_M` (30 m) after it with the same number of
  lanes and a split gives them, when it lies within `DIVIDED_AHEAD_DEG` (30) degrees of straight
  on from the step's `bearing_before`. A junction on the road the step turns onto is past the
  turn, and its lanes are the next junction's (`DividedRoadLanesTest`). The second carriageway
  was 9 m on where Google said "use the left two lanes to turn left".
- An exit, fork or keep followed by a fork or keep to the same side, under `EXIT_COMPLEX_GAP_M`
  (500 m) on, keeps only the lanes that lead to that fork's lanes
  (`RouteGeometry.lanesToNextFork`, the last pass on the open router's steps and the hybrid's, and
  again after `StepFit` moves or drops a step). The voice, the card and the car read the same
  `Lane.valid` flags. The data has no lane connections, so lanes are matched by position from that
  side: the first step's usable lanes, counted from it, run on into the fork's lanes in the same
  order. The first step keeps as many of its usable lanes, nearest that side, as the fork has
  usable lanes, less one for each lane the road gains between the two (a gained lane may begin on
  that side and push the first step's lanes away from it), and at least one. Each kept lane then
  leads to the fork's lanes wherever the road gains or loses a lane; when none would, the lane
  nearest that side is still the closest to them. Five lanes at the gore with the right two
  usable, then a two-lane ramp whose fork takes its right lane: "Use the right lane to take exit
  10", one lane lit. Three usable lanes onto three ramp lanes, two of them the fork's: two kept.
  Two usable lanes onto three ramp lanes, two of them the fork's: one kept. Steps are taken from
  the last, so a chain of forks passes its lanes back. A dropped lane has `valid` false and
  `Lane.awayFromNext` true, and each run starts again from the router's flags. Nothing changes
  when the next step goes the other way (the exit keeps its usable lanes, the fork its own), when
  either step has no lane advice of its own, when the fork's usable lanes are not at its own side,
  or when the first step's are at the far edge. 500 m is the exit complex of `consolidateExits`
  and the voice's `THEN_SOON_M`. A fork further on gets its own lines with its lanes.
  `LanesToNextForkTest`; `NamingStudyTest.replayCapturedLines` lists each step it narrows.
- On a drive a turn made from the one lane at its own edge says no lanes (`spokenLanes`): "In a
  quarter mile, turn right onto Howe Avenue", not "use the right lane to". Google left the lane
  out at both such turns on the Davis and Sacramento fixture drives and said it for two lanes
  ("use the right two lanes to turn right") and for exits. A lane line kept the light cue off the
  line; without it the near line is "At the light, turn right onto Howe Avenue". A fork or keep
  that more than half the lanes take says none either: Google said none at the US 50 fork on the
  Sacramento fixture drive, where 4 of 6 lanes go.
- An English fork is "Keep left" or "Keep right" whatever its angle (`EnNavStrings.phrase`), as
  Google's voice and card say it; "slight" and "sharp" are dropped. The other languages keep
  their own words.
- On a drive, a fork or keep whose sign names places only says them on its far line as Google's
  second sentence (`followSignsLine`, `NavStrings.followSigns`, English): "In half a mile, keep
  left. Follow signs for Sacramento and South Lake Tahoe". A sign with
  a route on it keeps "toward US 50 East" in the line. Google, at the US 50 fork on the Sacramento
  fixture drive: "In half a mile, keep left to continue on U.S. 50 East." then "Follow signs for
  Sacramento and South Lake Tahoe."
- A band the car would reach within `BAND_MERGE_S` (8 s) of a prompt, at the fix's speed with a
  `MIN_PACE_MPS` (1.5 m/s) floor, is taken as said by that prompt: entering a step 170 m before
  its turn at 13 m/s said the line, and the 150 m band said it again three seconds later.
- The turn-now line interrupts whatever is playing. A first prompt that could not end before the
  car reaches the turn-now point (`speechSeconds`) keeps its lane clause and drops the sign
  tail, as a repeat does: a 78-letter ramp line said 107 m before the ramp at 15 m/s lost its
  "toward" half to the line at the turn.
- A line takes its characters at the language's pace (`NavStrings.speechCps`), plus
  `SPEECH_LEAD_S` (0.6 s) before the first sound: `SPEECH_CPS` (13) a second in an alphabet,
  `CJK_SPEECH_CPS` (5, dial `cjkSpeechCps`) in Chinese and Japanese, where a character is a
  syllable and speech runs about 4 to 6 of them a second. At 13 a 20-character Chinese line reads
  as 2 s and takes 4 to 5, so a chained line judged to fit is cut off by the next turn's own
  line. Hebrew is taken at 13.
- One fix says one line for a step. When the step's first approach line and its turn-now line
  both come due on the same fix (a route that starts, or is swapped in, inside the turn-now
  point), only the turn-now line is said, in the words of a first line, with its "then", and the
  approach line's tick goes with it.
- A route swapped in by a re-check or an accepted faster route starts from what was said for the
  turn ahead (`NavEngine.carrySaid`, called by `NavSession.swapState`). Its steps the car is
  already past are done, said or not: a re-check asked before a corner can land after it, and a
  new route still holding the corner inside `PASSED_SLACK_M` would say its line at the turn, and
  buzz, after the turn was made. When the new route's next spoken step is the step the old route
  was on, within `SAME_TURN_M` (30 m), of the same type and the same roundabout exit when both
  give one, and the two lines agree (within `PART_TOL_M`, 15 m) to 30 m past its far side (its
  exit step, or `FAR_SIDE_M` past a roundabout without one), the new state starts on that step
  with its said bands and turn-now marks, and the step the old lines named as their "then" keeps
  its marks when it is the new route's next step too. A turn that differs is said in full. The
  next stop's approach line, said on the old route, stays said (`stopCuedAtM` moved to the
  stop's mark on the new route). A reroute starts fresh.
- The next stop is said coming the way the destination is. `NavSession.stopAheadFor` hands the
  engine a `StopAhead` (mark, name, side, lot flag) for the stop `nextStopIndex` picks, only while
  the engine's route is `planRoute`. The last spoken maneuver before the stop
  (`NavEngine.stopLegManeuver`, a silent continue passed over), when the stop is at most
  `STOP_THEN_M` (300 m) past it, says it after itself on its first line and on its turn-now line:
  `NavStrings.thenStop`, "Turn left onto Covell Boulevard, then Davis Food Co-op will be on your
  right". That line takes no traffic-light lead. A drive's quiet turn (`driveQuiet`), which says
  nothing at its corner, says it on its near line instead, as it says the destination, and its
  far line names the turn alone: on the far line, 400 m or more out, it was the only time the
  stop was said. The stop's own line waits for that near line. Otherwise the stop gets its own
  line at the near distance, `NavStrings.stopAhead` in `inThen` ("In 150 meters, Davis Food Co-op will be on your
  right"): once per stop (`NavState.stopCuedAtM`), never off route, never in a fix that already
  speaks, never within 50 m. `BRIEF` puts the clause on the maneuver's one line; `EXITS` says the
  stop's own line, as it says the arrival's.
- The stop first. A step at least `StopAhead.holdGapM` (`stopFirstGapM`, 100 m) past the next
  stop says nothing until the car is within `STOP_ARRIVE_TOL_M` of the stop's mark: none of its
  approach lines, its line at the turn, a "then" that names it from the step before, or a
  "Continue on" line whose distance runs to it. The stop's own line is said before the stop and
  "You've reached" at it (the session says that before the fix's own lines), then the step's
  first line with its distance. Google's order is the same: the stop, then the way on from it,
  so a U-turn after a stop is not said before the stop. A step closer to the stop
  keeps its lines, so a stop driven through does not leave its turn unsaid until the corner.
  Meanwhile `NavState.stopFirstM` is the distance to the stop, and the phone's turn card shows
  the stop (its name, the arrival glyph and that distance) with the waiting step as its "then".
  Android Auto and the notification still show the step. The `stopFirst` dial (on) turns the
  rule off.
- The side is `NavEngine.stopSide`: where the stop's pin sits against the line's direction
  through its mark, read 25 m either way. It is null ("will be ahead") when the pin is within
  `SIDE_MIN_OFF_M` (5 m) of the line or the line bends more than 45 degrees through the mark.
- The turn into the stop's parking lot. A way into a lot ends with the turn off the street and
  often a turn or two between the aisles, all bare. `NavEngine.lotTurnsBefore(route, mark)` lists
  the lefts and rights onto a road with no name and no number that run unbroken up to the
  stop's mark, at most `LOT_DEST_TURNS` (3), none more than `LOT_DEST_BACK_M` (400 m) before it,
  earliest first. `NavSession.lotTurn` checks them in that order with `ParkingLotTurn.entersLot`,
  which reads the map's z14 tiles along the route (`RoadNameTiles.roadsAlong`, the
  `transportation` layer's `class` and `service`), every 8 m from 10 m past the turn for up to
  60 m or to the stop. Every sample's nearest car road within 12 m has to be a service road that
  is not an alley, and one a `parking_aisle`. The first turn that passes is the turn into the lot
  (`StopAhead.lotTurn`): its lines read `NavStrings.intoLot`, "Turn left into the parking lot",
  and when it is also the last turn before the stop, `NavStrings.intoLotThen`, "Turn left into
  the parking lot, then Davis Food Co-op is on your right". No router marks a parking aisle, so
  this is the only source. One lookup per route and stop, in the background, within
  `LOT_LOOKUP_TIMEOUT_MS` (8 s) a turn; until it answers, or when the tiles cannot be read, the
  plain wording stands.
- The end of a trip gets the same test against the destination, when the route is planned
  (`ParkingLotTurn.wordDestination`, DRIVE only, from `GoogleMapsDataSource.directions` and
  `nameRoute`). The candidates are `NavEngine.destinationLotTurns`, `lotTurnsBefore` to the end
  of the line. The first one whose way on the tiles show entering a lot is the turn off the
  street: its `instruction` and `instructionNoRoad` become `NavStrings.intoLot`, "Turn left into
  the parking lot"; its type and place stay, and the turns after it keep their plain words. The
  step carries the words, so the banner, the step list, the voice and the car say them, and
  `made` gains `lotTurn`. The tiles round the
  destination are asked for when the fetch starts (not in low data mode), and the built route
  waits `LOT_WORD_WAIT_MS` (1.2 s; `LOT_WORD_WAIT_URGENT_MS` 0.3 s) for the answer, on the IO
  dispatcher (the tiles' protobuf is decoded there) and for every route of the answer at once. A
  route with abbreviated steps or a provisional alternate is left alone.
- `stopAhead`, `thenStop` and `intoLotThen` are in every `NavStrings` table, with a blank name
  read as "your stop".
- Two turns within `CHAIN_M` (130 m) of each other along the road are said on one line
  (`NavEngine.chainedNext`, `NavStrings.thenNext`): "Turn right onto Elm Street, then turn left
  onto Oak Avenue", on the first turn's first line and on its line at the turn. The second
  turn's approach lines are then not said (`NavState.chainedStep`); its line at the turn is,
  unless the line at the first turn named it in the same words and its own would come within
  `CHAIN_REPEAT_S` (5 s) at the current pace (`chainRepeatsSoon`, slot `TURN_NOW_SAID_SLOT` in
  `chainedBands`). Then it only buzzes: at 25 m/s two forks 45 m apart said "keep right"
  twice in two seconds. Not on a line with lane guidance, a stop or a traffic-light lead, and
  never onto the arrival.
  `thenNext` exists in 13 languages; Dutch, Swedish and Japanese have none yet and say the two
  turns apart, as before. `upcomingPrompts` prepares the chained lines with the same wording
  (`joinNext`, `joinAtTurn`), and the chained step's lines as said.
- On a drive (`cornerQuiet`) the "then" is Google's: its own short sentence after the line
  (`NavStrings.thenAfter`, English; other languages keep `thenNext`), and a turn in it has no
  street (`thenDropsRoad`: left, right, slight, sharp and U-turns that name a road): "Turn right
  onto Elm Street. Then at the next light, you'll turn left". A light or stop sign in it is "the
  next" one, and a turn or a lane is what "you'll" do; a ramp or an exit keeps its sign ("Then
  take exit 4A"). Such a turn counts only its far line as said, so its own near line names the
  street. Google, recorded on four fixture drives in Davis and Sacramento: "Then at the next stop
  sign, you'll turn left.", "Then you'll turn left into the parking lot.", "Then, take the J
  Street exit."
- A next step past `CHAIN_M` but within `THEN_SOON_M` (500 m), whose first approach line would
  fire as the first turn is made (the far band plus `BAND_MERGE_S` of travel, `dueNext`), rides
  on the first turn's line at the turn only: "Take the ramp, then keep left". Its bands
  the car reaches within `BAND_MERGE_S` of the turn count as said (`NavState.chainedBands`); a
  later one is still said; a merge named this way counts as said. A "then" says the step's lanes
  (`withLanes`): "Take the exit toward US 50 East, then use the left lane to keep left".
  Not onto a roundabout, and never from a roundabout.
- The chained line at the first turn has to end before the second turn's own line, which
  interrupts (`turnNowLine`): the time to the second turn's turn-now point at the current pace
  against `speechSeconds` (the line at the language's pace). When the whole line
  will not fit, the first turn drops its street ("Turn right, then turn left onto Oak Avenue"),
  then the second does ("Turn right, then turn left"); that last form is said even when it will
  not quite fit. A first turn with no form without its street, or a lot line, is said alone. At
  14 m/s a pair 60 m apart loses the first street, at 16 m/s both (`NavEngineChainTest`). Which
  form is said depends on where the fix lands inside the turn-now point, so `upcomingPrompts`
  prepares the form at that point and the form one fix (1 s) inside it when the two differ.
- English says an imperial distance under 800 feet as every table does (9.1); then to the nearest
  100 feet and at most 1000 up to 1,150 feet (`EnNavStrings.spokenDistance`); then "a quarter
  mile", "half a mile" and "three quarters of a mile", then miles. Google, on the same fixtures:
  "800 feet" about 280 m out, "1,000 feet" 330 to 410 m out, "a quarter mile" from 480 m.
- On a UK phone (`RegionRules.ukEnglish`: the phone's region is GB, switch `ukEnglish`) English
  says yards in place of feet, to the nearest 10 under 100 and the nearest 50 up to 1,150 feet,
  then "a quarter of a mile". `expandForSpeech` says a numbered exit as its junction: "Take exit
  9 toward Gatwick" is "At junction 9, take the exit, toward Gatwick", as Google's UK steps
  word it ("At junction 9, exit toward Gatwick Arpt"). The junction opens its clause: "At
  junction 7, use the left 2 lanes to take the exit". The turn card and the car show yards
  under 1,000 feet. The written step keeps "Take exit 9" and the card its exit tab.
- CONTINUE and STRAIGHT are silent unless their lanes show a real fork
  (`continueHasGenuineFork`). The DEPART maneuver is spoken once by `NavSession.start` and
  skipped by the engine.
- A silent step (`NavEngine.quiet`: such a CONTINUE or STRAIGHT, or a roundabout's exit step)
  does not hold back the step after it that speaks. While the silent step is in hand, `update`
  runs the fix again with that next step in hand and keeps its lines, its band slots
  (`NavState.aheadStep`, `aheadSpoken`) and its per-step marks (the two-mile line, the "Continue
  on" lines, the chain, the held far band), so its far, near and two-mile lines come at its own
  distances, while the card still shows the silent step. When the car passes the silent step the
  slots carry over, and a swap carries them as the step's own (`carrySaid`). The leg of a step
  and the corner held before its first line (`CORNER_CLEAR_M`) run from the step before it that
  speaks. A fix that already says a line of the silent step's own (the stop's approach) leaves
  the next step to the fix after. Held until the car reaches the silent step, a turn 250 m past
  a rename gets its first line at 260 m instead of 450 m, an exit with a rename in its last two
  miles loses its two-mile line, and a start or a fork followed by a rename loses its "Continue
  on" line. The prepared lines (`upcomingPrompts`) and `NavReplay` follow the same rule. Dial
  `lookPastQuiet` (on).
- A roundabout's exit step right after its entry is silent too (`NavEngine.ringExit`): both
  carry the same words, so it spoke the roundabout twice, its line at the exit cut the entry's
  off inside the ring, and as the entry's "then" it named the same roundabout again. The chain,
  the stop leg and the prepared prompts pass over it (`NavEngine.quiet`). An exit step after
  anything but its entry (a route that starts in the ring) still speaks. The drive camera still
  frames the exit (`NavTurnTarget`).
- A roundabout said at its near band by its own approach has no line at its entry, only the
  buzz: the words would be the same, about 10 s later, while the driver is yielding. The entry
  line still comes when it carries the step after the roundabout (a "then" or a due step), or
  when its near band was only taken as said by another turn's "then" (`chainedBands` holds 1).
  A drive's town turn names it on its near line and leaves its near line to be said after the
  corner, so that roundabout is said twice and not at its entry: said there too it was three
  times in about 15 s. `upcomingPrompts` leaves it out too.
- On a drive a roundabout's or U-turn's far line that comes due less than `FAR_NEAR_GAP_S` (12 s)
  before its near band is not said (`NavEngine.farNearHold`): the near line is the step's one
  approach line, with its lanes and its distance, then the buzz at the entry. Both lines of such a
  step keep their distance, so a step shorter than its far band said the same words twice a few
  seconds apart ("In 800 feet, at the roundabout, take the 1st exit" and 9 s later "In 500 feet,
  ..."). The time is taken at `TOWN_PACE_MPS` (15 m/s), or the car's speed when faster: a car
  pulling away from the corner before the step reads slow on the fix the far line comes due, and
  at its own speed the gap looked long. In town the rule is then the step's length against its
  bands, a far line due less than 180 m before the near band, which only a short step has (the
  bands are 250 m apart), and `upcomingPrompts` prepares the line `update` says at any town speed.
  For these steps it takes the place of `BAND_MERGE_S`, whose far line, its distance rounded up to
  10 m, still left the near line to come. Every other step is left alone: a drive's town turns,
  exits, forks and keeps have no distance on their near line, as Google's, and a continue with a
  lane fork or a lone roundabout exit keeps its far line. Dial `farNearGapS` (0 turns it off). On
  a Davis fixture, a roundabout 270 m past a turn: one line 150 m out at 6 or 11 m/s, and with
  the car slowed to 5 m/s for the turn and pulling away at 1.5 m/s², where it was two 8 to 10 s
  apart; 400 m past a turn on a 20 m/s leg, one line at a steady 20 m/s and pulling away at 2
  m/s²; 1500 m past it, both lines. `FarNearGapTest`.
- Maneuvers more than `PASSED_SLACK_M` (75 m) behind are caught up silently.
- Lights and stop signs in directions (Settings > Navigation, pref `nav_traffic_lights`, on by
  default, `NAV_TRAFFIC_LIGHTS_DEFAULT`; a switch set either way keeps its value; "go past this light" is in English, Hungarian, Romanian and Persian, "at the light"
  and the stop-sign phrases in English only). Not on a walk (switch `walkLightCues`,
  `WalkDials.lightCues`): they are a road user's landmark, and a walk neither looks them up nor
  asks Overpass for them. Drives and rides keep them. With it on, `NavController.lightCues` reads the
  signals and stop signs along each route the drive takes up and `RouteGeometry.enrichWithLights`
  marks them on the left and right turns, sharp ones included (`LIGHT_TURNS`; never a ramp, fork,
  merge, roundabout or continue), within `LIGHT_APPROACH_M` (800 m) before the turn. Each step
  is placed at the line's vertex nearest its point within `STEP_PLACE_WINDOW_M` (150 m) of where
  the step lengths put it (scaled to the line's length), when one is within `STEP_PLACE_OFF_M`
  (30 m); else at the nearest vertex on the whole line. A route that comes back along the same
  road finds each turn on its own pass (`OsrmRouterTest.anOutAndBackRouteKeepsItsLightOnTheWayBack`).
  - signals within `LIGHT_SNAP_M` (25 m) of the line, one per junction (`LIGHT_CLUSTER_M`, 30 m),
    as `Maneuver.lightsBeforeM` (meters before the turn). A signal within `LIGHT_CLUSTER_M` of
    the turn is the turn's own and sets `Maneuver.lightAtTurn` instead. One within
    `LIGHT_CLUSTER_M` of the step before's corner is that corner's and does not count. Any other
    signal within `CROSSING_SIGNAL_M` (25 m) of a railway level crossing on the line (within
    `LIGHT_SNAP_M`) guards the crossing and does not count: a crossing's signal just before the
    turn's junction said "Go past this light. Then, at the next one, turn right". A crossing's road
    signal stands at its stop line, at least 15 ft (4.6 m) from the nearest rail, so across two or
    three tracks it is within about 15 m of the crossing's node; a junction 25 m or more past the
    tracks keeps its own light. The crossings come with the signals (`RoadFeatures.controlsAlong`
    kind `R`, or the Overpass fallback, `OverpassTrafficSignals.fetchAlong`, which asks for
    `railway=level_crossing` too). A signal tagged `traffic_signals=level_crossing` is a crossing
    in both: the bake writes it as `R` (`scripts/road_features_tsv.py`), and Overpass's `kindOf`
    reads it so. Files baked before keep it as a signal, and the distance rule covers them;
  - stop signs the route stops at, by the map's rule (`RouteProjection.stopIsOnRoute`: on the
    line, its road running the way the car comes in), one per junction, as
    `Maneuver.stopsBeforeM`. One within `STOP_AT_TURN_M` (30 m) before the turn or
    `STOP_PAST_TURN_M` (5 m) past it, judged against the approach's heading, sets
    `Maneuver.stopAtTurn`. The sign holding the street turned onto, and a junction node's sign
    holding the minor road the car turns onto, run across the approach and are left out. Signs
    less than `STOP_AT_TURN_M` past the step before's corner are that corner's, or hold the
    traffic coming the other way, and do not count: a lot entrance just round a corner said "at
    the stop sign" for the corner's sign. A sign with no known road counts past the turn only
    within `STOP_NO_ROAD_PAST_M` (1.5 m), on the junction's own node. The turn into a parking lot
    (worded by `ParkingLotTurn.wordDestination`) and every turn after it take no stop sign: a sign
    by the entrance or between the aisles holds the lot's own traffic, and a turn into a lot said
    "At the stop sign, turn right into the parking lot" for one.
  The marked copy goes to the session through `applyEnrichedRoute`; it has the same line, so the
  route observer writes no trip block and fetches nothing again. Instruction text is not
  changed. Nothing asks again for the same line, so a copy that lands after the route was copied
  with fresher traffic, or while a reroute is out, is not dropped: once no reroute is in flight,
  its marks go onto the route being driven when that still has the line and the steps the lookup
  began from (`NavSession.withLightsOf`). Dropped, the route would run without its light and
  stop-sign cues to the end.
- `NavEngine.lightCue` picks the cue for each line when it is spoken. A light counts as ahead when
  the car has at least `LIGHT_AHEAD_MIN_M` (20 m) to go to it. No line further out than
  `LIGHT_SPEAK_MAX_M` (800 m) gets a cue. The near line is the one said at the near band, or one
  the near band is merged into (`BAND_MERGE_S`); the one-approach line at speed is a near line.
  - A turn at its own light: "At the light, turn left onto ..." (`NavStrings.atLight`) on the
    near line, the line at the turn and the "then" of the line before, whatever lights come
    first. The far line says "At the next light, turn left onto ..." (`atNextLight`, English) in
    place of the distance, lanes and all, when no other light comes first. With exactly one light
    first, at most `PAST_THEN_NEXT_MAX_M` (400 m) ahead of the car, it says "Go past this light.
    Then, at the next one, turn left onto ..." (`pastThenNextLight`, English), as Google says it
    with that light about 150 m ahead. With more lights first, or the one further off, it says the
    distance. Google, on the Sacramento fixture drive: "At the next light, use the right two lanes
    to turn right." for the light at the end of an exit ramp, and the distance where lights came
    before the turn's own.
  - A turn at a stop sign: "At the stop sign, turn left onto ..." (`atStop`) on those same lines.
    The far line says "At the next stop sign, turn left onto ..." (`atNextStop`) in place of the
    distance, when no other stop sign comes first; with one first it says the distance.
  - Otherwise, exactly one light between the car and the turn, at most `GO_PAST_MAX_M` (200 m)
    before it: "Go past this light, then turn left onto ..." (`passLights`, `lightThen`) on the
    near line only. Two or more lights, or one further back (side streets between), say nothing.
  - A language with no "at the light" phrase says "go past" where it can.
- A lane prompt, a line that names a stop after it and the arrival cue take no cue. A line that
  names the next turn ("then") takes "At the light" or "At the stop sign" for its own turn only,
  which add no second "then". A "then" carries its own turn's cue unless it has lanes to say. The
  shorter voice settings (`SpokenDetail`) say no cue. `upcomingPrompts` words the same lines.
- The signals and stop signs come from the region's road-features file (the `road-features`
  release, one per catalog region), which the phone fetches the first time a route or the map
  needs it. Where the catalog has no region, the public Overpass server is asked for the signals
  of the first route of a drive only, and there are no stop-sign cues. With the switch off
  nothing is looked up.
- Logcat `VelaDirections` prints how many steps got a light or a stop sign, how many
  stops have been passed each time one is counted, and every route the drive adopts (at the
  start and each swap) with its typical and live time, the sum of its steps' times, and its leg
  times when it has them: the figures the bar shows come from these.
- Arrival fires within `ARRIVE_RADIUS_M` (25 m) along the route of the arrive maneuver, within
  `ARRIVE_PROX_M` (40 m) straight-line of it, or with under 50 m of route left while stopped and
  within 60 m straight-line. Those three run on the last step. On any step, a car stopped with
  `END_PARK_ALONG_M` (60 m) or less of route left and within `ARRIVE_PROX_M` of the end, for
  `PARK_STILL_FIXES` (10) fixes in a row (`NavState.stillFixes`), has arrived: the step does not
  move on at a standstill, so a car parked short of a last turn into a lot never reaches the
  last step. The count keeps a car waiting to turn in from arriving at the entrance.
- Walking off counts as arriving (`WalkAwayArrival`, driving with no stop ahead). Standing still
  (`STILL_MPS` 0.5 m/s) for `PARKED_S` (15 s) within `RADIUS_M` (250 m) straight-line of the
  destination sets `NavSession.walkWatch`; `NavigationService` then collects `WalkSense.steps`
  into `NavSession.onWalkStep`, and `STEPS` (16) within `WINDOW_S` (15 s) arrive with no voice
  line. `DRIVING_MPS` (4 m/s) or leaving the radius resets it and the sensor stops. Not in replays.
- The arrival line is "Your destination is on the left/right" when the arrive step has a side,
  else "You have arrived". OSRM and Valhalla put a side on their arrive step; the on-phone router
  and a route named from Google's line do not, so `NavEngine.withArrivalSide` gives one where a
  route enters the session (`NavSession.start`, and `driveable` for every reroute, recheck and
  stops replan): the destination pin against the line's last `SIDE_SPAN_M` (25 m), as `stopSide`
  reads a stop, and the step's words say it. A pin within `SIDE_MIN_OFF_M` (5 m) of the line
  reads `Place.addressAt` instead when it has one: where the pin's address stands, the house the
  reverse lookup matched (3.1, Reverse geocoding), kept when the lookup has a house number and the
  house is `ADDRESS_AT_MIN_M` (5) to `ADDRESS_AT_MAX_M` (150) m off the point. It is never saved, and the
  session keeps it for reroutes (`NavSession.addressAt`). Google reads an address's own house
  the same way: for a point on the road it said the side the house is on. With neither, or an
  arrive step that has a side, the route is left as it was. OSRM (`MINIMAL_RELATIVE_DISTANCE`)
  and Valhalla (`street_side_tolerance`) use the same 5 m.
- A destination pin more than `SIDE_MIN_OFF_M` past the end of the line and within
  `ARRIVE_AHEAD_DEG` (35 degrees) of straight on has no side (`NavEngine.aheadAngle`): the car
  drives toward it, so the approach says "You will arrive at your destination" and the arrival
  "You have arrived". The side test alone read only the sign of the pin's offset, and a big-box
  store whose door lay across the lot ahead, a little to the right of the line ending in the lot,
  was "on the right". OSRM's own cone for "straight" at the arrival is 45 degrees; at 35 a pin
  16 m ahead and 16 m to one side of the end (44 degrees) keeps its side. Straight on is
  the chord over the line's last `ARRIVE_DIR_M` (8 m): the chord over the last 25 m, across a
  short stub into a lot or a driveway, read pins abeam of the end as ahead. When those 8 m bend
  more than `SIDE_MAX_BEND_DEG` at their middle (a stub shorter than them), the rule is skipped
  and the side is read as before. A pin beside the end or behind it keeps its side, so a shop
  beside the last aisle of a lot is still on its side. A side the router read against its own
  line (an OSRM, Valhalla or on-phone route) is taken away only within `ARRIVE_AHEAD_ROUTER_DEG`
  (20 degrees): a house 30 m past the end of the street and 12 m to the right stays "on the
  right". On Google's line the arrive step can carry the open router's side, read at the end of
  the open router's own line, and the 35 degrees stand. On a Davis fixture lot: a door 90 m on and
  20 m across from the end of the entrance drive, or 80 m on and 35 m across past an aisle turn,
  is ahead; a shop 30 m beside the last aisle is on the left; a pin 15 m beside the end of a 12 m
  stub is on its right. `ArrivalSideTest`. Of the 75 recorded drives (`DriveReplayTest`), one
  arrival loses a side (a pin 19 m ahead and 3 m across). Dials `arriveAheadDeg` (0 turns it off) and `arriveAheadRouterDeg`.
- A trip whose last turn is a left or right onto a way with no name or ref, `DRIVEWAY_MAX_M`
  (150 m, the reach of `ARRIVE_THEN_M`) or less from the end, ends up a driveway
  (`NavEngine.endsDownDriveway`). When its side, the router's or the pin's, is against that turn
  ("Turn left. Then your destination will be on the right"), the arrive step says no side
  (`drivewaySideContradicts`): read from the driveway's end, the side places the house against the
  driveway, while the driver hears it on the street as the side of the street. A side that agrees
  with the turn is kept, and so is one in a parking lot (a turn worded into a lot among the last
  `LOT_DEST_TURNS` turns within `LOT_DEST_BACK_M`), where the place can stand across the last
  aisle from the turn into it.
- The side is the route's, and inside `DEST_ZONE_M` nothing reroutes, so a car that reaches the
  destination another way there (another aisle of the lot, the far entrance, a U-turn) would hear
  a side read from a line it did not drive. The arrival says "You have arrived" instead when the
  last clear reading in the zone (`NavState.endOffLine`) had the car more than `SIDE_OFF_LINE_M`
  (20 m) off the line on `SIDE_OFF_FIXES` (2) fixes in a row, latched off route, or moving at
  `SIDE_COURSE_MPS` (2.5 m/s) or more over `SIDE_AGAINST_DEG` (120) off the line's direction. On
  the line moving within `HEADING_OFF_DEG` (60) of its direction, the side is said again. A
  single fix off the line, a slower car, and a course between 60 and 120 degrees (a corner just
  before the end, the GPS course turning late) change nothing. The reading only picks the
  arrival's words: rerouting and the zone are as above.
- The destination's approach prompt reads the same side (`NavStrings.destinationWillBe`): "Your
  destination will be on the right", or with no side Google's "You will arrive at your
  destination" (English; "will be ahead" in the other tables). Said "ahead", it contradicted the
  arrival line that named a side. On a drive, a destination within `ARRIVE_THEN_M` (150 m) after a
  quiet turn is that turn's near line's "then", as Google's (it did so 20 m and about 100 m on,
  and gave a destination 180 m on its own line): "Turn right onto Kadema Drive. Then
  your destination will be on the left"; it then has no approach line of its own
  (`chainedBands` 0 and 1), only the line on arriving. A language whose `thenAfter` adds nothing
  (Dutch, Swedish and Japanese have no "then") says the turn alone, and the destination keeps its
  approach line.
- ETA sums the remaining step durations, the current leg pro-rated, times the route's traffic
  ratio, then times `etaScale`. It is never remaining distance over average speed, unless the
  steps carry under 70% of the route's duration. So every fold of one step into another (a
  via's boundary steps and an exit complex in `RouteGeometry`, the on-device chain's leg
  joints, renames) keeps the folded step's time as well as its length; a via's DEPART carries
  the minutes from the stop to the next turn; without it a trip through one stop reads a fifth
  short.
- Turn card shields (`TurnCard.roadSigns`, `core/nav/TurnCard.kt`): the exit tab (`EXIT_RE`: a number with
  a digit after "exit" or the Romanian "ieșirea", so "the 1st exit onto" makes none), the
  maneuver's own ref with Google's direction (`shieldRef`) and every route number in the
  instruction text, deduplicated by `routeKey` (the shield's kind from `parseRouteRef` and its
  number: "SR 113", "CA 113" and a name's "Hwy 113" are one state route; a label of no known kind
  keeps its letters and number; a trailing direction is dropped), three at most. The card text
  writes "State Highway" as "State Hwy", so without the kind a state route showed two badges. A
  bare "Hwy 71" in the text says no system and joins a shield with the same number ("SH 71",
  "US 50"); with none, it is a shield of its own. A number with an ordinal ("12th St") is a
  street's, and so is a compass pair (NW, NE, SW, SE) and a number with a street word after it
  ("SW 3 Rd"); "NE 2" alone is Nebraska's route 2. A capital letter written against the number is
  part of it (`parseRouteRef`): US 31W and US 31E, I-35E and I-35W are routes of their own, each
  with its shield and key; a direction follows a space ("I 5 N"). A business, alternate, bypass,
  spur, loop, truck or connector route ("I 80 Business", "I 80 BUS"; `routeQualifier`) is not its
  number's main line: a plain chip with its banner written short ("I 80 BUS", `shortQualifiers`),
  its own `routeKey`, so it neither merges with the main line's shield nor hides the current
  road's, and no route shield on the map (`RouteShields`). A frontage road ("I 5 Frontage Road")
  is no route. An exit's own ref is not drawn when it is the road being driven (`TurnCard.aheadRef`): the
  exit leaves that road, and the card read it as the road ahead; a sign that names the road still
  gives its shield ("Take exit 52 to stay on I 80"). A
  historic route ("US 40 Hist", `isHistoricRef`) gets no shield, on the maneuver or as the
  current road: it is not signed as the route, and Google's card shows none. A ref whose number
  runs to five digits or more (`isRouteId`, `ROUTE_ID_DIGITS`; "CO10000") is a road's ID: US and
  Canadian route numbers have at most four digits and a letter, and a county road's ID whose
  prefix was also a state's code drew a state shield. It is no route anywhere: no shield on the
  card or the map, nothing in the road pill or the car's road name, and no "onto" in the step's
  words or voice. The open router's, Valhalla's and the offline router's steps and the tile names
  drop it where it comes in (`signedRefList`, `signedRef`), and the card, the pill and the map
  shields skip it too. Dial `routeIdDigits` (11.5). The card's
  "then" row skips a roundabout's own exit step and shows the maneuver after it at the summed
  distance, and swiping ahead or back passes over that step (`CardSteps`, `core/nav`). The glance
  screen and the car's "then" follow the same rule.
- Turn glyphs come from one table, `maneuverGlyph` (`ui/nav/ManeuverGlyph.kt`), for the turn
  card, the step list, picture-in-picture, the notification and Android Auto (`NavGlyphs`).
  Ramps, forks and keeps draw the slight-left or slight-right arrow: a glyph that also drew the
  branch not taken read as a sign allowing either way. Merges keep the merge glyph and
  roundabouts their ring.

#### Rerouting

```
REROUTE_COOLDOWN_MS         10_000   minimum gap between adopted reroutes (a recheck's heal does not count)
REROUTE_FETCH_TIMEOUT_MS    20_000   an urgent attempt's deadline
REROUTE_LADDER_TIMEOUT_MS   40_000   an escalated attempt's deadline
REROUTE_ESCALATE_AFTER           2   failed urgent attempts before the full ladder
REROUTE_STUCK_GRACE_MS       5_000   past deadline plus this, a running job is abandoned
REROUTE_FINISH_RESERVE_MS    4_000   kept from the deadline for naming and adoption
REROUTE_NAME_SLACK_MS          500   naming gives up this long before the deadline
REROUTE_SPEAK_MIN_MS        30_000   "Rerouting" is spoken at most this often
REACH_TOLERANCE_M              500   an adopted route must end this near the destination
BACK_ON_COURSE_HITS              2   consecutive on-route fixes that discard a reroute
URGENT_OSRM_TIMEOUT_MS       6_000   the one urgent OSRM call
URGENT_GOOGLE_GRACE_MS       2_500   urgent wait for Google once OSRM answered
URGENT_DEFAULT_BUDGET_MS    16_000   an urgent fetch given no budget
PHONE_FIRST_ONLINE_WAIT_MS   2_500   urgent wait for OSRM before the on-device route is taken
PHONE_FIRST_ONDEVICE_WAIT_MS 4_000   how long past that the on-device search may still take
LADDER_OSRM_TRY_MS           8_000   one escalated OSRM try
LADDER_OSRM_SHARE             0.55   share of an escalated budget OSRM may spend
LADDER_SNAP_RESERVE_MS       6_000   an escalated fetch stops waiting for Google this early
REACH_S                        5.0   a driving reroute's first turn must be this many seconds away
REACH_MIN_M                     25   and never closer than this
LATE_TURN_PAST_M                10   an ask again waits until the car is this far past that turn
LATE_TURN_ASKS                   2   asks again for one reroute when its first turn is out of reach
TOOK_TURN_M                     15   the car took that turn after all within this of the line...
TOOK_TURN_PAST_M                 5   ...at least this far past it...
TOOK_TURN_DEG                   45   ...going within this of the line's way
LATE_TURN_MIN_LEFT_MS        1_500   deadline a turn-round ask again must leave after its wait
REROUTE_COOLDOWN_UNJOINED_MS 3_000   the gap after a reroute whose route the car never joined
JOINED_M                        50   meters along an adopted route that count as joining it
BACK_ASKS                        2   asks again for one reroute whose route turns the car round where it is
BACK_ASK_WAIT_MS             3_000   the wait before each of them
BACK_ASK_MIN_MPS               4.0   only while the car moves at least this fast
HELD_COURSE_MAX_M               25   a stopped car keeps its moving course this far from where it showed it
TRACK_KEEP_M                   300   the car's own track kept for the turn-round test
START_REPLAN_M                 150   Start this far from the route plans again from the car, quietly
```

- Start away from the route: when the car's last live fix (accuracy 50 m or better) is more than
  `START_REPLAN_M` from the route line, `NavSession.start` plans again from it at once, through
  `reroute` with the car's course while it moves at 3 m/s or more (`from`, `fromCourseDeg`;
  `StartFix`). The phone's Start (`launchNav`) takes its live fix; the car screen's Start takes
  the newest of the system's last GPS and network fixes that is under `StartFix.MAX_AGE_MS`
  (12 s) old and 50 m or better (`LocationProvider.startFix`), and none from a previous session,
  so a coarse network fix does not set off a replan from the wrong place. Its route preview plans
  from the same fix, or the plain last-known one without it. Until that answer lands
  (`quietStart`) there is no chime, no "Rerouting", no buzz and no prompt or turn haptic for the
  old line, and the opener is said for the route that lands, or for the old one when the fetch
  fails or is discarded. A pause drops that replan and the hold with it, and so does a stops edit,
  which plans again itself, so the drive is never left silent. The adopted block's reason is
  `start-replan`. A new session also clears the last drive's reroute timers, so its cooldown
  cannot skip this replan.
- Start off the line, in a parking lot or up a driveway (`StartJoin`, DRIVE only): the route
  begins on the road and the car has not reached it, so leaving it is no reason to reroute. A
  drive's first route, and the route its start's replan lands (live or in a replay's swap),
  begin with `NavState.joinPending`. The first fix of `FIRST_ACC_M` (20 m) or better, among the
  first `FIRST_FIXES` (5), decides: on
  the line (within `StartJoin.JOIN_M`, 20 m), or at `AWAY_MPS` (8 m/s) or faster, the drive is on
  its route; otherwise, until the car is within 20 m of the line moving its way (at the heading
  term's speed, under `HEADING_OFF_DEG` off the line's bearing), the engine counts no off-route
  hits: no "Rerouting" and no reroute. A wider first fix decides nothing, so a car at the curb on a
  poor fix is not taken for one in a lot, and a good fix that comes later is not where the car
  started and decides nothing either. A car waiting at the lot's exit short of the street, or
  crossing the line out of the exit lane, has not reached the route yet. It ends too when the car
  is within 20 m of the line at the heading term's speed for `ON_STREET_FIXES` (2) fixes,
  whichever way it points (on the route's own street the wrong way is a wrong way, not a lot); when
  it is inside the drive's off-route corridor (18 + 2 x accuracy, at least 24 m, and never past
  `WRONG_WAY_MAX_M` (40 m), so a poor fix does not reach a lot's frontage aisle) going
  `WRONG_WAY_DEG` (120 degrees) or more off the line's way at the heading term's speed for
  `WRONG_WAY_FIXES` (2) fixes in a row (the wrong way along a road beside the route's street; a
  lot's exit lane meets the street square on, at 90 degrees, and does not count); or when it has
  gone another way: after `GRACE_S` (90) fixes, `AWAY_M` (300 m) farther from the route's
  first point than where it started, or farther from the line than the nearest it came
  (`NavState.joinOffM`) by `AWAY_GAIN_M` (40 m) at `AWAY_MPS` or faster, or by `FAR_GAIN_M` (90 m)
  at any speed. The off-route rules count from that fix. A route a re-check swaps in keeps the
  state (`swapState`). On a Davis fixture, a car leaving a lot 70 m north of its street through
  the aisles at 4 m/s was off route on its second fix; with the rule it reached the street with no
  reroute, and a wrong turn after that rerouted on the second fix past it, as without the rule. A
  car started 25 m off the street that drives it the wrong way at 7 m/s, or down the exit lane and
  the wrong way at 12 m/s, is rerouted within a few fixes of reaching it, one driving the wrong
  way along a road 25 m beside it at 7 m/s within 4 fixes (32 without the corridor count), and one out of
  the lot's back exit at 6 m/s once 90 m farther from the street; held until the grace ran out
  they waited 40 to 60 s. Below the heading term's speed the course is not read, so a car creeping
  the wrong way beside the street at 4 m/s is one in a lot's aisle until the gain, the distance or
  the grace ends it. Of the 75 recorded drives (`DriveReplayTest`), two start in a lot: one is no longer
  rerouted before it reaches its route, and one that leaves the lot the other way is rerouted a few
  seconds later than before. The trip notes `start: off the route's line, no reroute until the car
  reaches it`, then `start: on the route's line, off-route rules on` or `start: away from the
  route's line, off-route rules on`. Dials `startJoin`, `startJoinM`, `startJoinS`,
  `startJoinAwayM`, `startJoinMps`, `startJoinGainM`, `startJoinFarGainM`, `startJoinAccM`,
  `startJoinFirstFixes`, `startJoinWrongFixes`, `startJoinWrongDeg` (11.5). `StartJoinTest`.
- A reroute asked before the car has been on its route since the start (the engine's on-route
  streak never reached 1), within `StartJoin.GRACE_S` plus `QUIET_SLACK_FIXES` (10) fixes of it,
  counted in fixes as the grace is, plans again quietly, as a start away from the route does:
  `reroute` sets `quietStart`, so there is no chime, no "Rerouting" and no buzz, and the adopted
  block's reason is `start-replan`. Unlike the start's own replan it keeps the engine's lines
  (`quietFromDrive`): the engine mutes them itself while off the route and marks them said when it
  says them, so a car back on the line during the fetch would lose one. The route that lands opens
  as a rolling start does (`rollingOpener`): "Continue on X", or nothing and the first step with
  its distance on the next fix, or, with the car off its first stretch, the first step alone with
  no "starting navigation" again. A failed or discarded one says nothing, since the drive's own
  opener was said, and a pause, a stops edit, the end of the drive or an abandoned stuck fetch
  ends it. A start gets one: its route keeps the fixes counted since the start (`joinFixes`, so
  no new 90 s grace) and the quiet window keeps counting from the start, and a car still off the
  route it gave hears "Rerouting" at the next reroute, so a car in a deep lot is not planned
  again over and over, each time with a fresh grace (`StartJoinTest`, a lot 160 m deep). On a Davis fixture, a car started 130 m from the route's start at 20 m/s, going away
  from it, was off route on its second fix and heard "Rerouting" first (`StartJoinTest`); a start
  pressed farther than `START_REPLAN_M` plans again this way already. Once the car has been on its
  route, leaving it says "Rerouting" as before. The trip notes `start: the car has not been on the
  route, planning again from here quietly`. Dial `startQuiet` (11.5).
- Start while already rolling along the route: within `START_ROLLING_M` (40 m) of the line and
  going within `START_ROLLING_DEG` (45) of its way (`rollingOpener`; the course is passed only at
  3 m/s or more), the opener is `NavStrings.continueOn` for the road the departure names
  ("Continue on Covell Boulevard"; a language without its own says its "continue onto"), or
  nothing when it names none, and the first turn's prompt comes when it is due. "Start your
  route" said at speed read as being told to start what the car was already doing.
- A drive whose start says nothing (a rolling start on a departure that names no road, or an
  English start whose first spoken step is near) says that step on its first fix with its
  distance ("In half a mile, merge onto I 80 East"), unless that step's own first line is due
  within `NavEngine.OPEN_DUE_S` (8 s): its far band, or a merge's near band
  (`NavEngine.openingStepLine`). The line counts as the step's far line. A rolling start on an
  on-ramp said nothing for 27 s, until the merge's line.
- A departure that names no road says which way to set off, in a language with that form
  (`NavStrings.headCardinal`; English "Head west", as Google's): `Heading.bareDeparture` words the
  first step of every route the data source returns by its first leg's compass direction, so the
  card, the step list and the voice say it, and `Heading.withCardinal` does the same for the
  opener of a named departure spoken without its street name. Other languages keep their bare
  departure phrase ("Démarrez votre itinéraire"). "Start your route" said nothing of the way to
  go, and on foot a walker can face any way.
- Start at a standstill: the English opener is the first instruction alone, as Google's ("Head
  northeast on Covell Boulevard"); the other languages lead with their "starting navigation".
  When the first spoken step comes within `CONTINUE_MIN_M` (1.2 km) of the start
  (`NavEngine.firstSpokenM`), there is no English opener (`NavStrings.openerNearStep`): Google
  said no "Head ..." on such drives, and its first words were that step's own line, lanes
  included. A drive started at a standstill (`NavState.startContinue`, off for a rolling start
  and a track) says Google's second line once, `START_CONTINUE_M` (100) to
  `CONTINUE_WINDOW_M` (300) m along its first road while it is still short of the first step:
  "Continue on Covell Boulevard for three quarters of a mile" (`startContinueLine`; the road is
  the departure's route label or name, and the rule for the length is the one for
  `continueAfter`). Google, on the Sacramento fixture drive: "Head northeast on I-80 Business
  Loop East.", then 23 s later "Continue on I-80 Business Loop East for three quarters of a
  mile." The next spoken step can be the arrival. A first road that takes another name before
  that step (`sameRoadTo`: the pill's label at the car against the one just before the step) is
  not named: "Continue for 10 miles" (`NavStrings.continueAhead`, English), as Google says it
  on a road that changes its name on the way. A route a reroute gives gets the same line by the
  same rules, as Google said "Continue for" the distance just after its own reroute.

- `NavSession.rerouteGate` allows one fetch at a time and enforces the cooldown. A job older
  than its deadline plus the grace is abandoned and a new one starts. The fetch runs on an
  unstructured scope: `withTimeoutOrNull` cannot interrupt a blocked socket read or the
  on-device search, and a fetch stuck there would otherwise block every later reroute.
- A failed fetch sets the off-route hit count back to 0 on the location thread, and so does a
  request the cooldown turned away, so the next deviated fixes ask again: the request goes out
  when the hits are back at `OFF_ROUTE_HITS` (`NavState.retryReroute`). The car stays off the
  route meanwhile, while the hits rebuild or it stands off the line. Set back to "on the route"
  as well, the car card and the wake screen (`CardSteps.offLine`) would flip between "Rerouting"
  and the old route's turn every other fix of a cooldown, and the old route's lines would be
  heard on those fixes.
- The first `REROUTE_ESCALATE_AFTER` attempts are urgent: one try per source, a budget of the
  deadline minus the finish reserve, shorter hybrid waits, no lane detail (the route is marked
  `Route.lanesShort` when a stretch was matched, and healed at a re-check, 4.6, Rechecks and faster routes), and no via-snap
  unless an avoid is on. After that the three-try ladder runs under the longer deadline. The
  failure streak resets on any adopted route and on session start and stop.
- Phone first: when `RouteEngine.covers(origin, destination, mode)` is true, an urgent fetch
  starts the on-device route beside the open router and adopts it when the open router has not
  answered within `PHONE_FIRST_ONLINE_WAIT_MS`. The on-device search gets
  `PHONE_FIRST_ONDEVICE_WAIT_MS` more, then the fetch goes back to waiting on the open router. A
  trip with stops chains its legs the same way. The adopted route is offline and trafficless,
  so the recheck heals it. On such a fetch the open router's call runs outside the fetch's scope
  (`abandonableAsync`): a scope returns only when its children have finished, and as a child the
  blocked call would hold the phone's route for the rest of `URGENT_OSRM_TIMEOUT_MS`. The call is
  canceled when the fetch returns or is canceled, and ends at its own timeout.
- Back onto the route it left (`RouteRejoin`): when a driving reroute adopts an on-device route
  and the route the car left was not one (or was itself joined, `RouteRejoin.joined`), with no
  stops left and at least `REJOIN_MIN_LEFT_MS` (3 s) of the deadline, the reroute asks again
  from the car to the old route's first step `REJOIN_AHEAD_M` (3 km) past where the car left it
  (`RouteRejoin.target`). That way back is followed by the old route's steps from that step on,
  so Google's roads, names, lanes and exits stay (`RouteRejoin.splice`, `Route.made` "rejoin=").
  It is refused when the way back ends over `JOIN_GAP_M` (40 m) from the point, or its last
  `APPROACH_M` (40 m) runs over `APPROACH_DEG` (45) off the old route's course into it (the old
  step there would be wrong), and it is kept only when no longer than the plain reroute times
  `REJOIN_MAX_LONGER` (1.15) plus `REJOIN_SLACK_M` (800 m). The joined route is offline and
  trafficless, so it is a stand-in (`RouteHeal.standIn`). OsmAnd's recalculation does the same
  with its previous route (`recalculateDistanceHelp`, 10 km).
- When the open router gives nothing, `RerouteFallback.pick` takes Google's route if it is
  already back, otherwise races Google against the on-device router inside the remaining budget.
  The route that leads is named from the tiles in what is left of the budget (`googleAlone`, 4.1);
  the rest are tagged `GOOGLE_ABBREVIATED`. A fallback's routes, and the phone-first
  routes above, are one router's answers alone: on a reroute the one that turns the car round
  least leads while it costs little more (`RouteGeometry.leastTurning`, the `turnRank` and
  allowance of the turn-round rules below), and their `RC` lines carry the same flags. The
  adb switch `debug.vela.tune.openRouterDown` at 1 (read at launch, `RouterTestHooks`) makes the
  open router answer nothing, to try these paths on a test phone. The bundle's `openRouterOff`
  does the same for every install (11, Community services).
- A reroute pins its departure heading. OSRM gets `bearings=<heading>,65` for the first
  waypoint and an empty entry for every later one; the count must match the coordinates or the
  request is rejected. Planning fetches and stationary fixes send none, and neither does a fix
  under the heading term's speed or accuracy (`NavSession.departCourse`), so a reroute from a
  crawl is not told the car points the way GPS drift says.
- A reroute that names a provisional Google route (`NavSession.driveable`, `nameRoute`) asks
  the open router with the same heading when the answer's own open routes are gone, and a snap
  it falls back to is pinned the same way and leaves out the samples within
  `VIA_ORIGIN_CLEAR_M` (150 m) of the origin (`RouteGeometry.snapVias`): they sit on Google's
  own start, which Google chose with no heading. An unpinned snap began a reroute on a cross
  street, round a block, across the road the car was on.
- Google's request carries no heading. On a fetch that has one, a Google route whose first 80 m
  run more than 120 degrees off it (`RouteGeometry.startsAgainst`, measured at the point 80 m
  along the line, not the first vertex past it) is set aside when the open router answered, so
  the hybrid cannot tell a moving car to turn around. So is one that backs up: a point of its
  first 60 m more than 12 m behind its start along the heading (`RouteGeometry.startsBehind`),
  a U-turn to the street just passed that then turns off it, which reads as sideways at 80 m.
  A reroute also passes the car's own track
  (`behind`, the last `TRACK_KEEP_M` of trusted fixes), and a route that runs 30 m or more back
  along it, within 25 m and more than 135 degrees off the way the car drove it, in its first
  400 m turns the car round too (`RouteGeometry.goesBack`): a U-turn onto either side of the
  road, or the way round a small block back to a missed turn, which starts the car's way and
  passed the heading test. A loop ramp never comes back onto the road driven and is not caught.
  A route that turns round on its own line turns the car round too (`RouteGeometry.doublesBack`):
  in its first `SELF_LOOK_M` (1,500 m), or its first leg when shorter, 50 m or more of it runs
  back within 15 m of its own earlier line, the opposite way, leaving out the 40 m just behind
  each point. That is a U-turn in the road ahead, or a turn up a side street to turn round there
  and come back, on a road the car has not driven yet. A switchback's legs part too soon to count.
  A route that loops off its road and back counts as turning round further on too
  (`RouteGeometry.loopsBack`), when the loop starts in its first `LOOP_LOOK_M` (5,000 m), or its
  first leg when shorter, and past its first `LOOP_SKIP_M` (100 m), which is the way out of a lot
  that every route from there shares. Either 50 m or more of the line runs over its own earlier
  line again the same way, within 15 m, at least 100 m along from it (off the road, round, and
  back on behind where it left); or `LOOP_TURNS` (4) or more plain turns, each within
  `LOOP_SHORT_M` (120 m) of the last, are followed within 1,500 m by 50 m or more of line that
  runs along the line from before them, either way, within 25 m and 45 degrees (round a small
  block and back onto the road it left). Off a divided highway and back down its far side, the
  second turns the car round where one turn at the end of the ramp would; `doublesBack` reads
  15 m and 1,500 m and sees neither the far carriageway nor the next exit. The second shape reads
  the route's steps, so it can miss a cluster in Google's short steps, which leave turns out. A crossing is not
  along the road, a jog through a town grid never comes back, and a road left and joined again
  further on is a detour, left to the times.
  The track starts where the car last turned round (`RouteGeometry.sinceTurnRound`): its newest
  stretch more than 135 degrees off the car's course, and everything before it, is left out.
  Kept whole, the track of a car that had made its own U-turn read every route on back down the
  road as turning it round again, and the reroute waited out both back re-asks.
  Both routers' routes are tested (`forwardPick`) and ranked (`turnRank`): one that goes on
  beats one that turns the car round further on (round a block, back from the next exit), which
  beats one that turns it round where it is (`startsAgainst` or `startsBehind`), while it costs
  no more than the allowance below over the best. When the open router's best turns round, the
  lowest-ranked of its alternates within that allowance leads, and Google's best is set aside
  only for an open route ranked below it. `forwardChoice`
  limits what that may cost: a Google route of a lower rank within `FORWARD_MAX_EXTRA_S` (180 s)
  or `FORWARD_MAX_EXTRA_SHARE` (8 percent) of the best one, else the open router's route when it
  is that close without traffic, rank by rank, else the best route, turn-around and all. The open router's
  time is first put on Google's clock (its length at the best route's average speed, factor
  held to 0.5 to 3), because its own free-flow time runs fast. The open router's route taken
  that way keeps the set-aside best route's clock and traffic (`applyTraffic` with `speedCal`,
  spans carried where the roads are shared), as a trip through stops does when Google's detour
  is not taken. Without them its ETA stayed short until the recheck's heal.
- A reroute's answer that leads with the open router's own route, not Google's line, is a
  stand-in for it (`Route.standIn`, `RouteHeal.reroutesStandIn`, the `RD` flag `standIn`) when
  Google gave no route in time, when Google's best route goes another way (`HybridRoute`
  stretches) that was not named within the wait (`HYBRID_WAIT_URGENT_MS`, 1.5 s, on an urgent
  attempt), or when the open route loops (`loopsBack`). The urgent attempt does not wait longer
  for Google's line: the route is adopted at once, and the re-check replaces it with Google's
  line at once, on another course too (Rechecks below). A route taken because every Google route
  turned the car round is not a stand-in unless it loops: the reroute chose it. Nor is one with an
  avoid on.
- A driving reroute's first turn must be one the car can still make. A turn, sharp turn, U-turn,
  roundabout entry, ramp, exit, fork or keep (`NavSession.firstTurnAheadM`, `PLACED_STEPS`; a
  ramp or a fork needs the car in its lane) under `REACH_S` seconds away at the newest
  trusted fix's speed, and never under `REACH_MIN_M`, is out of reach (`turnOutOfReach`, only at
  `HEADING_MIN_MPS` and up). The first line is said after "Rerouting", a second or more after
  the route lands. Such a route is still adopted at once, as Google shows its new route at once,
  with that turn's lines taken as said (`lateQuiet`: `chainedStep` and every slot in
  `chainedBands`), so the banner shows it and the voice does not say it after the car has passed
  it. Then `followLate`, a job of its own so a reroute the car needs meanwhile is never held up,
  waits until the car is `LATE_TURN_PAST_M` past that turn at its speed (`lateTurnWaitMs`, under
  7 s), asks again from the newest trusted fix and its course (`askReroute`, the reroute's own
  fetch), and swaps the answer in without a word (`adoptRecheck`), up to `LATE_TURN_ASKS` times
  while each answer's first turn is still out of reach. It stops when another route took over
  (another line: the route's copy with its lights or fresher traffic is the same route;
  compared by object, lights landing after the reroute would stop every re-ask),
  when no answer comes, or when the car took the turn after all (`tookFirstTurn`: within
  `TOOK_TURN_M` of the line, `TOOK_TURN_PAST_M` past the turn, and within `TOOK_TURN_DEG` of the
  line's way; the engine's own step count is no help, since a car that drove past the turn is
  inside the off-route corridor for a few seconds and the engine has counted it passed). Asked at
  once from the same fix, the answer is the same turn. Pinned to the heading, the open router
  sends a car that has to turn round into the nearest side street, which can be a meter ahead
  when the route lands; leaving a parking lot, every answer's first turn is an aisle, and waiting
  for a better answer before showing any left the car with no route for 12 s.
  `LateTurnSessionTest`.
- A route that still turns a moving car round where it is (at `BACK_ASK_MIN_MPS` or more, by
  `startsAgainst` or `startsBehind` against its newest course) is not shown or said when no
  route that turns round less was offered: the fetch waits `BACK_ASK_WAIT_MS` and asks again
  from the newest trusted fix, up to `BACK_ASKS` times, then takes the last answer. A route
  that turns round further on is taken at once, and so is a turn-round when a route that turns
  round less was offered and cost more than the allowance (`TurnRoundVerdict.lessCostsMore`,
  filled in by `directions`): from a few seconds on, the answer is the same.
- A car stopped at a light points the way it was going: a reroute from a fix with no course
  keeps the last moving course while the car is within `HELD_COURSE_MAX_M` of where it showed
  it (`NavSession.heldCourse`). Unpinned, both routers sent a car back the way it came from a
  stop, and it pulled away the other way. Once the car is `HELD_TURN_CHECK_M` (10 m) from that
  point, the bearing of the newest 10 m of its track must be within `HELD_TURN_MAX_DEG` (45
  degrees) of the course (`RouteGeometry.courseStillHeld`), or the reroute goes unpinned: under
  the heading speed a car crawls round a corner or turns in the road and shows no course.
- A reroute whose route the car never joined (under `JOINED_M` along it when it went off
  again) is followed by `REROUTE_COOLDOWN_UNJOINED_MS`, not the full cooldown, once: the next
  waits the full time, so a fix biased off the road still settles.
- A reroute that lands after the driver is back on the original route is discarded
  (`route === fromRoute && onRouteStreak >= BACK_ON_COURSE_HITS`). One grazing fix is not enough.
- A provisional route is never driven raw. `NavSession.driveable` names a provisional top
  candidate. If naming fails, a full-stepped route from the same reply is preferred even when
  slower.
- A reroute that could not include the remaining stops is still adopted. The stops stay in the
  plan and the voice says so.

#### Rechecks and faster routes

```
RECHECK_INTERVAL_MS          120_000   each wait drawn +/-25% (Jitter), redrawn per recheck
DEGRADED_RECHECK_INTERVAL_MS  20_000   while the route is degraded, same spread
DEGRADED_FAST_TRIES                6   then back to the normal interval
CRAWL_RECHECK_INTERVAL_MS     45_000   while the car crawls (NavSession.crawling), same spread
CRAWL_FAST_TRIES                   4   per crawl, then back to the normal interval
CRAWL_RESET_MS               120_000   a crawl this long over starts the count again
CRAWL_WINDOW_MS               60_000   progress along the line is judged over this
CRAWL_FRACTION                  0.35   under this share of the step's own pace is a crawl
CRAWL_MIN_PACE_MPS                12   a step timed slower than this never counts
CRAWL_SIGNAL_AHEAD_M             200   a light, stop sign or step this far ahead excuses it
CRAWL_SIGNAL_BEHIND_M             30   ... or this far behind where the window started
NETWORK_BACK_MIN_GAP_MS       10_000   NavSession.onNetworkBack at most this often
MIN_RECHECK_DISTANCE_M         1_500   no recheck this near the destination
SAME_COURSE_M                    250   a candidate within this of the current line is the same course
FASTER_THRESHOLD_S                90   minimum saving before a route is offered
MIN_PLAUSIBLE_ETA_FRACTION       0.4   a candidate under this share of the time left is not offered
STAND_IN_RETRY_MS             15_000   a stand-in whose new first turn was out of reach asks again after this
STAND_IN_TURN_RETRY_MS         6_000   a stand-in whose Google route turned the car round asks again after this
STAND_IN_TURN_WAITS                4   such asks per stand-in route
RouteHeal.SWAP_MIN_M             300   a re-check's route keeps to the line this far ahead to replace it
RouteHeal.SWAP_MIN_S              20   ...and this many seconds at the car's speed
RouteHeal.FAR_SIDE_M             100   ...and this far past the step the car is being guided to
RouteHeal.PART_TOL_M              15   the lines part where they lie farther apart than this, read every 5 m
PART_PAST_M                       25   a re-check kept for a parting asks again this far past it
PART_WAITS                         4   such asks per route
TrafficHold.NEAR_M             1_500   a re-check's traffic is held this far ahead of the car
TrafficHold.MISSES                 2   re-checks in a row that leave a shown stretch out before it clears
TrafficHold.CRAWL_M              300   ahead of a crawling car its misses do not count
```

`RecheckDials` reads ten of these from calibration's `tuning` (11.5), so the cadence can
change without a release, each clamped so a bad push can neither stop the re-checks nor flood
Google: `recheckSec` (`RECHECK_INTERVAL_MS`, 60 to 600), `crawlRecheckSec`
(`CRAWL_RECHECK_INTERVAL_MS`, 20 to 120, never over `recheckSec`), `crawlTries`
(`CRAWL_FAST_TRIES`, 0 to 10, 0 turns the crawl watch off), `crawlResetSec` (`CRAWL_RESET_MS`,
30 to 600), `crawlFraction` (`CRAWL_FRACTION`, 0.1 to 0.8), `crawlMinPaceMps`
(`CRAWL_MIN_PACE_MPS`, 5 to 30), `degradedRecheckSec` (`DEGRADED_RECHECK_INTERVAL_MS`, 10 to
120, never over `recheckSec`), `degradedTries` (`DEGRADED_FAST_TRIES`, 0 to 10, 0 turns the fast
heal off), `offLineRecheckM` (`OFF_LINE_MIN_RECHECK_M`, 100 to 1,500) and `trafficHoldM`
(`TrafficHold.NEAR_M`, 0 to 5,000, 0 turns the hold off). A missing or non-number dial is the
compiled value. PRIVACY.md states the clamped range.

A car crawling where the route expected it to move rechecks on `CRAWL_RECHECK_INTERVAL_MS`, up
to `CRAWL_FAST_TRIES` times per crawl (`NavSession.crawling`, issue #973). Each trusted fix adds
its progress along the line to a one-minute window. Crawling is under `CRAWL_FRACTION` of the
distance the route's own pace for the step the car is on would cover in that time, on a step
timed at `CRAWL_MIN_PACE_MPS` or faster, with no heavy traffic (level 2 or worse) shown on the
stretch and no traffic light, stop sign or route step from `CRAWL_SIGNAL_BEHIND_M` behind the
window's start to `CRAWL_SIGNAL_AHEAD_M` ahead of the car. A town street and a queue at a light
or a turn never count. A window stretched past 1.5 times its length by a gap in the fixes is not
judged, and a new line starts it over. Once a recheck brings the jam onto the line, the stretch
shows heavy traffic and the normal interval resumes. The trip notes each early ask
(`recheck: crawling where the route expected to move`). The same test with the shown traffic
counted too (`crawling(whereShown = true)`) is kept from each fix as `slowNow`, the car's own
evidence for the hold (below).

A default network that becomes validated (the view model's network callback, `ValidatedEdge`:
from none, lost, not validated, or blocked for the app) calls `onNetworkBack`: on a degraded route
it clears the recheck clock, so the next fix rechecks. A validated network's signal and bandwidth
changes call nothing: each one is an `onCapabilitiesChanged` with the network still validated, and
a phone online the whole time asked again every 10 s. A drive that starts on a
degraded route starts with the clock clear too. A recheck fetches from the
current position through the remaining stops. It does not run off
route, in a replay, with an offer on screen, or with "Live traffic re-checks" off (pref
`nav_live_rechecks`, `NavSession.liveRechecks`). It starts only from a fix that is the phone's
own position (`onLocation`'s `fromFix`: not a dead-reckoned point, not a fix the position filter
refused), rated
`RECHECK_MAX_ACC_M` (30 m) or better, with no off-route hits counted (`recheckFrom`). What it
brings back is dropped unless the last such fix, at most `TRUSTED_FIX_MAX_AGE_MS` (5 s) old, lies
within `CAR_ON_CANDIDATE_M` (50 m) of the candidate's first km (`startsAtCar`), so a recheck
from a point dead reckoning carried down a line the car did not take cannot swap in a route
behind the car. A degraded route (`RouteHeal.degraded`) is one
with abbreviated steps, no live traffic on a drive (a walk or a ride never carries traffic, so
none counts against it), street names that fell short (`Route.namesShort`), or a
reroute's matched stretches built without their lane detail (`Route.lanesShort`, dial
`lanesHeal`).

- Same course, with traffic: the shown arrival time is recalibrated. `etaScale` is multiplied by
  candidate ETA over time left, clamped 0.5 to 2.5, applied where the state is published, and
  reset to 1.0 on every route swap. Its live and typical times, the trip's from the car, color
  the time left while fresh (`NavSession.State.tripAhead`; 4.2, Traffic grade).
- Same course, with traffic, nothing to heal: its congestion spans replace the current route's
  ahead of the car (`NavSession.liveSpans`, issue #973), carried onto the current line by where
  they lie (`RouteGeometry.transferSpans`); the driven part keeps its own, and a span the car is
  in is cut at the car. In the first `TrafficHold.NEAR_M` ahead of the car they are held
  instead (Holding the traffic near the car, below). Pieces of one level that touch are joined
  (`joinSpans`), so a stretch cut at the car by an earlier re-check is one stretch again. Spans
  that moved less than 50 m at both ends are no change. The new spans go out on a copy of the
  route on the same line, swapped in with every reference to the old one (`swapSameLine`, as
  the traffic lights are), so it is not a route swap: no trip block, no `etaScale` reset, no
  callout reset, and the fast heal's and the stand-in's counts go on (`degradedRouteRef`,
  `standInTurnWaitsFor`); begun again at each copy, a route copied at every re-check would never
  run out of fast re-checks. The line, the car's line, the notification, the road-ahead bar and the trip's
  `eta:` note all read the route's spans, so all of them show the held set and a jam that
  formed after the route was fetched. The trip notes `recheck: traffic ahead updated from the
  re-check` with the count of stretches ahead (`Route.stretchesAhead`), before and after.
- Different course, with traffic: the road being driven is read from Google's own alternate in
  the same reply that keeps to it (`NavSession.onCourseAlternate`: `GOOGLE_PROVISIONAL`, live
  traffic, ends within `REACH_TOLERANCE_M` of the destination, starts at the car, not
  `divergent` from the current route at `SAME_COURSE_M`). Its time recalibrates `etaScale` as a
  same-course candidate's does, its spans replace the current route's ahead of the car as above
  (`from Google's alternate on this road`), and its time is the baseline the candidate is
  measured against for an offer: saving and the 0.4 to 0.9 range both use it, so the two times
  come from one answer. Its live and typical times color the time left as a same-course
  candidate's do. With no such alternate (a trip with stops gets none), the candidate's
  spans replace the current route's only on the stretch the two share, from the car to where the
  candidate leaves the line (`NavSession.partsAtM`: the last point read along the candidate
  every 25 m that lies within 35 m of the current line); past it the current route keeps its
  own (`from the shared stretch`). The hold applies to both, its window cut at that point.
- Same course, better quality (`RouteHeal.gains`): the candidate replaces the current route
  silently, unless it parts from the line just ahead of the car (Near a turn, below). Full steps
  replace abbreviated ones, a named route replaces one short of names, one with lane detail
  replaces one short of lanes (`lanes`, dial `lanesHeal`: an urgent reroute's hybrid skips the
  open router's lane detail on its matched stretches), and a traffic-carrying route replaces a
  trafficless one. None of them is given up for another, except that full steps short of a name
  still replace abbreviated ones. The names and lanes gains take only a candidate that is Google's line (`GOOGLE_HYBRID` or `GOOGLE_LINE_NAMED`): a
  re-check that could not build the hybrid answers with the open router's own route, and the
  same-course test (five samples) cannot see a short detour. The note in the trip says which
  was gained.
- Same course, and the current route is not Google's line (`RouteHeal.offGoogleLine`: the open
  router's own route, one snapped through points of Google's line, the other open service's car
  route (`VALHALLA` in a car), or an on-device one) while the candidate is (`GOOGLE_HYBRID` or
  `GOOGLE_LINE_NAMED`, real steps, names not short): in a car the candidate replaces it
  silently (the `line` gain), unless it turns the car round from its last course
  (`RouteGeometry.startsAgainst`, `startsBehind`, `goesBack` along the track since its last
  turn round, `doublesBack` on its own line), or loops off its road and back (`loopsBack`);
  with no course known it waits. A reroute that set every Google route aside for
  turning the car round adopts the open router's route, and that route keeps the open router's
  way into the destination, which can be the street next to the right one. Such a route is re-checked on the fast cadence, and down to
  `OFF_LINE_MIN_RECHECK_M` (300 m, dial `offLineRecheckM`) from the end instead of
  `MIN_RECHECK_DISTANCE_M`.
- Same road (`RouteGeometry.sameRoad`: every point along the candidate, every 50 m or more
  with at most 400 read, past its first 100 m, within 40 m of the current line): never offered.
  Its lower time is fresher traffic, and the recalibration above has taken it.
- Different course on a stand-in (`RouteHeal.standIn`): the current route was planned on the
  phone (`Route.isOffline`) because the network failed, at the start or on a reroute in a dead
  spot, or it is the open router's route a reroute took in place of Google's line
  (`Route.standIn`, Rerouting above). In a car, a candidate that is Google's line with traffic,
  real steps and names, covers every remaining stop and neither turns the car round nor loops
  (the `line` gain's tests) replaces it: the faster-route chime plays and the app shows "Route
  updated with live traffic" (`onStandInReplaced`). No saving is asked for. The driver never
  chose the stand-in, a reroute leads with Google's line whenever it has it in time, and a much
  longer Google route most often goes round something the open map does not know is shut. It
  switches at once, a near turn or not, as long as it keeps to the stand-in's line through the
  swap horizon (below). When the candidate's first turn is already out of reach
  (`turnOutOfReach`, the reroute's test: under `REACH_S` at the car's speed, never under
  `REACH_MIN_M`) it waits, and asks again `STAND_IN_RETRY_MS` later whatever the cadence. A
  candidate that sets off against the car or behind it where it is (`startsAgainst`,
  `startsBehind` from the last course) also waits, and asks again `STAND_IN_TURN_RETRY_MS` later,
  up to `STAND_IN_TURN_WAITS` times per stand-in: a re-check asks without a heading, and from a
  corner its route can begin on the cross street the other way.
- Different course: offered when it has traffic and real steps, covers every remaining stop,
  saves more than `FASTER_THRESHOLD_S`, its ETA is between 0.4 and 0.9 of the time left (Google's
  time for the current road when an alternate on it came back, above), and in
  a car it does not set off against the car or behind it. Accepted, such a route has the car off
  it at once. Nor does a same-course gain take one. A
  trafficless candidate is never offered and never calibrates, because free-flow always appears
  to beat traffic. The voice, the phone's card and the car's button all say the saving in whole
  minutes rounded half up, at least 1 (`NavSession.savedMinutes`). A dismissed candidate returns
  only when it saves 60 s more than before. An offer nobody answers is dropped as a dismissal after `FASTER_OFFER_TTL_S` (45 s, dial
  `fasterOfferTtlS`): the phone's card counts its own 10 s, but with the screen off or on the car
  screen no card counts, and an offer left up stopped every re-check and was taken stale when the
  screen came back.

Near a turn (`RouteHeal.partsNear`): a re-check's route never replaces the route being driven,
as a gain or for a stand-in, when it leaves that route's line between the car and the swap
horizon. The driver has been told, or is being told, the current route's way through that
stretch, and a swap there changes the instruction too late to follow. The horizon
(`swapHorizonM`) is the longest of `SWAP_MIN_M` (300 m), `SWAP_MIN_S` (20 s) at the car's speed,
and the far side of the step the car is being guided to plus `FAR_SIDE_M` (100 m). That step is
the next one the voice speaks, counted once the car is inside its far band (its first line said
or due), and the step its lines named as their "then"; a roundabout's far side is its exit step
when the route has one. 300 m is twice the near band's floor, so at town speed the stretch takes
in the next junction and the one after; 20 s is the near band (10 s) with the 5 s a reroute
needs to make a turn (`REACH_S`) and about 5 s for the answer to land and a line already
playing to end; 100 m is the way round a single-lane roundabout (inscribed diameter up to 55 m)
to its last exit. The two lines are read from the car every `PART_STEP_M` (5 m) along the
candidate, each point against the current line near the car's progress there
(`partsAheadM`); the first one more than `PART_TOL_M` (15 m) off it is where they part. A
candidate that parts inside the horizon is kept out (`recheck: kept current route, the candidate
parts from it <n> m ahead, asking again past it`), and the session asks again once the car is
`PART_PAST_M` (25 m) past that point (`keptForPart`), whatever the cadence, at most `PART_WAITS`
times per route. A candidate that keeps to the line through the horizon is taken as before. The
same-course test cannot see such a parting: `divergent` reads five points of the candidate's
line, the first a sixth of the way along, against the 250 m `SAME_COURSE_M`. A reroute after
the car leaves the route, and a faster route the driver is offered, are not held to it.

Holding the traffic near the car (`TrafficHold`): Google's spans for one jam come and go between
answers a minute apart; replaced whole, they would change the line's color under the car at
every re-check. From the car to `NEAR_M` ahead (dial `trafficHoldM`), each re-check cuts the
window at every span and miss edge and takes, piece by piece:

- reported at the shown level or worse, or where nothing was shown: the reported level, at once;
- reported at a lower level: one level under the shown one, never under the reported one;
- not reported: the shown level, until `MISSES` re-checks in a row have left it out, then clear;
- not reported, from the car to `CRAWL_M` ahead while the car crawls (`slowNow`): the shown
  level, and the miss does not count.

The misses are the only memory, kept per line (by identity): a new route starts them over, and
a miss behind the car is dropped. Past the window each re-check replaces the spans whole.
`NEAR_M` is 1,500 m because the drive camera at 30 m/s frames about 1,000 m ahead of the arrow
(4.7, Framing), and a car crawling (under `CRAWL_FRACTION` of a 30 m/s road's pace) covers at
most about 470 m in the 45 s between crawl re-checks, so a stretch held at the far edge of the
view is still in the window at the next re-check. `CRAWL_M` is under that, so the crawl keeps
only road the car is about to be on. A
re-check that held or eased a stretch adds `near the car <n> held unreported and <m> eased a
level` to its note, and `(the car crawling)` while the car crawls; one that changed nothing
else notes `recheck: traffic ahead kept from ...` with the count. Counts only. The trip's `eta:`
note counts stretches the same way (`Route.stretchesAhead`).

The offer resolves itself over 10 s. The card has an X pill to dismiss and a Switch pill across
the rest of the row, and the time left is drawn on the one that acts at zero (`TimedPromptButton`,
10.2): on Switch when the route will be taken, on the X when the offer will be dismissed. Focus anywhere on the card
freezes the clock until focus leaves. At zero the route is
taken, or dismissed when `FasterRouteAuto` (pref `faster_route_auto`) is off. With it on,
`FasterRouteAuto.minSave` (pref `faster_route_min_save`: 0 for any, 3, 5 or 10 minutes) is the
least saving taken at zero (`FasterRouteAuto.takes`). The saving is compared in the whole
minutes the card prints (`formatDuration` rounds half up), so a card that reads "3 min" meets 3.
A smaller offer is not made (`RoutingPrefs.offersFaster`, mirrored from `FasterRouteAuto`; a `K`
note says so) unless `FasterRouteAuto.offerSmaller` (pref `faster_route_offer_smaller`, off) is
on: then it is shown, a tap takes it, and it is dismissed at zero. The countdown is keyed on the
offer, so a recomposition cannot restart it.

#### Tunnels

When no fix has fed guidance for `DR_START_MS` (3.5 s) while navigating, on route, not paused
and not replaying (`tunnelReckonEligible`), `NavController` synthesizes 1 Hz fixes along the route
through `NavSession.onLocation`. A pause holds progress where it began, so reckoning from there
would put the dot back on the route while the car is parked off it, and Resume would take that
point for where the car is. Speed starts at the last shown speed and decays with `DR_DECAY_S`
(60 s). Synthesis never starts or continues below `DR_MIN_SPEED` (1.5 m/s) and stops after
`DR_MAX_M` (3 km). It never passes the next maneuver: it holds `DR_TURN_HOLD_M` (15 m) short of
it until a fix says where the car went, so a feed that stalls at a junction no longer carries
the puck down a turn the driver did not take (issue #745; a reporter's puck ran a turn and some
forty seconds of road on a stalled feed). The "searching for GPS" chip stays up, the first real fix re-anchors, and
a recorded trip keeps each synthesized fix as an `N` line of kind `d`, never as a fix line.

#### Pause

While `NavSession.paused` is set, `onLocation` records the fix and returns before the engine.
Nothing downstream runs: no off-route detection, reroute, arrival, stop cue, voice, recheck or
offer. Pausing cancels the reroute, the late-turn follow-up and the recheck in flight, and a
reroute that lands while paused is dropped: one asked just before the tap landed a route planned
from where the car was, the car was at once "back on" it, and the drive resumed itself and
spoke. The arrival clock slides on a 30-second tick. The map draws a paused drive the way it
draws a drive with no route (`navMode` is off while `navPaused`, and while the engine has the
drive off its route until a new route lands, `navFreeDrawn`): the free-drive follow moves the
dot and the camera (4.7), heading-up from the first frame at the drive's last speed, since a
paused drive is usually off its route and the route-held arrow would be wrong. The drive's
bearing, tilt and padding stay through the pause, which keeps the map from turning north-up and
back, and the follow adds no look-ahead of its own while the padding frames the road ahead. The
drive's look on the map comes off for the pause and back on resume (4.7b, The drive's look). The
nav camera's teardown runs when the drive ends. Pixel 4a, Davis straight at 11 m/s: pausing
turned the camera 3 degrees off the course for under 2 s; paused frames ran at 48 fps against
59 navigating. Resume reroutes once when the fix is outside the corridor. Otherwise it first
moves progress forward to where the car is (`NavEngine.resumedAt`): the steps behind it are done,
and the approach bands of the step ahead that the car is already inside count as said. Progress
holds where the drive paused, so without this a drive resumed past the turns made during the
pause named the turn it paused before, then the turn just made. Then it speaks the step ahead with
its distance in its spoken wording (`resumeLine`: "In half a mile, make a U-turn"), bare inside
`RESUME_BARE_M` (60 m); auto-resume does the same. A quiet step ahead (a rename, 4.6, Guidance)
is passed over for the next step that speaks (`NavEngine.resumeStep`), whose bands are the ones
counted as said, and the arrival ahead is said as its approach is ("In 300 meters, your
destination will be on the right", `destinationWillBe`): the arrive step's own text is the line on
arriving, which in French and German says the car has arrived ("vous êtes arrivé à destination"). Auto-resume is armed by the stop: a stationary or off-route fix sets
`autoResumeArmed`, and then `AUTO_RESUME_HITS` (3) consecutive moving, on-route fixes going
within `AUTO_RESUME_DEG` (45) of the route's own way there (`routeWayAt`) resume, so driving across
the route does not. Without the arming step a pause taken at speed would resume itself three
fixes later. `PauseSessionTest`.

### 4.7 The puck and the camera

During navigation the drawn position is a filtered estimate of meters along the route, not the
raw fix. The per-frame loop (the nav ticker) is in `ui/map/VelaMapView.kt`.

#### Position and speed

- Position is `core/location/AlongRouteFilter`, a 1-D Kalman filter over meters along the route.
  It dead-reckons at the modeled speed and folds in each accepted fix weighted by its reported
  accuracy (along-route sigma 0.66 of the 68 percent radius, since snapping discards the lateral
  part). A discontinuity calls `reseed` and is not averaged.
- Speed is `core/location/SpeedKalman`. Each fix is the measurement. Between fixes the
  accelerometer steers the prediction: `MotionProvider` (`TYPE_LINEAR_ACCELERATION` plus
  `TYPE_ROTATION_VECTOR`, no Google services; registered only while the screen shows the drive,
  4.7b, Idle and background cost), projected onto the travel bearing. Its noise is
  cut by the gain `a² / (a² + n²)` with `ACCEL_NOISE` 0.5, which keeps a 4 m/s² brake within 1.5
  percent and cuts 0.3 m/s² of vibration to a quarter.
- A fix reaches the app about 150 ms after the GPS measured it (a Pixel 9 drive, 580 fixes:
  139 to 166 ms, p10 to p90). The location handler publishes each fix with its own clock
  (`Location.elapsedRealtimeNanos`, `FixAge`), and the puck takes its along-route meters carried
  forward by the fix's speed times its age; the free-drive follow carries the fix along its
  course the same way. An age over 1 s, or a fix with no clock, is taken as it is. The `fixLead`
  dial at 0 turns it off.
- Progress advances in the rate domain: the modeled speed plus `error / PUCK_CORRECT_TIME_S`
  (0.6 s), capped at `1.5 x speed + 2 m/s` of catch-up and `0.25 x speed + 0.5 m/s` of
  hold-back. An ease toward a target under a monotonic clamp stalls and lurches at the fix rate.
- Dead reckoning stops `DEAD_RECKON_S` (3 s) after the last accepted fix. A fix's advance is
  accepted up to `speed x dt x 2.5 + 60 m`.
- Near a standstill a small forward hop is GPS jitter and is held, unless the model says moving
  (0.5 m/s), the hop passes 8 m, or the fix's own Doppler speed passes `PULL_AWAY_MPS` (1 m/s;
  parked Doppler noise reads under 0.4). Without the last, the first fix of a pull-away was held
  while the model still read 0.
- The arrow moves forward only, so dead reckoning through a stop can leave it past the car. Once
  a fix's own speed (or the model's, without one) is under `STOP_SETTLE_MPS` (0.3 m/s) for
  `STOP_SETTLE_AFTER_MS` (1 s) and three fixes, and the median of the last three is more than
  `STOP_SETTLE_MIN_M` (4 m, dial `stopSettleMin`; 2.5 m slid the arrow back at lights once GPS
  braking had it stopping about 2 m past), or 0.6 of their accuracy, behind the arrow, the arrow glides back
  onto it at `STOP_SETTLE_RATE_MPS` (2.5 m/s) and the filter is reseeded there. Dial
  `stopSettle`. On the mock turn from a stop below, the arrow had stopped 5.7 m past the car and
  stayed there until the car drove up to it; with these two rules its mean error through the 8 s
  stop is 0.7 m against 5.7, and through the stop and the 8 s after it 1.8 m against 3.8.
- GPS braking (`NavPuck.gpsBrake`): two fixes `BRAKE_MIN_GAP_S`..`BRAKE_MAX_GAP_S` (0.4 to 2.5 s)
  apart whose Doppler speeds fall by at least `BRAKE_MIN_MPS2` (0.8 m/s²), the later one under
  `BRAKE_BELOW_MPS` (20 m/s), set a deceleration (at most `BRAKE_MAX_MPS2`, 6 m/s²) that the speed
  model's predict step takes until the next fix, when it is harder than the accelerometer's. Without
  it the settle above glides the arrow back at every stop (mock stop at 2.5 m/s²: 5.6 m past,
  5.6 m back). With it the mock stop ends 0.7 m past with no glide back, at a cost of 0.3 m
  more behind in the 3 s after pull-away and 0.06 s more heading lag through the turn after. Dials
  `gpsBrake` (0 off) and `gpsBrakeBelow` (m/s).
- The smoothing window's width eases toward its speed target with `PUCK_WIN_TAU_S` (2.5 s). On a
  curve the width is a lateral position, so speed noise in it is sideways movement.
- The arrow's heading is the chord across at least `HEAD_WIN_MIN_M` (12 m) either side of a point
  `HEAD_LEAD_S` (0.3 s of travel) ahead of the puck, eased with a 0.3 s constant. A car starts its
  arc about a turn radius before the corner's vertex (15 m for a 90 degree turn on a 15 m radius),
  and the 5 m window of a pull-away started the arrow turning 5 m before it. The lead is the
  ease's own lag. Dials `headWinMin` and `headLeadS`.
- Gyroscope mode (`GyroHeading`; Settings > Diagnostics > "Turn the arrow with the gyroscope",
  pref `gyro_turn`, on by default, `GyroTurn`): the heading is turned by the phone's yaw rate and
  pulled toward the line's direction across the same window centered on the puck, with no lead.
  The chord turns where the line's corner is drawn, which on real corners was up to about a
  second before or after the car.
  - The rate is the gyroscope projected on the world's up axis from the game rotation vector
    (`MotionProvider.yawRate`), each reading averaged half and half with the last, then
    low-passed over `RATE_TAU_S` (0.12 s). A reading older than `GYRO_FRESH_MS` (250 ms) falls
    back to the chord.
  - The pull's time constant is `TAU_TURNING_S` (3 s) while the rate or the reference turns at
    `TURNING_DPS` (6 degrees a second) or more, `TAU_STRAIGHT_S` (1 s) otherwise, and
    `TAU_STOPPED_S` (0.4 s) under `MIN_SPEED_MPS` (1.5 m/s) or with no reading, when the
    gyroscope is ignored (a phone picked up at a light turns too). There is no pull while the
    rate is `TURNING_DPS` or more toward a side the envelope opens `OPEN_DEG` (15) or more, with
    the acceleration cap live: the line's direction at the puck turns about a second after the
    car at a corner, and the pull left the arrow trailing the car by 15 to 25 degrees through
    the turn and swinging the rest past the corner. Unit test, a 90 degree turn at 22.5 degrees
    a second and 6 m/s with the line bending a second late: 16.6 degrees behind with the pull,
    under 6 without.
  - Out of a turn (the rate under `TURNING_DPS`, moving), the last accepted fix's course pulls
    the heading with `TAU_COURSE_S` (0.6 s) when it is within the envelope, more than
    `COURSE_SETTLE_DEG` (4) from the heading, under `GYRO_COURSE_FRESH_MS` (1.2 s) old and taken
    at `GYRO_COURSE_MIN_MPS` (3 m/s) or more. The reference at the puck trails the car round a
    corner and rotation under `MIN_SPEED_MPS` is not counted, so without it the arrow stops short
    of the new road until the envelope's back edge pushes it on. A real drive's trace replayed
    through the filter: a right turn held at 73 to 76 degrees for 1.3 s with the car's course at
    91 without it, and went on to 88 over the same 1.3 s with it. Dial
    `debug.vela.tune.gyroCourse 0` turns it off.
  - Route envelope (`gyroEnvelope`): the heading stays between the least and greatest direction
    the route takes from `GYRO_ENV_BACK_S` (1 s, at least 10 m) behind the puck to
    `GYRO_ENV_AHEAD_S` (1.5 s, at least 20 m) ahead, in 8 m chords every 4 m, plus
    `ENV_SLACK_DEG` (2.5), and never past `MAX_OFF_DEG` (75) from the reference. On a straight
    a wobbling mount cannot turn it. Organic Maps, CoMaps and OsmAnd take the arrow's heading
    from the route alone and use no gyroscope.
  - Acceleration cap: a car turning at w and speed v pushes sideways at v * w, a phone twisting
    on its mount does not. With a horizontal linear acceleration under 250 ms old the rate is
    held to `accelCapDps`: the acceleration's size over the speed (at least 3 m/s) plus
    `ACCEL_MARGIN_DPS` (6 degrees a second). The size, never the direction, which hangs on the
    magnetometer.
  - The camera aims at the heading plus the low-passed rate times `CAM_GYRO_LEAD_S` (0.35 s),
    at most `CAM_GYRO_LEAD_MAX_DEG` (25), inside the same envelope.
  - API 26 emulator, a Davis straight at 12 to 15 m/s: a 28.6 degree a second turn injected
    for 3 s moved the arrow 3.4 degrees off the road (51 before the envelope); a 5 Hz shake of
    60 degrees a second, 0.9 (2.7 before the cap). Unit tests: a mount swinging 9.5 degrees
    twice a second turns the arrow under 2 degrees toward a corner already inside the
    envelope, and a 30 degree a second turn at 10 m/s is 22 degrees in after one second.
  - Corner hold (`RouteCorners`, at `CORNER_HOLD_MIN_MPS` (2 m/s) or more with a live reading):
    a corner is a vertex where the line's bearing over the `LEG_M` (12 m) before it and after it
    differ by `CORNER_DEG` (35) or more, and corner vertices within `MERGE_M` (15 m) are one, at
    the one that turns most. Its bearings in and out are read on the `SIDE_M` (6 m) of line just
    beyond `LEG_M`, the roads themselves, since the drawn line curves through the corner. From
    `CORNER_REF_M` (20 m) before the next corner the car is not past, the heading is held to the
    bearing into it and progress stops `CORNER_HOLD_SLACK_M` (3 m) past it. A yaw of
    `CORNER_YAW_DPS` (5 degrees a second) or more toward the turn lets it go. The car is past a
    corner (`RouteCorners.passed`) once the engine puts it `PASSED_FAR_M` (60 m) beyond, or
    `PASSED_M` (4 m) beyond with the last fix at least 4 m out along the road the corner turns
    onto: the engine's own position keeps moving along the route for a few meters while a car
    goes straight on. Davis fixture, 5th St left onto K St, Pixel 4a release build with mock
    fixes: straight through, the arrow stayed at 77.6 degrees while the chord swung to 4.7, and
    progress stopped at the corner plus 3 m until the reroute; turning with no gyroscope
    signal, it waited 1.0 s there until a fix landed on K St. API 26 emulator with a 28.6
    degree a second yaw through the same turn: progress ran through the corner without a stop.
- Snap tolerance (`puckSnapTolerance`): driving, 22 m plus a speed term of up to 13 m. Walking
  and cycling, 8 m plus 1.2 times the fix accuracy, capped at 16 m. The heading gate is skipped
  below 1 m/s driving and 2.5 m/s on foot or by bike.
- A fix within reach of the line but heading 55 degrees or more against it is a heading miss:
  it freezes the reckoning, and the second in a row drops the arrow to the raw fix. One such
  miss already `PUCK_LEAVE_NOW_M` (12 m) off the line drops it at once (issue #745, a video: the
  arrow turned with the route for five seconds while the car went straight past the junction at
  48 km/h): a car rounding a corner on the route stays within a lane of it, a car past the turn
  is a lane and more off within a second. The reroute itself is the engine's (`OFF_ROUTE_M`,
  `OFF_ROUTE_HITS`), untouched.

#### Nav camera

- Bearing eases with a time constant from `CAM_BRG_TAU_STILL` (1.6 s) at small error to
  `CAM_BRG_TAU_TURN` (0.35 s) past `CAM_BRG_TURN_DEG` (25 degrees). Geometry noise is a few
  degrees and a turn is tens. Once the error passes `CAM_BRG_LATCH_DEG` (12) the turn constant
  holds until the camera is within `CAM_BRG_SETTLED_DEG` (3) of its target; easing back toward
  1.6 s as the error shrank kept the map turning for two seconds after the car had finished.
- The camera aims at the heading chord `CAM_LEAD_S` (0.4 s of travel) further on than the arrow's,
  the lag of its own ease in a turn (dial `camLeadS`, 0 aims it at the arrow).
- Pixel 4a, a 90 degree right turn from a stop taken at 8 m/s (31 degrees a second), fixes 150 ms
  old, the true path known (`scripts/mockdrive/lagdrive.py` from Davis, `lagcheck.py`): the camera
  trailed the car's heading by 1.48 s and up to 65 degrees before these changes and by 0.48 s and
  21 degrees after; the arrow by 1.03 s and 55 degrees, then 0.70 s and 28; the arrow's distance
  behind the car in the 8 s after pulling away averaged 2.8 m, then 1.5 m. On the straights the
  camera stayed within 1.2 degrees of the road both ways. A phone on a desk feels no
  acceleration, so these runs give the speed model nothing between fixes; in a car the
  accelerometer does (Position and speed). The same runs stopped the arrow 4 to 6 m past the car
  at the light, before the stop settle (Position and speed).
- Zoom runs from 18.5 at a standstill to 15.8 at 30 m/s, on a speed eased over 0.6 s, less the
  framing's pull-back (below). A pinch sets an override that a pan or Re-center clears. With
  "Zoom to the next turn" on (Settings > Navigation, off by default) the zoom is the lesser of
  that and the zoom that frames the next maneuver (Framing, below).
- Tilt wants 55 degrees heading-up (0 north-up, or the angle a two-finger tilt set), capped by
  `navTiltCap` at a zoom the user pinched to: the whole tilt from `NAV_TILT_FULL_ZOOM` (15) in,
  flat from `NAV_TILT_FLAT_ZOOM` (12.5) out, linear between. MapLibre holds the pitch under a
  ceiling that follows the top padding (`TransformState::getMaxPitchForEdgeInsets`): with the
  arrow's pad of 0.45 the drive camera sits at 52.6 degrees on a 1080 x 2340 px, 2.75x screen
  (two simulated drives, 400 seconds each), and about 48.5 at 546 dpi. The ticker records that
  ceiling the first time the eased tilt sits 0.3 degrees above the camera (`navTiltCeiling`,
  cleared when the drive ends), and the turn framing below uses it. The cap is applied during the
  pinch itself (`onZoom`), where the follow ticker stands aside, and by the ticker after it.
  A view tilted 55 degrees at city-wide zoom reaches the horizon and loads the tiles for all
  of it. Pixel 4a, San Francisco, eight zoom sweeps between z16.7 and z10.6 in a drive:
  4,195 frames and 16 stalls over 250 ms (longest 943 ms) uncapped, 5,178 frames and none
  (longest frame 148 ms) capped, 5,554 flat. Without Zoom to the next turn the camera's own
  zoom stays at 15.5 or above, so only a pinch meets the cap; with it the zoom to a far turn
  meets it too (`NavFraming.tiltAt`).
- Cosmetic eases take `dtEase`, the frame time capped at `0.065 x replaySpeedup` s. Integration
  keeps the real time. Uncapped, one long frame moves an ease 45 to 70 percent of its error.
- A two-finger move is a pan only after `TWO_FINGER_PAN_DP` (44 dp) of travel with no tilt or
  pinch begun. The tilt detector claims its gesture after 20 dp, after the move detector
  starts, so a move judged at its first event read every tilt as a pan.
- The follow loops (drive and free-drive) stop writing the camera from the second finger down
  (`twoDown`, set by the map's touch listener), not from the pinch being recognized. Until
  then the fingers slid the map and the loop put it back every frame, which felt like the map
  holding on.
- The pinch and the one-finger zoom (tap, touch again and drag) are `ui/map/MapZoomGestures`,
  with MapLibre's scale detector switched off. MapLibre starts a pinch only above a span speed
  (0.6 dp per millisecond, 0.15 as Vela had it), so a slower pinch panned: on a 1,080 x 2,340 px
  phone at 480 dpi a pinch opening at 0.1 dp per millisecond zoomed 0.00 levels, and 1.17 here.
  MapLibre keeps the pan, the turn, the tilt, the double tap and the two-finger tap.
- A pinch starts after `PINCH_START_INCH` (0.1 inch, from the screen's dpi) of span change at
  any speed, twice that while the map is turning. A doubled span is one zoom level, about the
  focal point. A step whose span ratio lies between 0.999 and 1.001001 is skipped and measured
  again from the last span used, so a still pinch does not jitter. While tilt is on, the span must
  also change by at least `TILT_GUARD` (0.5) of the fingers' vertical travel, or a tilt drag's
  wobble would start a zoom. A pinch holds the tilt detector and the two-finger tap off until the
  fingers lift.
- The one-finger zoom moves `QUICK_LEVELS_PER_HEIGHT` (4) levels per map height of drag, down to
  zoom in, about the screen center, counted from where the drag crosses `QUICK_DEAD_DP` (20 dp).
  Google Maps measures the same on a 1,080 x 2,340 px screen at 480 dpi (Davis, z15): 0.168 to
  0.170 levels per 100 px while the finger moves, the first 65 px ignored, the same at any speed
  from 0.25 to 2.5 s per 800 px and from z11 to z15, and the center fixed wherever the drag starts.
  Before the dead zone is crossed the touch is MapLibre's, so a double tap that does not move
  still zooms in one level.
- The fingers add to a pending zoom `a`. Each frame the camera takes `sign(a) min(|a|, 10 a^2)`
  (`DRAIN_GAIN`), and all of it under `SNAP_LEVELS` (0.002): a large change goes through at once,
  a small one eases in.
- After the lift the map flings with Android's `Scroller`, the deceleration of a list fling on the
  same phone: one fling for the pan and the zoom together. MapLibre keeps the drag
  (`isFlingVelocityAnimationEnabled` off, so its own fling does not run). The pan flings at the
  fingers' average velocity, uncapped and with no distance limit; with several fingers the
  velocity is taken when the first one lifts if the last follows within `LIFT_SNAPSHOT_MS`
  (100 ms). It does not fling during a tilt, after a pinch or a turn while the camera follows
  (`Listener.following`), or after a one-finger zoom. Each channel travels what a `Scroller`
  fling of its own speed would, and the fastest in pixels drives the shared curve, so both end
  together. A zoom speed over `FLING_MAX_LEVELS_PER_S` scales the pan down by the same factor. The one-finger zoom flings at 4 x the finger's vertical speed / map height levels a
  second, from `VelocityTracker`. A pinch flings at the span's rate projected 1 ms ahead, taken
  when its first finger lifts so the finger left on the screen adds nothing, and starts when the
  last one lifts, about the last focal point. `FLING_LEVEL_OF_SCREEN` (1/8 of the screen height)
  is one level, at most `FLING_MAX_LEVELS_PER_S` (15) and `FLING_MAX_LEVELS` (4). While it runs the
  pending zoom is applied in full. A touch stops it, and a new fling never adds to the last one's
  speed. A finger that stopped before the lift has no
  speed and does not fling. On a 1,080 x 2,340 px phone at 480 dpi a 300 px one-finger flick in
  80 ms zooms 1.27 levels, 0.86 of them after the lift; Google Maps on the same phone ends the same
  flick at about 1.2 by video, which reads a few percent low. Dials: `pinchStartInch`,
  `quickZoomPerHeight`, `quickZoomDeadDp`.
- "Smooth zoom" (Settings > Map, `SmoothZoom`, on) turns all of this off: MapLibre's scale
  detector and fling run instead, and its scale listener calls the same hooks
  (`MapZoomGestures.Listener`), so the drive's zoom, tilt cap and turn threshold do not depend on
  the switch. `res/values/map_gestures.xml` then sets the pinch speeds:
  `maplibre_minimum_scale_speed` and, for a pinch that also turns,
  `maplibre_minimum_angled_scale_speed`, both 0.15 dp per millisecond in place of 0.6 and 0.9. On a
  Pixel 4a a pinch closing at 990 px a second zoomed nothing at 0.6 dp, and one at 1,000 px a
  second with a 20 degree twist zoomed nothing at 0.9 dp and 0.6 levels at 0.15. Flipping the
  switch ends a zoom under way without its end callback, so the effect's dispose clears
  `scaling`, or the follow camera would stand aside until the next pinch.
  `scripts/touch/two-finger.sh` plays these gestures on a phone.
- The camera moves by `MapLibreMap.setZoom`, which fires no camera idle. When a zoom and its fling
  end, one `moveCamera` of 1e-6 levels fires the move-started and idle pair, and `zoomSettling`
  marks that move as the user's so it neither drops the follow nor reads as a program's move.
- A pinch and a turn work in one gesture (`isDisableRotateWhenScaling` and
  `isIncreaseScaleThresholdWhenRotating` off). MapLibre's defaults let whichever is recognized
  first shut the other out, and with the lower pinch speeds the pinch nearly always won, so
  the map would not turn. A turn starts after 3 degrees of twist (`TURN_START_DEG`), and after
  15 once a pinch is under way (`TURN_START_PINCHING_DEG`, set when the pinch begins). A turn
  of the browse map that rests within `BROWSE_TURN_KEEP_MIN_DEG` (12) of north goes back to
  north, checked at camera idle because the turn's fling runs on after the fingers lift.
  While a drive follows the car a pinch does not turn the map. With "Keep north up" (`NorthLock`)
  no gesture turns it, and every drive runs north-up and flat.
- A parked drive slows the loop to `NAV_IDLE_TICK_MS` (120 ms): 60 frames with nothing written
  and the arrow under 0.3 m/s, or, before the arrow engages, 60 frames in which nothing moved.
  The arrow's speed is 0 at a drive's end, so the next drive does not start on the last one's. A
  moving detached camera keeps it at frame rate.

#### Framing

`ui/map/NavFraming` places the arrow and sets the zoom's pull-back from the map the drive's chrome
leaves visible. At the default display and font size the frame is unchanged.

- The arrow sits at a top padding of `DEFAULT_PAD` (0.45 of the map height, 72.5 percent down).
  It rises until what hangs under its point clears the bottom chrome by `MARGIN_DP` (8 dp), and
  never above `MIN_PUCK_FRAC` (55 percent). Under the point: `ARROW_BELOW_PX` (62 px, the arrow's
  glyph), plus the road-name pill when it is pinned under the arrow.
- North-up, the road ahead can run any way on screen, so the arrow takes the middle of the map
  between the turn card's bottom and the bar's top, never lower than its heading-up place, and
  the zoom is the speed's.
- The bottom chrome is the bar's top edge, the road-name pill when it sits above the bar
  (`BAR_PILL_GAP_DP`, 10 dp, over it), and the speed box once its right edge reaches the arrow's
  column (`ARROW_HALF_PX`, 101 px, times the arrow size). At default size the box stays in the
  corner and does not count.
- The phone's arrow is 202 px times the arrow size, times `PuckStyle.screenFit`: the screen's
  short side over 1080 px, at most 1 and at least 0.4. A screen 1080 px wide or more keeps the
  202 px; on an 800 by 480 screen the arrow is 90 px instead of 42% of the width. The car screen
  sizes its own arrow.
- The look-ahead ratio is the dp between the turn card's bottom and the arrow, over the same on the
  same phone at its default density (`DisplayMetrics.DENSITY_DEVICE_STABLE`) with the card ending
  `REF_TOP_DP` (230 dp) down, or `REF_MIN_AHEAD_FRAC` (a quarter) of the map on a short screen. At
  or above `DEAD_RATIO` (0.8) the zoom is the speed's. At or below `FULL_RATIO` (0.6) it pulls
  back `log2(ratio)` levels, ramping in between, at most `MAX_ZOOM_OUT` (1.5), and never takes the
  camera's own zoom below `ZOOM_FLOOR` (15.5): lights and stop signs draw from z15.4. A lane strip
  and a "Then" tab at default size stay above the dead ratio.
- The edges are measured where they are drawn into `NavChromeEdges`: the turn card's bottom and
  the speed box with `onGloballyPositioned`, the pill with `onSizeChanged` (the tallest at the
  current density and font scale, since a long name shrinks its text). The bar's top is
  `navBarTopPx`. Values stay while an element hides.
- `NavFramer` (held by the ticker's `NavPuck`) takes a new frame only after the inputs move by
  1 dp or more and then hold for `SETTLE_MS` (400 ms), so a bar being dragged or a card animating in
  does not move the camera. The first frame is taken at once. The pad eases like the camera's
  position and the zoom like its zoom.
- In landscape (the chrome is a left column) and in picture-in-picture nothing covers the arrow's
  column, and the frame is the default.
- On a 1080 x 2340 px, 420 dpi fixture: card bottom at 250 dp, no change. At 546 dpi with the card
  capped at a third of the screen (about 257 dp), the zoom pulls back about 0.8 levels.

Zoom to the next turn (`ZoomToTurn`, Settings > Navigation, off by default; issue #781):

- Heading-up, the zoom is the lesser of the speed's (its pull-back and `ZOOM_FLOOR` included)
  and the zoom at which the next maneuver's point lands `TURN_MARGIN_DP` (72 dp: room for the
  turn callout, a bubble about 40 dp tall anchored on the corner, up to 60 m past it when a
  light stands there) under the top
  chrome's edge: the turn card's bottom as the framer adopted it, the top of the map in
  landscape, in picture-in-picture and with no card. The tilt it frames for is the one the
  camera holds (`navTiltCeiling` above, else the wanted 55). Never below the floor: the user's
  pick under Navigation (`ZoomToTurn.floor`, 12, 10 or 8), else the `turnZoomMin` dial, else
  `ZOOM_TURN_MIN` (12). The zoom eases like the speed zoom
  (0.5 s), so a passed turn eases out to the next one and a near one eases in to the speed's.
  North-up, and under a pinch, the zoom is what it was.
- Measured on the 4a over a 13 mile simulated drive with the `VelaFps` framing fields: the
  projection model and MapLibre's own projection agree within 1 dp at every tilt and zoom;
  framed for 55 degrees while the camera held 52.6, the turn sat 27 dp above the aimed row,
  at the card's edge, for the whole tilted stretch; flat, it sat on the row. Framed with the
  held tilt, it sits on the row within 2 dp, tilted or flat. On the freeway the floor bound for
  nine minutes with the next maneuver off the top of the screen.
- The point is `NavTurnTarget`, written by `NavController` as the step changes: the step's
  maneuver, past any CONTINUE or STRAIGHT step the voice is silent for (no genuine lane fork,
  `continueHasGenuineFork`, the engine's own test); a straight step with a fork the voice
  announces is a target, and the arrival counts. No drive, or no maneuver left, leaves the
  speed's zoom.
- `NavFraming.turnZoom`: the straight-line meters from the drawn arrow to the point, taken as
  straight ahead, against the ground the rows between the arrow and the edge cover. Flat, a row
  is a ground dp. Tilted `p`, a row `u` dp above the arrow reaches `d cos p tan(p + atan(u / d))
  - d sin p` ground dp at the center's scale, `d` being the camera distance `0.5 height / tan(FOV
  / 2)` (the mirror of `CarFraming.targetOffset`). Meters per dp at the center are
  `40,075,016.686 cos(lat) / (512 x 2^zoom)`. A turn off to the side lands lower than the edge,
  never higher. A turn farther than fits at z12 sits off the top until it is near enough.
- Below `NAV_TILT_FULL_ZOOM` the camera lies flatter (`navTiltCap`, applied to the camera's own
  zoom as to a pinch), a flatter camera reaches less ground per row, and
  `turnZoomFlattening` bisects the zoom against the tilt it will have there (twelve halvings).
- At z12 the basemap draws motorways through minor roads and the route line. Street names
  (the road-name pass runs from z14.6), lights and stop signs (z15.4) do not draw that far out,
  which the option accepts. Lower would load a region's tiles at each step and show nothing a
  drive needs.
- The camera turns toward the maneuver it frames (`NavFraming.turnYaw`): the bearing's target is
  the heading plus the angle from the heading to the point, at most `TURN_YAW_MAX_DEG` (90,
  so any turn ahead of the car can be brought to the top of the frame; 45 left a turn farther
  round off the side of the screen on a curving road) either way, scaled from nothing while
  the speed zoom governs to all of it once the turn's
  unfloored zoom is `TURN_YAW_BLEND_LEVELS` (1) under the speed's, so the yaw fades out over the
  last stretch before the turn and the view is heading-up through it. The bearing eases as for a
  turn, and the arrow is drawn turned off vertical by the yaw. North-up and under a pinch there
  is no yaw.
- The car screen runs the same zoom and yaw on the phone's switch and floor (10.6), from the
  arrow's row to `TURN_MARGIN_PX` (40) under the top of the visible area, and its tilt flattens
  with the zoom as the phone's does (`tiltAt`).
- The pre-engage camera (the car not yet on the line, a reroute) takes the same zoom, so a
  reroute does not zoom in and back out. It turns with the GPS course at `PRE_ENGAGE_COURSE_MPS`
  (2 m/s) or more and holds its last heading below that, where the course is noise.
- When the nav loop restarts (a new route after a reroute, the route back after a stretch off
  it), the puck engages on the fix in hand when it is under `FixAge.MAX_MS` (1 s) old
  (`navReengage` recomposes with it taken as new), the camera's eased state (`camState`)
  re-seeds from the live camera, and the arrow starts from the fix's course at 2 m/s or more.
  Waiting for the next fix held the camera still for up to a
  second; the bearing kept from before the reroute put the map back where it pointed then, 75
  degrees on a Davis emulator drive that turned while off the route, and swung it round again;
  the arrow spun 89 degrees in a quarter second.
- On the fixture with the card at 230 dp and latitude 38.5: 344 dp above the arrow reach 949
  ground dp at 55 degrees. The speed zoom at 30 m/s (z15.8) frames a turn 1,019 m ahead and
  takes over inside that; z17 frames 443 m. A turn 1 km ahead frames at z15.8, 2 km at z13.7
  with the camera at 27 degrees, 3 km at z12.8 at 7.5 degrees, 5 km at z12.0 flat, and the
  floor frames 5,146 m (`ZoomToTurnTest`).

#### The puck overlay

While navigating, the puck is a Compose overlay at `projection.toScreenLocation` of its point,
computed right after the camera move. A GeoJSON source update is tiled asynchronously while
`moveCamera` is synchronous, so a symbol lands on time or a frame late at random. Per-frame
values go into `mutableFloatStateOf` holders read in the draw phase.

- The overlay also draws before the puck engages, at the raw fix, and while the camera is
  detached, projected through the live camera.
- The overlay stays up while a gesture moves a detached camera, re-projected every frame. A
  swap to the map's own flat symbol for the gesture and `PUCK_GESTURE_SETTLE_MS` (180 ms)
  after exists behind the test dial `puckGestureSwap`; it is off because the car vanishes for
  several frames at each end of a pinch on a Pixel 4a (San Francisco fixture).
- The browse map uses the GeoJSON symbol.
- The car, UFO, ship and duck are drawn at the heading and tilt rounded to `PuckMesh.STEP_DEG`
  (0.25 degrees): a following camera moves the heading relative to it by hundredths of a degree a
  frame on a straight, and each new value redrew every face. The flat arrow takes the exact
  value. The ground shadow's gradient is built once per size (`ShadowShader`).

#### Where the map opens

- `MapViewModel` seeds `center` and `myLocation` at construction with the simulated point, else
  `LocationProvider.lastKnown()`: the newest last-known fix the system holds, else the fix Vela
  last cached in `vela_location`. `VelaMapView` creates the map there at z15.5, and the first
  camera pass and the launch-center effect fly to the fix. With no seed the map is MapLibre's
  world view until the first fix.
- `MainActivity.onCreate` handles the launch intent, then calls `openStartView()`, before the
  map is composed.
- `startFor` (`ui/StartView.kt`, pure, `StartViewTest`) picks the view from the setting
  (`StartView.mode`, Settings > Map > "Where the map opens"), whether fixes can arrive
  (`LocationProvider.canLocate()`: a permission granted and a provider on, or a simulated
  position), the seed fix, the view the map was left on, Home and the picked view.
- `here` ("Where I am", the default) with location on and a seed fix changes nothing: the map
  opens on the fix and follows it. With location off, or with no fix yet, it opens on the view
  the map was left on and waits there for the first fix. With no such view it opens on the seed
  fix, else the world view.
- `last` ("Where I left the map"), `home` ("Home", at `HOME_ZOOM` 15.5) and `place` ("A place I
  choose") open on their view and hold it. A choice whose target is missing (Home removed,
  nothing saved yet) opens like `here`, and Settings shows "Where I am" (`shownStartMode`). The
  stored choice is kept, so a new Home brings it back.
- `drive` ("Driving mode") decides the camera as `here` does and sets `Start.drive`, which turns
  driving mode on (4.7, Driving mode).
- A held view sets `center`, `startZoom` and `startHold` in `MapUiState`. `VelaMapView` creates
  the map on `center` at `openZoom` and starts with its three launch moves marked done
  (`startFramed`: the first run of the recenter branch, the first target fly and the
  launch-center effect), so the first frame is the start view and nothing animates. `startZoom`
  is cleared at the first settled viewport.
- `MapSurface` passes `driveFollowing && !startHold`, so the free-drive follow does not pull a
  held map to the fix. `recenter()` (the locate button), the start of a drive and "Simulate my
  location" clear the hold.
- A view that waits for the first fix gives way to it like a locate tap (`recenterTick`), unless
  the map was panned or a place, results, directions or a drive are up. A permission granted
  during the session (the locate button's ask) makes any held view wait this way.
- An intent that opens a place, a search or a route (`openDeepLink`, `openSharedText`,
  `openTripShortcut`) sets `launchLink` before the decision, and `startFor` returns nothing. A
  launch from a link is the same in every mode. So is an activity reopened while a drive runs.
- A view is `StartCamera`: the point at the middle of the screen and the zoom, noted by the
  map's idle work as `StartView.live`. The viewport box is off-center on a tilted map and the
  camera target is off-center under a sheet's padding. Bearing and tilt are not kept.
- `MainActivity.onStop` writes `live` as `last_view` in `vela_location`, which backups leave
  out, like the last known fix. The choice (`start_view`) and the picked view
  (`start_view_loc`, "lat,lng,zoom") are in `vela_settings`. "Use the current map view" stores
  `live` as the picked view and selects `place`.
- The decision reads the permission state and stored values. It requests no permission and
  sends nothing.

#### Free-drive follow

- The target is `FollowEstimator`, fed the raw accepted fix, with half of each residual spread
  over 0.9 s.
- It turns heading-up once the speed, averaged over `FREE_HEADING_UP_TAU_S` (4 s), passes
  `FREE_HEADING_UP_MPS` (3 m/s), and stays so until the follow ends. A single noisy fix on foot
  does not reach it.
- The bearing eases toward the GPS course with a speed-scaled look-ahead
  (`FREE_LOOKAHEAD_TAU_S` 2.5 s). The fly-in to street zoom runs once per follow. With "Keep
  north up", or "Turn the map as you drive" (`TurnWithTravel`) off, the follow stays north-up at
  any speed, flat unless tilted by hand, and the beam still prefers the course.
- Below 0.5 m/s, target moves under `FOLLOW_STILL_DEADBAND_M` (2 m) are ignored, so a parked
  car lets the loop go idle.
- Road snap (`core/location/RoadSnap`, issue #803). Once the follow is driving (the heading-up
  latch above, kept with the map north-up too), each fix is moved onto the road it runs along
  before it reaches `FollowEstimator`, and the dot drawn at the fix carries the same offset. The
  roads are the drawn road lines in a box around the fix (`RoadSnapQuery`,
  `queryRenderedFeatures` on the 21 Liberty road layers that are not casings, rail or paths), so
  the online and the downloaded basemap both work. The query waits for the render thread, so one
  answer covers about `AHEAD_S` (4 s) of driving (`MIN_AHEAD_M` 30 to `MAX_AHEAD_M` 120 m past
  `MAX_M`) and is reused for up to 6 s while it still covers the fix.
  - A road counts within `MAX_M` (30 m) of the fix and `MAX_ANGLE_DEG` (35) of the GPS course,
    either way unless it is one-way. Service roads add `SERVICE_PENALTY_M` (20 m), so a street
    beats a nearer alley. Driveways, parking aisles, paths, tracks, busways and rail do not count.
  - No snap starts under `START_MPS` (4 m/s), or when another road elsewhere is within
    `AMBIGUOUS_M` (8 m) of the best (a fork, ramps, a frontage road). The road that continues the
    last snap gets `STICK_BONUS_M` (6 m).
  - Two fixes in a row with no road let go. Slow or stopped, the offset holds until the fix is
    `HOLD_M` (25 m) from where it was set, so the dot stays on the road at a light.
  - The offset eases in and out over `SNAP_EASE_S` (0.6 s). The accuracy halo stays on the fix.
    The `roadSnapOff` dial turns it off.
  - Pixel 4a, a 4.4 minute mock drive in Davis with every fix 18 m right of the road: 203 of 250
    fixes snapped at 17.7 to 18.4 m, and it let go at turns and through an interchange's ramps.
    The same drive on the road moved no fix more than 0.5 m. The query ran 57 times, 15 ms median
    and 75 ms at most on the main thread; on every fix it cost 13 ms a second.
- Following a move, the dot is drawn at the eased follow position, so it stays centered as the
  map glides. It is drawn at the fix while standing still (below 0.5 m/s, where the camera rests
  up to `FOLLOW_STILL_DEADBAND_M` off it), while a pinch, a pan or a flight has the camera, and
  while the follow glides back in from where a gesture left it (`browseSeeking`, until the camera
  is within `SEEK_DONE_M` (3 m) of the fix). Drawn at the eased position then, it jumped to the
  screen's center and rode back with the map.
- A switch between the two carries the gap over and fades it out over `DOT_HANDOFF_TAU_S`
  (0.25 s); a gap over `DOT_HANDOFF_MAX_M` (30 m) is a jump and is not carried. Switching
  outright moved the dot by up to 3 m, 40 px at z20, at the start and end of each pinch.
  `browseDot` holds where the ticker drew it, and a recomposition repaints there.
- A two-finger tilt pauses the follow's camera writes and becomes its tilt target
  (`browseUserTilt`) in place of the automatic 0 or 55 degrees. It survives a pan, a sheet and
  the locate button. The compass, visible while a tilt is held, returns the map to north and
  flat and clears it, as does starting a drive. A tilt ending under `BROWSE_TILT_KEEP_MIN_DEG`
  (8) is a pinch's wobble and is dropped. The idle test compares against the active tilt target.
- A hand rotation releases the follow.

#### Driving mode

The map in the drive's layout with no route (issue #727), for a mounted phone, a tablet or a head
unit without Android Auto. `DrivingMode.on` (`ui/DrivingMode.kt`) is memory only.

- On: the free-drive follow as above (heading-up and tilted once moving, the fly-in to street
  zoom), the search bar alone at the top (`CategoryChips` draws nothing), the layers button
  hidden, and `DrivingChrome` (`ui/nav/DrivingChrome.kt`, composed from `MapFloaters`): the
  drive's bar in `navBarLook()` colors with an X (`leaveDrivingMode`) where End sits, the mode's
  name and the time of day, a 56 dp locate button and `NavVoiceButton` in the drive's right-edge
  column, and the map credit above the bar. Landscape puts the bar in the left column
  (`landscapeColumn`, `DRIVING_LAND_EDGE_DP` 8 dp) and the buttons at the bottom edge.
- The speed box (`NavCorner`) shows from the first fix, standing still too, above the bar in
  portrait (the bar's measured height, `DrivingBar.heightPx`, plus 16 dp) and right of it
  in landscape (`DrivingBar.rightPx` plus 10 dp), under "Show speed and speed limit".
- The limit sign beside the speed, on the phone, the car and the route bar, follows the phone's
  region (`RegionRules.rectangleSpeedSign`, read from the system locale at launch as `Units.region`):
  the white "SPEED LIMIT" rectangle in the US and its territories, the red ring everywhere else,
  the UK's miles included. With no region the units decide, the rectangle with miles (switch
  `speedSignByRegion`, off restores that). "Use miles" defaults on where roads are signed in miles
  (`RegionRules.MILES`: US, GB, LR, MM), and on a UK phone a short distance is in yards (4.6, Guidance).
  None of these knows the country of the road being driven: Vela has no country for a route.
- `SearchGates.drivingChrome` says when the chrome draws: the mode on, nothing owning the
  screen (no drive, search page, place, results, directions, steps, pick, replay, arrival,
  Street View, area pick, drawing or resume prompt). `fabChromeOk` is false while it draws, so
  the locate and parking buttons, the scale bar and the browse credit yield, and the zoom
  buttons hide as they do in a drive. The gate is
  published as `SearchGates.drivingChromeLive` for `DrivingChrome` and `NavCorner`, which get no
  parameter from `MapScreen`.
- The browse follow flag is `FollowMe.on` (a holder, not a `MapScreen` local), so the mode's
  locate button re-arms it as the browse locate button does; with no permission the tap asks.
- A place or a route picked from search runs as usual: the chrome hides behind the sheet, the
  route picker and the drive, and the mode is still on when they close, so a drive that ends
  returns to it. The X is the only way out; Back behaves as on the bare map.
- The screen stays on under "Keep screen on while navigating" for the whole mode, a sheet or a
  search up or not, and while a drive in it is paused; the setting is read on every pass of the
  chrome, which the clock recomposes once a minute.
- "Day and night while navigating" counts the mode as navigating (`isAppInDarkTheme`,
  `isMapDark`).
- Alerts: the speeding, speed camera and plate camera alerts run from the fixes (Alerts from the
  fixes, below). Leaving the mode clears the look ahead, unless a car screen keeps it running.
- Settings > Map > "Where the map opens" > "Driving mode" (`StartView.DRIVE`): `startFor`
  decides the camera as "Where I am" does and sets `Start.drive`, which `openStartView` turns
  into the mode before the map is composed. A launch from a link keeps its place in every mode.
  The layers panel's "Driving mode" row (`enterDrivingMode`) is the way in from the map, and
  closes an open place, whose sheet would hide the chrome; with
  the layers button hidden, the setting is the way in.
- On Android Auto the car's map-only landing (10.6) is the same idea, and the same alerts run
  there while the car screen is up.

#### Alerts from the fixes

The speeding, speed camera and plate camera alerts of driving mode, of the car screen with no
route and of a drive on the car screen with no phone controller run from the location fixes in
one process-wide holder, `DriveAlerts` (`ui/DriveAlerts.kt`; the timing is `:core`
`AheadAlerts`), not in the map's view model. The map's feed hands it each guidance-quality fix
after `updateSpeedLimit` (`onPhoneFix`) and the car screen's feed each fix it gives the session
(`VelaCarSession.carFix`, `onCarFix`), so the car gets these alerts with the phone locked and the
app never opened. Whichever feed comes first binds the shared session and voice. A fix whose time
is not after the last one taken is dropped, so a fix both feeds hand in runs once. A fix more than
`CLOCK_JUMP_S` (60 s) older than the last is on another clock and starts the timeline over. A
simulated location's fixes carry the boot clock (`elapsedRealtimeNanos`) as well as the wall
clock, as real fixes do.

- Which alerts a fix runs (`AheadAlerts.mode`). With no drive: the look ahead, while driving mode
  is on or a car screen is up (`CarBridge.live`, dial `carNoRouteAlerts`). A drive is the phone's
  `NavController`'s to warn about while one is alive: `bind` attaches a `DriveAlerts.PhoneSide`
  and the view model's scope detaches it. A drive with no controller and a car screen up runs the
  look ahead along its route (dial `carDriveAlerts`), held while paused or arrived. A change of
  mode starts over: the scan, the announced cameras and the speeding timing.
- Speeding: one `SpeedingAlerts` for the process; a drive under the controller ticks the same one
  (`maybeWarnSpeeding`). The limit is the phone badge's for a phone fix. For a car fix it is the
  car sign's (`CarRoadLimit`, 10.6). Only with "Speeding alert" on.
- Cameras: a look ahead `AHEAD_M` (1,200 m). With no route it is a straight line along the fix's
  course, `CORRIDOR_M` (60 m) wide; on a drive it is the next 1,200 m of the route (`routeAhead`),
  `ROUTE_CORRIDOR_M` (45 m) wide, the route's own plate camera test. It is rescanned every
  `SCAN_MS` (4 s) or `SCAN_M` (150 m) driven, one scan at a time, off the main thread, with the
  cameras within the corridor as (key, meters ahead). Speed cameras come from the baked road
  features only (no corridor fetch per scan); plate cameras from the bundled set, grouped within
  `GROUP_M` (40 m) of a group's first. `CameraAlerts.dueKeyed` applies the drive's timing with
  the meters driven since the scan (the straight-line distance from the scan's fix, or the
  progress along the route) and a set of announced keys, so a camera is announced once however
  the list is rebuilt. A reroute's line is scanned at once and keeps the set. A camera past a bend
  ahead of the straight line is outside its corridor and not seen. Nothing is scanned under
  `CameraAlerts.MOVING_FLOOR_MPS`, or with no route and no course.
- An alert does what a drive's does. The speeding line is spoken (a chime in "Alerts only") and
  goes to the car as a toast (`CarBridge.toast`), with a `K` note in a recording trip while the
  controller is alive. A speed camera shows the phone's card in driving mode, is spoken and goes
  to the car. A plate camera shows the card in driving mode under "Plate camera heads-up", is
  spoken under "Say when a plate camera is ahead", and goes to the car either way. With only the
  car screen in use the phone shows no card. The settings that gate a drive's alerts gate these.
- `VelaAhead` logs the mode when it changes, with the feed the fix came from, each scan that found
  cameras (counts only) and each alert. Never a position.

#### Compatibility rendering

Two launches in a row that die before the map's first render set `texture_render` (a TextureView
map). On API 30 and above only `REASON_CRASH_NATIVE` counts: counting any death flipped healthy
phones that had been force-stopped, and the TextureView renderer used 89 percent of a core on a
Pixel 4a. Settings > Performance shows the date it engaged.

#### Diagnosing jitter

Measure first, in this order: the arrow in a screen recording (`scripts/jitter/puck_track.py`),
uneven map motion or rotation (`map_motion.py`, `rotation_fit.py`), over-budget renders in a
Perfetto trace (`gl_frames.py`; evenly spaced means a periodic cause, random is the device's
floor), then Compatibility rendering, which should be off. A demo drive has no GPS noise, so
jitter there is not GPS.

Measured and not worth doing:

- A per-frame LineString source for the route cut: a line re-tiles on every worker. Route
  geometry is never uploaded per frame (4.8).
- A whole-route `line-gradient` cut: 256 texels smear it over `routeLength / 256` meters.
- Smoothing route geometry to calm the arrow: the camera's turn rate through bends was already
  smooth to 0.02 degrees per frame.
- A least-squares bearing fit over the window: no better than the chord.
- Subtract-the-floor accelerometer shrinkage: it taxes a real brake by the floor.

### 4.7a The first seconds of a drive

Frame rates are a Pixel 4a on a demo drive, per second from Start.

- The drive starts with a cut. Its first camera move is a `moveCamera` to the car at the nav
  zoom, tilt 0, and the tilt eases to 55 with `NAV_START_TILT_TAU_S` (3 s). Every start, from the
  phone, the car, a simulated drive, a replay or a resume, clears a pan or overview left from the
  drive before (`acrossDriveEdge`), so the camera follows from the first frame. A flight from the
  route overview places a tile set at every zoom it crosses: seconds 2 to 4 ran 6 to 20 fps
  flying and 29 to 59 cutting. A 0.55 s tilt ease has one second at 5 to 9 fps.
- The overview and the way back are cuts too. A fresh Overview press `moveCamera`s to the fit;
  the 4 s refits (`OVERVIEW_REFIT_MS`) animate. Re-attaching from more than `CUT_BACK_ZOOM_GAP`
  (1.5) zoom levels out seeds the camera at the car, flat.
- A step previewed from the overview ends it: the camera goes to the step and stays, and
  resuming the preview returns to the car (`MapViewModel.previewStep`). A pan, a pinch,
  Re-center and a preview all stop the refit within a quarter second.
- A step tapped in the step list drops the list (`StepsSheet` dismisses itself), and that close
  keeps the preview (`closeSteps` after a pick). Any other close of the list ends a preview.
- A route with other steps (a reroute, a faster route, a stop added or removed) ends a preview:
  the index would show the new route's step of that number and fly the camera there. A copy of
  the route with lights, stop signs or traffic added keeps it (`CardSteps.sameSteps`: as many
  steps, each of the same type at the same place).
- Each cut lays a veil in the land color of the palette in use (black on AMOLED and over
  satellite imagery) under the puck at `CUT_VEIL_ALPHA` (0.85), faded off over `CUT_FADE_MS`
  (320 ms). It is a `drawRect(alpha)`; a layer alpha renders offscreen.
- The overview hides the `OVERVIEW_HIDE_PREFIXES` layers (places, POIs, minor road names, house
  numbers, one-way arrows, controls, cameras, transit stops, nav callouts, 3D buildings, the
  building overlay) and restores them in its effect's `finally`. Major road names, shields,
  the route and the destination stay.
- Before the puck engages, the loop still eases the opening tilt, waiting out a pre-engage
  re-point flight (`preEngageAnimUntil`, 600 ms).
- `placesNavHold` hides the places icon layers for `NAV_PLACES_HOLD_MS` (7 s) from the start of
  a driving trip, so their sources request no tiles: seconds 4 to 6 ran 16/7/23 fps shown and
  29/45/50 hidden. A style reload mid-hold rebuilds through `applyOpenPlacesHidden`.
- Drive navigation hides every look's one-way arrows (`MapLayerOrder.ONE_WAY_ARROWS`).
- The voice speaks at `PiperSynth.SPEAK_PRIORITY` (nice 8, foreground group). At the default
  priority it held the map at 2 to 30 fps; `BACKGROUND` puts a prompt ten seconds out. An
  imminent-turn prompt and the opener (`interrupt = true`) keep the default. No prompt is
  dropped by priority. The engine's own threads (`PiperSynth.poolTids`, found by the worker's
  name after a load) take every priority the worker takes: they start inside the load and kept
  its priority of that moment, background after a warm-up, and a render waits for its slowest
  thread. On a Pixel 4a with eight busy loops on the cores, a 52 letter test line rendered in
  25 s with them left at nice 10 and 11 to 15 s with them moved along (4.6 s idle either way).
- The opener and the first two turns' prompts are synthesized while the route preview is up
  (`NavSession.prepareStart` -> `VoiceGuide.prepare` -> `PiperSynth.prepare`, background
  priority). A finished drive's route behind the arrival card is not a preview and prepares
  nothing. `NavEngine.startPrompts` gives the first two turns' lines at the 400 m and 150 m
  band floors, in `update`'s wording (`StartPromptsTest`), the first turn's from where the drive
  starts: a turn closer than its bands says its first line at that distance. A prepared line
  is one whose phrases are all kept (`PiperSynth.pieces`, 9.1). A spoken line drops any
  prepare queued behind it (`speaksAsked`) and raises the one in hand (9.1).
- No hidden Google page loads during a drive: the details page not while navigating or with
  the route chooser up (`pageWanted`), the review page not while navigating. A loaded page
  works on for about 20 s after its answer, whether stopped, paused or blanked.
- `route()` warms `roadFeaturesCoverRoute` on the first route, so the road-features file is
  parsed while the chooser is open.
- The one-tap Start from the place sheet (`startNavToSelected`) first waits for
  `MapViewModel.awaitRouteWork` (road features plus the camera job, at most 3 s).
- The building-overlay gate is asked on a timer during a drive: `NAV_OVL_FIRST_MS` (2.5 s)
  after the start, then every `NAV_OVL_TICK_MS` (4 s). It probes once per 550 m cell the car
  enters, only while the camera follows (6.4).

Measured and not worth doing:

- A slower zoom ease for the first 3 s, or deferring the declutter and the first road-label
  pass: the work only moved later.
- Hiding all of Vela's runtime symbol layers for the first 2.5 s: the reveal has its own dip.
- Tile workers at background priority: no gain, street detail later.
- Waiting for the voice lines or for map idle before starting: no gain.

### 4.7b Turns and trip playback

#### Turns

`TurnDeclutter` cuts the map back to street names while the follow camera swings, because symbol
placement re-runs on every frame the camera rotates. On a Pixel 4a Davis demo drive at 3x, turn
seconds ran 40 to 49 fps with all layers and 48 to 60 with it. No one layer group carries the cost.

- While the bearing error is at least `START_DEG` (15) for `ARM_FRAMES` (3) frames in a row,
  every visible symbol layer is hidden except the street names and shields under every look's
  ids (`TurnDeclutter.keeps`), exit numbers, the `vela-nav-` callouts, the arrow and the turn
  arrows' heads (`vela-turn-arrows-head*`, symbols; their shafts are lines and stay anyway). They
  return once the error stays under `CALM_DEG` (4) for `SETTLE_MS` (1 s).
- Only layers visible when the hide began are touched. The open places layers are re-filtered
  by `applyOpenPlacesHidden` after a restore. The overview takes the layers back first.
- Each flip re-lays out the layers' sources, a 60 to 200 ms map frame. With the
  start threshold at 10 degrees, a gentle curve, which holds an 8 to 11 degree error, flipped
  the map through every bend.
- Settings > Performance "Simplify the map in turns" (`TurnDeclutterPref`, pref
  `turn_declutter`, default on). Dial `debug.vela.tune.turnDeclutter 0` turns it off, read at
  each drive's start.
- A hand gesture hides nothing: strokes with rests between would flip the set twice per stroke.
- While the camera is off the car the cross-street bubble layers are hidden. The turn and exit
  callouts stay.

#### The drive's look

What a drive changes on the map is keyed on `DriveLive`: a drive runs and is not paused. It is
written by `NavController` with the drive's state, so it is right in the background too. Keyed
on it: the declutter (place tiers hidden, places cut to fuel, the car-mode strip of shields,
trails, bike routes, transit and minor place labels, transit stops, lights and signs from z15.4),
3D buildings off, no traffic raster and no transit line accent, the places hold at the start,
level water names, the road-name bubbles in place of the basemap's names, the building floor
for far tiles (4.7b, Tile level of detail) and the heat cap.

- Off the route and while a reroute is asked, `navMode` is off (the arrow is drawn free, 4.6)
  and the look stays, so a missed turn does not pop places and shields up at the turn, fade 3D
  buildings in, fetch the traffic raster and re-lay out the basemap, then undo it all when the
  new route lands.
- A pause takes it off: a pause has no end in sight, the car can go anywhere, and the street
  names and places come back. Resume puts it back.
- The route line, the arrow, the cross-street bubbles' progress and the camera stay on
  `navMode`.

#### Camera-idle work

MapLibre reports camera idle after every `moveCamera`, so under a follow ticker the idle listener
fires every frame. Its work (the viewport pass, the building-overlay gate, the warm-up schedule)
runs at most once per `IDLE_WORK_GAP_MS` (1 s) while the camera moves, plus once
`IDLE_WORK_TRAIL_MS` (250 ms) after the last idle event.

- The nav road-name pass does not run below zoom 14.6: its query returns every road name in
  every loaded tile on the main thread.

#### Tile level of detail

MapLibre 13.6.1 (OpenGL artifact). `setTileLodPitchThreshold(30 degrees)`,
`setTileLodMinRadius(1)`, `setTileLodScale(6)`, zoom shift 0, set once at map creation: above
the threshold, tiles away from the view point load at lower zoom. The engine's default of 60
degrees never engages at the drive's 55. Zoom strokes over a tilted drive view in San Francisco
ran 51 fps and about 190 map requests with it off, 55 and about 95 on.

A layer's minzoom is also checked against each tile's zoom, so a far tile loaded at lower detail
drops every layer whose minzoom is above it. Two follow from that:

- Road widths read the zoom alone (the one-way twin layers, 6.2): a width that also read a
  feature property came out narrower on a lower tile, with a step at its edge.
- During guidance the building footprints (`building`, `vela-ovl-*`) take tiles from zoom 14
  (`applyBuildingFloor`), so the far tiles keep their houses. At minzoom 16 they came and went a
  tile at a time ahead of the car. On the emulator with the drive's tiles forced three levels
  down (`lodShift -3`) the houses were gone before and drawn as at full detail after. Their
  opacity ramps from 0 at camera zoom 15.5 (`BUILDING_FADE_FROM`) to 1 at 16, where the drive
  camera zooms out at speed (`NavFraming.ZOOM_FLOOR` 15.5): a step at 16 dropped every house in
  one frame. Outside guidance the layers keep minzoom 16 and full opacity.

#### Work beside the map

The render thread shares the fast cores with the rest of the app, so background work that never
ends shows as dropped map frames (33 against 57 fps on a 117 km demo drive from Davis at 3x; a
4 km route shows none of it).

- Plate cameras on the shown routes are worked out once per set of routes (`flockOnRoute`).
  Only a set over `CONTROLS_ONSCREEN_CAP` is cut to the view, from the list in hand.
- An on-device route search ends when its caller stops waiting (4.5).
- Starting a drive cancels the chooser's background fetches (`cancelChooserPrefetch`).
  `HiddenWebView.request` stops a page whose request was cancelled or timed out, and logs each
  page asked, answered, given up and destroyed under `VelaWeb`.
- The streamed speed limit is read, not mounted (`data/StreamedSpeedLimit`): the tile under the
  car at the archive's deepest zoom, decoded by `core/util/MvtLines`, nearest tagged line within
  20 m, twelve tiles kept, an empty tile asked again after 60 s. Mounted as an invisible layer,
  every tile the tilted view covered was requested.
- The streamed archive carries `maxspeed:conditional`. `OsmMaxspeed.conditionalKmh` applies its
  time rules at the phone's local time on every lookup: hour ranges, past midnight included,
  optionally after weekdays. The last rule in force wins. Weather, weight, date ranges and a rule
  with a quoted comment are never in force, so the plain `maxspeed` shows. The obf path reads
  OsmAnd's plain limit and does not apply them.
- Whether a downloaded region answers the limit is decided by its boundary
  (`RoadLimit.holdsRoads`, the phone's `limitsOnPhone` and the car's sign), not the engine's box. Dial `debug.vela.tune.streamLimits 1` reads the streamed limits over a
  downloaded region too.
- `offline/ReleaseRedirects`, in the map's HTTP client and the speed-limit reader's, keeps the
  signed address a release file redirects to until a minute before its `se` time, at most 30
  minutes. Anything but a success drops it. Without it each range read is two round trips.

#### Idle and background cost

MapScreen reads the sheet's edge and the puck's screen position through `SheetEdge` and
`PuckScreen`: composition sees threshold booleans and layout reads the position. Also gated: the
speed readout recomposes on a new digit only; a newly closed place updates the places filter,
not the sources; the nav notification re-posts only when what it shows changes (`notifKey`); the
screen-on flag drops while a drive is paused; the compass sensor is registered only on the bare
map in the foreground; the last-known position is written at most once a minute or after 100 m
(`LocationProvider`); the voice's AudioTrack is paused after each prompt; the day and night
theme ticker waits in the background.

A stopped activity (the screen off, another app in front) pauses the map's frame loops, but not a
sensor listener or a loop on a timer, and it does not recompose, so an effect keyed on the drive
is not ended by a drive that ends there. So:

- The drive's motion sensors (the linear accelerometer and rotation vector for the arrow's speed,
  the gyroscope and game rotation vector for the gyroscope arrow, about 130 events a second
  together) are registered only while the activity is started and the drive runs
  (`DriveLive.sensorsWanted`, on the lifecycle and on `DriveLive`, not on composition).
  Emulator, a drive in Davis with the screen off: the app held four of these sensors and
  `Stillness`'s accelerometer before, and the accelerometer alone after.
- The map's timer loops wait while the activity is stopped or the map is hidden
  (`MapHidden.awaitShown`): the cross-street callouts' pass (2 s) and progress (80 ms), the turn
  callout's side (150 ms), the building-overlay gate (4 s) and the painted-roads dial (2 s).
- `Stillness` (the accelerometer at rest test) and the speed-limit reader keep running with the
  screen off: guidance and the speeding alert read them.

#### A hidden map

`MapHidden` is true while nothing of the map can be seen: the glance screen of a turn wake, a
Settings page once it has slid in (no entry of the page host on screen is the map's, so the map
still moves under a page sliding in or out and behind a back gesture), or an opaque page that
covers the whole map (`CoversWholeMap`): the search page, search along the route in portrait (in
landscape it is a column beside the map), the photo viewer, the reviews page (not while a pull to
close shows the map), a transit line's stops (not while it slides away) and Street View at full
screen. `FullPagesHideMapTest` lists them. While it is:

- MapLibre is capped at `HeatCap.HIDDEN_MAX_FPS` (1), whatever the heat.
- The drive's ticker and the free-drive follow write nothing: no camera move, no dot or arrow,
  no route paint, no turn declutter, no road snap query. The arrow's physics, the camera's eases
  and the route pieces' slides go on, and a pending piece swaps at once, since nothing on a hidden
  map can flash.
- The overview does not refit, and the bare map's dot is not moved.

While a car screen is up the map goes further: the map screen is not composed at all, so neither
the map nor its loops run, and a card stands in (`CarPhoneMap`, 10.6).

The first frame it shows again lifts the cap (the ticker, or the map's update pass when no ticker
runs), then writes everything once from where the drive has got to; the free-drive follow takes its bearing and tilt there at once, since it eases them
from the live camera. The cap comes off first because MapLibre sleeps out the rest of a capped
frame on its render thread after drawing it: a first frame drawn under the cap held the next for
up to a second, and a feature query from the main thread waits on that thread the same way.
Emulator (vela_tablet_a14), a drive up F Street in Davis: with Settings over the map it drew 115
frames in 25 s before and 26 after, against 13 to 14 a second with the map shown; the first frame
after Settings closed came 216 ms later. Pixel 4a, a simulated drive in Davis: under search along
the route the map drew 39 to 60 frames a second before and 1 after; the first frame after the page
closed came 87 ms later.

#### Measuring

- Frame rate: `debug.vela.fps` and `scripts/map-fps.sh` (section 13). A `VelaFps` line carries
  the second's zoom range and bearing change, so a dip at a turn reads off the log. With "Zoom to
  the next turn" on it also carries the next maneuver's screen column and row (`turnX`, `turnY`),
  the row the framing model predicts for the same camera (`pred`), the live card edge (`card`)
  and the one the framer adopted (`top`), the tilt, the ground distance, the arrow's pad and the
  arrow's heading (`hdg`, against the camera's `brg` the yaw), window px, so a miss on a
  drive can be laid at the model or at its inputs.
- Layer bisect: `debug.vela.hide`, re-applied every 250 ms while set, so layers nav adds at
  Start are hidden too.
- Thread CPU first: `adb shell top -H -b -n 2 -d 5 -p <pid> -o TID,%CPU,CMD -s 2`. Coroutine
  workers on both Default and IO are named `DefaultDispatcher-worker`.
- `debug.vela.tune.offline 1` makes `MapViewModel.isOnline` answer no, so search takes the
  offline path (`OfflinePoiStore`, the places archives, `OfflineAddressStore.geocode`) on a phone
  that is online. Read on every call; `setprop` it back to 0 after.
- `debug.vela.tune.demoSpeedup <n>` runs a demo drive at n times real time, as a trip replay
  runs. `debug.vela.tune.camTurnTau <s>` replaces `CAM_BRG_TAU_TURN`.
- Traps: the travel mode is sticky, and a demo started in walking mode skips the driving
  declutter. A first zoom past z17 dips whatever is hidden; that is the next level's tiles.
  Measure a long route and alternate A and B runs.

Measured and not worth doing:

- One synthesis thread (`debug.vela.tune.synthThreads 1`): prompts about 30 percent slower, the
  dips at turns unchanged.
- A slower turn swing (`camTurnTau` 0.8): 35 to 45 fps on the worst dip over three turns, too
  few to call.

### 4.8 Route line rendering

#### The geometry drawn

- A hybrid route (`GOOGLE_HYBRID`) carries `Route.drawPolyline` from `HybridRoute.drawLine`,
  which is OpenStreetMap geometry where it can be: the roads are drawn from OpenStreetMap, and
  Google's line sits a few meters off their center on curves. Where Google's line runs along
  the open route, that route's own line. Inside a stretch where they differ, the matched road
  shape (Valhalla, only when the match has no off-line part). A piece whose ends are over 25 m
  from Google's or whose length is off by a third keeps Google's line, and so does an open
  route piece that goes more than `OFF_M` (15 m) from Google's anywhere, read every 20 m
  (`HybridRoute.staysNear`). Stretches are found from Google's side only, and an open route that
  takes an exit and the entrance straight back stays near Google's line the whole way.
- A piece left on Google's line is nudged onto the middle of the map's roads (`RoadCenter`),
  from the tiles the naming already read (`RoadNameTiles.roadsAlong(fetchMissing = false)`, up to
  `DRAW_ROADS_MAX_TILES` 48; nothing is requested for it, and a tile not in hand is left out).
  The tiles' bytes are kept for the last 96 tiles, two stretches' worth. The line is read every `STEP_M`
  (6 m). A point moves sideways onto the nearest car road within `MAX_OFF_M` (9 m) that runs
  within `ALIGN_DEG` (25) of the line's own heading. It stays where Google put it when no such
  road is there, or when roads on both sides are within `AMBIGUOUS_M` (3 m) of equally near. An
  unmoved run under `BRIDGE_M` (40 m), a junction, takes the moves either side, and every move
  is averaged over `SMOOTH_M` (18 m) each way so the line eases on and off a road. On a
  captured 12 km town route, Google's line sat a median 0.8 m and at most 3.4 m off the road's
  middle, 67% of it by more than half a meter, and the nudge added no more than 10 degrees of
  bend in any 48 m. It runs once when the route is built, off the main thread (13 ms for that
  route on a desktop JVM), never per frame. `made` gains `nudged=<meters>`.
- MapScreen draws `roundBends(removeZigzags(straightenCircles(line)))` (`core/nav/RouteSmoothing`).
  Guidance keeps the router's line.
- The arrow sits on the drawn line. Its heading, and so the camera's, comes from `puckLine`,
  `straightenJogs` of the drawn line, so neither turns into a median jog and back out.
  `RouteSmoothing.alongOriginal` and `mapAlong` map a distance on the drawn line to the same
  place on `puckLine`. On 39 captured routes the arrow is never more than 1.4 m from the line.
  Riding `puckLine` it was over 3 m off on 29 of them, up to 11.7 m.

The rules only drop or cut router vertices, and never touch a bend that keeps turning one way.

- `straightenCircles`: the median-jog rule at traffic-circle size (`CIRCLE_MAX_SPAN_M` 45,
  `CIRCLE_MAX_JOG_M` 8). A route straight through a small circle follows half the ring.
- `removeZigzags`: drops a vertex whose segments are both under 35 m, that turns 15 degrees or
  more with an opposite turn of 15 or more next to it, within 4 m of its neighbors' line. Up to
  four passes, at most 5.3 m of movement.
- `roundBends`: junction corners first (`roundCorners`), then bends under `ROUND_MAX_TURN_DEG`
  (45) are cut twice, by at most `ROUND_MAX_CUT_M` (8 m) or a quarter of the shorter side.
- `roundCorners`: a corner is a vertex whose chords `CORNER_LEG_M` (12 m) long either side turn
  45 to `CORNER_MAX_TURN_DEG` (160) degrees, one per `CORNER_MERGE_M` (15 m) run turning the same
  way (the sharpest); a jog one way and back is two. The line from `CORNER_CUT_M` (10 m) before it
  to 10 m after it, or `CORNER_CUT_SHARE` (0.45) of the way to the next corner or an end if that
  is less, becomes a quadratic Bezier with the corner as its control point, a point every
  `CORNER_STEP_M` (1.5 m) at most. A cut under `CORNER_MIN_CUT_M` (2 m), or a turn past 160
  degrees, keeps the point. A right angle's curve passes 3.5 m inside the corner, within the
  stripe's 4.25 m half width, so the line and the arrow on it curve through a turn the way the
  car does: two roads' centers meet at a point, and the stripe drew that point. Over the 39
  captured Google lines no router point is more than 4.6 m from the drawn line and no line
  is more than 0.9% shorter. Things placed by a share of the line's length (the traffic colors)
  drift by up to that share.
- The median-jog rule (the arrow's heading only): a stretch up to 140 m that leaves a straight
  road by 1 to 12 m and rejoins it within 2 m, on the same heading in and out within 3 degrees
  and along the chord within 7, becomes its chord. On the drawn line it put the stripe on the
  median of a divided road (up to 11.3 m off).

`RouteSmoothingTest` bounds them over 39 captured Google lines: no line longer, no length change
over 0.5 percent, no router point more than 12 m from the smoothed line.

#### The moving cut

The line is inserted above all road, bridge and building geometry and below labels: under the
lowest label (`MapLayerOrder.route`, 6.3 Draw order).

- During a drive the route is a traversed full line, a far tail, a 3 km ahead window and a
  400 m cut piece (`ROUTE_CUT_LAYER`) on top. The split is geometry, with traffic spans
  remapped onto each piece: MapLibre bakes a `line-gradient` into 256 texels and has no line trim.
- Per frame only paint changes: the cut piece's gradient carries the cut at 1.6 m per texel.
  Route geometry is never moved per frame or on a short timer. The cut is a ramp a little over
  a texel wide (`NAV_CUT_SOFT`, an `interpolate` on `line-progress`), not a hard `step`: a
  hard cut can only sit on a texel's edge, so it would move in 1.6 m jumps behind the arrow. The
  ramp changes the texel it covers a little each frame, so the edge
  glides. With the trail off it fades from the ahead color made clear. Traffic edges past the
  ramp stay hard, and every other piece keeps its `step`.
- The cut piece slides about every 300 m. A piece or window that already reaches the route's
  end does not slide or re-anchor, or the last `NAV_CUT_SLACK_M` and `NAV_WINDOW_SLACK_M` of
  every drive re-upload per frame.
- With the driven trail off (`RouteTrail`, default off) the ahead line's gradient is transparent
  up to one texel before the cut piece's end, so the piece paints over nothing.
- A drive drawn free (paused, or off its route until a new route lands, `navFreeDrawn`) draws the
  whole line as one piece (`ROUTE_LAYER`) cut at the fraction the drive last had
  (`drivenFraction`), with the driven part in the trail's color (`drivenColor`: gray with the
  trail on, transparent with it off) and traffic stretches from the cut on. Cut at 0, a missed
  turn or a pause would draw the route again from the trip's start. A new route resets the cut to 0,
  since it starts where the car is. The car map follows `RouteTrail` too (10.6).
- Every moving piece is double-buffered (`ROUTE_*_B`). A re-anchor uploads into the hidden
  copy, tagged with a generation number (`ROUTE_GEN_PROP`) and drawn at `ROUTE_PENDING_OPACITY`
  (0.004; at 0 MapLibre never tiles the source). One frame after `querySourceFeatures` finds
  the tagged geometry, the copy goes to full opacity and the other is hidden. Re-anchored in
  place, the new gradient painted the old geometry for a frame.
- The far tail is not waited on; it is usually off screen, where tiles never load.
- A copy outside `projection.visibleRegion` (read at most once per frame) swaps at once. The
  query is a blocking round trip to the render thread, 3 to 45 ms on a Pixel 4a.
  `ROUTE_PENDING_MAX_PASSES` (40) is the backstop for a copy on screen whose tiles never report.
- A cut piece under `ROUTE_PENDING_MIN_DP` (4 dp) long on screen swaps at once too. MapLibre's
  tiler drops a line shorter than 0.375 px of its tile, so below about z6 the 400 m piece is in
  no tile, and waiting on it costs all 40 queries at every slide. A few dp under the arrow cannot
  be seen to flash. The window still waits at every zoom: its swap shows the far tail with it,
  which zoomed out is most of the route on screen.
- While the camera is detached, a cut piece off screen is not repainted per frame.
- The six piece layers have no opacity transition (`lineOpacityTransition` 0); the default
  300 ms fade dipped the route on every swap.
- A change of color, trail setting or traffic spans repaints every piece in place
  (`paintReset`) and never re-anchors: paint lands at once and geometry a few frames later.

#### Colors

- The line is free-flow blue except where a traffic span colors it, as Google draws it and as the
  car map does. The delay of the trip ahead (`TripTraffic`, 4.2, Traffic grade) colors the time
  left in the bar, never the line, so a trip with no slow stretch reported is never amber end to
  end.
- A piece takes its base color from the route, not from whether the piece has a span
  (`routeGradient(routeHasSpans =)`), so a paused drive's one color reaches every piece.
- A paused drive draws the ahead line in `ROUTE_PAUSED_COLOR` (`#9C8AD6`), no spans, one color
  end to end. A slate gray vanishes into the dark map's road fill.
- The route preview draws each traffic stretch as its own line (`ROUTE_TRAFFIC_LAYER`, one
  feature per span, colored by level, from the driven fraction on). A gradient texel on a 30 km
  trip is about 120 m, too coarse for a short jam.
- Alternates draw below the selected route, nearly as wide (6.3), as a faded blue fill on
  `ALT_ROUTE_LAYER` inside a darker outline on `ALT_ROUTE_EDGE_LAYER` (`line-gap-width`):
  `#7FA9F0` in `#3566C4` on the light map, `#7C9FE0` in `#0E2247` on AMOLED, `#DCE7FF` in
  `#2F7BF0` on the dark map, where a mid blue is the roads' own family. A plain gray reads as
  one more road on a dense grid.

### 4.9 Road furniture, cameras and alerts

#### Traffic controls

- Signals, stop signs, level crossings and speed humps come from the per-region road-features
  bake, with Overpass as the fallback only where no region exists.
- Same-kind nodes within `CONTROLS_CLUSTER_M` (45 m) merge to their centroid. OSM maps one node
  per approach, and at 30 m a wide four-way drew two lights.
- Icon size runs from 0.98 at z15.5 to 1.95 at z19.
- The browse map fetches them from z16 and draws them from `CONTROLS_BROWSE_SHOW_ZOOM` (z19).
  Navigation draws from z15.4, just under the camera's 15.5 floor (`NavFraming.ZOOM_FLOOR`).
  With Zoom to the next turn the camera goes as far out as z12, where they do not draw.
- A level crossing or hump within 25 m of a light or stop sign is drawn offset down and left
  (`CONTROL_NUDGE_PROP`). Camera badges nudge up and right.
- OSM maps signals more consistently than stop signs (Delaware's bake: 2,331 signals, 2,144
  stops), so a residential area can show lights and no signs.

During a drive only controls on the route are drawn, tested on raw nodes before clustering,
since a cluster's centroid sits in the junction's middle. The corridor fetch is 120 m wide.

- A light, hump or crossing counts within `SIGNAL_ON_ROUTE_M` (12 m) of the route
  (`RouteProjection.signalIsOnRoute`). The cross street's approach, the other carriageway and
  the parallel street are farther. Direction is not tested: a middle node is on two roads.
- A stop sign counts within `STOP_ON_ROUTE_M` (20 m) when its road orientation (0 to 179, from
  the bake) is within 40 degrees of the route's bearing there (`RouteProjection.stopIsOnRoute`,
  `alignedWithRoad`). Direction alone keeps the sign on the parallel street; distance alone
  keeps the one facing the cross street.
- A stop sign with no orientation counts within `STOP_NO_BEARING_M` (10 m). On a Davis route the
  route's own signs sat 0 to 8 m from the line and the cross streets' 12 to 25 m. The live
  Overpass path never has an orientation.
- A stop sign on the far side of a junction holds the other direction
  (`RouteProjection.stopsNotFarSide`): OSM maps one sign per approach a few meters before the
  junction, so leaving it the route runs over the sign for the traffic coming the other way, or
  out of the street it turned onto. A sign more than `STOP_JUNCTION_NODE_M` (5 m) and at most
  `STOP_FAR_SIDE_M` (20 m) past a junction is dropped, unless another junction lies ahead of it
  within 20 m. A junction is a corner the route turns at, or the middle of two or more signs
  within `STOP_JUNCTION_M` (30 m) of each other.
- The bake (`scripts/road_features_tsv.py`) takes a node's orientation from drivable ways only
  (motorway to track, a `*_link` ranked with its parent). A stop line's node is often shared with
  a crosswalk, which runs along the main road. A stop sign on a node shared by several roads
  takes the most minor road's orientation. It is empty when the sign is tagged `stop=all`, or
  when the most minor roads through it differ by more than 40 degrees.
- The set is keyed per driven route, so a same-course heal never refetches, and capped at
  `CONTROLS_ROUTE_CAP` (800) nearest the start.
- While a corridor set is loaded the viewport path neither refetches nor runs its zoom-clear
  branch, and the viewport job re-checks ownership after its settle delay, or a box set
  replaces the corridor set 350 ms later.
- Corridor queries run off the main thread through `SegmentIndex` (line simplified to 3 m,
  segments in 0.01-degree cells). A whole-region parse reads the inflated bytes once and parses
  decimals by hand into primitive arrays.

#### Plate cameras

- `FlockCameras` ships a bundled floor plus a hosted update: a gzipped `lat, lon, operator,
  direction` TSV, about 129,000 points in the bundled July 2026 snapshot, loaded off the main
  thread into flat arrays with a 0.1-degree grid. The loader prefers the higher version and
  deletes a download the bundled floor has passed.
- The weekly bake asks Overpass for every `surveillance:type=ALPR` node as CSV (157,576 nodes,
  7 MB, in November 2026; the same reply as JSON is 59 MB and ran past the servers' gateway
  timeouts). It tries the three servers in order, twice, ten minutes apart. No answer, or one
  under 90 percent of the published count, keeps the published file and ends the run with a
  warning.
- With a route up (chooser or drive) only cameras on a shown route draw (`FlockCameras.along`,
  45 m and facing the road). With no route the layer shows the viewport's.
- Badges cluster at 40 m: below z16 one badge per cluster, from z16 one badge and a facing cone
  per head. The badge carries no count.
- Direction (`CameraFacing`): the camera's facing against the nearest non-degenerate route
  segment's bearing as undirected lines, `min(d, 180 - d) <= 50` degrees. A camera with no
  facing counts. Applied to route counts, the avoid re-rank, the alerts and the route bar.
- "Avoid surveillance cameras" (`FlockRouteAlert`, also the pickers' "Avoid cameras" chip, which
  refetches the routes) re-ranks the alternates on offer. It considers routes that pass fewer
  mapped cameras than the leader and add at most the lesser of 25 percent of the fastest
  route's ETA and 10 minutes. Among those routes the fewest cameras wins, with ties going to
  the faster route. A negative or nonfinite ETA cannot qualify.
- A saved route that leads the list keeps the lead (`CameraRoutePlan.keepsSavedLead`): the
  re-rank leaves the order alone, the side-street pass skips the saved route, and a kept detour
  goes in as the second row, not selected. Every row, the saved one included, shows its count
  from the current camera data. Tapping the "Avoid cameras" chip on is an ask for that trip:
  the re-rank and the pass then treat the saved route like any other leader until directions
  close, the chip turns off, a saved route is opened from the list, or the trip's end moves more
  than `ASK_SAME_TRIP_M` (150 m). The Settings switch alone is not an ask.
- "Try side streets around cameras" (off by default, under the re-rank, drive mode only):
  `CameraDetour` clusters each route's cameras (join 40 m, nearest first, at most 3) and tries
  the points 150 m left and right of the road at each. A candidate whose count drops within the
  same cap is kept and the next cluster builds on it. Each directions request allows up to
  6 side-street requests, including any needed after a recount. A pass tries up to 4 per
  route and skips clusters within 60 m of one already tried in that pass.
  `CameraDetour.choose` selects the leader from the retained results.
- Each camera comparison belongs to the current directions request and route order. A
  saved route moving to the front, a no-toll route joining the list, or a resnapped route line
  triggers a recount. Closing directions or starting navigation discards pending comparison
  and side-street results.
- A kept route leads the list and carries its waypoint plan (`Route.detourPlan`). A drive on it
  holds the detour points as silent stops, which every recheck routes through and nothing speaks
  or lists. A reroute drops them (4.4): a driver who left the detour's way is taken on from there. `NavSession.withSilentVias` puts those still ahead back in after a
  mid-drive stops edit.

#### Alerts

- Camera alerts (`CameraAlerts.due`): `LEAD_SECONDS` 12, floored at `MIN_LEAD_M` 150 and capped
  at `MAX_LEAD_M` 600, silent below `MOVING_FLOOR_MPS` 2.0, once per camera per route, never
  for a camera behind. Cameras within 40 m along the route are one alert. A speed camera alert
  is spoken and shown as a heads-up card for 6 s. A plate camera alert is the card, the voice,
  or both, by its two settings.
- Speeding alert (off by default): after 4 s continuously over the limit, re-armed after 8 s
  back under, at most once per 45 s, with the badge's 5 km/h tolerance.
- Speed limit drop warning (`LimitDropAlert`, off by default, issue #857), during routed
  navigation only:
  - Limits along the route are `Route.limitSpans`, meters along the polyline with km/h. The obf
    router fills them from each segment's `maxspeed` in the driven direction, with the badge's
    rules (untagged, `none` and 150 km/h or more are unknown); `chainOnDevice` shifts each leg's.
    Every other route has none, and the drive samples it ahead of the car: every
    `SAMPLE_STEP_M` (25 m), skipping points within `TURN_SKIP_M` (30 m) of a maneuver, through the
    badge's sources (`MapViewModel.roadLimitLookup`: the downloaded region where it holds the
    roads, else the streamed archives). A chunk of `LIMIT_SCAN_CHUNK_M` (2 km) is read once the car
    is within `LIMIT_SCAN_AHEAD_M` (1.5 km) of the end of what is read.
  - `LimitDrops.find` leaves out spans shorter than `MIN_HOLD_M` (150 m), bridges gaps up to
    `GAP_BRIDGE_M` (300 m) with the limit before them, and measures a drop from the highest limit in
    the `REF_WINDOW_M` (500 m) before it since the last drop. A drop counts at 20, 30 or 40 km/h, or
    10, 20 or 25 mph less 1 km/h for the rounding of mph tags (default 30 km/h, 20 mph).
  - `LimitDrops.due`: lead `LEAD_SECONDS` 36, floored at 300 m and capped at 1,000 m, silent below
    `MOVING_FLOOR_MPS`, once per drop, never for one behind. A drop within 100 m of one already
    announced on the drive is not said again after a reroute. A driver already within 5 km/h of
    the new limit gets nothing. The warning is the card for 6 s, the voice when "Say it out loud"
    is on (a chime in Alerts only), a car toast, and a `K` note in the trip file. A recorded-trip
    replay reads nothing.
- The voice has three modes (issue 735), one state shared by Settings > Voice > Spoken
  directions and the drive's speaker button, which opens the three with the current one filled
  and steps On, Alerts only, Off, On on a long press
  (`MapViewModel.setVoiceMode`, prefs `spoken_directions` and `spoken_alerts_only`,
  `VoiceGuide.muted` and `alertsOnly`, the holder `VoiceAlertsOnly` for the hold control). In
  Alerts only the speeding, speed limit drop, speed camera, plate camera and bridge alerts play `VoiceGuide.alertChime`,
  two short notes at 1046.5 Hz, instead of their spoken line (`NavController.alert`); every
  other chime and every prompt stays silent. Off is silent throughout. The car's speaker button
  steps the same three in the same order (`CarVoice.step`, issue #842) and shows the mode as
  its glyph (`ic_car_unmute`, `ic_car_alerts`, `ic_car_mute`); the car settings switch sets On
  or Off and leaves Alerts only (`CarVoice.set`). Both write the same two prefs; the phone's
  state follows the prefs through a listener, so the two never disagree. Every spoken line and
  chime goes through `VoiceGuide`, whose `muted` gate is the one check. Muting cuts the line
  being spoken, drops the queue and drops a line still waiting for its focus lead (9.1). A car
  host that reads the turns aloud itself is outside this switch (10.6).
- Bridge openings (`BridgeAlert`, on by default): a drive whose line enters the Netherlands
  (`NdwBridgeOpenings.inNetherlands`) fetches NDW's `planningsfeed_brugopeningen.xml.gz`
  (about 115 KB, DATEX II v3), keeps the bridges within 30 m of the line and asks again every
  `BRIDGE_REFRESH_MS` (5 min) for the whole drive, since the feed lists only bridges with an
  opening and one can be planned after the first ask. An alert is keyed by the bridge's meters
  along the line, not its place in the list. `BridgeAlerts.due` gives one alert per bridge
  within `AHEAD_M` (5 km): "open" for a record with status `implemented` or `beingImplemented`,
  else "opening planned at" for a planned opening within `MARGIN_MS` (3 min) of the time you reach
  it, from the route's remaining time per meter. A planned bridge that opens is announced again.
  `beingTerminated` records are dropped, and an "open" record older than `MAX_OPEN_MS` (60 min)
  is ignored: the feed keeps some that were never closed. The alert is the card for 6 s, the voice
  (a chime in Alerts only, like the camera alerts) and a car toast. A recorded-trip replay asks
  nothing.

#### Street callouts

Cross-street labels are points Vela places, not line-center labels on the basemap layer.

- The pass runs once per 400 m of progress or when the upcoming turn targets change, never on a
  short timer. A quantum is marked done only once something was placed.
- Per crossing street: where it meets the route window (first proper crossing, else a
  T-junction end within 25 m, 60 m for a next-turn target), then `NAV_XLABEL_OFFSET_M` (35 m)
  up the street, on a ladder of offsets on both sides, the first with clearance. Points carry a
  `tier` for the class split and zoom gates.
- Clearance runs from the route to the bubble's anchor, the tip of its tail. The chip is wider
  than the anchor, so the gap on screen is under `NAV_XLABEL_CLEAR_M` (44 m). Below
  `NAV_XLABEL_MIN_CLEAR_M` (26 m) no callout is drawn.
- Those meters (offset, clearance, its floor, the furniture gap) fit the screen at town speed,
  about zoom 17.5. At fixed meters the camera's zoom-in before a turn or at a stop pushes the
  bubbles off the screen's sides. Google Maps, on the same Davis streets, keeps its gray street
  bubbles right beside the route at every zoom.
- The meters are multiplied by a level picked from the camera's zoom (`XLabelScale`): `LEVELS`
  1, 0.7 and 0.5 for `ZOOMS` 17.5, 18.0 and 18.5, about 2^(17.5 - zoom); 1 below 17.5 and 0.5
  above 18.5. The level changes only after the zoom has stayed `MARGIN` (0.15) past the
  midpoint to another level for `SETTLE_MS` (1.5 s). It then takes the level nearest the zoom,
  so braking to a stop goes from 1 to 0.5 in one move.
- The drive zoom rides with speed across these levels (18.5 at a stop, 17.3 at 13 m/s, 4.7), and
  every new scale places every bubble again, which MapLibre fades in as new symbols. A scale
  that followed the zoom, placed again on each 0.08 of change, did that 19 to 27 times on a
  four-minute town trace (`XLabelScaleTest`: the speed drifting between 4 and 12 m/s with swings
  that last seconds, and one stop); the levels do it 5 or 6 times.
- The pass keeps its streets. Every `NAV_XLABEL_RESCALE_MS` (500 ms) the loop hands the zoom to
  `XLabelScale`, and on a new level the bubbles are placed again from those streets: arithmetic,
  with no new map query. A pass places at the level in force, so a pass alone does not change
  the distances. Dial `xlabelFixed` 1 keeps the fixed meters at every zoom.
- Each street keeps the side and rung it was placed on (`XLabelPick`) for the rescales and the
  next passes, while the bubble still clears the route by `NAV_XLABEL_MIN_CLEAR_M` and no
  furniture: it slides along its street. Picked afresh each time, a bubble jumped to the other
  side of the road, and MapLibre drew the moved one at once where a matched one fades.
- A callout covers nothing. A candidate within `NAV_XLABEL_AVOID_M` (30 m) of a drawn light,
  stop sign or camera is skipped (`crossLabelPoint(avoid=)`), and the cross-street layers sit
  below the camera badges, the controls' collision claim and the POI layer, so they yield.
- The street the next turn enters (turn, slight, sharp and roundabout-exit maneuvers that name
  a road or ref) gets a blue callout on `NAV_TURN_LAYER` (`#1A66D9`) with its tail on the corner
  (`turnCalloutFor`). For a left the bubble reaches right of its tail, for a right it reaches
  left (`TurnCallout.side`, a bubble image with its tail at one end), so it stands over the
  cross street the car does not take: centered on the corner it covered the turn arrow's head.
  It never yields. While a light, stop sign or camera is within 15 m of the corner, the tail stays
  on the corner and the bubble moves `NAV_TURN_NUDGE_DP` (32 dp) on screen along the new street's
  direction mirrored through the corner (`TurnCallout.nudgeDeg`, the layer's icon and text
  translate, anchored to the map), the same at every zoom. Stepped 20 m along the street instead,
  the bubble left the screen at the zoom the camera takes at a stop. A side bubble that would
  run off the screen's edge reaches the other way while its own side has no room
  (`turnCalloutSide`: its text measured bold at 13.5 dp, at most 12 em, plus 18 dp; 8 dp kept to
  the edge; checked every 150 ms, the feature re-sent only when the side changes). It goes back
  once its own side has 16 dp more than it needs, so it does not flap, and a left turn near the
  right edge keeps its whole street name. A roundabout's exit, bubble centered over its tail, steps into the new street
  until 30 m clear (`TURN_CALLOUT_STEPS_M`, up to 60 m). That street leaves the white
  cross-street callouts.
- A passed callout is let go when its anchor projects within 28 dp of the nav bar's top edge
  (`navBarTopPx`) or off either side, checked every `NAV_XLABEL_TICK_MS` (80 ms), with
  `NAV_XLABEL_DROP_BEHIND_M` (600 m) as the backstop.
- A let-go callout fades on `NAV_ROADLABEL_FADE_LAYER`, a collision-free layer whose constant
  opacity falls to 0 over `NAV_XLABEL_FADE_MS` (1.2 s). It is filled `NAV_XLABEL_HANDOFF_MS`
  (250 ms) before the main layers let go. A data-driven opacity on the main layers would re-run
  their placement every tick.
- The main layers' filter is one `atM` threshold, lifted on re-upload over any callout whose
  street was already let go within 60 m.
- `atM` is measured along the current route line, so a new line starts the threshold over
  (`resetNavLabelsForLine`, at the top of the label effect). Reset only when navigation starts,
  a reroute, a healed route, an added stop or an accepted faster route would leave every white
  callout of the new line hidden for as far as the old line had been driven.

### 4.10 Trips, replay and demo mode

- The trip format is `core/replay/TripLog`: a `META` header, then route blocks and
  `lat,lng,t,bearing,speed` fixes. Every fix also carries its provider and the engine's
  off-route hit count, and from 2026-11-17 its speed accuracy, course accuracy and the
  accelerometer's at-rest flag: what the position filter took from it. From 2026-11-18 a GPS fix
  also carries the satellites' signal (`GnssSignal`, from the GNSS status the location provider
  listens to while it runs): the mean C/N0 of the four strongest satellites used in the fix, in
  dB-Hz, and how many were used, both empty when no status came in the last 2 s. A share keeps
  them: they hold no position. From 2026-12-07 a fix ends with the phone's clock when it was
  recorded (`TripLog.WALL_FIELD`, `Point.wallMs`): a GPS fix's `t` is the satellites' clock and
  every event line is written on the phone's, which can be seconds apart.
- Trips are segmented. The start route and every mid-drive swap is its own `RP`/`RD`/`M` block,
  active from the fix where it appears. Auditing or replaying a multi-block trip against one
  merged route corrupts it.
- A drive resumed after its process died records into the trip it interrupted: `launchNav`
  (and `adoptCarDrive` for a drive the car started, 10.6) saves the trip id under `trip` in
  `vela_nav_resume`, and resume reopens that file
  (`TripStore.resumeTrip`), writes a `resumed:` note and its route as a block with reason
  `resume`. With no trip to continue it starts one. The fixes either side of the restart have
  a gap between them.
- A drive ended from the notification's End or the car screen's stops the session there; the
  phone sees the drive end without an arrival and runs its own end (`NavController.stopNav`), so
  the trip closes and takes no more fixes, the resume offer is cleared and the route leaves the
  map, as when the drive is ended on the phone.
- `RD` carries the route's provenance flags and source name, then `named=KofN` (how many of
  its lefts, rights and U-turns name a road or a number; ramps, exits, merges, forks and
  roundabouts are not counted, since a sign names them) and `Route.made`, how the steps were put
  together:
  the open route's source and step count, the stretches where Google's line left it and their
  meters, how many were matched, named from tiles or left bare, the naming time, `namingLate`
  when the deadline passed first, and `openNames=` for an open route whose names were checked.
  Counts and milliseconds only.
- An `M` line's text may be followed by tab-separated fields: the road the turn enters, its
  ref, and the step's duration. A replay needs the first two for the callout and the shield.
  Remaining time is the sum of the step durations ahead; a file without them has the route's
  time shared out by step length at parse. From 2026-12-06 seven more follow, what the card and
  the voice read off the step: its lanes, the traffic lights before it, the stop signs before it,
  the arrival's side, the ref's compass letter (`refHeading`), Google's lane words (`laneHint`)
  and `1` for a turn that may be banned. Lanes are written left to right, split by `|`; a lane
  is its indications split by `+` as codes (`s` straight, `n` none, `l` left, `r` right, `sl`
  and `sr` slight, `hl` and `hr` sharp, `u` U-turn, `ml` and `mr` merge, `t` through, `v`
  reverse; any other is `=` and its text with `%`, spaces and the separators escaped), then `*`
  when it is valid for the step and `~` when the router marked it valid but it does not lead to
  the fork after (`Lane.awayFromNext`); `-` is a lane with no indication. Lights and stop signs
  are `at` first when the turn's own junction has one, then each one's meters before the step to
  a tenth, split by `;`. Trailing empty fields are left off, and a file without them reads back
  with none (`TripLog.encodeLanes`, `encodeMarks`).
- An `MU,<t>,<step>,<the step as an M line writes it>` line brings a step of the open block up to
  date when the drive's route is replaced by the same line with more on it: the traffic lights
  and stop signs marked after the route landed (`lightCues`), or steps that changed. One line per
  step that differs from the block written (`TripLog.stepUpdates`, `TripStore.updateRoute`); a
  same-line route whose steps no longer pair up is written as a whole block. A reader replaces
  the step for the whole block. The start block is the session's copy of the route, which has the
  arrival's side.
- A `C,<t>,<screen>,<step>,<type>,<band>,<flags>,<words>` line, then tab-separated
  `<signs>`, `<lanes>`, `<then>`, `<cur>`, is what a turn card showed (`TripLog.cardPayload`,
  `TurnCard`, `diag/CardLog`). `screen` is `phone` or `car`; `step` the shown step's index in the
  block open when it was written; `type` the step's arrow; `band` the distance as a band
  (`TripLog.BANDS`: under 30 m, then 0.1, 0.2, 0.4, 0.8, 1.6, 3.2 and 6.4 km, then far); `flags`
  from `preview` (a swiped-ahead step), `rerouting`, `nosignal`, `banned` (the warning shown),
  `track` (the way to a GPX track), `narrow`, `lanesoff` and `paused` (the car's). `words` is the
  card's text as shown, in reading order split by ` | ` (`TurnCard.words`: in the glance layout
  the sign's streets, a roundabout's exit phrase, the large line and the line under it; else the
  sentence and the sign's other towns); the arrival's place name and address are left out. On
  the car it is the first cue text the host is handed, without the banned-turn note. `signs` are
  the badges, `;`-separated (`Exit 4A` for an exit tab); `lanes` the lane picture, lanes split by
  `|` and arrows by `+` as codes (`s`, `l`, `r`, `sl`, `sr`, `hl`, `hr`, `u`), upper case when
  lit (`TurnCard.lanePicture`: every lane, lit over all of them, as both cards draw them), or
  `hint:` and Google's lane words; `then` the "Then" row as the
  next step's type and its short text; `cur` the shield of the road being driven. A line is
  written when what a screen shows changes, never per frame: a gate of numbers, flags and
  references comes first and only a change builds the line. The phone's card, the car's card and
  the replay build it with the same `TurnCard` functions, the card's own rules.
- A `T` line after `RD` carries the congestion spans (`level:startMeters:lengthMeters;...`), so
  a replay paints the traffic the drive was shown.
- Every nav decision is a `K` line written through `NavSession.onNote`, never with a
  coordinate or a name: a stop reached is noted by count. A recheck's note gives the named
  turns of the candidate against the current route's. An `eta:` note every 30 s records
  minutes and kilometers left, the step, the traffic ratio with the seconds it adds and the
  grade the bar shows (`stale` while the traffic is stale), the number of congestion stretches
  ahead of the car (`Route.stretchesAhead`: the ones whose end is past the car, the one it is in
  included, as the re-check notes count them) and the route's source.
- An `N` line is one call of the nav engine as the drive made it:
  `N,<t>,<kind>,<msSinceFix>,<lat>,<lng>,<speed>,<accuracy>,<bearing>`. Kind `f` is the position
  filter's position for a fix it took, `h` its position for a fix it refused, `r` the fix as it
  came with FreeFused off, `w` the dot's FreeFused on a walk, `d` a dead-reckoned point between
  fixes. A walk's steps are `W,<t>,<intervalS>,<compassDeg>,<stepLengthM>` lines, dropped from a
  shared copy. Files from before the filter (2026-11-17) wrote the fix as it came for `f`
  and the position an outlier hold kept for `h`, and from 2026-11-11 to 11-17 also `h` for the
  dot's low-passed point;
  `msSinceFix` counts from the last fix line, and an empty field was not passed. The location
  path writes the route block first if the route changed (`NavController.syncTripRoute`), so an
  input never lands ahead of the route it ran against. A file runs about 600 KB per hour of
  driving, 39 percent of it `N` lines and 3 percent `RC` (a 4-minute Davis mock drive with two
  reroutes, 40 KB).
- A `routing:` note at the start says the units, the avoid switches, Google traffic, rechecks
  and the travel mode.
- Each route fetch during a drive writes what the routers answered (`TripLines`): a
  `route answers (reroute|ladder|plan):` note with each router's count and time, how many of
  each turn the car round, the heading and how many of Google's were set aside, and an `RC` line
  per route: `RC,<t>,<stage>,<source>,<flags>,<etaS>,<distanceM>,<encoded-polyline>`, source
  `open`, `google`, `phone` or a fallback's, flags `back` (it turns the car round), `later` (it
  does so further on, not where the car is) and `aside`
  (a Google route set aside).
- `TripScrub` drops unknown line kinds, so a new line kind needs a decision there on whether it
  is safe to share. It keeps or drops an `M` line's extra fields with the line, and drops `T`:
  a shared copy's route is trimmed and the offsets no longer fit. `N` lines stay beside the
  fixes it keeps and `RC` lines are dropped (14.3); the `route answers` note has no position and
  is kept. `C` and `MU` lines are kept with the steps they name (14.3).
- Replay is hermetic: `NavSession.replayMode` suppresses live reroute and recheck fetches, and
  recorded swaps play back through `replaySetRoute`.
- A file with `N` lines replays them: the engine gets the drive's own inputs (fix, hold or
  dead-reckoned point, speed, accuracy, heading) at the moment it got them, the fixes move the
  dot, and a route swap lands at the first input that ran on the new block or at the fix where
  the block was written, whichever is first. The engine speaks in the units of the `routing:`
  note. An older file derives the inputs from the fixes as a drive would: GPS fixes of 50 m or
  better only, with their accuracy, and the fix's heading while moving (a recorded 0 is none).
- Re-drive, the debug dial `debug.vela.tune.replayLive` at 1: the replay runs at 1x with
  `replayMode` off and plays none of the recorded swaps, so today's code reroutes live from the
  drive's own inputs. It is how a rerouting change is tried on a recorded wrong turn. Nothing is
  written to a trip; the nav notes and route answers go to logcat (`VelaTrip`, and `VelaRC` for
  the routes when that tag is set to DEBUG).
- The map scales the puck's clocks by `replaySpeedup`: the chosen speed for a trip replay and 1
  for a demo drive, unless `debug.vela.tune.demoSpeedup` is set.
- `NavReplay` runs fixes through the real `NavEngine` and checks cards and voice against the
  maneuver positions, flagging silent turns, early announcements and wrong distances.
  `TripLog.audit(csv)` is the one-call entry. With `N` lines it runs the engine's own inputs,
  headings included; without them it passes each fix's recorded speed, as a live drive does:
  prompt distances, the line at the turn and chained-turn timing scale with speed, and a replay
  without it is timed for a crawl. Not the fix's bearing: one the phone gave none is recorded
  with 0, which reads as north. The on-demand harnesses take `-DvelaTrip=<abs.csv>`
  and `-DvelaSeg=<n>`, forwarded to the test JVM in `core/build.gradle.kts`.
- `DriveReplayTest` checks a change against every recorded drive, on demand:
  `-DvelaDrives=<folder>` (trip `.csv` files and `.zip` bundles, read in memory) and
  `-DvelaDrivesOut=<folder>`, both outside the repository. For each route block it runs the passes
  the block's router runs on its steps (by `source=`: OSRM's eight and `lanesToNextFork`,
  Valhalla's and the on-phone router's, the hybrid's `foldSameRoadMerges`, `foldTurnLanes`,
  `stayOnForks`, `exitTowardNext` and `lanesToNextFork`, the tile-named line's `stayOnForks`),
  then `StepFit` (and `lanesToNextFork` again when it moved a step) and
  `NavEngine.withArrivalSide`, over the recorded steps with their recorded lanes, lights, stop
  signs and side; then `NavEngine.update` over the block's `N` lines with what `NavSession` passes
  it, opener first. A block a re-check or a faster route swapped in (`heal`, `stand-in`, `faster`)
  starts from the block before it through `NavEngine.carrySaid`, as the session's swap does. A
  file without `N` lines has its inputs derived from the fixes as a replay derives them. Each trip
  becomes a masked summary (`DriveMask`: road names as tags R1, R2, route numbers as shapes like
  `{I 2d}`, exit numbers and numbers of three or more digits as shapes, any word outside the
  English nav phrases as W): the steps with their marks, each line spoken beside the recorded `S`
  lines, lane lines, light and stop-sign lines, the arrival's side, and each reroute asked beside
  the recorded `off-route` notes. A block with `C` lines also gets its cards: after each input the
  replay builds the phone's card as `MapScreen`'s turn card is handed it, and the car's between
  the block's first and last car card, each kept when it changes, and matches them against the
  recorded cards by everything but the step index and the road shield beside the distance (a card
  repeated with only those changed counts once). A swiped-ahead step's card is built again from
  the same step of today's steps and compared one to one. A run is diffed against
  `<out>/accepted/` and fails on any change; `-DvelaDrivesAccept=1` makes it the baseline. A file
  from before the marks and the card lines summarizes as it did.
- What `DriveReplayTest` cannot judge, because a trip file does not hold it: steps made from a live
  reply (Google's line and steps, the open router's answer, the map match, tile names, the
  parking-lot word) and the route a reroute fetched; folded renames, so not the road shield beside
  the card's distance where a rename changes it; on a file from before 2026-12-06 the steps'
  lanes, traffic lights and stop signs, so it says no lane line and no light or stop-sign cue there;
  the stops of a trip through stops; the session's own lines and gates (Rerouting, a stop reached,
  a faster route, camera and speed alerts, the reroute cooldown, the back-on-course discard);
  whether a re-check would swap routes at all (it plays the recorded swaps back, so
  `RouteHeal.partsNear` is never asked); a card's romanized names, the "No signal" card and the
  way to a GPX track; and the drive's voice settings (it speaks English with the defaults). A file
  from before 2026-12-06 saved its start block before `NavSession.start` added the arrival's side,
  so it can end in a bare arrival where the drive said the side; the summary's side is the one
  `withArrivalSide` gives.
- Gyro playback, for a mock drive of a recorded trip on a phone lying still: with
  `debug.vela.tune.gyroTrace` naming a nav trace (14.2), the drive arrow's yaw rate is that
  trace's `gyro_dps` at the trace's time instead of the gyroscope's reading (`YawSource`,
  `GyroPlayback`; a row stands for 250 ms, and a row with none leaves the arrow on the road
  ahead), and the accelerometer cap is not applied. The trace's clock is
  `debug.vela.tune.gyroTraceAt`, the `elapsedRealtime` at which its `t_ms` 0 falls; until it is
  set the arrow follows the road. `scripts/mockdrive/MockDrive.java` given a trip file plays its
  GPS fixes as recorded (speed, bearing, accuracy, spacing) and sets `gyroTraceAt` at the first,
  so the trace lines up with the fixes within a fix's age. The recipe: push the trip to
  `/data/local/tmp/trip.csv` and its trace into the app's external files folder
  (`/sdcard/Android/data/app.vela/files/gyro.csv`), `setprop debug.vela.tune.gyroTrace gyro.csv`,
  hold the mock at the trip's first fix, start the drive in Vela (the dial is read when the drive
  starts), then run MockDrive on the trip; clear both properties afterwards. The dial also takes a
  path, or the id of a trip whose trace is on the phone.
- Demo drive (pref `demo_drive`, off by default): `DemoTrace.fromRoute` turns a planned route
  into one `ReplayFix` per second and runs it down the same hermetic path. The drive keeps a
  realistic pace: each step at its length over its time (4.5 to 38 m/s; the route's average or
  13.4 m/s with no times), 13, 8, 5 or 3 m/s through a bend of 18, 40, 70 or 120 degrees
  measured 12 m either side, pulling away at 1.8 m/s2 and braking at 2.2, from rest to rest. A
  constant 72 km/h cut off half the spoken lines on 110 m town blocks; this pace cuts none
  (`DemoTraceTest`). The car waits `START_HOLD_S` (3 s) before pulling away, while the opening
  line is said. Each fix reaches the session as a live GPS fix does (`NavSession.onSimulatedFix`):
  its accuracy (5 m) and, above `SIM_COURSE_MIN_MPS` (0.5 m/s), its course, so a stops edit asks
  for the new route along the car's way (`DemoCourseTest`). The demo drives the route the drive is on: when it changes to a new line that
  starts within `DEMO_REPLAN_NEAR_M` (150 m) of the car (a stop added, the stops edited), the
  trace is drawn again along it from the car's speed (`demoReplanned`). Start with a chosen
  start away from the car drives the planned line from that start; only a real drive re-plans
  from the car first (`MapViewModel.startNav`, `START_FROM_ME_M`; issue #835). It is presented as
  real navigation: the replay controls are hidden and End cancels the demo job, whose `finally`
  resumes live GPS. A demo that reaches the end of its route stays on the arrival card, as a
  real drive does, and Done ends it through `stopNav`.
- `LocationProvider.pinned` holds the simulated position (`SimLocation.onChange` sets it in
  `VelaApp`). While it is set, or a replay runs, `updates()` asks the phone for no fixes: it
  emits the pinned point once a second (provider `SIM_PROVIDER`) and mirrors the replay's fixes
  (`REPLAY_PROVIDER`), and `lastKnown()` answers with the pinned point. Every collector follows,
  the car screens included, so a head unit never shows where the phone really is.
- The GNSS status callback behind `GnssSignal` is registered and let go on one background thread,
  in order (`GnssWatch`, thread `VelaGnss`); the status still arrives on the main looper. Let go
  on the main thread, as Simulate my location turns on, it can hold that thread past the ANR limit
  while the system's location service is slow.

- During a recorded drive `MapPerf` is sampled once a second and writes a `K` note for a UI
  stall of `STALL_MS` (250) or more, under `LOW_FPS` (20) map frames during a gesture, or a
  main-thread pass of 100 ms or more, at most one per `MIN_GAP_MS` (2 s). A `camera:` note marks
  the camera leaving or rejoining the car. A summary is written every 10 s.
- An `S` line is a line the voice said. With the voice muted or on alerts only, the line it
  would have said is still written, as `S` with `(muted) ` in front (`VoiceGuide.onMuted`).
- Other `K` notes: build and settings, each spoken line's wait and render time, a change of the
  voice mode (`voice: on`, `voice: alerts only`, `voice: off`, from the speaker button, Settings
  or the car), and network, thermal, memory, screen and GPS changes. What the driver could see is
  noted at the start and at each change: `screen: on` and `screen: off` (the screen's own on and
  off), `app: on screen` and `app: off screen` (the app in front or not), `view: map`,
  `view: Settings over the map`, `view: turn glance` (the turn wake's glance screen) and
  `view: picture in picture`, and `car: screen up` and `car: screen gone`. A line said over adb
  is noted as `dev: a developer line, N letters` (14.2, Developer commands). A new Google session
  after HTTP 400 is `google: new session after HTTP 400 (<kind>)` (3.6, Sessions). No note holds
  a coordinate, a name or spoken text.
- A trip replay runs at 1x, 3x (default) or 10x, pauses, and seeks. A seek restarts it and runs
  silently to the chosen moment, then sets the voice from the mode the speaker button shows
  (`MapUiState.voiceMuted`), so a mode picked during the run-up holds. Only the newest replay
  gives the voice back (`NavController.runUpGen`).

### 4.11 Tap-to-stop during a drive

`MapPoiPrefs.navTapPlaces`, off by default. Its setter also turns places on and remembers
whether it had to, so turning it off restores what was there. While it is on, the drive-nav
places filter widens from fuel only to `NAV_DRIVE_GROUPS`, and a tap on a place does not select
it. The place becomes `navTapCandidate`, which MapScreen renders as `NavStopOffer` above the nav
bar.

- The first tap only offers. The card's button is the only thing that changes the drive, so one
  stray touch at speed re-routes nobody.
- The card prices the stop. One route through the candidate is fetched, bounded at
  `NAV_DETOUR_TIMEOUT_MS` (8 s), and `DetourEstimate.minutesAdded` compares it with the drive's
  live remaining time. The candidate goes last in the waypoint list, where `addStopDuringNav`
  puts it. A difference under `MIN_SHOW_S` (20 s) or over `MAX_PLAUSIBLE_S` (3 h) shows no
  figure. The fetch changes nothing in the session.
- The card dismisses itself after 10 s, or 25 s under `dpadMode`, shown on its X pill
  (`TimedCloseButton`, 10.2). The X, Remove stop (when the place is already a stop) and Add stop
  sit under the name, the two action pills sharing the rest of the row. Focus anywhere on the card freezes the countdown
  until focus leaves, as on the faster-route card. The countdown is keyed on `navTapOfferTick`, which every offer
  bumps, since a second tap on the same place leaves the state equal.
- The offer ends with the drive, however it ends (an arrival, End on the phone, the notification
  or the car), and a drive starts with none (`acrossDriveEdge`), so the next drive does not open
  on the old card and pin with the old drive's figure.
- Within `NAV_STOP_MATCH_M` (60 m) of a stop ahead the card adds "Remove stop" beside "Add
  stop", which drops the next occurrence through `applyStops`. Adding the place again stays
  possible.
- The offer is drawn on the map as a red "+" teardrop (`PoiIcons.CANDIDATE_PIN`), by the effect
  that draws numbered stops and the destination flag.
- The card keeps above the navigation bar's bottom inset (`WindowInsets.navigationBars`, bottom
  side only), so a 3-button navigation bar does not cover it. With the bar on the side the inset
  is 0 and the landscape column's own padding applies.

---

## 5. Places

### 5.1 Sources

Settings > Places > "Place icons on the map" (`MapPoiPrefs.placesSource`, pref
`map_places_source`), also a tile row in the map's layers panel (10.2, Browse map).

| Value | Label | Draws | Google while browsing |
| --- | --- | --- | --- |
| `open` | Vela data (default) | Vela's baked archive (5.2) | None |
| `both` | Both | The archive, plus what Google adds | One fan-out (5.4) once panning stops |
| `google` | Google | Google's ambient places | A fan-out per pan or zoom |

- The fleet default is `calibration.json` `defaultPlacesSource`, pushed into
  `MapPoiPrefs.setRemoteDefault` at init and after each refresh. An explicit pick always wins.
- The map reads `MapPoiPrefs.effectiveSource`: the pick, or `open` while "Use Vela without
  Google" is on. `placesSource` keeps the pick, so it applies again when Google is turned back
  on. In that mode the picker (here and in the layers panel) shows Vela data chosen, grays Google
  and Both so they take no tap and no focus, and says why under them. No Google dot draws, the
  ambient cache included. Flipping either setting reaches `onPoiPrefsChanged` at once.
- Where no archive covers the view, every value behaves as `google`. Without Google the
  basemap's POI tiers draw there.
- "Show places" is the master switch for the ambient layer, the open layer and the basemap POI
  tiers (`refreshPlacesOverlays`; `onPoiPrefsChanged` applies it at once).
- "Parks, schools and civic places" off drops the `park`, `edu` and `civic` groups from the
  ambient pool and the open layer.
- `MapPoiPrefs.lookupTappedPlaces` (default on): whether a tapped open place is looked up on
  Google.
- `GooglePinLookup.on` (default on, "Look up dropped pins on Google", also in Settings > Privacy's
  list of Google uses): whether a dropped pin's or a tapped house number's address can come from
  Google (3.1, Reverse geocoding) or only from the phone and Nominatim.

#### Icon groups

A Google place's icon group (`PoiIcons.groupFor`) comes from its type first: `Place.placeType`
(path `placeType` = `[1][88][1]`, such as `SearchResult.TYPE_PARKING`), which is the same in every
app language. Google answers a phone in a status language (`SearchParser.STATUS_LANGS`) in that
language, and the category words the groups match are English. On 1,068 places around Davis and
Sacramento under `hl=it`, 849 drew as `default` by category and 87 by type.

- A type in `TYPE_GROUPS`, or one ending in `_RESTAURANT`, decides the group.
- A broad type (`PERSONAL_CARE`, `SHOPPING`, `CONVENIENCE_STORE`) lets the category words decide
  and falls back to `shop`: a beauty salon and a medical clinic share `PERSONAL_CARE`, and a
  station's store can be `CONVENIENCE_STORE` with the category "Gas station".
- No type, or an unknown one: the category words, then the name (`groupForName`).
- The ambient icons, the result pins and their bubbles, the tap matching and the place sheet's
  food check all use it. Under `hl=en` the type changed 51 of 1,067 places, mostly English words
  inside other words: "Public library" had matched food, "Passport office" sport.

#### Both mode

The fan-out waits until the view has been still for `ambientBothSettleMs` (1.5 s, 5.4).
Google wins a twin: its point is the storefront and its rank comes from review counts.
`hideOpenTwins` is debounced (400 ms and 2 s after an upload, camera still for
`TWIN_PASS_STILL_MS`, 700); a pass costs 80 to 190 ms in Manhattan on a Pixel 4a.

- It queries rendered icons only. A twin has the same normalized name within
  `DEDUPE_SAME_NAME_M` (150 m), or passes `PlaceNames.sameBusiness` within `DEDUPE_NAME_M`
  (80 m) or `PlaceNames.sameFuelLot`.
- Twins leave the open icon and dot layers. A hidden id whose Google partner is gone is
  released.
- An open icon matching a permanently closed Google listing within 80 m, with no open listing
  of that name within 150 m, joins the persisted closed set (`CLOSED_OPEN_PLACES_CAP`, 2,000).
- Offline nothing is hidden.

#### Basemap POI tiers

`poi_r1`, `poi_r7` and `poi_r20` hide when "Show places" is off, in a route preview, over an
archive whose `rev` is at least `tuning.placesOneSetRev` (20260923; it carries OSM's landmarks
itself), and, outside navigation, when the ambient pool covers the view or several search
results are up. Over an older archive they stay, or its parks would vanish, and their
vegetation exclusion (wood, forest, tree, grass, wetland) must not cover park or garden. In
drive navigation they show fuel only. They draw named places only, on the phone and the car
alike, whenever their filters are set (`applyPoiTierFilters` with `namedOnly`), as the palette
leaves a freshly loaded style.

Where they hide for the one-set archive or the ambient pool (browsing, at most one marker),
`vela-osm-parking` shows the basemap's car parks with no name (class `parking`): the bake drops
places without a name and Google's dots have no parking lots, so those lots had no icon at all
(issue #935). A named lot is in those sources and would draw twice. It is one layer over the
`poi` source-layer below `poi_r20`, rank under 20 from z15 and every rank from z18, as the tiers.
Keeping the three tiers up with a parking filter instead cost frames over Shinjuku's dense tiles;
the one layer did not measure (Shinjuku, z17 pan on a 4a, three runs each: 38 fps median with
it, 41 hidden, 50 for a placebo layer hidden).

Over an older archive `osmFillIn` drops OSM points whose name matches a drawn open icon within
80 m (`OSM_AREA_TWIN_M`, 1,500 m, for area classes). It is viewport-only, rendered-only and
grow-only (`OSM_EXCLUDE_MAX` 1,500 names; each `setFilter` re-lays the source), and throttled to
once per 2.5 s after a fifth of a screen or 0.4 zoom of movement. A rendered query costs 37 to
55 ms in a dense view. Never build a `Regex` inside a per-feature loop.

### 5.2 The places bake

`tools/build-places-region.sh <id> S W N E out.pmtiles [release] [local.parquet]` runs DuckDB
over Overture Places (public S3 parquet or a local extract) and writes PMTiles (tippecanoe
`-Z11 -z17`).

#### Sources

- Overture: businesses only; its park, school, campus, housing and transit rows are dropped.
  Categories are the `categories.primary` set, and a release with `taxonomy` is mapped back
  through `tools/overture-taxonomy-map.csv`. A row's suppliers (side table `sups`) are the
  datasets in its `sources` other than `Overture` (the confidence) and `Overture-signals` (an
  operating-status signal). A record has one supplier; a second appears when another dataset
  confirms a property, such as BrightQuery's operating status on a Meta record.
- AllThePlaces: the newest weekly run (`data.alltheplaces.xyz/runs/latest.json` unless `ATP_RUN`
  pins one; the last pinned id is the fallback). Rows come from the world PMTiles
  (`pmtiles extract --bbox`, tippecanoe-decode, jq), filtered and mapped by `isbiz` and
  `osmcat`. Confidence 0.85. Chains carry OSM-syntax `hours`. Rows are kept once per id: a
  point on a tile edge decodes once per tile it touches.
- OSM business nodes: the Geofabrik extract through `osmium tags-filter` and geojsonseq (strip
  the 0x1e separator before jq), same macros. Confidence 0.8; the id is the node id. Ways and
  relations stay out: a building centroid is the same guess as a parcel point. An extract that
  will not download fails the region, which keeps its last archive and is retried by the
  conductor, rather than publishing it without the OSM businesses.
- A row is added only where no row of the same brand or the same two leading name words sits
  within about 150 m. A dropped duplicate still gives its hours, phone and website.

#### Name keys and folds

- `snapkey` mirrors `PlaceNames.normalized` and keeps letters of every script (`[^\p{L}\p{N}]`
  is the separator, like `PlaceNames.PUNCT`); a Latin-only key made every name rule a no-op in
  non-Latin regions.
- The core key is the snap key minus the words in `tools/place-generic-words.txt`
  (`PlaceNames.GENERIC`, pinned equal by `PlaceNamesTest`). A street number or one word under
  five letters is not a core.
- Rows with the same snap key within about 60 m collapse onto one leader. Fuel rows also key
  by house number (`fuel@<number>`).
- Rows with the same core key within 60 m fold too, when every word of one snap key is in the
  other. A shared core alone folded the Empire State Building into "Empire Beauty School".
- Leader: the row standing for a landmark, then not a kiosk, confidence, more fields. A
  dropped row's suppliers move to its leader.
- `tools/places-corrections.csv` (`id,reason`) lists rows Vela knows are wrong, by Overture
  GERS id or `atp:` / `osm:` id. They are deleted before the folds. The list is empty.
- The OVERLAP family (5.5) stays app-side: it needs the kinds and the pool's shared words.

#### Address twins and single-supplier rows

Both rules run after scoring and the OSM pairing, before the tenant rules. A row is backed when
a second source lists it: an OSM business node or a locator point with the same `nkey` or the
same brand within about 150 m, an OSM pair or locator snap (`srcbonus`), an OSM landmark of the
same name (`markdupes`), or the row is itself an OSM or locator row. `almanac_backed` is an
empty hook for register evidence (an inspection or a license that saw the place open).

- Address twins (#742): rows with the same snap key, the same `akey` (the street line from
  `anorm`, punctuation out, starting with a house number) and the same `pckey` (the postcode,
  ZIP+4 cut to the ZIP) are one business at any distance. A row with no postcode is left out.
  Kept: the landmark's row, then not a kiosk, then the row nearest the Overture address point
  with the same number, first non-direction street word (`stword`) and postcode, when one is
  within 250 m, then a backed row, then confidence, then more fields. The kept row takes the
  dropped rows' suppliers, backing, hours, phone and website. The address point read is the same
  one as the unit snap's (`addrsrc`).
- Single supplier (#914): an Overture row whose only supplier is BrightQuery, Microsoft or
  Foursquare and that is not backed is deleted, unless its category is one a missing place
  costs more than a phantom (`lonekeep`): fuel, charging and truck stops, hospitals, emergency
  rooms, urgent care, pharmacies, post offices, colleges, libraries, fire and police stations,
  courthouses, town halls and airports. `medical_center` stays under the rule: 19 of its 469
  such rows in the Delaware box read as a hospital, the rest as practices. The rule runs only
  when the bake has an OSM extract, without which nothing could back most rows. Confidence does not separate these: 99% of the
  Microsoft-only and Foursquare-only rows in the Delaware box score 0.75 or more. Against
  health inspections and license registers (Vela Almanac), a restaurant listed only by one of
  the three is found about a tenth as often as one a mapper confirmed.

| Box (Overture 2026-10-21.0) | Rows before | Address twins | Single supplier dropped | Kept by `lonekeep` | Rows after |
| --- | --- | --- | --- | --- | --- |
| Delaware, whole box | 171,408 | 2,022 | 71,020 | 1,109 | 98,349 |
| Delaware, inside the state | 48,694 | 522 | 19,191 | 270 | 28,975 |
| Davis and Sacramento | 86,238 | 818 | 39,094 | 395 | 46,321 |

In the Delaware box 949 of 1,994 twin groups were decided by the address point, 144 by
backing and 901 by confidence; in the Davis and Sacramento box 735, 7 and 71 of 813. None of
the single-supplier rows carry a brand. The rows kept by `lonekeep` in the Delaware box were
mostly pharmacies (247), post offices (149), gas stations (146) and hospitals (104).

#### Positions

Preference: OSM, the AllThePlaces locator, Overture's parcel point. Tenants never move.

- `osm_snap` moves a row onto an OSM node agreeing on the whole or the core name within about
  150 m (120 m for a chain). Mutual best match only.
- An Overture row moves onto a same-name locator point 30 to 120 m away. Under 30 m the two
  agree (median 7.4 m on Davis chains).
- Overture stacks a building's tenants on one parcel point (17% of Davis rows). A tenant whose
  address names a unit snaps to the Overture address point with that house number and unit
  within about 200 m.
- The rest of a stack spreads on a golden-angle ring of 10 to 20 m (8 m plus 2 m per row, capped
  at six), best row in place.

#### Landmarks

OSM landmarks, points and polygons, are baked in: tourism museum/attraction/gallery/zoo/theme
park/aquarium/viewpoint; amenity place_of_worship/school/college/university/library/hospital/
townhall/community_centre/theatre/arts_centre/courthouse/police/fire_station; leisure park/
stadium/sports_centre/water_park/garden/nature_reserve; historic monument/memorial/castle/
ruins/archaeological_site. A second osmium pass (`wr/wikidata`, then
`wr/building wr/man_made=tower`; osmium cannot AND two tags) adds named buildings with a
Wikidata link as `landmark_and_historical_building`.

- A landmark that matches existing rows by snap key is not added; one row stands for it
  (`markbest`: its own category, else a landmark category, confidence, distance).
- Notability orders `lrank` and `xrank`: outline size (log10 of the area in m² minus 2, 0 to
  3), Wikidata (1.5), fame (0.6 x log2(1 + name languages), capped at 3).
- Wikidata credit needs a name in three or more languages when the object is only a building
  (`markcat0` null).
- `landmark` is 1 for anchor categories (hospital, university, stadium, mall, zoo, museum,
  airport) and for a park, attraction, historic, civic or religious place with Wikidata credit,
  an outline of a hectare or more, or fame of 1.5. A landmark is never a tenant.

#### Tenants and kiosks

- Flagged `tenant`: a department of an anchor within about 200 m (address, brand or name-head
  match), a kiosk category or name, or an anchor brand's fuel station or convenience shop
  within about 275 m.
- A department or forecourt loses 2 prominence points. A tenant bakes at minzoom 17, except
  fuel, which stays visible for driving.
- The demotion is a semi-join (`EXISTS`), not a LEFT JOIN: a tenant matching two anchors is
  otherwise emitted twice.
- A forecourt row named exactly like its anchor gets " Fuel", " Charging" or " Market"
  appended, or store and pumps draw under one label. No other name is rewritten.

#### Closed places

Overture's confidence is not a sign of life, so three signals delete rows before scoring:

- Foursquare, by exact id (`FSQ_SQL`): for a row whose first Overture source is Foursquare,
  `sources[1].record_id` is Foursquare's id. Rows with a `date_closed` are dropped, unless a
  live second source lists them (an OSM business of the same name key within about 150 m, or
  a chain locator match). The newest `foursquare/fsq-os-places` release is read when
  `FSQ_HF_TOKEN` is set (a repository secret in `places-overlays.yml`), else a public mirror
  of the 2025-02-06 release (`FSQ_BASE`). `FSQ_CLOSED=off` skips it.
- OSM lifecycle tags (`GONE_SQL`): named nodes and ways tagged `disused:` or `was:` + `shop` /
  `amenity` / `tourism` / `leisure`, or `abandoned:` or `closed:` + the first three, with no
  live tag. A non-OSM row with the same name key within about 80 m is dropped, unless a live
  OSM business of that name is there.
- Wikidata: an OSM object whose item has a dissolved or demolished date (P576) in the past is
  removed and joins the closed list. P3999 is set on venues that reopened and is not used.
  `WD_CLOSED=off` skips it.

Overture's `update_time` (its import date) and a chain's own locator (incomplete per brand) are
not used. Foursquare OS Places is Apache 2.0, notice in
`tools/licenses/FSQ-OS-PLACES-NOTICE.txt`. No Foursquare record is published in an archive.

#### Prominence

A category prior, plus 1.6 for a brand, 0.5 for a website, 0.4 for a phone, 0.2 for an address,
plus `(confidence - 0.5) * 1.6`, plus `srcbonus`, plus the landmark's outline size.

| Prior | Categories |
| --- | --- |
| 4.5 | Anchors: hospitals, universities, supermarkets, museums, malls, airports |
| 3.2 | Hotels, pharmacies, banks, attraction-type landmarks |
| 2.6 | Food |
| 2.2 | Everyday services, parks, schools, places of worship |
| 1.6 | No category |
| 1.0 | Otherwise |
| 0.5 | Offices |

- `srcbonus`: 0.6 for an OSM pair, 0.6 for a chain-locator match, 0.8 for a Wikidata link on
  the paired OSM node, 2.0 for a landmark with Wikidata credit.
- An Overture row with confidence under 0.75 that no second source lists (no `srcbonus`, no
  outline) is capped at 3.0 and is never a landmark: closed and miscategorized places sit there.

#### Ranks and minzoom

Cell ranks: `frank` (about 100 m), `rank` (400 m), `crank` (1.6 km), `xrank` (6.5 km). `lrank`
is the landmarks' own budget per 1.6 km cell and is not written to tiles.

| First match | Minzoom |
| --- | --- |
| Tenant other than fuel | 17 |
| Landmark, `xrank` 1 | 11 |
| Landmark, `xrank` <= 3 | 12 |
| Landmark, `lrank` <= 4 | 14 |
| Landmark, `lrank` <= 10 | 15 |
| `crank` 1 and prominence >= 6 | 13 |
| `crank` <= 2, or prominence >= 5 and `crank` <= 6 | 14 |
| `rank` <= 3, or prominence >= 4.5 and `rank` <= 8 | 15 |
| `rank` <= 12, or prominence >= 3.5 and `rank` <= 24 | 16 |
| Else | 17 |

The cell budgets are caps. When prominence bypassed them, a z16 tile in central Tokyo carried
963 places (Davis: 86).

#### Tile properties

`id`, `name`, `name_en`, `class`, `group`, `icon`, `prominence`, `confidence`, `brand`, `addr`,
`loc`, `website`, `phone`, `hours`, `src`, `origin`, `landmark`, `tenant`, `mark`, and the
ranks `frank`, `rank`, `crank`, `xrank`.

- `src` stays `overture` for every row because the tap gate keys on it. `origin` (`overture`,
  `atp`, `osm`) tells the datasets apart.
- `mark` (0 or 1, always written): an OSM landmark or building, or the row standing for one.
- `name_en`: a non-Latin place's English name, from the OSM row's tags, its name pair, or the
  chain dictionary `endict` (side table `names_en`). Shown under a Latin-script UI and used by
  the twin test.

#### Script and workflow rules

- Every row-to-row rule is a hash join; a correlated subquery or an OR of tests goes quadratic
  over a state.
- Every S3 read prunes on `bbox`, never on the geometry: on Kentucky the geometry filter was
  504 s of a 570 s bake, `bbox` under 4 s.
- DuckDB runs with `-bail` and `.timer on`, and the bake step sets pipefail (its output goes
  through `tee`), so a crashed bake fails its job.
- The main heredoc is unquoted: a backtick in a SQL comment executes as a command.
- DuckDB is pinned (1.5.4), and the toolchain cache key names the pinned versions. DuckDB 1.5.6
  crashes (`INTERNAL Error: Failed to cast expression to type`) on `row_number() OVER (...)`
  filtered to the first row over a join with a distance filter; those statements use `arg_min`,
  `first(x ORDER BY ...)` or `DISTINCT ON`.
- A seventh of the catalog rebakes nightly, so an OSM edit reaches the map within a week;
  `only=<region>` ships one region. A full nightly rebake would offer every download a fresh
  copy daily.
- `scripts/archive-churn.py` hashes two archives' tiles and builds a `zstd --patch-from` delta;
  `places-churn.yml` bakes a region against OSM extracts N days apart. Kentucky over seven days:
  1.3% of tiles, 3.2% of bytes, a 4.4 MB delta against 183 MB.

### 5.3 What draws, by zoom

Density is decided by rank, not by collision. The named numbers are dials (11.5).

| From zoom | Icon and label when |
| --- | --- |
| 11 | In the tile |
| 13 | `crank` <= 2, or prominence >= 6.0 |
| 15 | `rank` <= 1, or prominence >= 5.0 |
| 16 | `rank` <= `openRankZ16` (3), or prominence >= `openPromZ16` (5.5) |
| 17 | `rank` <= `openRankZ17` (8), or prominence >= `openPromZ17` (5.0) |
| 17.5 | `frank` <= `openIconCapNear` (8), or prominence >= 6.0 |
| 18.5 | `frank` <= `openIconCapClose` (16), or prominence >= 5.0 |
| 19.5 | `frank` <= `openIconCapMax` (40), or prominence >= 4.5 |

- From z13 to z17.5 a landmark always passes.
- A tile with no `frank` falls back to `rank` <= 4 times the cap.
- A tenant other than fuel gets no icon from z17.5 to z18.5, so the store owns the block.
- Default-group and health-group places need the top `openGenericBlockTop` (3) of their block or
  `openGenericMinProminence` (4.0), else they stay dots until `GENERIC_ICON_ZOOM` (20.3).
- In a packed area such a place past `rank` `openGenericHideRank` (`GENERIC_HIDE_RANK`, 120)
  draws no dot either, from z17 to `GENERIC_REVEAL_ZOOM` (19.5). The rule applies only where
  `mark` exists and is 0 and `landmark` is 0, so it never hides a named building.
- Labels use the icon steps. From z17.5 only `rank` <= `openLabelCap` (20), prominence >= 3.0
  or a landmark gets a name: a label is glyph layout plus a collision pass over four anchors.
- Everything below the cut draws as a category-colored dot. Dots thin by opacity steps, because
  a filter cannot read zoom: none below z15, `rank` <= 6 at z15, <= 15 at z16, all from z17.
- Settings > Places > "Place names" (`MapPoiPrefs.namesSooner`, pref `map_poi_names_sooner`:
  Default 0, More 1, Most 2) moves every icon and label step in this table, and the ambient
  label steps (5.4), out by that many zooms. The dot steps and the overlap zooms stay. The tiles
  cap what can draw: a z15 tile holds only places baked for z15 (5.2, Ranks and minzoom).
- Icon overlap is allowed from z18 on the open layer and z17 on the ambient layer. Below those,
  Google's extras lose collision to the open icons.
- Route preview: the basemap tiers, the open layer, transit icons, stop badges and saved pins
  all hide. The destination draws as its own pin with its name; the flag pin marks only a trip
  ending at "your location".
- Drive navigation: the open layer is fuel only, with no dots, hidden for the first
  `NAV_PLACES_HOLD_MS` (7 s). With "Tap places while driving" on it shows `fuel` and `food` with
  `frank` <= `NAV_DRIVE_BLOCK_TOP` (2).
- The ambient GeoJSON source is maxzoom 18. Past a source's maxzoom every overscaled tile lays
  out all its parent's features: maxzoom 12 gave 22 fps where 18 gives 43 (Manhattan, Pixel 4a).

### 5.4 Google ambient ranking

`ambientProminence = ln(reviews + 1) * (0.6 + rating / 10) + (categoryPrior - NEUTRAL_PRIOR) *
PRIOR_WEIGHT`, with `NEUTRAL_PRIOR` 2.2 and `PRIOR_WEIGHT` 0.9. Review count dominates, the
prior makes a supermarket outrank the sushi counter inside it, and a place with no category
sinks.

- The on-screen set is capped by zoom, `ambientCapMin` (45) at z14 to `ambientCapMax` (140) at
  z17.5.
- Labels (`ambientLabelField`): prominence >= 6.0 below z15.5, >= 5.0 from z15.5, >= 3.0 from
  z16.5, every place from z17.5. "Place names" moves these steps out (5.3).
- The collision sort key is `(10 - prominence) * 1000 + i`, never the list index: the streamed
  pool re-ranks as terms land, and an index key reshuffles placement on every partial upload.
- Sticky ranking (`AmbientStability`): a settled view is painted several times with different
  review counts. `remember` freezes each place's prominence at its first rich paint; an all-zero
  pool is the slim flavor and is not remembered. `prominenceOf` feeds the view filter, the cap,
  the collision order and the icon sizes. `reset()` runs on the re-query gate.
- Slim flavor: a fresh session's first seconds return rating without review count.
  `nearbyPlaces` detects it (at least 3 rated, a majority without counts) and refetches once
  about 1.2 s later, healed places first so `distinctBy` keeps the rich copy. Before diagnosing
  a flat ambient layer, check whether the pool's counts are null. Dial `ambientSlimRefetch` 0
  turns the refetch off (`FanoutDials`).
- Fan-out: `nearbyPlaces` fires 15 category requests (8 on the lean path), each parsed whole
  into a JSON tree of roughly 30 MB in a dense area. A `Semaphore(4)` (`ambientFanoutPermits`,
  read at construction) bounds them; unbounded, a fresh launch held about 400 MB of parse trees
  (Pixel 9). Do not unbound it.
- Dial `ambientTerms` (15, 1 to 15) caps the terms of either set. The cap keeps terms in
  `FanoutDials.KEEP_ORDER`, with school and park right after "places" because nothing else draws
  them while the ambient layer hides the basemap's icons, so a cap of 3 or more keeps them and a
  cap of 8 is the lean set. The terms kept are asked in the set's own order.
- `maybeLoadAmbientPois` asks from `ambientMinZoom` (14, 13 to 17; below it the dots clear),
  after a pan of `ambientMoveM` (180 m, 50 to 2,000) or a zoom change of `ambientZoomDelta`
  (0.8, 0.3 to 3), `ambientSettleMs` (300 ms, 100 to 3,000) after the view settles, or
  `ambientBothSettleMs` (1,500 ms, 300 to 5,000) in Both mode. Each is a dial in `AmbientDials`,
  read through `AppTune`. Dial `ambientPrefetch` 0 turns off the neighbor prefetch (3.7).
- Partial paints escalate their batch (25 places, then 50 more, then 80 more once 100 are
  painted), because each re-runs whole-layer placement. A partial never shrinks the painted set.
- Offline or with Google off (`googleOff()`), `maybeLoadAmbientPois` returns after the cache
  repaint, so a visited area keeps its dots. On a flaky link each request would hang to the
  call timeout.
- An empty `nearbyPlaces` result is never cached: each term swallows its network error into an
  empty list. On null or empty the painted set stays, the freshest covering entry is served
  whatever its age, and `lastAmbientCenter` stays unset so the next settle retries.
- `ambient_cache.json` holds 32 areas of 200 slim places (14-day TTL, write-through from
  non-empty results, blank areas dropped at load). Entries carry their fetch span and a hit is
  within `span * 0.45`. The cache repaint is unconditional.
- A fetch under `ambientFreshSec` (180 s, 0 to 1,800) old that still covers the view is served
  as is: Google's ranking jitters between identical requests, and the tap-frame camera shift
  trips the moved gate. An area loaded from `ambient_cache.json` is never fresh.

### 5.5 Tap resolution

A tap queries a box 24 dp around the finger. Each class picks the feature nearest the tap in
screen pixels, never render-stack order. First match wins:

1. the parking pin;
2. a search-result pin;
3. a saved pin;
4. a grayed alternate route line;
5. a business or a canonical GTFS stop icon, competing by distance. A class priority let a
   few-pixel dot steal a tap on an icon;
6. a house-number label;
7. an unnamed POI icon, reverse-geocoded at the tap;
8. a custom map's or drawing's line or area (the line wins);
9. a building footprint, reverse-geocoded at the tap;
10. nothing. Only a long press drops a raw coordinate pin.

What is drawn under the finger wins: before step 5 the tap asks what is rendered at the
finger's own pixel on the business icon layers, and when something is, only those compete. A
pin is anchored at its tip, about 40 px below its blob, so distance to the point favors a
tenant's dot. With no icon under the finger the box rules run. During navigation a tap opens
nothing.

A house-number tap keeps the tapped number (`HouseNumberPin`). The reverse geocode (3.1) supplies street and city,
and a regex replaces its house number, which is often the neighbor's. The tile's road name
vetoes a mismatched geocode street unless the geocode's house number is exact. An answer whose
address does not start with its name has no street (a landmark Google names, with its town
only): the tile's road is the street, or the number stands alone.

#### Resolving a named place

`MapViewModel.onPoiTap` searches the tapped name at the tapped point. A non-transit tap never
adopts a listing whose category is transit or map furniture (`JUNCTION_CATEGORIES`). The pool
is the first non-empty of:

1. listings within the 1.5 km cap that are the same business (`PlaceNames.sameBusiness`, the
   listing's town and `localGeneric` as generic words);
2. the cross-script second search (below);
3. listings of the tapped kind within `NO_NAME_MATCH_M` (60 m);
4. `kindBesideAnchor`: one extra search for the tapped kind around the nearest name-agreeing
   listing on the lot, nearest same-kind hit within 60 m of that anchor;
5. anything within 60 m.

Then:

- The house number gates it. When the tapped row and a candidate both have one and they
  differ, the candidate is out of every fallback and out of name matches beyond `SAME_LOT_M`
  (120 m). On the lot an agreeing number wins. A missing number decides nothing.
- A live listing beats a permanently closed one.
- On the lot, listings whose name is the tapped name (`PlaceNames.same`) beat the loose pool,
  and among them those of the tapped kind: a brand's store, fuel station and pharmacy all agree
  loosely.
- The nearest wins, unless one within 35 m has `reviews >= 2 * nearest.reviews + 5`.
- The pick must be within 1.5 km of the tap, 30 km for a settlement label, unbounded for a
  transit stop. Otherwise the label keeps its own name and point.
- A permanently closed pick hides the open pin for good, unless a live listing of that name is
  within 150 m.
- `NameScript.prefer(uiLang, google, label)` keeps the map's label as the sheet title when
  Google's name is not in the app language's script and the label is.
- `openPlaceCache` remembers each open place's listing (an LRU of 500, persisted to
  `open_place_links.json`). It is dropped when the app updates or the region's archive changes:
  a link made by an older rule outlives the fix. The recorded closures are kept.
- Offline or with Google off (`googleOff()`), the tap runs no search, reviews or photos. An open
  place shows its tile data or the remembered listing.
- The `VelaTap` log line carries each gate's counts (`cross=N`) and no coordinates.
- A tap Google did not match keeps the open data's address, which is often a city alone. With
  no street line (no digit) it takes the address at its point (`fillUnlinkedAddress`): the
  on-device address index (`OfflineAddressStore.reverseGeocode`, `completeAddress`), else the
  reverse geocode a dropped pin gets, without the packs it just asked (`packs = false`). Google
  was just asked about this place by name and point, so the second request adds nothing it did
  not have.
- Any selected place with no street line that is not a Google listing (an open-data place, a
  saved place kept without an address) is filled from the on-device address index, online or
  offline (`backfillOfflineAddress`). That fill never asks Google.
- That fill can land before the place's Google details with the nearest street alone, and a
  numbered street has digits ("East 8th Street, Davis, CA"). A place picked from Google's
  suggestions starts with the suggestion's second line, which has no house number, and names a
  state route the long way ("California 113, Davis, CA"). When the details bring an address
  with a house number (`hasHouseNumber`: a plain number in the first part, not an ordinal; in a
  US or Canadian address, whose last part is a two-letter code with or without the ZIP, only a
  number that starts the street line, so "Highway 9" and "California 113" have none) and the one
  showing has none, the details' address replaces it (`mergeDetails`); otherwise the address
  showing stays.

#### The same-business rule

`core/util/PlaceNames` is one rule for the tap resolve, the Both-mode twin hiding and, mirrored
in SQL, the bake's dedupe. `PlaceNamesMatchTest` pins it.

- `normalized` folds accents (and ß, æ, ø, œ, ł, đ, ё), drops parentheticals, legal forms written
  as one word (LLC, Inc, GmbH, SARL, Srl, BV, ООО, Kft), chain tails ("by Wyndham"), a leading "The" and a
  trailing store number, reads "&" as "and", keeps a possessive on its word, expands
  abbreviations (St, Ave, NY, Dr, Str., ул.) and joins dotted initials ("U.S." is "us"). A legal
  form written with dots (S.r.l., B.V.) survives, because the legal-form test runs before the
  initials are joined.
- `match(a, b, extraGeneric)` answers EXACT (normalized equal), VARIANT (one name is the other
  plus only generic words: "CVS", "CVS Pharmacy"), OVERLAP or NONE.
- OVERLAP: nested with non-generic extra words ("SpeeDee-Midas" over "SpeeDee"); two
  identifying words in common; a brand prefix of two or more words; the shorter name as a
  phrase inside the longer; or the shorter's identifying words all inside the longer when the
  longer leads with them.
- A nested or subset match needs a strong core: two identifying words, or one of five letters
  that is not an ordinal. A four-letter brand (Lidl, Aldi, Rewe) carries it when it leads both
  names and the longer adds exactly one identifying word.
- A single shared identifying word is not a match ("Arroyo Park", "Arroyo Pool"), and a name
  of only generic words matches nothing by overlap.
- `GENERIC` is the union of one table per language (en fr de es it pt nl sv pl ru uk hu he,
  about 1,850 words): names on a map belong to the region, not the phone. A caller adds the
  town out of an address and `localGeneric(names)`, the words three or more names in the pool
  share.
- Plurals fold pairwise. A name glued into one word of eight letters or more is read as the
  words that spell it.
- Scripts written without spaces (Han, kana, Hangul, Thai) are compared as strings by
  `cjkMatch`: descriptor affixes (店, 支店, 薬局, 銀行, 有限公司, 지점, สาขา) are stripped, equal
  cores are a VARIANT, a core inside the other an OVERLAP, and a core under two characters
  matches nothing.
- `same` is EXACT only; `agree` is anything but NONE.
- `sameBusiness(a, kindA, b, kindB)` refuses an OVERLAP between two known, different icon
  groups (a fuel station and the pizza place on its lot). EXACT and VARIANT cross kinds
  ("Safeway Pharmacy", "Safeway"). Two names that reduce to one identifying word, the same word of four
  letters or more, match when their kinds agree.
- `sameFuelLot(kindA, kindB, distance, numberA, numberB)` calls two fuel stations within
  `FUEL_LOT_M` (30 m, short of a road plus two setbacks) one station whatever their names. Two
  known house numbers that differ refuse it. Ambient features carry `hn` for it.
- Not in the rule: a non-fuel department at the same point with a different name, and Google's
  two profiles for one business.

Cross-script: Google answers in the app's language where the archive has the local script, and
no name rule bridges that. When nothing agrees and the label's script
(`NameScript.scriptLanguage`: kana or Han inside Japan `ja`; Han elsewhere `zh-CN`, `zh-TW` over
Taiwan, Hong Kong and Macau; Hangul `ko`; Cyrillic `ru`; Hebrew `iw`; Thai `th`; Arabic `ar`;
Greek `el`) is not the app's language, `MapViewModel.crossScriptCandidates` runs the search
again with `hl=<that language>` (`MapDataSource.search(lang)`), keeps the listings that agree,
and fetches the nearest one's copy in the app's language by its own name. The copy replaces it
when the feature ids match. Two requests at most.

### 5.6 Search and results

- A query runs three pages of 20 over the viewport window. When the user is inside the window
  and it is over 1.5 times `NEARBY_SPAN_M` (2.5 km), or no window size is known, one extra page
  runs over a 2.5 km window around the user. It leads the list for a kind of place or a chain and
  follows Google's pages for a name (below). Not when Google answers with an area or an address
  (3.2, Other locations of a business), which is shown alone, nor for a search over a named town.
- `SearchPb.build` stretches the template's window to the viewport span, floored at `MIN_SPAN_M`
  (1 km) and capped at 500 km.
- Ranking uses `rankFrom`: the user's location within about 50 km of the viewport, else the
  viewport center. The request bias stays the viewport. `plausibleBias()` discards a point near
  `0,0`. Only a kind of place or a chain is ranked (`SearchKind.keepsGoogleOrder`): nearest first in
  120 m buckets, more reviews first within a bucket (`SearchParser.rankByDistance`). A kind of place
  is a category word (`OfflineRank.isCategoryQuery`) or a query that reads as one over page one
  (`QueryNameFilter.isKindOfPlace`); a chain is page one holding three or more results of one name.
  Any other query is a name and keeps Google's order, as Google's site does: "cafe de flore" from
  central Paris lists Café de Flore before the nearer Flor de cafe.
- A misspelled name can come back with no place and Google's spelling in `echo` ("nepture oyster"
  read as "neptune oyster"). The search is asked once more with that spelling, over the same window,
  as Google's site does. Most misspellings ("starbuks") already come back with places and are left
  alone.
- A query of the form "<what> near|in|around <place>" (`SearchKind.otherPlace`, English words)
  looks the place up first, one request. When Google answers it with a town, a postal code or an
  address (`Place.isAreaOrAddress`), the search runs over that point with a window of at least
  `OTHER_PLACE_SPAN_M` (20 km), ranks from it, and skips the nearby page: "pizza near sacramento"
  from a view over Davis lists Sacramento's, as Google's site does. Anything else ("jack in the
  box", where "the box" is a business) searches as typed.
- A name match "near you" that replaces a far view's results must not be permanently closed and
  must be within `HOME_NAME_MAX_M` (40 km) of the user.
- The "more results" row pulls the next three pages. It goes when a pull adds fewer than five or
  the query changes.
- "Search this area" keeps the results inside the view, padded by 10% per side
  (`AreaNarrow.PAD`), or the whole answer when none fall inside. A list the pan minimized stays
  minimized until the search answers (`runSearch(expand = false)`): opened at once, it still held
  the old results and the map framed them before the new ones. The camera's remembered center
  becomes its own target after the pan, at the view's zoom (`centerZoom`), so the map does not
  move: a center alone flies at the browse zoom (15.5).
- Filters are local to the fetched results and also drop the map pins; the pins and a pin tap
  read the same filtered list (`pinnedPlaces`), so a tapped pin opens its own place. "Open now" also asks
  again: the fetch is about 60 results, and late at night nearly all of them are closed, so
  the chip calls `MapViewModel.searchOpenNow` (through `SearchActions`), which searches the
  same words with `search_open_now_phrase` ("open now") added, and Google answers with open
  places. The search box keeps the user's words and the reworded search is not added to the
  recents. Off asks the plain search again. Both search around the point the search they reword
  was made around (`moreSearch`), not the map's center, which moved when the results were framed;
  a view moved by hand is searched with "Search this area" first. A saved or imported list, an offline search and
  Google off keep the local filter only. With "Include places opening soon" on, the chip works as
  the bullets below say.
- Settings > Search "Open now on by default" (`OpenNowDefault`, pref `open_now_default`, default
  off, #1027) starts a search for a kind of place with Open now on. The kind is read from the words
  alone, before any request (`SearchKind.isKindQuery`): a category word, or words that only describe
  a business (`QueryNameFilter.isKindOfPlace` with no results: "coffee", "thai food", "ice cream"),
  also before "near|in|around <place>". A query with a digit (an address, a store number, "Pho 99")
  or made only of words that also name areas and streets ("Union Square", "North Beach", "Parks") is
  not one, nor is a name or a town. Such a search is asked once, with the open now words after what
  is wanted (`SearchKind.withOpenNow`: "pizza open now near sacramento", so the town is still looked
  up alone), the box and the recents keep the user's words, and the list opens with the chip on
  (`MapUiState.openNowAuto`). It applies to `search()` (typed, spoken, a recent, a query row, a
  category chip), online with Google on, and not during a drive or for "Navigate to". Tapping the
  chip off asks the plain search and drops the mark, so the chip stays off for that search, also
  after a place is opened and closed. "Search this area" keeps Open now while the mark is on. When
  Google answers the open now search with nothing, the plain search runs with the chip off and a
  toast says nothing is open.
- Settings > Search "Include places opening soon" (`OpenNowDefault.soon`, pref `open_now_soon`,
  default off, #1027) makes the Open now filter also keep a closed place that opens within
  `openSoonMin` (30) minutes (`OpenSoon`). Open or closed is the status text (`parseOpenNow`), else
  the weekly hours. The opening comes from the weekly hours (`OpeningHours.minutesUntilOpen`), which
  parse English lines and the lines of Vela's own places. Google's lines in another language do not
  parse there, so for those the status text's opening time counts (`ClosingTime.openingMinuteOfDay`,
  the last time in it) when today's line holds the same time, or tomorrow's for an opening after
  midnight. Today's line is the first of the seven Google sends, and only a list of seven says so:
  a day with no hours is left out of it (`readHours`). A status with a word after its time names
  another day (`ClosingTime.namesAnotherDay`: "Closed ⋅ Opens 7 AM Tue", "Abre às 12:00 amanhã")
  and does not pass, whatever the hours say about today; in a language that writes a word after
  today's time too, nothing passes as opening soon. A status naming a later opening than the
  hours, a status reading closed while the hours read open, a temporary or permanent closure, and
  a place with neither a status nor hours do not pass either. A 12 hour time needs AM or PM with
  no letter after it, so "12:00 amanhã" is noon. The `openSoon` dial (on by default) set to 0
  hides the setting, leaves it out of the settings search, and turns all of this off.
- With it on, the Open now default asks Google's plain words and the list opens with the chip on
  over that answer, in the search's order. The chip stays on while the search is asked (as without
  the setting), so a second "Search this area" keeps it. Measured on "coffee" over an 8 km window at
  Davis (2026-12-10, three pages, 60 rows): 57 carried a status text and 57 weekly hours, all of
  which parsed, and 3 had neither. Of the 58 distinct places the hours had 28 open at 6:45 AM and
  38 passing with the window, 50 at 10 AM, 11 at 9 PM and 5 at 11:45 PM. The first page asked in
  French passed as many places at 5:45, 6:45 and 7:15 AM through the status text as the English
  one through the hours. When fewer than `openSoonFew` (10) pass, Google's open now answer is
  asked too, at 00:47 3 places where the plain pages held 5 open, and joins the list
  (`OpenSoon.join`): one entry per place (feature id), only its places inside the view when the
  search was narrowed to one ("Search this area"), and ordered nearest first by the distances both
  answers carry from the point they ranked from (`SearchParser.rankByDistance`), which for "pizza
  near sacramento" is the town. A name's list, which keeps Google's order (`SearchResult.nameOrder`),
  gets the new places after its own. The nearby places a search appends stay last. When nothing
  passes after that, the chip goes off and the toast says nothing is open; it goes off too when the
  search is refused, fails, finds nothing or runs offline.
- Tapping the chip off shows the whole list with no new request. On again, it filters, and asks
  Google's open now answer only when too few pass, online, once per search and point
  (`MapViewModel.soonAsked`); its places follow the list, in the narrowed view if there is one,
  since the list may be a name's. "More results" pulls the plain words' next pages, which the chip
  filters.
- Offline and with Google off the Open now default does not turn the chip on, with the setting or
  without. Vela's own places carry hours from AllThePlaces and OSM, and none from Overture, so the
  filter would hide every place known from Overture alone. The chip there filters by the weekly
  hours, and counts the window when the setting is on.
- Search along a route (`MapViewModel.searchAlongWindows`): a route up to
  `RouteCorridor.ONE_WINDOW_MAX_M` (25 km) is one `search` at its middle vertex. A longer route gets
  `searchCenters`: a window every `WINDOW_SPACING_M` (20 km) from the start, at most `MAX_WINDOWS`
  (10), the last never past the end: about 200 km ahead. The `alongWindows` dial (adb, then
  calibration, 1 to 10) lowers the count without a release. The windows go `WINDOWS_AT_ONCE` (3)
  at a time, since ten in one burst does not look like a browser. Google already has the route
  from the directions request, so the windows add no place it did not have. Each window is one `searchOnce`, run in parallel and merged by
  place id. One failing window thins the list. All failing is a failed search.
- A search along a route keeps a typed name to its own places (`QueryNameFilter`): the places whose
  name holds every naming word of the query, where a word may be the start of a name word. A
  naming word is one outside `PlaceNames.GENERIC`, in the singular or the plural; a describing word
  beside it ("shell gas station") may be in the name or in the category. A query that reads as a
  kind of place keeps every result: one with no naming word ("pizza", "burger"), one whose naming
  words are in the category of at least as many results as in the name, one no name matches, or
  one whose matches are not at least half named exactly the query, describing words and marked
  store numbers aside. A brand's places carry its name whole ("CVS Pharmacy", "Chevron #4521"); a
  word in many different names ("Pho Tasty", "Lenchitos Tacos", "Bob's Groceries") is a kind of
  place's. Describing words are `PlaceNames.GENERIC` and the dishes and drinks that name places
  but seldom are Google's category (boba, pho, ramen, taco, burrito and the like): `QueryNameFilter.FOOD`,
  replaced by the remote settings' `nameFilterFoodWords` when it is present (SPEC 11). Each counts
  in the singular or the plural ("groceries" is "grocery"). A name word matches whole
  when any result has it whole ("arco" keeps "ARCO", not "Arcos Tacos"), and by its start only
  when none does ("mcdo"). A number a name ends in is part of the name ("Pho 99" is not plain
  "pho"); one marked as a store number ("#4521", "Store 12") is not. Davis to Sacramento on I-80, places in the route corridor before and after: without
  that test "boba" kept 2 of 34, "tacos" 7 of 45, "ramen" 10 of 41, "pho" 4 of 15; with it, all of
  them. "Chevron" (13 of 18) and "CVS" (8 of 9) narrow either way. A quick-category chip's query
  or key skips the filter (`QuickCategories.isChipQuery`): it is a kind of place by construction.
- A search along a route prices its places (`AlongRouteDetour`, `MapDataSource.detourAlongRoute`):
  one OSRM `table` request on the FOSSGIS car backend for up to `MAX_PLACES` (30) of the places the
  corridor kept. Each place gets two anchors on the route, `ANCHOR_M` (3,000 m) before and after
  its nearest point, held to the ends of the line. The first point of the route is the car.
  `Place.detourSeconds` = first anchor to place + place to second anchor - first anchor to second
  anchor, floored at 0, all from the same router. The anchors compare a place with the stretch of
  the route it sits on. A detour measured to the destination would compare it with the router's own
  road for the whole trip, which is not always the road the route takes. `Place.distanceMeters`
  becomes the road distance from the car. Rank: detour in whole minutes, then rating (higher
  first), then distance. A place the router cannot reach, and any place past the first 30, follow
  the priced ones in their old order and keep their old distance. The search waits
  `DETOUR_WAIT_MS` (3 s) for an unstructured fetch, so the wait ends on time: the request is a
  blocking read that a timeout cannot interrupt, with one retry. No answer keeps the travel-order
  list. The row shows "On the way" under
  30 s and `+N min` above. Free-flow times, no traffic.
- One quick-category list (`ui/QuickCategories`) serves the map chips, search along route,
  in-nav search and the car's lists. Every query must be one the offline store expands.
  `catalog()` is every chip in the default order, `arranged()` the catalog in the user's order
  and `all()` what the rows show, the arranged list less the chips switched off
  (`QuickChipsPref`, keys `quick_chips_order` and `quick_chips_hidden` in `vela_settings`). A
  chip is keyed by its English query, never its position; the fuel chip's key is `Gas station`
  whatever region word its query uses, and the groceries chip's is `Groceries` while it asks
  "Grocery store", Google's category name. Google ranks "Groceries" across the town whatever the
  window, and a store beside the user can miss every page, the nearby one included; it ranks
  "Grocery store" around the window. The order rule is `QuickChipOrder.arrange`: the saved
  keys first, in their order, then every other chip in its default place; a saved key with no
  chip is skipped. With a saved order, a chip that returns (Bars after "Hide adult categories"
  goes off) or arrives with an update takes the end; with no saved order (only switches
  changed) it sits in its default place. `homeNameHits` tests a typed query against the catalog's
  queries and keys (`isChipQuery`), so a chip switched off is still a category when typed.
- The camera frames the first `SEARCH_FIT_LEAD` (12) results of a search around the area
  searched (`ResultsFit.search`, issue #1030). The anchor is the user's fix when it is inside the
  view, else the view's center. Every result within `NEAR_M` (40 km) or half the view's height of
  the anchor, whichever is more, is framed; with none there, the result nearest the anchor is.
  A result within `LINK_M` (25 km) of a framed one is framed too, repeated until none joins. A
  chain's branches in other cities stay in the list and off the frame, however many there are,
  while a city named in the query is framed whole, and a stray match far from it is not.
- An open list or custom map frames all its places by its own middle (`ResultsFit.list`): pins
  are median-centered, and outliers past 4 times the median spread (minimum 40 km) are dropped.
- The fit consumes `lastCameraTarget`, or the recenter branch re-fires on the stale center.
- A search from a close zoom holds its view: no fit under `HOLD_VIEW_SPAN_M` (2.5 km) with at
  least `HOLD_VIEW_HITS_NAME` (1, a name: `SearchKind.isName`) or `HOLD_VIEW_HITS_KIND` (3)
  results in the visible strip.
- Opening a place flies to it at `browseZoom` (15.5, a dial) or the current zoom, whichever is
  closer; it never zooms out. A link's own zoom (`geo:...?z=`, `/@...,15z`) wins. An area result
  frames by its kind, opened or leading a results list (`Place.areaZoom`, carried on
  `MapMarker.areaZoom` for the results fit; issue #752): the keyless search answers a country, a
  state, a county, a city or a postal code with no bounds, so an entry with no category and no
  rating and no address at all is a country or a state (6.5), one whose address is only its
  region is a city or a county (11.5), and "Postal code" is 13. Anything else is a place.
- A result pin tapped on the map keeps the zoom, as in Google Maps, unless Settings > Search >
  "Zoom in on a tapped result" is on (`ResultTapZoom`, pref `result_tap_zoom`, off). The map pans only until
  the pin's point is inside `ResultCamera.clearBox`: `SIDE_DP` (32 dp) in from the sides and the
  side panel, `BOTTOM_DP` (24 dp) above the sheet's inset, and `TOP_DP` (120 dp: the search bar
  and the pin's own height) under the status bar, `TOP_LAND_DP` (56 dp) in landscape, where the
  panel takes the bar's place. A pin already inside does not move. The sheet's camera padding
  keeps the camera's center and so moves the map by itself; `ResultCamera.Tap.reveal` takes that
  move back in the same pass, against the screen as the tap saw it. A row tapped in the list and
  an area result fly as above, since a row's place can be off screen.
- Closing a place opened from a results list (Back, the X or a swipe) returns the camera to the
  center, zoom, bearing and tilt the results had just before it opened (`ResultCamera.pass`).
  Places tapped through one after another return to the view from before the first. The camera
  stays where it is when the map was moved by hand while the place was open (a finger, a map key
  or the zoom buttons: `ResultCamera.movedByHand`), or when the results changed meanwhile (the
  same `markerFitKey` test the results fit uses). The results fit is held while a place is open
  (`holdMarkerFit`), so closing never frames the whole cluster again.
- Result markers are red circles; rated food results get a rating bubble. Pins collide by
  result order, and losers draw as small dots.
- Result cards show the name, a facts line, the open-or-closed line, amenity ticks, up to three
  photos from the search reply, and buttons that act without opening the place (Directions,
  Call, Website, Share, Menu). Share sends the name, the address and the link, one to a line
  (`sharePlaceText`). The name and address are the text the sheet's Share > Address sends
  (`shareAddressText`), and the link is the sheet's Copy link (`sharePlaceUrl`). The address shows
  only when the name repeats, the place is unrated, or there is no photo strip. No extra request
  is made per result. A closed place reads in plain red on dark surfaces (`themedStatusColor`).
- A result card and the place sheet show the distance from the user while the fix is live
  (`ShownDistance`, `!myLocationStale`), however far the view is from the user. Every result list
  a search publishes (online, offline, Google off, "More results", other branches, the "Open now"
  search) and every place `selectPlace` opens is measured again from the fix. A map dot carries
  its distance from the point the dots were fetched around, which `keepAmbientForView` needs, so
  it is measured only when it is opened. Without a live fix (none yet, location off, the dot gray)
  a place keeps the distance it came with: from `rankFrom` for Google's pages and Photon, from the
  window's center for offline rows and Vela's own places with Google off, and from the dots' fetch
  point for a dot or an ambient extra.
  A place with no distance (a list member, a planned route's row) gets none. The order the search
  ranked in is kept; the list's Distance sort orders by the distance shown. A search along a route
  keeps its distance along the route (`RouteCorridor`).
- A tapped map place and a saved or recent place are looked up around their own point, so
  `MapViewModel.fromHere` sets their distance from the user's position, or none without a fix. A
  place's offline copy (`PlaceCache`) takes the distance the sheet already had, not the one kept
  from its last visit.

#### Suggestions and addresses

- Network suggestions come from Google's search-as-you-type request (`MapDataSource.suggest`,
  the keyless `/s?tbm=map&suggest=p` call biased to the viewport). It goes out once typing has
  paused for `suggestDebounceMs` (320 ms, 150 to 1,500) and only from `suggestMinChars`
  characters (2, 2 to 5) (`SuggestDials`). A newer keystroke cancels a pending one, and so does
  a search of any kind (`runSearch`, a typed coordinate or a Google Maps address included), so a
  late reply cannot fill the rows of a query already answered. Local
  suggestions start at 2 characters whatever the dial says. A row without a location
  runs as a search, and so does a row of kind 2 (search) or 3 (chain) with no feature id
  (`SuggestParser`, `suggestPaths.kind`): its location is a town's center and its title is the
  whole query ("Olive Garden near Sacramento, CA"). Kind 0 rows are places and addresses, some
  without a feature id. When it fails or is empty, or Google is off, the search endpoint and
  OpenStreetMap race answers.
- A typed house address (`AddressQuery.parse`) that no autocomplete row, and no exact on-device
  hit, is within `SUGGEST_NEAR_M` (80 km) of the view asks the search endpoint once, over the
  address window, and its rows that are the address near the view lead the suggestions, by
  `AddressQuery.score` then nearest, three at most (`AddressSuggest`). The autocomplete ranks a
  street address by its words: a Davis house typed with its town listed houses in another
  state's town of a similar name, and with "CA" added one in Canada, while Enter found the house.
- A query that is only digits (a house number being typed) keeps Google's rows within
  `SUGGEST_NEAR_M` (80 km) of the view when there are any (issue #746): the keyless
  autocomplete mixes the same number on streets abroad into its rows (two of four from a view
  over Paris, 2026-10-10), and a `gl` country code makes no difference to that.
- Local suggestions (recent queries and places, saved and list places, opted-in contacts) are
  computed synchronously per keystroke and are all that shows offline. Contacts load into
  memory once. They dedupe against network rows by name plus coarse location, and by feature id.
- Every row except a contact has a fill-in arrow.
- The search page lists these rows only while the box holds text (`SearchGates.typedRows`).
  With the box empty it is the entry page: Home and Work, the pinned routes and places, then the
  recent searches and places, newest first. Picking a start, an end or a stop puts Choose on map
  above them, and a start also Your location. Starting a drive, picking a stop and opening the
  parked car empty the box without clearing the lists, and the gate keeps those rows off an
  empty box.
- `AddressQuery.parse` reads a house number and the street's first word that is not a
  direction or a street type, in either number-first ("912 Miller Dr") or street-first
  ("Hauptstraße 42", "W Covell Blvd 1451, Davis") form. Street-first needs a street word (a type
  such as Blvd, a suffix such as -straße, or a word such as Calle, Via, خیابان or רחוב) and takes
  a number of up to five digits before any comma; Persian and Arabic digits and the Arabic comma
  read as their ASCII forms (`AddressQuery.normalize`), so "Pier 39" and "Wien 1010, Austria" stay names and a ZIP
  after a street is not a house. `matches` needs both as whole words of a result. The offline
  place search looks for an address by its street's own name words only
  (`AddressQuery.streetNameWords` in `OfflineRank.queryWords`), not its type, direction, number
  or town: "Ave" matched every place with "ave" in its name.
- A typed address is searched over at least `ADDRESS_SEARCH_SPAN_M` (40 km). When no matching
  result lies that near the view, the suggest request geocodes it. Matching rows lead, by
  `AddressQuery.score` (a point per typed street word, minus one for a different direction or
  street type: "1451 W Covell Blvd" before "1451 East Covell Boulevard"), then nearest.
- The on-device geocoder's estimates (ids `addr~`, `OfflineAddressStore.isApproximate`, covering
  interpolated positions, neighbor-house fallbacks and street centerlines) are dropped when a
  Google autocomplete row or another search result has the address. Bracketing house
  numbers over `INTERP_MAX_GAP_M` (300 m) apart are not blended; the nearer one's point is used.
- A place named by a street line whose address holds only the town shows and copies the two
  joined (`Place.fullAddress`). A listing keeps its own address when the first part of that has
  a number (`hasStreetLine`); one without, an address Google files under a category, is joined
  too.
- Typed coordinates drop a pin: `MapLinkParser.parseBareCoordinate` drops a label after the
  pair (`(Name`, closed or not), then `MapLinkParser.pairOf` matches the whole string: two
  numbers, each with a decimal point, separated by a comma with any spaces around it or by
  spaces alone, and in range. Every space character counts as a space (a no-break space pasted
  from mail). "1451 W Covell Blvd 95616", "route 9 12" and three numbers stay searches.

#### Without Google, from a wide view

- "Near", for answering a name from Vela's own data alone, is capped at
  `GOOGLE_FREE_NEAR_CAP_M` (25 km): from a whole-world view every hit was inside the view and
  the open geocoder was never asked.
- Over a view wider than `GOOGLE_FREE_WIDE_M` (50 km) a name search leads with the geocoder's
  ranking and keeps at most five own hits, only those carrying every typed word. A top hit
  named exactly as typed opens on its own.
- Photon is asked in English when it does not speak the UI language. A Photon hit with a name
  and a kind (not a bare house or street) takes that name, its kind the category.

#### When Google refuses a search

- A search request (a results page through `searchPage`, the autocomplete through `suggest`)
  that Google refuses (`GoogleRefusal`, 4.1: HTTP 429, or a reply that landed on the sorry page or
  the consent wall) throws `GoogleRefusedException` and is not asked again: no retry, no later
  page, no "near <place>" search after its lookup. Switch `searchRefusals` (on); off, a refusal is
  a failed reply and HTTP 429 reads as drift.
- A refusal holds Google's search for `searchRefusalHoldS` (`SearchRefusal.HOLD_S`, 60 s, 0 to
  600): `search`, `searchOnce`, `searchMore`, `searchBranches` and `suggest` send nothing and throw
  the same exception at once. The nearby-places fan-out and place details are not held.
- `runSearch` answers a refused or held search from the open search, as with Google off
  (`openSearch`: Vela's own places data, and Photon through `MapDataSource.searchOpen`), then from
  the on-device index. A card says Google is not answering searches and that the results are from
  open map data (`mapvm_google_refused_open`), or that open map data has nothing
  (`mapvm_google_refused_none`). An empty answer from Google is no refusal and still reads "No
  results". The list gets no "More results" row, and there is no far-view name lookup and no
  address geocode through the autocomplete. An Open now wording is searched in its plain words
  with the chip off. While the hold lasts, neither the Open now default nor the chip asks Google.
- Suggestions: a refused autocomplete, or a refused search behind it, gives the open search's
  rows, with no card.
- A refused "More results" pull keeps the row, adds nothing and says Google is not answering
  (`mapvm_google_refused`).
- On the car (10.6) a nearby category, a typed search or a contact's address whose Google search
  is refused or fails, with no signal too, is answered the same way (`CarOpenSearch`): Vela's own
  places (the place packs with the places archive, streamed for a submitted search where none is
  downloaded and read from the files while typing, and the downloaded addresses for an address),
  alone for a kind of place or for a name within `NEAR_M` (3 km) of the car, else followed by
  the open search's rows that are not one of them (the same name within `SAME_PLACE_M`, 120 m).
- Vela's own places answer such a search only around the point searched (`OfflineRank.within`), a
  name as a kind of place: on the phone within `CATEGORY_MAX_M` (100 km) of the search point, or
  half the view when that is wider (`googleFreeLocal`, with Google off too), on the car within
  `CarOpenSearch.AREA_M` (the same 100 km) of the car, also when Google answers nothing and the
  packs are read. The open search's hits for a kind of place keep to the same area; a far name
  still comes from it. Without the area, a downloaded region on the far side of the country
  answered a name typed on the car, and the car's EV chip listed charging stations states away.
  The EV chip's query is a kind of place as a whole (`ev charging station`), as every chip's must
  be. The phone's offline search still cuts only a kind of place.
- The open search answers a refused search, and on the car a failed one, within `openSearchWaitMs`
  (`OpenSearchWait`, 6 s); after that the search answers without it. Through the shared client
  it waited out the client's 12 s call timeout before the list said nothing was found. The request
  runs on a scope of its own, so the deadline leaves its blocking reads behind. At the Davis
  fixture on 2026-12-09 its two requests answered in 2.5 to 5.0 s from a Pixel 4a (three car
  searches). A search with Google off is not bounded.
- `searchRefusalSim` (adb only) answers Google's search and autocomplete on the phone with a
  refusal and sends nothing: 1 HTTP 429, 2 the sorry page, 3 the consent wall
  (`app/net/SearchRefusalSim`, in front of the Google transport).

#### Saved rows and links

- A saved place opens the same way from the Saved list and from its pin on the map
  (`MapViewModel.selectSaved`): `selectPlace` hands a place with no feature id whose id and point
  are a saved place's to it, so the pin's bare name and point find their listing too (issue
  #1039; the pin opened with no rating, hours or photos).
- A saved pin or address is a point (`SavedPlace.isPoint`: `bare`, a `pin:` id, or a name that
  is the first line of its own address) and reopens as saved, with no search. Saving a place
  that is not a listing (`Place.isListing()` false) sets `bare`; so does a contact's address.
- A reopened point also asks what Google lists on it (`MapViewModel.listingsAtPoint`): its
  address, or its name when it has none, is searched once, and the listings within
  `SAVED_ENRICH_SAME_SPOT_M` (30 m) go under the sheet's "Also at this location", a tap from
  their pages. The point stays the place that is open. Online, with Google on, and not for a
  label that is still looking for its own listing (`awaitsListing`).
- A star or a list entry made from a map label before its listing was known (the tap still
  resolving, no connection, Google off) is kept under the label's id (`LabelPlace`: `poi:` plus
  the name's hash for a basemap label, `overture:` plus the feature's id for an open place).
  The star is `bare` with an id that still matches its name (`SavedPlace.awaitsListing`; a
  renamed one no longer matches and stays a point). The list entry has no feature id
  (`ListPlace.awaitsListing`).
- Such a place takes its listing when it is next opened online with Google on
  (`MapViewModel.relinkKept`, one `searchOnce` by its name), or when a tap on its label (the
  one it was made during, or a later one) resolves to a live listing that agrees by name. On
  open, `keptLabelListing` accepts a listing whose name agrees, within `KEPT_LABEL_MAX_M`
  (250 m), open, with a feature id and no other house number than the kept address; a transit
  stop or a junction is never taken; the same name leads, then the nearest. The listing is
  written back (`linkSaved`, `linkListing`): the star loses `bare` and takes the listing's
  point and address, and every list entry kept from that label takes the feature id and
  address. The kept name, note and icon are not changed, and a sheet opened from the kept
  place keeps its id and name, so the star and the list marks hold. A basemap label's id is
  shared by every place of that name, so only a copy within `LabelPlace.SAME_LABEL_M` (30 m)
  of the opened one is written.
- A star put on a sheet that has a feature id before its details loaded (a picked suggestion)
  loses `bare` when that sheet becomes a listing (`mergeDetails`: same id, same name).
- None of this asks anything at launch, offline or under "Use Vela without Google". With "Look
  up tapped places on Google" off, an `overture:` entry opened from a list is not looked up.
- Any other saved or recent place takes a listing's details only from one within 30 m, or
  within 250 m whose name agrees (`PlaceNames.agree`).
- Rename (`SavedActions.rename`, `MapViewModel.renamePlace`) is on the pinned rows, in the
  sheet's save menu, on a search-page row's own menu (`SuggestionOverflow`) and on an open
  list's selection bar for exactly one picked place (`BulkBar`, `renameListEntry`; issue #736,
  where the reporter looked for it), for a saved place and for a place in any list: it renames the saved record
  (marked bare only when the Place is no listing, carries no feature id and the record already
  reads as a point, so a starred listing renamed from a list row keeps its lookups)
  when there is one and the place's entry in every list (`PlaceListStore.rename`). An address
  saved from a search carries its street as the name and the locality as the address, so a
  rename, and setting Home or Work, moves the street into the address first
  (`SavedPlace.addressKeepingStreet`: a point whose address does not already start with its
  name, or a record named by a street line whose address has none, an address Google filed under
  a category and so saved as a listing), once: the record is then marked `streetKept`, so a second rename leaves the address
  alone. Whether the place is a point is read off the stored record, never off the Place a row
  hands in, which carries no listing fields. An address picked from a search as Home or Work is
  kept as a point (`MapViewModel.isAddressPick`: a result with no category, rating or reviews),
  so its street moves in too. A Home or Work kept before that, with a street line for a name
  (a house number first or last, `SavedPlace.isStreetLine`; "7-Eleven" is not one) that its
  address lacks, is mended once at start (`SavedPlace.labelMended`). The row, Copy and Share
  keep the street. The listing's
  name is taken only when it agrees with the saved one.
- Android offers Vela a Google Maps web link (`http` or `https`) through two `VIEW` and
  `BROWSABLE` filters on `MainActivity`: `www.google.com`, `google.com` and `goo.gl` under
  `/maps`, and `maps.google.com` and `maps.app.goo.gl` whole. Android matches every host in a filter
  against every path in it, so the two kinds stay in separate filters. Vela cannot verify
  Google's hosts (`autoVerify="false"`), so on Android 12 and up a link opens in Vela only once
  its host is added on Vela's Open by default page. Android gives a host to one app. Google's
  `assetlinks.json` lists Google Maps for all five hosts, and the Google app, Gmail and Maps Go
  for `www.google.com` and `google.com`. While such an app is verified for a host and its own
  "Open supported links" is on, Android refuses to select that host for Vela
  (`ERROR_UNABLE_TO_APPROVE`, for the whole set in the request), and stock Settings grays the
  host out with "Opens in" and the app's name. Settings > Privacy > Google Maps links reads
  `DomainVerificationUserState` (none, some or all of the hosts, `mapsLinkState`), opens the
  Open by default page, and while some host is not Vela's says that a held link needs that
  app's "Open supported links" off first.
- A location link's action is a setting (`LinkAction`, `link_action`): show the place
  (default), open the route chooser, or start navigation. Start also applies to directions
  links and passes the precise-location and notification gates.
- Directions links open the route chooser on the destination: `maps?saddr=&daddr=[&dirflg=]`
  (the last `to:` place is the destination), `maps/dir/?api=1&destination=&origin=&waypoints=&travelmode=`,
  `maps/dir/A/B/C/@...` (an empty A is "from here") and the `google.navigation:q=|ll=&mode=`
  intent. `MapLink.directions` routes `openDeepLink` to `openDirectionsLink`: a coordinate
  becomes a reverse-geocoded pin, a name runs the "navigate to" search
  (`openDirectionsOnResult`).
- A place-id link `maps?cid=<n>` (Vela's own place shares are this form) says nothing about
  where or what the place is: `MapLink.cid`. `openDeepLink` has `WebCidResolver` load it in a
  hidden page, where Google rewrites the address to the place's own URL
  (`/maps/place/<name>/@lat,lng,17z/data=...!1s<feature id>!8m2!3d<lat>!4d<lng>`), and opens that
  like any place link: its name searched at its point, the hit with its feature id picked. 7 s
  for a cold page on the emulator. Unresolved (Google's pages off, or no answer in 10 s), a link
  with a point opens the point, and one without says it could not open. `ll=<lat>,<lng>` and
  `z=<zoom>`, which embeds and other apps still send, are the point and zoom when nothing else
  in the link gives them.
- A link or share that lands the map in another app's task, as one started for a result does
  (Android sets `singleTask` aside then, and a second map ran inside the other app), is handed to
  Vela's own task with `FLAG_ACTIVITY_NEW_TASK` and that copy finishes
  (`MainActivity.handOffToOwnTask`). A file (a GPX track) is not handed off: its read grant
  belongs to the activity it was given to.
- Street View links (issue #847, `MapLinkParser.parseStreetView`, asked before directions):
  `maps/@<lat>,<lng>,3a,...,<n>h,...` with the panorama as `!1s<pano>!2e0` in its `data=`,
  `maps/@?api=1&map_action=pano&viewpoint=&heading=&pano=`, and the old
  `maps?layer=c&cbll=&cbp=<n>,<heading>&panoid=`. `MapLink.streetView` sends `openDeepLink` to
  `openStreetViewLink`: the camera moves to the point at z18 and the viewer opens on the named
  panorama, or the nearest one when there is none or it fails, facing the link's heading. With
  Google off (`GoogleFree`) the link opens as a plain point.
- The places between the start and the end are `MapLink.stops`, at most
  `SavedRoutes.MAX_STOPS`. A path-form link from a desktop browser carries each place's own
  coordinate in its `data=` blob (`MapLinkParser.dirPins`: a `1m<n>` field per place, with
  `1d<lng>` and `2d<lat>` among its `n` fields, and `3e<0-3>` for the mode). The pins are used
  only when the blob lists exactly the path's places; such a place is taken as named and
  pinned, with no lookup (`linkPin`).
- A link with stops, or with a start more than `LINK_ORIGIN_HERE_M` (150 m) from the fix, opens
  as a trip (`openTripLink`). The chooser opens at once, and the endpoints card lists the start,
  every stop and the destination by `MapLink.label` (the link's name or address, else its
  coordinate), each with its own spinner, check or warning (`LinkTrip`, a holder the card reads
  because MapScreen takes no new parameter). `linkPlace` looks the destination up near the user,
  then the start and every stop together near the destination: a name with its own coordinate as
  it is, a bare coordinate reverse-geocoded, a name or address by search, an address the search
  does not carry by the autocomplete geocoder, and with no connection the downloaded places and
  addresses. Each lookup has `LINK_PLACE_TIMEOUT_MS` (8 s) and then counts as not found
  (`linkPlaceWithin`, on an unstructured scope so a blocked request is abandoned): a name nothing
  answered for held the trip 20 s on a Pixel 4a. The trip is routed once, when every place has
  answered. A stop that found nothing is left out of the route, and a start that found nothing
  leaves the trip starting where you are. When the trip lands a dialog says so, one place at a
  time (`LinkTrip.asking`, `nextMissing`: the stops in order, then the start). For a stop it
  offers "Search for it", which opens the stop search on the link's words (`findLinkStop`) and
  puts the pick back where the link had the stop (`LinkTrip.insertAt` over `linkStopSlots`), or
  "Skip it". For the start it offers "Choose a start" or "Start where I am". The card keeps one
  line, "1 place not found" with "Fix" to open the dialog again, until every place is answered
  or the trip is edited (`linkTripFor`, checked in `route`). A destination that found nothing
  closes the chooser
  with "Could not find". Back cancels the lookups, and the mode tabs work during them. During a
  drive a trip link only says "End navigation to open this trip".
- A point dragged onto the route on a desktop sits in the blob inside the block of the place
  before it (`3m4`, `1m2`, `1d<lng>`, `2d<lat>`, `3s<id>`), and comes out as a stop marked
  `MapLink.via`, in travel order, at most `LINK_VIAS_MAX` (12). The view model keeps them as
  the trip's `LinkPlan`: `route` goes through the stops and the dragged points together and
  stamps the result's `detourPlan`, so a drive passes them as silent stops
  (`NavController.navStopsFor`). They hold while the trip is the link's (same end, same given
  start, same stops in order) and are dropped at the first edit.
- The link's mode applies to its trip only (the next `routeToSelected` for a single
  destination) and is not made sticky.
- A link that names something at a point (`geo:lat,lng?q=Name`) searches the name near the
  point. A result with exactly that name (`PlaceNames.same`) within `LINK_NAMED_HIT_M` (100 m) of
  the point opens, the nearest one, with the other results behind it: a shared place's point is
  the place's own, and a chain's other branches are not what was sent. When no result lies within
  `LINK_ANCHOR_MAX_M` (50 km) of it, the point itself opens
  under the link's name (`anchorLinkSearch`): the sender gave a position, and the one hit was a
  namesake on another continent. A category near a point finds places close by and is kept.
- A `geo:` link's `z=` sets the camera's zoom. It is applied after the pin is dropped, which
  clears it.
- The `geo:` link a shared trip carries is `MapLinkParser.geoShareLink`:
  `geo:<lat>,<lng>?q=<lat>,<lng>%28<name>%29`, the parentheses percent-encoded with the name, so
  a mail or chat app that makes the link tappable keeps the closing one. Read back, the label
  runs from the first "(" to the end of `q`, closed or not, so a link cut off before its ")"
  still names the place. A pair with a label pasted into the search box
  (`37.77,-122.42(Name`, with or without a space) drops the pin.
- Links read a pair with `pairOf` too: a `geo:` point after decoding (`geo:37.77,%20-122.42`)
  and before any `;u=`, the part of `q=` before its label, a web link's `q=`, `ll=` and
  `/search/`, and a directions link's ends. `37.77 -122.42` in any of them is a point, not a
  search. A `q=` whose pair is inside other text still takes the first pair written with a comma.
- A whole Google Maps address in the search box (`MapLinkParser.isMapsUrl`: one token on a
  Google host with a maps path) opens as that link, not as a text search.

#### Google My Maps

A link `google.com/maps/d/<viewer|edit|embed>?mid=<id>` (`MapLinkParser.myMapId`) opens like a
shared list. `MapDataSource.importMyMap` fetches the KML
(`myMapsKmlUrl`, `https://www.google.com/maps/d/kml?mid=<id>&forcekml=1`) and the public viewer page
(`myMapsViewerUrl`), with no
key and no session; it is refused under "Use Vela without Google". `core/data/MyMapKml` reads
it with regexes, each compiled once in the object and none per placemark. Both fetches use
`GoogleMapsDataSource.largeReplyHttp`, the shared client with a 90 s call timeout
(`LARGE_REPLY_TIMEOUT_S`) and a 60 s read timeout: a large map's KML runs to megabytes, and
the shared 12 s timeout cuts it off.

- `<Folder>` is a layer (`mapLayer`, `ListPlace.layer`). `<Point>` placemarks become places,
  the description as the note. `<LineString>` and `<Polygon>` (outer ring) become `MapShape`s
  in the map's `<LineStyle>` / `<PolyStyle>` colors (aabbggrr), through `<StyleMap>`.
- A marker keeps its color (`<IconStyle>`, `Place.pinColor`, `ListPlace.color`) and up to 12
  photos (`gx_media_links` and `<img>`, `ListPlace.photos`).
- Caps: 2,000 places, 500 shapes, 150,000 shape points.
- Saving an import (a custom map or a shared list) goes through `importTarget`. The same import
  saved again refreshes its list and keeps the name, icon, color and sound set on it: the list
  is found by the id its source gives (`ImportedList.sourceId`, the map's id or the list's
  link), or, for a list saved before imports carried a source, by the title's id while it
  still has that title. A list that only shares the name is never replaced, so two maps both
  called "Untitled map" are two lists.
- Icons: the KML names an icon only by number (`icon-1577-FFD600`). `MyMapKml.iconNames` reads
  the full names from the viewer page and `MyMapKml.iconUrl` builds the address on
  `mt.googleapis.com/vt/icon`, kept as `Place.pinIconUrl` / `ListPlace.iconUrl`. The plain pin
  (1899), an unnamed icon or a failed viewer fetch keeps Vela's pin. `MyMapIcons` loads the
  images (counted as Google requests), and the saved-pin layer draws them
  (`MapMarker.drawn = false` keeps them out of the red result pins).
- A layer with exactly one line and 2 to `MAX_ROUTE_STOPS` (12) points, the line's ends within
  `ROUTE_END_M` (250 m) of the first and last, is a directions layer. Its points become
  `MapShape.stops` and the list gets a row (id prefix `shape-route:`). `openShapeTrip` routes
  from the user through every stop when the first is within 50 km, skipping it within 150 m,
  and otherwise from the first stop.
- The result is an `ImportedList` with `shapes`; a map with no pins gets `ShapesOnlySaveBar`.
  Saving stores `PlaceList.shapes`, and `VelaMapView.ensureShapes` draws them (one GeoJSON
  source, a fill layer, a line layer, two label layers), except while navigating.
- Two or more layers get a Layers chip (`MapLayers`, `MapViewModel.toggleListLayer`,
  `PlaceList.hiddenLayers`; before saving, `pendingHiddenLayers`). A hidden layer is neither
  listed nor drawn.
- A tapped shape opens a sheet (`MapViewModel.openShape`) with its name, its measure on the
  address line (`core/util/ShapeMeasure`, `formatArea`) and its description. The measure is not
  the category, which would make the sheet a business listing.
- Not carried: the base map style and videos.

#### The lists sheet

- `ListsSheet` is a dialog on `surfaceContainerHigh`, so it stands off the dark background. Its
  title row holds Draw and New as icons; while lists are selected (a long press on a row, or OK
  held on it) it holds the count, a trash that asks `lists_delete_count` before deleting, and a
  close.
- Each list row is a `SwipeActionRow` (`ui/map/SwipeRow.kt`, material3 `SwipeToDismissBox`):
  end to start deletes (a list with places asks first, an empty one goes at once), start to end
  opens the editor. The row ticks (`tickHaptic`: `CONFIRM` on API 30 and up, `CLOCK_TICK` below)
  as the swipe crosses its threshold and when it acts, then settles back; the row leaves when the
  store drops it.
- A `ReorderHandle` at the end of the row replaces the up and down arrows and the pencil: a drag
  moves the list one place per row height, with a tick per move (`onMoveList`); on a keypad Up and
  Down on the focused handle move it and OK opens the editor. With one list the handle is a
  pencil.
- The handle is a focus sibling of the row's clickable part, not a child of it: focus search
  only looks among siblings, so Right from the row reaches the handle and Left returns. The two
  sit in a `focusGroup` whose `enter` lands every focus move from outside the row on the row
  (`FocusRequester`), never on the handle, where Down would move the list. A held OK on the row
  starts selecting through `dpadLongClick` (`ui/DpadFocus.kt`): `combinedClickable` only clicks on
  a key, so the modifier takes OK and Enter itself and runs the long click on the first key repeat
  the platform flags as the long press (`KeyEvent.isLongPress`), or the click on a release before
  it.
- On the search page a recent query or place row is a `SwipeActionRow` that removes it from
  history, painted in the theme's `background` like the page itself (the `surface` default is
  gray on the AMOLED theme and white on the light one, and the rows read as cards); Clear recents
  is a `FilledTonalButton` beside the Recent heading. A place row's
  start to end swipe opens its menu. A query row has no edit, cannot be dragged that way, and
  draws no edit background: the box reports the direction for a moment as it settles.

#### Drawing

- The lists dialog's Draw button sets `MapUiState.drawing` (`DrawState`). Every map tap and
  long press then adds a point (`drawDots`, `onDrawTap`), ahead of all tap resolution. Back
  and Undo remove the point added last, then Back leaves. With the D-pad map target engaged,
  Back first disengages it (`MapDpadTarget`'s own handler, registered after the map's), so the
  arrows reach the bar's Undo, Save or Done.
- A line adds each point at its end. An area of 3 or more points places it with
  `core/util/AreaInsert`, so the outline does not fold over itself: the point goes where its two
  new sides cross the fewest sides of the outline. The end (between the last point and the
  first) wins every tie, so an outline traced in order, concave or not, keeps its order. Among
  the other sides, the one whose split adds the least perimeter wins. A new side that touches a
  side or runs along it counts as crossing it, so a tap on a side goes into that side. The test
  is on Web Mercator meters, where the map draws the sides straight. `DrawState.added` keeps
  when each point came, so Undo takes off the newest wherever it went; a saved shape opened for
  changes starts in list order.
- `DrawBar` (reached through `ShapeBottomBar`, because MapScreen is at the method size limit)
  offers Line or Area, six colors (`DRAW_COLORS`), the live measure, a name, Undo and Save.
- The typed name is kept in `DrawState.name` (`MapViewModel.drawSetName`). The bar leaves
  composition whenever another sheet takes the bottom slot, such as a place opened from search
  while drawing, and starts from the kept name when it returns.
- A line needs 2 points and an area 3; at most 2,000 points. A finger within 26 dp of a point
  drags it, and a tap removes it.
- Save appends a `MapShape` (width 4, an area filled at 25% opacity) to the list
  `list:drawings` ("My drawings").
- The unfinished shape and a dot per point (`vela-shapes-dots`) draw from a source of their own
  (`ensureShapeDraft`, `vela-shapes-draft-src`, a fill and a line layer directly above the saved
  shapes' fill and line), so a dragged point uploads that one shape. On the saved shapes' source
  every move event would re-upload and re-tile all of them. `MapSurface` passes the unfinished
  shape as the last of `shapes`; `VelaMapView` takes it off the saved set. The fill and line
  layers sit under the place dots and the route, or above the satellite imagery when it is on (the
  raster buried them and a drawing showed as bare points, issue #816); the satellite toggle
  drops the four layers and `ensureShapeLayers` seats them again on the fresh raster. The names
  and the drawn shape's points sit with the pins, under the stations and the location dot.
- The shape sheet's menu has "Edit this drawing" (`DrawState.editOf`, saved back in place) and
  "Delete this drawing" (`ShapeActions.delete`, `MapViewModel.deleteOpenedShape`).
- The ruler (issue #910) is the same tool with `DrawState.measure` set, opened from the layers
  panel's "Measure distance" row (`MapViewModel.startMeasure`). An orange line; its bar
  (`MeasureBar`) shows the total and, from three points, the last leg, with Undo and Done. Done
  and Back clear it; nothing is saved. On a D-pad-first device it opens with the map target
  focused and engaged (`MapDpadTarget`), as Choose on map does: the arrows pan and OK adds a
  point.

### 5.7 Saved places, lists, parking and imports

- List membership matches on `ListPlace.matches` (id or stable feature id), never a bare id: a
  Google place's id derives from its name hash and a coarse coordinate.
- `SavedPlace.of(Place)` carries an optional address, defaulted null so older payloads decode.
  Every store's JSON sets `ignoreUnknownKeys`, so a downgrade survives.
- `SavedPlace.pinned` and `SavedRoute.pinned` (default false) decide what the search page
  shows; the bookmark button's sheet has the pin toggles. Before pins the page listed every
  saved place, so with saved places and none pinned its Saved section shows one line saying
  where they are (`SavedPinTip`), until "Got it" (`saved_pin_tip_done` in `vela_notices`).
- `SavedPlace.icon` and `ListPlace.icon` hold a glyph name or `emoji:X`. The pin draws
  `ListPlace.icon ?: PlaceList.icon` and `SavedPlace.icon ?: "bookmark"` in the list's color.
  "Choose icon" calls `MapViewModel.setPlaceIcon`, which writes every list copy and the
  quick-save.
- Saved pins draw at every zoom. From z8 (`SAVED_PIN_FULL_ZOOM`) every pin draws at
  `SAVED_PIN_SCALE` (1.35), over a neighbor if it must; below it the pin shrinks to 0.45 of that
  by z3 and a pile collapses to the pins that fit, so a far-out map still says where you have
  places. From z14 (`SAVED_LABEL_ZOOM`) the place's name draws under the pin (12 px, Noto Sans
  Regular, anchored at the top 1.6 em down, 8 em wide, `textOptional`, so a pin whose name finds
  no room keeps the pin); the dark palette recolors it with every symbol layer.
- `ListsOnMap.pins` (`core/model/ListsOnMap.kt`) picks the saved pins: each place of a list on
  the map once, for the first list in the lists' order that holds it, less a custom map's
  hidden layers, then each quick-save no list drew. A list's shapes draw on the same terms
  (`ListsOnMap.shown`).
- "Show on map" in a list's editor sets `PlaceList.onMap` (issue #988). It defaults to true, so
  older payloads decode, and the JSON carries it only when off, the list export included. A
  list that is off draws no pins and no shapes unless it is the open list (`openListId`). A
  place it shares with a list that is on draws for that list, and a quick-save is not a list
  and always draws. Search, the lists sheet, the place sheet's list picker and the list's sound
  do not read the switch. The lists sheet tags the list "Hidden on map".
- A list's editor has a share button in its title row: `PlaceListStore.exportJson(id)` writes that one list
  in the same JSON the export of every list writes, so it imports back as that list, and
  `MapViewModel.exportListIntent` shares it as `vela-list-<name>.json` (issue #822).
- The sheet's star and its Save pill are filled when the place is quick-saved or in any list
  (`ListPlace.matches`). On a place in a list the pill opens the list chooser, where the ticks
  are; otherwise it toggles the quick-save. The star opens its menu either way.
- Recents are timestamped under new preference keys. The legacy keys are read once and left in
  place for a downgraded build.
- Several places at once: a long press on a card of an open list, or on a Saved places row in
  "Your lists", starts a selection (the select button is the key path). The sheet's title
  becomes `BulkBar` (`ui/map/ListBulk.kt`): the count, All, Move to list (any other list, or a
  new one named on the spot) and Remove behind a confirm. The stores write once per action
  (`PlaceListStore.removePlaces`, `movePlaces`, `addPlaces`, `SavedPlaceStore.removeAll`); a
  move to a list that is gone moves nothing. Moving a saved place puts it in the list, with
  its own icon, and takes the star off. Only rows on show are counted and acted on, so a row
  picked and then hidden by a filter or a layer switch is left alone. A new search closes the
  open list (`openListId`).
- A list's sound: `PlaceList.alert` is a key of `PassAlerts.SOUNDS` (`ping`, `bell`, `double`,
  `low`, `name`) or null, set in the list editor, where picking one plays it. Each fix, live
  or simulated, goes to `PassAlerts.Tracker.onFix` (`core/nav/PassAlerts.kt`) with the places
  of every list that has a sound. A place sounds when the fix comes within `RADIUS_M` 150 of it
  at `MIN_SPEED_MPS` 2 or faster, once until the car is `EXIT_M` 250 away, and at most once in
  `AGAIN_MS` 15 minutes. Several at once sound the nearest only. The first fix of a session
  marks the places it is beside without sounding. During a drive, a place within 150 m of the
  destination or a remaining stop is skipped. The tone plays on the guidance stream through
  `VoiceGuide.placeTone` and `name` is spoken, so muting the voice mutes both. The status card
  shows the place and its list. Fixes only arrive while the map is open or a drive is
  running; the alerts ask for no background location. Log tag `VelaPassAlert` (sound and count,
  never the name).
- Parking is one tap on the P button, with a history. Settings > Map "Parking button"
  (`ParkingButton`, default on) hides the button while no spot is saved. With it on, the
  arrival card of a drive has "Save parking spot" (`ParkingActions.saveHere`), which saves the
  current position as the button does. A walk, a ride or a transit trip does not offer it.
  The car's arrival card has the same save, "Save parking", with the car's own fix (10.6).
  "Find my car" opens the spot as a sheet whose facts line gives the distance from you and how
  long ago it was saved (`ParkingActions.parkedAt`). On a key-first device the arrival card opens
  with focus on Done, and each of its buttons draws the focus ring.
- "Save where I park" (Settings > Map, `AutoParking`, pref `auto_parking`, off by default) saves
  the spot by itself, to the same store and history. `ParkWatch` keeps the place the car stood
  still (`STILL_MPS` 0.5 m/s or slower) after a GPS fix at `DRIVING_MPS` (4 m/s) or faster; a fix
  faster than `WALK_MAX_MPS` (2.5 m/s) starts it over, and until the first step a still fix
  within `SETTLE_M` (10 m) moves it (a slow reverse into the space). It is saved when:
  - the driver walks off: `STEPS` (16) steps within `WINDOW_S` (15 s), once the car has stood
    `PARKED_S` (10 s). Steps, not speed: a crawl in a queue moves at walking pace too. The map
    counts steps (`WalkSense`) while the car stands still after a drive with Vela on screen;
  - the car's screen disconnects (`VelaCarSession.onDestroy`);
  - a drive ends with the driver walking off (`NavSession.onWalkedOff`);
  - Vela leaves the screen while a drive is on or has arrived, within `PARK_NEAR_DEST_M` (400 m)
    of its destination. Leaving it anywhere else (at a light) saves nothing.
  A leave signal needs the car still for `LEAVE_STILL_S` (3 s), and a leave signal or a step
  the last fix under `LEAVE_MAX_AGE_S` (120 s) old and within `LEAVE_NEAR_M` (25 m) of the spot.
  One spot per drive; a drive `DROVE_FORGET_S` (30 min) old with no stop since is forgotten. A
  fix more than `LEAVE_MAX_AGE_S` after the one before (Vela was away) and over `LEAVE_NEAR_M`
  from the stop forgets the drive and the stop, and the step counter stops: what the car did in
  the gap is unknown, so neither a light it stood at before nor where Vela opens next becomes the
  spot. No fix with the simulated location on counts. Log tag `VelaParking` (the trigger, never
  the place).
- "Also when the car's Bluetooth disconnects" (`AutoParking.bluetooth`, pref `auto_parking_bt`,
  off, shown under "Save where I park") adds the car's Bluetooth dropping, as Google does.
  `CarBluetoothReceiver` takes `ACTION_ACL_DISCONNECTED` (a protected broadcast) for a device of
  class `AUDIO_VIDEO_CAR_AUDIO` or `AUDIO_VIDEO_HANDSFREE`; headphones are other classes. Turning
  it on asks for Nearby devices (`BLUETOOTH_CONNECT`, Android 12 and up, needed to read the class;
  refused leaves it off), then location all the time (`ACCESS_BACKGROUND_LOCATION`; refused
  leaves it on, saving only from what Vela saw). `carBluetoothGone`: the drive Vela saw decides
  first (a spot by the leave rule, nothing if its last fix, under `parkBtMovingSec`
  (`ParkWatch.MOVING_FRESH_S`, 5 s) old, was faster than a walk). An older moving fix is from
  before Vela stopped getting fixes, such as a drive ended while the car still moved, and is
  treated as no fix: the car may have parked since. With no fix of its own that decides, the
  system's last GPS fix if under `BT_FRESH_S` (30 s) old, else a new one within
  `BT_FIX_TIMEOUT_MS` (8 s), falling back to the last fix under `BT_LAST_FIX_MAX_S` (120 s), at
  `BT_MAX_ACC_M` (50 m) or better and slower than a walk. The first answer decides
  (`SaveOnce`): a new fix that comes in time is the only one saved, and one that is moving saves
  nothing, so the timeout never saves the older fix after it. Nothing with the simulated location
  on.
  Test hook: `setprop debug.vela.tune.parkBtTest 1`, then an explicit broadcast of
  `app.vela.test.CAR_BLUETOOTH_GONE` to the receiver (no device check).
- The picker both Import buttons open starts in the phone's own storage at Download
  (`DocumentsContract.EXTRA_INITIAL_URI` on the external storage provider's `primary:Download`),
  not in the picker's Downloads view: that view lists the media index, where a file an unzipper
  or a file manager has just written is pending or absent, and a Takeout folder read "No items".
  A picker that cannot start there opens where it last was.
- Imports accept GPX, KML and GeoJSON including Google Takeout (`core/data/PlaceImport`). GPX
  is latitude first; KML and GeoJSON are longitude first. A KML placemark with several
  coordinate tuples is skipped. Only name, coordinate and a given address are taken. Ids derive
  from the rounded coordinate, so a re-import adds nothing; `0,0` and out-of-range points are
  dropped. A Takeout feature at `0,0` takes its point from its `google_maps_url` first
  (`TakeoutCsv.readLink`, which reads `?q=<lat>,<lng>` as a point), and only a link without one
  drops it. The picker keeps `*/*` last, because Android reports `.gpx` as an octet stream.
  `ImportResult` distinguishes added, nothing-new, wrong-format and unreadable. A lists import
  handed a file the saved places import reads says so (`WrongFormat.placesFile`). Never wrap the
  launcher in a bare `runCatching`: with no documents provider the button then does nothing.
- Google Takeout's Saved folder holds one CSV per list (`Title,Note,URL,Comment`, older
  exports `Tags`, and the header in the account's language, `Titre,Note,URL,Tags,Commentaire`)
  with no coordinates (`core/data/TakeoutCsv`). Either Import button takes one (`isTakeoutCsv`:
  a header with a URL column, the one name every language keeps; `columns` finds the rest by
  name where it is English and by position otherwise: the title first, the note after it, the
  comment last) and `MapViewModel.importTakeoutCsv` makes a list
  named after the file, through `importTarget` with source `takeout:<name>`, so the same file
  again refreshes the list. A row's link is read on the phone: a `/maps/search/<lat>,<lng>` pin
  is kept as it is; a `/maps/place/<Name>/data=...!1s0x<cell>:0x<id>` listing carries only its
  feature id, so the title is searched and the hit whose feature id's second half
  (`TakeoutCsv.featureKey`, which an old `?cid=<decimal>` link carries too) matches is taken.
  The id's first half is an S2 cell (`Link.cellCenter`, `core/util/S2Cell`), roughly where the
  place is, within a hundred meters for a leaf cell, so a keyed row's search is biased there,
  which is what finds one branch of a chain in a list made on a trip; a keyed row missed there
  gets one unbiased search (`near = null`), matched on the key alone. A row with no feature id
  is searched where the user is and takes the one hit named like the title, none when several
  are (a chain's branches); with a feature id present the name is never trusted, a same-name
  hit with another id is another place. The choice is `TakeoutCsv.pick`. A row that finds
  nothing is counted and left out, never guessed at. Note and Comment become the
  place's note. With "Use Vela without Google" on, only pin rows import and the listing rows
  are counted as `needGoogle`, not as misses. The lookups run in `viewModelScope`
  (`importTakeoutCsv` starts them with `async` and awaits), one import at a time
  (`ImportResult.Busy` for a second), so leaving Settings neither loses nor cancels them; the
  outcome (`MapViewModel.takeoutOutcome`) goes to the status card as well as to the caller's
  toast. Listing rows are looked up `TAKEOUT_LOOKUP_GAP_MS` (400 ms, dial `takeoutGapMs`, 250
  to 5,000) apart; a pin row waits for nothing. The status card shows
  `settings_takeout_progress` every five rows.
  The list is saved every `TAKEOUT_SAVE_EVERY` (25) lookups as well as at the end, so an import
  Android stops part way keeps what it found; a running save is `TakeoutCsv.partial` (the places
  found so far, then the list's earlier places not found again yet), so it never shrinks the list
  of an earlier import. A listing row whose feature key is already in the list
  (`TakeoutCsv.keyed`) takes that place with no lookup, so the same file imported again goes
  straight through the rows it already matched (issue #761).
  `ImportResult.ListAdded` carries the name, the count, the misses and the `needGoogle` count.
  Rows are capped at `MAX_ROWS` (2,000). The Takeout zip itself is not read; pick the CSV inside it.
- Trip shortcuts: the route card's menu pins the trip as a launcher shortcut. Its intent
  (action `app.vela.action.OPEN_TRIP`) carries names, latitudes and longitudes as parallel
  arrays (NaN means "your location") and the mode. Nothing is stored in the app.

#### Saved routes

"Save this route" in the route chooser's menu stores a `SavedRoute` (encoded 1e-5 polyline,
ends, mode, name, and the start's name when the trip was planned from a place, `originLabel`;
`SavedRouteStore`, prefs `vela_saved_routes`). The default name is "Route to <end>", or
"<start> to <end>" from a named start (`defaultSavedRouteName`, issue #815), and the list under
Settings > Saved places shows "<start> to <end>" under the name when the start is known. They
are not in the saved-places export.

- A later trip with no stops, the same mode, a start within `SavedRoutes.ORIGIN_M` (1 km) and
  an end within `DEST_M` (250 m) gets it offered. A route already on offer that is the same way
  (every 25 m sample within `OFF_M`, 60 m, both directions) takes its name.
- Otherwise the router is asked for the trip through vias on the saved line, mid-stretch where
  it leaves the fastest route: stretches under `MIN_RUN_M` (150 m) are ignored, one more via
  per `VIA_EVERY_M` (2.5 km), at most `MAX_VIAS` (8). The result carries `savedName` and the
  vias as its `detourPlan`, which the drive keeps as silent stops through every reroute.
- A matching saved route leads the list, selected, with `SavedRouteChip`. The reorder
  recomputes the camera counts, and provisional naming replaces its route by identity, not
  index. Camera avoidance does not move it unless the chip asks (Cameras, above).
- A run: saving a trip with stops and "Stop at these places" on stores `SavedRoute.stops`, at
  most `SavedRoutes.MAX_STOPS` (10). A run is never offered as an alternate. `openSavedRoute`
  starts it in its own mode from "Your routes" or the Settings list.
- `openSavedRoute` sets the chooser's start from the saved route (`SavedRoutes.startOf`). A route
  with a start name is planned from a place named `originLabel` at the first point of its line,
  and its routes are asked at once, with or without a fix. A route with no start name (planned
  from your location, a saved drive, or saved before 2026-10-14) starts from your location. A
  run puts the same start before its stops.
- A trip takes at most 10 stops: `addStop` refuses the eleventh and `applyTrip` truncates.
- "Back to start" in the trip editor (issue #929) adds a copy of the first row as the
  destination. Like every edit there it applies on Done. It is hidden when the last row is
  already the first and when the old destination would be an eleventh stop, and with key input
  focus moves to Done, since the row is gone.
- A trip from "your location" back to it with a place between is a round trip. `applyTrip`
  ends it at the fix of that moment, a place with id `round-trip-end` named "Starting point",
  while the start follows the fix as any trip from your location does. `tripPointsForEditor`
  shows that end as "your location" again, so reopening the editor shows the trip as built and
  a pinned shortcut stores it as "your location"; `openTripShortcut` opens such a shortcut on
  its first stop. With no fix, or nothing between the two ends, `applyTrip` does nothing.
  Arrival waits for the end: 4.6, Progress and off route.
- "Add stop" in the trip editor (`beginPickStopFromEditor`) comes back to the editor when the
  place is picked or the pick is cancelled, with the new stop as the last row before the
  destination. "Add stop" on the route card still lands on the route.
- Opening a saved route sets `openSavedRouteId`, and the card's menu offers "Save changes to
  <name>" (`updateOpenSavedRoute`). It stores the chooser's start name with the new line, blank
  when the trip now starts from your location.
- During a drive `NavController` keeps one fix per `DRIVE_TRACE_STEP_M` (15 m). On arrival
  `SavedRoutes.droveOwnWay(trace, planned)` (at least `MIN_DRIVE_M`, 500 m, and a real stretch
  off the planned route) fills `drivenRouteOffer`, and the arrival card offers to save the
  trace. `debug.vela.tune.drivenOfferAlways` forces the offer.

### 5.8 UK fuel prices

Google's keyless search carries a price for US gas stations (`fuelPrice`, 3.2) and none for UK
ones. For those Vela reads the UK government's Fuel Finder, which publishes every forecourt's
prices under the Open Government Licence v3.0.

#### The feed

`.github/workflows/fuel-gb.yml` runs hourly at :23 on its own cron, outside the bake conductor
(7.3).

- It asks the gov.uk CSV first
  (`https://www.fuel-finder.service.gov.uk/internal/v1.0.2/csv/get-latest-fuel-prices-csv`)
  with the bakes' user agent and logs the answer. The service returns CloudFront 403 to
  connections from outside the UK, GitHub's runners included. The fallback is `data.csv` on
  `main` of `matthewgall/fuelfinder-archive`, from raw.githubusercontent.com, which republishes
  the same file about twice a day (09:05 and 15:05 UTC). Its own runner is self-hosted.
- The alert: when the newest price in the published file is over `STALE_ALERT_H` (36) hours old,
  the run opens one issue titled "UK fuel prices: the source has stopped updating", and the run
  that next publishes fresh prices closes it. 36 hours is two missed archive updates, and the app
  stops showing prices at 48. The run stays green, because a red hourly run would mail every
  hour. A healthy hour with nothing new makes no API request for this.
- The app reads Vela's trimmed file and not the archive's own: that one is 7.8 MB (1.3 MB
  gzipped) against 147 KB, and a change to its columns would break every installed app, where
  the bake script absorbs it. Both sit on GitHub, so reading it directly would be no more
  reliable.
- Nothing is uploaded when the source's sha256 equals the published manifest's `sourceSha256`.
  That check reads the manifest as a release download, not through the API, so an unchanged hour
  costs no API request. A publish is about seven.
- `tools/build-fuel-gb.py` drops permanently closed forecourts, coordinates outside 49 to 61.5 N
  and 9.5 W to 2.5 E, prices outside 100 to 250 p (the source has placeholders such as 299.9),
  and forecourts left with no price or no report time. It writes `fuel-gb.csv.gz` (gzip with no
  timestamp, so one source gives one file) and `fuel-gb-manifest.json`.
- The file is CSV with the header `brand,lat,lng,e10,e5,b7s,b7p,updated`: coordinates to 5
  decimals, prices in pence (blank when absent), and `updated` the newest price report among the
  kept fuels in unix seconds. On the 2026-10-08 source it held 8,124 of 8,133 forecourts, 473 KB,
  148 KB gzipped. E10 is on 97% of forecourts and standard diesel (B7S) on 99%.
- The manifest holds `version`, `generated`, `source` (`gov.uk` or `archive`), `sourceUrl`,
  `sourceSha256`, `stations`, `newestPrice`, `newestPriceEpoch`, `file`, `fileSha256` and
  `fileBytes`.
- A source that cannot be fetched or read, or whose newest price is more than 3 days old (exit
  3), ends the run green with a `::warning::`, and the published file stays. A publish that fails
  ends in a warning while the published manifest is under a day old and fails the run after that.
- The `fuel-gb` release is created on the root commit when missing, like the `cells-<region>`
  set (`CELLS_RELEASE_TARGET` in `scripts/bake-lib.sh`). The data file is replaced before the
  manifest, through `scripts/gh-retry.sh`.

#### On the phone

`core/data/FuelGbStore` keeps the file in `fuelgb/` under `StorageLocation.root`.

- Nothing is fetched until a gas station in the Fuel Finder area has no price (the rules are
  under Matching).
- At most every `CHECK_EVERY_MS` (3 h, the stamp file `checked`) it reads the manifest and
  downloads the data file only when `fileSha256` differs from the stored manifest's. GitHub's
  release downloads give no conditional request to lean on, so the manifest is the change test.
  The download is checked for the gzip magic and the sha256, parsed, staged beside the target,
  and swapped in with the old copy moved aside first. A failure is retried after
  `RETRY_AFTER_MS` (15 min) and never replaces a good file.
- The client is the shared one with no call timeout, a 60 s read timeout and `VelaConfig.VELA_UA`.
- The forecourts are held in flat arrays with a 0.01 degree grid. A severe trim
  (`MemoryPressure.isSevere`) drops them, and the next use reads the file again.
- `ui/map/UkFuelPrices` watches `MapUiState.results` and `selected` by identity. Google results,
  place-pack results, places-archive results and a tapped open-data place all pass through that
  state, so the prices work with Google off. Results show at once and the prices land when the
  file is ready.
- The car's search and nearby rows add the price as a second text line, US
  and UK alike (rows allow two). Their results are no shared state, so each screen calls
  `UkFuelPrices.fill` (`FuelGb.fill`) after drawing them: it loads the store, and downloads the
  file, only when a row is a UK gas station without a price, and the screen redraws only if its
  results are still the ones it filled. The store is one per process, shared by the phone and the
  car; `CarDeps.http` carries the shared client for a car-only session.

#### Matching

- A place is a gas station when Google's reply types it `SearchResult.TYPE_GAS_STATION`
  (`Place.placeType`, path `placeType` = `[1][88][1]`), which is the same in every app language.
  A place with no type (open data, the place packs, whose categories come out of the bakes in
  English) falls back to the `fuel` group of `PoiIcons.groupFor`, less categories that say
  "charg" (`UkFuelPrices.isFuelByCategory`).
- A place is in the Fuel Finder area when Google's country for it is `GB` (`Place.countryCode`,
  path `countryCode` = `[1][88][2][1]`). A place with no country is tested by `FuelGb.inUk`: the
  box 49.8 to 60.9 N, 8.7 W to 1.8 E, less a coarse polygon of the island of Ireland, except a
  coarse polygon of Northern Ireland (35 points, kept a little inside the border where the two
  sides are close). Fuel Finder covers Northern Ireland (592 forecourts in the 2026-10-08 file,
  every one inside the area) and not the Republic, whose border towns (Lifford, Muff, Omeath,
  Pettigo, Clones, Dundalk) are outside it, so a Republic user never triggers the download. The
  polygons only gate the download; a match still needs a forecourt within `MATCH_M`.
- `FuelGb.pick` takes the forecourts within `MATCH_M` (75 m), nearest first. One whose brand
  agrees with the place's name wins when it is at most `BRAND_SLACK_M` (25 m) farther than the
  nearest. A brand agrees when one of its words, filler words dropped ("ltd", "petrol", "fuels",
  "the"), is a word of the name, apostrophes removed ("Sainsbury's" against "SAINSBURYS").
- Google's 20 results for a London petrol-station search all had a forecourt within 63 m, 18 of
  the same brand. The other two were a supermarket shop on another brand's forecourt, where the
  nearest forecourt is the right one.
- `FuelGb.label` shows nothing for a forecourt whose newest report is older than `MAX_AGE_S`
  (21 days). Stations report only when a price changes, so an old report is often still the
  price: in the 2026-10-08 file a forecourt's newest report was within 1 day of the file's newest
  for 15% of forecourts, 3 days for 31%, 7 days for 57%, 14 days for 87%, 21 days for 96% and 30
  days for 99%. Otherwise the
  text is "172.9p/E10 · 199.9p/B7": petrol first (E10, else E5), then standard diesel as B7.
  These are the labels on UK pumps, so the text is not translated.
- A file whose newest report is more than `FEED_MAX_AGE_S` (2 days) old fills nothing at all
  (`FuelGb.fresh`): the archive has stopped, and every price in it is aging. Prices come back
  with the next fresh file.
- The report time goes in `Place.fuelPriceAt` (unix seconds). The place sheet's pump line adds
  "Updated today", "Updated yesterday" or "Updated N days ago" after the prices, in local
  calendar days (`FuelGb.daysAgo`). Google's US prices carry no time and show none.
- The text goes in `Place.fuelPrice`, so it shows where Google's price shows: the result bubble
  (`PoiIcons.fuelShort`, the text before the first '/', is the petrol price), the results row's
  pump line, and the place sheet's pump line, first in the Overview body. That line sits below the
  action pills, so a price that lands after the sheet opened moves nothing above them.
- A result with a fuel price draws as a gas station's price bubble whatever its category or
  type says (`PoiIcons.resultGroup`).
- The results camera fit keys on the markers without their prices (`markerFitKey`), so a late
  price does not frame the results again.
- A place is filled once. A newer file reaches the next search or tap.

---

## 6. Map rendering

The engine is MapLibre Native Android 13.6.1, artifact `android-sdk-opengl`. The plain
`android-sdk` artifact is Vulkan since 13.0.0.

### 6.1 Basemap and fonts

The basemap is an OpenFreeMap style loaded from its live URL so tile paths follow OpenFreeMap's
current snapshot. Vela's zoom reads about one level lower than Google's for the same visible area
(512-pixel tiles). Compare against Google by visible area, never by zoom number.

Settings > Appearance > Map look (`MapLook.style`, pref `map_look`, default `liberty`) picks the
style (`MapStyle`): Liberty is the Vela look, and Bright, Positron, Fiord and Black load as
OpenFreeMap serves them (Black is OpenFreeMap's Dark style, named so in the app so it is not
taken for the dark theme). All five share the `openmaptiles` source, the glyph server and the
sprite, so the offline basemap, the font patch and `basemapSrc` work on each. `MapStyle.painted`
is true for Liberty only: the palettes, `widenStreets`, the road edges, `PoiIcons.applyToLiberty`,
the twin fills of `ensureLayers` and the Map colors setting belong to it. Another look gets
`applyLookTheme`: the label language on `PLACE_LABEL_LAYERS` and `ROAD_LABEL_LAYERS` (Liberty's
ids, which Bright and Positron share, plus Fiord's and Black's `place_*`, `water_name` and
`highway_name_other`), and the per-theme colors of Vela's own layers (`applyVelaLayerColors`).
Vela's own layers (places, route, markers, house numbers, shields, transit, traffic, satellite)
are added on every look; a twin's missing anchor leaves that twin out. `isMapDark()` is
`MapStyle.darkLook` on an unpainted look (Fiord and Black are dark whatever the theme, Bright and
Positron light) and `isMapAmoled()` is false. The car map follows the look. The place icon tiers
(`poi_r1`, `poi_r7`, `poi_r20`) exist on Bright, so its vegetation and fuel-only filters apply;
Positron, Fiord and Black draw no basemap places.

Map labels draw in Google Sans Flex layered over Roboto and Noto, composited per glyph by
`scripts/build-map-fonts.sh`: Flex where it has the glyph (Latin, extended Latin, Vietnamese),
Roboto for Cyrillic and Greek, Noto for every other script. The folders keep the Noto stack names
(`Noto Sans Regular`, `Noto Sans Bold`, `Noto Sans Italic`), so the only style change is the
`glyphs` URL. The set is the `map-fonts` release, served from Pages at `BuildConfig.MAP_FONTS_URL`.

`ui/map/MapFonts` builds the style the map loads:

- At launch it uses the cached patched style of each look that has one (`files/style/liberty-roboto.json`,
  `<key>-roboto.json` for the others), then refreshes the chosen look's: probe the font host,
  fetch the live style JSON, point `glyphs` at the font host, write the cache. Picking a look
  refreshes that look's (`MapFonts.ensure`).
- With no validated network (`ConnectivityManager`, INTERNET and VALIDATED) the refresh does
  nothing and the cache stays: it is what an installed offline basemap loads.
- A font host that fails the probe evicts the cache, and the map loads the plain style in Noto. A
  style whose glyph URLs fail draws no labels at all.
- A failed style fetch keeps the last cache for at most 7 days (`STALE_EVICT_MS`). A cached style
  pins a tile snapshot, and OpenFreeMap retires old snapshots.
- Only OpenFreeMap looks are patched.

Under an installed offline basemap the style is built from JSON (`MapFonts.offlineStyle`): the
chosen look's patched cache, else the bundled `assets/styles/liberty-roboto.json`. The asset is
painted as the Vela look whatever the look, in the look's light or dark (`isMapDark()`), so a look
with no cached style is the Vela look offline and never stock Liberty under another look's colors.
The Liberty-only passes (`applyMapTheme`, the twins of `ensureLayers`) follow the style that
loaded, not `MapLook.style` alone. `withLocalBasemap` points its layers at the local
archive, maps the asset's Roboto stacks to the Noto names (`GlyphPackStore.stackName`), and serves
glyphs and the sprite from `file://`. `GlyphPackStore` unzips the `map-fonts` release into
`glyphs/` under `StorageLocation.root` (about 200 MB) and copies the bundled sprite to
`files/sprites/`. `asset://` hangs the same way an unreachable host does.

The bundled asset pins a dated tile snapshot, so it is used only where the tile source is
replaced. It is one minified line: edit it with a script that re-dumps with
`separators=(',',':')`.

### 6.2 Palettes

`applyMapTheme(style, dark, amoled)` runs one palette function, then the passes every palette
shares (`widenStreets`, the road edges, label colors, the hide list, borders).

| Map state | Function |
| --- | --- |
| AMOLED | `applyAmoled`, which runs `applyDark` and then overrides colors |
| Dark, Classic | `applyClassicDark` |
| Dark, Modern | `applyDark` with `MODERN_DARK` |
| Dark, Contrast | `applyDark` with `CONTRAST_DARK` |
| Light, Classic | `applyClassicLight` |
| Light, Modern or Contrast | `applyLight` |

- `MapColors` picks Modern, Classic or Contrast: pref `map_palette`, and with no pick
  calibration's `defaultMapPalette` (`modern`). AMOLED ignores the pick. The two Modern-shaped
  night palettes are `DarkPalette` values (`MODERN_DARK`, `CONTRAST_DARK`) that `applyDark`
  paints; Contrast by day draws as Modern.
- The map's light or dark is its own setting: `AppTheme.mapMode` (`MapThemeMode` FOLLOW / LIGHT /
  DARK / AUTO / AMOLED, pref `theme_map_mode`, Settings > Appearance > Map). `isMapDark()` resolves the nav
  day/night override first, then the map mode, then the app theme (`mapDarkOwn`). AUTO ("Day and
  night") is `AppTheme.night` under any app theme. AMOLED is a fixed dark map.
- True black: `isAppInAmoled()` (`appBlackOwn`) is the app on `ThemeMode.AMOLED`, or, with
  `AppTheme.amoledDark` (pref `theme_amoled_dark`, "AMOLED black for dark"), a dark that came by
  itself: SYSTEM, AUTO or the nav day/night override. `isMapAmoled()` (`mapBlackOwn`) is a dark
  painted map that is AMOLED, follows a black app, or is AUTO or LIGHT (dark only on a night
  drive) under an AMOLED app or the switch. DARK stays gray. `amoledDarkMatters` hides the switch
  where nothing turns dark by itself and on the AMOLED theme. The map surface, its route colors and the scale bar take
  these. Sheets, cards, bars and settings keep `isAppInDarkTheme()`. The car map reads the app
  theme alone (`CarMapRenderer.isNight`, 10.6).
- `AppTheme.night` is recomputed once a minute while the app is in the foreground (`VelaRoot`),
  in every mode: the sun at the last position rounded to 0.01 degree (`SunTimes.isNight`), or
  dark before 07:00 and from 19:00 when that position is more than 24 hours old or location is
  not granted (`isNightByClock`).
- "Day and night while navigating" (`AppTheme.navDayNight`, pref `theme_nav_day_night`, off)
  sets both the app and the map to `AppTheme.night` during a drive or driving mode. Its row is
  hidden while it would change nothing: the app on AUTO with the map on FOLLOW or AUTO
  (`navDayNightMatters`).
- A build from before AUTO reads it from `theme_map_mode` as an unknown name and falls back to
  FOLLOW without rewriting the key (`mapModeFrom`), so the choice is back after an upgrade.
- Vela's own light and dark schemes set every color role the app reads, with Google's neutral
  grays where Material's baseline is purple-tinted: light `onSurface` #1F1F1F, `surfaceVariant`
  #E8EAED, `onSurfaceVariant` #444746, `outline` #747775, `outlineVariant` #C4C7C5; dark
  `surfaceVariant` #444746. The error roles keep Material's red.
- `VelaTheme` puts the AMOLED surfaces on whichever dark scheme is in use
  (`ColorScheme.onTrueBlack`): Vela's own, or the wallpaper's with "Material You colors" on,
  whose accents are kept.
- `styleKey` carries the style URI, the dark and AMOLED flags, the palette, satellite, the
  house-number level, the names mode and the offline basemap archive. A change in any of them
  reloads the style. The navigation icon is not in it: its image is replaced on the loaded style.
- Every layer is colored in every palette. An unstyled runtime `LineLayer` renders black, and
  a Liberty layer no dark function names keeps its light colors at night.
- `applyAmoled` sets colors only. Zoom gates and extrusion geometry come from `applyDark`.
- The functions take a `StyleLayers`, so the Android Auto snapshotter (`SnapshotterHost`) gets the
  phone's theme (`StyleHost`).

Modern is sampled from the Google app. Classic is the earlier look: white roads and yellow
motorways by day, neutral slate by night. Contrast is a night palette for a glance from a mount:
slate land, slate-blue buildings a few steps lighter, warm tan streets, a light motorway and
white labels, set against a street-map night style on the Davis fixture at z12.5 and z15.5. In the table "land" is that palette's land color and
"at 0.9" is a fill opacity.

| Element | Modern light | Modern dark | AMOLED | Classic light | Classic dark | Contrast dark |
| --- | --- | --- | --- | --- | --- | --- |
| Land (`background`) | `#f8f7f7` | `#162640` | `#000000` | `#f2f1ee` | `#2b2f36` | `#293a4c` |
| Water (`water`, `waterway_river`) | `#90daee` | `#000d2a` | `#04080C` | `#90daee` | `#2f4a63` | `#1d2a3a` |
| Park (`park`) | `#d3f8e1` | `#0d3847` | `#050E0A` | `#cfeccd` | `#2c4a34` | `#22413f` |
| Grass (`landcover_grass`) | `#d3f8e1` | `#0d3847` at 0.9 | `#050E0A` | `#d3f8e2` | `#2c4a34` at 0.9 | `#22413f` at 0.9 |
| Wood (`landcover_wood`) | `#d3f8e1` | `#0d3847` at 0.95 | `#050E0A` | `#c9f2da` | `#274330` at 0.95 | `#22413f` at 0.95 |
| Wetland (`vela-wetland`) | `#d3f8e1` | `#0d3847` at 0.9 | `#000000` | `#cdeff0` | `#26403c` at 0.9 | `#22413f` at 0.9 |
| Pitches (`vela-pitch`, `landuse_pitch`, `landuse_track`) | `#a9eac2` | `#0d4956` | `#050E0A` | `#d3f8e2` | `#2c4a34` | `#255250` |
| Plaza and parking (`vela-plaza`) | `#dbe0e8` | `#2a3546` | `#0A0C0F` | `#ededed` | `#31363f` | `#3a4d62` |
| Commercial and retail (`vela-commercial`) | `#fdf9ef` | `#1c2638` | `#000000` | land | `#31363f` at 0.5 | `#2f4256` |
| Campuses (`landuse_school`) | `#f0eded` | other landuse | other landuse | land | other landuse | other landuse |
| Other landuse (remaining `landuse*`, `landcover*` fills) | land | `#2a3546` at 0.5 | `#000000` | land | `#31363f` at 0.5 | `#34465a` at 0.5 |
| Buildings (`building`, `building-3d`) | `#e8e9ed` | `#1c3b69` | `#0A0C0F` | `#dde1e7` | `#383d45` | `#445976` |
| Building outline | `#d6d9e6` | `#2e3d6d` | `#14171A` | `#c4c9d1` | `#464c56` | `#5a7094` |
| Overlay footprints (`vela-ovl-*`), fill / outline | `#e2e3e9` / `#c4c9d1` | `#1c3b69` / `#2e3d6d` | dark value of the picked palette | `#dde1e7` / `#c4c9d1` | `#383d45` / `#464c56` | `#445976` / `#5a7094` |
| Minor, secondary, tertiary and link roads | `#aab9c9` | `#3d5a77` | `#1A1D22` | `#ffffff` | `#565b64` | `#7e7a60` |
| Trunk and primary | `#aab9c9` | `#476789` | `#22262C` | `#ffffff` | `#6a707b` | `#a39d7c` |
| Motorway and its links | `#8aa4c0` | `#476789` | `#22262C` | `#f9d27a` | `#9c7f4f` | `#9db1cb` |
| Service and track | `#9bacbc` | `#2a4056` | `#111418` | `#ffffff` | `#565b64` | `#5e5f55` |
| Casings | land, then road edges | land, then road edges | `#000000` | motorway `#f0b85a`, trunk and primary `#dadde2`, secondary and tertiary `#e4e6ea`, others land | land | land |
| Trails (`vela-trails`) | `#7fcdb0` | `#167055` | `#1A3A28` | `#7fcdb0` | `#167055` | `#4a9a70` |
| Bike paths (`vela-bikeroutes`) | `#007b8b` | `#1f8f9c` | `#0D2D36` | `#007b8b` | `#1f8f9c` | `#35a7b8` |
| Airport area (`aeroway_fill`) | Liberty's | `#1c2638` | `#0A0C0F` | Liberty's | `#31363f` | `#2f4256` |
| Runways and taxiways (`aeroway_runway`, `aeroway_taxiway`) | Liberty's | `#2a4056` | `#1A1D22` | Liberty's | `#565b64` | `#5e5f55` |
| Label text / halo, every symbol layer | Liberty's | `#c3cad6` / `#1a2230` | `#D0D4DC` / `#000000` | Liberty's | `#cdd0d6` / `#1e2228` | `#eef1f5` / `#293a4c` |
| Hillshade exaggeration, then shadow / highlight / accent | 0.32, `#6b7280` / `#ffffff` / `#9aa0a6` | 0.45, `#0a1018` / `#3a4a68` / `#0a1018` | 0.3, `#000000` / `#1A2030` / `#000000` | as Modern light | 0.4, `#0b0d10` / `#4a4d55` / `#0b0d10` | 0.4, `#141c27` / `#5a7094` / `#141c27` |

- A creek's or river's name along its line (`waterway_line_label`) has an opaque halo 3 px wide
  and letters 0.08 em apart (`applyWaterLabels`, after the palette function): white by day, the
  palette's halo by night. The stream line (`waterway_other`, 1.2 to 2.4 px at z15 to z17)
  breaks under the name; with Liberty's halo (white at 0.7, 1.5 px) and spacing (0.2 em) it ran
  through the letters and showed between them.
- Road names (`highway-name-path`, `highway-name-minor`, `highway-name-major`) use the
  `Noto Sans Bold` stack and a 1.9 halo in every palette, white in the light ones, so a name stays
  legible over the route line. Other labels in the dark palettes get a 1.1 halo.
- Vela's own label layers (`vela-ambient`, `vela-places-*`, `vela-transit-stops`, `vela-markers`)
  take halo `#FFFFFF` by day, `#11161C` at night and `#000000` in AMOLED. Result labels are
  `#3C4043` by day and `#E8EAED` at night. Dot rings take the Modern land color.
- Bike paths are OSM `highway=cycleway`, split out of the trails layer, which keeps foot paths.
  On-street painted lanes are not in the tile schema and are not drawn.
- Borders: `boundary_2` (countries) is solid, `#9AA0A6` by day and `#8C95A3` at night.
  `boundary_3` is narrowed to admin levels 3 and 4 (states and provinces), dashed 3:2 from zoom 4,
  `#B4B8BC` by day and `#6F7887` at night. County and city limits are not drawn. Never put the
  boundary layer ids back in the hide list.

**Road edges** (`applyRoadEdges`, Modern light and dark only). Google's navigation map draws them.
By day each casing is a darker shade of its own fill, at night every casing is near-black. This
also splits the two halves of a divided road.

| Casings | Fill | Day | Night |
| --- | --- | --- | --- |
| Minor, secondary, tertiary, trunk, primary, link | `#aab9c9` | `#94a1af` | `#07090e` |
| Motorway and its links | `#8aa4c0` | `#5e75a0` | `#07090e` |
| Service and track | `#9bacbc` | `#8593a2` | `#07090e` |

Each edge is at least `ROAD_EDGE_DP` (1 dp) wide from z16, growing in from z13.5
(`RoadWidths.edgeFloor`).

**3D buildings.** Extrusions take the building fill color with the vertical gradient on, under a
style light of intensity `B3D_LIGHT` (0.25). At 0 every face draws one color and no wall reads as
a wall. At MapLibre's default 0.5 roofs draw about 40 percent brighter than the palette. At 0.25 a
roof stays within 1 to 3 percent of the palette color and a wall facing away from the light draws
up to 25 percent darker.

Extrusions show only with the 3D buildings setting on, satellite off, navigation off and the
camera tilted: on at `B3D_TILT_ON` (20 degrees), off below `B3D_TILT_OFF` (12). Seen straight
down, perspective leans tall buildings over the streets beside them. The change is an opacity
transition of `B3D_FADE_MS` (350 ms).

The layer starts hidden and costs nothing until the first tilt. From then on, on that style, the
tilt gate is paint only: flat, the layer stays visible at opacity 0, which MapLibre skips at
render, so tilting again re-lays out nothing. A visibility change re-lays out every basemap tile
(the flip cost in 4.7b), which a gate on visibility pays twice per tilt. The price of staying
visible: tiles at z17 and closer build the extrusion geometry while flat. The layer is hidden
outright with the setting off and when a drive starts: after the fade when it is on screen, at
once when it is at opacity 0, which for a drive is the frame the car-mode strip re-lays out the
basemap anyway. A walk or a ride keeps it at opacity 0.

### 6.3 Layer rules

#### Draw order

The order of every layer on the map is one table, `MapLayerOrder.GROUPS`
(`app/src/main/java/app/vela/ui/map/MapLayerOrder.kt`): groups from the background to the
location dot, each with the ids and id prefixes it covers, under Liberty's ids (the Vela look and
the offline map) and those of Bright, Positron, Fiord and Black. The table is the source of truth
for the order, and this section does not repeat it. A group may span levels where the looks
disagree and nothing on the map shows it (flat building footprints never overlap a road).

- Where Vela puts each layer it adds is a rule in the same file, a function over the style's
  layer list (`route`, `controls`, `traffic` and the rest). `VelaMapView` calls them through
  `StyleStack` and `place`, `CarStyle` runs `waterSink` and `traffic` over the car style's
  layers, and the live car map seats its route and arrows by `route` (10.6).
- `MapLayerOrderTest` replays the app's insertions on Liberty and on the other looks' layer lists
  (`app/src/test/resources/map-looks`, as served on 2026-12-06) for browse, a route preview, a
  drive, every optional layer, and satellite imagery, and checks the car map's style with the
  live car map's layers placed on it. It fails on
  a layer in no group, on a layer constructor whose id it cannot place, and on two groups out of
  order unless its `KNOWN` list names the cause. A `KNOWN` entry that stops happening fails it
  too.
- "Under every label" (`MapLayerOrder.firstLabel`) is the lowest symbol layer whose group sits at
  the labels' level, basemap places and up. It skips the symbol layers the looks draw lower: the
  water names under the roads, and the one-way arrows among them (Liberty's under its bridges,
  Bright's above its boundaries, Black's amid its road lines). The route line goes there, above
  every road, bridge and building. The place dots and the drawings go under the route's lowest
  layer, and the transit lines and painted roads above the top road or bridge layer.
- The imagery and the traffic raster go above the top road, bridge or building layer, whichever
  the look draws last: Liberty draws its buildings above its roads, the other looks under them.
  Bright's last is its one-way arrows, above its boundaries, so with imagery on its boundaries are
  under the photo.
- With imagery on, a group with a `withImagery` span sits there instead. The water names draw
  above the photo: `liftWaterLabels` moves Black's `water_name`, which it draws under its roads,
  to just above it.
- A live map: `scripts/map-layer-order.sh <label> <folder>` dumps the stack
  (`debug.vela.tune.layerDump`, tag `VelaLayers`), and `--check <folder>` runs the test over the
  dumps and against the replay.

#### MapLibre behavior

- A layer's `maxzoom` is exclusive. Liberty's `building` fill is minzoom 13, maxzoom 14, so the
  palette functions set min 16 and max 24. Min alone leaves an empty range.
- Draw order and placement order are the same thing. The topmost symbol layer places first.
- A label placed along its line (`symbol-placement` line, `text-rotation-alignment` map or auto)
  stays upright by flipping whenever its first letter lands right of its last on screen
  (`text-keep-upright`). The test has no margin: a name on a line that runs straight up the screen
  flips with every small turn of the camera. With `text-rotation-alignment` viewport the label is
  placed level at its anchor on the line and has no such test.
- A layer at opacity 0 is skipped: it is not rendered, `queryRenderedFeatures` does not see it and
  its source is not tiled. A layer that must stay live while invisible draws at 0.004
  (`ROUTE_PENDING_OPACITY`).
- On a source that is tiled anyway, a visible layer at opacity 0 still has its geometry built in
  every tile in its zoom range (MapLibre 13.6.1 hands a tile every layer of its source whose
  visibility is not none, whatever the opacity), so showing it again is a paint change. The 3D
  buildings' tilt gate rests on this (6.2).
- A visibility or filter change re-lays out every tile of the layer's source, also when the
  layer is hidden. An opacity change does not.
- An 8-digit hex color string is rejected and falls back to opaque black.
- A `fill-pattern` from the style cannot be cleared. The layer is hidden and a flat twin drawn.
- A streamed archive (`pmtiles://https://`, the address, building and places overlays of a
  region that is not downloaded) never reaches MapLibre's own PMTiles path: since MapLibre 13 that
  path answers one byte range of a streamed archive with another's bytes and fails the source's
  metadata with "incorrect header check" (maplibre-native issue 4462), so the overlay drew nothing,
  and a state with an address overlay lost its house numbers. `offline/StreamedPmtiles` reads the
  archive with `PmtilesReader.Archive.http` instead and serves its tiles to MapLibre as a plain
  tile template on `pmtiles.vela.invalid` through the map's HTTP client (`overlaySource`, headers
  read on IO first by `prefetchStreamed`). A downloaded archive file (`pmtiles://file://`) still
  goes to MapLibre as it is; that path loads.
- A rebake replaces a streamed archive under the same address. `PmtilesReader.HttpRangeReader`
  takes the file's total length from the first reply's `Content-Range` (its `ETag` when there is
  no length), and a reply from a file of another length answers null and marks the archive
  `replaced`. `StreamedPmtiles` then opens the address again, header and directories, once for all
  the tile reads that found it, and reads the tile from the new file; `StreamedSpeedLimit` opens
  it again on its next lookup, so a running app never reads the new file at the old offsets.
  Tiles MapLibre cached from the old file stay until its cache drops them.
- The pmtiles path never cold-fetches a tile clamped two or more levels below the camera.
- Past a GeoJSON source's maxzoom every overscaled tile lays out all of its parent tile's
  features, so point sources set one. The route line sources set none. A point is placed on its
  tile's grid, about 0.9 m at z12, so the location dot's source (`ME_SRC`) takes the full depth
  (z22): at z12 the moving dot stepped from grid point to grid point, 13 px at z19.

| maxzoom | GeoJSON sources |
| --- | --- |
| 18 | ambient, markers, traffic controls, transit stops |
| 16 | plate cameras, their clusters, speed cameras, transit line labels, custom-map shapes, the shape being drawn |
| 22 | me (the location dot, see above) |
| 14 | accuracy disc, transit lines |
| 12 | parking, saved, Street View |

- Every `setGeoJson` and `setProperties` is identity-gated by a `lastApplied` holder. Every such
  holder is reset in the style-reload block, or a theme, palette or satellite flip leaves sources
  empty.

#### Vela's basemap layers

`ensureLayers` adds these on the basemap source (`basemapSrc(style)`):

| Layer | Source layer and filter | From zoom |
| --- | --- | --- |
| `vela-wetland` | `landcover`, class wetland | 12 |
| `vela-plaza` | `transportation` polygons | any |
| `vela-pitch` | `landuse`, class pitch, playground, track or stadium | 13 |
| `vela-commercial` | `landuse`, class commercial or retail | 12 |
| `vela-trails` | `transportation` lines, class path, subclass path or bridleway | 14 |
| `vela-bikeroutes` | `transportation` lines, class path, subclass cycleway | 14 |

Trails and bike paths are 0.7 dp wide at z14, 1.6 at z16 and 4 at z19, below `road_minor`.

Hidden Liberty layers: `landcover_wetland` and `road_area_pattern` (patterned, replaced by the
twins), `road_path_pedestrian`, `bridge_path_pedestrian`, `bridge_path_pedestrian_casing`,
`tunnel_path_pedestrian`, `park_outline`, and the six `*_rail_hatching` layers.

Route shields are Vela's own images (`RoadShields`, `vela-shield-*`, one per ref length 1 to 6),
installed after the theme pass. They carry the sign's colors in every palette.
`vela-exit-shield` adds motorway exit numbers from z12.5, above the basemap's road shields, or its
road names on a look without them (Fiord, Black).

A drive hides the basemap's road numbers (Liberty's, Bright's and Positron's three shield layers,
Fiord's `highway_ref`): every numbered road in view carried them, the other carriageway's too.
The driven road gets its own instead (`core/nav/RouteShields`, layer `vela-nav-shields`): from
the steps' refs and mid-leg renames, one shield `FIRST_AFTER_M` (350 m) into each numbered
stretch of `MIN_STRETCH_M` (900 m) or more, then every `EVERY_M` (1,600 m), none within
`END_CLEAR_M` (300 m) of its end. A business or alternate route (`routeQualifier`) and a road's
ID (`isRouteId`) get none, and a letter written against the number stays ("31W"). Computed once per route in
`MapSurface`, drawn with the same images, placed under the signs and callouts so those win a
collision. Hidden in the overview with the other `vela-nav-` layers.

#### Buildings

- The flat `building` fill draws from z16. `building-3d` draws from z17 at 30 percent of its
  height, growing to full height by z19 (`applyBuilding3dGeometry`). With extrusions at z16,
  dense-city towers lean over the roads.
- Overlay footprints (`vela-ovl-<i>`, minzoom 16) draw beneath `building`, so OSM wins wherever it
  has data. Their colors are in 6.2, their visibility in 6.4.

#### House numbers

- Two layers draw them: `vela-housenumber` (the basemap's `housenumber` source layer) and
  `vela-addr-<i>` (the address overlay). `vela-housenumber` is hidden while an address overlay is
  mounted, so an address never draws twice.
- Both gate on `houseNumberMinZoom()` (`HouseNumbers`, pref `housenumber_zoom`: near 18.3, normal
  17.8, far 17.3, furthest 16.8) and fade in over the next 0.6 levels (`houseNumberFade`).
  Furthest is opt-in and labeled as slower: panning central London at z17 on a Pixel 4a ran
  24 fps median with it against 38-40 at far, where z17 shows no numbers. Under an address
  overlay it starts at the overlay's z17.
- The address archives carry tiles only at z16-17, so `vela-addr-*` has minzoom 17 and its gate is
  the text field, empty below `houseNumberMinZoom()`. With the gate as the layer minzoom a cold
  source fetched nothing. With an opacity gate every hidden number still ran placement.
- Both carry `textIgnorePlacement(true)`: they yield to icons but never enter the collision index,
  so a number cannot evict an icon.
- `vela-addr-*` is inserted below `vela-controls-claim`: above the basemap labels, below the
  ambient icons.
- `vela-housenumber` carries a `within` filter, a box one screen wider than the view on every side
  (`restrictHouseNumbers`). The basemap tiles stop at z14, so past that every number in a tile
  draws each frame, on screen or not. The throttled idle work moves the box when the view comes
  within a quarter screen of its edge or has shrunk to under a fifth of the view it was built for.
  In a drive the box only moves below `HOUSE_NUMBER_NAV_MAX_MPS` (4.5 m/s): a filter change
  re-lays out every basemap tile, and the follow camera reaches the box's edge every few
  hundred meters.
  The box does not move while the layer is hidden (an address overlay mounted, the overview, a
  turn): the relayout would be for nothing on screen. The address-overlay effect moves it in
  the frame it shows the layer again; otherwise the next idle work does.
  Pixel 4a, Montreal: 33 to 50-59 fps at z19 on a dense residential block, 40 to 52 at z20.5
  downtown.

#### Symbol order

- Traffic controls draw in two layers. `vela-controls` always draws (`iconAllowOverlap` and
  `iconIgnorePlacement` true) and sits above the route pieces and bridge geometry, below the
  basemap text. `vela-controls-claim` (`iconOpacity` 0, `iconAllowOverlap` true,
  `iconIgnorePlacement` false) sits below `vela-ambient`, above the basemap labels, so street names
  shift away from sign positions and no Vela icon is evicted.
- Both dot tiers (`vela-ambient-dots`, `vela-places-dots-<i>`) sit under the route's lowest layer,
  and so under every label, whose halos cover them.
- Water names draw under the roads and the route line, so a road or bridge over a river covers the
  name. On every style load `sinkWaterLabels` moves each water name layer (`waterway_line_label`,
  `water_name_point_label`, `water_name_line_label`, and `water_name` in Fiord and Black) that sits
  above the style's lowest road layer that is not a tunnel to just below that layer, in their own
  order. Black's `water_name` is already there. The names place after the one-way arrows and
  yield to them; no other symbol layer changes order. Not with satellite imagery on: the photo
  sits above the roads, and the names stay above it (Draw order, above).
- In a drive (drive navigation, not walking, cycling or the route preview) the line-placed water
  names (`LINE_PLACED_LABEL_LAYERS`) read level with the screen: `DriveWaterLabels` sets their
  `text-rotation-alignment` to viewport and puts the style's own value back when the drive ends.
  Along their line, a name on a stream that runs up the screen would flip between reading up and
  reading down with each small turn of the camera (MapLibre behavior, above). The drive's layer
  effect sets it when the mode or the style changes, never per frame, so a style reloaded
  mid-drive (a theme flip, a basemap mount) gets it again.
- In a packed area a low-ranked generic open place is not drawn, dot included. The rule applies to
  a row whose tile carries `mark` 0 and no `landmark`, in group default or health, with prominence
  under `openGenericMinProminence` (4.0) and rank in its ~400 m cell past `openGenericHideRank`
  (`GENERIC_HIDE_RANK`, 120). Dots return at `GENERIC_REVEAL_ZOOM` (19.5), pins and names at
  `GENERIC_ICON_ZOOM` (20.3). It is for clutter and has no frame-rate effect. Midtown Sacramento
  draws the same with the rule on and off.

#### Road widths

Liberty grows a road's line 1.2x per zoom level while the map doubles, so its streets thin out
next to the buildings as the map zooms in. `widenStreets`, run for every palette, draws each
class at the wider of its base curve and a real width in meters (`ui/map/RoadWidths`):

    dp = min(cap, meters x roadWidthScale x share x 2^z / (78271.517 x cos 40))

An expression cannot read the latitude, so 40 degrees is fixed. `share` is 1, except for minor and
secondary or tertiary roads (`REAL_FROM` z16), where it runs from 0 at z15 to 1 at z16: under z16
they are lines on their base curve, as Google draws them. Stops are every half level from z5
to z20. Roads, bridges and tunnels of a class share one curve.

| Class | `WIDTH_M` | `ONEWAY_WIDTH_M` | `CAP_DP` |
| --- | --- | --- | --- |
| minor (`road_minor`, `bridge_street`, `tunnel_minor`, `tunnel_street`) | 11.5 | same | 64 |
| service_track | 3.5 | same | 20 |
| link, motorway_link | 8 | 6 | 40 |
| secondary_tertiary | 16 | 9 | 90 |
| trunk_primary | 20 | 10 | 110 |
| motorway | 22 | 12 | 130 |

The widths are Google's, measured on its web map over the Davis fixture at the same scale as each
zoom here. Residential (Antioch Drive), the drawn width from z14 to z18: 4, 5, 14, 27, 53 px;
tertiary (West 8th Street): 3, 4, 17, 33, 65; secondary (Anderson Road): 5, 7, 21, 42, 82. One
carriageway of a divided primary road (West Covell Boulevard) is about 10 m and of a freeway (CA
113) about 12 m. From z16 Google draws streets near their real width, and main roads stand out by
being wider: a residential street is 0.70 to 0.74 of a tertiary or secondary road there. The caps
take effect past z18.

- The base curve is Liberty's own, except minor roads. Fill: 0 at z12.5, 0.8 at z13, 2.4 at z14,
  3.6 at z15, 4.2 at z16, 12 at z20. Casing: 0.5 at z12, 1.4 at z13, 3.4 at z14, 4.7 at z15, 5.2
  at z16, 13.5 at z20.
- From z16 a minor street's casing is at most 0.76 of a secondary or tertiary road's, and within
  10 percent of Google's at z16 to z18. The classes keep their order at every zoom: service and
  track, minor, secondary and tertiary, trunk and primary, motorway. `RoadWidthsTest` checks all
  three.
- A casing keeps the style's border width around the wider fill, and at least the road-edge floor
  (6.2).
- A piece whose tile `oneway` is set takes the one-way width: OSM draws a divided road as two
  ways, and at the whole road's width each the pair merged into one band about three times the
  route stripe. Minor and service roads keep their width, since a one-way street there is a whole
  street.
- The one-way pieces draw on a twin layer (`<id>-1w`, filtered on `oneway`) so every road layer's
  width reads the zoom alone. A width that reads the zoom and a feature property is worked out per
  tile at the tile's own zoom: a far tile at lower detail on a tilted view, or a parent tile
  standing in while its children load, drew its roads up to half as wide, with a step at the
  tile's edge. The twins take their layer's look after each palette pass. On the emulator with
  the tiles forced a level down (`lodShift -1`), the freeway measured 49 px with one layer and
  62 px with the twins, the same as at full detail. Dial `onewayTwins` 0 for the single layer;
  the car's map (a snapshotter, which cannot add layers) keeps it.
- Browse pans at z16.6 on a Pixel 4a measure the same with Liberty's widths and these (51-59 fps).
  Repeated runs of one build on that phone vary by 5 to 7 fps of median, so a smaller gap is
  noise.

#### Painted roads (developer test, not shipped)

`core/data/PaintedRoads`, `ui/map/PaintedRoadsLayer`, dial `debug.vela.tune.paintedRoads` (1 =
the California bake, 2 = built on the phone). Road markings from OpenStreetMap tags, drawn at
real scale from z16.5 above the roads and below the route line: medians, road surface (3.3 m a
lane; bike lanes 1.2 m, set 0.9 m outside), center and lane lines, crosswalks, stop lines
(`STOP_BACK_M` 8.5 m back at a junction) and one turn arrow per lane (`ARROW_BACK_M` 18 m
before the junction, `ARROW_M` 8, set by eye). Lines stop `JUNCTION_TRIM_M` (8 m) short of
intersections. The crosswalk dash is 0.4 of its width, since at 0.22 MapLibre's dash texture
draws nothing, and arrows are bitmaps, since as SDF icons the strokes thinned to nothing.

The dial is polled from an effect that restarts at every style load, for every user. Mode 2
fetches through one HTTP client per process (`paintedRoadsHttp`), built on the first fetch: a
client built in that effect would set up TLS on the main thread at each style load.

Bake: `scripts/bake-painted-roads.sh <pbf> <name> --upload` (osmium, `PaintedRoadsBakeTest` with
`-DvelaPaintIn/-DvelaPaintOut`, tippecanoe z15 layer `paint`) onto the `painted-roads` release.
A version query on `BAKED_URL` moves the map cache off old tiles after a rebake.

#### Street names

- `highway-name-minor` has min zoom 13.5. A symbol layer draws nothing below its own floor however
  wide the line under it. `highway-name-path` keeps Liberty's floor.
- `symbol-spacing` on `highway-name-minor` and `highway-name-major` (`roadNameSpacingExpr`), linear
  between stops:

| Zoom | Spacing, px | Constant |
| --- | --- | --- |
| up to 16 | 140 | `ROAD_NAME_SPACING_PX` |
| 18 | 300 | `ROAD_NAME_SPACING_CLOSE_PX` |
| 19 | 540 | |
| 20 | 960 | |
| 21 | 1500 | `ROAD_NAME_SPACING_MAX_PX` |

  At MapLibre's default 250 most blocks of a grid carry no name at street zoom. Past z16 a block
  fills the screen and 140 repeats each name along it. The tiles stop at z14, so further in a road
  repeats its name along its whole tile every frame. Pixel 4a, downtown Montreal: 47-49 fps at 140
  against 51-53 at 300 at the 50 m scale, and at z20.5 23 fps at 300 against 46 with street names
  hidden.
- `highway-name-path` is filtered to class path with subclass path, bridleway, cycleway or
  pedestrian, and never `indoor`. Liberty names every footway and indoor corridor while their
  lines are hidden: 26 fps at z20.5 in downtown Montreal, 43 with the layer hidden.
- In a drive the basemap's road names are hidden under every look's ids (`ROAD_LABEL_LAYERS`:
  Liberty's, Bright's and Positron's `highway-name-*`, Fiord's and Black's `highway_name_*`), and
  the cross-street bubbles name the streets, so no street is named twice, along the road and in
  its bubble.

#### Route line

- `routeWidth()` is the wider of a pixel curve (7 / 11.2 / 11.5 / 11 / 17 / 20.4 dp at z10 / 14 /
  15 / 16 / 17.5 / 18.5) and `ROUTE_REAL_M` (8.5 m), capped at `ROUTE_CAP_DP` (32). At 8.5 m it
  sits inside one carriageway of a main road and inside a residential street, with road showing
  each side.
- Alternates use `ALT_REAL_M` (7.65 m), capped at `ALT_CAP_DP` (30), with their edge
  (`vela-alt-route-edge`) inside that width. Both widths follow `roadWidthScale`.
- Settings > Navigation > Route line thickness (`RouteLineWidth`, issue #1125) multiplies every
  stop of these curves, after the cap: Normal 1, Thick `THICK_FACTOR` (1.35), Extra thick
  `EXTRA_FACTOR` (1.7), equal steps. At z17.5 the 8.5 m line becomes 11.5 m and 14.5 m, about a
  three-lane and a four-lane road; at the 32 dp cap, 43 and 54 dp. The factor covers the route
  pieces and their outlines (the outline's edge widens with it), the preview's traffic
  stretches, the alternates and their edge, and the turn arrows' shafts and heads, so each keeps
  its share of the line. The walking and cycling dots keep their size. The car map multiplies
  its pixel widths the same way (10.6).
- A new pick sets the widths on the loaded style's layers (`RouteLineWidthSync`,
  `applyRouteLineWidth`), keyed on the setting and the style alone; layers made later read the
  pick themselves. A line's width is paint. The arrowheads' icon size is layout and changes
  only with the pick.
- Each route piece has an outline layer `<piece>-ol` on the piece's own source: `#0e326a` by day,
  `#061a45` at night, `ROUTE_OUTLINE_DP` (1.25 dp) a side from z14, down to 0.5 dp at z11. All
  outlines sit below the lowest piece, so an outline's round cap never crosses a fill. Alternates
  sit below the outlines.
- `Style.routeSet` copies each piece's visibility and opacity to its outline. The outline's
  gradient is transparent before the piece's driven fraction, so the trail behind the arrow has
  none.
- A Pixel 4a demo drive measures a median 59 fps with road edges and outlines on and off.

#### Turn arrows

- During a drive a short arrow draws on the route through each turn ahead (issue #804, as
  Google and OsmAnd draw them): `TurnArrowGeometry.arrows` takes the route's stretch from
  `BEFORE_M` (30 m) before the maneuver point through the corner to `AFTER_M` (30 m) past it,
  for the maneuvers in `TYPES` (turns, forks, ramps, keeps, a U-turn, a roundabout's exit; not a
  continue, a merge or the roundabout's entry) from the step it is given onward: on the phone the
  step before the one in hand, whose arrow the car is still driving through past the corner, and
  on the car screen the step in hand. The corner is found
  on the line, from `CORNER_BACK_M` (10 m) before the point to `SEEK_M` (150 m) past it: the
  first vertex where the chords `HOLD_M` (25 m) long on either side differ by `BEND_DEG` (12)
  or more, moved on to a sharper vertex within `CORNER_NEAR_M` (15 m). A fork's or a ramp's
  split lies past the maneuver point, and a lane change is a jog the chord after it does not
  hold. With no such vertex the stretch ends `AFTER_M` past the point. Each arm is simplified
  (Douglas-Peucker, `SIMPLIFY_M` 0.5 m; at 1.5 m the shaft ran straight over a line weaving under
  it), the corner kept. Then every bend over `ROUND_MIN_DEG` (2) becomes an arc of radius up to
  `ROUND_M` (5 m) in steps of at most `ARC_STEP_DEG` (10), its tangent points no further from the
  bend than half of either segment beside it, so the shaft curves through a corner as Google's
  does instead of folding at a point. At a right angle the arc's middle is 2.1 m inside the
  corner and the shaft's dark edge stays inside the stripe. The arrowhead aims along the arrow's
  own last `HEAD_CHORD_M` (6 m) as drawn.
- Each `Arrow` carries `fromM` and `toM`, its ends in meters along the line it was cut from, and
  `fraction(m)`, the share of the shaft as drawn that lies before `m` meters along the line (an
  arc's points take meters spread evenly between its tangent points').
- On the phone the part of an arrow the car has driven over is not drawn, as on Google's map.
  The first `TURN_ARROW_NEAR` (2) arrows, the one the car is driving through and the next, each
  draw from a source of their own with line metrics (`vela-turn-arrows-near<i>-src`) and their
  own four layers; the rest share `vela-turn-arrows-src`. Per drive frame `TurnArrowCut.frame`
  paints each near shaft's `line-gradient` clear before `fraction(progress)` and repaints only
  when that moves a texel (`TURN_ARROW_TEXELS` 256, about 0.25 m of a 60 m arrow). A shaft the car
  has passed the end of is hidden with its head. An arrow keeps its slot from one rebuild to the
  next. A slot given a new arrow stays hidden for `TURN_ARROW_SHOW_MS` (250 ms) while the shared
  source draws that arrow too, so the slot never shows the arrow it held before; then the slot
  is painted and the shared source drops it.
- The arrows are cut from the line the map draws (`VelaMapView`'s `routePolyline`, the
  `drawPolyline` moved to road centers and smoothed), passed as `arrows`'s `line`, not from the
  guidance line: a Google route is guided on Google's own line, which runs in a lane up to about
  9 m from the drawn one, and arrows cut from it sat beside the blue line in places. Each
  maneuver is placed on the drawn line within `DRAWN_WINDOW_M` (120 m) of where the guidance line
  puts it, scaled by the two lengths, so a U-turn's other carriageway is never taken for it.
- `TurnArrows` (holder, `turn_arrows_on`, on by default under Settings > Navigation) is written
  by `NavController` per tick, change-gated on the route and the step like `NavTurnTarget`; it
  publishes the route and step (`input`), and `VelaMapView` builds the arrows on its drawn line
  off the main thread, so `MapScreen` carries nothing for it. The layers sit above the topmost
  `vela-route*` line layer, the pieces' pending "-b" copies included, and are seated again when a
  piece has come in above them (the drive's `vela-route-cut-b` hid the bodies on a 4a), from
  z14, in this order: `vela-turn-arrows-casing`, `vela-turn-arrows-head-casing`,
  `vela-turn-arrows`, `vela-turn-arrows-head`, each followed by its near slots' copies
  (`-near0`, `-near1`), so no arrow's edge draws over another's white. The arrow sits inside the stripe, as Google's
  does: its dark edge (`TURN_ARROW_EDGE`, an opaque dark indigo) spans `TURN_ARROW_CASING_OF_ROUTE`
  (0.72) of the stripe's width at every zoom and its white `TURN_ARROW_BODY_OF_ROUTE` (0.54),
  both from the stripe's own curve (`realWidthCurve`), with round caps and joins. The head is a
  plain triangle 1.45 shaft widths across with a 74 degree tip and corners rounded 1.5 dp, built
  in dp with the screen's density (`turnArrowHeadBitmap`) and sized by zoom to the shaft
  (`turnArrowHeadSize`); its dark edge is drawn under the white shaft and its white over it, and
  its base sits `TURN_ARROW_HEAD_TUCK_DP` (1 dp) behind the shaft's end, so no dark line crosses
  the joint. Empty outside a drive.
- The car map draws the same arrows on its canvas (`CarMapRenderer.drawTurnArrows`) for the next
  `CAR_ARROWS` (3) turns, cut from the line it draws (`CarLine`) and kept until the route or the
  step changes: a 13 px indigo edge and a 9.5 px white body inside the route line, and a head 19
  px across, in surface pixels like the line. Drawn before the corridor
  glyphs, as the phone stacks them, so a turn's light or stop sign shows on top of its arrow.

#### Rasters

- The traffic raster (`vela-traffic`, opacity 0.6) sits above the top road, bridge or building
  layer (`MapLayerOrder.traffic`), so neither roads nor footprints paint over the congestion
  colors. With satellite on it sits above the imagery. Its source stops at z16 (issue #800):
  closer in, MapLibre scales the z16 tile, whose lines Google draws thin, so the layer reads the
  same everywhere; z17 and z18 requests were up to 16 per z16 tile, Google throttled them, and the
  tiles that never came left far-out tiles stretched into fat bands beside bare patches.
- It carries a 900 ms `raster-fade-duration`. Google's tiles expire while the map is open, and
  at the default 300 ms a replaced tile reads as the whole layer flickering.
- It is not drawn during a drive (`DriveLive`, 4.7b), whatever the setting: the route line
  carries the traffic, and in the tilted drive view the raster's tiles load at a different zoom for every
  distance from the camera and expire as the car moves, so the colored bands along a highway
  grew, shrank and blinked (issue 733). It comes back when the drive ends.
- Satellite base imagery (Esri) caps at z19 and MapLibre stretches past it. Outside towns
  Esri's imagery often ends at 17 or 18, its depth changes across seams, and past its last level
  Esri serves a gray "Map data not yet available" tile, not a 404 (issue #1018). From z15
  (`SAT_DEEP_PROBE_ZOOM`) `refreshSatDeep` asks Esri's availability index how deep the imagery
  goes at five points, the center and the corners of a box twice the view (`SatDeep.probeBox`,
  `samples`), and keeps the shallowest (`SatDeep.shallowest`), so the part of the view past a
  seam is covered too. It asks level 19 at every point, then 20, 21 and 22 while every point has
  the level before; where a point lacks 19 it asks 18 there, and takes 17 when one lacks 18. A
  level's tiles are asked together, a tile two points share once, and each tile's answer is kept
  for the session (512 tiles). The answer holds while the view stays inside the box and the zoom
  in the whole level it was asked at, 15 to 18 (`SatDeep.serves`, `band`): zooming in past 16, 17
  or 18 asks again over the smaller view. A failed request caches nothing.
  `MapUiState.satDeep` holds the answer (`SatDeep`): 20 to 22 for Esri's own deeper level, -17 to
  -19 for Google's imagery past Esri's last level.
- `ensureSatelliteDeep` adds one raster layer above the base: Esri at the probed level, or
  Google's imagery to z21 (`satelliteTileUrl`). "Use Vela without Google" replaces Google with Esri's own last level
  stretched where it ends at 17 or 18, and leaves the cover out where it ends at 19 (the base
  stretches its own z19).
- Over Esri's own deeper tiles and over Google where Esri ends at 19, the cover cross-fades in,
  opacity 0 at z18.6 to 1 at z19.6, because the deeper tiles are a different capture program.
  MapLibre draws a 256 px raster source at level round(zoom + 1), so where Esri ends at 17 or 18
  (T) the base asks for the missing level T+1 from zoom T-0.5. Google fades in there from T-1.4
  and is opaque by T-0.5, and Esri's own last level stretched shows from T-0.6 at once. The
  layer's minzoom is the fade's first stop, so it loads no tiles while invisible. The credit under
  the map (`SatelliteCredit`) names Google from the same stops.

#### Attribution

A tappable "© OpenStreetMap" label sits bottom-left under the scale bar in every map state. It is
lifted over the nav bar, the minimized results bar and the free-drive speed box, and moves into
the map strip in landscape. The scale bar (`ScaleBarReader`) is never hidden for the speed box:
both rise by `SPEED_BOX_LIFT_DP` (78 dp) only while the box is drawn, moving without a route
with Show speed on (`speedBoxLift`), so the corner is never left empty (issue #848). It opens `openstreetmap.org/copyright`. Never gate it on a chrome
state: the ODbL asks for the credit wherever the map shows. MapLibre's own info button and logo
are off. The satellite credit is a separate centered line, which adds Google where the Google
deep layer shows. The label is `OsmCredit` in MapScreen.kt; driving mode draws its own above the
bar's middle (`DrivingChrome`). The credits are drawn on the map, so their ink follows the map's
light or dark (`isMapDark`), as the scale bar's does, not the app's. Both fade out while the
speaker's three voice choices are slid out (`VoiceSlideOutOpen`, up to `OPEN_MS`), since that row
runs across the same strip and was drawn under them (issue #840).

#### Dials

The map's dials are in 11.5: the road widths, edges, names and outlines (`roadWidthScale`,
`roadEdge`, the `roadNameSpacing` three, `routeOutline`), the open places' budgets (`open*`), the
overlay gate (`overlayCoverFrac`, 6.4), the browse zooms, the turn zoom floor (`turnZoomMin`)
and the tile level of detail (`lod*`).

### 6.4 The building-overlay gate

The overlay is occluded overdraw where OSM is dense, so a gate probes rendered OSM coverage per
viewport and shows the overlay only where OSM is sparse. Six rules:

1. Probing is bounded by time (`OverlayGate`). `queryRenderedFeatures` is a synchronous round
   trip from the main thread to the render thread, and idle events can fire per frame. Events
   only ask: camera idle, render idle, the drive's timer and the gate's own retry. The gate probes
   at z16 and above, only when the view's cell or integer zoom changed or tiles landed since the
   last verdict (a render-idle event after a frame drawn while tiles were still loading), and a
   run starts at least `MIN_GAP_MS` (1.2 s) after the last one ended. A redraw alone (the puck
   redraws a still map every frame) asks nothing new. Probing straight from an idle event froze a
   Pixel 4a to about 1 fps.
2. Coverage is measured by area, never by feature count: tile generalization merges a dense
   downtown block into two or three giant polygons. Twelve screen points (a 3 by 4 grid) are
   tested against `building` and `building-3d`. A hit fraction of `OSM_COVER_FRAC` (0.18) or more
   hides the overlay.
3. Layers are born hidden and revealed only after a finished render
   (`addOnDidBecomeIdleListener`). A "sparse" verdict before tiles land looks the same as a real
   gap, so it is discarded and asked again. Hiding is always safe at once. A verdict fades
   (`fadeOverlay`): the layers' opacity moves to 0 or back over `OVERLAY_FADE_MS` (400 ms), and
   a hidden overlay is set invisible once faded, so its tiles stop loading. A call blocked by the
   time floor schedules one deferred retry, or an uncommitted verdict sticks forever on an idle
   map.
4. One probe per animation frame. Run back to back, the 12 probes stalled the main thread for 45
   to 193 ms on a Pixel 4a. Spread over 12 frames the verdict lands about 200 ms later, which
   nothing waits for. A gate call while a run is in flight returns. The time floor applies while
   navigating too, and during a drive the gate probes only while the camera follows the car. A
   detached camera is the user's pan, and the drive's timer (4.7a) probes again once the camera is
   back on the car.
5. During a drive the gate probes once per cell (about 550 m) the car enters: the camera never
   rests. On the bare map, while the camera has moved within `STILL_MS` (1 s), tiles that landed
   ask about the same cell again at most `MOVING_GAP_MS` (4 s) after the last run began; once the
   camera is still, after the time floor. A new cell or zoom waits for the time floor only.
6. The render thread is sometimes slow to answer: a map just shown again, a hot phone, the frame
   cap. The gate does not probe while it owes a frame (`renderBehind`: the camera moved after the
   last finished frame, and that frame is over `BEHIND_MS`, 250 ms, old), nor a map nothing of
   which can be seen (`MapHidden`, drawn at one frame a second by `HeatCap`). A probe that waits
   longer than `overlayProbeSlowMs` (50 ms) stops its run with no verdict, and the next run waits
   `BUSY_GAP_MS` (10 s). Without these, runs whose every probe waited a frame followed one another
   with no gap: one blocking probe per frame for as long as the camera moved. Measured on the
   `alyo_phone` emulator (about 11 map frames a second) following a mock drive in Davis: the gate
   held the main thread 171 to 183 ms a second before these rules and 11 to 13 ms after, and with
   Settings open over the followed map each probe waited about a second (855 skipped frames in
   20 s before, none after).

Gate state is composable-scoped, because `getMapAsync` can register listeners twice.

---

## 7. Offline data

### 7.1 What a region download contains

`MapViewModel.downloadRoutingGraph` pulls a region as one flow under one progress card:

1. The routing file, `obf/<id>.obf`.
2. The region's place pack, `poipacks/<id>.db` (rules below).
3. The places archive, `places/<id>.pmtiles`, when `MapPoiPrefs.placesWithDownloads` is on
   (default on).
4. The basemap archive, `basemap/<id>.pmtiles`.
5. The station table, `stations/<id>.bin` with its stamp `<id>.updated` (8, Stations from OSM),
   whatever dial `osmStations` says, so the dial needs no download where a region is installed.
   It counts for neither "ready" nor "incomplete".
6. After the basemap archive: the glyph pack and the world low-zoom basemap, if missing.

The status says "ready" once, after the last piece, or "incomplete" when one failed. A places
or basemap piece that never arrived shows as an update on the region's row (7.3).

Saving an area with the whole-region box checked runs the same download for the region
`RegionPick` names for the area's center (7.2) and also pulls the smallest covering building
overlay (`downloadRoutingForArea`). Address and maxspeed overlays are only streamed. Road features
download per region the first time the map or a route needs them (4.9). With dial `osmStations`
on, a station table also downloads the first time the stop icons need one where no installed
table covers them (8, Stations from OSM).

GraphHopper graphs are retired. `LegacyGraphs.purge` deletes `filesDir/graphs` at launch when it
exists and shows one status line asking the user to download those regions again.

| Dataset | Workflow and script | Release | Manifest | Rebaked | On the phone |
| --- | --- | --- | --- | --- | --- |
| Routing `.obf` | `obf-regions.yml`, `scripts/build-obf-region.sh`, `VelaObfShim` | `obf-regions` | `obf-manifest.json` | 90 days | `obf/` |
| Place pack (SQLite) | `poi-packs.yml`, `scripts/build-poi-region.sh`, `poipack_build.py` | `poi-packs` | `poi-pack-manifest.json` | 30 days | `poipacks/` |
| Places archive (PMTiles) | `places-overlays.yml`, `tools/build-places-region.sh` | `places-overlays` | `places-overlay-manifest.json` | a seventh of the catalog daily | `places/`, or streamed |
| Basemap archive (PMTiles) | `basemap-tiles.yml`, `tools/build-basemap-region.sh` (planetiler) | `basemap-tiles` | `basemap-manifest.json` | 30 days | `basemap/` |
| World low-zoom basemap | `world-lowzoom.yml` | `basemap-tiles`, asset `basemap-world.pmtiles` | none (`WORLD_BASEMAP_URL`) | on dispatch | `basemap/world.pmtiles` |
| Grid cells (7.6) | `grid-cells.yml`, `scripts/build-cells-region.sh` | `cells-<region>` | `cells-manifest.json` on `grid-cells` | 30 days | parts in `obf/`, `poipacks/`, `places/` |
| Road features | `road-features.yml`, `scripts/build-road-features.sh`, `road_features_tsv.py` | `road-features` | `road-features-manifest.json` | 30 days | `filesDir/roadfeatures/` |
| Station tables (8) | `road-features.yml` (with the road features), `scripts/build-osm-stations.sh`, `osm_stations.py` | `osm-stations` | `osm-stations-manifest.json`, derived from the release (`scripts/repair-osm-stations-manifest.sh`) | 30 days | `stations/`, with the region download |
| Building overlay | `building-overlays.yml`, `scripts/build-overlay-region.sh` | `building-overlays` | `building-overlay-manifest.json` | 90 days | `overlays/`, or streamed |
| Address overlay | `address-overlays.yml`, `scripts/build-address-region.sh` | `address-overlays` | `address-overlay-manifest.json` | 90 days | streamed |
| Maxspeed overlay | `maxspeed-overlays.yml`, `scripts/build-maxspeed-region.sh` | `maxspeed-overlays` | `maxspeed-overlay-manifest.json` | 90 days | streamed |
| ALPR cameras | `flock-cameras.yml`, `scripts/build-flock-cameras.py` | `flock-cameras` | `flock-manifest.json` | Mondays 08:17 UTC | bundled asset, refreshed at launch |
| Toll prices (4.3) | `tolls.yml`, `scripts/build-tolls.py`, source `tools/tolls/roads.json` | `tolls` | `tolls-manifest.json` | checked Mondays 09:41 UTC, published when it changed | bundled asset, refreshed at launch |
| UK fuel prices (5.8) | `fuel-gb.yml`, `tools/build-fuel-gb.py` | `fuel-gb` | `fuel-gb-manifest.json` | checked hourly, published when the source changed | `fuelgb/`, checked at most every 3 h when a UK gas station needs a price |
| Glyphs | `scripts/build-map-fonts.sh` | `map-fonts`, asset `map-fonts.zip` | none | by hand | `glyphs/<stack>/<range>.pbf` |

The glyph set is also unpacked to GitHub Pages (`/fonts`) for the online map. The releases
`obf-tools` (the pinned `mapcreator.zip` the obf bakes use), `obf-runtime`, `cronet-runtime`,
`tts-runtime` and `asr-models` hold build and voice files, with URLs in the scripts and code.

A manifest is `{regions: [...]}` with rows `{id, name, url, sizeMb, bbox: [S,W,N,E]}`. Obf,
pack, places and basemap rows add `rev`. Obf rows add `installedMb` and `hh`. Pack rows add
`installedMb`, `updatedAt`, `counts` and an optional `delta`. Places and basemap rows take an
optional `delta`. Road-feature rows are `{id, name, url, sizeKb, bbox, count, updatedAt}`.

#### The place pack of a region

`RegionPacks.packFor` returns the pack with the region's own id, else its parent's. A piece of
a split country or state names the parent in parentheses ("Northern California (California)",
"Bayern (Germany)"). The parent pack's name must match and its box must hold the piece's
center, which keeps Andorra from getting Spain's pack.

- Pieces share the parent pack. It is deleted with the last installed piece that uses it,
  updated through any of them, and counted once in a group's size.
- A shared parent up to `RegionPacks.AUTO_PARENT_MAX_MB` (600, zipped) comes with a piece's
  download. A bigger one (Germany's is 1.9 GB) waits for "Get places", whose row shows the
  parent and its size.
- When a piece has a pack of its own but the parent's is the one installed, the parent keeps
  serving it.
- Saving an area finds the routing region holding the area, then its pack the same way
  (`downloadOfflinePois`). Only an area no pack covers is filled from Overpass.

#### Manifest merges

Each bake job uploads one file per region and emits a manifest entry. A merge job publishes the
manifest.

- Basemap, places and grid cells derive the manifest from the files on the release:
  `scripts/repair-basemap-manifest.sh` (run by `merge-basemap-manifest.sh`),
  `scripts/repair-places-manifest.sh` (run by `merge-places-manifest.sh`) and
  `scripts/merge-cells-manifest.sh`. An existing row is reused only when the size is unchanged
  and the asset was not uploaded after the row's rev. The run's own entries win for the regions
  it baked. A new basemap row's box is read from the archive's first 127 bytes; a places row's
  box comes from `tools/places-regions.json`. The upload retries, and the script lists the
  release again afterward and rebuilds when a file landed meanwhile. These merges have no
  concurrency group: GitHub cancels a job pending in a group when a newer one joins, after its
  archives are already uploaded.
- Routing, place packs, road features, buildings, addresses and maxspeed replace rows by id in
  the existing manifest, serialized by a concurrency group (`obf-regions-manifest`,
  `poi-packs-manifest`, `road-features-manifest`, `building-overlays-manifest-merge`,
  `address-overlays-manifest-merge`, `maxspeed-overlays-manifest-merge`). Road features reads
  that manifest through `gh_retry` and fails the merge when it cannot, so a dropped download
  never publishes one run's rows alone; only a release with no manifest starts from an empty
  list. The others start from an empty list whenever the download fails.
- An address source whose rows carry no house number is skipped with a warning
  (`build-address-region.sh`), and the published overlay stays. Delaware is baked from every
  source under `us/de/` for that reason: OpenAddresses' statewide file has an empty `number` in
  all 532,164 rows (its source definition names the column `HOUSENUMBNER`, the state's layer
  calls it `HOUSENUMBER`), while the three county files and two city files carry 515,694
  distinct house numbers between them.
- A region with no road tagged `maxspeed` (a small island) is skipped with a warning
  (`build-maxspeed-region.sh`) and has no manifest row. tippecanoe exits 110 on empty input.

#### Infrastructure releases

Every tag that does not start with `v0.` is file hosting whose assets exist nowhere else. A
cleanup that deletes or edits releases selects by the tag pattern `v0.*`, never by the
prerelease flag or age. Anything that lists releases pages through them or bounds by tag,
because the repository holds hundreds.

### 7.1a Where the files live

`offline/StorageLocation` roots the folders in `StorageLocation.FOLDERS` (`obf`, `poipacks`,
`places`, `basemap`, `overlays`, `glyphs`, `cells`, `fuelgb`, `stations`) at `filesDir` or at the app's folder on a
removable SD card (`getExternalFilesDirs`, no permission). Pref `offline_storage` is `internal`
(default) or `sd`. The choice is in Settings > Offline maps and shows only when a card is
mounted or the card is the chosen location.

- Every store reads the root on each access. `:core`'s `ObfRouteEngine` reads it through
  `OfflineRoot.dir`.
- With the card chosen and missing, the root is internal storage.
- Voices, speech models, road features, the sprite and caches stay internal.
- The obf and PMTiles stores keep `index.json` (id and box) and `revs.json` (installed rev)
  beside the files. Packs keep `revs.json`. PMTiles stores also keep `dead.json` (7.3).

`MapViewModel.moveOfflineStorage` refuses during a download, an update or a drive, and when
the target lacks the data's size plus 64 MB. It closes the routing readers, the place packs and
the map's archive sources, copies with a length check per file, and deletes the source only
after every file copied. A failed copy removes the partial destination. MapLibre's database
moves in two steps (point MapLibre at a temporary folder, copy `mbgl-offline.db`, reopen at the
destination), because MapLibre's path change opens a new database and carries nothing over.

`adb shell setprop debug.vela.sdtest true` makes the shared-storage app folder stand in for a
card.

#### No signal off the route

When a reroute fails while the app is offline (`NavSession.offline`, mirrored from
`MapUiState.offline`), the banner stops saying "Rerouting…": it reads "No signal" under the
offline globe, and where the route is, "The route is 300 m to your left" (`NavState.backToRoute`,
`BackToRoute.of`: the nearest point of the route at most `BACK_TO_ROUTE_BEHIND_M` (500 m) behind
where the car left it, and its side from the car's course: ahead, right, behind, left, or "away"
with no course). Reroutes keep being asked in the background. It ends when the car is back on the
line (`BACK_ON_COURSE_HITS` fixes in a row), a route lands, the signal is back, or the drive ends:
`start()` and `stop()` clear it, so the next drive does not open on "No signal". Off the route,
with or without signal, the banner shows neither the old route's lanes nor its "Then" step.

#### The map along the route

`NavController.saveRouteStrip` saves the map along a drive's route when the drive starts, and
again for a new route at most every `STRIP_GAP_MS` (60 s), not while offline or in a replay
(`OfflineMaps.saveRouteStrip`). It is a MapLibre region on the route's line itself
(`OfflineGeometryRegionDefinition`, zooms `STRIP_MIN_Z` 11 to `STRIP_MAX_Z` 14, points kept
`STRIP_STEP_M` 50 m apart, the first `STRIP_MAX_M` 150 km), so the tiles the line crosses
come down: at zoom 14 about 2 km wide. Tiles already in the cache are not fetched again. One
strip at a time: when one is done every strip but the newest is deleted (`stripDone`,
`stripsToDelete`; MapLibre numbers regions in the order they are made), so tiles the two share
are not fetched again, and an older route's strip that finishes after a reroute's started deletes
itself, not the new route's. The region is marked in its
metadata (`routeStrip`), `OfflineMaps.list` leaves it out of the saved areas, and "Delete all
offline data" takes it with the rest. Not on a metered network with Data Saver on. Offline on
a drive, `pickBasemapArchive` keeps the streamed map, and so the strip's tiles, instead of
mounting a shallow downloaded basemap while the view is within `STRIP_COVER_M` (600 m) of the
strip (`OfflineMaps.stripCovers`): a shallow archive draws no streets that close. Setting
"Save the map along the route" (`OfflineMaps.routeStrip`, pref `route_strip`, on): off also
deletes the strip.

#### Deleting

- A region (`deleteRoutingGraph`): the routing file, the pack unless another installed piece
  uses it, the region's cells, its station table, the places and basemap archives of the same
  id, and any archive whose box center lies inside the box `routingRegionBox(id)` returns.
- A saved area: MapLibre removes the area's rows, then `OfflineMaps.packDatabase`
  (`OfflineManager.packDatabase`, a VACUUM) runs. MapLibre keeps saved areas and the browsing
  cache in one SQLite file, and a delete alone frees no bytes. Clear map cache packs too.
- "Delete all offline data" (`deleteAllOfflineData`, behind a confirm naming the total): every
  saved area, routing file, pack, places and basemap archive, building overlay, cell, the road
  features, the station tables, the UK fuel price file, the glyph pack and any legacy graph
  folder. It then sweeps the store folders for
  files no index reaches (keeping `index.json`, `revs.json`, `dead.json`), clears the browsing,
  place and Street View caches and packs the database. Voices and speech models stay.

Settings > Offline maps reports storage through `offlineStorageBreakdown`. The map figure
counts MapLibre's database, `overlays/`, `basemap/`, `glyphs/`, `roadfeatures/` and
`stations/`. "Offline places" counts `poipacks/` and `places/`.

### 7.2 Catalog and selection

#### Catalogs

| File | Rows | Bakes |
| --- | --- | --- |
| `tools/routing-regions.json` | Every Geofabrik country-level extract, US states, Canadian provinces, first-level sub-areas of the countries Geofabrik divides, and regions Vela cuts itself: `id`, `name`, `group`, `pbf_url`, optional `big`, `skip_obf` | obf, place packs, road features, basemap, maxspeed, grid cells |
| `tools/places-regions.json` | `id`, `name`, `bbox` (the OSM extract is matched by id in the routing catalog) | places |
| `tools/overlay-regions.json` | Groups `us`, `world`, `chunk`; rows carry `qkprefix` where relevant | building overlays |
| `tools/address-regions.json` | One row per OpenAddresses source | address overlays |

A dispatch takes region ids, a list of groups, or `all-sub` (every `<country>-sub` group). A
matrix holds at most 256 jobs, so catalog-wide bakes run as shards or group sets. `skip_obf`
marks a whole country or state that its sub-area rows replace: eleven are too large for the obf
bake, and Texas is offered in parts instead. The obf, basemap and cells bakes skip those rows.
After adding a catalog row, run `scripts/region-polys.py`.

#### A region cut from a bigger extract

A row's `pbf_url` is a Geofabrik URL or a cut:

```
"pbf_url": "cut:<parent id>:<polygon file>"
```

The parent is another row of `tools/routing-regions.json` with a downloadable `pbf_url`; a cut
of a cut is refused. The polygon is an osmium `.poly` file under `tools/region-cuts/`, named by
its path from the repository root. Every other field is as on any row.

`scripts/fetch-pbf.sh` makes the extract. It downloads the parent, runs
`osmium extract -p <polygon> --strategy smart --set-bounds` and deletes the parent.
`--strategy smart` keeps a way, a turn restriction's ways and a multipolygon that cross the
edge whole. `--set-bounds` writes the polygon's box into the header, which the obf, pack, road
feature, maxspeed and cell bakes publish as the region's `bbox` and
`tools/build-basemap-region.sh` passes to planetiler as `--bounds`. The places bake reads its
box from `tools/places-regions.json`, as for every region.

The basemap bake runs planetiler with `--transliterate=false` (issue #738): left on, it fills
`name:latin` with an ICU transliteration wherever OpenStreetMap has no Latin name, which for
Hebrew is a vowel-less skeleton a reader took for Turkish. The streamed tiles carry no such
name, so a street with no English name shows its local name online, and an archive baked after
2026-10-10 does the same; older archives keep the skeletons until their cycle rebakes them.

- Every bake reaches the extract through `fetch-pbf.sh`, so a cut needs no change in a bake
  script or a workflow's region selector. A download that bypasses the script fails on the
  `cut:` scheme.
- A job that bakes a cut needs osmium and jq. `basemap-tiles.yml` installs osmium for cut rows
  only; the other bake workflows install it for every row.
- `PBF_CACHE_DIR=<dir>` keeps the parent between cuts on one machine. `PBF_DATE=<YYMMDD>`
  takes Geofabrik's dated extract in place of `-latest` (`places-churn.yml`).
- `scripts/region-polys.py` reads a cut's polygon from the repository and writes it
  unsimplified.
- Neighboring cuts overlap, so a trip near a seam routes inside one part, and their outer edge
  is the parent's own polygon, so the parts together hold what the parent holds and a region's
  box claims no ground outside it.
- A cut's places archive covers its whole box, like any region's: the bake reads Overture by
  the box, and `PmtilesRegionStore.sourcesFor` picks an installed archive by its box. Only the
  OpenStreetMap rows in it stop at the polygon.

#### Texas in four parts

Geofabrik publishes no Texas sub-extracts. The catalog cuts four (group `texas-sub`), and the
whole-state row carries `skip_obf` and is left out of the places catalog, as California's is.

| Row | Name | Holds | Counties | Nodes | Extract |
| --- | --- | --- | --- | --- | --- |
| `texas-north` | North Texas | Dallas-Fort Worth, Wichita Falls | 31 | 31% | 213 MB |
| `texas-east` | East Texas and Gulf Coast | Houston, Beaumont, Tyler, College Station | 55 | 26% | 178 MB |
| `texas-south` | Central and South Texas | Austin, San Antonio, Waco, Corpus Christi, Laredo, the Rio Grande Valley | 75 | 31% | 204 MB |
| `texas-west` | West Texas and Panhandle | El Paso, Midland, Lubbock, Amarillo, Abilene | 93 | 14% | 85 MB |

Measured on the Texas extract of 2026-10-08: 95.2 M nodes, 690 MB. The parts are not equal
quarters because no seam cuts a metro area: the four core counties of Dallas-Fort Worth hold
21% of the state's nodes and everything west of the 100th meridian 13%.

- Every county is whole in one part. West ends at the 100th meridian, and at 99 W north of
  31.6 N, which puts Abilene's counties in it. North ends near 31.8 N and 96 W. East begins at
  the western lines of Freestone, Leon, Brazos, Grimes, Waller, Austin, Wharton and Matagorda
  counties.
- Each part reaches about 4.5 km past its seam, so the overlap bands are about 9 km wide.
- The outer edge is Geofabrik's Texas polygon, which holds the open Gulf down to 25.7 N. There
  the East and South seam runs due south from Matagorda Bay.
- The places bake reads a part's box, as it does for every region, so the seams keep each box
  off the other parts' cities: East's box ends east of Dallas and South's ends west of
  Houston. On Overture release 2026-09-23.1 the four boxes hold 2.06 M places, the four
  polygons 1.64 M, and the box of the whole state 2.42 M.
- Merged back, the four extracts hold every relation of the whole extract, all but 15 of its
  11.84 M ways and all but 160 of its 95.15 M nodes. What is missing lies on or outside the
  edge of Geofabrik's polygon.
- Baked for `texas-west` on a laptop: routing file 40 MB with the highway hierarchy (whole
  Texas is 216 MB, and its latest bake has none), place pack 24 MB zipped (252 MB), places
  99 MB (801 MB), road features 93 KB (1,093 KB), maxspeed 13 MB (66 MB).

In Settings, `regionTree` lists a split state's parts under United States with the other
states (`US_SPLIT_STATES`). The whole-state row is listed only where that file is installed,
so it can be updated and deleted there. Everyone else is offered the parts alone, and
Download all does not fetch the state twice.

#### The routing file bake

`scripts/build-obf-region.sh` indexes a roads-only extract (`bake_obf_filter`: highway ways,
ferry and shuttle-train routes, turn restrictions, route relations) with `VelaObfShim` at
`JAVA_HEAP` 12g, the most a 16 GB runner allows. It then adds the highway hierarchy
(`bake_obf_hh`, 4.5). A region where that step fails ships without it. The file is served raw,
so `sizeMb` equals `installedMb`.

Indexing holds every node of its input at once. A roads-only extract over `OBF_SPLIT_MB`
(250 MB) is cut into strips of at most that size across its longer side with
`osmium extract --strategy smart`, which keeps a road or turn restriction that crosses a cut
whole in both strips. Each strip is indexed alone and `BinaryInspector -c` joins them into one
file. `OBF_SPLIT=<n>` forces n strips and `OBF_OUT=<file>` keeps the result unpublished.
Delaware forced into 3 strips matched the unsplit file on the `ObfCellsProbeTest` trips in
distance, time and step count.

#### Which region covers a point

`RoutingRegion.covers` and `PmtilesRegionStore.Region.covers` test the region's boundary
polygon (`RegionPolys`, `assets/region_polys.json`) and fall back to the box for an id with no
polygon. A box wider than `WORLD_SPAN` (350 degrees) and shorter than `WORLD_BAND` (120
degrees) never covers by itself: it is an extract crossing the antimeridian. Among covering
regions the smallest box wins.

The polygon file is baked by `scripts/region-polys.py` from the Geofabrik `.poly` beside each
extract, simplified to about 5 km, and loaded once at app start. A cut region's polygon is its
own file, unsimplified, because the overlap between two cuts is narrower than the
simplification. Every region-for-a-point
decision goes through these two functions: downloads for the view, the streaming unions, the
routing offer, updates, the saved-area pack lookup, the road-features region and the Offline
settings row.

A region download pulls the places or basemap archive with the region's id (`archivesFor`).
Without one it pulls every archive whose box center lies inside the region, and without any of
those the smallest archive covering the region's center.

`RegionPick` decides which region a download is offered or started for: the smallest covering
region, unless a larger covering region is installed, which then answers as already
downloaded. A phone that holds a whole state is therefore not offered one of its parts. It
serves the area picker's plan and its "too large" line (`areaDownloadPlan`), the region that
comes with a saved area, the one-time routing offer, and the places and basemap archives of a
saved area. The low-zoom world basemap covers every point and never counts as installed
coverage.

#### Places layer

`PmtilesRegionStore.sourcesFor(center, manifestUrl, view)` uses installed archives only while
one of them holds the center. It then mounts every installed archive whose box touches the view,
minus any archive nested inside another mounted one, nearest to the center first, at most
`MAX_MOUNTED` (8). Two nested archives would draw the overlap twice. `Pick.rev` is the oldest
mounted rev. With the center outside every installed archive, the smallest manifest region
covering the center streams.

#### Basemap, online

Online the map always streams OpenFreeMap and `pickBasemapArchive` mounts no file. Mounting one
online reloaded the whole style at every edge of the downloaded data.

`offline/LocalBasemapTiles` is an interceptor in MapLibre's HTTP client
(`HttpRequestUtil.setOkHttpClient`, installed after `MapLibre.getInstance`). It answers a
request for an OpenFreeMap tile from an installed region file when the file is baked to
`FULL_MAP_ZOOM` (14) and the tile's four corners, padded by `EDGE_PAD_DEG` (0.05 degrees), lie
inside that region's polygon. The shipped polygons are simplified to about 5 km, which the pad
absorbs. Border tiles, shallow bakes and the world file stream.

#### Basemap, offline

Offline here is `offline || !isValidated()`: a network that never reached the internet counts
as offline. `BasemapTileStore.installedFor(center, mounted, corners, keepMounted = true)`
returns the first of:

1. The mounted archive, while its roads reach the center tile, one of the eight tiles around it
   or a viewport corner. When the center tile has none of its roads and another installed
   archive's box holds the center and its roads reach that tile, the smallest such archive
   instead: the region being looked at is drawn, not the one the view came from.
2. The smallest installed archive whose box holds the center or a corner and whose roads reach
   one of those tiles.
3. An archive in view that the probe could not read.
4. The world archive.

The probe is `PmtilesReader.hasRoads` at `COVERAGE_PROBE_Z` (12): whether the tile carries the
`transportation` layer. Tile presence cannot answer, because a bake emits tiles across its
whole box from planetiler's global base data. Definite answers are memoized per archive and
tile. The pick runs off the main thread on camera idle and after every download or delete.

- The world archive (`BasemapTileStore.WORLD_ID`, z0-7, about 11 MB) holds Natural Earth water,
  coastlines, boundaries and place labels and no roads. It is kept out of the candidate list
  and pulled once with the first basemap download (`ensureWorld`).
- A shallow archive (max zoom under `FULL_MAP_ZOOM`, read from byte 101 of the PMTiles v3
  header) is used only offline. The bake drops one zoom level when a region would pass the
  2 GiB release asset limit.
- The mounted archive is part of the style key, so a swap reloads the style. Swaps keep a floor
  of `BASEMAP_SWAP_COOLDOWN_MS` (2 s), and a newer camera idle cancels a pending pick.

#### Overlays

Building and address overlays stream from up to the three smallest covering regions, because
a neighbor's smaller box can cover a point its data does not reach. Installed building
overlays are always mounted, and when one of the three is installed the others are not
streamed. The maxspeed overlay is not mounted where an installed region or cell answers the
limit on the phone.

### 7.3 Freshness

A manifest row's `rev` is an integer that only grows. The obf, basemap, places and cells bakes
stamp the UTC bake date as `YYYYMMDD`. Place packs count up, one past the live manifest's rev
for that region, which is the `fromRev` their deltas key on. A road-features file or a station
table is downloaded again when the manifest's `updatedAt` differs from the stored stamp, and the
UK fuel price file when the manifest's `fileSha256` differs from the stored manifest's (5.8).

`MapViewModel.refreshRegionUpdates` lists each installed region's update kinds: `routing` (a
newer rev than the installed one), `places` and `map` (a newer archive whose box center lies
inside the region, or one the region should have and lacks). The row's Update button
(`updateRegion`) refreshes the pack when its rev is newer, then the places and basemap
archives, then the station table when it is missing or rebaked, then the routing file. A rebaked
station table alone offers no update. Routing files have no patches and download whole. "Update
all" under Update downloaded regions (`updateAllRegions`, shown with the count when any row
has one, issue #801) runs the same for every such region in turn, under one download card;
Cancel stops after the region in hand. An installed region's row ends with "updated <date>"
from the newest installed revision of its routing file or place pack (`regionInstalledRev`;
the catalog's revisions are yyyymmdd dates, anything else shows nothing).

#### Place pack deltas

`poipack_delta.py` writes, per table, the rows to delete and to insert (`del_<table>`,
`ins_<table>`, one SQL EXCEPT each). The bake publishes `<id>.delta.zip` and
`delta: {fromRev, url, sizeMb}` only when the delta is under half the full zip.
`PoiPackStore.applyDelta` runs when the installed rev equals `fromRev`. In one transaction it
deletes by full-row match (NULL-safe `IS`, through each table's index), inserts, and checks
every table's row count against the manifest's `counts` before committing. A delta that fails
falls back to the whole pack.

Tables: `poi(id, name, lat, lng, category, address, phone, website, hours)`,
`streetname(sid, street, street_norm)`, `addr(hn, sid, city, lat, lng)`,
`streetpt(sid, lat, lng)`; `PRAGMA user_version` is 2. `sid` is the SHA-1 of the normalized
street name truncated to a positive 63-bit integer, and a collision fails the build. A counter
would renumber millions of rows on a rebuild and make the delta as large as the pack.
`TABLE_COLUMNS` in `PoiPackStore`, `poipack_build.py` and `poipack_delta.py` must stay in step.

#### Archive patches

A week of edits moved 1.3% of Kentucky's tiles (3.2% of its bytes, a 4.4 MB patch against a
183 MB archive), so places and basemap rebakes publish patches. The producer
(`scripts/pmtiles-make-patch.py`) and the reference applier (`pmtiles-apply-patch.py`) share one
reader (`velapmtiles.py`). The phone's applier is `offline/PmtilesPatch` (magic `VELAPTCH`,
version 2).

- Format. The patch carries the new directory's tile ids, run lengths and tile lengths, plus
  one flag per entry: the tile rides in the patch, or the archive already holds it under that
  id. It names no offsets. The applier resolves entries against its own file and reads the
  tile-data offset from the archive's own header, so a patch applies to an archive that earlier
  patches or a compaction rearranged.
- Apply, in place. Append the changed tiles, append the rebuilt directory, sync, verify, then
  rewrite the 127-byte header last. An interrupted apply leaves the old archive intact, and the
  free space needed is the patch's size. The result is unclustered, which MapLibre reads and
  `pmtiles verify` rejects.
- Verify. The fingerprint is SHA-256 over sorted tile ids, run lengths and tile hashes
  (Android has no blake2b). It is computed against the new directory while the header still
  describes the old archive. A mismatch truncates the file back and the caller downloads the
  region whole.
- Publish (`places-overlays.yml`, `basemap-tiles.yml`). The bake diffs against the published
  archive, applies the patch to a copy and checks the fingerprint. It uploads
  `<places|basemap>-<id>.<fromRev>.vpatch` and adds `delta: {fromRev, url, sizeMb}` to the row
  only when that passes and the patch is under a third of the archive. A bake with the same rev
  as the published one makes no patch; the `rev` input overrides the date stamp. A rebake after
  a bake-script change usually fails the one-third test. `scripts/archive-churn.py`
  (`places-churn.yml`) measures the churn between two bakes of one script.
- Dead space. A patch leaves the replaced tiles behind, and `dead.json` holds those bytes per
  archive. Past a fifth of the file (`DEAD_LIMIT_DIVISOR` 5) `PmtilesCompact` rewrites the
  archive in tile-id order to a temporary file, checks its fingerprint against the original and
  swaps it in. The result is the published layout (header, directory, metadata, clustered tile
  data, no leaves) and needs room for a second copy. Past half the file in dead space
  `updateWithDelta` refuses the patch and the region downloads whole.
  `scripts/pmtiles-compact.py` is the same code: a patched 3.36 MB places archive compacted to
  3,259,268 bytes against 3,259,285 for a fresh download of that rev, same fingerprint (the
  17 bytes are the leaf directory a fresh bake writes).
  `adb shell setprop debug.vela.compact true` compacts after every patch. `PmtilesCompactTest`
  runs a fixture from `scripts/pmtiles-test-fixture.py` through the real producer and applier.

#### Automatic updates

`app.vela.ui.RegionUpdates`, pref `region_update_mode`: `off`, `wifi` (default) or `mobile`.
`wifi` means an unmetered network as the system reports it (`unmeteredNow`).

`maybeAutoPatch` runs `AUTO_PATCH_DELAY_MS` (1 min) after start, every `AUTO_PATCH_POLL_MS`
(3 h), and `AUTO_PATCH_NET_DELAY_MS` (15 s) after a validated network appears. It works at most
once per `AUTO_PATCH_EVERY_MS` (20 h; stamp `region_autopatch_at`, written only after a
manifest was read), never during a drive, and not while a region download, update or storage
move runs. It takes every installed places archive, basemap archive, place pack and routing
file whose manifest rev is newer than the installed one (a routing file only with a recorded
rev, as for its row's Update), and pulls installed grid cells with a newer rev again.
`AutoUpdate.step` decides each file:

- A published patch whose `fromRev` is the installed rev applies on any network the setting
  allows.
- With no such patch, or one that does not apply, the whole file downloads through the Update
  button's own path (`wholeArchive`, `downloadPoiPack`, `replaceRoutingFile`) over the installed
  copy, on an unmetered network only. On `mobile` over mobile data the file waits: the pass sets
  `region_autowhole_owed`, and the next pass on an unmetered network skips the 20 h gate.
- A whole download needs free space of `ROOM_FACTOR` (1.3) times the file's installed size in
  the storage folder, or it waits for a later pass.
- After a failed or canceled whole download of one rev, the next automatic try waits 1 day,
  then 2, then 4, then 7 days at most (`RETRY_FIRST_MS`, `RETRY_MAX_MS`, pref
  `region_autowhole_tries`). A newer rev starts over. A patch is never held.

Patches run first, then whole files one at a time under the region download card and its Cancel.
A tapped Update tries the patch first, then downloads the whole file over the installed copy.
Every attempt is recorded in the diagnostics ring (kind `delta`) and logcat `VelaDelta` with the
bytes and the reason for any fallback.

The progress card names the stage (`MapUiState.updateStage`): 0 a download with its percent;
1 an update being checked and written, indeterminate because neither the pack transaction nor
the fingerprint pass reports progress; 2 the whole file after an update that could not be
applied.

#### Manifest caches

`PmtilesRegionStore.manifest` runs on every camera idle. It caches a fetch for
`MANIFEST_TTL_MS` (1 h), so a long-lived process still sees a new rev, and a failed fetch for
`MISS_MEMO_MS` (10 min). `CellStore` caches both for 10 min. `RegionCatalog.manifest` keeps the
last obf catalog on disk, so the Offline maps page lists regions with no signal.

#### Bake schedule

The Actions token has 1,000 API requests an hour for the whole repository. Overlapping bakes
spend it and fail other workflows with HTTP 403, so the bakes have no crons of their own.
`bake-conductor.yml` (hourly at :05) runs `scripts/bake-conductor.py` over
`tools/bake-schedule.json`. Each hour it:

1. Settles the run it started last. Success marks the job fresh. Failed regions are retried
   alone (a dispatch with the job's `retryInput`, at most `maxRetries` 3 per cycle). A run whose
   only failure is a non-region job is rerun with `gh run rerun --failed`.
2. Publishes a staged manifest when its checks pass (below).
3. Starts at most one bake: a pending retry first, else the most overdue job. It starts nothing
   while a scheduled workflow is running or queued or with fewer than `reserve` (400) requests
   left, and does nothing at all under 60.

Its state is `state.json` on the `bake-conductor` release, and its run never fails. Cadences
(`everyHours`): a seventh of the places catalog every 24 h. Each of the seven slices is due 6.5 days
after its own last dispatch (`slices` in the state), today's UTC weekday first, then the longest
wait, so a day the conductor missed is caught up at the next free hour (`due_slice`). Place
packs, road features (and the station tables they carry), basemap and grid cells every 30 days;
routing files, buildings, addresses and maxspeed every 90 days. ALPR cameras keep their own weekly
cron, and UK fuel prices their own hourly one (5.8): that job fetches one small file and spends no API request while its source is
unchanged.

The routing bake merges into `obf-manifest-staging.json` (`staging=true`), which the app never
reads. `flip()` copies it over `obf-manifest.json` once all three routing jobs finished a clean
cycle (every region baked, retries included) and staging passes its checks: no live region
missing, no rev going backward, every row's file on the release, something newer. The old live
manifest is kept as `obf-manifest-previous.json`. A cycle that gave up with regions missing
does not flip until each of those regions has been baked since (`heal()`: the region's file on
the release is newer than the cycle's last attempt, which one region dispatched by hand does).
The record keeps the lost regions as `lost`.

Every bake gets its extract through `scripts/fetch-pbf.sh`: a plain download, then the
redirects walked one hop at a time with a trailing slash dropped from a file name, then the
region's dated files from the listings, newest first and then the one before it. Geofabrik keeps
them in a folder of their own, `<parent>/<region>/<region>-YYMMDD.osm.pbf`, linked by full URLs
(from 2026-11-19), or in older listings beside the `-latest` name, linked by name; both listings are
read. This survives a Geofabrik that redirects `-latest.osm.pbf` in a circle or to a path that
is not there. A `cut:` row's parent is downloaded the same way and the region cut out of it
(7.2).

A request with no answer (a reset connection, a timeout, HTTP 408, 429 or 5xx) is tried four
times, 10, 20 and 40 s apart plus up to 9 s at random, so jobs refused together do not retry
together. A 404 or a redirect loop fails at once, as the redirect walk needs. curl's own `--retry`
does not retry a refused connection, and `--retry-all-errors` would retry a 404. Every request
names the build in its User-Agent (`VelaMapsBake/1` and the repository's address) rather than
curl's default, so a server can tell it from a browser and reach the project.

Geofabrik refuses some of GitHub's runners outright: of 232 refused build jobs read (road features
2026-11-21 to 23, the other bakes 12-01 to 03), all ran on AWS and none on Azure, and a full shard
lost 13 to 17% of its jobs that way, each refused within a second. Another try from the same
address gets the same answer, so a refused connection (curl exit 7) is tried once more after 5 to
9 s and the job then fails. The conductor retries the failed regions as a fresh run, on other
runners, up to `maxRetries` times. A job that ended green without its region would let the cycle
count as clean, which is why the places bake fails a region whose extract will not download.

A run started by hand is not one the conductor settles, so its failed regions wait for their
job's next cycle. `PBF_GEOFABRIK=<base>` replaces Geofabrik's host, for a test.

### 7.4 Download discipline

- Every multi-megabyte download runs through `MapViewModel.downloadLaunch(label)`. The work
  runs on the app-lifetime `DownloadWork.scope` and the refcounted `dataSync` foreground service
  (`DownloadService`) keeps the process alive. `viewModelScope` is canceled when the task is
  swiped away. The area tile save is MapLibre's own download and holds the service directly.
- Every large download uses a client derived with `callTimeout(0)` and a 60 s read timeout
  (120 s for the Overpass address body). The shared client's 12 s call timeout aborts a large
  body and the error is swallowed. Manifest fetches stay on the shared client.
- A download lands in a temporary file beside the installed copy, is checked (PMTiles magic and
  more than 127 bytes, `SQLite format 3`, an obf over 1024 bytes) and only then replaces it, so a
  failed update keeps the old file. An archive is renamed over the old copy; an obf or a pack
  moves the old copy aside first and puts it back if the swap fails (`AtomicFiles.replace`).
- Every download can be canceled. Store functions take `active: () -> Boolean`, polled per
  chunk. The view model holds per-kind cancel flags, reset at each start, and a cancel is not
  reported as a failure. The area tile save cancels by detaching the observer, setting the
  region inactive and deleting the partial. Any UI that shows progress shows a cancel.
- Whole-parent downloads queue their pieces (`regionQueue`) and run one at a time. Cancel
  clears the queue.
- Sizes shown are installed sizes: the manifest's `installedMb`, else the download size for an
  obf and the zip times 2.35 for a pack, plus the region's places and basemap archives and its
  station table (`regionExtrasMb`). The row states that size, and Download starts at once.

#### Offline detection

`MapViewModel.observeConnectivity`, `core/net/NetHealth`.

- The offline flag latches only when the system has no usable network and none of Vela's own
  requests got a response within `NetHealth.FRESH_MS` (15 s), or one has failed to reach its
  host since. The check waits at least 3 s and until that window ends.
- Any HTTP response clears the flag at once (an interceptor first on the shared client and
  after the local-tile hook on MapLibre's).
- The system check uses the callback's last default network when `getActiveNetwork()` returns
  null, which Android does for an app whose access is blocked (backgrounding, doze, standby).
  `onBlockedStatusChanged` and every activity resume re-check.
- Tapping the offline marker calls `recheckConnectivity`: `reportNetworkConnectivity`, one HEAD
  to the calibration host (no Google contact), then a status line.

### 7.5 Offline basemap rules

Each rule prevents a blank map.

1. `withLocalBasemap` (`OfflineStyleJson.mount`) removes the `openmaptiles` source from the
   style JSON and points its layers at `vela-basemap`. The archive is added under that id after
   the style loads, and the layers are re-attached. A source declared in the JSON or handed to
   the style builder never gets past the z0 tile.
2. A labeled tile completes only once every glyph range and the sprite resolve, and with no
   signal a remote host never answers. Both are served from `file://`: glyphs from the pack in
   `glyphs/` (`GlyphPackStore`, `PACK_VERSION` 2; an older pack is replaced once per run on an
   unmetered validated network), the sprite from `filesDir/sprites/`, copied from the APK. The
   new pack is unzipped to `glyphs.new` beside the old one and swapped in by rename, with the
   old pack moved to `glyphs.old` first and put back if the swap fails: a rename from the
   cache folder fails when the maps are on the card.
3. A process that starts offline on the remote style leaves the engine's shared glyph and
   sprite managers with requests that never answer, for every later style. The archive is
   therefore picked before the first style load (`refreshBasemapArchive(seed)` at init). The car
   map picks its file before it loads its first style, live map or snapshotter.
4. Every helper that reads the basemap source goes through `basemapSrc(style)`, or the offline
   map comes up light and bare.
5. The car map cannot follow rule 1. A `MapSnapshotter` cannot remove or re-add a layer, and it
   adds a style builder's sources from its style-loaded callback, which for a JSON style runs
   inside its constructor, before the native object is attached, so the add throws (MapLibre
   13.6.1). The car keeps `openmaptiles` and turns it into a plain tile template,
   `https://vela-basemap.invalid/<file key>/<installed set>/{z}/{x}/{y}.pbf`
   (`OfflineStyleJson.fromFiles`, `LocalBasemapTiles.fileTiles`), and `LocalBasemapTiles`
   answers every request to it on the phone: the full-depth region whose boundary holds the
   tile, else the file picked for the view, else the world file, else an empty 204. The keys are
   hashes, so no region name reaches the engine's logs, and the installed-set part changes with
   any download or delete, so the engine's cache never serves a tile from an older file. Every
   other source (Natural Earth's shaded relief, the traffic raster) is dropped with its layers: a
   snapshot fails whole when one resource fails. Without the glyph pack the labels are dropped
   too, and without the sprite copy the sprite. The live car map is a `MapView` and could mount
   the file as rule 1 does; it loads the same rewritten style, so both paths draw the same map.
6. MapLibre holds every HTTP request, with no timeout, while its connectivity receiver (started
   by the phone's map view and by the live car map's) says there is no network. The car's file tiles are HTTP requests, so
   while the car draws from the files it calls `MapLibre.setConnected(true)`, and
   `setConnected(null)` when it streams again, loses its surface or stops. Meanwhile the phone
   map's remote requests fail and retry instead of waiting, as on a network with no internet.

### 7.6 Grid-cell downloads

A catalog region is also published as grid cells, so the area picker can download the part of
a region a frame touches. The bake is 7.6.1 to 7.6.4, the app side 7.6.5.

#### 7.6.1 Grid

Cells are the tiles of one global grid at `STEP` degrees (`cells_grid.py`, 0.5 by default),
each clipped to the region's header box (clamped by `clamp-bbox.py`). Each ring of the region
polygon is clipped to the tile, and a tile where every clipped ring has zero area is not a
cell: it touches the region only at an edge or a corner, or sits in a bay of a concave polygon,
where clipping leaves a flat outline. Only rings with area go into the cell's cutline. Without
a polygon the tile's box is the cell. A cell with no road and no pack row is dropped.

The key is the tile's SW corner, fixed width: `[ns]DD.D[ew]DDD.D`, for example `n38.5w075.5`.
The cell id is `<region>.<key>` (`delaware.n38.5w075.5`); region ids hold no dot, so the first
dot splits them.

A release holds 1000 assets, the zips plus the fragment. A re-bake starts at the step of the
cells already on the region's release (the largest cell side in its fragment), because a new
step renames every cell: phones keep the old cells, which the manifest no longer lists and which
never update, and the release would hold both sets. A new region starts at 0.5 degrees, and
`CELL_STEP` overrides both. A region with more than `MAX_CELLS` (999) cells is regridded at
double the step until it fits; past 8 degrees the bake fails. A published region whose step
changes ends its bake with a warning. The app never assumes a cell size: every cell carries its
box.

#### 7.6.2 Bake

`scripts/build-cells-region.sh <region> [local.pbf]`. Shared steps are in `scripts/bake-lib.sh`,
which the obf and pack bakes also source.

1. The extract is cut to the union of the obf and pack tag filters (`BAKE_OBF_EXPR`,
   `BAKE_PACK_EXPR`). `osmium extract -s complete_ways` then writes `CELLS_BATCH` (4) cells per
   pass. A way crossing a cell edge is whole in both cells. osmium's id sets take about 2 GB
   per dense cell (Northern California: one dense cell peaks at 3.7 GB, five at 11.8 GB), so
   4 per pass fits a 16 GB runner.
2. Per cell, `CELL_JOBS` at a time (default 2, CI 3): the routing obf (`bake_obf_filter` and
   `VelaObfShim`, heap `CELL_HEAP`, default 3g, CI 4g; skipped with no highway way) and the
   place pack (`bake_pack_filter` and `poipack_build.py`; skipped with no POI, address or
   street-point row).
3. The places slice is `pmtiles extract --region` of the region's places archive, with the
   region polygon from `app/src/main/assets/region_polys.json` clipped to the cell. The places
   archive is baked by box, so a box cut would put the neighbor's places into border cells. A
   region with no polygon is cut by the cell box. Low-zoom tiles overlap cells, so slices
   repeat some tiles.
4. `<cell-id>.zip` holds `<cell-id>.obf`, `<cell-id>.db` and `places-<cell-id>.pmtiles`, each
   only when present. The obf and PMTiles entries are stored, the pack deflated.

#### 7.6.3 Hosting and manifest

One release per region, tag `cells-<region>`, holds the zips and the fragment
`cells-<region>.json`. It is created with `--target` the repository's root commit
(`CELLS_RELEASE_TARGET` in `scripts/bake-lib.sh`). GitHub sorts releases by the target commit's
date and Obtainium reads only the first 100, so hundreds of data releases created on HEAD
would push the app's releases off that page. `ci.yml`, `promote-stable.yml` and
`fdroid-repo.yml` read the whole list through `scripts/app-releases.sh` (GraphQL, three fields a
release; the REST listing carries every asset and a page of 100 takes 9 s). `cells-manifest.json` on the `grid-cells` release indexes every region:

```json
{ "version": 1,
  "regions": [ { "id": "delaware", "name": "Delaware (state)", "rev": 20260927,
                 "cells": [ { "id": "delaware.n38.5w075.5", "bbox": [38.5, -75.5, 39.0, -75.0],
                              "url": ".../releases/download/cells-delaware/delaware.n38.5w075.5.zip",
                              "sizeMb": 10.81, "installedMb": 15.94, "rev": 20260927,
                              "parts": ["obf", "pack", "places"] } ] } ] }
```

`bbox` is `[S,W,N,E]` of the clipped cell. `sizeMb` is the zip and `installedMb` the unpacked
parts, decimal MB rounded up to 0.01. `rev` is the bake date, and a region's `rev` is its
newest cell's. `parts` names what the zip holds (`obf`, `pack`, `places`); without it the app
assumes all three. The fragment has the shape of a region row.

`scripts/merge-cells-manifest.sh [fragments-dir]` derives the manifest from the releases (7.1)
through one paginated release listing. Per `cells-*` release it takes the fragment's rows,
narrowed to cells whose zip is on the release, with `sizeMb` from the listing. A zip with no
fragment row gets its box from its key, as a 0.5 degree cell, and its rev from its upload date.
The run's own fragments win for their regions. The upload retries five times, 5 to 19 s apart,
and the merge lists the releases again and rebuilds, up to three passes, when an asset landed
meanwhile. `DRY_RUN=1` writes the manifest locally.

#### 7.6.4 Upload and workflow

Zips go up 100 per `gh release upload` call and the fragment last, so the merge never lists a
cell whose zip is missing. One request per asset bounds a catalog-wide bake at about a thousand
cells an hour.

- `rate_wait` stops at `RATE_RESERVE` (200) requests left and waits for the reset, up to an
  hour. The reserve is for the repository's other workflows.
- An upload refused for the rate limit backs off 5, 10, 20, then 30 minutes a try
  (`RATE_BACKOFF`, eight tries). The release's view and create go through the same backoff
  (`ensure_release`), because a refused view reads as "no release" and the create then fails.
- Other workflows' GitHub calls go through `scripts/gh-retry.sh` (`gh_retry`: 60 s doubling to
  15 min, `GH_RETRY_TRIES` 6).

`grid-cells.yml` is dispatch only and bakes four regions at a time. Inputs: `regions`, `group`
(or `all-sub`), `all`, and `shard` a or b. An empty selection bakes nothing, and `skip_obf` rows
are skipped. The merge job has no concurrency group.

`ObfRouteEngine` hands the router every installed file whose box intersects the trip's padded
box, so a trip over several cell files routes like one over the region file.
`ObfCellsProbeTest` (`-DvelaCells=<dir with cells/ and whole/>`) checks four Delaware trips
across cell edges: the distance is within 2% of the whole-region file's.

#### 7.6.5 App side

`offline/CellStore` reads the manifest (`BuildConfig.CELLS_MANIFEST_URL`, override
`-PcellsManifestUrl`) and installs cells. A cell's parts go into the stores a region download
fills, under the cell's id: `ObfStore.installFile`, `PoiPackStore.installFile` (SQLite magic
check) and `PmtilesRegionStore.installFile` (PMTiles magic check). Routing, offline search and
the places layer (`sourcesFor`, 7.2) therefore read a cell with no cell-specific code.
`cells/index.json` lists the installed cells (id, region, name, box, rev, installed MB) so the
Downloaded group can show and delete them per region.

`areaDownloadPlan` fills `AreaPlan.cells` with the region's cells whose box intersects the
frame and are not installed, and `cellsMb` with their `installedMb` sum. Both are empty where
the whole region is installed or the region has no cells. The card shows a cells checkbox above
the whole-region one. The two exclude each other and cells are the default. Unticking cells
leaves both off: the whole region is ticked by hand. The whole-region line gives the region the
size the routing offer and Offline maps give it (`AreaPlan.withRegion`, `regionInstalledMb`) and,
apart, the building overlay that choice also pulls when it is not on the phone
(`regionOutlinesMb`, `settings_area_confirm_region_outlines`), so the card and the routing offer
give a region the same size.

`downloadPickedArea(withCells = true)` runs `downloadCells`: one cell at a time under the region
download card (`routingDownloadingId` = `CELLS_DOWNLOAD_ID`, name "<region>, part k of n"),
canceled by the card's Cancel. A canceled or failed cell leaves the earlier ones installed and
the status says so (`mapvm_cells_incomplete`). The zip streams through `ZipInputStream`. Each
entry is staged in `cells/<id>.tmp/` and handed to its store. A part that fails to install is
dropped, and the cell is listed when at least one part landed, so it can always be deleted.
Progress is the zip's bytes.

When a region download completes with its pack and places archive, the region's installed
cells are deleted. Otherwise offline search answers from the cell pack and the region pack and
lists every place twice. The files must be on the phone (`regionPlacesInstalled`): the download
steps also report success when nothing is published for the region, when its pack is a large
shared one that does not ride along, and when a manifest cannot be read.

`deleteCellRegion(regionId)` removes every cell of the region from all three stores.
`deleteRoutingGraph(id)` and "Delete all offline data" remove cells too (7.1a).

`refreshRegionUpdates` compares every installed cell's rev with the manifest's (`newerCells`)
into `MapUiState.cellUpdates`. The Downloaded row says how many pieces have a newer version and
its Update pulls them again whole (`updateCells`). `maybeAutoPatch` does the same under the
update setting (7.3).

---

## 8. Transit

Google plus Transitous (MOTIS over GTFS and GTFS-Realtime, `core/data/transit/Transitous.kt`).
The Transitous address, an off switch and the dials named below are in the remote settings
(11, Community services); each dial named here is clamped there.

| Piece | Source |
| --- | --- |
| Departure boards | Transitous: every route at a stop, realtime lateness, agency colors. Google's place page, which embeds as little as one route at a hub, is the fallback. A realtime time more than `Transitous.EARLY_DOUBT_S` (180 s) before its timetable time is replaced by the timetable time and loses its realtime mark (`trustLive`), on boards, trip stop lists and planned legs: a vehicle waiting to start its run is predicted as already on its way. |
| Stop icons | Transitous positions from z15 (`transitStopsMinZoom`, 15 to 18); OSM basemap icons without coverage, and the basemap's rail and subway stations from z13. A tapped icon opens its board by stop id. The box is asked through `ViewFetch` (bike-share stations below), so a request that is out lands before the next view is asked. |
| Route stop list | The run's own stops (`/trip` by the tapped run); the Google itinerary as fallback, its ride of the tapped line only (`BoardRide.pick`: the board label equals the line's name or its first token, nearest boarding wins). No ride of that line shows no list ("Route details unavailable"). |
| Directions | Google's page, for traffic-aware times; `Transitous.plan` when Google is off, answers nothing, or answers with walking only. After a walk-only answer the planner's itineraries that ride something are listed first and Google's walk last (`TransitOrder.ridesBeforeWalk`); Google's feed misses lines the open feeds carry (Niš's suburban lines). |
| Bike-share stations | Transitous `/api/v1/rentals` from z15, behind the "Bike share" layer, off by default. A tapped station opens a sheet with its counts. |
| Bike-share trips | Transitous `/api/v1/plan` with `RENTAL`, on the Bike tab above the bike routes, behind its "Bike share" chip, off by default. |

A clock time in Google's itinerary is a tuple `[epochSec, "Area/City", text, utcOffsetSec]`. It is
shown at Google's offset, and at the zone's rules only when the tuple has no offset
(`TransitParser.clock`): a phone without time zone updates keeps a zone's old rules, and a region
that changed its daylight time showed every time an hour off. Transitous gives a time in UTC and
the stop's zone name, so its boards follow the phone's rules for that zone.

#### Lines on the map

"Highlight transit lines" draws a plain highlight from the basemap's `transportation` layer
(class `rail` one color, class `transit` another) and above it each line's own color from
`/api/experimental/map/routes` (`Transitous.linesInBox`). The plain highlight hides for a kind
(metro, train) while colored lines of that kind are in view. Both hide while a non-transit route
is on screen (`nonTransitRouteUp` in `MapSurface`): orange and red lines read as traffic.

- The endpoint has no mode parameter and answers one polyline per pair of consecutive stops. The
  phone drops buses, coaches and boats, cuts a shape at every gap over `CHORD_SPLIT_M` (4 km; a
  subway bridge is one hop of 2 to 2.5 km) and thins what it keeps to 4 m. An unreadable reply
  is "no lines".
- A run whose points average over `CHORD_MAX_M` (700 m) apart is dropped as a chord when it is a
  train's, or a metro's whose routes all report `pathSource` `NONE` (no path, a straight line
  from stop to stop). Any other metro run is kept at any spacing: straight track between two
  stations is two points, and a dropped stretch is a hole, because the plain highlight is hidden
  for the whole kind. Five New York cells: the spacing test would drop 46 of 380 metro runs,
  39 of 434 km, each 700 to 1,450 m long and 44 of them two points.
- The request's `zoom` is 8 (long-distance and regional rail) under `TRANSIT_LINES_METRO_ZOOM`
  (10.5), 12 from there. Nothing is asked under `TRANSIT_LINES_MIN_ZOOM` (8) or during a drive.
  On a constrained link nothing is asked either, and the cells kept on the phone are drawn.
- Lines come per grid cell: `TRANSIT_LINE_CELL_METRO_DEG` (0.05) at subway level,
  `TRANSIT_LINE_CELL_RAIL_DEG` (0.5) for rail only. A view padded by a quarter takes at most
  `TRANSIT_LINE_CELLS_PER_VIEW` (24, dial `transitLineCells`, 4 to 48), nearest first, three at
  a time (`transitLineConcurrency`, 1 to 6), each drawn as it lands;
  `TRANSIT_LINE_CELLS_KEPT` (96) stay in an LRU. A line returned by two cells draws once. Pixel
  4a over Midtown Manhattan: a four-step zoom-out takes 19 cells in 4.5 s.
- Every fetched cell is kept on the phone (`TransitLineCache`, `files/transit_lines/`, one JSON
  file a cell, lines as encoded polylines at 6 decimals). A cell kept there is drawn before any
  request, so a view seen before has its colors at once and with no connection. It is fetched
  again when it is over `FRESH_MS` (7 days) old and stays on the map meanwhile. The folder holds
  at most `MAX_CELLS` (300) files and `MAX_BYTES` (32 MB), oldest fetch first out. A subway
  level cell of Manhattan is 130 to 160 KB and reads in under 10 ms; fetching it is 2 to 4 MB
  of JSON. Pixel 4a, upper Manhattan: 6.5 s for a first look at four cells, 41 ms for six cells
  after a restart in airplane mode. The memory copy is the one the file gives back, so a stretch
  shared by a fetched cell and a kept one still draws once.
- Lines sharing a stretch draw as side-by-side strands, one per color, at most 4.
- Metro stretches carry their lines' letters (`MapLine.labels`: route `shortName` and color) from
  z13 on `TRANSIT_LABELS_LAYER`, below the business icons: "6X" folded into "6", numbers before
  letters, at most six.
- A stretch gets one pill per line color, filled with it and rimmed in the map's land color
  (`ensureTransitPill`), in both themes. Letters sit two spaces apart in black or white by
  contrast (`transitInk`: WCAG ratio, white favored 1.6x). Several colors split the stretch
  equally, a pill at the middle of each part (`lineSlice`).
- Settings (`TransitLayer`): lines metro / trains, stop icons bus / metro / train, all on by
  default. A stop's kinds come from its Transitous `modes`.

#### Stops and boards

- Boards refresh every 30 s while the sheet is open, from the icon the board opened with
  (`Transitous.boardFor` on the same `MapStop`), so a refreshed board keeps every line it had.
  Google-fallback boards are one-shot: a refresh there is a whole page load.
- A board row's pill takes the feed's `routeColor` and `routeTextColor`. A line with no color
  takes one from `transitLineColors` (`LineColors.pick`), keyed by the reply's `agencyName`, then
  the route short or long name, or `*` for the agency's other lines. The value is `rrggbb` or
  `rrggbb/rrggbb` (fill, then text). With no text color the text is black or white, whichever has
  the higher WCAG contrast (`LineColors.textOn`); the Bakerloo is given white, as on TfL's signs,
  where the two are nearly tied. The compiled table
  (`Calibration.DEFAULT_TRANSIT_LINE_COLORS`) holds the RGB values of TfL's color standard, Issue
  11 (August 2026): the UK feed Transitous serves for London has no color for the Underground
  (`London Underground (TfL)`), the DLR (`London Docklands Light Railway - TfL`), Tramlink
  (`London Tramlink`) or the cable car (`IFS Cloud Cable Car`). The Overground and the Elizabeth
  line come from the national rail feed with colors of their own, which win; the table has
  theirs in case the feed drops them. A Central or Circle line of another agency keeps the theme
  color. The same rule colors a run's stop list (`/trip`) and the planner's legs. The colored
  lines on the map are not covered: `map/routes` names no agency.
- One rule makes the map's icons, and every board path uses it (`Transitous.stopIcons`). Two
  stops of a `map/stops` reply are one icon when any of these holds, and groups chain:
  - they are children of one parent station (a multi-bay center);
  - they are within `COLOCATED_M` (3 m), whatever their names: one corner in several feeds, or a
    station complex's several parents. Midtown Manhattan: 78 icons become 55;
  - they share a `Transitous.stopKey` within `PAIR_MERGE_M` (160 m), and both or neither are
    metro or rail stops, because US GTFS names both curbs alike and has no direction field. A
    tram stop pairs with the bus stop of its name. Direction-suffixed names never merge by this
    link;
  - both are stations (a metro or train mode, `Transitous.isStation`) and share a
    `Transitous.stationKey` within `STATION_MERGE_M` (160 m): one station in feeds that share no
    ids. London's national
    rail feed has Highbury & Islington (Overground, Great Northern) and the bus open data feed
    (BODS) has its Underground station (Victoria line) 77 m away; Stratford is national rail, DLR
    and Underground stops, the farthest DLR platform 145 m from the national rail stop. 160 m
    stays under the 168 m between Hammersmith's two stations, both in one feed (2026-12-08). New
    York's subway and PATH stations "World Trade Center", 182 m apart, stay two icons, as they are
    two pins on Google Maps; São Paulo's "Luz", the metro and the regional railway stop 191 m away
    in one feed, are two;
  - both are stations of different feeds within `CODE_MERGE_M` (300 m) that carry one station
    code (`Transitous.stationCodes`, below). Codes are read before any name test;
  - both are stations of different feeds within `STATION_MERGE_M` whose names nest
    (`Transitous.namesNest`), and no feed has a station stop in both groups (dial
    `stationNameMatch`, on). Pairs are taken nearest first, so a group takes its nearest such
    station in each other feed, and this link never puts two stations of one feed in one icon. A
    name that joins two places with "/", "&", "@" or "at" outside a parenthesis
    (`Transitous.cornerName`) takes no such link: it names a street stop at a corner, such as
    Melbourne's tram stop "Flinders Street Station/Swanston St #13" 26 m from the station, or
    Zurich's "Zürich, Bahnhofplatz/HB";
  - a group whose station stops are all intercity stops (`Transitous.intercityOnly`: long
    distance, high speed or night trains, perhaps with coaches or buses) joins the station of
    another feed nearest to it within `ACROSS_FEEDS_M`, when no station of another feed there
    shares a word of its names (dial `stationNameMatch`). The station it joins has no corner name
    and is not such a group itself. This is the stop that Amtrak, VIA Rail or SNCF names for its
    city or in its own language.
- A stop's feed (`Transitous.feedOf`) is the dataset tag MOTIS puts before the first underscore
  of every stop id: `gb-national-rail_9100LIVST1`, `gb-dft-bods_9400ZZLULVT1`. In 34 boxes around
  big stations in London, New York, San Francisco, Paris, Berlin, Vienna and Tokyo (2026-12-09,
  5,408 stops), and in 49 more in 32 cities on four continents (2026-12-09, 6,484 stops), every id
  had one and every parent id carried its stop's tag. An id with no tag takes no code, nesting or
  city link.
- Inside one feed only an equal key joins two stations. The MTA lists each line group of a
  complex as its own parent under one name (Canal St and Times Sq-42 St four each, 14 St-Union Sq
  three), so a feed's parents do not mark its stations apart; the key also makes Rector St's two
  stations, 50 m apart with no transfer between them, one icon, as it does Chicago's "Monroe
  (Red)" and "Monroe (Blue)", 140 m apart.
- `Transitous.stationCodes` reads the codes in a stop's id and its parent's id, after the feed
  tag:
  - a UIC station number, seven digits (two for the country, five for the station), alone or
    inside a longer id, leading zeros dropped: `8101003`, `Parent8101003`, `S8814001`,
    `INTL-8503000`, `1:008020347` (MÁV), `000008600626` (Rejseplanen, DELFI), `007171801` (Ouigo);
  - the nine digits Trenitalia and Trafiklab write, the country, "00", then the station:
    `800020347` is 8020347, `860000626` is 8600626;
  - SNCF's eight digits after "OCE", the UIC number and a check digit (`StopArea:OCE87271007`);
  - a DHID stop place, the German and Austrian stop id that DELFI, VBB and the Austrian feeds
    share, with a "P" before a parent's: `de:09162:100:5:7` and `Pat:49:1349`. The nine-digit
    place number inside `de:11000:900003200` is no UIC number.

  Codes that no other feed's ids carry are not read: Amtrak's three letters (`BOS`, `PHL`), VIA
  Rail's numbers, Renfe's and Trenitalia's five digits (`71801`, `01700`), CZPTT's `CZ:57076`,
  Swiss SLOIDs. Feeds whose own stop ids are seven digits (OpenOV, Transport for NSW, TMB's
  parents) read as codes too, and two feeds share such an id only for one stop. A code never
  keeps two stops apart, since one station carries several: München Hbf is 8000261, 8020347 and
  its wing's 8069685, and DELFI numbers foreign stations its own way (Paris Nord is 8700014
  there, 8727100 elsewhere). In the 83 boxes, 73 pairs of station stops of different feeds shared
  a UIC number, at most 281 m apart (Prague's main station in MÁV's feed, 184 m to 281 m from the
  others); stops of one DHID are up to 476 m apart at Vienna's main station, which shorter links
  chain. The code link joins Sweden's "Köpenhamn H" and "Köpenhamn Nörreport" to the Danish
  feed's "København H" (65 m) and "Nørreport St." (123 m). With the dial off it also holds Paris
  Nord's Belgian stop, the night train's "Bruxelles-Midi - Brussel-Zuid", Trenitalia's "MUENCHEN
  HBF" and Rejseplanen's "Stockholm C" in their stations, which the names join with the dial on.
- Names nest when the shorter name's words are all among the other's, one of them is not a
  generic word (`GENERIC_WORDS`: central, main, airport, hauptbahnhof, gare, hlavní, nádraží, the
  street types, articles, a single letter), and the longer name adds no word or one that is not a
  street type (`STREET_TYPES`). Chicago's Metra terminal "LaSalle Street" and the CTA's Blue Line
  station "LaSalle", 100 m apart, are two stations named for one street, and Google shows two.
  `Transitous.looseWords` folds a name as `stopKey` does, drops apostrophes, a platform suffix, a
  leading "Gare du", "Gare de" or "Gare d'" (French for the station of a place), a French "l'" or
  "d'" before a word elsewhere ("Paris Gare de l'Est" has "est"), the station and
  direction words and "estació", "estación" and "estação", then any parenthesis or bracket that
  ends the name. It reads "Hbf", "Int", "Intl", "nádr." and "Centralstation", a last "C" after
  another word as "central" ("Stockholm C"), "ae", "oe" and "ue" as the bare vowel and "ø" and
  "æ" as "o" and "a" ("MUENCHEN" and "München", "Koebenhavn" and "København"). The national rail
  feed's "London Liverpool Street", "London Paddington", "London Euston", "London Victoria" and
  the like join the Underground's stations 50 m, 59 m, 22 m and 135 m away; "Shepherds Bush"
  joins "Shepherd's Bush (Central) Underground Station" 87 m away; "Bond Street (Elizabeth line)"
  joins the Underground's Bond Street 54 m away; Muni's "Metro Embarcadero Station" joins
  "Embarcadero BART" 12 m away; Paris's Gare du Nord, five spellings in eight feeds, is one icon,
  the regional feed's stop area 156 m from the national rail stop. Stations that stay apart:
  "King's Cross St. Pancras" and "London Kings Cross" (27 m), whose names do not nest;
  Paddington's Hammersmith & City platforms, 290 m away; Shepherd's Bush Market, 608 m away; San
  Francisco's cable car stop "Powell St & Market St", 28 m from Powell, which both feeds already
  list beside Powell; Hammersmith's and Edgware Road's two stations each, one feed's.
- Around 49 stations in 32 cities (2026-12-09) the nesting link joins: Barcelona's metro "Sants
  Estació" and Renfe's "Barcelona-Sants" (53 m), which then takes SNCF's "Barcelone-Sants";
  Brussels' metro and tram "Gare du Midi" and the railway's "Bruxelles-Midi" (130 m), and the
  Dutch "Brussel-Zuid" through the night train's "Bruxelles-Midi - Brussel-Zuid"; Paris's "Gare de
  l'Est" and "Paris Est" (61 m); "Stockholm Central" and "Stockholm Centralstation" (within 51 m);
  Toronto's GO "Union Station GO" and the TTC's Union (82 m); Union Station in the District of
  Columbia (Amtrak, Metro, VRE) and in Los Angeles (Metro, Metrolink); Roma Termini; Milano
  Repubblica; Barcelona's Catalunya and Passeig de Gràcia; Japan's national rail feed and the
  Tokyo rail feed's romanized names.
- The city link joins Amtrak's "Boston" to South Station (12 m) and its other "Boston" to North
  Station (101 m), Amtrak's "Philadelphia" to SEPTA's "Gray 30th St Station" (129 m), Amtrak's "Los
  Angeles" to Union Station's Metro platform (187 m), Amtrak's and VIA's "Toronto" to Union
  Station's GO stop (29 m), and SNCF's "Munich" to München Hbf (23 m). Google shows South Station,
  30th Street (Amtrak and SEPTA) and Toronto's Union as one pin each. "London Kings Cross", even
  listed with its long-distance platforms alone, stays apart from the Underground's "King's Cross
  St. Pancras" 27 m away, whose name shares "Kings Cross".
- Over the 83 boxes (2026-12-09), the code and city links and the street-type test join
  Toronto, Boston's two stations, Philadelphia, Los Angeles, Munich and the two in Copenhagen,
  and split LaSalle. Google Maps draws South Station, 30th Street and Union Station in Toronto
  as one pin each, and LaSalle Street and LaSalle as two.
  Stations that stay two or more icons, and why: a station wider than the links reach (São
  Paulo's Luz in one feed, 191 m; MARC at the District of Columbia's Union Station, whose name
  nests in the others' 182 m away; Toronto's UP Express, 221 m from the nearest platform); a name
  with the local word for station, which the key keeps ("서울역" against Korail's "서울" at Seoul
  Station, 171 m to 278 m; Taipei's metro "台北車站" in the same feed as the railway's "台北",
  158 m); a metro station that a city feed lists beside its railway stop under the generic name
  alone ("Hauptbahnhof (U, Tram)" in Munich, "Hlavní nádraží" in Prague); a feed that lists a
  station twice under two names (Renfe's "Madrid-Atocha Cercanías" and "Madrid-Puerta de Atocha",
  121 m apart, so neither joins the other's group); two railways whose names do not nest (New
  Jersey Transit's "30TH ST. PHL.", 153 m from Amtrak's stop at Philadelphia's 30th Street).
  Google draws the TTC's subway and streetcar stops at Toronto's Union as pins of their own;
  Vela has them in the station's icon. Japan's national rail feed puts Hankyu's and Hanshin's
  "大阪梅田" at one point, so the 3 m link makes the two stations one icon.
- A bus stop never takes the station links or the same-name link to a station, so one named for
  a station ("Highbury & Islington Station", or Shepherd's Bush's "Shepherd's Bush (Central Line)",
  the name of one of the station's own platforms) keeps its own icon (issue #999).
- A stop with no modes has nothing calling at it, such as an entrance or a generic node (GTFS
  location types 2 and 3). It is left out and links nothing, so a station's entrances can neither
  draw icons nor chain two stations. In `map/stops` replies over five London boxes (Highbury,
  Stratford, Stratford International, Shepherd's Bush to Hammersmith, Edgware Road to Bond
  Street) and Vienna's main station (2026-12-08, 331 stops) every stop had modes and the vertex
  type `TRANSIT`, and no parent station was listed as a stop. Over 49 boxes in 32 cities
  (2026-12-09, 6,484 stops) no stop lacked modes and no station stop was named for an exit or an
  entrance. Stops named for one are bus stops ("Admiralty - MTR Exit B", "Dhoby Ghaut Stn Exit
  B", Tokyo's "新宿駅西口"), and each keeps its own icon. A reply with no modes at all keeps every
  stop.
- An icon sits at its stops' mean position and carries every mode of every stop in it. Its board
  asks for each stop's parent id, or its own id without one, the most used first, at most
  `BOARD_MAX_IDS` (8), fetched in parallel; the `(route, headsign)` rows keep the directions apart.
  A station shows the name most of its station stops carry, the shortest on a tie, without a
  platform suffix or a direction (`Transitous.stationLabel`: "King Station - Northbound Platform"
  shows "King Station"). An intercity stop whose name shares no word with the icon's local and
  regional station stops does not count, so Amtrak's "Philadelphia" with SEPTA's stop shows "Gray
  30th St Station". An all-caps merged name shows in title case (`Transitous.displayName`).
- `Transitous.stopKey`: case, ordinals, "&" / "/" / "at", street-type and compass abbreviations and
  cross-street order do not count. `Transitous.stationKey` also drops the station words ("station",
  "stn", "underground", "tube", "metro", "subway", "railway", "rail", "train", "dlr", "line"), the
  direction words ("northbound" to "westbound", "inbound", "outbound") and apostrophes, reads "Hbf"
  as "Hauptbahnhof", "nádr." as "nádraží" and "hl. n." as "hlavní nádraží", reads 臺 as 台, drops a
  platform suffix (`PLATFORM_SUFFIX`: " - Northbound Platform Towards Finch", " Gl.5-10"), and
  drops a parenthesis that ends the name when no line or mode word is in it. "Stratford (London)",
  "Stratford DLR Station" and "Stratford Underground Station" are "stratford", "Wien HBF (AT)" is
  "wien hauptbahnhof", Toronto's "King Station - Northbound Platform" and "King Station -
  Southbound Platform", 137 m apart with no parent, are "king", San Francisco's "Union
  Square/Market St Station Northbound" and "...Southbound" are one key, and so are "Praha hl.n."
  and "Praha hlavní nádraží". "Bond Street (Elizabeth line)" keeps "elizabeth" in its key, as
  Edgware Road's and Hammersmith's two stations each keep their lines. Keys match whole, never by
  prefix: "Shepherd's Bush" and "Shepherd's Bush Market" are two keys.
- A station's board is everything the service answers for its ids. The service links stops it
  takes for one place, so Highbury & Islington's Underground id also answers with the bus pair
  beside it, and the station's board shows those buses. A stop with no metro or train mode shows
  its own calls only (`Transitous.ownTimes`: the call's stop or parent id is one of the icon's),
  so the bus pair's board is not the Victoria line's.
- A run that two feeds list is one row (`Transitous.withoutTwins`; dial `departureTwins`, on by
  default, 0 lists each feed's copy). A station whose icon holds several feeds' stops gets each
  train once per feed that carries it: Prague's main station listed "S9 (Os 9129)" and "S9", both
  12:01 to Říčany, and "R9 (R 981)" to "Brno hlavní nádraží" beside "R9" to "Brno hl.n.";
  Vienna's listed "EC 203" and "IC 203 Danubius" (2026-12-09). Two calls are one run when they
  come from different feeds (the tag of the stop or trip id), leave in the same scheduled minute,
  and their line names match (`sameLine`: the same words, one's words in a row inside the
  other's, or a shared train number of three digits or more), and, unless they share such a
  number, their destinations share a word of three letters or more that is not a generic one
  (`sameDestination`). A shared train number decides alone because feeds end one train at
  different stations ("Ex1 (EC 143)" to Čadca, "EC 143" to Žilina). The copy with a live time
  stays, then the shorter line name. Within one row, two departures at one time are one vehicle
  whatever the dial.
- A stop's badge follows its modes (`stopKind`): a train calls there, a rounded square with the
  railway glyph; else a subway, tram or light rail, a rounded square with the subway glyph; else
  the round bus badge. A station badge is drawn from z15 and named at once; a bus badge from z16
  (a zoom step in the layer filter, which MapLibre takes at whole zooms) and named from z17.
  Station badges are about a place icon's size (1.3 at z15, 1.6 at z17, 1.8 at z19, against the
  bus badge's 0.78, 1.1 and 1.4) and place first (`symbol-sort-key`), so a station's name wins a
  crowded corner.
- Where Transitous stops are drawn, the basemap's OSM bus icons hide by filter (rail and airport
  stay).
- Stations from the basemap (`OSM_STATIONS_LAYER`, issue #999): the `poi` points of class
  `railway` with subclass `station` or `halt` (the train badge) or `subway`, `light_rail` or
  `monorail` (the subway badge), from z13, sized 1.1 to 1.3 to meet the stop layer's stations at
  z15, named from z14. Liberty's `poi_transit` matches a `rail` class the OpenMapTiles schema does
  not have (it says `railway`), so before this no station showed below the stop badges' zoom. A
  name already in the reader's script is kept as it is, since OSM's English name for a station is
  often the encyclopedia title ("Baker Street tube station"). The layer sits under the stop layer
  and above the ambient and open places, so a station wins a crowded corner over a shop or a
  landmark; of two points for one station the lower `rank` places first. It follows the metro and
  train stop settings and "Transit stops", is filtered out where the stop layer has a station of
  its own, hides during a drive and a route preview, and a tap on it opens the stop like a tapped
  basemap station (`transitHint`).
- A looping run boards at the tapped lap. Some agencies publish a day of laps as one trip (a
  Davis Unitrans line: 589 stops, 6:55 AM to 9 PM). `Transitous.buildTripStep` treats every stop
  within `LAP_SAME_STOP_M` (30 m) of the nearest as a pass, boards at the pass nearest the tapped
  departure time (the first without one), and shows one lap.
- A run's stop list (`RouteDetailSheet`) fills the screen. `MapScreen` draws it after the map's
  floating pieces (the Street View preview, the locate, parking and layers buttons), so none of
  them shows over it; only the status and download cards are drawn above it. A map link opened
  while it is up closes it (`openDeepLink`), so the place or Street View the link opens is not
  under it.
- `TransitStopCache`: each successful viewport fetch overwrites its area in a 24-area on-disk
  LRU, so visited areas keep their stops offline.
- `TransitBoardCache`: the newest 48 boards on disk, keyed by stop coordinate to about 10 m, with
  a 40 m near-match. Offline, a stop shows its last board and when it was seen
  (`stopDeparturesCachedAt`). A live board replaces it.
- The board fetch is gated on category: multilingual gate words must match and exclusion words
  (fuel, EV, emergency, broadcast) must not, because "station" is in all of them. Both regexes
  are remotely overridable.
- A place's board (a Google listing, a tapped basemap station) comes from `Transitous.stopAt`: the
  stops within 200 m grouped by `stopIcons`, and the group of the nearest station stop, or for a
  bus, coach or ferry stop the nearest other stop; with none of that kind, the nearest stop's
  group. A listing is a bus, coach or ferry stop when its category matches `transitNotStationWords`
  (compiled in `MapViewModel`, replaceable from calibration); a basemap tap's kind stands in for
  the category. A tap the basemap marks as transit, with no Google stop listing, gets its board
  this way too.
- A transit-named place that resolves to an "Intersection" re-resolves to the co-located stop:
  search `<name> bus stop`, then `bus stop`, nearest live transit listing within 250 m (a real
  pair measured 89 m).

#### Stations from OSM

Built behind dial `osmStations` (off by default). The rules above guess which feeds' stops are
one station from names, distances and codes. With the dial on and a station table for the view,
OpenStreetMap's own station objects decide.

- The table (`scripts/osm_stations.py`, format in its header) is baked per catalog region by
  `scripts/build-osm-stations.sh` inside each region job of `road-features.yml` (conductor jobs
  `roads-a` and `roads-b`, every 30 days), from the extract that job has already fetched
  (`scripts/fetch-pbf.sh`), and uploaded to the `osm-stations` release. A region whose table
  fails gets a `::warning::` and its road features still publish. The merge job derives
  `osm-stations-manifest.json` from the tables on the release
  (`scripts/repair-osm-stations-manifest.sh`): size and `updatedAt` from the release asset, the
  name from the catalog, the bounds and count from the region job. A row is a station object
  (`railway=station` or `halt`; `station=subway`, `light_rail`, `monorail` or `funicular`;
  `public_transport=station` with a rail, metro or tram mode; never a bus or ferry station), or
  a `public_transport=stop_area` with rail, metro or tram stops and no station object (a tram
  stop OSM maps without one). It holds the station's kinds, point, `name`, its other names
  (`alt_name`, `official_name`, `short_name` and every `name:<language>`, among others), the
  codes a feed's stop ids can carry (`uic_ref` and `ref:ibnr` as UIC numbers, `ref:IFOPT` as a
  DHID, `naptan:AtcoCode`, `railway:ref`, `ref:crs`, the `gtfs` keys), and an outline: the
  convex hull of the station and its stop areas' platforms and stop positions, entrances left
  out. Stations that share a stop area are one complex. Only the station and its stop areas
  group stops: stop area groups, the relations that tie several stations together, are not read.
  London's join stations of their own names, Bank and Monument, and King's Cross, St Pancras and
  the Underground's King's Cross St Pancras.
- `tools/osm-stations-overrides.tsv` is applied at the bake: drop a station, rename it, join two,
  split one off (it then joins no other station by name either), or pin a feed's stop or parent
  id to a station.
- Sizes (2026-12-09): Greater London 670 rows, 37 KB; Île-de-France 1,097 rows, 65 KB; New
  York 821 rows, 40 KB; Berlin 784 rows, 36 KB; Oberbayern 684 rows, 33 KB; Praha 808 rows,
  26 KB; Pennsylvania 629 rows, 22 KB; Northern California 539 rows, 22 KB; the District of
  Columbia 52 rows, 2 KB: 46 bytes a row on average, half the rows stop areas with no station
  object (687 of Praha's 808). Each bake reads an extract in 1 to 6 s.
- On the phone a region's offline download brings its table (7.1), its Update refreshes it, and
  removing the region removes it. With the dial on, `OsmStationFiles.ensure` hands `OsmStations`
  (4 regions at most) the table of an installed region holding the stop view's middle
  (`RegionPolys`, else the box the stamp keeps), which needs no network, else downloads the
  smallest manifest region there. Either is downloaded again when the manifest's `updatedAt`
  changes. Tables live in `stations/` under the storage root. No table, or no manifest and no
  installed table, leaves the feed rules alone.
- Each station stop joins one station within 1 km (`OsmStations.assign`); a bus stop joins none:
  1. the station the override file pins its id or its parent's to;
  2. a station with one of its codes (`codesOf`: `stationCodes`, the stop's and parent's ids, and
     each part of them with a letter and a digit, "B03" in WMATA's "PF_B03_C"). An `id:` code (a
     `railway:ref` or GTFS ref) counts within `ID_REF_M` (400 m) only: OSM has New York's 14 St
     (the MTA's D19) on West 4th Street, 830 m away. A NaPTAN code
     matches when the stop's code starts with the station's and adds at most 3 characters
     (platform "9400ZZLULVT1", station "940GZZLULVT"); the longest wins, so Liverpool Street's
     Elizabeth line platforms "9100LIVSTLLA" take the low-level station "910GLIVSTLL";
  3. a station whose outline holds it (within `HULL_PAD_M`, 30 m; a lone node within `NODE_M`,
     60 m) and whose name fits, as in step 4;
  4. a station within `NAME_M` (250 m) whose name or another of its names fits: one
     `stationKey`, the same `looseWords`, or names that nest;
  5. a station of its kind (train, metro, tram) whose outline holds it;
  6. the nearest station of its kind within `NEAR_M` (150 m).

  Steps 3 and 4 prefer a station of the stop's kind. A tram stop (`tramStop`: only trams or cable
  cars call) takes a tram stop row (`tramRow`: only trams call there) or a light rail station
  only, and a train or subway stop never takes a tram stop row. A stop with a corner name
  (`cornerName`) takes only a station of its own `stationKey` in steps 3 and 4 and none in steps 5
  and 6: Melbourne's tram stops "Flinders Street Station/Swanston St #13" and San Francisco's cable
  car stops "Powell St & Geary St/Union Square" keep their own icons. San Francisco's cable cars
  come as `FUNICULAR` and join the tram stop rows OSM maps them as.
- Two stations are one complex (`OsmStations.complexes`) when they share a stop area, or when
  their outlines are within `osmComplexM` (160 m) and their names say one station: one
  `stationKey`, or one name's words end the other's (`tailOf`, single letters left out: "Liverpool
  Street" and "London Liverpool Street", "Hauptbahnhof" and "München Hauptbahnhof", "U
  Friedrichstraße" and "Berlin Friedrichstraße"; never "London Waterloo" and "London Waterloo
  East", "Stratford" and "Stratford International"). A name ending in a parenthesis that names a
  line ("Paddington (Circle and Hammersmith & City lines)", `namesLine`), a corner name, or a name
  joining two places with a dash ("57th Street–7th Avenue", "Châtelet - Les Halles") takes only
  the first test. Two stations of one kind that share only a key are one complex when their
  outlines are within `TOUCH_M` (40 m): New York names stations of different lines alike (Canal
  Street of the 1 and of the A, C and E, with no transfer between them). A tram stop row joins
  only tram stop rows, by either test or a shared stop area, so a tram stop named for its
  station is never in the station's complex.
- The stops of one complex are one icon. No link of the feed rules puts two complexes in one icon
  but one feed's own: children of one parent, and stations of one feed under one `stationKey`
  within 160 m (the MTA lists Times Sq-42 St's line groups as four parents of one name, and
  Berlin's feed U Stadtmitte's two lines under one parent; OSM maps each as several stations). A
  stop no station takes is grouped by the feed rules. A tram stop that joined a tram stop row or
  no station joins a group holding a station complex only by a parent or by standing within 3 m
  (`COLOCATED_M`): no name, code or distance link puts a tram stop named for its station in the
  station's icon (Alexanderplatz's), and the trams VBB lists under Berlin Hauptbahnhof's parent
  stay in the station's icon, whose board carries them. The icon takes the name and point of the
  complex most of its stops joined, and of the station in it that a stop joined: a train calls
  there before a subway, a light
  rail or a tram; then a name with no parenthesis or platform suffix at its end ("Berlin
  Hauptbahnhof" over "Berlin Hauptbahnhof (tief)"); then the larger outline; then fewer kinds;
  then more stops joined; then the shorter name.
- Over the 83 boxes (2026-12-09), with tables for the nine regions above, the station icons of
  the 36 boxes those tables cover went from 410 to 412. München Hbf's "Hauptbahnhof (U, Tram)",
  Prague's metro "Hlavní nádraží", New Jersey Transit's "30TH ST. PHL." and MARC at the District
  of Columbia's Union Station join their stations. Also joined, as OSM maps them: Prague's two
  "Náměstí Míru" metro stops, and the two curbs of a Market Street streetcar stop in San
  Francisco named for different cross streets. Tram stops named for their station keep icons of
  their own, 12 of them in those boxes. The feed rules alone also keep four apart (Berlin's
  Alexanderplatz, Prague's Hlavní nádraží, Masarykovo nádraží and Náměstí Míru) and put eight in
  the station's icon (Berlin's Naturkundemuseum and Oranienburger Straße, München's
  Stiglmaierplatz and Karlsplatz, Prague's Muzeum, Florenc, Náměstí Republiky and I. P. Pavlova). New York's
  World Trade Center stays two (PATH and the subway). The saved King's Cross box keeps St Pancras
  apart under the feed rules too; with a third feed's stop named "St Pancras", which nests in both
  station names, the feed rules fold St Pancras into the Underground's icon and the table keeps
  "London St. Pancras International", "London King's Cross" and "King's Cross St Pancras" apart
  (`OsmStationsTest`). Icons take OSM's names ("Fulton Street", "Embarcadero", "Praha hlavní
  nádraží").
- Which step joined the station stops of those boxes: London 517 stops, 84 percent by a code
  and 15 by an outline and a name; the District of Columbia 31, 94 percent by a code; New York
  221, 33 by a code (`railway:ref` holds the MTA's stop ids) and 66 by an outline and a name; München
  142, 7 by a code and 93 by an outline and a name; Prague 100, 90 by an outline and a name;
  Paris 111, 72 by an outline and a name and 19 by a name; San Francisco 334, 82 by an outline
  and a name and 17 by none (cable car and streetcar stops named for corners).
- Grouping a box of 59 to 435 stops took 0.6 to 11 ms with the table and 0.4 to 4 ms without it
  on a desktop JVM (the middle of five runs each).
- `OsmStationsTest.replies` groups saved `map/stops` replies both ways for comparison
  (`-DvelaStations`, `-DvelaStopReplies`, `-DvelaStationsOut`).

#### Bike-share stations

- `BikeShareLayer` (key `bike_share_layer_on`, off by default) is the "Bike share" switch in
  Layers and Settings > Map. While it is on, `BikeShareStations` asks
  `Transitous.bikeStationsInBox` for the view padded by half on each side (`padded`), from z15
  (`MIN_ZOOM`, the stop icons' fetch zoom), after a 350 ms settle (`SETTLE_MS`). It asks again
  when the view no longer fits in that box or its center leaves the box's middle half (`covers`),
  and every 60 s (`REFRESH_MS`, dial `bikeShareRefreshSec`, 30 to 600) for the box around the
  view while the app is on screen, timed on the elapsed-time clock so a change of the phone's
  clock cannot stall it. A request that is out
  is not canceled for a newer view (`ViewFetch`); when it lands, a view it no longer covers is
  asked for next. One out longer than 15 s (`WIRE_DEADLINE_MS`, past the shared client's 12 s
  call timeout) is canceled by the next view and its late reply dropped, since a socket read that
  never returns outlives a cancel. While the map follows a moving fix the view comes once a second (`IDLE_WORK_GAP_MS`), and
  canceling there meant a reply slower than that never landed: central Paris took 732 ms after
  the settle. Nothing is asked during navigation, on a constrained link (`LowDataMode`), or offline. A failure
  keeps what is drawn and is never kept as "no stations".
- Two requests, with `VELA_UA` and the app language, read from the stream. The systems with
  stations come first (`Transitous.bikeShareGroupsInBox`, the groups-only `rentals` request of
  Bike share in directions, 256 bytes over central Oslo), over the stations' box padded by half
  on each side (`groupsBox`). They are kept for `GROUPS_TTL_MS` (10 minutes, dial
  `bikeShareGroupsMin`, 5 to 120) and reused while their box holds the stations' box. Then the
  stations:
  `/api/v1/rentals?min=..&max=..&providerGroups=..&withProviders=false&withVehicles=false&withZones=false`.
  Central Paris on 2026-11-04: 4,251 stations in 241 KB with every operator's, 176 in 9.2 KB with
  `providerGroups=Paris`. Lyon center at z15 on a 411x923 dp screen, every operator's: 218
  stations of every kind, 58 of them bike share, 13.7 KB on the wire (115 KB unpacked). With no
  docked system in the box nothing is drawn and no stations are asked for. A failed systems
  lookup is never kept as "none": that box is asked for without `providerGroups`, and the rules
  below filter it.
- A station counts when its `formFactors` include `BICYCLE` or `CARGO_BICYCLE`: car-share and
  scooter stations come in the same reply. Free-floating operators publish their parking spots
  as stations in it too, and two rules leave an operator out, with no list of brands:
  - Its feed says its bikes may be left anywhere: every bike vehicle type's `returnConstraint`
    is `NONE`. The reply is asked without providers, because a car-share operator's model list
    made that part 900 KB in Oslo, so an operator not seen before this session is looked up once
    (`learnReturnRules`: `providers=<ids>&withStations=false&withProviders=true`, 976 bytes for
    two Oslo operators). A guessed `NONE` beside a guessed `ANY_STATION` decides nothing: the
    guesses mark nextbike Berlin, Velospot and WienMobil Rad that way.
  - More than half of its stations in the reply have another of its stations within
    `SPOT_SPACING_M` (80 m), judged from `SPACING_MIN_STATIONS` (10) and kept for the session.
    In the centers of ten cities on 2026-12-02 the free-floating operators had 64 to 98% of
    their spots that close (Voi, Dott and Lime in Paris, Dott and Pony in Bordeaux, Ryde in Oslo,
    Voi in Zurich) and the station systems 0 to 40% (Vélib', Vélo'v, Le Vélo, Call a Bike,
    nextbike Berlin, Oslo Bysykkel, Bixi, Velospot, carvelo, WienMobil Rad). Lime and Bolt in
    Zurich, too sparse for it, say `NONE` themselves.
  A point with more than `MAX_BIKES_AT_STATION` (300) bikes is a whole area: one Paris operator
  sent 5,887 bikes at one point. `bikeShareSkip` in the remote settings (SPEC 11) drops an
  operator by provider id or group name, for one that gets past both rules. Bikes are
  `numVehiclesAvailable`, so a docked station that also lists scooters counts them too. Free docks are `numDocksAvailable` when the reply has it,
  else the largest value in `vehicleDocksAvailable`, else unknown. A feed that gives one count for
  several vehicle types has it repeated under each type, so the sum would be several times too
  many. The public instance sent no `numDocksAvailable` on 2026-11-04, and the Lyon reply no
  per-type dock counts, so Lyon's stations show bikes only.
- At most `MAX_STATIONS` (500), nearest the box's center.
- `BikeShareMapLayer` draws them under the transit stops from z15: a teal badge (the cycleways'
  color) with the free bikes beside it, gray with 0 when the station is empty, gray with no count
  when it is not renting. The badge always draws and claims its space, like a stop's. Colors come
  from the theme when the layer is made; a new theme or icon size makes it again. The layer is
  off the map during navigation and a drive's route preview; a bike, walk or transit preview
  keeps it.
- Other copies of a drawn station step aside, within `TWIN_M` (40 m) of it: Google's places in
  the `bike` icon group (`withoutTwins`, in the shown ambient list, so the tap index follows),
  the open places of the classes "Bicycle rental", "Bicycle sharing location" and "Bike rentals"
  (`hideBikeTwins`, by id through a native class filter on the loaded tiles, after each new
  list, 2 s later, and on a camera rest at a new whole zoom or 3 s after the last pass), and the
  basemap's `bicycle_rental` points, which leave the icon tiers while any station is drawn
  (`poiTiersSkipBikeRental`): the tiers carry no id to hide one point by. A bike rental shop
  that is not at a station stays. One central Lyon basemap tile holds 111 OSM bike rental
  points, 102 of them named, which the places bake also takes.
- A tap competes by screen distance with the businesses and the stop under the finger. It opens a
  light place `bikeshare:<providerId>/<station id>` with no Google lookup and no board. Its
  category is the translated label, and its pin is drawn from `PIN_CATEGORY` ("Bike-share
  station") instead, because `PoiIcons.groupForCategory` reads English words. That function reads
  bike share and bike rental before transit, since "Bike-share station" and Google's "Bike
  sharing station" say "station". `Place.bikeShare` holds the counts and when they were fetched, and is never serialized, so a
  saved station keeps no count. Each refresh that still holds the open station updates its sheet:
  "7 bikes · 16 free docks · Updated 1 min ago", or "No rentals now", "No returns now" and "Out
  of service".
- `isTransitCategory` turns down any category with a bike word (`BikeShareStations.isBikeCategory`:
  bike, bicycle, bici, vélo, Fahrrad, fiets, cykel, sykkel), so a Google bike-share listing gets
  no departure board and is never taken for a stop. The words are compiled in: a published
  `transitExcludeWords` replaces the compiled exclusions and would drop them.
- Coverage is what Transitous carries: a system is one entry in its `feeds/<country>.json`.

#### Directions

- `WebDirectionsFetcher` loads Google's `maps/dir` page in a hidden WebView, in the app's
  language (the reviews page's rule). Dial `transitAppLanguage` 0 returns every install to
  English.
- Its `data` is `!4m2!4m1!3e3`, or with n option entries `!4m{n+3}!4m{n+2}!2m{n}!<entries>!3e3`:
  the `!4m` wrappers are descendant counts. Entries in order: route preference `!4e{v}` (2 fewer
  transfers, 3 less walking, nothing for best), preferred vehicles `!5e{k}`, the time block.
- `!8j` in the time block is a local clock: Google reads the seconds as wall-clock-as-UTC, so
  the phone's zone offset is added.
- The payload is taken up to 6,000,000 characters (a long intercity trip in Japanese passes
  1.5 MB). A cut payload does not parse, and the open planner's trips show instead.
- Times are formatted from each tuple's epoch and zone, not the page's clock text.
- A line is its badge, or an agency icon filename when the badge has no text (subway bullets). A
  line icon is operator-scoped and contains a slash; the generic vehicle icon is bare.
- A badge is `["name", int, "#fill", "#text"]`. Inside the line facet `[5, badge]` it can come
  with no fill, a line the agency gives no color; the trip summary writes some lines that way
  while their own leg gives a fill. A summary line with no color takes its ride leg's.
- A line badge (`LinePill`) keeps the agency's fill. When that fill is under
  `BadgeContrast.MIN_RATIO` (1.7, WCAG's contrast formula) against the sheet or an inset row of
  the theme (a white or pale yellow line on the light sheet, a navy or black one on the dark
  sheet), it gets a 1 dp outline in the theme's secondary text color at 70% (issue #888).
- Mode comes from icon filenames only: mode words in nearby text also occur in place names.
- A ridden leg in Japan has no generic vehicle icon. Its operator icon's path decides:
  `shinkansen` a train, `metro` or `subway` a subway, `jp2ltr` or `jp-jr` a train, any other a
  generic ride, never a walk.
- In a trip summary an operator icon entry followed directly by a text entry is one line. The
  icon's file name is the line's name only when no text follows.
- `trip[13]` is `[seconds, "10 min", seconds]` where the service has a headway; the card shows
  "Every 10 min" when the seconds are 60 to 10,800.
- `Transitous.plan` (`/api/v1/plan`) asks for up to 5 itineraries, with `arriveBy` for arrive-by
  and last-available and `transitModes` from the vehicle chips. Its reply parses into the same
  itinerary shape (walk and ride legs, lines with agency colors, board and alight stops with
  codes and realtime-vs-timetable times, headsigns), so the chooser, the map drawing and guidance
  are unchanged. Walk legs carry no distance text; their steps come from the walk router on
  demand. `TransitOrder.byPreference` applies the route preference the planner lacks.
- Durations Vela formats itself, the planner's included, use the platform's short units in
  every language but English ("6 h 16 min").
- In the chooser an expanded row frames its legs; with none expanded the camera frames the
  trip's own points (start, stops, destination). With the Google-style picker on, the transit
  tab keeps the classic body under the picker's header.
- The preview draws a ride along its real path where one is known, else straight lines through
  its stops. Paths are looked up when a trip is expanded (at most five rides, never offline or on
  a constrained link) and held in `ui/map/TransitShapes`. `Transitous.legShape` takes the open
  planner's leg geometry for a ride whose two ends are within 300 m of the stops, and sends no
  `maxTransfers`: the public instance answers nothing with `maxTransfers=0`. A path with no more
  points than the leg's stops plus one, or longer than `LEG_SHAPE_MAX_RATIO` (4) times the
  straight line plus 500 m, is skipped. A bus without a path takes the road route through its
  stops (`busRoadPath`, at most `TRANSIT_ROAD_MAX_STOPS` (20) of them, both ends kept and the rest
  spread evenly) when that is at most 1.8 times their straight-line chain plus 300 m.
- Guidance in a pocket (issue #880): `startTransitNav` starts `service/TransitGuideService`, a
  location foreground service that keeps the fixes and the voice going with the screen off, and
  `MapViewModel.publishTransitNotice` writes its card into `TransitGuide.notice` at every leg
  change and fix (a state flow, so unchanged content is not re-posted). The card uses the
  drive's silent channel (`NavigationService.ensureNavChannels`), id 44, with End: a ride reads
  `transit_nav_take` and `transit_nav_towards` over `transit_nav_get_off` and
  `transit_notice_stops_left`; a walk reads `transit_nav_walk` over the next ride's boarding stop
  or "To your destination". `TransitProgress.stopsLeft` counts the stops after the one nearest
  the phone among boarding, intermediate and alighting stops (the leg's `numStops` with no
  position or list). `TransitProgress.nextIsYours` is one stop left, or within `ALERT_M` (600 m)
  of the alighting stop when the leg lists fewer than three stops; it posts a heads-up on the
  turn channel (id 45, 30 s) once per leg and the voice says it once (`transitAlertedLeg`).
  Arrival removes the ongoing card and posts a dismissable one (id 46); `TransitGuide.end`
  (Done, End, closing the card) stops the service and clears it. The arrival has its own id, since one
  posted over the detached ongoing card under the same id can be lost. A refused start leaves
  guidance in the app as before. A start that finds the guidance already ended promotes with a
  placeholder card ("Navigating") and stops at once (`TransitGuideService.startNotice`): a
  service started with `startForegroundService` that stops before `startForeground` takes the
  app down.

#### Bike share in directions

- `BikeShareTrips` (key `transit_bike_share_on`, off by default) is the "Bike share" chip on the
  Bike tab: under the time chooser in the classic panel, above the route summary in the
  Google-style picker. While it is on and the trip leaves now, `MapViewModel.searchBikeShare`
  runs `BikeShareTripSearch` beside the bike routes, so Transitous gets the trip's two ends. A
  later departure gets none and says bike share is only for leaving now: the planner places
  bikes and docks as of the request. Flipping the chip or changing the time on the Bike tab asks
  for the trips again (`researchBikeShare`, from the last directions' ends) and leaves the bike
  routes as they are. A newer search, or the chip turned off, drops the reply of a search that
  is still out. Another tab asks nothing, and the mode chips' ETA prefetch never asks. Offline
  nothing is asked.
- The trips, the search's state and the expanded trip live in `BikeShareTripsShown`, read by the
  sheet and by `VelaMapView`, which draws the expanded trip as it draws a transit preview:
  MapScreen takes no new parameter. The view model empties it when the Bike tab leaves the
  screen (another tab, a closed sheet, a drive).
- The systems with stations come first. `Transitous.bikeShareGroups` asks `rentals` for the
  provider groups alone (`withProviders=false&withStations=false&withVehicles=false&withZones=false`;
  with providers, a car-share operator's model list made it 912 KB over central Oslo, against
  256 bytes) over the box around both ends padded by 1 km (`GROUPS_PAD_M`). A group counts when
  its `formFactors` include `BICYCLE` and the station rules have not found its operators
  publishing parking spots (`isSpotsGroup`, Bike-share stations above). A group not seen before
  this session has its stations in the box asked for once (`providerGroups=` those groups),
  which teaches the rules about it. Central Paris: five groups, one with stations (Vélib',
  group `Paris`). With no group, no plan is asked for. A group id with a comma is left out: the
  planner reads its lists comma-separated. The groups are kept 10 min (`GROUPS_TTL_MS`,
  `bikeShareGroupsMin`) for the same two ends on a 0.01 degree grid (`areaKey`). A failed lookup is not kept.
- The plan request (`bikeSharePlanUrl`) asks for 3 itineraries (`BIKE_PLAN_MAX`) with
  `directModes=RENTAL`, `WALK,RENTAL` as the pre- and post-transit modes, the `BICYCLE` form
  factor, the groups in all three `*RentalProviderGroups`, no time, and raised time limits: a
  bike alone up to 3600 s with its walks (`maxDirectTime`, `BIKE_MAX_DIRECT_S`), a walk and ride
  before or after transit up to 1800 s (`maxPreTransitTime`, `maxPostTransitTime`,
  `BIKE_MAX_PREPOST_S`). At the planner's defaults (1800 and 900) a trip a bike of your own rode
  in 27 min had no bike-share trip alone; Lyon, Croix-Rousse to Gerland on 2026-11-07: none at
  the default, two of 55 and 57 min at 3600. It is a request of its
  own: with `RENTAL` among the direct modes the planner drops every transit trip slower than the
  fastest direct one. Without the groups, central Paris on 2026-11-04 answered with Lime, Voi and
  Dott bikes before its one Vélib' ride, and every trip with a metro ride used a Dott bike.
- The reply's `direct` trips (a bike alone) and `itineraries` (a bike before or after transit)
  parse together (`parseBikeSharePlan`). A `RENTAL` leg is a `BIKE_SHARE` step when its
  `rental.formFactor` is a bicycle, both its ends are `BIKESHARE` vertices and its
  `providerGroupId` is one of the groups. Any other rental leg drops the trip. Lime and Voi bikes
  end at a `NORMAL` vertex. Dott's parking spots are `BIKESHARE` at both ends, so only the group
  list keeps them out.
- The step reads like a ride: `line` is the `systemName` (else the group id) in `rental.color`,
  `boardStop` the pickup station (`fromStationName`), `alightStop` the return station, with the
  leg's times and `legGeometry`. `TransitRental` keeps the provider, the group, and whether the
  bike is electric (`ELECTRIC` or `ELECTRIC_ASSIST`).
- A trip leaving more than 30 min after the search (`BIKE_LATE_START_S`) is dropped: its bikes
  and docks are counted now. A night's search came back with the first bus of the morning.
- Times read the clock of the places' time zone. The planner gives a bike-only trip's places no
  zone, so a trip without one takes the first zone any place in the reply carries (`replyZone`);
  without it a bike-only card read the phone's clock beside the transit trips' local one.
- Trips sort by arrival, then by length. A later run of the same trip is the same choice, so the
  first of each sequence of modes, lines and stations stays. Lyon, Part-Dieu to Vieux Lyon on
  2026-11-04: seven answers, four distinct trips, the first three kept.
- The Bike tab shows up to 2 of them (`BIKE_SHARE_ROWS`). In the Google-style picker each is a
  two-line card (`BikeShareTripCards`): the pills and the times, then the free bikes at the
  pickup. A tap selects it: the map draws that trip, the bike route, its alternates and their
  time bubbles step aside, and Start guides the trip leg by leg. A second tap lets go. The cards'
  height animates as they arrive, change or leave. The classic panel shows them as transit rows
  under a "Bike share" heading, the bike routes under "Your bike". One row opens at a time and the
  rows scroll within 32% of the screen's height (`BIKE_SHARE_MAX_HEIGHT`). A search that found
  none says so in one line. A trip with stops asks for nothing and says bike share does not take
  stops yet: the planner's `via` takes up to two transit stop ids and no coordinate, so its trips
  would skip the stops. A system with no color draws its pill and its leg
  on the map in the station badges' teal (`BikeShareMapLayer.FILL_LIGHT`, `FILL_DARK`), and an
  electric bike's pill has "E-bike" beside it. `shapeTransitLegs` skips a bike leg, and guidance
  frames it by its path.
- Once the trips are on screen, `BikeShareTripSearch.counts` asks for their stations' free bikes
  and docks, except on a constrained link (`LowDataMode`): `bikeStationsInBox` with `providerGroups` set to the
  trips' groups, one box per group of ends (`boxes`). An end joins the first group whose first end
  is within 1.5 km (`CLUSTER_M`); each box is padded by 100 m (`COUNTS_PAD_M`); at most 4
  (`MAX_BOXES`). Central Paris on 2026-11-04 with `providerGroups=Paris`: 176 stations in 9.2 KB,
  against 4,251 in 241 KB with every operator's. A plan's station has no id, so
  `Transitous.stationFor` takes the same provider's station of the same name, else its nearest
  within 30 m (`STATION_MATCH_M`). `BikeShareCounts` holds the counts by provider and station
  name, and a new search empties it first.
- The collapsed row reads "3 bikes at <pickup>" under its pills. The bike leg shows the free bikes
  under its pickup and the free docks under its return when the feed gives them. A count of 2 or
  fewer (`BikeShareCounts.FEW`) is amber; none, or a station not renting or not returning, is red.
- In guidance a bike leg is spoken as "Take a bike at <pickup>. Return it at <return>."
  (`transit_nav_bike_take`, `transit_nav_bike_return`) and advances at the return station like a
  ride at its stop. Its length opens to cycling steps from the bike router
  (`RouteActions.bikeDirections`, `TravelMode.BICYCLE`), as a walk leg's open to the walk
  router's. The counts are the ones fetched with the trip; they are not asked again on the way.
  The guidance notification (`publishTransitNotice`) carries the same two lines and raises no
  "next stop" heads-up for the return station.
- MOTIS takes a bike only from a station that is renting and has one of the asked type, and
  returns it only to a station that is returning and has a free dock for that type, or a free-dock
  total where the station declares a capacity (`src/gbfs/osr_mapping.cc`). Where a feed gives no
  dock counts, any returning station passes. The public instance gave none for Lyon, Paris,
  Bordeaux, Berlin, Montreal or Brussels on 2026-11-04.

---

## 9. Voice, dictation and language

### 9.1 Spoken guidance

Guidance text comes from per-language `NavStrings` tables in `:core/i18n`, switched by
`NavStringsRegistry`. Both routers feed them: `RouteGeometry.osrmPhrase` and
`OfflinePhrases.phrase` map maneuvers onto the OSRM `(type, mod)` pair. Each table implements the
interface itself, never by delegating to `EnNavStrings`: a line a table has no words for takes
the interface default, which leaves it out or builds it from the table's own phrases.
`NavStringsTest` fails when any other table returns an English line ("Then", "Continue on",
"Route started", "You left your route").

`NavStrings.cue` is the short on-screen form for the car's turn card, its "then" strip and the
phone's "Then" tab, where the arrow already shows the side. English drops the secondary sign
destinations (`spokenSign`), writes "Take the ramp ..." as "Ramp", "Take exit 72B" as
"Exit 72B" and "Take the exit" as "Exit", and shortens the compass word after a route number in
the sign (`signRef`): "Take exit 72B toward CA 113 North: Woodland" is "Exit 72B toward CA 113 N".
Other heads keep their words. A language without its own `cue` gets `spokenSign`.

Every table rounds a spoken distance the same way (`spokenDistance`): under 100 feet to the
nearest 10, at least 10; under 800 feet to the nearest 50; then miles to a tenth. Under 950 m to
the nearest 10 m, then kilometers to a tenth. English has its own steps between 800 feet and a
mile (4.6, Guidance). English's `inThen` lowers the instruction's first letter when its first word
is one a line of Vela's own or a Google step opens with (`EN_LEAD_WORDS`: "Turn", "Take", "At",
"Your" and the like), so the line is one sentence: "In 500 feet, at the roundabout, take the 2nd
exit onto Elm Street", "In 500 feet, your destination will be on the left". A route number or a
name at the start keeps its capital, and a stop's own line keeps its name (`inThenName`: "In 500
feet, Davis Food Co-op will be on your right"). The neural voice keeps a phrase by its text with
its first letter in either case (`PiperSynth.pieceKey`), so "turn right onto Elm Street" after a
distance and the near line's "Turn right onto Elm Street" play from one stored phrase. A transit
line's letter stays a letter after "take" as after "Take" ("take N, toward Ocean Beach"). Dial
`lowerAfterDistance` (11.5). The other tables
join the two as they are. German's unit words are dative, since `inThen` always frames them ("In 400
Metern"), and one unit is "einem Kilometer" or "einer Meile". German's `thenNext` puts the verb
straight after "dann", so a destination line reads "dann liegt Ihr Ziel links". Hungarian's
article before a number follows how the number is said: "az" before a number led by a 5 and
before a 1 said "egy" or "ezer" (1, 1000 to 1999), else "a" ("a 13 kijáratnál").

Speech defaults to an in-process neural voice: the bundled sherpa-onnx runtime with a downloaded
Piper model (`PiperSynth` behind the `:core` `NeuralSynth` seam). About 40 catalog voices install
to `filesDir/piper/<id>/`; the installed set is derived from the filesystem, so a partial
download self-heals. The selection is `voice_model`, the speaker per voice `voice_speaker_<id>`.
The engine is `voice_engine` (nothing saved, or a removed `vela.*` voice, is Piper when one is
installed, else the system default). `GuidanceVoiceSetup.ensure` starts it with its synth,
`VoiceGuide.init`, speed and volume, for the phone's map and for a car session, which can start
the process alone; an engine already started is left alone (`VoiceGuide.initedFor`).

- R8 must keep `com.k2fsa.sherpa.onnx.**`: JNI resolves classes by original name.
- `app/voice/PlaceDictionary` swaps the `en_dict` in an English voice's `espeak-ng-data` for the
  app's (`assets/pronunciation/en_dict`, 228 KB, version = the first 16 hex of its SHA-256)
  before the engine loads, once per voice and again when the asset changes. The voice's own file
  stays as `en_dict.stock`; the dial `placeDictionary` 0 restores it.
- That dictionary is eSpeak NG's source (rhasspy/espeak-ng at the voices' commit; the engine is
  1.52-dev in sherpa-onnx 1.13.3) plus `tools/pronunciation/places.tsv`: 3,484 place names from
  the US, UK, Australia, Canada, Ireland and New Zealand with local pronunciations from English
  Wikipedia (CC BY-SA 4.0, credited in Settings > About), American-only and British-only
  readings split by eSpeak's `?3` / `?!3` flags. `scripts/build-espeak-dict.sh <espeak-ng-data>`
  rebuilds it and stops unless the source reproduces the stock file byte for byte. The location
  guard skips the list (`scripts/check-location.sh` and `location-guard.yml`, kept in step).
- sherpa-onnx 1.13.3 takes text only. Its Kotlin and JNI calls have no phoneme or token input,
  and its `lexicon` mode for a Piper voice drops the `_` between symbols, the `^` and `$`, the
  clause marks and every word the file lacks. eSpeak itself reads `[\u0002<mnemonics>]]` inside
  the text as phonemes in `espeak_TextToPhonemes`, the call sherpa-onnx makes (`[[ ]]` works only
  in eSpeak's own speak call). A `:` in the mnemonics needs a `|` after it or eSpeak leaves
  phoneme mode there. Fed back this way, eSpeak's own mnemonics give the same tokens for 3,441
  of the 3,443 names in `places.tsv` read alone, and for 1,468 of the 1,469 US ones inside a
  guidance line. A word given this way keeps the stress it is given, so function words stay
  with eSpeak.
- `tools/pronunciation/` checks pronunciation off the phone. `scripts/build-espeak-lib.sh` builds
  the phone's eSpeak (sherpa-onnx compiles csukuangfj/espeak-ng f6fed6c5, which is the
  dictionary's rhasspy commit plus build fixes). `espeak_piper.py` reads text through it as
  sherpa-onnx does: Piper's clause marks, NFD code points, ids `^`, then each symbol and `_`,
  then `$` (sherpa puts no `_` after `^`). Brew's espeak-ng 1.52.0 gives the same phonemes on the
  voices' data for all 117,493 plain CMUdict words but lacks the clause-mark call; with its own
  data 2.6% differ (`oːɹ` became `ɔːɹ`), so a lexicon is always built on a voice's
  `espeak-ng-data`. `compare.py` scores another phonemizer against eSpeak symbol by symbol.
  `listen_check.py` speaks `guidance-lines.txt` with a Piper voice the way `PiperSynth` does and
  lists the lines Whisper hears differently; `SpokenLinesTest` writes those lines as the voice
  gets them.
- On the 543 US names in `places.tsv` that CMUdict lists, stock eSpeak misses 33% of the
  symbols of the local reading and CMUdict 23%. On the 926 it lacks, eSpeak misses 39% and the
  g2p_en GRU model 44%. Of all 117,493 plain CMUdict words, 42% come out of eSpeak exactly as
  CMUdict gives them; much of the rest is notation (`oːɹ` against `ɔːɹ`, `ᵻ` and `ɐ` for reduced
  vowels, secondary stress).
- HFC Female on the 81 fixture lines of `guidance-lines.txt` (Mac, Whisper large-v2): 21 lines
  misheard once. Real misreadings: names such as Northgate, Divisadero, Taraval, Stanyan, and
  "toward" at the start of a clause, heard as "Ford" in four lines. Others are spellings of a
  right reading ("Goff" for Gough). The voice samples noise, so the same tokens can lose a first
  consonant in one render and not the next ("Take" heard as "Ake"). Reading the names CMUdict
  knows from CMUdict changed the tokens of 19 lines; over three renders each, 10 of 57 renders
  were misheard with eSpeak and 11 of 57 with CMUdict (Covell fixed, the rest plosives lost).
  "toward" opening the clause `expandForSpeech` splits off was misheard in 12 of 21 renders, and
  CMUdict's "tord" in 20 of 21: the voice softens a fragment's first plosive whatever the
  phonemes say. Over the seven fixture "toward" lines, eight renders each with the arms taking
  turns, "toward" was misheard in 34 of 56 renders as a phrase of its own, 5 of 56 with the
  comma kept inside one phrase (`towardJoin`), and 4 of 56 with no comma, where four renders ran
  "East toward" together as "eastward". The phrase with the comma keeps the beat: 4.23 s a line
  on average against 4.33 s split and 3.80 s with no comma. The same test on the seven fixture
  lines that open with a distance or "At the ..." clause: the instruction's first word was
  misheard in 7 of 56 renders as a phrase of its own ("keep" as "heap" in 5 of 8 on one line),
  and in none of 56 inside one phrase with the comma. Those clauses stay split: the distance
  clause is a kept phrase (`SpokenPieces`), so a line needs to render only its instruction.
- Two threads: the `piper-tts` worker renders (spoken lines and prepared ones, one engine call at
  a time) and `piper-say` plays the spoken lines in the order asked and owns the `AudioTrack`.
  A line whose audio was prepared goes straight to `piper-say` and never waits for the worker; a
  line that needs a render gets it while the line before it plays. On a Davis fixture mock drive
  on a Pixel 4a with a high voice, every line at a turn started within 5 ms (it waited up to
  3.5 s behind the worker's render before).
- A line renders phrase by phrase (`SpeechText.speechFragments`) and each phrase goes to the
  player as it is made (Pixel 4a, 52 characters, a medium voice: first audio at 0.29 s, all
  rendered at 0.70 s).
- Each rendered phrase is kept (`PiperSynth.pieces`: by voice, speaker, speed and exact text, as
  16-bit samples, up to `PIECE_BUDGET_SEC` (60 s) of audio, the least recently used dropped
  first, all dropped on a voice switch or memory pressure). A line plays from kept phrases and
  renders only the ones it lacks, so the wordings of one line at two distances share their rest
  and a prepare stopped part way keeps what it finished. `SpokenPieces.forDrive` names the
  phrases kept for the whole drive, rendered after each set of upcoming lines
  (`prepareAll(lines, keep)`) and never dropped while the voice, speaker and speed stay: the
  rerouting line and every distance clause from 100 feet to a mile (feet in fifties, quarter
  miles, "0.9 miles"), or meters in fifties and the first kilometers. A language whose approach
  line has no comma ("Через 500 метров поверните") keeps only its rerouting line
  (`SpokenPiecesTest`). On Davis fixture mock drives on a Pixel 4a with a high voice,
  "Rerouting" played within 10 ms after each of three reroutes (3.4 s late before) and the new
  route's first line came 3.9 s late (10.9 s before), its instruction still rendered.
- Playing starts once the audio made outlasts the next phrase's render and the amount the rest
  renders slower than it plays (`StreamStart.ready`, from per-letter render time and audio length
  kept per voice, speaker and speed). A fast voice starts on its first phrase. A voice that renders
  slower than it speaks (a high-quality voice on a slow phone, or a raised speed) waits, instead
  of stopping mid-line for its next phrase. Pixel 4a, high-quality voice, normal speed, the
  52-letter test line: first audio at about 2.0 s either way, mid-line silence 0 to 240 ms.
- When the next phrase is not ready the player writes `STARVE_MS` (60) of silence: an underrun
  makes AudioFlinger drop the track, which aborts the process. A line with `STARVE_NOTE_MS` (300)
  or more of it adds a "voice: paused" note to the trip. Audio is written in about 200 ms
  pieces with a generation check between them, which bounds an interrupt.
- Every line starts with `SpeechLeadIn.ms` of silence, in the neural player and on the
  phone's engine alike: `MS` (300), or `BLUETOOTH_MS` (700) when navigation speech is
  routed to a Bluetooth output (Android 13 and up: `getAudioDevicesForAttributes`; before
  that, any Bluetooth output connected). The track is paused between prompts so the output can
  stand by, and a sink waking from standby (a Bluetooth head unit above all) dropped the first
  syllables when the words were written the instant the stream started (issue #802); 300 ms
  still cut "Starting navigation" to "tarting navigation" on one reporter's output.
- Pauses are spliced silence, 0.16 s at a comma and 0.32 s at a period, tuned at the default
  0.8x and multiplied by 0.8 / speed (`gapFrames`). The runtime's own silence scale is a no-op.
- Every fragment gets terminal punctuation before synthesis, or the last consonant is swallowed.
- A Piper voice speaks one language. When `NeuralSynth.voiceLanguage` differs from the text's,
  `VoiceGuide` asks `NeuralSynth.voiceFor(lang)`, which loads an installed voice of that language
  (`VelaPiper.languageOverride`, never persisted, cleared when guidance returns to the
  selection's language). Failing that, a system TTS in that language speaks. Failing that, it
  stays silent and fires `langUnavailable`, whose card offers a one-tap download of the
  language's recommended voice (`PiperCatalog.defaultFor`, `MapUiState.statusVoiceDownloadId`),
  its button "Download Vela voice (67 MB)" (`voiceDownloadLabel`): the speaker's name is for the
  voice library. The card shows once per language and stays until it is answered, since the drive
  is silent until then.
  A selected voice of another language than the app's is never heard, so its row in the voice
  library says which language directions are spoken in and which one the voice needs
  (`VoiceRow`, issue 701).
- `showStatus` cards dismiss after `STATUS_AUTO_MS` (10 s), frozen while focused. Their
  dismiss is an X pill with the clock on it (`InfoCard(autoMs)`, `TimedCloseButton`, 10.2),
  beside the text. A card with a fix (`statusVoiceAction`) stays until it is answered. A card
  with an action pill has the X and the action pill under the text, the action across the rest of
  the row, with the clock on the X when it goes by itself. A card that stays has the X with no
  clock.
  `flashStatus` cards count down over their own duration. The view model's own clear of a flashed
  card waits while the card has focus (`StatusHold`), then leaves it to the card's clock, and
  clears it one duration later only if the card is no longer drawn.
- A system TTS keeps the voice chosen in its own settings (`TextToSpeech.defaultVoice`) when that
  voice speaks the directions' language, offline and installed (`VoiceGuide.ownVoice`). Otherwise
  it sets the language and takes the best-rated installed offline voice for it
  (`selectBestVoice`). Always taking the best-rated voice spoke with one the user had not picked,
  in engines with several voices a language.
- A system TTS speaks with `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` and `CONTENT_TYPE_SPEECH`
  (`setAudioAttributes` in `onInit`), as Vela's own voice and the focus request do. Unlabeled,
  its prompts played as music, and a car or a projection app that routes audio by usage mixed
  them into the music instead of ducking it.
- Audio focus is refcounted through the utterance callbacks. A system TTS `speak()` returning
  `ERROR` fires no callback, so that path rolls back its acquire. A failed `onInit` clears the
  pending queue.
- A fresh focus grant leads the first sample by `FOCUS_LEAD_MS` (350 ms), the time a player that
  pauses on a duck takes to stop. Focus held from the previous prompt (`FOCUS_HOLD_MS` 1500)
  speaks at once. A line asked while another waits out the lead waits behind it, so lines play
  in the order asked: started at once, a turn line asked on the fix that passed a stop would play
  before "You've reached", and an interrupting line asked second would cut off the one asked
  first.
  A line still waiting out the lead is dropped by `stop()`, which a mute calls, and by a focus
  loss, as a line playing is (`FocusLead`).
- Text is fixed before the phonemizer. `SpeechText.spokenNumbers` expands three-digit street
  ordinals ("128th" as "one twenty eighth", space not hyphen). `SpeechText.spokenClock`
  (English) spells out clock times, which otherwise read as a measurement. With AM or PM a time
  on the hour drops its minutes ("six PM"); on the 24-hour clock the hour alone read as a count,
  so it is "twenty one hundred" ("09:00" is "oh nine hundred"), 00:00 is "midnight" and hour 0 is
  "zero" ("zero thirty"). A new spoken string with numbers, units or punctuation needs the same
  look, and a test.
- `expandForSpeech` (English) puts a comma before " toward " and speaks route refs written with
  a space or a hyphen. With the dial `towardJoin` at 1 the neural voice says that comma inside
  the phrase (`SpeechText.splitClauses`) instead of starting a phrase at "toward": a phrase that
  opens with "toward" loses its first consonant ("Ford"). Only the spoken text changes: the banner, the road pill and the car
  screen keep "I 280" and "CA 113". An Interstate is the letter I and its number everywhere, as
  Google says it, written "eye" for the voice ("eye 80", "eye two eighty"): eSpeak reads a lone
  "I" as the unstressed pronoun and "eye" as the stressed letter. Before an Interstate "toward"
  gets no comma, so "take the 72 exit toward eye 80" is one phrase: a phrase that opens with
  "toward" loses its first sound, and the I ran into it. Dial `interstateEye` (11.5); off, it
  is "I 80", and "Interstate 80" after a comma following "toward". On six fixture lines with
  "toward" and an Interstate, four renders each at speed 0.8, Whisper large-v2 heard the I in
  24 of 24 with each of HFC Female, Lessac and HFC Male. Before: "I" after the comma 18, 24 and
  23 of 24; "Interstate" after the comma 21, 24 and 24; "I" in one phrase 23, 24 and 20 (the
  pronoun came out as "a"). With the comma, HFC Female's "toward" itself was heard in 3 of 24;
  in one phrase, in 24. On four lines with an Interstate elsewhere, "eye" was heard in 16, 16
  and 15 of 16, "I" in 15, 16 and 14. A glottal stop before the I was heard as "tie". "US-50"
  is "US 50". A state code ("CA 113", "SR 99", "CA-99") is "State Route": the bare code mangled
  its consonant. Only a known code (`STATE_PROVINCE`, or SR) with up to four digits counts, so an
  address's "CA 95616", Spain's "AP-7" and Brazil's "BR-116" are left alone (switch
  `stateRouteKnownCodes`; off, a hyphen after any two capitals counts). A Canadian province's
  code is "Highway" ("ON 401" is "Highway four oh one") and Quebec's "Route" (switch
  `provinceHighway`; off, "State Route"). India's "NH 48" and Spain's "CA-33" share a state's code
  and are still said "State Route": Vela has no country for a route.
- `expandForSpeech` (English) writes a route number made of one capital, a space and up to four
  digits and a letter, as OpenStreetMap writes them in much of Europe ("E 4", "N 7", "A 100", "D
  301", "N 186b"), joined ("E4"), so a compass letter is not said as its word ("East 4") and an
  "A" is not read as the article ("onto a hundred"); eSpeak reads a letter written against a
  number as the letter. A capitalized word after the number makes it a street ("W 7 Mile Road"),
  an ordinal is a street's ("N 1st Street"), and "I" is the Interstate's. Switch
  `letterRouteJoin`. On the world lines (`WorldDrivesTest`) it changes 18 English lines, in
  Berlin, Munich, Lyon and Paris, where "toward A 9" went to the voice with the "A" alone. Not
  yet heard on a Piper voice.
- `expandForSpeech` (English) spells out road words and compass letters ("N Main St" is "North
  Main Street"). A lone compass letter stays a letter before a street word, which makes it a
  lettered street ("E Street"; "N St NW" is "N Street Northwest"), touching a period, an
  apostrophe or a '&' ("U.S.", "S&P"), and right after "Take", where transit guidance names its
  line ("Take N towards Ocean Beach"). A letter and a period that start a name are the direction
  ("Get off at W. Capitol Avenue"); after a capitalized word they are an initial. "St" and "Dr"
  that start a name, before a capitalized word, are "Saint" and "Doctor" ("St Johns Road", "Dr
  Martin Luther King Jr Boulevard", whose "Jr" is "Junior": eSpeak spelled it J R); after the
  name's own word they are "Street" and "Drive". A name starts the line or follows a lowercase
  word, a number, or a comma, colon, semicolon or '&'. "Ct" is "Court" only as written, so "CT
  Imaging" keeps its letters.
- `SpeechText.spokenRouteNumbers` (English) reads a three or four digit number after a route
  word (I, eye, Interstate, US, SR, Route, Highway, Hwy) in pairs, as US drivers and Google do: "I
  280" as "I two eighty", "US 101" as "US one oh one", "I 505" as "I five oh five", a round
  hundred as "five hundred", 2005 as "twenty oh five". Distances, counts and house numbers keep
  the phonemizer's reading, as do one and two digit refs.
- `SpeechText.spokenExitNumbers` (English) reads a three or four digit exit number in pairs the
  same way, in "Exit 186" and in "the 186 exit" (`expandForSpeech` says "take exit 186" as "take
  the 186 exit"): exit 186 is "one eighty six", 100 "one hundred", 1105 "eleven oh five". A
  letter after it keeps the last pair in digits joined to it ("519B" is written "five 19B" and
  eSpeak reads "five nineteen B"): eSpeak reads a lone "A" after a word as the article. A round
  hundred with a letter keeps its digits ("one hundred A"). One and two digit exits are left
  alone.
- `voice_volume` (0.6 softer, 1 normal, 1.6 louder, 2.2 loudest) scales the neural voice from a
  leveled base (`VoiceLevel`). The voices render well under full scale: the default Vela voice
  (Piper `en_US-hfc_female-medium`) has a long-run RMS of about 0.053 on a Pixel 4a, a gain of
  2.43 at Normal. Each line gets one gain, `TARGET_RMS` (0.13) over
  the voice's long-run RMS, between 1 and `MAX_LIFT` (4), times the setting. The RMS is summed
  over every speech chunk the voice and speaker have rendered (`VoiceLevel.Meter`; a chunk
  peaking under `MIN_PEAK`, 0.02, is a pause and is left out) and kept in the `vela_voice_level`
  preferences, so the level is the same from the first line of a session. It is not set from
  the loudest sample: that rose from 0.23 to 0.42 over the first minute of a drive and took the
  gain from 3.8 to 2.0. Samples past `KNEE` (0.8) are bent toward full scale by a tanh curve,
  so nothing clips flat.
- A system TTS takes the setting as `KEY_PARAM_VOLUME` at Normal and below. The framework clips
  that parameter to 0..1, so above Normal the parameter is 1 and the line plays on an audio
  session of Vela's (`AudioManager.generateAudioSessionId`, passed as `KEY_PARAM_SESSION_ID`)
  with a `LoudnessEnhancer` on it (`SystemVoiceBoost`, issue #979). Its target gain is 2000
  log10 of the setting in millibels, the factor the Vela voice gets over Normal: 408 (+4.1 dB)
  at Louder, 685 (+6.8 dB) at Loudest. The cap is Loudest (`MAX_SETTING`, 2.2). The engine's
  `TextToSpeechService` makes one `AudioTrack` per utterance on the session it is given, and
  the session's effect applies to each. The effect compresses what the gain would push past
  full scale. One enhancer is kept per `VoiceGuide` and released on `shutdown` and when the
  setting drops to Normal or below. A device with no enhancer, or an engine that plays its own
  audio and ignores the session, speaks at full engine volume, as at Normal.
- A voice install or a delete-fallback never speaks. Only an explicit library pick auditions.

- The voice prepares the lines `NavEngine.upcomingPrompts` predicts for the current and next
  spoken turn, a "then" included, and the destination's approach line and arrival line when it
  is one of them, at background priority. It replays `update`'s approach bands from where the
  car first reaches each step: the step in hand a second on from the distance to its turn, the
  next one a fix past the turn before it, at the current speed or, past a left or right turn,
  `TURN_PACE_MPS` (5 m/s). A step shorter than its bands says its first line at the real distance
  ("In 650 feet"); the spoken distance moves in 50 ft steps, so where the fix lands picks
  between at most two wordings, and both are prepared. Whether the step after a turn rides on its
  line ("then") depends on the speed at the turn, so the forms at `TURN_PACE_MPS` and at
  `TOWN_PACE_MPS` (15 m/s) or the current speed if faster are both prepared when they differ.
  The step the drive already said as a "then" (`NavState.chainedStep`) gets no lines of its own
  beyond what `update` will say. Asked again whenever the step, the bands said or a speed band
  changes, and after each spoken line.
- Each new set of predicted lines (`NeuralSynth.prepareAll`) replaces the prepares still queued
  from the set before. The one being rendered finishes, unless the new set wants a line with no
  audio before it and no longer has it among its first `URGENT_PREPARES` (2): then it stops at
  its next phrase. One the set leaves out finishes, since the guess can flip back a second later.
- A line asked to be spoken drops every prepare still queued and ends the one being rendered at
  its next phrase, unless that one is the line asked: it renders on, raised, and is played. A
  phrase is one engine call and cannot be cut, so the line waits for the phrase in hand, and the
  worker renders that phrase at the waiting line's priority
  (`PiperSynth.boostBackground`): the default for an imminent turn, the speaking priority
  otherwise. A voice load started by a warm-up or a prepare is raised the same way. A prepared
  line that was on its last phrase is kept.

### 9.2 Foreign scripts

A road name can be in a different script than the guidance language.

- `SpokenScript.forVoice(text, voiceLang, dict)` substitutes a real Latin name from the
  dictionary first, then falls back to ICU transliteration. A run handed to ICU takes in the
  combining marks and zero-width joiners inside its words (Devanagari vowel signs, Thai tone
  marks, Hebrew points), which are not letters: cut at each one, ICU got single consonants and
  the marks stayed in the spoken text. Each voice keeps its own script. ICU
  never romanizes CJK, because it reads Han as pinyin. The dictionary's real name does replace a
  CJK name for a reader of another script (Google's English directions keep Japanese road names
  in kanji); a Han reader (Chinese, Japanese) keeps kanji and kana.
- `SpokenScript.forDisplay` does the same for the banner and step list with no ICU fallback: a
  vowel-less skeleton reads as broken, so an unmapped name keeps its local script.
- The dictionary is the basemap's `name:en` and `name:latin` per road, collected by the pass that
  places the crossing labels, plus `Route.roadNamesLatin` from the obf route.
- The dictionary query re-runs every 2 s until three passes in a row add nothing, because a
  drive starts with low-zoom tiles that carry major roads only. It is a synchronous
  render-thread round trip that materializes every loaded road name on the main thread (Pixel 4a
  at the nav zoom: 100 to 430 features, 14 to 58 ms). When a full pass adds nothing and the
  dictionary is still empty, the region's names are all Latin and the warm-up settles at once.
- The navigation opener is held up to `OPENER_MAX_WAIT_MS` (2.5 s), retrying every 200 ms, until
  the dictionary covers its road, only when it has a letter the speaking voice cannot read
  (`SpokenScript.waitsForLatin`: neither the voice's own script nor Latin). A Russian voice reads
  a Cyrillic street as it is and never waits for a romanization. An opener that waited is said
  without interrupting when the drive spoke a line meanwhile, so it does not cut off the first
  turn's far line.
- Road labels use `roadLabelTextField()`, by Settings > Map > Names on the map (`MapNames`,
  pref `map_names`, issue #738): for a Latin-script UI `coalesce(name:en, name:latin, name)`
  (`english_latin`, the default), `coalesce(name:en, name)` (`english_local`, what Google shows),
  `name` (`local`), or the local name followed by the English one where OpenStreetMap has a
  different one (`local_english`: on one line for a road and for Liberty's line-placed water
  labels (`LINE_PLACED_LABEL_LAYERS`), since a label along a line cannot break, and on two lines
  with the English a step smaller for a point label, by a `format` expression); the local
  `name` for any other UI, in every mode. The basemap's `name:latin` is
  OpenMapTiles' machine romanization where OpenStreetMap has no English name: readable for
  Cyrillic or Greek, a vowel-less skeleton for Hebrew. The mode rides `styleKey`, so a change
  reloads the style. Nav bubbles filter on the canonical `name` and display the chosen form.
- Place, POI and water labels (`PLACE_LABEL_LAYERS`) take the UI language's `name:<lang>` first
  (`placeLabelTextField()`), then the same fallback chain as the roads; `local` is `name` alone.
  Place names are data and are never transliterated by Vela.
- `SpokenScript.applyDict` returns in O(length) when the text has no character the reader cannot
  read, and digests each dictionary once per instance. A full scan twice per fix was a 60 ms
  main-thread stall at 1 Hz.

### 9.3 Dictation

Two tiers, both keyless.

- Tier 1, in process: `AsrRecognizer` over the same sherpa-onnx runtime, with three downloadable
  engines (`AsrEngine`): Whisper tiny int8 multilingual (58 MB, the default for English), Whisper
  base and small (91 and 222 MB, the same 99 languages, base the default for any other app
  language, `AsrEngine.defaultFor`, since tiny is too weak outside English), SenseVoice (154 MB;
  en, zh, ja, ko, yue) and Moonshine (101 MB, English). Each archive carries its own Silero VAD.
  Recognizers cache on `"<engineId>|<lang>"`. Whisper is pinned to the app language: auto-detect
  transcribes noisy far-field audio into the wrong script. Recording takes
  `AUDIOFOCUS_GAIN_TRANSIENT`, so media pauses instead of ducking.
- Tier 2, handoff: `ACTION_RECOGNIZE_SPEECH` to an installed voice-input app, which records, so
  Vela needs no microphone permission for it. Only apps that register the activity count; an IME
  or a `RecognitionService` cannot be launched this way. The component is the user's pinned one,
  then Android's default, then the first installed app, so the system chooser never interrupts.

`RECORD_AUDIO` is requested at the point of use. `listen()` returns a typed result (`Text`,
`NoSpeech`, `Failed(reason)`) and the UI explains every failure.

Sounds-like street names. Tier 1 writes a street name the way it heard it, often split and
spelled by sound ("Kur fürsten damm"). `MapViewModel.applyVoiceQuery` reads it twice with
`VoiceStreetRetry`:

- Before the search: when the whole transcript, house numbers aside, sounds like one street near
  the search center (`SoundsLike.rewrite` with `whole`), that street's name is put in the search
  field and searched. Google and the downloaded index both answer a misheard name with something
  (near Davis, "Sicka more Lane" got 17 places from Google and "Sickamore Lain" 30 from the index), so a retry on empty results alone would rarely run.
- After it: when the search ends with no results, the words that sound like a street are swapped
  for its name once and searched again. A search that found anything is never retried, and the
  retry is never retried.
- Tier 2 hands over through `fillQuery` and gets neither.
- `setprop debug.vela.tune.voiceText "<words>"` (adb only) makes tier 1 return those words as
  heard, so the voice search can be tested on a phone without speaking.

- Candidates are the street names within `RADIUS_M` (3,000 m, a box) of the search center: the
  `transportation_name` features of the basemap tiles the map has loaded (`name` and
  `name:latin`, read once per retry, none below zoom 12), the z14 street tiles around the center
  whatever the map's zoom (`RoadNameTiles.namesNear`, the `NAMES_NEAR_TILES` (9) nearest the
  center, each given 1.5 s), and the downloaded address index and place packs
  (`OfflineAddressStore.streetNamesNear`, at most 5,000). Zoomed out, the loaded tiles hold only
  the major roads' names. The street tiles are read from a downloaded basemap, else OpenFreeMap,
  and start loading when the capture opens (`VoiceStreetRetry.warm`), so they are in hand by
  the time the words are. The map's names are read on
  the main thread, so each voice search pays that query once (timed in the `VelaSearch` "voice
  street names" line).
- `core/search/SoundsLike.rewrite` compares Kölner Phonetik codes. Each word alone, runs of two
  and three adjacent words, and the whole transcript are tried with the spaces removed. A word
  with a digit is never in a run. Words outside the run stay where they were.
- A run matches a street when the codes are equal, the code has at least `MIN_CODE` (5) digits,
  the name has at least `MIN_LETTERS` (6) letters, the spelling is within a third of the run's
  letters (two edits at least), and the run is not already that street's name as spelled,
  accents kept: "Hörsterdamm" heard for Horsterdamm is still put right, for a search that does
  not fold accents.
- Several streets with the run's code: the closest spelling wins when it is the run's letters
  exactly or `CLEAR_MARGIN` (2) edits closer than the next. Otherwise there is no rewrite. The
  run covering the most letters wins, and two different rewrites that tie give none.
- Languages: every app language written in Latin script (`SoundsLike.LANGS`). Kölner Phonetik is
  German's; elsewhere its consonant classes serve as a general key. Arabic, Greek, Hebrew, Hindi,
  Japanese, Russian, Thai, Ukrainian and Chinese get no retry.

The model load is crash-sentineled: a truncated or corrupt archive makes sherpa-onnx abort
natively, which cannot be caught, and warm-up runs at startup, so a bad model would crash every
launch. A strike counter is raised before
every native load and cleared after. Two stranded loads quarantine that engine and delete only
its directory. One is forgiven, because a process killed mid-load strands the counter too.

### 9.4 Interface language

The picker has 22 languages (`AppLocale.SUPPORTED`). Thai (`th`) has the full interface, its own spoken
guidance (`ThNavStrings`) and the phone's own Thai voice; Google is still asked in English for
Thai, because `SearchParser` has no Thai open and closed words yet. Estonian (`et`) and Maltese (`mt`) have
partial translations from Weblate and English spoken guidance. Romanian (`ro`) has a partial translation, its own
spoken guidance (`RoNavStrings`) and the Mihai Piper voice. Persian (`fa`) has the full interface,
its own spoken guidance (`FaNavStrings`, Persian digits) and the Ganji Adabi Piper voice; like Thai,
Google is asked in English. Hebrew and Persian lay out right to left: `MainActivity` also
provides `LocalLayoutDirection` from the app locale. Vazirmatn ships as a font choice (`AppFont`).

`AppLocale` holds the language (empty means follow the system). `AppLocale.wrap` puts the
language and `AdaptiveDensity`'s density (10.3) into one override `Configuration` that sets only
those fields. Everything else follows the live configuration: `configChanges` keeps the Activity
through rotation and picture-in-picture, and a full copy would hold the window size it was created
with. When following the system it also restores the default locale list
(`LocaleList.setDefault`) to the wrapped context's own, read at each wrap: the override is
process-global and otherwise leaves date formatting and the scrape's `hl` in the previous
language, and a phone language changed while Vela runs is the one restored.

From a language change on, new text is in the new language, with no restart and a running drive
left running:

- The screen: `MainActivity.attachBaseContext` wraps the Activity, and a change calls `recreate()`.
- Everything else reads `AppLocale.appResources`, the Application's own base context wrapped the
  same way. `VelaApp.getResources` returns it, so every holder given the application context
  (status lines, spoken alerts, `NavController`) reads it. `NavigationService`,
  `TransitGuideService` and `DownloadService` return it from `getResources` too: a service's own
  context is in the phone's language. Car text goes through `CarContext.appString`, which reads
  it: the car context takes the head unit's configuration, language included.
- A change builds a new `appResources` before the Activity re-creates, and `AppLocale.changes`
  redraws the car screen on top. Text already made keeps its language: a status line already up,
  or a planned route's turns.
- The language lives in the resources' override configuration. Android rebuilds resources from
  it after a rotation, a theme overlay or a phone language change, so an in-place
  `Resources.updateConfiguration` would be undone by each of them.

The directions language (`AppLocale.directions`, key `directions_language`) is empty by default,
which means the same as the app. Set, it replaces the app language for `NavStringsRegistry`, so
turn text on the banner and in speech, the voice's target language, the Voice library's
suggested voice and the Vela voice id follow it. Menus, transit walk lines from `strings.xml`
and the scrape keep the app language. Changing it needs no `recreate()`. A route already
planned keeps the instructions it was built with.

- Strings live in `res/values/strings.xml` (US English) plus one folder per translated language.
  `values-en-rGB` carries only the strings whose British wording differs.
- Counts use `<plurals>` with each language's CLDR categories.
- A string that doubles as a logic key is not in `strings.xml`. Where a display label and a logic
  key must both exist they are split, and the key stays English.
- The scrape's `hl` follows the app language only where a status keyword table exists
  (`SearchParser.STATUS_LANGS`). Any other locale stays `hl=en`, because an unreadable status
  string leaves open/closed null. `gl` follows the phone's region.
- Hyphenated language codes resolve through `Locale.forLanguageTag`. `Locale(String)` makes a
  bogus lowercase language that matches nothing.
- Names, streets and reviews are data and are never translated.
- The repository is US English. The exceptions are `values-en-rGB` and data strings that match
  a foreign source's spelling (OSM's `neighbourhood` place class, OSM tag values such as
  `fitness_centre`, the MOTIS wire field `cancelled`), marked where they appear.

- Clock: Settings > Appearance > Clock (`clock_mode`) is the device's 12/24-hour setting, or
  either for Vela alone. `Clock24.on` and `ClockFormat.use24h` carry it, and `ClockFormat.locale`
  the app language, refreshed on every resume. Every time Vela shows follows it, whatever clock
  the language prefers, in the language's own pattern from `ClockFormat.pattern`
  (`getBestDateTimePattern`, "hm" or "Hm"): "7:30 PM", "下午7:30", "午後7:30", Finnish "19.30".
  That is the route time picker, the chosen time, the departure and arrival windows, the drive's
  arrival clock, transit times, the opening-hours warning and trip timestamps (with the date,
  "yMMMd" plus the time). A flexible day period ("B") becomes the plain AM/PM, which java.time
  before Android 14 cannot read. Transit directions times come from the payload's epoch and time
  zone (`ClockFormat.at`); `ClockFormat.show` rewrites the text of the one page still fetched in
  English, Google's stop-board fallback.
- Calendar: the Depart at and Arrive by date picker is drawn in `AppLocale.calendarLocale()`.
  Month and day names follow the app language; the first day of the week follows the device's
  region, read from `Resources.getSystem()`. A picked language has no region, and alone it takes
  the language's home region ("en" starts weeks on Sunday). A language that names a region
  (`pt-BR`, `zh-TW`) keeps it for the names and gets the device's as the `rg` keyword. The
  device's `fw` (Android 14's first day of week) and `rg` keywords carry over, its `nu` digits do
  not. Following the system, the picker takes the device locale whole.

### 9.5 Query intents

Every submitted query, typed or dictated, goes through `core/search/QueryIntents.parse(text,
lang)` first: Home, Work, NavigateTo, Route(from, to), Search with filler stripped, or Eta. Null
means a plain search, so the parser cannot make a query worse. Word tables cover every app
language but Estonian, Maltese, Thai and Persian, with English as a fallback in each.

- A bare verb counts only before home or work or an explicit "from A to B".
- The Home and Work chips (`openShortcut`, through `selectContactPlace`) and the typed or
  spoken intent (`selectPlace(lookup = false)`) open the same bare place:
  `Place(id, name = the chip's label, location, address)`, so a stop, origin or destination
  picked from them is named "Home" or "Work". Nothing is asked about it: no details search,
  reviews, photos or departures. A lookup searches "Home <address>" on Google and can dress Home
  as the business there.
- A bare "X to Y" is a route only when X is not a question word or a verb.
- `routeBetween` runs the whole phrase as a search first, so a place whose name contains "to"
  stays a place.
- Eta, during a drive, shows "About 6 h 16 min to go" (`formatDuration`) and says it in words
  (`spokenDuration`: "About 6 hours 16 minutes to go"; other languages the platform's full unit
  names), since the voice read the short units letter by letter.

A fuzzy pass runs after the exact passes miss, in spaced languages only. Tolerance is per word
and only over the vocabulary, never the free text. Accents fold. One edit is allowed from four
letters in a leading or trailing phrase and from five in a whole-phrase match, two from eight. A
single-word phrase never fuzzes, and a multi-word phrase must match word for word, so "home
depot" cannot collapse to "home".

---

## 10. User interface

### 10.1 Sheet physics

The place sheet, the results sheet and both route pickers share one drag grammar. A new sheet
reuses it.

- The sheet is a hand-driven `Animatable` (the height for the sheets, the body height for the
  pickers), dragged 1:1 from the handle and, through a nested-scroll connection, from content
  scrolled to its top.
- Every drag goes through `sheetDragGestures` (`ui/place/PlaceSheet.kt`). It tracks velocity on
  integrated drag deltas, because `change.position` is local to a node that moves as the sheet
  resizes and reads as zero. The release velocity is the larger of the tracked value and travel
  over time.
- Release projects the fling with `exponentialDecay(frictionMultiplier = 1.6f)` and takes the
  detent nearest the projected end. A release faster than `FLING_COMMIT_DPS` (180 dp/s) moves at
  least one detent in its direction.
- When the coast reaches the detent, the sheet rides `animateDecay` with the `Animatable` bounds
  clamped there, so the detent stops the coast. Otherwise it settles on a spring. The
  Google-style picker always settles on the spring.
- The animated value is read in a layout or `graphicsLayer` block, never in composition, so a
  frame re-measures the sheet without recomposing it.
- A scrollable region with zero scroll range never starts a drag. A minimized card whose content
  fits has its own drag surface.
- `SheetFold` folds a section with the sheet's own height fraction. Its fade uses
  `CompositingStrategy.ModulateAlpha`: a plain alpha below 1 renders offscreen, which cost 20 ms
  of GPU per frame on a Pixel 4a (frame p50 32.1 ms against 16.7 ms).
- A map pan minimizes the sheets. `onUserPan` fires for a gesture camera move only, never a
  programmatic one, and not in picture-in-picture.
- A sheet that takes a tick (`minimizeTick`) remembers the value it mounted with. A
  `LaunchedEffect` also runs on first composition, and a remounted sheet would replay a stale
  tick.

### 10.2 Chrome

#### Layout rules

- Nothing above the place sheet's action pills moves after the first frame. The photo strip and
  the rating row reserve their space while `detailsLoading` is true and the place has a non-blank
  `category`. The test is on the category because a place tapped on the open places layer has no
  Google id until details land.
- The place sheet's tab row is always a `ScrollableTabRow`, so each tab is as wide as its label.
  A fixed row clips long labels at large font sizes.
- Chrome hides on the sheet's measured top edge (`SheetEdge`), not on the expanded flag. A short
  place flips the flag while its wrap-capped card never grows.
- Top-of-map cards (status, downloads, the update card, notices, the faster-route offer) stack in
  one top-center column, each with its own dismiss. During a drive the column hangs off the turn
  card's measured bottom edge (`navBannerBottomPx`). The cards (`clearOfSideNavBar`, on each card
  because the column is in `MapScreen`) and the layers button keep clear of the navigation bar
  like the other map buttons: with the bar on the side (landscape on Android 8 head units and
  older phones, #953) the update card's button and the layers button sat under it. The compass,
  which MapLibre places from the map's own edge, adds the bar's width to its right margin.
  In dark mode the stack's cards (downloads, the update card, notices) take
  secondaryContainer mixed 10% toward its on-color (`mapCardContainer`): 2.0:1 against a dark map,
  text 6:1. Under Material You the mix is of the wallpaper's own pair. Their text buttons take the
  card's own text color: teal on the card measured 3.2:1. The faster-route offer and the heads-up
  cards take the sheet's surface (`SheetPalette`), as Google Maps draws its timed prompts on its
  surface color; in dark mode a tinted offer sat a shade off the turn card.
- A prompt that goes away by itself (the faster-route offer, a timed heads-up card, the
  tap-to-stop offer) has Google Maps' timed-prompt buttons (`TimedPromptButton`,
  `ui/PromptCountdown.kt`), and the time left is drawn on the button whose action happens at
  zero, whichever that is. One `PromptCountdown` per prompt (`rememberPromptCountdown`) drives it.
  - Each button is a pill 56 dp tall, its label `titleSmall` on up to two lines. The dismiss is
    the quiet pill with an X, 80 dp wide (`TimedCloseButton`); its label ("Dismiss", "Got it") is
    for TalkBack only. It comes first, and the action pills share the rest of the row, 8 dp apart.
    Google Maps writes "No thanks" on a pill as wide as the action; the X leaves a long action
    label (a voice download with its name and size) room for one line. The action is the filled `primary` pill. The quiet pill is the card's on-color at 10% over the card, a step off
    whatever color the card is, so it never matches the card under Material You.
  - The clock is a shade that runs across the counting pill from its start edge, under the label.
    The prompt acts when it reaches the far edge. Google Maps 26.46 draws its prompt timer the same
    way: a horizontal progress bar at alpha 0.16 in its on-neutral color, clipped from the left, on
    the button that is the default, which can be "No thanks".
  - The shade (`timerShade`) is black or white, whichever moves the pill away from its label, at
    the least alpha from 16% that sets it 1.6:1 off the pill, up to 60%. A pill too near black or
    white for that (the quiet pill on a white or near-black card) takes the label's own color
    instead, as far as the label keeps 4.5:1. Google's fixed 16% left the shade 1.11:1 on Switch in
    dark mode.
  - Contrast (WCAG), measured on the Android 14 emulator in Vela's light and dark themes: the
    quiet pill against its card 1.21 to 1.30, the primary pill 3.15 to 7.4, the shade against the
    rest of the pill 1.60 to 1.64 on every pill. Labels 4.5 or more on every pill, shaded or not.
  - The clock counts frame time and ignores the animator duration scale. An `Animatable` tween
    runs for its duration times that scale, so with "Remove animations" on a timed card went at
    once. With animations removed the shade steps once a second.
  - It draws in the draw phase from the time the clock writes. Only the TalkBack label, "Dismiss,
    automatically in N seconds" or "Switch, automatically in N seconds" in whole seconds,
    recomposes the button that carries it.
  - The clock restarts on its `restartKey` or a new duration, never on a recomposition. `held`
    stops it and it resumes where it stopped. Both controls carry `dpadHighlight`, and OK on
    either acts.
- In landscape, route and drive chrome is a left column. Both sheets, the route pickers, the
  endpoints card, the turn card and the nav bar take a start alignment plus
  `landscapeColumn(...)`, which caps the width at `sidePanelWidth()` and pads the display cutout
  and the navigation bar on the start edge (in a right-to-left language the column is on the
  right, where a side navigation bar is). The camera takes `cameraLeftInset` in place of a bottom inset, the route
  chooser's collapsed too (a short screen opens it collapsed). A bounds fit's own padding
  replaces the map's, so the route, transit and results fits pad with `fitPaddingBeside`: the
  column on the left, no top inset (the endpoints card is in the column), and the map buttons'
  width on the right. New route or drive chrome without this spans the screen.
- The drive bar's arrival time goes white, the color of no live traffic, after
  `TRAFFIC_STALE_MS` (2 min) with the app offline (`MapUiState.offline`, itself latched 3 s), and
  keeps its figure (`MapUiState.etaTraffic`, `NavSession.trafficStale`). Online again, the
  color comes back at once and `onNetworkBack(staleTraffic = true)` re-checks on the next fix, on
  any route, for fresh traffic. A lost network runs the offline check again `LOST_RECHECK_MS`
  (2 s) later: Android can still name the lost network as active during `onLost`, and Wi-Fi
  turned off mid-drive never latched offline.
- Mixed figures in one line (the drive bar's "15.3 mi · 20:45", the place page's "496 m · Grocery
  store" and holiday hours) put each part in a first-strong isolate (`bidiIsolate`,
  U+2068..U+2069), so in a right-to-left language a unit stays beside its number.
- `sidePanelWidth()` is 0.56 of the screen width, between `SIDE_PANEL_WIDTH_MIN` (400 dp) and
  `SIDE_PANEL_WIDTH_MAX` (600 dp).
- Picture-in-picture: a 3:4 window, expandable to 9:16 from Android 13 (`setExpandedAspectRatio`).
  Everything after the map call is inside one `if (!pipUi)` gate. The map's
  compass and all gestures are off in PiP, because the system's taps on the window reach the map
  as gestures and detach the follow camera. No PiP while a car session is up
  (`CarBridge.liveState`): the phone's map would render beside the car's. A window already open
  when a session starts stays and shows the car card's compact form (10.6). Both PiP layouts name
  the turn by the road it enters (`pipRoad`): `Maneuver.road`, shortened, as the card and the
  voice name it, else the route number. Off the route both lead as the turn card does
  (`CardSteps.lead`): the refresh glyph and "Rerouting", or the no-signal glyph, "No signal" and
  where the route is, with no turn and no distance.
- Over the lock screen: while a drive runs and is not paused, and Settings > Navigation "Show the
  drive on the lock screen" is on (`LockScreenNav`, on by default), `MainActivity` shows over the
  lock screen (`setShowWhenLocked`; the window flag on Android 8.0), so the power button wakes the
  phone to the route instead of the PIN prompt. Paused or ended, the lock screen covers the app
  again. A drive's chrome has no way to Settings except the no-voice pill, and over a locked phone
  `openSettings` runs only after `requestDismissKeyguard` succeeds.
- Wake for turns: with "Wake the screen before each turn" on (`LockScreenNav.wake`, on by
  default, shown only under the switch above), a driving route that is not paused, no car session
  (`CarBridge.live`) and the screen off, the screen lights when the next turn is under
  `WAKE_LEAD_S` (25 s) away at the route's pace (remaining distance over remaining time), clamped
  to `WAKE_MIN_M` (200 m) and `WAKE_MAX_M` (1000 m) (`turnNear`). Once per step. It takes a
  `SCREEN_BRIGHT_WAKE_LOCK` with `ACQUIRE_CAUSES_WAKEUP` (permission `WAKE_LOCK`), held until
  `WAKE_AFTER_MS` (4 s) after the step's turn stops being near, at most `WAKE_MAX_MS` (2 min); a
  near turn while it is still lit extends it. The screen then goes dark at the phone's own screen
  timeout, counted from the wake: an app cannot switch the screen off. The window's keep-awake
  flag comes off for the wake, or the screen would stay on for the rest of the drive, and goes
  back on the next touch or a power-button wake (a screen-on more than 2 s after the wake).
  A screen lit this way shows the glance screen (`nav/TurnGlance`, over everything in `VelaRoot`,
  while `LockScreenNav.glance`): black, the turn glyph at 140 dp, the distance at 64 sp, the
  instruction, the lanes, and "then" with the next glyph when `isCompoundNext` (past a
  roundabout's own exit step, `CardSteps`). Off the route it shows what the turn card shows
  there (`CardSteps.offLine`): the refresh glyph and "rerouting", or the no-signal glyph, "No
  signal" and where the route is, with no turn, lanes or "then". A touch, any key
  but volume (`MainActivity.dispatchKeyEvent`) or a power-button wake brings back the whole drive.
  Android 14 logs "Allowing device wake-up without android.permission.TURN_SCREEN_ON" and wakes.
- `MapScreen` takes no new call or parameter. It is at the JVM method-size limit ("Method too
  large" in the debug compile) and at ART's verifier limit, which fails on the phone. New
  floating pieces go in `MapFloaters` (the replay controls, the Street View preview, driving
  mode's chrome, the map keys' crosshair), `NavCorner` (the speed box and Re-center) or
  `LayersCorner` (the layers button and its panel), each of which decides for itself when to
  draw.

- UI font: Settings > Appearance > Font offers Google Sans Flex (the default; SIL OFL 1.1, in
  `res/font`, license in `assets/licenses`), the system font (pref `ui_font_system`), or a
  user file (`filesDir/fonts/ui.ttf`), through `velaTypography(family)`. Scripts Flex lacks
  fall through to the system font.

#### Browse map

- Landscape browse chrome is one line. The condition (`landscapeOneLine`) does not include
  `!searchOpen`: focusing the bar flips `searchOpen`, and moving the bar to another subtree would
  remount and blur it, which flips `searchOpen` back.
- The search page's full-size background (`SheetPalette.bg`) is drawn while `searchOpen`, except
  under `SearchGates.pickingResults`: a search submitted while picking a stop or an endpoint
  shows its results sheet over the map, and the background drawn there read as a black map
  under the results (issue 737).
- In landscape the place card may fill the height, the search bar hides while the place panel or
  the results list is up, and "Search this area" centers in the map beside the panel.
- The locate, parking and layers buttons share `mapButtonColor`, `mapButtonInk` and
  `mapButtonRing`: a gray circle (`#3C4043`) with a white glyph and a faint ring in the dark
  themes, white with a gray ring in light, `primaryContainer` and no ring under wallpaper colors.
  The locate glyph is blue. A saved parking spot tints the glyph, not the button. Their centers all sit 44 dp from the screen's end
  (a 56 dp button at 16 dp; the 42 dp layers button at 23 dp, the 48 dp parking button at 20
  dp, the compass at 44 dp less half the stock image), so the four line up when they stack
  in landscape. The compass view is 48 dp whatever image it shows, so the drive compass, whose
  56 dp image is scaled into it, sits at 20 dp under the drive's column, on the same line.
- Browsing with the zoom buttons shown ("Prefer buttons over swipes" or a D-pad), when the
  buttons' top with the minimized results lift (`chromeLift`, 76 dp) would reach within 8 dp of
  the compass's bottom, the compass moves `COMPASS_BESIDE_ZOOM_DP` (64 dp) in, beside them. A
  landscape phone always meets this. The worst case decides, so the compass stays put when the
  results bar comes and goes.
- The layers button (`LayersCorner`, `ui/map/LayersPanel.kt`) opens a `VelaMenu` of picture
  tiles, four to a row, with a label under each. Three groups: Map type has the five looks
  (`MapStyle`, the same pick as Settings > Appearance > Map look) and Satellite; Map details has
  traffic, transit lines, terrain and 3D buildings; Place icons has Vela data, Google and Both
  (`MapPoiPrefs.placesSource`); with Google off, Vela data shows chosen and the other two are
  grayed (5.1). The "Use Vela without Google" switch stays a row under them,
  then the "Driving mode" and "Measure distance" rows. Every tile flips the holder Settings flips (`MapLook`, `SatelliteLayer`, `Traffic`, `TransitLayer`,
  `Topography`, `Buildings3d`, `GoogleFree`). The chosen or on tile has a 2.5 dp `primary` ring on
  its picture and a `primary` label. Map type is one choice: picking a look while satellite is on
  turns satellite off, and the satellite tile toggles. A look's picture is drawn in Compose from
  that look's own land, water, park, building and road colors (the Vela look's follow the map
  theme: light, dark or AMOLED); satellite is a drawn green and gray patch; a detail tile is the
  app's glyph for it on a disc that fills `primary` while on. The button takes `primary` while
  satellite, traffic, transit or terrain is on. The gate that shows the button stays in
  `MapScreen`: on the browse map, and beside a place sheet whose measured top edge clears the
  button (`SheetEdge`, in landscape always); never with search, directions, the area picker, a
  drive, a replay, driving mode, Choose on map or Street View (open or loading, from a place, a
  link or a map tap) up, nor over the results list in portrait.
- `VelaProgressBar` (`ui/VelaProgress.kt`) is the only progress bar: rounded ends, null progress
  means indeterminate. `VelaProgressBarOf` takes the value as a lambda, so an animating bar is
  read in the draw phase.
- The replay controls have a grab bar and drag up and down the screen.

`CategoryChipsPref` (Settings > Map): the chip row, one "Categories" chip that opens them in a
`VelaMenu`, or none. Decided inside `CategoryChips`. The row shows `QuickCategories.all()` in
the user's order and ends with a More chip (`MoreCategoriesChip`), a `VelaMenu` of every chip in
the catalog, the ones switched off included; a pick runs that search. The one-button menu lists
`all()` only. The row scrolls out to the screen edges, past the top chrome's 12 dp side
padding, with its first chip in line with the search bar. In landscape, beside the bar, only
its end runs out. A navigation bar on the side ends the row at its edge, and focus on the first
or last chip scrolls the row all the way to that end.

#### Drive chrome

- The nav bar is flush with the screen's bottom edge, top corners rounded. `navBarLook()` sets
  its colors: white with dark inks in the light theme, `NavBarColor` (`#101214`) with light inks
  in the dark themes, the theme's `surfaceContainerHigh` with its own inks under wallpaper
  colors. The step sheet it opens into follows through `LocalStepsOnDark`.
- The bar holds End, the trip figures and a right slot. End and Pause are 60 dp ringed
  `NavBarButton`s. `FitDuration` sets the time's digits semibold and its units regular and
  shrinks to fit, with distance and arrival beneath. Each shrinking line starts its fit over when
  its shape changes (`fitShape`: the digits read as 0, so a unit or a word changes it), not on
  each tick of its figures, which drew it full size and cut off for a frame each time. The time
  takes the grade of the trip ahead
  (4.2, Traffic grade; `MapUiState.etaTraffic`, `TripTraffic`): `TrafficRed`, `TrafficAmber`, or green
  (`#4CAF50` on a dark bar, `#188038` on a light one), and the bar's ink with no grade. The
  handle is a flat grab bar that also opens the step list on a tap.
- The floating buttons (`NavFab`: overview, mute, search) and `NavRecenterPill` wear the bar's
  colors, or `primaryContainer` when `wallpaperColorsInUse()` is true. That requires the Material
  You setting on and a phone scheme that passed the sanity check. Where the scheme fell back to
  Vela's own, a wallpaper-colored button would come out teal.
- Pause sits in the bar's right slot when `PauseInBar` is on (pref `nav_pause_in_bar`, default
  on) and the device is not keypad-first. The right-edge stack then has the speaker button
  (`NavVoiceButton`): the glyph is the voice mode, and a tap slides the three choices out beside
  it for 6 s, the current one filled.
- The step-list button takes the slot when `PreferButtons` is on (pref `prefer_buttons`, default
  off) or the device is keypad-first. With both wanted the bar carries both and the figures
  shrink. With neither, the slot is a 54 dp spacer that keeps the figures centered against End.
- With pause out of the bar, the stack has `NavHoldControls`: one 56 dp button for pause and
  mute. On a running drive the first tap slides the three voice choices out beside it for
  `OPEN_MS` (6 s), on, alerts only and off with the current one filled, and a second tap pauses.
  While paused, one tap resumes. A long press steps the voice (on, alerts only, off). The
  slide-out is the key path to the voice. The glyph shows pause or resume, the accent fill a held
  drive, a crossed speaker a muted one, a bell "Alerts only" (4.9).
- The "Then" tab hangs off the live turn card's lower left, a shade darker than the card, and
  names the next step in its short form (`NavStrings.cue`, 9.1), in up to two lines. A swiped-ahead step has none, as on Google's card. The card's lower-left corner is square while the tab shows, and the lower-right too when
  the tab is as wide as the card. Both widths are measured.
- In portrait the turn card and its "Then" tab stay within `BANNER_MAX_FRACTION` (a third) of the
  screen height. Past it the card's font scale steps down, by `BANNER_FIT_STEP` (0.9) or down to
  `BANNER_FIT_MIN_STEP` (0.7) for a card far over, never below the default text size, and tries
  one step back up at each new maneuver, never within one, so it cannot flip between two sizes.
  The distance is one line that shrinks to fit beside the road's shield (`FitText`, started over
  when its length changes, not on every tick). The instruction stops at `BANNER_HEADLINE_LINES`
  (3) lines.
- Glance layout (`TurnCardText.of`, `core/nav`): when the step can be taken apart, the card is
  placed as Google's card is (compared step by step on a Davis to Sacramento route, 2026-11-25):
  a 72 dp glyph near the card's edge (6 dp start padding and gap), then a column of the distance
  (`titleLarge` at 26 sp, regular weight) with the current road's shield beside it (not on a
  swiped-ahead step, whose card is about a turn down the road: `currentShield`), the chips
  row, and one large line (28 sp; a road in medium weight, a sign's towns regular,
  `TurnCardText.towns`; `titleLarge` when compact; at most 2 lines) for where you are going: the
  sizes of Google's text, measured on a 4a. Each name's closing street word is drawn at 0.6 em
  (`RoadNameShort.trailingType`: "Russell Blvd"), tied to the name's last word by a no-break space
  so a wrap never leaves it alone. For a turn whose text contains
  `Maneuver.road` whole-word, that line is the road, with the words after it small below (at
  most 1 line); the words before it are not shown, except at a roundabout, where they carry the
  exit number (at most 2 lines). Otherwise, when the language gives the sign destinations
  (`NavStrings.signDestination`, the text after " toward "; English and Romanian), they are split
  on ":" and ",", minus any that is a chip (a route number compared as letters and digits, a
  direction letter allowed), and joined with " / " as Google writes them. A street among them
  (`RoadNameShort.isStreet`: a street word, long or short, after its first word) is shortened and
  goes on the chips row after the exit tab (`TurnCardText.signRoads`: "519B J St"); the towns are
  the large line ("Downtown", "Sacramento / Reno"), as many as fit on one line and the first at
  least, so "Sacramento / South Lake Tahoe" shows "Sacramento" as Google's card does. The voice
  reads the whole sign. A sign with streets only puts
  them in the large line. A sign that named only the chips leaves the line out. Depart, the
  arrival, rerouting and a step neither rule fits keep the sentence layout above. In the glance
  layout the arrow carries the whole instruction as its content description and the large lines
  are hidden from TalkBack, so a screen reader still hears "Turn right onto J St". The voice is
  unchanged.
- The exit tab (`SignChip`) is Google's: the number alone in an outlined box with a small arrow
  toward the exit's side (`exitOnLeft` from the maneuver type), on the card and in the step
  list. Beside a route shield the direction is the language's word (`NavStrings.shieldDirection`:
  "NORTH" in English, the letter where a language has none). On the card both take the card's
  text color, the direction word too (it is 70 percent in the step list).
- The live card is Google's green (`NavBannerGreen`, #00654F), or its night teal
  (`NavBannerTeal`, #015F61) while the map is dark (`isMapDark`), and its "Then" tab is #005643 by
  day and #005153 at night (the night tab sampled off Google Maps, the day one the day green
  darkened by the same ratio). A swiped-ahead step is Google's preview gray (`NavPreviewGray`,
  #5F6368) with no "Preview" line, as on Google's card; a screen reader hears "Preview, tap to
  resume" as the card's state. All of them carry white text in Vela's own light, dark and AMOLED
  themes. With Material You colors in use (`wallpaperColorsInUse`) the card takes the
  wallpaper's: the live card `primaryContainer` with its ink, a swiped-ahead step
  `surfaceVariant` with its ink, the "Then" tab the card's color 15 percent toward black, the
  lane strip black at 22 percent over either, and the unlit lane arrows halfway between the ink
  and the strip.
- A drive's first step shows Google's straight arrow with a dashed tail (`HeadToward` in
  `StepsSheet.kt`).
  The lane strip under a preview is #474747 (`NavPreviewStrip`), under the live card black at 22
  percent, and the card's unlit lane arrows are #909090.
- Lanes (`LaneDiagram`, or `LaneGuide` for the count-based hint) sit on a strip across the card's
  foot, centered, as on Google's card; in both layouts.
  The arrows are Google's, measured off its card (`laneGlyphs`), in units of a glyph 97 tall: one
  px to the unit on a 420 dpi screen (2.625 units to the dp), so 37 dp on the card, 24 dp on the compact card of a short
  screen (under 500 dp tall, as in landscape) and 21 dp in the step list. Lanes are 83
  apart, the stroke is 10.1 with a square-cut foot, and every head is a 90 degree chevron with sides
  of 19.2, a sharp point and the corners of its barb ends rounded on a radius of 3.3
  (`laneHeadOutline`). A straight arrow reaches 96.8. A turn bends 90 degrees at 48.5 on a radius of
  8 and its tip is 56.3 out. A slight turn bends 45 degrees at 50.6 on a radius of 20 and its tip is
  at (42.5, 93). A sharp turn bends 135 degrees at 37.3 and its head points down and out at the
  foot. A U-turn goes left, up to 52, over a half circle of radius 12.5 and down to a head at 10.
  Every arrow a lane allows is its own whole
  glyph on the lane's center, and they are drawn over one another with the lit one last, so a turn
  looks the same in every lane. In a valid lane only the arrow nearest the maneuver's direction
  lights, and only when it is within one step of it (`laneBucket`: a slight or sharp arrow for a
  turn), so a lane marked valid with no arrow that way stays dim. When no lane at all has an arrow
  within a step of a turn, the data left the turn's lane unmarked, and each valid lane draws the
  turn's arrow too, lit: the lane the voice names ("use the right lane"). When the maneuver's type
  has no side (a merge, a roundabout, arriving) every arrow of a valid lane lights; other lanes are
  dim (`TurnCard.laneArrows`, whose list form the car's lanes use too). Glyphs
  reach past their lane to the side, inside the row's 8 dp
  ends. The card's strip has 26 above the glyphs and 25 under the foot, where a dim dash 5 wide
  parts the lanes: 56 dp in all. No two heads of one lane touch (`LaneGlyphTest`). Every lane is
  drawn. A row wider than the room it has draws smaller (`laneUnitToFit`): on a 369 dp card eleven
  lanes keep the card's size, and more shrink to fill it. A window of the lanes would cut the
  road's edge off the picture, and with it the count from the edge the voice uses.
- `roadSigns` keeps the ref's label for one route unless the text's has a direction the ref's
  lacks, so the text's "I 80 E" wins over the ref's "I 80" and the shield shows its direction. A sign toward both directions of one route
  ("toward I 5 N, I 5 S") gets one shield with no direction, and the card's line drops both.
- Route shields (`RouteShield`) grow with the font scale up to `SHIELD_MAX_SCALE` (1.6), badge and
  number together, so a number fits its badge at any text size. A fixed badge with font-scaled
  digits cut "113" to "11" at 2.0.
- Away from the car (panned, pinched, previewing a step), `NavRecenterPill` takes the speed box's
  place and the road name hides.
- The road name (`RoadLabel`, pref `road_label`) defaults to `PUCK`: a pill under the arrow,
  clamped to the window, and kept right of the speed readout (`speedBoxRightPx` plus 8 dp)
  whenever its bottom is below the readout's top: with large text the readout is wide and the
  arrow low enough that a long name slid behind it. The other values are `BAR` (centered above
  the bar), `IN_BAR` (the bar's handle row, `barRoadName`, shortened as the pill is) and `OFF`.
- What it says is `core/nav/roadLabelAt`, on the phone and in the car, following the leg's
  renames (`Maneuver.roadAt`). A rename with no name and the same route number as the road in
  effect is a piece the map data has only by its number, and the name stays: the router calls
  it a new road, and the pill showed the bare number partway along a named state route (user
  drive 2026-12-02). Google's card, voice and road label give such a road its name (19th Avenue
  in San Francisco, which is CA 1), with the number only as a shield on the map.
  `roadLabel(name, ref,
  heading)` picks the road's own name when it has one, and its number on an Interstate, on a
  named freeway (`isFreewayName`: the name ends in Freeway or Motorway, or starts with
  Autoroute, Autostrada, Autopista, Autovia or Autobahn), or where the name only says the
  number again ("State Route 9"). An expressway, a parkway or a turnpike keeps its name. The
  number stays on the turn card as the current road's chip. With Road numbers first
  (`RoadNumbers`, issue #836) the number wherever there is one. A road's ID (`isRouteId`) is no
  number, and a name that is only one is no name.
- The road a direction names ("Turn right onto X") is `instructionRoad(name, ref)`: the name,
  the number where there is no name, the number on an Interstate's main line or a named freeway
  (`signedByNumber`, dial `stepsByNumber`), and the number wherever there is one with Road
  numbers first. Google's steps name those two by number ("Merge onto I-80 E", "US-101 N" on the
  Santa Ana Freeway) and a US or state route through a town by its street. A name that is a
  number already (Google's "I-80 E") stays. `RouteGeometry`, `LineNamer`, `ObfRouteEngine`,
  `ValhallaRouter` and `HybridRoute` call it as they phrase a step, so the switch reaches the
  directions from the next route on and the pill at once. The open router's and the region
  file's steps record the same road in `road`, so the turn card, the car and the mini map name
  it as the voice does; a matched or tile-named step keeps the name there. On the captured lines
  the tile census changed 33 of 983 steps and the replay study 4 of 556, each an Interstate or a
  named freeway said by its number (davis-1: "Merge onto I 80"); the recorded drives replay
  unchanged.
- A number is followed by a compass letter when a guide sign gave one: "I 80 E".
  `signedHeading` reads it from the text of the step that entered the road ("toward I 80 East:
  Sacramento"), else from the steps before it that are unnamed or already on that route, up to
  `SIGN_LOOKBACK` (8) steps. The word before the number must be a route prefix. A router that
  sends "I 80 East" as the number or the name is read the same way, as is a name that restates
  the number with a direction. A sign that names both directions ("I 5 North, I 5 South") is
  settled by the leg's bearing, which must be within `HEADING_PICK_DEG` (60) of one of them.
  With no sign, the letter is the one Google's step gave the road (`Maneuver.refHeading`, kept
  while the road keeps that number: `shieldRefAt`). No letter shows after a plain turn onto a
  numbered road that Google's step gives none for, or when the leg runs more than
  `HEADING_MAX_OFF_DEG` (135) from the one signed direction. Bearings are only read on a leg
  of `HEADING_CHECK_MIN_M` (300 m) or more. The letter is never taken from the bearing alone:
  a route signed east can run north. A name never gets a letter.
- "Searching for GPS" sits above the arrow, with bottom center as the fallback before a puck
  position exists.
- Landscape: the turn card and the bar sit in the left column, `NAV_LAND_EDGE_DP` (8 dp) from the
  safe edge. The speed box and the Re-center pill sit just right of the bar's measured right edge
  (`navBarRightPx`). The step list's height floor is 64 dp (200 dp in portrait), so it stops
  under the banner.
- The route bar (`RouteBarStrip`) draws in portrait only and never in PiP. With "Hide when
  nothing is ahead" on (pref `route_bar_hide_empty`, off by default; issue #1058) it also hides
  while its window holds no congestion and no mark (`RouteBar.Model.shown`); off, the empty track
  shows, so a bar the driver turned on never looks broken. It shows the next
  `RouteBar.WINDOW_M` (5,000 m): scaled to a long trip, nearby marks collapse into one pixel.
  Congestion is painted on the track by level; a light and a stop sign are the map's own
  bitmaps (`trafficLightBitmap`, `stopSignBitmap`) on the track, `MINI` (16 dp) tall; cameras,
  crossings and humps are `BADGE` (26 dp) discs beside it with their glyphs (issue #828). A
  speed limit drop (`Mark.LIMIT_DROP`, the top merge priority) is the new limit's sign at badge
  size: a black-edged rectangle in the US, a red-ring disc elsewhere (4.7, the speed box), the
  number sized in dp.
- Search along the route is a page (`NavSearchChips`): the whole screen in portrait, the left
  column over a dimmed map in landscape, where a tap on the dimmed part closes it. It has a
  search field, `QuickCategories.forDrive()` as tiles three to a row with fuel and charging
  first, and the six most recent searches. It is drawn last in `MapScreen`.
- The drive buttons and the speed box use `Modifier.popIn()` (a short scale and fade) when they
  return after the step list closes.

- Road-name pill: its width is the room between the speed readout's right edge
  (`speedBoxRightPx`) plus 8 dp and the FAB column, at least 96 dp. Every name is shortened
  by `RoadNameShort` ("W Covell Blvd"), and the text shrinks to 80 percent before it is
  ellipsized. Only the street word that closes the name is shortened: the last word, or the one
  before a closing direction or a route number ("Rhode Island Ave NE", "County Rd 98"); one inside the
  name stays ("Supreme Court Dr"). A name with a lowercase word English does not use ("Rue de la
  Place") is another language's and stays whole. The turn card and its "then" line shorten the road inside their text the same way
  (`RoadNameShort.inText`, the maneuver's `road`), and so does the car's step and its "Continue
  on" (issue #837). `inText` also cuts a compass word right after a route number to its letter,
  a sign's destination included, as the sign reads ("toward I 80 West" is "toward I 80 W";
  `routeCardinals`, English); a direction word in a town's name stays. The voice keeps the full
  words: it speaks `maneuverText`, not the card.

#### Route picker

- `RoutePicker.googleStyle` (pref `route_picker_google`, Settings > Navigation) is on by default.
  A choice made under the old key `exp_google_chooser` carries over. The calibration field
  `classicRoutePicker` sets the default for anyone who never touched the switch.
- On: `GoogleStyleDirectionsPanel` (`ui/place/GoogleChooser.kt`). The mode is the title, the mode
  tabs carry each mode's time, one summary shows the selected route with the alternates behind an
  "other routes" line and as time bubbles on the map, and a bottom bar has Start and Add stops
  (Share is the header's round button alone, issue #814). It has three states: minimized,
  summary and list. Tapping a step in the list drops
  the picker to the summary, so the map shows the step, and `startNav` clears the previewed
  step.
- Off: the classic `DirectionsPanel`, which lists every route. Transit always uses it.
- The other modes' times on the tabs are fetched in the background when directions open
  (`MapViewModel.prefetchModeEtas`): drive from Google's reply alone (`MapDataSource.driveEta`:
  the fastest of Google's routes in traffic, through the stops when Google's line passes them;
  with Google silent, or a reply that misses a stop, the whole route chain), walk and bike from
  the routers, then transit, a hidden Google page load. One number does not need the matcher, the
  tiles, the turn-ban probes or the lane detail a drive's route build asks for. Dials `modeEtaDrive`, `modeEtaWalk`, `modeEtaBike` and
  `modeEtaTransit` (`ModeEtaDials`, default 1) turn each off; that tab then has a time once it is
  opened.
- Swap (`swapDirections`) flips `directionsReversed`: the place becomes the start and
  `directionsOrigin` (or your position) the end, so on a swapped trip the End row edits the
  origin. "Choose on map" keeps the end as shown in `pickOnMap` (`shownPick`), so the banner and
  its button name the end that was tapped, and `applyMapPick` flips it back to the end to set
  (issue #839). A long press in the pick does the same.
- In drive mode both pickers show one "Avoid" label and four chips: Tolls, Highways, Ferries,
  Cameras. Cameras is the `FlockRouteAlert` switch and refetches through
  `RouteActions.camerasChanged`.
- Start in both pickers can ask about tolls first (4.3, Avoids, Toll warning).
- The endpoints card (`RouteTopCard`) menu has "Add to home screen". Its dialog takes a name (24
  characters), a glyph (`PoiIcons.SHORTCUT_ICON_KEYS`) and a themed look that copies the
  launcher's themed icons (pref `trip_shortcut_themed`), then pins the trip through
  `TripShortcut.pin` (5.7).

#### Spoken street names

Settings > Voice "Say street names" (`ui/SpokenRoadNames`, pref `spoken_road_names`, default on)
is mirrored into the `:core` flag `nav/SpokenRoadNames`, which `NavEngine` reads. Off, the voice
announces the turn without the street. The banner, the step list and the road pill keep the name.

- `Maneuver.instructionNoRoad` is built by the same per-language template as `instruction` with
  the road left out, so the word order stays right. The OSRM, Valhalla, obf and `LineNamer`
  builders fill it. It is null for Google's abbreviated steps, where speech keeps the full
  instruction.
- Every spoken site reads `Maneuver.spokenInstruction()`: the calls in `NavEngine`, plus the nav
  opener and the faster-route line in `NavSession`. Those two keep the named form for their
  banner and card.
- Code that rewrites an instruction after the router built it rewrites both forms, or the switch
  undoes the rewrite. `consolidateExits` does. The traffic-light cue is added at speak time to
  whichever form is spoken (`NavEngine.lightLead`). `SpokenRoadNamesTest` pins both.

#### Live update notification

On API 36 and above the nav notification asks to be promoted to a live update
(`promoteToLiveUpdate` in `service/NavigationService.kt`), which puts the drive in the status
bar chip and on the lock screen.

- It is a `ProgressStyle` scaled to the route's length in meters. The tracker is the nav puck,
  the maneuver glyph is the large icon, the segments are the route's traffic spans, each
  remaining stop is a point, and the chip's critical text is the distance to the next turn.
- The notification leads as the phone's turn card does (`CardSteps.lead`, `NavNotifText`). Off
  the route its title is "Rerouting", or "No signal" and where the route is (`BackToRoute`), with
  no large icon and no chip text: the old route's next turn is the one just missed, and the
  banner a spoken "Rerouting" raises is this notification.
- Below API 36, with no route, or if anything throws, the notification is unchanged.
- The system raises the chip only while the app holds
  `android.permission.POST_PROMOTED_NOTIFICATIONS`, which the user can turn off in the app's
  notification settings. Without it the notification still posts in the shade.
- A drive has this one notification. A line the voice speaks while the app is not visible
  (`VoiceGuide.onPromptAlert`, after the mute check; picture-in-picture counts as visible)
  re-posts it on `vela_nav_turns` (HIGH, no sound, no vibration) without only-alert-once, so it
  drops down as a banner; updates stay on that channel for `ALERT_HOLD_MS` (8 s), then it moves
  back. The system takes a heads-up down as soon
  as its channel drops below HIGH, and its heads-up lasts about 5 s. With the turn channel turned
  off by the user it never moves. A second card per spoken turn (older builds, id 43) put two
  drive notifications in the shade; one is canceled at service start.
- The channel `vela_nav_drive` has DEFAULT importance with no sound and no vibration. A LOW
  channel is filed as silent, and a phone that hides silent notifications on the lock screen
  would hide the drive there. A channel's importance is fixed once it exists, so the old LOW
  channel is deleted on first run.

### 10.3 D-pad operation

The whole UI works with a five-key D-pad and no touchscreen.

- Every interactive element is a focus target with a visible ring in key-driven input
  (`Modifier.dpadHighlight`), and every gesture has a key path. A Material button, the Settings
  backup and trip share buttons among them, is ringed at its visible height by `DpadRingBox`.
- Every screen opens with something focused (`rememberDpadAutoFocus`), because Compose's own
  focus recovery is nondeterministic. Two exceptions: the bare map opens unfocused, and when
  Settings is the first thing in a session to take focus the first key press lands on Back.
- A Compose `DropdownMenu` popup and an `AlertDialog` cannot be pre-focused. `VelaMenu` renders a
  raw `Dialog` with its first item focused on a D-pad-first device and the ordinary
  `DropdownMenu` under touch, capped at 70% of the screen height so a long one scrolls instead
  of running under the navigation bar. `VelaDialog` is a raw `Dialog` that focuses the dismiss button.
  Their items take focus through `.focusable()` plus `.onKeyEvent` plus `pointerInput`, because
  the nested focusable inside `.clickable` does not accept `requestFocus` in a dialog window.
- `Modifier.dpadFieldEscape` makes up and down leave a text field.
- A line in a list that keys read one at a time is a focus stop of its own in key-driven input
  (`Modifier.dpadReadable`): each stop in an open transit stop list and each line of an open
  walk. Down moves onto it and the scroll brings it into view. Under touch it is plain text.
- D-pad code calls the touch paths (the same tap lambda, gesture flags and zoom override), and
  every D-pad affordance is gated on `dpadMode` or `noTouch`, so touch behavior does not change.
- A device is D-pad-first (`rememberDpadFirstDevice`) only with no touchscreen or with a
  physical, non-virtual `SOURCE_DPAD` device. The framework's virtual input device reports
  `KEYBOARD | DPAD` on nearly every phone, and counting it breaks the search bar. A keypad phone
  with a fake touchscreen gets D-pad behavior on its first key press through `rememberDpadMode`.
- `AdaptiveDensity.override`, applied in both `attachBaseContext`s with the language (9.4), shrinks
  the density so a narrow screen reports `MIN_WIDTH_DP` (360 dp) of width. At 360 dp and above it
  does nothing. The width it measures is the display's (the largest window it allows), so an
  Activity re-created inside a picture-in-picture or split-screen window keeps its normal density
  when the window grows back.
- The search field cannot take focus until it is armed (`SearchBar.armFirst`): by OK in
  `dpadMode`, and by a tap on Android 8.x (API 26 and 27), which gives focus to the first
  focusable view when the window opens and whenever focus is cleared, in touch mode too. On the
  map the field is that view, so every way out of search would open it again.
- `adb shell input text` and `keyevent` flip the live input mode to Keyboard, which disables the
  unarmed search field. That is the test tool's effect.
- Map keys (`ui/MapKeys`): one key code per action, 0 for none, set in Settings > Navigation by
  pressing the key. The prefs are `zoom_key_in`, `zoom_key_out`, `map_key_pan_up`,
  `map_key_pan_down`, `map_key_pan_left`, `map_key_pan_right`, `map_key_rotate_ccw`,
  `map_key_rotate_cw` and `map_key_select`. Giving a key to one action takes it from any other.
  "Use the keypad layout" sets 1 zoom out, 3 zoom in, 2 pan up, 8 pan down, 4 pan left, 6 pan
  right, 7 rotate clockwise, 9 rotate counterclockwise and 5 select.
- `MainActivity.dispatchKeyEvent` hands a map key to `MapDpadController` while the map is
  showing. A printing key is offered after `super`, so a text field keeps it. A non-printing key
  is offered before. The arrows, OK, Enter, Back, Home, Menu and Power cannot be assigned.
- Zoom moves one level, pan moves 22% of the view and rotate turns the map `ROTATE_DEG`
  (15 degrees) on every down, so all three repeat while held. A turn reports itself as a
  finger turn does, so one that ends within 12 degrees of north springs back to it; 15 degrees is
  above that. Rotate does nothing under North lock.
- Zoom and rotate keep the spot under the crosshair where it is (`MapDpadController.zoomAt`,
  `rotateBy` with a point); with nothing visible they work about the camera's target. Zoom and
  rotation use MapLibre's native focal transforms, as touch does, so tilt and padding do not
  move the ground point under the crosshair. Pan uses native screen-space movement, with map
  content moving opposite the requested camera direction. The D-pad arrows share this pan
  path, and the on-screen zoom buttons share the camera-target zoom path.
- Select taps the middle of the visible map on the key's up and long-presses there once the key
  has been held 500 ms, through the same tap and long-press paths as a finger. While a select key
  is set, `MapKeysCrosshair` (in `MapFloaters`) draws a crosshair at that point while the keys are
  in use: any map key wakes it (`MapKeys.lastUsedMs`), and it fades `CROSSHAIR_SHOW_MS` (4 s) after
  the last. "Show the crosshair" (`MapKeys.crosshair`, pref `map_keys_crosshair`, on) turns it off;
  select still taps the same point. While it shows, the D-pad target draws no crosshair of its own
  and its "OK: move the map" pill sits under it (`MapKeys.crosshairShowing`). Never in Choose on
  map, which has its own pin. During a drive the crosshair shows only once the camera has left
  the car (`navCameraDetached` or a previewed step); while it follows, the select key does nothing.
  A key pan detaches it, as a finger pan does.
- The visible map is what the panels leave uncovered (`MapCover`, `core/util/VisibleArea`). Every
  panel or sheet that covers part of the map reports its bounds with `Modifier.coversMap()` on its
  outermost element; a page that covers the whole map reports it with `CoversWholeMap()` (4.7b, A
hidden map). Each panel is
  cut away from one side, and the largest rectangle any choice of sides leaves is the visible map,
  so a card stacked on a landscape side panel keeps the full-height column beside both. When
  nothing is left, the crosshair hides and select does nothing. The search bar reports, and counts only
  while another panel covers the map too, so on the bare map the crosshair stays in the middle of
  the screen with the D-pad map target's. The chips, map buttons and floating pills do not report.
  The cards and bars along the bottom do: the stop offer, the resume prompt (`ResumeNavCard`) and
  the drawing and ruler bars (`DrawBar`). A panel that does not report is invisible here: the
  crosshair draws over it.

Per-surface audits and the contributor procedure are in `docs/dpad.md`. The regression suite is
`dpad_test_suite/` (`run_all.sh`, `audit_static.sh`, `audit_dynamic.sh`). CI runs
`audit_static.sh`, which reads the source and needs no device.

### 10.4 Settings

Settings is hub and spoke. `SettingsScreen` hosts a Navigation Compose `NavHost` with the map and
one destination per `SettingsSection`. `SettingsHub` holds the category rows and the search.
`SettingsScaffold` holds the focus plumbing every page builds on.

- The map is `MAP_ROUTE` (`main/map`), a transparent destination over the composed map, so the
  camera and the shared `MapViewModel` survive. Each page is `settings/<section>` in
  locale-independent lowercase. Navigation matches routes case-insensitively, so the map and Map
  settings have distinct paths.
- Back from a spoke returns to the hub, then the map. Opening Voice from Offline replaces the
  spoke. The voice-library shortcut puts the hub under Voice. The host is composed after the map,
  so its back handling wins while Settings is open.
- `QUICK_CHIPS` (Settings > Search > Quick search buttons) is the one page under another: it is
  pushed on top of Search with no `popUpTo`, has no hub row, and Back returns to Search. Each
  row is a chip in `QuickCategories.arranged()` with a switch (`QuickChipsPref.setShown`) and a
  `ReorderHandle` (`QuickCategories.move`, one row per row height dragged; focused, Up and Down
  move it and OK flips the switch). Rows are keyed on the chip so a moved row keeps focus.
  "Reset to default" clears both keys and is dimmed while nothing is customized.
- The search is a static `SEARCH_INDEX` of label resource to section. A match opens the spoke
  and scrolls to the row (`Modifier.settingsAnchor(label)` plus `LocalSettingsHighlight`). A new
  row label goes in the index. A group whose rows can be empty still renders, with an empty-state
  hint, or its index entry leads to nothing.
- A page requests keypad focus only once its entry is RESUMED (`LocalSettingsPageActive`), so a
  page sliding in does not take focus from the one being left.
- Settings > Places leads with "Place icons on the map" (`MapPoiPrefs.placesSource`, 5.1), then
  what the map draws for places, then the place-page toggles (10.8).
- No blocking IPC or IO runs in a composable body. A `PackageManager` query in composition
  re-runs on every recomposition. Load such data with `produceState` plus `withContext(IO)`.
- Settings backup (its own row on the Settings list, above About: `BackupSettingsScreen`,
  `SettingsBackupGroup`, `core/data/SettingsBackup`):
  Export writes JSON (`format` `vela-settings`, `version` 1) through the system save dialog, each
  value with its type (`b`, `i`, `l`, `f`, `s`, `ss`) so an Int stays an Int. Always in it: the
  preference files in `SETTINGS_FILES` (`vela_settings`, `vela_units`, `vela_onboarding`,
  `vela_notices`, `vela_voice_level`) and the custom font (`fonts/ui.ttf` as base64, at most
  `MAX_FONT_BYTES`, 12 MB, the font picker's own limit). With "Include places" (on by default,
  `places` in the file): `PLACE_FILES` (`vela_shortcuts`, `vela_saved_routes`, `vela_recents`,
  `vela_recent_places`) and `PLACE_KEYS` of `vela_settings` (the parking spot and the parking
  history, `start_view_loc`). A home-screen trip shortcut is not in it: its trip rides in the
  shortcut's intent, which the launcher keeps. `SettingsBackup.skip` never writes or reads
  machine state: timestamps and update-checker marks (the "Show what's new after updates" switch,
  `whats_new_after_update`, is a choice and goes in the file), map crash counters, the
  popular-times miss count, speech model strikes, the simulators, the Google session
  (`google_session_started`, `browser_viewport`, `google_limited_session`), the cached sun
  position, the location and notification permission prompts, the Android Auto card's answer
  (`car_prompt_done`, read against this phone's install), the Keep Vela updating notice's answer,
  stamp and the update last handed to the installer (`keep_updating_done`,
  `keep_updating_shown_ms`, `update_handed_off_code`: the setting they point to is the phone's
  own), and where the downloads live
  (`offline_storage`: set alone it would point the stores at another volume without moving the
  files, and every region would read as gone). Import applies the same rules, so a
  hand-edited file cannot set a skipped key and a file made without places sets none. It reads
  at most 17 MB, asks before writing, writes with `commit`, puts the font beside its target and
  swaps it in with the old font set aside until the swap is done (`AtomicFiles.replace`; a failed
  swap keeps the old font and reports the error with nothing changed; `AppFont.init` drops it at
  launch if the platform cannot build it), and
  restarts the process, since the settings holders read their values once in `VelaApp`. Import
  makes what the file covers match it: a setting at its default is not stored, so the file leaves
  it out, and `SettingsBackup.resets` removes every such key the phone has (skipped keys never;
  places only when the file has them), or a setting changed after the export would keep its new
  value. With no font in the file the font choice resets and `fonts/ui.ttf` is deleted. A file
  from a newer `version` is refused. Saved places and
  lists (`vela_saved`, `vela_lists`), recorded trips, the last position and the drive-resume
  record are not in it; places and lists have their own export.

#### Page transitions and predictive back

- `PageTransitions` (pref `page_transitions` in `vela_settings`, default on, Settings >
  Appearance) switches off every animation in this list. Back still works, and dragging and
  detent settling are unaffected.
- Settings pages slide in over 250 ms while the outgoing page moves a quarter width. Back
  reverses it, mirrored for RTL. Navigation Compose owns predictive back progress, completion and
  cancellation.
- `BottomOverlay.of` maps `MapUiState` to one stable key: `ARRIVAL`, `NAV_STOPS`, `STEPS`,
  `NAV_STOP_OFFER`, `NAV_CONTROLS`, `TRIP_EDITOR`, `DIRECTIONS`, `CLASSIC_DIRECTIONS`, `PLACE`,
  `SHAPES`, `RESULTS` or `NONE`. The three directions keys need `!navigating`, as the rest of
  the screen reads `directionsOpen`. With the offline area picker open (`areaPicking`) every
  key after `NAV_CONTROLS` is `NONE`: the sheet left open stays in the state and comes back when
  the picker closes. `SheetTransition` keeps the outgoing `MapUiState` snapshot
  (`BottomOverlayFrame`) until its exit ends. Content slides up over 250 ms and down over 200 ms,
  by its measured height. A detail fetch or a place change under the same key does not replay
  the entrance.
- `STEPS`, `SHAPES` and `NONE` do not slide, and `STEPS` to or from `NAV_CONTROLS` is not
  animated here. The nav bar and the step list share one height animation in `StepsSheet`, whose
  back handler finishes the close animation before clearing the state.
- Transit guidance and the transit route-detail sheet use `SheetTransition` too. The guidance
  pane's last card, "You have arrived", carries Done in place of Next and ends the guidance
  (issue #811). Which itineraries are expanded in the directions panel is held in
  `TransitExpanded`, keyed by the itinerary, so an expanded route survives the panel dropping
  to its card (issue #812); a new set of results prunes the keys.
- Outgoing content ignores pointer input, is hidden from accessibility, and reads
  `LocalSheetActive` as false, which disables its own back handlers.
- Predictive back translates the current sheet by its measured height times the gesture
  progress. Completion settles to the bottom over 160 ms, runs the close action and skips the
  ordinary exit. Cancellation returns over 180 ms and changes no selection, route or guidance
  state. Gesture state belongs to the content key, so a reopened sheet starts at zero.
- Area picking, pick-on-map, transit guidance, open search, the open alternatives list and a
  minimized route picker keep their own back priority, as do the place sheet and the step list
  during a drive. A minimized route picker restores itself on Back (`RoutePanelBack`) and the
  route closes on the next. Back during a drive always asks before ending it. `NavEndConfirm`
  decides only whether the End button asks.
- `NavigationChromeTransition` keeps the outgoing top chrome when browsing and navigation swap.
  The search bar and the turn banner fade and slide over 220 ms on entry and 160 ms on exit. The
  map, the camera controller and the guidance session stay live.
- The manifest sets `enableOnBackInvokedCallback`. Android 13 and 14 need the system developer
  option to show predictive back.
- Sheet cards have 4 dp shadow elevation, the nav bar and the driving step sheet 6 dp. Close and
  share actions on the pickers and the step list are `HeaderCircleButton`: a 36 dp circle with an
  18 dp icon.

### 10.5 Full-screen viewers

The photo gallery and the full reviews page render in the activity's own edge-to-edge window. A
Compose `Dialog` window re-asserts inset-fitted params, so it cannot cover the system bars, and
it keeps stale bounds after a rotation. A call site posts a request to `GalleryOverlay` or
`FullReviewsOverlay` (`ui/place/PlaceSheet.kt`), and `PlaceOverlays()`, the last child of
`VelaRoot`'s root box, draws it above the map, the sheets and Settings. The gallery is drawn
after the reviews page, so a review photo opens on top of it. The gallery sets white status bar
icons while it is up and draws a top gradient under the status bar.

### 10.6 Android Auto

`app/car/` is a navigation-category `CarAppService` (`VelaCarAppService`): the manifest service
with the `NAVIGATION` and `FEATURE_CLUSTER` categories, `automotive_app_desc.xml` with
`<uses name="template"/>`, the `androidx.car.app.*` permissions and `minCarApiLevel=1`. It uses
the same `:core` singletons as the phone (`CarDeps`).

Android Automotive runs the phone app itself. Its home screen starts whatever answers `MAIN` +
`DEFAULT` + `APP_MAPS` in its map pane, and "open maps" on a phone resolves the same way. That
filter is on two activity aliases of its own, `MapsPanel` and `MapsPanelGeneric`, kept off the
launcher icons, and `AppNameAlias` enables the one that matches the "call it just Maps" name
(`syncPanel`, also at launch). `MainActivity` is `singleTask` with `resizeableActivity` and
`allowEmbedded`, so Android Automotive 10 and 11 can keep it inside the pane (`ActivityView`);
without them the car starts it full screen. Every entry carries `distractionOptimized`, so the
car does not gray Vela out while in gear.

- The host validator is `ALLOW_ALL_HOSTS_VALIDATOR`. The gate is on the phone: on connect the
  Android Auto app asks the Play Store for the app's owners and denies a package Play never
  installed (`CAR.VALIDATOR: Package DENIED`). The "Unknown sources" developer setting and the
  install fields do not change that. On a stock Pixel an install routed through Google's own
  package installer passes. The desktop head unit skips the check. With sandboxed Play
  (GrapheneOS) no sideloaded navigation app is listed, whatever installed it (the page's
  sandboxed note, below, says why).
- The Android Auto readiness check (Settings > Android Auto and a one-time card) is built and
  off. One switch, `CarReadiness.enabled`, holds it: the `carReadiness` dial read with
  `AppTune.localOn`, so only `adb shell setprop debug.vela.tune.carReadiness 1` turns it on and a
  signed bundle cannot. It is read once per launch. Off, the hub has no Android Auto row
  (`SettingsSection.offered`), settings search has no entry for the page (`settingsSearchIndex`),
  a back stack restored onto the page returns to the list, `CarPromptCheck` does nothing (no wait,
  no package reads), `CarReadiness.card` answers none, and nothing is written. What is missing
  before it is turned on is in the roadmap.
- Settings > Android Auto (`AndroidAutoSettingsScreen`, `car/CarReadiness`) reads Android Auto
  (`com.google.android.projection.gearhead`) installed and enabled, either install record naming
  Play (`InstallSource.setForCar`), and the phone's Play services (`PlayServices`):
  `com.google.android.gms` with `FLAG_SYSTEM` is a stock phone, without it sandboxed, absent none.
  Both packages are in the manifest's `<queries>` whether the switch is on or off: from Android 11
  the package manager hides an undeclared package, and the check would read both as absent. The
  `<queries>` entries let Vela see whether those two apps are installed and nothing else.
- The page, top to bottom: with sandboxed Play, a note that Android Auto will not list Vela. On
  GrapheneOS, Google's Android Auto lists only apps installed from the Play Store
  ([GrapheneOS usage guide](https://grapheneos.org/usage#android-auto)). It checks the install
  source, and an install through `adb install -i` or King Installer is not listed there. With no
  Play services, a note that Android Auto cannot run. A stock phone then gets "Listing Vela in
  Android Auto" and "Steps Vela cannot check" (below), ahead of the replacements because King
  Installer keeps Google's own Android Auto. Then, on every phone, "Android Auto
  replacements": one row per entry of the remote `carApps` list (11), by default Gearslip,
  AARE, Graphene Auto and myCar. Each row has the app's name and a line about it, and opens the
  app's page. The line is the entry's own `note` when the list gives one, else the app's built-in
  line matched on its link (`CarReadiness.noteRes`): Gearslip "Made alongside Vela", AARE that it
  can fetch the certificate many cars from about 2020 on ask for, Graphene Auto "Gearslip made
  for GrapheneOS, with no usage reports", myCar "Gearslip with extra features". Any other app
  gets the shared line ("Free and open source. It shows Vela on your car's screen in place of
  Android Auto."). The first row is the suggested one and its line starts "Suggested." The list
  is remote because these apps are forks that come and go. "Listing Vela in Android Auto": King
  Installer, said to work but to take several steps that an update can undo; Android Auto
  installed, and the install recorded as Play's, each marked done or not; "Read the setup guide",
  which opens `VelaLinks.androidAutoGuide()`. "Steps Vela cannot check": Unknown sources, Android
  Auto's own setting, which another app cannot read, and the update hold. Each item is a focus stop, so a keypad steps through the page. The page reads again each
  time it resumes.
  `setprop debug.vela.tune.carCheck <n>` (adb only) stands in a phone state: 1 not recorded, 2
  ready, 3 sandboxed, 4 no Play with Android Auto, 5 no Android Auto.
- The one-time card on the map ("Vela in your car", `CarPrompt`) shows where Android Auto is
  installed and would not list Vela (`CarReadiness.card`): not recorded as Play's, sandboxed
  Play whatever the record, or no Play services. Each text names one app, the first `carApps`
  entry (`CarReadiness.cardName`), passed in as an argument. The not-recorded text (a stock
  phone) names King Installer first and the app second. "Show me"
  opens Settings > Android Auto. Either button writes `car_prompt_done` in `vela_onboarding`, so
  it shows once. `CarPromptCheck` decides once per launch, `CARD_DELAY_MS` (8 s) after the map
  opens, and never on a launch that armed another one-time prompt (`Onboarding.promptThisLaunch`:
  the welcome and first-run steps, the donate prompt, What's new, the routing offer), during a
  drive, a demo, driving mode or a car session, or with a route, a place or results open. A drive
  or driving mode that starts while it is up takes it down for the launch without marking it.
  When it armed, the routing offer waits for another launch (`carPromptArmed`). It is last in
  `VelaRoot`'s prompt chain.
- A car with an instrument cluster opens a second session (`DISPLAY_TYPE_CLUSTER`). It gets
  `ClusterSession`, one bare `NavigationTemplate`, because that display rejects the place-list
  template. Its content comes from `updateTrip()`.
- `VelaCarSession` runs its own AOSP location feed into the shared `NavSession` (GPS fixes at 50
  m accuracy or better, or the simulated position), so navigation runs with the phone UI closed.
  Its fixes go through the same position filter as the phone's (`GuidanceFix`, one
  `PositionFilter` for both feeds) with their accuracy, a course while moving and the at-rest speed
  rule. While the phone's feed has handed the engine a fix within `GuidanceFix.PHONE_FRESH_MS`
  (2.5 s), the car's stands down, and a fix both feeds received reaches the engine once: before,
  with the phone app alive, every fix reached the engine twice, the car's raw. A drive started
  from the car is recorded, kept for a resume and traced for "save the way you drove" by the
  phone's `NavController` when one is alive: its observer sees the drive start with no phone start
  pending (`startedOnCar`) and runs what `launchNav` runs (`adoptCarDrive`). With the phone's map
  never opened there is no controller, and such a drive records no trip and offers no resume. It handles
  `androidx.car.app.action.NAVIGATE` geo intents: coordinates open the route preview, and a
  free-text `q=` opens `SearchCarScreen` on that query, submitted, over the landing list. The session starts
  the guidance voice as the phone's map does (`GuidanceVoiceSetup.ensure`, 9.1), so a process the
  car started speaks, with the Piper voice when it is installed and chosen.
- While a car session is up, `NavigationService` runs as the `location` foreground service with
  the car card: "Connected to your car", channel `vela_car` ("Car connection", LOW, silent). Its
  accent is the drive card's: the system accent with Material You on, Vela's teal otherwise.
  Android counts an app whose only screen is the car's as in the background (the `CarAppService`
  reference), and with location allowed only while in use it stops the session's fixes once the
  phone locks unless such a service runs. The service asks for no location itself; it keeps the
  fixes the session and the car map already share coming. `NavigationService.holdForCar` starts
  it once the session has the location permission and again on every `MainActivity.onStart`
  while a car is up; the session's end stops it (`CarBridge.liveState`).
- The service has one notification, id 42, and `NavServiceMode.next` decides what it shows: the
  car card with a car up and no drive, the drive's card during a drive (the car card turns into
  it), the car card again when the drive ends or arrives with the car up, the dismissable arrival
  card only when it arrives with no car up, and nothing once neither is up. A car card that
  replaced an arrival does not turn back into the arrival card when the car goes. A swap never
  takes the service out of the foreground: Android forgets its location access at
  `stopForeground` and decides it again at the next start, which with the phone locked loses it.
  Only the drive's card drops down for a spoken line. The service stops itself with its newest start's id, so a
  start already on its way (a car connecting as a drive ends) is not dropped before it calls
  `startForeground`; Android ends the app for that.
- Android's limits on that start: from Android 12 a foreground service cannot start with the app
  in the background unless an exemption applies (battery use unrestricted, or a bound host that
  may start one itself), and from Android 11 one started that way gets no while-in-use location;
  on Android 14 its `location` type then throws at start. Location allowed all the time lifts the
  second limit. `start` catches every refusal. Started while Vela or the host is on the phone's
  screen, as when the phone is in hand at connect, the service has location and keeps it through
  the lock. A car that connected with the phone locked gets it the next time Vela opens on the
  phone, which also gives location to a service that started without it. Android 10 has neither
  limit.
- The host's `onStopNavigation` ends the drive only while the car session is live and the drive
  screen not destroyed (`CarBridge.live`). On a disconnect the host calls it after both are gone,
  and the drive goes on on the phone.
- The host can be gone a moment before the session is. A `HostException` from a call made on a
  state change (the drive screen's `pop` and `invalidate`, the session's push of the drive
  screen) is logged (`VelaCar`, "car host call failed") and dropped; thrown, it ended the app
  on the phone.
- `VelaCarSession` is the one place that pushes `ActiveNavCarScreen`: it watches
  `NavSession.state` and, when a drive starts on the car or on the phone, pops to the landing
  screen and pushes the drive screen. `onCreateScreen` returns the drive screen over the landing
  screen when the car connects during a drive.
- The drive's arrival is the phone's (`NavSession`'s arrival, 4.6): at that moment the drive
  screen becomes the arrival card and stays until Done, on the car or the phone, or a new drive.
  The card is a `MessageInfo` in the turn card's place: "You've arrived" (`nav_arrived`), the
  destination's name and, when it adds anything, its address (`destinationLabel`,
  `destinationAddress`, as the phone's card shows them), and the arrival's flag glyph. A drive
  started on the car takes both from the row it was picked from (a search or nearby result,
  Home, Work, a recent or a saved place) through `NavSession.destinationDisplay`, as the phone's
  start does; a navigation intent has no address. The action
  strip holds "Save parking" (`car_save_parking`), after a drive with the phone's `ParkingButton`
  on, as the phone's card offers it, and "Done" (`nav_done`), the primary action. The map strip is
  the landing's (recenter, zoom) and the map follows the car as on the landing
  (`setDriveScreen`), with the limit sign. `navigationEnded()` goes out at the arrival, so the
  host and the cluster drop the turn card and no trip is sent.
- Save parking saves the car's last fix (`CarMapRenderer.lastFix`, else the system's fresh fix,
  `startFix`) as the parking spot, into the store and history the phone's parking button uses
  (`CarParking`; through `ParkingActions.saveAt` while the map's view model lives, so the phone's
  map shows it at once). The button then reads "Parking saved" (`car_parking_saved`) and a toast
  says so; with no fix a toast says it is waiting for one. Done stops the session
  (`NavSession.stop`). The phone's `NavController` takes an arrival that ends while its card is up
  (`arrivalEndedElsewhere`) as its own Done (`finishNav`), and the phone's Done ends the car's
  card through the session.
- A map surface whose locks (snapshots) or probes (the live map) fail for
  `CarMapRenderer.STUCK_SURFACE_MS` (2 s) is stuck on a dead Vela process's connection. The session pushes `MapReloadCarScreen`, a loading `ListTemplate`,
  which pops 300 ms after the host destroys the surface (3 s at most), and the host gives the map
  a new one. Once until a lock works again.
- Screens: `MainCarScreen` (the landing, below) to `SearchCarScreen` (`SearchTemplate`) to
  `RoutePreviewCarScreen` (`RoutePreviewNavigationTemplate`) to `ActiveNavCarScreen`
  (`NavigationTemplate`). The landing strip also opens `SavedCarScreen` (Home, Work and every
  saved place, capped at the host's list limit) and `CarSettingsScreen` (spoken directions, lane guidance, the tolls, highways and
  ferries avoids, and the Traffic layer, written to the phone's `vela_settings` prefs,
  `RoutingPrefs`, `CarLanes` and `Traffic`). That is six rows, the car library's default list
  limit (`CONTENT_LIMIT_TYPE_LIST`); a host drops rows past its limit. The route preview passes
  the `RoutingPrefs` avoids to `directions`.
- The route preview frames its routes on the map (`showSelected`) only while its screen is
  started. The host calls the route list's `OnSelectedListener` after the drive screen has
  replaced the preview; acting on it would hold the drive in the preview's framing, zoomed out
  and north up, and draw the preview's routes and time bubbles again at the arrival.
- The landing opens on the map alone, as Google Maps' car screen does: a `NavigationTemplate`
  with no navigation info, its strip Search (titled), a list button, Saved and Settings, its map
  strip recenter and zoom. The renderer is in its landing mode (`setDriveScreen`): the speed badge
  and limit sign, and tilted heading-up from the start, standing still too, with the phone's
  "Turn the map as you drive" on and "Keep north up" off. The list button shows the destinations
  card in place (`PlaceListNavigationTemplate`, north-up while parked like the other list
  screens, heading-up once the free-drive latch takes hold) and a car
  button on it puts the card away (issue #899). Without the location permission the card stays,
  since its first row asks for it.
- `SearchCarScreen` with nothing typed lists the destinations (`MainCarScreen.destinations`:
  Home, Work, recents, saved places, one row per location, each with its kind's icon and its
  address), five at most, then "More nearby", as Google's car search opens on its Recent tab. The
  keyboard waits for a tap on the box when there is a row to show.
- The landing list has six rows. At most `MAX_DESTINATIONS` (3) are destinations. Nearby
  categories fill the rest (`NearbyCarScreen.driving()`: gas, EV charging, restaurants, coffee,
  parking), ending in "More nearby" when they do not all fit. `NearbyCarScreen` lists the six
  nearest results with a distance span (a gas station's price on a second line, 5.8), and a row
  previews a route. Each row carries a
  numbered pin (`CarMapRenderer.pinBitmap`), and `showResults` draws the same pins on the map
  and frames them with the car until the screen is left. A category row's marker is a
  `Row.IMAGE_TYPE_SMALL` image, because the host tints an icon to one color.
- A nearby or typed search that Google refuses or that fails takes the phone's answer without
  Google (`CarOpenSearch`, 5.6, When Google refuses a search). Rows found that way follow a plain
  row "Results from open map data" (`car_open_data`), which counts in the six. With none, the
  list says "Search isn't working right now" (`car_search_down`), while an empty answer from
  Google still says "Nothing found nearby", or for typed search the hint.
- Location permission can be missing when a car connects before onboarding ran. The session's
  feed and the renderer wait on `CarLocationAccess.granted`, the landing list leads with an
  "Allow location" row that calls `CarContext.requestPermissions`, and the renderer draws a world
  view (`WORLD_CENTER` 20,0 at `WORLD_ZOOM` 1.5) until the first fix. With no center the car map
  stays black.
- The turn card needs `NavigationManager.navigationStarted()`, `updateTrip()`, and an icon on
  the step's `Maneuver`: Android Auto draws no card for a maneuver without one. `updateTrip()`
  is sent when the step, its shown distance, the minutes left or the distance left (in 100 m)
  changes, and at most once a second (`TRIP_MIN_GAP_MS`). The host drops faster updates.
  `ManeuverMapper` maps Vela maneuvers to car `Maneuver`, `Step` and `Trip`, sets the phone's
  glyph as the icon (`NavGlyphs.bitmap`), and reads the roundabout direction and exit number
  from the route's geometry. A roundabout's exit step carries its entry's exit number
  (`Maneuver.roundaboutExit`; Valhalla gives it on the entry only), so the arrow shown while in the
  ring has the right exit. A step's cue is its short form (`NavStrings.cue`, 9.1) with street
  words abbreviated (`RoadNameShort`) on the turn card, the "then" strip and the cluster: the
  host cuts it to two lines and one. `TurnCard.carCueTexts` lists the cue's texts, longest
  first: the cue, then the text from the road's name on, then the name alone ("Turn right onto
  Elm St", "Elm St"). A cue with a sign and no road name gives the cue with fewer destinations,
  then the destinations alone joined with " / " ("Exit 72B toward CA 113 N", "CA 113 N /
  Woodland", "CA 113 N"). Failing both, the text from the route number on, then the number
  alone. A turn into the destination's parking lot gives the language's
  `NavStrings.intoLotShort` ("Parking lot"; English only, other languages keep the sentence).
  The road is matched as a whole word, so the road's texts work in any language that writes the
  name. Depart, arrival and roundabouts have only the cue: the car's roundabout arrow does not
  show the exit count. Each text is shorter than the one before, and a banned turn's note ends
  every one. On a map whose visible area is narrower than `NARROW_CUE_DP` (600 dp, `narrowCue`
  on `CarMapRenderer.visibleWidthDp`) the card and the "then" strip lead with the first text that names the place
  (`CueTexts.forMap`), and the cue keeps the sentence when no text does. Beside media in split
  screen the host draws the card one line high with the distance, and the Desktop Head Unit
  (Android Auto 17) truncates the first text instead of choosing a shorter variant: at 800 by
  480 in split screen 26 characters of cue fit after "0.9 mi". Split screen keeps the surface full
  width and narrows the visible area: 394 px of a 750 px surface at 800 by 480, 414 px of 1190 px
  at 1280 by 720, against 754 to 834 px full width there. From car API 2 the texts after the first go along as
  `CarText` variants for hosts that pick one. The Trip step for the cluster always leads with the
  cue. `VelaCar` logs the map's width and the rule when the rule changes. A step with lanes
  carries every one as `Lane`s and a
  `LaneImage` bitmap, unless `CarLanes` is off (issue #866). The host fits the bitmap to its lane
  strip (it asks for 1280 by 160 px), so up to 11 lanes draw at full size and more draw smaller,
  as on the phone. The bitmap draws the phone card's lane
  glyphs and dashes (10.2) at 1.25 px to the unit, white where the phone lights an arrow and gray
  elsewhere, and a `LaneDirection` is recommended when its arrow is lit. The lane strip grows the card, which
  shrinks the visible area that Zoom to the next turn frames the turn in, so the camera pulls
  back out when it appears. The destination estimate's time left takes the grade of the trip ahead
  (`NavSession.State.tripTraffic`, 4.2, Traffic grade, the function the phone's drive bar uses):
  red, yellow (the car API allows only its standard colors here) or green, and no color when the
  route has no live traffic or the traffic is stale (`NavSession.trafficStale`).
  With a stop ahead the stop's time takes the same color: it describes the route, as the line
  does.
- Every distance on the car (the turn card, the cluster's step, the time-left estimates, the
  nearby rows and the route preview rows) is `ManeuverMapper.carDistance`: feet under 1,000 ft
  (yards on a phone set to the UK, `RegionRules.ukEnglish`) or meters under 1,000 m, to the nearest 10 under 100 and the nearest 50 above, 0 allowed at the
  turn; then miles or kilometers to a tenth, sent as `UNIT_MILES_P1` and `UNIT_KILOMETERS_P1`,
  which always show the tenth. A host may draw a plain `UNIT_MILES` without its decimal, and a
  turn a quarter mile off read "0 mi" (issue #1091).
- On the drive screen a drive paused on the phone shows a `MessageInfo` ("Paused") in place of
  the turn card. Off the route (`CardSteps.offLine`) the card is a `MessageInfo` too, as the
  phone's card is: "Rerouting" while a new route is asked for, or "No signal" with where the
  route is (`BackToRoute`, "The route is 300 ft to your left"). The trip sent to the cluster is
  then loading, with no step: the missed turn shows nowhere. The card leads with the next turn however far off it is, as the phone's does, and
  draws its lanes only within the phone's speed-scaled gate (`TurnCard.laneShowM`: `LANE_SHOW_M`,
  800 m, or 30 s of travel at the speed the car map shows, `CarMapRenderer.shownSpeedMps`, about
  1 km at 75 mph), so the two cards in one car change together. The road you are on is a pill the car map
  draws centered on the bottom of the corner area (the visible part of the stable area, below), under the
  arrow, as Google's car map names the road under its car (`drawRoadName`, `CarRoadName`: the phone
  pill's `roadLabelAt` rule, shortened, white or #303134 by day or night, off when the phone's road
  label is off). Its bottom is `PILL_LEVEL` (33 px) times the overlay scale up, level with the speed
  badge. Where that would touch the arrow's square (`PUCK_PX` at the overlay scale and the Arrow size,
  centered on the arrow's point: the flat arrow's box at any tilt, and a 3D model's box), it drops
  to `PILL_GAP` (8 px) under the square, down to `PILL_MIN` (4 px) off the bottom
  (`CarLiveMath.pillUnderBottom`), and a drive's arrow row leaves it that room (The map, below).
  Tested against the square, the pill keeps its place while the tilt eases. Where it still does
  not fit, or the credit would push it back up onto the arrow, and it touches the drawn arrow, it
  moves to the side of the arrow with more room. Street names can end in an ellipsis. A route number can
  shift left of center, up to the 16 px margin, to fit whole without covering the speed corner.
  At either position the pill can close the gap between a known route prefix and its number,
  then show one complete sign from a list of known signs. A signed direction stays separate
  from a letter in the number (`I-35 W`, `I-35W`). A ref that still does not fit is left out.
  The minimum text room at either position is 60 px times the overlay scale (`CarScale`, The
  map, below). At 160 dpi a stable area under 330 px wide falls below the floor; 330 px leaves
  36 px centered or 156 px for a whole ref with the arrow clear. The cluster gets the full label as
  `Trip.currentRoad`. The
  turn after the next is the next step only by the phone's "then" rule
  (`ManeuverMapper.thenShown`: within `COMPOUND_M`, 500 m, of the turn, and the turn within the
  same speed-scaled gate). After a roundabout the "then" is the step past its own exit step, at the
  summed distance (`CardSteps`). The card's color is `ManeuverMapper.TURN_CARD` (#008A8B, which the host
  draws as Google's #006D6F).
- The preview draws the selected route in blue over the other listed routes in gray
  (`showPreview(route, others)`), with a red dot at the destination, and frames all of them.
  Previews, results and the drive's overview fit `fitArea()` (the visible area less
  `MAP_STRIP_DP`, 76 dp, on the right and at the top) at `CarFraming.fitZoom` with
  `FIT_MARGIN` 0.8, centered there, and frame again when its size changes. `follow()` restores
  the zoom from before the first framing (`zoomBeforeFrame`; not kept for the drive's overview). With more than one route,
  each carries its time in a bubble at the phone picker's point (`RouteBubblePoints`), the
  selected one filled blue; a bubble under the host's cards is left out. Row times are whole
  minutes, rounded (`formatDuration`'s rounding), because the host truncates a `DurationSpan`. The drive draws the same
  dot, and the line ahead in the phone's paused lavender while the drive is paused.
- Map action strips: recenter, zoom in, zoom out on the landing map; overview (re-frame the
  selected route), zoom in, zoom out on the preview; recenter and an overview toggle
  (`toggleOverview`, exempt from the pan auto-recenter) on the drive. The drive's top strip is
  the voice button and End, as on Google's car screen: pausing and adding stops are on the
  phone, and a pinch zooms where the unit takes one. A faster-route offer of a minute or more
  goes first, as "Faster -N min", beside the voice button and not in its place, so the car can
  always mute (#927). The route line on the car is the phone's
  blue (`#1f6feb`) at 20 px, alternates 14 px. The driven part follows the phone's "Road behind
  you" (`RouteTrail`, 4.8): off, the default, nothing is drawn behind the arrow, as on the phone
  and Google's car map; on, it is 18 px gray. The phone's Route line thickness (`RouteLineWidth`,
  6.3) multiplies these and the turn arrows' sizes, on the snapshot's paints and the live map's
  layers alike, from the next frame the car draws.
- The car draws the phone's drawn line (4.8, The geometry drawn): `Route.drawPolyline`, the open
  map's roads where the route follows them and Google's line nudged onto the roads' middle
  (`RoadCenter`) elsewhere, else the router's line, through the phone's
  `roundBends(removeZigzags(straightenCircles(...)))` (`CarLine`, once per route; the preview's
  routes once per preview). Guidance runs on `Route.polyline`; the engine's progress, the traffic
  spans and the turn arrows (`TurnArrowGeometry.arrows` on the drawn line) go onto the drawn line
  by the ratio of the two lengths (`CarLine.scale`), as the phone maps its traffic. The arrow
  snaps to the drawn line (`snapToRoute`), so the camera follows it too; its heading still comes
  from the guidance line. The router's line sits off the road's middle as Google's does (a median
  0.8 m and up to 3.4 m on the captured town route in 4.8). A route a re-check swaps for a copy with
  new traffic or lights keeps its drawn line and shields (`CarLine.sameGeometry`), so a re-check
  does not smooth the whole line again on the main thread.
- Each frame splits the current route at the displayed arrow's projection inside its segment. On repeated road, `NavState.traveledM` selects the pass. The arrow is drawn
  at that point, and the driven stroke (with the trail on) ends and the ahead stroke starts there. The remaining part of that segment keeps
  its full segment's traffic grade (first span containing the midpoint, end exclusive), or
  lavender while paused. Off route, without a puck or without a match within `SNAP_MAX_M`
  (40 m), the cut stays at guidance progress and does not pull the arrow onto the route.
- `CarBridge` carries spoken alerts to a `CarToast`, the phone controller's (cameras, speeding,
  closing soon, bridges, limit drops) and those of `DriveAlerts` (4.7, Alerts from the fixes),
  and the route's lights, stop signs and speed cameras to the renderer. With the car screen up
  and no route, the speeding, speed camera and plate camera alerts run from the car's own fixes
  as in driving mode (dial `carNoRouteAlerts`), with the phone locked and the app never opened. A
  drive started with the phone UI closed has no controller: it gets no corridor glyphs and no
  closing-soon, bridge or limit drop alert, and its speeding and camera alerts come from
  `DriveAlerts` along its route (dial `carDriveAlerts`).
- While a car session is up (`CarBridge.liveState`) the phone draws no map, as Android Auto and
  CarPlay apps do (`CarPhoneMap`). `VelaRoot` takes `MapScreen` out of composition, so the phone's
  `MapView` is destroyed and none of its frame loops runs, and `CarPhoneCard` stands in its place:
  "Vela is on your car screen"; during a drive what the turn card leads with (`CardSteps.lead`) in
  large type: the next turn's glyph, distance and text, off the route "Rerouting" or "No signal"
  and where the route is with no turn, away from a GPX track the way to it. It recomposes only
  when the text shown changes (the distance moves in its rounded steps). Last, "Show map here",
  ringed at its visible height (`DpadRingBox`, 10.3), which brings the map back until that session
  ends (`CarBridge.session` counts sessions). Back during a drive asks to end it, as on the map;
  with no drive it goes to the system, as on the bare map. The card's Back stands down while
  Settings is over it. A drive's picture-in-picture window open when the session starts stays
  open, and in it the card is compact (`CarPhonePip`): the whole card does not fit a window of
  about 150 by 200 dp, and the window's content takes no taps. It shows the car glyph, then what
  the card leads with, smaller: the turn's glyph, its distance and the road it enters as the mini
  map names it (`pipRoad`, else the instruction), or off the route why and where the route is. With
  no drive it shows the car glyph and "Vela is on your car screen". It has no "Show map here";
  opening the window shows the whole card. When the session ends the map comes back by itself. The
  map's saveable state is kept for its return (`rememberSaveableStateHolder`); the map view is
  built again, as at a launch. The map keys are off with it (`MapKeys.mapShowing`), so a key reaches
  the card's button. Settings > Android Auto > "Show the map on the phone too"
  (`CarPhoneMap.alwaysOn`, `car_phone_map` in `vela_settings`, off by default) keeps the map. The
  switch is on the Android Auto page, so it is offered only with `CarReadiness.enabled`. The drive's
  keep-screen-on flag goes with the map screen, so with the card up the phone's screen times out as
  usual. The view model and its `NavController` stay, so a drive started on the car is still
  recorded while the card is up (`adoptCarDrive`, above). The phone's map drawing beside the car's costs the car's live map a third or more of its
  frames in a dense city (The map, below).
- Settings > Navigation "Show speed and speed limit" (`SpeedDisplay`, default on) hides the speed
  badge on the phone and the car, and skips the car's limit lookup. The car looks the limit up
  itself (`CarRoadLimit`), since a car session can run with the phone's map never opened, from the
  phone badge's sources in their order (4.7, Work beside the map): the routing file where a
  downloaded region holds the roads (`RoadLimit.holdsRoads`), else the streamed speed-limit
  archives. One lookup at a time, off the main thread, once the car has moved `STEP_M` (18 m);
  a limit is kept across an untagged stretch for `FORGET_M` (300 m). The car's speeding alert
  reads the same value. Nested under it, "Your speed
  on the car screen" (`CarSpeed`, `car_speed_on`, default off) draws the car's
  own badge; off, the car shows the limit sign alone, in the badge's corner, since a car has a
  speedometer. The spoken speeding alert is a separate setting. The car's limit sign follows the
  phone's (4.7, the speed box): the "SPEED LIMIT" rectangle in the US, the red-ring disc
  elsewhere, and a red number past 3 mph or 5 km/h over.
- The guidance voice is band-limited by the protocol: the Android Auto guidance stream is 16 kHz
  mono.
- Gearslip, a separate app that stands in for Android Auto on the phone, cannot record another
  app's navigation audio. Unless the voice is handed to it, it reads the turn in each
  `updateTrip()` aloud itself, with the phone's text-to-speech, on the car's guidance channel
  (its `DirectionsVoice`), and its car setting Sound and voice > Spoken directions turns that
  voice off. No car API carries a mute, so Vela's On, Alerts only and Off do not reach that voice.
- Voice through the car app (`CarVoiceHandoff`). When the car screen's host (`CarContext`
  `hostInfo`) has a service for `app.seb3thehacker.gearslip.action.MAP_VOICE` (Gearslip's
  `IMapVoice`, copied in `app/src/main/aidl`), the session binds it and claims the voice when the
  service connects and at each drive's start. The host answers its directions channel's rate and
  channels, or nothing when it cannot take the voice now, and keeps its own spoken turns quiet for
  the connection, so Vela's mute and Alerts only hold in the car. Each sound then asks
  `CarVoice.sink()`: its audio is resampled (`PcmResampler`, linear) to 16-bit PCM in that format
  and written down a pipe 100 ms ahead of play, with 200 ms of silence after it; closing the pipe
  early cuts it off. One sound goes at a time (`CarVoice`, a fair lock, `WAIT_MS` 8 s), since the
  host cuts a sound off when the next arrives. A sound the host refuses, or stops taking, plays
  on the phone from where it stopped.
  - The Piper voice hands over its audio as it plays.
  - A system text-to-speech engine plays its own audio, which no other app can take. While the
    host takes the voice (`CarVoice.takesNow`), each line is rendered to a file
    (`synthesizeToFile`) and the file's 16-bit PCM (`WavPcm`) goes over at the guidance volume,
    capped below clipping. The line starts once the engine has rendered all of it. An
    interrupting line cuts the one playing and drops the queued ones.
  - The chimes go the same way.
  - Dial `carVoiceHandoff` (11.5, on).

The map:

- One `CarMapRenderer` lives for the session and owns the map's state: the location feed, the
  camera, the gestures and the overlay drawing. A renderer per screen freezes the map. It draws
  the map two ways, chosen at each new surface by the `carLiveMap` dial (11.5, default 1): the
  live map (`CarLiveMap`) or snapshots. Both take the same camera (`cameraFor`, a `CarCam`) and
  paint the overlays with the same canvas code through a `CarProjector`.
- The live map is a MapLibre `MapView` in a `Presentation` on a `VirtualDisplay`
  (`VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY`) made on the host's surface at its size and dpi. It
  renders on its own GL thread at the display's rate. Its pixel ratio is 1, as the snapshots', so
  the camera math and every size in this section are surface pixels. It is a `SurfaceView` unless
  the phone's `texture_render` is set, with no gestures, compass, logo or attribution of its own.
- The live map's surface lifecycle:
  - A surface with no display on it is probed first: a copy of the `Surface` object, made through
    a `Parcel`, takes a lock, posts one frame in the cover's color (below) and is released, which
    frees the connection again. A display on a surface that a dead Vela process still holds draws
    nothing and reports nothing. A probe that fails for `STUCK_SURFACE_MS` (2 s) pushes
    `MapReloadCarScreen`, as a failed snapshot lock does, and retries every 500 ms meanwhile.
  - A new `Surface` object, as each screen change delivers, gets the display with
    `VirtualDisplay.setSurface` once the old object is released.
  - A new size resizes the display and builds a new presentation and map, because Android dismisses
    a presentation whose display's metrics change. A presentation dismissed for any other reason is
    built again, and a fourth such dismissal in a session (`DISMISSALS_MAX`, 3) counts as a failure.
  - `onSurfaceDestroyed` takes the display off the surface (`setSurface(null)`) and pauses and
    stops the `MapView` before the surface object is released. The session's end releases the map,
    the presentation and the display.
- A frame loop on the main thread's `Choreographer` steps the renderer (`liveFrame`) and moves the
  camera with `moveCamera` when it changed (`CarCam.near`). It steps at no more than the cap, the
  display's rate held between 30 and 60 (`CarLiveMath.capFor`), lower when the `carFrameCap`
  dial (11.5) sets one, and 30 while the phone is hot (`HeatCap`), which also goes to
  `MapView.setMaximumFps`. The display is Vela's own `VirtualDisplay` on the host's surface, and
  it reports 60 Hz whatever the host sends the car. Gearslip over Wi-Fi encodes the car's screen
  at 30 frames a second and hints the rate on the surface it lends (`Surface.setFrameRate`), which
  no app can read back; the host's package says nothing either, since over a cable it can send
  60. So no 30 fps host is detected and the cap stays the display's unless the dial sets one: a
  map drawn at 55 frames a second into a 30 frame stream reaches the car unevenly. The log line
  at each new display names its rate and the cap. It stops after `IDLE_FRAMES` (3) frames
  with nothing moved, set or gliding; a fix, a state change, a gesture or a new surface wakes it,
  so a parked map draws nothing. The overlay view draws again on a wake, when the arrow moves
  0.3 px or turns 0.3 degrees on the screen, and on each camera move while the preview's bubbles or
  result pins show.
- A jump of the camera (a zoom button, recenter, the overview, a preview, results, a framing
  again) glides from the camera shown to the new one over `CarLiveMath.GLIDE_MS` (350 ms,
  smoothstep), with the target still moving under it. A finger moves the camera at once. The
  drive's overview is framed again once the car has moved `OVERVIEW_STEP_M` (25 m), or when the
  route or the fit area changed.
- The live map loads the snapshots' style, from the same plan (`planStyle`, below): the patched
  style JSON through `CarStyle.inject`, or the plain URL until that file exists, checked every 2 s
  and then loaded again, or with no internet the downloaded files. The palette goes on through
  `StyleHost` when the style loads. Until then the overlay view covers the map, since a style
  handed over as JSON can draw a frame before its load callback. The cover, the presentation's
  window and MapLibre's load color are light or dark as the map will be (`coverColor` by
  `isNight`, 6.2): the light palette's land (`COVER_DAY`, #f8f7f7) or navy (`COVER_NIGHT`,
  #0f1420).
  `applyOverlays` (the traffic raster, the place icon tiers) runs on each frame step and sets a
  layer only when its state changes.
- On the live map the route, the preview's routes, the turn arrows, the destination and the
  corridor furniture are style layers (`CarLiveLayers`, ids `vela-car-*`) in the snapshot path's
  colors and pixel widths, each in the draw-order table (6.3, Draw order; `MapLayerOrder.CAR_ROUTE`,
  `CAR_ARROWS`, `CAR_MARKS`). The lines and arrows go under every label by the phone's route rule
  (`MapLayerOrder.route`), each above the one before; the furniture and the destination go on
  top. `MapLayerOrderTest` replays them on each look's car style. Data goes up only when it
  changes. The drive's line is three pieces:
  the whole route in the driven gray, shown only with "Road behind you" on; a `PIECE_M` (400 m)
  piece with line metrics at the line's width; and the line ahead from the piece's end, split by
  traffic grade (each segment takes its midpoint's grade, the snapshots' rule, `CarLiveMath.runs`).
  The piece's gradient (`CarLiveMath.pieceSteps`) is the driven part up to the arrow's cut, gray
  with the trail on and clear with it off, then the line's own colors: each traffic run from where
  it starts, or lavender while paused. Since the line ahead starts at the piece's end, nothing is
  drawn under the piece's clear part. Moving the cut is a paint change, made when it
  crosses one of the gradient's 256 texels (about 1.6 m), and so is a pause or a change of the
  trail setting. A piece starts `PIECE_BEHIND_M` (60 m)
  behind the cut and moves on when the cut comes within `PIECE_AHEAD_MIN_M` (80 m) of its end;
  the line ahead goes up again with it.
- The piece and the line ahead have two copies (`CarPieceSlots`; layers `vela-car-ahead-b` and
  `vela-car-piece-b` above their twins), because a paint change lands on the next frame and a
  source's new geometry a frame or more later: moved in place, the piece's new gradient would paint
  its old geometry, and the road behind the arrow would show in the line's colors. A move uploads both
  into the hidden copy, each feature tagged with a generation number (`g`), drawn at
  `PENDING_OPACITY` (0.004; at 0 MapLibre never tiles the source) with its own gradient. Each frame
  while it waits, `querySourceFeatures` asks whether its tiles hold that generation, the piece and
  then the line ahead (unless that is empty or starts off the view); on the second frame they do
  (`SEEN_FRAMES`), it goes to full opacity and the other copy is hidden and its sources emptied in
  the same frame, so a copy shown early draws nothing rather than an old piece. It shows without
  waiting when its piece is off the view (`projection.visibleRegion`, read once a frame while a copy
  waits) or under `PENDING_MIN_PX` (4 px) long on screen, which the tiler drops, and after
  `MAX_PASSES` (40) frames whatever its tiles say. The first piece of a drive shows at once: its copy
  is empty. A move while a copy waits replaces it. A copy cut from an earlier route (a reroute or a
  traffic update waiting for its tiles) keeps its paint. The four layers have no opacity transition.
  The frame loop runs while a copy waits. A turn arrow is two line layers and its head a symbol
  turned and pitched with the map. The lights and stop signs are symbols sized by zoom stops from
  `controlGlyphPx` (`CarLiveMath.glyphSizeStops`) and the other furniture circles, all from z13.5.
  Style images are added at 160 dpi, which MapLibre reads as one pixel per pixel.
- The puck, the preview's time bubbles, the result pins, the speed badge and limit sign, the road
  pill and the credit are an overlay view over the map, drawn by the snapshot path's canvas code
  with the map's projection and `FrontClip`.
- A drive hides the basemap's road numbers (`MapLayerOrder.BASEMAP_SHIELDS`) and draws the driven
  road's own along the route, the phone's rule (6.3, Vela's basemap layers: `RouteShields`, one
  every 1,600 m), with the phone's shield images (`RoadShields.images`) at the overlay scale, from
  `SHIELD_MIN_ZOOM` (z11). On the live map they are the symbol layer `vela-car-shields`, above the
  turn arrows and under the labels (`MapLayerOrder.CAR_SHIELDS`, the route shields group); on
  snapshots they are drawn on the canvas inside the visible area, and one that would overlap
  another is left out. With no route the basemap's numbers show, `CarStyle.SHIELD_SPACING_PX`
  (400 px) apart along a road, twice Liberty's 200: the spacing is on the ground, and the tilted
  map packs the far ones together on the screen. With the basemap's numbers on, a drive on I-80
  at the Davis fixture showed the Interstate's number five times on one 720 by 825 screen.
- What Vela draws over the car map has one size rule, `CarScale`, as the host's own cards follow
  its density: each size is written for scale 1 and drawn at `UNIT` (0.6) times the surface's
  density (its dpi over 160). A surface under `MIN_SHORT_DP` (480 dp) on its short side takes
  them smaller in proportion, and the scale is held between 0.4 and 1.5. At 160 dpi, whatever
  the screen's size, the road pill is 27.6 px tall with 15.6 px text and the US limit sign 41 by
  53 px, near Google's car screen (a 25 px pill, a 42 by 46 px sign at 800 by 480 and 1280 by 720
  on the Desktop Head Unit); a 720 by 825 surface lent at 120 dpi takes 0.45 and a 1920 by 720
  one at 240 dpi 0.9. At scale 1: the arrow's square `PUCK_PX` (100, times the Arrow size
  setting, at least 16 px), a result pin's radius `PIN_R` (28), the destination's `DEST_R` (22)
  with a 6.5 px ring and a 7.5 px center, the credit's text `CREDIT_PX` (18, at least 8 px), a
  corridor dot's radius `DOT_R` (9, held between 3 and 12 px), the time bubbles' 24 px text, and
  the stop sign below. The route line, its turn arrows (a 13 px indigo edge, a 9.5 px white body
  and a 19 px head) and the basemap stay in surface pixels: the map's pixel ratio is 1. Sized by
  density, the overlays keep the host's cards' proportions at any dpi; sized by the screen's short
  side in pixels they drew larger than the cards on a 120 dpi surface and smaller on a 240 dpi one.
- The arrow and the speed badge and limit sign, the two things read at a glance, take
  `CarScale.glance`: the same rule on a surface taken to be at least 160 dpi. Dial `carGlanceMin`
  sets the least scale, `GLANCE_MIN` (0.6), and 0 turns the floor off. The short side still
  shrinks them, so they never take more of the screen than of an 800 by 480 screen at 160 dpi.
  0.6 is the largest floor that leaves every surface at 160 dpi or more as it is, and the size at
  which both are near Google's: its car is about 37 by 44 px at 160 dpi, measured as its sign on
  I-80 at the Davis fixture. A 720 by 825 surface at 120 dpi draws them at 0.6 against 0.45: the
  arrow's square is 60 px against 45 (its disc 44 px across) and the US sign 41 by 53 px against
  31 by 40. The road pill's room leaves the speed corner at that scale.
- The live map falls back to snapshots for the rest of the session when building or attaching it
  throws, when it has drawn no frame `FIRST_FRAME_MS` (6 s) after it started (a style still
  loading gets up to `STYLE_WAIT_MS`, 20 s), or when MapLibre reports a render error or a failed
  shader compile. Snapshots start `LIVE_HANDOVER_MS` (300 ms) after the display is released,
  because a lock fails while the display still holds the buffer queue. The dial set to 0 does the
  same at the next surface, and set back to 1 the next surface goes live again.
- `VelaCar` at debug level logs, once a second while the live map renders, `live map N fps` with
  the frames, the worst gap between them, MapLibre's own figure (`setOnFpsChangedListener`) and the
  cap, and `live map loop` with the frame loop's steps and camera moves. At each swap of the line's
  copies it logs `route piece moved: copy shown after N frames` and why (`tiles`, `unseen`,
  `backstop`).
- On AARE's car preview on an Android 14 emulator whose GL is SwiftShader, at the Wilmington
  fixture, the same three tilt eases drew 106 live frames in 18 s, with the frame loop at 59 steps
  a second, and 120 snapshots in 19 s (median 106 ms each). The emulator's software GL bounds both
  there.
- On a Pixel 4a through the Desktop Head Unit (a 1190 x 700 map at 160 dpi), on a demo drive from
  Davis toward Sacramento with the phone's screen off, the live map drew a median 56 frames a
  second (10th percentile 31) and the app used about 85% of one core. The snapshot path on the same
  drive drew 12.6 a second (median 48 ms each) at about 184%. The CPU stayed at 54 C with no
  thermal status over about four minutes. The dial reads at the next surface, so the A/B restarted
  the head unit between arms.
- On a second such drive, in arms of 40 to 60 s along the way, with the phone's screen on and Vela
  in front: showing `CarPhoneCard`, the live map's median was 57 frames a second (10th percentile 48
  past each arm's first 10 s) with the app at about 80 to 110% of one core; with the screen off, 58
  at about 71%; with the phone's map drawing ("Show map here"), 52 (10th percentile 30), and 33 to
  37 in the dense stretches (downtown Davis, the interchange into downtown Sacramento) at 3.2 to 5
  cores. On the open freeway the two came out equal (58). A card arm in downtown Sacramento, right
  after a head unit restart and at thermal status 2, drew 50.
- The snapshot path is MapLibre's public `MapSnapshotter` rendered to a bitmap and drawn on the
  car surface with a canvas, one snapshot at a time, asked for every `TICK_MS` (70 ms) while
  anything moves.
- `onSurfaceAvailable` releases the `Surface` it held before taking the new one. A screen change
  delivers a new object for the same buffer queue, and the old object keeps the queue's CPU
  connection until it is released or collected. Until then `lockCanvas` fails on the new one
  and no frame is drawn. A failed lock logs once under `VelaCar`.
- It resolves the same patched style file as the phone map (a plain style URL leaves the car on
  Noto) and takes the phone's palette through the `StyleLayers` interface
  (`applyMapTheme(SnapshotterHost(...), dark, amoled)`; `StyleHost` on the live map). The snapshot
  path applies the palette from the first snapshot callback, because the style observer never
  fires for a style handed over as JSON, and that first frame is discarded. Both paths apply it
  again when the car's day/night changes, on the style already loaded. The palettes do not set
  the same properties (the night ones color every label and its halo and dim the landuse fills,
  the day one leaves Liberty's), so before the first palette `PaletteBaseline` reads the style's
  paint, and before each later one it puts that paint back: text color, halo color and halo
  width on every symbol layer, color, opacity and outline on fills, color on lines and the
  background, color and opacity on extrusions, and the filters of the four place layers
  `PoiIcons.applyToLiberty` narrows. A day palette after a night one then paints as on a style
  loaded fresh. The overlays set the place tier filters again after each palette. With `setprop
  log.tag.VelaCar DEBUG` each palette logs a digest of the paint the baseline covers, the same
  for a day palette on a fresh style and one after night.
- The palette points the basemap's place layers at Vela's category markers (`vela-poi-<group>`,
  `PoiIcons.applyToLiberty`), so the car adds them to its style as the phone's `PoiIcons.addTo`
  does: the live map in `CarLiveLayers.install`, the snapshot path with `MapSnapshotter.addImage`
  once the snapshotter is built (a JSON style has loaded by then) and again when a style from a
  URL finishes loading. `PoiIcons.mapMarkers` draws them at the car's density (`mapDpi`, the
  host's surface dpi) at the size the phone's map gives them in dp: the phone's marker is 100 by
  92 px at the phone's own density, so beside a 420 dpi phone a 160 dpi head unit gets 39 by 36
  px, shown at the layers' `icon-size` 0.8. They are gray backed, never the satellite white.
- The snapshotter cannot add a layer or a source, so the layers the phone's `ensureLayers` adds
  to Liberty at runtime are written into the patched style's JSON before it loads (`CarStyle.inject`):
  the flat `vela-wetland` and `vela-plaza` twins over the hidden patterned originals, `vela-pitch`
  and `vela-commercial` above `park`, `vela-trails` and `vela-bikeroutes` below `road_minor`, the
  style light at `LIGHT_INTENSITY` (0.25, the phone's `B3D_LIGHT`), and Google's traffic raster
  (`vela-traffic-src`, the phone's calibration `trafficTileUrl`, `raster-opacity` 0.6, no fade) above the
  top road, bridge or building layer (the phone's `MapLayerOrder.traffic`) with visibility
  `none`. The water names move under the roads, as the phone's `sinkWaterLabels` does
  (`MapLayerOrder.waterSink`). The ids are the phone's, so the palette functions
  color them. On a look Vela does not paint only the raster goes in (`twins = look.painted`). The twins' filters and anchors are kept the same as `ensureLayers` by hand. While
  the patched style does not exist yet the plain URL loads, without them; the next render after
  the file appears rebuilds the snapshotter on it (`reloadIfPatched`), so the Traffic switch and
  the fills do not wait for the next connection.
- With no validated network (a car Wi-Fi or a hotspot with no internet counts as none, as on the
  phone) and a downloaded basemap installed, the map draws from the downloaded files (SPEC 7.5,
  rules 5 and 6). The style is the phone's offline one (`MapFonts.offlineStyle`: the look's
  patched cache, else the bundled Liberty painted as the Vela look), then `CarStyle.inject`, then
  `OfflineStyleJson.fromFiles`. The file is `BasemapTileStore.installedFor(center, keepMounted =
  true)`, else any region, else the world file. The source's max zoom is that file's, or under
  the world file the deepest region's. The style is planned off the main thread (`planStyle`)
  before the snapshotter is built or the live map loads it (`planLiveStyle`), and both take the
  plan through `adoptPlan`, which sets the engine's network hold. The frame on screen stays until
  the new style is set; the live map then covers it until the palette is on.
- Every `BASEMAP_CHECK_MS` (4 s) the renderer asks again, network first, then the file, and
  when the answer changed builds the style again, at most once per `BASEMAP_SWAP_MS` (10 s): a
  new snapshotter, or a new style loaded into the live map (`CarLiveMap.reloadStyle`). The same
  check keeps `LocalBasemapTiles`' list of files current in a process the car started. The live
  map keeps its style across surfaces: a destroyed surface lets the engine's network hold go and
  the next surface takes it again.
- A failed snapshot draws nothing: the screen keeps its last frame, or stays black before the
  first. The reason is logged under `VelaCar` once a minute per reason, addresses cut to their
  host and tile numbers and decimals taken out (`scrubReason`). The live map's failed style load
  is logged through the same scrub.
- `applyOverlays` runs before each themed render: the traffic layer is visible with no route when
  the phone's Traffic layer is on and "Use Vela without Google" is off, as on the phone, and
  never while the map is drawn from the downloaded files. The basemap place icon tiers take the
  phone's `applyPoiTierFilters` (vegetation out; fuel only during a drive) with `namedOnly`: a
  place with no name is left out, as the palette's `hideNameless` leaves a freshly loaded phone
  style, since the tiers are the car's only place icons. Each is set again only when its state
  changes.
- Each snapshot's time, zoom, tilt, traffic state and speed are logged under `VelaCar` at debug
  level (`setprop log.tag.VelaCar DEBUG` on the phone), the measure of what a raster or a tilt
  costs per frame.
- `QuietSnapshotter` drops the library's overlay, and the renderer draws its own single
  OpenStreetMap credit. The credit, the speed badge and sign and the road pill stay inside the
  part of the host's stable area that is visible now (`CarLiveMath.cornerArea`): the stable area
  alone kept the badge off the map buttons, but a host can keep a card column inside its stable
  area (Gearslip does), and there the credit sat under its trip card. With no overlap over
  `MIN_AREA_PX` (40 px) each way, the stable area, else the visible area, else the surface. The
  credit sits in that area's bottom left, 13 px times the overlay scale in, and is drawn last.
  The speed corner and the road pill move up off its box (`clearOfCredit`, 8 px times the
  overlay scale clear), and a pill that would then touch the arrow is left out.
- The renderer takes GPS fixes, the simulated position and a demo drive's or replay's fixes,
  snaps the puck to the route during a drive, glides it between the roughly 1 Hz fixes with
  `FollowEstimator`, and eases the heading (`BEARING_EASE` 0.22 per `TICK_MS` 70 ms tick), the
  camera bearing (`CAM_BEARING_EASE` 0.3, then equal to the heading), the tilt (`TILT_EASE` 0.05)
  and the zoom (`ZOOM_EASE` 0.06). Each ease is taken in time, `1 - (1 - e)^(dt / 0.07)`
  (`CarLiveMath.ease`), so a display frame and a snapshot tick follow the same curve. With Zoom to the next turn, `followZoom` frames the turn for
  the flatter of the camera's tilt now and the tilt it is heading for (`turnZoom` at the current
  tilt while it is more than `TILT_FRAME_SLACK_DEG` short of `tiltAt` of the solved zoom): framed
  for a tilt not yet reached, the turn slid off the top, under the turn card, where the view
  tilts up from top-down about a mile out on a freeway (#995). The solve also takes the arrow's
  place under the camera's center (`belowCenterDp`, the arrow's row less half the surface
  height): the camera moves its target rather than padding the view, so a tilted row above the
  arrow reaches less ground than the same row above the center. Taken as the center, the reach
  at 55 degrees was overstated about 2.6 times on an 800x480 head unit, and from about 1.5 km to
  0.3 km out at town speed the turn sat past the top of the map. A fix with no speed takes the distance since the last fix over
  the time between them (0.2 to 5 s apart), capped at `FIX_SPEED_MAX_MPS` (70): read as parked,
  it held the zoom at its closest. A fix with no bearing takes the direction from the last fix
  once it has moved `FIX_COURSE_MIN_M` (3 m).
- The arrow's heading is the GPS course above `STOPPED_MPS` (1 m/s) with a bearing accuracy of
  45 degrees or better, a fix wider than `Stillness.ACC_TRUST_M` (30 m) counting only from
  `Stillness.SLOW_MPS` (3 m/s); else, while moving or before any heading is known, the route's
  direction at the engine's own progress along it (`NavState.traveledM`, the way OsmAnd and
  Organic Maps anchor the arrow to the route rather than to the fix), the segment nearest the fix
  only off the route; stopped, the last heading, so a wide fix at a light before a turn no
  longer swings the arrow between the two streets. A crawl under 3 m/s on a wide fix, or while
  the phone is at rest (`Stillness`), is a speed of 0. The heading is kept in every view, so a
  north-up map still turns the arrow.
- The view is heading-up (`headingUp`) while following with no preview and no overview, the
  phone's `NorthLock` off, and either a drive or, with `TurnWithTravel` on, the map-only landing (parked too) or the free-drive latch: the smoothed speed
  (`DRIVE_SPEED_TAU_S` 1 s) past `DRIVE_LATCH_MPS` (2.5) with a course known. The latch holds
  through a stop and lets go when the follow ends (a pan, a zoom button, the overview); recenter
  sets it again at once when the car is already moving. Heading-up, the camera bearing is the
  heading, the tilt is `CarFraming.NAV_TILT_DEG` (55) and the arrow sits at `PUCK_DOWN` (0.86) of
  the visible area's height, as low as Google Maps keeps its car on the same screen (about 0.9 at
  1280 by 720, drive and landing alike), so more of the road ahead shows. In a drive with the road
  pill on, the arrow rises off that row to leave the pill room under it, down to the corner area's
  bottom: half the arrow's square at the glance scale, then `PILL_GAP` (8), `PILL_H` (46) and `PILL_LOW` (10) px times
  the overlay scale (`CarLiveMath.puckRowY`), 68 px at 160 dpi. `PILL_MIN` is 6 px at scale 1
  below `PILL_LOW`, so an arrow drawn a few pixels below its row keeps the pill under it. The arrow rises
  no higher than `PUCK_DOWN_MIN` (0.80) of the way down, where Google's car sits on an 800 by 480
  screen (73 px above the map's bottom at 800 by 480, 1280 by 720 and 1920 by 720 on the Desktop
  Head Unit at the Davis fixture); on a map shorter than the room over 0.20 (342 px at 160 dpi
  with the normal arrow, 417 px with the XL one), it keeps its row and the pill goes beside it.
  On Gearslip's preview the arrow rises 11 px at 800 by 480 and 160 dpi (a 412 px visible area)
  and 16 px at 1920 by 720 and 240 dpi (618 px); at 1280 by 720 and 160 dpi and 720 by 825 and
  120 dpi it keeps its row and the pill its level place. The room is kept for the whole drive, whether a road name is known or not, so the arrow
  does not move when one comes and goes. Otherwise the view is north-up, flat and centered on the arrow.
- Zoom follows speed whenever the view follows a moving car, drive or not: `CarFraming.navZoom`,
  `ZOOM_NEAR` (17.2) at rest to `ZOOM_FAR` (15.0) at `ZOOM_FAR_KMH` (110) and above, a straight
  line between. In a drive with the phone's "Zoom to the next turn" on, the zoom is the lesser of
  that and the zoom that frames the next maneuver `TURN_MARGIN_PX` (40) under the top of the
  visible area, with the phone's floor, the camera turns toward the maneuver by
  `NavFraming.turnYaw`, and the tilt flattens with the zoom (4.7, Framing). The maneuver is
  `NavTurnTarget.pointFor` on the session's route and step, cached per step. Otherwise the zoom
  is the user's. A zoom button, a pinch and a framing (`framePoints`) set the eased target
  (`zoomTarget`) with the zoom, so one made while a snapshot is out holds instead of easing back
  toward the old level (`requestRender` re-aims the target only between snapshots).
- The arrow lands on the wanted pixel two ways. Down the screen the camera target is moved:
  `CarFraming.targetOffset` gives the ground offset in pixels at the center's scale, the flat
  screen offset at tilt 0, and under tilt the solution of MapLibre's perspective (camera distance
  `0.5 * height / tan(FOV / 2)`, `FOV_RAD` 0.6435), where the ground nearer the camera draws
  larger. Meters per pixel assume 512 px tiles. Across the screen the camera's center of
  perspective is moved instead, with left or right camera padding of twice the arrow column's
  distance from the surface's middle. A tilted camera draws the road straight ahead straight up
  only through that center, and with the target moved across, a straight road through an arrow
  234 px right of the middle of a 1280 px surface leaned 14 degrees toward it.
- On the snapshot path the route, its driven part, the destination and the dots along it are
  drawn with `MapSnapshot.pixelForLatLng`, and only for ground in front of the camera; the live
  map's overlay projects through the same clip. Tilted, the
  camera has ground behind it, and the projection answers for a point there with its mirror
  image through the screen. `FrontClip` (`CarFraming.kt`), built with the camera each frame
  is drawn with, keeps the points no more than `CarFraming.behindLimitPx` behind the target:
  `(1 - FRONT_MARGIN) * cameraDistance / sin(tilt)`, with `FRONT_MARGIN` 0.15, which at the drive
  tilt lands about six screen heights below the center. `project` drops a point past it, and
  `pathOf` ends the line at the crossing and picks it up where it comes back. Flat, there is no
  limit.
- Only what can land on the snapshot is projected. `CarViewBox` is the box around the ground at
  the bitmap's four corners (`latLngForPixel`), grown by `MARGIN` (a quarter of its size) on every
  side; `pathOf` lifts the pen across points whose segments miss it, and traffic spans, lights,
  signs and cameras off it are skipped. Each projection is a call into MapLibre, and a long
  route has thousands of points.
- The arrow is the phone's puck bitmap, turned to its heading as the map draws it: a point
  `PUCK_AIM_PX` (40) ground pixels ahead of it along the heading is projected, and the arrow
  points at it. The heading minus the camera's bearing is the flat answer and the fallback;
  tilted, a turn on the ground is a wider turn in the picture.
- It lies on the tilted road, as the phone's follow overlay does: squashed on the screen's
  vertical by the cosine of the camera's tilt (`CarLiveMath.puckSquash`, never under 0.2), after
  a turn chosen so that, squashed, it points along the projected heading
  (`turnBeforeSquash`). The live map's overlay draws again when the tilt moves 0.3 degrees.
- The car, UFO, pirate ship and duck icons (`PuckStyle.shape`) are the phone's 3D models, not
  the flat top-down bitmaps: on both paths `drawPuck` draws the model in the arrow's square at
  the camera's tilt and the heading against the camera's bearing, each in `PuckMesh.STEP_DEG`
  (0.25 degree) steps, as the phone's follow overlay does, and the squash is for the plain arrow
  alone. The car makes its own instance (`PuckModels.create`) when the icon changes: the duck
  keeps its last render at one size, and the phone's and the car's sizes differ. The duck renders
  on its worker thread, and a render that lands draws the car map again (`SmoothDuck.onLanded`).
  A top-down picture squashed by the tilt reads as flattened on the road, so only the plain arrow
  is squashed.
- A pan moves the center by the finger's travel in meters (`shiftCenter`). Reading the new center
  off the last snapshot's `latLngForPixel` adds the visible-area offset to every scroll event. A
  pinch keeps the point under the fingers in place. A fling decays exponentially (`FLING_TAU_S`
  0.35 s, stops under `FLING_STOP_PX_S` 40 px/s), stepped by the render loop and stopped by
  recenter, zoom, overview and route preview. The map recenters `RECENTER_MS` (6 s) after a pan.
- From z13.5 (`CORRIDOR_MIN_ZOOM`) the renderer draws the `CarBridge` lights and stop signs as
  the phone's glyphs (`trafficLightBitmap`, `stopSignBitmap`; issue #844), and rail crossings,
  speed humps, speed cameras and the plate cameras along the route from the bundled set as dots;
  a new route drops the last one's plate cameras at once. With no route and no preview it draws
  the plate cameras in view instead, with "Surveillance cameras" (`Flock`) on, as the phone's
  map does: read off the main thread from the bundled set for the view grown by half its size on
  every side (`CarViewBox.padded`), and read again once the view leaves that box or its center
  leaves the box's middle half (`serves`). The view is the ground at the frame's corners
  (`CarViewBox.around`), the snapshot's or the live map's projection. The live map puts them in
  its corridor layer, shown with no route and no preview. A stop sign is
  `controlGlyphPx`: `GLYPH_PX` (40) times the overlay scale, 24 px at 160 dpi, scaled with zoom
  as the phone scales its glyphs (0.7 at z14, 1 at z15.5, 1.3 at z17), between 10 and 64 px; a
  light is `LIGHT_TALL` (1.4) times that tall.
- The speed badge and the limit sign draw during a drive and on the map-only landing
  (`setDriveScreen`), with `SpeedDisplay` on. They are sized by the glance scale (issue #817):
  the badge's radius is 46 px times it, and the text, the sign and its strokes follow. They sit in the bottom right of the corner
  area (`cornerArea`, below), clear of the map buttons, and move up above the arrow where they
  would touch it.


### 10.7 Street View

The panorama is rendered in-app (`app/streetview/`, `ui/place/StreetViewScreen.kt`). Google's
WebGL embed serves a stripped shell that renders black on ANGLE. Do not retry it.

#### Requests

- Metadata by location is a POST to `streetViewSearchUrl` (Google's
  `MapsJsInternalService/SingleImageSearch`, content type `application/json+protobuf`) with the
  JSON body `streetViewSearchBody` (`{LAT}`, `{LNG}`, `{RADIUS}`; remotely replaceable). It is
  asked at 50 m, then 200 m (`STREETVIEW_RADII_M`): a store behind its lot has imagery within
  that. The body asks for Google's own imagery only (`[2,1,2]`), because the tile loader cannot
  show user photo spheres. The reply is bare JSON.
- The old GET, `GeoPhotoService.SingleImageSearch`, has answered "decommissioned" since
  2026-10-05 (checked again 2026-12-05 at the Davis fixture) and is not asked. Builds from
  before that date lack the POST and cannot be repaired remotely.
- Metadata by pano id comes from `photometa/v1` (`streetViewPanoUrl`, `{PANOID}`), whose response nests the pano node one level
  deeper and carries a `)]}'` guard. Both lookups are authorized by a
  `Referer: https://www.google.com/maps/` header. The address, copyright and position are inside
  the pano node, not at the root.
- Tiles come from `streetviewpixels-pa.googleapis.com/v1/tile` (`streetViewTileUrl`, `{PANOID}`
  `{X}` `{Y}` `{ZOOM}`). The `/v1/thumbnail` path (`streetViewThumbUrl`, `{PANOID}` `{YAW}`) answers
  only with the full parameter set Google's own pages send (`cb_client`, size, yaw, pitch, field
  of view) and a browser `User-Agent` (the calibrated one, which the app's image loader sends to
  that host; no referer is needed, checked 2026-10-10). Bare, it returns 403.

#### Rendering

- `StreetViewTiles` stitches the highest level at most 4096 px wide and `PanoramaView` textures
  it onto a GLES2 sphere. Never stitch the full 16384x8192 level: about 400 MB of texture.
- Beside it, the level at most `PREVIEW_W` (1024 px, two tiles on a modern pano) loads too and is
  shown first when it lands before the full one, which then fades in over it. Two more tile
  requests per pano, for the pano already being fetched. Only the full picture is cached.
- The tile pyramid is not one shape. Modern panoramas are `512 * 2^z` wide. Captures from before
  about 2016 are `416 * 2^z` and some have only four levels. The grid is sized from the
  panorama's own level dimensions, or the loader requests tiles past the edge and paints black
  bands. A stitch that is not 4096x2048 is scaled to it, which is exact for an equirect.
- The sphere is viewed from inside (culling off) with natural U (`uv = u`). A flipped U mirrors
  the panorama, which reads as backwards signage.
- Compass frame: Google puts the capture heading at the texture center (u = 0.5) and the
  renderer's yaw 0 looks at u = 0.75, so compass bearing B is renderer yaw
  `B - captureHeading - 90`. Use `setCompass(panoHeading, faceCompass)`. Never pass a compass
  bearing as a raw yaw, and never overwrite the pano's own `headingDeg`, which is the texture
  reference.
- Zoom is the horizontal field of view. A fixed vertical field of view narrows the view when the
  pane grows.

#### Which panorama

- The search response's Street View thumbnail URL carries the pano id and the camera yaw, and
  both are used as given. For an entry with no thumbnail the fallback is geometric: the nearest
  pano, and when that is not on the address's street, probes at `STREET_PROBE_RADII_M` (24 m and
  40 m) along both perpendiculars for one that is. Geometry alone mis-picks.
- Walking fetches the neighbor by pano id, never by nearest location, or a walk lands on a
  different-year capture at the same spot. Time travel resolves the historical pano's own
  metadata, because epochs differ in pyramid shape and in heading by up to 180 degrees.

#### Viewer

- Walk arrows are chevrons lying on the road (`GroundArrows`): 6 m out along each neighbor's
  bearing, seen from 2.5 m up, projected through the panorama's own camera (yaw, pitch,
  horizontal field of view), so they turn and foreshorten as the view moves and drop off the
  bottom when it looks up. A tap within 72 dp of a chevron walks there (`PanoramaView.onTap`);
  invisible 56 dp boxes on them carry TalkBack's label and D-pad focus.
- A walk moves at once: the view zooms in up to 14 degrees over 450 ms while the next pano
  loads, and the next pano fades in over 350 ms from that zoom, easing back out. It faces the
  compass direction you were looking, as Google's does. Its heading and texture land on the same
  GL frame (`setPanorama(bitmap, heading, face)`), since aiming first turned the old picture by
  the new pano's heading at every corner. The spinner waits 700 ms on a step.
- The viewer is a top-aligned pane over the live map (0.55 of the height, or full screen), not a
  dialog. It reports its pose so the map draws the puck and a view cone. The camera eases to the
  panorama on each hop only, never per yaw frame. A tap on the visible map moves the panorama
  there.
- A `SurfaceView`'s window hole does not follow a pure-Compose resize, so the full-screen toggle
  recreates the view (`remember(full)` inside `key(view) { AndroidView(...) }`) and re-feeds the
  texture and the current yaw.
- Viewed panoramas are kept in `core/data/StreetViewCache` (`files/svcache`: one metadata JSON
  and one stitched JPEG per pano, `MAX_BYTES` 150 MB, oldest dropped) under the "keep viewed
  places" setting (`OfflinePlaces`). The network is asked first and the saved copy is used only
  when it gives nothing. Deciding "offline" up front showed "no imagery" on streets that have it
  whenever the offline guess was wrong. With neither, an offline phone is told the spot was not
  viewed before. The cache is cleared by its own button, by "Clear history" and by "Delete all
  offline data", and is read off the main thread.
- A preview floats on the map for an open place whose search reply names a pano
  (`StreetViewThumb` in `MapFloaters`): above the card's left corner in portrait, beside the
  panel in landscape. It is one `/v1/thumbnail` request with the reply's pano id and yaw. It
  follows the photo settings, and it is not drawn with Google off, offline, when the picture
  fails to load, or while the place sheet itself is off screen (`SheetEdge.shown`, set by the
  sheet's own position reports and cleared when it leaves: the search page keeps the place
  selected).
- The pano comes from the place's first search reply, else from its details reply
  (`PlaceDetails.svPanoId`, carried over in `mergeDetails` with its own yaw), else, for a Google
  listing only, from the nearest-pano lookup the Street View button makes, faced at the place
  (`MapViewModel.thumbPano`, once the details are in), since some businesses have no pano in
  either reply. Google was already asked about that listing by name, so the lookup's point tells
  it nothing new. A tapped building, a dropped pin and a saved point never trigger it.
- With no picture to load by itself (no pano, Load photos off or on tap, or the picture failed),
  the window still shows, as the Street View figure over "360°" on the dark fill (the
  wallpaper's secondary container with Material You colors on), and a tap
  opens the viewer through `openStreetView`, the card button's lookup; nothing is requested
  before the tap. Not for a drawn shape, and not with Google off or offline.

### 10.8 Content gating

`ShowReviews` and `LoadPhotos` (`ui/PlaceContent.kt`) gate the fetch as well as the render, so
off means no scrape traffic. `HideAdult` sets the `:core` `CategoryFilter` flag, which filters at
the `search` and `nearbyPlaces` seam on category only, never name, with multilingual keyword
lists. It also drops the bars chip from the quick categories, which the filter would empty.
`HideExternalLinks` hides the website pill and row, the OpenStreetMap link on the source line and
the book/order action. The Street View pill opens the in-app viewer, so that switch leaves it
alone. It is hidden only when Google is off. A new review, photo or external-link surface goes
behind the matching holder.

---

## 11. Remote resilience

At launch `CalibrationStore` loads its cached bundle, then fetches `calibration.json` and the
detached `calibration.json.sig` from
`https://raw.githubusercontent.com/PimpinPumpkin/Vela/main/`, and when that does not answer
(no reply, a transport error, or a copy whose signature does not verify) from the copy on the
website, `https://velamaps.org/calibration.json` (`VelaLinks`, 11.4). It adopts the remote
bundle only if:

1. the signature verifies (ECDSA P-256 with SHA-256 against `PINNED_PUBLIC_KEY`);
2. every request URL in it (`Calibration.requestUrls`) names one of `www.google.com`,
   `google.com`, `maps.googleapis.com`, `streetviewpixels-pa.googleapis.com` or `mt1.google.com`
   (`ALLOWED_HOSTS`). The host is read as written, between `https://` and the first `/`, `?` or
   `#`, and must match exactly: a port, user info, a placeholder or another scheme fails;
3. `version` is higher than the active one (`Calibration.DEFAULT.version` stays 1).

Otherwise the active bundle stands. A cache that fails the same checks falls back to
`Calibration.DEFAULT` for one launch.

`parseBundle` takes the compiled default for a missing key. A `Calibration` field it does not
read is not remote, so grep `CalibrationStore` for a new field's name. The bundle carries:

- Requests: endpoint URLs, pb templates, `photosProto`, `reviewFeedProto`,
  `streetViewSearchBody`, the search-as-you-type request (`suggestEndpoint`, `suggestPb` with
  `{SPAN} {LNG} {LAT} {W} {H}`), the dropped-pin request (`revealEndpoint`, `revealPb` with
  `{SPAN} {VLNG} {VLAT} {W} {H} {LNG} {LAT}`, all but the window required) and the RPC header
  value `rpcContext`.
- Other Google addresses: `reviewFeedEndpoint`, `streetViewSearchUrl`, `streetViewPanoUrl`
  (`{PANOID}`), `streetViewTileUrl` (`{PANOID} {X} {Y} {ZOOM}`), `streetViewThumbUrl`
  (`{PANOID} {YAW}`), `trafficTileUrl` and `satelliteTileUrl` (`{z} {x} {y}`, filled by
  MapLibre), `transitPageUrl` (`{ORIGIN} {DESTINATION} {DATA} {HL}`), `placePageUrl`
  (`{CID} {HL}`), `cidPageUrl` (`{CID}`), `homeWarmUrl`, `photoWarmUrl`, `myMapsKmlUrl` and
  `myMapsViewerUrl` (`{MID}`). A pushed template that lacks one of its placeholders
  (`Calibration.TEMPLATE_PLACEHOLDERS`) keeps the compiled value; the other fields still apply.
- Positions: `paths`, `directionsPaths`, `suggestPaths`, `revealPaths` (`line1`, `line2`,
  `address`, `lat`, `lng`, `details`, `partsKey`: the parts object's key as a one-number path,
  `parts`, `street`; 3.1), `stopBoardIndices`.
- The browser identity fields.
- Word tables: `statusClosedWords`, `statusOpenWords`, `transitCategoryWords`,
  `transitExcludeWords`, `transitNotStationWords` (the categories of a bus, coach or ferry stop,
  whose board is never a station's, section 8), `bikeShareSkip` (bike-share operators never drawn as stations, section
  8), `nameFilterFoodWords` (the dishes and drinks a search along a route
  takes as describing words, SPEC 5.6), `reviewWords`, and the review scrape's CSS
  `reviewSelectors`.
- `transitLineColors`: colors for transit lines whose feed has none, by agency and line (section
  8, Stops and boards). An agency in the bundle replaces that agency's compiled lines; the other
  agencies keep theirs. A value that is not a color is skipped.
- Fleet defaults: `defaultVoiceId`, `defaultVoiceSpeaker`, `defaultVoiceSpeed`,
  `defaultMapPalette`, `defaultPlacesSource`, `classicRoutePicker`.
- `tuning`: name-to-number dials, listed in 11.5 with how each is read.
- `notices`: `id`, `level`, `title`, `body`, `url`, and `text`, the other languages:
  `{"de": {"title": "...", "body": "...", "url": "..."}, "pt-BR": {...}}`. `title`, `body` and `url`
  are English. The app shows the entry for the language its screens are in
  (`AppLocale.shown`, through `NavStringsRegistry.tagOf`): the whole tag, else its language, else
  any entry in that language, else English. Keys match without case, with `_` as `-`, and `he`/`iw`
  and `id`/`in` both work. An entry's missing `url` keeps the English one (`Notice.inLanguage`). A
  build from before `text` reads the English fields. Level `urgent` is a modal dialog, any other a
  dismissable card; both show on the bare map only. Notices are read with the rest of the file at
  launch, and the file is asked again for its notices alone every `noticeCheckMin` minutes (15)
  while Vela is on screen, and at once on coming back when that long has passed
  (`CalibrationStore.recheckNotices`). A newer file found that way is cached for the next launch,
  which adopts the rest of it; pulling a notice from the file takes it off the screen too.
- `carApps`: the Android Auto replacements Settings > Android Auto lists and its card names
  (10.6), in order: `[{"name": "Gearslip", "url": "https://github.com/twinksoftware/Gearslip",
  "note": "..."}, ...]`, `note` optional. An entry with a blank name, or a `url` that is not https
  with a host, is dropped; at most six are kept (`CarApp.parse`). A `note` that is blank, not
  text or longer than 160 characters is left out and the entry stays. Missing, not a list, or
  nothing left: the compiled list, Gearslip (`https://github.com/twinksoftware/Gearslip`), AARE
  (`https://github.com/prototux/AARE`), Graphene Auto
  (`https://github.com/psychobarge/graphene-auto`) and myCar
  (`https://github.com/SirioNero/MyCar`). The card names the first, the suggested one. A `note`
  is shown as written, untranslated; the built-in lines are translated.
- The community services' addresses: `overpassMirrors` (a list), `osrmBaseUrl`,
  `valhallaBaseUrl` and `transitousBaseUrl` (Community services, below).
- `transformsJs`: JavaScript run by `JsSandbox` in Rhino with `optimizationLevel = -1` (ART
  cannot run Rhino's bytecode), `initSafeStandardObjects` (no Java or IO) and a 2 s kill switch.
  Keep rules are in `core/consumer-rules.pro`. `JsTransforms` exposes `parseSearch(rawResponse)`
  and `transformPlaces(placesJson)` over the flat `PlaceJson` contract. No script, a missing
  function or any error leaves the compiled Kotlin result. Logic it cannot express ships as a
  release.

#### Community services

The bundle can move, slow or stop the requests to the open services (`data/OpenServiceDials`),
so a server that moves, goes down or asks Vela to back off is a push, not a release. An address
field is https with a host, printable ASCII, no query or fragment, at most 300 characters; a
trailing slash is dropped (`CalibrationStore.serviceUrl`). A bad address is dropped and the
compiled one stands. It never rejects the bundle, and these hosts are not held to the Google
host check above. A switch is on at 0.5 and above. Every number is clamped, and one that is not
a number is the compiled default.

- Overpass (`OverpassEndpoints.run`). `overpassMirrors` replaces the four compiled mirrors:
  tried in order, at most eight, bad entries dropped, none left means the compiled list.
  `overpassOff` makes no request and returns null, which every caller reads as every mirror
  failing. When every mirror answers 429 or 5xx, no Overpass request is made for
  `overpassCooldownSec` (60 s, 0 to 3600, 0 for none), and each call in that time returns the
  same null at once, so the map does not ask all of them again on every pan while they refuse.
  A network error or timeout on any mirror, any other status or an unreadable body starts no
  cooldown: that is the phone's connection or the query, not the servers refusing.
- FOSSGIS OSRM. `osrmBaseUrl` is the server (`https://routing.openstreetmap.de`) for every OSRM
  request, the along-route `table` (`AlongRouteDetour`) included; the backend path (`routed-car`
  and the others) follows it. `osrmTries` (3, 1 to 3) caps the tries of
  every OSRM route request; a reroute's single try stays one. `openRouterOff` does what the adb
  switch `openRouterDown` does (4.6): the open router's route for a trip, with or without stops,
  answers nothing, and the route comes from Google or the downloaded region. The open router's
  other requests still go out (walking routes, lanes for a matched stretch, naming a provisional
  Google route, the turn-ban probes, the line for a Google route without one), and so does every
  Valhalla request.
- FOSSGIS Valhalla. `valhallaBaseUrl` is the server (`https://valhalla1.openstreetmap.de`);
  `/route`, `/trace_route` and `/trace_attributes` follow it. `valhallaTries` (2, 1 to 3) is the
  tries of a planning bike route; a reroute makes one, and the matcher and the car routes make
  one each.
- Transitous. `transitousBaseUrl` is the server (`https://api.transitous.org`); `/api/...`
  follows it. `transitousOff` makes no request, and each call answers as it does when Transitous
  fails (section 8 names each fallback): kept line cells and cached stops still draw. The dials
  are in section 8: `transitLineCells`, `transitLineConcurrency`, `transitStopsMinZoom`,
  `stationNameMatch`, `osmStations`, `osmComplexM`, `departureTwins`, `bikeShareRefreshSec` and
  `bikeShareGroupsMin`.
- Nominatim. Its usage policy allows one request a second at most and asks that an app can be
  switched off it without an update, and asks for caching. It answers a point's address when
  the phone's earlier answers, Google (unless it is off) and the address packs have no mapped
  house number for it (3.1). Its answers are kept 30 days (`PinAddressCache`). `NominatimGate`, shared by every Nominatim
  lookup, starts this phone's lookups at least `nominatimGapMs`
  apart in the order they came: 0 by default, which spaces nothing, and 1000 to 10000 ms when a
  bundle sets it above 0. A caller waits its turn and none is dropped; one canceled while it
  waits uses no turn. `nominatimOff` makes no lookup and answers null, as a
  failed lookup does: a pin Google did not name takes the packs' street, else reads "Dropped
  pin", and a house-number tap keeps its number without a street. A link's bare point waits for its name at most `LINK_PIN_NAME_MS` (6 s), inside the
  link's 8 s per place (`LINK_PLACE_TIMEOUT_MS`), and stays a dropped pin after it, so a trip of
  many points still finds every one.

#### Daily health check

`.github/workflows/google-health.yml` runs at 14:20 UTC and on dispatch. A failed scheduled run
mails the maintainer. Nothing is posted.

- `GoogleHealthProbeTest` runs the app's request builders and parsers with the repository's
  `calibration.json` from the Davis fixture (search, directions with and without avoid-highways,
  autocomplete, a dropped pin's address, the review feed, photos) and prints
  `HEALTH|check|OK|BLOCKED|DRIFT|detail`. The `reverse` check wants a street part and "Davis" in
  the address at 38.5531,-121.7562.
- `DRIFT` (an unreadable answer, or the avoid flag ignored) fails the run. `BLOCKED` (403, 429,
  the sorry page, a consent wall: a datacenter IP's treatment) is a warning.
- The review-feed check retries after 3 s and 8 s. A withheld reply (a payload ending
  `true,[true]`) is `BLOCKED`.
- `scripts/check-chrome-ua.py` fails the workflow when the claimed Chrome major is behind a
  Windows stable major that has been out 7 days, or ahead of stable, or when the Cronet pin
  (`vela.cronetVersion`) is more than one major behind the claimed major. A pin ahead of the
  claim passes. The check reads main, so a pin that has moved on canary counts once canary
  reaches main.

Locally: `./gradlew :core:testDebugUnitTest --tests '*GoogleHealthProbeTest' -DvelaLive=true --rerun-tasks`.
`-DvelaChecks=reverse,suggest` runs only the checks named.

---

### 11.4 The project's own links

Every address the app has of its own project is in `core/config/VelaLinks`: the repository,
its API, the download releases, the raw files on main, the website (`site`, velamaps.org), the
GitHub Pages address (`pages`, where the map fonts, the F-Droid repository and the docs live)
and the donate page, and the files derived from them (the settings file, each data manifest,
the world basemap, the map fonts, the speech models, the UK fuel file, the painted roads, and
the Android Auto guide on the docs site, `androidAutoGuide`, and the guide to Google's developer
verification, `keepUpdatingGuide`).
The website and the Pages address are separate keys on purpose: the site can move without
touching what installed apps fetch. Settings > About offers both the website and the
repository, each through its own key, so either host can go away without the other door
closing. Nothing else in the code holds
one of these as a literal. A signed bundle's `links` object replaces any of them by name:
pushing `releases` alone moves every file under it, pushing one key moves that one. Only https
links under known names are accepted; anything else rejects the bundle. A build's own link
(`-PobfManifestUrl=` for a local server) wins over the default and loses to a pushed one.

The settings file is asked for where the last bundle said it lives, then where the build was
compiled to look, then at the website's copy (`calibrationMirror`, pushed then compiled; the
site workflow publishes `calibration.json` and its signature to velamaps.org on every change
to them). Moving the project: push a bundle whose `links` name the new places while the old
ones still answer; each app keeps that bundle and applies it at the next launch, so it asks
the new places from then on, the settings file included; then change the defaults in
`VelaLinks` for the next release. If GitHub stops answering before that push, the website's
copy is where the bundle goes. The browser identity for the project's own requests
(`VelaConfig.VELA_UA`) carries the repository link and follows it.

### 11.5 Tuning dials

`Calibration.tune(key, compiledDefault)` reads a dial: the phone's adb override first, then the
bundle's `tuning`, then the compiled default. A value that is not a finite number is skipped.
The override is `adb shell setprop debug.vela.tune.<key> <n>`. `AppTune.install` hands its
reader to `:core` as `TuneOverride.reader` before `VelaApp` injects anything, so a dial read in
`:core` (`RecheckDials`, the nearby-places fan-out) takes the override too. App code reads
through `AppTune.value` and `AppTune.on`, which are the same read. Each key's property is read
at most once a second, so a setprop applies within a second and a dial read every frame costs a
map lookup.

An `adb-only` key is read with `AppTune.local`, `localOn` or `text`, never from the bundle. A
switch that opens the app up for inspection is one of these.

A pushed value reaches a phone at its next launch and only a newer push undoes it, so a remote
dial that sizes or times something is clamped where it is read. A Clamp of `none` is an
adb-only number or a threshold where any value is safe. A switch is on at 0.5 and above unless
its row says otherwise.

`TuningDialsTest` scans the `:core` and `:app` sources and fails when a key read there has no
row, a row names a key nothing reads, a row's Reach does not match how the key is read, or the
rows are out of order. One row per key on one line, sorted by key with case ignored.

| Key | Default | Clamp | Reach | Read in | What it does |
| --- | --- | --- | --- | --- | --- |
| `againstPassFixes` | 2 (`NavEngine.AGAINST_PASS_FIXES`) | 1 to 2: with 3 the car collects the reroute's hits first | remote+adb | `NavEngine.kt` | fixes in a row a match that rule moves more than 80 m ahead must hold for before progress takes it |
| `againstPassM` | 20 (`NavEngine.AGAINST_PASS_M`) | 0 turns it off, else up to 100 | remote+adb | `NavEngine.kt` | on a drive at 5 m/s or more, meters added to a match on a pass of the line running more than 120 degrees against the car's course, so on a route that drives a road twice the car is placed on the pass going its way (4.6, Progress and off route) |
| `agedSession` | 1 | switch | remote+adb | `GoogleMapsDataSource.kt` | per-place requests (details, photos, the review feed) ride the WebView's aged Google session; 0 sends them on the app's own |
| `alongWindows` | 10 (`RouteCorridor.MAX_WINDOWS`) | 1 to 10 | remote+adb | `MapViewModel.kt` | search windows along a long route (5.6) |
| `ambientBothSettleMs` | 1500 | 300 to 5000 | remote+adb | `MapAskDials.kt` | the same wait in Both mode |
| `ambientCapMax` | 140 | 20 to 300, not under `ambientCapMin` | remote+adb | `MapViewModel.kt` | nearby places on screen from z17.5 in (5.4) |
| `ambientCapMin` | 45 | 10 to 200 | remote+adb | `MapViewModel.kt` | nearby places on screen at z14 and out; the cap ramps to `ambientCapMax` by z17.5 |
| `ambientFanoutPermits` | 4 | 1 to 13 | remote+adb | `GoogleMapsDataSource.kt` | parses at a time in the nearby-places fan-out; read once per process |
| `ambientFreshSec` | 180 | 0 to 1800 | remote+adb | `MapAskDials.kt` | a fetch this recent that covers the view is reused with no new ask (disk-loaded areas never count) |
| `ambientMinZoom` | 14 | 13 to 17 | remote+adb | `MapAskDials.kt` | below this zoom no fan-out runs and Google's dots clear |
| `ambientMoveM` | 180 | 50 to 2000 | remote+adb | `MapAskDials.kt` | a pan this far asks for the view's places again |
| `ambientPrefetch` | 1 | switch | remote+adb | `MapAskDials.kt` | the four-neighbor fan-out warm-up (Google mode, unmetered only) |
| `ambientSettleMs` | 300 | 100 to 3000 | remote+adb | `MapAskDials.kt` | wait after the view settles before the fan-out |
| `ambientSlimRefetch` | 1 | switch | remote+adb | `FanoutDials.kt` | the one refetch of a cold session's stripped pool |
| `ambientTerms` | 15 | 1 to 15 | remote+adb | `FanoutDials.kt` | cap on the nearby-places fan-out's category searches; keeps places, school, park first (cap 8 = the lean set) |
| `ambientZoomDelta` | 0.8 | 0.3 to 3 | remote+adb | `MapAskDials.kt` | a zoom change this large asks again |
| `arriveAheadDeg` | 35 (`NavEngine.ARRIVE_AHEAD_DEG`) | 0 turns it off, else up to 80 | remote+adb | `NavEngine.kt` | a destination within this many degrees of straight on past the end of the route's line, its direction over the last 8 m, has no side: "You will arrive at your destination", "You have arrived" (4.6, Guidance) |
| `arriveAheadRouterDeg` | 20 (`NavEngine.ARRIVE_AHEAD_ROUTER_DEG`) | 0 keeps every such side, else up to `arriveAheadDeg` | remote+adb | `NavEngine.kt` | the same for a side the router read against its own line (an OSRM, Valhalla or on-phone route): taken away only this near straight on |
| `bikeShareGroupsMin` | 10 | 5 to 120 | remote+adb | `OpenServiceDials.kt` | how long the bike-share systems found around the view or a trip are kept |
| `bikeShareRefreshSec` | 60 | 30 to 600 | remote+adb | `OpenServiceDials.kt` | how often the bike-share stations around the view are asked again |
| `browseZoom` | 15.5 | 12 to 18 | remote+adb | `VelaMapView.kt` | zoom of the launch fly-to, of Re-center with nothing open, and of a fly to a place with its sheet up |
| `browseZoomFocus` | 16.5 | 12 to 18 | remote+adb | `VelaMapView.kt` | zoom of Re-center with a sheet or side panel up |
| `browseZoomWide` | 14.5 | 12 to 18 | remote+adb | `VelaMapView.kt` | zoom of a fly to a target with no sheet up |
| `camLeadS` | 0.4 | 0 to 2 | remote+adb | `VelaMapView.kt` | seconds ahead of the arrow the drive camera aims; 0 aims at the arrow. Read every 2 s |
| `camTurnTau` | 0.35 | 0.1 to 3, else the default | adb-only | `VelaMapView.kt` | seconds the drive camera takes to swing through a turn; read once per drive |
| `carCheck` | unset | 1 to 5, else none | adb-only | `CarReadiness.kt` | stands in a phone state for the Android Auto readiness check: 1 not recorded, 2 ready, 3 sandboxed Play, 4 no Play, 5 no Android Auto (10.6) |
| `carDriveAlerts` | 1 | switch | remote+adb | `DriveAlerts.kt` | a drive on the car screen with no phone navigation controller gets the speeding and camera alerts along its route from the car's fixes (4.7, Alerts from the fixes); 0 leaves it with none |
| `carFrameCap` | 0 | 0, or 15 to 60 | remote+adb | `CarLiveMap.kt` | the live car map's frame cap, frames a second (10.6, The map); 0 takes the car display's rate (30 to 60), and a cap below it holds the map there, for a host that sends the car fewer frames than its display reports. Read at each new car surface |
| `carGlanceMin` | 0.6 | 0 to 1.5 | remote+adb | `CarMapRenderer.kt` | the least overlay scale for the car map's arrow and speed badge and limit sign (`CarScale.glance`, 10.6): they are drawn as on a surface of at least this over 0.6 times 160 dpi, never taking more of the screen than of an 800 by 480 screen at 160 dpi; 0.6 changes nothing at 160 dpi and above, and 0 turns the floor off |
| `carLiveMap` | 1 | switch | remote+adb | `CarMapRenderer.kt` | the car screen's map is the live `MapView` (10.6); 0 draws it with snapshots. Read at each new car surface |
| `carNoRouteAlerts` | 1 | switch | remote+adb | `DriveAlerts.kt` | the speeding and camera alerts run from the fixes with a car screen up and no route, as in driving mode (4.7, Alerts from the fixes); 0 runs them in driving mode only |
| `carReadiness` | 0 | switch | adb-only | `CarReadiness.kt` | turns on the Android Auto readiness page and card, built and not shipped (10.6); read once per process |
| `carVoiceHandoff` | 1 | switch | remote+adb | `CarVoiceHandoff.kt` | the spoken lines and chimes go to a car app that takes them (Gearslip's map voice service) for the car's directions channel, and that app's own spoken turns stay quiet (10.6, Voice through the car app); 0 leaves the car app to speak the turns |
| `cjkSpeechCps` | 5 (`CJK_SPEECH_CPS`) | 2 to 20 | remote+adb | `NavStrings.kt` | characters a second a Chinese or Japanese line is taken to be said at, for the engine's "over before the turn" tests (4.6, Guidance); 13 measures it as an alphabet |
| `cookieLog` | 0 | switch | adb-only | `CronetTransport.kt` | logs (`VelaCookies`) each Google request's Cookie header by count and bytes, each cookie's name and value length, the reply's status and the cookies it set; never a value (3.6, Sessions) |
| `crawlFraction` | 0.35 (`CRAWL_FRACTION`) | 0.1 to 0.8 | remote+adb | `RecheckDials.kt` | under this share of the step's own pace is a crawl (4.6) |
| `crawlMinPaceMps` | 12 (`CRAWL_MIN_PACE_MPS`) | 5 to 30 | remote+adb | `RecheckDials.kt` | a step timed slower than this, in m/s, never counts as a crawl |
| `crawlRecheckSec` | 45 (`CRAWL_RECHECK_INTERVAL_MS`) | 20 to 120, not over `recheckSec` | remote+adb | `RecheckDials.kt` | re-check interval while the car crawls |
| `crawlResetSec` | 120 (`CRAWL_RESET_MS`) | 30 to 600 | remote+adb | `RecheckDials.kt` | a crawl this long over starts the count again |
| `crawlTries` | 4 (`CRAWL_FAST_TRIES`) | 0 to 10 | remote+adb | `RecheckDials.kt` | early re-checks per crawl; 0 turns the crawl watch off |
| `degradedRecheckSec` | 20 | 10 to 120, never over recheckSec | remote+adb | `RecheckDials.kt` | re-check interval while the route is degraded or off Google's line (the fast heal) |
| `degradedTries` | 6 | 0 to 10, 0 turns the fast heal off | remote+adb | `RecheckDials.kt` | fast-heal re-checks per degraded route, then the normal interval |
| `demoClock` | unset | above 0, else none | adb-only | `DemoClock.kt` | pins "now" to this many minutes after midnight, for screenshots |
| `demoSpeedup` | 1 | above 1, else 1 | adb-only | `MapScreen.kt`, `NavController.kt` | runs Simulate driving this many times faster |
| `departureTwins` | 1 | switch | remote+adb | `OpenServiceDials.kt` | a run two transit feeds list is one row on a station's board (8, Stops and boards); 0 lists each feed's copy |
| `detailsCacheSec` | 900 | 60 to 86400 | remote+adb | `MapAskDials.kt` | how long a place's details (popular times) are reused |
| `devCommands` | 0 | switch | adb-only | `DevCommands.kt` | lets the adb developer commands answer and act (14.2, Developer commands) |
| `directionsRerouteTries` | 1 | 1 to 3 | remote+adb | `DirectionsDials.kt` | Google directions tries on a reroute (urgent fetch) |
| `directionsRetryMs` | 300 | 200 to 5000 | remote+adb | `DirectionsDials.kt` | backoff step: the wait before retry n is this times n, jittered by half |
| `directionsTries` | 3 | 1 to 3 | remote+adb | `DirectionsDials.kt` | Google directions tries on a planning fetch |
| `divergeBack` | 1 | switch | remote+adb | `DirectionsDials.kt` | the open route also leaves Google's course where its own line runs `divergeBackM` from Google's (4.2, The via-snap); 0 reads only Google's line |
| `divergeBackM` | 500 | 100 to 5000 | remote+adb | `DirectionsDials.kt` | meters a point of the open route may be from Google's line before the two go different ways |
| `divergeBackStepM` | 100 | 25 to 1000 | remote+adb | `DirectionsDials.kt` | the open route is read every this many meters for `divergeBack` |
| `dotLog` | 0 | switch | adb-only | `MapViewModel.kt`, `VelaMapView.kt` | logs each fix's distance to the dot and the road snap's timings (`VelaDot`) |
| `drivenOfferAlways` | 0 | switch | adb-only | `NavController.kt` | offers to save the route driven after every drive, whether or not it left the planned one |
| `exitEarly` | 1 | switch | remote+adb | `VoiceDials.kt` | a drive's two-mile line before a freeway exit at the end of a long stretch (4.6, Guidance); 0 turns it off |
| `exitEarlyM` | 3200 (`EXIT_EARLY_M`) | 1600 to 5000 | remote+adb | `VoiceDials.kt` | meters before the exit the two-mile line is said |
| `exitEarlyMps` | 22.2 (`EXIT_EARLY_MPS`) | 0 to 40 | remote+adb | `VoiceDials.kt` | the slowest the car may be going, in m/s, for the two-mile line |
| `exitEarlyStretchM` | 4800 (`EXIT_EARLY_STRETCH_M`) | `exitEarlyM` to 20000 | remote+adb | `VoiceDials.kt` | the shortest stretch from the merge, ramp, fork or keep before an exit (or the route's start) that has the two-mile line |
| `exitFarM` | 850 (`EXIT_FAR_M`) | 400 to 1250, 0 turns it off | remote+adb | `VoiceDials.kt` | the farthest out a drive's freeway exit says its first approach line, "In half a mile" |
| `farNearGapS` | 12 (`NavEngine.FAR_NEAR_GAP_S`) | 0 turns it off, else 1 to 30 | remote+adb | `VoiceDials.kt` | on a drive, a roundabout's or U-turn's far line due less than this many seconds before its near line, at 15 m/s or the car's speed when faster, is not said, and the near line is the step's one approach line (4.6, Guidance) |
| `fasterOfferTtlS` | 45 (`FASTER_OFFER_TTL_S`) | 0, or 15 to 600 | remote+adb | `NavSession.kt` | an unanswered faster-route offer is dropped as a dismissal after this many seconds, so re-checks go on (4.6, Rechecks and faster routes); 0 never drops it |
| `feedDump` | 0 | switch | adb-only | `VelaApp.kt` | saves raw review-feed replies to the app's files; read at launch |
| `fitFlipDeg` | 60 (`StepFit.FLIP_DEG`) | 0 (off), else 30 to 179 | remote+adb | `StepFit.kt` | a bare turn with no bend its way, on a bend the other way this sharp within 20 m, takes the line's side instead of being dropped (4.2, Steps on the line); 0 turns it off |
| `fixLead` | 1 | switch | remote+adb | `VelaMapView.kt` | carries each fix forward by its age along its course (`FixAge`); 0 takes it as it is |
| `freeFusedOff` | 0 | switch | remote+adb | `FreeFused.kt` | 1 steers guidance by the fix as it came instead of FreeFused (4.6) |
| `gestureDeclutter` | 0 | switch, not 0 | adb-only | `VelaMapView.kt` | brings back hiding the drive's labels during gestures, for A/B |
| `googleKeepSteps` | 1 | switch | remote+adb | `NamingDials.kt` | a keep or slight turn of Google's off onto another road needs a step where the line does not bend, in the exit's window (4.2, Stretches); 0 counts only Google's turns that bend 45 degrees |
| `googleRingNotExit` | 1 | switch | remote+adb | `DirectionsDials.kt` | a step of Google's that takes a numbered exit of a junction (a roundabout named for its place) or leaves a parking lot is no exit (4.2, LineNamer); 0 leaves out only a step that says "roundabout" |
| `googleStepPoints` | 1 | switch | remote+adb | `DirectionsDials.kt` | Google's own short step list is placed step by step at each step's point on the line, between a start and an arrival (3.4); 0 places them by their share of the step meters, the last at the line's end |
| `gpsBrake` | 1 | switch | remote+adb | `VelaMapView.kt` | the drive arrow slows at the GPS speed's own trend when that brakes harder; 0 off |
| `gpsBrakeBelow` | 20 | 0 to 40 | remote+adb | `VelaMapView.kt` | m/s under which `gpsBrake` acts |
| `gyroCourse` | 1 | switch | remote+adb | `VelaMapView.kt` | the drive arrow turns with the gyroscope between fixes; 0 off. Read every 2 s |
| `gyroTrace` | unset | none | adb-only | `GyroTurn.kt` | a nav trace (a path, a file in the app's external files folder, or a trip id) whose `gyro_dps` turns the drive arrow in place of the gyroscope (gyro playback, 4.10); read when a drive starts |
| `gyroTraceAt` | unset | none | adb-only | `GyroTurn.kt` | the `elapsedRealtime` in ms at which the played trace's `t_ms` 0 falls; MockDrive sets it at a trip's first fix |
| `headLeadS` | 0.3 | 0 to 2 | remote+adb | `VelaMapView.kt` | seconds ahead of the arrow its heading is taken. Read every 2 s |
| `headWinMin` | 12 | 0 to 40 | remote+adb | `VelaMapView.kt` | meters either side of the arrow its heading's chord spans at least. Read every 2 s |
| `interstateEye` | 1 | switch | remote+adb | `NavStrings.kt` | an Interstate is said with a stressed I ("eye 80") everywhere, and "toward" before one gets no comma (9.1); 0 says "I 80", and "Interstate 80" after a comma following "toward" |
| `keepUpdating` | 1 | switch | remote+adb | `KeepUpdating.kt` | the "Keep Vela updating" notice and the "The update didn't install" message on a phone with Google's verifier (15, Keep Vela updating); 0 shows neither. The guide and the About row stay |
| `keepUpdatingNotice` | 0 | switch | remote+adb | `KeepUpdating.kt` | 1 shows the one-time "Keep Vela updating" notice on a phone with Google's verifier; off until enforcement reaches sideloads (15, Keep Vela updating) |
| `keepUpdatingShow` | unset | 1 or 2, else none | adb-only | `KeepUpdating.kt` | shows the "Keep Vela updating" notice (1) or the "The update didn't install" message (2) at this launch on any phone, past every other test (15, Keep Vela updating) |
| `lanesHeal` | 1 | switch | remote+adb | `RouteHeal.kt` | a reroute's route whose matched stretches went without lane detail is re-checked on the fast cadence and the same course with lanes replaces it (4.6, Rechecks and faster routes); 0 keeps it |
| `layerDump` | unset | text | adb-only | `MapLayerDump.kt` | each new value logs the map's layer stack once under `VelaLayers` (`scripts/map-layer-order.sh`); set before the map is created, so restart the app |
| `letterRouteJoin` | 1 | switch | remote+adb | `NavStrings.kt` | English says a route number written as one letter, a space and the number ("E 4", "A 100") as the letter and the number (9.1); 0 says a compass letter as its word and lets an "A" read as the article |
| `lineNamedFallback` | 1 | switch | remote+adb | `DirectionsDials.kt` | with the open router silent, Google's top route has its turns named from the map tiles, marked short of names (4.1); 0 sends Google's abbreviated steps |
| `lodPitch` | 30 | 20 to 90 | remote+adb | `VelaMapView.kt` | tilt in degrees past which far tiles load at a lower zoom; 90 turns tile level of detail off. Read at map creation |
| `lodRadius` | 1 | 0.5 to 4 | remote+adb | `VelaMapView.kt` | tiles around the center kept at full detail |
| `lodScale` | 6 | 1 to 10 | remote+adb | `VelaMapView.kt` | how fast detail drops with distance; higher loads fewer tiles |
| `lodShift` | 0 | -1 to 0 | remote+adb | `VelaMapView.kt` | zoom levels the tilted view's tiles are shifted down |
| `lookPastQuiet` | 1 | switch | remote+adb | `VoiceDials.kt` | a silent step (a straight-on rename) does not hold back the next step's lines, which come at that step's own distances (4.6, Guidance); 0 waits until the car reaches the silent step |
| `lowerAfterDistance` | 1 | switch | remote+adb | `NavStrings.kt` | English lowers an instruction's opening word after "In 500 feet," ("In 500 feet, turn right") (9.1); 0 keeps it as written ("In 500 feet, Turn right") |
| `matchKeepsSteps` | 1 | switch | remote+adb | `NamingDials.kt` | a stretch's match whose road pieces did not come keeps its own steps, and the tiles only name its plain turns (4.2, Steps for a stretch); 0 lets the tiles' steps replace it when they have names |
| `matchTileNameM` | 40 (`StretchNamer.TILE_NAME_M`) | 10 to 100 | remote+adb | `NamingDials.kt` | meters from such a match's bare turn a tile step of the same type may be to name it |
| `modeEtaBike` | 1 | switch | remote+adb | `MapAskDials.kt` | prefetch the bike time |
| `modeEtaDrive` | 1 | switch | remote+adb | `MapAskDials.kt` | prefetch the drive time when directions open in another mode |
| `modeEtaTransit` | 1 | switch | remote+adb | `MapAskDials.kt` | prefetch the transit time (a hidden Google page load) |
| `modeEtaWalk` | 1 | switch | remote+adb | `MapAskDials.kt` | prefetch the walk time |
| `nativeDetails` | 1 | switch | remote+adb | `MapViewModel.kt` | reads a place's details with one request; 0 from the hidden page (3.7) |
| `nativePlacePhotos` | 1 | switch | remote+adb | `MapViewModel.kt` | reads a place's first photos with one request; 0 from the hidden page |
| `nativeReviewFeed` | 0 | switch | remote+adb | `MapViewModel.kt` | 1 asks the review feed for a place's first reviews |
| `navBubblesDetached` | 0 | switch | remote+adb | `VelaMapView.kt` | 1 keeps the cross-street bubbles while the drive camera is off the car |
| `navTraceLog` | 0 | switch | adb-only | `NavTrace.kt` | writes each nav trace row to logcat (`VelaNavTrace`); read every 5 s |
| `netLog` | 0 | switch | adb-only | `CronetTransport.kt`, `VelaApp.kt` | Cronet's network log for 90 s and the WebView remote inspector |
| `noMatch` | 0 | switch | adb-only | `VelaApp.kt` | routes without the map matcher (`ValhallaRouter.matchOff`); read at launch |
| `nominatimGapMs` | 0 | 0 (off), else 1000 to 10000 | remote+adb | `OpenServiceDials.kt` | least time between two Nominatim lookups on a phone; a second caller waits its turn |
| `nominatimOff` | 0 | switch | remote+adb | `OpenServiceDials.kt` | no reverse lookup; each caller gets null, as from a failed lookup |
| `noticeCheckMin` | 15 | 0 (launch only), else 1 to 1440 | remote+adb | `MapViewModel.kt` | minutes between two looks at the settings file for notices while Vela is on screen; only its notices are taken before the next launch (11, `notices`) |
| `offline` | 0 | switch | adb-only | `MapViewModel.kt` | the app takes itself to be offline, to try the offline search and geocoder |
| `offLineRecheckM` | 300 | 100 to 1500 | remote+adb | `RecheckDials.kt` | a route off Google's line still re-checks this near the end while its fast heal lasts |
| `onewayTwins` | 1 | switch, above 0 | adb-only | `VelaMapView.kt` | one-way roads drawn on a twin layer; 0 for the single layer |
| `openGenericBlockTop` | 3 | 0 to 50 | remote+adb | `VelaMapView.kt` | a generic place (default, health) keeps its icon only in its block's top this many (5.3) |
| `openGenericHideRank` | 120 (`GENERIC_HIDE_RANK`) | 10 to 1000 | remote+adb | `VelaMapView.kt` | a generic place ranked past this in its 400 m cell is not drawn |
| `openGenericMinProminence` | 4 | 0 to 15 | remote+adb | `VelaMapView.kt` | a generic place this prominent is exempt from both generic rules |
| `openIconCapClose` | 16 | 1 to 100 | remote+adb | `VelaMapView.kt` | icons per block from z18.5 |
| `openIconCapMax` | 40 | 1 to 200 | remote+adb | `VelaMapView.kt` | icons per block from z19.5 |
| `openIconCapNear` | 8 | 1 to 100 | remote+adb | `VelaMapView.kt` | icons per block from z17.5 |
| `openLabelCap` | 20 | 1 to 100 | remote+adb | `VelaMapView.kt` | names kept per 400 m cell from z17.5 |
| `openPromZ16` | 5.5 | 0 to 15 | remote+adb | `VelaMapView.kt` | a place this prominent gets its icon at z16 whatever its rank |
| `openPromZ17` | 5 | 0 to 15 | remote+adb | `VelaMapView.kt` | the same at z17 |
| `openRankZ16` | 3 | 0 to 50 | remote+adb | `VelaMapView.kt` | the top this many per 400 m cell get icons at z16 |
| `openRankZ17` | 8 | 0 to 50 | remote+adb | `VelaMapView.kt` | the same at z17 |
| `openRouterDown` | 0 | switch | adb-only | `VelaApp.kt` | takes OSRM and Valhalla as down, to try the fallbacks; read at launch |
| `openRouterOff` | 0 | switch | remote+adb | `OpenServiceDials.kt` | what the adb hook `openRouterDown` does: the open router's route for a trip answers nothing, so the route comes from Google or the downloaded region (other OSRM and all Valhalla requests still go out) |
| `openSearchWaitMs` | 6000 (`OpenSearchWait.WAIT_MS`) | 1000 to 12000 ms | remote+adb | `OpenSearchWait.kt` | the longest a search Google refused, on the phone or the car, or a car search whose Google reply failed, waits for the open search (Photon) before it answers without it (5.6) |
| `openSoon` | 1 | switch | remote+adb | `PlaceContent.kt` | Settings > Search "Include places opening soon" is offered; 0 hides it and leaves it out of the settings search, and the Open now filter and default go back to open places and Google's open now answer (5.6) |
| `openSoonFew` | 10 | 0 (never) to 60 | remote+adb | `PlaceContent.kt` | with "Include places opening soon" on, when fewer of Google's plain answer than this pass the Open now filter, Google's open now answer joins it (5.6) |
| `openSoonMin` | 30 | 5 to 120 | remote+adb | `PlaceContent.kt` | minutes ahead a closed place may open in and still pass the Open now filter with "Include places opening soon" on (5.6) |
| `osmComplexM` | 160 (`OsmStations.COMPLEX_M`) | 0 to 400 | remote+adb | `OpenServiceDials.kt` | meters between the outlines of two OSM stations whose names say one station, for them to be one icon (8, Stations from OSM) |
| `osmStations` | 0 | switch | remote+adb | `OpenServiceDials.kt`, `OsmStationFiles.kt` | station stops join the OSM station a downloaded station table places them in, one icon per OSM station complex under OSM's name (8, Stations from OSM); 0 groups by the feed rules alone and downloads no table |
| `osrmTries` | 3 | 1 to 3 | remote+adb | `OpenServiceDials.kt` | cap on the tries of every OSRM route request (a reroute's 1 stays 1) |
| `overlayCoverFrac` | 0.18 | none | remote+adb | `VelaMapView.kt` | share of probe points on an OSM building above which the building overlay hides (6.4) |
| `overlayProbeSlowMs` | 50 | 5 to 2000 ms | remote+adb | `VelaMapView.kt` | a building-overlay probe that waits longer on the render thread stops its run, and the next waits 10 s (6.4) |
| `overpassCooldownSec` | 60 | 0 to 3600, 0 = no cooldown | remote+adb | `OpenServiceDials.kt` | after every mirror answered 429 or 5xx, no Overpass request for this long (a network error or timeout starts none) |
| `overpassOff` | 0 | switch | remote+adb | `OpenServiceDials.kt` | no Overpass request; every caller gets null, as when every mirror failed |
| `paintedRoads` | 0 | 1 or 2, else off | adb-only | `VelaMapView.kt` | the painted-roads test layers: 1 the baked file, 2 built on the phone |
| `parkBtMovingSec` | 5 (`ParkWatch.MOVING_FRESH_S`) | 1 to 120 | remote+adb | `AutoParking.kt` | a moving fix of Vela's this fresh when the car's Bluetooth drops is a glitch mid-drive and saves nothing; an older one leaves it to a new fix |
| `parkBtTest` | 0 | switch | adb-only | `CarBluetoothReceiver.kt` | lets a test broadcast run the parking save path |
| `photoDatesRpc` | 1 | switch | remote+adb | `MapViewModel.kt` | 0 stops the request for a place's photo dates |
| `photosCacheSec` | 21600 | 60 to 86400 | remote+adb | `MapAskDials.kt` | how long a place's photos are reused before a reopen asks again |
| `pickedOnLine` | 1 | switch | remote+adb | `DirectionsDials.kt` | one of Google's other routes, picked or leading a drive's answer, is built on its own line as the top route is (4.2, `nameRoute`); 0 snaps the open router through it first |
| `pinchStartInch` | 0.1 | 0.02 to 0.5 | remote+adb | `MapZoomGestures.kt` | span change, in inches, before a pinch zooms |
| `placeDictionary` | 1 | switch | remote+adb | `PlaceDictionary.kt` | an English voice speaks with the app's place-name dictionary; 0 restores the voice's own. Read at voice load (9.1) |
| `placeRetryMs` | 2500 | the wait 0 to 20 s | remote+adb | `MapViewModel.kt` | wait before a place load's second try |
| `placeRetryStepMs` | 1000 | the wait 0 to 20 s | remote+adb | `MapViewModel.kt` | added to the wait for each further try |
| `placesOneSetRev` | 20260923 | none | remote+adb | `MapViewModel.kt` | a places archive this new or newer hides the basemap's own points |
| `placeTries` | 3 | 1 to 5 | remote+adb | `MapViewModel.kt` | tries per place load while Settings retries them |
| `provinceHighway` | 1 | switch | remote+adb | `NavStrings.kt` | English says a Canadian province's route as "Highway 401", Quebec's as "Route 132" (9.1); 0 says "State Route" |
| `puckGestureSwap` | 0 | switch, not 0 | adb-only | `VelaMapView.kt` | swaps to the map's own arrow symbol during gestures; read once per drive |
| `quickZoomDeadDp` | 20 | 0 to 80 | remote+adb | `MapZoomGestures.kt` | drag in dp before the one-finger zoom starts |
| `quickZoomPerHeight` | 4 | 1 to 10 | remote+adb | `MapZoomGestures.kt` | one-finger zoom levels per map height of drag |
| `recheckSec` | 120 (`RECHECK_INTERVAL_MS`) | 60 to 600 | remote+adb | `RecheckDials.kt` | a drive's re-check interval before its 25% spread (4.6) |
| `renameCurveOnly` | 1 | switch | remote+adb | `RouteGeometry.kt`, `ValhallaRouter.kt` | a rename, or the map matcher's turn onto a road of another name, at a node no other road the car may enter meets stays a silent rename however the road bends (4.2); 0 says it as a turn again |
| `renameSlightMaxDeg` | 45 | 10 to 59 | remote+adb | `RouteGeometry.kt` | the most that slight bend may turn and still be a rename (4.2) |
| `renameSlightQuiet` | 1 | switch | remote+adb | `RouteGeometry.kt`, `ValhallaRouter.kt` | the map matcher's slight bend onto a road of another name, with no road going on ahead, is a silent rename (4.2); 0 says "Turn slight left onto" |
| `replayLive` | 0 | switch, above 0 | adb-only | `NavController.kt` | a trip replay reroutes live (re-drive, 4.10) |
| `reviewsCacheSec` | 21600 | 60 to 86400 | remote+adb | `MapAskDials.kt` | how long a place's first reviews are reused |
| `roadEdge` | 1 | switch, above 0 | remote+adb | `VelaMapView.kt` | road edges |
| `roadNameSpacing` | 140 | none | adb-only | `VelaMapView.kt` | street-name spacing in px up to z16 |
| `roadNameSpacingClose` | 300 | not under `roadNameSpacing` | adb-only | `VelaMapView.kt` | street-name spacing at z18 |
| `roadNameSpacingMax` | 1500 | not under `roadNameSpacingClose` | adb-only | `VelaMapView.kt` | street-name spacing at z21 |
| `roadSnapOff` | 0 | switch | remote+adb | `VelaMapView.kt` | 1 stops moving the fix onto the road on a drive with no route (`RoadSnap`) |
| `roadWidthScale` | 1 | 0 to 3 | remote+adb | `VelaMapView.kt` | scales road, route and alternate widths in meters; 0 leaves the base curves |
| `routeIdDigits` | 5 (`ROUTE_ID_DIGITS`) | 0, or 5 to 12 | remote+adb | `RouteRef.kt` | a ref whose number runs to this many digits is a road's ID and no route: no shield, pill or spoken number (4.6); 0 turns the rule off |
| `routeOutline` | 1 | switch, above 0 | remote+adb | `VelaMapView.kt` | route outlines; read at style load |
| `searchRefusalHoldS` | 60 (`SearchRefusal.HOLD_S`) | 0 to 600 | remote+adb | `SearchRefusal.kt` | seconds after Google refuses a search that no search request goes to Google and the open search answers (5.6); 0 asks again at the next search |
| `searchRefusals` | 1 | switch | remote+adb | `SearchRefusal.kt` | a search, suggestion or next page Google refuses (`GoogleRefusal`) is not asked again, starts the hold, and the open search answers (5.6); 0 reads a refusal as a failed reply |
| `searchRefusalSim` | 0 | 1 to 3 | adb-only | `SearchRefusalSim.kt` | answers Google's search and autocomplete on the phone as a refusal and sends nothing: 1 HTTP 429, 2 the sorry page, 3 the consent wall (5.6) |
| `session400Sim` | 0 | 0 to 5 | adb-only | `Session400Sim.kt` | answers the next n searches typed after it is set with HTTP 400 on the phone and sends nothing; 0, then n again, arms it again (3.6, Sessions) |
| `sessionHeal400` | 1 | switch | remote+adb | `SessionHeal.kt` | a search, suggestion, nearby-places search, place details, dropped-pin lookup or directions request answered HTTP 400 starts a new Google session and is asked once more (3.6, Sessions); 0 reads the 400 as drift |
| `sessionHealGapMin` | 10 (`SessionHeal.GAP_MIN`) | 1 to 1440 | remote+adb | `SessionHeal.kt` | minutes between two new sessions started after a 400; a 400 within it is drift |
| `speedSignByRegion` | 1 | switch | remote+adb | `RegionRules.kt` | the speed limit is the American rectangle only when the phone's region is the US or a US territory, the red ring elsewhere, the UK's miles included (10.2); 0 draws the rectangle with miles and the ring with kilometers |
| `startJoin` | 1 | switch | remote+adb | `StartJoin.kt` | a drive started off its route's line (a parking lot) is not rerouted until it has reached the line or gone another way (4.6, Rerouting); 0 counts off-route fixes from the first |
| `startJoinAccM` | 20 (`StartJoin.FIRST_ACC_M`) | 5 to 50 | remote+adb | `StartJoin.kt` | a first fix wider than this does not say whether the drive starts on its line; the first one this good does |
| `startJoinAwayM` | 300 (`StartJoin.AWAY_M`) | 100 to 1000 | remote+adb | `StartJoin.kt` | a car this much farther from the route's first point than where it started, in a straight line, has gone another way |
| `startJoinFarGainM` | 90 (`StartJoin.FAR_GAIN_M`) | `startJoinGainM` to 500 | remote+adb | `StartJoin.kt` | a car this much farther from the line than the nearest it came has gone another way at any speed |
| `startJoinFirstFixes` | 5 (`StartJoin.FIRST_FIXES`) | 1 to 30 | remote+adb | `StartJoin.kt` | the first good fix says whether the drive starts on its line only within this many fixes of the start |
| `startJoinGainM` | 40 (`StartJoin.AWAY_GAIN_M`) | 10 to 300 | remote+adb | `StartJoin.kt` | a car at `startJoinMps` this much farther from the line than the nearest it came has gone another way |
| `startJoinM` | 20 (`StartJoin.JOIN_M`) | 5 to 60 | remote+adb | `StartJoin.kt` | a first fix farther than this from the line starts the drive unjoined; within it, moving the line's way, the car has reached the route |
| `startJoinMps` | 8 (`StartJoin.AWAY_MPS`) | 3 to 30 | remote+adb | `StartJoin.kt` | road speed: a first fix this fast starts on the route, and a car this fast `startJoinGainM` farther from the line than its nearest has gone another way |
| `startJoinS` | 90 (`StartJoin.GRACE_S`) | 10 to 300 | remote+adb | `StartJoin.kt` | fixes (a second each) the car has to reach the line before the off-route rules come back |
| `startJoinWrongDeg` | 120 (`StartJoin.WRONG_WAY_DEG`) | 90 to 170 | remote+adb | `StartJoin.kt` | a course this far or more off the line's way, inside the off-route corridor at the heading term's speed, counts toward a wrong way beside the street |
| `startJoinWrongFixes` | 2 (`StartJoin.WRONG_WAY_FIXES`) | 1 to 10 | remote+adb | `StartJoin.kt` | fixes in a row of that which end the start's wait: a wrong way, not a lot (4.6, Rerouting) |
| `startQuiet` | 1 | switch | remote+adb | `StartJoin.kt` | a reroute asked before the car has been on its route, in the first `startJoinS` plus 10 fixes of a drive, plans again quietly, once per start: no chime, no "Rerouting" (4.6, Rerouting); 0 announces it |
| `stateRouteKnownCodes` | 1 | switch | remote+adb | `NavStrings.kt` | English says a hyphenated route number as "State Route" only for a US state or Canadian province code (9.1); 0 does it for any two capitals ("AP-7") |
| `stationNameMatch` | 1 | switch | remote+adb | `OpenServiceDials.kt` | two stations of different transit feeds within 160 m are one icon when their names nest, and an intercity stop named for its city joins the nearest station within 200 m (8, Stops and boards); 0 joins stations on an equal station key or a shared station code only |
| `stepsByNumber` | 1 | switch | remote+adb | `RouteRef.kt` | a direction names an Interstate or a named freeway by its number ("Merge onto I 80", 10.2, Drive chrome); 0 says its name |
| `stopDepartOnLine` | 1 | switch | remote+adb | `StopLegs.kt` | a leg after a stop departs on the road Google's line leaves on when the open router's leg starts on another road and turns onto it (4.4, Trips with stops on Google's line); 0 keeps the open router's departure |
| `stopFirst` | 1 | switch | remote+adb | `NavSession.kt` | a step `stopFirstGapM` or more past the next stop says nothing until the stop is reached, and the turn card shows the stop (4.6, Guidance); 0 off |
| `stopFirstGapM` | 100 (`NavEngine.STOP_FIRST_GAP_M`) | 0 to 1000 | remote+adb | `NavSession.kt` | meters past the stop a step must be to wait for it |
| `stopMarksByLeg` | 1 | switch | remote+adb | `NavEngine.kt` | a stop's mark is the point nearest its pin near the end of its own leg when the route has one leg time per leg; 0 takes the nearest pass of the whole line |
| `stopSettle` | 1 | switch | remote+adb | `VelaMapView.kt` | at a stop the drive arrow settles back onto the median fix; 0 off |
| `stopSettleMin` | 4 | 1 to 20 | remote+adb | `VelaMapView.kt` | meters the arrow must be past that fix before it settles |
| `stopsGoogleLine` | 1 | switch | remote+adb | `DirectionsDials.kt` | a drive with stops follows Google's line leg by leg when Google's route passes every stop (4.4, Trips with stops on Google's line); 0 keeps the open router's route through the stops |
| `stopsTurnRound` | 1 | switch | remote+adb | `DirectionsDials.kt` | a reroute through stops sets Google's route through them aside for the open router's when Google's turns the car round and the open router's turns it round less for little more (4.4); 0 takes Google's whichever way it starts |
| `streamLimits` | 0 | exactly 1 | adb-only | `MapViewModel.kt` | reads the streamed speed limits even over a downloaded region |
| `suggestDebounceMs` | 320 | 150 to 1500 | remote+adb | `MapAskDials.kt` | autocomplete is asked once typing pauses this long |
| `suggestMinChars` | 2 | 2 to 5 | remote+adb | `MapAskDials.kt` | autocomplete is asked from this many characters; local matches still start at 2 |
| `synthThreads` | 2 | 1 to 4 | adb-only | `PiperSynth.kt` | speech synthesis threads; read at engine load |
| `takeoutGapMs` | 400 | 250 to 5000 | remote+adb | `MapAskDials.kt` | gap between two Google lookups of a Takeout import |
| `tileGoogleKeepClearM` | 150 (`LineNamer.GOOGLE_KEEP_CLEAR_M`) | 30 to 400 | remote+adb | `NamingDials.kt` | meters from every other step of the tiles such a keep must be |
| `tileGoogleKeeps` | 1 | switch | remote+adb | `NamingDials.kt` | the tiles say Google's keep or slight turn where one highway hands over to another with no link road and too little bend for a turn (4.2, LineNamer); 0 leaves such a split unsaid |
| `towardJoin` | 1 | switch | remote+adb | `SpeechText.kt` | 1 keeps the comma before "toward" inside the neural voice's phrase; 0 makes "toward ..." a phrase of its own (9.1) |
| `trafficHeavyDelaySec` | 300 (`TrafficGrade.HEAVY_DELAY_S`) | 0 to 1800, not under `trafficModerateDelaySec` | remote+adb | `TrafficGrade.kt` | seconds a route's traffic must add, beside over 1.4 times its typical time, for a red time and "heavy traffic" (4.2, Traffic grade) |
| `trafficHoldM` | 1500 (`TrafficHold.NEAR_M`) | 0 to 5000 | remote+adb | `RecheckDials.kt` | how far ahead of the car a re-check's traffic is held instead of replaced (4.6); 0 turns the hold off |
| `trafficModerateDelaySec` | 120 (`TrafficGrade.MODERATE_DELAY_S`) | 0 to 900 | remote+adb | `TrafficGrade.kt` | seconds a route's traffic must add, beside over 1.15 times its typical time, for an amber time and "moderate traffic" (4.2, Traffic grade) |
| `transitAppLanguage` | 1 | switch | remote+adb | `WebDirectionsFetcher.kt` | transit directions in the app's language; 0 in English |
| `transitHl` | unset | text | adb-only | `WebDirectionsFetcher.kt` | forces one language for transit directions |
| `transitLineCells` | 24 | 4 to 48 | remote+adb | `OpenServiceDials.kt` | transit line grid cells a view takes |
| `transitLineConcurrency` | 3 | 1 to 6 | remote+adb | `OpenServiceDials.kt` | transit line cells asked at once |
| `transitousOff` | 0 | switch | remote+adb | `OpenServiceDials.kt` | no Transitous request; each call answers as a failed one |
| `transitStopsMinZoom` | 15 | 15 to 18 | remote+adb | `OpenServiceDials.kt` | zoom transit stops are fetched from (the layer draws from 15, so it can only be raised) |
| `turnBansOff` | 0 | switch | adb-only | `VelaApp.kt` | keeps Google's turns where both open routers find them banned (`TurnBans`); read at launch |
| `turnBanSpliceMaxM` | 1500 (`SPLICE_MAX_EXTRA_M`) | none | adb-only | `VelaApp.kt` | meters a way round may add before it replaces a banned turn; read at launch |
| `turnDeclutter` | 1 | switch, not 0 | adb-only | `VelaMapView.kt` | 0 never hides layers in turns or gestures, for A/B; read once per drive |
| `turnZoomMin` | 12 (`ZOOM_TURN_MIN`) | 8 to 15.5 | remote+adb | `NavFraming.kt` | floor of Zoom to the next turn when the user picked none; read every frame (4.7) |
| `ukEnglish` | 1 | switch | remote+adb | `RegionRules.kt` | on a phone whose region is GB, English says yards and "a quarter of a mile", the card and the car show yards, and a numbered exit is said as its junction (4.6); 0 says feet and exits as in the US |
| `useCronet` | 1 | switch | remote+adb | `CronetTransport.kt` | 0 sends Google requests over OkHttp instead of Cronet |
| `uturnSpurM` | 60 (`HybridRoute.SPUR_M`) | 0 to 150 | remote+adb | `HybridRoute.kt` | a matched turn right after a dropped U-turn whose way back is at most this many meters takes the side Google's line bends to (4.2, Stitch); 0 turns it off |
| `valhallaTries` | 2 | 1 to 3 | remote+adb | `OpenServiceDials.kt` | tries of a planning Valhalla bike route (a reroute makes 1) |
| `voiceText` | unset | text | adb-only | `MapViewModel.kt` | dictation returns these words as heard |
| `walkDistanceOnly` | 1 | switch | remote+adb | `WalkDials.kt` | a walk leaves its route by distance only: the course never counts against it (4.6, Progress and off route); 0 counts the course from the walking floor, as a ride's |
| `walkJogM` | 25 | 5 to 40 | remote+adb | `WalkDials.kt` | a walk's turn followed within this many meters by another is one movement, dropped when the two end within 30 degrees of the way they began (4.3, Walking) |
| `walkJogs` | 1 | switch | remote+adb | `WalkDials.kt` | folds a walk's crossing between two sidewalks (`walkJogM`) into the movement it is (4.3, Walking); 0 keeps the open router's two turns |
| `walkLightCues` | 1 | switch | remote+adb | `WalkDials.kt` | a walk looks up and says no traffic lights or stop signs and never asks Overpass for them (4.6, Guidance); drives and rides keep them; 0 gives a walk them too |
| `walkOpenNamed` | 1 | switch | remote+adb | `WalkDials.kt` | names the open foot router's walk from the map tiles when that names more of its turns (4.3, Walking); 0 keeps the router's names |
| `walkOpenNameMs` | 3000 | 300 to 8000 | remote+adb | `WalkDials.kt` | how long a planned walk waits for the tiles that name it, ms |
| `walkOpenNameUrgentMs` | 1500 | 300 to 8000 | remote+adb | `WalkDials.kt` | the same on a reroute, ms |
| `walkShortBands` | 1 | switch | remote+adb | `WalkDials.kt` | a walk's approach lines and "then" take a GPX ride's distances, 150 m and 50 m floors and 60 m, and no early "then" (4.6, Guidance); 0 gives a walk a car's |
| `walkStartPass` | 1 | switch | remote+adb | `WalkDials.kt` | a walk's first fix passes, without a word, the turns the walker already stands past (4.3, Walking); 0 says the line at the turn for them |
| `walkStartPassM` | 100 | 20 to 300 | remote+adb | `WalkDials.kt` | how far along the walk its first fix is looked for, meters |
| `walkStartPassMinM` | 5 | 0 to 30 | remote+adb | `WalkDials.kt` | a turn counts as passed only this far behind the first fix, meters |
| `webProxy` | 0 | switch | remote+adb | `WebProxy.kt` | 1 sends a hidden Google page's requests from the app (3.6) |
| `webProxyBlockLogs` | -1 | below 0 follows Settings | remote+adb | `WebProxy.kt` | 1 blocks a page's telemetry, 0 lets it through; below 0 the Privacy setting decides |
| `webProxyPosts` | 1 | switch | remote+adb | `WebProxy.kt` | the proxy also takes a page's POSTs |
| `xlabelFixed` | 0 | switch | adb-only | `VelaMapView.kt` | cross-street bubbles at fixed meters at every zoom, for A/B |

## 12. Degoogled constraints

Regressing one of these blocks a release.

- Location is AOSP `LocationManager`, never `FusedLocationProviderClient`.
- `LocationListener` is an explicit object, never a SAM lambda. On Android 10 and below the
  other three methods have no defaults, and a present-but-disabled provider throws
  `AbstractMethodError` at launch.
- Voice is AOSP `TextToSpeech` with a selectable engine, or the bundled neural voice. Google TTS
  is never required.
- Dictation is on-device or an installed recognizer app, never a cloud speech API.
- No GMS: no FCM, Firebase, Play Integrity or fused location. Push, if ever, is UnifiedPush.
- No static Google API key in any build variant.
- EU consent: `SOCS` and `CONSENT` are pre-seeded, and a `Set-Cookie` that would downgrade
  `CONSENT` to `PENDING` is dropped.
- The hidden WebViews run Google's JavaScript with no account, for data only a browser engine
  is served. No sign-in is offered.
- Onboarding is welcome, the Google choice, location, notifications, voice. The choice page
  (`GoogleChoice` in `WelcomeScreen.kt`) sets `GoogleFree` before `MapScreen` is composed, so
  no request to Google is made before the answer. "Use Google" is preselected. "Choose what
  Google is used for" under Continue opens `GoogleUsesSection` as a first-run page, with the
  same switches as Settings > Privacy. The same page asks about plate cameras (`CameraChoices`):
  "Route around them" sets `FlockRouteAlert`, "Warn me as I get close" sets the card and the
  spoken warning of `FlockNavAlert`. Both start off and are written on Continue. The card
  starts with the plate camera badge as the map draws it (`PlateCameraBadge`, the map's own
  `alprCameraBitmap`), and Settings > Navigation shows the plate and speed camera badges
  before their rows (`ToggleRow`'s `leading` slot), so the badge is explained where it is
  turned on and never drawn a second way.
- The same page asks about saved drives (`TripChoices`): "Save my drives on this phone" writes
  `trip_recording_on` and "Delete drives after 30 days" writes `trip_auto_clear`
  (`MapViewModel.TRIP_AUTO_CLEAR`), both on, written on Continue; the second shows only while
  the first is on. Installs from before it keep `trip_recording_on` as it was and read
  `trip_auto_clear` as off, so no saved drive is deleted on update. With it on,
  `TripStore.pruneExpired` deletes drives whose file was last written more than
  `TripRetention.KEEP_DAYS` (30) days ago, never the one recording, at launch
  (`MapViewModel.pruneOldTrips`, which opens the prefs itself: it runs from the constructor
  before `settingsPrefs` is assigned, where reading that field crashes the launch) and at each
  drive's start; turning it on under Settings > Diagnostics prunes at once.
- Settings > Privacy lists every switch that decides what Google is asked
  (`GoogleUsesSection`, shown while Google is on): the place source, what a place page loads,
  and what a route and a drive ask. Each row is a shared composable in
  `ui/settings/sections/GoogleUses.kt`, drawn again on its own page with its explanation. The
  list shows labels only.
- Permissions are asked in context. A
  coarse-only grant gets a one-time explainer and a true accuracy circle. Navigation needs fine
  location and offers an upgrade dialog. A permanently denied locate tap opens system settings.
- `MemoryPressure` passes `onTrimMemory` to registered releasers, and a new large or native
  allocation registers one. The speech model goes on a severe trim and after 120 s idle, never
  during a decode, where freeing it is a use-after-free. The neural voice goes on a critical
  trim only, since a reload mid-drive delays a prompt. MapLibre's native caches, every hidden
  WebView and the image cache go on a severe trim.
- `MemoryPressure.lowRam` selects a smaller image cache, no speech warm-up, no speculative
  WebView warm-up and an 8-term ambient fan-out. It is `LowRamMode.classify`: a Go-configured
  device, a 32-bit process (the limit is address space, whatever the RAM), a heap class up to
  128 MB, total RAM up to 2048 MB, or both of those unreadable.
- `ConstrainedNetwork` reads `NET_CAPABILITY_NOT_BANDWIDTH_CONSTRAINED` and `TRANSPORT_SATELLITE`
  by name through reflection. A platform without them reports false. On a constrained link the
  photo walk is skipped and the ambient fan-out takes the lean path.

---

## 13. Performance model

MapLibre's render thread serializes symbol placement, every `setGeoJson` and `setProperties`,
and drawing. The main thread hosts the camera tickers, all JNI style calls and Compose
recomposition. Neither can be parallelized, so the rules send each less work.

- Identity-gate every source upload and property write, and reset the gate holders on style
  reload.
- Never move route geometry per frame or on a short timer (section 4.8).
- Never re-place a layer for an unchanged value. A `setFilter` re-lays the whole source, and a
  `setGeoJson` re-places its whole layer.
- Per-frame work goes in the layout or draw phase, never composition. A value read per frame
  lives in a `mutableFloatStateOf` holder, not `MapUiState`.
- Gate high-frequency writes to `MapUiState`. The scale bar reports past a 1 percent change,
  on every camera move and at the end of an animated camera change
  (`MapView.addOnCameraDidChangeListener`): a zoom by the buttons or a key (`MapLibreMap.setZoom`)
  goes straight to the native map and reaches neither the move nor the idle listener. The compass heading reports past 2 degrees and
  at most every 200 ms.
- A `queryRenderedFeatures` call in a dense view costs 37 to 55 ms even when it returns nothing.
  Debounce it, gate it on camera stillness, and never run it unthrottled from an idle event.
- A dense GeoJSON source needs a high `maxzoom` (section 5.3). Ambient places, traffic controls
  (up to 800 on a route), transit stops and result markers are 18, the camera layers 16, the
  accuracy circle 14, and the puck, parking, saved places and Street View 12.
- Build release for anything a person will feel. On a Pixel 4a the same place tap, sheet drag
  and review scroll gave 14.8 percent janky frames (90th percentile 69 ms) in debug and 1.1
  percent (28 ms) in release.
- `dumpsys gfxinfo` counts the Compose chrome and cannot see the map, which draws on its own GL
  thread. `VelaMapView` logs the map's frames once a second under `VelaFps` when the system
  property `debug.vela.fps` is set (read at map creation, so restart). `scripts/map-fps.sh` runs
  the loop and prints min, p10, median and max. A Pixel 4a holds 40 to 55 fps panning at browse
  zoom.
- A phone throttles after a few minutes. Check `dumpsys thermalservice` and alternate A and B
  runs.
- From thermal status `SEVERE` up, a drive draws the map at `HeatCap.HOT_NAV_MAX_FPS` (30)
  through MapLibre's `setMaximumFps` (issue #795), and goes back to the display's rate when the
  status drops or the drive ends. A hot phone was taking 13 to 25 seconds to render a voice
  line. Pixel 4a, demo drive in Davis, status forced with `cmd thermalservice override-status 3`:
  59 to 29 fps, and MapLibre's GL thread from about 58 to 30 percent of a core. The trip file
  notes the cap (`map: capped at 30 fps, phone hot`) beside the `heat:` notes.
- While nothing of the map can be seen the cap is `HeatCap.HIDDEN_MAX_FPS` (1) and the map's
  loops write nothing to it (section 4.7b, A hidden map).
- `:app:generateBaselineProfile` (`baseline-profile.yml`) writes
  `app/src/release/generated/baselineProfiles/baseline-prof.txt` on a Gradle-managed emulator,
  and a release build bakes in the profile it finds there. Never run it on a connected phone:
  the harness uninstalls the app, which deletes saved places, trips and grants.
- A changed profile, from a run on main (the monthly schedule), is committed onto canary ("The
  startup profile is refreshed for the current code") and reaches main with the next canary push
  to main. The repository does not let Actions open pull requests, and a branch left for one by
  hand went stale. The job fetches canary again and retries when canary moved under it. A push
  with the job's own token starts no workflow, so the canary build takes the profile with the
  next push there. From any other branch the artifact is the result.
- The journey (`BaselineProfileGenerator`) grants the app's permissions, leaves the welcome
  pages on the first pass (each scrolled to its button, since the Google page's Continue is
  below the fold, and Continue tapped again while the page stays up), takes the "no" side of
  each first-run prompt, pans the map and walks Settings. A page or prompt left up covers the
  map and the run records it alone. The test fails when the first-run pages are still up, and
  the workflow fails without committing when the file has no `MapScreenKt` or MapLibre
  `MapView` entry. After changing the journey, also check for `SettingsHub` entries.
- On a Pixel 4a a cold start reaches its first frame in about 1,100 ms with nothing compiled
  and 830 to 900 ms with the profile compiled. The libraries' own rules give most of that. The
  app's rules add about 50 ms and take the 99th-percentile frame of a first Settings visit from
  62 ms to 53 ms. GrapheneOS compiles the whole app at install (`speed`), so there the profile
  changes nothing.

---

## 14. Privacy, diagnostics and location hygiene

### 14.1 What leaves the phone

`PRIVACY.md` is the user-facing accounting and must agree with section 1.4. In the default
configuration browsing the map does not contact Google. Search, opening a place, a dropped pin's
address, a driving route and transit directions do. Routes also reach FOSSGIS, transit boards
Transitous (and the bike-share stations while that layer is on), and a point's address
Nominatim when Google is off or does not answer and the phone has no house number for it. A UK gas station without a price makes the phone fetch the fuel price file
from GitHub (5.8). With "Use Vela without Google" on, only the open services are asked.

### 14.1a State files

- The offline stores' `index.json`, `revs.json` and `dead.json`, the region catalog cache and
  the diagnostics trim are written with `core/util/AtomicFiles` (temp file, `fsync`, rename). A
  torn index would read as nothing installed and the next write would save that. Readers see the
  old file or the new one, which covers `ObfRouteEngine` reading `obf/index.json` without the
  store's lock.
- The closed-open-places set is capped at `CLOSED_OPEN_PLACES_CAP` (2000, oldest dropped): every
  id is in a filter the places layers evaluate per feature.
- Viewed places (`files/placecache`, `core/data/PlaceCache`: one JSON per place, 400 files, 30
  days) and viewed panoramas (`files/svcache`) are plain files under one setting. An offline
  search result has no Google id, so a saved copy also matches on the same normalized name
  within `SAME_SPOT_M` (60 m). Nothing is saved while Google is off. "Clear history" and "Delete
  all offline data" empty both.
- Earlier pin addresses (`cache/pin_addresses.json`, `core/data/PinAddressCache`: 2000 answers,
  30 days, 3.1) live in the cache folder, so Android's Clear cache empties them, and so do
  "Clear history", "Clear map cache" and "Delete all offline data". The cache folder is not
  backed up.

### 14.2 Diagnostics

- `DiagLog` is an opt-in breadcrumb ring, off by default, kept in a bounded
  `filesDir/diag_log.jsonl` so a report survives the process death that usually precedes it. The
  file is trimmed to the ring at load and every `CAP` (300) appends, and deleted on opt-out.
  `DiagExporter` shares it as a JSON file when the user asks. Nothing is uploaded.
- `DiagScrub`: a plain export rounds coordinate-shaped decimals to 2 places (about 1 km).
  "Redact places in exports" rounds to 1 place (about 10 km), replaces quoted text, drops a
  navigation start's destination label, keeps only the host of a URL, blanks `cid` values and
  drops page-text detail. Counts, zoom levels and error text stay. A breadcrumb that can carry a
  name or an address needs a case in `DiagScrubTest`.
- A page probe logs the path only up to `/@`, where Google puts a coordinate derived from the
  session.
- `SettingsDump.line` puts the settings on one line in a crash report and at the start of a
  recorded drive: every key of `vela_settings` and of `vela_units` (prefixed `units.`) that was
  ever set, so a new setting is on it with no change here. Every switch is written. A number is
  left out when a word of its key (split on `_`, `.`, `-`) is a position or time word (`lat`,
  `lng`, `lon`, `loc`, `ms`, `at`, `stamp`, `session`, `seen`, `code`). Text is written only as a
  short option name, and not when a word of its key could mean a place, a name or a file (those
  words plus `home`, `work`, `address`, `font`, `provider`, `contact`, `name`, `query`, `recent`,
  `token`, `key`, `dismissed`). Whole words: `flock_cameras_on` and `spoken_road_names` are
  written. A setting left at its default has no key and is not on the line.
- `SettingsDump.location` is the drive's third note, `location:`: the providers that are on,
  and on GrapheneOS its `Settings.Global` choices `network_location` (off, apple,
  grapheneos_proxy, apple_china), `force_disable_supl` (standard, off, grapheneos_proxy),
  `psds_server` (grapheneos, standard, off) and `geocoder` (off, openstreetmap, grapheneos),
  absent elsewhere. Words only.
- The debug export's `input` field (`SettingsDump.input`): `touchscreen=yes|no`,
  `keypadFirst=yes|no` (`isDpadFirstDevice`) and `dpadDevices=`, the driver names of the
  physical input devices that report a D-pad, so a report where taps do nothing (a head unit's
  hardware buttons taken for a keypad, issue #744) shows whether Vela is waiting for keys.
- A recorded drive's notes say what it ran on and fetched. `data:` (at the start and on change)
  lists which of routing, the map, places, buildings, addresses, speed limits and signs come
  from the phone and which are streamed, as counts with no region named. `net 10 s:` counts the
  map's network requests by host, or by release for Vela's own files (`diag/NetCount`, an
  interceptor after the local-tile hook, never a path). `signs:` says whether the route's own
  set or the whole-view fallback filled the layer.
- Speed-limit and building overlays are not streamed where the phone has the data
  (`refreshMaxspeedOverlay`, `refreshBuildingOverlays`), and during a drive the whole-view sign
  path draws only what is on the route (`controlsOnRoute`).
- `NavTrace` (off by default) records one row per navigation frame: time, along-route progress,
  speed, bearing window, chord bearing, display bearing, camera bearing, frame dt, and the yaw
  rate that turned the arrow (`gyro_dps`, empty unless gyroscope mode drew the frame; the header
  says whether the switch was on). It holds no position, so unlike a recorded trip it can be attached to a public issue.
  While a trip records, the rows also go to that trip's own file, `files/navtrace/<trip id>.csv`
  (`TripNavTrace`, not backed up), written every 300 rows off the frame and capped at 32 MB. Its
  columns add `camera_target_deg` (the bearing the camera eases toward) and `hold_m`, and `t_ms`
  counts from the trip's `META` time. Deleting or pruning a trip deletes its trace. With
  `debug.vela.tune.navTraceLog 1` (adb only) each row, with the corner the arrow is held at
  (`hold=`, meters along the route, NaN for none), and each fix the puck takes (its
  along-route meters, speed and age), also goes to logcat as `VelaNavTrace` on the
  `elapsedRealtime` clock, which `scripts/mockdrive/lagcheck.py` lines up with MockDrive's send
  times. A trip's trace can turn the arrow on a mock drive of that trip (gyro playback, 4.10).

#### Developer commands

A maintainer, a script or another agent can drive Vela and make it speak during a drive test,
over USB or wireless debugging alike (`diag/DevCommands.kt`):

```
adb shell setprop debug.vela.tune.devCommands 1
adb shell am broadcast -a app.vela.DEV -p app.vela --es cmd state
adb shell "am broadcast -a app.vela.DEV -p app.vela --es cmd say --es arg 'developer alert, test'"
scripts/dev-command.sh say "developer alert, the light's late"
```

`-p app.vela.dev` reaches the side-by-side build. The answer is the `data=` part of the line `am`
prints. Text with spaces goes in single quotes inside the one string passed to `adb shell`, or the
phone's shell splits it. `scripts/dev-command.sh [-p package] <command> [text]` does the quoting
and prints the answer.

`scripts/devtools-mcp.py` is a local MCP server (stdio, Python 3 and adb, no other dependency)
that gives an AI agent these commands, the tuning dials (`debug.vela.tune.<key>`), Gearslip's
debug-build commands (its `docs/DEBUGGING.md`), a picture of the car screen and taps on it
(`screencap -d` and `input -d` on the projection display), and logcat for chosen tags:
`claude mcp add vela-dev -- python3 scripts/devtools-mcp.py`. Nothing in it reaches the network.
The car screen's picture shows where the phone is, and so does `VelaSpeak`: CLAUDE.md, Location
hygiene.

The gate: `DevCommandReceiver` is exported with `android:permission="android.permission.DUMP"`,
which the adb shell holds and an installed app gets only from adb or the system image. It also
answers nothing and acts on nothing unless `devCommands` is 1 (11.5), a property only adb can
set; a broadcast without it prints no `data=`. The answer is never logged. Every command but
`help` acts on the map's view model and answers `error: the map is not open` without one.

| Command | What it does |
| --- | --- |
| `help` | lists the commands |
| `say <text>` | says the text in the voice guidance uses (Piper or the system engine), with guidance's audio focus and ducking, with or without a drive. It waits behind a line that is playing and never cuts one; a guidance line that interrupts (the turn itself) cuts it, as it cuts any waiting line. It is heard with the voice muted, as the voice test is. It is not a trip `S` line: the trip gets a `dev:` note with its length, and `VelaSpeak` logs `interject: N letters`, never the text |
| `state` | one line of `key=value`: `mode` (browse, preview, drive, sim-drive, replay, arrived), `travel`, `nav`, `paused`, `step` (index/count), `kind` (that step's maneuver), `next_m` (meters to it), `source` (the route's `RouteSource`), `last_line` (seconds since guidance last spoke), `sim` (Simulate my location), `sim_drive` (Simulate driving), `voice` (on, alerts, muted), `app` (front, back). No place, name, coordinate or spoken text |
| `route <to>` | opens directions to `<to>`, a `lat,lng`, a name or address, or a maps link, the way a maps link from another app opens (`MapLinkParser.parse`, `openDeepLink`); a coordinate or a name becomes the destination of a Maps URLs `dir/?api=1` link. Refused during a drive |
| `start` | Start on the route preview; with Simulate driving on, a simulated drive. Refused on a real drive without precise location, whose prompt needs a hand |
| `end` | ends the drive, the simulated drive or the arrival card, with no confirm |
| `notice <json>`, `notice clear` | shows a notice as `notices` in calibration would push it (11), in the app's language, over the pushed ones; `clear` removes them. Nothing is saved, and dismissing one records nothing. `scripts/dev-command.sh notice @file.json` sends a file |
| `sim <lat,lng>`, `sim off` | Simulate my location at that point, the map moved there, or off |
| `trip`, `trip <n>` | copies the newest recorded trip (or the nth newest) whole, its full trace untrimmed, to `files/dev/trip-<id>.csv` in the app's external folder and answers with its path, fix count and length, never its label. Other apps cannot read that folder; `adb pull` it, then `adb shell rm` it. Answers an error when no trip is recorded |

`route` and `start` act on the map whether or not it is on screen. No command brings the app to
the front; `state` says where it is (`app=`). A new command is one entry in
`DevCommands.COMMANDS`.

### 14.3 Sharing a trip

`TripScrub` trims a shared trip. Every fix within the chosen radius (200, 400 or 800 m,
`RADIUS_OPTIONS_M`, `DEFAULT_RADIUS_M` 400) of the start, the end, the destination, each route
block's arrival step and the user's Home and Work is deleted, and the middle keeps full
precision. The arrival step covers a trip whose header has no destination and a drive ended far
short of it. The start and end are both the first and last fix line and the first and last GPS
fix of `GOOD_FIX_M` (50 m) or better, since a first or last line can be a Wi-Fi or cell fix far
from where the trip began (a location test records every fix as it came; a drive can start in a
garage). Rounding would protect the ends weakly and destroy the geometry.

- An endpoint appears in seven places and all are handled: the fixes, the `META` destination, the
  `META` label, the maneuvers, the route polyline's start, the spoken lines and the card lines.
- Timestamps rebase to zero. Event lines are judged and rebased on the phone's clock, the one
  they are written on: each fix's `wallMs`, or its own time in a file from before it. The nav
  trace is trimmed on the same clock.
- An `S` line survives only if a fix within `EVENT_NEAR_MS` (3 s) survived: it is the spoken
  text and names the street.
- An `N` line (what the engine or the walking dot was handed) or a `W` line (a step) is kept
  only when the fix line before it was kept, so an `N` line's time since its fix still counts
  from a fix in the file. An `N` line also needs its own position outside every zone. A `W` line
  has no position, but steps strung together retrace a walk, so it also needs a kept fix within
  `EVENT_NEAR_MS`. A walk or a location test shares its middle with its steps and dot.
- `RC` lines are dropped: a router's answer runs to the destination.
- A `C` line (what a turn card showed) has no position but names streets, so it needs both the
  spoken line's rule and the step's: a kept fix within `EVENT_NEAR_MS`, the step it shows kept,
  and, when it has a "Then" row, that row's step kept (the phone's skips a roundabout's exit
  step). An `MU` line is kept with the step it updates and its own position outside every zone.
  Both name a step by its index in its block, which is rewritten to count the kept steps only, so
  it names the same step in the shared copy.
- A batch share puts each trip's nav trace beside it (`<entry>-navtrace.csv`). At 0 m it goes
  whole. The trimmed share keeps a row only between the first and last kept fix and
  within `EVENT_NEAR_MS` of one, rebases its time with the trip's, and counts each route's
  `progress_m` and `hold_m` from that route's first kept row (a drop of 20 m, a jump of 200 m or
  a 2 s gap starts a new route): a bearing and a speed every frame retrace a drive, and meters
  along the first route say how far the driveway was.
- `K`, `J` and `B` lines are kept for the whole drive, the trimmed ends included. They hold no
  position, name or spoken text, and the start of a drive is where its route is planned and
  named. One from before the first surviving fix has a negative time. They show how long the
  drive spent inside a trimmed end, not where.
- A route block whose polyline trims to nothing drops its `RD` and `M` lines.
- A trip that trims to nothing is never sent raw. A batch share leaves it out and counts it.
- The one-trip dialog ("Share this trip") and the batch dialog ("Share selected trips", one zip)
  offer the same trim distances as pills: 0 m (`TripScrub.NO_TRIM_M`), then `RADIUS_OPTIONS_M`.
  Each opens on `TripScrub.defaultRadius`: 400 m, or 800 m, the largest, with "Redact places in
  exports" on. Neither opens on 0 m, and neither remembers the last choice. A pill's fill follows
  the pick on the same node, so a choice made with OK keeps the focus.
- 0 m trims nothing. The one-trip Share sends the trip's file as recorded, `N` and `RC` lines and
  both ends included (`MapViewModel.exportTripIntent`, `vela-trip-<stamp>-full.csv`,
  `tripFullFileName`). The batch zip holds each picked trip's full file under that name with its
  nav trace whole beside it (`shareFullTripsZipIntent`). Nothing is left out for being short. The
  dialog then says the file shows where each trip starts and ends.
- At a trim, the one-trip dialog drops the last distance's result before it trims again, and
  Share does nothing until the new one is in, so it never sends a trim other than the one shown.
- "Save to phone" in the one-trip dialog writes the full trace, untrimmed, into a file the user
  picks with the system's save dialog (`CreateDocument("text/csv")`, `MapViewModel.saveTripTo`,
  named as the 0 m share is, `tripFullFileName`). The file stays on the phone, so nothing is
  trimmed; it is how a trip reaches a computer over USB (`adb pull` from Downloads) without
  passing through another app. The batch dialog's "Save to phone" writes the 0 m zip
  (`MapViewModel.saveTripsTo`, `CreateDocument("application/zip")`).

### 14.4 Location hygiene

Test coordinates, screenshot corners, sample addresses and "checked on a drive to X" lines add
up, in permanent public history, to where the author lives. Before a place, address or
coordinate enters the repository, ask whether it was chosen for a reason anyone could have. A
place that is the subject of a report, such as the business whose hours parse wrong, is fine.

- Locality is input, never output. Use it to reason, query and reproduce, and write up the
  mechanism only. A bug that cannot be explained without the place is not root-caused yet.
- Fixtures: Davis and Sacramento, California (box `38.30,-122.00` to `38.90,-121.20`, address
  `1451 W Covell Blvd, Davis, CA 95616`), San Francisco (`37.7749,-122.4194`) for a big city,
  `37.0,-122.0` for an abstract grid. Another area needs a reason, and a grid at the author's
  own latitude is not one.
- Screenshots use Simulate my location and Simulate driving. Check the corners: recents, place
  labels and street names.
- Recorded trips, diagnostics exports and adb dumps hold raw GPS. Never attach them to an issue,
  a commit or a CI artifact.
- `.github/workflows/location-guard.yml` scans added diff lines and commit messages against the
  repository secret `LOCATION_TERMS` (one term per line) and never prints the matched text.
  `scripts/check-location.sh` runs the same scan before a push. Neither sees issue bodies,
  comments, release notes or screenshots.

### 14.5 Attribution

No commit message, pull request body, issue comment, release note or file carries an AI
co-author trailer, a "generated with" line or any other AI attribution. This overrides any
tooling default. `scripts/check-writing.sh` checks commit messages for it, in the pre-push hook
and in `location-guard.yml`.

---

## 15. Build, release and distribution

- Toolchain: AGP 9.4.1 (Kotlin built in, no `kotlin-android` plugin), Kotlin 2.4.20, KSP 2.3.12,
  Gradle 9.8.0, Hilt 2.60.1, OkHttp 5.5.0, MapLibre 13.6.1, Compose, Java 17, compileSdk 37 in
  every module, targetSdk 35, minSdk 26, a version catalog, R8 in the `release` build type. The
  root `build.gradle.kts` pins the build tools' own libraries, none of which is in the app. CI
  validates the Gradle wrapper jar.
- Channels. A push to `main` or `canary` builds and tests only. The nightly prerelease
  `v0.5.<run>` is cut by `ci.yml` at 10:30 UTC when `main` has moved in a file that can reach
  the app (`scripts/app-changed.sh`; a dispatch only needs `main` to have moved, and only a
  run on `main` publishes: a dispatch from another branch builds and cuts nothing), titled
  `Vela <version> nightly` with notes that open "Nightly build." `promote-stable.yml` (Mondays
  16:00 UTC) promotes the newest nightly to stable: same tag, same signed APK, no rebuild,
  retitled `Vela <version>` with the notes regenerated. Each push to `canary` replaces the one
  release on the fixed tag `canary`, which is not a `v0.*` tag. Its notes carry the
  `versionCode:` line the updater reads.
- Build provenance. On the runs that can publish (a push to `canary`, the nightly schedule, a
  dispatch), `ci.yml` attests every release APK with `actions/attest-build-provenance`, which
  needs `id-token: write` and `attestations: write`. A stable is its nightly's file, so it
  carries the same attestation. The step is `continue-on-error` and never holds a release back.
- `release.yml` is the manual path to a channel: input `channel` nightly dispatches `ci.yml`
  on `main` and waits for the nightly, and stable then calls `promote-stable.yml` with that
  tag. It refuses any ref but `main`, a `main` that moved after the run started, and a `main`
  that is not at the optional `sha`. `promote-stable.yml` takes `tag` (the nightly expected to
  be newest; another one stops the run) and `whats_new` (the hand-written list that leads the
  notes). The run ends by dispatching `fdroid-repo.yml`, which its own token's releases would
  not trigger.
- versionName is `0.5.<run>` (`0.4.<run>` until 2026-10-08; the minor is a name, and the run
  number orders releases across minors) and versionCode `(2000 + run) * 10` plus a chip digit. The run
  number must stay in `ci.yml`: another workflow would restart the count.
- Never name a release `v0.5.0`. The updater takes the run number from the tag, reads code 2000
  and never offers it. Keep local development builds below versionCode 1000.
- Release notes are the commit subjects since the previous `v0.[0-9]*` tag
  (`scripts/changelog.sh`, which leaves out docs-only commits and `Docs:` and `Hidden:`
  subjects). The in-app dialog shows the body
  as it is, so a stable's notes lead with a hand-written "What's new" list.
- Docs-only pushes skip CI (`paths-ignore`). A mixed push builds. An `fdroid/metadata` change
  alone also starts no index rebuild.
- Nightlies keep a rolling 30. Stables are never pruned: they are the changelog, the bisect
  range and the record of reach.

#### One APK per chip type

`ABI_SPLITS` is `true` since 2026-10-22 (issue #680). With the repository variable `ABI_SPLITS`
`true`, CI builds with `-PabiSplits` and a release
carries `<prefix>-arm64.apk`, `-armv7.apk`, `-x86.apk`, `-x86_64.apk` and `<prefix>-all.apk`
(prefix `vela-maps` or `vela-maps-canary`, `scripts/stage-apks.sh`). Without it, one APK.

- Chip digit on the versionCode: all-in-one 0, armv7 1, arm64 2, x86 3, x86_64 4, so moving from
  the all-in-one APK to a chip APK of the same build is an upgrade.
- The all-in-one name sorts first: GitHub lists assets by name and updaters older than
  `update/ApkChoice` take the first `.apk`.
- Obtainium picks the chip file itself from 1.6.16 (September 2026), which reads `arm64` and
  `armv7` as the Android chip names; an older Obtainium shows every file, the all-in-one first.
  Its x86 match also takes `x86_64` names, so a 32-bit x86 phone may be offered the x86_64 file.
- The single APK leaves out Cronet's x86 libraries (108.4 MB). A per-chip build keeps them:
  arm64 68.8 MB, armv7 27.4, x86 33.2, x86_64 34.6, all-in-one 118.3 (v0.5.3222).

#### In-app updater

- `SelfUpdater` compares on the scale `2000 + run`. `legacyCode` divides a code of 20000 or
  more by ten.
- Stable reads `releases/latest`, nightly lists tags through `git/matching-refs/tags/v0.` (once
  per check; `appReleaseTags` keeps each run's real tag name) and reads `releases/tags/<tag>`,
  canary reads its rolling tag. The releases list is never fetched:
  the data releases carry about 450 assets each and made a check 4 to 9 MB.
- Canary takes the newest nightly in its place only when the nightly's code is higher and it
  holds canary's commit (`canaryPick`): `compare/<nightly commit>...<canary commit>?per_page=1&page=2`
  answers `behind` or `identical`. The commits are the releases' `target_commitish`. Page 2 leaves
  out the file list (about 10 KB; page 1 for a canary 26 commits ahead of `main` was 450 KB). A
  failed compare keeps canary, and an unreadable canary release offers nothing. A nightly cut
  from a `main` that lacks canary's commits has the higher run number whenever it was cut after
  canary's last push.
- A stable check with nothing newer is 1 request. Nightly and canary checks are 2 to 4, and a
  canary check adds the compare when the nightly's code is higher. An
  offered update adds at most `HISTORY_MAX_RELEASES` (8) for the notes of the versions between
  installed and offered. Every check logs one `VelaUpdate` line, and the compare one more.
- `ApkChoice` picks the file for `Build.SUPPORTED_ABIS`. The download uses a client with no call
  timeout. `ApkCheck` requires the zip magic bytes, the release's size and its SHA-256 when
  GitHub publishes one.
- The system installer gets the file through the FileProvider and enforces same package and
  same signature.
- The launch check (pref `self_update_check`) runs at most every 20 hours. "Not now" pins the
  dismissed code in `update_dismissed_code`.
- `InstallSource`: Android Auto lists a sideloaded navigation app only when its install source
  is Play, which AAEnabler and King Installer set and a self-install overwrites. When the
  installing or initiating package is Play, the downloaded APK is offered as a file for that
  tool. "Update anyway" installs it and loses the listing.

#### Keep Vela updating

Google's developer verification (issue #1128, guide `docs/keep-updating.md` at
`VelaLinks.keepUpdatingGuide`). On a phone with Google's verifier, Android refuses installs and
updates of an app whose developer has not registered with Google, unless the user has turned on
"Allow apps from unverified developers" in Developer options (the advanced flow: a confirmation,
a restart, a one-time 24 hour wait, then 7 days or indefinitely, and "Install anyway" on each
install). Installs with adb are exempt. Only installs from seven stores in four countries are
checked now; every source is to be checked from January to March 2027. Vela is not registered.
Nothing in the app depends on whether it ever is: `keepUpdating` turns both prompts off. The
up-front notice also waits for its own switch, `keepUpdatingNotice`, off until enforcement nears;
the not-installed message and the About row do not.

- An app cannot read the advanced flow's switch, and no intent opens it.
- Applicable phone (`KeepUpdating.applicable`, pure): from Android 16 QPR2 (`SDK_INT_FULL` 36.1)
  `PackageInstaller.getDeveloperVerificationServiceProvider()` is non-null; a call that throws
  falls back to the older test. Before it, `com.google.android.verifier` is installed and enabled
  and Play services is a system app (`PlayServices.SYSTEM`). The manifest's `<queries>` names the
  verifier package, without which the package cannot be seen and the platform call answers null.
  The read is local.
- No per-country logic: the notice shows now on every applicable phone.
- `KeepUpdatingCheck` (in `VelaRoot`, once per process) decides. The not-installed message arms at
  once; the notice `CHECK_DELAY_MS` (4 s) after the map opens, before the Android Auto card's 8 s,
  and only on a launch with no other one-time prompt (`Onboarding.promptThisLaunch`) and nothing
  in the way (a drive, driving mode, a car session, a route, a place or results). Arming either sets
  `promptThisLaunch` and `keepUpdatingArmed`, so the Android Auto card and the routing offer wait
  for another launch. The dialog sits in `VelaRoot`'s prompt chain after What's new, and a drive or
  driving mode that starts takes it down for the launch.
- The notice: "Keep Vela updating", with "Show me how" (opens the guide) and "Don't remind me".
  Either button writes `keep_updating_done` and it never shows again. Closed any other way it
  comes back after `REMIND_MS` (7 days) from `keep_updating_shown_ms`, which is written when
  either prompt is put up. A stamp in the future counts as long ago.
- Update failure: `SelfUpdater.install` records the legacy code in the file's name
  (`vela-<code>.apk`) as `update_handed_off_code` after handing it to the installer, which returns
  nothing. The next process reads and clears it. When the running build's legacy code is lower and
  the phone is applicable, "The update didn't install" offers the guide and Close and stores
  nothing. A block and a cancel look the same. A launch straight into a drive drops it.
- Settings > About > Keep Vela updating, on every phone: the row opens the guide; the button opens
  `ACTION_APPLICATION_DEVELOPMENT_SETTINGS`, or while Developer options is off
  (`Settings.Global.DEVELOPMENT_SETTINGS_ENABLED`, read again on resume)
  `ACTION_DEVICE_INFO_SETTINGS` with a toast to tap Build number seven times.
- `keepUpdatingShow` (adb) forces either prompt for testing.

#### F-Droid and GitHub Pages

- `fdroid-repo.yml` rebuilds the signed repository (latest stable plus the newest nightly) and
  deploys it to GitHub Pages. `CurrentVersionCode` is pinned to the stable's highest
  versionCode, read off its APKs, so default clients update weekly.
- Files are renamed by tag, and the all-in-one APK is dropped where chip APKs exist.
- `fdroidserver` comes from `tools/fdroid-requirements.txt`, which fixes every version, because
  the job holds the index key.
- It triggers on `workflow_run` of CI and the promotion: a release created by CI's own token
  fires no event for other workflows.
- The landing page and the press page (`site/`), the press kit (zipped by the workflow from
  `docs/screenshots`, the logo and `site/press-kit/FACTS.md`), the map fonts and the docs site
  ride the same Pages artifact. The landing page, the press page, the privacy page (`scripts/build-site-privacy.py` renders
  `PRIVACY.md` into the site's layout at deploy time) and the press kit are also
  published to velamaps.org on Cloudflare Pages by the same workflow; `site/_redirects` sends
  velamaps.org/docs to the GitHub Pages docs. A failed velamaps.org deploy does not stop the
  GitHub Pages one: the `website` job turns the run red after Pages has deployed. "Invalid
  access token" in the log means `CLOUDFLARE_API_TOKEN` has expired or been revoked.
  Never add a second Pages workflow, since `actions/deploy-pages` replaces the whole site. Never
  re-run only a failed deploy job. Dispatch a fresh run.
- The docs site (`/Vela/docs/`) is the repository's Markdown built with MkDocs Material by
  `scripts/build-docs-site.py --strict` and `site/mkdocs.yml`, toolchain pinned in
  `site/requirements-docs.txt` (MkDocs 2 drops the plugin and theme system). A page is published
  only if it is in `PAGES` and in the nav. No request leaves the site: system fonts, no
  `repo_url`, a local search index. `?q=` opens search. A push to `main` that changes Markdown,
  `docs/**` or `site/**` redeploys.

#### Keys

The release keystore is outside the repository (`~/.vela-signing/`), with CI secrets
`VELA_KEYSTORE_BASE64`, `VELA_KEYSTORE_PASSWORD`, `VELA_KEY_ALIAS`. Losing it means installed
builds can never update. The certificate's SHA-256 is in README and FDROID.md
(`apksigner verify --print-certs`) and is not the F-Droid index fingerprint. The calibration key
is separate and also never committed. The `MAPTILER_KEY` secret reaches `BuildConfig` only.

#### Other workflows

- `weblate-automerge.yml` merges a Weblate pull request once CI passes and
  `scripts/weblate-automerge-check.py` finds only `strings.xml` translations with matching
  placeholders. Anything else waits for a person. Off switch: repository variable
  `WEBLATE_AUTOMERGE=off`.
- `security.yml` runs mobsfscan, exports an SBOM and reviews new dependencies on pull requests.
  Like `ci.yml`, it skips a push that only touches the docs.
  `scorecard.yml` runs OpenSSF Scorecard. Neither gates a release. The SBOM export is tried three
  times and then ends in a warning: GitHub builds the file on request and can time out.
- The canary publish step checks that `canary` still points at the commit it built. An overtaken
  build skips the publish. When the newer push changed a workflow file GitHub refused the older
  run's tag with HTTP 403 on every retry.
- `pr-draft.yml` makes a new pull request from outside the project a draft and comments that
  "Ready for review" is when it gets reviewed, so the maintainer can tell a finished one from one
  still being pushed to. The maintainer's, collaborators', Weblate's and Dependabot's are left
  alone. It runs from the pull request's base branch.
- `issue-triage.yml` comments on a new issue with earlier ones that share its wording and labels
  a bug report from an outdated build `incomplete`. It never closes one. Refused for the
  repository's API rate limit, it ends green with a warning and the issue goes untriaged.
- `download-stats.yml` snapshots release download counts, repository traffic and per-region
  asset counts weekly into `docs/stats` (`scripts/download-stats.sh`). They are byproducts of
  hosting and they expire. `docs/stats/README.md` says how to read them.
- `bake-conductor.yml` starts the data bakes (section 7.3).
- `fuel-gb.yml` publishes the UK fuel prices hourly on its own cron (section 5.8), and opens an
  issue when their source stops updating.
- `tolls.yml` rebuilds the toll price file on Mondays on its own cron (section 4.3) and publishes
  it only when it changed.
- `cronet-build.yml` publishes the newest Chrome for Android stable build to the `cronet-runtime`
  release daily at 06:20 UTC, and moves the app's Cronet pin (`vela.cronetVersion`, section 3.6)
  on canary. It never commits to main.
  - The soak: the pin goes to the newest build on the release that has been Android stable, by
    chromiumdash's release time, for `SOAK_DAYS` (7, a constant in the workflow). A new major is
    never pinned the week it ships, and a bad build has that week to be replaced. A version on
    the release that was never Android stable (one typed into a dispatch) is never pinned, and
    the pin never moves back.
  - Before committing, the job checks the file CI will fetch: its SHA-256 against GitHub's digest
    of the asset (and the packed file's when the same run packed it), and the jars, rules and
    `libcronet` for all four ABIs, each an ELF file for its chip (`scripts/cronet-bump.py`). Then
    it builds canary's release APK with the new pin, which runs R8. A failed check or build ends
    the run red, prints R8's `missing_rules.txt`, and commits nothing.
  - The commit, as `github-actions[bot]`, changes that one line. Its subject is the changelog line
    ("Google requests now run on the Cronet from Chrome 160 instead of 159") and its body names
    the version it replaces, so going back is one line.
  - Like the startup profile's commit, it is pushed only from a run on main, fetches canary again
    and retries when canary moved, and starts no workflow: canary's CI build takes it with the
    next push there. From another branch every check runs and nothing is pushed.
- `old-android-smoke.yml` installs a release build on Android 8.0 (API 26, the minimum) and
  Android 9 emulators and checks that it starts, loads Cronet, runs a search and opens a place
  without a crash. It runs every Sunday, the day before the weekly promotion to stable, from the
  Actions tab, and on a push to the branch `old-android-smoke`.
- `review-feed-probe.yml` asks Google's review feed from a clean GitHub machine (a new address
  and session, nothing of the maintainer's) and uploads the raw replies. It runs from the Actions
  tab and on a push to the branch `feed-probe`.
- Those two branches are triggers. They hold no work of their own, so they read as fully merged;
  deleting one removes that way of starting its test and nothing else.
- `quarterly-data-refresh.yml` is a manual full refresh: it dispatches the rebakes of the
  building, address and speed limit overlays. It has no cron. The bake conductor starts those
  bakes and the place packs (`poi-packs.yml`) on its own schedule (`tools/bake-schedule.json`).
  Routing is not in it.

#### On a device

Build release at the installed build's version code (`-PappVersionCode=`), `adb install -r`,
then `am force-stop` before `am start`: installing over a running app keeps the old dex. Never
`adb uninstall`. It deletes saved trips and grants.

#### MapScreen size limits

`MapScreen` is at the JVM's 64 KB method limit and at ART's lower verifier limit. Direct
composable calls and their arguments count. Content lambdas do not.

- A debug compile failing with "method too large" is fixed by moving a call with a long argument
  list into a private composable.
- Past the verifier's limit the release build compiles and fails on the phone:
  `VerifyError: Verifier rejected class` at launch on Android 14, and on Android 16 `MapScreen`
  stops recomposing after its first frame with nothing logged. After changing its direct calls,
  install a release build and read the log for `VerifyError`, or dispatch
  `old-android-smoke.yml`.
- Split out so far, private composables in `MapScreen.kt`: `MapSurface`,
  `BoxScope.BuildingDebugBadge`, `BoxScope.NavTurnBanner`, `SearchEntryHost`, `PipNavOverlay`. A
  split block takes its locals as parameters, and a value one child needs is resolved in the
  child (`isMapDark()` in `MapSurface` and `ScaleBarReader`).

---

## 16. Where the rest lives

| File | Holds |
| --- | --- |
| `README.md` | What Vela is, what reaches Google, install |
| `FEATURES.md` | A short list of what the app does |
| `SPEC.md` | This reference |
| `docs/README.md` | The docs site's index page |
| `docs/book/` | Each subsystem explained, 13 chapters |
| `ROADMAP.md`, `docs/ROADMAP-HISTORY.md` | Open work; what shipped or was dropped |
| `PRIVACY.md` | What each service receives |
| `SECURITY.md` | Security checks, reporting a vulnerability |
| `CONTRIBUTING.md` | How to contribute |
| `FDROID.md` | The F-Droid repository |
| `CLAUDE.md` | Maintainer rules and traps |
| `docs/FAQ.md` | First questions |
| `docs/BUILDING.md` | Building from source |
| `docs/TRANSLATING.md` | Languages and translating |
| `docs/dpad.md` | Use without a touchscreen |
| `docs/ANDROID-AUTO.md` | Android Auto for users |

A commit that changes `app/src/main/` or `core/src/main/` changes one of `README.md`,
`FEATURES.md`, `SPEC.md`, `ROADMAP.md`, `PRIVACY.md` or a Markdown file under `docs/` too, or
carries a `Docs: none (<why>)` line in its body. Tests, translations and files a tool writes do not
count as code, and a commit whose subject starts with `Docs:` is skipped. `scripts/check-docs.sh`
checks it in the pre-push hook and in `location-guard.yml`: a push fails, a pull request warns.
