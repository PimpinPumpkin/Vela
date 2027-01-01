# 4. Navigation

## What you see

A banner with the next turn, an arrow that follows you, a bar with the time and distance left,
and a voice. On a trip with stops the bar's figures are for the next stop, named under them,
with the whole trip on a line below. Around them:

- Pause, in the bottom bar. While paused the route line turns lavender.
- A faster-route offer that settles itself after ten seconds.
- A step list that opens on the step you are on, with a divider at every stop.
- The name of the road you are on.
- A "Searching for GPS" chip above the arrow when the fixes stop. With only approximate location
  granted, or the phone's location off, it says to turn that on, and a tap takes you there.
- A speed-limit badge, and an optional voice that says when you are over the limit.
- On Android 16, the drive as a live update: a chip in the status bar and a route bar on the lock
  screen.

How these are drawn is [chapter 11](11-drive-chrome.md), and so is the camera that follows the arrow
and zooms out ahead of a turn ([chapter 11, The camera](11-drive-chrome.md#the-camera)).

## Where the data comes from

- A drive starts on the route the chooser planned. A reroute or a traffic recheck asks for a new
  one the same way planning does (`MapDataSource.directions`). [Chapter 5](05-routing.md) says
  which route comes back. This chapter covers what the drive does with a route, and how a reroute
  asks for one against a deadline.
- Your position is the phone's GPS through Android's own location service (`LocationProvider`).
  The network provider (Wi-Fi and cell) is asked only until the GPS gives good fixes and again
  when it goes quiet for 5 s (`NetworkFixGate`), and the phone map, the car screen and its
  renderer share one request. Network fixes never reach guidance. During a drive they may move
  the dot only after GPS has been silent for 12 s (`NETWORK_FIX_QUIET_MS`). A GPS fix with a
  reported accuracy worse than 50 m moves the dot and is not fed to the loop.
- The phone map asks for fixes only while it is on screen, a drive or transit guidance is
  running, or a location test is recording. Off screen with none of those, it lets the GPS go
  and asks again when it comes back.
- The map screen's view model feeds the fixes. The car screen's session feeds them only while
  the phone's feed has given the engine no fix for 2.5 s (`GuidanceFix.PHONE_FRESH_MS`), as on
  an Automotive head unit. Both go through the same position filter (`GuidanceFix`), and a fix
  reaches the engine once.
  `NavigationService` keeps the process alive and mirrors the drive into the notification. With
  a car screen up it also keeps the car's fixes coming with the phone locked
  ([chapter 10](10-android-auto.md#location-with-the-phone-locked)). A drive still works when the
  foreground service cannot start.
- Beyond the map tiles for the area on screen, and the speed-limit tiles where you are (and,
  with the speed limit drop warning on, along the next 2 km of the route), your position leaves
  the phone as the start of a reroute, of a traffic recheck, and of the detour estimate for a
  tapped place.
  Settings > Navigation > "Live traffic re-checks while navigating" turns the rechecks off.
- The speed limit is OpenStreetMap's `maxspeed`, from the downloaded region's file, else from
  the hosted speed-limit tiles. The road nearest you decides, if it runs your way, so a bridge
  overhead or a cross street does not set the number. Its sign is the American "SPEED LIMIT" rectangle when the phone's
  region is the US, and the red ring everywhere else, the UK's miles included.
- Lights, stop signs, crossings and cameras come from the per-region bakes in
  [chapter 2](02-data-and-rebakes.md), downloaded for the route's region when the drive starts.
  Where no region is baked, the drive asks the public Overpass server once for the lights and
  railway crossings along its first route, and there are no stop-sign cues. The camera
  rules are [chapter 3](03-cameras.md). Whether a stop sign is yours or the cross street's is
  [chapter 11](11-drive-chrome.md).
- Bridge openings in the Netherlands come from NDW, the Dutch national road data office. Its
  open feed lists the movable bridges on the main road network, each planned opening, and the
  bridges open now. A drive asks for it only when its route enters the Netherlands.

## How it is decided

Every threshold is in [SPEC section 4.6](../../SPEC.md#46-the-navigation-loop). The ones below are
the ones that explain what you see.

### The per-fix loop

`NavSession.onLocation` runs for every fix. `NavEngine.update` projects the fix onto the route,
counts it toward off route, picks any prompt that is due, and advances the step or arrives. The
session then publishes the new state, speaks and buzzes, starts a reroute if one was asked for,
announces any stop just passed, and considers a traffic recheck.

`NavEngine` is pure: a route, the previous state and a fix go in, the next state and a list of
events come out. Speaking, rerouting, stop cues and arrival all follow from that one call. Pause
returns before it.

Progress along the route only moves forward. A fix is matched inside a window around the
progress so far (60 m behind to 600 m ahead), so a route that passes over itself cannot jump to a
later leg. Moving, a match more than 80 m ahead must run within 60 degrees of the car's course,
so the far side of a loop ramp, which passes back beside the ramp's start, is not taken for where
the car is.

A round trip ends where it starts, so as the car leaves it is also at the end. Until the car is a
third of the way round (150 m at most), the fix is not matched to the last stretch of that
length, so a fix at the start that drifts onto the road the trip comes back on does not arrive
the drive as it sets off. The depart step's own mark is measured from the start for the same
reason.

The time left is the route's own. Each step carries the time the router gave it: the steps still
ahead count whole, the one being driven counts the share of it left, and the sum is scaled by the
route's traffic ratio and by the correction the traffic rechecks keep (below). Remaining distance
over the route's average speed is used only when the steps carry under 70% of the route's time,
because after a fast freeway that average reads a slow downtown end as a few minutes.

### What the voice says, and when

```
far prompt   = max(400 m, speed x 35 s)    // each band rounded to 50 m, town near to 10 m
exit far     = at most 850 m              // a ramp on a drive: "In half a mile"
two-mile     = 3200 m                     // a ramp 4.8 km past the step that joined the freeway, at 50 mph or more
near prompt  = max(150 m, speed x 10 s)
town near    = max(60 m, speed x 9 s)     // a left or right on a drive
one prompt   = max(near, speed x 15 s)    // off a drive: anything at 50 mph or more; exits from 34 mph
turn now     = speed x 2.5 s, clamped 25..90 m   // the step advances at speed x 2.5 s, clamped 5..90 m
PASSED_SLACK_M = 75    // a maneuver this far behind was passed in a gap: advance silently
```

A turn, exit or fork on a drive gets two lines, as Google's does: a far prompt with the distance
and a near one without it ("At the light, turn left onto 5th Street"; "Take exit 10"), with the
400 m and 150 m floors, and nothing at the corner or the gore, where the driver is turning. A
left or right has its near prompt 9 s out with a 60 m floor: it is the last line before the
corner, and the 150 m floor would put it 12 s ahead at 28 mph. At 23 m/s an exit is "In 800
meters, take exit 10 toward El Camino Avenue" and "Take exit 10" 250 m out, as Google says them.
A distance said 10 s out is out of date before the line ends. The near prompt names a turn close
after it ("Turn left onto 5th Street, then take the ramp on the right"): up to 350 m past an exit
or fork, and up to 200 m between two town turns, which take longer to drive. That turn still gets
its own line once the corner is 15 m behind, if the line can end before the next corner at the
car's speed. A turn further on has its own far prompt, with its distance. When one prompt stands
for both, it keeps the distance unless it already says "At the light" or "At the stop sign". A
car slowing for the light hears it there; one rolling through the second turn gets the buzz and
no words. Recorded on two Davis drives, Google said its near line 93 to 160 m out and nothing
after it.

On a drive an exit's far prompt does not shrink while the car slows: an exit, ramp, fork or keep
keeps the largest far band the car had within 2 km of it since it passed the step before, up to
1250 m, so braking for traffic in the last kilometer does not pull the first line in to the 400 m
floor. A town turn's far prompt follows the car's speed, and a car that has crawled the whole
way keeps the band of its crawl.

A freeway exit is said as Google says it. Its first prompt comes no farther out than 850 m, held
or not, so it says "In half a mile" where the speed's band would say "three quarters of a mile"
from 65 mph. When the exit is 4.8 km or more past the step before it, and that step joined the
freeway (a merge, a ramp, a fork or a keep, or the start of the route), it is also said 3200 m
out in the same words: "In 2 miles, take exit 4 toward Covell Boulevard", then "In half a mile,
take exit 4 toward Covell Boulevard", then "Take exit 4" near the gore. The two-mile line needs
the car at 50 mph or more; in a jam two miles is minutes away. A route swapped in by a re-check
starts at the car, so it carries the line, said or still to come, from the route it replaced. On
recorded freeway drives Google said "In 2 miles" 3.1 to 3.2 km before exits at the end of
stretches of 3.3 miles and more, and only "In half a mile" before an exit a mile or less past the
step before; it never said "In 1 mile". It said none before the ramp off a state road joined at a
stop sign 5 miles back, and neither does Vela: the route has no road class, and a road joined by
a turn is not taken for a freeway. Forks and keeps get neither rule. Each rule has a dial that turns it off or moves it
([SPEC 11.5](../../SPEC.md#115-tuning-dials): `exitEarly`, `exitEarlyM`, `exitEarlyStretchM`,
`exitEarlyMps`, `exitFarM`).

On a numbered highway with nothing to do for a while the voice says so, as Google's does:
"Continue on I 80 East for 9 miles" where the on-ramp merges, and once just past a fork, keep or
ramp onto a highway, when the next step is at least 1.2 km off. In town it says nothing of the
kind.

Walking and cycling keep the short line at the turn, where corners come close together. Off a
drive, any maneuver at 80 km/h (50 mph) or more, and an exit, fork, keep, U-turn or the
turn onto an on-ramp at 55 km/h (34 mph) or more, gets one prompt about 15 s out and the
turn-now line: at 29 m/s (65 mph) that is "In a quarter mile" 450 m out, then "Take exit 12" at
the gore, so an exit, the fork on its ramp and the merge after it do not make eight lines in two
minutes. A prompt speaks the real distance, so a turn 40 m into a short step is not announced as
"in 400 meters". A band the car would reach within 8 s of a prompt
counts as said by it, so entering a step 170 m before its turn does not give "in 170 meters" and
then "in 150 meters" three seconds apart. The turn-now line interrupts whatever is playing, so a
first prompt that could not end before it (13 letters a second, plus 0.6 s to start; 5
characters a second in Chinese and Japanese, where each is a syllable) keeps its lane clause and
drops the sign's "toward" tail, the way a repeat does.

That is the Everything setting. "How much the voice says" in Settings, Voice has two shorter
ones (`SpokenDetail`). Brief says each maneuver once, with no street name: "In 150 meters, turn
left". An exit, fork, keep or U-turn, and any maneuver at 80 km/h (50 mph) or more, is said
from the far distance, and an exit keeps its number, because that is what the sign overhead
reads; a slower turn is said from the near distance; nothing is repeated at the turn. Highway
exits only is Brief for exits, forks, keeps, U-turns and the arrival, and silence for the rest. The route carries no road class, so a turn off a fast road is told apart
from a turn in town by speed: at 80 km/h (50 mph) or more it is spoken. Roundabouts and merges
stay silent. The buzz at a turn stays in all three.

The card moves to the next step when the car is at the turn: 2.5 s ahead at speed, and no more
than 5 m ahead at a crawl. Waiting at a stop line before a turn, the card still shows that
turn. A line at the turn, where the step has one (walking, cycling, a U-turn), still comes 25 m
out at a crawl.

A walk is planned from where the phone was before Start, often a corner or two from where the
walker stands by then: its first fix passes the corners already behind without a word
([chapter 5](05-routing.md#walking)).

### Lanes, signs and forks

- The first prompt for a step leads with lane guidance when the step has lanes. A left turn
  across a divided road takes its lanes from the far carriageway, where the router marks which
  lanes turn; at the near one it counts every lane. A junction just past the turn, on the road
  turned onto, lends it none: those lanes are for the next turn. A ramp on the same side does not
  say the side again: "Use the right lane to take the ramp toward ...". At a roundabout the lanes
  come after it: "At the roundabout, use the left lane to take the 2nd exit". On a drive a right
  turn from the right lane alone, or a left from the left lane alone, says no lane, as Google's
  does; two lanes, a middle lane and exits still do. Neither does a fork that more than half the
  lanes take. Nor, on a drive, does any line said while another ramp leaves the freeway to the
  same side before the step: there the right lane leads to that ramp. The line past it says the
  lanes. The card still shows them. The ramps come from the open router's junctions. The
  community router sends no road classes, so whether a junction is on a freeway is read from the
  road pieces Valhalla gives for its line, the same ones that check its street names: a piece in
  the motorway class, which also takes the links between two motorways. A road leaving a town
  street at a slant is on a street's piece and does not hold the lanes back. With no pieces in
  time the route has no ramps, and the lanes are said at once ([SPEC 4.6](../../SPEC.md#46-the-navigation-loop)).
- An exit followed less than 500 m on by a fork on its ramp to the same side names only the
  lanes that lead to the fork's lanes. With the right two lanes leaving for the exit and the
  ramp's right lane the fork's, it says "Use the right lane to take exit 10", and the card and
  the car light that one lane. The map does not say which lane leads where, so lanes are matched by position
  from the side the fork goes, and where the ramp gains a lane fewer are kept. A fork followed by
  another fork works the same way. A fork the other way, or one further on, leaves the exit's
  lanes as the map gives them, and the fork's own lanes are said with the fork.
- Lanes do not cross at a junction. Where the route takes the leftmost way at a fork or ramp, a
  lane left of one that goes there goes there too, whatever arrow is painted on it, and the same on
  the right. A U-turn lights the lane at the edge, or the ones with a U-turn arrow.
- Only the open router knows lanes. Where Google's line leaves its route, the steps are named
  another way and begin with none. Once the drive has the route, `LaneFill` asks for those in one
  request: the open router drives from 120 m before each such step to 120 m past it, and the lanes
  it gives there go onto the card and into the voice, about a second after the route.
- An English fork is "Keep left" or "Keep right", never "Keep slight left", as Google's voice and
  card say it.
- A fork toward places says them as a sentence of their own, as Google's does: "Keep left.
  Follow signs for Sacramento and South Lake Tahoe". A fork toward a route keeps it in the line.
- A turn with no street name right after a short ramp is the ramp splitting, said "Keep right"
  or "Keep left", not "Turn right".
- In English an approach repeat for the same step drops the sign's "toward ..." tail. The line
  at a ramp, fork or keep names the first route on its sign again ("Keep right toward US
  50 East"), because that is where the choice is made and the banner shows it.
- A fork or keep that heads for the road the car is already on says so: "Keep left to stay on I
  80 West", on the banner and in the voice. So does a keep with no sign onto that road ("Keep
  right to stay on US 50"), and a ramp onto it, where a freeway leaves its own through lanes by a
  ramp: the ramp is said as a keep, "Keep left to stay on I 80", and the car screen shows a keep.
  A numbered one keeps its number: "Take exit 52 to stay on I 80". A fork, keep or ramp toward
  another road, or toward a business route of the same number ("I 80 Business"), keeps its
  words. The rule runs on each router's steps, on the steps named from the map tiles, and once
  more on a hybrid route after its pieces are joined, where the step before a piece's first step
  is another source's.
- An exit whose sign names both directions of a route takes the direction of the fork just past
  it on the ramp, with that fork's towns: "Take exit 4A toward I 5 North: Redding", not "I 5
  North, I 5 South: Redding, Los Angeles". A merge that names the direction without a sign of its
  own leaves that direction's route and no towns ("Take exit 4A toward I 5 South"), since the
  sign's towns could be either direction's. The exit's number and words stay.
- A fork on an exit ramp is its own step, said like any fork. One close to the exit rides on the
  exit's line: "Take the exit toward ..., then keep left". One 500 m to 2 km on that only follows
  the exit's own sign (the exit toward "I 5 South: Stockton, Pocket Rd", the fork toward "I 5
  South: Stockton") is part of the exit and says nothing on a route that follows Google's line,
  where Google's own steps have nothing there. Where Google has a step at it, or the route has no
  Google steps, it stays: the signs look the same at a ramp split Google does say. A fork toward
  one of the exit's places, or a route the exit did not name, is a choice and stays. The merge at
  the ramp's end is folded into the step before it. So is the end of a ramp the open router calls
  a slight turn onto the freeway the exit's sign named (`joinReclass`): it is a merge, not "Turn
  slight left".
- An exit with no number and no sign says "Take the ramp toward" the road it leads to, taken from
  the fork or merge after it, instead of a bare "Take the exit".

### Turns, roundabouts and steps close together

- A merge is said once, on its near prompt or as the "then" of the step before it, and only
  buzzes where it joins.
- A continue or a straight-on is silent unless its lanes show a real fork. It does not hold back
  the step after it: a turn 250 m past a street's change of name still gets its far line at its
  own distance, an exit keeps its two-mile line, and "Continue on" is still said past a fork.
- A roundabout is said on its approach, with the exit to take, and buzzes at its entry. A line
  at the entry would repeat the approach line while the driver is yielding, so it comes only
  when it carries what follows the roundabout, such as the next roundabout. A roundabout just
  after a town turn is that turn's "then" and has its own approach line after the corner, and
  nothing at its entry. Its own exit step right after the entry says nothing and is never the
  "then" of a chained line. On a drive a roundabout or U-turn close after the step before it,
  whose far prompt would come less than 12 s before its near one, says only the near one: both
  carry the distance, and "In 800 feet, at the roundabout, take the 1st exit" followed 9 s later
  by "In 500 feet, at the roundabout, take the 1st exit" said nothing new. The seconds are counted
  at town speed at least, so a car pulling away from the corner before it is judged as it will be
  going (dial `farNearGapS`).
- Two steps close together are said on one line ("Keep left, then keep right").
  The second one's own line at its turn is left out when it would come within 5 seconds and say
  the same words; it still buzzes.
- A turn lane or a curving connector mapped as its own way does not split a turn in two. A short
  unnamed slight turn followed by a turn the same way, adding up to a real turn, is one "Turn
  right onto" the street, said where the lane leaves the road. A connector that leaves the road
  straight and curves into the street is one turn said where the street begins: Russell
  Boulevard into B Street in Davis is one "Turn right onto B Street", as Google says it.

Two turns within 130 m of each other are said on one line: "Turn right onto Elm Street, then turn
left onto Oak Avenue", when the first is announced and again at the first turn (on a drive, on its
near line instead). A walk, like a GPX ride, joins them within 60 m and has the ride's approach
lines, from 150 m and 50 m out (switch `walkShortBands`), so a turn minutes on foot past the next
one is never its "then", as it would be with a car's 400 m. Walking or cycling, the second turn is
then said only at the turn itself; on a drive, which says nothing at a town corner, its own near
line comes once the first corner is behind. Said apart, its approach line would land on top of the
first turn's line. When the joined line at the first turn would not end before the second turn's
own line, the first turn drops its street, then the second does ("Turn right, then turn left").
Dutch, Swedish and Japanese do not have the joining line yet and say the two apart, and a
destination just after the last turn keeps its own line. On a drive in English the second turn is
Google's own short sentence after the first, with no street: "Turn right onto Elm Street. Then at
the next light, you'll turn left." Its street comes on its own near line.

A next step up to 500 m on whose first prompt would come as soon as the turn is made joins the
line at the turn only: "Take the ramp, then keep left". Said apart, the two would come a second
apart. Its later prompt is still said when it comes well after. A step with lanes says them in
the "then" ("then use the left lane to keep left"), and a merge said this way is not said again.
A roundabout keeps its own lines.

Wording rules that live in the routers and are heard here:

- A corner where the road keeps its name is "Turn left to stay on Covell Boulevard", as Google
  says it. "Bear left onto" the street being driven would sound like a new road. A slight bend
  keeps its words.
- The on-phone router sometimes labels a road's own bend as a turn. A turn it flags
  `skipToSpeak`, or a left or right that measures under `STRAIGHT_TURN_DEG = 20`, becomes a
  silent continue (`ObfRouteEngine.spokenType`). Roundabouts keep their type.
- A turn is "sharp" from 135 degrees (`RouteGeometry.SHARP_TURN_DEG`), whichever router made it.
  OSRM and OsmAnd say sharp from 120, where Google says "Turn right": on 75 fixture trips Google
  said a plain turn at all 7 corners OSRM called sharp (`RouteGeometry.sharpMod`,
  `ObfRouteEngine.spokenType`).
- A roundabout is worded from its measured turn (`RouteGeometry.roundaboutMod`). OSRM's own
  modifier called a 140 degree left "straight". "Straight" is used only within
  `RB_STRAIGHT_DEG = 30`, and with no measured geometry it is dropped, leaving "take the 2nd
  exit".

### The destination

- The destination gets one line at the near distance, as each stop does (see Stops below), and one
  on arriving. Both say its side, "Your destination will be on the right", then "Your destination
  is on the right". On a route from Google's answer the side is Google's, and where Google gives
  none, none is said. On other routes the side comes from the router or, when the router gives
  none, from where the destination's pin sits against the end of the line. A pin on the line itself, such as a point
  dropped on the road, gives no side, so the house its address lookup matched is read instead, as
  Google reads an address's own house. With neither, the approach says "You will arrive at your
  destination" and the arrival is "You have arrived". On a drive a destination within 150 m of the
  last turn is said on that turn's near line instead: "Turn right onto Kadema Drive. Then your
  destination will be on the left."
- A destination that lies ahead past the end of the line, within 35 degrees of straight on (a store
  whose door is across its parking lot), has no side: the approach says "You will arrive at your
  destination" and the arrival "You have arrived". Straight on is the way the line runs over its
  last 8 m, so a pin beside the end of a short lane into a lot is still on its side; when those 8 m
  turn a corner, the rule stays out of it. A place beside the end of the line, such as a shop
  beside the last aisle of a lot, keeps its side. A side the router read on its own line goes only
  within 20 degrees, so a house a little past the end of a street stays on its side (dials
  `arriveAheadDeg`, `arriveAheadRouterDeg`).
- A trip that ends up a driveway (its last turn onto a way with no name or number, at most 150 m
  from the end) says no side when the side would be against the turn: read from the driveway's
  end it places the house against the driveway, while the driver hears it on the street as the
  side of the street. "Turn left. Then you will arrive at your destination." A side that agrees
  with the turn is kept, and so is one in a parking lot, where the place can stand across the
  last aisle.

### How a drive opens

- The first instruction is spoken once by the drive's opener, in English as Google says it:
  "Head northeast on Covell Boulevard". The engine skips it. A departure that names no road
  (a walk setting off on a sidewalk, a parking lot) says its compass direction, "Head west", on
  the card and in the opener (`Heading.bareDeparture`); languages without that form keep their
  bare departure phrase. When the first turn is under 1.2 km
  away, English says no opener, as Google: the first words are that turn's own line. Once the
  car is 100 to 300 m along, a first road that runs on at least 1.2 km gets Google's second line,
  "Continue on Covell Boulevard for three quarters of a mile", the arrival counting as the next
  step. When the road takes another name before that step, the line names none: "Continue for
  10 miles". A new route after a reroute gets the same line.
- A drive started while the car is already rolling along the route, within 40 m of it and going
  within 45 degrees of its way, opens with "Continue on" the road instead.
- A start with nothing else to say (a rolling start whose departure names no road, or an English
  start with the first turn near) says the first turn on its first fix with its distance ("In
  half a mile, merge onto I 80 East"), unless that turn's own first line is due within 8 s.

### Lights and stop signs

"Lights and stop signs in directions" (Settings > Navigation, on by default) names the light
or stop sign at a turn, as Google does (a walk says none, switch
`walkLightCues`): the far prompt says "At the next light, turn left onto
La Rue Road" in place of the distance when no other light comes first. With exactly one light
first, at most 400 m ahead, it says "Go past this light. Then, at the next one, turn left onto
La Rue Road", and with more, the distance. Then the near prompt and the line at the turn say "At
the light, turn left onto La Rue Road", even with another light a block before it. A turn at a
stop sign is "At the next stop sign, turn right onto Catalina Drive" from far out, in place of
the distance, when no other sign comes first, then "At the stop sign, ...". A turn with no light
of its own and one light at most 200 m before it says "Go past this light, then turn left" on the
near prompt. No line more than 800 m out gets a cue. A "then" carries the cue: "Turn right onto
Alvarado Avenue, then at the stop sign, turn right onto Catalina Drive". Both come from the
road-features file of the region, which downloads by itself on the first drive there; where there
is no region, the lights of a drive's first route are asked of the public Overpass server once,
and there are no stop-sign cues. The lookup runs after the drive has started; when it lands after
a traffic re-check copied the route, or while a reroute is out that then keeps the route, the
lights still go onto the route being driven. A route that comes back along a road it went out on
finds each turn's lights on its own pass. The stop sign counts only when it holds the car, by the
same rule the map uses to draw it on the route
([chapter 11](11-drive-chrome.md#whose-stop-sign-it-is)). A sign whose road is unknown sits on the
junction's own node or stands at an all-way stop, so it counts up to 5 m past the route's corner,
as the map draws it: Google's line can turn a couple of meters off the node. A signal that guards a railway
crossing on the way, within 25 m of the tracks, is no junction's light and is not counted, so a
crossing just before the turn's own light does not make it "Go past this light, then at the next
one". A turn into a parking lot, and the turns between its aisles, name no stop sign: the signs
there hold the lot's own traffic. The rules and numbers are in
[SPEC 4.6](../../SPEC.md#46-the-navigation-loop), Guidance.

### Words and numbers

"Say street names" (Settings > Voice, on by default) decides whether the voice names the road.
Off, it says "Turn left" where it would say "Turn left onto Maple Street". Nothing on screen
changes. The nameless form comes from the same per-language template with the road left out, so
the word order stays right. Google's short steps have no template, so the voice keeps their full
text.

In English a line with a distance is one sentence: "In 500 feet, turn right onto Elm Street", "In
500 feet, at the roundabout, take the 2nd exit". Only the words a line opens with ("Turn", "Take",
"At", "Your" and the like) lose their capital, so a stop's name or a route number at the start
keeps it: "In 500 feet, Davis Food Co-op will be on your right" (dial `lowerAfterDistance`).

English puts a comma before a sign's "toward", and Vela's own voice starts a new phrase there. A
phrase that opens with "toward" can lose its first sound and be heard as "Ford". The dial
`towardJoin` (on) keeps the comma inside one phrase: on the seven fixture lines with "toward",
eight renders each, "toward" was misheard in 5 of 56 renders that way and in 34 of 56 as a phrase
of its own ([SPEC 9.1](../../SPEC.md#91-spoken-guidance)).

The directions name an Interstate or a named freeway by its number, as Google's do ("Merge onto I
80"), and a US or state route through a town by its street name ([chapter
11](11-drive-chrome.md#the-buttons-and-the-road-name), dial `stepsByNumber`). In English, route
numbers are said the way drivers and Google say them, letters included: "Continue on I two eighty
South", "Keep left to stay on US one oh one North", "Merge onto I five oh five North", and "CA 113"
as "State Route one thirteen". A round hundred is "five hundred". An Interstate is the letter I
every time, "toward I 80" included, stressed: the text the voice gets says "eye", because a lone
"I" is read as the unstressed pronoun (dial `interstateEye`). Before an Interstate "toward" gets no
comma, so "Take the 72 exit toward I 80" is one phrase and the I cannot run into a clipped
"toward". Exit numbers of three or four digits are said in pairs too: "take the one eighty six
exit", "exit five nineteen B". Distances and house numbers stay plain numbers. The banner, the road
pill and the car screen keep the written "I 280" ([SPEC 9.1](../../SPEC.md#91-spoken-guidance)).

Abroad, English reads a route number the way it is signed. One letter, a space and a number, as
the map writes much of Europe's ("E 4", "A 100"), is said as the letter and the number, never
"East 4" or "a hundred". A Canadian province's route is a highway ("Highway four oh one"), and
only an American state's code is a state route. India's "NH 48" still is one: Vela does not
know which country a route is in.
Road words are spelled out ("N Main St" is "North Main Street"), but a lettered street keeps its
letter ("E Street", "N Street Northwest"), as do "U.S." and a transit line ("Take N"). "St" and
"Dr" at the start of a name are "Saint" and "Doctor": "Saint Johns Road", "Doctor Martin Luther
King Junior Boulevard".

A distance is said the way people say it. Under 100 feet it is rounded to 10 feet and under 800
feet to 50; meters are rounded to 10 up to 950 m, then kilometers go by tenths. From 800 feet
English rounds to the hundred, "1,000 feet" at most, up to about 1,150 feet, then says "a quarter
mile", "half a mile" and "three quarters of a mile", then miles by tenths. On the Davis and
Sacramento fixtures Google said "800 feet" about 280 m out, "1,000 feet" 330 to 410 m out and "a
quarter mile" from 480 m.

On a phone set to the United Kingdom, English says yards where it would say feet, and "a quarter
of a mile". A numbered exit is said as its junction, "At junction 9, take the exit", where an
American phone hears "Take exit 9". The turn card and the car screen show yards too, and the
written step keeps "Take exit 9" (switch `ukEnglish`).

A road named in a script the voice cannot read is said by the name Google's directions give it at
the same step, or by its English or Latin name from the map, where OpenStreetMap has one, and
otherwise transliterated into Latin letters a whole word at a time
([chapter 5](05-routing.md#street-names-in-another-script)). Chinese characters are never
transliterated, since the rule would read them as Mandarin: a Chinese or Japanese voice reads them
as written, and any other voice takes the English name where there is one. The banner, the step
list, the mini window, the lock screen glance, the notification and the car's card take the same
name too, and keep the local script where there is none; a reader of that script keeps it
everywhere. When the first road is in such a script, the drive's opener waits up to 2.5 s for the
map's names to load ([SPEC 9.2](../../SPEC.md#92-foreign-scripts)).

### From the line to the speaker

Guidance plays as navigation audio, Vela's own voice and the phone's speech engine alike, so a car
or a projection app ducks the music under it instead of mixing it in. Prompts duck other audio
(`VoiceGuide`). Focus is held for `FOCUS_HOLD_MS = 1500` after a line so music does not come back
up between two prompts, and a phone call that takes focus silences guidance. Every line starts
with a short silence, 300 ms, or 700 ms when the audio goes to a Bluetooth output: an output
waking from standby, a car's head unit above all, drops the first syllables otherwise.

"Play voice over Bluetooth" (Settings > Voice) is on by default. Off, while a car or headset is
connected over Bluetooth, every line and chime is pointed at the phone's own output: wired
headphones when they are plugged in, else the speaker (`BluetoothVoice`). It is for a car that
plays the phone's audio only on its Bluetooth source, where directions go unheard while the radio
plays. A call is left alone, and so is a drive on Vela's car screen, whose voice goes to the car.
The phone's speech engine plays its own audio, which Vela cannot point anywhere, so with the
switch off each of its lines is rendered to a file first and played by Vela, as for a car app
([SPEC 9.1](../../SPEC.md#91-spoken-guidance)).

Vela's own voice renders ahead of time. It prepares the lines `NavEngine.upcomingPrompts` predicts
for the turn in hand and the one after it, and the destination's lines when they are next, in the
words the engine will use: both wordings when the fix could land on either side of a spoken
distance, and both forms of a "then" that depends on the speed at the corner. The opener and the
first two turns' lines are prepared while the route preview is up. Every phrase it renders is kept,
so a line renders only the phrases it has not said before, and "Rerouting" and the distance clauses
up to a mile, or the first kilometers, stay ready for the whole drive. A line that must be spoken
now drops the prepares queued behind it and waits at most for the phrase being rendered. On Davis
fixture mock drives on a Pixel 4a with a high-quality voice, every line at a turn started within
5 ms of being asked and "Rerouting" within 10 ms.

A voice speaks one language. When the selected voice's language is not the directions', Vela
loads an installed Vela voice of that language, else the phone's speech engine for it. With
neither the drive is silent, and a card offers that language's voice to download.

"Guidance volume" (Settings > Voice) has Softer, Normal, Louder and Loudest. Vela's own voice
is leveled to a standard loudness and scaled from there, in its own audio. A voice from the
phone's engine can only be turned down through the engine, so Louder and Loudest play its lines
on an audio session of Vela's with a loudness enhancer on it, raised by the same factor as
Vela's voice: +4.1 dB and +6.8 dB, and no further ([SPEC 9.1](../../SPEC.md#91-spoken-guidance)).

The voice has three settings: on, alerts only, and off. The speaker button during a drive opens
the three with the current one filled, and Settings > Voice > Spoken directions holds the same
choice. In "Alerts only" the speeding, speed limit drop, speed camera, plate camera and bridge
alerts play two short notes instead of speaking, and nothing else is said: the sound a driver
who turned the turns off still wants.
Off is silent throughout. The car's speaker button steps through the same three, and the car's
settings switch is on or off and leaves "Alerts only"; the phone's setting follows whatever the
car chose. Every line and chime passes one mute check in `VoiceGuide`. The first line after a
quiet spell waits 350 ms for the music to duck, and a line asked meanwhile waits behind it, so
"You've reached <stop>" still comes before the turn line asked on the same fix. Muting cuts the
line being spoken and drops the ones queued, including the lines still waiting for the duck.
A replay that jumps ahead runs there with the voice off, then takes the mode the speaker button
shows. A car host that speaks the turns with its own voice is not covered by any of this
([chapter 10](10-android-auto.md#the-voice)).

### Off route

The corridor widens with the fix's reported accuracy, so a noisy fix in a city canyon does not
read as a wrong turn. Walking and cycling get a tighter one because the path is narrower.

```
corridor, drive  = 18 + 2.0 x accuracy, clamped 24..70 m
corridor, bike   = 12 + 1.9 x accuracy, clamped 18..55 m
corridor, walk   =  8 + 1.8 x accuracy, clamped 15..50 m
                   (accuracy clamped 3..40 m; 12 m assumed when the fix has none)
far off          = 2 x corridor, capped 110 / 75 / 60 m (drive / bike / walk)
moving floor     = 2.0 / 1.0 / 0.6 m/s (drive / bike / walk)
OFF_ROUTE_HITS   = 3      // hits before the drive counts as off route
HEADING_OFF_DEG  = 60     // heading this far against the route's direction is a hit
HEADING_MIN_MPS  = 5      // driving: the heading counts only this fast, from a fix of 30 m or better
HEADING_NEAR_M   = 25     // a course matching the route this far ahead or behind is not against it
```

For driving, a 5 m fix gives a 28 m corridor, a fix with no accuracy figure 42 m, and a 30 m fix
70 m.

A walk leaves its route by distance alone (switch `walkDistanceOnly`): its course never counts.
A walker turns round in a step, and the foot router asked again from where the walker stands
answers with the same line pointing the same way, so a walker going the other way along the line
was rerouted to the same line every few seconds. A path that runs closer beside the route than the
corridor is the price: it is not seen as leaving.

The engine steers by FreeFused, Vela's own fused position (`PositionFilter`). Each GPS fix and
its Doppler speed and course go through a Kalman filter. It follows the fix without lag and skips a fix that
leaps away from how the car is moving; three such fixes in a row while moving are taken as real.
Under a wide bridge or a deck of ramps the receiver can report a course 50 degrees out and rate it
as good. Its speed rating is what gives it away: from 0.8 m/s of doubt on, a car's fix is taken
loosely, so a few bad seconds do not carry the arrow off the road and set off a reroute.
While the car is stopped and the phone at rest it skips every fix that leaps, so a reflection off
a building at a red light cannot reroute. While you navigate, the dot and the arrow ride the same
position.

With no drive on, the dot runs its own FreeFused (`DotFix`) and takes everything the phone has:
every GPS fix; Wi-Fi and cell fixes when the GPS is quiet or worse, each weighed by its own
accuracy; and steps. Steps come from the accelerometer, with no permission. Each one moves the
dot toward the compass heading by the walker's step length, so the dot moves between GPS fixes
and stops when the walker stops. The step length and the angle between the compass and the way
the GPS says you walk are learned on the way, so a phone held crooked still steps the right way.
A car's vibration is never taken as steps. Walking navigation steers by the same position, so
the turn prompts follow your steps too. A GPS fix wider than 20 m gives no speed, since indoors
its speed is noise, unless two fixes in a row read a steady vehicle speed the same way: a car on
wide fixes downtown keeps its dot with it. When you are not stepping and the GPS shows no real
speed, the phone is taken as stationary: the dot holds and averages the fixes instead of chasing
their scatter, and it moves only when the fixes keep landing to one side of it, so it never
freezes on a bad first fix either. While the GPS answers, a Wi-Fi fix that disagrees with it
does not pull the dot. After a gap, the app away or the screen off, the dot stays where it was
when the first fix back agrees with it, and its circle widens until the GPS is back. Steps count
from the third in a steady rhythm. Settings > Diagnostics > "Record a location test" records
every fix, step and dot position for 1, 5 or 15 minutes into a new trip, with how strong the
satellite signals behind each GPS fix were. A trimmed share cuts the ends as it does for a drive
and keeps the steps and dot positions in the middle. Starting a drive stops the test, so the
drive records into a trip of its own.

Settings > Navigation "FreeFused" off steers by the raw GPS fix instead, and the dot takes a
low-pass smoothing, which trails a walker by about 9 m. The remote dial `freeFusedOff` turns it
off for everyone without a release.

Each fix changes a hit count:

- Inside the corridor and heading the right way: the count resets.
- Outside the corridor: one hit.
- Moving and past the far distance: two hits.
- Moving against the route's direction: one hit even inside the corridor, and two once the fix is
  a quarter of the corridor off the line. A wrong turn onto a road that runs beside the planned
  one stays inside the corridor for blocks, and distance alone never catches it.
  Driving, this needs 5 m/s and a fix of 30 m or better: from a crawl the GPS course is noise,
  and a car pulling away from a light between tall buildings would read as backing down the
  route. A reroute pins its start to the car's heading only from such a fix too.
  A course that matches the road up to 25 m ahead or behind is not against the route, so a turn
  the route makes does not count while the car is halfway round it. A wrong turn points away
  from the road on both sides of the corner and still counts.
- Going straight on where the route turns: two hits once the car is a quarter of the corridor
  off, still running within 12 degrees of the road behind it and against the road ahead, and
  ahead of its place on the line rather than beside it. A car in its lane short of a corner is
  already a quarter of the corridor off on a wide road, so being beside the line does not count.
  Past the corner the fix projects onto the corner, where the road behind runs the car's way, so
  the heading rule above cannot see it; this rule reroutes about two fixes after the corner. A
  turn taken late from a stop has already swung more than 12 degrees and does not count.
- A route can drive a road twice, out and back after a U-turn ahead. A car that turns round early
  and drives the way of the pass back is on that pass, not driving against the pass out: on a
  drive at 5 m/s or more, a pass of the line that runs against the car's course counts 20 m
  farther off than it is, and a jump ahead to the pass back is taken on its second fix in a row,
  so one course reading turned round skips nothing (dials `againstPassM`, `againstPassFixes`). A
  road the route drives only once has no other pass, so turning round on it still counts. The
  steps the jump goes past are turns the car did not make, the turn at the mouth of a loop it cut
  short among them: they are skipped with no line and no buzz, as after a GPS gap, and the voice
  goes on with the turn ahead (dial `againstPassSkip`).
- Off the route, until a new route lands, the map draws the car where it is, the way it does with
  no route, and the camera keeps its angle. When a route is back the arrow takes it from the fix
  already in hand, so the
  camera does not stop for a second waiting for the next one. The camera turns on from where it
  points, and the arrow from the car's course, rather than jumping back to where they pointed
  before the reroute.
- Stationary: the count holds, unless the fix is past the far distance. A red light cannot cause
  a reroute. Creeping out of a parking lot still can, unless the drive started there (see
  Rerouting below).

Off route, the voice says only "Rerouting". Prompts computed against a route you are not on
name streets that are not there.

### Rerouting

```
REROUTE_FETCH_TIMEOUT_MS   = 20_000   // deadline of a lean attempt
REROUTE_LADDER_TIMEOUT_MS  = 40_000   // deadline of an escalated attempt
REROUTE_ESCALATE_AFTER     = 2        // failed attempts before escalating
REROUTE_FINISH_RESERVE_MS  = 4_000    // held back from the fetch for naming and adopting
REROUTE_COOLDOWN_MS        = 10_000   // minimum gap after an adopted reroute (a heal does not count)
REROUTE_STUCK_GRACE_MS     = 5_000    // past deadline + this, a running attempt is dead
REROUTE_SPEAK_MIN_MS       = 30_000   // "Rerouting" is spoken at most this often
BACK_ON_COURSE_HITS        = 2        // on-route fixes that discard a reroute in flight
```

Start pressed more than 150 m from the route (`START_REPLAN_M`), on a route planned before the
car moved off or from an old fix, plans again from where the car is before saying anything. There
is no chime and no "Rerouting": the drive opens with the new route's first instruction, the way
Google's Start does. A pause or a stops edit drops that replan, and the stops edit plans again
itself, so the drive is never left silent.

A drive started in a parking lot or up a driveway, more than 20 m from the route's line, is on
its way to the route, not off it (`StartJoin`). Until the car is on the line moving its way,
nothing counts as off route: no "Rerouting" while it winds through the aisles, which go every way
at once, or while it waits at the exit to turn out. The usual rules come back once it is on the
line, on the street at 5 m/s or more for two fixes whichever way it points (the wrong way along
the route's own street is a wrong way, not a lot), or once it has clearly gone another way: 90
seconds without reaching it, 300 m farther from where the route starts than where it started, or
40 m farther from the line than it had come at 8 m/s (18 mph) or more, or 90 m farther at any
speed. A car started on the street itself, or already rolling at road speed, is on its route
from the first fix, so one pointing the wrong way is rerouted as before; a first fix too wide to
place (over 20 m) decides nothing, so a car at the curb is not taken for one in a lot, and only
the first five fixes are taken as where the car started. A car driving the other way along a
road beside the route's street, inside the off-route corridor (never wider than 40 m here, so a
poor fix does not reach a lot's frontage aisle) at 5 m/s or more, is on a wrong way after two
fixes; a lot's exit lane meets the street square on and does not count. Each number is
a dial (`startJoin`, `startJoinM`, `startJoinS`, `startJoinAwayM`, `startJoinMps`,
`startJoinGainM`, `startJoinFarGainM`, `startJoinAccM`, `startJoinFirstFixes`,
`startJoinWrongFixes`, `startJoinWrongDeg`).

A re-check that lands while the car is still on its way out, 40 m or more from where it started,
brings a route from where the car really is. If it is back on the same roads within 500 m it takes
the place of the first one without a word (`startRecheck`), so a car that leaves by another exit
gets that exit's turn instead of the one it did not take.

A route planned with no GPS, from a network fix wider than 100 m or a gray dot, starts where that
fix put the car, and in a parking garage that can be a street away (`PoorStart`). Such a drive
says nothing, not even its opener, until a fix of 25 m or better places the car; the card shows
the route meanwhile, and no line is counted as said. If that fix is within 40 m of the route's
line, plus its own accuracy, the route opens as any start does. If it is farther, the drive plans
again from that fix at once, quietly, as a start far from the route does, without waiting for the
car to reach the line or for the off-route rules, and the new route opens. A failed replan is
asked again at the next good fix, three times at most, and then the old route speaks; with no good
fix in 30 fixes the route speaks anyway, so a GPS that stays wide never leaves the drive silent. A
route planned from a good fix, a car in a parking lot beside its street included, starts as
described above. On a Davis fixture, a route planned from a 1,400 m fix with the car 140 m south
of it planned again on the first 5 m fix and said nothing of the first route. Each number is a
dial (`poorStart`, `poorStartAccM`, `poorStartGoodM`, `poorStartOffM`, `poorStartAsks`,
`poorStartWaitFixes`).

Until the car has been on its route, a reroute in the first 100 fixes or so is a quiet replan, as
for a start far from the route: no chime, no "Rerouting" and no buzz. The new route opens the way
a rolling start does: "Continue on" the road, or the next turn with its distance, never the
drive's opener again. A car already rolling when Start was pressed, on a road away from a route
planned a moment before, gets its new route without being told it is rerouting. A start gets one
such replan, with no fresh grace: a car still off the route it gave hears "Rerouting" next. Once
it has been on the route, leaving it says "Rerouting" (dial `startQuiet`).

Going off route asks for a reroute. `NavSession.rerouteGate` decides whether it starts:

- One fetch runs at a time. A request while one is out is dropped.
- A request inside the cooldown is dropped, so fixes biased toward a parallel road cannot cause
  a reroute storm. When the car never joined the route the last reroute gave (it went another
  way at once, under 50 m along it), the next may start after 3 s instead, once; the one after
  waits the full 10 s.
- A fetch still running past its deadline plus the grace is abandoned and a new one starts. The
  fetch runs on its own scope so the deadline can abandon it: `withTimeoutOrNull` cannot
  interrupt a blocked socket read or the on-phone router, and a fetch stuck there would block
  every later reroute.

The first two attempts are lean: one try per source, because the full retry ladder can outrun
the deadline on a weak link. After two failures in a row the attempt uses the full ladder and
the longer deadline. The streak resets on any adopted route and on every new drive.

An attempt asks for a route the way planning does ([chapter 5](05-routing.md)), with a budget
and a heading added. It avoids what the drive avoided: a drive started on the chooser's "No
tolls" route keeps avoiding tolls in its reroutes and rechecks, as "Avoid tolls this trip" does.

The budget is the deadline minus the finish reserve. It travels into the fetch (`RouteBudget`),
and each source gets a share:

- A lean attempt gives the open router one try of `URGENT_OSRM_TIMEOUT_MS = 6_000`. An escalated
  one gives it up to three tries of `LADDER_OSRM_TRY_MS = 8_000` inside
  `LADDER_OSRM_SHARE = 0.55` of the budget.
- When the open router answers, a lean attempt waits `URGENT_GOOGLE_GRACE_MS = 2_500` more for
  Google. If Google is not back, the open router's route goes out with no traffic.
- When the open router gives nothing, `RerouteFallback.pick` takes Google's route if it is
  already back. Otherwise it races Google against the on-phone router for the time left and takes
  the first route. A Google route that leads has its turns named from the map tiles in what is
  left of the budget, so its turns are said by street name, and a recheck takes the full route
  once the open router answers.
- If a downloaded region covers both ends of the trip, a lean attempt starts the on-phone route
  alongside the open router and takes it when the open router has not answered within
  `PHONE_FIRST_ONLINE_WAIT_MS = 2_500`. The compute gets `PHONE_FIRST_ONDEVICE_WAIT_MS = 4_000`
  past that, never past the deadline. A trip with stops chains its legs on the phone the same
  way.

A driving reroute that takes the phone's own route, off a route that was not one, asks once
more for the way back onto the route it left (`RouteRejoin`), when no stops are left and at
least 3 s of the deadline remain: to the old route's first step 3 km past where the car left it,
followed by the old route's steps from there, so Google's roads, names, lanes and exits stay.
The way back is kept only when it is no more than 15% plus 800 m longer than the plain reroute.

A bridge is built and switched off (dial `bridgeReroute`). With it on, a reroute from a car under
8 m/s first asks the open router alone, with no Google request (`RouteBridge`). When that route
runs back onto the route the car left within 300 m of travel, going its way and not behind where
the car left it, the drive takes the open route only to that point and the old route from there,
with Google's steps, names, lanes and traffic. The old step the join falls in is cut at the join:
the open router's turn onto the old road takes the rest of it. A route that turns the car round
(judged by the way the car's own track runs when it is too slow for a heading), joins later, skips
a stop, or comes out more than 5% plus 300 m longer than the open router's own gets the full
reroute instead. On the recorded drives, 9 of 28 slow reroutes bridge, and on 8 of those Google's
full reroute took the same roads (SPEC 4.6, Rerouting).

A route adopted with no traffic, with short steps, or with turns that went out without their
street names is degraded. The recheck below replaces it once the sources recover.

A lean attempt leads with Google's line when it can build it in time. When it cannot (Google
not back, or Google's best route goes another way that could not be named within 1.5 s), or
when the open router's route loops off its road and back, the open router's route is driven as
a stand-in (`Route.standIn`), and the first recheck that brings Google's line takes its place.

The heading is the fix's course at the start point. Without it, a reroute computed a few tens of
meters down the wrong road often says to turn around. The open router and the on-phone router
both take it. Google's request has no heading, so a Google route that starts against yours is
set aside when the open router answered, unless going on would cost more than 3 minutes over
turning around, or 8% of the trip's time when that is more
([chapter 5](05-routing.md#reroutes)). A car stopped at a light keeps the
course it showed while moving, within 25 m of where it showed it, unless its track since turned
off it (`NavSession.heldCourse`). Planning sends no heading.

The pinned heading has a side effect: a car that has to turn round is sent into the nearest side
street, which can be a car length ahead when the answer lands. On a freeway the answer can
start with an exit the car is already passing. A driving reroute whose first turn, ramp, exit
or fork is less than 5 seconds away at the car's speed, and never less than 25 m, has its first
turn out of reach (`NavSession.turnOutOfReach`). The route is still driven at once, as Google
shows its new route at once, with that turn's lines taken as said, so the banner shows it and
the voice does not say it after the car has passed it. Once the car is 10 m past that turn the
session asks again from there and swaps the answer in without a word, at most twice while each
answer's first turn is still out of reach (`followLate`). Asked again at once, from the same fix,
the answer is the same turn. It stops when the car took the turn after all, when another route
took over, or when no answer comes.

The answer is checked before it is driven (`NavSession.driveable`). It must end within
`REACH_TOLERANCE_M = 500` of the destination, or of the point Google's route to the place ends at
(an airport's entrance is far from its pin; chapter 5, "A place as the destination"). A provisional
Google alternate is named first, and a route with only Google's short steps loses to a full-stepped
one from the same reply. A recheck and a stops edit go through the same check.

If two moving fixes in a row are back on the original line while the fetch is out, the new route
is thrown away when it lands.

A failed attempt, and a request the cooldown dropped, both set the off-route count back to zero
on the location thread. The next few off-route fixes then ask again, so a failure never ends
rerouting. The drive stays off the route meanwhile, so the turn card, the car screen and the
notification keep "Rerouting" (or "No signal" and where the route is, with no network and nothing
to plan with) and the old route's lines stay unsaid.

The first attempt of a burst plays a falling two-note chime, says "Rerouting" and buzzes. The
retries after it are silent. Every attempt writes a line to the diagnostics ring and the
recorded trip: `reroute adopted: <source> in N ms`, or `reroute FAILED (streak s, deadline 20 s
after N ms), will retry while off-route`.

### In the other lanes of the same road

Express lanes and the main lanes run 10 to 40 m apart, inside the off-route corridor, so a car that
skips the express lanes its route takes still counts as on the route until the two part. Vela
watches for it (`SideRoads.Watch`): each answer's side-by-side stretches are kept, and five fixes in
a row over 100 m or more that are 8 m nearer the other roadway's line mean the car is in it. The
route is asked again from there with no chime and no "Rerouting", and what was already said for a
turn both routes make is not said again. From then on the drive knows which lanes this car uses
([chapter 5](05-routing.md)). A car that turns off for good while nearest the other roadway is
rerouted the same quiet way. Both rules have a switch (`sideFollow`, `sideMain`).

### Traffic rechecks and faster routes

```
RECHECK_INTERVAL_MS           = 120_000   // every 2 minutes, spread by plus or minus 25%
DEGRADED_RECHECK_INTERVAL_MS  =  20_000   // while the route is degraded
DEGRADED_FAST_TRIES           = 6         // then back to the normal interval
NETWORK_BACK_MIN_GAP_MS       =  10_000   // a returning network asks at most this often
MIN_RECHECK_DISTANCE_M        = 1_500     // no rechecks this close to the destination
SAME_COURSE_M                 = 250       // a candidate within this of the line is the same course
FASTER_THRESHOLD_S            = 90        // an offer must save more than this
MIN_PLAUSIBLE_ETA_FRACTION    = 0.4       // a candidate under 40% of the time left is a bad route
TrafficHold.NEAR_M            = 1_500     // the colors this far ahead of the car hold steady
TrafficHold.MISSES            = 2         // rechecks in a row that leave a jam out before it clears
```

The first three, the crawl rule's numbers below, how near the end a route off Google's line
still re-checks, and how far ahead the colors hold are remote dials with clamps
(`RecheckDials`, [SPEC 4.6](../../SPEC.md#46-the-navigation-loop)), so they can change without a
release.

While driving, the session asks for the route again from where you are. It skips the recheck while
off route and while an offer is on screen. It asks only from a fix that is the phone's own
position, rated 30 m or better, never from a point the tunnel estimate below made up, and it drops
an answer whose first kilometer does not pass within 50 m of where the car last was: an answer
asked from an estimate carried down a road the car did not take would start behind the car. A drive
on a degraded route, most often one planned on the phone's own router because the network dropped
as it started, asks again on the first fix after the network comes back (`onNetworkBack`), instead
of up to 20 s later. Coming back means going from no usable network to a validated one
(`ValidatedEdge`): the system's signal and bandwidth updates on a network that never left do not
count. A drive that starts on a degraded route asks on its first fix, since the network is usually
back by Start. A walk or a ride is never degraded for want of traffic, since it never has any. What
happens next depends on the candidate:

- Same course, with live traffic: its arrival time corrects yours. The session keeps a
  multiplier on the remaining time (`etaScale`, clamped 0.5 to 2.5, reset on every route swap).
  Without it the arrival time would carry the traffic measured at the last route fetch for the
  rest of the drive.
- Same course, with live traffic: its congestion replaces the route's ahead of you, so a jam
  that formed after the route was fetched turns the line red, on the car screen, in the
  notification and on the road-ahead bar too, and one that cleared goes back to blue. The road
  behind you keeps what it had. The route itself is not swapped: the same line, with fresher
  colors.
- The first 1.5 km ahead of you hold steady (`TrafficHold`). Google's answers for one jam come
  and go a minute apart: a stretch left out of one answer keeps its color, and clears only when
  two in a row leave it out. One reported lighter eases a level per recheck instead of going
  straight to blue. One reported worse shows at once. While you crawl, the 300 m ahead of you do
  not clear at all. Past 1.5 km each recheck replaces the colors whole. The trip notes say how
  many stretches were held or eased, and the `eta:` note counts the stretches ahead of you the
  same way the recheck notes do.
- Stuck in traffic the route does not show: the next recheck comes sooner. When the car has
  covered under 35% of what the route's pace expects over the last minute, on a road timed
  at 12 m/s or faster, it asks every 45 seconds instead of two minutes, four times at most per
  crawl. A town street, a queue at a light, a stop sign or a turn, and a jam already shown in
  red do not count, so it stops once the jam is on the line.
- Another course, with live traffic: it most often goes round a jam on your road. Google's
  reply also carries alternates, and the one that keeps to your road has your road's time and
  traffic now. That time corrects the arrival time, its jams color your line, and an offer is
  weighed against it, so both times come from one answer. Without such an alternate (a trip
  with stops gets none), the candidate's traffic colors only the stretch you share with it, up
  to where it turns off.
- Same course, and the current route is degraded: the candidate replaces it silently when it is
  better in steps, street names, lane detail or traffic and worse in none (`RouteHeal`). A
  degraded route is asked for again about every 20 seconds, six times, then on the normal
  interval. A route whose names missed the planning deadline gets them from the first answer that
  has them, and a reroute's stretches built without lane detail get it back.
- Same course, and the candidate only has better street names or lanes: it also has to be on the
  same roads all the way to the end. If Google's lead route goes another way into the destination,
  Google's route on your roads from the same reply is named and used instead, or the route stays as
  it is.
- Same course, and you are on a route that is not Google's line (the open router's own, the
  other open service's, one snapped through points of Google's line, or the phone's own): the
  first recheck that brings Google's line without turning you round or looping takes it. With no
  course known it waits. Those six fast rechecks run down to 300 m from the end, because the
  open router's way into the destination can be the street next to the right one.
- The same roads: never offered, whatever it saves. Every point along it, every 50 m or more,
  lies within 40 m of your line (`RouteGeometry.sameRoad`); the five-sample same-course test
  cannot tell a parallel street from the same one. Its lower time is fresher traffic, and it
  has already corrected the arrival time.
- Another course, and you are on a stand-in (a route the phone planned because the network was
  out, or the open router's route a reroute drove because Google's line was not ready or the
  open route looped): Google's route with traffic and names takes its place at once, whatever it
  saves, with the faster-route chime and a line on screen but no spoken offer
  (`RouteHeal.standIn`). It does not when it turns you round or loops itself, or when it leaves
  your line just ahead of you (below). It waits when its first turn is already out of reach
  (asked again 15 s later), or when it starts against you or behind you. A recheck asks without
  a heading, so from a corner its route can begin on the cross street the other way; it is asked
  again 6 s later, up to four times.
- Another course: it is offered when it saves more than 90 seconds, has live traffic and full
  steps, passes every remaining stop, saves at least 10% of the time left or 5 minutes,
  whichever is less, without claiming to save more than 60%, and does not start against you or behind
  you. The saving is Google's time for the road you are on less its time for the new one, both
  from the same reply (`drivenRoad`). When the reply has no route on your road, only the stretches
  the two do not share count (`apart`): your own time left can be minutes old, and in a crawl it
  made the same road look slower than it was. Accepted, such a route would have you off it at once. Its turn off your road must also be
  at least 12 seconds ahead at your speed, or 150 m, when the answer lands, and an offer goes once
  that turn is 4 seconds away: taken past it, you were off the new route at once and heard
  "Rerouting" right after the line that announced it. A candidate without traffic never
  counts, because free-flow time always looks faster. The voice, the card and the car's button
  say the saving in the same whole minutes. A dismissed candidate comes back only when it beats
  the dismissed saving by another minute.

A recheck never swaps routes under you near a turn. You have been told the current route's way
through the next junction, or are being told it, and a route that goes another way there
changes the instruction too late to follow: you take the way you were told, leave the new line,
and a reroute follows. So a heal or a stand-in's replacement waits while its line leaves yours
anywhere from the car to a horizon ahead (`RouteHeal.partsNear`):

```
SWAP_MIN_M   = 300   // the horizon is at least this far ahead...
SWAP_MIN_S   = 20    // ...and this many seconds at your speed...
FAR_SIDE_M   = 100   // ...and this far past the turn you are being guided to
PART_TOL_M   = 15    // the two lines part where they lie farther apart than this
PART_PAST_M  = 25    // asked again this far past where they part
PART_WAITS   = 4     // at most this many times per route
```

300 m is twice the near prompt's 150 m floor, so in town the stretch takes in the next junction
and the one after. 20 s is the near prompt's 10 s, the 5 s a reroute needs to make a turn, and
about 5 s for the answer to land and a line already playing to end. The turn counts once you are
inside its first prompt's distance, with the turn its prompt named after it ("Then turn
left"); its far side is a roundabout's exit, or 100 m on, which is the way round a single-lane
roundabout to its last exit. The two lines are read every 5 m from the car. The trip notes
`recheck: kept current route, the candidate parts from it N m ahead, asking again past it`, and
once you are 25 m past that point the session asks again, whatever the cadence. A route that
keeps to yours through the horizon is taken as before. The same-course test cannot catch this
by itself: it reads five points spread over the whole candidate, the nearest a sixth of the way
along, and on a long trip a different exit at the roundabout ahead rejoins well before the
first. A reroute after you leave the route is not held to it, and neither is an offered faster
route, which has its own card and countdown.

When a route is swapped in anyway (a heal or a faster route you took) and its next turn is the
one you were just told about, the same place within 30 m, the same kind of turn and exit, and
the two lines agreeing through it, the new route starts with that turn's lines already said
(`NavEngine.carrySaid`), and the turn its last line named after it too, so "Turn right onto Oak
Avenue. Then you'll turn left" is not said a second time by the new route. A turn that differs
is said in full. The new route's turns you have already made are done: a recheck asked just
before a corner can land just after it, and the line at the turn, with its buzz, would come for
a turn already behind you. A stop already announced stays announced.

The offer is a card with an X pill and a Switch pill, after a rising two-note chime and a spoken
line, and it lasts ten seconds. The time left is drawn on the pill that acts at zero
([chapter 11](11-drive-chrome.md)): a shade runs across Switch when the route will be taken, and
across the X when the offer will be dismissed. Focus anywhere on the card stops
the clock, which gives a phone driven by keys the time it needs. At zero the route is taken.
With "Take faster routes automatically" off, the offer is dismissed at zero. Under that switch,
"Only when it saves at least" (Any, 3, 5 or 10 minutes) sets the least saving that is taken at
zero, and a smaller one is not offered. "Still offer smaller savings" (off) shows the smaller
ones too: Switch takes them, and at zero they are dismissed. The saving is judged in the minutes the card shows,
so a card that reads "3 min" meets a 3 minute minimum. With the screen off, or on the car screen
alone, no card counts down: an offer nobody answers is dropped as a dismissal after 45 s
(`FASTER_OFFER_TTL_S`, dial `fasterOfferTtlS`), so rechecks go on and a stale offer is never
taken when the screen comes back.

A recorded trip says how each offer ended: taken or dismissed by a tap on the phone, by the
countdown, by a tap on the car screen, or dropped unanswered. Each note carries the saving, how
long the offer was up, where the car was along the route and how far ahead the turn off it was,
and both routes' distance and time left, and a taken route's own block follows the one it
replaced, so the two can be compared ([SPEC 4.10](../../SPEC.md)).

Taking it says "Taking the faster route." and the new route's first step, unless that step is
the departure: the car is already on the road, so the line for the road ahead comes next instead
(`fasterRouteLine`), and never "Start your route".

Turning off "Live traffic re-checks" stops all of this. Reroutes still happen.

### Losing GPS

When the fixes stop while the drive is on the route, moving and not paused (a tunnel, a parking
structure), `NavController.tunnelDeadReckonLoop` keeps the drive going on an estimate
(`core/location/BlindTravel`):

```
DR_START_MS     = 3_500    // gap in the feed before the estimate starts
MIN_SPEED_MPS   = 1.5      // it never starts from a stop
REST_WINDOW_S   = 10       // seconds of the motion sensor looked at
REST_SHARE      = 0.8      // that share of them at rest: the car stands
RAMP_MPS2       = 1.0      // speed gained each second after a stop, up to the one it had
MAX_M           = 10_000   // cap on blind travel
NAV_STARVED_MS  = 10_000   // no guidance-quality fix for this long: show the chip
```

It feeds one synthetic fix a second along the route through the normal loop, so the banner, the
voice and the arrow keep working. The car is taken to keep the speed it had when the fixes stopped.
A fading speed is a worse guess: on outages cut into recorded drives it was 1,683 m short after two
minutes on a freeway, where the kept speed is 241 m off. The phone's accelerometer says when the car
stands in a jam, and the estimate waits with it, showing 0. When the car moves off, the estimate
builds its speed up again from 0, so a car that creeps from stop to stop is not carried ahead at
freeway speed between them. Some cars ride too smoothly for the sensor, so it
is believed only on a drive where it read moving while the GPS had the car moving.

It stops short of the next turn and waits there for a fix, so
it never takes a turn the driver may not: 15 m (`DR_TURN_HOLD_M`) beyond the distance at which
the engine takes a point as at the turn (`NavEngine.atTurnM`, the speed times 2.5 s, 25 to 90 m).
Held any closer, the engine said the turn and moved to the next step for a car it could not see. A
road that only changes its name is no turn, and the estimate passes it.
The first real fix takes over, whether the car is ahead of the estimate or behind it. A recorded trip
keeps the synthetic fixes among the engine's inputs and leaves them out of the GPS trace.

Canary builds also write the phone's motion into each drive's trip file once a second (an `I` line,
SPEC 4.10), so that a speed taken from the accelerometer can be checked against the GPS before the
estimate uses one.

### Pause

Pause holds the drive where it is:

- The route, the stops and the figures stay as they are.
- No off-route detection, reroute, arrival, stop cue, voice, recheck or offer.
- The arrow keeps following you. It is drawn from your position, which the pause does not hold,
  the way the map follows you with no route. With the GPS gone, nothing estimates a position
  along the route, so the dot never jumps back onto the route while you are parked off it.
- The arrival clock keeps moving, on a 30 second tick.
- The bar says "Paused", the line ahead turns lavender (`ROUTE_PAUSED_COLOR`), and the screen
  is allowed to sleep.

Resuming checks where you are. Off the route, it reroutes once from there. On it, progress moves
to where the car is first, so turns made during the pause are done and never said. Then it speaks
the step ahead with its distance ("In half a mile, make a U-turn"), so a turn far off does not
sound due now; within 60 m it says the step without one. A change of street name ahead is passed over for the turn after it, and with only
the destination ahead it says where the destination will be.

A paused drive resumes itself when you drive away, because driving on behind a frozen banner is
worse than never pausing:

```
autoResumeArmed        // set by a fix that is stationary or off the route
AUTO_RESUME_HITS = 3   // then this many fixes in a row that are moving, on the route and going its way
```

Without the arming step, a pause taken while still rolling along the route would resume three
fixes later. Going its way (within 45 degrees) keeps a drive across the route from counting.
Pausing also cancels whatever route work is in flight, and nothing lands a new route while the
drive is paused, so a reroute asked just before the tap cannot land a route the car is at once
"on" and resume the drive.

Pause is in the bottom bar and on the notification beside End, since the phone is usually in a
cradle when the driver decides to pull in. The car screen shows "Paused" in place of the turn
card but has no Pause button of its own: its strip is the voice button and End, as Google's is.

### Stops

A stop counts as passed when progress comes within `STOP_ARRIVE_TOL_M = 25` of its mark on the
route, and the voice says "You've reached <stop>". The same words show in the status card under
the turn card for 8 seconds, with the voice muted too, and the phone gives a short buzz then a
long one when "Vibrate on turns" is on for the travel mode (`NavSession.onStopReached`,
`Haptics.stopReached`). The destination keeps its own arrival card.

The voice also says a stop is coming, the way it says the destination is:

```
STOP_THEN_M     = 300   // the last turn before a stop names it when the stop is this close past it
LOT_DEST_BACK_M = 400   // the turn into a parking lot is looked for this far before a stop or the end
```

- The last maneuver the voice speaks before the stop names it after itself, on its first line and
  again at the turn: "In 400 meters, turn left onto Covell Boulevard, then Davis Food Co-op will be
  on your right". On a drive, which says nothing at a town corner, a turn names it on its near
  line, as it does the destination, and its far line says the turn alone. A stop farther past
  its turn, or with no spoken turn before it, gets its own line at the near distance: "In 150
  meters, Davis Food Co-op will be on your right". Either way it is said once, and never while
  off route.
- The side is where the stop's pin sits against the road at the stop (`NavEngine.stopSide`). A
  pin within 5 m of the line, or a line that bends more than 45 degrees there (a corner), gives
  "will be ahead" instead of a side that could be wrong.
- A way into a lot ends with the turn off the street and often a turn or two between the
  aisles, all with no name. Vela looks at up to three such turns in the last 400 m before the
  stop and reads the map's own tiles along the first 60 m past each (`ParkingLotTurn`). The
  first whose tiles show a parking aisle, reached by service roads and no street or alley, is
  the turn into the lot: it says "Turn left into the parking lot", and when it is also the last
  turn before the stop, "Turn left into the parking lot, then Davis Food Co-op is on your right".
  No router marks a parking aisle, and a road with no name is just as often a driveway or an
  unnamed lane, so anything less certain keeps the plain "Turn left".
- The end of the trip gets the same test against the destination. It is settled when the route
  is planned, so the step itself reads "Turn left into the parking lot" on the banner, in the
  step list, in the voice and on the car. A turn between the aisles after it stays a plain
  "Turn right", and the usual arrival lines follow.
- Brief puts the stop on its turn's one line. Highway exits only stays quiet for the turn in town
  and says the stop's own line, as it says the destination's.

The stop comes first. A step 100 m or more past the next stop (`stopFirstGapM`) says nothing
until the stop is reached: "In 150 meters, Davis Food Co-op will be on your right", "You've
reached Davis Food Co-op", then "In 300 meters, make a U-turn". The turn card shows the stop,
with the distance to it and the step after it as its "Then". This is Google's order; without
it a U-turn just past a stop is said before the stop and again after it. A step closer than that
to the stop keeps its own lines, so driving through a stop does not leave its turn unsaid until
the corner. Android Auto's card, the notification ("In 150 m · Davis Food Co-op" with the flag)
and the mini map show the stop too, from the same rule as the phone's card (`CardSteps.lead`), so
no screen in the car shows the U-turn while another shows the stop. The `stopFirst` dial turns
this off.

A stop's mark is where the drive counts it reached. On a trip with stops built on Google's line
the mark is the end of the stop's leg, where Google's route arrives; on another route with
Google's leg lengths, the point nearest the stop's pin near the end of its leg (`stopMarksByLeg`).
The point of the whole line nearest the pin could be the far side of a divided road after the
route had already turned round, or a street round the next corner.

The turns are counted the same way. On a trip with stops built on Google's line, each leg's turns
are placed on that leg's stretch of the line, in order (`NavEngine.placeSteps`). A trip out to a
stop and back the same way passes each junction twice, once in each lane, and a turn placed on
the whole line took whichever pass lay nearer its point. When that was the way back, the way out
had no turn to make: the card showed the stop from the start, as the rule above has it for a step
past the stop, and at the junction on the way back the voice said the way out's turn. The
`stepsByLeg` dial turns this off. A route of one leg (out to a U-turn and back, or the open
router's route through stops) has no legs to cut it by. There, and inside each leg, a turn is
looked for near where the step lengths put it: the turn before's place plus the meters the route
gives between them. A pass farther from that point has to be nearer the turn's point by 2 cm a
meter to win. On a 300 m out and back the other pass is 600 m from where the lengths put the turn,
which costs it 12 m, and two passes of one road are a lane or two apart. The `stepsByLength` dial
turns this off
([SPEC 4.6, Progress and off route](../../SPEC.md#progress-and-off-route)).

While a stop is ahead, the bottom bar's time, distance and arrival clock are for that stop, with
"To <stop>" under them and the whole trip under that ("Trip 1 hr 5 min · 3:40 PM"). The step
list's stops row has it in full: "Whole trip: 1 hr 5 min · 42 mi · arrive 3:40 PM". The
notification and Android Auto show the stop's figures too. A screen reader hears the bar as one
line with both. A reroute, a faster route, a stop added or the stops edited mid-drive all carry
the figures over to the new route at once. The stop's time is the trip's remaining time less the
time past the stop's mark (`NavSession.nextStop`, `NavEngine.secondsBeyond`), so the two always
add up. Google answers a trip through stops with a time per leg and the route keeps them
(`Route.legTimes`), so a stop starts on its own leg's figure, traffic where it sits, and counts
down to zero at the stop with the trip's own reckoning; a route without them is worked out over
the maneuvers' own legs and traffic ratio the way the trip's is. A stop too far from the road for
a mark (below), such as one in the middle of a mall or a park, is measured to the end of its leg,
where the router's line arrives at it, or on a route without legs to the point of the line nearest
its pin when that is within 250 m (`NavEngine.stopFigureMarks`, dial `stopBarUnmarked`). Only the
bar's figures use that point; the stop is still reached as below. Past the last stop, or for a
stop that cannot be placed either way, the bar shows the whole trip again.

- A stop added during the drive goes last among the stops still ahead. The stops editor, which
  is open during a drive, drags it into place. Stops are added on the phone; the car screen has
  no way to add one.
- Every reroute and recheck routes through the stops still ahead. A reroute through stops is
  pinned to the way the car is going and weighs turning round the way any reroute does, up to
  the first stop ([chapter 5](05-routing.md#stops)).
- A reroute that could not include them is adopted anyway and says so, because being guided
  beats being lost. The stops stay in the plan for the next attempt.
- A stop more than 150 m from the line has no mark. It counts as passed only once a later stop
  is reached (`NavEngine.stopsPassed`), so every stop survives the moments between a stops edit
  and the new route. When no later stop has a mark either, it is reached within
  `STOP_NEAR_PIN_M = 250` of its pin, which is how a stop in the middle of a mall or a park
  ends. A stop that had a mark on a route of the drive is on a road and is never reached that
  way: after a reroute that could not include it, driving past near it does not count.
- Progress that jumps more than `STOP_SKIP_JUMP_M = 250` past the next stop in one fix, at more
  than `STOP_SKIP_SPEED_MPS = 70`, is a skip (`NavEngine.stopSkipped`). This is a driver who
  kept going after an edit, on a road the route uses later. Nothing is announced and the drive
  reroutes through the stop. A pause, or a GPS gap in a garage at the stop, is not a skip: the
  ground was covered at a speed a car makes.
- Stops are counted only while the route being driven is the one their marks were measured on.
  The traffic-light pass and a recheck's fresher traffic put their marked copy in place of every
  reference to the route at once, so stops keep counting through them. A skip that passed only
  the hidden points of a saved route or a camera detour is no skip: driving past the stretch
  they are on and rejoining the route drops them, with no reroute back.

Adding or removing a stop mid-drive replans once through the new list (`NavSession.setStops`).
The order is the user's, so the replan skips the cooldown and the back-on-course discard and
cancels a reroute in flight. Otherwise it is asked as a reroute is: pinned to the way the car is
going, with its track, inside the reroute's deadline, and a first turn already out of reach is
shown unsaid and asked again past it. Asked as a plan, the route could start back the way the
car came. If the fetch fails the list is kept, and
the next reroute or recheck routes through it. The controls (search along the route, the stops
editor, "Remove next", tapping a place) are in [chapter 11](11-drive-chrome.md). How the replan
is routed is in [chapter 5](05-routing.md).

When "Try side streets around cameras" builds a detour ([chapter 3](03-cameras.md)), its points
ride along as `NavStop.silent` stops. Traffic rechecks route through them. A reroute drops them
and takes you on from where you are, since leaving the detour's stretch declines it. They are
never spoken, listed or shown as a divider. The stops editor sees only the visible stops,
and the silent ones still ahead are put back in route order on Done.

**Closing soon.** When a drive starts (`NavController.maybeWarnClosingSoon`), a place that
closes less than an hour after you arrive, or before you arrive, gets one warning: "<place>
closes at 9:00 PM and you arrive around 8:40 PM". It is shown for 15 seconds, spoken, and sent
to the car screen. In English the voice says a time on the hour as "nine PM", and on the 24-hour
clock as "twenty one hundred", with 00:00 as "midnight".

- Stops are checked in order, then the destination. Only the first problem is warned about.
- The closing time is read from the place's own status text. A place with none is never warned
  about.
- The destination is checked only when the selected place is within 200 m of the route's end.
- A stop's arrival is the trip's time less the time past its mark (`stopArrivals`), the same
  figure the bar shows for the stop: the route's own leg times when it carries them, else the
  steps' pro-rating.
- A stop added during the drive is checked on the replanned route, which it waits up to 20
  seconds for.

### Arrival

The drive arrives when any of these holds:

- You are within `ARRIVE_RADIUS_M = 25` of the end, measured along the route.
- You are within `ARRIVE_PROX_M = 40` of the destination in a straight line. Routers snap the
  destination to the road, and you may park beside it.
- You are stopped with 50 m or less left and within 60 m in a straight line.
- You are stopped with `END_PARK_ALONG_M = 60` or less left and within 40 m in a straight
  line, whatever turns remain, for 10 fixes in a row (`PARK_STILL_FIXES`). The first three are
  tested on the last step only, and a car parked just short of a last turn into a lot never
  gets to it. The count keeps a car waiting to turn into the lot from arriving at the entrance.
- You parked within `WalkAwayArrival.RADIUS_M = 250` of the destination in a straight line and
  walked off (`WalkAwayArrival`), with no stop left ahead. After `PARKED_S = 15` seconds standing
  still there, the nav service runs the step sensor (`WalkSense`, the walking dot's step counter),
  and `STEPS = 16` steps within `WINDOW_S = 15` seconds end the drive as arrived, quietly. Driving
  at 4 m/s or more, or leaving the radius, starts it over, and the sensor is off again. Steps, not
  GPS speed: a queue crawling near the destination moves at walking pace, and only feet make a
  step's rhythm. This is what ends a drive parked at the back of a big lot, since the car
  disconnecting does not end a drive.

The two straight-line tests wait while you are still on the line and it turns before its end
(`NavEngine.straightLineArrives`): the line left must be at most 5 m longer than the straight
line to the end (`ARRIVE_DETOUR_M`), unless you are within 25 m of the end in a straight line
(`ARRIVE_NEAR_M`) or 20 m or more off the line (`ARRIVE_OFF_LINE_M`). Google's line to a place
ends at its entrance point, often inside its lot after the turn off the street and a turn between
the aisles, and 40 m from that end in a straight line can be the lot's entrance or the street
before the turn into it. On the Davis Food Co-op fixture line, with no step for the turn between
the aisles, the drive arrives in the lot 29 m before the end; without the rule (dial
`arriveOnLine` at 0) it arrives on G Street, 45 m before the end.

The voice says which side the destination is on when the route knows it, else "You have
arrived". Within `DEST_ZONE_M = 150` of the destination nothing reroutes, so parking short of
the snapped endpoint counts as arriving. If you drive back out of the zone still off route, the
held reroute fires. Because the route is kept there, its side is only said to a car that drove
its last stretch: one that was last seen in the zone more than 20 m off the line on two fixes in
a row, or driving the other way along it (another aisle of the lot, the far entrance, a U-turn),
hears "You have arrived". One GPS jump does not count, and neither does a corner just before the
end, where the course is part way round.

On arrival the foreground service stops and leaves a notification you can swipe away, and a
recorded trip is saved. With a car screen up, the notification goes back to the quiet
"Connected to your car" card instead ([chapter 10](10-android-auto.md#location-with-the-phone-locked)).
A drive ended from the notification or the car screen closes its recorded trip and clears the
resume offer too. The arrival card shows the trip's time and distance. After a drive it has
"Save parking spot", which does what the map's parking button does, unless that button is
turned off in Settings. With "Save where I park" on, a drive that ends with the driver walking
off saves the spot by itself ([chapter 1](01-places.md)).

### Resuming after the app was killed

A drive saves its destination, label and travel mode when it starts, with a timestamp it
refreshes every five minutes, and the stops still ahead (written again each time one is passed
or the list changes), the hidden points of a saved route or camera detour among them, and the
place the destination stands for, so a resumed drive goes through the same stops and ends at the
same entrance. If the process dies mid-drive, the next launch offers to resume while that
timestamp is under an hour old (`RESUME_MAX_AGE_MS`). Resume waits up to
`RESUME_FRESH_FIX_WAIT_MS = 8_000` for a fix newer than the one on screen: a cold start shows
the position where the process died, and a route from there would draw the line over road
already driven. Then it plans a fresh route. If the driver has started something else in those
seconds (a search, a place, directions or another drive), the resume gives way (`ResumeYield`),
so it never starts under the new trip and leaves its route sheet over a live drive. The prompt
(`ResumeNavCard`) is at most 480 dp wide, so on a small landscape screen it leaves the map
buttons clear and a tap meant for the locate button does not resume the old drive.

A drive's trip id is saved with it, so a resumed drive records into the trip the killed process
left: a `resumed:` note, the drive's opening notes again (a resume after an update names the new
build), and the new route as a block with reason `resume`. With no trip to continue, because
recording was off then or the file is gone, it starts one.

### The speed-limit badge and the speeding alert

With a downloaded region, the fix is snapped to the nearest road within `LIMIT_SNAP_M = 25` and
its forward `maxspeed` is read. No limit, and anything 150 km/h or over, shows blank. The lookup
reruns after 18 m of travel, off the main thread. An untagged stretch keeps the last limit for
`SPEED_LIMIT_FORGET_M = 300`, so the badge does not flicker between tagged segments and does not
carry a 45 onto the side street you turned onto. Where the region has no limit, or there is no
region, the badge reads the hosted tiles: the nearest tagged road within 20 m, from the one tile
the car is in.

The hosted tiles also carry timed limits (`maxspeed:conditional`). Most Dutch motorways are
tagged `maxspeed=100` with `130 @ (19:00-06:00)`: 100 km/h by day, 130 in the evening and at
night. The badge reads the rule against the phone's clock at each lookup, so it changes at 19:00
on its own. Only clock rules count. "70 @ wet" and the Dutch "at busy times" rules are set by
weather or the overhead signs, so the plain limit shows. A downloaded region's file does not
apply timed limits.

"Speeding alert" (Settings > Navigation, off by default) says "You're over the speed limit" once
you have been more than 5 km/h over the badge's limit for 4 s (`holdMs`). The 5 km/h matches the
point where the badge turns red. It can speak again after 8 s back under the limit (`rearmMs`),
and never more often than every 45 s (`minGapMs`).

"Warn before the speed limit drops" (Settings > Navigation, off by default) shows a card when
the posted limit on the route ahead drops by at least 20, 30 or 40 km/h (10, 20 or 25 mph; 30
km/h or 20 mph unless changed). "Say it out loud" also speaks it: "Speed limit drops to 50
kilometers per hour ahead". The road-ahead bar shows the new limit's sign where the drop is. The
warning comes 36 s ahead at the current speed, at least 300 m and at most 1 km: about 1 km at
100 km/h and 500 m at 50 km/h. It is given once per drop, and not at all to a driver already
within 5 km/h of the new limit.

The limits along the route come from the route itself when the phone computed it from a
downloaded region: OsmAnd's segments carry their `maxspeed`, read in the direction driven. Every
other route is sampled ahead of the car every 25 m, 2 km at a time, through the same sources as
the badge. Three rules keep the warning from inventing drops (`core/nav/LimitDrops`):

- No sample is taken within 30 m of a turn, where the nearest-road lookup often lands on the
  street being left or joined.
- A limit has to hold for 150 m to count, which drops a cross street read at a junction.
- An untagged gap of up to 300 m keeps the limit before it, as the badge does. A longer gap starts
  over, so an untagged road is never a drop.

A drop is measured from the highest limit in the 500 m before it, so a limit that steps from 100
to 70 to 50 over a few hundred meters is one drop of 50.

"Show upcoming speed limit changes" (under Settings > Navigation > "Show speed and speed limit",
off by default) reuses the same route limits (`LimitDrops.nextChange`) to show the next limit
change (up or down) and its distance beside the speed-limit sign within a configurable look-ahead
distance (100 m to 1 km, default 300 m) on the phone and car screen.
[SPEC section 4.9](../../SPEC.md#49-road-furniture-cameras-and-alerts) holds the constants and rules.

### Bridge openings

In the Netherlands a movable bridge opens for ships many times a day, and a closed road can hold
you up for ten minutes or more. Settings > Navigation > Road alerts > "Bridge openings" (on by
default) announces a bridge on your route once it is within 5 km. "Bridge ahead is open" when
NDW reports it open now. An "open" report more than an hour old is ignored, because the feed
keeps a few that were never closed. "Bridge ahead: opening planned at 9:23" when a planned opening falls within
3 minutes of the time you reach it. Each bridge is announced once, and again if a planned one
opens before you get there. The feed is asked again every 5 minutes while a bridge is on the
route. NDW's feed gives no bridge names, so the alert does not name one.

### The step list, the road name and the notification

The step list opens on the step you are on. Steps already driven sit above it, grayed. A divider
names each stop where its leg begins.

The road name is the road entered by the last maneuver you passed, following any rename along
the way, and on an unnamed ramp the road the ramp leads onto. Whether it shows the name or the
number is in [chapter 11](11-drive-chrome.md). "Current road name" (Settings > Navigation) puts
it under the arrow (the default), above the bottom bar, inside the bar, or nowhere. Under the
arrow it follows the arrow and is clamped to stay on screen. Above the bar it stays centered
and has room for a long name. Inside the bar it takes no map space.

The notification shows the current maneuver's glyph, the distance to it, the time and distance left
and the arrival time, with Pause and End. Off the route it says "Rerouting", or "No signal" and
where the route is, with no turn and no distance, so the banner a spoken "Rerouting" drops down
never shows the turn just missed. It is the drive's only notification: with a car screen up, the
quiet "Connected to your car" card turns into it for the drive and back after ([chapter
10](10-android-auto.md#location-with-the-phone-locked), `NavServiceMode`). When the voice says a
turn while the app is in the background, that same notification drops down as a banner, with no
sound of its own. Its words, like the spoken alerts and the status lines, are in the language
picked in Settings, from the moment it is picked, with the drive left running. On Android 16 the
notification asks to be promoted to a live update: a status-bar chip with the distance to the next
turn, and on the lock screen a bar scaled to the route, with the arrow where the car is, traffic
colored like the route line and a point for each stop ahead.

- The app must hold `POST_PROMOTED_NOTIFICATIONS`, or the chip never appears.
- The channel has default importance with no sound and no vibration. At low importance the
  system files it as silent, and a phone that hides silent notifications on the lock screen
  hides the live update.
- Promotion is a request. Below Android 16, with no route, or when the system declines, the
  ordinary notification stays.

### Testing without driving

Two switches in Settings > Diagnostics make every nav screen testable at a desk:

- "Simulate my location" pins the location dot to the map center at the moment it is turned on.
  Directions start from there and no GPS is read. Center the map on a fixture area (Davis) first.
- "Simulate driving" (`demo_drive`) makes Start drive the planned route along a synthetic trace,
  one fix a second, through the replay path a recorded trip uses. It drives the way a car would:
  each step at the pace the route expects, slower through turns and bends, pulling away at the
  start and braking at the end, so the voice has the time it has on a real drive. Add a stop or
  edit the stops during it and the car follows the new route, planned the way the car is heading,
  as on a real drive. End stops it. Left to run, it
  stops on the arrival card as a real drive does. With a start picked in the chooser, the
  simulated drive begins there; a real drive re-plans from where the car is first.

A simulated drive and a replayed trip never reroute or recheck (`NavSession.replayMode`). Both
switches reach the car screens too. Turn both off before a real drive.

A drive test can also be run from a computer over adb, by USB or wireless debugging. With
`adb shell setprop debug.vela.tune.devCommands 1`, Vela takes a handful of commands
(`scripts/dev-command.sh`): open directions, start or end the drive, set the simulated location,
read the drive's state in one line, and say a line in the guidance voice. A spoken line waits for
the guidance line that is playing and gives way to a turn, so a maintainer or another program
watching the drive can interject without cutting a direction. Only the adb shell can send them.
The commands and their rules are in
[SPEC 14.2, Developer commands](../../SPEC.md#developer-commands).

A recorded trip keeps what the nav engine was handed on every fix, and every route the routers
answered during the drive. Its replay feeds the engine those same inputs, so it goes off route
and speaks where the drive did, in the drive's units, and swaps routes where the drive did. To
try a change to rerouting on a recorded wrong turn, replay the trip with
`adb shell setprop debug.vela.tune.replayLive 1`: it runs at the drive's pace and reroutes live
with today's code instead of playing the recorded swaps. A trip shared at 0 m, the first trim
distance in the share dialog, carries all of it, both ends included. Any other distance drops the
routers' answers, and the engine's inputs inside the trimmed ends
([SPEC 14.3](../../SPEC.md#143-sharing-a-trip)).

A trip also keeps what the driver saw. Each step carries its lanes, the traffic lights and stop
signs before it and the arrival's side, and lights marked after the route landed are written as
updates to their steps. Each turn card, on the phone and on the car, is a line when what it shows
changes: the distance as a band, the words, the badges, which lanes are drawn and which lit, the
"Then" row, and whether it was a step swiped ahead. Each line the voice said is there, and with the
voice muted or on alerts only, each line it would have said, marked muted. Notes say when the
screen went off or on, when Settings, the turn glance screen or picture in picture covered the map,
and when a car screen came or went. The drive replay on a computer (`DriveReplayTest`) builds the
cards today's code would show on the drive's own inputs and lists every one that differs from what
the drive showed, so a card that changes is seen before it ships. The voice's light and lane lines
come back from the recorded marks too.

On a phone, a mock drive of a recorded trip (`scripts/mockdrive/MockDrive.java`) sends the
trip's fixes as they were recorded, and with the trip's nav trace named by an adb dial the arrow
turns at the drive's recorded rate, not the still phone's
([SPEC 4.10](../../SPEC.md#410-trips-replay-and-demo-mode), gyro playback).

## Limits

- Paused, the distance left stays the route's remaining distance, because Vela cannot know how
  far you will wander. The arrival time does move.
- A long pause does not re-plan. Resume gives the same route, rerouted from where you are if you
  moved. Traffic that changed while you sat is noticed by the next scheduled recheck.
- The car screen's feed (`VelaCarSession`) steers through the phone's position filter with the
  fix's accuracy and course, but derives no speed from movement: a fix with no speed arms the
  auto-resume and never fires it, so resume by hand on the phone. A drive started from the car is
  recorded and offered for a resume only while the phone's map has been opened in that process.
- A stop's side is the side its pin is on. A pin set on the far side of a divided road, or behind
  the building, gives that side.
- "Into the parking lot" needs the lot's aisles mapped in OpenStreetMap and present in the map's
  z14 tiles. Where they are not, the turn stays a plain "Turn left".
- The on-phone router takes the reroute heading as a soft preference, in the angle convention
  read from the OsmAnd library. It has not been confirmed on a device.
- Speed limits are only as good as OpenStreetMap. Many roads carry no `maxspeed` tag, and there
  the badge is blank.
