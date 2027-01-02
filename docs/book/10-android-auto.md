# 10. Android Auto and the car screen

## What you see

Connect the phone to a car, by cable or wirelessly, and Vela can appear in the car's launcher as a
navigation app. It opens on the map. From there you search or pick a saved, recent or nearby place
(gas, charging, food, coffee, parking), preview up to three routes with their times, and start the
drive.

The drive screen is the map with your arrow and the route, a turn card with lane arrows, the
arrival estimate, and two round buttons, mute and end; pausing and the search along the route are
done on the phone. The host's trip card has its own X that ends the drive too. End is a plain
button so that in the compact layout, where the host sets the strip's primary action beside the
trip card, the card's X is the only one. At the destination, when the phone shows its arrival card, the car's turn card
becomes "You've arrived" with the place's name and address, and the buttons become Save parking,
which saves where the car is as the phone's parking button does (offered after a drive, with that
button on), and Done, which ends the arrival on the phone too. A second row on the map recenters and shows the rest of the route. The posted limit sits in
the bottom corner when Vela knows it, with the next limit change on the route and its distance
beside it when "Show upcoming speed limit changes" is on; your speed sits beside it only if "Your
speed on the car screen" is on under Settings > Android Auto, since the car has a speedometer of its
own. "Lane guidance on the car screen", on the same page and in the car's settings, turns the lane
arrows off.
The turn card then does not grow as a turn comes near, which would make Zoom to the next turn pull
back out.
With "Road ahead bar on the car screen" on (Settings > Android Auto, off by default, apart from the
phone's bar), a strip on the left of the map, beside the cards, shows traffic and upcoming lights,
stop signs, crossings, humps, cameras and limit drops. In that corner it is narrow, which is why it
waits to be asked for.

The car opens on the map alone, the way Google Maps' car screen does: tilted, turning with the
car (parked too) and zooming out with speed, with the limit sign in the corner and Search, a list
button, Saved and Settings along the top. The list button brings up Home, Work, the recents and
nearby categories beside the map, and the car button on that list puts it away again. Search
with nothing typed lists the same destinations with their addresses, like Google's Recent tab.
With "Turn the map as you drive" off on the phone, or "Keep north up" on, the map stays north up. The traffic layer from the phone's map shows here when
it is on, and the car's settings have a switch for it.

While the car shows Vela, the phone shows a card in place of its map, as Android Auto and CarPlay
apps do: "Vela is on your car screen", the next turn in large type during a drive, and "Show map
here", which brings the phone's map back until the car disconnects. The map comes back by itself
when the car disconnects. A switch that keeps the map every time, "Show the map on the phone too",
is on the Settings > Android Auto page, with the switches that change only the car screen.

Whether Vela is listed depends on how it was installed. Android Auto refuses an app that Google
Play does not own, and Vela is not on Play. [The install gate](#the-install-gate) says what is
known. [docs/ANDROID-AUTO.md](../ANDROID-AUTO.md) is the user guide.

A car that runs Android itself (Android Automotive) involves no projection. Vela runs there as the
ordinary app and can fill the map panel on the car's home screen.

## Where the data comes from

Android Auto projects. The phone does all the work and the head unit shows what the phone's
Android Auto app sends it. Vela's car code is a service inside the ordinary app
(`VelaCarAppService`), bound by Android Auto when the car connects.

- The car screens use the phone's own navigation session, location provider, map data source,
  saved and recent stores, voice and router, handed to them as `CarDeps`. The car has no routing
  or guidance logic of its own. [Chapter 4](04-navigation.md) covers the drive.
- The map is the phone's map look (Vela's own, or one of OpenFreeMap's) on OpenFreeMap vector
  tiles, with the font-patched style file when the phone has one, rendered by MapLibre on the
  phone. A look picked on the phone while the car is connected shows on the car within a second.
  Tiles inside a downloaded region
  are read from that file through the phone map's hook (`LocalBasemapTiles`). With no internet the
  whole map comes from the downloaded files ([chapter 8](08-offline.md)).
- Routes come from the phone's directions call ([chapter 5](05-routing.md)). Search and nearby
  places come from the phone's search ([chapter 6](06-search.md)).
- Lights, stop signs, level crossings, speed humps and speed cameras along the route come from the
  phone's navigation controller through `CarBridge`, or are loaded by the car map itself when the
  phone app was never opened: the region's road features file, else Overpass. Plate cameras come from the bundled camera
  set ([chapter 3](03-cameras.md)): along the route during a drive, and those in view with no
  route.
- The speeding and camera alerts with no route run from the fixes in a holder of their own,
  `DriveAlerts`, which the car screen's location feed hands its fixes to as well as the phone's map.
- The speed limit comes from where the phone's badge reads it: a downloaded region's routing file,
  else the speed-limit tiles Vela streams ([chapter 8](08-offline.md)). The car looks it up
  itself (`CarRoadLimit`), so the sign shows with Vela never opened on the phone.

## How it is decided

### What Vela declares

Vela is a navigation-category templated car app. The manifest declares `VelaCarAppService` with
the `androidx.car.app.category.NAVIGATION` and `FEATURE_CLUSTER` categories,
`automotive_app_desc.xml` with `<uses name="template"/>`, the `NAVIGATION_TEMPLATES` and
`ACCESS_SURFACE` permissions, and `minCarApiLevel` 1, the oldest car API. A second intent filter
takes `androidx.car.app.action.NAVIGATE` with a `geo:` URI. A URI with coordinates opens on a
route preview to them. A free-text query (`geo:0,0?q=Starbucks`) opens the car search with the
query filled in and its results loading, the way a submitted search does. The landing sits
under it. Text in the car search, typed or said into the host's mic, is read for commands the
way the phone's search reads it ([chapter 6](06-search.md#query-intents)), so "drive to X"
previews the route to X.

A templated app hands the host a template (a list, a search box, a navigation screen). The host
draws it in the car's style and enforces its limits, such as six rows in a place list. The app
draws only the map, on a surface the host provides.

The host validator allows any host (`ALLOW_ALL_HOSTS_VALIDATOR`). The sample allowlist rejects
head units it does not know, and Vela then shows in the launcher and refuses to open.

### One navigation loop

The process has one `NavSession`. The phone's view model and the car session both feed it, so a
route started on the phone shows on the car and the other way round. `VelaCarSession` watches the
session and opens the drive screen when a drive starts, whichever side started it. A car that
connects in the middle of a drive opens on the drive screen, with the landing under it.

Each projection is a `VelaCarSession`. It collects fixes from the location provider and passes
them to the session under the phone's gate: GPS provider only, accuracy 50 m or better. They go
through the same position filter as the phone's fixes, with their accuracy and course, so a
reflection off a building at a red light does not reroute the car either. While the phone app is
open its feed is the drive's and the car's stands down; each fix reaches the engine once. This is
the feed under Android Auto, Gearslip and myCar alike. With
"Simulate my location" on, the pinned point counts as the fix, and a demo drive started on the
phone moves the car's arrow too. Guidance
therefore runs with the phone's screen off and the app never opened. In that case the service
does what the phone's view model would have done: it starts the voice the phone would (the saved
engine with the Vela voice attached, its speed and volume, through `GuidanceVoiceSetup`), applies
the "Spoken directions" setting, and opens the downloaded place packs. Without the voice started,
every line would wait for it and the car would stay silent.

A car can connect before Vela was ever opened on the phone, so location was never asked for. Both
location collectors, the session's and the map's, wait on `CarLocationAccess.granted`. The landing
list leads with an "Allow location" row that raises Android's permission prompt on the phone, and
the map shows the whole world until the first fix.

### Location with the phone locked

Android counts an app whose only screen is the car's as in the background. With location allowed
only while in use, it stops that app's fixes once the phone locks, unless the app runs a
foreground service of the location type or its host passes on its own access. The Car App
Library's reference says to run one. Without it the car map's position stops a little after the
phone locks whenever no drive runs.

So the car session starts `NavigationService` as soon as it has the location permission
(`holdForCar`), and the service runs until the session ends. It shows one quiet notification,
"Connected to your car", on its own silent channel, "Car connection". It asks for no location of
its own: it keeps the process allowed to receive the fixes the session and the car map already
share. A drive turns the same notification into the drive's card. The drive's end, or an arrival
with the car still up, turns it back, as the car screen goes back to its landing. With no car up an
arrival leaves the dismissable arrival card, and once neither a car nor a drive is up the
service stops. `NavServiceMode` holds those rules. The car card and the drive's card are the same
notification, so there is never one of each.

Android decides when the service starts whether it may read location. Started while the phone is
in hand, with Vela or the host on screen, it may, and it keeps that through the lock. A car that
connects with the phone locked in a pocket is the hard case: from Android 11 the service then
starts without location, and from Android 12 it may not start at all, unless Vela may use location
all the time and its battery use is unrestricted. Opening Vela on the phone starts it again, this
time with location (`MainActivity.onStart`), and from then on the car keeps its position with the
phone locked. Android 10 has neither limit.

Vela asks for location all the time where it matters, not at setup, since most people never
connect a car. While the car is up and location is allowed only while in use, the car notification
asks for it, and a tap explains why before Android's settings page opens. If the car's landing
screen has no fix 10 seconds in with that permission state, the car shows its card with a "Location
all the time" row first, until a fix arrives.

### The map is a live map

The host gives a navigation app a `Surface`, and MapLibre's map is a View that needs a window.
`CarLiveMap` makes a `VirtualDisplay` on that surface, puts a `Presentation` on the display and a
plain `MapView` in it. The map then renders on its own GL thread into the car's surface at the
display's rate, as on the phone. The `carLiveMap` dial turns it off ([SPEC 11.5](../../SPEC.md)),
and then the map is drawn with snapshots, below.

The method goes wrong three ways, and the live map is built around each:

- A new virtual display on every surface it is handed draws nothing after the first screen
  change: the host hands over a new `Surface` object for the same buffer queue, which the first
  display still holds. The live map keeps one display and moves it onto each new object
  (`VirtualDisplay.setSurface`).
- Android dismisses a presentation when its display's size or density changes. A new surface size
  resizes the display and builds a new presentation and map.
- A map torn down whenever the host destroys the surface reloads its style on every return to
  the map. The live map takes the display off the surface and pauses, and is released only when
  the car session ends.

The car app library makes a display of its own for every session: the session's `CarContext` is
built on an empty virtual display named `CarAppService`, sized as the car's screen, so its
resources measure the car. Before 1.8.0-beta01 the library never released it, and each connection
left one behind until Vela's process ended. Vela takes a version that releases it when the session
ends ([SPEC 10.6](../../SPEC.md)).

A Vela process that dies while the car is connected (an update, a crash, a low-memory kill) can
leave the host's surface connected to it, and a display put on that surface draws nothing and
reports nothing. So a surface with no display on it is probed first: a copy of the `Surface` object
takes one lock and is released, which frees the connection again. When the probes, or the snapshot
path's locks, have failed for `STUCK_SURFACE_MS` (2 s), the car session shows
`MapReloadCarScreen`, a loading list titled "Loading the map", and goes back as soon as the host
drops the surface. A list, because the host keeps the map surface alive behind a message screen.
Back on the map the host builds a new surface and the map draws again.

The live map draws the route, the turn arrows, the destination and the lights and stop signs as
style layers, so they move with the map in the same frame:

- The line is the phone's drawn line: the open map's roads where the route follows them, and
  Google's line moved onto the roads' middle elsewhere
  ([chapter 5](05-routing.md#joining-the-pieces)). The router's own line sits a median 0.8 m, and
  up to 3.4 m, off the road's middle on the captured town route. Guidance still runs on the
  router's line, and
  its progress, the traffic colors and the turn arrows are carried onto the drawn one by the
  ratio of the two lengths, as on the phone.
- The line ends under the arrow. The road already driven follows the phone's "Road behind you":
  off, the default, it disappears behind the car, as on the phone and on Google's car map; on, it
  stays gray. Moving that cut every frame is a paint change on a 400 m piece of the line, not new
  geometry: a line source uploaded per frame drops frames
  ([SPEC 10.6](../../SPEC.md#106-android-auto)). The piece's gradient is the driven part (gray or
  clear) up to the arrow and the line's traffic colors after it, and the rest of the line ahead
  starts where the piece ends, so a clear driven part has nothing under it. On a road driven
  twice, the color follows the pass you are driving. While the drive is paused the line ahead is
  the phone's paused lavender.
- New paint shows on the next frame and new geometry a frame or more later, so a piece moved in
  place would paint the new cut on the old piece, and the road behind the arrow would light up in
  the line's colors for those frames. The piece and the line ahead therefore have two copies, as the phone's
  route has: a move goes into the hidden copy, drawn almost transparent, and it takes over once
  the map's tiles hold it.
- During a drive, turn arrows for the next `CAR_ARROWS` (3) turns up to the next stop, cut by
  the phone's `TurnArrowGeometry` and drawn its way: a white shaft with an indigo edge and a
  triangle head, under the light and stop sign glyphs, as on the phone, so the sign at a turn
  shows on top of its arrow. Settings > Navigation "Turn arrows on the route" turns them off here too.
- During a drive, the driven road's number along the route, one a mile apart, as the phone draws
  it. The basemap's own road numbers are off in a drive: every numbered road in view carried them,
  the other carriageway's too, and the tilted map packed them together toward the horizon. With
  no route they show, twice as far apart as the style has them. With the basemap's numbers on, a
  drive on I-80 at the Davis fixture showed the Interstate's number five times on one 720 by 825
  screen.
- The water names sit under the roads, as on the phone.
- From zoom 13.5, lights and stop signs as the phone's glyphs, sized by the car's density and the zoom,
  and dots for level crossings, speed humps and cameras. With no route, the plate cameras in view
  when "Surveillance cameras" is on, read for an area larger than the view and read again as the
  view leaves it, as the phone's map does.

The arrow, the speed badge and limit sign, the road name pill, the preview's time bubbles, the
result pins and one credit line, `© OpenStreetMap`, are a view over the map, painted by the same
canvas code the snapshots use. The library's own logo and attribution are off. The limit sign
shows while navigating, on the map-only landing and in a free drive: once the car passes
2.5 m/s, until it has stood still for two minutes, as the phone arms its limit lookup. It then
shows on the map beside the destinations card, a nearby list and the route preview; Search and
Saved are full-screen lists that hide the map. The speed badge sits beside it when "Your
speed on the car screen" is on, unless Settings > Navigation "Show speed and speed limit" is off.
The sign takes the phone's shape: the US "SPEED LIMIT" rectangle when the phone is set to the US,
the red ring elsewhere, and a red number past 3 mph or 5 km/h over. `CarRoadLimit` looks the limit
up once the car has moved 18 m, one lookup at a time, and keeps it across an untagged stretch of
up to 300 m. All of them are sized by the car's density ([Framing and following](#framing-and-following)).

The map moves on a frame loop that runs only while something moves: the car, an easing camera,
a fling. A parked car, or a map left alone, draws nothing. The easing is the snapshot loop's, a
share of the gap per 70 ms tick, taken in time so that a 60 Hz frame follows the same curve. A
jump, such as a zoom button, recenter or a new preview, glides over 350 ms instead of snapping.
The map runs at the car display's rate, at most 60 frames a second, and at 30 while the phone is
hot. That display is Vela's own, made on the host's surface, and it reports 60 Hz whatever the
host sends the car. Gearslip over Wi-Fi sends 30 frames a second, so a map drawn at 55 reaches
the car unevenly. Nothing an app can read tells such a host apart, so the `carFrameCap` dial
([SPEC 11.5](../../SPEC.md)) holds the map to a lower rate when set, and is unset by default.

If the live map cannot draw, the rest of the session uses snapshots: when building it throws, when
it has drawn no frame six seconds after it started (longer while the style still loads), or when
MapLibre reports a render error. `VelaCar` at debug level logs its frame rate once a second.

A live map can also stop partway through a drive. Its frames wait on the phone's display timing, and
always-on display slows that: a Pixel 4a drew 27 to 30 frames a second there against 28 to 60 with the
screen off. A panel that refreshes once a second would leave the car a still picture under a turn card
that goes on counting. So once a second `CarStallWatch` compares what the frame loop asked for with
what the map drew. After four seconds of next to nothing (`carStallS`) snapshots take over, since they
lock the car's surface themselves and need no display of Vela's own. The next surface tries the live map
once more, and a second stall ends it for the session.

On a Pixel 4a through the Desktop Head Unit, on a demo drive from Davis toward Sacramento with
the phone's screen off, the live map drew a median 56 frames a second against 12.6 for snapshots,
and the app used about half the CPU (85% of one core against 184%). The phone's own map drawing at
the same time costs it frames, which is why the phone shows a card instead (below). On an emulator
whose GL runs in software both draw about six frames a second; the emulator's GPU is the limit
there.

The route lines and arrows are in the map's draw-order table ([SPEC 6.3](../../SPEC.md), Draw
order) and go where the phone puts its route: under every label, above the roads, bridges and
buildings. The table's test replays them on each look's car style.

### The phone while a car is connected

The phone's map is a second MapLibre map, with its own GL thread, and during a drive a frame loop
that moves its camera every frame. Covering it would not stop either: a view under a card
still draws, and the loop still runs. So while a car session is up (`CarBridge.liveState`)
`VelaRoot` takes the whole map screen out of composition and shows `CarPhoneCard` in its place.
The phone's `MapView` is destroyed with it, and nothing on the phone draws but the card, which
changes when its turn text does. The card leads as the turn card does: off the route it says
Rerouting or No signal instead of the turn just missed, away from a GPX track it gives the way
to the track, and before a stop the next step waits for it names the stop. The map screen's
saved state is kept for its return, and the map itself loads again as at a launch, when the car
disconnects or on "Show map here". That choice lasts for the session (`CarBridge.session` counts them). With the map screen gone, the drive's
keep-screen-on flag goes too, and the phone's screen times out as usual.

Vela opens no mini map while a car is connected, but one opened by the drive before the car
connected stays open. The whole card does not fit that window, and a tap on it reaches the
system's window controls, never the card's button. So there the card is compact: the car glyph,
then the next turn's glyph, its distance and the road it enters, as the mini map names it, with no
button. Opening the window brings back the whole card.

On a Pixel 4a through the Desktop Head Unit, on a demo drive from Davis to Sacramento with the
phone's screen on, the car's live map held a median 57 frames a second with the card up, against
58 with the screen off. With the phone's map drawing beside it the median was 52 over the drive and
33 to 37 in the dense stretches, and the app used three to five cores against about one with the
card.

The card answers keys too. The map's keys are off while it is up, so a key reaches its button.
Back during a drive asks to end the drive, as on the map, and with no drive goes to the system.
The card's Back stands down while Settings is open over it.

The style itself carries what the phone adds to Liberty at runtime. The snapshotter can set a
layer's properties but cannot add one, so `CarStyle` writes the phone's extra layers into the
patched style's JSON before it loads, and the live map loads the same JSON: the flat fills for
pedestrian areas and parking lots (the `vela-plaza` twin of Liberty's dotted pattern), wetlands,
sports fields, commercial blocks, park trails and bike paths, the style light, and Google's
traffic raster, hidden until wanted. They carry the phone's layer ids, so the palette colors them
the same way. The traffic raster is shown with no route when the phone's Traffic layer is on, as
on the phone, and the place icon tiers take the phone's filters (no vegetation icons; fuel only
during a drive) and leave out places with no name, as a freshly loaded phone style does. Until
the patched style exists (a fresh install, a look picked for the first time, a phone that started
with no internet) the plain style URL loads without any of this, and once the file is written the
car builds its style again on it.

The palette points the basemap's place layers at Vela's category markers, the colored dots on a
gray pin, which the phone draws at runtime. The car draws them too and adds them to its style,
on the live map with its own images and on the snapshotter once it is built. They are drawn at
the car's density, as large as the phone's map shows them in dp, so a place reads as an icon and
its name, as on the phone, and a phone-sized bitmap is not shrunk on the car.

### The map with no internet

With no internet a streamed style cannot load. A snapshot fails whole when any tile, font range
or icon sheet fails to load, and a failed snapshot draws nothing, so the car screen goes black;
the live map shows only the tiles it already holds. With a downloaded basemap the car map draws
the downloaded files instead, as the phone map does. Before it loads a style, the renderer asks
whether the network has reached the internet (a car Wi-Fi with no data, or a VPN with no
underlying physical network, counts as offline, as on the phone) and, if not, which downloaded
file the view is in, by the phone's own offline pick (`planStyle`). The live map and the snapshots
load the same plan. The style is the phone's
offline style with the car layers added, then rewritten so that it needs nothing from the
network: fonts and icons from the files the phone uses offline, Natural Earth's relief and the
traffic raster dropped, and the vector tiles from an address no network serves, which the phone's
tile hook answers from the downloaded files (the region whose outline holds the tile, the file
picked for the view, the world file, or an empty tile). The snapshotter cannot mount a file the way the phone map does, because it cannot
take layers out and put them back, and it cannot add a source to a style handed over as text. The
live map takes the same rewrite, so both paths draw the same map.

Away from the downloaded regions the pick is the world file, which has no roads. From zoom 8 in
(`offlineCachedStreetsZoom`) the car keeps the streamed source instead, as the phone does, so
MapLibre's cache draws the streets seen online (`BasemapPick.forCar`). The style is the look's
saved style with the car layers, every source but the basemap dropped, and fonts and icons from
the files (`OfflineStyleJson.cachedStreets`). It needs the glyph pack and the look's saved style
on the phone; without them, or with the `carCachedStreets` dial at 0, the world file draws there
at every zoom. A cached tile is read before the network and never asks it, but a tile the cache
lacks is asked for, and so is the tile index once its cached copy expires, within the hour:
the live map lets them wait and draws a coarser cached tile in place of a missing one, while a
snapshot would wait forever, or fail when they fail, and a failed index fails every snapshot of
that style after it. So while the snapshots draw the cache, the car tells MapLibre the network is
up and the tile hook answers both on the phone: an empty tile, and the index as unchanged. Three
failed snapshots in a row, or one that takes 8 s, put the car on the world file until the
internet returns (`CarCacheWatch`).

MapLibre holds every web request while its connectivity receiver says there is no network, and
the answered tiles are web requests as far as it knows, so while the car draws from the files it
tells MapLibre the network is up. Every 4 s the renderer asks the two questions again and builds
the style again when the answer changes, at most once every 10 s: back on the streamed map when
the internet returns, onto the next file when the view moves into another downloaded region, or
between the world file and the cache when the zoom crosses 8.
A look that was never opened with internet has no saved style of its own, so the files are drawn
with the bundled Liberty in Vela's colors, light or dark as the look is, as on the phone. Back
online, the phone writes that look's style as soon as the network has reached the internet, and
the car moves onto it.
The snapshot path builds a new snapshotter; the live map loads the new style into the same map,
under its cover until the palette is on. The rules are in
[SPEC 7.5](../../SPEC.md#75-offline-basemap-rules) and [SPEC 10.6](../../SPEC.md#106-android-auto).

Once a second the renderer also checks that the style it loaded was made for the map look the
phone has now, and with that look's saved style if the phone has one. When either has changed it
builds the style again, once per change: the new look picked in Settings, or the saved style that
appeared once the network came back. Nothing is asked again while a style is being built.

All screens share one renderer and switch its mode: following (the landing screen and the
drive), preview (the chosen route framed in blue, the other listed routes in gray under
it, a red dot at the destination, and each route's time in a bubble on its own stretch, as
Google's car preview labels them: blue on the chosen route, white on the others) and results (numbered pins framed with the car). A renderer per
screen freezes the map, because the host does not deliver the surface again to a new callback.

### The snapshot fallback

With the dial off, or after the live map failed, `CarMapRenderer` uses MapLibre's
`MapSnapshotter`, which renders a camera position to a bitmap off screen, draws the bitmap on the
car surface with a `Canvas`, and paints the route, the arrows, the furniture and the overlays on
top with the same projection rules. The route there is the same as on the live map: cut at the
arrow, with the driven part stroked in gray only with "Road behind you" on. `QuietSnapshotter`
overrides the library's overlay, which prints every tile source's attribution and stays when the
logo is turned off.

A snapshot takes roughly 40 to 300 ms, so the car map moves in eased steps. The render loop ticks
every `TICK_MS` (70 ms) and asks for one snapshot at a time, which tops out near 14 frames a
second. A request that arrives while one is in flight marks the map dirty, and the next snapshot
starts when the current one lands. The snapshotter is kept across screens while the surface size
is unchanged, since a new one reloads the style and the map flashes.

Only the part of the route and the lights, signs and cameras that can land on the snapshot are
projected onto it (`CarViewBox`, the ground at the bitmap's corners with a margin): each
projection is a call into MapLibre, and a long route has thousands of points.

On a screen change the host hands over a new `Surface` object for the same buffer queue. The
queue takes one CPU connection, and the old object holds it until it is released, so the renderer
releases the old `Surface` when the new one arrives. Left to the garbage collector, every frame
on the new one fails to lock and the map stands still until a collection happens to run.

### Framing and following

The templates cover part of the surface. The host reports the visible area, which is uncovered
now, and the stable area, which is never covered. The arrow is framed in the visible area.

A route preview, search results and the drive's overview are fitted to the fit area
(`fitArea`): the visible area less `MAP_STRIP_DP` (76 dp) for the map buttons down the right
side and the action strip along the top, even while they are hidden. The visible area takes them
in and out as they show and hide, and a route framed against it would sit under the buttons
once they came back. The zoom fits the box into that area with a fifth to spare
(`CarFraming.fitZoom`), from the area's own size, so a small screen with a wide card still shows
the whole route. When the area changes size, as when the route list replaces its loading state,
the view is framed again. The preview frames every route offered, not the picked one alone,
and only while its screen is up: Android Auto calls the route list's selection listener after
the drive screen has replaced the preview, and acting on it would keep the drive and its arrival
in the preview's framing.
Following again, the map takes back the zoom it had before the framing. The speed badge, the road
pill and the credit go in the part of the stable area that is visible now. The stable area keeps
them off the map buttons, which on a tall screen stack over a corner of the visible area; the
visible part of it keeps them off a host's cards, since Gearslip keeps its card column inside
the stable area. The credit goes in the bottom left and is drawn last, and the badge and the pill
move up off it.

What Vela draws over the map (the arrow, the road pill, the limit sign and speed badge, the
result pins and destination, the time bubbles, the light and stop-sign glyphs and the credit)
has one size rule, `CarScale`: 0.6 times the surface's density, the way the host's own cards
follow it. A host that lends a 120 dpi surface gets them at three quarters of their 160 dpi size,
as its cards are. At one density the screen's size changes nothing, except that a screen under
480 dp on its short side takes them smaller in proportion. At 160 dpi the pill and the limit
sign come out near Google's. The arrow and the speed badge and limit sign, the things read at a
glance, have a floor: on a surface under 160 dpi they are drawn as at 160 dpi, so a 120 dpi host
gets them at their 160 dpi size while its cards and the rest shrink. They still never take more
of the screen than of an 800 by 480 screen at 160 dpi. The floor is the dial `carGlanceMin`
(SPEC 10.6), and 0 turns it off. The route line, its turn arrows and the map itself stay in surface
pixels. Meters per pixel use MapLibre's 512 px tiles (78271.517 at
zoom 0). The 256 px figure doubles the offset and drops the arrow off the bottom edge.

The view is heading-up when it follows the car: during a drive, on the map-only landing parked
or moving, and with no route elsewhere (the list card included) once the smoothed speed passes
`DRIVE_LATCH_MPS` (2.5 m/s) with a course known. The latch holds through a red light and lets go when the follow ends.
Heading-up, the camera turns onto the arrow's heading, tilts to 55 degrees and puts the arrow
`PUCK_DOWN` (0.86) of the way down, about where Google Maps keeps its car, so more road shows
ahead. In a drive on a short screen the arrow rises just enough to leave the road pill room
under it, never above 0.80 of the way down, where Google's car sits on an 800 by 480 screen.
On the list card while parked, after a pan, with the phone's "Keep north up" on, and with no
route while its "Turn the map as you drive" is off, the view is north up, flat and centered on the
arrow, which still turns with the car. The camera's bearing and tilt ease in, so the switch rotates the map rather than
snapping it.

Under tilt the ground nearer the camera is drawn larger, so the flat offset would put the arrow
too low. `CarFraming.targetOffset` solves MapLibre's perspective for the ground offset that lands
the arrow on the wanted row, from the camera's distance to its target (half the height over the
tangent of half the field of view, 36.87 degrees).

Across the screen the camera's target stays put and its center of perspective moves instead,
through camera padding, onto the arrow's column. A tilted camera draws the road straight ahead
straight up only through that center: with the target moved across, a straight road through an
arrow 234 px right of the middle of a 1280 px surface leaned 14 degrees.

A tilted camera also has ground behind it, and MapLibre answers a point there with its mirror
image through the screen, so a route drawn from such points swung across the map. `FrontClip`
drops every point more than about six screen heights below the center at the drive's tilt, and
the line ends where it crosses that limit. The arrow points at a spot 40 px ahead of it along its
heading, projected the same way, since a turn on tilted ground is a wider turn in the picture.

The arrow is the phone's puck bitmap, sized like the rest of the overlays (above) times the
Arrow size setting. On the tilted drive map it lies on the road, squashed by the tilt as the phone's arrow
is. The car, UFO, pirate ship and duck icons are the phone's 3D models instead, drawn from the
camera's tilt and the heading, so they stand on the road as on the phone rather than lie flat on
it. It rides the phone's between-fix estimator (`FollowEstimator`) and snaps to the route
when a fix is within `SNAP_MAX_M` (40 m) of it. Heading is the GPS course when you move faster
than `STOPPED_MPS` (1 m/s) and the bearing accuracy is 45 degrees or better; a fix wider than
30 m counts its course only from 3 m/s. Otherwise, while moving or before any heading is known,
it is the route's direction where the drive puts the car (the engine's progress along it, or
the nearest segment off the route). Stopped, it keeps the last heading, so a wide fix at a light
before a turn does not swing the arrow between the two streets.

With no route and the `roadHeading` dial on (off for now), the heading follows the road the car is
on instead of the GPS course, the phone's road heading
([chapter 11](11-drive-chrome.md), Driving mode). A head unit's receiver is often the weakest in
the car, and its course made the heading-up map wobble on a straight road. The live map is asked
for the road lines it has drawn around the car once a fix, and one answer serves several seconds
of road, so the frame loop never waits on it. The arrow keeps its own position: only its heading
and the view's turn with the road. Drawn with snapshots, the car has no road lines to read and
keeps the course.

Zoom follows speed whenever the view follows a moving car, from 17.2 at rest to 15.0 at 110 km/h
and up, on a straight line, eased. With the phone's "Zoom to the next turn" on, a drive also zooms
out until the next maneuver sits 40 px under the top of the visible area, no farther than the
phone's floor, and inside the sides of the visible area, or with "Turn toward the next turn" on
turns the camera toward it up to 90 degrees as the phone does
([chapter 11](11-drive-chrome.md#the-camera)), and lies flatter that far out. The car's map keeps
the view centered and moves the arrow low by moving the camera's target, so the zoom is worked
out for an arrow under the center: a tilted view reaches less road above a low row than above
the middle. A fix that reports no speed takes the distance since the last fix over the time
between them, since a fix read as parked would hold the zoom at its closest, and one with no
bearing takes the direction from the last fix once it has moved a few meters.

While the camera tilts toward the drive's angle, the turn is framed for the flatter of the tilt
now and the tilt it is heading for. Framed for a tilt not reached yet, the turn slid off the top,
under the turn card, about a mile out on a freeway. The solve also counts the arrow's place under
the center: taken as the center, the reach at 55 degrees was overstated about 2.6 times on an
800 by 480 unit, and the turn sat past the top of the map from about 1.5 km to 0.3 km out.

A pan, a pinch or a zoom button stops following until `RECENTER_MS` (6 s) has passed or you
press recenter. A zoom button, a pinch and a framing also set the zoom the camera eases toward,
so a zoom holds where it was put, even one made while a snapshot is drawing. A pan moves the
center by the finger's travel in ground meters. Reading the new center off the last frame adds
the framing offset to every scroll event. A pinch zooms about the fingers, and a fling glides to
a stop. The overview button frames the remaining route north up and holds it until you press it
again or recenter.

[SPEC section 10.6](../../SPEC.md#106-android-auto) lists the rest of the car constants.

### Theme

The car map runs the phone's `applyMapTheme` on its style. The live map applies it when the style
loads and covers the map until then, since a style passed as JSON can draw one frame first. The
cover is light or dark by the table below, so a day map loads under a light cover. The
snapshotter's style-loaded observer never fires for a style passed as JSON, because parsing
finishes before the observer is attached, so the snapshot path takes the first returned snapshot
as proof that the style is loaded, applies the palette, discards that frame and renders again.

| Theme on the phone | Car map |
| --- | --- |
| Light | light |
| Dark, AMOLED black | dark, with the true-black palette for AMOLED |
| Day and night | follows the sun as the phone computes it |
| Follow system | the car's own day or night signal |

On a map look Vela does not paint (one of OpenFreeMap's), light or dark is the look's own, whatever
the theme, and only the traffic raster is added to its style. Offline, when the bundled Liberty
stands in for such a look, Liberty takes Vela's palette in the look's light or dark, as on the
phone.

An explicit choice on the phone holds on the car, so a driver who set Vela to dark does not get a
light map because the head unit says day. Before each frame the renderer checks that the look it
applied is still the current one and applies the palette again if it changed, so the map goes
dark with the car.

The phone loads its style again for a new theme. The car paints the style it has, and the
palettes do not each set what the other sets: the night palettes color every label and its halo,
and the day palette leaves Liberty's own. So the renderer reads the style's paint before the
first palette (`PaletteBaseline`) and puts it back before every later one, and a day map after a
night one looks as a day map loaded fresh.

### Language

The car screen's text is in the language picked in Vela, whatever the head unit's is. The car context
takes the head unit's configuration, language included, so car text is read from the app's own
resources (`CarContext.appString`). A language picked on the phone while the car is connected
redraws the screen on top in it ([SPEC 9.4](../../SPEC.md#94-interface-language)).

### The screens

| Screen | Template | What it holds |
| --- | --- | --- |
| `MainCarScreen` | `NavigationTemplate`, `PlaceListNavigationTemplate` | The landing: the map alone with Search, a list button, Saved and Settings. The list button swaps in the destinations card: up to `MAX_DESTINATIONS` (3) of Home, Work, recents and saved places, then nearby categories, then "More nearby", and a car button that puts it away. Beside the card on a map narrower than `NARROW_MAP_DP` (960 dp), Search is the icon alone: on an 800 by 480 unit the titled pill reached over the card. |
| `NearbyCarScreen` | `PlaceListNavigationTemplate`, `ListTemplate` | The six nearest results for a category, each with a numbered pin on its row and the same pin on the map, which frames them with the car. Opened with no category, it lists the phone's quick categories. |
| `SavedCarScreen` | `ListTemplate` | Home, Work and every saved place, up to the host's list limit. |
| `CarSettingsScreen` | `ListTemplate` | Spoken directions, lane guidance, the three avoids and the Traffic layer, written to the preferences the phone uses. Six rows, the car library's default list limit. |
| `SearchCarScreen` | `SearchTemplate` | Up to six rows. Contacts lead with up to two when contact search is on. |
| `RoutePreviewCarScreen` | `RoutePreviewNavigationTemplate` | Up to three driving routes with live-traffic times, and Go. |
| `ActiveNavCarScreen` | `NavigationTemplate` | The drive, then the arrival card: "You've arrived", the destination, Save parking and Done. |
| `MapReloadCarScreen` | `ListTemplate` | "Loading the map" for a moment, when the map surface is stuck. |

The place list template throws past six rows (`MAX_ROWS`), so the landing list is cut before it is
built. A category row carries the map's own marker as a small image (`Row.IMAGE_TYPE_SMALL`). As
an icon the host tints it, and the marker becomes a white blob.

While you type in search, the autocomplete answers with one small request, 300 ms after the last
key, for a 6 km window around the car (`suggestAroundKm`), 20 km for a house address. The full search runs when you submit or
pick a bare query row such as "Starbucks". A full search per keystroke queues requests behind
OkHttp's per-host limit, because canceling a coroutine does not abort a call already on the wire.
An empty answer from Google sends typed search to the downloaded place packs and addresses.

When Google refuses a search or the reply fails, with no signal too, nearby and typed search
answer as the phone does without Google ([chapter 6](06-search.md)): Vela's own places from the
packs and the places archive, then for a name or an address the open search. Vela's own places
answer alone for a kind of place, or for a name found within 3 km of the car. The open search is
waited on for at most 6 s, and while you type only the downloaded files are read. The rows follow
a line that says they are from open map data. Vela's own places count within 100 km of the car,
names too, and so do the open search's hits for a kind of place, so a downloaded region elsewhere
never answers. With nothing found the list says search is not working right now, because
"Nothing found nearby" would say the places are not there.

The route preview passes the avoid settings to the directions call and waits up to 15 s for a
first fix. A search or nearby result that is a Google place is asked for as the place, so the
route ends at its entrance as the phone's does (`DestinationPlaces`); a saved place, a recent or
a navigation intent goes as its point. The template refuses a list without a Go action, so an
empty result shows a plain message. Go names a provisional route first, the way the phone does, and starts the drive from
the system's newest fix that is under 12 s old and 50 m or better, with its course while the car
moves (`StartFix`), as the phone's Start does: a drive started away from the route plans again
from there, and one started rolling along it opens with "Continue on". A row's time is rounded to
the minute before it goes to the host, which drops the seconds, so the row and the bubble agree.
The drive takes the name and address of the row it was picked from, which the arrival card shows
on the car and on the phone.

The drive's button row holds two actions, the voice and end. The voice button steps on, alerts
only and off, as the phone's speaker button does, and its glyph is the mode: a speaker, a bell, a
crossed-out speaker. A faster-route offer that saves a minute or more goes first, beside the
voice button rather than in its place, so the car can always mute. The other buttons are icons, because the host draws a titled action as a text pill across the map. End is
red and carries the primary flag. The host throws on a background color on any other action.
Android Auto also draws an X on the arrival estimate card, and it ends the drive as End does,
through the host's `onStopNavigation` (below). The host draws it for the car app library at
1.8.0-rc01 (car API 8), and drew none at 1.4.0 (car API 7).

A gas station's price is a second text line on its row in search and nearby: Google's in the US, the UK government's Fuel Finder in the UK ([chapter 2](02-data-and-rebakes.md)).
The rows show at once; a UK list asks for the Fuel Finder file (downloading it the first time) and
redraws with the prices, unless a newer search has replaced it.

The alerts the phone speaks (a camera ahead, speeding, a destination that closes before you
arrive) also show as a car toast, so a muted car still gets them.

With the car screen up and no route, the speeding, speed camera and plate camera alerts run as
they do in the phone's driving mode, under the same settings: cameras on a line 1.2 km ahead
along the car's course, and the posted limit for speeding. They run in `DriveAlerts`, outside the
phone's map, so they work with the phone locked and Vela never opened on it, as Google Maps'
alerts do on Android Auto. Both location feeds hand it their fixes, the car screen's included,
and a fix both hand in counts once. On a car fix the limit is the one the car's sign shows. A drive started on the car with Vela never opened on the phone has no
navigation controller, and gets the same alerts along the next 1.2 km of its route. The remote
settings can turn each of the two off (`carNoRouteAlerts`, `carDriveAlerts`;
[SPEC 4.7, Alerts from the fixes](../../SPEC.md#alerts-from-the-fixes)).

### The turn card and the cluster

The host draws the turn card, and needs three things first:

1. `NavigationManager.navigationStarted()`, called after the navigation callback is set. Without
   it the host shows the arrival estimate and no turn card. It must be balanced by
   `navigationEnded()`. The screen ends it on arrival, on stop and when it is destroyed, or the
   host stays in a navigating state for the next session. The callback's `onStopNavigation`
   ends the drive when another navigation app starts one. The host also calls it when the car
   disconnects, after the session and the screen are gone, and then the drive goes on on the
   phone, as Google Maps' does, so a loose cable or a wireless dropout does not end guidance.
   A call to a host that is already gone throws; the drive screen and the session drop such a
   throw from their state updates, where it would end the app on the phone.
2. `updateTrip()` with the current step and the destination. This is the host's navigation data
   channel. It also feeds the instrument cluster and a head-up display. Vela sends it when
   something it shows has changed, and at most once a second. The drive screen is rebuilt on
   every navigation state, several times a second, and the host drops updates sent that fast.
3. An icon on the step's maneuver. Android Auto draws no card for a maneuver without one, so
   `ManeuverMapper` sets the glyph the phone's banner shows.

A car with a cluster display opens a second session for it, and that display accepts the
navigation template only. `VelaCarAppService` gives it a `ClusterSession` with one bare
`NavigationTemplate`. The turn and the arrival shown there come from the trip data above. The main
session's place list is not allowed on that display and crashes the app there.

`ManeuverMapper` turns Vela's maneuvers into car maneuvers:

- A roundabout takes its direction of travel from the route's geometry when it has one, and
  counter-clockwise otherwise. The exit number comes from the router, with a floor of 1 because
  the car API throws on a roundabout with none. The roundabout's exit step carries the same
  number, so the arrow shown while in the ring keeps the right exit.
- The card leads with the next turn however far off it is, as the phone's does, and shows its
  lanes from the phone's distance: 800 m out in town, 30 seconds out at highway speed (about 1 km
  at 75 mph). The turn after it shows as "then" only by the phone's rule (`thenShown`): it follows
  within 500 m of the first turn, and the first turn is inside the lane distance above. After a roundabout it is the turn
  past the roundabout's own exit step, which would read as a second roundabout. The road you are
  on is a pill at the bottom of the car map, under the arrow, by the phone pill's rule; Google's
  car screen names the road under its car the same way. It sits level with the speed badge where
  the arrow leaves room, and on a short screen drops toward the bottom edge while the arrow rises
  a little. Only where that still does not fit (a map under about 340 px tall at 160 dpi with the
  normal arrow, more with a larger one) does it move to the side of the arrow with more room. On a narrow map the pill makes room for
  a whole route number or leaves it out ([SPEC section 10.6](../../SPEC.md#106-android-auto)).
  Road names on the card are abbreviated as on the phone's pill ("Rhode Island Ave NE"); "Road numbers first" applies here too.
  A street in a script the app's language cannot read shows its Latin name on the card, the "then"
  strip, the pill and the cluster, as on the phone's card: in Riyadh "King Fahd Branch Rd" in
  place of the Arabic for an English reader, the Arabic for a Persian one (`DriveNames`,
  [chapter 4](04-navigation.md#words-and-numbers)).
- The card is Google's car teal (`TURN_CARD`). The host draws an app's card color about 20% darker,
  so the color set is #008A8B, which lands on Google's #006D6F.
- Lanes are a bitmap of the phone card's lane arrows, every lane of the road: in a lane you can
  use, the arrow for this turn is white, and everything else is gray, with a short dash between
  lanes. The host fits the bitmap to its lane strip, so a road of many lanes draws smaller.
  With lane guidance off (`CarLanes`) no step carries lanes.
- On a trip with stops the estimate is the next stop's, labeled "to" the stop from car API 5, in
  the same traffic color, and the cluster's trip carries both the stop and the destination.
  While the next step waits for the stop before it (the stop first,
  [chapter 4](04-navigation.md)), the card and the cluster's step are the stop: an arrival named
  for it at its distance, with the waiting step as "then" by the rule above, as on the phone's
  card (`CardSteps.lead`).
- The time left is colored by the traffic on the trip still ahead, from the same function as
  the phone's bar (`TripTraffic`, [chapter 11](11-drive-chrome.md)): red when the live time runs
  more than 40% over the typical time and adds at least 5 minutes, yellow over 15% with at least
  2 minutes, green otherwise. A route without live traffic, or a drive two minutes without
  signal, leaves it the host's default color.
- A step's text is its short form (`NavStrings.cue`): "Exit 72B toward CA 113 N" in place of
  "Take exit 72B toward CA 113 North: Woodland". The host cuts the turn card to two lines and the
  "then" strip to one, and the arrow already shows the side, so the words lead with the exit
  number and the sign. The cluster gets the same text. A turn the map marks as banned ends every
  text with the phone's note that it may not be allowed.
- Every distance on the car goes through one function: the turn card, the cluster, the time-left
  estimate, the nearby list and the route preview. Distances round to 10 below 100 ft or m and to
  50 above, and switch to miles at 1,000 ft and to kilometers at 1,000 m. A phone set to the UK
  counts yards below 1,000 ft, as the voice does there. Zero is allowed so the
  host can say "now". Miles and kilometers go to the host as `UNIT_MILES_P1` and
  `UNIT_KILOMETERS_P1`, which always show the tenth: a host may draw a plain `UNIT_MILES` without
  its decimal, and a turn a quarter mile off read "0 mi".
- On a map whose visible area is narrower than 600 dp (`NARROW_CUE_DP`), such as the map beside
  media in split screen,
  the card leads with where the turn goes: "Elm St" in place of "Turn right onto Elm St", "CA 113
  N / Woodland" for an exit, "Parking lot" for the turn into the destination's lot (English
  only). There the host draws the card one line high beside the distance and cuts the text at
  the edge. It does not pick a shorter variant: the Desktop Head Unit cut "Turn left onto W
  Covell Blvd" at 800 by 480 though the cue carried "W Covell Blvd" as one. A wider map keeps the
  sentence. Split screen keeps the map's surface full width and narrows its visible area, so the
  rule reads the visible area: 394 px at 800 by 480 and 414 px at 1280 by 720 in split screen,
  754 to 834 px full width. A step keeps the rule it started with, changed at most once: a host
  whose card is as wide as its words narrows the map for the long text and widens it for the
  short one, and the card would swap texts at every update.
- The shorter texts (`TurnCard.carCueTexts`) still go along as variants from car API 2, for a
  host that picks the longest that fits. Depart and arrival keep the sentence, as on the phone,
  and so do roundabouts: the car's roundabout arrow does not show which exit. The cluster always
  gets the sentence first.

A recorded drive logs what the car's turn card showed beside the phone's card, as `C` lines
([SPEC 4.10](../../SPEC.md#410-trips-replay-and-demo-mode)).

A paused drive shows "Paused" in place of the turn card. Off the route the card says
"Rerouting", or "No signal" and where the route is, as the phone's card does, and the cluster gets
a loading trip with no step: the turn the car missed shows nowhere. Away from a GPX track the
card leads with the way to it, "Go to the start of the route" or "Return to the route", at the
distance to the track, as the phone's card does ([chapter 5](05-routing.md#riding-a-gpx-track)).

### The voice

The voice is the phone's, sent to the car as Android Auto's guidance audio. A drive started from
the car picks the engine the phone would: the Vela voice when it is installed and no other engine
is chosen. The car's speaker button and the phone's set the same mode, and every line Vela says
goes through that one switch ([chapter 4](04-navigation.md)).

Gearslip, which stands in for Android Auto on the phone, cannot record another app's navigation
audio. On its own it reads each turn on Vela's turn card aloud itself, with the phone's
text-to-speech, on its own timing, on the car's guidance channel. That voice is Gearslip's, and
Vela's mute does not reach it: no car API carries a mute.

A Gearslip that offers its map voice service takes Vela's voice instead. Vela finds the service
in the app hosting its car screen and binds it (`CarVoiceHandoff`). Once Vela claims the voice,
at connect and at each drive's start, Gearslip's own spoken turns stay quiet, so Vela's mute
holds in the car. Each spoken line then goes down a pipe to Gearslip as 16-bit PCM in the car
channel's format, written at the pace it plays, and Gearslip passes it to the car's directions
channel as it does a voice Shizuku records. The car ducks the music only while Vela speaks. A
line Gearslip refuses or stops taking plays on the phone. A system text-to-speech engine plays
its own audio, which no other app can take, so for the car it renders each line to a file first
and the file's audio goes over; such a line starts once the whole of it is rendered. The chimes
go too, one sound at a time, since Gearslip cuts a sound off when the next one arrives. The dial
`carVoiceHandoff` turns the hand-over off.

### Android Automotive

Android Automotive is Android running in the car itself. Vela's templated screens belong to
Android Auto, and on Automotive the ordinary app runs. These manifest declarations serve it:

- A hidden alias pair, `.MapsPanel` and `.MapsPanelGeneric`, answers `MAIN`, `DEFAULT` and
  `android.intent.category.APP_MAPS`. Automotive starts whatever answers it in the map pane of
  its home screen. The start is an implicit intent, which only matches a filter that declares
  `DEFAULT`. On a phone the same filter answers "open maps" requests. `AppNameAlias` enables the
  one whose label matches the launcher's name ("call it just Maps").
- `MainActivity` is `singleTask`, `resizeableActivity` and `allowEmbedded`. Automotive 10 and 11
  embed the pane with an ActivityView, which starts an app that does not allow embedding full
  screen instead. Automotive 14 embeds it either way. One task holds the map wherever it was
  started from: the pane, the app list, a link or a share.
- `MainActivity` and every alias carry `distractionOptimized`. Without it the car grays Vela out
  of its app list once the car is in gear.

### The install gate

What is established:

- When the phone connects, the Android Auto app asks the Play Store who owns each app, and it
  refuses an app Play does not own. The phone's log shows both steps:

  ```
  Finsky: PlayGearheadService app.vela, app owners empty
  CAR.VALIDATOR: Package DENIED; failed all other checks [app.vela]
  ```

- Some installers make the install look like Play's work. On some setups the car then lists Vela:
  a rooted phone, or stock Android.
- Android keeps two records of an install: who performed it (`installingPackageName`) and, from
  Android 11, who started it (`initiatingPackageName`). The car reads the second as well as the
  first. `adb install -i com.android.vending` sets only the installer and leaves the shell as the
  initiator, and the car still refuses the app. On Android 14 every install made from adb leaves
  the shell as the initiator, whichever installer `-i` names, and `pm set-installer` is refused.
  Shizuku installs as the shell user, so it should leave the same records.
- An in-app update replaces both records, and the car drops Vela until it is installed the same
  way again. So when either record names Play (`InstallSource.setForCar`), the updater holds the
  downloaded APK back, says "This update will drop Vela from Android Auto", and offers the file to
  save for that installer. "Update anyway" installs it. Settings > About shows who installed Vela,
  and who started the install when that differs.
- With sandboxed Play, as on GrapheneOS, no installer gets Vela listed
  ([SPEC 10.6](../../SPEC.md#106-android-auto) says why).
- The Desktop Head Unit does not run the ownership check. It lists a plain sideload, so it
  previews the screens and proves nothing about the gate.

A check a user could run is built and not yet turned on: setup steps at the top of the Settings >
Android Auto page and a one-time card on the map, both hidden until
`setprop debug.vela.tune.carReadiness 1` on a test phone. On a stock phone the page leads with
King Installer, the way to get Google's own Android Auto to list Vela: it marks done or not what Vela can read (Android Auto installed, the
install recorded as Play's) and describes Android Auto's Unknown sources switch, which another
app cannot read, with the update hold. The card there names King Installer first too. Then, on
every phone, the page lists free and open source Android Auto replacements other people make:
Gearslip, the suggested one and the one the card names, then AARE, Graphene Auto and myCar by
default, from a list in the remote settings. Each has a line saying how it differs; AARE's says
it can fetch the certificate many newer cars ask for. What each state shows and when the card
appears are in [SPEC 10.6](../../SPEC.md#106-android-auto).

Vela has no code that gets past the check. Tried and dropped
([ROADMAP-HISTORY](../ROADMAP-HISTORY.md#android-auto-and-distribution)):

- A stub package named like Google's installer, or the Unknown sources switch alone. The car
  still refuses. Re-signing Android Auto breaks its bindings to Play services and it crashes.
- Another app category. Android Auto lets a sideloaded app draw only in entertainment
  categories, and a game grays out when the car moves.
- Wireless adapters. They run the phone's Android Auto app and meet the same check.
- A Play build. A Vela server doing the Google fetching would put every user's requests on one
  address, which the per-user design exists to avoid. A Play build with the full build sideloaded
  over it fails because Play re-signs the app. A Play build that gains the Google half after
  review, by a flag or an add-on, breaks Play policy.

The open work is in [ROADMAP](../../ROADMAP.md) and the pinned issue #179.

### Previewing on the Desktop Head Unit

Google's Desktop Head Unit runs the car screens on a computer.

1. Install it with `sdkmanager "extras;google;auto"`. It lands in the SDK under
   `extras/google/auto/`.
2. In Android Auto's settings on the phone, tap the version row ten times for developer mode, then
   pick "Start head unit server" from the overflow menu.
3. Run `adb forward tcp:5277 tcp:5277`.
4. Start the head unit with `-c <config>/default.ini` and keep its standard input open, for
   example with a fifo. With no config it drops the connection after the TLS handshake ("Failed to
   read from transport"), and it exits when its input closes.
5. Accept Android Auto's first-run prompts on the phone.

Turn on "Simulate my location" first. The car map centers on the phone's position, and the
simulated one is the only way to keep a real address out of a screenshot. The simulated position
comes from inside Vela, so it keeps moving with the phone's screen off whatever Android allows. To
check the locked phone, turn it off and feed a `gps` test provider instead
(`scripts/mockdrive/MockDrive.java`). Under Google's Android Auto the car map keeps moving with the
phone locked with or without the car card: Android Auto binds Vela with
`BIND_INCLUDE_CAPABILITIES` from its projection process, which is on top, so Vela has location
through it. The head unit shows the card's swaps, not the bug a phone-side host has without it. The console takes
`tap <x> <y>`, `screenshot <file>`, `day` and `night`. After reinstalling Vela, quit the head
unit and start it again.

The console has no swipe or pinch. Android Auto draws the car screen on a virtual display on the
phone, and input injected there reaches the app as the head unit's touches would: find the display
named `com.google.android.projection.gearhead/...` at the map's size in `adb shell dumpsys display`,
then `adb shell input -d <id> swipe ...` pans (a swipe of about 60 ms flings), and
`VELA_DISPLAY=<id> scripts/touch/two-finger.sh ...` pinches. Android Auto's layout button moves the
app between full screen and the split view; at 1280 by 720 that changes the visible area, not the
surface's size.

A config with `instrumentcluster = true` makes Android Auto forward the turn data to the head
unit's cluster. Version 2.0 of the head unit has no cluster display, so it never opens
`ClusterSession`.

Gearslip, a separate project, has a "Car preview" debug mode that renders the same screens on the
phone. It says nothing about the gate either.

## Limits

- On a head unit that runs the ownership check, a plain sideload of Vela is not listed. With
  sandboxed Play no install of Vela is.
- With "Show map here" or "Show the map on the phone too", the phone's map draws beside the
  car's, and on a Pixel 4a the car's map drops from a median 57 frames a second to 52, and to 33
  to 37 in dense stretches. The switch is on the
  Android Auto settings page, which is offered only with the readiness check turned on
  (`carReadiness`).
- With no signal, nearby and typed search find only what is downloaded: the place packs, the
  places archives and the addresses.
- The route preview is driving only and shows three routes at most.
- A drive started from the car with the phone app never opened has no navigation controller, so
  it gets no closing-soon, bridge or limit drop alert, it
  records no trip and it cannot be resumed after the app is killed. Its speeding and camera alerts
  run from the car's fixes, with speed cameras only where the road features are baked. With Vela
  open on the phone, its map or the card that stands in for it while a car is connected, the
  controller records it and keeps it for a resume as a drive started on the phone.
- The streamed speed limit needs a signal. With none, only a downloaded region's routing file
  answers, on the car as on the phone.
- The speed badge is GPS speed. The manifest asks for `CAR_INFO`, and nothing reads the car's own
  speed yet.
- Approximate location counts as granted on the car, but guidance takes only GPS fixes of 50 m or
  better.
- A car that connects with the phone locked gets no position on Android 11 and later until Vela
  is opened on the phone once, unless Vela may use location all the time and Android lets its
  service start from the background.
- Vela sends the cluster the current step and the destination. What a car's cluster or head-up
  display does with them is up to the car.
- Android Auto's guidance stream is 16 kHz mono, so every navigation voice sounds duller in the
  car than on the phone, Google's included. A head unit set to play prompts over the phone-call
  link makes it 8 kHz. No setting in Vela changes either.
- The Automotive declarations were checked on the emulator, which trusts the
  `distractionOptimized` mark from any app. A production car also wants an install source it
  trusts, so a sideloaded Vela may still be grayed out while driving.

Not yet seen on a real head unit: the icon-only buttons, the badge and credit in the stable area,
the live map (its frame rate, the surface probe, a resize, the fallback to snapshots), the
snapshot path's palette applied from the first snapshot, category markers on list rows, the place icons on the map, a search answered from open map data, autocomplete search, finger pan, pinch and fling, the "Allow location" row,
the Nearby, Saved and Settings screens, and the cluster session.
