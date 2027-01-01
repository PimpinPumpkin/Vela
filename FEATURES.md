# Vela - features

What Vela Maps does today, one line per feature. How each one works is in [SPEC.md](SPEC.md) and
[docs/book/](docs/book/README.md).

## The map

- An open vector map from OpenStreetMap with buildings, house numbers, borders, highway shields and
  exit numbers.
- Roads draw at Google's widths: lines when zoomed out, near their real width from street zoom,
  with main roads wider than residential streets.
- "Place icons on the map" draws businesses and landmarks from Vela data (open data, the default),
  Google, or Both. Without Google it draws Vela data and keeps the pick for when Google is back.
- Vela data shows a business listed at several points once, and leaves out a business that only
  one bulk data supplier lists and no second source confirms.
- "Show places", "Parks, schools and civic places", "Transit stops" and "Place icon size" control
  what is drawn.
- "Place names" (Default, More, Most) brings place names and icons in one or two zoom levels
  sooner.
- Tap a place, a house number or a building to open it. Long-press to drop a pin.
- A dropped pin, a tapped house number or a building takes the street Google's own dropped-pin card
  names there. Without Google, the downloaded address packs or OpenStreetMap's Nominatim name it.
  A spot looked up in the last 30 days is named from the phone, offline too.
- Tilt the map for 3D buildings. "Tilt with two fingers" and "3D buildings" turn those off.
- Pinch and turn in one gesture. A small turn goes back to north when you let go.
- A pinch zooms at any speed. Tap, then touch again and drag to zoom with one finger: down zooms in.
  Both keep zooming after a quick flick, and a touch stops them.
- Map tiles a zoom has asked for finish downloading while it goes on, so the map is complete sooner
  when the fingers lift.
- A flick on the map throws it on and slows like a list. A pinch thrown while moving pans and zooms as one.
  "Smooth zoom" off goes back to the older gestures.
- The map moves at an even rate under your fingers, and the phone speeds up for it at once.
- "Keep north up" stops the map turning: no two-finger rotation, and the map stays north-up while
  you drive, with or without a route, on the phone and in Android Auto.
- A layers button opens a panel of picture tiles: the map type (the Vela, Bright, Positron, Fiord
  and Black looks, or satellite), the map details (traffic, transit lines, terrain, 3D buildings)
  and where the place icons come from, the chosen ones ringed, with the Google-free switch under
  them. "Show layers button" hides it. It and the compass sit under the category chips, and move
  up under the search bar when the chips go. The live traffic overlay shows while browsing; during
  a drive the route line carries the traffic and the overlay is hidden.
- Live traffic is drawn as lines on the map's own roads. They thin and widen smoothly as you zoom,
  smaller streets fade in, and closures, crashes and roadwork have signs.
- Satellite view is Esri World Imagery, with its capture year in the credit. Where Esri's imagery
  stops short, as it often does at zoom 17 to 19 outside towns, Google's imagery takes over as
  you zoom in; with Google off, Esri's last level is enlarged instead.
- "Highlight transit lines" draws subway, tram and train lines in their own colors. Lines for
  places you have looked at are kept on the phone, so they show at once and with no signal.
- "Bike share" in Layers shows bike-share stations with their free bikes from street zoom. Tap
  one for its free docks. The counts come from Transitous and refresh every minute.
- Traffic lights, stop signs, railway crossings and speed humps show at close zoom.
- "House numbers" sets how far out numbers show. "Fill missing buildings" draws buildings the map
  lacks.
- A blue dot with a heading cone, or a wide circle when the fix is approximate.
- When the phone runs warm during a drive, the map draws at 30 frames a second to leave room for
  the voice.
- Driving with no route, the map turns heading-up and shows your speed and the limit. "Turn the
  map as you drive" off keeps it north-up, and two-finger rotation still works. The dot sits on
  the road you are driving, not beside it where a weak GPS puts it.
- Driving mode: the map alone in the drive's layout with no route, with the speed badge, the
  voice button, a locate button and the search bar, for a mounted phone or tablet, and the
  speeding, speed camera and plate camera alerts running on the road ahead. From the map's layers
  panel, or "Where the map opens" so Vela starts in it.
- Names in the app language where the data has them, or romanized. "Names on the map" can show
  the local script instead where there is no English name, local names only, or local and
  English together.
- A compass, a scale bar and a locate button. "Prefer buttons over swipes" adds zoom buttons.
- The map is complete on the first frame when Vela opens: it shows how it looked there last time
  until the live map is drawn.
- "Where the map opens" starts the map where you are, where you left it, at Home or on a view
  you pick.

## Places

- A place page with name, category, rating, review count, price level, address, phone, website and
  distance. A long press on the address, phone, website, coordinates or hours copies it.
- Open or closed status, the week's hours, holiday hours, and department hours in a large store.
- Tabs for Overview, Reviews, Photos, Menu, Updates (the owner's posts) and About (description and
  attributes).
- Reviews with reviewers' photos, a star breakdown, sorting and search. "Read all reviews" opens
  Google's full page.
- Photos in a grid by category with a full-screen viewer, and popular times by day and hour.
- Buttons for Directions, Start, Call, Website, Save and Share, plus Order or Reserve where offered.
- Share sends a Google Maps link, a geo: pin, coordinates or the address, or opens another map app.
- A Google Maps directions link opens as the trip it describes, with its start, its stops, the
  points you dragged the route through and its travel mode. Paste one from a desktop browser into
  the search box, or tap it in any app. Every place shows at once while it is looked up, and the
  route comes once; a place that cannot be found is named on the card.
