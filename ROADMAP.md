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
4. Check the car map gestures (pan, pinch, fling) on a head unit. The Desktop Head Unit takes
   taps only.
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

- `car/live-map-2`: the car screen's map drawn live by MapLibre at up to 60 frames a second,
  with the still-picture map as a fallback; the phone shows the next turn in place of its map
  while a car screen is up; the car map follows "Road behind you".
- `feat/light-in-bubble-2`: the blue street bubble at the next turn shows the light or stop sign
  the turn is at.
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
- A Takeout CSV import runs in the view model's scope and saves as it goes, with no Cancel and
  no foreground service, so a 2,000-row file is a quarter hour the process must survive. Run it
  through `downloadLaunch` with a Cancel on the status card.
- The blind-travel hold short of a turn (#745) holds the arrow, but the engine still advances
  the step and says the turn line from the held point once the reckoned speed is over 6 m/s.
- A stop whose pin finds no mark on the route shows no time or distance on the drive bar (SPEC
  4.4, `nextStop`).
- On a trip with stops, Android Auto and the notification show the step after the stop while the
  phone's turn card shows the stop (`stopFirst`).
- A trip with stops gets no avoiding route without Google or a downloaded region (#878).
- Offline, a downloaded region beside the mounted one draws blank (#902).
- The on-phone router's ferry legs are not phrased "Take the ferry" (#824).
- The drive's `location:` note (#818, `SettingsDump.location`) comes out empty in recent trip
  exports. It should list the providers that are on and GrapheneOS's location choices.
- Pin addresses: house-number tiles baked in CI and served as static files, asked before
  Nominatim, and OpenStreetMap's `addr:interpolation` lines in the place packs (the bake drops
  them today), asked before the two-house estimate (SPEC 3.1).
- The car map does not follow a map look change while connected; the look loaded with the
  surface stays until the next size change. Offline with a look that was never cached, the
  car gets no style at all, where the phone falls back to the bundled one. A session that
  started offline never picks up the patched style until the process restarts.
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
- The neural voice's phonemizer. espeak, in front of the Piper model, misreads text that is
  not prose: "5:49 PM" came out as "five foot nine". `SpeechText` works around it case by
  case. The fix is a model that normalizes its own input and is fast enough on a Pixel 4a.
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

In the code behind an adb-only switch, so no one sees it. Each says what it waits on.

- The Android Auto readiness check: Settings > Android Auto, which lists the Android Auto
  replacements from the remote `carApps` list (Gearslip, suggested, then AARE, Graphene Auto
  and myCar by default, each with its own line) on every phone and King Installer on a stock one, and a one-time card on the map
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
    to the page.

### Built, not yet checked on a drive

Each of these passed its unit tests and has not been seen or heard where it matters. Take one
off the list when it has been.

- Directions and the voice name an Interstate or a named freeway by its number (SPEC 10.2, Drive
  chrome, `signedByNumber`, dial `stepsByNumber`): unit tests, the tile census and the replay
  study. Not yet heard on a drive: check that the car screen and the turn card agree with the
  voice on a freeway merge, and that a US route through a town keeps its street name.

- A recorded drive keeps what the turn cards showed (`C` lines), each step's lanes, lights, stop
  signs and side, the light updates (`MU`), and the screen and view notes (SPEC 4.10): unit tests
  and the desk replay of a made-up drive. Not yet recorded on a phone or with a car screen up;
  check that a drive writes about one card line per distance band and step, none per frame, and
  that a release build shows no stall when the card changes.
- Gyro playback (`gyroTrace`, `gyroTraceAt`, MockDrive given a trip file, SPEC 4.10): unit tests
  for the trace reader and the yaw-source switch, and MockDrive compiles. Not yet run on a phone:
  check that the arrow turns with the trace on a desk and that the trace's turns land on the
  route's corners.
- A drive on Google's own short step list (the open router down, no region) says each step at its
  own point, between a start and an arrival (SPEC 3.4, `placeAtPoints`):
  unit tests on a synthetic Sacramento freeway reply, and the step points read off saved replies.
  Not yet heard on a drive; check with `openRouterOff` set that an exit is said at its gore and
  the last turn before the destination where it is.
- A stretch's match whose road pieces came back late keeps its own forks, exits and signs, and the
  tiles only name its plain turns (SPEC 4.2, Steps for a stretch, `matchKeepsSteps`): unit tests.
  Not yet seen on a drive; the trip file's `unchecked=` count in `RD` marks a route that had one.
- A stretch named from the tiles says Google's keep where one freeway hands over to another with no
  link road in the map (SPEC 4.2, LineNamer, `tileGoogleKeeps`): unit tests on a Davis fixture
  split, and the tile census. Not yet heard on a drive.
- A keep or slight turn in Google's own steps onto another road, where the line hardly bends, needs
  a step too: one the open route lacks gets a stretch, and one the route still lacks is counted
  in `gUnsaid` (SPEC 4.2, Stretches, `googleKeepSteps`): unit tests on a Davis fixture split.
  Not yet seen on a drive or in a shared trip.
- A leg after a stop departs on the road Google's line leaves on when the open router put the stop
  on the cross street or at the corner (SPEC 4.1, Trips with stops; dial `stopDepartOnLine`,
  `RouteGeometry.foldVia`): unit tests, and the captured trip rebuilt on a desk. Not yet seen on
  a drive: check the road pill past such a stop.
- A matched turn right after a U-turn Google's line does not make takes the line's side, and
  `StepFit` gives an unnamed turn on a corner the other way the line's side instead of dropping
  it (SPEC 4.2, Stitch and Steps on the line; dials `uturnSpurM`, `fitFlipDeg`): unit tests, a
  captured Davis line built on a desk from the matcher's saved answer, and the desk replay of the
  recorded drives (no change). Not yet heard with the matcher answering on a phone: listen for a
  left off a divided road whose cross street the map joins to the far side said as a left.
- An exit or turn in Google's own steps that the open route has no step for gets a stretch of its
  own on a hybrid route, so it is said (SPEC 4.2, Stretches, `googleStepsWithout`): unit tests on
  a synthetic exit whose ramp runs beside the freeway to a fork, and the replay study. Not yet
  heard on a drive.
- A drive's far line holds the band the car had on the approach while it slows for traffic before
  a step (SPEC 4.6, Guidance, `FAR_HOLD_M`): unit tests on a Davis fixture slowdown. Not yet
  heard on a drive in traffic.
- A drive's freeway exit says Google's two-mile line after a long stretch and its first line at
  half a mile (SPEC 4.6, Guidance, `earlyLine`, `EXIT_FAR_M`): unit tests on a Davis fixture
  freeway (long and short stretches, a slowdown, an exit after a merge, route swaps), the
  recorded drives replayed, and a simulated Davis to Sacramento airport drive on the emulator
  (both exits said at 2 miles, half a mile and near the gore). Not yet heard on a drive.
- A fork 500 m to 2 km down an exit's ramp that only follows the exit's own sign is folded into
  the exit on a hybrid route where Google's own steps have none near it (SPEC 4.2,
  `foldSignedForks`, `Route.stepPoints`): unit tests. Not yet heard on a drive, and the replay
  study and the recorded drives carry no Google step points, so neither exercises it.
- On a car route a street that bends at a fork and keeps its name is said as a keep where the map
  matcher's junction shows another road going on (SPEC 4.2, The name check, `carSlight`): unit
  tests and the replay study (three keeps back on the stored lines). Not yet heard on a drive.
- A drive with stops follows Google's line leg by leg (SPEC 4.4, Trips with stops on Google's line,
  `StopLegs`), a stop's mark is found near the end of its own leg, and a step past the next stop
  waits for it while the turn card shows the stop (`stopFirst`): unit tests on Davis fixture
  trips with one stop (an out-and-back only the open router makes, and a stop across a divided
  road), and a mock trip on the emulator. Not yet driven: check on a real trip with stops that
  the `RD` line says `GOOGLE_HYBRID` with `stopLegs=`, that the step list reads like Google's,
  that each stop is said before the turn after it, and the turn card at a stop. Android Auto and
  the notification still show the step after the stop.
- Lines keep the order they were asked in while the first waits for the music to duck
  (SPEC 9.1, `FocusLead`): unit tests. Not yet heard on a drive: check with music playing that
  "You've reached <stop>" comes before the turn line said at the stop.
- Light and stop-sign cues that land after a traffic copy of the route, or during a reroute that
  keeps the route, go onto the route being driven (SPEC 4.6, Guidance, `withLightsOf`): unit
  tests. Not yet seen on a drive: a degraded start or a reroute discarded at once, then a turn at
  a light said "At the light".
- A silent step (a straight-on rename) no longer holds back the next step's lines (SPEC 4.6,
  Guidance, `lookPastQuiet`): unit tests on Davis fixture routes (a turn 250 m past a rename, an
  exit with a rename in its last two miles, a start followed by a rename) and the recorded drives
  replayed. Not yet heard on a drive: check a turn just past a change of street name.
- A reroute whose first turn was out of reach is asked again past it when its lights land
  first (SPEC 4.6, `followLate`): unit tests. Not yet seen on a drive: leaving a
  parking lot onto a street with a light.
- A stop that had a mark is not reached by passing near its pin after a reroute that could not
  include it (SPEC 4.4, `markedPins`): unit tests. Not yet seen on a drive.
- A degraded route's fast re-checks count on across its traffic and light copies (SPEC 4.6,
  `degradedRouteRef`): a unit test. Not yet counted on a drive.
- The turn card keeps "Rerouting" through a reroute's cooldown and a failed reroute's retry
  (SPEC 4.6, `retryReroute`): unit tests. Not yet seen on the car screen or the wake screen.
- A drive's start and end clear a failed offline reroute's "No signal" (SPEC 7.1a, No signal
  off the route): a unit test. Not yet seen on a phone.
- A resumed drive names the turn past a rename ahead, and the destination's side when only the
  arrival is ahead (SPEC 4.6, Pause, `resumeStep`): unit tests. Not yet heard on a drive.
- A drive's opener in a voice that reads the street's own script (Russian, Hebrew, Thai, Chinese,
  Japanese) is said at once, and a waiting opener no longer cuts off the first turn's line (SPEC
  9.2, `waitsForLatin`): unit tests. Not yet heard on a phone in those languages.
- A Google route picked from the list, or leading a drive's own answer, is built on its own line
  the way the top route is (SPEC 4.2, `nameRoute`, dial `pickedOnLine`), and a drive on a route
  snapped through points of Google's line goes back to Google's line at a re-check: unit tests on
  a Davis fixture whose snap cuts along a side street. Not yet driven: pick a slower alternate on
  a real trip and check that the `RD` line says `GOOGLE_HYBRID` with `picked` in how it was
  made, and that its turns read like Google's.
