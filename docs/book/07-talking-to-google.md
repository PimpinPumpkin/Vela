# 7. Talking to Google

## What you see

Ratings, opening hours, photos, reviews, popular times, search results and suggestions, the
line a drive follows and its traffic, transit directions, Street View, a dropped pin's address
and US gas prices come from Google, and so do the traffic layer and the satellite close-ups.
None of it needs a Google account, Google Play services or an API key, and no Vela server sits
in between. The phone asks google.com what the Maps website asks from a logged-out desktop
browser and reads the answers itself, the way NewPipe reads YouTube.

Most of this is invisible. It shows in a few places:

- A notice card on the map, or rarely a dialog, such as "search is down, a fix is on the way".
  It comes from the signed settings file described below, with no app update.
- With "Place icons on the map" set to Google, a cold start can draw every place the same size
  for a second. A new session's first answers carry no review counts, and the app asks again.
- A dim line on a place sheet: "Google is showing a limited view right now, so popular times
  and more reviews may be missing here."
- A line over the search results when Google turns a search away: "Google isn't answering
  searches right now. These results are from open map data." When a reply has changed shape so
  that the app cannot read it, search or directions says it "needs recalibration".
- Settings > Privacy: "Use Vela without Google", the switches for what Google is asked, how
  long a Google session lives, "Block Google's page telemetry", and "Requests to Google", a
  count of what this phone has sent.

## Where the data comes from

- Google's public web endpoints, the ones `www.google.com/maps` calls itself: map search,
  autocomplete, directions, the dropped-pin card, the photo gallery, Street View and the place
  pages. Google serves them to any anonymous browser. The data is not open and has no license
  Vela can point to.
- `calibration.json` at the root of the Vela repository, with its detached signature
  `calibration.json.sig`, fetched from GitHub's raw file host at launch, or from the copy on
  velamaps.org when GitHub does not answer. It holds everything about these requests that
  Google can break.
