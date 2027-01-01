# Vela Maps roadmap history

What shipped, and what was tried and dropped, with the reason. Open work is in
[`ROADMAP.md`](../ROADMAP.md). What the app does today is in [`FEATURES.md`](../FEATURES.md)
and how it works in [`SPEC.md`](../SPEC.md).

An entry describes what shipped at the time. Where something later replaced it, the entry
says so.

## Shipped

### December 2026

- A Takeout list import runs under the download service's foreground notice and stops on a
  Cancel in Saved places settings, keeping what it found (SPEC 5.7). A 2,000-row list is
  about a quarter hour, which the process could not be sure to survive before.
- The car map after a switch from night to day kept the night's labels, white on a dark halo,
  until the style loaded again: the night palettes color every label and the day palette leaves
  Liberty's own. The renderer now puts the style's own paint back before each palette
  (`PaletteBaseline`, SPEC 10.6). Seen on the Desktop Head Unit at 800 by 480, 1280 by 720 and
  1920 by 1080 on the live map, and on snapshots.
- Seen on a Pixel 4a on December 7: a chain searched by name framing its branches near the area
  searched and keeping the others in the list, on three searches (#1030, `ResultsFit`, Other
  locations of a business); satellite zoomed from 16.5 to 19.2 where Esri's imagery ends early,
  with no "Map data not yet available" tile (#1018, `SatDeep`); and a London drive marked "May
  have tolls", with a "No tolls" route round the Congestion Charge zone (#909).
- Trips with stops on Google's line (SPEC 4.4, `StopLegs`). Seen in simulated drives on a Pixel
  4a in Davis (December 7): the route built leg by leg on Google's line, the turn card showing the
  stop until it is reached (`stopFirst`), "You've reached" at the stop before the next turn's line,
  the road pill and the first line after it naming the road the car leaves on
  (`stopDepartOnLine`), and a stop removed mid-drive planned on round the block with no U-turn
  (`NavSession.setStops`).
- Seen and heard in the same simulated drives: a slower alternate picked from the list built on Google's
  line (`pickedOnLine`); a left at a light after a matcher spur said as a left (`uturnSpurM`,
  `fitFlipDeg`); Interstates said by number ("Continue on I 80 for 9 miles", `signedByNumber`);
  the first step said with its distance on the first fix (`openingStepLine`); a town turn's last
  line about 9 s before the corner (`townNearBand`); "In 900 feet"; a turn said as a "then" given
  its own line at the corner; and a fork said "Keep left" with no lane phrase.
- Seen on a Pixel 4a in the same pass: the route list and the picked route's summary both saying
  "1 min slower"; search along the route asking the open router the remote settings name; walk
  directions opened without building a drive route; a typed house address suggesting the house
  near the map first; Download an area offering the routing region's size with its building
  outlines named apart, its frame no longer over an open place sheet; the scale bar following the
  zoom buttons; Simulate my location switched with no freeze; and no stall from the
  building-overlay check after a wake, with Settings over the followed map, or after a drive
  ended on the car screen (`OverlayGate`).
- The car map is a live map (Gearslip #99, issue 179): a `MapView` on a `VirtualDisplay` on the
  car's surface at up to 60 frames a second, in place of `MapSnapshotter` stills that topped out
  near 14, with snapshots as the fallback (SPEC 10.6). Seen on AARE's car preview on an Android 14
  emulator at the Wilmington fixture (the landing, results, the route preview, Go and a demo drive,
  day and night, resizes, screen changes, the screen off and on, the dial both ways), where the
  snapshot path crashes in the emulator's GL driver as a drive starts and the live map does not.
  Seen on a Pixel 4a through the Desktop Head Unit (December 6) on demo drives from Davis to
  Sacramento at 1280 by 720 and 800 by 480: a median 56 to 58 frames a second against 12.6 for
  snapshots; pan, pinch and fling injected on Android Auto's display; the split view; the forced
  fallback (`carLiveMap` 0) and back. While a car is connected the phone shows a card in place of
  its map: the car's map held 57 with the phone's screen on, against 52 overall and 33 to 37 in
  dense stretches with the phone's map drawing too; "Show map here", the map's return when the car
  disconnects, and Settings > Android Auto > "Show the map on the phone too" were seen there.
- Lights and stop signs in directions, on by default: heard on the December 5 drives, at 3 of 10
  turns on one of them.
- Bike-share stations on the map and bike-share trips on the Bike tab (SPEC 8,
  `BikeShareStations`, `BikeShareTripSearch`). Seen on a Pixel in Lyon and central Paris, in
  English and Spanish, light and dark: a station request a minute while the layer shows and none
  with it off, and Vélov rides above "Your bike" in the Google-style picker with their free bikes.
- Seen on a Pixel 4a (December 4): road widths matched to Google's (#862, SPEC 6.3), residential
  streets drawn near their real width with their names inside them at z16.5 over Davis, and the
  map panning downtown San Francisco at z17 at a median of 38 to 41 fps against 41 to 42 before,
  three runs a side, inside the run-to-run spread; and a creek's name breaking the stream line
  under it on the dark map (SPEC 6.2, `applyWaterLabels`).
- Seen on five drives on a phone (November 28 to December 1, builds 0.5.2990 to 0.5.3019): left
  and right turns taken as told with no false reroute (`STRAIGHT_AHEAD_SHARE`); "Then you will
  arrive at your destination" where the side was not known; a fork just past an exit said as its
  own step; two missed freeway exits rerouted onto the next exit in 0.8 and 1.6 s; a route
  leaving a parking lot whose first turn was too close to make shown at once, not said, and asked
  again past it (`followLate`); and the one faster route offered was a different route.

### November 2026

- Seen on a Pixel 4a with mock fixes or simulated drives: the route line curving through
  junction corners with the arrow going round them (`roundCorners`); the corner hold
  (`RouteCorners`); the settle onto the car at a stop and the pull-away fix taken at once; a
  paused drive that stays paused and is drawn by the free-drive follow; straight on where the
  route turns counted off route two fixes past the corner; no lane line for a turn made from the
  one lane at its own edge; the reroute's turn-round rules, the re-ask and `doublesBack`, re-driven
  live; a drive back on Google's line at the next re-check after a reroute; and a re-drive of a
  trip file (`replayLive`).
- The position, seen on a Pixel 4a: FreeFused (`PositionFilter`) within 0.6 m of the fix
  (median) on a 15-minute freeway drive with no fix refused; the dot on foot within 0.5 m of a mock
  walk's fixes and 0.2 m sitting indoors (`DotFix`); the no-route dot on the road for 203 of 250
  fixes 18 m off it (`RoadSnap`, #803); the dot holding still through a pinch (`browseDot`); and
  "Turn the map as you drive" (`TurnWithTravel`, #905).
- Seen on a Pixel 4a: round trips with "Back to start" (#929); the card at each stop reached
  (#955); a running drive over the lock screen and the screen waking for a turn
  (`LockScreenNav`, #896); a turn OpenStreetMap bans routed round (`TurnBans`, #947); Save where I
  park when leaving at the destination, and its Bluetooth option's prompts (`AutoParking`); the
  map at 30 fps on a phone forced to severe heat (`HeatCap`, #795); a list hidden from the map
  (#988); unnamed car parks' P (#935); "Reopen this place" for a temporary closure (#930); a
  misheard street searched as the nearby one that sounds like it (#798); a ferry leg said "Take
  the ferry" in the step list (#824); a line waiting until it can play through, and the voice
  threads at the worker's priority (#795); Valhalla's avoiding route with Google off (#878);
  offline, the region under the view's center drawn (#902); a route to a Google place ending at
  its entrance (`DestinationPlaces`); and result cards measuring their distance from you wherever
  the map is (#916).
- The car's time left colored by traffic (#928): seen on a real Android Auto connection.
- The data jobs' fixes of November 5 have run on GitHub: the camera bake every Monday from
  November 16, the maxspeed bake on November 23, the baseline profile on November 23 and December
  3, and the site job daily.
- Two missed turns on a drive (November 30): "Rerouting" 2 to 3 s past each corner, a new route in
  1.1 and 1.4 s that went on ahead, one of Google's answers that turned the car round set aside,
  and the camera and arrow carrying on (1 to 4 degrees across the reroute, the map at 54 to 59
  fps through it).
- Seen or heard on four drives on a phone (November 27 to 29, with full traces): the turn card
  laid out as Google's (#851), with short street words (#837) and the turn arrows on the route
  (#804); lights and stop signs in directions; two turns on one line, and close pairs said so
  the line ends before the second turn; the arrow and the camera through 16 sharp turns with no
  stall (the gyroscope arrow, its settle onto the fix's course out of a turn, the leading
  heading chord); turns on the line's corners (`StepFit`); highway steps and exits on routes
  named from the tiles (`LineNamer`); saved drives from the first screens; and full traces
  from the multi-select share.
- Phone checks with nothing left open, seen on a Pixel 4a: the transit pane's Done (#811), an
  expanded transit route kept across a swipe (#812), one Share on the route picker (#814), saved
  routes named from a named start (#815), one accessibility list on a place page (#832), a
  simulated drive from a chosen start (#835), one Save and one Share on a place page (#830), and
  the 360 degree Street View button.
- A drive speaks Google's lines (SPEC 4.6, Guidance). Heard on four drives on a phone:
  town turns said a far line, then a near line at 130 to 180 m with no distance ("At the light,
  turn right onto ..."); a far line "At the next stop sign, ..." or "At the next light, ..." in
  place of the distance; exits a far line at 900 to 1,000 m and a near line at 210 to 300 m with
  its lanes, nothing at the gore; "Keep slight left. Follow signs for ..."; "Continue on ... for
  N miles" after an on-ramp; "Keep slight left toward ... Then at the next light, you'll turn
  left", with that turn's own line naming its street; and "Then your destination will be on the
  right" after the last turn.
- A drive's town turns say no line at the corner, Google's two lines (SPEC 4.6, Guidance). Heard
  on a 13 km drive with eleven turns: out of the parking lot, no line played while the car turned
  (its course moved 22 degrees at most during any line).
- The car's lane picture drawn with the phone card's lane arrows, only the turn's arrow lit
  (`LaneImage`). Seen on the Desktop Head Unit at 1280 by 720 on a demo drive in Davis: at B
  Street the dim straight arrow, the lit right arrow and the dash between them, small but clear.
- Turn arrows on the car screen (#804), the phone's shape for the next three turns, over the
  light badges. Seen on the Desktop Head Unit at 1280 by 720 on a demo drive: the arrow bent
  round the right turn on the route line, above the corner's light.
- The scale bar rides over the free-drive speed box instead of hiding (#848). Seen on a Pixel 4a
  on a mock drive at 13 m/s with no route: with Show speed on, the bar and the credit sat above
  the box; with it off, both stayed in the low corner and nothing was held for the box.
- An area tap that would make the outline cross itself goes into a side (#846). Drawn on a Pixel
  4a: a triangle with a point tapped under its base became a kite, and Back took the point out.
- The map's own "Day and night" (#874): a dark app over a map that goes by the sun. Checked on a
  Pixel 4a with the simulated location moved to London by day: the map drew light under the dark
  app.
- One list exported on its own (#822), from the list editor's title row. Checked on a Pixel 4a:
  a list's exported file, imported after the list was deleted, brought it back with its place.
- Riding a GPX track: open or share a `.gpx` file and the trip follows the track with spoken
  turns. Ridden on release builds on tracks of 1.5 to 12 km, started away from the track, and
  left and rejoined. The track is matched with one-way streets ridden either way, a walking match
  spliced in only where the bike match leaves it, and out-and-backs, crossing jogs and turns the
  road does not make dropped. The voice says "Go to the start of the route", "Route started",
  "Left the route" and "Following the route", and the prompts come at a cyclist's distances.
  The 18 non-English phrasings have not been read by a native speaker.

### October 2026

- Seen on a Pixel 4a: Contrast map colors; the map looks' offline fallback (#764); Dutch bridge
  openings against the live feed (#729); the map buttons on the AMOLED theme, every menu's
  corner and a recent row's swipe (#769, #771, #772); square map buttons (#797); saved pins at
  every zoom (#791), with names under them from z14 (#823); the layers panel as picture tiles
  (#782); Zoom to the next turn, Zoom out as far as, and the camera turned toward the next turn
  (#781); lights and stop signs on the road-ahead bar (#828); streamed overlays read by Vela
  (#827); compass words cut to their letter (#837); Whisper base and small (#798); the 300 ms
  lead-in before spoken lines (#802); Update all for downloaded regions and each region's bake
  date (#801); drawings above the satellite imagery (#816); turn arrows redrawn inside the line;
  the traffic layer's tiles stopping at z16 (#800); Road numbers first (#836); Show reviews on the
  rating card (#845); Street View links opening the viewer (#847); offline address search on the
  place pack; a Street View thumbnail for every Google listing; Save to phone for a recorded trip;
  a Takeout list import saved as it goes (#761); and transit guidance in a pocket (#880).
- Street View is the first tile of a place's photo strip, so it can be found from a place (#724).
- Driving mode on the phone (#727): the map alone in the drive's layout with no route, with the
  speed box, the voice button, a locate button and the search bar, from the layers menu or as the
  view Vela starts in. The speed and plate camera alerts, which a drive projects onto its route,
  run in the mode against a straight line ahead of the car, rescanned every few seconds. Seen on
  a Pixel 4a in portrait and on a tablet emulator, with a plate camera warned about once, about
  150 m before it, on mock fixes.
- An address set as Home or Work keeps its street on the chip, and one set earlier is mended at
  start. The address result's street is its name, which the label replaces.
- On the car the road ahead runs straight up from the arrow, and the arrow points along the road
  as drawn. The view's center of perspective sits on the arrow's column, not the surface's middle.
- The car map draws no part of the route from behind its tilted camera. The driven part showed
  as a gray line swinging across the map, mirrored through the screen (#780).
- Two turns within 130 m of each other are said on one line, "Turn right onto Elm Street, then
  turn left onto Oak Avenue", and the second is then said only at its own corner. In 13
  languages; Dutch, Swedish and Japanese still say the two apart.
- A turn that stays on the same street drops the name only when the voice has said that name.
  A long road that takes the cross street's name for its last block read "Turn right", bare, at
  that corner.
- The route line is drawn down the middle of the road. A stretch with no matched road shape is
  nudged from Google's lane onto the map's own roads, up to 9 m (`RoadCenter`).
- The turn off the street into the destination's parking lot reads "Turn left into the parking
  lot". A stop had this already.
- Street names when the matching service is slow. The map tiles are read beside it, a stretch
  keeps what it has when the deadline passes, and a route that still went out short of names is
  asked for again about every 20 seconds of the drive (`StretchNamer`, `RouteHeal`). Before, one
  slow answer left a whole route with bare turns to the end, drawn on Google's own line.
- A shared trip keeps its notes from the trimmed ends, and each route's totals line says how
  many turns are named and which source named them. A stop reached is noted by count; it used
  to write the stop's name into the file.
- Trips with stops. A directions link with stops opens as the whole trip; a stop or start that
  cannot be found is asked about in a dialog. The navigation bar shows the time, distance and
  arrival for the next stop, with the whole trip on its own line, and the notification and
  Android Auto show the next stop. The voice says a stop is coming, on which side, and when the
  turn before it enters its parking lot. A simulated drive follows the route when a stop is
  added or the stops are edited.
- Simulate driving keeps a realistic pace, slows for turns and waits 3 s before pulling away. At
  a constant 72 km/h half the spoken lines were cut off.
- The Vela voice is about three times louder at Normal and keeps one loudness for the whole
  drive. Its level is the long-run average of what the voice has said, kept between drives.
- Spoken directions can be brief (each turn once, no street name) or only for highway exits.
- "Keep north up" stops the map from turning, and a north-up drive keeps the car in the middle.
- Map keypad controls (SPEC 10.3): pan, rotation, zoom and selection use assigned keys and the
  keypad layout. On an Android 16 emulator and an Android 14 keypad phone, the detached simulated
  drive showed the crosshair and Re-center control after a key pan; recentering and touch panning
  behaved as expected. Keypad pan, rotation and zoom round trips also passed on the phone. A real
  drive and phone selection of an along-route result were not tested.
- With a large display size or large text, the drive keeps the road ahead in view and the turn
  card fits (`NavFraming`).
- Ramps, forks and keeps show an arrow that points only the way to go.
- Settings > Map chooses where the map opens: where you are, where you left it, Home, or a view
  you pick.
- UK gas stations show their prices, from the government's Fuel Finder data through a public
  archive of it, refreshed hourly (`fuel-gb.yml`). Prices older than two days are not shown. A
  priced station shows its bubble in every app language, and Android Auto results show prices.
  The job opens an issue when the newest price is over 36 hours old.
- Texas downloads in four parts. A catalog region can be cut out of a bigger extract
  (`cut:<parent id>:<polygon file>`), and a phone that has the whole region is not offered a
  part of it.
- Downloading a large region no longer asks first. Its row already shows the size.
- Opening Settings from the search page puts the keyboard away. A picked departure or arrival
  time is kept when the directions sheet is swiped down and back. A saved place, list or route
  opened from Your lists is no longer hidden behind the search page.
- Offline search finds names without their accents and puts names that start with the query
  first. Transit lines seen before show at once and with no signal, and no longer break up on
  straight track. The scale bar shows the right distance.
- Refreshed routing files reach phones once a failed region is rebuilt. Build jobs no longer end
  red for an overtaken canary build, a dead address source or a slow GitHub export.
- The search page says once where saved places are when none is pinned. It used to list them
  all, so after the update that brought pins they looked gone.
- The What's new dialog no longer repeats its title as the first line, and ends with the
  hand-written list.
- The F-Droid index job is no longer canceled by a run that would have skipped itself. A
  push that changed the docs, or a release, could lose its rebuild to one.
- A link that names a place at a coordinate opens that coordinate under the name when the
  search finds nothing near it, instead of a namesake far away.
- Typing in the search box on a physical keyboard works past the first letter. The first key
  press turned D-pad mode on, which disabled a field that had been focused by a tap.
- A `geo:` link's zoom (`?z=17`) is honored. A second pin drop after it cleared the zoom, so
  every such link opened at the zoom the map already had.
- A turn that stays on the same street is said as "Turn right", not "Turn right onto" the
  street the car is already on.
- Settings > Appearance > Directions language sets the language of turns and the voice apart
  from the menus (issue 701). The banner and the speech share one `NavStrings`, so both follow
  it.
- "AMOLED black" with "Material You colors" keeps its black backgrounds on Settings and the
  lists. The wallpaper's scheme replaced the whole theme, so the two together looked like
  Dark (issue 709).
- "Open now" asks Google for the places open now. It only thinned the 60 results already
  fetched, which late at night left two or three of them, some far away.
- Low-RAM detection also covers a 32-bit process, a 128 MB heap class and a 2 GB phone
  (pull request 706).
- An off-route fix while a stop edit is being routed no longer cancels that replan and starts
  another: the replan is timed from its own start.
- The version line is 0.5, from the stable that carries the new look and Google-line driving.
- "Release now" (`release.yml`): one manual run cuts a nightly from main, or cuts and
  promotes it to stable with its What's new list. Two separate dispatches could promote the
  previous day's build.
- Tilting the map no longer re-lays out the basemap twice per tilt: once shown, the 3D
  buildings fade by opacity instead of being hidden.
- The house-number box stands still where an address overlay draws the numbers. Moving it
  there re-laid out every basemap tile for nothing.
- Dragging a point of a drawing uploads that drawing alone. Each move used to re-upload every
  saved shape.
- Zoomed far out in a drive, a slide of the route's cut piece no longer runs 40 blocking tile
  queries.
- A place starred or put in a list from a map label before its listing loaded, or offline,
  takes its listing when it is next opened online or its label is tapped again, under the name
  it was saved with. It used to reopen as a name on a point for good.
- A My Maps import compiles its patterns once and fetches with a 90 s deadline; a large map
  parsed slowly and could be cut off by the shared 12 s timeout.
- A drawing's typed name survives another sheet taking the bottom slot (`DrawState.name`).
- With Google off, a driving route no longer cuts through a farm or forest track. The open
  router treats an unsigned track as a slow road; a route that drives through one is replaced
  by the other open service's car route. Trips with stops are checked too.
- A turn-now between two close turns is no longer held back by a line being prepared ahead:
  the voice thread is raised while it finishes that phrase.
- A GPS fix that leaps away from a poor GPS fix goes through the outlier hold again. Taken as
  is, one multipath leap moved the dot and the guidance and held them there for two more fixes.
- A reroute over a downloaded region no longer waits out the open router's 6 second timeout
  before handing back the phone's own route.
- Whether a turn gets a street name no longer depends on the order a map tile lists its
  streets in: two streets about as close leave it bare either way. The last stretch of a trip
  is found by the length of Google's line, not by the distance Google states.
- A Google Maps directions link with several places opens as a trip with its stops, and a
  whole Maps address pasted into the search box opens as a link instead of being searched as
  text. A trip planned on a desktop now carries over, with the points dragged onto its route.
- A stop added from the "Stops" sheet comes back to the sheet, so building a trip no longer
  goes through the menu to reorder (issue 702).
- The first run asks about plate cameras on the same page as the Google question: route
  around them, and warn near them. Both start off.
- A pinch that twists zooms (it did nothing below a fast pace), and a pinch can turn the map
  in the same gesture. A small turn of the browse map goes back to north.
- A voice of another language than Vela's says on its row that it is not the one heard
  (issue 701).
- Pinching out during a drive flattens the camera (`navTiltCap`), which ends the half-second
  stalls of a tilted city-wide view. Zooming back in tilts it again.
- Settings > Offline maps no longer grows a tall empty box in languages with long button
  labels (issue 698); the cache sizes are read off the main thread.
- Small fixes from the October audit: the cut veil takes the palette's land color, a classic
  `daddr` link keeps a plus code, "Place icons" applies at once, the Street View preview goes
  with its sheet, and unticking "just this area" no longer ticks the whole region.
- "Traffic-light guidance" works: the switch is read, the lights are marked on the route, and
  the voice names only the ones still ahead. Since July the switch had done nothing and the
  lookup ran on every drive unused.
- A list with one place reads "1 place" (`lists_place_count` and `map_save_list` are plurals
  in every language file).
- The current road name shows a named freeway by its number, and adds the compass direction
  the signs gave ("I 80 E").
- A list can have a sound that plays when a drive passes one of its places (`PassAlerts`).
- Several places can be selected in a list or in Saved places, then removed or moved to
  another list.
- The arrival card of a drive offers "Save parking spot", and a simulated drive ends on the
  arrival card as a real one does. The parked car's sheet shows its distance and how long ago
  it was saved.
- Screenshots retaken with the current interface, in the README and on the site.
- Docs pass. The maintainer notes were cut to rules and traps. The dated log they replaced is
  in the git history of `CLAUDE.md`.
- Sheets and Settings pages slide in and out and follow a back swipe (`ui/SheetTransition`,
  pull request 672).
- A car with an instrument-cluster display gets its own Android Auto session
  (`ClusterSession`). Such cars crashed Vela before.
- The first run asks whether to use Google and says what each answer gives and sends, before
  the map loads. Settings > Privacy lists every Google switch in one place, and the first run
  can open the same list. The welcome page no longer claims searches stay on the device.
- The app's own baseline profile ships. The generator used to stop at the welcome screen, so
  no run had recorded the map, and an ignore rule kept the file out of git.
- D-pad: the static audit passes and runs in CI. Twelve text fields no longer trap focus, the
  default route chooser opens on the Drive tab, and a tap-to-close scrim is no longer a focus
  stop.
- Android Auto fixes found on the Desktop Head Unit: the map froze after a screen change until
  the old surface was collected, the turn card was missing because maneuvers carried no icon, a
  drive started on the phone never opened the car's drive screen, and the car ignored the
  simulated location.
- The places bake removes closed places: rows that Foursquare, OpenStreetMap tags or
  Wikidata mark closed (SPEC 5.2).
- Roads draw near their real width at street and navigation zoom, bridges and tunnels
  included, and street names repeat every 140 px (`ROAD_NAME_SPACING_PX`, was 250) so each
  block is named. Pans measure the same on a Pixel 4a. Dial `roadWidthScale`.
- Driving routes follow Google's line, and the steps come from open data (`HybridRoute`).
  Where Google's line and the OSRM route share the road the steps are OSRM's. Where they
  differ, the stretch is map-matched on FOSSGIS Valhalla (`ValhallaRouter.match`), then named
  from the map tiles, then given bare turns.
  Google knows about closures and traffic. A wrong street name is never shown.
- The updater treats an install as set up for the car when either install record names Play
  (`InstallSource.setForCar`). Which record the car reads has changed between Android Auto
  versions.

### September 2026

- Reroute on the phone first. When a downloaded region covers the trip (`RouteEngine.covers`),
  an urgent reroute starts the on-phone route beside the open router and takes it if the
  open router has not answered in 2.5 s (`PHONE_FIRST_ONLINE_WAIT_MS`).
  The online route returns through the existing recheck and the faster-route offer, so no
  new latch was added.
- Camera detours look at every candidate route, under one budget of `CameraDetour.MAX_REQUESTS`
  (6) requests a trip and 4 a route. A cluster within 60 m of one already tried is skipped.
  The avoid-cameras re-rank costs no requests and the detour pass does, so they stay two
  switches.
- "Try side streets around cameras" (Settings > Navigation > Cameras, off by default). A via
  150 m to either side of a camera cluster lets the router find a parallel street. A
  candidate is kept when its camera count drops and its cost stays inside the detour limit.
  Opt-in and capped because it multiplies requests to FOSSGIS. With it, Google is asked for
  a trip through its stops, so a trip with stops has traffic-aware times.
- Grid cells in the app: downloads by 0.5 degree cell (`CellStore`), a cells option in
  Download an area, per-region rows in Downloaded, and per-cell updates by rev.
  The places layer mounts every installed archive the view touches. A whole-region download
  drops that region's cells, so search has no duplicate rows. Cell releases are created on
  the root commit so they sort under the app releases.
- Hidden pages send their requests through the app's own network client (`webProxy`), on for
  every install through the remote settings. "Block Google's page telemetry" is a separate
  setting, off by default.
- Transit directions with Google off, from the Transitous planner.
- On-tap options: "Live traffic only when I tap" keeps routes on the open router until Show
  traffic is tapped (`RouteTrafficOnTap`), and reviews can load on a tap (`ReviewsOnTap`).
- Place pages show the business's own posts, read from the place reply (`PlaceUpdate`). The
  separate `/maps/preview/localposts` endpoint was not needed.
- Delta updates for downloaded archives, on over Wi-Fi by default (`RegionUpdates`).
  A patch appends the changed tiles and a rebuilt directory to the PMTiles file and writes
  the header last, so the extra disk is the patch and an interrupted update leaves the old
  archive whole. A content fingerprint is checked after applying. On Kentucky a week of OSM
  edits changed 1.3% of tiles: a 4.4 MB patch against a 183 MB archive.
- Google requests go over Cronet (calibration `useCronet`). OsmAnd's bundled protobuf is
  relocated at build time so both fit. The AAR is packed from Chromium's official builds by
  `scripts/build-cronet-aar.sh` and hosted on the `cronet-runtime` release.
  Maven's Cronet had stopped at version 143.
- A place tap's first photos and its details come from one plain request each, with a retry.
  Photos carry dates. Reviews still come from the hidden page.
- Landmark fame by language count. The bake adds the number of languages OSM names a
  landmark in to its notability, so a famous landmark with a small footprint keeps its place
  against large parks.
- Dense-city frame rate. The one-set dial (`placesOneSetRev`, default 20260923) hides
  Liberty's `poi_r*` layers over archives that carry OSM's landmarks. New York on a Pixel 4a
  pans at 36 to 58 fps (was 20 to 37), Tokyo at 35 to 58 (was 20 to 45), Davis at 52 to 59
  (was 43 to 59). Earlier in the month the Google places source got a higher GeoJSON maxzoom.
- "Use Vela without Google" (Settings > Privacy, `ui/GoogleFree`, mirrored into `NoGoogle`).
- The navigation notification is an Android 16 live update, with the route as a progress bar
  (`NavigationService`).
- The Google-style route chooser (`GoogleStyleDirectionsPanel`) became the default.
- The places bake merges AllThePlaces chain locators and OSM business nodes into the
  Overture rows.
  Of Overture's 2,693 Davis rows, 1,537 came from Meta and 30 from AllThePlaces, so a
  business with no Facebook page or Bing entry was missing.
- GraphHopper retired. Offline routing is OsmAnd's router over `.obf` region files
  (`ObfRouteEngine`), which also supplies the speed limit and romanized road names.
  For the same extract the obf routing section is about a quarter of the GraphHopper graph
  (Berlin: 26.9 MB against 105 MB). Avoid options are router parameters with no baked
  profiles, and bike and foot profiles come with it.
- Region downloads include the basemap, baked per region with planetiler.
- Avoid tolls and highways work online: Google's directions request carries the flags
  (`DirectionsPb.withAvoid`).
- Architecture review items: route provenance as one field (`Route.source`), the shared
  `HiddenWebView` base, `NavController`, and the search gates (SPEC 2).
- A single-place Google Maps short link shared to Vela opens the place.
- `-PappId=<id>` builds Vela under another package id, for the Android Auto ownership
  experiment and for side-by-side test builds.

### August 2026

- Every country that Geofabrik subdivides has sub-region rows in the catalog
  (`<country>-sub`), and the bake workflows take a list of groups.

### July 2026

- Street View in the app. Vela finds the nearest panorama, fetches the image tiles and draws
  them on a sphere (`PanoramaView`, `StreetViewParser`), with walk arrows, the capture date
  and a spot's older captures.
- Share to Vela from any app's share sheet (`MapViewModel.openSharedText`). A Google Maps
  list link imports the list, a `geo:` or maps link opens like a deep link, and other text is
  searched.
- Transit on open data. Transitous is the first source for departure boards, stop icons and
  the stop timeline of a run. Google keeps transit directions for its traffic-aware times.
- The posted speed limit beside your speed, from OSM maxspeed.
- Avoid tolls and avoid highways as sticky chips in the route chooser, honored by the
  on-phone router. Online came in September.
- Cycleways draw in teal (`vela-bikeroutes`).
- Every place draws as a small category-colored dot under the icons, so a place that loses
  the icon collision stays visible.
- Map labels in Roboto from a self-hosted glyph pack (`scripts/build-map-fonts.sh`,
  `ui/map/MapFonts`), with plain Noto as the fallback.
- Voice search on the phone: a downloadable Whisper tiny model (about 58 MB) on the same
  sherpa-onnx runtime as the voice. An installed voice-input app is the alternative.
- The in-app updater, settings to hide reviews and skip photos, and a 3D buildings toggle.
- Android Auto: Vela in the car launcher with the map, the puck, the route, the maneuver
  card, search and route start.
- Save my parking spot: a long press on the locate button, a chip while one is set, and walk
  directions back to it.
- Google Maps saved lists import from a pasted share link, with the owner's notes. Local
  lists with icons, colors, notes and file backup.
- D-pad operation across the whole app (`docs/dpad.md`).
- Whole-region offline place packs: a CI-baked SQLite file of the region's OSM places,
  addresses and streets, rebuilt monthly and updated in place through row-level deltas.
  Typed addresses geocode offline: exact, interpolated, then the street.
- A temporary closure set by the owner shows as a banner (`Place.temporarilyClosed`).
  A place closed by a paper sign on the door has no signal anywhere in Google's data.
- Open building and house-number overlays: Microsoft footprints and OpenAddresses numbers as
  per-region PMTiles (`OverlayTileStore`), streamed where OSM is thin and downloadable.
  Traffic lights and stop signs at close zoom, now from baked road features.
- The voice library: about 40 Piper voices to download and switch between. The voice runs
  in-process on sherpa-onnx; the default is HFC Female.
- Guidance noise cut: the lane diagram shows within `LANE_SHOW_M` (800 m) of the maneuver,
  and the "then" line only when the next maneuver follows within `COMPOUND_M` (500 m).
- Slower alternates show "+N min" in the route chooser.
- Multi-stop trips: add, reorder, a spoken arrival at each stop, and reroutes through the
  stops not yet reached.
- Photo category tabs in the gallery (All, Menu, Food and drink, Vibe), from the place
  page's own tabs (`WebPhotoFetcher`).
- Google's reviews page in a WebView (`ReviewsPanel`), carved, themed and locked to that
  page. Reviews moved from the reviews RPC to a scrape of the place page
  (`WebReviewsFetcher`), which also carries each review's photos.

### June 2026

- The open router (OSRM) became the route source, with street-named steps, highway numbers,
  exit numbers and sign text, and Google added traffic. Replaced in October by the hybrid
  route.
- Offline routing on the phone, first on GraphHopper with one graph per region, baked by a
  CI matrix and hosted on a GitHub release. The smallest region that covers the trip is
  used. Replaced in September by the obf engine.
- A per-lane diagram from OSRM lane data, and highway and exit shields on the turn banner
  (`parseRouteRef` infers the network from the ref prefix).
- Traffic colors on the route line, from the congestion spans in the directions reply
  (`Route.trafficSpans`). The whole-map traffic layer moved to a setting.
- Popular times on the place page.
- The typical travel-time range ("usually X to Y") from the directions reply
  (`Route.typicalRangeSeconds`), shown for a future departure.
  A per-departure prediction is not available (see Dead ends).
- "People also search for", attribute chips and the reserve, order or book button on the
  place page.
- A custom origin: the From row in the route chooser is editable, with "Your location" to
  reset.
- Diagnostics: a local breadcrumb log the user exports by hand (`core/diag/DiagLog`).
- Trip recording and replay (`TripStore`, `TripLog`). A trip stores the route that was
  driven, so a replay follows the same line.
- The offline navigation auditor (`core/nav/NavReplay`, `TripLog.audit`) replays a trip's
  fixes through `NavEngine` and reports silent turns, early announcements and wrong card
  distances.
- Building footprints visible: the tiles already had them, colored almost like the land.

## Dead ends

Things that were tried or investigated and do not work. Each has the reason, so nobody tries
it again without new evidence.

### Data Google does not give a logged-out session

- Live traffic incidents along a route (crashes, closures, construction). The directions reply and
  the driving page carry none. The traffic layer reads the icon list of the web map
  (`/maps/vt`, `!4e3`), which gives a place and a kind for each tile, and no road or length. The
  vector form of the traffic tiles (`!4e1`) is scrambled and is left alone. Waze's `live-map/api/georss`
  feed is behind reCAPTCHA scoring: four approaches in August 2026, all 403. Official
  government feeds remain, one region at a time (ROADMAP).
- Live busyness ("busier than usual"). Stripped from every anonymous reply. The typical-week
  bars are all that arrives.
- Questions and answers on a place page. The logged-out page renders no such section.
- A "recently opened" badge. It is absent from every anonymous reply, for a month-old business
  too.
- Photo uploader names. The gallery reply has each photo's URL, date and source tag and no
  name. Google's viewer does a profile lookup per photo.
- EV charger detail (price, kW, plug availability). A charging station comes back with its
  type marker only, where a gas station carries its price. OpenChargeMap would be the open
  source for it.
- A per-departure ETA. The directions reply has no time-of-day curve, the web client's
  request has no time field, injected fields are ignored or return 400, and the page's
  "Leave now" menu does not open for a script. Six attempts. One capture from the Android
  Google Maps app with "Depart at" set would reopen it.
- The old reviews RPC (`listentitiesreviews`). It never returned a reviewer's photos, and
  since July 2026 it returns 404 for everyone. Do not recalibrate it.
- A native review feed. The request Google's page makes (`qv9Egd`) carries a token that the
  page's script mints per request (`X-maps-bgkey`). Without it the reply is empty or holds
  five reviews. Reviews stay on the page scrape and `nativeReviewFeed` stays off.
- Result filters on attributes other than wheelchair access. Vegetarian, reservations and
  the like exist only in each place's About data, so a result list cannot be filtered on
  them.
- A menu link button. The menu URL is in one reply and missing from the next for the same
  place, and its path will not pin. The gallery's Menu tab covers the need.
- Gallery videos. A busy place's 50-photo gallery carried none. They would need a separate
  source and a player dependency.
- Photo dates mined from the place page's embedded state. It holds no photo URLs when the
  page is walked.
- Reviews in an iframe. Google sends `X-Frame-Options: SAMEORIGIN`. A WebView works.

Once listed as dead and since fixed. Do not trust older notes that say otherwise:

- Popular times. Google answers a place's first request stripped and the repeat in full.
- The photo gallery request (`hspqX`) and photo dates. Both answer once the request carries
  `x-maps-diversion-context-bin` (`Calibration.rpcContext`).
- Avoid tolls and highways on Google. The flags sit in the directions request's feature
  block, where the first probes did not look.
- Street View. It works when Vela draws the tiles (below).

### Routing and navigation

- Saying Google's last turn between a parking lot's aisles. Google's directions for a business
  end with that turn as a step (the Davis Food Co-op from downtown Davis, December 2026: a bare
  left 26 m before the end), and putting it into Vela's steps was built. Google Maps itself, on
  a mock drive along that same line, said "Then you'll turn right into the parking lot", "Turn
  right into the parking lot" and "Davis Food Co-op is on the right", and nothing for the aisle
  turn. Vela already leaves it unsaid, as Google does.

- Always snapping a route through sampled points of Google's line. With dense OSRM vias, a
  via that lands on a turn is swallowed and about 1 named turn in 10 is lost. A sampled
  point on a flyover or the far carriageway makes out-and-back spurs and loops. The hybrid
  route map-matches only the stretches that differ.
- OSRM `/match` on the public server. It accepts 10 coordinates and answers `TooBig` beyond
  that. At that spacing its confidence is about 0.01.
- Naming turns from map-tile street names by thresholds alone. Over 90 routes in six cities
  no setting reached zero wrong names: the best had 5 wrong of 350, with the cross street's
  name landing on the turn. Tiles are used after the map match, in strict mode.
- Saying a stated turn as a slight one where Google's line has no corner. A router states a turn
  from the angle at the junction's node, so a road that leaves a junction and then curves away
  reads "Turn right". The rule tried: a plain left or right becomes a slight one when no two
  consecutive 20 m stretches of the line differ in heading by 56 degrees, from 20 m before the
  step to 70 m past it. It fixed the captured case (50 degrees, against 62 or more at 18 of 19
  real turns on that drive) and changed 20 of 186 stated turns on the 39 stored routes, most in
  London, Paris and Prague, none of them looked at. A second test, the line still on its
  approach heading 10 to 30 m past the step, flipped within 5 m of where the step was placed.
  Dropped until someone looks at those 20.
- `exclude=` on FOSSGIS OSRM. Rejected for toll, motorway and ferry. Avoid options go to
  Google online and to the on-phone router offline.
- GraphHopper as the offline engine. It worked from June to September 2026. Its graphs were
  about four times the size of the obf routing data, avoid options needed profiles baked
  into every graph, and a trip had to fit inside one region's graph. Its map matcher was
  meant to name Google's line and never shipped.
- Other engines for the phone, compared in June 2026. Valhalla has no maintained Android
  binding that exposes map matching, BRouter's data has no street names, and Mapbox needs a
  token.
- Stop signs filtered by distance to the driven line. A clustered sign sits at the
  junction's center, so an 11 m gate removed nearly every sign. Gate by the node's direction
  tag or the way it belongs to.
- A route progress bar scaled to the whole remaining trip. On a long drive every nearby mark
  collapses into the bottom pixel. The bar shows a 5 km window (`RouteBar.WINDOW_M`).
- Subtracting a noise floor from accelerometer samples in the speed filter. It weakens a
  real brake by the same amount. `SpeedKalman` applies a suppression gain (`ACCEL_NOISE`).
- Frame drops at the start of a drive. Deferring the declutter, slowing the zoom, hiding
  Vela's symbol layers until the fly-in settles, tile workers at background priority and
  skipping the overview fit each gained nothing. Holding the open places layers back for the
  first 7 s did (`NAV_PLACES_HOLD_MS`).

### Places data

- Closing chain branches that are missing from the chain's own locator. Locator data is
  incomplete per brand: 7 points for a brand with 11 open stores in the test box, so the
  rule demoted open stores. Built, measured, removed.
- Closing places whose website is dead. In the District of Columbia dead links ran 18% for
  doubtful places and 16% for confident ones, so a dead site says nothing.
- Overture's `update_time` or confidence as a sign of life. `update_time` is the import
  date: a rule that spared recently updated rows spared 1,473 of 1,527 closed ones in the
  District of Columbia. Closed restaurants sit at confidence 0.92 to 0.99. A higher confidence
  floor (#914) would keep the phantoms: 99% of the Delaware box's Microsoft-only and
  Foursquare-only rows score 0.75 or more. The bake drops by supplier instead (SPEC 5.2).
- One row per unbranded name in a region (#742). Overture gives many chains no brand: with the
  address-twin and single-supplier rules applied, 816 unbranded names still repeat across
  Delaware at points over 150 m apart (2,297 rows), Walgreens, LabCorp and USPS among them.
  The bake folds by name, street address and postcode instead.
- Merging Microsoft's footprints into the basemap archive. Only 12% of Delaware's Microsoft
  footprints are in OSM, and the merged archive is 42.4 MB against 42.5 MB for the two
  apart. The render-time coverage gate also has to stay while the online basemap is
  OpenFreeMap's.
- Parcels. Per-county scraping, a backend and mixed licenses. Out of scope.
- OpenStreetMap France's extracts as a second source when Geofabrik refuses a runner. Their
  robots.txt asks automated clients not to download, so the bakes do not use it. A refused job
  fails fast and the conductor retries it on another runner (SPEC 7.3).
- Bulk map features from public Overpass, per viewport. Nominatim's maintainer asked Vela
  off public Overpass for bulk work. Road features are baked per region, and any remaining
  query goes through `OverpassEndpoints.run`.

### Map and frame rate

- Measuring map frame rate with `dumpsys gfxinfo`. The map draws on its own GL thread, so
  gfxinfo reports zero frames for a pan that stutters. Use `debug.vela.fps` and
  `scripts/map-fps.sh`.
- Swapping the `poi_r20` layer's `in` filter for a `match` lookup. No change. The cost is
  the layer.
- `zstd --patch-from` or block sync for archive updates. Both build a new file, so an update
  needs about twice the archive's size free. The shipped patch appends in place.
- `pmtiles verify` on a patched archive. It rejects the file because the header lengths no
  longer cover the dead space. MapLibre and the reference Go reader read it.
- Python's `http.server` for testing a PMTiles URL. It ignores Range and returns the whole
  body, and MapLibre crashes with "incorrect header check".
- Hiding the names of small streets in a drive to save frame time. It saves none: with every street
  name hidden the map's render thread ran 9.08 million instructions a frame on a Pixel 8 Pro against
  9.07 with them. The time goes to the number of sources and layers (SPEC 6.3, MapLibre behavior).
- Font inheritance at runtime in MapLibre. Not possible. The glyph pack is built ahead.

### Interface and voice

- Hiding the system bars under a Compose dialog. The dialog window re-asserts its
  inset-fitted parameters and strips remain. The photo gallery leaves the bars visible and
  draws a gradient under the status bar.
- Embedding Google's Street View page in a WebView. Google serves a stripped shell and it
  renders black. The `/v1/thumbnail` image endpoint returns 403; `/v1/tile` is the one that
  works.
- A wider "never load Google's pages" switch. Dropped because it reads the same as "Use Vela
  without Google".
- Kokoro and Matcha voices. Both were bundled, compared on phones and removed. Kokoro ran at
  about 0.4x realtime on the fastest test phone.

### Android Auto and distribution

- Passing the car's install check by setting the installer field alone
  (`adb install -i com.android.vending`), with a stub package named like Google's installer,
  or with the "Unknown sources" switch. The car still refuses. Re-signing Android Auto
  itself breaks its bindings to Play services and it crashes.
- Declaring another app category. Android Auto lets a sideloaded app draw on the car screen
  only in entertainment categories, and a "game" grays out when the car moves. The
  sideloaded apps that draw while driving bundle Google's unreleased car toolkit, which
  cannot be redistributed.
- The Desktop Head Unit as a test of the install check. It never asks Play, so a pass there
  proves nothing about a car.
- Wireless Android Auto adapters. They run the phone's Android Auto app and meet the same
  check.
- A Vela server that does the Google fetching, so a Play build is clean. It puts every
  user's Google requests on one address, which the per-user design exists to avoid, and it
  moves the scraping to a server under the publishing account.
- Installing the Play build and sideloading the full build over it. Play App Signing
  re-signs, so one cannot replace the other.
- A Play build that gains the Google half after review, by a remote flag or an add-on APK.
  Code downloaded outside Play and behavior that differs from what review saw both break
  Play policy, and both are enforced on the developer account.