- A route started from a car search or nearby result ends at the place's entrance, as the phone's
  does (SPEC 3.4, `DestinationPlaces.rememberPlace` in `RoutePreviewCarScreen`): a unit test for
  the shared remember, and the car screens compile. Not yet seen on the Desktop Head Unit: route
  to a large store from the car's search and check that `VelaDirections` logs Google's line
  ending at the entrance, not the pin.
- The car screen's Go starts from a fresh, good fix with its course (SPEC 4.6, Start away from
  the route, `StartFix`, `LocationProvider.startFix`): unit tests for the pick. Not yet seen on
  the Desktop Head Unit or in a car: start a drive from the car while rolling along the route and
  check that the trip note says "already going the route's way".
- A stops edit during a drive plans again as a reroute does, pinned to the car's course (SPEC
  4.4, `NavSession.setStops`): a unit test that removes the last stop while driving east. Not yet
  driven: remove a stop just past a junction on a two-way road and check that the new route goes
  on, with no "Make a U-turn".
- A reroute through stops sets aside Google's route through them when it turns the car round, and
  marks the open router's route a stand-in when Google was late (SPEC 4.4, dial `stopsTurnRound`):
  unit tests on a Davis fixture with one stop. Not yet driven: miss a turn on a trip with a stop
  and check the `route answers` note and that no reroute says "Make a U-turn" when going on works.
- With the open router silent, Google's top route has its turns named from the tiles and the turn
  bans found earlier apply to it (SPEC 4.1, `googleAlone`, `withKnownBans`, dial
  `lineNamedFallback`): unit tests on the Davis tile fixture. Not yet driven: with
  `debug.vela.tune.openRouterDown` 1 on a test phone, plan a trip and check that the `RD` line
  says `GOOGLE_LINE_NAMED` and that the recheck takes the hybrid once the switch is cleared.
- The other open service's car route (an avoid with Google silent, the way round a farm track) is
  asked from the car's course on a reroute, keeps a stand-in's mark, and gives way to Google's line
  at a re-check (SPEC 4.1, Avoid and Farm tracks): unit tests on a Davis fixture. Not yet driven.
- A reroute's route whose matched stretches went without lane detail is healed by a re-check
  (SPEC 4.5, `Route.lanesShort`, dial `lanesHeal`): unit tests on `RouteHeal`. Not yet driven:
  after a reroute onto a stretch, check for a `recheck upgraded route for lanes` note and the
  lane arrows coming back.
- A freeway exit on a route that follows Google's line the whole way, or on one of the open
  router's other routes, says Google's exit number (SPEC 4.2, `HybridRoute.numberRoute`): unit
  tests on a Davis fixture exit. Not yet heard on a drive.
- A drive resumed after its process died keeps its stops, its saved route's points and its place
  destination (SPEC 4.4, `ResumeStops`): a unit test for the record, and the app compiles. Not yet
  tried on a phone: start a trip with a stop, kill the process with adb, resume, and check that
  the route goes through the stop.
- A drive's lane phrase waits while another ramp leaves the freeway to the same side before the
  step (SPEC 4.6, Guidance, `divergeBefore`): unit tests on a Davis fixture exit with a ramp
  400 m before it. Not yet heard on a drive.
- A traffic signal within 25 m of a railway level crossing on the route is not counted as a light
  before a turn (SPEC 4.6, Guidance, `CROSSING_SIGNAL_M`), and the road-features bake writes a
  signal tagged `traffic_signals=level_crossing` as a crossing: unit tests. Not yet heard on a
  drive, and no region has been baked with the new kind.
- The arrival says "You have arrived" without a side when the car was last seen in the
  destination zone off the line or driving the other way along it (SPEC 4.6,
  `NavState.endOffLine`): unit tests for another aisle of a lot, a U-turn, one GPS jump and a
  corner just before the end. Not yet seen on a drive into a parking lot.
- Settings > Privacy > Google Maps links says that a link Google Maps or the Google app holds
  needs that app's "Open supported links" off first (#614, SPEC 5.6). Seen on the emulator with
  a stand-in app verified for two of the hosts. Not yet seen on a phone with Google Maps
  installed, nor in a Settings app that shows a switch per link.
- On a drive the houses fade out over zoom 16 to 15.5 instead of vanishing at 16, and the
  footprint overlay fades in and out when its gate flips (SPEC 4.7b and 6.4): builds; not yet
  seen on a drive.
- The building-overlay gate (SPEC 6.4, `OverlayGate`) counts its time floor from the end of a
  run, stops a run whose probe waits on a busy render thread, never probes a hidden map or one
  whose render thread owes a frame, asks again only when tiles landed, and on the bare map asks
  about a moving camera's cell at most every 4 s. Release build on the `alyo_phone` emulator,
  following a mock drive in Davis: 2.8 to 2.9 probes a second holding the main thread 171 to 183
  ms a second before, 0.3 and 11 to 13 ms after; Settings opened over the followed map skipped 855
  frames in 20 s before (each probe waited for the hidden map's one frame a second), none after.
  Not yet seen on a 4a, nor after a drive that ended on the car screen.
- The gray cross-street bubbles keep their side of the road as the drive camera zooms (SPEC
  4.9, Street callouts, `XLabelPick`): builds; not yet seen on a drive.
- Creek and river names read level during a drive, and water names draw under the roads and the
  route line (SPEC 6.3, Symbol order): seen on the emulator, the level names in simulated drives
  in Davis and Sacramento on the Vela look, the draw order in a Davis route preview on the Vela
  and Black looks. Not yet seen on a phone or a real drive.
- Where the map draws its layers (SPEC 6.3, Draw order): the route line above every road, bridge and
  building and under every label, the place dots, drawings and transit lines under the route, the
  one-way arrows hidden in a drive, imagery and the traffic layer over the roads, the water names
  over the imagery, exit numbers and a drawing's names and points under the location dot, and the
  car map's water names under its roads. Seen on the emulator in live layer dumps on all five looks
  in browse, a Davis route preview and a simulated drive, and with imagery, traffic and transit on
  (`scripts/map-layer-order.sh --check`). Not yet seen on a phone, a real drive or the car screen.
- A street that curves on its own line and crosses straight on into a new name is a rename on a
  route named from the map tiles, not "Turn left onto" the new name (SPEC 4.2,
  `LineNamer.curveThenRename`): unit tests for every test it is held to, and the tile census
  (no change on the 46 stored lines). Not yet heard on a drive.
- A street that goes from "West" to "East" (or keeps its name) round a bend of under 45
  degrees, with no road going on straight and no fork, says nothing where the open router said
  "Bear slight left onto" it (SPEC 4.2, `RouteGeometry.curveSaid`): unit tests for every test it is held to
  and the replay study. Not yet heard on a drive.
- The gray cross-street bubbles keep their side of the road as the drive camera zooms, and move
  only when the zoom settles at another of three levels (SPEC 4.9, Street callouts,
  `XLabelPick`, `XLabelScale`): unit tests on a synthetic zoom trace; not yet seen on a drive.
- A route named from the map tiles gives an interstate, US or state route its shield and system
  ("I 80", "CA 99"), and Google's compass letter beside it (SPEC 4.2, `tileRef`, `LineNamer`
  calls `headRoute`): unit tests and the tile census. Not yet seen on a drive.
