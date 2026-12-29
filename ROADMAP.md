# Vela Maps roadmap

What is still open. [`FEATURES.md`](FEATURES.md) lists what the app does and
[`SPEC.md`](SPEC.md) how it is built. What shipped, and what was tried and does not work, is in
[`docs/ROADMAP-HISTORY.md`](docs/ROADMAP-HISTORY.md).

Add an idea here when it comes up. When an item ships or is proven dead, move it to the history
file in the same commit.

## North star

A Google Maps replacement that needs no Google account, key or Play services, matches Google
Maps feature for feature, and over time depends less on Google by growing Vela's own data.
GPLv3. Every new data flow is opt-in and documented in [`PRIVACY.md`](PRIVACY.md).

## The order from here

Set 2026-10-07.

1. Finish and verify what is in flight. The week's bug reports, then a check of everything on
   the main phone.
2. Android Auto without Google Play. The next big push. A car lists only navigation apps that
   Play installed. The next section has the details.
3. The Compose toolkit upgrade. core-ktx 1.19, navigation-compose 2.10, hilt-navigation-compose
   1.4 and the newer material3 pull Compose from 1.7 to 1.10 or 1.11 across the whole app. It
   waits until it can be its own job: a full pass over the sheets, the gestures and D-pad
   operation, on both test phones.
4. Read places from Vela Almanac, a separate open dataset of US places with dated evidence of
   what is still open, built on Overture. It publishes monthly: four releases so far, and the
   2026-11-01 build passed. Its README still says it is not ready to use. Vela has no reader
   for it yet. Its open evidence would plug into the places bake's `almanac_backed` hook for
   US regions, where it backs a row against the single-supplier rule.
5. F-Droid's own catalog. The official catalog builds every app from source and cannot take
   the prebuilt voice runtime (sherpa-onnx) or the prebuilt Cronet. The work is a build
   flavor that compiles or leaves out each of them, and reproducible output. Not started.

