# 9. Transit

## What you see

From street zoom the map shows a blue badge at each transit stop: round with a bus at a bus stop,
a larger rounded square with a train or a subway car at a station. Tap one and the sheet opens on
its departure board: one row per route and direction, with the route's pill in the agency's
color, the next departure and a countdown (green when the vehicle is tracked live), and the
times after it. Tap Stops on a row for the run's stop list, which fills the screen over the map
and its buttons: stops already passed are gray, live times are green or red, canceled calls are
struck through. Tap a stop there to open its board.

Directions in transit mode list trips with their times, lines and walks. A trip's card shows
its first four lines and a count of the rest. Two menus over the list set the time (Leave now,
Depart at, Arrive by, Last available) and the options: the vehicles to prefer, and fewer
transfers or less walking. The sheet rests low enough to leave the trip on the map in sight;
pull it up for the whole list. When no trip is found the list says so, and nothing else covers
the map. A picked time is kept while the sheet is swiped down and back, until its time
has passed or another destination is chosen. The best trip is picked by itself and drawn on the
map. Tapping any trip in the list draws that trip and opens its dedicated route detail view, hiding
the top endpoints card so the map stays clear above a vertical timeline: dotted walk legs that
expand to turn-by-turn steps, thick colored vertical bars for each ride topped by its network or
vehicle badge, expandable intermediate stops marked along the bar, a hollow dot where you get off,
a destination pin and a sticky Start bar at the bottom. Closing it or pressing Back returns to the
trip list. Starting a trip from the detail view stays in the same vertical timeline sheet: completed legs and
passed stops dim as GPS moves through the trip, a live location dot rides along the colored bar
between stations, legs advance automatically (including catching up if GPS returns mid-ride), and
the foreground notification and voice prompt warn you one stop before you get off. Drag the sheet
up to read the whole trip or down to peek the map, and tap End (or Done on arrival) to close it.

"Highlight transit lines" draws rail lines in their own colors. With no connection, a stop whose
board you opened before still shows it, marked with when it was last seen.

With "Bike share" on in Layers, each docked bike-share station shows from street zoom as a teal
badge with its free bikes beside it, gray when it has none and gray with no count when it is not
renting. Tap one for its free docks and how old the counts are, or "No rentals now", "No returns
now" or "Out of service". They refresh every minute while Vela is on screen. The stations stay on
during a bike, walk or transit preview and leave the map for a drive and its preview.

With the "Bike share" chip on in the Bike tab, a trip that leaves now also gets bike-share
trips: a docked bike taken from one station and returned to another, alone or before or after a
ride. Up to two show above the bike routes, each with the system's pill (teal when the system has
no color of its own, with "E-bike" beside it for an electric bike) and the free bikes at the
station where the bike is taken. Tap one to draw it on the map, and Start guides it leg by leg.

## Where the data comes from

| Piece | First | Fallback |
| --- | --- | --- |
| Departure boards | Transitous | Google's page for the stop |
| Stop icons | Transitous | the basemap's OpenStreetMap icons |
| Stop list of a run | Transitous | a matching ride from transit directions |
| Transit directions | Google's directions page | the Transitous planner |
| Path of a ride on the map | the Transitous planner | a road route through the stops (bus), straight lines (rail) |
| Path of a walk on the map | the open router's foot route | a straight line |
| Colored rail lines | Transitous | the basemap's plain rail highlight |
| Bike-share stations | Transitous, from the operators' GBFS feeds | none |
| Bike-share trips | the Transitous planner, on the same feeds | none |

