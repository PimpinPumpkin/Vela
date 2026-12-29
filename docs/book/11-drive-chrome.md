# 11. The drive's chrome

## What you see

This chapter covers what is drawn on and around the map during a drive. What the drive says, and
when it reroutes, is [chapter 4](04-navigation.md).

- Around the map: a turn banner on top, a bottom bar with End, the trip figures and Pause, the
  step list behind it, round buttons on the right edge, the compass, a speed box, the current
  road's name, and an optional road-ahead bar on the left edge.
- On the map: the route line, the arrow, white callouts for the cross streets ahead, a blue one
  on the street you turn onto, a green one with your exit number, the lights and stop signs
  on your route, and the route number of the road you are on as a shield on the line.
- Outside the app: a picture-in-picture mini map, the notification, and on Android 16 a live
  update.

## Where the data comes from

- Callout names are read from the basemap tiles already loaded (`transportation_name`). Nothing
  is fetched. A Latin-script app language gets `name:en`, else `name:latin`, else the local name,
  or whatever Settings > Map > Names on the map chose instead.
- The road-ahead bar draws Google's congestion spans for the route ([chapter 5](05-routing.md))
  and the road features and cameras already fetched along it
  ([chapter 2](02-data-and-rebakes.md), [chapter 3](03-cameras.md)).
- Lights and stop signs come from the per-region road-features file, which records the
  orientation of the road each stands on, or from Overpass, without orientation, where no region
  is baked.
- The time a tapped stop adds is one extra route request. Everything else shows the drive's own
  state ([chapter 4](04-navigation.md)).

## How it is decided