Traffic incidents from official feeds (issue #688; Germany's Autobahn API, Mobilithek and the
Hamburg traffic feed in issue #833) are out of this list. They belong in a sister project beside
Vela Almanac, which Vela would read as data.

## Less to Google

The direction for the Google half: keep what only Google has, and send it less. Candidates,
none built:

- Traffic re-checks from a point ahead. A drive asks Google for a fresh route from its live
  position about every two minutes (`NavSession.maybeRecheck`). Asking from a junction a
  kilometer or two down the route gives the same traffic for the road ahead without the live
  position. The time to that junction is the phone's own estimate, and an offered faster route
  has to be joined to the stretch still being driven.
- Routes computed on the phone with Google's traffic. The on-phone router already answers
  offline. Fed congestion read from the traffic overlay's tiles, it could answer online too,
  and Google would see which map tiles were loaded and never a start, an end or a position. Open
  questions: what the tiles encode per road, how far out they must be fetched for a long trip,
  and how the times compare with Google's own.
- A first run that starts from less. Someone who picks "Use Google" gets every default at once,
  the two-minute re-check included. The same holds for someone who starts without Google and
  turns it on later.

- Google by choice on the place sheet. A tapped place asks Google at once, and the switches that
  hold it back are in Settings ("Look up tapped places on Google", "Load reviews only when I
  tap", "Load photos only when I tap"). The sheet could open on what the open data knows (name,
  address, phone, OpenStreetMap hours) with one clear control to load Google's hours, reviews and
  photos, so asking Google is something the user does and sees. It is the change reviewers ask
  for most (see "What reviews and forums keep raising").
- A request count that explains itself. Settings, Privacy shows how many requests went to
  Google in seven days. A light afternoon of testing reads as more than a thousand, with nothing
  to say that one place sheet or one drive is many requests. Show it per action ("a place: about
  N", "a drive: about N an hour"), and use the same numbers to find what to cut.

### Replacing each piece

What each Google piece would take if Google stopped answering, for planning. Prices read
2026-12-06, before tax. "Use Vela without Google" shows the open half as it is today (FAQ).

- Routes. "A router with an owner" (Architecture work) comes first, and traffic builds on it. A
  Valhalla planet build peaks at about 350 GB of disk, leaves about 100 GB of tiles and took 4
  to 5 hours on 16 cores and 64 GB (Valhalla pull request 6234). A Hetzner AX102 (16 cores,
  128 GB, two 1.92 TB NVMe) builds and serves it for €259 a month. North America plus Europe is
  about 57% of the planet's data and fits a smaller box. The free ARM box once planned for it
  no longer fits: Oracle's Always Free tier dropped from 4 cores and 24 GB to 2 cores and 12 GB
  in June 2026. Closures and roadworks can come from government feeds (WZDx in the US, DATEX II
  in Europe), one adapter per country, as closed or slowed edges. Entrances can come from
  OpenStreetMap's `entrance` nodes. Exit numbers fall back to OpenStreetMap's junction refs and
  `destination` tags.
- Live traffic. The routers are ready: Valhalla reads live speeds from a memory-mapped
  `traffic.tar` and a typical week per edge, and OSRM's MLD pipeline re-weights from a speed
  file in about a minute for North America. The data is missing. Open feeds give speeds on
  motorways only (NDW, England's National Highways to approved subscribers, France's national
  roads, Bavaria's motorway sensors) and incidents elsewhere. OpenTraffic stopped in 2022, Uber
  Movement is gone, and Waze for Cities takes only governments and road operators. Vela's own
  probe data (Opt-in telemetry, Vela traffic layer) needs about 2 to 3% of drivers for freeway
  speeds and 10% to over 40% for city streets, by the studies found. A commercial feed needs a
  key, so a server. Of the self-serve plans read (TomTom, HERE, Mapbox, Google, Azure), none
  licenses live-traffic turn-by-turn on Vela's own map; that takes a contract. A drive makes 30
  to 40 route requests an hour, about 4 euro cents at TomTom's €1.00 per 1,000 and 12 US cents at
  HERE's $2.92. The traffic overlay follows from the same data.
- Search. Photon on a Vela server ends the dependence on komoot's public one. Its planet index
  is about 95 GB, grows about 10% a year and wants 64 GB of RAM; weekly dumps are swapped in
  beside the old index. A Hetzner AX42 (8 cores, 64 GB, two 512 GB NVMe) fits for €99 a month.
  Ranking stays Vela's own work: popularity from Wikidata, brands, Overture's confidence and the
  number of sources, and word lists for misspellings and kinds of place. Pelias needs about
  600 GB of disk and a 16-hour build on 36 cores for little gain.
- Dropped pins. Photon's reverse lookup on the same server. Nominatim self-hosted wants 128 GB
  of RAM and 1 TB of NVMe and adds nothing Photon lacks for this.
- Places and their freshness. CI work, no server: Foursquare's monthly releases (an account
  since October 2025; the bake reads them with `FSQ_HF_TOKEN`), Overture monthly, AllThePlaces
  weekly, "Vela's own record of what is still open", "Contributing back to OpenStreetMap", and
  a places archive for every region so no view falls back to Google's places. Commercial place
  APIs forbid storing their answers, so none can feed the archive.
- Hours and details. OpenStreetMap hours through a StreetComplete-style question, and chain hours
  from AllThePlaces. Holiday hours, menus, attributes and owner posts have no open source.
- Reviews and photos. Mangrove Reviews (CC BY 4.0, read and written by MapComplete and CoMaps)
  is a small client job with no key; it held about 1,000 reviews at the end of 2023. Photos from
  a place's Wikidata image on Wikimedia Commons cover landmarks and few businesses.
- Street View. The viewer is Vela's own and could draw Mapillary (Meta, CC BY-SA 4.0, an app
  token, 50,000 vector tiles a day per app shared by every user, many flat photos) or Panoramax
  (federated, mostly CC BY-SA 4.0, over 105 million images in May 2026). One loader per source,
  and far thinner coverage.
- Satellite. Esri is a dependence of the same kind: Vela asks its public tile address with no
  account, and Esri's developer documentation expects an ArcGIS account, an access token and a
  "Powered by Esri" credit, with free accounts for noncommercial use. Its Location Platform gives
  2 million basemap tiles a month free, then $0.15 per 1,000. Open close-ups: NAIP in the US
  (public domain, 30 to 60 cm, flown at most every 3 years) and national aerial imagery in parts
  of Europe, one source each. Sentinel-2 cloudless is 10 m, too coarse.
- Transit. More feeds in Transitous. Its API is for free, open-source, non-commercial apps, and
  an app with many users is asked to agree terms with its maintainers. MOTIS self-hosted imports
  all of Transitous's feeds in about half an hour.
- Lost without Google: reviews at Google's scale, popular times, US gas prices, and Google's
  shared links and lists.

The order: Valhalla on a Vela server with FOSSGIS as the fallback (about €260 a month); Photon
for search and pins (about €100 a month), then ranking; place freshness; the cheap open pieces
(Mangrove, Wikimedia photos, Mapillary or Panoramax, NAIP and national imagery); closures from
government feeds; traffic last, since it needs a contract and a server that holds the key, or
opt-in telemetry and a server that collects it.

## Android Auto without Google Play

What is known:

- Android Auto lists a navigation app only when Play installed it. Its "Unknown sources"
  switch does not cover navigation apps.
- What the check reads is not settled. One car log shows Android Auto asking Play for each
  app's owners and denying a package that has none. A later report says the record that
  counts is who started the install (`initiatingPackageName`).
- Nothing run from adb changes who started the install. On Android 14 `-i` sets the installing
  package and the initiating package stays the shell.
- It works with a root installer that runs the install as Play, and on stock Android with an
  installer that goes through Google's package installer, which GrapheneOS does not ship.
  Aftermarket head units with their own receiver list Vela after King Installer plus an ADB
  install.
- An in-app update replaces the install record, so on a phone set up for the car the updater
  offers the APK as a file (`InstallSource.setForCar`).
- The Desktop Head Unit skips the install check. It tests the car screens only.

To do, in order:

1. The ownership experiment. `-PappId=<id>` builds Vela under the id of an app the phone's
   Play account once installed. If the car lists that sideload, the check is Play's library
   record alone. If not, the signing certificate counts too. Needs a real car and a stock
   phone signed in to Play.
2. Settle on the pinned issue (#179) which install record the car reads.
3. Run the instrument-cluster session (`ClusterSession`) in a car with a cluster display. No
   car has run it. The Desktop Head Unit's cluster option forwards turn data only, and that
   works.
4. Check the car map gestures (pan, pinch, fling) on a real head unit's touch screen. On the
   Desktop Head Unit they work when injected on Android Auto's display on the phone (book
   chapter 10).
5. Test one Android "AI box" dongle (Carlinkit, Ottocast and similar): a small Android device
   on the car's USB port that shows its own screen on the head unit, with no install check.
   Wireless Android Auto adapters do not help. They still run the phone's Android Auto app.

A phone-side sender is the other route: an app that speaks the Android Auto protocol to a
real head unit in place of Google's app, so no install check is in the loop. The open
implementations (aasdk, openauto, the Rust `android-auto` crate) are all the head unit side.
The sender is Gearslip ([twinksoftware/Gearslip](https://github.com/twinksoftware/Gearslip)), a
separate project. It can be distributed only if the head unit accepts a certificate we can
generate. Key material taken from Google's app or from head unit firmware cannot be shipped.

Vela's side of that is a small bound service that hands a projection client frames at a size
it names, takes input back, and publishes the nav state. `CarMapRenderer` already renders to
a bitmap and `NavSession` publishes what `ManeuverMapper` reads. Whether to hand out frames
or a URL for a WebView is open. Nav state and input are the same for both.

## What reviews and forums keep raising

The same points come back in every review and thread about Vela, in several languages. They are
kept here so a decision about wording, defaults or a feature can be checked against them. Where
one has turned into work, the item is named.

- **It is a copy, not an alternative.** Vela keeps the Google Maps habit (the star rating picks
  the restaurant, Google's traffic picks the road) and removes only the account. The dependence
  is made comfortable, not cut. Position: this is what Vela is for. It is a way off the Google
  Maps app for someone who would otherwise keep it, and the north star is to need Google less
  over time, not to pretend it is not there. Apps built on open data alone take the other road,
  and for anyone they already serve they are the better choice.
- **Asking Google should be a visible choice.** Reviewers who accept the trade still object that
  it happens on a tap, without the user deciding. Before Vela they opened Google Maps in a
  browser, on purpose, and knew they had. Open item: "Google by choice on the place sheet" under
  Less to Google.
- **It takes from Google's users and gives nothing back.** Google's traffic exists because its
  users report their position; Vela reads the result and contributes none. True, and it cannot
  be fixed toward Google without an account. What Vela can give back goes to the open side:
  "Contributing back to OpenStreetMap" under Big bets. One user has already added their local
  transit agencies to Transitous because Vela showed the gap.
- **Google can turn it off.** By changing its pages, by serving anonymous sessions less, or
  through its lawyers, given how closely Vela follows the look. The first is handled by the
  signed calibration file and the second is shown in the app when it happens. The answer to all
  three is the same: with Google off Vela is still a working maps app, and every item under
  "Less to Google" and "Vela's own record of what is still open" makes that version better.
- **"Degoogled" promises more than the app does.** A packet capture shows Google hosts, so the
  word gets called false. The README and site now say what is not on the phone (Google code, an
  account, a key) and call Vela a hybrid of open maps and Google. Still to change: the welcome
  tagline and the About hint in the app, and the F-Droid repository description. `PRIVACY.md`
  should also list every host a capture will show, including the ones Google's own pages load in
  the hidden WebViews.
- **It is written with AI.** Stated in `SECURITY.md`, and the templates ask which model helped.
  Reviewers who raise it mostly conclude the risk is bounded because there is no server, no
  account and no credential to lose. The automated checks in `SECURITY.md` exist because this
  was asked.
- **One person maintains it.** Raised as a durability risk, fairly. "Opt-in telemetry" and "A
  Google Play listing" under Big bets are the two things that would change what one person can
  support.

Things reviewers got stuck on, each small:

- A typed search returned a different place from the one autocomplete offered for the same
  text.
- Android Auto was reported as missing, which in a car is true today: see "Android Auto without
  Google Play" above.

## In progress

On branches, waiting for checks on a phone or a car:

- `feat/countdown-dismiss`: a prompt that goes away by itself shows the time left on the button
  that acts when it runs out.
- `feat/stop-continue`, on top of `feat/countdown-dismiss`: a drive waits at each stop it
  reaches, and the next leg starts on Continue, after 30 seconds, or when the car drives off.

Parked: `aa-media-card` (navigation on the car's media screen), `sdk37` (a trial build against
SDK 37 and OkHttp 5.5), `tts/phonemizer` (tools that read text as the Piper voices do and score
another phonemizer against eSpeak) and `docs/aa-projection` (Android Auto docs for Gearslip and
myCar).

Contributor pull requests are read in full and built here before they land; what each one still
needs is under "Built, not yet checked on a drive".

## Next up

Small items, one pull request each.

- The rest of the car screens laid out like Google Maps' on wide and tall screens. The landing
  is done (the map alone, its list one button away, #899; seen on the Desktop Head Unit at 800 by
  480, 1280 by 720, the wide layout and 720 by 1280). The drive screen's turn card is Google's
  teal, and its "then" line follows the phone's rule; the route preview labels each route's time
  on the map and frames every route beside the card as Google's does, checked at 800 by 480 and
  1280 by 720; the drive seen at 720 by 1280 too. Next: the preview and the search screens in
  portrait (the Desktop Head Unit takes no taps there), and the End button, which draws blue on
  the Desktop Head Unit though Vela asks for red.
- Grid cells for the whole catalog. The bake conductor runs the US group and two world shards
  (`tools/bake-schedule.json`). Next: confirm from `cells-manifest.json` that every region has
  cells.
- A name index for the places archive. Offline search reads the archive in rings out to
  about 3 km (`PlacesArchiveSearch.MAX_RINGS`). Beyond that only the OSM place pack answers,
  and OSM lacks whole chains. Bake a per-region sidecar (name, key, category, lat, lng) and
  query it after the pack.
- Region downloads pull the building overlay. A saved map area downloads the Microsoft
  footprints (`downloadOverlayForArea`) and a whole-region download does not, so a downloaded
  state has no houses where OSM is thin. No bake change.
- More places sources for the open bake: chamber-of-commerce member lists and municipal
  business-license registers, one scraper per source. The survey under "Vela's own record of
  what is still open" says how thin those registers are.
- Without Google, suggestions while typing still ask Photon twice per pause with no time limit,
  and the car's refused-search path (`CarOpenSearch.answersAlone`) still lets Vela's own places
  answer alone, as the phone's search did before #1151 (SPEC 5.6, Without Google).
- The nearby-places fan-out still stalls the main thread for seconds with the map in view (about
  4 s and 500 MB churned on an emulator in Places "Both"), and a tap waits for it. Other per-view
  work also runs under a page that hides the map: `refreshTransitLines` writes per cell, the
  building warm-up snapshot, `osmFillIn`'s query on a hidden map, and the single-shot
  refreshes (transit stops, traffic controls, speed cameras, Flock, imagery year, bike share).
- A change of screen density recreates the activity (`MainActivity` does not list density in
  `configChanges`), and the app then opens the last directions link again, replacing a trip being
  edited.
- A trip with stops gets no avoiding route without Google or a downloaded region (#878).
- Pin addresses: house-number tiles baked in CI and served as static files, asked before
  Nominatim, and OpenStreetMap's `addr:interpolation` lines in the place packs (the bake drops
  them today), asked before the two-house estimate (SPEC 3.1).
- Hebrew lines are timed at the alphabet's 13 characters a second (`NavStrings.speechCps`),
  unmeasured; Chinese and Japanese now take 5 (`cjkSpeechCps`), also not measured on Vela's
  voices. Time a few lines of each on a phone and set the paces from that.
- Lines the voice cannot prepare. On a Pixel 4a a high voice renders at 1.7 to 2 times the
  audio's length mid-drive, so a line rendered when it is asked comes that late. Kept phrases
  (SPEC 9.1) made "Rerouting" play at once and cut the new route's first line on a Davis fixture
  mock drive from 10.9 s late to 3.9 s; its instruction still renders. Next: a late line picks
  its distance when it plays; say a line's short form when the full one cannot be ready by the
  time it is needed, from the voice's measured render speed; and in Settings, suggest a faster
  voice when the chosen one cannot keep up.
- The neural voice's phonemizer (#1100). espeak, in front of the Piper model, misreads text that
  is not prose ("5:49 PM" came out as "five foot nine"; `SpeechText` works around it case by
  case) and guesses names by rule. Next: a word list from CMUdict and the region bakes, handed to
  eSpeak as inline phonemes (SPEC 9.1), with eSpeak kept for every word the list lacks; judged
  with `tools/pronunciation/listen_check.py` and timed on a Pixel 4a before it ships.
- The neural voice softens the first consonant of a phrase. Said in one phrase with "In 2 miles,",
  "keep" stopped being heard as "heap" (SPEC 9.1), but that phrase is kept rendered so a line
  renders only its instruction. Open: a way to keep the first sound without losing the kept
  phrase, timed on a Pixel 4a.
- Why one basemap layer stalls a dense city. With Liberty's `poi_r20` layer drawn, New York at
  100 ft runs at 0 to 25 fps on a Pixel 4a, and at 59 with it hidden. Vela hides it over
  region archives of rev 20260923 or later (`placesOneSetRev`). Elsewhere the stall remains.
  The cause is unknown.
- Offline timetables per region, an open question. Cached boards cover only stops opened
  online. A bake of GTFS stop times is tens of MB for a mid-size state, plus feed discovery
  per agency and a weekly refresh.
- Review topic chips on the inline Reviews tab. Google's "mentioned in reviews" chips show
  only on the full-screen reviews page (`PanelControls` in `PlaceSheet.kt`).
- "People also search for" after an address or list open. It arrives only with a focused
  search, so it needs a focused name lookup.
- Menu tab reliability. Classify gallery walks that return no tabs. Find out whether the
  gallery request (`hspqX`) can filter by category, so the Menu tab needs no page walk.
- Lanes for an exit followed closely by a fork the other way on its ramp. The exit keeps every
  lane the router marks usable, though by position its lane nearest the through lanes feeds the
  fork's side. The same-side case is built (SPEC 4.6, `lanesToNextFork`).
- State and province shield shapes from the OpenStreetMap Americana set. `ui/map/RoadShields`
  draws one plain badge for every state route.
- A "download this region" nudge when an avoid option is on, Google cannot be reached and no
  downloaded region covers the trip.
- Parking: a note or photo on the saved spot.
- Street View: walking can step to a neighbor from a different year (the neighbor graph
  carries no date), higher-zoom tiles on pinch-in, and hiding the pill where there is no
  coverage.
- Map label font. To match the app font exactly, rebuild the glyph pack from the app's font
  file (`scripts/build-map-fonts.sh`) and republish `map-fonts`. MapLibre cannot inherit a
  font at runtime.
- D-pad hardware pass on a real keypad phone: pan step, OK-hold threshold, focus ring
  visibility, traversal order, page scroll on the full-screen reviews page. Device tests 04 to
  06 in `dpad_test_suite/` count key presses for one screen size and need target-seeking
  navigation, as tests 01 and 02 have. The overflow button on a recent search row sits inside
  the focused row, as on every `SuggestionRow`, so a recent row has no key path to Remove from
  history (#765).
- Voice library. Host the catalog (`PiperCatalog`) on the signed `calibration.json` so new
  voices need no app release, with the download host pinned in the allowlist. A preview
  button. One shared `espeak-ng-data` folder (about 10 MB a voice). Larger dictation models.
- Japanese offline voice. Piper has no Japanese phonemizer, so Japanese guidance uses the
  system voice. Kokoro int8 multi-lang (about 126 MB) needs the multi-file sherpa plumbing
  restored, and it ran at about 0.4x realtime when last bundled, so measure first.
- Explore: a sheet of nearby restaurants and things to do from the bare map. Events have no
  keyless source.
- Timed speed limits from a downloaded region. The hosted tiles apply `maxspeed:conditional`;
  the obf path reads OsmAnd's plain limit, so a downloaded region shows 100 where the tiles show
  130 at night. Needs the obf bake to keep the tag and `currentRoadLimit` to read it.

### Built, switched off

In the code behind a switch that is off for everyone, so no one sees it. Each says what it waits on.

- The Android Auto readiness check: setup steps at the top of Settings > Android Auto, which
  list the Android Auto replacements from the remote `carApps` list (Gearslip, suggested, then
  AARE, Graphene Auto and myCar by default, each with its own line) on every phone and King Installer on a stock one, and a one-time card on the map
  (SPEC 10.6). On with `setprop debug.vela.tune.carReadiness 1` and a restart. Unit tests, and
  every state on the emulator through the `carCheck` dial. Waits on:
  - A microG check. On LineageOS for microG and /e/OS, `com.google.android.gms` is microG
    installed as a system app, so the phone reads as stock and the page offers King Installer,
    which cannot work there. The check to build: `com.google.android.gms` signed with a
    certificate other than Google's (microG's GmsCore signs with its own key), or carrying
    microG's own settings activity (`org.microg.gms.ui.SettingsActivity`). Such a phone gets the
    no-Play copy.
  - A read on a phone with Android Auto installed, with an install recorded as Play's, and on
    GrapheneOS with sandboxed Play, then a car.
  - The decision to turn it on, which also adds its FEATURES line and the user guide's pointer
    to the check.
- Stations from OpenStreetMap (#1114, SPEC 8, Stations from OSM; dials `osmStations` and
  `osmComplexM`, both read remotely, `osmStations` off). Each Transitous station stop joins the
  OSM station a per-region table places it in (codes, outline, name), one icon per OSM station
  complex under OSM's name, with the feed rules for whatever no table covers. Unit tests, and the
  83 saved boxes against tables baked locally for nine regions: München Hbf's U-Bahn, Prague's
  metro, New Jersey Transit at 30th Street and MARC at the District of Columbia's Union Station
  join their stations, no feed link can fold St Pancras into another station, tram stops named
  for their station keep their own icons, and stop area groups are not read. Waits on:
  - The first bake: the road features jobs (`roads-a`, `roads-b`) build the tables once this is
    on main, so until their next run the `osm-stations` release and its manifest do not exist and
    the switch has nothing to download. A run of `road-features.yml` for a few regions can be
    dispatched by hand.
  - A look on a phone with the switch on in London, Paris, Berlin, München, Prague, the District of
    Columbia and Philadelphia: the icons, their names and their boards.
  - Measuring the grouping on a Pixel 4a: on a desktop JVM a box took up to 11 ms with the
    table, two to six times the feed rules alone.

  It is turned on after that look. Turning it on is one line: `osmStations` 1 in
  `calibration.json` (a signed push), or a default of 1 in `OpenServiceDials.osmStations`.
  Installed regions already hold their tables (SPEC 7.1).

- Reviews and popular times from Google Search (#1111, SPEC 3.7; dials `searchReviews`, on,
  `searchPopularTimes`, on for canary builds alone, and `imagesOnScreen`, off). Search is outside Maps' signed-out
  limited view: on the Davis Food Co-op on a Pixel 4a it gave 20 reviews in about 2 s with paging
  to the end, against the hidden page's 9 s and about 200 requests, and the popular-times week
  matched Google's in 2 to 3 s. Waits on:
  - A few days of popular times on canary, then the decision for everyone (`searchPopularTimes` 1
    in `tuning`, a signed push). They load a hidden Search page for each opened listing whose
    details came without a week (kept 7 days), which makes a plain open about 7 Google requests
    dearer. Reviews from Search cost one request when the Reviews tab opens.
  - A read of a session Google treats as full, and of a real refusal from Search.

- A slow reroute bridged back onto the route the car left (SPEC 4.6, Rerouting; dial
  `bridgeReroute`, off, with `bridgeMaxSpeedMs`, `bridgeRejoinM`, `bridgeWaitMs`,
  `bridgeLongerPct` and `bridgeLongerM`). Under 8 m/s the open router is asked alone, and when its
  route runs back onto the old route within 300 m of travel, the drive takes it to there and the
  old route on, with no Google request. Unit tests, a session test with a stand-in router, the
  recorded reroutes' open-router answers through the rule (`RouteBridgeStudyTest`: 9 of 28 slow
  reroutes bridge, 8 of them onto the roads Google's full reroute took), and a mock wrong turn on
  the Davis fixture on an emulator, driven to the arrival on the bridged route. Waits on:
  - A drive with it on (`setprop debug.vela.tune.bridgeReroute 1`): a slow wrong turn, the bridge
    note in the trip, the turn onto the old road said, the step list read by hand, and the re-check
    after it.
  - The decision to turn it on, which also adds its FEATURES line.

### Built, not yet checked on a drive

Each of these passed its unit tests and has not been seen or heard on a phone where it matters.
Each says what a check would look at. Take one off the list when it has been seen.

#### Leaving a lot, and re-checks

- A re-check that only has better street names or lanes keeps the drive on its roads, and one that
  lands while the car is still leaving a lot by another exit replaces the route it has not reached
  (SPEC 4.6, dials `healSameRoads`, `startRecheck`): unit tests. Not yet seen on a drive: leave a
  lot by another exit than the route's and look for the right first turn within half a minute, with
  no "Rerouting".
- A drive to a place whose entrance is far from its pin, such as an airport, keeps Google's route
  through re-checks and reroutes, and an open router's stand-in ends at the same door (SPEC 3.4,
  dial `placeEnd`): unit tests, and a mock drive to Sacramento's airport that missed its freeway
  ramp. Not yet seen on a drive: drive to an airport, leave the route on purpose, and look for a
  new route to the same entrance with Google's traffic on it.
- A receiver that loses its grip at speed no longer carries the arrow off the road (SPEC 4.6, dial
  `poorSpeedAcc`): unit tests and a study over 54 recorded drives. Not yet seen on a drive: pass
  under a wide interchange and look for an arrow that stays on the road, with no "Rerouting".

#### Steps and names

- Past an on-ramp, the pill names the freeway and Google's keep on it says "Keep right to stay on
  I 80" (SPEC 4.2, dial `seamRoad`): unit tests. Not yet heard on a drive: join a freeway where
  Google says to keep to one side further on, and look for the road's name on the card.
- A road that bends into a new name with no other road there, or eases onto one with nothing
  going on ahead, is not said as a turn (SPEC 4.2, dials `renameCurveOnly`, `renameSlightQuiet`):
  unit tests, the naming study on the stored Google lines (seven steps change, each a slight bend
  onto a new name or a bend that keeps its route number) and a replay of a recorded drive whose
  steps now match Google's. Not yet heard on a drive: listen for silence where a street curves
  into another, and for the turn still said at a real corner.
- A street the map names in a script the app language cannot read takes the English name Google's
  step gives it, on the step list, the turn cards, the car screen and in the voice (SPEC 4.2,
  LineNamer; 9.2; switch `googleLatinNames`): unit tests, the naming studies (only the Riyadh
  world line pairs a name) and the Riyadh trip on an emulator and the car preview. Not yet seen on
  a drive in such a region: look for a street given the wrong English name where Google and the
  map disagree about which street a turn goes onto.
- The street a route starts on takes the same English name, from Google's "Head on" or "Head
  toward" step and the stretch of line both routes share (SPEC 4.2, LineNamer; dial
  `googleLatinDepartM`): unit tests and the Riyadh line in the naming studies and the world
  drives. Not yet seen on a phone or a drive: look at the preview's first line on a trip starting
  on an Arabic-named street, and for a start street given the name of a street Google only crosses.
- The speed limit sign follows the phone's region: the red ring in the UK in mph, the "SPEED
  LIMIT" rectangle only in the US (SPEC 4.7, the speed box, dial `speedSignByRegion`): unit tests
  and a compile. Not yet seen on a phone, a car screen or the route bar with the region set to GB.
- On a UK phone English says yards and "At junction 9, take the exit", and the card and the
  car show yards (SPEC 4.6, Guidance, dial `ukEnglish`): unit tests and the world drives. Not
  yet heard on a UK drive.
- English says a route number written "E 4" or "A 100" as the letter and the number, a Canadian
  provincial route as "Highway", and no longer "State Route" for "AP-7" or "BR-116" (SPEC 9.1,
  dials `letterRouteJoin`, `provinceHighway`, `stateRouteKnownCodes`): heard on a Piper voice,
  "A100" read as the letter, not the article, and "E4" and "D301" as a letter and a number.
- A US or state route through a town keeps its street name now that an Interstate or a named
  freeway goes by its number (SPEC 10.2, `signedByNumber`, dial `stepsByNumber`); the car card
  agrees with the voice on a freeway merge.
- Google's own short step list, the open router down and no region (SPEC 3.4, `placeAtPoints`):
  with `openRouterOff` set, an exit said at its gore with a ramp arrow, a keep with a keep arrow,
  and the last turn said where it is.
- With the open router silent, Google's top route named from the tiles with the turn bans found
  earlier (SPEC 4.1, `googleAlone`, `withKnownBans`, dial `lineNamedFallback`): with
  `debug.vela.tune.openRouterDown` 1 the `RD` line says `GOOGLE_LINE_NAMED`, and the re-check
  takes the hybrid once it is cleared.
- A match whose road pieces came back late keeps its own forks, exits and signs (SPEC 4.2,
  `matchKeepsSteps`); the `RD` line's `unchecked=` count marks such a route.
- A late match takes the tiles' street names and a re-check fills in the rest (SPEC 4.2,
  `StretchNamer`, `StretchNamer.inHand`, `RouteHeal`): on a drive that starts as the phone leaves
  Wi-Fi, a totals line with `namingLate` or `bare=1`, then `recheck upgraded route for names`.
- Google's keep where one freeway hands over to another with no link road in the map (SPEC 4.2,
  `tileGoogleKeeps`), and a keep or slight turn in Google's steps where the line hardly bends
  (`googleKeepSteps`; one still missing is counted in `gUnsaid`).