- The community services (FOSSGIS OSRM and Valhalla, Nominatim, Photon, Overpass, Transitous)
  are covered in [chapter 5](05-routing.md), [chapter 6](06-search.md) and
  [chapter 9](09-transit.md). They and the calibration fetch are sent `VelaConfig.VELA_UA`
  (`VelaMaps/0.4 (+https://github.com/PimpinPumpkin/Vela)`), never the browser identity,
  because their usage policies ask for a client they can contact. Their addresses, an off
  switch for each and their limits are in the signed bundle below
  ([SPEC 11](../../SPEC.md#community-services)).

Request shapes, response paths, headers and constants are in
[SPEC 3](../../SPEC.md#3-the-google-extractor). This chapter explains how the parts fit.

## How it is decided

### Keyless requests

No build has an API key and no token is taken from a page. Search and directions need only
ordinary cookies. `GoogleSession.ensure()` makes one GET of `sessionWarmUrl`
(`https://www.google.com/maps?hl=en&gl=us`) per session, sent as a first navigation, and the
cookies it collects go on later requests. That jar is in memory, so every launch is a new Google
session. The per-place requests use a second, saved session
(see [Google sessions](#google-sessions-and-the-limited-view)).

A cookieless session in the EU is redirected to `consent.google.com`. Both cookie jars pre-seed
`SOCS=CAESHAgBEhIaAB` and `CONSENT=YES+` and drop a later `Set-Cookie` that would change
`CONSENT` to a value not starting with `YES`.

Every request goes through one shared OkHttp client (`CoreModule`) with a 12 s call timeout, so
one hung request cannot stall a batch. A reply of megabytes (a shared list, a My Maps map) uses a
copy of it with a 90 s deadline. OkHttp builds the request, holds the cookies and sets the
deadline. When the host is Google's, `GoogleTransport.hook` hands the request to
`CronetTransport`, which sends it through Cronet, Chromium's network stack, so the TLS handshake
and HTTP/2 settings are Chrome's. If Cronet cannot load or fails before answering, OkHttp sends
that request. Requests to other services stay on OkHttp.

Endpoints are stored with `hl=en&gl=us`. On search, autocomplete, the map's nearby-places
searches, the dropped-pin lookup and the per-place requests, `gl` is rewritten to the country
the phone is in (cell network, then SIM, then the phone's own locale, never the app language's) and
`hl` to the app's language. `hl`
changes only for a language the open/closed parser has a word table for
(`SearchParser.STATUS_LANGS`), because a status line the parser cannot read would leave every
place with no open or closed state. Chinese is sent as `zh-TW` or `zh-CN` by script and region.
Directions requests are not rewritten.

The search box's suggestions come from Google's autocomplete endpoint (`suggestEndpoint`),
because the search endpoint ranks a partial address by prominence over the whole window. The
request goes out 320 ms after typing pauses, from the second character
([chapter 6](06-search.md)).

A point's address (a dropped pin, a tapped house number or building) is the request Google Maps'
own dropped-pin card makes (`revealEndpoint`, `revealPb`): a map view 1,560 m tall around the
point, then the point. It goes out only when the phone has no answer kept for the spot, and
never with "Look up dropped pins on Google" off. Any failure, refusal or answer that names
nothing goes to the downloaded address packs, then Nominatim ([chapter 6](06-search.md)).

Google refuses a client it takes for a bot with HTTP 429, often after a redirect to its "sorry"
page, and an EU session without the consent cookies lands on `consent.google.com`.
`GoogleRefusal` reads both from the reply's status and its last URL (`CronetTransport` reports
the end of a redirect as OkHttp does). Directions retry an empty or failed reply but never a
refused one: the next try gets the same answer and adds to the count that caused it. Search does
not ask again either. For a minute after a refusal (`searchRefusalHoldS`) no search, suggestion
or next page goes to Google, and the open search answers instead, so typing does not add to the
count ([chapter 6](06-search.md)).

### The first answers of a new session

For the first seconds of a new session Google's search reply is stripped: ratings without
review counts, a focused place without its related list, a place without popular times. The
same request a few seconds later is complete. Three parts of the app handle this.

`nearbyPlaces` is the category fan-out that fills the map when Google draws the places
([chapter 1](01-places.md)): 15 searches, 8 in low-memory or low-data mode, with at most
`ambientFanoutPermits` (4) parsed at once, because each reply becomes a JSON tree of tens of
megabytes and parsing all of them together filled a 512 MB heap. The map sizes Google's places
by review count, so a pool without counts draws flat. When at least 3 places are rated and more
than half of those have no count, the fan-out runs once more about 1.2 s later, and its places
go first in the merged pool so de-duplication keeps the complete copies. The dial
`ambientTerms` caps the searches and `ambientSlimRefetch` 0 turns the second run off.

A name search that lands on one branch of a chain looks up the other branches with 1 to 5
extra requests, one of them the plain search again when the first reply was stripped. With
Settings > Search > "Find other locations automatically" off (it is on by default), the lookup
waits for a tap on "Show other locations".

The per-place requests retry, as described under
[A place tap](#a-place-tap-photos-reviews-and-details).

### The browser identity

Requests to Google claim to be current desktop Chrome on Windows. The user agent, its
`Sec-CH-UA` brand list and the full Chrome build the WebViews report are calibration fields
(`userAgent`, `secChUa`, `chromeFullVersion`). `VelaConfig.USER_AGENT`, `SEC_CH_UA` and
`CHROME_FULL_VERSION` are only the compiled fallback. Code reads them from
`CalibrationStore.current()`, never from the constants.

Chrome computes its `Sec-CH-UA` value from its major version, including a made-up "GREASE"
brand that changes with each release. `BrowserHeaders.secChUaFor` does the same computation and
`CalibrationStore.parseBundle` derives the hint from the user agent's major, so the two cannot
disagree.

`BrowserHeaders` adds the headers Chrome sends beside its user agent: the client hints, the
`Sec-Fetch-*` triple, `Accept`, an `Accept-Language` built from the phone's language list, a
Maps `Referer`, and the `Downlink` and `RTT` hints google.com asks for, taken from Cronet's
network estimate. The session warm-up is sent as a document navigation, data requests as
same-origin fetches, place photos and Street View tiles as cross-site image loads. The header
table is in [SPEC 3.6](../../SPEC.md#36-browser-identity).

A value that every install sent identically would pick out Vela's traffic. `BrowserViewport`
gives each install one common desktop window size, picked once, for its search, directions,
autocomplete, dropped-pin and photo requests. `RequestShape` fills in the request counters, map
spans and the directions viewport per session: the photo request's `_reqid` starts at a random
number and climbs by 100000 per call as the page's does, and a directions request's map sits
around the trip it asks for. `Jitter` spreads every fixed wait before a Google request, by 25%
by default and 50% on a retry's backoff, so no two installs keep the same rhythm. The table of
these values is in [SPEC 3.6](../../SPEC.md#36-browser-identity).

The identity is desktop for two reasons. Every parser was calibrated against the desktop
responses, and mobile web Maps serves different markup and endpoints. And with a mobile user
agent Google redirects a hidden page to an `intent://` link, which leaves nothing to read.

Google serves different response shapes to different browser generations, and Chrome ships a
stable release about every four weeks, so the claimed version follows Chrome's current Windows
stable major. Moving it is a calibration push.

The handshake comes from the Cronet library the app ships: Chromium's own prebuilt Cronet for
one Chrome for Android stable version, pinned in `gradle.properties` (`vela.cronetVersion`),
packed by `scripts/build-cronet-aar.sh` and hosted on the `cronet-runtime` release.
`cronet-build.yml` moves the pin on canary to the newest build that has been Android stable for
7 days, once its file checks out and a release build passes R8 with it
([SPEC 15](../../SPEC.md#other-workflows)). The week's soak keeps a new major off until Chrome's
own users have run it. The pin reaches people with the next release, so the handshake can be a
Chrome major behind or ahead of the one the user agent claims (see Limits).

A pushed `userAgent`, `secChUa`, `chromeFullVersion` or `rpcContext` passes through
`BrowserHeaders.sanitize`. OkHttp throws on a control character in a header value, inside
`runCatching` blocks that swallow the error, so one stray newline would stop every request
without a crash or a log line. `sanitize` trims whitespace, then rejects a blank value,
anything outside printable ASCII and anything longer than `MAX_UA_LENGTH = 400`. The compiled
value is used in its place, and a rejected `rpcContext` sends no header.

### The signed calibration bundle

`CalibrationStore` starts from the cached bundle if one is on disk and its signature still
verifies, and otherwise from the compiled `Calibration.DEFAULT`, so the app works with no
network. Once per process, without blocking anything, it fetches `calibration.json` and its
signature from where the last bundle said the file lives, then from the repository's `main`
branch, then from the website's copy. A copy whose signature fails moves on to the next address.
It adopts the remote bundle only if all three hold:

1. The signature verifies: ECDSA over P-256 with SHA-256, against `PINNED_PUBLIC_KEY`. The
   private key is never in the repository.
2. Every Google address in it is `https` on a host in `ALLOWED_HOSTS` (`www.google.com`,
   `google.com`, `maps.googleapis.com`, `streetviewpixels-pa.googleapis.com`, `mt1.google.com`),
   matched exactly, so a correctly signed bundle still cannot send a request anywhere else.
   Every link in its `links` is `https` and has a known name.
3. Its `version` is higher than the active one. `DEFAULT.version` is 1 so that any published
   bundle wins.

Parsing is field by field. A missing or malformed field keeps the compiled value, so a bundle
can override only the thing that moved. The bundle carries:

- Request and response shape: endpoint URLs, request templates, `rpcContext`, and the
  positional paths the search, directions, autocomplete and dropped-pin parsers read. Paths
  merge key by key over the compiled ones, so a moved field is a one-line edit.
- Every other Google address: the review feeds (`reviewFeedEndpoint`, `searchReviewsUrl` with
  `searchReviewsPayload`), the Search popular-times page (`searchPopularTimesUrl`), Street View
  (`streetViewSearchUrl`, `streetViewPanoUrl`, `streetViewTileUrl`, `streetViewThumbUrl`), the
  traffic and satellite tiles (`trafficTileUrl`, `satelliteTileUrl`), the hidden pages
  (`transitPageUrl`, `placePageUrl`, `cidPageUrl`, `homeWarmUrl`, `photoWarmUrl`) and My Maps
  (`myMapsKmlUrl`, `myMapsViewerUrl`), Search's photo browser (`searchPhotosUrl`, `photoTabsUrl`), and the text translator (`translateUrl`). A template that drops a placeholder the code fills in,
  such as `{PANOID}` or `{z}`, keeps the compiled address.
- The browser identity.
- Word tables, for the places where the app reads localized text to decide something: open and
  closed words per language, transit-category words, the food words a search along a route
  reads (`nameFilterFoodWords`), and the review page's words and CSS selectors.
- Lists: the Android Auto replacements Settings > Android Auto names (`carApps`), colors for
  transit lines whose feed has none (`transitLineColors`), and bike-share operators never drawn
  as stations (`bikeShareSkip`).
- Fleet defaults such as the voice, the map palette and the places source. A user's own
  setting always wins.
- Notices. Level `urgent` is a dialog and `info`, `warn` and `error` are dismissable cards, both
  on the bare map. Dismissal is remembered per notice `id`. A notice carries English in `title` and
  `body` and any other language under `text`; the app shows its own language when the notice has
  it and English when not. While Vela is on screen the file is asked again every 15 minutes
  (`noticeCheckMin`), and at once on coming back when that long has passed, so a notice reaches
  people who already have the app open. Only the notices are taken from it then. The rest of a
  newer file is cached and applies at the next launch. `scripts/dev-command.sh notice
  @file.json` shows one on a test phone before it is pushed.
- The open services' addresses, an off switch for each and their limits
  ([SPEC 11](../../SPEC.md#community-services)), so a server that moves or asks Vela to back off
  is a push.
- The project's own links (`links`, [SPEC 11.4](../../SPEC.md#114-the-projects-own-links)), so a
  push can move where the app finds its repository, its downloads and this file.
- Tuning dials and parsing code, both below.

To publish a change, edit the file, raise `version`, run `scripts/sign-calibration.sh` (it
signs and verifies its own output) and commit both files to main. A new field needs a line in
`CalibrationStore.parseBundle` as well as in the `Calibration` class, or it is silently dropped.

#### Tuning dials

`tuning` is a flat name-to-number map read through `Calibration.tune(key, default)`. A missing
key means the compiled default, so adding a dial needs no schema change. `tune` reads
`adb shell setprop debug.vela.tune.<key> <n>` first, then the bundle, then the default, so any
dial can be tried on one phone without a push. A second map, `tuningCanary`, is read only by
canary builds and wins over `tuning` there, so a dial can be turned on for canary alone before
the fleet gets it. Dials that open the app up for inspection read
the adb property alone, so a bundle cannot turn them on. A push is undone only by a newer one,
so a dial that sizes or times something is held to a safe range where it is read.

[SPEC 11.5](../../SPEC.md#115-tuning-dials) lists every dial with its default, its range and
the file that reads it. The ones on the Google path:

| Dial | Compiled default | Effect |
| --- | --- | --- |
| `useCronet` | 1 | 0 sends Google requests over OkHttp |
| `agedSession` | 1 | 0 sends per-place requests on the app's own session |
| `sessionHeal400`, `sessionHealGapMin` | 1, 10 | a session request answered HTTP 400 starts a new session and is asked once more, at most once per this many minutes (1 to 1440) |
| `searchRefusals`, `searchRefusalHoldS` | 1, 60 | a search Google refuses is not asked again, and Google's search is left alone this many seconds (0 to 600) |
| `webProxy`, `webProxyPosts` | 0, 1 | 1 sends a Google page's requests from the app; the second takes its POSTs too |
| `nativePlacePhotos` | 1 | 0 reads a place's first photos from the page |
| `nativeDetails` | 1 | 0 reads a place's details from the page |
| `nativeReviewFeed` | 0 | 1 asks Maps' review feed (`qv9Egd`) when the Reviews tab opens |
| `searchPhotos` | 1 | photos and photo tabs from Google Search's photo browser; 0 Maps' own pager only |
| `photoDatesRpc` | 1 | 0 stops the one gallery request a full photo walk sends for the photos' dates |
| `searchReviews` | 0 | 1 asks Google Search's 20-per-page review feed when the Reviews tab opens |
| `searchPopularTimes` | 1 | 1 reads a missing week of popular times, and how busy the place is right now, from Google Search's result page |
| `popularBlankWarm`, `popularPageLean`, `popularNav` | 1 each | with `searchPopularTimes` on: a blank `google.com` warm, no images, fonts or media in that view, and one navigation after a script-required shell |
| `imagesOnScreen` | 0 | 1 holds below-the-fold place-sheet images until their slot comes within 320 dp of the window |
| `placeTries`, `placeRetryMs`, `placeRetryStepMs` | 3, 2500, 1000 | the per-place retry schedule |
| `ambientFanoutPermits` | 4 | parallel parses in the map fan-out, read at process start |
| `directionsTries`, `directionsRerouteTries`, `directionsRetryMs` | 3, 1, 300 | Google directions tries per planning fetch and per reroute (1 to 3), and the backoff step (200 to 5000 ms) |
| `recheckSec`, `crawl*`, `degradedRecheckSec`, `degradedTries`, `offLineRecheckM` | SPEC 4.6 | a drive's traffic re-checks |
| `ambientTerms`, `ambientSlimRefetch` | 15, 1 | searches per map fan-out (1 to 15, schools and parks kept first) and the cold-start refetch |
| `ambientMinZoom`, `ambientMoveM`, `ambientZoomDelta` | 14, 180, 0.8 | the map asks for Google's places from this zoom (13 to 17), after a pan (50 to 2000 m) or a zoom change (0.3 to 3) |
| `ambientSettleMs`, `ambientBothSettleMs`, `ambientFreshSec`, `ambientPrefetch` | 300, 1500, 180, 1 | the wait after the view settles (100 to 3000 ms; Both mode 300 to 5000), how long a covering fetch is reused (0 to 1800 s), the neighbor prefetch |
| `suggestDebounceMs`, `suggestMinChars` | 320, 2 | autocomplete after this pause (150 to 1500 ms), from this many characters (2 to 5) |
| `modeEtaDrive`, `modeEtaWalk`, `modeEtaBike`, `modeEtaTransit` | 1 each | the other modes' times fetched when directions open |
| `photosCacheSec`, `reviewsCacheSec`, `detailsCacheSec` | 21600, 21600, 900 | per-place cache ages (60 to 86400 s) |
| `takeoutGapMs` | 400 | the gap between a Takeout import's lookups (250 to 5000 ms) |
| `noticeCheckMin` | 15 | minutes between two looks for new notices while Vela is on screen (up to 1440; 0 looks at launch only) |

The dials that set how often the app asks Google are clamped, so a bad push can neither stop a
feature nor flood Google, and a value that is not a finite number is the compiled default.

The live bundle sets `webProxy` to 1 for every install. Its other dials are
`ambientFanoutPermits`, three browse zooms, `overlayCoverFrac`, `ambientCapMin`,
`ambientCapMax` and `placesOneSetRev`.

#### When a reply changes shape

Google's replies are nested arrays read by position. When Google moves a field, the parser finds
nothing where it looks and throws `CalibrationNeededException`, which search and directions show
as "Search needs recalibration" or "Directions need recalibration" with the place it failed. The
daily health check (below) usually sees it first. The fix depends on what moved
([SPEC 3.8](../../SPEC.md#38-recalibration-procedure)):

- A field moved: edit its path in `paths`, `directionsPaths`, `suggestPaths` or `revealPaths`.
- An endpoint or a request template moved: edit the template, on an allowed host.
- The reply was reshaped: ship parsing code (below), or an app release.

Each is a signed push with a higher `version`. `Calibration.DEFAULT` catches up at the next
release.

#### Remote parsing code

A moved field is a path edit. A reply whose shape changed needs new logic, and the bundle can
carry it as JavaScript in `transformsJs`. `parseSearch(rawResponse)` replaces the compiled
search parser and `transformPlaces(placesJson)` post-processes its result.

The script runs in Rhino inside `JsSandbox`, with no Java, reflection or IO, and is stopped
after `MAX_RUN_MS = 2_000`. Without the deadline a `while (true)` in a pushed script would hang
the search and, because the sandbox is serialized, every search after it. No script, a missing
function, an error, an empty result or the timeout all leave the compiled Kotlin result in
place. The live bundle carries no script.

### The hidden pages

Some answers exist only inside a page Google has rendered. For those the app loads Google's own
page in a hidden WebView, anonymously, lets the page's JavaScript run, and reads the result
back over a JavaScript bridge.

| Page | What it is for | When it loads |
| --- | --- | --- |
| Reviews | a place's first reviews, read off its place page | when the Reviews tab scrolls into view, outside a drive. With a review feed on, only when the feed came back empty or limited |
| Photos | the gallery walked tab by tab, the only source of photo categories | on the Menu chip, and on "More photos" when the photo request will not page |
| Details | the details search run from inside a Google page | only when every plain try came back stripped |
| Popular times from Search | Google Search's result page for the place (`searchPopularTimesUrl`) | with `searchPopularTimes` on, when a listing's details came back without a week, and once in 15 minutes for an open place without a live value; not for bare addresses, areas or dropped pins |
| Order and Reserve | Google's own page for the button (`google.com/searchviewer`, `google.com/maps/reserve`), in a full-screen page | a tap on the button |
| Translate on that page | `translate.googleapis.com` (`translateUrl`), after Bing's translator failed | a tap on Translate |
| Transit directions | itineraries. A plain request with the transit flag was answered with a driving reply | on every transit directions request ([chapter 9](09-transit.md)) |
| Stop board | a stop's departures, embedded in its place page | when the open transit data has no board for the stop ([chapter 9](09-transit.md)) |
| Place link | the place a link with only a place id (`?cid=`) names, such as Vela's own place shares. Google's page rewrites its address to the place's own link | when such a link opens, for up to 10 s |

With "Load all photos and reviews" on, the reviews and photos pages load on every tap.

One more WebView is visible: "All reviews" opens Google's own reviews page full screen, cut
down to the review list. The fetcher classes, URLs and timeouts are in
[SPEC 3.7](../../SPEC.md#37-hidden-webview-scrapes).

The six hidden ones share `HiddenWebView`:

- A view sleeps between fetches. A loaded Google page keeps its compositor and timers running,
  which measured as about 27% of the app's CPU during a map pan.
- A view idle for 120 s (`reapIdleMs`) is destroyed, and under severe memory pressure it is
  destroyed at once. The next fetch builds a new one.
- No Google page is loaded ahead of need. A few seconds after the map first settles, one empty
  WebView is built and destroyed so that Chromium's own start does not land under the first
  place tap. Not on a low-RAM phone, and not with Google off.
- A headless WebView is 0 by 0 and Google's lists render nothing into it, so a view gets an
  offscreen viewport wide enough for the desktop layout.
- Pages load in English with `gl=us`. The reviews pages and the transit directions page follow
  the app's language, which decides which reviews Google serves and how transit names are
  written.

Every WebView calls `WebViewIdentity.apply`, which sets the calibrated user agent and, through
androidx.webkit, client-hint metadata that matches it: desktop, Windows, and the full Chrome
build from `chromeFullVersion`. Without the metadata a WebView with a desktop user agent still
sends `"Android WebView"`, `?1` and `"Android"` hints. It also turns off file access, content
access and geolocation, so a Google page cannot open the phone's files or ask where it is.

A script reports back through a JavaScript interface, which sits on the page's `window` where
the page's own scripts can list it. `web/JsNames` draws the interface names at random once per
process, and `JsNames.of` swaps them into a script in place of the readable `VelaBridge` and
`VelaPanel`.

### The WebView proxy

An Android WebView adds `X-Requested-With: <package name>` to every request it sends, and no
app setting removes it. `web/WebProxy` avoids the header by sending the page's requests from
the app over Cronet, with the WebView's own cookies so the page keeps its session. The dial
`webProxy` is off in the compiled defaults and on for every install through the live bundle.

- GETs and CORS preflights are intercepted in `shouldInterceptRequest` and sent by the app.
- `shouldInterceptRequest` never sees a POST body. A document-start script (`WebProxy.SHIM`)
  wraps XHR, `fetch` and `sendBeacon` on google.com pages. A POST to a Google host gets a
  one-time id added to its URL and its body handed to a bridge first, so the body is waiting
  when the tagged request reaches the interceptor. The bridge name and the tag are random per
  process.
- The WebView passes the interceptor only some of its headers. The proxy adds the missing
  `Sec-Fetch-*` and `Sec-CH-UA` headers the way Chrome derives them.
- A failed proxy request returns null and the WebView loads it itself.
- It costs about 0.2 s on a review page's load (2.15 s against 1.92 s on a Pixel 9).

Google's pages also report on themselves. Every hidden page and the All reviews page answer ad,
analytics and logging requests with an empty body (`web/BlockedHosts`): `play.google.com/log`,
`gen_204` and `log204` pings, `csi.gstatic.com` and the ad hosts. Nothing Vela reads depends on
them. Settings > Privacy > "Block Google's page telemetry" (off by default) also answers the
account bar's `ogads-pa` calls with an empty 200, with the proxy on or off.

Logcat `VelaWebProxy` prints each path once as `carries:`, `answers locally:` or
`passes through:` (sent by the WebView itself, with the header).

### Google sessions and the limited view

One phone holds two Google sessions. The app's own cookie jar is in memory and starts over at
every launch; search, autocomplete and directions use it. The WebView's cookies are on disk and
last. The per-place requests (details, photo pages, the review feed) carry the `AgedSession`
tag, and `CronetTransport` sends a tagged request with the WebView's cookies, with no page load
and no `X-Requested-With`. Without Cronet the request uses the app's session.

Google gives some anonymous sessions a limited view: about five reviews and no further pages,
10 photos per page where 50 were asked for, and no popular times on busy places. A new session
starts out limited, which is why the per-place requests use the saved one.

A saved cookie carries no name or account, but everything an install asks Google while it lasts
can be linked together. So the saved session is thrown away on a schedule
(`web/SessionRotation`, Settings > Privacy > Google session):

| Setting | A new session | Cost |
| --- | --- | --- |
| Every week (default) | when the last one is 7 days old | up to a week of linkable history |
| Every day | when the last one is 24 hours old | up to a day |
| Every time Vela opens | at every process start | the limited view is the normal state, and Android restarting the app in the background can mean several new sessions a day |

The check runs once per process start, before the Cronet engine opens. A rotation clears the
WebView's cookies and site storage, Cronet's disk cache, and the WebView's HTTP cache when the
next Google WebView is built. "Start a new session now" clears the same things except Cronet's
cache, which is only safe to delete before the engine opens it, and also empties the app's
in-memory jar, so the next Google request opens the start page first. No other site is loaded in
a WebView, so nothing else is lost.

In the limited view a place sheet gets thinner, which reads as a broken app, so
`web/GoogleStanding` watches for it. A first photo page of 20 or fewer with another page waiting
marks the session limited, and so does "More reviews" loading nothing on the All reviews page.
A first page of 40 or more clears the mark. A missing popular-times chart alone marks nothing,
because many places have none. While the session is marked, a Google place with no chart shows
the dim line where the chart would be, and the All reviews page and Settings > Privacy say the
same. The mark belongs to the session and a rotation clears it.

The sheet holds space for the chart while details load, except while the session is marked and
after three details answers in a row came back with no chart (`PopularTimesHint.MISSES_OFF`).
The next chart turns the placeholder back on.

### A session Google stops answering

Only the start page sets the app session's cookies: `SEARCH_SAMESITE` and `__Secure-ENID`. With
the two consent cookies that is 4 cookies and 417 bytes, and searches, place taps and directions
add none (measured on an emulator over Davis with the `cookieLog` dial). The jar keeps one cookie
per name and drops a cookie once its expiry passes, as a browser does.

What can go wrong is the cookie Google reads. Google answers a data request whose `__Secure-ENID`
it cannot read with HTTP 400, every time, while the start page with the same cookie answers 200
and hands out a new one. A browser fixes itself at its next page load. Vela opens the start page
once per session, so without help such a session fails every search ("Search needs
recalibration") and every directions request, and drives fall back to the open router until the
app is restarted or the session is replaced by hand.

`SessionHeal` replaces it instead. When a search, a suggestion, a nearby-places search, place
details, a dropped-pin lookup or directions gets HTTP 400, the request starts a new session exactly
as "Start a new session now" does, the start page is opened again, and the request is asked once
more. It does this at most once every `sessionHealGapMin` minutes (10), and a 400 on the second
ask still reads as a changed response shape, so a real change on Google's side costs one new
session per gap and is reported as before. Photos and the review feed never start one, because a
400 from batchexecute usually means its request shape changed. Each new session is noted in
diagnostics with the kind of request and the old session's cookie count and size, and in a
recorded trip as `google: new session after HTTP 400`. `session400Sim` answers typed searches
with a 400 on the phone, to watch it happen. [SPEC 3.6](../../SPEC.md#36-browser-identity) has
the rules.

### A place tap: photos, reviews and details

A tap asks Google for each part of the sheet with one plain request where it can, and loads a
page only as a fallback. A hidden reviews page costs about 137 requests to Google per load,
counted on a Pixel 9, and most taps never scroll to the reviews. Photos and details start about
700 ms after the tap resolves, jittered. An address or a dropped pin (no category, rating,
review count or featured review) asks for no reviews and shows no popular-times placeholder.

Photos come first from Google Search's photo browser (`searchPhotoPage`, dial `searchPhotos`): 20 a page
to the end of the gallery, where Maps' own pager gives a signed-out session 10. Its pages carry no dates.
The browser's tabs and dishes (`photoChips`) are asked for when the Photos tab opens, and each tab pages
the same way. The Maps pager below is asked when Search gives nothing.

A restaurant's menu as text is one more request of the same kind (`placeMenu`), made when its Menu tab opens
and the listing itself carried no menu. What people pay per person is on the Search page read for popular
times, so it costs nothing extra.

For photos, `placePhotoPage` sends one request to the gallery RPC (`hspqX`) for 50 photos, each
with its date. "More photos" asks for the next page, one request per page, and walks the photo
page when a page comes back empty twice. If the first request stays empty after every try, the
sheet keeps the search reply's photo and leaves the page walk to a tap on "More photos". The
gallery request tags no category, so the Menu tab comes only from the page walk, which also
sends one gallery request to date its photos (`photoDatesRpc`).

The first reviews load when the Reviews tab scrolls into view. By default they are read from
the place page, up to `FIRST_REVIEWS = 10`, and read again up to twice when fewer came back than 4
or the place's review count, whichever is smaller. The list is kept for 6 hours, so a reopened
place shows it without the page. The rest are on the All reviews page.

There are two one-request feeds. Maps' feed (`qv9Egd`, `nativeReviewFeed`) gives a new
session about five reviews with no paging, and for a session with the full view Google expects a
single-use token that only its own page creates, so it is off. Google Search's feed
(`GetLocalBoqProxy`, `searchReviews`, on in the published settings) is outside Maps' limited view and pages 20 reviews at a time to the end. With
either on, the tab asks the feed once, and the page runs only when the feed comes back empty or
limited. Search's page token goes back to Search only, and a refusal from Search holds every
search for `searchRefusalHoldS`, the page included.

Details are popular times, the editorial blurb, the review count, hours and the address.
Nothing is asked when the search reply already has popular times, a review count, an address
and weekly hours. Otherwise `placeDetails` sends the search the details page runs, the place's
name plus its address, as a plain request, and each reply is merged into the sheet as it lands.
The details page loads only when no try returned popular times or a review count, and not
during a drive or with the route chooser open.

Since Google's signed-out Maps view dropped popular times, a reply with a review count and no
week is the usual answer. With `searchPopularTimes` on (canary builds), such a reply is final for the retries, and
the week is read from Google Search's result page for the place instead
(`WebPopularTimesFetcher.fetch(p, popularOnly = true)`, `SearchPopularTimesParser`). That view
skips images, fonts and media, and the answer is kept for 7 days (1 day for a place with none).
The same page says how busy the place is right now. That value is good for 15 minutes, so an open
place whose week has none asks the page once in 15 minutes (`PopularLiveMerge`).
Details still missing their week are not cached, so the next open asks again.

Place-sheet images reuse Coil's disk cache across opens (`CronetTransport` stamps
`sentRequestAtMillis` and `receivedResponseAtMillis` on the synthetic response, and Coil sets
`respectCacheHeaders(false)`). With `imagesOnScreen` on, below-the-fold images (menu tiles, review
avatars and photos, the Photos tab grid, Updates thumbnails) wait in `OnScreenAsyncImage` until
their slot comes within 320 dp of the window.

A Google listing whose replies named no Street View panorama gets one more request once the
details are in: the nearest panorama on its street, for the thumbnail (`thumbPano`).
`GoogleMapsDataSource.streetView` caches its last 24 answers in memory and stops probing on the
24 m ring once a matching street panorama lands within 30 m. It is skipped with Load photos off,
with Load photos only when I tap on, and with Google off.

Both RPCs need the header `x-maps-diversion-context-bin` (`Calibration.rpcContext`, `CAE=`).
Without it the gallery answers zero photos and the feed answers empty.

Google often answers a place's first request stripped, so each one-request piece gets
`placeTries` tries (3). The wait before a retry is `placeRetryMs` (2500 ms) plus
`placeRetryStepMs` (1000 ms) for each later try, jittered. Details retry while popular times
are missing. Answers are cached per place for the life of the process: photos and the feed for
6 hours, details for 15 minutes because popular times are read against the current hour
(dials `photosCacheSec`, `reviewsCacheSec`, `detailsCacheSec`).

The switches that put a piece back on its page:

- By calibration push: `nativePlacePhotos` 0 reads the first photos from the page walk,
  stopped at `FIRST_PHOTOS = 6`, and `nativeDetails` 0 goes straight to the details page.
  `nativeReviewFeed`, `searchReviews` and `imagesOnScreen` work the other way: 1
  turns each on. `searchPopularTimes` 0 leaves the week to the Maps details.
- Per phone: Settings > Performance > "Load all photos and reviews" walks the whole gallery and
  reads up to 50 reviews on every tap.

Settings > Places has the switches that send less: "Load reviews only when I tap", "Load photos
only when I tap", "Show reviews" and "Load photos", and "Wait for popular times", which when
off gives every piece a single try. The method table is in
[SPEC 3.7](../../SPEC.md#37-hidden-webview-scrapes). `VelaPlaceLoad` logcat lines say which
path each piece took.

### The request counter

`core/net/GoogleUsage` counts every request the phone sends to a Google host, by purpose and by
day. The count stays on the phone. `GoogleTransport.hook` records each request through the
shared client, whether Cronet or OkHttp carries it. A hidden page load is counted where it
starts, and each request a Google page makes after it loads is counted as page resources.
Settings > Privacy > "Requests to Google" shows today and the last week by purpose, the
diagnostics export carries the counts without URLs, and 14 days are kept (`KEEP_DAYS`).

A request to Google sent through any other client would be missing from the count and would
not carry the browser identity.

### "Use Vela without Google"

One switch in Settings > Privacy (`ui/GoogleFree`, pref `google_free`, off by default),
mirrored into the core module's `NoGoogle` flag and checked wherever a Google request would
start. A new install is asked first: the page after the welcome screen (`GoogleChoice` in
`WelcomeScreen.kt`) offers "Use Google", preselected, and "No Google", each with a line on what
it gives and what Google sees, and sets the switch before the map is composed. "Choose what
Google is used for" on that page opens the per-feature switches, the same list Settings >
Privacy shows while Google is on (`GoogleUsesSection`): the place source, tapped-place and
dropped-pin lookups, reviews, photos, popular times, a chain's other locations, and the
traffic and no-toll requests of a route and a drive. The page also carries the two plate
camera questions and the two saved-drive questions (keep drives on the phone, delete them
after 30 days), which have nothing to do with Google and sit there so the first run stays one
page shorter. With it on:

- Search answers from Photon and Vela's own places, which lead the list: the place packs and
  the places archive, downloaded or streamed ([chapter 6](06-search.md)). Google's
  autocomplete returns nothing, so the Photon and on-phone path runs.
- Places on the map come from Vela's own data, whatever "Place icons on the map" says: it shows
  Vela data chosen and grays Google and Both, and keeps the pick for when Google is back. The
  Google fan-out, its cached dots, "More results" and the tap lookup that matches a pin to its
  Google listing are off.
- A dropped pin's address comes from the phone's earlier answers, the address packs and
  Nominatim.
- Directions come from the open routers alone, with no traffic and no live arrival time.
  Transit directions come from the Transitous planner.
- No hidden page loads: no photos, reviews, popular times, Google transit directions or
  stop-board fallback. The All reviews page is not offered, and a link with only a place id
  (`?cid=`) cannot find its place.
- Street View answers "no coverage" and its button is hidden.
- The traffic overlay is off, and satellite stops falling back to Google's imagery for the
  close zooms: where Esri's imagery ends early (often z17 or z18 outside towns), its last level
  is stretched instead.
- A shared Google Maps list cannot open, because its places exist only on Google's servers.

The calibration fetch (GitHub), the basemap, the open routers, Transitous, cameras, road
features and everything offline are unaffected.

One Google request can still happen under the switch. A short link (`maps.app.goo.gl/...`) says
nothing about where it points until Google's link shortener is asked. With "Open shared Google
Maps links" on (the default, shown under the switch), `core/data/ShortLinks` asks the shortener
once per hop with no cookies, reads the redirect's `Location` and stops before loading any
Google page. With it off, a short link is refused with a toast. A full `google.com/maps` link
never needs the request.

The cost of the switch in user terms is in
[the FAQ](../FAQ.md#can-i-use-vela-without-google-at-all). What works with no network at all is
[chapter 8](08-offline.md).

### The daily health check

`.github/workflows/google-health.yml` runs two jobs daily at 14:20 UTC against the repository's
`calibration.json`. A third, the search spot checks, runs Mondays at 14:50 UTC, before the stable
promotion, because it asks Google about 215 times. It types everyday queries from fixture views
through the autocomplete and the Enter search and is described in
[chapter 6](06-search.md#checking-search-against-google).

`GoogleHealthProbeTest` runs the app's own request builders and parsers against Google from the
Davis fixture: search, directions to Sacramento, the same trip with avoid-highways (which must
come back at least 3 km longer), a tolled trip on I-95 out of Delaware (which must carry
Google's toll note), autocomplete, a dropped pin's address (a street and "Davis"), the review
feed and the photo gallery (which prove `rpcContext` still works). `-DvelaChecks=` runs only
the checks it names. A reply the parsers cannot read fails the run and mails the maintainer.
Google refusing a datacenter IP outright is only a warning, because it says nothing about the
calibration. The review feed is asked again after 3 s and 8 s before it counts, since a new
session's first answer is often empty.

`scripts/check-chrome-ua.py` compares the Chrome major Vela claims with Chrome's Windows stable.
It fails when stable has been a major ahead for 7 days (`GRACE_DAYS`, since a new major reaches
people in stages), when Vela claims a Chrome that has not shipped, when the pushed `secChUa` is
not what Chrome of that major sends, when `chromeFullVersion` is not a build of that major, or
when the Cronet pin is more than one major behind the claimed one (`CRONET_LAG`).
Builds that predate the derived hint send the pushed `secChUa` as it is, so the bundle has to
carry the right string.

## Limits

- The handshake is Chrome's only while Cronet carries the request. After a Cronet failure, and
  on an x86 phone running a build made without the per-chip split (a local build), Google
  requests go over OkHttp with OkHttp's handshake.
- The Cronet build is pinned apart from the claimed version. It follows Android stable a week
  late on canary and reaches people with a release, so the handshake can be another Chrome
  major's than the user agent names: one behind at most before the daily check fails, or one
  ahead in the days before the claim moves. Cronet also strips `zstd` from `Accept-Encoding`,
  which Chrome offers.
- Chrome sends `X-Client-Data` and four `x-browser-*` headers to Google, and Vela sends none of
  them. A made-up `X-Client-Data` would be the same on every install, and
  `x-browser-validation` is a hash that needs Chrome's own key.
- One phone is two sessions from one IP address: search, autocomplete and directions on the
  app's session, the per-place requests on the WebView's.
- `X-Requested-With: app.vela` still goes out on whatever a WebView sends itself: a POST the
  shim does not carry (a FormData body, or a host outside google.com), everything when Cronet
  is unavailable, and any request whose proxy attempt failed.
- The limited view follows the session, and a new session starts limited, so starting a new
  one rarely lifts it.
- Popular times can still be missing after three tries. The sheet shows none, and the next open
  after the 15-minute details cache asks again.
- Rotation is checked only at process start. A process that outlives the period keeps its
  session until the next start or the button.
- The map's own Google tiles (the traffic overlay and the satellite fallback) go through the
  map engine's HTTP client. They do not carry the browser identity and are not counted.
- Nothing moves the claimed Chrome version on its own. A person edits, signs and commits.
- The bundle is fetched once per process, after start. Requests sent before it lands use the
  previous bundle, and a process that keeps running takes only the notices from a later push.
  Some values are read once: `ambientFanoutPermits` at process start, and the user agent and the
  POST shim when a WebView is built.
- There is no rollback. A bundle only replaces one with a lower version, so undoing a push
  means publishing the old content under a higher number.
- `transformsJs` hooks the search parser only. A reshaped directions, autocomplete, map
  fan-out or page reply needs a path edit or an app release.
- EU consent rests on the two pre-seeded cookies. The app never completes Google's consent
  form.

### What is dead, and not to be re-chased

Each of these was probed and found closed.

- The old reviews RPC, `listentitiesreviews`, returns 404. Its endpoint and template are still
  in the bundle and `reviews()` still exists, but nothing calls it.
- Maps' own replies never carry the "busier than usual" reading for a signed-out session. The Search
  page does, for some places and only while they are open; the others show the typical week.
- Live traffic incidents. Google draws them from binary vector tiles, and Waze's feed is behind
  reCAPTCHA. Congestion coloring on the route is what covers slow traffic.
- Street View's old GET lookup, `GeoPhotoService.SingleImageSearch`, answers that it was
  turned down. Street View asks the POST lookup (`streetViewSearchUrl`) alone
  ([SPEC 10.7](../../SPEC.md#107-street-view)).
- Questions and answers on a place page. The logged-out page renders no such section.
- Google's driving time for a later departure. The web client's directions request has no time
  field, and every field tried was ignored or answered HTTP 400.

The full list is in the roadmap history,
[Data Google does not give a logged-out session](../ROADMAP-HISTORY.md#data-google-does-not-give-a-logged-out-session).

Before calling an endpoint closed, send the page's own headers and ask twice. The photo gallery
answers zero photos without `x-maps-diversion-context-bin`, and popular times come back on a
repeat of the same request.
