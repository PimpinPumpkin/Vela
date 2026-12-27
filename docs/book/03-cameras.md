# 3. Surveillance cameras

## What you see

License-plate readers (ALPR; Flock is the best-known brand) draw as purple badges, on by default.
A corner with several heads draws one badge, and from zoom 16 each head with a known facing adds
a cone showing which way it looks.

Settings > Navigation > Cameras has the switches. All but the first are off by default.

- Surveillance cameras: the plate camera layer.
- Speed cameras: amber badges for fixed speed cameras. Under it, Warn me out loud says "Speed
  camera ahead" and shows it as a heads-up card for 6 seconds.
- Avoid surveillance cameras: each route shows its count ("3 cameras on this route"), and one
  that passes fewer leads when the extra time is small. Under it, Try side streets around
  cameras builds routes on the streets beside the cameras.
- Plate camera heads-up shows a card. Say when a plate camera is ahead says "License plate
  camera ahead", or "cameras" for a group.
- Waze crowd alerts (Settings > Waze crowd alerts, map display on by default): live badges for
  police (and camera subtypes), accidents, road hazards (with dedicated pothole icon), road closures,
  and traffic jams (plus severity-colored jam polylines on the map), per-category summaries on candidate
  routes, matching badges on the road-ahead bar and Android Auto, and per-category spoken warnings
  (road closures on by default; police, accidents, hazards, and jams off by default).

A route that leads for its count says "Passes 2 fewer cameras than the fastest route", and the
alternates pane tags the route with the fewest. The Cameras chip in the route pickers' Avoid row
is the Avoid surveillance cameras switch. Flipping it fetches the routes again.

The first run asks about plate cameras on the same page as the Google question, with the badge
shown: route around them (Avoid surveillance cameras), and warn near them (the heads-up card and
the spoken line together). Both start off.

During a drive the road-ahead bar marks the route's cameras ([chapter 11](11-drive-chrome.md)).
On Android Auto each warning is also a toast. While the layer is on, the car map draws the
route's plate cameras during a drive and the ones in view with no route
([chapter 10](10-android-auto.md)).

## Where the data comes from