- A keep of Google's that the built route still has no step for goes in at Google's point, with
  the open router's lanes at that junction (SPEC 4.2, Stretches, switch `googleKeepFill`): unit
  tests on a synthetic four-lane split and the naming study on the stored world lines. Not yet
  heard on a drive: at a freeway split the map draws as ramps off a straight main line, listen for
  "Keep left" far and near, look for the lane picture on the card, and check the `RD` line says
  `keepFill=1` and no `gUnsaid`. Where the map lights half the lanes or fewer the lines say them
  too ("use the left 2 lanes to keep left"), which Google's voice may leave out.
- An exit or turn in Google's steps that the open route has no step for gets its own stretch
  (SPEC 4.2, `googleStepsWithout`).
- A fork 500 m to 2 km down an exit's ramp folded into the exit (SPEC 4.2, `foldSignedForks`).
  The replay study carries no Google step points, so only a drive exercises it.
- A street that bends at a fork and keeps its name said as a keep (SPEC 4.2, `carSlight`).
- A curve that crosses straight on into a new name is a rename (SPEC 4.2,
  `LineNamer.curveThenRename`), and a "West" to "East" bend under 45 degrees says nothing
  (`RouteGeometry.curveSaid`).
- Routes named from the tiles: a route's shield, system and Google's compass letter (`tileRef`,
  `headRoute`), an exit carrying the number of the road it leads to (`aheadRef`), and a link on
  the side the line first moves off to (`LineNamer`).
- The end of a freeway connector the open router calls a slight turn folded into the exit as a
  merge (SPEC 4.2, `joinReclass`).
- One turn split in two by a mapped turn lane, or through a median's turn pocket into a lot,
  said as one turn (`RouteGeometry.foldTurnLanes`).
- Exits: one signed on its lane and again on the ramp said once, keeping the road it leads to
  for the pill and "Continue on" (`foldRepeatedExits`); Google's number on every route
  (`HybridRoute.numberRoute`) and only on the exit step nearest it (`numberOpenExits`); a sign
  naming both directions of a route takes the direction of the fork past it (`disambiguateDest`).
- Ramps: an unsigned straight link on a matched stretch is a rename (`rampReclass`); a bare turn
  just past a ramp start said as a keep; a bare exit worded "Take the ramp toward" the road after
  it, with a step due at once said with it ("Take the ramp, then keep left").
- "To stay on": a ramp, fork or keep toward the road being driven says it (`repeatWithRoute`,
  `stayOnForks`, `stayOnRamp`, `stayOnKeep`), except toward a business route of that road; a
  corner that keeps its street's name says "Turn left to stay on" it (`cornerStayOn`).
- Route numbers: a ref of five digits or more is a road ID with no shield, pill or spoken number
  (SPEC 4.6, `isRouteId`, dial `routeIdDigits`); an unnamed road with two numbers is said by the
  first; shields keep a route's letter and banner and give a frontage road none (`parseRouteRef`,
  `routeQualifier`).
- The road pill after a road changes its name partway along a stretch's step (SPEC 4.1,
  `HybridRoute.stitch`, `withCarried`).
- How often an OpenStreetMap turn ban is stale (`TurnBans`): read `bans=` in `Route.made` on
  shared trips. The reroute that replaces a remembered ban has unit tests only.
- A shared run whose open piece leaves Google's line by more than 15 m drawn on Google's line
  (#895): not yet seen on a route that needed it.
- The on-phone router says "Take the ferry" where a route boards a ferry, and no longer "Make a
  U-turn onto" a ferry boarded from a pier (#824, SPEC 4.5, switch `obfFerry`): unit tests and a
  probe on the Delaware file (`ObfFerryProbeTest`: the Woodland Ferry by car, bicycle and on foot,
  the Pea Patch Island ferry by bicycle and on foot). Not yet seen on a phone: look at the step
  list and the turn card of a trip across a ferry with a region downloaded and no network.

#### Guidance and the voice

- The arrival's side from Google's answer (SPEC 4.6, Guidance; dial `googleArriveSide`): a route
  from Google says Google's side, or none where Google gives none; the pin rules stay for the other
  routers. Unit tests and the live probe only; not yet heard on a drive.
- On a route of one leg that drives a road twice (out to a U-turn and back, or the open router's
  route through stops), each turn is placed near where the step lengths put it (`stepsByLength`,
  SPEC 4.6): unit tests, the naming study, the recorded drives, where 9 of 184 route blocks move
  steps onto their own pass, and a simulated drive on an emulator of the open router's route out to
  a stop and back as one leg. Check on a drive out to a U-turn and back on the same street:
  the turn card and the voice for the turn on the way out, and the same junction on the way back.
- With the dial `towardJoin` at 1, the neural voice says a sign's "toward" inside the phrase before
  it, after the comma, instead of as a phrase of its own (SPEC 9.1): on fixture lines Whisper
  misheard "toward" in 5 of 56 renders against 34 of 56. Off by default. A check: a drive with
  exits that have signs, `setprop debug.vela.tune.towardJoin 1`, listening for "toward" and for
  the first word of a line that is not prepared ahead coming late; then decide the default.
- A freeway exit's two-mile line after a long stretch and its first line at half a mile (SPEC
  4.6, `earlyLine`, `EXIT_FAR_M`): seen on an emulator only.
- The far line holding its band while the car slows for traffic before a step (SPEC 4.6,
  `FAR_HOLD_M`).
- A turn just past a change of street name gets its first line at its usual distance (SPEC 4.6,
  `lookPastQuiet`).
- Light and stop-sign cues: cues that land after a traffic copy or during a reroute go onto the
  route being driven (`withLightsOf`); a route back along its way out keeps them
  (`enrichWithLights`); no stop sign named for a turn into a parking lot or between its aisles;
  a signal within 25 m of a railway crossing is not a light (`CROSSING_SIGNAL_M`; no region is
  baked with the crossing kind yet).
- The lane phrase's wait for a ramp leaving to the same side first, on routes from the FOSSGIS
  servers, which send no road classes: the matcher's road pieces under the open route, asked for its
  names, say which junctions are on a motorway (SPEC 4.6, `freewayDiverges`, switch `divergeEdges`,
  dial `divergeEdgeM`). Unit tests, the naming study (23 of the 46 stored lines gain freeway
  junctions, and on 7 a first line leaves its lanes out) and a simulated Davis to Sacramento drive
  on an emulator: with `exitEarlyMps` lowered to the simulator's pace, exit 4A's two-mile line left
  out its lane while a ramp 2 km before the exit was still ahead, and the half-mile line said it.
  Not yet heard on a drive: before an exit with another ramp leaving to its side first, the far line
  leaves out "use the right lane" and the line past that ramp says it; the `RD` line's `diverges=`
  counts them, and a town street's lines keep their lanes. A reroute whose road pieces come after
  `OPEN_NAMES_WAIT_URGENT_MS` has none, and the recheck does not add them.
- Lanes: the lane phrase waits while another ramp leaves to the same side first
  (`divergeBefore`); an exit or fork with a same-side fork within 500 m lights only the lanes that
  lead to it (`RouteGeometry.lanesToNextFork`); a turn takes no lanes from a junction past it
  (`stepLanes`); the lane the data marks for a turn draws the turn's arrow when no lane has one
  (SPEC 10.2, `laneArrows`).
- Roundabouts: said on the approach, a buzz at the entry, and nothing for the exit after it;
  also roundabouts in a row.
- A roundabout or U-turn close after the step before it says one approach line, not a far and a
  near line seconds apart (SPEC 4.6, Guidance, `farNearGapS`): unit tests on a Davis fixture and
  the recorded drives. Listen at a roundabout a block past a turn.
- A fork said as the "then" of a fork 45 m before it is not said again (`CHAIN_REPEAT_S`): a
  freeway interchange.
- On a short step, the approach prompt not said twice, and the first line dropping its sign tail.
- A destination ahead past the end of the line, such as a store across its lot, says no side
  (SPEC 4.6, Guidance, `arriveAheadDeg`, `arriveAheadRouterDeg`): unit tests on a Davis fixture
  lot and the replay of the recorded drives (one of 75 arrivals loses a side). Check an arrival at
  a big-box store, one at a shop beside a lot's aisle and one up a short lane into a lot.
- Arrivals: "You have arrived" with no side when the car was last off the line in the
  destination zone (`NavState.endOffLine`); a side from the address when the router gives none,
  with the approach prompt saying it; arrival short of the last turn only after 10 stopped fixes.
- On a line that runs on into a lot, no arrival by the 40 m straight-line test before its last
  corner (SPEC 4.6, Guidance, `arriveOnLine`, `arriveDetourM`): unit tests on the Davis Food Co-op
  fixture lot and the recorded drives (6 of 75 arrived 3 to 20 m short of a last corner). Drive into
  a big lot whose line turns between the aisles, and one to a house round a corner: "You have
  arrived" in the lot or past the corner, not at the entrance.
- With music playing: "You've reached" a stop before the turn line said at it (`FocusLead`), a
  mute during the 350 ms focus lead, and the speaker mode after a replay seek's run-up
  (`NavController.runUpGen`).
- A resumed drive names the turn past a rename and the destination's side (SPEC 4.6,
  `resumeStep`), and a drive resumed past turns made during a pause starts from where the car is.
- The spoken faster-route offer says the same minutes as the card and the car
  (`fasterRouteLine`).