- Closing a place opened from a results list returns the camera to the results' view, and a
  result pin tapped with "Zoom in on a tapped result" off keeps the zoom and pans only as far as
  the sheet needs (#1003, SPEC 5.6, `ResultCamera`): unit tests and a release build. Not yet seen
  on a phone in portrait, beside the landscape side panel, or with a D-pad.
- A search frames the results near the area searched, and a chain's branches in other cities
  stay in the list (#1030, SPEC 5.6, `ResultsFit`): unit tests on Davis, Sacramento, San
  Francisco, DC and Kentucky fixtures. Not yet seen on a phone: check a chain with one branch near
  the view and many far, a city typed by name from another city, and a search over a panned view.
- Satellite: where Esri's imagery ends at 17 or 18, the cover is opaque from half a zoom before
  the base asks for the missing level, so no gray "Map data not yet available" tile shows during
  the fade (#1018, SPEC 6.3, Rasters, `SatDeep.fade`), and the depth is the shallowest at the
  center and corners of a box twice the view, asked again as the zoom passes 16, 17 and 18
  (`SatDeep.shallowest`): unit tests against MapLibre's level rule and on a made-up seam. Not yet
  seen on a phone: zoom in slowly over farmland where Esri ends at 17 or 18, and across a seam
  where it ends at different levels, with Google on and with "Use Vela without Google".
- A result whose Google reply has other text where a gas station has its price (a vacation
  rental's "Sleeps 6") no longer shows it as a fuel price (SPEC 3.2, `fuelPriceOf`): unit tests;
  not yet seen on a phone.
- Road widths matched to Google's (#862, SPEC 6.3), the rest of the check: the route line on a
  residential street, bridges and tunnels, and painted roads (`paintedRoads`) inside a minor
  street. The widths and the frame rate were seen on a Pixel 4a.
- A time turns amber or red only when the traffic also adds 2 or 5 minutes (SPEC 4.2, Traffic
  grade, `TrafficGrade`): the drive bar, the route list's times and words, and the car's time
  left. Unit tests; not yet seen on a phone or a car.
- Traffic on the road being driven follows each re-check (#973, SPEC 4.6): a same-course
  re-check's jams replace the line's ahead of the car; one that goes round reads the road being
  driven from Google's alternate on it (arrival time, colors, and the baseline for an offer), or
  colors only the stretch the two share. A car crawling where the route expected it to move asks
  every 45 s, four times per crawl (`crawling`). In the first 1.5 km ahead of the car a stretch
  holds until two re-checks in a row leave it out, eases a level per re-check, and does not
  clear in the 300 m ahead of a crawling car (`TrafficHold`). Unit and session tests, the hold
  with synthetic answer sequences; a jam that forms mid-drive cannot be staged on the rigs. Not
  yet seen on a drive.
- A drive whose start would say nothing says its first step with the distance on the first fix
  (SPEC 4.6, `openingStepLine`): session tests and a Davis mock drive on the emulator (580 m to the
  first turn). Not yet heard on a rolling start onto a freeway ramp.
- A town turn's last line comes about 9 s before the corner on a drive, 60 m at the least,
  where it came no later than 150 m out (SPEC 4.6, `townNearBand`): unit tests, a replayed
  trip and a Davis mock drive on the emulator. Not yet heard on a drive.
- The end of a freeway connector the open router calls a slight turn onto the signed freeway is a
  merge folded into the exit (SPEC 4.2, `joinReclass`): unit tests, and no change on the captured
  lines. Not yet driven through such a connector.
- London's Underground, DLR, tram and cable car lines in TfL's colors on departure boards, a run's
  stop list and the planner's trips, where the feed has none (#1025, SPEC 8, `LineColors`): unit
  tests, matched on the fields of live Transitous replies for Oxford Circus, Stratford, East
  Croydon and Greenwich Peninsula. Not yet seen on a phone.
- A store chain's name search asks for the other branches around you when Google focuses one
  outside the area searched, and lists them nearest first (SPEC 3.2, Other locations of a
  business; #1030): unit tests; not yet seen on a phone with a far focus.
- "Open now on by default" (#1027, SPEC 5.6): a search for a kind of place is asked with "open now"
  and the list opens with the chip on, a name, a town or an address is left alone, and the plain
  search runs with a toast when nothing is open. Unit tests for which searches count; builds. Not
  yet seen on a phone.
- "Only when it saves at least" under "Take faster routes automatically" (#1029, SPEC 4.6,
  Rechecks and faster routes): an unanswered offer that saves less is dismissed at zero. Unit
  tests only. Not yet seen in Settings on a phone or on a drive with an offer.
- A left into a parking lot or driveway through a median's turn pocket, said as one "Turn left"
  instead of "Turn slight left" and "Turn left" (`RouteGeometry.foldTurnLanes`): unit tests
  only. Not yet heard on a drive.
- A link or share that lands Vela in another app's task is handed to Vela's own
  (`MainActivity.handOffToOwnTask`, SPEC 5.6): builds. Not tried: adb cannot start an activity for a
  result, which is how such an app (Stayfree, Locus Map) starts it. A place-id link (`cid=`)
  opening its place was checked on the emulator, from a link, an embed with `ll=`, and Vela's own
  share text.
- An exit signed on its lane and again on the ramp past it, said once (`foldRepeatedExits`, SPEC
  4.2): unit-tested, and a captured line through such an exit replayed at the desk gives one exit
  step and every turn said. Not heard on a drive.
- A complete route number in the current-road pill on a narrow car map (SPEC 10.6): still to
  check on a physical head unit.
- The gray route ending at the car arrow (SPEC 10.6): check a long segment and the return pass
  on a road driven twice on a physical head unit.
- A town turn 200 m or more after another has its own line with its distance instead of a "then"
  on the turn before it, a line that is both the far and the near one keeps its distance, 800 to
  1,150 feet is said in feet, and a destination 5 m or more off the line has a side (SPEC 4.6,
  Guidance): unit tests and a recorded drive replayed. Not yet heard on a drive.
- The zoom gestures and the fling (`MapZoomGestures`) during a drive: a pinch or a one-finger zoom,
  and its fling, should keep the follow and set the drive's zoom, and a pan's fling should follow
  the pan that let go of the car. Checked on the browse map only.
- "Lights and stop signs in directions" on by default, and no stop sign named for a turn into a
  parking lot or between its aisles, nor a sign with no known road past the corner (SPEC 4.6,
  Guidance): unit tests only. Not yet heard on a drive into a lot with a sign by its entrance.
- The road-name pill after a road changes its name partway along a step that a stretch covers
  (SPEC 4.1, `HybridRoute.stitch`, `withCarried`): stitch tests only. Not yet seen on a drive, and
  the tiles' rename there was not replayed from the drive's file.
- The turn bubble beside a light, stop sign or camera on the corner moves 32 dp on screen
  instead of 20 m along the street (SPEC 4.9, Street callouts): seen on an emulator at a stop
  sign at stop zoom. Not yet seen at a light on a drive, zoomed in while stopped.
- A Persian Piper voice, Ganji Adabi (#996, SPEC 9.4): downloaded and loaded on an emulator (909
  ms), and the Persian test line rendered as 6.3 s of audio in under a second. espeak 1.52's
  Persian reads Persian digits ("۴۰۰ متر", exit "۱۲") and reads a decimal distance ("۱٫۲") with
  "virgul". Not yet heard by a native speaker, or on a drive.
- Three more of Google's lines (SPEC 4.6, Guidance and Pause): a fork said "Keep left", never
  "Keep slight left"; no lane phrase at a fork most lanes take; and a drive started at a
  standstill opens "Head northeast on ..." with no "Starting navigation", then says "Continue on
  ... for ..." 100 to 300 m along when the first turn is at least 1.2 km off. Unit tests only;
  not yet heard on a drive.
- A turn said as a "then" gets its own line only when it ends before the corner (SPEC 4.6,
  Guidance): unit tests; not yet heard on a drive.
- A paused drive that resumes past turns made during the pause starts from where the car is and
  says the turn ahead (SPEC 4.6, Pause): a session test; not yet driven.
- The car card's location service (#1099, SPEC 10.6, `NavServiceMode`): with a car up and no
  drive, `NavigationService` holds a "Connected to your car" card so the car map keeps its fixes
  with the phone locked, and the card turns into the drive's and back. Unit tests on the card's
  modes, and the Desktop Head Unit on a Pixel 4a (Android 14) with a mock `gps` provider: one
  notification throughout (car card, drive card from a phone start, back on End on the car, on an
  arrival and on Done), gone on disconnect, and the service started with location both with the
  phone in hand and with it locked when the car session started. Google's Android Auto passes its
  own location access to Vela, so the head unit cannot show the bug itself. Not yet checked under
  AARE or Gearslip with the phone locked, or on Android 10.
- Miles and kilometers on the car go as units that always show the tenth, so a turn a quarter
  mile off reads "0.3 mi", not "0 mi" (#1091, SPEC 10.6): unit tests. Not yet seen on a car or
  the Desktop Head Unit.
- A re-check's heal or stand-in replacement waits while its line leaves the route being driven
  inside the swap horizon, and asks again past the parting (SPEC 4.6, Near a turn,
  `RouteHeal.partsNear`): unit and session tests on synthetic roundabout geometry. The drive
  replay plays recorded swaps back and cannot replay a re-check. Not yet seen on a drive.
- A route swapped in by a re-check or a faster route keeps what was said for the turn ahead and
  its "then", skips the turns the car has made, keeps a stop's announcement, and one fix says one
  line for a turn (SPEC 4.6, `NavEngine.carrySaid`): unit and session tests. Not yet heard on a
  drive.
- The time left is graded by the trip still ahead, on the phone and the car (SPEC 4.2, Traffic
  grade, `TripTraffic`): a fresh same-course re-check's figures, else the route's scaled to what
  is left and light with no stretch ahead. Unit and session tests; builds. Not yet seen on a
  drive or the car.

- A match whose road pieces came back late takes the tiles' street names and marks the route
  short of names, so a re-check renames it (SPEC 4.2, `StretchNamer`). A stand-in waits for
  Google's route to stop turning the car round instead of offering it as faster (SPEC 4.6,
  Rechecks). Unit and session tests only: not yet seen on a drive that starts as the phone
  leaves Wi-Fi.
- On a drive, no lane line for a turn made from the one lane at its own edge (SPEC 4.6): unit
  tests and a mock drive on a 4a; not yet heard on a drive.
- Lane arrows when no lane has an arrow the way of the turn: the lane the data marks for it
  draws the turn's arrow, lit, on the card and the car (SPEC 10.2, `laneArrows`). Unit tests and
  the car's lane bitmap drawn through the app's code; not yet seen on a drive.
- An exit or fork followed less than 500 m on by a fork to the same side names and lights only
  the lanes that lead to that fork's lanes (SPEC 4.6, `RouteGeometry.lanesToNextFork`): "Use
  the right lane to take exit 10" where the right two lanes leave and the ramp forks right. Unit
  tests on synthetic routes and the captured-line study; not yet heard or seen on a drive.
- Stop signs on the far side of a junction are not drawn (SPEC 4.9, `stopsNotFarSide`): the sign
  for the street a route turns onto and for oncoming traffic. Unit tests on a Davis fixture only.

- The route line curves through junction corners (SPEC 4.8, `roundCorners`), the turn arrows and
  the corner hold on it: on a Davis fixture mock drive on a 4a the two left turns drew as curves
  and the arrow went round them. Not yet seen on a real drive: the puck through a tight turn, a
  corner hold on the curve, and a jog across a median.

- Toll prices from the toll file (#954, from #965; SPEC 4.3): on the API 26 emulator a Vaughan to
  Markham drive showed "Toll about $8.94 + $5.30 fee" and "$10.00 + $5.30 fee" on its two 407
  routes (the overnight band, so one price each). Not yet seen: a range at rush hour, the
  transponder switch on a phone, a run of `tolls.yml` on GitHub (the `tolls` release does not
  exist until its first run) and whether 407etr.com answers a GitHub runner. The price uses the
  time now, not a Depart at time. More roads go in as entries in `tools/tolls/roads.json` with a
  source. The A-25 and A-30 bridges are in it as `crossing` roads with written periods: not yet
  seen on a phone, and the A-30's period ends 2027-01-31, the A-25's 2027-05-31.

- "Warn before a route with tolls" (#909, `TollWarning`, SPEC 4.3), off by default. Seen on an
  emulator with the Google-style chooser on a Delaware to Baltimore drive: the question, "Avoid
  tolls this trip" re-planning without tolls with the chip on and `avoid_tolls` unwritten, the
  next trip opening on the saved choice, the one-tap Start asking and Continue starting, and a
  drive killed and resumed keeping the no-toll route. Not yet seen: the classic chooser, a phone,
  a priced toll (A-25/A-30), "Don't ask again", a link set to start a drive, D-pad focus in the
  dialog, and whether Google marks London's Congestion Charge zone as a toll. Google's own toll
  note (`summary[9]`) is checked by the live health probe on a Delaware to Baltimore trip.

- Louder and Loudest for a voice from the phone's engine (`SystemVoiceBoost`, a
  `LoudnessEnhancer` on Vela's audio session, issue #979; SPEC 9.1): the step-to-gain mapping is
  unit-tested only. Not yet heard on a phone with Google TTS or Samsung TTS, through Bluetooth,
  or in Android Auto. Listen at Normal and Loudest with Test voice; a phone that keeps the same
  level at both has an engine that ignores the session or no enhancer (logcat `VelaDirections`,
  "voice: no loudness enhancer"). Check that a loud engine at Loudest does not sound squashed.

- Muting drops a line still waiting out its 350 ms focus lead (`FocusLead`, `FocusLeadTest`),
  and a replay that jumps ahead gives the voice the speaker button's mode after its run-up,
  with only the newest replay doing so (`NavController.runUpGen`). Not yet heard on a phone:
  with music playing, mute the moment a prompt is asked; seek a replay, change the mode during
  the run-up, and check the voice afterward. Not tried in a car either.

- The settle back onto the car at a stop and the pull-away fix taken at once (SPEC 4.7):
  measured on a mock turn from a stop on a 4a. A real drive's nav trace would show how far a
  car's own stops overshoot with the accelerometer helping.

- A paused drive that stays paused (route work in flight canceled, auto-resume only going the
  route's way), the "Continue on" opener for a start while already rolling, a drive off its route
  drawn where the car is, and straight-on-where-the-route-turns counted as off route two fixes
  past the corner (SPEC 4.6, Pause, Progress and off route): session and engine tests, and a mock
  drive past a corner on a Pixel 4a. Not yet seen on a drive.

- Turns placed on the line's corners (`StepFit`; SPEC 4.2, Steps on the line): not yet heard on
  an arrival through a parking lot, or on a ramp's bare turn now said onto its road.

- The corner hold (`RouteCorners`; SPEC 4.7): checked with mock fixes on a Pixel 4a (straight
  past a left turn, and the turn with no gyroscope signal) and with an injected yaw on the API
  26 emulator. Not yet on a drive: a turn taken slowly, a corner the car cuts, and a phone in a
  loose mount, with the nav trace on (`hold=` in logcat says which corner held the arrow).

- A paused drive drawn by the free-drive follow (SPEC 4.6, Pause): checked with mock fixes on a
  Pixel 4a (pause at 11 m/s, resume, End while paused). Not yet on a drive off the route, where a
  pause is used.

- "Save where I park" (`AutoParking`, `ParkWatch`; SPEC, Parking): the rules are unit-tested and
  the leave-at-the-destination path was checked on a Pixel 4a with a mock drive. The Bluetooth
  option's permission prompts and its save path (through the adb test hook, with Vela not
  running: the system's last fix, a new fix, and nothing with location all the time refused) were
  checked on the 4a; that the first answer is the only save (`SaveOnce`), and that a stop seen
  before Vela went away is forgotten, are unit-tested only. Not yet tried: walking off for real
  (steps), an Android Auto disconnect, a real car's Bluetooth (which class its unit reports), and
  how often a stop that is not parking gets saved.

- The 30 fps map on a hot phone (`HeatCap`, issue #795): on a Pixel 4a with the thermal status
  forced to severe, a demo drive went from 59 to 29 fps and back when it was reset. Not yet seen
  on a phone that is hot for real, or whether the voice lines then render in time: read the
  `voice: waited` notes after a `map: capped` note in a shared trip.

- The no-route dot snapped to the road (`RoadSnap`, issue #803): on a Pixel 4a, a mock drive with
  every fix 18 m off the road put the dot on the road for 203 of 250 fixes and let go at turns
  and ramps. Not yet seen with a real weak GPS, on a divided road, or on a head unit.

- "Turn the map as you drive" (`TurnWithTravel`, issue #905): on a Pixel 4a with mock fixes at
  10 m/s and no route, off kept the map north-up the whole way and on turned it to the course,
  as before. Not yet seen on a drive or in the car.

- Hiding a list on the map ("Show on map" in the list editor, `PlaceList.onMap`, issue #988;
  SPEC 5.7): which pins and shapes draw is unit-tested (`ListsOnMapTest`). On a Pixel 4a a list
  switched off lost its pin, the lists sheet tagged it "Hidden on map", and switched on again it
  came back. Not yet checked: a list's lines, opening a hidden list, a place also in a list that
  is on, the switch through an export and import, and D-pad reaching it.

- The open places bake keeps one row for a business Overture lists at several points under one
  name, street address and postcode (#742), and drops a row only BrightQuery, Microsoft or
  Foursquare supplies unless OSM, a chain locator or an OSM landmark backs it (#914). Measured
  in local bakes of the Delaware and Davis-Sacramento boxes (SPEC 5.2): 40% of the rows inside
  Delaware go. Hospitals, emergency rooms, fuel, pharmacies and other civic kinds are exempt.
  Not yet in a published archive or looked at on a phone. The corrections list
  (`tools/places-corrections.csv`) is empty.

- The location dot holds still through a pinch (`browseDot`, `ME_SRC` at z22): on a Pixel 4a with
  the simulated location in Davis, a recorded pinch sweep from z15 to z20 had the dot leave its
  spot and come back eight times before (up to 44 px) and not once after. Not yet seen while
  walking or driving, where the dot is drawn at the eased camera and the hand-over fades in.

- A turn Google takes that OpenStreetMap bans (`TurnBans`, issue #947): on a Pixel 4a, the
  reporter's trip found the banned left, both routers went round, and the planned route took the
  legal way (+778 m); with `turnBanSpliceMaxM 0` the turn was kept and the turn card showed the
  warning. The reroute that replaces a remembered ban is unit-tested only. Not yet seen on a
  drive, and how often a ban in OpenStreetMap is stale is not measured: read `bans=` in
  `Route.made` on shared trips.

- Round trips (issue #929): "Back to start" in the Stops sheet, and a trip from your location
  back to it ending at a fixed "Starting point". `NavEngineRoundTripTest` parks a car at the
  start of 400 m to 2 km loops, with the fix on the road back too, and drives round: no arrival
  until the end, every turn in order. On a Pixel 4a in Davis, Back to start built the trip and
  hid itself, and a demo drive (8 km) did not arrive as it set off, said "You've reached" at the
  stop and arrived at "Starting point". Not yet seen: a pinned round-trip shortcut, and a drive.

- The card and buzz at each stop reached (issue #955, `NavSession.onStopReached`): a unit test
  drives a session past two stops and a silent via and gets one call per stop, and a demo drive
  on a Pixel 4a in Davis showed "You've reached" with the stop under the turn card as the voice
  said it. Not yet felt: the buzz with Vibrate on turns on, and a real drive.

- The drive on the lock screen (`LockScreenNav`, issue #896): on Android 14 and 8.0 emulators
  with a PIN, a running drive showed over the locked phone after the power button, Get a voice
  asked for the PIN first and Back returned to the drive, and pausing put the lock screen back.
  With a swipe lock, ending the drive and the switch off did too. Wake for turns: on the Pixel
  4a's demo drive in Davis the screen lit about 180 m before a right turn and went dark 40 s
  later at a 30 s screen timeout; the glance screen showed the turn, and a tap or a power press
  brought back the map. Not yet on a phone in a car.
- FreeFused, the fused position guidance steers by (`PositionFilter`): on a 15-minute freeway drive it
  stayed within 0.6 m of the GPS fix (median, 4.2 m at most) and refused no fix. Not yet seen on
  a real drive: a stop, and a reflection at a red light between tall buildings. Those were
  checked on desk replays of three recorded drives and the 4a canyon mock drive only.
- The dot on foot (`DotFix`): steps from the accelerometer move it between fixes, and Wi-Fi
  and cell fixes fill in when the GPS is weak. Unit-tested (synthetic walks, a car's
  vibration, a walk indoors on Wi-Fi), and a mock GPS walk on the 4a kept the dot within 0.5 m
  of every fix, where the old smoothing trailed by about 9 m. Sitting indoors on a phone it held
  within 0.2 m of the GPS, moving 2 cm a fix. Keeping the dot through a gap is checked on a desk
  replay of a recorded location test only. Not yet on a real walk: the step detector, the learned
  step length and the compass offset need a phone in a hand.
- The car screen's feed through the same filter (`GuidanceFix`): checked on the Desktop Head
  Unit with the phone app open and closed. Not yet in a car.
- A drive on the open router's line after a reroute returns to Google's line at the next
  re-check that does not turn the car round: seen on a mock drive on the 4a. Not yet on a real
  reroute.
- A place's address takes Google's when it has a house number and the first fill did not:
  unit-tested. The race between the two fills was not reproduced on the 4a.

- Unnamed car parks show their P under the open places layer and Google's dots (issue #935,
  `vela-osm-parking`): seen on the 4a at the reporter's lot; frame rate measured in Shinjuku.
  Not looked at in a city with many unnamed lots at z15 to z16, where clutter would show.
- Temporarily closed places (issue #930): the "Reopen this place" entry in a place's edit menu
  marks the closure when Google sends no status text. Checked on the 4a against open San
  Francisco listings (no kind 3) and a permanently closed Davis one (kind 3). No temporarily
  closed listing was at hand to see its sheet.
- A phone's own text-to-speech engine (issues #949, #944): its prompts are labeled navigation
  guidance, and it keeps the voice picked in its own settings when that voice speaks the
  directions' language. Neither test phone nor the emulator has a system engine, so neither has
  been heard yet: check with `adb shell dumpsys audio` (the player's usage) and an engine with
  several voices a language.
- A misheard spoken street searched as the nearby street that sounds like it (issue #798, SPEC
  9.3): on a Pixel 4a with transcripts fed in by `debug.vela.tune.voiceText`, "Sickamore Lain" in
  Davis was searched as Sycamore Lane with Google on and off, and "coffee", a place name and
  "pizza on Sickamore Lain" were left alone. Reading the street names took 93 to 109 ms, 643 ms
  the first time. Not yet tried with real German dictation through Whisper.

- A roundabout is said on its approach and only buzzes at its entry, unless the entry line
  carries the next step: replayed on a recorded drive, the roundabout got its two approach
  lines and none at the entry. Not heard on a drive, nor through roundabouts in a row.
- A fork said as the "then" of the fork 45 m before it is not said again at its own turn
  (`CHAIN_REPEAT_S`): unit-tested at 25 m/s. The trip replay passes no speed, so it cannot show
  this. Not heard on a freeway interchange.
- A reroute whose first step is a ramp, exit or fork the car cannot reach in 5 s asks again past
  it (`PLACED_STEPS`): unit-tested. Not seen on a freeway reroute.
- The line at a ramp, fork or keep names the first route on its sign, and a fork toward the
  road the car is on says "to stay on" it (`repeatWithRoute`, `stayOnForks`): unit-tested and
  replayed on a recorded interchange. Not heard on a drive; "stay on" not seen on a real route.
  A ramp onto the road the car is on is a keep that says "to stay on" it, and so is a keep with
  no sign onto it, on the routers' steps, the tile-named steps and the stitched hybrid
  (`stayOnRamp`, `stayOnKeep`): unit-tested and run over the captured lines. Not seen on a drive.
- The rest of the reroute's turn-round rules: the re-ask 3 s later when every answer turns a
  moving car round where it is, the 3 s wait after a route the car never joined, the held course
  at a stop (kept unless the track turned off it), and the open router out (`openRouterDown`).
  Unit tests and mock drives on the 4a; not seen on a real drive.
- A route that turns round on its own line (a U-turn in the road ahead, or up a side street to
  turn round and come back) ranks as turning round further on (`doublesBack`), and a hybrid's
  U-turn on the open route's street gets its step. Unit-tested and run on a recorded drive's
  router answers at the desk: both of its bad reroutes would have gone on instead, and no other
  reroute in 24 recorded trips changed its pick. Re-driven live on the 4a: the open router's
  side-street loop and Google's two U-turns 660 m on were flagged, and both reroutes took a
  route that goes on. Not yet seen on a drive.
- A route that loops off its road and back (`loopsBack`: a stretch twice the same way, or a
  cluster of short turns that comes back along the road it left) ranks as turning round further
  on, and the open router's route a reroute drove in place of Google's line (Google late, its
  line not named in time, or a loop) is a stand-in the next re-check's Google line replaces at
  once (`Route.standIn`). Unit-tested and run over 196 recorded route blocks at a desk: one
  flagged, the open router's way round a block off a divided highway. Not yet seen on a drive.
- A re-drive (`replayLive`) of a real drive's file on a phone: tried on mock drives on the 4a
  only. A real drive's `N` lines have been replayed through the engine at a desk.

- TalkBack on the turn card (#851, `TurnCardText`): the arrow's description was read from a UI
  dump only, not heard. Still unlike Google: the "Then" tab names the next step (Google shows
  the arrow only), and where Google's card knows more than the step text, Vela shows the text.
- Settings backup file (#951, `SettingsBackup`): export without places and import with the
  restart seen on a Pixel 5, a changed setting and one left at its default both restored. Not
  yet checked: export with places and import on a fresh install (Home, Work, saved routes,
  recents and the custom font coming across).
- Data job fixes: the camera bake asks for CSV and tries again, the maxspeed bake skips a
  region with no tagged roads, a failed velamaps.org deploy no longer stops GitHub Pages, and
  the baseline profile run warns instead of failing when it may not open a pull request. Each
  ran locally against the live servers and files. They are on main and none has run on GitHub
  yet.
- Region downloads retry a request with no answer and take the region from OpenStreetMap
  France's extracts when Geofabrik refuses the runner (SPEC 7.3). Run locally against Geofabrik
  and against a local copy of the mirror's files for Djibouti. Not yet run on GitHub, and not
  known: whether `download.openstreetmap.fr` answers the AWS-hosted runners Geofabrik refuses.
- The car's time left is colored by traffic (#928): seen on a real Android Auto connection on a
  debug build. Not seen on a release build, on the desktop head unit or in heavy traffic.
- Android Automotive 10 and 11 keep Vela in the home screen's map pane (#879): on the
  Automotive 14 emulator the pane, the app list and Home behave as before, with one task, and on
  a 4a links and shares reach the running map and the "maps app" entry follows the "Maps" name.
  Not seen on an Automotive 10 or 11 car, which is what it is for. A share from inside another
  app now lands in Vela's own task; that was not tried by hand.
- A ferry leg on a walk or a ride says "Take the ferry" (#824): seen in the step list on a 4a,
  walk and bike. Not heard on a real crossing. The phrase in the 17 other languages has not been
  read by a native speaker, and the on-device router's ferry legs are not phrased this way.

- A line waits to play until it can play through (`StreamStart`, #795): on a 4a with a
  high-quality voice at normal speed it starts as before. Not tried on a slow phone or at a
  raised voice speed, which is where the mid-line pauses were reported.
- The voice engine's own threads take the worker's priority (#795): a test line under eight
  busy loops on a 4a rendered in 11 to 15 s instead of 25 s. Not heard on a hot phone on a
  drive, and the far prompts (speaking priority, nice 8) were not timed under load.
- A drive with Avoid on and no Google route takes Valhalla's avoiding route (#878): on the 4a
  with Google off, a Davis fixture trip moved off I-80 and the "may still use" note was gone.
  Not driven, and a trip with stops still gets no avoiding route without Google or a region.
- A shared run whose open route piece leaves Google's line by more than 15 m is drawn on
  Google's line (#895): unit test only. The reporter's trip today draws the same before and
  after on a 4a, so whether this was their loop is not known.
- A snapped route to a place ends where Google's line ends instead of at the pin: unit test.
  The one store tried on the 4a has Google's own end 25 m from the pin, so no route there
  changed; not yet seen moving a route.
- Offline, the downloaded region under the view's center is drawn instead of the one the view
  came from (#902): on the 4a, Montenegro then Kosovo downloaded, airplane mode, the center
  moved into Kosovo with Montenegro still in the west of the view, and Kosovo mounted. Not
  tried with regions of one country, and the neighbor beside the mounted region still draws
  blank.
- The phone arrow fitted to screens narrower than 1080 px (#911): builds. Not seen on a small
  screen.
- Takeout pins at 0,0 imported from their link, and a lists import of a saved places file
  pointing to the right import (#920, #921): unit-tested. Not tried with a real Takeout file.
- The free-drive follow turns heading-up only on speed held over 4 s (#905): builds. Not tried
  on a phone or on foot.
- A Google place asked for as the place, so the route ends at its entrance point
  (`DestinationPlaces`): checked live on twelve fixture stores, the built request answering the
  same route as the web client's own form. Not seen on a drive.
- A bare turn just past a ramp start said as a keep, and a lane clause on a ramp not saying the
  side twice: unit-tested, and a recorded loop ramp replayed says "Keep right". Not heard.
- A tiles' exit, ramp or keep on the side the line first moves off the road to (`LineNamer`
  link side): unit-tested with a lane beside the highway and a 270 degree loop, and 10 links on
  the captured lines moved, none against OSRM. Not seen on a drive.
- Arrival short of the last turn only after 10 stopped fixes: unit-tested. Not seen on a drive.
- A bare exit worded "Take the ramp toward" the road after it, and a next step due at once said
  with the turn ("Take the ramp, then keep left"): unit-tested, and a recorded drive
  replayed through the voice went from 30 lines to 27 with none a second apart. Not heard on a
  drive; the replay re-folds the recorded steps rather than a fresh route.
- The speed limit drop warning (#857): the card, the voice, the road-ahead bar's sign, the obf
  route's own limits and the sampled limits on an online route. A trip's notes show it as
  `limit drop:` lines.
- Street names filling in mid-drive (`RouteHeal`). A simulated drive never re-checks, so it
  needs a real one. A trip's notes show it: a route whose totals line says `namingLate` or
  `bare=1`, then `recheck upgraded route for names`.
- A route built past the naming deadline (`StretchNamer.inHand`): tile names where the match was
  late, and a finished match kept. Seen on a phone only with the matcher switched off
  (`debug.vela.tune.noMatch`), never with a late one.
- The nudged route line on a street. It was seen on a phone over a parking-lot stretch, where
  Google's line was already near the middle. The totals line says `nudged=<meters>`.
- The next stop on Android Auto, and the trip's own time beside it. Built, not run on the
  Desktop Head Unit.
- The car's lane guidance switch (`CarLanes`, #866), in the car's settings and Settings >
  Navigation: on the Desktop Head Unit the car's settings list shows all six rows, the two
  switches follow each other, and a demo drive's ramp step in Davis drew its lane strip with the
  switch on and none with it off. Not yet in a car, where Zoom to the next turn meets it.
- Short turn text on Android Auto and the phone's "Then" tab (#851, `NavStrings.cue`). Needs a
  freeway drive with the car screen: the turn card and the "then" strip should show the exit
  number and the route without being cut off.
- The narrow-map turn text on Android Auto (#1090, `ManeuverMapper.NARROW_CUE_DP`): under 600 dp
  the card leads with the street, the sign's destinations or "Parking lot". Unit-tested. Shorter
  `CarText` variants alone did nothing on the Desktop Head Unit at 800 by 480 in split screen. The
  visible widths behind the 600 dp line were read on the Desktop Head Unit; not yet seen in a car.
- Side streets' stop signs left off a drive (#805): the bake's road for a sign from drivable ways
  and the most minor road at a junction, and the 10 m limit for a sign with no road. Needs a
  rebaked region driven down a main street, and one drive with no region (the Overpass path).
- The approach prompt that is not said twice three seconds apart on a short step, and the first
  line of a short step that drops its sign tail so the line at the turn does not cut it. From a
  2026-10-11 trace; unit-tested, not yet heard on a drive.
- The car map's heading-up, tilted follow with no route, drive mode, the zoom by speed, the
  traffic raster and the phone's extra fills (#749, pull request #763). Seen on the Desktop Head
  Unit with a simulated drive and with a mock trace at 100 km/h and no route: heading-up, tilt
  55, zoom 15.2 to 15.7. Snapshot time at that speed, median and 90th percentile: 37 and 51 ms
  with the traffic raster off, 40 and 65 ms with it on, five frames over 300 ms in 80 s against
  two; the raster is not what slows the car map. Not seen: a real car or head unit, and the
  rebuild of the car style when the patched file appears after a plain load, which needs a
  first launch with the car already connected.
- The project's links from one place (`VelaLinks`) with a signed `links` push to move them
  (SPEC 11.4). Unit-tested; no bundle with `links` has been pushed yet, so a move has not been
  rehearsed.
- Driving mode on the phone (#727): the drive's bar with an X, the locate and voice buttons, the
  speed box from the first fix, the search bar alone, the speeding alert from the fixes, and
  "Where the map opens" > "Driving mode". Seen on a 4a in portrait (the way in from the layers
  panel and from the setting, the voice choices, the X, the credit above the bar, a simulated
  drive started from it and ended back in it) and on a tablet emulator in both orientations. Not seen: the speeding
  alert, location off, the screen turning off, a real tablet, or Android Auto connected.
- Camera alerts in driving mode (#727): the look ahead along the fix's course. Seen on a 4a
  fed mock fixes at 34 mph toward a plate camera facing the road: the scan found it every 4 s,
  and the Heads up card and the spoken line came about 150 m before it, once. Not seen: a
  speed camera (needs a baked region on the phone), a camera past a bend, the car screen, or
  a real drive.
- Contrast map colors (`CONTRAST_DARK`): seen on a 4a at zoom 12.6 and 15.5 on the Davis
  fixture, online, in the dark theme. Not seen: the car screen, a drive with the route line and
  traffic over the tan streets, the satellite layer, the AMOLED theme (which ignores it), the
  offline basemap, or terrain shading.
- The map looks (#764): the offline fallback and the no-network guard were seen once, for Dark
  and Fiord online then offline over one region (Dark is now named Black).
- The lists sheet (#765): a physical keypad, and the sheet with one list, where a pencil stands
  in for the handle. Open: the overflow button on a recent search row cannot be reached by key,
  since it sits inside the focused row as on every `SuggestionRow`, so a recent row has no key
  path to Remove from history.
- Romanian guidance (#766): the phrases need a native speaker. After the merge the transit words
  need a signed settings push: `stație`, `gară` and `autogară` into `transitCategoryWords`,
  `benzinărie` and `încărcare` into `transitExcludeWords`, since a pushed list replaces the
  compiled one. The status words need no push.
- Takeout lists (#767): a real Takeout export, and the import carrying on after Settings is
  left with its outcome on the status card.
- Timed speed limits from `maxspeed:conditional` (#728, Malse-Makker): the parser is
  unit-tested on the Dutch tags and the badge still reads the streamed tiles on a simulated
  drive. Nothing changes on a phone until the maxspeed tiles are rebaked with the tag kept, so
  the 130 at night has not been seen.
- Bridge openings in the Netherlands (#729, Malse-Makker): seen on a Pixel 4a against the live
  NDW feed on simulated drives, a planned opening's card with the right clock time, an open
  bridge's card and spoken line, and the chime in Alerts only. Not seen: a real drive.
- The three map buttons on the AMOLED theme (#769), every menu's corner (#771), a recent row's
  swipe to its menu (#772) and a renamed address keeping its street (#736): seen on a Pixel 4a.
  Not seen: Home and Work set from a plain address after the change.
- Square map buttons (#797): seen on a 4a, the locate and parking buttons with Round and with
  Square, and the setting reached from the settings search. Not seen: the keypad highlight on
  the square shape, the AMOLED theme, or the car screen.
- A reroute after a wrong turn on a trip with stops. The simulated drive cannot leave its route.
- UK fuel prices on a phone in the UK.
- Saved pins at every zoom (#791): seen on a 4a at zoom 7, where a pin 100 km from the fix
  drew at near full size. Not seen: the smaller pins below zoom 7 and a pile collapsing to the
  pins that fit, which needs saved places in more than one city.
- The layers panel as picture tiles (#782, `LayersPanel`). Opened on a 4a in portrait (dark
  theme) and on a tablet emulator in landscape (light theme): it fits under the button without
  scrolling, and the tiles switch the look, satellite and traffic by touch. Not yet seen: the
  AMOLED theme, a keypad walk across the rows, and the panel on a shorter screen, where it
  would scroll.
- "Zoom to the next turn" (#781): the zoom that frames the next maneuver under the turn card,
  unit-tested on the 1080 x 2340 fixture. Seen on a 4a in simulated drives: zoom 16 to 17.9
  through town, out to 12 and flat once the next maneuver was 8.9 miles off on I 80, back in
  from 12.4 to 17.2 over the four minutes before an exit, and the turn 27 dp above its row
  while the camera held 52.6 degrees against a framing for 55 (fixed, SPEC 4.7 Framing), and
  after the fix the turn on its row, 24 dp under the card within 2 dp, through the tilted
  stretch. A driver's screenshot showed the callout half under the card at 24 dp; the margin
  is 72 dp. Not seen: a real road with it, a reroute with it on, and the floor dial below 12.
- A saved address or pin lists the businesses on it under "Also at this location" when it is
  reopened. Not yet seen on a phone: a saved address that a shop has moved into.
- Lights and stop signs as the map's own glyphs on the road-ahead bar (#828): seen on a 4a in a
  simulated drive through town, the light housings on the track beside a camera badge. Not seen:
  a stop sign's octagon on the bar, and the two 16 dp marks a few meters apart.
- Wide fixes and a phone at rest (#818, #819): a fix wider than 30 m under 3 m/s gives no course
  and no speed, the car's heading holds while stopped instead of re-asking the route segment,
  and the accelerometer says when the phone is at rest. Unit-tested (`StillnessTest`). The car's
  route heading is read at the engine's progress along the route, as OsmAnd and Organic Maps do,
  and the segment nearest the fix only off the route; seen on the desktop head unit in a demo
  drive through town, the arrow along the route up to the turn. Not yet seen: a real stop at a
  light with a poor fix, on the phone or the head unit; a demo drive cannot make a wide fix.
- Streamed overlays read by Vela instead of MapLibre (#827): the address, building and places
  overlays of a region that is not downloaded come through `StreamedPmtiles`. Seen on a 4a
  (2026-10-18): a Davis block at z18.6 drawing the overlay's house numbers, with its tiles asked
  of `pmtiles.vela.invalid`. Not seen: footprints in a suburb OSM has not drawn, the open places
  layer with no region downloaded.
- Compass words after a route number cut to their letter on screen (#837 follow-up): "toward
  US 169 North" on the card and the car's step reads "toward US 169 N" (`RoadNameShort
  .routeCardinals`, `RoadNameShortTest`). Seen on a 4a in a simulated drive: "Take the ramp on
  the right toward I 80 W". Not seen on the car.
- The debug export's `input` line (#744): not seen; written for the head unit's report.
- Names under saved pins from z14 (#823): seen on a 4a in dark and light mode at z14 to z16:
  three pins in a downtown grid with their names under them beside the open-places labels, a
  pin on top of the basemap's own label for the same place keeping the pin and losing the name,
  a nine-pin list across a city center with every name that had room and the crowded ones
  dropped, and names of six words wrapping to two or three lines at the 8 em width.
- The drive's `location:` note (#818): providers on, and GrapheneOS's network location, SUPL,
  PSDS and geocoder choices. Not yet seen: a trip export carrying it; the GrapheneOS values need
  a GrapheneOS phone.
- "Zoom out as far as" (#781): seen on a 4a, the three choices under the switch, Town picked
  by default, Region picked and kept. Not seen: a drive with Region or Far picked, where the
  map may go out to zoom 10 or 8.
- The camera turned toward the next turn, and Zoom to the next turn on the car screen (#781):
  unit-tested (`TurnYawTest`). Seen on a 4a in a simulated drive from Davis to the airport with
  the Town floor: heading-up through town with no yaw, the camera held 45 degrees toward the
  far junction through the looping on-ramp, then on the freeway the junction 21 km out kept in
  the center column (x 542 of 1080) with the camera 10 degrees off the road's heading, at 59
  fps. Seen on the Desktop Head Unit (1280 x 720) in the same drive: zoom 12 and flat on the
  freeway with the camera 19 to 31 degrees toward the junction, back to zoom 15.2 and 55
  degrees of tilt as it neared, the yaw fading from 43 to 23. Not seen: a real road, the yaw
  fading out through a turn in town at the speed zoom, and a head unit in portrait.
- Whisper base and small for voice search (#798): seen on a 4a, both in the picker under
  Search with their sizes, base downloaded and unpacked in half a minute, made active, and the
  mic opened on it. Unit-tested: the first download offered is tiny for English and base
  for any other app language. Not seen: a spoken search through base or small, how German
  comes out, or the offer itself on a phone in another language.
- The lead-in before spoken lines (#802): 300 ms of silence at the start of every line, on Vela
  Voice (`PiperSynth.LEAD_IN_MS`) and on the phone's engine (`playSilentUtterance`, whose
  utterance the focus listener skips). Seen on a 4a: a simulated drive's prompts through the speaker, whole, four lines in a row with their timings in the log.
  Not seen: a Bluetooth head unit, where the clipping was reported, or the phone's own engine.
- The turn card's Then line wraps to a second line (#799). Not seen on a drive here, which needs
  a compound turn onto a long street name; the change is the line count.
- Update all for downloaded regions (#801): seen on a 4a with four regions pending. The button
  showed the count, the regions updated in turn under one card, and a place pack whose delta did
  not fit fell back to the whole file as a row's own Update does. Not seen: Cancel mid-run, or
  a drive started during the run.
- The transit guidance pane scrolls its legs, and Back and Next keep their height (#853). Not
  seen on a phone: a current walk leg with its steps open, a ride leg with its stops open, the
  list back at the top on each step, large fonts, landscape, and D-pad focus through the list.
- Drawings and custom maps above the satellite imagery (#816): seen on a 4a, a three-point line
  and its area drawn over the photo, and with the Vela look as before. Not seen: the satellite
  turned on with a saved custom map already showing, which goes through the same re-seat.
- Turn arrows cut from the drawn line and redrawn inside it (round tail, plain head, thin indigo
  edge; reports of arrows beside the line and a head that read as stuck on): seen on a 4a in a
  simulated drive, a paused right turn with the arrow inside the line and no seam at the head;
  unit tests for the drawn line and a curve. Not seen: a Google route whose drawn line was moved
  to the road center, a tight curve on a ramp, or z18 on a phone.
- The car's speed badge and limit sign sized with the screen (#817): seen on the desktop head
  unit's 800 by 480 profile in a demo drive, the badge and the sign at the template's button
  size. Not seen: the 1280 by 720 profile with the new sizes, or a real head unit.
- The traffic layer's tiles stop at z16 (#800): seen on a 4a at z17.5 over a downtown, two z16
  requests for the view where there were fourteen at z18, the bands scaled and even. Not seen:
  the reporter's phone, where close-up tiles never arrived.
- Each installed region's row ends with its newest bake's date (#801): seen on a 4a, two regions
  reading "updated Oct 1, 2026". Not seen: a region whose routing file is newer than its pack.
- The car's speed badge off by default (`CarSpeed`, under Show speed and speed limit): seen on
  the desktop head unit's 800 by 480 profile in a demo drive, the limit sign alone in the corner.
  Not seen: the switch turned on, or a unit with the badge and the sign side by side after it.
- The car's drive screen cut to mute and end up top, recenter and overview on the edge, and the
  route at 20 px in the phone's blue (user 2026-10-15, after Google's car screen side by side):
  seen on the desktop head unit at 1280 by 720 in a demo drive. Not seen: a real unit, or the
  landing and preview screens, which keep their zoom buttons.
- The camera's turn toward the next turn capped at 90 degrees instead of 45 (#781, a tester
  found turns dragged off the side of the screen on curving roads): unit-tested
  (`TurnYawTest`). Not seen: a drive where the next turn lies more than 45 degrees off the
  heading with the yaw in full.
- Road numbers first (#836, Settings > Navigation, off by default): a numbered road goes by its
  number on the pill, the car's Continue on line and the directions of the next route. Unit-tested (`RoadLabelTest`). Seen on a 4a: with the switch on, a simulated drive's card read
  "Turn left onto CR E6" for West Covell Boulevard with the number's chip beside it; off, a
  boulevard with a number reads by name.
- The car's speaker button stepping on, alerts only and off (#842): seen on the desktop head
  unit at 1280 by 720 in a simulated drive, the glyph going speaker, bell, crossed speaker and
  back to speaker. Not seen: the phone's own button following a change made in the car, or a
  real head unit.
- The phone's light and stop sign glyphs on the car map (#844): `CarControlGlyphTest` for the
  size; seen on the desktop head unit at 1280 by 720, the traffic lights through a downtown at
  about road width. Not seen: a stop sign on the car map, the 800 by 480 profile, or a real
  head unit.
- The rating card's Show reviews loading the reviews when they wait for a tap (#845): seen on a
  4a with "Load reviews only when I tap" on, one tap opening the Reviews tab with the reviews
  loading. Not seen: a place whose Reviews tab is already open when the card is tapped.
- Street View links opening the viewer (#847): `MapLinkParserTest` for the three link shapes;
  seen on a 4a, a web map Street View link handed to Vela opening the viewer on that block. Not
  seen: the `map_action=pano` and `layer=c` links on a phone, a link with a pano id, or the
  kav app itself.
- Offline address search (user, 2026-10-17): the pack's street ids read as 64-bit, and the
  word lists (`OfflineStreetWordsTest`). Seen on a 4a with `debug.vela.tune.offline 1` against
  the Northern California pack: a Davis address typed plain, with its town after a comma, with
  town and ZIP and no comma, and half typed ("Covell Bl") all led with the address and the
  store on it; before the id fix all four found no address. Not seen: a phone with its network
  really off, or the user's own area.
- The Street View thumbnail for every Google listing (user, 2026-10-18): seen on a 4a, the
  Davis Food Co-op, which had none, now shows one; four other businesses kept theirs. Not
  seen: a listing whose nearest pano is across a wide road or behind the building.
- Save to phone for a recorded trip (user, 2026-10-18): seen on a 4a, the system save dialog
  opening in Download with the trip's file name, and the full trace (15.9 KB, every line kind)
  landing there for `adb pull`. Not seen: GrapheneOS's own picker on the P9.
- A 700 ms lead-in on Bluetooth outputs (#802, 300 ms still clipped some lines for one
  reporter): not seen or heard; there is no Bluetooth output on the test rig. Which output the
  reporter uses is unconfirmed.
- A Google Takeout list import saved as it goes (#761: a 600-row list was lost when Android
  stopped the app part way): seen on a 4a, a 63-row test list killed at row 36 kept the 12
  places found before its first save. Not seen: a real Takeout file imported again, which should
  take the rows it already matched with no lookup.
- A roundabout's exit step says nothing after its entry (a real drive through two roundabouts
  had each said twice and two lines cut off inside the ring): an engine test, which repeats
  that drive's lines with the rule off, and the replay audit of the drive. Not heard on a drive.
- One turn split in two by a mapped turn lane is said as one turn (a real drive heard two
  slight rights for one right at a divided corner): a unit test, the drive's own route (folded),
  and the 39 stored lines (three other folds, each a turn lane on the map). Not heard on a drive.
- The heading term and a reroute's pinned heading need 5 m/s and a 30 m fix when driving (a
  real drive downtown rerouted three times from GPS drift at a light): a unit test, and a replay
  of that drive's fixes on its first route reroutes at 52 s before and never after. Not driven.
- A recheck starts only from a real fix of 30 m or better with no off-route hits, and lands only
  when that fix is on the result (a recheck from a dead-reckoned point swapped in a route 185 m
  behind the car): a unit test of the two rules. Not driven.
- A recheck's heal no longer starts the reroute cooldown (it held a needed reroute 8 s): code
  only. Not driven.
- One APK per chip type, on since 2026-10-22 (`ABI_SPLITS`, #680): not seen yet, a release
  with the five files updated through Obtainium, the F-Droid repo and the in-app updater.
- Saved drives deleted after 30 days (`trip_auto_clear`): unit test of the rule only.
- The destination's side when the router gives none (a drive got "You have arrived" instead of
  the side), and the approach prompt saying that side instead of "ahead" (a drive heard "will be
  ahead", then "is on the right"): unit tests. Not heard on a drive. The 17 other languages'
  approach lines are built from their own stop lines and have not been checked by a speaker.
- Transit guidance in a pocket (#880): seen on a 4a with a simulated position, the card for a
  walk, a 42A ride with its stops left, the arrival card, End from the shade and Done. Not seen: a
  real ride with the screen off, the heads-up at the stop before yours (unit tests only).
- A reroute's naming snap starts the way the car points and skips vias on Google's own start
  (an unpinned one went round a block): a unit test of the vias. Not driven.
- A reroute whose first turn is too close to make at the car's speed is asked again once the car
  is past it (a start against the route got a side-street U-turn 1 m ahead at 10 m/s): unit
  tests, and the rule over every route swap in four recent traces fires on that one only. Not
  driven.
- The open router's reroute taken because Google's routes started against the car keeps
  Google's clock and traffic (the ETA read 9 minutes until a heal 35 s later made it 12): code
  only, through the helper trips with stops use. Not driven.
- Place names More and Most (#852, `MapPoiPrefs.namesSooner`): not seen on a phone. Check names
  arriving a zoom or two sooner on Vela data, Google and Both, and frame rate with Most in a
  dense city on a release build (`scripts/map-fps.sh`).
- The Depart at date picker's first day of the week from the device region (#934,
  `AppLocale.calendarLocale`): unit tests on the JVM only. Not seen on a phone: Monday first with
  the app in English on a German-region phone, Sunday on a US one, and whether Android 14's First
  day of week setting (the `fw` keyword) moves it.
- Result cards and place sheets measuring their distance from you wherever the map is (#916,
  `ShownDistance`): on a Pixel 4a with mock fixes held in Davis and the map over San Francisco,
  coffee's first card and its sheet read 64.5 mi. Not yet checked: Open now, the Distance sort,
  a map dot's sheet, and a search along a route keeping its distance along the route.
- Bike-share stations on the map (`BikeShareStations`, `BikeShareMapLayer`, SPEC 8): seen on a
  Pixel through adb, light and dark, in English and Spanish, over Lyon (bikes only: its feed has
  no dock counts) and over a feed that repeats one dock count under each bike model. Seen in the
  log: a request a minute with the app on screen, none with the layer off, below z15, in the
  background or during a simulated drive, and one at once on return. A Google bike rental listing
  ("Estación de alquiler de bicicletas") opens with no departure board. Central Paris draws
  Vélib's stations and no operator's parking spots. The box asks for the station systems'
  stations only (`providerGroups`, SPEC 8): over central Paris at z16, one system and 19 stations
  in 1.4 KB, where every operator's were 362 in 20.8 KB. On an Android 14 emulator's release
  build: Lyon and central Paris, OK on a station through the D-pad map target opens it, and a
  bike route preview keeps the stations. The operator rules sorted all twenty operators in ten
  city centers' replies (SPEC 8). Not seen: the counts against a station's own display, a feed
  that sends `numDocksAvailable` and the AMOLED theme.
- Bike-share stations and stop icons keeping up while the map follows a moving fix (`ViewFetch`):
  a request that is out is no longer canceled by the next view. Tested in units and on a still
  phone; not seen on the move, where one run at about 26 km/h had asked for no stations in 2.5
  minutes.
- Bike-share trips on the Bike tab, with their stations' counts and guidance on the ride
  (`BikeShareTripSearch`, `Transitous.planBikeShare`, SPEC 8): seen on a Pixel through adb in
  Spanish and dark mode. Lyon, Part-Dieu to Vieux Lyon: two Vélov rides above "Your bike" in the
  Google-style picker, the free bikes at each pickup (amber at one), one trip open at a time, and
  the opened trip drawn in teal beside the bike route. Earlier, from the transit tab: the bike
  router's steps, the spoken line for the ride in guidance, Vélib' rides only in central Paris,
  and no bike-share request with the chip off. Not seen: a feed with dock counts, the guide moving
  on at the return station with a real fix, the classic panel, English, the light theme, "Use
  less data" and a D-pad device.
- The remote limits of the open services (SPEC 11, Community services): Overpass left alone for
  a minute after every mirror refused; a Nominatim gap, off by default, that a bundle can set to
  a second or more; and the addresses, off switches and dials of Overpass, OSRM, Valhalla and
  Transitous. Unit tests for each clamp, switch, the cooldown and the gate. Not yet seen on a
  phone: a bundle that sets any of them, and a trip link with many bare points under a gap.
- A point's address from Google first (SPEC 3.1, Reverse geocoding, `RevealParser`): a dropped
  pin, a tapped house number, building or unnamed icon, the crosshair pick and a link's bare
  point ask Google's dropped-pin lookup, and Nominatim only without Google or when Google fails
  or names nothing. Parser tests on recorded replies (a street, a range, Tokyo Station with its
  street, Big Ben, the bay), the fallback through a fake client, and one live probe at the Davis
  fixture. Not yet seen on a phone: a pin's sheet, the arrival side from Google's
  matched house, a house-number tap on a business, the count under "Addresses of dropped pins",
  another app language, and a trip link with many bare points.
- Address lookups without Google and without Nominatim (SPEC 3.1, Reverse geocoding). Nominatim's
  policy limits the whole app to one lookup a second and asks for caching. Built: a phone cache of
  earlier answers (`PinAddressCache`, 30 days, 2000 answers) asked first, and the downloaded
  address packs asked before Nominatim; a house number from the packs ends the search. With no
  house within 60 m, the packs estimate the number between the two nearest houses of the street
  on the point's side (`HouseNumberEstimate`); online, Nominatim replaces it only with a house
  within 60 m of the point. Unit tests for the order, the cache's age, cap and cells, the
  street-only answer and the estimate online and offline, and the estimate's rules on synthetic
  rows (mid-block, parity per side, neighbors too far apart, one neighbor, a corner, an
  intersection). Not yet seen on a phone: a second pin on the same spot asking nothing, a pin in
  a downloaded region without Google, offline pins, an estimated pin, and the clear buttons. Not
  yet measured on a real pack: how often the estimate answers and how far it lands from the
  real number. Planned: house-number tiles baked in CI and served as static files, asked before
  Nominatim; OSM's `addr:interpolation` lines in the place packs (the bake drops them today),
  asked before the two-house estimate.
- Highway numbers in the voice (SPEC 9.1, `expandForSpeech`, `SpeechText.spokenRouteNumbers`):
  "I 280" said "I two eighty" with the I stressed everywhere, "toward I 80" in one phrase, "CA
  113" as "State Route one thirteen". Unit tests and Whisper transcripts of three Piper voices
  (HFC Female, Lessac, HFC Male) on a desktop. Not yet heard on a phone or a drive, nor through a
  phone's own speech engine, which is also handed "eye".
- A ref whose number has five digits or more is a road's ID, never a route (SPEC 4.6,
  `isRouteId`, dial `routeIdDigits`): no shield on the card or the map, no road pill, no spoken
  number. Unit tests and the recorded-drive replay. Not yet seen on a phone or a drive.
- An exit whose sign names both directions of a route keeps its number and takes the direction
  and towns of the fork past it (SPEC 4.2, `disambiguateDest`). Unit tests. Not yet heard on a drive.
- A fork toward a business route of the road being driven keeps its sign, not "stay on" (SPEC 4.2,
  `stayOnForks`). Unit tests. Not yet heard on a drive.
- An exit signed twice keeps the road it leads to for the road pill and "Continue on" (SPEC 4.2,
  `foldRepeatedExits`). Unit tests. Not yet seen on a drive.
- Google's exit number goes only to the exit step nearest it, never to an on-ramp just past it
  (SPEC 4.2, `numberOpenExits`). Unit tests. Not yet heard on a drive.
- A straight link with no sign on a matched stretch is a rename, not "Take the ramp" (SPEC 4.2,
  `rampReclass`). Unit tests. Not yet heard on a drive.
- A turn takes no lanes from a junction past it on the road it turns onto (SPEC 4.6,
  `stepLanes`). Unit tests. Not yet seen on a drive.
- A corner that keeps its street's name says "Turn left to stay on" the street (SPEC 4.2,
  `cornerStayOn`). Unit tests; 40 of the 983 steps in the tile census. Not yet heard on a drive.
- A route that comes back along the road it went out on keeps the light and stop-sign cues on
  the way back (SPEC 4.6, `enrichWithLights`). Unit tests. Not yet heard on a drive.
- An unnamed road with two route numbers is said by the first (SPEC 4.2). Unit tests. Not yet
  heard on a drive.
- Turn card shields keep a route's letter ("US 31W") and banner ("I 80 BUS"), give a frontage
  road none and Nebraska's "NE 2" one (SPEC 4.6, `parseRouteRef`, `routeQualifier`). Unit tests.
  Not yet seen on a phone.
- A tile-named exit carries the number of the road it leads to, and the card does not draw the
  road being left as an exit's shield (SPEC 4.2 and 4.6, `LineNamer`, `aheadRef`). Unit tests; 4 exits in
  the tile census. Not yet seen on a phone.
- A hidden map draws nothing (SPEC 4.7b, A hidden map): under the turn wake's glance screen,
  Settings and a page that fills the screen (search, search along the route, the photo viewer,
  the reviews page, a transit line's stops, full-screen Street View) the map is capped at 1 fps
  and the drive's loops write nothing. Unit tests for the signal, the cap and the pages; search
  along the route measured on a Pixel 4a in a simulated drive. Not yet seen on a phone: the
  battery over a long drive with the screen off, the first frame after a glance in a turn, and the
  other pages' frame rate during a drive.
- The drive's look holds through a missed turn and the reroute, and comes off for a pause (SPEC
  4.7b, The drive's look). Unit tests for the flag. Not yet seen at a real missed turn.
- The drive's motion sensors and the map's timer loops stop with the screen off and after a drive
  that ends in the background (SPEC 4.7b, Idle and background cost). Unit tests for the gate. Not
  yet measured on a phone's battery over a long drive.
- The network location is asked only until the GPS settles and when it goes quiet, and the phone
  map, the car session and the car map share one request (SPEC 4.6, Fixes). Unit tests for the
  gate. Not yet seen indoors on a phone, in a tunnel, or on Android Auto.
- In a turn the turn arrows keep their heads, and on Fiord and Black the drive hides the basemap's
  road names and numbers as on Liberty (SPEC 4.7b, Turns; 6.3, Street names). Unit tests for the
  kept layers. Not yet seen on a drive in those looks.
- The car map projects only the part of the route, and the lights, signs and cameras, that can
  land on its snapshot (SPEC 10.6, `CarViewBox`). Unit tests for the box. Not yet seen on the
  Desktop Head Unit or in a car.
- With no route, a car on GPS fixes wider than 20 m keeps its dot with it when two fixes in a row
  read a steady vehicle speed (SPEC 4.6, the dot, `vehicleRun`). Unit tests on a Davis fixture
  drive and indoor fixes with lone fast readings. Not yet seen downtown or on a head unit's weak
  receiver: check with the `VelaDot` log that the dot stays within the circle of the fix.
- A drive started during a location test stops the test and records its own trip (SPEC 4.6, the
  dot, `endLocationTest`), and a shared trip is trimmed round each route block's arrival too
  (SPEC 14.3). The trim has unit tests; the wiring compiles and has no test in `:app`. Not yet
  seen on a phone: start a test, start a drive, and check the trip list shows two trips.
- A shared trip's ends are also marked by its first and last good GPS fix, and its spoken, card
  and note lines are judged on the phone's clock that each fix now records (SPEC 4.10, 14.3,
  `TripLog.WALL_FIELD`). Unit tests. Not yet seen on a trip recorded by a phone: check that a new
  trip's fix lines end with the wall time and a trimmed share still reads in the replay.
- After a reroute only the newest route's map strip is kept, whichever finishes first (SPEC 7.1a,
  The map along the route, `stripsToDelete`). Unit tests for the choice. Not yet seen on a drive
  with a reroute while the first strip downloads.
- A paused drive never dead-reckons along the route when the GPS drops (SPEC 4.6, Tunnels,
  `tunnelReckonEligible`). Unit tests for the gate. Not yet seen paused in a parking garage.
- A drive starts with the camera following the car after a simulated drive or a replay was
  ended with the map panned or in the overview (SPEC 4.7a, `acrossDriveEdge`). Unit tests for the
  state. Not yet seen on a phone.
- A stop offered by a tap while driving goes when the drive ends (SPEC 4.11). Unit tests for the
  state. Not yet seen on a phone.
- Paused or off the route, the line stays cut where the drive left it instead of being drawn again
  from the trip's start (SPEC 4.8, `drivenFraction`). Unit tests for the cut. Not yet seen on a
  phone at a pause or a missed turn, with "Road behind you" on and off.
- A drive started on the car screen with the phone's map open is recorded and kept for a resume
  (SPEC 10.6, `adoptCarDrive`). Unit tests for the start rule. Not yet run on the Desktop Head
  Unit: check that the trip file has one start block and that the drive's end closes it. A drive
  started with the phone's map never opened still records nothing.
- Off the route the drive notification, its live update chip and both picture-in-picture layouts
  say "Rerouting" or "No signal" instead of the missed turn (SPEC 10.2, `CardSteps.lead`,
  `NavNotifText`). Unit tests for the notification's title, chip and glyph. Not yet seen at a
  missed turn with the app in the background or in the mini map.
- Away from a GPX track the notification, its chip, the mini map and the car's card give the
  distance to the track with "Go to the start of the route" (SPEC 4.3, `Lead.ToTrack`). Unit
  tests. Not yet seen on a ride with the app in the background, or on the Desktop Head Unit.
- The car's lanes and "then" step from the phone's speed-scaled distance, about 1 km at 75 mph
  (SPEC 10.6, `TurnCard.laneShowM`, `CarMapRenderer.shownSpeedMps`). Unit tests for the gate. Not
  yet seen on the Desktop Head Unit at highway speed beside the phone's card.
- A recorded drive's card lines keep every lane of a road with more than eight, as the cards
  draw them (SPEC 4.10, `TurnCard.lanePicture`). Unit tests. Not yet recorded at such a road.
- The tap-to-stop offer keeps above a 3-button navigation bar (SPEC 4.11, `NavStopOffer`). Seen
  on the Android 8 emulator in portrait with the 3-button bar. Not yet seen on a phone with
  3-button navigation.

### Open from the October 2026 audit

Found reading everything since 0.4.1912 and not fixed yet.

- The arrow's swap to the map's own symbol during a gesture (`puckGestureSwap`) is off: the
  car vanishes for several frames at each end of a pinch. The overlay is used throughout.
- A replay seek feeds every earlier fix through the engine in one main-thread block. The
  catch-up shares the fix filters and the session with the main thread, so it cannot simply move
  to another thread, and run in slices the map and the turn card would play every earlier route
  and step. It needs a pass over a copy of that state, installed in one step.
- A star put on a picked suggestion or a list row, with the sheet closed before its details
  load, is still kept as a point: the mark comes off only when that suggestion or list row is
  opened again and its details load, not when the place is opened from Saved. A star put on a
  tapped map label un-fills when the tap resolves, because the sheet takes Google's id
  (`isSaved` compares ids).
- Map: where the basemap itself draws the house numbers (no address overlay mounted), their box
  still changes its filter about every three quarters of a screen of panning at house-number
  zoom, and each change re-lays out every basemap tile. A free drive with no route does not hold the
  box back by speed as a drive with a route does. A wider box means fewer moves and more numbers
  drawn per frame; which wins needs measuring on a phone.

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

- Vela's mute does not reach Gearslip's own voice, which reads each turn from `updateTrip()`
  (#927, SPEC 10.6). The car library has no field for a mute, so a fix takes both apps: Gearslip
  could speak a turn only while the hosted app's own guidance audio plays, which a muted Vela
  never starts, or read a voice mode Vela publishes to it. Neither has been tried. Until then
  Gearslip's own Spoken directions switch is the way to silence it.

- The car map looks choppy next to OsmAnd in Gearslip and its forks (Gearslip #99, issue 179).
  It is drawn by `MapSnapshotter`, one still picture at a time: the render loop ticks every 70 ms
  (`TICK_MS`), so it tops out near 14 frames a second, and each snapshot took 37 ms median, 51
  ms at the 90th percentile, on a 4a at 1280 x 720. A live map drawn into the car's surface is
  on the branch `car/live-map-2` (In progress).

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
