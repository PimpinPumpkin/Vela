# 5. Routing

## What you see

You pick a destination and the chooser shows up to four routes, fastest first, each with an
arrival time, a distance and a line colored by congestion. A route with tolls says "May have
tolls", or the toll's price where Vela knows it, and a "No tolls" route can join the list. You
pick one and drive it with every turn announced. Add a stop and the route goes through it. Tick
"Avoid tolls" and the route leaves the toll road. Open a GPX track and Vela guides a ride along
it. Lose signal in a downloaded area and routing keeps working.

On a drive, the line is Google's route, also through stops and on an alternate you pick, and the
turn instructions come from open data. Other modes and situations differ, as described below.
The full list of thresholds is in [SPEC section 4](../../SPEC.md#4-routing-and-navigation).

## Where the data comes from

- Google's keyless directions: the `/maps/preview/directions` request the Google Maps web page
  makes, with no key and no account ([chapter 7](07-talking-to-google.md)). It returns the
  route line, the typical and in-traffic times, congestion spans along the line, and
  alternates. Its step list is shortened on longer trips (a 6-mile route came back with 2 of
  about 10 turns), so that list is driven only when nothing else answers. The reply still holds
  every step at its own point with its full text, and routes named from the map tiles take their
  exit numbers, signs and some street names from it.
- The open router: OSRM on the FOSSGIS community server (`routing.openstreetmap.de`, fair use,
  no key), with a backend each for car, bike and foot. It returns every turn with street
  names, exit numbers, sign text and lanes. It knows nothing about traffic or closures.
- Valhalla on the FOSSGIS server (`valhalla1.openstreetmap.de`): map matching of a line another
  router drew, the road pieces under a line, safety-weighted bicycle routes, and car routes that
  keep off tolls, highways, ferries or farm tracks.

  The remote settings hold both servers' addresses and their tries, and a switch that stops the
  open router's route requests, so a server that moves or asks Vela to back off needs only a
  settings push ([SPEC 11](../../SPEC.md#community-services)).
- The map's own vector tiles (zoom 14), from a downloaded region's basemap file when it holds
  the tile, else from OpenFreeMap. `RoadNameTiles` reads street names and shapes from them.
- The on-phone router: OsmAnd's Java router (GPLv3, vendored) over the `.obf` region files you
  download ([chapter 2](02-data-and-rebakes.md), [chapter 8](08-offline.md)).
- The toll file (`tolls.json`), downloaded from Vela's `tolls` release, with a copy in the app:
  each priced toll road's lines from OpenStreetMap and its rates, read each week from the
  operator's published chart or written in by hand ([SPEC 4.3](../../SPEC.md#avoids)).

Transit directions are [chapter 9](09-transit.md).

## How it is decided

### Driving online: Google's line

A planning request asks Google and the open router at the same time, each up to three times with
a short jittered backoff. Google's tries and backoff are remote dials, and Google is not asked
again once it refuses. A reply of HTTP 400, which Google gives a session cookie it can no longer
read, starts a new Google session and is asked once more
([chapter 7](07-talking-to-google.md)). The line you drive is Google's top
route, because Google knows about closures and traffic and the open router does not. The steps
come from open data. `GoogleMapsDataSource.directions` runs the request and `HybridRoute` joins
the pieces (`hybridOn`). A Google alternate you pick and each leg of a trip with stops are built
the same way (below).

### A turn Google takes that OpenStreetMap bans

Google sometimes takes a turn that a sign forbids and OpenStreetMap records as banned (issue
#947). Where Google turns at a junction the open route also reaches but leaves another way,
`TurnBans` asks OSRM to drive just that turn, 40 m in and 40 m out, with the headings fixed. A
legal turn comes back about 80 m long. A banned one comes back as the way round. Valhalla is
then asked the same, and only when both go round is the ban believed. If the way round adds no
more than 1.5 km and two and a half minutes, it replaces that piece of Google's line, and the
rest of the route is built on the corrected line. A dearer detour leaves Google's line alone,
since a long way round is also what a wrong ban in OpenStreetMap would look like; the turn is
marked instead, and the turn card, the step list and the car say "This turn may not be allowed.
Check the signs." A ban once found is remembered until the app closes. When the route is planned
again during a drive, a remembered or new ban is replaced by the way round up to 10 km, so a
driver who obeyed the sign is never sent back to it. A road that is missing from OpenStreetMap
does not snap, so it never reads as a ban. On #947's junction both routers went about 870 m
round for 82 m of road, and the phone's route took the legal way (+778 m).

### Where the two routes share the road

`HybridRoute.stretchesFor` walks Google's line in 20 m steps and marks each point more than
`OFF_M` (15 m) from the open route, or near it but running the other way (more than 90 degrees
off). The 15 m keeps a parking aisle 18 m from a street apart from the street, and the heading
test marks a line that turns round in the road and comes back along the open route's street, so
its U-turn gets a step. A marked run of at least `MIN_RUN_M` (40 m) becomes a stretch. Each
stretch is widened by `PAD_M` (90 m) and its ends are kept clear of corners, so the turn off the
shared road and the turn back onto it fall inside it.

Outside the stretches the two routes are on the same road, and the open router's steps are used
as they are, with lanes, exit numbers and sign text. An exit there that the open map has no
number for takes the number of Google's exit at the same place, when it is the exit step
nearest that exit; an on-ramp just past it is not. A step is used only if the open route
arrives at it and leaves it along Google's line (80 m before, up to 400 m after). A step that
fails gets a stretch of its own, so no step is dropped without something covering its place.

Google's reply lists its own exits and turns too, and each one needs a step. An exit with no
open-router step to its side from 150 m before Google's point to 400 m after, or a turn (where
Google's line bends 45 degrees or more) with none within 60 m, gets a stretch around it, so the
stretch's steps say it. So does a keep or slight turn off onto another road with no step in the
exit's window, though the line hardly bends there: one freeway splitting from another bends only
a few degrees. This also covers an exit whose ramp runs beside the open route's freeway, inside
the 15 m test, up to a fork on the ramp: the exit gets a stretch of its own, so the exit is said
as well as the fork. After the stitch the same check runs again.

A keep that still has no step then goes in as one. The map can draw a freeway split as ramps
leaving a main line that runs straight on, and then neither the open router nor the match has a
step there. The keep goes in at Google's point, to Google's side, and the step that runs through
that point is cut in two. The keep enters the road the route is on 150 m past the point, said as
any keep is: "Keep left onto US 50", or "Keep left to stay on I 80" when the road goes on. It
takes the open router's lanes at that junction, lit where they go the route's way, when the lit
lanes are at the keep's side. A straight-on step at the same junction becomes the keep instead
of a second step. Exits and turns that are still missing are left alone, and what is still
missing is counted for the trip file (SPEC 4.2, Stretches, switch `googleKeepFill`).

With no stretches at all, the open router's route is the route, with Google's time and traffic
colors on it. Its exits take Google's exit numbers the same way, and its route numbers the
compass letter Google's steps give them ("CA 1 N").

### Steps on a stretch

Where Google's line leaves the open route, the steps come from the first of these that works:

1. A map match. The stretch goes to Valhalla (`ValhallaRouter.matchWithEdges`), which snaps the
   line onto the road network and returns the steps of the roads it matched: street names, exit
   numbers, sign text. Valhalla also returns a confident route for a line that is on no road,
   so the answer is kept only if it stays close to Google's line: no run longer than 380 m, and
   no more than 8% of the line in all, more than `MATCH_OFF_M` (22 m) from it, and the two
   lengths within 6% of each other. The first and last 150 m of a trip are not compared, since a
   line often loops out of a parking lot. Where a kept match strays for a short way, the turns
   are read from the corners of Google's line, without names. OSRM's own matching on the public
   server takes 10 coordinates at most, so it cannot do this. A stretch over 180 km is not sent
   to the matcher, whose server refuses 200 km.
2. The map tiles. `LineNamer` in strict mode takes the turns from the bends of Google's line and
   the names from the tiles ([Naming from the map tiles](#naming-from-the-map-tiles), below).
3. The bends alone: "Turn right".

Tiles come second because, on 90 test routes, naming from the tiles alone put a wrong name on
1.4% of named turns and left about a quarter bare, and no threshold setting reached zero. With
the match first, a study against known steps gave 615 of 648 named turns the same name, 25 no
name and 1 a different name.

Valhalla returns no lane arrows. For a matched stretch, `laneDetail` asks the open router to
drive the matched path. It takes the open router's steps when the two paths agree to within
8 m, and otherwise borrows its lanes turn by turn.

The tiles do not wait for the match to fail. One second into a match that has not answered, the
tiles under the stretch are read as well (0.3 s on a reroute), so the names are already there if
the match is late. On a constrained connection, such as satellite, the tiles are read only after
the match fails. A matcher in good health answers a town stretch in 0.35 to 1.2 s and costs no
tile request.

All of this gets `HYBRID_WAIT_MS` (5.5 s). Past that, the route goes out on Google's line with
what each stretch has by then: its match if that finished, else names from the tiles already
read, else bare turns. One slow stretch does not cost the others their names. The open router's
own route never replaces a stretch, because it is the route through whatever Google went
around. A match whose road pieces did not come keeps its own steps, with no street names on its
turns, and the tiles only name its plain turns: the match has a step where one freeway hands
over to another with no link road in the map, and the tiles do not. A route that goes out past
the deadline, with any stretch bare, or with a match whose road pieces did not come is marked
short of names, and the drive asks for it again
([chapter 4](04-navigation.md#traffic-rechecks-and-faster-routes)).

### Naming from the map tiles

`LineNamer` reads Google's line every 8 m against the street lines in the map tiles. A turn is a
peak in the change of heading across 32 m either side, of 35 degrees or more: under 55 degrees a
slight turn, from 135 sharp, from 165 a U-turn. Each point takes the name of the nearest street
that runs the line's way, within 30 m in a car or 25 m on foot. A turn is said where the name
changes across it or the line bends 70 degrees or more. A name change with no turn is a rename:
the road pill shows the new name and the voice says nothing. A bend of 70 degrees or more that
keeps the name is a corner of that road, "Turn left to stay on" it. In a car, paths, cycleways,
rail lines and busways never name the line. Naming a whole route needs 60% of the line named
(50% on foot), or the result is dropped; strict mode, used on stretches, is never dropped for
that.

In strict mode a turn gets a street's name only when the street is within `STRICT_MAX_OFF_M`
(12 m), no street with another name is about as close, and the line stays on it for
`STRICT_RUN_M` (60 m).

Highway steps come from the link roads (`ramp=1` in the tiles' `transportation` layer), each said
once, the way Organic Maps and OsmAnd read junctions: the exit where the line leaves the highway,
even with no bend there, nothing along the ramp or where it merges, and a plain turn where it
ends at a street. A turn straight onto a highway at an intersection says "Turn left onto" it, and
a gentle bend on a highway with no road leaving it says nothing. A link that leaves a highway and
joins the same highway again (express and local lanes) is a keep, "Keep right to stay on" it. An
exit takes the route number of the road it leads to, never that of the highway it leaves, whose
lanes it runs beside at first. Two plain turns the same way within 50 m, onto one street, are one
turn, as OsmAnd reads them.

The tiles give a route number bare ("80") with its network beside it. It is written the way the
sign shows it, "I 80", "US 50", "CA 99", so it gets its shield, its compass letter and its
spoken form.

The tiles carry no exit numbers or signs, so an exit takes them from Google's own exit at the
same place ("Take exit 4A toward I-5 N: Redding"), along with the side it leaves on. Google's
reply holds every step at its exact point, also the ones its short step list leaves out. Where
Google gives no side, the side is the one the line first moves 3 m off the highway to, which
holds for a lane that runs on beside the highway and for a loop that turns 270 degrees. Where the
tiles miss an exit, Google's is said. A roundabout named for its place ("At Gatwick Interchange,
take the 2nd exit") and the way out of a parking lot are not exits.

Where one freeway hands over to another with no link road in the map and too little bend for a
turn, Google's keep or slight turn there is said as a keep, when the tiles show the highway's
name or number changing across it and have no step of their own within 150 m.

A turn the tiles leave bare, such as the short middle of a jog through a street grid, takes the
street of Google's own step at the same corner when that step turns the same way. A bare slight
bend on what the tiles read as one street, with no step of Google's near it, is a curve and is
not said. A street that curves on its own line and then crosses straight on into a new name is
read the same way as a curve that keeps its name: under 70 degrees it is not a turn, and the new
name is a rename. Google's directions give no step there either. Every test that could make the
bend a real choice must pass, or the bend is said: no street meets the curve, Google has no turn
there, the line goes straight on for 64 m after, the two roads meet end to end, and neither is a
highway. On the 46 stored lines no step changes. The tests are in
[SPEC 4.2](../../SPEC.md#linenamer).

### No wrong street names

"Turn right" sends nobody the wrong way. "Turn right onto Smith Street" at John Street does. So
a street name that cannot be confirmed is left out.

Valhalla's step text skips the short pieces inside a junction when it picks a name, and can name
a turn after a road 120 m further on, such as a bridge. Vela therefore asks the same server for
the matched road pieces (`trace_attributes`) and checks every turn against them (`checkedRoad`):

- A name is said only if the path is on that street within the step's first half and within
  `LEAD_MAX_M` (60 m), and stays on it for `HOLD_M` (20 m) or half the step. If the path is on
  another street for `RENAME_HOLD_M` (40 m), that name is said. Otherwise the turn has no name.
- Valhalla counts staying on a numbered route as going straight, even through a corner. Where
  the matched line turns 60 degrees or more with no step near and the street name changes
  there, Vela adds the turn. Where no other road for cars meets that corner within 20 m, the
  road only bends and takes its new name, and no turn is added.
- OSRM reads a rename's direction at the node, so a street that turns a corner into another can
  come out "straight" and go unsaid. A rename where its line turns 60 degrees or more within
  10 m is said as a turn, when another road the car may take meets it there. Where no other road
  does, the road only bends and takes a new name, and it stays a rename: Google writes "X turns
  slightly left and becomes Y" and says no turn. A nameless slip lane followed by "straight onto"
  a street is one turn onto that street, as Google says it.
- OSRM also calls some real corners a "turn straight": 39 degrees where a street ends at another,
  or a corner whose bend starts a few meters past the node. Where its line turns 25 degrees or more
  within 10 m of such a step, Vela says "Turn slight left" (a plain turn from 55 degrees), not
  "Continue onto". Google said a turn at six of the seven such corners its own directions passed,
  and at three of the seven that bend under 23 degrees. It is read after the split turns below are
  joined, since a slip lane's second half is "straight" too.
- The open router gives a step wherever a road leaves the route's road, so "Keep left" was said where
  one lane exits right and every lane goes on. Where Google's own steps have none within 400 m, and
  every lane (or most of them, or with no lane data the straightest way out) goes the route's way,
  the fork has no step. The lanes for a later exit still wait until that road is passed.
- An exit is taken to be on the usual side: the right where traffic keeps right. One that leaves on
  the other side says so, "Take the exit on the left toward Express Lanes", unless the lanes for it
  are known, which say the same ("Use the left lane to take the exit"). Google words both the same
  way. Which side is usual comes from the country borders the app carries for offline maps, since
  the open router's own answer is "right" everywhere.
- OSRM counts a street as one name when only a compass word at its start or end changes ("West
  Covell Boulevard" to "East Covell Boulevard"), and where that street bends at a junction it
  can say "continue slight left". When the line turns less than 45 degrees there, no road the
  car may enter leaves within 55 degrees of straight on or within 1.8 times the route's own angle
  (a fork), and no lane goes on straight, that is the street's curve and nothing is said, as in
  Google's directions. The new name still reaches the road pill. Where a road does go on
  straight, Google says "Slight left to stay on" the street, and the step stays. The tests are
  in [SPEC 4.2](../../SPEC.md#step-fixes-on-every-routers-output).
- The map matcher has the same case: a street that bends at a junction and keeps its name comes
  back as "Bear left to stay on" it. On a car route Vela reads the roads Valhalla lists at that
  junction. Where one the car may take goes on near straight ahead, it says "Keep left to stay on
  Russell Boulevard", or "Keep right toward" the sign when there is one; where the street only
  curves it says nothing; and with no list to read it keeps the step. Bicycle and foot routes keep
  it silent. A car step onto a road of another name is read the same way: a slight bend with
  nothing going on ahead is Google's "Continue onto X" and is not said, and a turn where no other
  road meets the path within 20 m is the road's own bend and is not said either. Both rules
  start only from a step that names its road, so the end of a nameless ramp keeps its turn.
- The open map draws a turn lane as a way of its own, which splits one turn in two: "Turn slight
  left", then "Turn left" onto the street. The pair is said as one turn when the lane is short
  and leaves the road gently. A left into a parking lot through a median's turn pocket is one
  "Turn left" too, from a pocket of up to 90 m that leaves the road at 25 degrees or less.
- At a roundabout, Valhalla's enter step carries the ring's own name. Vela says the street you
  leave by.
- A straight link with no sign, where a divided road goes on under a new name, is a silent
  rename on the matcher's steps as on the open router's. It is never "Take the ramp".
- A turn onto the street the driver was just told is said without the name. What counts is the
  name the driver has heard, not the one on the map: a long road that takes the cross street's
  name for its last block still gets "Turn right onto X" at that corner.

If the road pieces do not come back, matched turns have no street names. The stretch's plain
turns take the tiles' names when the tiles have them, and the route is marked short of names, so
the drive asks for it again. The open router's turn names get the same check against the pieces
under its own line. That request gets `OPEN_NAMES_WAIT_MS` (1.5 s), and with no answer its names
stand. The same pieces carry each road's class, which tells the lane advice which of the open
router's junctions are on a freeway (chapter 4, Lanes, signs and forks).

### Joining the pieces

`HybridRoute.stitch` places each stretch step on Google's line by its position, in the order
the matcher gave. Placed by the sum of the step lengths, a turn could land 100 m early by the end
of a long stretch. A left or right from a stretch is dropped if Google's line does not bend
there, and a U-turn if the line does not turn round. The turn just after a dropped U-turn, within
60 m, takes the side the line bends to. Where the map joins a cross street to a divided road's
far carriageway only, the matcher drives past the junction, turns round and turns into the
street, so its own side for that turn is against the car's heading: a left at a light would be
"Turn right". Where a stretch step and an open step describe the same junction, the open one is
kept for its lanes. The result is tagged `GOOGLE_HYBRID`.

The line drawn on the map is OpenStreetMap geometry where there is some, so it sits on the
roads the map draws. Guidance runs on Google's line.

A stretch with no matched shape would be drawn on Google's own line, which runs in the driving
lane: a meter or two to one side of the street's middle, enough to hang off a street drawn
from OpenStreetMap. `RoadCenter` nudges it over. Each point of the line, read every 6 m, moves
sideways onto the nearest road within 9 m that runs the line's way. Past 9 m, or between two
roads about equally near, the point stays where Google put it: there the map and the line
disagree about more than a lane, and Google's line is the one that knows where the route goes.
The moves are averaged over 18 m each way, so the line eases onto a road and off it. The roads
come from the tiles the naming already read, so nothing is fetched for it, and it runs once
when the route is built, never while drawing.

If the pieces cannot be joined, the older via snap runs when the two routes go different ways:
Google's line strays more than 700 m from the open route, or the open route more than 500 m from
Google's line (see Alternates). Failing that, the open route is driven.

### Fixes on every router's steps

The steps from every source (the open router, the matcher, the on-phone router and the tiles)
go through the same fixes before they are said, so they read as Google's do
([SPEC 4.2](../../SPEC.md#step-fixes-on-every-routers-output)). Most of them join two steps the
map splits into the one move a driver makes:

- The merge at the end of a ramp is part of the ramp's step, and so is the end of a ramp the open
  router calls a slight turn onto the freeway its sign named. A merge onto the road the car is
  already on says nothing.
- An exit that OpenStreetMap signs twice, on the exit lane and again on the ramp, is one exit.
- A turn with no name followed by a merge onto a named road is the turn onto its on-ramp: "Take
  the ramp on the left toward I 80". A turn with no name right after a short ramp is the ramp
  splitting, a keep.
- Going straight on onto a road that carries the route number of the road before is a silent
  rename (CA 1 through San Francisco, where Google says "Stay on CA-1 N" and has no step).
- On a route that follows Google's line, a fork on an exit ramp that only follows the exit's own
  sign is part of the exit, where Google's own steps have nothing there.

A turn is sharp only from 135 degrees. OSRM and OsmAnd call a turn sharp from 120, and Google, on
75 fixture trips in San Francisco, Sacramento and Davis, said "Sharp" at 10 of about 600 turns.
An Interstate's main line or a named freeway is named by its number, as Google names it ("Merge
onto I 80"), and a US or state route through a town by its street (dial `stepsByNumber`,
[chapter 11](11-drive-chrome.md#the-buttons-and-the-road-name)). A departure that names no road
says which way to set off, in English "Head west".
[Chapter 4](04-navigation.md#what-the-voice-says-and-when) has how these steps are worded: "Keep
left to stay on I 80", an exit whose sign names both directions of a route, and the sign after
"toward".

Every driving route then gets one last pass, `StepFit`, whatever made it (a GPX ride excepted).
Each left or right is looked at where the engine will place it, and the line has to turn that
way within 20 m. One that does not moves onto the nearest corner its way within 75 m that no
other step is on, or, naming no road, is dropped. An unnamed one that would be dropped, on a
corner of 60 degrees or more the other way that no step says, takes the line's side instead: its
side was wrong, and the corner would otherwise go unsaid. A gentle curve is no corner, and its
phantom turn still goes. Two unnamed turns 15 m apart that end up heading the way they started
are dropped together, and an unnamed turn followed within 60 m by "Continue onto" a road
becomes the turn onto that road. A match through a parking lot hops between aisles and can put
a pair of turns 30 to 60 m from the corners the line actually turns at; the pass leaves one turn
on each corner. When the lot is the destination's, the turn that enters it then reads "Turn left
into the parking lot".

### Street names in another script

The open router and the map tiles name a street as OpenStreetMap's `name` does, in the local
script: in Riyadh, "طريق الملك فهد الفرعي". Google's reply is always in English and calls the same
street "King Fahd Branch Rd". Where a step goes onto a street whose name is in a script other than
Latin, and Google's step at the same turn names its street in Latin letters and turns the same way,
the route keeps the pair (`Route.roadNamesLatin`). Google puts a turn where it begins, so its step
can sit up to 120 m before the open router's, at the start of a slip lane. The step keeps the map's
name. The step list, the turn card, the car's card and the voice show and say Google's name to a
reader whose app language cannot read the script; a Persian interface keeps the Arabic. A Google
step that stays on its road pairs only where the open router's street does not change there either,
and a local name Google calls two different things is left out.

The street the route starts on has no turn to pair at, so it pairs by the line instead. Both routes
follow one line, so the stretch the open router's first street covers and a stretch Google gives a
name are the same road where they overlap. If two of Google's names each overlap enough, the street
keeps the map's name. Google's first step says "Head west on X" when
it starts on a named street, and "Head toward X" when it starts on a bit of road it has no name for.
"Head toward X" counts only when Google's next step is at the open router's first corner and does
not turn onto X, so that X is the road the line joined without a turn. The last 120 m before that
corner are left out, since Google may put its turn there, and the overlap must reach 100 m (dial
`googleLatinDepartM`). On the Riyadh line Google heads toward Al Urubah Rd and turns at 260 m, the
open router's first corner is at 342 m, and the 222 m they share make "طريق العروبة" "Al Urubah Rd",
so the preview's first line reads "Head out on Al Urubah Rd" to an English reader. The arrival has
no rule of its own: its words name no street, and the street it ends on is a turn's
([SPEC 4.2](../../SPEC.md#linenamer), switch `googleLatinNames`).

### When a source does not answer

- Google does not answer: the open router's routes, with free-flow times, no traffic colors
  and no Google alternates.
- Google does not answer and the open route drives 30 m or more of farm or forest track, with
  ordinary road on both sides: Valhalla's car route kept off tracks replaces it, asked from the
  car's course on a reroute as the open router is. It must answer within 4 s (1.5 s on a
  reroute) and be at most 1.3 times as long plus 2 km. OSRM's car profile drives such a track as
  a slow road, and in much of Europe the track is closed to cars.
- The open router does not answer: the on-phone route when a downloaded region covers the trip,
  with complete named turns and no traffic. Without a region, Google's routes. The one that
  leads keeps Google's line with its turns named from the map tiles within 4 s (1.5 s on a
  reroute), as a picked route is when its own line cannot be built (`GOOGLE_LINE_NAMED`, no
  lanes). It is marked short of names, so the drive takes the full route once the open router
  answers. The rest keep Google's own short step lists (`GOOGLE_ABBREVIATED`), and so does the
  lead when the tiles do not name it. Google's short steps give about 2 of 10 turns. Each sits
  at its own point, which the reply gives beside it, between a start and an arrival of its own.
  A keep shows a keep arrow, and an exit a ramp arrow to the side of its ramp icon. A turn ban
  found earlier in the drive applies to these routes too, though no open route checks them. A
  reply with no steps at all gets a start and an arrival, so the drive still tracks and arrives.
- Neither answers and no region covers the trip: no route.

During a drive, the recheck swaps in full steps, street names or traffic once the missing
source answers. If the car is on the open router's own route, or one snapped through points of
Google's line, the recheck also puts it back on Google's line ([chapter 4](04-navigation.md)).
Every route carries a `RouteSource` tag naming what produced it, and the trip log records it.

### A start that turns out to be old

Right after launch the phone may only know where it was last. Directions opened then start from
there, and as soon as a live fix puts you more than 150 m away the open chooser asks again from
where you are (`PreviewStart`). The car's route preview does the same, for up to a minute.

### Alternates and the order of the list

The other rows are mostly Google's own alternates, since those account for traffic. They
arrive provisional (`GOOGLE_PROVISIONAL`): the line and the in-traffic time are Google's, and
the steps are placeholders until you pick the route. The open router's second and third routes
are offered only when its top route follows Google's course (no sampled point of Google's line
more than 700 m off it, and none of its own more than 500 m off Google's). Otherwise their times
are uncalibrated and would sort ahead of Google's. They take Google's exit numbers where an exit
of Google's lies on their line. The open router's top route is never offered beside Google's
line, since it is the way Google chose not to go.

Rows are sorted by the time each row shows (`durationInTrafficSeconds ?: durationSeconds`), so
the row tagged "Fastest" is the top row. On a tie, a named route goes before a provisional
one. Another route under a minute slower reads "About the same time", from a minute on "N min
slower than the fastest route", the same words in the list and under the picked route's time
(`routeTimeWord`). A route whose sampled points all lie within 150 m of an earlier row is
dropped, and the list stops at `MAX_ROUTES` (4). A "No tolls" route can still join it at the end
(Avoid tolls, highways and ferries, below).

### Express lanes and main lanes

Express, toll and carpool lanes often run beside a freeway as a roadway of their own, and Google's
logged-out directions cannot be told whether the car may use them. So Vela treats them as optional
(`SideRoads`). Two of Google's routes that differ only by running side by side, up to 70 m apart
for 500 m or more, are two roadways of one road, and the one Google needs more steps for, to get in
and out, is the optional one. When it saves no more than 2 minutes (dial `sideMainLossS`), the main
lanes lead. On captured trips the main lanes lead past San Diego's I-15 Express (58 s) and not past
Miami's I-95 Express (5 minutes). The express lanes are then usually not in the list at all, being
within 150 m of the first row. A sooner route on other roads can then sit below the first row
and keep the "Fastest" tag.

A driver who stays out of the express lanes has answered the question. The route moves over to the
main lanes without a word ([chapter 4](04-navigation.md)), and for the rest of that drive the
express lanes are not offered again. Where Google gives only the express lanes, the open router's
line, which stays in the main lanes, stands in for that stretch, with Google's time. A driver who
takes the express lanes gets Google's order from then on.

When every route Google gives is in the express lanes, there is no time to compare, and Google's
route stays until the driver shows otherwise. A trip with stops is not looked at, and nothing the
app reads marks a ramp as carpool-only.

### Picking an alternate

Picking a provisional route names it (`nameRoute`), and so does a drive whose own answer leads
with one. In a car it is built the way the top route is: its own line, the open router's steps
where the two share the road, the matcher or the tiles on the stretches where they part, and the
turn-ban check first (dial `pickedOnLine`). The open route is one from the answer that offered
the alternate, the one that keeps to it furthest, or a fresh ask when that answer is gone, with
the car's heading on a reroute. When the line cannot be built, `LineNamer` names its turns from
the tiles (`GOOGLE_LINE_NAMED`, no lanes; exit numbers and signs from Google's exits). Only then
is the open router snapped through 12 points sampled on Google's line: between two points it
takes its own fastest road, which is what the hybrid was built to stop. The snap is refused if a
point moved more than `VIA_SNAP_MAX_M` (40 m), if it ends more than 500 m from the destination,
if it is longer than Google's route by more than 5% plus 400 m, or if it has a spur: an
out-and-back with a turn on it, which a point snapped onto a side street produces. When that
fails too, the route is driven on Google's short steps. A drive on a snapped route goes back to
Google's line at the first re-check that builds it. The route keeps the Google time the list
showed, so picking it cannot move the row.

### A place as the destination

When the destination is a Google place, Google is asked for the place (its name, address and
feature id), not only its point, the way its own web page asks. The route then ends at the
place's entrance point. Asked for the bare point, Google ends on the road nearest the pin, which
for a large store can be the road behind the building. On twelve Davis and Sacramento stores the
end moved by 0 to 123 m. Reroutes and rechecks to the same point ask the same way
(`DestinationPlaces`), and so does a drive resumed after the app was closed. On the car screen,
a destination from the saved places, the recents or a navigation link carries no Google id and
is asked for as a point. A route made by snapping the open router to Google's course ends where
Google's line ends, at the entrance, up to 5 km from the pin.

That distance is for places with a lot of ground. The pin of San Francisco's airport is in the
middle of it, and Google's route ends on its access road, 1,573 m away. The end of Google's line is
the drive's end from then on: a re-check or a reroute counts as arriving when it ends within 500 m of
the pin or of that point, and the open router is sent to the same point when it has to stand in.

An access road is rarely where anyone wants to go. Google's reply for such a place also lists its
parts: an airport's terminals with their arrivals and departures, its garages and its waiting lot, a
hospital's emergency department. The route picker shows them as a row of chips under the mode tabs
(`PlacePartsRow`), and picking one makes that part the destination, so the route ends at its door.
The list costs no request, because it comes with the route already asked for.

### Stops

Google is asked for the trip through the stops: `DirectionsPb.withWaypoints` adds one waypoint
group per stop between the origin and the destination. The open router is routed through the
stops at the same time. A trip with stops gets one route, because neither router returns
alternates for one.

`RouteGeometry.stopsOnLine` checks that Google's line passes every stop, in order, within
`STOP_ON_LINE_M` (250 m), wide because a stop is often set back in a parking lot. A reply that
misses a stop is the direct trip, used only to compare speeds.

When Google's line passes every stop, a drive follows it the way a trip without stops does, one
leg at a time (`StopLegs`, `stopsOnGoogleLine`):

1. Both lines are cut at each stop. On Google's line the cut is the point nearest the stop's pin
   within 400 m (3% of the line on a long trip) of where Google's own leg lengths put the end of
   the leg: on a divided road the nearest pass of the whole line can be the far side, after
   Google has turned round. The open router's line is cut where it comes nearest the pin, which
   is where it put the stop.
2. Each leg is built as above: the turn-ban check, the stretches where Google's line leaves the
   open route, each named by the matcher, the tiles or the line's bends, and the open router's
   steps everywhere else. A leg on which the two never part still gets the open router's steps
   put on Google's line, so the whole trip is Google's line.
3. The legs are joined, one `RouteLeg` each, with Google's own time for each leg. The arrival
   and departure at each stop are dropped, as the open router's are, and the drive announces
   the stop by itself. When the road after a stop is not the one before it, the step that runs
   through the stop gets a name change there, so the road pill shows the new road.

The trip is built leg by leg because one that goes out to a stop and back on the same road
passes the same place twice, and the open router's steps for the whole trip could land on the
wrong pass. The `stopsGoogleLine` dial turns this off.

The two routers can put a stop beside a corner on different roads: Google's line goes straight on
past it while the open router reaches it on the cross street and turns back onto Google's road.
The open router's leg after such a stop then departs on Google's road, without that turn
(`departOnLine`, dial `stopDepartOnLine`), so the road pill and the first line after the stop
name the road the car leaves on. A stop the router puts at the corner itself has its next leg
depart on the road round the corner, and that road stays as a name change at the stop when the
legs are folded into one (`RouteGeometry.foldVia`).

A reroute through stops goes the way the car is going, as one without stops does. Google's route
through the stops is asked with no heading and can start back the way the car came; when the open
router's, asked with the heading, turns the car round less before the first stop and costs little
more, it leads, on Google's clock (dial `stopsTurnRound`). When a reroute takes the open router's
route because Google was late or its line through the stops was not built in time, the route is a
stand-in, and the first re-check that brings Google's line through the stops takes its place.

When a stop cannot be found on either line, or a leg cannot be built, or Google missed a stop,
the older comparison stands:

- The two go the same way: the open route, with Google's time and traffic colors. The same way
  means no point of Google's line more than 700 m from the open route, and (`divergeBack`, on
  by default) no point of the open route more than 500 m from Google's: an open route that
  runs out one exit the wrong way and comes back stays close to every point of Google's line.
- Google went another way: the via snap, leg by leg, with 12 points per leg and the real stop
  between them. A stop may snap farther than 40 m. The snap is used when Google's time is
  within `SNAP_ETA_MARGIN` (1.2) of the open route's calibrated time, or when an avoid is on.
- Otherwise the open route, its speed rebased on Google's.
- The open router does not answer: each leg on the phone, joined into one route
  (`chainOnDevice`). If a leg fails, Google's own route, which has lost the stops if Google
  ignored them.

During a drive, a stop added on the phone goes after the stops still to come, where the stops
editor can move it. The car screen adds no stops. The drive plans again from where you are
(`NavSession.addStop`), and the stops editor's Done and "Remove next" use the same path
(`setStops`). The new route is asked as a reroute is: from the car's course, with its track
behind it, under the reroute's deadline, so it starts the way the car is going. A first turn
already out of reach shows unsaid and is asked again past it. The replan skips the reroute
cooldown. The new list is the plan at once, so if the fetch fails the next reroute or recheck
routes through it. A drive resumed after the app was closed keeps the stops still ahead
([chapter 4](04-navigation.md#resuming-after-the-app-was-killed)).

A round trip goes from where you are, through its stops and back. "Back to start" in the Stops
sheet adds the first row again as the destination. When that row is "your location", the end
becomes a fixed point where you are as the trip is planned, named "Starting point", while the
start follows you as on any trip from your location. Reopened, the sheet shows the end as "your
location" again, and a trip pinned to the home screen keeps it so: tapped elsewhere, the round
trip starts and ends there. How the drive avoids arriving as it leaves is in
[chapter 4](04-navigation.md#the-per-fix-loop).

### Avoid tolls, highways and ferries

The three switches apply to driving and ride every fetch, including the reroutes, rechecks and
stop changes the drive makes itself. Avoiding cameras is [chapter 3](03-cameras.md).

Online they ride on Google's request, and Google's route is the avoiding route.
`DirectionsPb.withAvoid` sets the flags Google's own web page sends, in the request's `!6m`
feature block. The open router's own routes are not offered, because they were computed
without the avoid.

Google's reply marks each route that has tolls ("This route has tolls.", read by its icon so the
language does not matter), and that row says "May have tolls" as soon as it appears, alternates
included. The reply offers no way round. So with the Avoid tolls chip off, the chooser also asks
Google for the same trip with tolls avoided (Settings > Navigation > No-toll route option, also
in Settings > Privacy with the other Google switches). The avoid flag changes the route only when
the fastest one uses a toll road. When the avoiding route runs the same way as the fastest, or
Google still marks it as tolled, nothing more is said. When it differs, the fastest row says "May
have tolls" and the avoiding row says "No tolls", added at the end of the list, past the usual
four if need be, when it is not already one of the routes. Each row shows its own time and
distance. The word is "may" because Vela has no toll record behind it. A drive started on the
"No tolls" row keeps avoiding tolls in its reroutes and rechecks, so a recheck never offers the
tolled route back as faster.

Google gives no toll price. For a road in Vela's toll file, a route row shows the toll for a car
in place of "May have tolls". A route is on a toll road where it runs along one of the road's
lines, within 25 m and the same way, for at least 1 km, so a route that only crosses it on an
overpass pays nothing. The file holds Ontario's Highway 407 ETR, which is priced by the
kilometer, with a rate for each of 12 zones that changes with the direction and the hour.
Vela does not know where one zone ends and the next begins, so it shows a range: the kilometers
you drive on the road, at the cheapest zone's rate and at the dearest zone's rate for your
direction and the time you reach the road. The $1 trip toll is in both ends of the range. Without
a transponder the camera charge of $5.30 per trip is added; "I have a toll transponder" removes
it. The range is wide in the rush hours and narrow at night; under 25 cents or 5 percent it
reads as one price. With "Depart at" or "Arrive by" picked, the toll is for the time you would
leave.

The file also holds Quebec's two toll crossings, the A-25 bridge between Montreal and Laval and
the A-30 bridge over the St. Lawrence. A car pays for each crossing, both ways, however much of
the bridge it drives. The A-25 costs $4.20 in the weekday peaks (6:01 to 9:00 and 15:01 to
18:00) and $3.36 at other times. A car with no account is billed by its plate, with a $6.50
administration fee for each crossing, which the row shows too. The A-30 costs $4.40 at all hours
and is paid at the booth. An electric vehicle registered in Quebec with a transponder does not
pay, and a truck pays more.

The file is data, downloaded from Vela's `tolls` release; the app uses the newer of that and its
own copy. A weekly job reads the 407's published rate chart, and each read vouches for the rates
on it for 60 more days. A new chart becomes a set of rates of its own from the day it takes
effect. If the job stops reading the chart, the price disappears after those 60 days and the
route says "May have tolls" again, so an old price is never shown. The bridges publish their
rates as PDF files, which the job does not read, so their rates are written into the file by
hand, each with the last day it is used: 31 January 2027 for the A-30, whose rates end then, and
31 May 2027 for the A-25, whose grid changes each 1 June. A rate not renewed by then lapses the
same way. The roads' lines come from OpenStreetMap.

"Warn before a route with tolls" (Settings > Navigation, off by default) makes Start ask first
on a drive whose route says "May have tolls" or shows a toll price. The question gives the price
when Vela has one. "Avoid tolls this trip" plans the trip again without tolls and keeps the
chooser open so the new routes can be compared; the chip shows on, the drive's reroutes keep
avoiding tolls, and the saved Avoid tolls choice is left as it was, so the next trip opens
without it. Continue starts the drive. "Don't ask again" turns the warning off. The place
sheet's one-tap Start and a link set to start a drive ask the same question as soon as the route
is in. The warning knows only what the route rows know, so a route with no toll note and no
price starts without a question, such as one through a charge zone Google does not mark. Android
Auto never asks.

The open router cannot avoid anything. The FOSSGIS profiles were built without excludable
classes and a request carrying `exclude=` is rejected whole, so `OSRM_SUPPORTS_EXCLUDE` is
false and the parameter is never sent.

When Google does not answer and a region is downloaded, the on-phone router computes the
avoiding route from the road attributes, within `AVOID_ONDEVICE_TIMEOUT_MS` (4 s). With no
region, or none in time, the other open service, Valhalla, is asked for a car route told to keep
off them, for a trip without stops. Its options are preferences, so its route counts only when
its own summary says it used none of what was avoided. If nothing honored the avoid, the routes
are tagged `avoidNotHonored`, and the chooser shows "may still use tolls, highways, or ferries"
when every route carries the tag.

### Times and traffic colors

| Route | Time shown | Traffic colors |
| --- | --- | --- |
| Google's line with open steps (the top route, a picked alternate, a trip with stops) | Google's in-traffic time | Google's |
| Open route on Google's course | Google's in-traffic time, scaled by distance | Google's |
| Other open route (an alternate, stops off Google's course) | Free-flow time, calibrated, times the traffic ratio | Where it shares Google's road |
| Google alternate | Google's time for that route | Google's for that route |
| No Google answer, on-phone route, bike route | The router's own time | None |

Each row's time is colored by the route's traffic grade (`Route.trafficGrade`), and the word
beside it says the same: "heavy traffic" in red when the live time runs over 1.4 times the
typical time and adds at least 5 minutes, "moderate traffic" in amber over 1.15 times with at
least 2 minutes, "light traffic" in green otherwise. The minutes keep a short trip green when a
few seconds of traffic would push the ratio over the line. The drive bar and the car color the
time left by the same thresholds, applied to the trip still ahead
([chapter 11](11-drive-chrome.md#the-bottom-bar-and-the-step-list)). The two floors are remote
dials ([SPEC 4.2](../../SPEC.md#traffic-grade)).

`applyTraffic` puts Google's numbers on an open-router route. The calibration is Google's
typical time over OSRM's free-flow time for the same course (clamped 0.5 to 3.0), and the
traffic ratio is Google's in-traffic time over its typical time (clamped 0.5 to 4.0). The
calibration exists because OSRM's speed model has no signal timing and runs well under
Google's typical time on streets with traffic lights. One is computed per reply, from the open
router's top route when it follows Google's course, and applied to every open route in the
reply. Calibrating each route separately would reorder them. An open route through stops that
leaves Google's course is put on Google's clock by the ratio of the two average speeds instead.

`RouteGeometry.transferSpans` moves colors onto a line with different geometry: a sample of
Google's span within 35 m of the other route colors that spot. Road Google did not drive stays
uncolored.

### Depart at and Arrive by

The keyless request has no departure time, and a time put into it is ignored or refused. So
picking "Depart at" or "Arrive by" asks for nothing new on a drive, a walk or a ride; only
transit plans again ([chapter 9](09-transit.md)). The chooser shows a window worked out from
Google's typical spread for the trip, its usual best and worst times
(`Route.typicalRangeSeconds`): for Depart at, the span of arrival times, and for Arrive by, the
span of times to leave, each marked "in typical traffic". With no spread (a short trip, a walk,
the on-phone route) it shows one time from the route's own. Leave now shows the arrival clock and
the usual range of the trip's time. A time already past becomes the next five-minute mark from
now, and a message says so. A toll is priced for the leaving time (above).

### Reroutes

A reroute during a drive is the same decision under a deadline: one try per source, 1.5 s for
the stretches, no lane detail, and the on-phone route taken early where a region covers the
trip. A route whose matched stretches went without lanes is re-checked within about 20 seconds,
and the same course built with its lanes takes its place. An on-phone route taken on a reroute
is joined back to the route the car left, at its first step 3 km past where the car left it, so
Google's roads, names, lanes and exits stay from there on (`RouteRejoin`).
[Chapter 4](04-navigation.md#rerouting) has the deadlines.

A reroute starts the way the car is pointing. The open router gets `bearings=<heading>,65` on
the first waypoint: wide enough for GPS noise and a car mid-turn, narrow enough to exclude a
U-turn. The on-phone router gets the heading as a soft preference. Google's request has no
heading field, so a Google route that sets off more than 120 degrees against the car's heading
is set aside when the open router answered. Without these, a reroute computed just past a
missed turn says "make a U-turn", and so does the next one. A planning fetch sends no heading.

Setting a route aside has a price limit (`RouteGeometry.forwardChoice`). A forward Google route
is taken only when it costs at most 3 minutes, or 8 percent of the trip when that is more, over
the best one. With none, the open router's own route is used when it is that close to the best
route's time without traffic: it was asked with the heading and usually goes round the block.
It runs on the set-aside route's
clock and traffic, so its arrival time is Google's from the first answer instead of the open
router's fast one until the next recheck. The drive goes back to Google's line at the first
recheck whose route does not turn the car round. When going on costs more than that either
way, the best route stands and the car is told to turn around. The limit keeps a forward route
20 minutes longer from replacing the best one.

A route that backs up counts as setting off against the car too: one whose first 60 m reach
more than 12 m behind where it starts, as a U-turn to the street just passed does before it
turns up that street (`RouteGeometry.startsBehind`).

A reroute's first turn can be too near to make: under 5 seconds away, often a side street or,
leaving a parking lot, the next aisle. The route still shows at once, as Google's does, with
that turn left unsaid, and once the car is 10 m past it the route is asked again from there and
swapped in without a word, up to twice. Waiting for a better answer before showing any can leave
a car in a parking lot with no route for 12 s. A car that takes the turn after all, near the line
past it and going its way, is not asked about again.

Starting the right way is not enough. A route can set off the car's way, go round a small block
and come back along the road just driven, to the turn the car missed. The reroute passes the
car's own track, the last 300 m it drove, and a route that runs back along it in its first
400 m turns the car round as surely as a U-turn (`RouteGeometry.goesBack`). The track starts
where the car last turned round, so after a U-turn of its own the way on back down the road is
not read as turning round again. A route can also go on ahead and then turn round on its own
line: a U-turn in the road 600 m on, or right up a side street, a U-turn there and left back
onto the road the other way. It counts as turning round further on when, in its first 1,500 m,
50 m or more of it runs back within 15 m of its own earlier line (`RouteGeometry.doublesBack`).
A route that loops off its road and back counts the same (`RouteGeometry.loopsBack`), when the
loop starts in its first 5 km: it drives a stretch twice the same way (off the road, round, and
back on behind where it left), or it makes four or more short turns in a row, each within 120 m
of the last, and then runs along the road it left, either way, within 25 m. That is the open
router going round a small block off the next exit of a divided highway and back down its far
side, where Google turns once at the end of the ramp; the far side is too far off for
`doublesBack`. The first 100 m are left out, the way out of a lot.

Both routers' routes are tested, the open router's alternates included (`forwardPick`), with the
same price limit, and ranked: going on first, then turning round further on (round a block, or
back from the next exit), then turning round where the car is. The routes are listed by time after
that, and the one picked stays in front of a sooner one that turns the car round more
(`leadFirst`). A route that still turns a moving
car round where it is, when nothing better was offered at any price, is not shown: Vela asks
again 3 s later, twice at most, and then takes what it has. When going on was offered and cost
too much more, the turn-round is taken at once. A car stopped at a light keeps the course it had
while moving, so a reroute from the stop is not free to send it back the way it came, unless its
track since shows it crawled round a corner or turned in the road. When the open router does not
answer, Google's routes, or the phone's, are weighed the same way among themselves.

### Walking

Walking routes come from the open foot router. Google has no traffic to add on foot and its
walking steps are shortened. `walkRoutes` also asks Google for its walk when planning and puts
it first in the list only when it is at least 15% shorter (`WALK_GOOGLE_SHORTER`), which happens
where OpenStreetMap lacks a path or a crossing, or when the open router gave nothing. On Davis
and Sacramento trips the open walk matched or beat Google's. On a Dhaka trip Google's was 4.6 km
against 5.6 km. Both lengths go on the trip record as a `walk:` note.

Where sidewalks and crossings are mapped as ways of their own, the open router walks them and has
no name for them: every turn comes out bare, and each crossing between two sidewalks is "Turn
right, then turn left". `WalkSteps.tidy` names the open walk from the tiles with `LineNamer`, as
Google's walk is named (a sidewalk takes its street's name), and takes a turn followed within 25 m
by another as one movement, no turn at all when it ends the way it began. Each part has its own
switch (`walkOpenNamed`, `walkJogs`, SPEC 11.5).

A walk is planned from where the phone was before Start, often a corner or two from where the
walker stands by then. The first fix passes the corners behind without a word
(`NavEngine.passedAtStart`, switch `walkStartPass`), so no "Turn right" is said for a corner
already behind the walker.

Google's walk keeps its own line, and `LineNamer` names its turns from the tiles. At least half
the line must be named or the route is dropped, and a road bridge's name never labels the
street under it. The line is never snapped through the foot router. Points on Google's line
land on the far sidewalk or a flyover deck, and a route snapped through them doubles back at
each one (20 to 110% longer on Davis, Sacramento and Dhaka walks).

A walk or a ride that crosses water on a ferry has a "Take the ferry" step where it boards. The
open routers include passenger ferries, which run on their own timetable.

### Bikes

With Settings > Navigation > "Bike routes prefer bike lanes and quiet streets" on (the
default, `RoutingPrefs.bikeSafe`), a bike trip is routed for safety:

1. The on-phone bicycle profile, where a region covers the trip. It prefers signed cycle
   routes and lanes. It gets 6 s, or 3 s on a reroute.
2. Otherwise Valhalla with bicycle costing and `use_roads` at 0.1. On a Davis trip that gave
   26 steps along a cycleway corridor, against four turns down a county road at 0.9. A trip
   without stops also gets two alternates. Its steps are translated into OSRM's grammar, so
   guidance reads the same.
3. If neither answers, or with the setting off: the fastest route from the OSRM bike backend,
   with Google's bike routes as alternates.

Bike routes carry no traffic. Bike-share trips, from the Bike tab's "Bike share" chip, are in
[chapter 9](09-transit.md#bike-share-trips).

Beside a walk or a ride, the Drive tab's time comes from Google's reply alone, with no drive
route built for it. The full drive is built only when Google does not answer.

### Riding a GPX track

Open or share a `.gpx` file with Vela and it plans a bike trip from the start of the track to
its end. Vela does no routing of its own: start somewhere else and the route is still the
track, and guidance starts when you reach it.

The track is matched to the roads in pieces of about 5 km, each cut where the track runs
straight, by Valhalla with bicycle costing. One-way streets count as ridable both ways, since
the track is the rider's own line. Where the bicycle match leaves the track (a park path closed
to bikes, detoured around the block), 150 m either side is matched again with pedestrian costing
and spliced in when it stays closer to the track. The pieces are matched three at a time, no
bigger a burst on the shared community server than an ordinary drive, and only once: a track
ride makes no rechecks. A piece neither matches gets its turns from the track's bends, named
from the map tiles. Where the matcher turns back and the track does not (a U-turn around a
divided road's median), the out-and-back is cut and said as the one turn the rider makes. Two
turns closer than 15 m are one movement: a sidewalk jog across a road is dropped, and anything
else is said as one turn. A turn the road does not make, where a short way such as a bridge is
drawn at an angle, is dropped. Turns are spoken as on any other route, in the directions
language.

The route is drawn with the solid line, and the whole track stays drawn in purple, with a green
pin at its start, from opening the file until the ride is ended or the trip is closed, after
arrival too. The track is not saved: it unloads then, so a later bike trip to the same place is
routed as usual.

Away from the track Vela does not reroute and does not look for a faster route: there is no
chime and no "Rerouting". The voice says where you stand. Start on the track and it says "Route
started" with the first step. Start away from it and it says "Go to the start of the route",
then "Route started" with the next turn when you reach the line ("Route started. In 40 meters,
turn left"). Three fixes in a row off the line say "Left the route", and two back on it say
"Following the route". While you are away, the turn card, the notification, the mini map and the
car screen say "Go to the start of the route" or "Return to the route" with the distance to the
track, and the prompts start, or pick up again, when you reach it.

On a track ride the prompts come at a cyclist's distances: the first about 35 seconds out (at
least 150 m), the second about 10 seconds out (at least 50 m), and two turns are said together
("Turn left, then turn right") only within 60 m. The constants are in
[SPEC 4.3](../../SPEC.md#riding-a-gpx-track).

### Offline: the on-phone router

For driving and walking, `ObfRouteEngine` answers when the open router cannot. It returns one
route, with no alternates and no traffic.

The router is given every installed region file whose box intersects the trip's padded box
(a quarter of the trip's span, at least about 30 km), so a route can cross from one file into
the next. A region's box can contain a point its data does not. So each end of the trip must
have a road within `ENDPOINT_SNAP_M` (2 km) in those files, and the route found must start and
end that close to the trip's ends. Without this the router joins the nearest roads it has,
tens of kilometers from each end.

Memory limits the plain search. It has no precomputed shortcuts, and past `MEMORY_MB` (256) it
fails instead of slowing down. The app already runs near its heap ceiling, so the budget stays
there. Car profile on a desktop at 256 MB: 57 km in 5.65 s, 151 km fails.

OsmAnd's highway hierarchy (HH) removes that limit. The bake writes precomputed shortcuts
between the main roads into the region file: a car set, a second car set for avoiding
highways, and a bicycle set. Avoiding tolls or ferries filters the default car set. On a dense
136 MB region file at 256 MB, a 256 km drive that ran out of memory after 27 s on the plain
search took 0.5 s and 32 MB with HH. On a Pixel 4a the Delaware file routes 148 km in 0.7 s
using 71 MB.

The router falls back to the plain search when a file has no HH (a region downloaded before
the rebake) or when the trip crosses into a second file. Walking always uses the plain search,
which failed past about 28 km on that file. Where the app waits a fixed time for this router
(an avoid, a bike route, a reroute), the search is stopped when the time is up.

OsmAnd marks a turn where a road only bends as one not to speak, and Vela folds it into the step
before as a rename. A left or right of under 20 degrees is a continue, and a turn is sharp only
from 135 degrees, as on the other routers. A ferry leg has a "Take the ferry" step where the
route boards, as on the online routers. OsmAnd itself gives a crossing that goes straight on no
step at all, and a ferry boarded from a pier the U-turn onto it. A reroute passes the car's heading as the search's
starting direction. The same files answer the posted speed limit, and give the Latin names the
voice and the banner use for a road named in another script than the guidance language's
([SPEC 9.2](../../SPEC.md#92-foreign-scripts)).

### Use Vela without Google

Settings > Privacy > "Use Vela without Google" makes the Google directions call return empty
before anything is sent. Every caller reads that as "Google did not answer": routes come from
the open routers alone, with free-flow times, no Google alternates and no Google fallback. An
avoid is honored by the on-phone router in a downloaded area, else by Valhalla's car route on a
trip without stops. "Live traffic only when I tap", in the same section, does the same until
you tap Show traffic on the route list.

### Saved routes

"Save this route" in the chooser's ⋮ menu stores the route's line, its two ends, the travel mode
and a name, "Route to <end>" or "<start> to <end>" when the trip was planned from a place; the
list under Settings > Saved places shows the start and the end under the name. A later trip with
no stops, in the same mode, that starts within 1 km of the saved start and ends within 250 m of
the saved end is offered the saved route (`SavedRoutes`):

- If a route already on offer goes the same way (every 25 m sample within 60 m, in both
  directions), that row takes the saved name.
- Otherwise the router is asked for the trip through points on the saved line where it leaves
  the fastest route for 150 m or more: one in the middle of each such stretch, and one more for
  each 2.5 km of a long stretch, at most 8 in all. The drive keeps the points as silent stops,
  so a traffic re-check keeps you on your route.

Leaving a saved route lets go of it. The reroute drops the hidden points and goes the fastest
way to the destination, and Vela says so once: "You left your route. Taking the fastest way."
Real stops are kept. A camera detour is let go the same way, without the announcement.

A matching saved route leads the list, selected, with a "Your route" chip and a live traffic
time.

Opening a saved route from "Your routes" or Settings plans its own trip. A route planned from a
place starts from that place, so its routes come at once, wherever the phone is and before it
has a fix. A route planned from your location starts from where you are now.

A trip with stops can be saved two ways, set by "Stop at these places" in the save dialog. On,
it is a run: the stops are real stops, it is never offered as an alternate, and you start it
from "Your routes" with every stop loaded. Off, the stops only shaped the line. A trip takes
at most 10 stops. Edit, rename, pin and delete are in Settings > Saved places.

During a drive the app keeps one fix per 15 m in memory. On arrival, if the drive was at least
500 m long and left the planned route for a real stretch, the arrival card offers "Save the
way you drove". A replayed trip never offers it.

### Checking the steps

A route can have the right number of steps and still say a turn in the wrong place, or name the
wrong street. So a change to routing is checked against the line itself and against Google's own
steps, then on a few real trips with the step list read by hand
([SPEC 4.2](../../SPEC.md#checking-a-trip)).

- Every hybrid route logs one line from `StepAudit`: each left or right must sit where the line
  bends that way within 40 m, and each corner of 60 degrees or more must have a step within 60 m.
  Each route also records how its steps were made (`Route.made`: the source of each stretch,
  whether names fell short, what `StepFit` moved), and a shared trip file keeps it.
- 46 of Google's lines, captured between points in US and world cities, are kept with the tests.
  `NamingStudyTest.replayCapturedLines` builds the route for each the way the app does and checks
  its steps, and `tileStepCensus` counts the tiles' steps before and after a change to the
  naming. The figures in this chapter that say "on the 46 stored lines" come from these.
- Twenty-one more lines outside the US, such as Dublin, Sydney, Mumbai, Berlin, Paris, Toronto,
  Sao Paulo and Riyadh, carry every one of Google's steps. `WorldDrivesTest` runs them through the app's route
  building and a simulated drive, in English and in the country's language, with the phone's
  region set to the country. It fails on Interstate wording abroad, miles where the signs are
  metric, feet or a numbered exit on a UK phone, and a roundabout drawn going round the wrong way
  for the side of the road, and it lists where the steps differ from Google's.

## Limits

- The open router and the matcher are community servers with no guarantee. When OSRM does not
  answer, a drive gets the on-phone route, or Google's line named from the tiles, else Google's
  short steps. When Valhalla does not answer in time, stretches fall to tile names. These have
  no lanes, and have exit numbers and signs only where Google's reply has the exit. Stretches
  fall to bare turns only when the tiles did not load either. That is more common on a reroute,
  where the stretches get 1.5 s. Bare turns last until the drive's next recheck that comes back
  named, about 20 seconds. Self-hosting both would fix this and would allow `exclude=`.
- A road that leaves a junction and then curves away is called a turn when the map draws an
  angle at the junction's node. Telling it from a real turn by the shape of Google's line was
  tried and dropped (roadmap history, dead ends).
- The open router's turn names go out unchecked when the road pieces under its line are late.
  On the 90 test routes the check removed 5 turn names and kept 457.
- A picked alternate whose own line cannot be built (no open route to build it against, or a
  failed stitch) is named from the tiles in the lenient mode, which can put a neighboring
  street's name on a turn, and only then snapped. A trip with stops whose Google reply misses a
  stop, or whose legs cannot be cut, still uses the older comparison and the via snap.
- With Google down or off, an avoid is honored only by the on-phone router in a downloaded
  region or by Valhalla's car route, each within 4 s. Valhalla takes no trip with stops, and its
  options are preferences, so where no other way reaches it gives no avoiding route.
- Toll prices exist only for the roads in the toll file: Highway 407 ETR and the A-25 and A-30
  bridges. Every other toll Google marks says "May have tolls", and a charge Google does not
  mark says nothing. A holiday on a weekday is priced as a weekday, though the A-25's grid
  prices it as a weekend day.
- The open router's alternates share one calibration and Google's single traffic ratio, so two
  of them cannot be ranked by live traffic.
- Long offline trips need HH: a region downloaded since the rebake, both ends in one file, by
  car or bike. Otherwise the plain search covers a metro area. A trip that leaves the installed
  regions has no offline route.
- No departure-time planning for driving, walking or cycling. The route for a later time is the
  route for now, and its window is Google's usual spread for the trip, not a forecast for that
  hour. The chooser's time and its departure and arrival windows follow the 12 or 24 hour clock
  chosen in Settings.
- Google gives no driving route in South Korea, so a drive in Seoul is the open router's alone,
  with no traffic.