- A speed limit drop (#857): the card, the voice and the road-ahead bar's sign at a real drop,
  and the obf route's own limits (`limit drop:` notes in a trip).
- An English line with a distance goes on in lower case after it, "In half a mile, turn right"
  (SPEC 9.1, `lowerAfterDistance`): unit tests. Read a drive's `S` lines, and listen that the
  voice reads the line the same way with the small letter.
- Highway numbers spoken: "I 280" as "I two eighty", "CA 113" as "State Route one thirteen"
  (SPEC 9.1, `SpeechText.spokenRouteNumbers`): Whisper transcripts on a desktop only. Listen on a
  phone, and through a phone's own speech engine.
- "Play voice over Bluetooth" off (SPEC 9.1, `BluetoothVoice`, issue #1220): unit tests, and a
  Pixel 4a with no Bluetooth audio connected and the adb dial `voiceFakeBluetooth` standing in for
  one: the Vela voice's lines and a list's ping played with the speaker as their preferred device
  (`dumpsys media.audio_policy`), and with the switch on, or no Bluetooth, none was set. A phone's
  speech engine, which takes the rendered path, was not tried. Not yet heard with a real Bluetooth
  car or headset. A check: switch off, the car on its radio, a line and a chime from the phone's
  speaker with the Vela voice and with a phone's speech engine; a call still in the car; music over
  Bluetooth ducking under a line; Android Auto's voice still in the car.

#### Walking

- A departure that names no road says its compass direction, "Head west" (SPEC 4.6, the start),
  on a walk and a drive: unit tests. Not yet heard at the start of a walk or seen on the card.
- A walk asks for its route again only when the connection comes back, never on a signal tick of
  a network that stayed up (`ValidatedEdge`, SPEC 4.6): unit tests. Check a walk's trip for no
  "network back" notes while the phone stayed online.
- The open walk named from the map tiles and its crossings between sidewalks folded (SPEC 4.3,
  Walking, switches `walkOpenNamed` and `walkJogs`): unit tests on a Davis sidewalk pair. Check a
  walk where sidewalks are mapped apart: the card names the street and no "Turn right, then turn
  left" at a crossing.
- A walk started a corner or two along the route passes those corners without a word
  (`walkStartPass`), and walks say no traffic lights (`walkLightCues`): unit
  tests. Check the first lines of a walk started away from where it was planned.
- A walk leaves its route by distance only (`walkDistanceOnly`, SPEC 4.6): unit tests. Check a
  walk turned round on its line (no "Rerouting") and a wrong path taken (it reroutes).
- A walk's approach lines from 150 m and 50 m out, turns joined within 60 m and no early "then"
  (`walkShortBands`, SPEC 4.6, Guidance): unit tests. Listen to a walk's lines before and at its
  turns.

#### Reroutes and re-checks

- A car that turns round on a route that comes back along its own road is placed on the pass back
  going its way, with no reroute, on its second fix there, and the steps it jumped over say
  nothing (SPEC 4.6, Progress and off route, `againstPassM`, `againstPassFixes`,
  `againstPassSkip`): unit tests and the recorded drives. Check a reroute out of a lot whose route
  doubles back: no line or buzz for a turn the car did not make.
- A drive started in a parking lot off its route says no "Rerouting" on its way out and counts
  off-route fixes once it has reached the street or gone another way (SPEC 4.6, Rerouting,
  `StartJoin`): unit tests and a session test on a Davis fixture lot. Check a start in a lot: the
  `start:` notes, no reroute before the street, a start out the lot's far exit that does
  reroute, one that turns the wrong way onto the route's street or a road beside it, rerouted
  within a few seconds, and a deep lot that gets one quiet replan and then "Rerouting".
- A drive whose route was planned from no fix or a fix wider than 100 m says nothing until a
  25 m fix places the car, and plans again from that fix at once, quietly, when it is more than
  40 m plus its accuracy off the route's line (SPEC 4.6, Rerouting, `PoorStart`): session tests on
  a Davis fixture and the recorded drives (none starts on a poor fix). Check a start in a parking
  garage or another place GPS cannot reach: the `start: planned from` notes, no line before the
  first good fix, one quiet replan and the new route's opener when the car is not where the route
  starts, the opener alone when it is, and a car screen start from the plain last-known position.
- A reroute before the car has been on its route, such as a start pressed rolling on a road
  away from it, plans again with no "Rerouting" and opens the new route as a rolling start
  (SPEC 4.6, Rerouting, `startQuiet`): session tests. Check a start pressed while driving off
  the route, in English and in French (no second "starting navigation").
- A reroute asked again past a first step the car cannot make: a ramp, exit or fork out of reach
  in 5 s (`PLACED_STEPS`), a turn too close at the car's speed, and one whose lights land first
  (`followLate`).
- A missed turn on a trip with stops: the reroute goes on where going on works (SPEC 4.4,
  `stopsTurnRound`), and a stop that had a mark is not reached by passing near its pin after a
  reroute that left it out (`markedPins`). A simulated drive cannot leave its route.
- The other open service's car route (an avoid with Google silent, the way round a farm track)
  asked from the car's course and giving way to Google's line at a re-check (SPEC 4.1).
- Stand-ins: a route that loops off its road and back ranks as turning round (`loopsBack`); the
  open router's route driven in place of Google's line keeps Google's clock and traffic and is
  replaced at the next re-check (`Route.standIn`); a stand-in waits while Google's route would
  turn the car round (SPEC 4.6, Rechecks).
- Re-checks: start only from a real fix of 30 m or better and land only when that fix is on the
  result; a heal does not start the reroute cooldown, and waits while its line leaves the route
  inside the swap horizon (`RouteHeal.partsNear`); lanes come back after a reroute (`lanesHeal`,
  note `recheck upgraded route for lanes`); a degraded route's fast re-checks count on across its
  copies (`degradedRouteRef`) and stop after their few tries.
- A route swapped in keeps what was said for the turn ahead and its "then" (`NavEngine.carrySaid`).
- A drive on a route snapped through points of Google's line goes back to Google's line at a
  re-check (`pickedOnLine`).
- The heading term and a reroute's pinned heading need 5 m/s and a 30 m fix, and a reroute's
  naming snap starts the way the car points: a stop at a light downtown with GPS drift.
- Off the route, "Rerouting" or "No signal" on the car screen, the wake screen, the notification,
  its chip and picture-in-picture, through a cooldown and a retry (`retryReroute`,
  `NavNotifText`); a new drive never opens on the last one's "No signal" (SPEC 7.1a).
- The drive's look holds through a missed turn and its reroute (SPEC 4.7b).
- Paused or off the route, the line stays cut where the drive left it (`drivenFraction`), with
  "Road behind you" on and off.
- A paused drive never dead-reckons along the route when the GPS drops (`tunnelReckonEligible`):
  paused in a parking garage.

#### Traffic and times

- A time turns amber or red only when traffic adds 2 or 5 minutes (`TrafficGrade`), graded by the
  trip still ahead on the phone and the car (`TripTraffic`).
- Traffic on the road being driven follows each re-check, a crawl asks again every 45 s, and a
  stretch near the car holds until two re-checks leave it out (#973, SPEC 4.6, `crawling`,
  `TrafficHold`). A jam that forms mid-drive cannot be staged on the rigs.
- "Only when it saves at least" under "Take faster routes automatically" (#1029): an offer that
  saves less goes at zero.

#### Route loading

- The route's line and time are drawn as Google answers, the turns follow, and the map frames the
  trip's ends while it waits (SPEC 4.1, The early route, dial `earlyRoute`; 10.2, Framing a trip):
  unit tests and an emulator. Check on a phone: one camera move per trip, a pick made among the
  early routes kept, Start pressed before the turns are in, and a trip with Avoid tolls on.

#### Opening the app and waiting less

All of this has been seen on an emulator with software graphics and in unit tests only.

- The start picture (SPEC 10.2, dial `startPicture`): check on a phone that the hand-over to the live
  map does not show, light and dark, with wallpaper colors and with a downloaded region, that
  the location dot does not double under it, and that no picture shows after a change of theme.
- The splash screen's removal without its exit animation (SPEC 10.2).
- The startup profile inside the APK (SPEC 13): Android 16 compiles from it at install on the
  emulator (`dumpsys package dexopt` says `speed-profile`, `install`). Check a phone, and the first
  start after an update from the in-app updater.
- The kept manifests (`Manifests`, SPEC 7): a region built after the copy was kept is offered
  within the hour.
- On the first search page (SPEC 5.6, dial `earlySearch`), check that an open place stays open
  as more pages arrive. The camera should hold when the leading pins stay the same. More branches
  of a chain can move ahead of other places.
- A place or search link over planned directions closes them (SPEC 5.6), and a place's Street View
  picture comes with its first details, not seconds later (SPEC 10.7).
- Hidden Google pages without pictures, map tiles and fonts, and the reviews reader that starts with
  its page (SPEC 3.7, dial `leanPages`): seen on an emulator with a session in the limited view.
  Check on a phone with the full view that a place's ten reviews come with their photos.

#### Trips with stops

- The stop search over the map (SPEC 4.11): seen on a phone on a standing drive in Davis, with the
  bubbles and their minutes readable over the route, and panning the map at 59 to 68 pictures a
  second while they show. Check on a drive that it stays smooth in moving traffic, and that the
  minutes hold up against the arrival after Add stop.
- The arrow stays above the bar and the stop search before the car is on the route (SPEC 4.7, the
  pre-engage camera): seen on a phone on a standing drive. Start a real one on a parking lot, open the
  search, close it, drive off.
- A drive's map that has left the car and stands still is drawn at the drive's pace (SPEC 4.7, Frame
  rate, dial `driveRest`): seen on an emulator only. On a phone, compare the pictures a second
  (`debug.vela.fps`) and the processor time with the dial at 0 and 1, with the places up and on a map
  panned away, and check that a pan or a pinch from rest starts at once.
- A drive resumed after its process died keeps its stops, its saved route's points and its place
  destination (SPEC 4.4, `ResumeStops`): start a trip with a stop, kill the process, resume.
- A stop offered by a tap while driving goes when the drive ends (SPEC 4.11), and the offer
  keeps above a 3-button navigation bar (`NavStopOffer`, seen on an emulator).
- A saved route planned from a place opens from that place (#1126, `SavedRoutes.startOf`): a
  route and a run, opened far from the start and with no fix, and "Save changes" after changing
  the start.
- Drive options in the step list (#1121, SPEC 4.4): seen in a simulated drive on an emulator.
  Check on a drive that an avoid chip replans once and the route keeps to it through rechecks,
  that Cameras picks a route with fewer cameras where one exists, that the trip's choices end
  with the drive, and the volume sample during a spoken direction.
- Turn arrows end at the next stop (#1134, SPEC 6.3), and a trip with stops has each leg's steps
  placed on its own stretch of the line (`stepsByLeg`, SPEC 4.6): seen in a simulated round trip
  on an emulator. Check on a drive with a stop and the way back on the same streets: the turn card
  and the voice on the way out, at the stop and at the junctions on the way back, and the car
  screen.
- A stop too far from the road for a mark gives the drive bar its time and distance to the end of
  its leg, or to the nearest point of the line within 250 m (SPEC 4.4, `stopFigureMarks`, dial
  `stopBarUnmarked`): unit tests only. Check on a drive with a stop pinned in the middle of a mall
  or a park, more than 150 m from the road: "To <stop>" with figures from the start, counting
  down to where the route reaches it, then the next stop or the whole trip once past it, and the
  same figures on the notification and Android Auto.
- Android Auto's turn card and the cluster's step, the notification, the mini map and the phone's
  card while the car shows the drive lead with the stop while the next step waits for it, as the
  phone's turn card does (SPEC 4.6, Guidance, `CardSteps.lead`, `Lead.Stop`). Seen in a
  simulated drive on an emulator with Gearslip's car preview, `stopFirstGapM` lowered to 20: the
  car card read the stop's name with the flag and its distance and "Then Turn right", the
  notification "In 300 ft · <stop>", and both went back to the turn past the stop.
  Check on the Desktop Head Unit and a phone with a stop whose next step is 100 m or more past it,
  such as a U-turn: the car card shows the stop's name with the flag and its distance, the U-turn
  as "then" when it is within 500 m past the stop and the stop within the lane distance, and the
  U-turn alone after "You've reached"; the notification reads "In <distance> · <stop>" with the
  flag and the distance on its chip; the mini map shows the same.

#### The drive's map

- The full route view stays up through a reroute and a pause, and a paused drive can be panned (SPEC
  3.7, 4.7; issue #1536): a mock drive in Munich on an emulator that missed its exit three times. Not
  yet seen on a drive: turn the view on, leave the route on purpose, and look for the car, the new
  route and the destination all in view.
- MapLibre 13.8.1 in place of 13.6.1: unit tests, and light, dark and tilted views and 3D buildings on
  an emulator whose software graphics draw no map text. On a phone, names, shields and place icons
  were sharp at z13, z15 and z17, with a few other names chosen than before: look again once the map
  has settled. Check a drive with the arrow, satellite, a downloaded region with the
  phone offline, and the car screen's map (`MapSnapshotter`).
- The timed-prompt pills (SPEC 10.2, `TimedPromptButton`): the shade across Dismiss or Switch.
  Seen on the heads-up card, a forced faster-route offer and a forced stop offer on an Android 14
  emulator, light and dark, with the missing-voice card staying until answered. Check on a phone
  that the shade moves smoothly, that the pills read in Material You colors, and that a real
  faster-route offer still resolves at ten seconds.
- The turn's light or stop sign in its blue street bubble, in a white tile at the tail's end as
  Google draws it, the map's own glyph at that corner left out while it shows (SPEC 4.9, Street
  callouts; off with the `lightInBubble` dial): seen on an Android 14 emulator in a simulated
  Davis drive, a light at a left turn with the bubble flipped to the other side at the screen's
  edge. On a Pixel 4a, a stop sign at a left turn with the spoken cues off. Check on a real drive,
  with a slight turn at a light, two corners close together, a right-to-left name, a camera on the
  corner, and a bubble centered over its tail.
- After a missed turn, a reroute that keeps the route going on in front of a shorter one that
  turns off or round at once (SPEC 4.6; off with the `rerouteKeepsLead` dial): on the recorded
  answers of a drive that rerouted three times in 16 seconds, the route it now picks is the one the
  car drove. Check on a real missed turn.
- A faster route's saving measured against Google's time for the road being driven in the same reply
  (SPEC 4.6; off with the `fasterSameReply` dial). Check on a drive in traffic that an accepted offer
  shortens the arrival time by about what it said, and that a long drive offers a saving of 5 minutes
  or more (dial `fasterEnoughS`).
- Creek and river names left out of a drive where the route would cover them (SPEC 6.3; off with
  the `waterNamesClear` dial): seen on a Pixel 4a in simulated drives over the American River in
  Sacramento. Check that a name does not blink as the road's edge nears it. The
  car screen still draws them under the roads.
- The browse map's fades in place of hard zoom edges (SPEC 6.3, `ZoomFades`) and the stepped sort
  keys (SPEC 5.3, `SymbolSort`): draw calls counted on an emulator. On a phone: a slow pinch from
  z18 to z12 in a dense city with nothing coming or going in one frame, and the frame rate there
  before and after.
- The drive camera's three fixed views and the picture-in-picture framing (SPEC 4.7, Nav camera and
  Framing, dial `driveWide`): unit tests and simulated Davis drives on an emulator. Check on a drive
  that the change into and out of the turn view reads well at town speed, that the fast-road view
  comes on once on a ramp, and that the mini map shows the next turn in time.
- The houses fading over zoom 16.6 to 17.1 under a pinch, and the footprint overlay fading when its
  gate flips (SPEC 4.7b, 6.4).
- The gray cross-street bubbles keep their side and move only when the zoom settles
  (`XLabelPick`, `XLabelScale`), and the turn bubble beside a light moves 32 dp on screen at stop
  zoom (seen on an emulator). With `lightInBubble` off, a bubble flipped at the screen's edge is
  still moved toward the side it no longer sits on and covers part of the corner's light.
- Creek and river names level during a drive, water names under the roads, and the layer order
  on all five looks (SPEC 6.3, `scripts/map-layer-order.sh --check`): seen on an emulator. Check
  on a phone and the car screen.
- In a turn the turn arrows keep their heads, and on Fiord and Black the drive hides the
  basemap's road names (SPEC 4.7b, 6.3).
- The zoom gestures and their fling during a drive (`MapZoomGestures`), and the map zooming about the
  arrow while the camera follows (`pinchFollows`, dial `pinchFollow`): seen on an emulator. Check on a
  phone that a pinch feels tied to the fingers.
- The even rate of a pinch, a drag and a fling on the browsed map, and the clock speed asked for
  them (`GesturePace`, dials `gestureFps`, `gestureShowMs`, `gestureBoostMs`): unit tests and an
  emulator, and one warm Pixel 8 Pro with all of them at 0 and at their defaults. Check each dial by
  itself, a cool phone (a heat limit held the clocks down in all runs but one), and that the map
  does not lag the fingers.
- The arrow drawn by the map (`DriveArrowLayer`, dial `arrowInMap`) and the camera's frame rate
  (`DriveFramePacer`, `MapDrawGate`, dials `driveFps`, `driveFpsSlow`, `driveGate`, `driveShowMs`,
  `driveScreenHz`, `pinchFps`): unit tests and simulated drives on an emulator and a Pixel 8 Pro. Check
  on a drive that the change between 60 and 30 steps a second cannot be seen, that the screen's change
  of rate does not show, and that the arrow keeps its look through a change of map look.
- Map sources with nothing in them taken out of the frame (`IdleSources`, dial `idleSources`): seen
  on an emulator. Check on a phone that search pins, saved places, drawings, transit lines, cameras
  and the route all show when they should.
- Zoom to the next turn heading-up (#1122): a far turn off to the side kept inside the screen's
  sides (`NavFraming.withSide`), checked in unit tests and a simulated drive on an emulator. Check
  on a drive with a far exit round a curve, and on the car screen. "Turn toward the next turn"
  capped at 90 degrees: a next turn more than 45 degrees off the heading.
- Zoom to the next turn north-up (#1138, `NavFraming.northUpZoom`): checked in unit tests and
  simulated drives on an emulator, from the compass and from "Keep north up", with the turn held
  on the top, side and bottom edges of its box. Check on a phone drive, and after a reroute.
- The north-up arrow's slide away from the next turn (#1138, `NavFramer.slideTarget`, dial
  `northUpSlide`): checked in unit tests and a simulated drive on an emulator with the turn north,
  east, south and west. Check on a phone drive: the glide at each new turn, a reroute, a pinch,
  and a long street name under the arrow beside the button column.
- The free-drive follow turns heading-up only on speed held over 4 s (#905): on a phone, and on
  foot.
- A drive starts with the camera following the car after a simulated drive or a replay ended with
  the map moved (`acrossDriveEdge`).
- The phone arrow on a screen narrower than 1080 px (#911).
- The map stops drawing under full-screen pages (SPEC 4.7b, `CoversWholeMap`): the photo viewer,
  the reviews page, a transit line's stops and Street View during a drive, and the first frame
  after a glance in a turn.
- Battery over a long drive with the screen off, with the motion sensors and the map's timer
  loops stopped (SPEC 4.7b, Idle and background cost).
- Road widths (#862): the route line on a residential street, bridges and tunnels, and painted
  roads (`paintedRoads`) inside a minor street.
- Route line thickness (#1125, SPEC 6.3): Thick and Extra thick seen in the route preview, with
  alternates, and in a simulated drive on an emulator. Check on a phone in daylight, and on the car
  screen, which was not shown.
- The turn card's Then line wrapping to a second line (#799): a compound turn onto a long name.
- TalkBack on the turn card (#851, `TurnCardText`): read from a UI dump only.
- Upcoming speed limit change preview during routed navigation (`SpeedDisplay.upcomingOn`,
  `LimitDrops.nextChange`, `CarBridge.upcomingSpeedLimit`; SPEC 4.7, 10.6): unit-tested only.
  Not yet driven on a road or head unit to verify the badge layout and car road-name pill
  clearance.
- Written directions on the turn card off (#1008): on a phone drive, the card with the arrow, distance,
  shields and lanes alone, the "Then" tab with its arrow alone, an arrival, a roundabout, and
  TalkBack reading each arrow.

#### The map engine

- The map draws with Vela's own build of MapLibre (SPEC 6, The map engine). On a Pixel 8 Pro the labels,
  road shields, place icons and traffic colors match Maven's library at three zooms, and pinching
  draws 70 to 76 pictures a second against 52 to 55. Check on a drive that it stays that smooth and
  that nothing blinks while labels are placed over several pictures. The app's memory on a phone,
  the car map (drawn with `MapSnapshotter`) and phones with 32-bit processors have not been tried.

#### Position and the dot

- On a route that drives a street both ways on one line (out to a U-turn and back), the arrow
  stays on the route for the way back (SPEC 4.7, dial `puckPassByHeading`). Check on a drive the
  route sends to a U-turn and back: after the U-turn the arrow should glide on the line, not hop
  once a second.
- With no route, a car on wide fixes keeps its dot with it (SPEC 4.6, `vehicleRun`): downtown or
  on a head unit's weak receiver, with the `VelaDot` log.
- With no route, the map turns with the road under the car instead of the GPS course, on the phone
  and the car screen (#1131, SPEC 4.7 Free-drive follow, Road heading; switch `roadHeading`, off
  until a phone check): unit tests, and a mock drive with a noisy course on an emulator, the
  phone's map and Gearslip's car preview, where the camera's wobble about the road fell about six
  times. Check with `adb shell setprop debug.vela.tune.roadHeading 1` (and `dotLog 1` for the
  `VelaDot` lines) on a drive, best with a head unit's receiver: a straight road while the course
  wobbles, a long curve, a lane change, a turn at a corner from speed, a fork and a freeway exit,
  and the query's wait on the phone and the car; then set the fleet value. The switch also stops
  the dot snap letting go at the line's own vertices, and a road query that waits over
  `roadSnapSlowMs` now holds the next off for 10 s whatever the switch.
- A wide fix under 3 m/s gives no course or speed, and the phone knows when it is at rest (#818,
  #819): a real stop at a light with a poor fix.
- The network location asked only until the GPS settles (SPEC 4.6, Fixes): indoors, in a tunnel,
  and on Android Auto.
- The dot on foot (`DotFix`): a real walk, for the step detector, the learned step length and the
  compass offset.

#### Search, places and links

- Closing a place opened from a list of results returns to the results' view (#1003,
  `ResultCamera`): in portrait, beside the landscape side panel, and with a D-pad.
- "Open now" on by default for a search for a kind of place (#1027, SPEC 5.6).
- "Include places opening soon" (#1027, SPEC 5.6, `OpenSoon`): early in the morning, with "Open now
  on by default" on and off, in English and in another app language; late at night, when Google's
  open now answer joins the plain one; offline and with Google off, with the chip turned on by hand.
- Open now asked again around the view when Google's answer is short (SPEC 5.6, `OpenNowSpread`):
  in the evening, when most places are open; with "Include places opening soon" on; in a dense
  city on a phone.
- Search when Google refuses it (SPEC 5.6, `SearchRefusal`): seen with `searchRefusalSim` on an
  emulator. A real refusal on a phone, and the open search's suggestion rows while refused.
- A new Google session after HTTP 400 (SPEC 3.6, Sessions, `SessionHeal`): seen with
  `session400Sim` on an emulator. A real 400 session on a phone, and directions and place details
  healing.
- A rental's "Sleeps 6" no longer read as a fuel price (SPEC 3.2, `fuelPriceOf`).
- A saved address that a shop has moved into lists it under "At this place".
- The businesses at a searched address under "At this place" (#1222, SPEC 5.6,
  `AddressBusinesses`): seen on an emulator at the fixture address from a suggestion (Enter
  answers there with the supermarket itself). Not yet seen: an address card opened from a
  results row, a phone, an address outside the US, a big lot whose pin stands far from the
  address.
- Place names More and Most (#852, `MapPoiPrefs.namesSooner`): names a zoom or two sooner, and
  the frame rate with Most in a dense city (`scripts/map-fps.sh`).
- The Depart at picker's first day of the week from the device region (#934,
  `AppLocale.calendarLocale`).
- Bike-share stations and stop icons keeping up while the map follows a moving fix (`ViewFetch`).
- A dropped pin's address from Google first (SPEC 3.1, `RevealParser`): a pin's sheet, the
  arrival side from Google's matched house, a house-number tap on a business, the count under
  "Addresses of dropped pins", and another app language.
- Address lookups without Google and Nominatim (SPEC 3.1, `PinAddressCache`,
  `HouseNumberEstimate`): a second pin on the same spot asking nothing, pins in a downloaded
  region without Google and offline, an estimated number, the clear buttons, and how often the
  estimate answers on a real pack.
- A place's address takes Google's house number when the first fill had none: the race has not
  been reproduced.
- No nearby-places fan-out under the search page or Settings, and the view asked for again when
  the map shows (#1172, SPEC 5.4, `AmbientHold`, dial `ambientHoldHidden`): seen on an API 34
  emulator in Davis with places on Both. Check on a phone: typing right after a pan with places
  on Both and on Google, and the dots filling in after Back.
- Coordinates with a space after the comma or a space alone between them (#1123,
  `MapLinkParser.pairOf`): typed, pasted from a mail app, and in a `geo:` link from another app.
- Links: one that lands Vela in another app's task is handed to Vela's own
  (`MainActivity.handOffToOwnTask`; adb cannot start an activity for a result), and a `?cid=`
  link opens its place through a hidden page load (`WebCidResolver`, seen on an emulator).
- Settings > Privacy > Google Maps links (#614): on a phone with Google Maps installed, and in a
  Settings app with a switch per link. Seen on an emulator.
- Voice search through Whisper base or small (#798): a spoken search, and German dictation.
- London's Underground, DLR, tram and cable car colors (#1025, `LineColors`) on a phone.
- One badge for a station whose feeds name it differently (#1114, SPEC 8, dial `stationNameMatch`):
  Liverpool Street, Paddington, Shepherd's Bush and Bond Street on a phone, each board with both
  feeds' lines, and Shepherd's Bush Market and Hammersmith's two stations still apart. Then
  Toronto's King and Union (one badge each, named without the platform, Union's board with Amtrak
  and VIA Rail), Barcelona Sants with its metro, Brussels-Midi with the metro's "Gare du Midi",
  Melbourne's Flinders Street with its tram stops apart, Boston's South Station and Philadelphia's
  30th Street with Amtrak (named for the station), Copenhagen's København H with the Swedish feed's
  trains, and Chicago's LaSalle and LaSalle Street as two badges.
- The transit guidance pane scrolling its legs (#853): a walk leg with its steps open, large
  fonts, landscape and D-pad focus.
- A transit trip's open stop list and walk read one line at a time with a D-pad (#1024,
  `dpadReadable`): seen on an emulator in D-pad mode. On a keypad phone, and in the guidance pane.
- Ending transit guidance right after starting it, which crashed before.
- UK fuel prices on a phone in the UK.
- The Groceries chip asking "Grocery store" (#1038, SPEC 5.6): in a dense city on a phone, the
  store nearest the user near the top, at a close zoom and a wide one.
- A town typed last in a search, "starbucks san francisco" (SPEC 5.6, `TrailingTown`): checked by
  `SearchSpotCheckTest` only. On a phone, typed, spoken and from a recent, and from inside the
  named town, where the search stays around the user.
- A chain's branches in the suggestions nearest first, ahead of the far ones Google adds (SPEC 5.6,
  `SuggestNearFirst`, dials `suggestNearFirst` and `suggestNearest`): checked by
  `SearchSpotCheckTest`. On a phone behind a VPN, and in the car's search.
- A house typed as a street and a number with no street word (SPEC 5.6, `HouseByName`): real addresses
  in Serbia, Croatia, Slovenia and Austria, typed by someone there (issue #1210).
- A far town after a chain's name read from the autocomplete (SPEC 5.6, `trailingTownSuggest`).
- A chain's own branches first in its results (SPEC 5.6, `BrandFirst`, dial `brandFirst`): "navigate to
  starbucks" by voice beside another coffee shop, on the phone and in the car.
- A name search without Google asking Photon beside Vela's own places, Photon's first hit and its
  hits named as typed leading the list (#1151, SPEC 5.6, Without Google, dial `openNameLead`), and
  a far city named as typed opening on its own, framed whole (`OpenFarName`, dials
  `openFarNameAlone` and `openFarNameKm`): unit tests, and on an API 34 emulator near Munich with
  Photon answering: "Berlin" opened Berlin's sheet with the whole city framed at zoom 8.3, "REWE"
  listed its near branches, and with `openFarNameAlone` at 0 "Berlin" listed with the city first
  and the map on Munich. The list waited 4 to 11 s for Vela's own places archive, streamed, while
  Photon took under 3 s. Not yet seen on a phone with Google off: a local business typed by its
  name, a town under 40 km from the view, a state or a country typed by name, an area opened over a
  wide view, the framing in landscape, and a city with no box (its kind's zoom).

#### Transit

- The best transit trip picked and drawn by itself (SPEC 8, `TransitOrder.pick`): seen on an
  emulator in San Francisco. On a phone, and with D-pad focus on the folded card's Start button.
- A transit trip alone on the map with its stop names and line badges (SPEC 8,
  `vela-transit-prev-names`): seen on an emulator in San Francisco. On a phone, on the satellite
  map, and a trip with a change between a train and a bus.
- The transit sheet's resting height and its two menus (SPEC 8, `TRANSIT_REST_SHARE`): seen on an
  emulator. On a phone, with large fonts, on a small screen and with a D-pad in both menus.
- One row per run on a station board that two feeds list (dial `departureTwins`, on; SPEC 8,
  Stops and boards): Prague's main station listed each train twice ("S9 (Os 9129)" and "S9"),
  Vienna's "EC 203" and "IC 203 Danubius". Unit tests. Not yet seen on a phone: Prague's and
  Vienna's main station boards, each train once and every other line still there.

#### Lists, backups and imports

- Settings backup (#951, `SettingsBackup`): export with places and import on a fresh install
  (Home, Work, saved routes, recents, the custom font), downloaded regions still listed after an
  import, the choice to see What's new after an update carried, and the current font kept when
  the new one cannot be put in place.
- A real Google Takeout file (#761, #767, #920, #921): pins at 0,0 imported from their link, a
  saved places file pointing to the right import, rows already matched taken with no lookup, and
  the import carrying on after Settings is left.

#### Car screens

- The car map follows a map look picked on the phone while connected, moves onto the look's
  patched style once it is written, also after a start with no internet (the phone now runs the
  skipped refresh when the network comes back), and offline draws the bundled Liberty light or dark
  as the look is, as the phone does (SPEC 10.6, the style watch; SPEC 6.1, `MapFonts`): unit tests,
  and on an emulator with Gearslip's car preview, live map and snapshots, one style build per look
  change (Fiord to Vela to Black, Black to Positron), the patched style one build after the plain
  one on a fresh start, and Fiord with no saved style drawn dark from the downloaded files, then
  moved onto its patched style seconds after airplane mode went off. Not yet seen on a real head
  unit or with Android Auto: watch for a flash or a second build when a look is picked, and for the
  patched style arriving on a drive that started with no signal.
- With location allowed only while Vela is in use, the car notification and the car screen ask for
  location all the time (SPEC 10.6, `CarAllTimePrompt`, the landing's `lockedOut` row): checked on
  an emulator from the notification's intent. Not yet seen in a car: connect with the phone locked
  and check the row appears about 10 s in, that its request opens the location page on the phone,
  and that the car finds you once it is allowed.
- Vela's voice through the car app (SPEC 10.6, `CarVoiceHandoff`, dial `carVoiceHandoff`): Vela
  hands each spoken line to a Gearslip that offers the map voice service, and Gearslip's own
  turns stay quiet, which also makes Vela's mute reach the car (#927). Needs Gearslip's side
  (`MapVoiceService`), which is in no Gearslip release yet. Seen at the desk with a Gearslip build
  that records what it is handed in its car preview: a Piper line arrives at play pace (4.8 s of
  speech in 5.0 s, the tail included), and after Gearslip quits the next line plays on the phone.
  Not yet heard in a car: the timing of the first line, a line cut off by the next, the music
  ducking, Bluetooth audio, the chimes, and a system text-to-speech voice rendered to a file first.

- Not yet run on the Desktop Head Unit: a route from the car's search ending at the place's
  entrance (`DestinationPlaces.rememberPlace`); Go starting from a fresh fix with its course while
  rolling (`StartFix`); a drive started on the car with the phone's map open recorded once and
  resumable (`adoptCarDrive`); the next stop and the trip's own time; the car map projecting only
  what lands on its snapshot (`CarViewBox`); miles and kilometers with the tenth (#1091); lanes
  and the "then" step from the phone's speed-scaled distance (`TurnCard.laneShowM`); and the
  distance to a GPX track off it (`Lead.ToTrack`).
- The car screen with no route (#1096, `DriveAlerts`): the plate cameras in view, and the
  speeding, speed camera and plate camera alerts from the car's own fixes with the phone locked
  and Vela never opened on it. Also a drive started on the car with no phone controller, warned
  along its route, and the voice a process the car started now starts itself
  (`GuidanceVoiceSetup`). The dots, the scans and the alert lines were seen on the Desktop Head
  Unit with the phone locked, on snapshots; on the live map, the dots, the scans, the speeding and
  plate camera alerts and the plate camera toast were seen at the Dover fixture in a process the
  car started, online and offline. The spoken lines and a car-only drive were not.
- Seen on the Desktop Head Unit only, still to see on a real head unit: the heading-up tilted
  follow, zoom by speed and traffic raster (#749); the drive screen's buttons and route width;
  the speed badge off by default and the badge and sign sized with the screen (#817); the speaker
  button's three steps (#842); light and stop-sign glyphs (#844); the lane switch (#866); short
  turn text and the narrow-map text (#851, #1090); the guidance fix feed (`GuidanceFix`); a
  complete route number in the pill on a narrow map; and the gray route ending at the arrow on a
  road driven twice.
- The road pill under the arrow on a short car screen (#993, SPEC 10.6, `CarLiveMath.puckRowY`,
  `pillUnderBottom`): the arrow rises a little in a drive and the pill drops toward the bottom
  edge. Seen on Gearslip's car preview on an emulator, on the simulated Davis to Sacramento drive
  in town and on I-80, live map and snapshots: under the arrow at 800 by 480 and 160 dpi and at
  1920 by 720 and 240 dpi, where it had sat beside it, and unchanged at 1280 by 720 and 160 dpi
  and 720 by 825 and 120 dpi. Not yet seen on the Desktop Head Unit or a real head unit, with
  the Large or XL arrow or a 3D icon, by day, or through a turn where the tilt flattens.
- The "Connected to your car" location service (#1099, `NavServiceMode`): under AARE or Gearslip
  with the phone locked, and on Android 10. The Desktop Head Unit cannot show the bug, since
  Google's Android Auto passes its own location access.
- Android Automotive 10 and 11 keep Vela in the home screen's map pane (#879): seen on the
  Automotive 14 emulator only.
- The car map drawn from the downloaded files with no internet (#1110, SPEC 7.5 rules 5 and 6).
  Seen on the Desktop Head Unit with Delaware downloaded and Wi-Fi and data off. On snapshots the
  car moved to the files in about 35 s, drew labeled streets from zoom 15 to 19 with the phone's
  own map open beside it, and went back to streaming 15 s after Wi-Fi returned. On the live map,
  mid-drive at the Dover fixture, it moved to the files 3 s after Wi-Fi went off, drew labels,
  route shields and the plate cameras in view, and streamed again 7 s after Wi-Fi came back. Not
  yet seen on a real head unit, with the world view and no fix, with Traffic on, on a car Wi-Fi
  with no internet, or on the live map across a surface change while offline.
- The live car map and the phone's card while a car is connected (`CarLiveMap`, `CarPhoneMap`,
  SPEC 10.6): seen on the Desktop Head Unit and AARE's emulator preview (roadmap history,
  December 2026). Not seen: a real head unit or a car, Gearslip, a surface that changes size
  within a session, the stuck-surface probe, the fallback firing on its own, and heat past twenty
  minutes (a 22 minute demo drive reached thermal status 2). The phone's card off the route or
  away from a GPX track has unit tests only. Run again on the Pixel 4a through the Desktop Head
  Unit after canary's offline map (#1110) and no-route plate cameras (#1096) came in: four 240 s
  arms of the Davis to Sacramento demo drive, live, snapshots, snapshots, live, drew a median 58
  frames a second (10th percentile 52 and 53) against 14 snapshots a second (13.4 on average,
  43 ms median each); through the turns the live map held a median 56 to 57 and moved its camera
  every frame. Pan and pinch on Android Auto's display, day and night, the routed drive and the
  dial at 0 were seen again. Open: each live arm had 14 frame gaps of 110 to 210 ms at the same
  points of the drive, all in its first 105 s through town and mostly in pairs 5 s apart; the
  cause is not traced.
  Built, not yet seen: the D-pad ring on Show map here, the card's Back during a drive, and the
  light loading cover under a day car map. The compact card in a mini map that was open when the
  car connected (`CarPhonePip`) was seen in Gearslip's car preview on an Android 14 emulator, on a
  demo drive and with no drive, at font scale 1 and 1.3. Not seen on the Desktop Head Unit, with a
  real car connecting, in the taller window, off the route, or away from a GPX track.
- The car overlays' one size rule (`CarScale`, SPEC 10.6): the arrow, the road pill, the limit
  sign, the pins, the bubbles, the glyphs and the credit at 0.6 times the surface's density. Seen
  in Gearslip's car preview on an emulator at 720 by 825 and 120 dpi, 800 by 480 and 160 dpi, and
  1920 by 720 and 240 dpi. Not seen on a real head unit or on the Desktop Head Unit.
- The floor for the car arrow and the speed badge and limit sign (`CarScale.glance`, dial
  `carGlanceMin`, SPEC 10.6): under 160 dpi they keep their 160 dpi size. Seen in Gearslip's car
  preview on an emulator on I-80 at the Davis fixture: at 720 by 825 and 120 dpi they grow from
  0.45 to 0.6, and at 800 by 480 and 160 dpi and 1920 by 720 and 240 dpi they do not change. On
  the Desktop Head Unit on a demo drive from the Davis fixture, the US sign measured 42 by 54 px
  against 31 by 41 with the floor off at 1280 by 720 and 120 dpi, full screen and in split screen,
  and 36 by 47 against 31 by 41 at 800 by 480 and 120 dpi; at 160 dpi it was the same with the
  floor on or off. The road pill, the glyphs, the time bubbles and the credit kept their size, and
  the arrow and the sign stayed clear of the host's cards, the map buttons and the road pill. Not
  seen on a real head unit: a check would look at whether the sign reads at a glance on a 120 dpi
  screen.
- The car map's corner pieces in the visible part of the stable area (SPEC 10.6,
  `CarLiveMath.cornerArea`): the credit out from under Gearslip's trip card, the badge and pill
  moved up off the credit. Seen in Gearslip's car preview on an emulator with its cards on the
  left. Not seen with Gearslip's cards along the bottom, on Android Auto, or on a real head unit.
- The car map's frame cap dial (`carFrameCap`, SPEC 11.5), unset by default: whether 30 makes a
  drive through Gearslip over Wi-Fi smooth on a real head unit, and whether a cap in step with
  the encoder needs more than the cap. Checked on an emulator only: the log's cap and the frame
  rate under it.
- The phone's 3D icons on the car map (SPEC 10.6, `PuckModels.create`): the car, UFO, ship and duck
  drawn from the tilt on the live map and on snapshots, the duck's late renders drawing the map
  again. Seen in Gearslip's car preview on an emulator. Not seen on snapshots, on a real head
  unit, or for the duck's cost per frame on a slow phone.
- The car's route on the phone's drawn line (SPEC 10.6, `CarLine`): the nudged line, its traffic,
  turn arrows and the arrow's snap on it. Seen in Gearslip's car preview on an emulator on the
  Davis to Sacramento demo drive. Not seen on a real head unit, on a route with traffic, or on a
  road driven twice.
- The car map's road numbers (SPEC 10.6, `vela-car-shields`): in a drive the basemap's are off and
  the driven road's own go along the route; with no route the basemap's are 400 px apart. Seen in
  Gearslip's car preview on an emulator on I-80 at the Davis fixture. Not seen on a real head
  unit, on a state route, or at night.
- The car's posted limit from the phone badge's sources (`CarRoadLimit`, SPEC 10.6): seen on the
  Desktop Head Unit at 800 by 480, 1280 by 720, 1920 by 1080, the wide layout and portrait, in
  free drive and in a drive on Covell Blvd in Davis, read from the streamed archives; at 1280 by
  720 in free drive in Dover, Delaware, with the phone app never opened, read from the downloaded
  region (from the streamed archives with `streamLimits` 1), and the car's speeding alert spoke
  and showed its toast from that limit. Not seen: the sign moving up over the arrow, and a real
  head unit.
- The car's arrival card (SPEC 10.6): seen on the Desktop Head Unit at 800 by 480, 1280 by 720,
  1920 by 1080, the wide layout and portrait, at the arrival of a drive on Covell Blvd in Davis.
  Save parking and Done were tapped at 1280 by 720, and the phone's end closed the car's card at
  800 by 480. At 1280 by 720 a drive started on the car with the phone app never opened, in
  Dover, Delaware, saved parking straight to the store, the phone's map showed the spot when
  opened, and Done on the car ended the drive on both. Not seen: the card with the parking button
  off, a drive started on the phone while the card is up, and a real head unit. The host hides
  the card's buttons a few seconds after the arrival until the screen is touched, as it hides the
  drive's.
- Search when Google refuses (SPEC 5.6, `openSearchWaitMs`, `OfflineRank.within`): on the Desktop
  Head Unit at 1280 by 720 in Davis with `searchRefusalSim`, the dial at 1 s ended a car search
  after 1001 ms with "Search isn't working right now", a typed name no longer listed a downloaded
  region's places across the country, and the EV chip no longer listed charging stations states
  away; the phone's Coffee chip answered from Davis. Not seen: the open search's hits for a kind
  of place cut to the area (Photon was not answering), and the phone's wait ending a search.
- The car map follows "Road behind you" (`CarPieceSlots`, SPEC 10.6): seen on the Desktop Head
  Unit with both settings on the live map and on snapshots, paused, and with a car connected
  mid-drive, the new copy of the line showing 3 to 6 frames after a move and no color behind the
  arrow in about 350 screenshots. Not seen: traffic colors on the piece, the setting changed during
  a drive, and a real head unit.
- The limit sign beside the car's lists in a free drive (#1084, `signMoving` in
  `CarMapRenderer`), and a streamed limit kept 150 m across an untagged stretch on the phone and
  the car (`RoadLimit.STREAMED_FORGET_M`): on the Desktop Head Unit at 800 by 480, 1280 by 720 and
  1920 by 720, at 120 and 160 dpi, day and night, a mock drive on Covell Blvd in Davis kept the sign
  beside the destinations card and a nearby list; Search and Saved hide the map. On the emulator
  at 6 m/s the phone's streamed limit went 147 m past the last tagged stretch, Driving mode showed
  it parked, and a recorded trip's replay showed none. Not seen: a real head unit, and a phone
  with no region downloaded on a real drive.
- The car app library at 1.8.0-rc01, up from 1.4.0, which releases each session's display (SPEC
  10.6). With Gearslip's car preview on the alyo_phone emulator, nine connections ended by Back
  or by force-stopping Gearslip left no Vela display, where 1.4.0 left one per connection; car
  API level 8 is agreed with Gearslip, and the landing map, the place list, the route preview and
  a drive drew. On the Desktop Head Unit through Android Auto (car API 8 agreed), about 20
  connections ended by quitting the head unit left no Vela display once each session ended, where
  1.4.0 left one per connection (8 after 8); the landing map, the destinations card, nearby, typed
  search, the route preview and its route picks, a simulated drive with turn and lane cards, the
  overview, the voice button, Saved and Settings worked. Not yet seen in a real car, in a car with
  an instrument cluster or on Android Automotive.
- The road ahead bar on the car screen (#1083, `drawRouteBar`, `CarFraming.routeBarBounds`, its own
  switch, off by default) and the
  route's lights, stop signs and speed cameras the car loads itself (`ensureCarCorridor`): on the
  Desktop Head Unit at 800 by 480, 1280 by 720 and 1920 by 720, at 120 and 160 dpi, day and night,
  demo drives from Davis kept the bar beside the turn and trip cards, with lanes, the "then" strip,
  the upcoming limit, a limit drop, the map buttons and the narrow map beside the launcher. A drive
  started on the car with the phone app closed, on Covell Blvd, read the region's road features
  file and drew its lights and stop signs on the map and the bar. Not seen: Overpass for a route no
  region file covers, and a real head unit.
- Offline away from the downloaded regions, the car map draws the streets seen online from
  MapLibre's cache, as the phone does (SPEC 7.2, Basemap, offline; 7.5 rule 7; dial
  `carCachedStreets`). Seen on an Android 14 emulator at the Davis fixture with the world file,
  Delaware and the District of Columbia installed, in Gearslip's car preview after airplane mode,
  on the live map and on the snapshots: the streets looked at online drew with their labels where
  the world file had drawn a blank map, the world file took over under zoom 8 and gave way above
  it, the dial at 0 put the world file back, ground never seen drew blank with no failed snapshot,
  the expired TileJSON was kept from the cache, and the map streamed again once the network was
  back. With the TileJSON request failing, three failed snapshots in a row handed the car to the
  world file at once. Not yet seen on a phone, on a drive, on a real head unit, with the TileJSON
  missing from the cache (the 8 s fallback to the files), or after OpenFreeMap moves to a new
  snapshot.

#### Recording and replay

- A recorded drive's card lines (`C`), lanes, lights, stop signs and `MU` updates (SPEC 4.10):
  about one card line per distance band and step, no stall when the card changes, and every lane
  of a road with more than eight (`TurnCard.lanePicture`).
- A drive started during a location test records its own trip (`endLocationTest`), and a shared
  trip is trimmed by its first and last good fix with the phone's clock on each fix
  (`TripLog.WALL_FIELD`): the trip list shows two trips, and a trimmed share replays.
- Gyro playback (`gyroTrace`, MockDrive given a trip file): the arrow turning with the trace, and
  its turns on the route's corners.
- Saved drives deleted after 30 days (`trip_auto_clear`).
- The debug export's `input` line (#744).
- The drive's `location:` note (#818, SPEC 14.2) is no longer empty on GrapheneOS, whose settings
  provider refuses an app's read of its location keys: the providers that are on and off, whether
  the phone has a geocoder, and each GrapheneOS choice or `unreadable`. Unit tests only; a
  simulated drive records no trip. Look at the note in a trip shared from a real drive on
  GrapheneOS and on another phone.
- The adb developer commands (SPEC 14.2, `devCommands`), seen on an emulator: `say` on a real
  drive over wireless debugging, with music playing and with a system speech engine.

#### Voice engines and languages

- A phone's own speech engine (#944, #949, #979): prompts labeled navigation guidance
  (`adb shell dumpsys audio`), the voice picked in the engine kept, and Louder and Loudest through
  `SystemVoiceBoost`. Neither test phone has a system engine.
- The 700 ms lead-in on a Bluetooth output (#802, `SpeechLeadIn.BLUETOOTH_MS`).
- A line waiting until it can play through (`StreamStart`, #795) on a slow phone or at a raised
  voice speed.
- A drive's opener in a voice that reads the street's own script (Russian, Hebrew, Thai, Chinese,
  Japanese) said at once (SPEC 9.2, `waitsForLatin`), and in Chinese and Japanese a line close
  before a turn not cut off by the next one.
- Not yet read by a native speaker: the Persian voice (#996; espeak reads a decimal distance with
  "virgul"), Romanian guidance (#766), "Take the ferry" (#824) and the approach line's side in the
  17 other languages.

#### Data, releases and settings

- Dismissed routes are no longer kept by the sheet and top-bar animations (#1156, SPEC 10.4,
  Page transitions), and picked alternates keep the open routes of the last 4 answers, not 24.
  Checked on an emulator over eight long plans from Davis. To check on a phone: sheets slide in
  and out with their content, a back swipe on a sheet, and the Java heap after several long
  plans.
- Traffic lines (SPEC 6.3, dials `trafficLines`, `trafficTogetherMs`, `trafficFadeMs`): seen on an
  emulator in light, dark and satellite over San Francisco, Los Angeles and other big cities. Look
  on a phone at the frame rate of a zoom with Traffic on, at a country that drives on the left, and
  at roads whose color is missing or sits on the wrong side.
- Tile downloads that outlive a zoom (SPEC, Tile downloads during a zoom, dial `tileKeeper`): unit
  tests and 23 pinches on an emulator with a slow network. Not yet seen on a phone with a weak
  signal: look for the map filling in right after a pinch, and for data use that stays the same.
- The places bake's one row per business (#742) and single-supplier rule (#914, SPEC 5.2) are in
  the archives baked in December: not looked at on a phone. The corrections list
  (`tools/places-corrections.csv`) is empty.
- Side streets' stop signs left off a drive (#805): a rebaked region driven down a main street,
  and a drive with no region.
- One APK per chip type (`ABI_SPLITS`, #680): a release updated through Obtainium, the F-Droid
  repo and the in-app updater.
- The canary release updated in place (discussion #1136, SPEC 15): no canary push has run it yet.
  To check on the first one: no new item in a follower's feed, the tag on the pushed commit,
  canary still near the top of the releases page, `target_commitish` the pushed commit, no
  fallback warning in the run, and the in-app updater offering the build.
- Nightly and canary releases in their own repositories (discussion #1136, SPEC 15, Channels and
  Moving the channels out): built and tested against a stand-in for `gh` and in dry runs, never
  run for real. To check: the first canary push makes the README and the `canary` release in
  `vela-canary` and still updates the one here; the first nightly makes the README and `v0.5.<run>`
  in `vela-nightly`, marked Latest, its notes ending in `commit:`, and no release here; the
  F-Droid index then offers that nightly; the first Monday promotion makes one release here on
  the nightly's commit with its five files and no `commit:` line; an older build on nightly is
  offered that stable, and a build from it is offered the next nightly; an older canary build is
  offered the `canary` release here, which stopped at a build that reads the canary repository.
- Blind travel in a tunnel holds short of where the engine says the turn (#745, SPEC 4.6,
  Tunnels; dial `tunnelHoldScaled`). Unit-tested on a desk route at 4 to 30 m/s. To check: a
  drive through a tunnel with a turn soon after its end says nothing of the turn until a fix
  comes back.
- A faster route is offered only while its turn off your road is far enough ahead, and the offer
  goes when you reach that turn (SPEC 4.6, dial `fasterTurnOff`). Unit-tested; seen on a recorded
  drive, where a route taken 150 m past its turn led straight to "Rerouting". To check: an offer
  on a drive, and one left to run out with "take faster routes" on.
- Offline search leaves out loose matches over 300 km away unless named exactly as typed
  (`OfflineFar`, SPEC 5.6, dial `offlineFarKm`): unit tests only.
- A star put on a suggestion or a list row whose sheet closed before its details loaded opens
  from Saved as the listing and loses its point mark there (`SavedPlace.listingAwaitingDetails`,
  SPEC 5.7): on an emulator a star planted that way opened from Saved as the full listing and
  lost the mark. Check on a phone: star a suggestion and close the sheet at once, then open it
  from Saved.
- A star put on a tapped map label before the tap resolved stays filled once the sheet shows
  the listing, and a second tap takes it off (`MapUiState.savedForSheet`, SPEC 5.7): unit tests;
  a star inside the resolve window could not be hit on an emulator. Check on a phone on a slow
  connection.
- After a reroute only the newest route's map strip is kept (SPEC 7.1a, `stripsToDelete`).
- Automatic updates download a whole file when no patch fits (#1105, SPEC 7.3, `AutoUpdate`): a
  region with an out-of-date basemap and no patch replaced on Wi-Fi, and Cancel on the card.
- Whole files on mobile data and metered Wi-Fi (SPEC 7.3, `RegionUpdates.allows`): a car stereo
  on a phone's hotspot updating a places or routing file with "On Wi-Fi and mobile data", and with
  "On Wi-Fi" plus "Include metered Wi-Fi"; Data Saver holding the whole file.
- Toll prices from the toll file (#954, SPEC 4.3), seen on an emulator: a range at rush hour, the
  transponder switch, and the A-25 and A-30 bridges, whose written periods end 2027-01-31 and
  2027-05-31. The price uses the time now, not a Depart at time.
- "Warn before a route with tolls" (#909, `TollWarning`), off by default, seen on an emulator: the
  question on a phone, with the classic chooser, "Don't ask again", a link set to start a drive,
  and D-pad focus in the dialog.
- Timed speed limits (#728): the hosted tiles carry `maxspeed:conditional` since the October
  bake; the 130 at night on a Dutch motorway has not been seen on a phone.
- The project's links from one place (`VelaLinks`, SPEC 11.4): no `links` push yet, so a move has
  not been rehearsed.
- The remote limits of the open services (SPEC 11, Community services): no bundle sets any yet.
- Old regions catch up by themselves (SPEC 7.3, Automatic updates): a routing file installed
  before revisions were recorded is offered Update and updated by the automatic pass, the pass
  fetches a places or basemap archive a region lacks, and a pass runs 30 seconds after each
  drive ends. Not yet seen on a phone with such an old region.
- Place pack deltas that apply (SPEC 7.3, Place pack deltas): the bake diffs rows with their
  counts and publishes a delta only after a trial apply. A delta built this way from a DC pack one
  rev behind applied on an emulator with every table count matching. The published deltas predate
  it and all fall back to the whole pack. Next: after the next pack bake, see a pack update by
  its delta on a phone (Diagnostics, kind `delta`, "update applied").
- Offline, several downloaded regions on screen draw together and the tiles across a border are
  joined (#902, SPEC 7.2, Basemap, offline; dial `offlineJoinRegions`). Joining checked on real
  DC and Delaware tiles at the desk, and on an emulator in airplane mode with both downloaded:
  zoomed out, both draw; at street zoom one file mounts as before. Two neighboring regions have
  not been tried. To check on a phone: two neighboring regions downloaded, airplane mode, a pan
  across their border at street zoom and at zoom 8 shows both sides, with no blank strip at the
  line.
- A replaced places or basemap archive goes under a new file name (SPEC 7.3, Archive patches), so
  the map reads it at once: on an emulator, panning after a whole download or a compaction of a
  mounted DC places archive failed no tile, against 29 failures at the old name. Not yet seen on
  a phone or a head unit that keeps the app running for days.
- A region's "updated" date is its newest part's bake (#1154, SPEC 7.3, `RegionBakeDate`): on an
  Android 14 emulator with Delaware installed, a whole places download moved it from Dec 3 to
  Dec 10, 2026, and a patch served from a local manifest moved it to the patch's revision. Not yet
  seen on a phone after a published archive patch or a place pack delta.
- Offline routing reads a region's routing file again once an update replaced it (SPEC 4.5):
  on an emulator the engine's open handle moved from the deleted old DC file to the new one at
  the next lookup. Not yet seen on a phone: after an update, the next offline route should come
  from the new file with no restart.
- The grid cell manifest (about 25 MB) is read with no 12 s cut-off (SPEC 7.3, Manifest caches):
  on an emulator at 1 MB/s it took 20 s and an installed DC cell took its newer bake, where the
  shared client had cut it at 12 s. Not yet seen on a phone on a slow link. Parsing it still
  takes about 80 MB of heap for a moment.
- Keep Vela updating (#1128, SPEC 15): the notice, "The update didn't install" and the About
  row, seen on an Android 14 emulator through the adb dial `keepUpdatingShow`. Not yet seen on a
  phone with Google's verifier, where the notice should come on its own from 2027-01-04, nor
  after an update Android really blocked.
- Offline away from the downloaded regions, the streets seen online stay on the map from
  MapLibre's cache (SPEC 7.2, Basemap, offline; dials `offlineCachedStreets` and
  `offlineCachedStreetsZoom`). Seen on an Android 14 emulator at the Davis fixture with the world
  file and the District of Columbia installed: the views looked at online drew with their labels
  after airplane mode and after a cold start offline, the world file took over under zoom 8 and
  gave way above it, and after an offline cold start the District of Columbia's file drew its
  labels. Not yet seen on a phone, on a drive, more than an hour after the last online look (the
  cached TileJSON expired), or after OpenFreeMap moves to a new snapshot.

#### Parking

- Save where I park (`AutoParking`, `ParkWatch`): walking off for real, an Android Auto
  disconnect, a car's Bluetooth (which class its unit reports), the spot from the new fix kept and
  a stop from before Vela went away not saved, a Bluetooth drop after a drive ended while the car
  still moved saving from the new fix, and how often a stop that is not parking is saved.

### Open from the October 2026 audit

Found reading everything since 0.4.1912 and not fixed yet.

- The arrow's swap to the map's own symbol during a gesture (`puckGestureSwap`) is off: the
  car vanishes for several frames at each end of a pinch. The overlay is used throughout.
- A replay seek feeds every earlier fix through the engine in one main-thread block. The
  catch-up shares the fix filters and the session with the main thread, so it cannot simply move
  to another thread, and run in slices the map and the turn card would play every earlier route
  and step. It needs a pass over a copy of that state, installed in one step.
- Map: where the basemap itself draws the house numbers (no address overlay mounted), their box
  still changes its filter about every three quarters of a screen of panning at house-number
  zoom, and each change re-lays out every basemap tile. A wider box means fewer moves and more
  numbers drawn per frame; which wins needs measuring on a phone. (A free drive whose map follows
  the car now holds the box back by speed, as a drive with a route does.)

### From the first drives on 0.5

- Match Google's line on the phone when the region is downloaded. Street names and lanes for
  the stretches where Google leaves the open route come from a public matching server, and a
  late answer leaves tile names or bare turns. The on-phone router's data could do the match
  with no server. Not started.
- UK fuel prices. The price file is not part of a region download, so offline it is whatever
  the phone last fetched, and it stops showing after two days. If the archive it comes from
  ends, the fallback would be the retailers' own price feeds.
- One settings panel for everything drawn on the map. The switches for what the map draws are
  spread over several settings pages.
- The four Texas parts need their place pack, places, basemap, road features and cells baked
  before the routing manifest lists them, or their downloads pull the whole state's archives.

## On the radar

- A larger road-ahead bar for the car screen. In the corner beside the cards it is narrow, about
  28 px at 160 dpi, and its track is faint on the night map, so the car's switch is off by default.

- "Welcome to" a state or a country when a drive crosses its border. Vela's region outlines are
  cut for downloads and simplified to about 5 km, too rough to say it at the line. A plan: a
  bundled outline set from Natural Earth (public domain; countries, plus states and provinces in
  the countries that use them, about 1 to 2 MB simplified), timed by the basemap's own boundary
  lines where the outlines are off, spoken once past the line and not again on a road that runs
  along a border. The asset lists every state, so `scripts/check-location.sh` would exclude it
  like `region_polys.json`. On hold.

- Short turn text (`NavStrings.cue`) in the other languages. English has its own; the rest show
  the spoken form, the full sentence without the secondary sign destinations. Each language
  needs its ramp and exit heads, checked by someone who reads it. The same holds for
  `NavStrings.intoLotShort` ("Parking lot"), which only English has: elsewhere a narrow car card
  keeps the cut "into the parking lot" sentence.
- Both-mode twins across scripts. With place icons set to Both, the twin pass compares
  Google's English names with the archive's local names. Over Tokyo on an English phone 38%
  link (65% under `hl=ja`), so open icons draw beside their Google twin. Options: run the
  ambient fan-out in the region's language, or bake a romanized name into the archive.
- Why an update did not install (#1128). The updater hands the APK to the installer with
  `ACTION_VIEW` and gets nothing back, so "The update didn't install" cannot tell Android's block
  from a cancel. Installing through a `PackageInstaller` session would return the reason
  (`EXTRA_DEVELOPER_VERIFICATION_FAILURE_REASON`, Android 16 QPR2 and later). Whether Vela
  registers with Google is open; the notice and the guide work either way.
- Departure-time ETAs. Parked until someone captures one directions request from the Android
  Google Maps app with "Depart at" set. The history file lists what was tried.
- Ideas from the October interface round, none built: a thumbnail or a review line on result
  cards; the car icon changed from the drive bar; a dotted walking line from a building's
  door to the start of the route; a place photo from the business's own website when Google
  is off; Material 3 Expressive; a search bar at the bottom of the screen (#747: the hard part
  is a layout for the buttons and the bar that still works in landscape and with the sheets).
- iOS. Not started. `:core` is plain Kotlin and would move to Kotlin Multiplatform. MapLibre
  and sherpa-onnx have iOS builds. The interface would be rewritten.
- A download of just the route's corridor (#732): map tiles, places and routing data within a
  few kilometers of a planned route instead of a whole region. Not started. The region packs
  are baked per region, so a corridor would be cut from them on the phone or baked on request.
- Stations the map still shows as two badges (#1114, SPEC 8, Stops and boards): a station wider than
  the links reach (São Paulo's Luz in one feed, 191 m; MARC at the District of Columbia's Union
  Station, 182 m, whose name nests in the others'; Toronto's UP Express, 221 m), a key that keeps
  the local word for station (Seoul's "서울역" against Korail's "서울", Taipei's metro "台北車站" against the
  railway's "台北" in one feed, 158 m), a metro station its city feed lists beside the railway under
  the generic name alone (Munich's "Hauptbahnhof", Prague's "Hlavní nádraží"), Renfe's two Atocha
  names, and New Jersey Transit's "30TH ST. PHL." at Philadelphia. None is built: each needs a wider
  radius, a looser name test or a key that drops the local word for station, and the first two could
  join two real stations elsewhere (King's Cross and St Pancras are 27 m apart). The stations from
  OSM (Built, switched off) join MARC, New Jersey Transit, Munich's and Prague's metro stations
  where a station table covers them. Transitous's Korean feed gives Seoul's bus stops the mode
  TRAM, so they draw and group as tram stops; that is for the feed to fix.
- Live vehicle positions on the map (#757): Transitous serves GTFS-Realtime positions where an
  agency publishes them, a minority; drawn with an age label where they exist and nothing
  elsewhere. Not started.
- Quick search buttons of the user's own (#779): a typed query saved as a chip beside the built-in
  ones. Not started. The order and hidden set are keyed by the chip's query, so a custom chip
  would fit the same store; the open questions are the icon and what the offline store expands
  for a word it does not know.
- The car's layers follow the phone's switches while connected (#749): the car builds its map
  once per connection, so a Traffic layer switched on afterward shows only after a reconnect.
  Not started.
- Contrast by day: the Contrast map colors draw as Modern in light mode. A light palette with
  the same intent (warm streets, roads a few steps from the land) is not drawn. Not started.
- An e-ink look (#789): a map look in black lines on white with no shading beside the five
  under Map look, and a high-contrast app theme without grays. The nearest today is Positron
  with the light theme. Not started; needs someone with an e-ink phone to look at it.
- A hiking and cycling look (#808): trails dashed by type (path, footway, track, cycleway,
  steps), paved against unpaved, mountain-bike difficulty, bicycle and foot access, and peaks,
  all of which the tiles carry today; an elevation profile for a route from the terrain tiles
  the shading already uses. Not in the tiles: the hiking difficulty grade, cliffs, contour lines,
  which need a bake of their own. Not started.
- Transit routing over OpenStreetMap's route relations (#809): the bus and tram lines mappers
  have drawn carry their stops and order, and Organic Maps routes over them with no timetable.
  Where neither Google nor the open GTFS feeds have a city's lines, a planner over the relations
  in the downloaded region would answer, without times. Its own engine; not started.
- A swinging heading at a standstill and a speed readout that jumps at a steady speed (#818,
  #819, one Pixel 10 Pro, phone and car): the fix handler takes a bearing over 0.5 m/s and
  derives one from 3 m of movement, which may be too loose for that unit's fixes. Needs a
  diagnostics export of such a drive before the gates move; never seen on the project's own
  phones or head unit.
- Street furniture on the map (#813): benches, bins, drinking water, toilets, shelters, hydrants
  and the like at z17 and up. The tiles carry waste baskets, drinking water, toilets, shelters,
  playgrounds, pitches and bicycle parking, so those are a layer with icons of our own; benches,
  hydrants, fountains, single trees and retaining walls wait for our own tiles. Not started.
- Fuel and chargers along a route (#834): a count and the longest gap between `amenity=fuel`
  or `amenity=charging_station` places near the line, on the route chooser, so two routes
  through sparse country can be compared before one is taken. The places come from the
  downloaded place pack or the open places tiles, so it works offline; the gap is measured
  along the line. Not started.
- Cross streets and landmarks in directions, after the light and stop-sign cues: "Go past
  University Avenue and turn right onto B Street" where the street just before the turn is an
  easy wrong turn, and "Take your next right" when the turn is the next one on that side. Both
  need the side streets between the car and the turn, which a route's steps do not carry; they
  would be counted from the region's roads on the phone. Landmarks ("after the McDonald's") from
  the place packs need to know a place stands at the corner and is seen from the road, and a
  wrong one is worse than none. Not started.
- Bike-share coverage past Transitous. The stations layer shows what Transitous carries: 428
  rental providers on 2026-10-22, most in France, Norway, Germany and Switzerland. Capital
  Bikeshare is listed and returned no stations in DC. A missing system is one entry in
  Transitous's `feeds/<country>.json` (`"spec": "gbfs"`). Wider coverage means reading each
  operator's GBFS directly (1,264 systems in MobilityData's catalog), which needs a bake of each
  system's area. The CityBikes API (300 requests an hour, attribution required) is the last
  resort. Not started.
- Traffic controls, speed cameras, Flock cameras, transit lines and the satellite depth check
  still cancel their request for each new view, so while the map follows a moving fix a reply
  slower than the second between views never lands. They can ask through `ViewFetch` as the
  stop icons and bike-share stations do.
- Bike share in directions, the stations on the way. Bike-share trips are on the Bike tab
  with their stations' counts and guidance on the ride (SPEC 8, Bike share in directions), and
  the counts are the ones fetched with the trip. Still to do: a check of both stations on the
  way that offers the nearest other one when the pickup runs out of bikes or the return fills. Most feeds on the
  public instance give no dock counts (none for Lyon, Paris, Bordeaux, Berlin, Montreal or
  Brussels on 2026-11-04), so the return check works only where one does. Not started.
- Bike share on a trip with stops. Such a trip gets no bike-share trip today, only a line saying
  so: the planner's `via` takes up to two transit stop ids and no coordinate. One plan per stretch
  (start to the first stop, then on from each stop at the time the last stretch arrives), joined
  into one trip, would give it: the bike goes back to a station near each stop and another is
  taken after it. One more request per stop. Not started.
- A bike lanes layer, and bike routes that show their lanes. The map draws separate cycleways
  only (`vela-bikeroutes`, OSM `highway=cycleway`). Lanes and tracks along a road (`cycleway`,
  `cycleway:left`, `cycleway:right` or `cycleway:both` set to `lane`, `track` or
  `shared_lane`), bicycle streets (`bicycle_road`, `cyclestreet`) and signed routes
  (`route=bicycle` relations) are not in the OpenMapTiles schema. They need a baked layer per
  region, never a per-viewport Overpass query: a bake like the painted-roads one under "Richer
  roads", streamed through `StreamedPmtiles`, part of a region download, behind a Layers switch.
  Routing already prefers lanes: the on-phone bicycle profile and Valhalla at `use_roads` 0.1
  read the same OSM tags. Two gaps remain. The fastest fallback (`routed-bike`, Google's bike
  alternates) ignores lanes, and the route chooser never says how much of a route has one.
  Valhalla's `trace_attributes`, which `ValhallaRouter` already calls for map matching, returns
  `edge.cycle_lane` (none, shared, dedicated, separated) for each edge. A 2.6 km San Francisco
  trip came back 10% separated path, 52% painted lane, 3% shared lane and 36% plain road. That
  split goes on each bike route card and can color the line; offline, the baked layer gives
  it. Not started.

## Big bets

### Serving our own map tiles

Vela already bakes the whole world's basemap: 448 PMTiles archives, about 93 GB, counted on
the `basemap-tiles` release on 2026-09-25. The app draws from them wherever a downloaded
region covers the view. With nothing downloaded, the online basemap is OpenFreeMap's. Two
things stop Vela streaming its own:

- Seams. Our archives are per region and OpenFreeMap is one planet, so a pan across a
  boundary would swap sources mid-gesture. The fix is one planet-sized archive. A GitHub
  release asset caps at 2 GB and the planet is about 90.
- Release hosting is not a CDN. A map session pulls hundreds of tiles.

The missing piece is hosting: PMTiles on object storage behind a CDN, with a bill and
somebody carrying it. Do this when the project is ready to run infrastructure. With it, the
Microsoft building merge reaches streaming users and the render-time coverage gate
(`runOvlGate`) can be deleted, downloaded and streamed maps share one schema, and Vela stops
depending on OpenFreeMap's donated bandwidth.

### A faster shortest-path search, kept as research

catalinb13 ported the 2025 sorting-barrier single-source shortest-path algorithm (Duan, Mao,
Mao, Shu and Yin) to Kotlin and ran it over the obf region files as a second engine (#695,
2026-10). It is kept on the branch `research/sorting-barrier-sssp`, unmerged, with the author's
measurements in the pull request. Measured here on the Delaware file: a route took 1.0 to 2.8 s
against 67 to 396 ms from the shipped engine, the cached graph held 404 MB of a 512 MB heap
against about 12 MB, and the graph it builds skips turn restrictions and access tags and keeps
rail and ferry lines, so a car was routed along a railway. To become an engine it would need
the search run under the lock, OsmAnd's routing rules applied when the graph is built, and a
memory gate on the file size, and it would still be slower. The interesting part is the
algorithm, and the branch is where to read it.

### Richer roads

Google's street detail without the 3D. Roads at their real width and street names on every
block shipped. What is left:

- Road markings. A developer test draws center lines, lane lines, bike lanes, crosswalks,
  stop lines, turn arrows and medians from OSM tags (`core/data/PaintedRoads`, dial
  `paintedRoads`, a California bake by `scripts/bake-painted-roads.sh`). Open before
  shipping: arrows sized by eye, lane counts where OSM has none, painted islands and gores,
  stop lines at give-way signs, and a bake for every region.
- Lanes and medians in the basemap. The OpenMapTiles schema has no lane count, so width by
  lanes needs a basemap baked with an extended schema (a planetiler profile with `lanes` and
  `divider`). Downloaded regions could get it first. Online needs our own tiles.

### Contributing back to OpenStreetMap

Vela takes its basemap, routing data, addresses, road features and half its places from OSM
and gives nothing back. The API is the easy part: notes are a plain POST with no account, and
editing is OAuth 2.0 with PKCE against the 0.6 API.

The firewall comes first. OSM forbids data derived from Google, and Vela shows Google's
places beside OSM's. No OSM edit may be pre-filled, suggested or autocompleted from anything
that came from Google, and the code has to enforce it:

- The edit path reads only fields that came from the OSM tile, the open places bake, or what
  the user typed.
- A place that carries a Google feature id can open a note and never a tag edit.
- The two paths share no model object.

Nothing starts until the Data Working Group has been written to. They would act if a
Google-derived edit got in, and the firewall has to be agreed before there is code.

The shape follows StreetComplete: bounded questions about something the user is standing in
front of, never a free-form tag editor. In order of safety: a note anywhere; "is this still
here" on a place from the bake; hours, phone and website on a place with no Google listing
open; a missing house number. Nothing that moves geometry. A later shape is a one-tap fix
("this place is gone") that a Vela-side service verifies against the business's own website
and files under OSM's automated-edit guidelines.

Every changeset carries `created_by=Vela <version>` and an editable comment, uses the app's
own OAuth client, and can be undone. Testing runs against `master.apis.dev.openstreetmap.org`.
Notes alone could ship first.

### A Google Play listing

Not the route for Android Auto for now. It would also reach people who never install an APK
by hand.

The shape that works is a compile-time `play` flavor with the Google extractor left out of
the APK. What remains is a complete OpenStreetMap app: routing, open places, offline packs,
the geocoder, speed limits, the basemap, transit, road features and cameras. It loses place
pages and traffic, and the listing describes that app.

Enabling the Google half after review breaks Play policy, which is enforced on the developer
account. So there are two distributions: the full app on GitHub, Obtainium and F-Droid, and
the Play build with a link to the project site. An in-app APK downloader is not allowed.

Work, roughly in order:

- A flavor with the Google extractor, the hidden pages and the place-page surfaces compiled
  out, and search and place paths falling back to the offline stack.
- `REQUEST_INSTALL_PACKAGES` and the in-app updater removed from that flavor.
- The Data Safety form, a privacy policy URL, a content rating, and the background location
  declaration with its demo video.
- Package id. Play App Signing re-signs, so a Play install and a GitHub install cannot
  replace each other. Choose one id or two before the first upload. It cannot change later.
- Listing copy and screenshots that never imply a Google affiliation.

### Opt-in telemetry

Diagnostics and trip recording are local, opt-in and have no upload. What is left is Vela's
own traffic data: speed and route traces from opted-in users. This departs from "no
telemetry, no backend", so:

- Opt-in only, with a clear consent screen, an easy off and "delete my data".
- No account. A pseudonymous device token at most. Trim the first and last 100 m or so of
  each trace and send speed and heading along road segments.
- It needs the first Vela backend or a privacy-preserving collector, self-hostable.
- [`PRIVACY.md`](PRIVACY.md) changes in the same commit.

### Vela's own record of what is still open

The long game for place data, starting in the USA. Overture adds places and almost never
removes one. The bake removes what Foursquare, OpenStreetMap and Wikidata mark closed (SPEC
5.2), but the Foursquare copy readable without an account stops at February 2025.

What is missing is one dated fact per place: a public record showed it open, or closed, on a
date. So the project is a ledger keyed by the ids the bake already carries, fed by public
registers, and read by the bake as confirm or close. Its first version adds no places.

US permit and commerce data, surveyed 2026-10-06. There is no national collection of business
licenses. About 100 of roughly 19,500 municipalities publish a live feed, covering about a
tenth of the population. In the order worth building:

1. National sector registers, all anonymous bulk downloads: FDIC bank branches (78,061 offices
   with coordinates and dated closings), USDA SNAP retailers (250,628 stores with coordinates
   and authorization dates), CMS hospitals, NCES public schools, NPPES health providers, the
   IRS nonprofit file. Full US coverage, a few percent of all places each.
2. State alcohol and food licenses. California and five other states publish daily lists
   with status and dates, and one more a weekly restaurant and hotel list. Over 40% of the
   population.
3. Health inspections, about a fifth of the population, with trade names and coordinates.
4. Big-city license feeds (New York City, Los Angeles, Chicago, San Francisco, the District
   of Columbia and about twenty more), one adapter each.

Licenses can confirm or close a place and cannot supply places: of the District of
Columbia's 76,331 active licenses, 45% are housing rentals and 24% carry a trade name. A
record is matched by address plus a loose name to a place the bake already has. An active
match counts as seen alive. A removal needs an explicit closed status with a recent date and
a second signal, since an expired license is usually late paperwork.

City layers often state no license, so derive closure facts from them and never republish
the rows.

Open questions: whether Overture's BrightQuery rows carry a status or a last-seen date;
whether to take Foursquare's current releases, which need an account and carry a logo clause;
and how well one city's license feed matches the bake.

First step: FDIC and SNAP as two adapters in the places bake, confirm and close only,
measured on the District of Columbia and Sacramento. National registers outside the USA
(France's Sirene, the UK Food Standards Agency's list) come after the US shape is proven.

The places bake has the hook: an id in `almanac_backed` counts as a second source, so a
register that saw a place open keeps a single-supplier row (SPEC 5.2). Nothing fills it yet.

### Vela traffic layer

Depends on the telemetry above. Opted-in traces become per-segment speed against free flow,
then a traffic overlay and ETAs that need no Google. It starts as a supplement to Google's
traffic and replaces it where coverage is good.

## Architecture work

- Finish carving the large files. `NavCamera` out of `VelaMapView`: the follow ticker, the
  puck overlay and the padding and zoom eases as one class with one `frame()` entry point.
  `SearchController`: query, suggestions, results, the three pickers and their gates as one
  tested state machine. The camera piece has to be judged on a drive.
- Rules in prose become rules in code. A SPEC paragraph that describes a trap gets a unit
  test, a lint rule, or a type that makes the wrong state impossible, when someone touches it.
- A router with an owner. Turn-by-turn depends on the FOSSGIS community servers with no
  agreement, and the only fallback is the on-phone router. A self-hosted router asked first,
  with FOSSGIS as the fallback, removes that single point of failure. The engine to host is
  Valhalla (decided 2026-10-03): it serves car, bike and foot, the map matching the drive
  route uses, and the avoid options FOSSGIS OSRM refuses. Hardware and cost are under Less to
  Google, Replacing each piece. It would be the first server Vela runs, so `PRIVACY.md` changes the day it ships and request logging stays
  off. A free tier can be reclaimed, and someone has to update the tiles.

### If GitHub goes away

GitHub is the right home today: free unlimited Actions for a public repository, releases that
served 74 TB of region files at no cost, the Obtainium and F-Droid audience, and a record of
keeping projects that toe a line. It is also one account that can be closed. What that would
break, measured 2026-10-11, worst first.

- Installed apps. Builds before `VelaLinks` carry `api.github.com` and
  `raw.githubusercontent.com` as literals, and no push can reach them. Builds from 2026-10-12
  on read the settings file from the website's copy when GitHub does not answer, so a signed
  `links` push there moves them. The updater reads GitHub's release JSON; Forgejo's has the
  same fields, GitLab's does not.
- The data releases: 56,470 files, 369 GB, about 18 TB served a month. No git host replaces
  that (GitLab's free storage is 10 GB). An object store with free egress (Cloudflare R2, about
  six dollars a month at this size) does. Every manifest embeds absolute `github.com` asset
  URLs, so a move is a manifest rewrite or an app-side rebase onto the `releases` link. The
  93 GB basemap and 82 GB building bakes need big-disk runners to regenerate.
- The channels that pin a URL: Obtainium points at the repository, F-Droid clients at the
  Pages address. The F-Droid key is local, so the fingerprint survives; every user would add
  the new address by hand. The APK is 116 MB, over Cloudflare Pages' 25 MB file limit, so a
  mirror of the F-Droid repository lives on R2, not Pages.
- CI: 29 workflows, hourly to weekly crons, at least 55 runner hours a month, ten secrets (all
  regenerable or kept locally), the `gh` CLI in 41 scripts and workflows, artifact, Pages,
  CodeQL and Scorecard actions. GitLab's free tier is 400 minutes a month. Forgejo Actions runs
  the same YAML nearly unchanged on a self-hosted runner; GitLab means rewriting it.
- Fonts on Pages fail softly: the app probes the host and falls back to OpenFreeMap's Noto
  glyphs. The website is on velamaps.org already; the docs would redirect there.
- Issues, pull requests, discussions, every `#123` in commits and docs, the Weblate project,
  issue triage, download stats and the dashboard. Forgejo's importer keeps issue numbers.

Not touched: the three signing keys (local only), velamaps.org, OpenFreeMap, the Piper voices
(another account's releases), the donation page.

Insurance, cheapest first. The first is built (2026-10-12: the site workflow publishes
`calibration.json` and its signature to velamaps.org, and `CalibrationStore` reads that copy
after GitHub's); the rest are not:

1. A second settings-file address off GitHub (velamaps.org), published by the same workflow
   as the site, so a closed account becomes one signed `links` push. Built. Not yet seen: an
   app reading the copy with GitHub blocked.
2. The F-Droid repository mirrored on R2 behind a velamaps.org address, listed in the index as
   a mirror so clients fail over by themselves, and in the README.
3. Manifest asset URLs rebased app-side onto the `releases` link, so a storage move is a push,
   not a rebake.
4. A weekly export of issues and pull requests to R2.
5. A GitLab pull mirror of the git history.

## Not planned

Asked for, possible, and not being built. Each says what it would take.

- An arrival time fitted to the driver's own pace (under the limit, or 5 or 10 over). Vela's
  times are Google's: one figure for the route and colored congestion stretches, with no speed
  per road, and Vela knows the limit only of the road the car is on. A driver's pace matters
  only where traffic is free, so a flat percentage is wrong in traffic, and the two-minute
  re-check pulls the time back to Google's. It becomes possible when Vela computes its own
  route times (Less to Google, routes computed on the phone).
- Android 7. The minimum is Android 8.0 (`minSdk` 26). No library is in the way: of the 85 in
  the build the highest minimum is Android 7.0 (`androidx.webkit`), Cronet needs 6.0 and
  sherpa-onnx 5.0. The app's own code is: `java.time` in 14 files (it needs the build's
  back-port switched on), notification channels, the foreground service start, picture in
  picture, pinned shortcuts, audio focus and vibration calls with no version check, and a
  launcher icon that exists only in the Android 8 form. After that come a lint pass at the lower
  minimum, an Android 7 emulator in the smoke test, and a look at how Google's pages render in a
  WebView that old.

## Not going to happen

These need a Google login or a Vela server, and the project's promise is that neither exists.

- Contributing reviews, photos or map edits to Google. Needs a Google account.
- Live location sharing and shared ETAs. Needs a rendezvous server.
- Location history or a timeline. An anti-goal.
- Live "busier than usual" popular times. Google strips the live histogram from every
  anonymous request. The typical-week bars are all that is available.
- A shared log linking Google listings to open place ids (declined 2026-09-18). It saves one
  request on a first tap, and the place is fetched anyway for its rating, hours and photos.
  It costs a backend, and a contribution channel that shows which places a user tapped.
