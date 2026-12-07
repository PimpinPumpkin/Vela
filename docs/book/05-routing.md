# 5. Routing

## What you see

You pick a destination and the chooser shows up to four routes, fastest first, each with an
arrival time, a distance and a line colored by congestion. You pick one and drive it with every
turn announced. Add a stop and the route goes through it. Tick "Avoid tolls" and the route
leaves the toll road. Lose signal in a downloaded area and routing keeps working.

On a drive, the line is Google's route and the turn instructions come from open data. Other
modes and situations differ, as described below. The full list of thresholds is in
[SPEC section 4](../../SPEC.md).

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
  open router's route requests, so a server that moves or asks Vela to back off is a push, not a
  release ([SPEC 11](../../SPEC.md#community-services)).
- The map's own vector tiles (zoom 14), from a downloaded region's basemap file when it holds
  the tile, else from OpenFreeMap. `RoadNameTiles` reads street names and shapes from them.
- The on-phone router: OsmAnd's Java router (GPLv3, vendored) over the `.obf` region files you
  download ([chapter 2](02-data-and-rebakes.md), [chapter 8](08-offline.md)).

Transit directions are [chapter 9](09-transit.md).

## How it is decided

### Driving online: Google's line

A planning request asks Google and the open router at the same time, each up to three times
with a short jittered backoff. Google's tries and backoff are remote dials, and Google is not
asked again once it refuses ([chapter 7](07-talking-to-google.md)). The line you drive is
Google's top route, because Google knows about closures and traffic and the open router does
not. The steps come from open data.
`GoogleMapsDataSource.directions` runs the request and `HybridRoute` joins the pieces.

### A turn Google takes that OpenStreetMap bans

Google sometimes takes a turn that a sign forbids and OpenStreetMap records as banned (issue
#947). Where Google turns at a junction the open route also reaches but leaves another way,
`TurnBans` asks OSRM to drive just that turn, 40 m in and 40 m out, with the headings fixed. A
legal turn comes back about 80 m long. A banned one comes back as the way round. Valhalla is then
asked the same, and only when both go round is the ban believed. If the way round adds no more
than 1.5 km and two and a half minutes, it replaces that piece of Google's line, and the rest of
the route is built on the corrected line. A dearer detour leaves Google's line alone, since a
long way round is also what a wrong ban in OpenStreetMap would look like; the turn is marked
instead, and the turn card, the step list and the car say "This turn may not be allowed. Check
the signs." A ban once found is remembered until the app closes. When the route is planned again
during a drive, a remembered or new ban is replaced by the way round up to 10 km, so a driver who
obeyed the sign is never sent back to it. A road that is missing
from OpenStreetMap does not snap, so it never reads as a ban. On #947's junction both routers
went about 870 m round for 82 m of road, and the phone's route took the legal way (+778 m).

### Where the two routes share the road

`HybridRoute.stretchesFor` walks Google's line in 20 m steps and marks each point more than
`OFF_M` (15 m) from the open route, or near it but running the other way (more than 90 degrees
off). At 25 m, a parking aisle 18 m from a street counted as the street, and a line that turned
round in the road and came back along the open route's street read as on it, so its U-turn had
no step. A marked run of at least `MIN_RUN_M` (40 m) becomes a stretch. Each stretch is widened
by `PAD_M` (90 m) and its ends are kept clear of corners, so the turn off the shared road and
the turn back onto it fall inside it.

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
exit's window, where the line hardly bends: one freeway that splits from another bends a few
degrees, and the 45-degree test missed it. An exit ramp can run beside the freeway, inside the 15 m test, all the
way to a fork on the ramp; the stretch then began at that fork, the exit's gore sat on the open
router's part of the line, where its route went straight on with no step, and only the fork was
said. After the stitch the same check counts what is still missing, for the trip file.

With no stretches at all, the open router's route is the route, with Google's time and traffic
colors on it.

### Steps on a stretch

Where Google's line leaves the open route, the steps come from the first of these that works:

1. A map match. The stretch goes to Valhalla (`ValhallaRouter.matchWithEdges`), which snaps the
   line onto the road network and returns the steps of the roads it matched: street names, exit
   numbers, sign text. Valhalla also returns a confident route for a line that is on no road,
   so the answer is kept only if it stays within `MATCH_OFF_M` (22 m) of Google's line and the
   two lengths agree within 6%. The first and last 150 m of a trip are not compared, since a
   line often loops out of a parking lot. Where a kept match strays for a short way, the turns
   are read from the corners of Google's line, without names. OSRM's own matching on the public
   server takes 10 coordinates at most, so it cannot do this.
2. The map tiles. `LineNamer` in strict mode takes the turns from the bends of Google's line. A
   turn gets a street's name only when the street is within `STRICT_MAX_OFF_M` (12 m), no
   street with another name is about as close, and the line stays on it for `STRICT_RUN_M`
   (60 m). Highway steps come from the link roads (`ramp=1` in the tiles' `transportation`
   layer), each said once, the way Organic Maps and OsmAnd read junctions: the exit where the
   line leaves the highway, even with no bend there, nothing along the ramp or where it
   merges, and a plain turn where it ends at a street. A turn straight onto a highway at an
   intersection says "Turn left onto" it, and a gentle bend on a highway with no road leaving
   it says nothing. The tiles carry no exit numbers or signs, so an exit takes them from
   Google's own exit at the same place ("Take exit 4A toward I-5 N: Redding"), along with the
   side it leaves on. Where Google gives no side, the side is the one the line first moves 3 m
   off the highway to, which holds for a lane that runs on beside the highway and for a loop
   that turns 270 degrees. Google's reply has every step at its exact point, even though its short
   step list does not. Where the tiles miss an exit, Google's is said. Where one freeway hands
   over to another with no link road in the map and too little bend for a turn, Google's keep or
   slight turn there is said as a keep, when the tiles show the highway's name or number changing
   across it and have no step of their own within 150 m. An exit takes the route
   number of the road it leads to, never the highway's: the exit lane runs beside the highway for
   a while, and the card drew the highway's shield on the exit. A turn the tiles leave
   bare, such as the short middle of a jog through a street grid, takes the street of Google's
   own step at the same corner when that step turns the same way, and a bare slight bend on
   what the tiles read as one street, with no step of Google's near it, is a curve and is not
   said. A street that curves on its own line and then crosses straight on into a new name is
   read the same way as a curve that keeps its name: under 70 degrees it is not a turn, and the
   new name is a rename. Google's directions give no step there either. It is held to every
   test that could make the bend a real choice, and any one that fails leaves the bend said: no
   street meets the curve, Google has no turn there, the line goes straight on for 64 m after,
   the two roads meet end to end, and neither is a highway. On the 46 stored lines no step
   changes. The tests are in [SPEC 4.2](../../SPEC.md).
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
the match fails. A matcher in good health answers a town stretch in 0.35 to
1.2 s and costs no tile request.

All of this gets `HYBRID_WAIT_MS` (5.5 s). Past that, the route goes out on Google's line with
what each stretch has by then: its match if that finished, else names from the tiles already
read, else bare turns. One slow stretch does not cost the others their names. The open router's
own route never replaces a stretch, because it is the route through whatever Google went
around. A match whose road pieces did not come keeps its own steps, with no street names on its
turns; the tiles only put names on its plain turns. Replaced by the tiles' steps, it lost the
fork where one freeway hands over to another, which the map draws with no link road. A route that
goes out past the deadline, with any stretch bare, or with a match whose road pieces did not come
is marked short of names, and the drive asks for it again ([chapter 4](04-navigation.md)).

### No wrong street names

"Turn right" sends nobody the wrong way. "Turn right onto Smith Street" at John Street does. So
a street name that cannot be confirmed is left out.

Valhalla's step text skips the short pieces inside a junction when it picks a name, and it
named one left turn after a bridge 120 m further on. So Vela asks the same server for the
matched road pieces (`trace_attributes`) and checks every turn against them (`checkedRoad`):

- A name is said only if the path is on that street within the step's first half and within
  `LEAD_MAX_M` (60 m), and stays on it for `HOLD_M` (20 m) or half the step. If the path is on
  another street for `RENAME_HOLD_M` (40 m), that name is said. Otherwise the turn has no name.
- Valhalla counts staying on a numbered route as going straight, even through a corner. Where
  the matched line turns 60 degrees or more with no step near and the street name changes
  there, Vela adds the turn.
- OSRM reads a rename's direction at the node, so a street that turns a corner into another
  came out "straight" and was not said. A rename where its line turns 60 degrees or more within
  10 m is said as a turn. A nameless slip lane followed by "straight onto" a street is one turn
  onto that street, as Google says it.
- OSRM counts a street as one name when only a compass word at its start or end changes ("West
  Covell Boulevard" to "East Covell Boulevard"), and where that street bends at a junction it
  can say "continue slight left". When the line turns less than 45 degrees there, no road the
  car may enter leaves within 55 degrees of straight on or within 1.8 times the route's own angle
  (a fork), and no lane goes on straight, that is the street's curve and nothing is said, as in
  Google's directions. The new name still reaches the road pill. Where a road does go on
  straight, Google says "Slight left to stay on" the street, and the step stays. The tests are
  in [SPEC 4.2](../../SPEC.md).
- The map matcher has the same case: a street that bends at a junction and keeps its name comes
  back as "Bear left to stay on" it. On a car route Vela reads the roads Valhalla lists at that
  junction. Where one the car may take goes on near straight ahead, it says "Keep left to stay on
  Russell Boulevard", or "Keep right toward" the sign when there is one; where the street only
  curves it says nothing; and with no list to read it keeps the step. Bicycle and foot routes keep
  it silent.
- The open map draws a turn lane as a way of its own, which splits one turn in two: "Turn slight
  left", then "Turn left" onto the street. The pair is said as one turn when the lane is short
  and leaves the road gently. A left into a parking lot through a median's turn pocket is one
  "Turn left" too, from a pocket of up to 90 m that leaves the road at 25 degrees or less.
- At a roundabout, Valhalla's enter step carries the ring's own name. Vela says the street you
  leave by.
- A straight link with no sign, where a divided road goes on under a new name, is a rename and
  not "Take the ramp", on the matcher's steps as on the open router's.
- A turn onto the street the driver was just told is said without the name. What counts is the
  name the driver has heard, not the one on the map: a long road that takes the cross street's
  name for its last block still gets "Turn right onto X" at that corner.

If the road pieces do not come back, matched turns have no street names. That stretch takes
the tiles' names instead when they have any, and the route is marked short of names, so the
drive asks for it again. The open router's turn names get the same check against the pieces
under its own line. That request
gets `OPEN_NAMES_WAIT_MS` (1.5 s), and with no answer its names stand.

### Joining the pieces

`HybridRoute.stitch` places each stretch step on Google's line by its position, in the order
the matcher gave. Adding up step lengths put a turn 100 m early by the end of a long stretch.
A left or right from a stretch is dropped if Google's line does not bend there, and a U-turn if
the line does not turn round. Where the map joins a cross street to a divided road's far
carriageway only, the matcher drives past the junction, turns round and turns into the street,
so its turn is against the reversed heading: a left at a light came out as "Turn right". The
turn after a dropped U-turn takes the side the line bends to. Where a stretch step and an open
step describe the same junction, the open one is kept for its lanes. The result is tagged
`GOOGLE_HYBRID`.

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

`StepAudit` checks every hybrid and logs one line: each left or right must sit where the line
bends that way, and each sharp corner must have a step.

Every driving route then gets one last pass, `StepFit`, whatever made it. Each left or right is
looked at where the engine will place it, and the line has to turn that way within 20 m. One
that does not moves onto the nearest corner its way within 75 m that no other step is on, or,
naming no road, is dropped. An unnamed one on a corner of 60 degrees or more the other way that
no step says takes the line's side instead: its side was wrong, and dropped, the corner would go
unsaid. A gentle curve is no corner, and its phantom turn still goes. Two unnamed turns 15 m apart that end up heading the way they
started are dropped together, and an unnamed turn followed within 60 m by "Continue onto" a road
becomes the turn onto that road. A match through a parking lot hops between aisles and can put
a pair of turns 30 to 60 m from the corners the line actually turns at; the pass leaves one turn
on each corner, and the parking-lot wording then lands on the turn that enters the lot.

If the pieces cannot be joined, the older via snap runs when the two routes go different ways:
Google's line strays more than 700 m from the open route, or the open route more than 500 m from
Google's line (see Alternates). Failing that, the open route is driven.

### When a source does not answer

- Google does not answer: the open router's routes, with free-flow times, no traffic colors
  and no Google alternates.
- Google does not answer and the open route drives 30 m or more of farm or forest track, with
  ordinary road on both sides: Valhalla's car route kept off tracks replaces it, asked from the
  car's course on a reroute as the open router is. It must answer within 4 s (1.5 s on a
  reroute) and be at most 1.3 times as long plus 2 km. OSRM's car profile drives such a track as
  a slow road, and in much of Europe the track is closed to cars.
- The open router does not answer: the on-phone route when a downloaded region covers the
  trip, with complete named turns and no traffic. Without a region, Google's routes. The one
  that leads keeps Google's line with its turns named from the map tiles, as a picked route is
  (`GOOGLE_LINE_NAMED`, no lanes), and is marked short of names, so the drive takes the full
  route once the open router answers; the rest keep Google's own short step lists
  (`GOOGLE_ABBREVIATED`), and so does the lead when the tiles do not name it. Google's short
  steps give about 2 of 10 turns. Each is said at its own point, which the reply gives beside
  it; placed by its share of the list's step meters, which do not add up to the line, an exit
  was said a kilometer early and the list's last turn was saved for the destination. The list
  gets a start and an arrival of its own. A turn ban found earlier in the drive applies to these
  routes too, though no open route checks them. A reply with no steps at all gets a start and an
  arrival, so the drive still tracks and arrives.
- Neither answers and no region covers the trip: no route.

During a drive, the recheck swaps in full steps, street names or traffic once the missing
source answers. If the car is on the open router's own route, or one snapped through points of
Google's line, the recheck also puts it back on Google's line ([chapter 4](04-navigation.md)).
Every route carries a `RouteSource` tag naming what produced it, and the trip log records it.

### Alternates and the order of the list

The other rows are mostly Google's own alternates, since those account for traffic. They
arrive provisional (`GOOGLE_PROVISIONAL`): the line and the in-traffic time are Google's, and
the steps are placeholders until you pick the route. The open router's second and third routes
are offered only when its top route follows Google's course (no sampled point of Google's line
more than 700 m off it, and none of its own more than 500 m off Google's). Otherwise their times are uncalibrated and would sort ahead of Google's. Its top route
is never offered beside Google's line, since it is the way Google chose not to go.

Rows are sorted by the time each row shows (`durationInTrafficSeconds ?: durationSeconds`), so
the row tagged "Fastest" is the top row. On a tie, a named route goes before a provisional
one. Another route under a minute slower reads "About the same time", from a minute on "N min
slower than the fastest route", the same words in the list and under the picked route's time
(`routeTimeWord`). A route whose sampled points all lie within 150 m of an earlier row is dropped, and the
list stops at `MAX_ROUTES` (4).

Picking a provisional route names it (`nameRoute`), and so does a drive whose own answer leads
with one. In a car it is built the way the top route is: its own line, the open router's steps
where the two share the road, the matcher or the tiles on the stretches where they part, and the
turn-ban check first. The open route is one from the answer that offered the alternate, the one
that keeps to it furthest, or a fresh ask when that answer is gone. When the line cannot be
built, `LineNamer` names its turns from the tiles (`GOOGLE_LINE_NAMED`, no lanes; exit numbers
and signs from Google's exits). Only then is the open router snapped through 12 points sampled
on Google's line: between two points it takes its own fastest road, which is what the hybrid
was built to stop. The snap is refused if a point moved more than `VIA_SNAP_MAX_M` (40 m), if
it ends more than 500 m from the destination, if it is longer than Google's route by more than
5% plus 400 m, or if it has a spur: an out-and-back with a turn on it, which a point snapped
onto a side street produces. When that fails too, the route is driven on Google's short steps.
A drive on a snapped route goes back to Google's line at the first re-check that builds it. The
route keeps the Google time the list showed, so picking it cannot move the row.

### A place as the destination

When the destination is a Google place, Google is asked for the place (its name, address and
feature id), not only its point, the way its own web page asks. The route then ends at the
place's entrance point. Asked for the bare point, Google ends on the road nearest the pin, which
for a large store can be the road behind the building. Reroutes and rechecks to the same point
ask the same way (`DestinationPlaces`). A route made by snapping the open router to Google's
course ends where Google's line ends; its last leg used to run to the pin.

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
   within 400 m of where Google's own leg lengths put the end of the leg; on a divided road the
   nearest pass of the whole line can be the far side, after Google has turned round. The open
   router's line is cut where it comes nearest the pin, which is where it put the stop. The two
   can put a stop beside a corner on different roads: Google's line goes straight on past it
   while the open router reaches it on the cross street and turns back onto Google's road. The
   open router's leg after such a stop then departs on Google's road, without that turn
   (`departOnLine`, dial `stopDepartOnLine`), so the road pill does not name the cross street.
   A stop the router puts at the corner itself has its next leg depart on the road round the
   corner, and that road stays as a name change at the stop when the legs are folded into one
   (`RouteGeometry.foldVia`).
2. Each leg is built as above: the turn-ban check, the stretches where Google's line leaves the
   open route, each named by the matcher, the tiles or the line's bends, and the open router's
   steps everywhere else. A leg on which the two never part still gets the open router's steps
   put on Google's line, so the whole trip is Google's line.
3. The legs are joined, one `RouteLeg` each, with Google's own time for each leg. The arrival
   and departure at each stop are dropped, as the open router's are, and the drive announces
   the stop by itself. When the road after a stop is not the one before it, the step that runs
   through the stop gets a name change there, so the road pill shows the new road.

Cut whole, the open router's steps were placed on whichever pass of Google's line came nearest,
and a trip that goes out to a stop and back on the same road has two. The `stopsGoogleLine` dial
turns this off.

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
editor can move it. A stop added from the car's search goes next. Either way the drive replans
once from where you are (`NavSession.addStop`). The stops editor's Done and "Remove
next" use the same path (`setStops`). The replan skips the reroute cooldown and runs as a
planning fetch with all its retries. The new list is the plan at once, so if the fetch fails
the next reroute or recheck routes through it.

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

With the Avoid tolls chip off, the chooser also asks Google for the same trip with tolls avoided
(Settings > Navigation > No-toll route option). Google's reply marks a route that has tolls
("This route has tolls.", read by its icon so the language does not matter), but it offers no
way round, and the avoid flag changes the route only when the fastest one uses a toll road. So when the avoiding
route runs the same way as the fastest, nothing is said. When it differs, the fastest row says
"May have tolls" and the avoiding row says "No tolls", added at the end of the list if it is not
already one of the routes. Each row shows its own time and distance. The word is "may" because
the answer is read from the route, with no toll record behind it.

Google gives no toll price. For a road in Vela's toll file, a route row shows the toll for a car
in place of "May have tolls". The file holds Ontario's Highway 407 ETR, which is priced by
the kilometer, with a rate for each of 12 zones that changes with the direction and the hour.
Vela does not know where one zone ends and the next begins, so it shows a range: the kilometers
you drive on the road, at the cheapest zone's rate and at the dearest zone's rate for your
direction and the time you reach the road. The $1 trip toll is in both ends of the range. Without
a transponder the camera charge of $5.30 per trip is added; "I have a toll transponder" removes
it. The range is wide in the rush hours and narrow at night, where it reads as one price. With
"Depart at" or "Arrive by" picked, the toll is for the time you would leave.

The file also holds Quebec's two toll crossings, the A-25 bridge between Montreal and Laval and
the A-30 bridge over the St. Lawrence. A car pays for each crossing, both ways, however much of
the bridge it drives. The A-25 costs $4.20 in the weekday peaks (6:01 to 9:00 and 15:01 to
18:00) and $3.36 at other times. A car with no account is billed by its plate, with a $6.50
administration fee for each crossing, which the row shows too. The A-30 costs $4.40 at all hours
and is paid at the booth. An electric vehicle registered in Quebec with a transponder does not
pay, and a truck pays more.

The file is downloaded, not built into the code. A weekly job reads the 407's published rate
chart, and each read vouches for the rates on it for 60 more days. A new chart becomes a set of
rates of its own from the day it takes effect. If the job stops reading the chart, the price
disappears after those 60 days and the route says "May have tolls" again, so an old price is
never shown. The bridges publish their rates as PDF files, which the job does not read, so their
rates are written into the file by hand, each with the last day it is used: 31 January 2027 for
the A-30, whose rates end then, and 31 May 2027 for the A-25, whose grid changes each 1 June. A
rate not renewed by then lapses the same way. The roads' lines come from OpenStreetMap.

"Warn before a route with tolls" (Settings > Navigation, off by default) makes Start ask first
on a drive whose route says "May have tolls" or shows a toll price. The question gives the price
when Vela has one. "Avoid tolls this trip" plans the trip again without tolls and keeps the
chooser open so the new routes can be compared; the chip shows on, the drive's reroutes keep
avoiding tolls, and the saved Avoid tolls choice is left as it was, so the next trip opens without
it. Continue starts the drive. "Don't ask again" turns the warning off. The place sheet's one-tap
Start and a link set to start a drive ask the same question as soon as the route is in. The
warning knows only what the route rows know, so a route with no toll note and no price starts
without a question, such as a charge zone Google does not mark. Android Auto never asks.

The open router cannot avoid anything. The FOSSGIS profiles were built without excludable
classes and a request carrying `exclude=` is rejected whole, so `OSRM_SUPPORTS_EXCLUDE` is
false and the parameter is never sent.

When Google does not answer and a region is downloaded, the on-phone router computes the
avoiding route from the road attributes, within `AVOID_ONDEVICE_TIMEOUT_MS` (4 s). With no region,
or none in time, the other open service, Valhalla, is asked for a car route told to keep off
them. Its options are preferences, so its route counts only when its own summary says it used
none of what was avoided. If nothing honored the avoid, the routes are tagged `avoidNotHonored`, and the chooser shows "may still
use tolls, highways, or ferries" when every route carries the tag.

### Times and traffic colors

| Route | Time shown | Traffic colors |
| --- | --- | --- |
| Google's line with open steps | Google's in-traffic time | Google's |
| Open route on Google's course | Google's in-traffic time, scaled by distance | Google's |
| Other open route (an alternate, stops off Google's course) | Free-flow time times calibration times traffic ratio | Where it shares Google's road |
| Google alternate | Google's time for that route | Google's for that route |
| No Google answer, on-phone route, bike route | The router's own time | None |

Each row's time is colored by the route's traffic grade (`Route.trafficGrade`), and the word
beside it says the same: "heavy traffic" in red when the live time runs over 1.4 times the
typical time and adds at least 5 minutes, "moderate traffic" in amber over 1.15 times with at
least 2 minutes, "light traffic" in green otherwise. The minutes keep a short trip green when a
few seconds of traffic would push the ratio over the line. The drive bar and the car color the
time left by the same thresholds, applied to the trip still ahead
([chapter 11](11-drive-chrome.md)). The two floors are remote dials (SPEC 4.2, Traffic grade).

`applyTraffic` puts Google's numbers on an open-router route. The calibration is Google's
typical time over OSRM's free-flow time for the same course (clamped 0.5 to 3.0), and the
traffic ratio is Google's in-traffic time over its typical time (clamped 0.5 to 4.0). The
calibration exists because OSRM's speed model has no signal timing and runs well under
Google's typical time on streets with traffic lights. One is computed per reply, from the open
router's top route when it follows Google's course, and applied to every open route in the
reply. Calibrating each route separately would reorder them.

`RouteGeometry.transferSpans` moves colors onto a line with different geometry: a sample of
Google's span within 35 m of the other route colors that spot. Road Google did not drive stays
uncolored.

### Reroutes

A reroute during a drive is the same decision under a deadline: one try per source, 1.5 s for
the stretches, no lane detail, and the on-phone route taken early where a region covers the
trip. A route whose matched stretches went without lanes is re-checked within about 20 seconds,
and the same course built with its lanes takes its place. [Chapter 4](04-navigation.md) has the deadlines.

A reroute starts the way the car is pointing. The open router gets `bearings=<heading>,65` on
the first waypoint: wide enough for GPS noise and a car mid-turn, narrow enough to exclude a
U-turn. The on-phone router gets the heading as a soft preference. Google's request has no
heading field, so a Google route that sets off more than 120 degrees against the car's heading
is set aside when the open router answered. Without these, a reroute computed just past a
missed turn says "make a U-turn", and so does the next one. A planning fetch sends no heading.

Setting a route aside has a price limit (`RouteGeometry.forwardChoice`). A forward Google route
is taken only when it is within 3 minutes, or 8 percent, of the best one. With none, the open
router's own route is used when it is that close to the best route's time without traffic: it
was asked with the heading and usually goes round the block. It runs on the set-aside route's
clock and traffic, so its arrival time is Google's from the first answer instead of the open
router's fast one until the next recheck. The drive goes back to Google's line at the first
recheck whose route does not turn the car round. When going on costs more than that
either way, the best route stands and the car is told to turn around. Without the limit a
forward alternate 20 minutes longer was taken over the best route.

A route that backs up counts as setting off against the car too: one whose first 60 m reach
more than 12 m behind where it starts, as a U-turn to the street just passed does before it
turns up that street (`RouteGeometry.startsBehind`).

A reroute's first turn can be too near to make: under 5 seconds away, often a side street or,
leaving a parking lot, the next aisle. The route still shows at once, as Google's does, with
that turn left unsaid, and once the car is 10 m past it the route is asked again from there and
swapped in without a word, up to twice. Waiting for a better answer before showing any left the
car with no route for 12 s in a lot. A car that takes the turn after all, near the line past it
and going its way, is not asked about again.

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
Both routers'
routes are tested, the open router's alternates included (`forwardPick`), with the same price
limit, and ranked: going on first, then turning round further on (round a block, or back from
the next exit), then turning round where the car is. A route that still turns a moving car
round where it is, when nothing better was offered at any price, is not shown: Vela asks again
3 s later, twice at most, and then takes what it has. When going on was offered and cost too
much more, the turn-round is taken at once. A car stopped at a light keeps the course it had
while moving, so a reroute from the stop is not free to send it back the way it came, unless its
track since shows it crawled round a corner or turned in the road. When the open router does not
answer, Google's routes, or the phone's, are weighed the same way among themselves.

### Walking

Walking routes come from the open foot router. Google has no traffic to add on foot and its
walking steps are shortened. `walkRoutes` also asks Google for its walk when planning and puts
it first in the list only when it is at least 15% shorter (`WALK_GOOGLE_SHORTER`), which
happens where OpenStreetMap lacks a path or a crossing. On Davis and Sacramento trips the open
walk matched or beat Google's. On a Dhaka trip Google's was 4.6 km against 5.6 km.

Google's walk keeps its own line, and `LineNamer` names its turns from the tiles. At least half
the line must be named or the route is dropped, and a road bridge's name never labels the
street under it. The line is never snapped through the foot router. Points on Google's line
land on the far sidewalk or a flyover deck, and the snapped route doubled back at each one (20
to 110% longer on Davis, Sacramento and Dhaka walks).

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

Bike routes carry no traffic.

### Riding a GPX track

Open or share a `.gpx` file with Vela and it plans a bike trip from the start of the track to
its end. Vela does no routing of its own: start somewhere else and the route is still the
track, and guidance starts when you reach it. The track is matched to the roads in pieces of
about 5 km, each cut where the track runs straight, by Valhalla with bicycle costing. One-way
streets count as ridable both ways, since the track is the rider's own line. Where the bicycle
match leaves the track (a park path closed to bikes, detoured around the block), 150 m either
side is matched again with pedestrian costing and spliced in when it stays closer to the track.
The pieces are matched three at a time, no bigger a burst on the shared community server than an
ordinary drive. A piece neither
matches gets its turns from the track's bends, named
from the map tiles. Where the matcher turns back and the track does not (a U-turn around a
divided road's median), the out-and-back is cut and said as the one turn the rider makes. Two turns closer
than 15 m are one movement: a sidewalk jog across a road is dropped, and anything else is said
as one turn. Turns are spoken like on any other route, in the directions language. A turn the road does not make, where a short way such as a bridge is drawn at an angle, is dropped.

The route is drawn with the solid line, and the whole track stays drawn in purple, with a green pin at
its start, from opening the file until the ride is ended or the trip is closed, after arrival too. Away from the track Vela does
not reroute and does not look for a faster route: there is no chime and no "Rerouting". The
voice says where you stand. Start on the track and it says "Route started" with the first
step; start away from it and it says "Go to the start of the route", then "Route started" with the
next turn when you reach the line ("Route started. In 40 meters, turn left"). Three fixes in a row off the line say "Left the route", and two back on it
say "Following the route". While you are away, the turn card says "Go to the start of the
route" or "Return to the route" with the distance to the track, and so do the notification, the
mini map and the car screen; the prompts start, or pick up again,
when you reach the track. On a track ride the prompts come at a cyclist's distances: the first about
35 seconds out (at least 150 m), the second about 10 seconds out (at least 50 m), and two turns
are said together ("Turn left, then turn right") only when they are within 60 m. The track is held until the app closes. The constants are in [SPEC 4.3](../../SPEC.md).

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
search took 0.5 s and 32 MB with HH.

The router falls back to the plain search when a file has no HH (a region downloaded before
the rebake) or when the trip crosses into a second file. Walking always uses the plain search,
which failed past about 28 km on that file. Where the app waits a fixed time for this router
(an avoid, a bike route, a reroute), the search is stopped when the time is up.

### Use Vela without Google

Settings > Privacy > "Use Vela without Google" makes the Google directions call return empty
before anything is sent. Every caller reads that as "Google did not answer": routes come from
the open routers alone, with free-flow times, no Google alternates and no Google fallback. An
avoid is honored only by the on-phone router in a downloaded area. "Live traffic only when I
tap", in the same section, does the same until you tap Show traffic on the route list.

### Saved routes

"Save this route" in the chooser's ⋮ menu stores the route's line, its two ends, the travel
mode and a name, "Route to <end>" or "<start> to <end>" when the trip was planned from a
place; the list under Settings > Saved places shows the start and the end under the name. A
later trip with no stops, in the same mode, that starts within 1 km of the
saved start and ends within 250 m of the saved end is offered the saved route (`SavedRoutes`):

- If a route already on offer goes the same way (every 25 m sample within 60 m, in both
  directions), that row takes the saved name.
- Otherwise the router is asked for the trip through points on the saved line where it leaves
  the fastest route for 150 m or more: one in the middle of each such stretch, and one more for
  each 2.5 km of a long stretch, at most 8 in all. The
  drive keeps the points as silent stops, so a traffic re-check keeps you on your route.

Leaving a saved route lets go of it. The reroute drops the hidden points and goes the fastest
way to the destination, and Vela says so once: "You left your route. Taking the fastest way."
Real stops are kept. It used to route back to the next hidden point, which was often behind
the car. A camera detour is let go the same way, without the announcement.

A matching saved route leads the list, selected, with a "Your route" chip and a live traffic
time.

A trip with stops can be saved two ways, set by "Stop at these places" in the save dialog. On,
it is a run: the stops are real stops, it is never offered as an alternate, and you start it
from "Your routes" with every stop loaded. Off, the stops only shaped the line. A trip takes
at most 10 stops. Edit, rename, pin and delete are in Settings > Saved places.

During a drive the app keeps one fix per 15 m in memory. On arrival, if the drive was at least
500 m long and left the planned route for a real stretch, the arrival card offers "Save the
way you drove". A replayed trip never offers it.

## Limits

- The open router and the matcher are community servers with no guarantee. When OSRM does not
  answer, a drive gets the on-phone route or Google's short steps. When Valhalla does not
  answer in time, stretches fall to tile names. These have no lanes, and have exit numbers and
  signs only where Google's reply has the exit. Stretches fall to bare turns only when the tiles
  did not load either. That is more common on a reroute, where the
  stretches get 1.5 s. Bare turns last until the drive's next recheck that comes back named,
  about 20 seconds. Self-hosting both would fix this and would allow `exclude=`.
- A road that leaves a junction and then curves away is called a turn when the map draws an
  angle at the junction's node. Telling it from a real turn by the shape of Google's line was
  tried and dropped (roadmap history, dead ends).
- The open router's turn names go out unchecked when the road pieces under its line are late.
  On the 90 test routes the check removed 5 turn names and kept 457.
- Picked alternates still use the via snap, and so does a trip with stops whose Google reply
  misses a stop. A picked alternate whose snap is refused is named from the tiles in the
  lenient mode, which can put a neighboring street's name on a turn. Building it with
  `HybridRoute` would fix it.
- With Google down or off, only a downloaded region can honor an avoid, and the on-phone
  attempt gets 4 s.
- The open router's alternates share one calibration and Google's single traffic ratio, so two
  of them cannot be ranked by live traffic.
- Long offline trips need HH: a region downloaded since the rebake, both ends in one file, by
  car or bike. Otherwise the plain search covers a metro area. A trip that leaves the installed
  regions has no offline route.
- No departure-time planning for driving, walking or cycling. The keyless request has no
  departure field, so "Depart at" and "Arrive by" only shift the arrival clock the chooser
  works out and the time a toll is priced at. The chooser's time and its departure and arrival
  windows follow the 12 or 24 hour clock chosen in Settings.