Transitous (`api.transitous.org`) is a community-run service with no key or account. It serves
the GTFS and GTFS-Realtime feeds that agencies publish, through the MOTIS engine. Every call
carries Vela's own user agent (`VelaConfig.VELA_UA`), never a browser's. The calls that return
names (boards, stops, runs, the planner, stations) also carry the app language, so stop names
come back in that language where a feed has them. The remote settings hold its
address, a switch that stops every request to it (each fallback below then takes over), and the
fetch limits named in [SPEC section 8](../../SPEC.md#8-transit).

The Google pieces are read from Google's pages in a hidden WebView
([chapter 7](07-talking-to-google.md)). "Use Vela without Google" skips them.

Vela bakes and hosts nothing for transit. The offline copies are caches filled by normal use
([Offline copies](#offline-copies)), unlike the region downloads in
[chapter 2](02-data-and-rebakes.md).

## How it is decided

### Why the sources are split

Google's anonymous place page embeds as little as one route at a busy stop. The open feeds return
every route at a stop, with a realtime flag per run and the agency's color, so boards come from
Transitous first.

Directions go the other way because Google's arrival times account for live and typical road
traffic on the bus's route. GTFS-Realtime knows only how late a vehicle is now.

### Finding the board for a stop

A tapped stop icon knows the stops it stands for (`Transitous.boardFor`). A place sheet gets a
board when its category reads as a transit stop (`isTransitCategory`: word lists per language that
calibration can replace, with exclusions so a gas station is not a station, and a compiled list of
bike words so a bike-share station is not one either). `Transitous.stopAt` then groups the stops
within 200 m of the place the way the map does (below) and takes the group of the nearest station
stop. For a bus, coach or ferry stop, which another word list tells from the category, it takes
the nearest other stop instead, so a bus stop beside a station keeps its own board. A tapped
basemap stop with no Google listing gets its board the same way, its map kind standing in for the
category. Whichever way a board opens, the 30-second refresh asks the same group again, so it
never loses lines.

The request names each stop's parent station when it has one. A parent id covers every bay, so a
transit center comes back as one board.

### What goes on the board

`Transitous.buildBoard` groups departures by route short name and headsign, one row per
direction, sorted by next departure.

- Canceled calls and runs are left off.
- The time is the realtime departure when the feed has one, else the timetable time, in the
  stop's time zone and the app's 12 or 24 hour clock, written the app language's way.
- A realtime time more than 3 minutes before the timetable is not shown (`trustLive`): a
  vehicle waiting to start its run already reports its position, and the feed predicts it as on
  its way, so a stop two minutes from the start read "2 min" for a bus leaving in twelve. The
  timetable time shows instead, without green. The same rule holds on a trip's stop list and a
  planned trip's legs.
- Green is the feed's own realtime flag, so a tracked vehicle that is on time is green too.
- Two departures on one row at the same time are one vehicle. A stop can arrive through two
  agencies' feeds or a merged curb pair, and the trip ids differ between the copies.
- A station icon that holds several feeds' stops gets a train once from each feed that carries
  it, often under two line names ("S9 (Os 9129)" and "S9" at Prague's main station, "EC 203" and
  "IC 203 Danubius" at Vienna's). Two calls from different feeds in the same scheduled minute are
  one run when their line names match and their destinations share a word, or when they carry one
  train number, and the board lists the run once. The copy with a live time stays
  ([SPEC 8, Stops and boards](../../SPEC.md#stops-and-boards)). The `departureTwins` dial at 0
  lists each feed's copy again.
- The route's pill takes the feed's color and text color. Some feeds have none: the UK feed has
  no color for London's Underground, DLR, trams or cable car. Those lines take TfL's own colors
  from a table keyed by agency name and line name (`LineColors`), which the remote settings can
  extend to other networks ([SPEC 8, Stops and boards](../../SPEC.md#stops-and-boards)). The
  agency is what matches, so a Central line in another city keeps the plain pill. A run's stop
  list and the planner's trips use the same table.

The sheet shows up to 24 rows, each with five more times and an expander. While it is open the
board is fetched again every 30 seconds. The loop waits while the app is in the background and
ends when you select something else.

### The Google fallback board

When Transitous has no board, a stop with a Google listing falls back to Google.
`WebStopDeparturesFetcher` loads the stop's place page (`?cid=`, `hl=en&gl=us`) and
`StopDeparturesParser` reads the board from the page's embedded state. It is fetched once,
because a refresh would be a page load.

The parser handles a station (line, direction, departures) and a busy bus stop (every departure
flat, each with its own route badge). The transit node is looked for at `place[62]`, which
calibration can move, and then by shape. Its parts are matched by shape, so one that moves costs
a single line.

A stop named for its corner can resolve to Google's "Intersection" entity, which has no board.
Vela then takes the nearest open transit listing within 250 m, because a junction's point sits
back from the stops on its approaches.

### Stops on the map

Stops are fetched from zoom 15 (`TRANSIT_STOPS_MIN_ZOOM`, which the remote settings can raise),
one icon per station with bays collapsed onto their parent. A station is drawn and named from 15,
about the size of a place icon. A bus stop is drawn from 16, smaller, and named from 17. The
fetch covers the view padded
by half on each side and repeats only when the view's center leaves the middle half of that box. A
request that is out is left to land before the next view is asked (`ViewFetch`, as for bike-share
stations below).

While the layer has stops, the basemap's own bus icons are filtered out so a stop cannot draw
twice at slightly different corners. Rail and airport icons stay on the basemap.

Further out, rail and subway stations come from the basemap tiles, from zoom 13 with their names
from 14. The basemap style's own transit layer looks for a class the tiles never use, so Vela
draws these stations in a layer of its own (issue #999). They are drawn above shops and
landmarks, so a station wins a crowded corner, and they give way to the stop layer's own stations
from zoom 15.

The icons hide during a drive and a route preview. Settings has a "Transit stops" switch with three under it, for bus
stops, subway and tram stops, and train stations (`TransitLayer.showsStop`). A tap goes to the
stop or the business beside it, whichever is nearer on screen.

### Bike-share stations

Transitous reads the GBFS feeds that bike-share operators publish, and its `rentals` call answers
every rental station in a box. Vela keeps the bike stations from that answer; car-share and
scooter stations come in it too. So do the parking spots of free-floating bike and scooter
operators, which publish them as stations: central Paris has thousands of them beside Vélib's 176
stations in the same box. Vela tells an operator's spots from stations by two things the data
says, with no list of brands. Spots are packed close: more than half of each free-floating
operator's spots in ten city centers had another within 80 m, against at most 40% of any station
system's stations. And some operators' feeds say outright that a bike may be left anywhere, which
is looked up once per operator. A "station" with more bikes than any station holds is a whole
service area. An operator that gets past both rules can be dropped by name from the remote
settings (`bikeShareSkip`). The layer is off by default because it is a request of its own, once a minute while
it is on.

The same stations are often on the map already, without counts: OpenStreetMap maps many of
them as bike rental points, the places bake takes the named ones, and Google lists some. Within
40 m of a drawn station those copies step aside, so a station shows once, with its counts.

The fetch follows the stops' rules: from zoom 15, the view padded by half on each side, again only
when the view leaves that box. On top of that the box around the view is asked again every 60 s
while the app is on screen, and not at all during a drive, on a constrained link (satellite, or a
network that says it is bandwidth-limited) or offline. A request that is out is left to land,
and only then is a view it no longer covers asked for: while the map follows a moving fix the
view comes once a second, sooner than a busy city answers, and a request canceled for each new
view never landed. One out longer than 15 s is given up for the next view, since a socket read
that never returns outlives a cancel. A reply draws at most 500 stations, nearest the center of
the box. In central Lyon
one answer at zoom 15 on a phone is 13.7 KB, with 58 bike stations among 218 rental stations.
The box asks for the station systems' stations only, named by a small lookup of the systems in
the area kept for ten minutes: central Paris is 176 stations in 9.2 KB that way, against 4,251 in
241 KB with every operator's. A system not seen before has its stations asked for once, which
is how the rules above learn whether it is one.

A merged station shows the name most of its station stops carry, the shortest on a tie, and a
name a feed writes in capitals shows in title case.

Free docks need care. A feed with several bike models can give one free-dock count and have it
repeated under each model, so the station's count is the largest of them, not their sum. Where a
feed gives no dock count (Lyon's does not), the sheet shows bikes only.

A tapped station opens a light sheet with its counts and when they were fetched. The minute
refresh updates an open sheet while its station is in the fetched box. The counts are never
saved with a place. [SPEC 8, Bike-share stations](../../SPEC.md#bike-share-stations) has the
rules.

### Merging stops

A US stop at an intersection is usually two stops, one per curb. GTFS gives both the same name
and no direction, so unmerged they draw as two overlapping badges with half the departures each.

`Transitous.stopIcons` is the one rule for what is one icon, used by the map and by every board.
Stops are one icon when they share a parent station, sit within 3 m of each other (`COLOCATED_M`)
whatever their names, or share a name within 160 m (`PAIR_MERGE_M`). Names are compared by
`stopKey`, which ignores case, ordinals, abbreviations and the order of the cross streets. One
corner can appear in several feeds: around Bryant Park in New York this took 78 icons down to 55.

A big station often comes from several feeds that share no ids. London's national rail feed has
Highbury & Islington with the Overground and Great Northern, and the bus open data feed has the
Underground station, with the Victoria line, 77 m away under another name. Two stations whose
names agree without the station words (`stationKey`) are one badge within 160 m
(`STATION_MERGE_M`). The key also drops "DLR", "line" and apostrophes, and a closing parenthesis
with no line in it, so "Stratford (London)", "Stratford DLR Station" and "Stratford Underground
Station" are one badge, and it reads "Hbf" as "Hauptbahnhof" for Vienna. Keys match whole:
"Shepherd's Bush" and "Shepherd's Bush Market" are two keys. The 160 m reaches Stratford's
farthest DLR platform (145 m from the national rail stop) and stays under the 168 m between
Hammersmith's two stations, which also differ by the lines in their names. New York's subway and
PATH stations "World Trade Center", 182 m apart, stay two badges, as Google Maps draws them, and
so do São Paulo's metro and regional railway stops named "Luz", 191 m apart in one feed.

Many stop ids carry a station code that other feeds use too. The UIC number, two digits for the
country and five for the station, is in the ids of the European railways, each written its own
way: München Hbf's 8020347 is `1:008020347` in the Hungarian feed, `8020347` in the Swiss one and
`800020347` in Trenitalia's. German and Austrian feeds share DHIDs (`de:09162:100`), and SNCF's
regional feed writes the UIC number with a check digit after "OCE". `stationCodes` reads them all
the same way, and two stations of different feeds within 300 m that carry one code are one badge
(`CODE_MERGE_M`), whatever their names. Codes are read before any name test. So Sweden's
"Köpenhamn H" joins the Danish feed's "København H", and the Hungarian feed's "Praha hl. n.",
184 m from the other feeds' stops, joins Prague's main station. A code never keeps two stops
apart: one station can carry several (München Hbf is also 8000261, its wing 8069685), and DELFI
numbers foreign stations its own way. Amtrak's three-letter codes and Renfe's station numbers
appear in no other feed's ids, so they join nothing.

Some feeds list a station's platforms as stops named for their direction, with no parent.
Toronto's subway has "King Station - Northbound Platform" and "King Station - Southbound
Platform" 137 m apart, and San Francisco's Central Subway "Union Square/Market St Station
Northbound" and "Southbound". The key drops the platform suffix and the direction words, so each
is one badge, and the badge shows the station's name without them ("King Station"). It also
drops a German track suffix ("München Hbf Gl.5-10") and reads Prague's "hl. n." and "nádr." as
"hlavní nádraží" and "nádraží", and 臺 as 台 (Taipei's railway and high speed rail write the
same name two ways).

Equal keys miss the rest of London's terminals. The national rail feed calls them "London
Liverpool Street", "London Paddington", "London Victoria"; the bus open data feed calls the
Underground stations under them "Liverpool Street Underground Station" and so on. BODS writes
"Shepherd's Bush (Central) Underground Station" where national rail writes "Shepherds Bush", and
national rail writes "Bond Street (Elizabeth line)". So stations of two different feeds within
160 m also join when their names nest: the station words and a parenthesis or bracket at the end
go, and the shorter name's words must all be in the longer one, with at least one of them more
than a generic word like "Central", "Hauptbahnhof" or "St". A longer name that adds only a street
type does not nest: Chicago's Metra terminal "LaSalle Street" and the CTA's Blue Line station
"LaSalle", 100 m apart, are two stations named for one street. Each stop id starts with its feed's
tag ("gb-national-rail_", "gb-dft-bods_"), which is how the feeds are told apart. Pairs are taken
nearest first, and two groups never join when both already hold a station of the same feed. So
the test brings a group at most one station of each other feed, and a third feed's "Hammersmith"
could join one of Hammersmith's two stations but never both. The dial `stationNameMatch` turns
the nesting test off.

Station words come in other languages too. The test drops "estació", "estación" and "estação",
so Barcelona's metro "Sants Estació" joins Renfe's "Barcelona-Sants" 53 m away, and a leading
"Gare du" or "Gare de", so Brussels' metro "Gare du Midi" joins "Bruxelles-Midi" 130 m away and
Paris's "Gare de l'Est" joins "Paris Est". It reads "MUENCHEN" as "München" and "Koebenhavn" as
"København", "Centralstation" and a closing "C" as "Central" ("Stockholm C", "Stockholm
Centralstation"). A name that joins two places with "/", "&", "@" or "at" takes no nesting link:
it is a street stop at a corner. Melbourne's tram stops are named that way ("Flinders Street
Station/Swanston St #13"), and without the rule the nearest of the four took the railway
station's badge and its trams went onto the station's board.

Amtrak and VIA Rail name a stop for its city: "Boston" at South Station, "Philadelphia" at 30th
Street, "Los Angeles" and "Toronto" at the two Union Stations. SNCF calls München Hbf "Munich".
No name test can join these, since the names share nothing. A group of stops where only long
distance, high speed or night trains call (`intercityOnly`) therefore joins the nearest station of
another feed within 200 m, as long as no station of another feed there shares a word of its name.
The word test keeps "London Kings Cross" off the Underground's "King's Cross St. Pancras" 27 m
away, two stations whose names share "Kings Cross". The nearest stations were 12 m away at South
Station, 29 m at Toronto, 101 m at North Station, 129 m at 30th Street and 187 m at Los Angeles.
The joined badge is named for the station, since a name like "Philadelphia" that shares nothing
with the local stops' names does not count. The dial `stationNameMatch` turns this link off with
the nesting test.

Inside one feed only equal keys join, because a feed's parent stations do not always mark its
stations apart: the MTA lists each line group of a complex (Canal St's 6, J/Z, N/Q and R/W) as
its own parent under one name, and those must stay one badge. Around 34 big stations in seven
cities (December 2026) the nesting test made 59 icons into 28 and split none. It joined Liverpool
Street (50 m), Paddington (59 m), Victoria (135 m), Shepherd's Bush (87 m), Bond Street's
Elizabeth line (54 m), St Pancras in three feeds, Paris Gare du Nord in eight, Embarcadero's BART
and Muni Metro, and Tokyo stations listed by JR and again with their romanized names. It leaves
apart "King's Cross St. Pancras" and "London Kings Cross", 27 m apart, whose names do not nest
(the Underground station serves both terminals), Paddington's Hammersmith & City platforms
290 m from the rest, and San Francisco's cable car stop at Powell, which both of its feeds list
beside the station.

The same check around 49 stations in 32 cities (December 2026) found every stop id tagged, no stop
without modes, and no station stop named for an exit: the stops named for one ("Admiralty - MTR
Exit B") are bus stops with icons of their own. Over both checks (83 boxes, December 2026), the
codes, the city link and the street-type test joined the stations Google Maps draws as one pin
(South Station, 30th Street, Toronto's Union Station) and split only LaSalle. What still shows one station twice is listed in SPEC
8 (Stops and boards) with the reason: a station wider than the links reach (São Paulo's Luz, MARC
at the District of Columbia's Union Station), a key that keeps the local word for station (Seoul's
"서울역", Taipei's "台北車站"), and a metro station a city feed calls only "Hauptbahnhof".

Bus stops never take the station links, and the same-name link never joins a bus stop to a metro
or rail stop, so a bus stop named for a station keeps its own icon, and
its board shows its own buses only. The service links London's "Highbury & Islington Station" bus
stops to the Underground station, so a reply for either carries both, and the filter keeps the
Victoria line off the bus stop's board. A station's board keeps everything the service links to
it, the buses beside it included.

A stop with no modes has nothing calling at it, as at an entrance. It is left out and links
nothing, so a station with several entrances cannot become several icons or chain two stations
together. Transitous's stop list returned no such stop in the London and Vienna replies checked
([SPEC 8, Stops and boards](../../SPEC.md#stops-and-boards)).

The merged board asks for every id, at most eight, and the headsigns put the two directions on
separate rows. The same-name link needs equal keys, so "NB Station" and "SB Station" stay two
icons unless one of the station links above joins them. Direction is never guessed from
geometry, because the feed has no bearings.

### Stations from OSM

The merging above works from what the feeds say, and feeds disagree: each names a station its
own way, places it a little differently and numbers it in its own scheme. Name and distance rules
leave some stations split (MARC at the District of Columbia's Union Station, New Jersey Transit
at Philadelphia's 30th Street), and one feed's stop named "St Pancras", which nests in both
names, folds St Pancras into the Underground's King's Cross St Pancras. OpenStreetMap has one
object per station, and those rarely change, so behind the `osmStations` dial (off by default)
the map groups stops by them.

The road features bake turns each catalog region's extract, which it downloads anyway, into a
small station table as well: every railway, metro, light rail and tram station with its names in
every language OSM has, the codes feeds put in their stop ids (UIC numbers, German and Austrian
DHIDs, British NaPTAN codes, Amtrak's and WMATA's station codes), and an outline made of the
station and the platforms of its stop area. Greater London's is 37 KB for 670 stations, and a
region whose table fails still gets its road features. A region's offline download brings its
table and removing the region removes it. Elsewhere the phone downloads the table of the region
it is looking at, the first time the stop icons need it.

Each station stop then looks for its OSM station: first by a code it shares, then by an outline
that holds it and a name that fits, then by name alone within 250 m, then by the outline or the
nearest station of its kind. Codes settle London, whose stops carry NaPTAN codes (84 percent of
its station stops joined by one), and the District of Columbia's Metro, whose platform ids carry WMATA's station
codes, as does a third of New York's, where OSM's `railway:ref` holds the MTA's stop ids.
Elsewhere most stops join by an outline that holds them and a name that fits: 93 percent in
München, 90 percent in Prague.
Bus stops never join a station, and tram or cable car stops named for a street corner join only
a stop OSM names the same way, so the cable car turntable at Powell Street keeps its own icon.
A tram stop named for the station it stands at keeps its own icon as well: Berlin's at
Alexanderplatz, Prague's at Muzeum and Florenc. OSM's tram stop never joins the station, and no
name, code or distance the feeds give a tram stop puts it in the station's icon. Only trams a
feed lists under the station's own parent stay in it (Berlin Hauptbahnhof's), because that
parent's board carries them.

Stations whose names say they are one place are one icon: "Liverpool Street", "Liverpool
Street" (the Elizabeth line's) and "London Liverpool Street"; München's U-Bahn "Hauptbahnhof"
and "München Hauptbahnhof". The test is that one name's words end the other's, which a city's
name before a station's passes and "London Waterloo East" or "Stratford International" do not.
Two subway stations under one name join only when they touch, because New York gives stations
of different lines one name (Canal Street of the 1 and of the A, C and E). A feed's own parent
stations still join what OSM maps apart, so Times Sq-42 St stays one icon.
Only a station and its stop areas group stops. OSM's stop area groups, which tie several stations
together, are not used: in London they join stations that keep names of their own (Bank and
Monument; King's Cross, St Pancras and the Underground's King's Cross St Pancras). The icon
carries OSM's name and stands at OSM's station. A stop no station takes, or any stop where
no table has been downloaded, is merged by the rules above, and those rules can never put two
OSM stations in one icon.

Over the boxes the merging checks use, the tables for nine regions joined München Hbf, Prague's
main station, 30th Street and the District of Columbia's Union Station, kept New York's World
Trade Center as two, gave 12 tram stops named for their station icons of their own, and changed
little else
([SPEC 8, Stations from OSM](../../SPEC.md#stations-from-osm) has the list). What OSM gets wrong
goes in a small override file the bake reads (`tools/osm-stations-overrides.tsv`), after fixing
the map itself where that is possible.

### The stop list of a run

Each Transitous departure carries its run's id. Tapping Stops fetches that run (`/api/v1/trip`):
every stop it calls at, with realtime and timetable times and canceled flags.
`Transitous.buildTripStep` boards the timeline at the stop nearest the one you tapped and puts
the stops already called at above it. A tap at the terminus boards at the origin, since no ride
is left.

Some agencies publish one trip for a whole day of laps (one Davis Unitrans trip in September 2026
had 589 stops). Every stop within 30 m (`LAP_SAME_STOP_M`) of the nearest counts as a pass, and
the timeline shows the one lap whose pass is nearest in time to the tapped departure.

Google's boards carry no run ids. For those, and when the trip request fails, Vela geocodes the
headsign near the stop, asks for transit directions there, and takes the ride on the tapped line
that boards nearest (`BoardRide.pick`). The label must equal the line's name or its first token,
so "1" does not match "10". With no ride on that line, or no label on the board, there is no list:
another line's stops under the tapped line's name would be wrong. This list has no earlier stops
and no canceled flags.

The list is a page that fills the screen. The map's own buttons and the Street View preview are
drawn under it, and a map link opened while it is up closes it. While it covers the map, nothing
is written to the map under it; it comes back as the page slides away
([chapter 11](11-drive-chrome.md#a-parked-drive-draws-nothing)).

### Transit directions

`MapViewModel.transitTrips` asks Google first, and the planner (`Transitous.plan`) when Google is
off, returns nothing, or returns walking only. Google's feed misses lines that the open feeds
carry: for a trip from a village on the edge of Niš, Google answers a 50 minute walk and the planner
answers three suburban lines at 20 minutes each. After a walk-only answer the planner's trips that ride
something are listed first and Google's walk last; with none, Google's walk stands alone.

Google serves transit itineraries only to a real browser engine. A plain HTTP request in transit
mode gets a driving route back, measured from OkHttp and curl. `WebDirectionsFetcher` loads the
desktop directions page logged out and reads the payload from the page's embedded state, taking
the longest candidate because a short stub sits beside it. The payload is read up to 6,000,000
characters, since a long intercity trip in Japanese passes 1.5 MB. A payload cut there does not
parse, and the planner's trips show instead.

```
https://www.google.com/maps/dir/<origin>/<destination>/data=!4m2!4m1!3e3?hl=<language>&gl=us
```

The address is the calibration field `transitPageUrl`.

- The page is asked for in the app's language, so names read as a local rider expects. The
  tuning dial `transitAppLanguage` at 0 returns every phone to English.
- Options go in one group before `!3e3`, in order: `!4e2` fewer transfers or `!4e3` less walking,
  `!5e{k}` per preferred vehicle (0 bus, 1 subway, 2 train, 3 tram), then the time block ending
  in `!8j<seconds>`. The `!4m` wrappers count their contents. Given a wrong count, Google answers
  for "now" with no error.
- `!8j` is the local wall-clock time written as if it were UTC, so the phone's zone offset is
  added. The true Unix time shifts every schedule by that offset.

`TransitParser` reads the payload:

- A time is a tuple of the epoch, the zone's name, the clock text and Google's UTC offset. It is
  shown at that offset, and at the zone's rules only when the tuple has none: a phone without
  time zone updates keeps a zone's old rules, so in a region that changed its daylight time every
  time read an hour off. The clock text changes with the page language and is only the fallback.
- A trip on a line that runs at a headway shows "Every 10 min" on its card, read from the trip's
  own field and shown for 1 minute to 3 hours. A Google fallback board shows the same on its rows.
- A line is its text pill, or the file name of an operator's icon when there is no pill
  (`us-ny-mta/2.png` is the 2). An operator's path has a slash. A bare file name such as
  `bus2.png` is the vehicle icon.
- A pill can have no color. The trip summary lists some lines that way, and the trip card then
  draws them in the colors their ride leg gives.
- A pill keeps the agency's own color. A color that would melt into the sheet behind it, such
  as a white line on the light sheet or the black Northern line on the dark one, gets a thin
  gray outline (`BadgeContrast`).
- The vehicle type comes from icon file names only, because a stop name can contain "bus". Where
  a leg has only an operator icon, as in Japan, its path decides: JR and the lettered lines are
  trains, a `metro` or `subway` operator is a subway.
- Interchangeable lines on one direct ride (S1, S11, S12) are one badge with each line in its own
  color, so the trip does not read as two transfers. The reply marks them: entry 10 between two
  lines means "or", entry 9 means a change. Where the choice is between kinds of train, a regional
  train or the S-Bahn, each kind has its own mark and badge. The mark is the network's own sign
  (the S-Bahn's S, the Underground's roundel, New York's line bullets), loaded from the address in
  the reply, and Vela's glyph for a vehicle without one. A folded card keeps to one row and leaves
  out the lines that do not fit, the way Google Maps does. The opened card lists all of them.

A walk leg's steps come from the walk router when the leg is opened.

The planner's trips take the same form. They lack a fare, service alerts and walk distances. The
vehicle chips become its `transitModes`, and `TransitOrder.byPreference` sorts its answers
because it has no route preference.

With a D-pad, an open trip card's Start button and each of its steps take focus in turn, and an
open stop list or walk is read one line at a time, scrolling along.

### Bike-share trips

With the "Bike share" chip on the Bike tab and a trip that leaves now, `BikeShareTripSearch` runs
beside the bike routes. It never runs for a later time, and the sheet says bike share is only for
leaving now: the planner picks stations by their bikes and docks as of the request. A trip with
stops gets none either, and the sheet says bike share does not take stops yet: the planner's
`via` takes transit stop ids and no coordinate. Flipping the chip or changing the time asks for
the bike-share trips again and leaves the bike routes alone. The trips sit in
`BikeShareTripsShown`, a holder the sheet and the map read, since MapScreen takes no new
parameter.

1. `Transitous.bikeShareGroups` asks which systems run around the trip. A system counts when it
   rents bicycles and the station rules have not found it publishing parking spots; one not seen
   before has its stations asked for once first. With none, nothing more is asked.
2. `Transitous.planBikeShare` asks the planner for trips with `RENTAL` before, after or instead
   of transit, on those systems only. Without that list it also rides free-floating bikes: central
   Paris came back with Lime, Voi and Dott bikes ahead of its one Vélib' ride. This is a request
   of its own because with `RENTAL` as a direct mode the planner drops the transit trips slower
   than the fastest bike ride.
3. A rental leg becomes a ride on the system's line, from the pickup station to the return
   station. A trip with any other rental leg is dropped, and so is one leaving more than 30
   minutes after the search, since its bikes and docks are counted now. A later run of the same
   trip counts once. Times read the clock of the trip's places. The planner gives a bike-only
   trip's places no time zone, so it takes the zone of any other place in the reply and reads
   the same local clock as the trips beside it.
4. Once the trips are on screen, their stations' free bikes and docks are asked for, one small
   box per group of stations, for those systems only. The plan names its stations without an id,
   so each is found by name, or by position within 30 m. A trip shows the free bikes at its
   pickup, and its bike leg the free docks at its return where the feed gives them: amber at two
   or fewer, red at none. A constrained link skips this step.

The planner itself takes a bike only from a station with one, and returns it only where a dock
is free, when the feed says so. Most feeds on the public instance give no dock counts, and there
any station that takes returns will do.
[SPEC 8, Bike share in directions](../../SPEC.md#bike-share-in-directions) has the rules.

### The trip on the map

The map always has one trip of the list on it. `TransitOrder.pick` takes the first trip that
rides something when the answer arrives, or the first trip when all of them are walks, and
opening another card moves the pick there.

The picked trip draws its rides in the agency's color (blue when there is none), its stops as
ringed white dots and its walks as dotted gray links, under the map labels. A bike-share ride
draws along its own path, teal when its system gives no color, with dots at its two stations.
Each ride has its line's badge at its middle. The stops where you get on, change and get off are
named at every zoom, and the stops a train passes join them from zoom 12, a bus's from zoom 14.
Everything else steps aside while a trip is drawn, in the chooser and during its guidance: places,
other stops, signals, cameras and the highlighted lines of other routes.
The camera frames the picked trip's legs, and the trip's own ends while the list loads. In
landscape the frame sits beside the side panel, not under it.

The planner's trips carry their own paths. Google's have stops and no track, so a ride first
draws as straight lines through its stops. `MapViewModel.shapeTransitLegs` then looks up each
ride's path, for at most 5 rides (`TRANSIT_SHAPE_MAX_LEGS`), never offline or on a constrained
link:

1. `Transitous.legShape` asks the planner for a trip between the two stops and takes the path of
   a ride whose ends are within 300 m of them (`LEG_SHAPE_STOP_M`). A path that is only the stops
   again adds nothing and is skipped, and so is one more than 4 times the straight line plus
   500 m, which is some other way round.
2. A bus with no path gets the road route through its stops (`busRoadPath`), at most 20 of them
   spread evenly with both ends kept, refused when it is more than 1.8 times the stops'
   straight-line chain plus 300 m, which is what a stop placed across a barrier produces.
3. Rail with no published path keeps its straight lines.

Walks are looked up first, before the rides: at most 4 (`TRANSIT_WALK_SHAPE_MAX_LEGS`) of 40 m or
more, each the open router's foot route between the walk's two ends. The router starts on the
nearest path, so the drawn line runs from the leg's own end (the trip's start, or the stop) to the
router's line and back out at the other end. A walk the router has no route for keeps its straight
line.

`TransitShapes` holds the paths by step object, because swapping in a copied itinerary would
collapse its row.

### Rail lines in their own colors

With "Highlight transit lines" on (off by default), the basemap's rail data is drawn as a plain
two-color highlight. Colored lines from `Transitous.linesInBox` replace the plain highlight
for each kind as they load. The map begins fetching rail lines at zoom 7.4 and adds subway
and tram lines at 9.2. Subway line names appear from 12.8. Two switches pick trains, or
subway and tram. The lines hide while a driving, walking or cycling route is on screen.

The service sends a piece of line for each pair of stops on each run pattern, and some patterns'
pieces run on to the end of the line and jump back in a straight line. The phone keeps one piece
per line and stop pair, cuts a piece far longer than the way between its stops down to the track
between them (a metro piece with no such track is drawn straight from stop to stop, a train's is
left out), and drops the points where a piece doubles back on itself. Each rule has a dial that
turns it off. The request grid, the rules' thresholds, and which stretches of a reply are drawn
are in [SPEC 8, Lines on the map](../../SPEC.md#lines-on-the-map).

The phone clips each shape to its cell with a margin. Across the visible cells it combines
parallel tracks and joins adjacent stretches before smoothing them. The overview shows a
shared track once. Zoom in and subway and suburban lines sharing it draw side by side.
Trams use one color per stretch, with a single network color in Berlin and Munich.

The colored lines of every map cell you have looked at are kept on the phone
(`TransitLineCache`). A view seen before draws from there before any request goes out, which
is also what shows with no connection or on a constrained link. A kept cell is fetched again
once it is a week old, or once those rules' dials have changed. The first look at a new area
still waits for the service: over upper Manhattan on a Pixel 4a, 6.5 s for four cells, against
41 ms for six cells read back after a restart in airplane mode.

### Guidance

`TransitNavSheet` takes the bottom half of the screen, with the trip drawn above it and the
camera on the current leg. Each leg is spoken as it begins. Next and Back step by hand, at
the bottom of the sheet on every card. The current leg and the legs after it scroll between the
header and those two buttons, which keep their full height when a leg's walk steps or stops are
open. A leg left open closes on Next.

A leg advances by itself when you reach its end. It must first arm by being more than 90 m from
that end (`TRANSIT_ARM_M`), then advances within 40 m (`TRANSIT_ARRIVE_M`). Arming keeps a
transfer hub, where two leg ends are close together, from running through several legs at once.
Unlike a drive ([chapter 4](04-navigation.md)) there is no off-route detection and no rerouting.

Guidance runs a foreground service of its own, `TransitGuideService` (issue #880), so it keeps
its fixes and its voice with the screen off. Its notification, on the drive's silent channel,
carries the leg in hand: a ride as "Take 42A towards ..." over "Get off at ... · 4 stops left",
a walk as "Walk 9 min" over the stop it leads to, with an End button. The stops left are counted
from the stop nearest the phone along the leg's stop list (`TransitProgress.stopsLeft`). At the
stop before the rider's (or within `ALERT_M`, 600 m, of it when the leg has no stop list) a
heads-up says "Get off at the next stop" once per leg and the voice says it too
(`TransitProgress.nextIsYours`). On arrival the ongoing card gives way to a dismissable "You have
arrived", which Done in the app clears. The view model writes the card (`TransitGuide.notice`).
A start the system refuses leaves guidance working in the app, without the notification.

A bike-share leg is spoken by its two stations, where to take a bike and where to return it, and
advances at the return station. Its length opens to cycling steps from the bike router, the way a
walk leg opens to walking steps. Its counts are the ones fetched with the trip and are not asked
again on the way. Its notification names the same two stations, with no "next stop" heads-up.

### Offline copies

- `TransitStopCache` keeps the stops of the 24 most recent areas (`MAX_AREAS`), overwritten by
  each successful fetch. Offline, the layer reads the area under the view, merged stops included.
  An area never visited shows the basemap's icons.
- `TransitBoardCache` keeps the 48 most recent Transitous boards (`MAX_ENTRIES`). Offline, a tap
  within 40 m (`NEAR_M`) of one shows it with the time it was seen. A live board replaces it.

## Limits

- Offline boards exist only for stops whose Transitous board you opened online, and their times
  are old. A timetable bake per region is an open roadmap item, estimated at tens of megabytes
  for a mid-size state, with no realtime.
- Transit directions need a connection. There is no on-phone transit router.
- The planner's times are the timetable plus current lateness, without Google's traffic history.
- The plain-request downgrade was measured before Google requests moved to Cronet. Nobody has
  tried the transit request over Cronet with the page's own headers
  ([chapter 7](07-talking-to-google.md)), so the page load is the only path.
- Google's boards do not refresh, count down from the timetable time, and are always fetched in
  English because the parser finds departures by their 12-hour clock text.
- Rail with no published path draws straight between stops.
- The stop list built from directions fails when the headsign does not geocode, the board line
  has no label, or Google proposes no ride on the tapped line. The sheet then says "Route details
  unavailable".
- Transitous's Korean feed gives Seoul's bus stops the mode TRAM, so they draw and group as tram
  stops. That is for the feed to fix.
- The transit time on the mode chip, fetched in the background from another mode, ignores
  preferred vehicles and the route preference.
- Guidance does not re-plan after a missed connection.
- A scheduled trip is sent to Google in the phone's time zone, which is wrong for a trip planned
  in another zone.
- The colored-lines endpoint is experimental upstream. A changed reply reads as no lines.
- The colored lines on the map name no agency, so a line its feed leaves uncolored (London's
  Underground) draws in the plain subway color there, while its board pill has TfL's color.
- Bike-share trips are only for leaving now and for a trip with no stops. Bike-share stations
  and trips cover only the systems Transitous carries, and need a connection.