Every rule and constant is in [SPEC 4.7](../../SPEC.md#47-the-puck-and-the-camera) to
[SPEC 4.11](../../SPEC.md#411-adding-a-stop-during-a-drive) (the map),
[SPEC 6.3](../../SPEC.md#63-layer-rules) (turn arrows, route shields and road names in a
drive), [SPEC 6.4](../../SPEC.md#64-the-building-overlay-gate) (the building check) and
[SPEC 10.2](../../SPEC.md#102-chrome) (the chrome).

### The turn banner

`ManeuverBanner` (`ui/nav/NavOverlays.kt`) shows the maneuver's glyph, its distance and the
instruction, and pulls up to three shields out of the step: the exit tab, the maneuver's route
number and route numbers in the text. Lane arrows appear within `max(800 m, speed x 30 s)` of
the turn, so a highway exit shows its lanes about a kilometer out. The "Then" tab needs the same
distance, and also a next step within 500 m of this one, as Google's compound turns do. Neither
shows off the route, and a swiped-ahead step has no "Then". Off route the headline reads
"Rerouting". In landscape the banner and the bar are a column on the left, or on the right in a
right-to-left language.

The card leads with where you are going and is laid out the way Google's is, at Google's text
sizes: green by day and teal at night, and a swiped-ahead step on Google's gray with no "Then"
tab, no "Preview" line and no shield for the road the car is on. With Material You colors on, the card takes the wallpaper's colors. It has a large arrow on the left, then the distance, the exit tab
and shields on a row of their own, and the place in large type. A turn shows the road ("W Covell Blvd", the "Blvd" smaller) and one small line for
what follows it ("toward Downtown"). "Turn right onto" is not shown; the arrow says it. An exit
or a ramp shows the exit tab ("4A" in an outlined box with an arrow to the exit's side) and the
route shields ("5 NORTH"), a street on the sign beside them ("519B J St") and the sign's towns
in large type, joined as Google joins them ("Sacramento / Reno"), as many as fit on one line. A
town keeps its whole name ("South Lake Tahoe"). "Take exit 4A toward I 5 S" is not repeated as
words, since the chips say it. A ramp toward both directions of one route gets one shield with no
direction, unless the fork just past it picks one, as at exit 4A. A state route gets one shield
however the step writes it ("SR 113" as the ref, "State Hwy 113" as the name). A route with a
letter keeps it ("US 31W" and "US 31E" are two shields), a business or alternate route keeps its
banner on a plain chip ("I 80 BUS") and is not the main line's shield, and a frontage road gets
none. "NE 2" is Nebraska's route; "NW 7th St" and "SW 3 Rd" are streets. An exit's shields come
from its sign: the number of the road being left is not drawn as the road the exit leads to. A
historic route such as Historic US 40 gets no shield, and neither does a road's ID: a ref whose
number has five digits or more ("CO10000") is on no sign, so the card, the map, the road pill and
the voice leave it out. Lanes sit on a darker strip across the card's foot.
The lane arrows are Google's, measured off its card. Every arrow a lane allows is drawn whole from
the lane's center and they lie over one another, the lit one on top, so a straight-or-right lane
is a straight arrow with the right arrow's bend coming off its shaft, and a turn looks the same in
every lane. A short dash under the arrows parts the lanes. In a lane you can use, the arrow for
the turn lights; a lane with no arrow that way lights nothing, even when the lane data calls it
usable, as long as some other lane has one. When no lane has an arrow that way, the data left the
turn's lane unmarked: the usable lane then draws the turn's arrow, lit, beside its own, which is
the lane the voice names. Every lane of the road is drawn; a row too wide for the card draws
smaller, so the picture still starts at the road's edge, where the voice counts from.
A screen reader hears the whole instruction from the arrow. A roundabout keeps "take the 2nd
exit onto" above the road. The road is found by its own text in any language; the sign
destinations need the language's "toward" marker (`TurnCardText`, `NavStrings.signDestination`),
which English and Romanian have. Other languages, the first and last steps, and a step neither
rule fits keep the distance row and the sentence. The first step shows Google's straight arrow
with a dashed tail.

On a short screen (under 500 dp tall, as in landscape) the card is compact: a smaller arrow, the
large line in a smaller type, and lane arrows 24 dp tall against 37 dp on the full card.

The "Then" tab names the next step in its short form (`NavStrings.cue`), as Android Auto does:
"Ramp toward I 80 E" for "Take the ramp on the right toward I 80 East: Sacramento". The arrow
beside it shows the side. A roundabout's own exit step repeats the roundabout, so the tab after a
roundabout names the step past it, and swiping ahead or back skips it; the glance screen and the
car do the same (`CardSteps`).

Settings > Navigation > Written directions on the turn card, when off, leaves the card its arrow,
the distance, the shields and the lanes, and the "Then" tab its arrow. It sits with the road name,
the route line and the arrow settings. Spoken directions are set under Voice and do not change. A
screen reader still hears each step from its arrow.

A ramp, a fork or a keep shows the slight-left or slight-right arrow, the way you go and nothing
else. A picture with both branches looked like a road sign offering either one. The step list,
the mini map, the notification and Android Auto take their glyphs from the same table
(`maneuverGlyph`).

With large text the card stays within a third of the screen in portrait. Past that its text steps
down, never below the default size, and tries one step back up at the next maneuver. The distance
stays on one line and shrinks to fit, the instruction stops at three lines, and the route shields
grow with the text so a three-digit number fits its badge.

### The bottom bar and the step list

The bar is white in the light theme, near black in the dark ones, and the theme's surface with
Material You colors on (`navBarLook()`). Its right slot holds Pause by default ("Pause button on
the navigation bar"), or the step-list button with "Prefer buttons over swipes" on or on a keypad
phone. With both wanted, the trip figures shrink to fit.

The time left is green, amber or red by the traffic on the trip still ahead of you, graded as
the route list grades a route ([chapter 5](05-routing.md)): amber needs the live time over 1.15
times the typical one and at least 2 minutes added, red over 1.4 times and at least 5 minutes.
With no live traffic, or after two minutes without signal, it is white. The figures come from
the last traffic recheck, a route from where you are, for 3 minutes after it came (rechecks come
every 2 minutes or so); without one, from the route's own, its added time cut to the share of
the trip left, and never amber or red with no slow stretch ahead of you. The route's own figures
cover the whole trip as it was fetched, and taken whole they would keep the time amber to the end
once a slow stretch was behind you. The car's time left
takes the same grade from the same function (`TripTraffic`). The `eta:` trip note says which
figures it used.

A swipe or a tap on the grab bar opens the step list on the stops row, the Drive options under
it, then the current step, with the driven steps grayed above it and a divider at each stop.

The Drive options are what Google's swipe-up menu offers during a drive, since the search bar's
Settings gear and the layers button are hidden then. They are one row with a chevron, so the
steps stay in view, and a tap opens them in place. The row stays open or closed for the rest of
the drive and starts closed on the next one. Closed, it names what is set away from the defaults,
such as "Avoiding: Tolls · Satellite". Open, it holds:

- The route picker's avoid chips: Tolls, Highways, Ferries and Cameras. A change replans at once
  from where the car is, the way a stops edit does, and every reroute and traffic recheck after
  it keeps to it. Writing the setting alone would change nothing until the next reroute, and the
  recheck would never offer a slower toll-free route.
- "Remember for next time", off by default. Off, a chip holds for this drive and the next trip
  opens on the saved choices. On, a chip saves like the route picker's, and turning it on saves
  the drive's choices as they stand. Google's help sends a driver to Settings during a drive to
  avoid toll roads but does not say whether that lasts past the trip, so the trip is the default.
- With Cameras on, the replan leads with the answer that passes the fewest mapped cameras, if it
  adds at most a quarter of the fastest answer's time and 10 minutes: the route picker's rule.
- The layers panel's map tiles: the five looks and Satellite, one chosen, and Traffic. Transit,
  bike share, terrain, place icons, Driving mode and Measure are left out.
- Guidance volume: Softer, Normal and Louder, the setting Settings > Voice has. Its Loudest shows
  as Louder. The sample line waits for a direction being spoken.
- Settings: it closes the list and opens Settings > Navigation with the settings list one Back
  behind it, and Back from there is the drive.

The bar's drag preview draws the same block, so nothing moves when the sheet takes over. The
numbers are in SPEC 4.4, Drive options.

With a stop ahead the figures are the stop's, a third line names it ("To Target", cut short
when long) and a fourth has the whole trip ("Trip 12 min · 6:12 PM"); the stops row at
the top of the step list has the trip in full ([chapter 4](04-navigation.md)).

### The buttons and the road name

The right edge has 56 dp buttons for the route overview, mute and search along the route, in the
bar's colors, or the wallpaper palette when it is really in use (`wallpaperColorsInUse()`). With
Pause out of the bar, mute and pause share one button (`NavHoldControls`): a tap slides the three
voice choices out for 6 seconds, a second tap pauses, and a long press steps the voice. Search
opens the stop search, below.

The compass shows for the whole drive, and a tap switches between heading-up and north-up.
"Keep north up" (Settings > Map) holds every drive north-up and flat, so the compass has nothing
to switch and fades at north as it does on the browse map. It also turns off two-finger rotation
everywhere, and the map goes back to north at the next camera rest if anything else turns it.
North-up, the arrow sits in the middle of the map between the turn card and the bar, because the
road ahead can run toward any edge of the screen. With "Zoom to the next turn" on it slides away
from the next turn (below).

"Current road name" (Settings > Navigation) puts the name under the arrow (the default), above
the bar, inside the bar, or nowhere. Under the arrow it stays clear of the speed readout, so a
long name beside a wide readout sits to its right instead of behind it. Away from the car (a
pan, a pinch, a step preview) the name
hides and a Re-center pill takes the speed box's place. It shows the road's own name where it
has one, as the street signs do: "W Covell Blvd", with the route number on the turn card's chip.
An Interstate, a named freeway ("Capital City Freeway" reads "US 50"), or a road whose name is
only its number in words, shows the number. An expressway or a parkway keeps its name, because
many are known by nothing else; "Road numbers first" under Navigation puts the number on every
road that has one, for the dedication names ("Dwight D. Eisenhower Highway") no sign shows,
and the directions of the next route say the number too. The directions and the voice already
name an Interstate or a named freeway by its number, as Google's do: "Merge onto I 80", where the
map's name for the road is Dwight D. Eisenhower Highway. A numbered road through a town keeps its
street name there too. Street words are abbreviated the way a
sign does it, on the pill wherever it sits, inside the bar too, on the turn card and its "then" line and on the car screen; the voice
says them in full. Only the word that closes the name is a street word ("Supreme Court Dr"), and a
name in another language ("Rue de la Place") is left whole. The name follows a road that changes it with no turn: the step that enters the
road carries the change at its place, wherever on the route it was found (the open router's
steps, or the map tiles on a stretch where Google's line leaves the open route). After a stop
the pill names the road the car leaves on along Google's line, also where the open router put the
stop on the cross street beside it ([chapter 5](05-routing.md#stops)).

A number gets a compass letter when the signs on the way onto the road gave one: "I 80 E" after
a ramp signed "I 80 East". At an ordinary junction there is no sign in the data, so the letter
comes from Google's own step there ("Turn left onto CA-1 N"): the turn card's shield then reads
"1 NORTH", as Google's does, and the pill on a stretch known only by its number reads "CA 1 N".
A road that takes the number with no turn gets the letter from Google's step at that place, or,
when Google has none there, from Google's name for the road at the destination if the route
arrives on the same number. With neither, the number shows alone. The letter is not worked out
from the direction of travel, since Interstate 80 East runs north along the bay. The direction of travel only chooses between
the two when one sign names both.

Where a route number goes straight on under a new name, as CA 1 does from Crossover Drive onto
Park Presidio Bypass Drive in San Francisco, there is no step: the card counts down to the next
real turn and the pill takes the new name, as Google's "Stay on CA-1 N" does.

### Street callouts

A pass reads the loaded road names and keeps the streets that meet the route from 200 m behind to
2,200 m ahead: those that cross it and those that end within 25 m of it, since most side streets
end at an arterial. A street one of the next two turns enters may end up to 60 m from the line. The road you are on is left out per step, so the road you turn onto next is
still named. Left out means every name the steps so far entered, the names a road takes partway
along a step included, matched however each is spelled ("5th St SE" is "5th Street Southeast").

The pass runs once per 400 m of progress, or when the next two turns change. Each run pulls every
loaded road name onto the main thread, so it never runs on a short timer, and never below zoom
14.6, where the loaded tiles hold too many names. A pass that places
nothing retries every 2 seconds, four more times, for tiles that land late.

Each callout is a point Vela places (`crossLabelPoint`), because the basemap's own label sits
mid-tile, often a block from the route. It goes `NAV_XLABEL_OFFSET_M = 35` m up the street from
the crossing, or further out, up to 105 m, until its anchor is `NAV_XLABEL_CLEAR_M = 44` m clear
of the route. A spot within 30 m of a drawn light, stop sign or camera is skipped. With less
than `NAV_XLABEL_MIN_CLEAR_M = 26` m of room the street gets no callout.

Those meters fit the screen up to about zoom 17.5, which covers a drive's own views. A pinch, or a
walk's zoom of 18.5 at a stop, goes closer, where fixed meters would put the bubbles twice as far
out on the screen and off its sides. So they shrink in three steps (`XLabelScale`): 1 at zoom 17.5, 0.7 at
18.0 and 0.5 at 18.5. A new step places every bubble again, and MapLibre fades a moved bubble in
as if it were new, so the step changes only once the zoom has stayed 0.15 past the midpoint to
another step for 1.5 seconds, and then goes to the step nearest the zoom. The zoom's ride with
speed between steps moves nothing. A scale that followed the zoom smoothly placed the bubbles
again 19 to 27 times in a four-minute town trace (`XLabelScaleTest`); the steps do it 5 or 6
times. Each street keeps the side of the road it was first placed on (`XLabelPick`), so its
bubble slides along the street and never jumps across.

Main roads draw from z14. Tertiary and minor streets fade in over z15.2 to 15.7, so they do not
pop in and out as speed moves the zoom.

A passed callout rides down the screen until its anchor comes within 28 dp of the bar's top edge
or leaves a side. It then fades over 1.2 s on its own layer (`NAV_ROADLABEL_FADE_LAYER`), which
has one opacity for the whole layer. An opacity per callout would be data-driven and re-run
symbol placement on every tick.

"Passed" is a distance along the route line, so it starts over whenever the line changes: a
reroute, an added stop, a faster route you accept. When it did not, the white callouts stayed
hidden after the change for as far as you had already driven.

While the camera is off the car (a pan, a pinch, a step preview) the white callouts are hidden;
the turn and exit callouts stay. On a tilted view every symbol is placed again on each frame the
view turns or zooms, and on a Pixel 4a spinning and zooming during a drive ran 40 fps with them
and 46 without. The dial `navBubblesDetached` keeps them.

The street the next turn enters gets a blue callout with its tail on the corner. The bubble reaches
away from the turn, right of the corner for a left and left of it for a right, so it never sits on
the turn arrow.

When the route marks the turn at a light or a stop sign and the map draws one of that kind within
30 m of the corner, the bubble shows it, the light first, and the map leaves that sign out until
the turn is passed. A mark with nothing drawn there shows nothing, so the bubble never shows a
light on a corner the map gives a stop sign.

The marks are the voice's: a slight turn, a turn in a parking lot and a drive with "Lights and stop
signs in directions" off have none. There the bubble shows the light or stop sign the map draws at
the corner, unless it stands nearer the corner before or after, or is a stop sign more than 5 m
into the new street. The `lightInBubble` dial at 0 puts the plain bubble back for everyone.

That bubble copies Google's layout: a white callout carries the tail, the sign stands in a square
white tile at the tail's end, right over the corner it marks, and the blue pill with the name sits
beside it. The proportions are Google's, measured on its own drive frames and applied to Vela's 19
dp pill: the light's housing or the stop sign's red field 16 dp (0.84 of the pill), 3 dp from the
callout's edge and 2 dp from the pill, with 2 dp of white around the pill. The whole callout, name
included, is then drawn 1.3 times that size (`turnCardScale`), so the light's housing is about 21
dp, as tall as Google's. The sign is the map's
own art with Google's rings added: a white ring 0.09 of the housing or field, inside a near-black
line around the light and a thin dark red one around the stop sign, so it reads against the white
and the blue. The rings make the whole sign about 20 dp. The pill and the name are the plain
bubble's. The callout is white on a light map and pale blue on a dark one, rimmed by a faint dark
shadow, darkest under it, as Google's is. Because the tile must sit at a fixed end and stay the
same size however long the name is, the whole bubble is drawn as one image for the turn, and again
if it has to reach the other way at the screen's edge. Android lays out the name, so a long name
breaks into balanced lines and a right-to-left name reads right.

Any other light, stop sign or camera on the corner moves the bubble 32 dp on screen along the
cross street, away from the turn, the same at every zoom; the tail stays on the corner. When
its side would run off the screen, the bubble reaches the other way until its own side has room
again, checked every 150 ms against its measured width. A roundabout's exit gets its callout
centered over its tail, stepped up to 60 m into the new street until it is 30 m clear of the
signs and lights there. A ramp, fork or keep whose
instruction names a numbered exit gets a green one `EXIT_CALLOUT_AHEAD_M = 70` m past the
maneuver point, on the ramp. `ExitLabel.of` finds the number beside an exit word from a
per-language table. A bare number is usually a route number and never counts. These two never
yield in a collision. The white ones yield to cameras, lights, stop signs and place icons.

### The road-ahead bar

"Road ahead bar" (Settings > Navigation, off by default) draws the next `WINDOW_M = 5_000` m of
the route as a strip on the left edge (`RouteBarStrip`). "Road ahead bar on the car screen" (off by
default) draws it on the car screen beside the cards (`CarMapRenderer.drawRouteBar`), whatever the
phone's switch says. Scaled to a whole long trip, everything
nearby lands in one pixel. With under 400 m left the bar holds nothing. Once on, it stays up for
the whole drive, an empty track included, so a bar the driver turned on never looks broken.
"Hide when nothing is ahead" under it (off by default) hides it while the next 5 km hold no
traffic, light, sign, crossing, hump or camera (`RouteBar.Model.shown`).

- Congestion is painted on the track in amber, red and dark red.
- Lights and stop signs sit on the track as the map's own glyphs, the light's housing and the
  stop sign's octagon, 16 dp tall. Cameras, level crossings and speed humps are badges beside
  it, so a badge never covers congestion.
- With "Warn before the speed limit drops" on, a sharp drop in the limit is the new limit's sign
  beside the track: a black-edged rectangle in the US, a red-ring disc elsewhere, the UK's
  miles included, as on the speed box ([chapter 4](04-navigation.md)).
- A mark must lie within 40 m of the line, and a plate camera must face the route
  ([chapter 3](03-cameras.md)).
- Marks within `PIN_MERGE_M = 60` m merge, and the kind that says most wins: limit drop, camera,
  crossing, hump, stop sign, light. A plate camera on a signal mast would otherwise hide behind the light.

On the phone the bar is portrait only, since in landscape the left side is the chrome column.

### Whose stop sign it is

OpenStreetMap maps one stop sign per approach, and the fetch takes a 120 m corridor around the
route, so it collects the cross streets' signs and the next street's. A drive draws only the
controls on its route, tested before nodes within `CONTROLS_CLUSTER_M = 45` m merge, because a
merged node sits in the middle of the junction.

- A stop sign counts within `STOP_ON_ROUTE_M = 20` m of the line when its road runs within 40
  degrees of the route's bearing there (`RouteProjection.stopIsOnRoute`). Orientation alone
  keeps the parallel street's sign. Distance alone keeps the one facing the cross street. On a
  Davis route the route's own signs sat 0 to 8 m from the line and the cross streets' 12 to 25 m.
- A sign whose road is not known counts within `STOP_NO_BEARING_M = 10` m, between those two
  bands. That covers the live Overpass path, which carries no road, and the bake's empty cases.
- A sign 5 to 20 m past a junction is the far side's and is not drawn
  (`RouteProjection.stopsNotFarSide`). Leaving a junction the route runs over the sign for the
  traffic coming the other way, and after a turn over the one holding the street turned onto,
  for its traffic coming out. The junction is a corner the route turns at, or the middle of two
  or more signs within 30 m of each other.
- The bake reads a sign's road from drivable ways only. A crosswalk through the stop line runs
  along the main road and would make the side street's sign look like yours. A sign on a junction
  node holds the most minor road through it. An all-way stop (`stop=all`), or a sign where two
  equal streets cross, gets no road.
- A light, level crossing or hump counts within `SIGNAL_ON_ROUTE_M = 12` m. Orientation is not
  asked, because a node in the middle of a junction is on two roads.

They draw from z15.4, just under the camera's fast-road zoom, above the route line.

Turn arrows (Settings > Navigation, on by default) are short white arrows with a thin dark
indigo edge drawn inside the blue line through each turn ahead, 30 m before the maneuver point to
30 m past the corner, from z14, the way Google draws them. They are cut from the line the map
draws, so they sit on it, and follow a wavy road within half a meter. A corner is rounded into an
arc of up to 5 m radius, so the arrow curves through the turn the way the car does. The arrow is
about three quarters of the line's width, with a round tail and a plain triangle head whose base
runs into the shaft. The corner is where the line turns, which for a fork or a ramp is past the
point the route puts the maneuver at, so the arrow runs on through the split. A continue, a merge
and a roundabout's entry get none.

On a trip with stops the arrows end at the next stop. The turns of the leg after it appear when
the stop is reached, so on a round trip the turns of the way back do not show on the streets the
drive takes out. Each arrow sits where the drive counts its turn, which on a trip with stops is on
that leg's stretch of the line ([chapter 4, Stops](04-navigation.md#stops)), so it is at the turn
the card and the voice are on. The route preview draws no arrows. The `turnArrowsByLeg` dial
turns the end at the next stop off ([SPEC 6.3, Turn arrows](../../SPEC.md#turn-arrows)).

The part of an arrow the car has driven over is not drawn. As the car reaches an arrow its tail
shortens under the car every frame, through the corner and out the other side, until the head
goes too; nothing of the arrow is ever behind the car. The two arrows the car can be on (the one
it is driving through and the next) each have a source of their own, and the cut is a paint
change on them, never new geometry ([SPEC 6.3, Turn arrows](../../SPEC.md#turn-arrows)).

### The route line during a drive

The line is as wide as a two-lane street (`ROUTE_REAL_M = 8.5` m), with a dark blue outline of
`ROUTE_OUTLINE_DP = 1.25` dp a side. Settings > Navigation > Route line thickness draws it 1.35
(Thick) or 1.7 (Extra thick) times as wide at every zoom, with its outline, the alternates and
the turn arrows in step, in the route preview, during a drive and on the car screen
([SPEC 6.3](../../SPEC.md#63-layer-rules), Route line). Where two roads' centers meet at a
junction the line turns on a curve that starts 10 m before the corner and ends 10 m after it, a
right angle passing 3.5 m inside the corner, so the arrow on the line goes round the turn the
way the car does (SPEC 4.8, The geometry drawn). It is blue, with the slow stretches Google
reports in amber, red and dark red; the delay of the trip as a whole colors the time left in the
bar and never the line, so a trip with no slow stretch is never amber end to end. In the first
1.5 km ahead a slow stretch holds until two rechecks in a row leave it out, so the colors just
ahead of the car do not flicker
([chapter 4](04-navigation.md#traffic-rechecks-and-faster-routes)). The line is split into pieces
so that no geometry moves per frame:

```
full line     the whole route in gray, uploaded once per route
ahead window  NAV_WINDOW_M = 3_000 m of road ahead
far tail      the rest of the route past the window
cut piece     NAV_CUT_M = 400 m under the arrow, slid forward about every 300 m
```

The edge between driven and ahead is paint: the cut piece's `line-gradient`, which MapLibre bakes
into 256 texels, 1.6 m each over 400 m. Per frame only that gradient changes. The cut is a ramp
a little over a texel wide, so the edge glides from frame to frame; a hard edge can only sit on a
texel's edge and would move behind the arrow in 1.6 m jumps. The gradient is written again once the
arrow has moved 4 dp, which it covers. Moving geometry for
the cut, even every 150 ms, drops a map frame each time and the whole map vibrates. A gradient
over the whole route smears the cut across `routeLength / 256` meters.

- A slide uploads into a hidden second copy of the piece and swaps once the map's tiles report
  it, so a new gradient is never painted on old geometry. A cut piece off screen, or under
  `ROUTE_PENDING_MIN_DP` (4 dp) long on it, swaps at once: zoomed far out it is in no tile, and
  each check is a blocking call to the render thread (SPEC 4.8).
- A change of color, of the trail setting or of traffic repaints the pieces where they lie
  (`paintReset`). Re-anchoring them showed a strip of the wrong color behind the arrow, because
  paint lands at once and geometry a few frames later.
- "Road behind you" (Settings > Navigation, off by default) keeps the driven part gray. Off,
  nothing is drawn behind the arrow. A walk or a ride is drawn as dots, and the ones already passed
  turn gray either way.
- A paused drive draws the line ahead in `ROUTE_PAUSED_COLOR` (`#9C8AD6`, lavender). The arrow
  and the camera are then the bare map's (the free-drive follow): a paused drive is usually off
  its route, where an arrow held to the route is wrong. The camera keeps the drive's
  angle and heading through the pause (SPEC 4.6, Pause).
- Paused, or off the route until a new route lands, the line is one piece again, cut where the
  drive left it (`drivenFraction`): the road already driven stays gray or clear as "Road behind
  you" says, and is not drawn again from the trip's start.

### The arrow

The arrow is a layer of the map itself (`DriveArrowLayer`, MapLibre's location indicator), so it and
the road under it are always from the same frame, whatever the map is doing. As an ordinary map
symbol it landed on time or a frame late at random, because a source update is asynchronous and the
camera move is not. Its position is a filtered estimate of meters along the
route, fed by the fused position guidance steers by ([chapter 4](04-navigation.md)), and it is
drawn on the route line itself. Its heading comes from a copy of
the line with short median jogs straightened, so the arrow and the camera hold their heading
through one.

The arrow is drawn where the car is now, not where the last fix put it. A GPS fix reaches the
app about 150 ms after it was measured, so the puck carries each fix forward by its speed times
that age. In a turn the arrow's heading is the line's direction across at least 12 m either side
of a point 0.3 s ahead, because a car starts its arc that far before the corner's point and the
heading's own smoothing takes that long to land. The camera aims 0.4 s further on still, the lag
of its own easing, and once it has swung more than 12 degrees it keeps its quick easing until it
has caught up. On a mock turn from a stop that took the map's lag from 1.5 s to 0.5 s and the
arrow's from 1.0 s to 0.7 s (SPEC 4.7).

By default the arrow is turned by the rate the phone's gyroscope measures (Settings > Diagnostics
> "Turn the arrow with the gyroscope"; off goes back to the line ahead). The line ahead turns
where its corner is drawn, which can be a second before or after the car turns; the gyroscope
turns when the car does. The road's direction at the arrow pulls the heading back, slowly in a
turn and quickly on a straight, which also cancels the gyroscope's drift. Turning into a corner
there is no pull: the road's direction at the arrow turns about a second after the car, and
pulling toward it left the arrow behind the car through the turn. Stopped, the gyroscope is
ignored, since a phone picked up at a light turns too. The arrow's motion sensors run only while
the screen shows the drive. Out of the turn, the fix's own course
finishes it when the road goes that way: the road's direction at the arrow is still coming round
the corner, and a turn begun at a crawl is partly made while the gyroscope is ignored, so
without it the arrow stops short of the new road for a second or two.

A phone in a wobbly mount twists without the car turning, so two things hold the arrow to the
road. It can only point where the route goes from a second behind it to a second and a half
ahead, which on a straight is a couple of degrees either way. And it can only turn as fast as
the phone is being pushed sideways: a car turning at speed pushes, a mount twisting does not.
The camera leads the arrow by a third of a second of the measured turn, inside the same limits.
The nav trace's `gyro_dps` column says which way each frame was drawn, and `camera_target_deg`
where the camera was aiming. A trip saved with the trace on keeps that drive's trace, and
sharing trips from the list sends it with them. A phone lying on a desk feels no turn, so a mock
drive of a recorded trip can play that trace's yaw rate to the arrow instead (gyro playback, SPEC
4.10): MockDrive sends the trip's fixes as they were recorded and starts the trace's clock with
the first one.

Between fixes the arrow glides along the route, so at a corner a car drives straight through it
went round the turn for a second or two. With the gyroscope on, the arrow waits at a sharp
corner (35 degrees or more) 3 m past it, pointing along the road it is on, until the gyroscope
feels the car turn that way or a fix lands on the road the corner turns onto. On a mock drive
straight past a left turn the arrow kept pointing ahead and waited at the corner until the
reroute; turned with no gyroscope signal, it waited 1 s for the next fix (SPEC 4.7).

The arrow only moves forward, so carrying on at its modeled speed through a stop can leave it
past the car. Between fixes the model slows at the braking the last two fixes' speeds show, or the
accelerometer's if that is harder, so the arrow stops with the car: on a mock stop at 2.5 m/s²
it stops 0.7 m past and stays, where without the braking it ran 5.6 m past and slid back. Braking
harder, at 3.3 m/s², it stops about 2 m past and stays: only past 4 m, stopped for a second and
three fixes, does it glide back onto where the fixes put the car, since sitting a little ahead at
a light reads as nothing and moving backwards does not. The first fix of a pull-away is taken at
once when its own speed says the car is moving.

The arrow is 202 px times "Arrow size" (Settings > Navigation) on a screen 1080 px wide or more,
and scales down with a narrower screen, never under 0.4 of that: on an 800 by 480 screen it is
90 px, where it would have been 42% of the width.

"Navigation icon" (Settings > Navigation) swaps the arrow for a car, a UFO, a pirate ship or a
rubber duck, which in a drive are 3D (`ui/map/Puck3D.kt`): low-poly meshes for the car, UFO and
ship, and a smooth, glossy duck ray cast per pixel on a worker thread. The app draws these over the
map, placed at their point's screen position right after each camera move. They are drawn at the
heading rounded to a quarter degree, so on a straight they are not redrawn every frame, and the
shadow is built once. A tap on the arrow
while navigating opens the same choice over the map; a pick shows at once and Cancel puts back
the old one. The new icon replaces the map symbol's image in place, so the map does not reload.

During a pinch or a pan a 3D icon stays the overlay, projected again every frame. Handing it to
the map's own flat symbol for the gesture was tried: the car vanished for several frames at each
end of a pinch on a Pixel 4a, so that swap sits behind a test dial, off.

### The camera

The camera follows the arrow, with the arrow 80 percent down the map in a drive. It has three
fixed views (`DriveCamera`), matched to Google Maps' on the same simulated drive:

- In town, zoom 16.05, tilted 55 degrees: about a kilometer of road shows ahead of the car.
- On a fast road, from 81 km/h until the car is back under 61 km/h, zoom 15.45, tilted the same.
- Near a turn, zoom 16.4 seen nearly from above (25 degrees), so the junction shows its shape. It
  comes on 20 seconds before the turn, at least 200 and at most 500 m, and stays until the turn is
  made.

Between changes the zoom holds still. A zoom that follows the speed crosses a whole zoom level at
every stop and start, and MapLibre lays out every tile in view again each time. On a walk or a ride
the zoom does follow the speed, from 18.5 at a standstill to 15.8 at 30 m/s, with the arrow 72.5
percent down.

The bearing eases over 1.6 s for a small error and 0.35 s past 25 degrees, so noise in
the line does not swing the map. A pinch sets a zoom that holds until a pan or Re-center. The map
zooms about the arrow, which stays in its place on screen while the camera goes on following the car.
Zoomed about the fingers, the map would carry the arrow off the screen. A pinch zooms at any speed.
The zoom gestures are Vela's own (`MapZoomGestures`): the fingers add to a pending zoom the camera
takes a share of each frame, and a quick lift flings on like a list (SPEC 4.7, Nav camera). With
"Smooth zoom" off in Settings > Map they are MapLibre's.
On a 120 Hz or faster screen, Vela's map engine can draw on every refresh while you browse.
When the phone warms up, or on other screens and builds, `GesturePace` aims for 60 pictures
a second and spaces them evenly across screen refreshes. A warm phone can step down to 40
on a 120 Hz screen. This applies to a drag, zoom, turn or tilt and the fling that follows it.
The camera steps 60 times a second, and 30 while the picture hardly moves, the phone is warm or the map
is a picture-in-picture window (`DriveFramePacer`). Every step draws the whole map, and a 120 Hz screen would have it draw twice as
often for a road that moves a third of a pixel a frame. MapLibre asks itself for the frames in between
all the same, so its render thread is held after each one until the camera steps again (`MapDrawGate`).
The renderer can still answer questions about road names, route pieces and buildings while the
camera waits for its next step.
Each picture carries the time it is to be shown, a step's time and 17 ms after its step, so the gaps
between pictures are even although some take longer to draw than others. The map also asks a faster
screen to run at 60 Hz meanwhile, which makes every step a whole refresh and saves power.
A pinch steps 60 times a second whatever the phone's temperature.
A map that has left the car and stands still (the places of the stop search, the overview, a map panned
away) is held back the same way (`RestingView`). Only the arrow moves on it, a pixel a second far out,
and it is written again only once that shows.
A drive also leaves the land-use shading (shops, plazas, pitches, school grounds) off the map
(`DriveGround`): a driver does not read it, and it was a tenth of a frame's work.
Vela's build of MapLibre spreads tile loading and label placement across frames while the
map moves (SPEC 6, The map engine).
Pinching out flattens the camera, fully by zoom 12.5, and zooming back in past 15 tilts it
again: tilted at 55 degrees, a view of a whole city reaches the horizon and stalled the map for
up to a second on a Pixel 4a.

The frame follows the chrome (`NavFraming`, SPEC 4.7). At the default display and font size only the
arrow rises, to clear the road-name pill and the bar. With a large display size or large text:

- The arrow rises until the road-name pill under it clears the bar, the pill above the bar, or a
  speed box wide enough to reach under the arrow, by 8 dp. It never goes above 55 percent down.
- The zoom pulls back by how much shorter the map between the turn card and the arrow is than on
  the same phone at its default size. Above 0.8 of the default nothing changes, so a lane strip or
  a "Then" tab at default size leaves the zoom alone. Below 0.6 the pull-back keeps the same
  stretch of road in view, at most 1.5 levels and never below z15, where the camera still has its
  whole tilt. On a 1080 x 2340 px, 420 dpi phone set to 546 dpi with the card capped at a third,
  that is about 0.8 levels.
- The edges are measured where they are drawn, and a change is taken only once it has held for
  400 ms and moved a dp or more, so dragging the bar or a card animating in does not move the
  camera.
- The arrow makes room the same way before the car has reached the route, on a parking lot or a
  driveway.

"Zoom to the next turn" (Settings > Navigation, off by default) is for long stretches between
turns. Heading-up, the camera zooms out until the next turn sits 72 dp under the turn card, room for
the turn's callout, or 72 dp under the top of the map when nothing covers it, and the speed zoom
takes over once the turn is near enough for it. "Zoom out as far as" sets how far out it may go:
Town (z12, the default), Region (z10) or Far (z8). At z12 the map still draws motorways through
minor roads and the route. A turn farther than the floor allows sits off the top until it is
nearer. Street names, lights and stop signs do not draw that far out. Below
z15 the camera lies flatter, the way it does for a pinch, and the zoom allows for that, as it
allows for the pitch MapLibre holds the camera under (52.6 degrees on a Pixel 4a, less on a
denser screen). The map stays heading-up, as Google's does, so a turn off to the side also needs
room across: the zoom keeps it 48 dp in from the side of the map, worked out for where the turn
lands in the tilted view. On a 1080 x 2340 px, 420 dpi phone the speed zoom at 30 m/s frames a
turn 1.02 km ahead, a turn 3 km ahead frames at about z12.8 with the camera at 7.5 degrees, and
z12 frames one 5.1 km ahead, flat. A turn 1 km out and 20 degrees off the heading frames at
z15.2, and 3 km out and 40 degrees off at z12.3.

North-up, from the compass or "Keep north up", the map stays north-up and flat, and the road to
the turn can run toward any edge. The zoom keeps the turn inside the map: 72 dp under the turn
card, and 48 dp in from the sides and above the bar (or the road-name pill over it). A flat map
shows less road per dp than a tilted one, so with the arrow in the middle a turn 1 km north
would frame at about z13.5, 1 km east at z13.2 and 1 km south at z13.7. So the arrow slides away
from the turn, toward the bottom for a turn to the north, toward the left for one to the east.
On a flat map every dp the arrow moves away is a dp more toward the turn, so the slide is what
the turn needs to fit at the speed's zoom, and the zoom goes out only for what still does not
fit. It slides at most 160 dp, and keeps 100 dp of map behind the arrow, about one block at
highway zoom, before the bar, the card, the map's edge, the speed box or the button column, and
its glyph and the street name under it stay clear of all of them. The same turns then frame at
about z14.4 north, z14.0 east and z14.5 south, and z12 reaches 3.9 to 5.6 km instead of 2.4 to
3.2. A turn near enough to fit with the arrow in the middle does not move it.

The slide is worked out again only for a new next turn, when the bearing to the turn has moved
more than 20 degrees, or when the chrome around the map changes, so the GPS and the line's wiggles
never move it, and a bearing change in the last stretch before a turn leaves it where it is. It
glides over about a second and a quarter, and a pinch holds it as it holds the zoom. Landscape
and picture-in-picture keep the arrow in the middle, and the car screen frames the turn
heading-up only. The constants and the dials are in SPEC 4.7, Framing.

"Turn toward the next turn", under it and off by default, brings back the older framing: the
camera turns toward a turn off to the side, up to 90 degrees off the heading, once the framing
has taken the zoom a level out, and turns back as the turn nears, so the arrow points off
vertical by that much on the way and straight up through the turn. The car screen runs the same
zoom, side fit and turn on the phone's switches. The numbers are in SPEC 4.7, Framing.

Start cuts to the car: the camera jumps to the nav zoom, flat, and tilts in with
`NAV_START_TILT_TAU_S = 3` s. A pan or overview left from the drive before, a simulated drive or a
replay ended with the map moved, is cleared at every start, however the drive began. A flight down from the route overview loads a set of tiles at every
zoom it crosses. On a Pixel 4a, seconds 2 to 4 after Start ran 6 to 20 fps flying and 29 to 59
cutting.

A route that drives a street both ways on one line, out to a U-turn and back, puts two passes at
the same distance from the car. The arrow is drawn on the pass that runs the car's way when the
nearest one runs against it. It used to let go at the U-turn and show the raw fix, which moves once
a second with no smoothing, for the whole way back (SPEC 4.7, dial `puckPassByHeading`).

A phone in a driveway can be farther from the route than the arrow's 22 m snap tolerance. Until
the car reaches the road the icon is drawn off the line at the fused position, and the map still
tilts in. Before the car is on the line, and while a reroute is asked, the camera turns with the
GPS course at 2 m/s or more and holds its heading below that, where the course is noise.

When a new route lands after a reroute, the arrow takes the fix in hand if it is under a second
old, the camera starts from where the live camera is, and the arrow from the fix's course at
2 m/s or more. Waiting for the next fix held the camera still for up to a second, and the bearing
kept from before the reroute swung the map back 75 degrees on a Davis emulator drive that turned
while off the route, with the arrow spinning 89 degrees in a quarter second.

The overview button is a toggle. It cuts to a fit of the remaining route, and a second press or
Re-center cuts back and tilts in like a start. Each cut fades off a veil in the map's land color
over 320 ms (`CUT_FADE_MS`), so the new tiles do not pop. Swiping the turn card or tapping a step
in the list while the overview is up leaves it for that step. A reroute does not end it: the car
stays in the frame while the new route is asked for, and the new route is fitted as it lands. It
works while the drive is paused too, as does a pan. "Tap to resume" on a previewed step goes back to
the car. A tap in the step list also drops the list, so the map shows the step. A new route (a
reroute, a faster route, a stop) ends a preview; the lights and traffic added to the same route
do not.

### What the map hides

In a drive, place icons are cut to fuel ([chapter 1](01-places.md)), and the basemap's street
names and one-way arrows are hidden. For the first `NAV_PLACES_HOLD_MS = 7` s the place icons are
hidden entirely, so their sources request no tiles while the start cut loads. Deferring the
declutter, a slower zoom, hiding Vela's symbol layers until the fly-in settles and tile workers at
background priority were each tried there and gained nothing.

A drive also hides the basemap's road numbers, which every numbered road in view carried, the
other carriageway's too. The road you drive gets its own shield on the line instead: 350 m into
each numbered stretch of 900 m or more, then every 1,600 m, none within 300 m of the stretch's end.
3D buildings, the traffic layer and the transit line accent are off, and trails, bike routes and
minor place labels go with them. The houses go too, at the camera's own zooms: they fade in from
camera zoom 16.6 to 17.1, for a pinch in. They take tiles from zoom 14 in a drive, so the far tiles
that the tilted camera loads at lower detail keep them. At their usual minimum of 16 they came and
went a tile at a time ahead of the car.

All of it holds from Start to the end of the drive (`DriveLive`), through a missed turn and the
reroute that follows, so nothing pops up at the turn where the driver has to look. A pause puts
the map back as it is with no drive, since the car may go anywhere; resuming hides it all again.

Creek and river names stay, and read level with the screen for the whole drive. Drawn along
their line, MapLibre keeps a name upright by flipping it whenever its first letter lands right of
its last, with no margin, so the name of a stream running up the screen beside the road would
flip between reading up and reading down with every small turn of the camera. The drive's end
puts them back along their lines. Water names draw under the roads and the route line at all times,
drive or not, so a road crossing a river covers the name the way a bridge would.

In a drive a name that the route would cross is not drawn at all. Unseen 36 dp boxes run along the
route, one every 40 dp, and MapLibre leaves out a water name that touches one. A river keeps the
names that stand clear of the route, and a creek whose name only fits under the freeway shows none.

In a turn, `TurnDeclutter` hides every symbol layer except street names, shields, exit numbers,
the callouts, the arrow and the turn arrows' heads, because symbol placement re-runs on every
frame the camera rotates. The names and shields are kept under every look's layer ids.
On a Pixel 4a Davis demo drive at 3x, turn seconds ran 40 to 49 fps with all layers and 48 to 60
without. The hide starts when the bearing error holds `START_DEG = 15` for three frames and ends
after 1 s under `CALM_DEG = 4`. A start at 10 degrees was tried: a gentle curve holds an 8 to 11
degree error, and the map flipped through every bend. "Simplify the map in turns" (Settings >
Performance, on by default) turns it off.

The overview hides places, minor street names, house numbers, lights and signs, cameras, transit
stops, the callouts and 3D buildings. A new layer that should vanish there needs its id prefix in
`OVERVIEW_HIDE_PREFIXES`.

### A parked drive draws nothing

Every write in the per-frame loop is gated on change: the location dot is uploaded only when it
moved or turned, and the camera is written only when one of its values changed. After 60 frames
with nothing written and the arrow under 0.3 m/s, or before the arrow has engaged on the route,
the loop waits `NAV_IDLE_TICK_MS = 120` ms between checks. A drive's end sets the arrow's speed
to 0, so the next drive does not start on the last one's. On a Pixel 4a a parked drive draws 0 map frames and uses about 15% CPU. Without
the gates it drew 59 fps and held about 93% of a core. A new per-frame write in that loop needs
the same gate.

A map nobody can see draws next to nothing either: under the turn wake's glance screen, under a
Settings page and under a page that fills the screen (the search page, search along the route in
portrait, the photo viewer, the reviews page, a transit line's stops, Street View at full screen),
the loops write nothing to it, and the free-drive follow drops to its idle pace. With the screen
off the map's timer loops wait too. The arrow keeps moving underneath, so the frame the map shows
again lands on where the drive is. On a Pixel 4a, a simulated drive from Davis under Settings
draws about 2 map frames a second, against about 41 with the map shown.

Such a map gets no frame cap. MapLibre sleeps out a capped frame on its render thread after
drawing it, and the main thread waits on that thread whenever the map's surface changes. At one
frame a second under Settings, coming back to the app froze it for a second, and so did turning
the phone ([SPEC 4.7b](../../SPEC.md#a-hidden-map)).

The building-overlay check asks the map from the main thread which buildings it drew, and each
question waits on the map's render thread. During a drive it asks once per cell of about 550 m
the car enters. It does not ask while the map owes a frame or is hidden, and a question that
waits over 50 ms stops the check for 10 s, so a slow or capped map cannot hold the app a second
at a time while it follows the car ([SPEC 6.4](../../SPEC.md#64-the-building-overlay-gate)).
Following a mock drive in Davis on an emulator, the check held the main thread 11 to 13 ms a
second, against 171 to 183 ms without these rules.

When the phone runs hot (Android's severe heat status or worse), a drive's map draws at 30 frames
a second (`HeatCap`), which leaves room to render the voice. It goes back to full rate when the
phone cools or the drive ends.

### Picture-in-picture

Leaving the app during a drive shrinks it to a 3:4 mini map, which Android 13 and later can
expand to 9:16. All chrome is behind one `!pipUi`
gate. "Turn card in the mini map" (on by default) shows the turn card across the top and the time
left along the bottom. Off, one bar along the bottom carries the road, the distance to the turn
and the arrival time. The map in it is the full screen's drive drawn small: it covers the same
stretch of road, up to two zoom levels farther out, with the arrow at 55 percent of its size, and
the arrow and the road ahead stay between the card and the strip (SPEC 4.7, Framing). Both name the road the turn enters as the card does, "Russell Blvd" rather
than the route number it also carries, which shows only for a road with no name (`pipRoad`).
Off the route both say "Rerouting", or "No signal" and where the route is, as the turn card does,
and show no turn. The compass and all gestures are off in the window, because the system's
taps on it reach the map as gestures and detach the camera. While a car screen is connected
there is no mini map: the car already shows the drive, and a second map would cost the phone
its battery for nothing. A mini map already open when the car connects shows the next turn in
place of the map, as the phone does ([chapter 10](10-android-auto.md#the-phone-while-a-car-is-connected)).

### The notification and pause

`NavigationService` mirrors the drive into a notification with the maneuver's glyph, its
distance, the trip figures, and Pause and End. On Android 16 it asks to be promoted to a live
update: a status-bar chip with the distance to the turn, and on the lock screen a bar scaled to
the route with traffic and a point for each stop. Off the route the notification says
"Rerouting", or "No signal" and where the route is, with no turn and no distance on the chip, so
the banner a spoken "Rerouting" drops down never shows the turn just missed. Away from a GPX
track the notification, its chip and the mini map lead with the way to the track and the distance
to it ([chapter 5](05-routing.md#riding-a-gpx-track)).

A paused drive shows "Paused" in the bar, turns the line ahead lavender and lets the screen
sleep. What pause holds, and the live update's conditions, are in [chapter 4](04-navigation.md).

While a drive runs, Vela shows over the lock screen, so the power button brings back the route,
not the PIN prompt ("Show the drive on the lock screen", Settings > Navigation, on by default).
Pausing or ending the drive puts the lock screen back over it, and Settings asks for the unlock.

"Wake the screen before each turn" (on by default, under that switch) lights a dark screen
about 25 seconds before each turn at the route's pace: about 200 m out in town, 750 m on a
freeway, never more than 1 km. It shows the glance screen: black, with the turn's arrow, the
distance, the instruction and the lanes in large type, and "then" with the next arrow when the
next turn follows within 500 m. Off the route it says "rerouting", or "No
signal" and where the route is, as the turn card does, and shows no turn. Black costs an OLED screen almost nothing
and does not glare at night. It lets go 4 seconds after the turn, and the screen goes dark at the
phone's own screen timeout, since an app cannot turn the screen off. A touch, a key or the power
button brings back the whole drive and its keep-awake. Not on foot, and not while a car screen
is up.

### Prompts that close themselves

The faster-route offer, the tap-to-stop offer and the timed heads-up cards (a place closing
before you arrive, "what is my ETA") go away by themselves.
The time left is drawn on the control whose action happens when it runs out, so there is no
number to read at speed.

- The cards are the sheet's white or dark gray, the color Google Maps draws its prompts on.
- The buttons are Google Maps' timed-prompt buttons, pills 56 dp tall (`TimedPromptButton`). The
  dismiss is a short quiet pill with an X, first. The action, filled in the theme's primary color,
  takes the rest of the row, and its label can take two lines.
- The clock is a shade that runs across the counting pill from its start edge. The prompt acts
  when it reaches the far edge. Google Maps uses a fixed 16% shade, which all but vanished on the
  pale Switch in dark mode. Vela darkens or lightens each pill away from its label, at least 16%
  and as much as it takes to stand 1.6:1 off the pill, so the label only gets easier to read.
- It goes on the X on every heads-up card, the stop offer, and a faster route that will not be
  taken: "Take faster routes automatically" off, or a saving under "Only when it saves at least"
  shown because "Still offer smaller savings" is on.
  It goes on Switch on a faster route that will be taken.
- The quiet pill is the card's own text color at 10% over the card, so it stays visible on the
  white and dark gray cards and under Material You.
- The colors are measured against each card in both themes; the numbers are in SPEC 10.2.
- The timing is each prompt's own: 10 seconds for the faster route and the ETA answer, 15 for
  the closing card, 10 or 25 for the stop offer ([chapter 4](04-navigation.md)).
- It counts real time, whatever the system's animation speed. With "Remove animations" on, the
  shade moves once a second.
- TalkBack reads "Dismiss, automatically in 8 seconds" or "Switch, automatically in 8 seconds". With
  keys each takes focus like any button, and focus on the faster-route or heads-up card stops
  its clock.
- A heads-up card about a voice stays until it is answered, since the drive is silent until
  then: no voice installed at all, or none for the language directions are spoken in. Its
  X and Download pills have no clock.

### Stops during the drive

The step list's first row is the stops row. With no stops it reads "Edit route" and opens the
stops editor. With stops it lists them and offers "Remove next", which asks first. The editor's
Add stop opens the stop search. Each edit replans once ([chapter 4](04-navigation.md)).

The stop search (`StopFinderSheet`) is the search button's. It takes the bar's place, at most 42% of
a portrait screen, and the map stays in view above it. In landscape it is the left column under the
turn card. It starts with a search field, category tiles led by fuel and charging, and recent
searches, while the camera still follows the car. That first step is at most 34% high, so the arrow
stays above it, and it stands on the keyboard while you type.

A search then turns the map to the places: flat, north-up, the car and the ten nearest places in
view, each a bubble with the minutes it adds. The places show as soon as the search answers. The
minutes come from the open router ([chapter 6](06-search.md)) a moment later and put the list
least detour first, the places closed now last. A slow router costs the minutes and never the
places. Pull down at the top of the list to leave just the search bar. The map shows all the
places and the road to them, even while guidance is paused or the car is off route. Pull up on
the bar or tap its arrow to bring the list back.

Tapping a row or a pin looks at that place and changes nothing about the drive. A row glides the map
to it, with 1.5 km of the route on either side; a pin you can see leaves the map as it is. Its card
has the minutes, the arrival with the stop, the hours and Add stop (Remove stop when it is one
already), and two arrows or a swipe go through the others. After 350 ms on a place one route through it is fetched, with traffic, and compared with
the drive's live remaining time. That figure replaces the open router's, which knows no traffic,
and the route is drawn under the drive's own, so the way off and back on shows. Add stop puts the
place where the road reaches it. Adding, the X and Back give the camera back to the car.

"Tap places while driving (experiment)" (Settings > Navigation, off by default) widens the
drive's place icons from fuel to fuel and food, the best two per block of about 100 m
(`NAV_DRIVE_BLOCK_TOP = 2`), because every icon is placement work under a moving camera.

A tap only offers the place, as a card above the bar and a red "+" pin on the map. The card keeps
above a 3-button navigation bar, so its buttons stay in reach.

- The card shows the category, the distance ahead and the time the stop adds: one route through
  the place, fetched within `NAV_DETOUR_TIMEOUT_MS = 8_000`, against the drive's live remaining
  time. A difference under 20 seconds or over 3 hours shows no figure.
- Only the card's buttons change the drive, so a stray touch at speed reroutes nobody.
- The card has an X and an Add stop pill under the name. It dismisses itself after 10 seconds, 25
  on a phone driven by keys, with the clock on the X, and goes when the drive ends.
- Within `NAV_STOP_MATCH_M = 60` m of a stop still ahead, the card also offers "Remove stop".

### Driving mode

The drive's layout with no route, for a phone on a mount, a tablet or a head unit that has no
Android Auto. The layers panel ends with a "Driving mode" row, and Settings > Map > "Where the map
opens" > "Driving mode" starts Vela in it ([chapter 13](13-settings.md)).

- The map is the browse map's own follow, which turns heading-up and tilts once you move (unless
  "Turn the map as you drive" is off)
  ([SPEC 4.7, Free-drive follow](../../SPEC.md#free-drive-follow)). The location dot stays the
  dot: the arrow is drawn on a route. At driving speed the dot is moved onto the road it runs along, so a weak GPS,
  such as a head unit's, does not draw the car beside the street. It lets go at forks and turns.
- Behind the `roadHeading` dial, off for now, the map also turns with that road rather than with
  the GPS course. A weak receiver's course wanders a few degrees each second on a straight road,
  and the heading-up map wobbled with it. The road's direction is fitted over 40 m of its line
  around the car, so a line drawn in jagged pieces does not turn the map either. Once the course
  is more than 10 degrees off the road the view blends toward the course, and from 25 degrees it
  is the course alone, so a turn still turns the map at once. The car screen does the same
  ([chapter 10](10-android-auto.md)). Numbers and rules: [SPEC 4.7, Free-drive
  follow](../../SPEC.md#free-drive-follow).
- The bar is the drive's bar with an X where End sits, the mode's name and the time of day.
  The X is the only way out; Back works as it does on the plain map.
- The right-edge column has a locate button and the voice button with its three choices. The
  speed box sits above the bar from the first fix, standing still too, and the map credit sits
  between them. The search bar stays at the top with nothing under it; the category chips, the
  layers button, the parking button, the zoom buttons and the scale bar are gone.
- Landscape puts the bar in the left column, with the speed box beside it, and the buttons at
  the bottom edge, as a drive does.
- A search runs as usual. A place, its route picker and the drive cover the mode's chrome, and
  the mode is still on when they close, so a drive that ends returns to it.
- The screen stays on under "Keep screen on while navigating", and "Day and night while
  navigating" counts the mode as a drive.
- The speeding alert runs from the fixes. The speed camera and plate camera alerts, which a
  drive reads off its route, read a straight line 1.2 km ahead of the car along its course
  instead, rescanned every 4 seconds or 150 m, so a camera on the road you are on is announced
  with the same lead as in a drive. One past a bend is not seen until the bend is behind you.
  These alerts live in `DriveAlerts`, outside the map's view model, and also run with an Android
  Auto screen up and no route ([chapter 10](10-android-auto.md)).

`DrivingChrome` (`ui/nav/DrivingChrome.kt`) is composed from `MapFloaters`; `SearchGates`
decides when it draws and puts the browse buttons away while it does.

## Limits

- Callouts name only streets whose tiles have loaded. A tile that lands after the retries, about
  10 seconds, waits for the next 400 m. A pass keeps at most 60 streets, which a dense grid can
  reach.
- Callout clearance is measured to the tip of the bubble's tail, and the chip is wider. A long
  name under a tilted camera can still touch the line where a street crosses at a shallow angle.
  Measuring the chip's box on screen would fix it, at a projection per callout per pass.
- The exit callout needs a numbered exit in the instruction and an exit word the table knows.
- A stop sign with no recorded orientation (the Overpass fallback) is judged on distance alone,
  so the cross street's sign at a tight corner can show. A road that bends at the junction can
  fall outside the 40 degrees. Each sign's own `direction` tag would be a better test, and
  neither the bake nor the Overpass parse carries it.
- Offline, lights and signs need the region's road-features file, which only comes down while
  online ([chapter 8](08-offline.md#limits)).
- The road-ahead bar has no incidents, because no keyless incident source works. It shows only
  what OpenStreetMap maps, and lights are mapped more consistently than stop signs.
- The tap-to-stop figure compares the drive's calibrated remaining time with a fresh fetch, so
  the minutes are an estimate.
- Walking and cycling lines are dashed, and a dashed MapLibre line takes no gradient, so they
  have no moving cut.
- The look-ahead pull-back measures the map in a straight line. Under a 55 degree tilt the top of
  the view holds more road than the bottom, so a tall card hides more road than the ratio says.