Plate cameras are OpenStreetMap nodes tagged `surveillance:type=ALPR`, most of them surveyed by
the [DeFlock](https://deflock.me) project. `scripts/build-flock-cameras.py` bakes the world into
one gzipped TSV of latitude, longitude, operator and facing in degrees. The APK bundles a July
2026 snapshot of 128,773 cameras, 93% with a facing, so the layer works on first launch. The
weekly file had about 160,000 by the end of November 2026.

The `flock-cameras` workflow rebakes the file every Monday at 08:17 UTC
([chapter 2](02-data-and-rebakes.md)). It asks Overpass for the whole set as CSV: 7 MB, where the
same reply as JSON is 59 MB and ran past the servers' gateway timeouts. It tries the three servers
twice, ten minutes apart. No answer, or one under 90% of the published count, keeps the published
file, so a reply cut short never replaces a full set. At launch `FlockCameras` loads the newer of
the bundled and downloaded copies, deletes a download the bundled copy has passed, then downloads
the hosted one if its version is higher. Until the file has loaded, Overpass answers
(`OverpassAlprCameras`), with a 120 m corridor for route counts.

Speed cameras are OSM `highway=speed_camera` nodes in the per-region `road-features` file,
rebaked every 30 days. The phone downloads the file for the region it is in, again when the
region is rebaked, and answers from memory (`RoadFeatures`). Overpass is asked only where no
region exists. Every live Overpass query goes
through `OverpassEndpoints`, which tries the public servers in order; when every one refuses (429
or a 5xx), none is asked for a minute, so a refusing server is not asked again on every pan. The
remote settings can replace the servers, change that minute or turn Overpass off
([SPEC 11](../../SPEC.md#community-services)).

Waze crowd alerts come from Waze's regional mobile gRPC `InsightsServingExternal/getInsightsTile`
endpoints (`WazeInsightsClient`, discovered per `2°` bucket via `GetEnvironmentDiscovery` using the
box midpoint) using an automatic guest session or optional email-verified Waze account (available on
first-run setup under "Use Google" and in Settings > Waze crowd alerts), covering
police, accidents, hazards, closures, and jams in the view (polled every 45 s while visible or
navigating) or along the active route corridor (refreshed every 60 s). The browse map draws from zoom 7
(zoom 6 when a route is active) and declutters same-category badges within 45 m. Requests carry a
persistent random `installId` UUID (`vela_waze_auth`, retained across `clear()` until app data is
cleared), a per-process `sessionUuid`, and S2 level-10 cell tokens, with no GPS breadcrumbs, driving
speed, or report submissions; turning off Live Waze alerts or enabling Use Vela without Google stops
all Waze requests while keeping offline plate and speed cameras working.

Plate camera counts and alerts make no request. Each try of the side-street pass is a full
directions request to the open router and to Google, so it is off by default and capped at six
per trip.

## How it is decided

### On your route

A plate camera is on a route when it is within 45 m of the line (`FlockCameras.along`) and faces
along it. A roadside reader sits within a lane or two of its road, so 45 m keeps out the
parallel street a block over and most of the far side of a divided highway.

`CameraFacing` compares the facing with the bearing of the nearest route segment as undirected
lines, and the camera counts when they differ by at most `MAX_AXIS_DIFF_DEG` (50). A reader
aimed at the oncoming lanes still reads your road. One aimed down a cross street does not. A
camera with no facing counts.

Counts are per head, so a corner with three heads that see the road is three cameras. The same
test feeds the avoid rule, the side-street pass, the warnings and the bar. The browse map draws
every camera.

### The avoid rule

With Avoid surveillance cameras on, `refreshFlockOnRoute` counts every route, and
`CameraDetour.choose` considers routes that pass fewer mapped cameras than the current leader
and add at most `min(25% of the fastest ETA, 600 s)` over the fastest route. It picks the route
with the fewest cameras among those that qualify, with ties going to the faster route. The
comparison uses traffic ETAs where they exist.

The winner moves to the top and is selected, and the "Fastest" tag stays on the fastest row.
When nothing qualifies, the order stands and the counts still show.

A saved route that leads the list stays there. Someone saved that way on purpose, and the camera
map has gaps that person may know about. Its row shows its count from today's camera data like
every other row, so a route with fewer cameras is one tap away. The side-street pass leaves the
saved route alone, and a detour it finds on another route goes in as the second row, not
selected. Tapping the "Avoid cameras" chip on in the route picker is a fresh ask for that trip,
and then the saved route is ranked like any other. The ask ends when directions close, the chip
turns off, a saved route is opened from the list, or the trip's end moves more than 150 m. The
switch in Settings is a standing preference and never moves a saved route
(`CameraRoutePlan.keepsSavedLead`). Vela counts again when
a saved route moves to the front, a no-toll route joins the list, or naming turns changes
a route's line. Starting a new search, closing directions, or starting a drive cancels pending
camera comparisons and side-street trials.

### Side streets around cameras

The avoid rule only chooses among routes the routers offer. Try side streets around cameras
(driving only) makes new ones in `tryCameraDetour`:

1. Each route that passes cameras, in list order, has its cameras grouped into clusters of heads
   within 40 m along it. The first `MAX_CLUSTERS` (3) are used, skipping any within
   `SAME_CLUSTER_M` (60 m) of one tried on an earlier route.
2. Each cluster gets two points, `OFFSET_M` (150 m) left and right of the road. That reaches the
   next street in a city block, and on a rural road with nothing beside it the point snaps
   straight back.
3. The trip is requested through the left point, then the right if the left did not help, merged
   into your stops in travel order. A result is kept when it passes fewer cameras inside the
   avoid rule's cap, and the next cluster builds on it.
4. Requests stop at `MAX_REQUESTS_PER_ROUTE` (4) per route and `MAX_REQUESTS` (6) per trip.
5. The leader and each route's best result go through `CameraDetour.choose`, and the winner goes
   to the top, or second under a saved route that keeps the lead.

The code has no road network and relies on the router's snap. A point that lands on the same
road returns the same route and fails on its count. Each try is a multi-stop trip, so its time
includes live traffic through the point. Logcat tag `VelaFlockRoute` prints the counts and each
try.

The kept route carries its waypoints (`Route.detourPlan`), and a drive started on it holds them
as silent stops ([chapter 4](04-navigation.md)). Traffic rechecks route through them, so a
fresher route keeps the detour. A reroute drops them and takes you on from where you are, and
that route is not checked for cameras. They are never spoken or listed, and a stops edit keeps
them.

### Evading Waze police

The opt-in Evade police option (Settings > Waze crowd alerts, the driving route chooser's Police
chip, and in-drive Drive options, off by default, preference `waze_evade_police_on`) applies the
same `CameraDetour.choose` budget (`min(25% of fastest ETA, 600 s)`, tunable via `wazeEvadeShare`
and `wazeEvadeMaxS`, with kill switch `wazeEvadePolice`). `WazePoliceAlerts.policeAlongMeters`
matches police reports within `45 m` of the route while skipping the first and last `200 m`. When
`150 m` side-street probes snap back onto the same road, `tryClusterDetour` falls back to
`CameraDetour.widerPair` (`320 m` offset shifted `250 m` upstream) and rejects immediate U-turns.
During an active drive, `NavController.fetchAndProjectRoutePolice` watches for newly reported
police `600 m` to `20 km` ahead (`120 s` cooldown, up to 3 probes), verifies diverging candidates
against Waze along their own corridor, and offers reachable bypasses through `FasterRouteCard`,
voice, and Android Auto while preserving any winning waypoints as silent stops in `Route.detourPlan`.

### The warnings

The card and both voices share `CameraAlerts.due`. The default lead distance is speed times
`LEAD_SECONDS` (12), clamped to `MIN_LEAD_M` (150) and `MAX_LEAD_M` (600), because 200 m is
ample in town and two seconds on a freeway. Nothing fires below `MOVING_FLOOR_MPS` (2.0). An
alert fires once per route, never for a camera behind you, and the nearest wins when two are
due.

"Alert trigger distances" under Settings allows overriding the dynamic calculation with fixed
lead distances in meters (200 m, 300 m, 500 m, 750 m, 1000 m, 1500 m, or custom meters 50–3000 m),
both as a global default and overridden per alert category (speed cameras, plate cameras, police,
accidents, road hazards, closures, jams).

Plate cameras are projected onto each driven route once, from memory, and heads within 40 m
along it become one alert in the plural. The projection is keyed on the route's ends and length,
so a traffic refresh of the same course does not repeat an alert. A drive started right after
launch waits up to 60 s for the dataset. The card shows for 6 s. Both switches work with the map
layer off.

The speed camera warning needs the Speed cameras layer on and shows the same card. Its cameras
come from a 150 m corridor of the road-features file and must project onto the route within
40 m. They carry no direction.

A warning turned on mid-drive applies to the current route at once. Spoken lines follow the
voice's three modes: On speaks the line, Alerts only plays a two-note chime in its place, and Off
says nothing. A recorded-trip replay raises no camera alerts.

### With no route

Driving mode, the car screen with no route, and a drive on the car screen with no phone
navigation to warn about it give the same warnings from the location fixes (`AheadAlerts`), so
the car gets them with the phone locked. With no route the look ahead is a straight line 1.2 km
along the car's course and 60 m wide. On a car-screen drive it is the next 1.2 km of the route,
with the route's own 45 m and facing test. The look ahead is read again every 4 seconds or
150 m, and each camera is announced once however often it is read. A camera past a bend ahead of
the straight line is not seen until the bend is behind you. Speed cameras come from the
downloaded road-features file only. The rules are in
[SPEC 4.7, Alerts from the fixes](../../SPEC.md#alerts-from-the-fixes), and the drive's layout is
in [chapter 11](11-drive-chrome.md#driving-mode).

### On the map and the bar

Nothing is fetched or drawn below zoom 11 (`FLOCK_MIN_ZOOM`). Badges appear from zoom 13 while
browsing and from zoom 11 with a route up, so a route overview shows its cameras. Heads within
`FLOCK_CLUSTER_M` (40 m) share a badge. Badges always draw, and street names move aside. A badge
within 25 m of a drawn light or stop sign shifts up and right so both show. The map takes at
most `CONTROLS_ONSCREEN_CAP` (400) heads, nearest the center first.

With the route chooser open or a drive running, the layer shows only the cameras on the shown
routes. That set is computed once per set of routes, so moving the view costs nothing. During a
drive, badges hide with the other icons while the map swings through a turn and come back when
it settles (Settings > Performance > Simplify the map in turns, on by default).

The road-ahead bar marks a plate camera within 40 m that passes the facing test, and a speed
camera within 40 m. [SPEC 4.9](../../SPEC.md#49-road-furniture-cameras-and-alerts) has the
remaining thresholds.

## Limits

- Coverage is what volunteers have mapped. A removed camera stays until someone edits OSM. Speed
  cameras are fixed installations from OSM; live police traps and patrols come from Waze's
  community alerts.
- A camera with no direction tag counts on every pass, which over-counts. A node tagged with
  several directions keeps only the first (`norm_direction` in the bake script).
- Neither Google's directions nor OSRM accepts an area to avoid, so the avoid rule picks among
  offered routes, and a heavily covered corridor often has none inside the cap. To steer by
  hand, long-press the map while planning to route through that point.
- The side-street pass is greedy and shares six requests across routes, so with three routes
  that pass cameras the later ones may get one cluster or none. Where no parallel street lies
  within about 150 m, nothing is offered.
- The road-ahead bar reads the map layers. With a layer off it has no marks of that kind, and
  speed camera marks come from the padded view box, so one farther along the route is missing
  until the view reaches it. The alerts use per-route sets, and giving the bar those would close
  the gap.
- Warning about speed cameras while driving is restricted in some countries, so the spoken
  warning is its own switch.