- "People also search for" and "Also at this location" rows open related places. An address
  found by search lists the businesses Google has at it under "At this place", and a saved pin or
  address reopens as itself with the businesses at that spot under the same heading.
- A tapped map place opens at once with open data and names its source while Google's listing loads.
- A business that hides its address shows its phone, site and reviews with no pin and no
  Directions, as on Google's page.
- Closed places are marked permanently or temporarily closed. Gas stations show their fuel price:
  Google's in the US, the UK government's Fuel Finder prices (E10 and diesel) in the UK and
  Northern Ireland, in any app language and with Google on or off. The place page says how old a
  UK station's last report is.
- Street View in the app: look around, walk between panoramas, view older captures. A window
  above the place card shows the view, or a 360° button to open it when there is no picture.
- "Show reviews" and "Load photos" turn those off. "Load reviews only when I tap" and "Load photos
  only when I tap" defer them.
- "Wait for popular times" and "Load all photos and reviews" trade more Google requests for fuller
  pages.
- "Hide adult categories" drops bars, clubs and casinos. "Hide website & external links" removes
  outside links.

## Search

- Search by name, category or address, biased to the area in view.
- An address can be typed with the number first or last, with or without a word like Street, and
  Serbian in Latin or Cyrillic letters.
- A name keeps Google's order of results, while kinds of places and chains list nearest first, a
  chain's own branches ahead of the other places Google adds.
  "Pizza near Sacramento" and "pizza sacramento" search Sacramento, and a city, a country, a
  postal code or an address shows alone, as on Google's site.
- Coordinates typed or pasted in the search box drop a pin, with a comma or a space between the
  two numbers.
- Suggestions as you type, your own recent and saved places first. A row's arrow fills the box.
  They look around where you are, or around the map when you drag it to another area.
  A typed house address suggests the house near the map first, even where Google's autocomplete
  lists only houses of that number in other towns. A chain's branches come nearest first, ahead of
  the far ones Google adds from around your internet address (a VPN, a far carrier gateway).
- Results as pins and cards with rating, distance from you (wherever the map is), open status,
  photos and action buttons. A card's Share sends the name, the address and a Google Maps link as
  text.
- "Open now" asks Google for the places open now, so a late search finds what is still open. When
  Google's answer is short, it asks again around the view, and "Search this area" keeps Open now.
- "Open now on by default" starts a search for a kind of place, like coffee or pizza, with Open now
  on. Names and addresses show every result.
- "Include places opening soon" makes Open now also keep places that open in the next 30 minutes.
- Filters for Open now, rating, price and Wheelchair accessible. Sort by relevance, rating or
  distance.
- The first results show while the rest are still loading.
- "Search this area" after a pan, and "More results" at the end of the list.
- Closing a result returns the map to where the results were. Tapping a result's pin keeps your
  zoom and moves the map only if the pin would be hidden, as in Google Maps. "Zoom in on a tapped
  result" zooms in instead.
- A name search lists the chain's other branches. "Find other locations automatically" turns that
  off. The map frames the results near the area searched; branches in other cities stay in the
  list.
- "Category shortcuts" such as restaurants, gas and EV charging, as a row, one button, or hidden.
- "Quick search buttons" picks which shortcuts show and in what order, on the map, on a route and
  in the car. A More chip at the end of the row opens every one, the switched-off ones included.
- Commands, typed or spoken, such as "take me home", "nearest pharmacy" and "what's my ETA".
- Voice search on the phone with five recognition engines (Whisper tiny, base and small, SenseVoice
  and Moonshine), or through a voice app. "Voice search
  mic" hides it.
- A spoken street name that was misheard is searched as the nearby street that sounds like it.
- "Search your contacts" suggests a contact's saved addresses. Off by default.
- With a route planned or a drive running, search looks along the route. Swipe the list down
  to compare the pins on the map. The arrow brings the list back.
- During a drive each pin shows the minutes a stop adds. Tapping one draws the way through it
  and shows the new arrival time. Only "Add stop" changes the drive.
- On a long route that search covers the road ahead, about 200 km of it.
- A brand or chain typed by name in that search ("Shell") shows only places with that name.
- Each result of that search shows its road distance and the minutes it adds to the trip ("On the
  way" under half a minute), least detour first.
- Map links from other apps open in Vela. "Links from other apps" picks the place, directions or
  navigation. A Street View link opens straight into Street View.
- Offline, search covers downloaded regions. With Google off, it uses open data, and a city, a
  state or a country typed by name opens on its own, the whole of it in view, when it is far from
  the map.
- When Google refuses searches for a while, search says so and answers from open data.

## Routes

- Directions by car, foot, bike or transit, from where you are or any start you pick.
- A drive follows Google's route, which knows traffic and closures, with or without stops. Street
  names, lanes and exits come from open data. With Google off the route comes from open routers,
  and keeps off farm tracks.
- A route to a Google place ends at the place's entrance, as Google routes to it, instead of on
  the road nearest its pin. So do a resumed drive and a drive to a search result on the car
  screen. At an airport that can be far from the pin, and reroutes go to the same
  entrance.
- A turn on Google's route that OpenStreetMap bans, and both open routers refuse, is replaced by
  the legal way round when that costs under 1.5 km. A dearer one is kept with "This turn may not
  be allowed. Check the signs." on the turn card, and a reroute never sends you back to it.
- The route's line and time are on the map as soon as Google answers. Its turns follow about a
  second later.
- Up to four routes with time, distance and traffic. Tap one on the map to switch.
- "Google-style route picker" (the default) shows one route at a time. Off, a classic panel lists
  them all.
- Add stops by search, from your lists, on the map or by long-press, and drag to reorder. A stop added from the
  "Stops" sheet comes back to it, so you can drag it into place and add the next. A stop added
  during a drive goes where the road reaches it; open the sheet to move it.
- "Back to start" in the "Stops" sheet makes a round trip: through your stops and back to where
  you planned it.
- Avoid tolls, highways, ferries or cameras. Set Leave now, Depart at or Arrive by.
- When the fastest drive may use a toll road, the chooser also lists the same trip without tolls,
  each with its time and distance. "No-toll route option" turns it off.
- A route on Ontario's Highway 407 ETR shows a toll range for a car, from the kilometers driven and the
  road's published rates for the direction and the hour, with the camera charge when there is no
  transponder. A route over the A-25 or A-30 bridge in Quebec shows the toll for a car at the time
  it reaches the bridge, with the A-25's administration fee when there is no transponder. The rates
  are a file Vela downloads and a weekly job refreshes; a rate that is not refreshed lapses instead
  of showing an old price.
- "Warn before a route with tolls" (off by default): Start on a drive marked "May have tolls" or
  with a toll price asks first. "Avoid tolls this trip" plans the trip again without them and
  leaves the saved Avoid tolls choice alone; Continue starts the drive. A drive started from
  Android Auto does not ask.
- Walking uses the open foot router, its sidewalks named after their streets from the map, and a
  crossing between two sidewalks is no turn. The dots already walked or ridden past turn gray. A walk started a corner or two along says nothing of
  the corners behind. "Bike routes prefer bike lanes and quiet streets" is on by default.
- Ride a GPX track: open or share a `.gpx` file with Vela and the trip to its end follows the
  track with spoken turns, drawn solid with the whole track shown in purple and a green pin at
  its start. The voice says "Go to the start of the route", "Route started", "Left the route"
  and "Following the route". Leaving the track does not reroute; prompts resume where you
  rejoin it.
- A step list before you start. Tap a step to see it on the map.
- "Save this route" keeps a route and offers it as "Your route" for the same trip, named
  "<start> to <end>" when the trip was planned from a place. Opened again, it starts from that
  place.
- "Add to home screen" pins a trip as a shortcut. The share button sends the trip as text.
- A warning when the destination or a stop closes around your arrival.
- "Live traffic only when I tap" plans on the open router until you tap Show traffic.

## Navigation

- A turn banner with arrow, distance, road name, highway shields, exit numbers and lanes. Swipe it
  to look ahead. The road you turn onto is the card's largest line, readable at a glance. On
  screen the street word that closes a name is abbreviated as a sign does it ("Court St",
  "W Covell Blvd", "Supreme Court Dr"); the voice says it in full, and says highway numbers as
  drivers do ("I two eighty", "US one oh one").
- Short turn text where there is little room: Android Auto's turn card and next-step strip and the
  phone's "Then" tab say "Exit 72B toward CA 113 N". English for now.
- "Written directions on the turn card" (on by default): off, the turn card keeps its arrow,
  distance, shields and lanes, and the "Then" tab its arrow, for more map. The voice still speaks
  every turn.
- Pinching during a drive zooms the map about the arrow while it keeps following the car.
- A drive's map is plain: roads, parks and water, without the shading for shops, schools and pitches.
- The drive's map shows about a kilometer of road ahead in town and more on a fast road, and looks at
  the junction from above as you near a turn.
- With a large display size or large text the turn card stays within a third of the screen, the
  arrow stays clear of the bottom bar, and the map zooms out to keep the road ahead in view.
- "Zoom to the next turn" zooms the map out until the next turn sits just under the turn card,
  and back in as you near it. The map stays heading-up, and a turn off to the side is kept on
  screen. North-up it keeps the turn on screen whichever way it lies, and the arrow slides away
  from the turn so the map can stay closer. Off by default. On the car screen too, heading-up.
  "Zoom out as far as" sets how far out it may go: a town, a region or far. "Turn toward the
  next turn", off by default, turns the map toward a far turn off to the side instead.
- Spoken directions with street names and lanes. "Say street names" off shortens them.
- Two turns a block apart are said together: "Turn right onto Elm Street, then turn left onto Oak
  Avenue". When there is little time before the second turn, the street names are left out so
  the line is not cut off.
- On the freeway an exit is said as Google says it: two miles out after a long stretch, half a
  mile out, and once more just before it. A fork is said twice. A merge is said once.
- While another ramp leaves the freeway on the same side before your exit, the voice leaves out
  "use the right lane" and says it once that ramp is passed: until then that lane leads onto the
  other ramp.
- At a freeway fork or ramp the voice names the road it heads for ("Keep right toward US
  50 East"), and a fork or ramp that keeps you on your road says "Keep left to stay on I 80 West".
- A route that starts without some of its street names, because the naming services were slow,
  gets them during the drive, usually within 20 seconds.
- "How much the voice says": Everything, Brief (each turn once, no street name), or Highway exits
  only (quiet in town; speaks for exits, forks and turns taken at speed).
- A bottom bar with time left, distance and arrival time. Swipe it up for the step list. On a trip
  with stops the figures are for the next stop, named under them, with the whole trip on a line
  below. The notification and Android Auto show the next stop too.
- Drive options at the top of the step list, one row that opens on a tap and names what is set:
  avoid tolls, highways, ferries or cameras, which replans at once (for this drive, or saved with
  "Remember for next time"), the map look, satellite, traffic, the guidance volume, and a way into
  Settings > Navigation and back.
- The time left is green, amber or red by the traffic on the trip still ahead: amber when
  traffic adds more than 15% and at least 2 minutes, red more than 40% and at least 5 minutes, so
  a short trip a few seconds slow stays green, and a jam already behind you does not count. The route
  list grades its times and traffic words the same way.
- Off the route, or driving against it, Vela reroutes with a chime, a buzz and a banner. A walk
  reroutes only when you leave its line: walking it the other way is not a wrong turn. Start
  pressed away from the route plans again from where you are, quietly, and so does any reroute
  before you have been on the route; a drive started in a parking lot is not rerouted while it
  finds its way out to the street. A route planned where GPS could not reach, such as a parking
  garage, says nothing until the first good fix, and plans again from it when the car is not where
  the route starts.
- A reroute that could not use Google's route in time, or whose route loops off the road and
  back, switches to Google's route at the next traffic re-check, unless Google's route goes
  another way just ahead, where it waits until you are past. A swapped-in route does not say
  again what was just said.
- Guidance follows a position fused from the GPS fix and the speed and heading the GPS measures,
  so a reflection off a tall building at a red light does not reroute you, and the arrow keeps up
  through a turn (FreeFused). Turned off, guidance follows the raw GPS fix.
- On foot the dot moves with each step between GPS fixes and stops when you stop, from the
  accelerometer and the compass, with no extra permission. Wi-Fi and cell location fill in when
  the GPS is weak.
- "Record a location test" in Diagnostics saves every location fix, step and dot position for
  1, 5 or 15 minutes into a new trip, for sharing when the dot misbehaves.
- A faster route is offered when traffic changes. "Take faster routes automatically" accepts an
  unanswered offer.
- "Only when it saves at least" (Any, 3, 5 or 10 minutes) limits that to offers that save that
  much. A smaller one is not offered unless "Still offer smaller savings" is on.
- A prompt that goes away by itself (a faster route, a tapped stop, a heads-up) shows the time
  left as Google Maps does: a shade runs across the button that acts when it runs out, Switch on
  a faster route that will be taken, otherwise Dismiss.
- The route line is colored by congestion, and the colors ahead follow each traffic re-check
  during a drive. Near the car a jam stays until two re-checks in a row leave it out and eases a
  level at a time, so the line under you does not flicker. "Road behind you" keeps the driven
  part in gray.
- The route line curves through a turn the way a car does instead of folding at the corner.
- The route line is drawn down the middle of the map's roads, where Google's own line would sit a
  lane to one side.
- "Route line thickness" draws the route line Thick or Extra thick at every zoom, on the phone and
  the car screen.
- Your speed and the posted limit. The limit's sign is the "SPEED LIMIT" rectangle when the phone
  is set to the US, and the red ring elsewhere, in mph in the UK. "Show speed and speed limit"
  hides them. "Show upcoming speed limit changes" shows the next limit on your route and how far
  ahead it starts (looking 100 m to 1 km ahead), on the phone and the car screen.
- Timed limits follow the clock, such as 100 by day and 130 at night on Dutch motorways. Online
  only for now.
- "Road ahead bar" (off by default) is a strip with the traffic, lights, stop signs, crossings and
  cameras still ahead. Once on, it stays up for the whole drive; "Hide when nothing is ahead"
  hides it while the next 5 km have none of them. "Road ahead bar on the car screen" (off by
  default, under Settings > Android Auto) shows it on the car screen too, beside the car's cards,
  whatever the phone's switch says.
- Arrows on the route through the turns ahead while you drive, the way Google draws them, on the
  phone and the car screen; off under Navigation. They curve through a corner, and on the phone
  the part you have driven over disappears under the car. On a trip with stops they show the turns
  to the next stop; the next leg's appear when you reach it.
- "Current road name" goes above the bottom bar, under the arrow, inside the bar, or off. A
  freeway shows its number, with the compass direction when the signs give one ("I 80 E").
- Directions and the voice name an Interstate or a named freeway by its number ("Merge onto
  I 80"), as Google's do, and a numbered road through a town by its street.
- "Road numbers first" puts the number on every road that has one, on the road name, the car
  screen and the directions of the next route, instead of a dedication name no sign shows.
- Street-name callouts where cross streets meet your route, with your turn and exit highlighted.
  Your turn's callout shows the light or stop sign you turn at.
- The number of the road you are on, as a shield on the route line about every mile.
- Pause holds the drive with no rerouting, voice or offers, and the map follows you as it does
  with no route. "Pause button on the navigation bar" moves it.
- An overview button fits the rest of the route, and Re-center returns to the drive.
- The compass switches heading-up and north-up. "Start drives north-up" sets the default, and
  "Keep north up" holds every drive north-up.
- "Navigation icon" is an arrow, a car, a UFO, a pirate ship or a rubber duck, with "Arrow size" and
  "Arrow colors". Tapping the arrow while navigating changes it on the spot.
- "Vibrate on turns", "Keep screen on while navigating" and "Ask before ending navigation".
- A running drive shows over the lock screen, so the power button wakes the phone to the route.
  "Show the drive on the lock screen" turns that off.
- "Wake the screen before each turn" (on by default) lights a dark screen as each turn comes near
  during a drive, with the turn in large type on black; a tap or the power button brings back the
  map.
- A notification, a picture-in-picture mini map and, on Android 16, a live update carry the drive in
  the background. The mini map shows the same stretch of road ahead as the full screen. It does not
  open while a car screen shows Vela, and one already open
  shows the next turn in place of its map.
- "Turn card in the mini map" sets the mini map's layout.
- If the app is closed mid-drive, the next launch offers to resume. The resumed drive keeps its
  stops and records into the same trip.
- In a tunnel Vela keeps estimating your position.
- A stop is announced as it comes up ("then Davis Food Co-op will be on your right", "turn left into
  the parking lot" where the map shows one) and when you reach it, with a card naming it (also with
  the voice off) and a buzz when "Vibrate on turns" is on. A turn after a stop is said once you
  reach the stop, and until then the turn card, the notification and Android Auto show the stop. Arrival is announced with the trip's
  time and distance. Parking near the destination and walking off ends the drive as arrived.
- The turn off the street at the end of a trip reads "Turn left into the parking lot" when the
  map shows it entering the destination's lot.
- "Tap places while driving (experiment)" offers a tapped place as a stop, with the time it adds.
- During a drive the only places on the map are gas stations. "Simplify the map in turns" hides more
  while turning.
- "Lights and stop signs in directions" adds spoken landmarks near a turn: "at the light, turn
  right", "at the stop sign, turn left" (from further out "at the next stop sign"), and "go past
  this light, then turn left" when one light comes just before a turn with none of its own. On by
  default, in English, and "go past this light" in a few other languages. A turn into a parking
  lot names no stop sign. A walk says no lights or stop signs.
- Creek and river names show during a drive where your route does not cover them.

## Transit

- Trips with departure and arrival times, lines in agency colors, walks, a countdown and live
  delays.
- The best trip is picked and drawn on the map along its real track as soon as the list is in. Tap
  another to draw that one.
- When several lines make the same ride, each shows in its own color behind the sign of its
  network: the S-Bahn's S, the U-Bahn's U, the Underground's roundel, or the vehicle's icon.
- Tap a trip to open its route detail view: a vertical timeline with dotted walks, colored bars for
  each ride with its network badge, expandable stops along the bar, live departure times, alerts,
  fare and a Start button at the bottom.
- A trip on the map stands alone: its lines with their badges, the names of its stops and the place
  you are going to, with places, other stops and cameras out of the way.
- One menu for Leave now, Depart at, Arrive by and Last available, and one for preferred vehicles,
  fewer transfers or less walking. The sheet rests low, with the trip in sight on the map above it.
- A walk leg expands to turn-by-turn walking directions.
- Start a trip for a leg-by-leg guide that speaks each leg and moves on at its end. It keeps going
  in a pocket, with the leg and the stops left in a notification and a heads-up at the stop before
  yours.
- Tap a stop on the map for its departure board, with a countdown, a Live mark and each run's stop
  list.
- A station served by several transit feeds, or listed one platform per direction, is one icon
  whose board has every line, and a train two feeds both list shows once. A bus or tram stop in
  the street beside it keeps its own icon and its own departures.
- Lines show in their agency's colors. London's Underground, DLR, tram and cable car lines take
  TfL's colors, which their open feed leaves out.
- Offline, a stop shows the last board you saw there.
- With Google off, or where Google's answer is only a walk, trips come from the open Transitous planner.
- A "Bike share" chip on the Bike tab adds trips on docked bike-share bikes leaving now, alone or
  with transit, from the open Transitous planner, with the free bikes at the pickup and the free
  docks at the return. The guide names both stations, and the bike leg expands to turn-by-turn cycling steps.

## Cameras and road alerts

- "Surveillance cameras" draws mapped license plate readers and which way each faces. On by default.
- "Avoid surveillance cameras" shows the count of mapped cameras on each route and prefers the
  fewest among routes within the detour limit. A saved route stays first unless the route
  picker's "Cameras" chip is tapped on for that trip.
- "Try side streets around cameras" also tries the streets beside each camera.
- "Plate camera heads-up" shows a card near a camera. "Say when a plate camera is ahead" speaks it.
- "Speed cameras" draws fixed speed cameras. "Warn me out loud" announces one ahead and shows a
  card.
- "Speeding alert" says when you have been over the posted limit for a few seconds.
- "Warn before the speed limit drops" shows a card, and can say it, before the limit on your route
  drops sharply, by a size of drop you pick, and puts the new limit on the road ahead bar.
- Spoken directions have an "Alerts only" setting between on and off: the speeding, limit drop,
  camera and bridge alerts chime, nothing else is said. The speaker button during a drive opens the three.
- "Bridge openings" in the Netherlands says when a movable bridge on your route is open, or due
  to open as you reach it. From NDW's open road data. On by default.
- Plate camera data ships with the app, so it works offline.

## Offline

- "Download an area" frames part of the map and saves its map, places, addresses and routing.
- "Entire states & countries" is a catalog of whole regions to download. Large countries come
  in parts, and so do California (two) and Texas (four).
- With no signal the map draws, places open, and search finds names, categories and typed addresses,
  also with the town added or the last word half typed.
  A name is found with or without its accents: "cafe" finds "Café".
- Offline routes cover driving, walking and cycling, with spoken turns, speed limits and avoid
  options, and are labeled offline.
- With a firewall blocking Vela while the phone still has a connection, search and route planning
  answer from downloaded regions within a few seconds.
- Off the route with no signal and nothing downloaded to plan with, the banner says "No signal" and
  where the route is ("The route is 300 m to your left") instead of rerouting forever.
- "Save the map along the route" (on by default): a drive that starts with signal saves the map
  along its route, so the streets around it still show without one.
- Outside downloaded regions, the streets you looked at while online stay on the map with no
  signal, from the map cache, on the phone and on the car screen.
- Leaving Google's route with no signal, the offline reroute goes back onto it a few km on and
  keeps the rest of Google's route, its roads, names, lanes and exits, unless that is a long way
  round.
- After two minutes with no signal on a drive, the arrival time turns white, the color of no live
  traffic, and keeps its estimate. With signal again it takes fresh traffic at once.
- A drive on an offline route switches to Google's route with live traffic once the signal is
  back, on other roads too, with a chime and "Route updated with live traffic".
- "Update downloaded regions" keeps downloaded regions current on Wi-Fi (the default), on Wi-Fi
  and mobile data, or never by itself. "Include metered Wi-Fi" lets "On Wi-Fi" use a phone's
  hotspot. A file with no small update downloads whole, except under Data Saver on mobile data. A region with an update says how much it downloads, so a small update reads as
  small. An "Update all" button does every region with an update in turn. Each installed region
  shows the date of its newest data, and an update to any part of it moves that date.
- "Store downloaded regions on" moves offline data to an SD card or back.
- A storage breakdown, "Clear map cache" and "Delete all offline data".
- "Include places with downloads" adds place data to a region. "Keep viewed places for offline"
  keeps the places you opened.
- A globe with a slash and "Offline" in the search bar mark offline. With text left in the bar, a
  round globe under the category chips does. Tap it to check again.
- Downloads run in the background and each has a Cancel.
- On a satellite or data-limited connection Vela skips photos and asks for less.

## Voice and languages

- Spoken directions use a neural voice that runs on the phone. The Vela voice downloads once.
- The "Voice library" has about 40 Piper voices. Any text-to-speech voice on the phone works too.
- "Spoken directions" is the on and off switch, the same as mute in a drive.
- "Guidance volume", "Voice speed" and "Test voice". The Vela voice is leveled to a standard
  loudness, and the volume setting scales from there. Louder and Loudest also raise a voice
  from the phone, such as Google's or Samsung's.
- "Play voice over Bluetooth", on by default. Off, directions and their chimes play from the phone
  while a car or headset is connected over Bluetooth, for a car whose radio is not on its Bluetooth
  source. Calls and Android Auto are left alone.
- The voice follows the directions language. Vela offers a download when a language has no
  voice, and a voice of another language says so on its row.
- English voices say about 3,500 place names the local way. A street name in another script takes
  the English name Google's directions give it, else OpenStreetMap's, on screen, on the car and
  aloud, Japanese and Chinese included. Otherwise the voice reads it romanized, except kanji and
  kana.
- 22 languages, including Chinese, Japanese, Thai, and right-to-left Hebrew and Persian. Romanian, Estonian and
  Maltese are partly translated; Romanian has spoken directions and a voice.
- "Follow system language", or pick one for Vela alone. A new pick applies at once, in the
  drive's notification and on the car screen too, with no restart.
- "Directions language": turns shown and spoken in another language than the menus, such as
  English menus with Dutch directions. "Same as app language" by default.
- "Units" for miles or kilometers. "Clock" for 12-hour or 24-hour time.
- On a UK phone short distances are in yards and a motorway exit is said as its junction ("At
  junction 9, take the exit").

## Saved places, lists and sharing

- Save any place with the Save pill, which also sets Home and Work; Share sits beside it.
- In the lists sheet, swipe a list toward the start to delete it or toward the end to edit it,
  drag its handle to reorder, and long press to select several. A swipe ticks, turns color and
  grows its icon once letting go will act. A recent search row
  swipes away the same way, and Clear recents is a button beside the heading.
- Lists with a name, color and icon or emoji, in your order. A saved place or a list entry can carry
  a note, an icon and your own name (Rename, in its sheet's save menu).
- Saved places show on the map in their list's color at every zoom, smaller far out, with their
  names under the pins from a neighborhood zoom, and can be
  pinned to the search page. A place's Save button shows filled when it is already in a list.
- Hide a list on the map: "Show on map" off in its editor takes its pins and lines off the map.
  Opening the list still shows them.
- "Map buttons" draws the locate and parking buttons round or with square corners.
- Export saved places and lists to a file and import them, or one list on its own from its
  editor. Import also reads GPX, KML and GeoJSON,
  and a list from Google Takeout's Saved folder (one CSV per list) becomes a list of the same name,
  each place looked up by its Google id. A long list carries on in the background and can be
  stopped from Saved places settings, keeping what it found.
- Export Vela's settings to one file and import it on another phone (Settings > Settings
  backup): every choice, the tips already seen, your interface font, and, when you
  include them, Home and Work, saved routes, search history and the parking spot. Import
  replaces what the file holds and restarts Vela.
- Select several places in a list or in Saved places (long press one, or the select button), then
  remove them or move them to another list or a new one.
- A list can have a sound. Driving past one of its places plays it and shows the place on a card.
  Choose a tone or "Say its name" in the list's editor. It works while Vela is open or guiding.
- A shared Google Maps list link opens with the owner's notes and can be saved as a list.
- A Google My Maps link opens with its pins, lines and areas, and can be saved.
- Draw a line or an area on the map from Your lists. A point tapped where the area would cross
  itself goes into its nearest side instead.
- "Measure distance" in the layers panel is a ruler: tap points to read the total and the last
  leg. Nothing is kept.
- The parking button saves where you parked, then offers Find my car, which shows how far the car
  is and when you parked. "Parking history" keeps past spots. When a drive ends, the arrival card
  offers to save the spot too. "Parking button" off hides the button while no spot is saved, and
  the arrival card stops offering it.
- "Save where I park" (off by default) saves the spot by itself after a drive: when you walk
  away from the car, when Android Auto disconnects, or when you leave Vela at your destination.
  An option adds the car's Bluetooth disconnecting, with Vela closed too.
- Recent searches and places can be removed one by one or cleared together.

## Privacy controls

- No account, no ads, no analytics and no Vela server.
- The first run asks whether to use Google, and can open the list of what Google is used for.
  The same page asks whether to route around plate cameras and warn near them, and shows the
  badge the map uses for them; the camera settings show their badges too.
- Settings > Privacy has every switch that decides what Google is asked, in one list.
- "Use Vela without Google" stops every request to Google. Reviews, photos, live traffic and Street
  View go away.
- "Open shared Google Maps links" still lets a short link resolve when Google is off.
- With "Place icons on the map" on Vela data, panning sends nothing to Google where Vela has place
  data.
- "Look up tapped places on Google" off keeps taps to Vela's own data.
- "Google session" starts a new anonymous session weekly, daily or at every launch.
- A Google session that Google answers with HTTP 400 is replaced by a new one and the request is
  asked again, at most once every 10 minutes.
- Google's pages never send their logging pings or ad requests. "Block Google's page telemetry"
  also stops the account bar's background calls.
- "Requests to Google" counts what the phone sent today and this week, by purpose.
- "Live traffic re-checks while navigating" off stops position updates to Google during a drive.
- "Clear history" wipes recent searches, recent places, parking history and recorded trips.
- Location is optional for browsing and search. Navigation asks for precise location.
- "Google Maps links" shows whether Android hands such links to Vela, and says that a link Google
  Maps or the Google app holds needs that app's "Open supported links" off first.

## Look and settings

- Themes are follow the system, Light, Dark, "AMOLED black" and "Day and night". "Day and night
  while navigating" applies it to drives only. "AMOLED black for dark" makes the dark that comes
  on by itself (the system's, "Day and night", a night drive) true black.
- "Map" sets the map light, dark, AMOLED black or "Day and night" apart from the app, so a dark app can sit
  over a map that follows the sun. "Map look" picks the basemap style: the Vela look on
  OpenFreeMap Liberty, or OpenFreeMap's Bright, Positron, Fiord or Black (its Dark style) as
  served, on the same tiles. "Map colors" is Modern, Classic or Contrast (a night palette with
  warm streets on slate; Modern by day), for the Vela look.
- "Material You colors" tints buttons and accents from your wallpaper. With "AMOLED black" the
  backgrounds stay black.
- "Font" offers Google Sans Flex, Vazirmatn, the system font or your own font file. "Interface size" scales the
  interface.
- "Page transitions" turns sliding motion off. "Call it just Maps" renames the launcher entry.
- Settings is a hub of pages with a search box that jumps to the row.
- "Load voice search at startup", and "Compatibility rendering" for phones whose map crashes at
  startup.

## Android Auto

- Vela can appear in the car's launcher, depending on how it was installed. See the [Android Auto
  guide](docs/ANDROID-AUTO.md).
- The home list has Home, Work, recent and saved places, then nearby gas, charging, food, coffee and
  parking. Nearby results are numbered on the list and on the map.
- Search from the car, preview up to three routes, and start the drive. "Navigate to Starbucks"
  from the car's assistant opens the search on it. Said into the car search's mic, "drive to X"
  opens the route preview to X and "take me home" Home's. Gas stations in car results show their
  fuel price.
- When Google refuses or fails a search on the car, the car answers from open map data and says
  so, or says search is not working right now, waiting at most 6 seconds for the open search.
- The drive screen has the map, a turn card with the next turn however far off it is (lanes from
  half a mile out), the road you are on under the arrow, the arrival estimate and the posted
  limit, from a downloaded region or streamed as on the phone, with the next limit change when
  that is on; your speed too if you switch it on, since the car has its own speedometer. The map
  turns with the car, tilts and zooms out with speed. The current road's route number stays whole.
- At the destination the car says "You've arrived" with the place's name and address, offers Save
  parking and Done, and Done ends the arrival on the phone too.
- On a narrow car map, such as the map beside media in split screen, the turn card shows where
  the turn goes ("Elm St", "Parking lot") in place of a sentence cut off before it.
- A drive started from the car with Vela closed on the phone still shows the route's lights, stop
  signs and speed cameras on the car map and in the road ahead bar.
- The car opens on the map alone, as Google Maps does: tilted, turning with the car, with the
  posted limit, Search, Saved and Settings. A list button brings up Home, Work, recents and nearby
  categories, and Search with nothing typed lists them too. While the car moves, the posted limit
  stays on the map beside those lists too.
- The car map is a live map that moves smoothly, up to 60 frames a second.
- While the car shows Vela, the phone shows the next turn in place of its map, so the car's map runs
  smoother. "Show map here" brings the phone's map back until the car disconnects, and Settings >
  Android Auto "Show the map on the phone too" keeps it.
- The car map has the phone's place icons and its parking lot, plaza, field and trail fills, and
  shows the traffic layer when it is on.
- With no internet, the car map draws a downloaded region, as the phone's map does.
- The car map changes with the map look picked on the phone, while connected too.
- The car map's route line runs down the middle of the road, the phone's drawn line.
- The car, UFO, pirate ship and duck icons stand on the car map's tilted road in 3D, as on the
  phone; the plain arrow lies flat on it.
- On the car map the line ends at the arrow and the rest of the road keeps its traffic color. The
  road already driven disappears, or stays gray with "Road behind you" on, as on the phone.
- Buttons for the voice and end over the map, plus recenter and overview; pause and the search
  along the route stay on the phone. The voice button steps on, alerts only and off, like the
  phone's.
- Through a Gearslip that takes map apps' voices, Vela's voice and chimes play on the car's
  directions channel and Gearslip's own spoken turns stay quiet, so Vela's mute works in the car.
  A system text-to-speech voice goes too.
- The car map pans and pinches where the car's screen allows it, with zoom buttons on the
  landing and the route preview. A zoom stays where you put it.
- Traffic lights and stop signs on the car map are the phone's glyphs.
- The car map's OpenStreetMap credit stays in view, clear of the car's cards and of Vela's own
  road name and limit sign.
- In a drive the car map shows the driven road's number along the route about once a mile, as
  the phone does, in place of a number on every road in view.
- The arrow, the road name, the limit sign, the pins and the credit on the car map follow the
  car screen's density, as the car's own cards and buttons do. On a screen under 160 dpi the arrow
  and the limit sign keep their 160 dpi size, so they still read at a glance.
- Camera, speeding and closing-soon alerts appear as car toasts.
- With no route, the car map shows the plate cameras in view, and the speeding, speed camera and
  plate camera alerts run as in driving mode, with the phone locked and Vela never opened on it.
  A drive started on the car with Vela never opened on the phone gets them along its route.
- The time left on the car is green, yellow or red by traffic, as on the phone's bar.
- Distances on the car show feet or meters near a turn, then miles or kilometers to a tenth.
- The car's settings cover spoken directions, lane guidance, avoiding tolls, highways and ferries,
  and the traffic layer. With lane guidance off the car's turn card does not grow near a turn;
  the switch is also under Settings > Android Auto.
- Settings > Android Auto on the phone holds the switches that change only the car screen: lane
  guidance, the road ahead bar and your speed.
- The phone and the car share one drive. A trip started on either shows on both, and when the
  car disconnects the drive goes on on the phone.
- While a car shows Vela, a quiet "Connected to your car" notification keeps the car map's
  position moving with the phone locked, which a replacement for Android Auto such as Gearslip or
  AARE needs. During a drive it is the drive's notification. With location allowed only while
  in use, it and the car screen offer location all the time, which a car that connects with the
  phone locked needs.
- A car with an instrument-cluster display gets the turns there.
- A car that runs Android itself can show Vela in its map panel.

## Phones without a touchscreen

- Every screen works with a D-pad and an OK key, and every control shows a focus ring.
- On the map, arrows pan, OK opens what is under the crosshair, holding OK drops a pin, and buttons
  zoom.
- Map keys zoom, pan, rotate and select from anywhere on the map, one key each. "Use the keypad
  layout" puts them on 1 to 9, with 5 selecting what is under a crosshair in the middle of the map.
  Zoom, pan and rotation repeat while their key is held.
- Each gesture has a key path, including the step list, the banner's look-ahead and Street View.
- An open transit stop list or walk is read one line at a time, scrolling along.
- [docs/dpad.md](docs/dpad.md) has the details.

## Updates and install

- Vela needs no Google Play services. Location comes from the phone's own GPS.
- Install from Vela's F-Droid repository, with Obtainium, or from the APK. Android 16 compiles the
  app's startup code while it installs.
- The app checks for a release about once a day. "Check for updates on launch" turns that off.
- "Update channel" is Stable (weekly), Nightly (daily) or Canary (development builds). On Canary
  a newer nightly is offered only once it has everything the canary build has.
- The update card lists each skipped release's changes. "Show what's new after updates" shows them
  afterward.
- About shows the version and which app installed Vela.
- On a phone with Google's verifier, a notice says once that Android will start blocking updates
  of apps like Vela in 2027 unless a setting is on, and links a guide. Settings > About > "Keep
  Vela updating" opens the guide and Developer options. An update that did not install is
  mentioned at the next launch.
- Project notices, such as "search is down", reach the map without an app update, in the app's language when the notice has it.
- "Support Vela" opens the donation page. The app asks once, after a week.

## Recorded trips and diagnostics

- "Save my trips (for replay)" records drives on the phone, and drives started on the car screen
  while Vela is open on the phone. A new install turns it on from its
  first screens, with "Delete drives after 30 days" on too; older installs keep their setting.
  Replay, rename or delete them. "Select trips", or a long press on one, picks several to share
  or delete together.
- Sharing a trip, or several as one zip, trims the points near its start, its end, Home and Work
  at 200, 400 or 800 m, or at 0 m sends the whole trace. The notes on what the drive decided and
  ran on are kept for the whole drive; they hold no place.
- A recorded trip keeps what the turn cards showed on the phone and on the car, each step's
  lanes, traffic lights and stop signs, and when the screen went off or something covered the map.
- Diagnostics, off by default, keeps a local log that "Export debug session" shares where you
  choose.
- A recorded trip can be saved to the phone as its full trace, in a folder you pick.
- "Redact places in exports" hides searches, destinations and place names.
- After a crash, "Export crash report" shares the saved report.
- "Simulate driving (demo)" and "Simulate my location (demo)" run the app without real GPS, on the
  car screen too.
- "Nav smoothness trace" records how the map camera moved on each drive, with no location in it,
  and trips shared from the list carry it. "Building overlay debug" is a developer aid.
- The drive arrow turns when the phone feels the car turn, held to the road so a wobbly mount
  cannot turn it ("Turn the arrow with the gyroscope", on by default; off follows the road
  ahead). At a sharp corner it waits until the car turns.

## Not in Vela

These need a Google sign-in or a Vela server, and Vela has neither.

- Contributing reviews, photos or map edits.
- Live location sharing and shared arrival times.
- A timeline of where you have been.
- Live busyness. Popular times shows the typical week.
- Syncing saved places between devices through an account.
