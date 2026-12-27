# Vela Maps - Privacy

What leaves your phone, where it goes, and what does not. Vela asks Google's public web
endpoints for some things, so Google does see some of your requests, the way it sees a
logged-out browser's. They are not tied to an account.

## In short

- **Nothing of Google's runs on your phone.** No Play Services, no Google SDK, no account, no
  API key. Google's public servers answer the app's anonymous requests. That is the design, the
  same as NewPipe's for YouTube. It is not a claim of zero Google contact.
- **There is no Vela server.** No backend, no account, no analytics, no crash reporting, no ad
  SDK. Nothing you do is sent to the project.
- **Browsing the map does not reach Google, by default.** The businesses you pan past are
  Vela data: Overture Maps and AllThePlaces, positioned with OpenStreetMap, built in Vela's
  repository and streamed from its releases, or read from a downloaded region. Settings >
  Places > "Place icons on the map" is set to **Vela data** out of the box. **Both** adds one
  Google request each time the map settles, and **Google** asks on every pan. Where Vela has
  no place data for the view, every setting asks Google as **Google** does.
- **Vela asks Google directly from your phone** for searching (autocomplete as you type, and
  the search when you submit), for opening a place (hours, reviews, photos, busy times), for the
  address of a pin you drop, and for driving routes and their traffic. Google sees your IP
  address, the search text, the pin, and the map area or the trip's endpoints. It does not see
  a Google account, and no key labels the traffic as Vela's. The one possible label is a header
  Android's WebView adds; see below.
- **One switch turns Google off:** Settings > Privacy > "Use Vela without Google". The first run
  asks the same question before the map loads. With Google on, the Privacy page lists every
  smaller switch in one place: reviews, photos, tapped-place lookups, the traffic requests.
  With the main switch on, search
  uses OpenStreetMap (the Photon geocoder) and your downloaded regions, routes come from the
  open routers with no live traffic, and no request goes to a Google host. One exception:
  opening a shared short link (`maps.app.goo.gl/...`) asks Google's link shortener where it
  points, once, with no cookies. "Open shared Google Maps links" under the same switch refuses
  those links.
- **Bing's street pictures (Microsoft) are asked for too, unless you turn them off.** When you open
  Street View where Google has no picture, with Google off, or in Google's limited view, Vela asks
  Bing. Settings > Privacy >
  "Street pictures from Bing" turns it off. While you look, the pictures ahead of you are asked for
  too, before you walk to them.
- **A few open services** get small, specific requests (map tiles, routing, address lookups,
  transit boards, terrain). The table lists them.
- **Your places, history and settings stay on the phone.** There is no cloud sync.

## What each service receives

| Service | When | What it gets |
|---|---|---|
| **Vela's own place data** (GitHub releases) | browsing the map with "Vela data", and a search answered without Google where no region is downloaded | your IP, and which byte ranges of a file you read, which implies your rough map area |
| **google.com** (autocomplete) | as you type in the search box, each time you pause, from the second character (the remote settings can move this to the fifth, never earlier) | your IP, the text so far, the point to look around and a span, and a cookie that lasts only while Vela runs. The point is your position, or the middle of the map when you dragged it elsewhere or it shows somewhere 50 km or more from you. In that last case a second request can go out centered on your position |
| **google.com** (search) | every search you submit; a tap on a place on the map; a house address you type, when none of the autocomplete's suggestions is that address near the map, at the same pause as the autocomplete; a search along a route; importing a Google Takeout list | your IP, the query (for a tap, the place's name), the map view (for a tap, the tapped spot). When you search from inside the view, a second request over about 2.5 km around your position so nearby places rank first. A search along a route asks around the route's middle, or on a route over 25 km up to ten views 20 km apart along it. A Takeout import searches each place's name near where its Google id puts it, one place at a time. The same short-lived cookie |
| **google.com** (places on the map) | with "Place icons on the map" on **Both** (one request after you stop panning) or **Google** (as you pan), and on **Vela data** where Vela has no place data for the view | your IP, the map area |
| **google.com** (place details, photos, reviews) | opening a place | your IP, the place's name and address or Google's id for it, and the Google session cookie (below). Photos and reviewers' pictures load from Google's image hosts (`googleusercontent.com`, `ggpht.com`) |
| **google.com** (shared lists, My Maps) | opening a shared Google Maps list link, or a Google My Maps link | your IP, the list's or the map's id, and the same short-lived cookie. A My Maps map's marker icons load from Google's icon server (`mt.googleapis.com`), or from the addresses the map's author gave them |
| **google.com** (a point's address) | long-pressing to drop a pin, tapping a house number, a building or an unnamed icon, picking a point with "Choose on map", and opening a link that is only a coordinate, when the phone has not looked up the same spot (within about 10 m) in the last 30 days. "Look up dropped pins on Google" (Settings > Privacy) or "Use Vela without Google" turns it off, and the address then comes from the phone or Nominatim | your IP, that one coordinate (as the point and as the center of a map view about 1.5 km tall), and the same short-lived cookie |
| **google.com** (directions) | planning a driving route, a walking route once, and a cycling route when the bike-lanes setting is off or its routers have no answer | your IP, and the coordinates of the start, the end and any stops. When the end is a place found on Google, its name, address and Google id too. The start is your position when you route from "Your location". Google's answer is the route you drive. A drive is asked twice, the second time with tolls avoided, to show a no-toll route beside a toll one; Settings > Navigation > "No-toll route option" turns the second off |
| **google.com** (directions, during a drive) | when you leave the route, and every 2 minutes or so for traffic (every 45 seconds or so, a few times, while stuck in traffic the route did not show; every 20 seconds or so, up to six times, while the route lacks Google's line, its live traffic or some street names, as after a reroute or a start with no signal). The remote settings can move these between every minute and every 10 minutes, between every 20 seconds and every 2 minutes while stuck, and between every 10 seconds and every 2 minutes for a route that lacks them, never outside that | your IP, your current position and the destination (with its name, address and Google id when it is a Google place). Settings > Navigation > "Live traffic re-checks while navigating" turns the periodic one off |
| **google.com** (hidden pages) | the features only a browser engine gets, listed under "The hidden pages" | your IP, the page's address (the place, or a transit trip's endpoints), the Google session cookie, and whatever Google's own page script collects |
| **google.com / googleapis.com** (Street View) | opening Street View, walking between panoramas, going back in time; with photos loading by themselves, the Street View picture above a Google listing's place card | your IP, the place's coordinate or a panorama id, then image tile coordinates. For the picture above the card, the panorama Google's reply named, or, when it named none, the listing's coordinate to find the nearest one |
| **google.com/maps/vt** (traffic layer) | "Live traffic overlay" on (Settings > Map, off by default) | your IP, the tile coordinates in view |
| **mt1.google.com** (satellite close-ups) | satellite view, zoomed in past the deepest level Esri has for the view (often 17 to 19 outside towns), unless Google is off | your IP, tile coordinates |
| **maps.app.goo.gl**, **goo.gl**, **g.co** | opening a shared short Google Maps link | your IP and that link. No cookies |
| **OpenFreeMap** | viewing the map; planning a drive or a reroute, to read its street names; starting a drive with "Save the map along the route" on (Settings > Offline maps, on by default); a voice search with Vela's own speech recognizer | your IP, which map tiles you pan over; for street names, the street tiles the route crosses (48 at most), unless a downloaded region holds them; for a drive, the tiles along its route, all at once; for a voice search, the street tiles within about 3 km of the map's center |
| **Esri World Imagery** | satellite view (off by default) | your IP, tile coordinates, and the view's bounds (to label the imagery date). From zoom 15, how deep Esri's imagery goes at five points: the center and the corners of a box twice the size of the view |
| **Photon** (komoot's OpenStreetMap geocoder) | typing text that starts with a house number, every search with "Use Vela without Google" on, searches in the minute after Google refuses one, and a car search whose Google reply fails | your IP, the typed text, a bias point (the map center or your position) |
| **Wanderlog** | opening a place Google gave no rating, hours, photos, phone or reviews for; at most once in six days per place, not with "Use Vela without Google" | your IP, a browser-style user agent, Google's id of the place, or its name and position |
| **Yandex Maps** | the same, when the sites before it had nothing | your IP, a browser-style user agent, the place's name and position |
| **KAYAK** | the same, for a hotel | your IP, a browser-style user agent, the hotel's name and town |
| **Tripadvisor, Fresha** | the same, for a place that has a link to them | your IP, a browser-style user agent, the place's number or page there |
| **Trip.com** (also `m.ctrip.com`) | the same, for a sight | your IP, a browser-style user agent, the sight's name, then its number there |
| **Komoot** | the same, for a peak, a lake, a trail or the like | your IP, a browser-style user agent, the place's position |
| **Naver Map, KakaoMap** | the same, for a place in South Korea | your IP, a browser-style user agent, the place's name, for Naver also its position |
| **Affluences** | opening a library, a museum or a pool in western Europe | your IP, a browser-style user agent, the place to about 100 m |
| **Crunch Fitness** (`www.crunch.com`), **McFIT, John Reed, FitX** (`api.magicline.com`) | opening one of their gyms, again every five minutes while it is open | your IP, a browser-style user agent, which gym |
| **Yandex Maps** | opening a place without busy hours, in Turkey, Russia, the Caucasus, Central Asia, Belarus, Serbia and the Emirates, or a mall anywhere; once a week | your IP, a browser-style user agent, the place's name and position |
| **Osservaprezzi** (Italy), **data.economie.gouv.fr** (France), **goriva.si** (Slovenia), **PetrolSpy** (Australia, New Zealand), **E-Control** (Austria) | a gas station there without a price is among the results or opened | your IP, a browser-style user agent, the station's area, for E-Control its position |
| **mzoe-gor.hr** (Croatia), **Bencina en Línea** (Chile), **OK** (Denmark), **FuelWatch** (Western Australia), **CNE** (Mexico) | the same | your IP, a browser-style user agent; the same address for everybody |
| **ParkWhiz, SpotHero** | opening "Parking nearby" in the US or Canada | your IP, a browser-style user agent, the point to about 100 m, and the next two hours |
| **The open data portals of Paris, Ghent, Basel, Bologna, Nantes and Strasbourg** | opening "Parking nearby" there | your IP, a browser-style user agent, for Paris the area |
| **Naver Map, KakaoMap, Yandex Maps, Panoramax** (street pictures; `panorama.pstatic.net`, `map0.daumcdn.net`, `pano.maps.yandex.net`, `api.panoramax.xyz` and its federated picture hosts) | opening Street View where Google and Bing have no picture, or where Google's is over two years old (Naver and KakaoMap in South Korea, Yandex Maps in Turkey, Russia to Central Asia and Belarus, Panoramax anywhere) | your IP, a browser-style user agent, the spot to about 1 m, then which pictures you look at |
| **OSM Nominatim** | the same moments as a point's address above, when "Use Vela without Google" is on or Google's answer fails or names nothing, and the phone has no house number for the spot: none looked up there in the last 30 days, and none in a downloaded region's addresses | your IP, that one coordinate |
| **Transitous** (open transit data) | transit stops at street zoom, colored rail lines while "Highlight transit lines" is on, bike-share stations at street zoom while "Bike share" is on (refreshed every minute while Vela is on screen; the remote settings can set this between every 30 seconds and every 10 minutes), every departure board (refreshed every 30 s while open), the real path of a transit trip you expand, transit directions when Google is off or has only a walk for the trip, and each bike route leaving now while the "Bike share" chip is on in the Bike tab | your IP, the map area, a stop's id or coordinate, the trip's two stops, or a transit trip's start and destination. For bike-share trips, the trip's start and end and the area around them |
| **AWS** (terrain tiles) | hillshade relief | your IP, tile coordinates |
| **FOSSGIS OSRM** | every route you plan and every reroute; the walks of a transit trip you expand, to draw them along the streets | your IP, the start, end and stop coordinates, and during a reroute your position and heading. For a transit trip's walk, its two ends: the trip's start or end and a stop, or two stops. For a search along a route, your position, points on the route and the places it found, to price the minutes each place adds. Its turn instructions are used wherever its roads match the route. Where Google's route turns at a junction OSRM's route leaves another way, two points 40 m either side of that turn, to check the turn is allowed |
| **FOSSGIS Valhalla** | a driving route where Google's path and OSRM's differ; a drive with an Avoid switch on when Google gives no route and no downloaded region does; bike routes with "Bike routes prefer bike lanes and quiet streets" on (the default) and no downloaded region | your IP. For a drive, the coordinates along the stretches that differ, to get their street names, or the start and end of an avoiding drive, and two points either side of a turn OSRM finds banned. For a bike route, the start, end and stops. For a GPX track you open, the track's points, once per app session, to match it to the roads |
| **NDW** (Dutch national road data) | a drive whose route enters the Netherlands, with "Bridge openings" on (the default), then every 5 minutes while a movable bridge is on the route | your IP. A plain file download, the same for everyone |
| **Overpass** (OpenStreetMap) | only where no baked region file covers the spot: traffic lights and stop signs, the opt-in speed camera layer, and with "Lights and stop signs in directions" on the lights along a route when its drive starts; saving an area with "Download an area" where no place pack covers it; the license plate cameras for the few seconds at launch before the bundled list loads; "Parking nearby" when you open the list. When every server refuses, none is asked for a minute | your IP, a bounding box. For "Parking nearby", the middle of the map or the car park whose page it is on. For a saved area, its places, and its addresses and streets over about 20 km around it |
| **ThemeParks.wiki, Queue-Times** | opening a theme park, with their switches under Settings > Places > "Live numbers" on | your IP, which park |
| **MobiData BW** (free parking spaces in Germany) | opening the "Parking nearby" list in Germany, with its switch on | your IP, the point the list is for, rounded to about 100 m |
| **data.gov.hk, data.gov.sg** (free parking spaces) | opening that list in Hong Kong or Singapore, with their switches on | your IP; the same address for everybody |
| **DGEG** (fuel prices in Portugal) | a gas station in Portugal among the results or opened, once a day, with its switch on | your IP; the same address for everybody |
| **raw.githubusercontent.com, api.github.com, GitHub Pages** | at launch (settings file, map fonts), the settings file again every 15 minutes or so while Vela is on screen (for project notices), about once a day for the update check, once after an update for the What's new notes, and a tap on the offline globe, to check the connection | your IP. A plain file download |
| **velamaps.org** (Cloudflare Pages) | when the settings file is asked for (above) and GitHub does not answer | your IP. A plain file download, the same for everyone |
| **GitHub release files** | downloading regions, areas, speech models and app updates; streaming the place, building and house-number layers as you browse; streaming speed limits around you and on the road ahead while you drive, where no downloaded region holds the road; the road features file (traffic lights, stop signs, crossings, speed humps and speed cameras) of a region you view at street zoom or drive through, once, and again when it is rebuilt; the station table of a region whose transit stops you view, while its remote switch is on and no downloaded region has one there, once, and again when it is rebuilt; a low-detail world map with your first download | your IP, and which file or byte range is fetched, which implies your rough map area |
| **GitHub release files** (toll prices, plate cameras) | at launch, a small manifest for each, and the file when it has a newer version | your IP. The files are the same for everyone |
| **GitHub release files** (sherpa-onnx project) | downloading a voice from the voice library | your IP, and which voice |
| **Bing Maps** (Microsoft, `tiles.virtualearth.net`, `t0.ssl.ak.tiles.virtualearth.net`) | opening Street View where Google has no picture, with Google off, or in Google's limited view, and walking on from there, with Settings > Privacy > "Street pictures from Bing" on (on by default) | your IP, a box of up to 200 m to each side of the spot, which pictures you view or could step to next (up to 6 ahead are loaded before you walk there), and a browser's User-Agent. No cookie is sent or kept |
| **GitHub release files** (UK fuel prices) | a gas station in the UK shows up in your results or on a place page without a price; at most every 3 hours after that | your IP. The file is the same one nationwide for everyone, so it says only that you looked at a UK gas station |

None of these receives a Google account, a name, a device id or your contacts.

The remote settings (the signed settings file Vela reads at launch) can point the OSRM,
Valhalla, Transitous and Overpass requests at another server, which then gets what the table
lists for the service it replaces. They can also turn off the requests to Overpass, Transitous
and Nominatim, and the open router's route requests. They can move Vela's own addresses (the
repository, its release files, the settings file and the website), to `https` addresses only,
for when the project moves.

The signed remote settings can change the address of a Google request, but only to one of the
Google hosts above: `www.google.com`, `google.com`, `maps.googleapis.com`,
`streetviewpixels-pa.googleapis.com` or `mt1.google.com`. A settings file that names any other
host is refused whole.

Settings > Privacy > "Live traffic only when I tap" keeps a planned route on the open routers
alone until you tap Show traffic on the route list. Until then Google is not asked.

## Google, specifically

Google sees the most. Per request it receives your IP address, the search text or the
coordinates, the map area, a browser's User-Agent, the consent cookies (`SOCS` / `CONSENT`,
seeded so the EU consent wall does not block you; they carry no identity) and Google's own
logged-out session cookie. Before the first of them in each session (each time Vela starts, and
after a new session starts), it opens the Google Maps start page once, as a browser would, to be
handed that cookie. Vela sends these requests over Cronet, Chrome's network stack.

What Google does not get from Vela:

- **A Google account.** Vela never signs in.
- **An API key.** Vela's requests are not stamped as coming from an app. The exception is the
  hidden pages below: Android's WebView adds the app's package name
  (`X-Requested-With: app.vela`) to every request it makes itself, and apps cannot turn that
  off. Vela sends those pages' requests over its own network stack instead, which leaves the
  header off. A request Vela cannot carry that way still has it.
- **A device id.** What Google keeps is its own session cookie, the same thing any logged-out
  browser gets. There are two:
  - Searches, autocomplete and directions carry a cookie that exists only in memory and starts
    over every time Vela starts.
  - Opening a place and the hidden pages carry the WebView's cookie, which is kept on disk like
    a browser's. While a session lasts, Google can link the places opened under it into one
    history with no name attached. **Settings > Privacy > Google session** starts a new one
    every week by default, every day, or every time Vela opens, and has a button to start one
    now.
  - When Google answers a search, directions or place request with HTTP 400, Vela starts a new
    session for both cookies, as the button does, at most once every 10 minutes.

**The limited view.** Google gives some signed-out sessions, new ones especially, a trimmed
answer: fewer photos per page, popular times missing, and a "More reviews" button that loads
nothing. It is decided per session, not per IP address. Vela notices and says so in one line on
the place sheet and under Settings > Privacy > Google session. It usually lifts by itself.
Starting a new session rarely helps, because new sessions start out limited, which is why the
default is a week.

**Compared with the Google Maps app:** there you are normally signed in, so Google ties every
search, route and stop to your account. With Vela it is closer to `google.com/maps` in a
private browser window: Google sees the IP and the individual requests and cannot link them to
an account. Your IP is still visible to Google and to every service in the table. To hide that
too, run Vela over a VPN or Tor.

| What Google gets | Google Maps app | Google Maps web | Vela |
| --- | --- | --- | --- |
| Tied to your Google account | Yes, always signed in | Yes unless incognito | Never. There is no login |
| A persistent device identifier | Yes (device and ad IDs via Play Services) | Browser cookies | No account, no app key. A logged-out session cookie that Vela replaces weekly by default, and an IP like any website visitor |
| Your precise GPS position | Continuously while open, plus Location History if enabled | While the tab is open | Never while browsing. Searches send the map area and can ask about a small area around you. A route from your location sends that point. During a drive, reroutes and the optional traffic re-check send your current position |
| Every pan and zoom of the map | Yes, their servers render the map | Yes | No, with "Place icons on the map" on Vela data (the default), where Vela has place data. On Both, one places request with the map area after you stop panning |
| Your searches | Yes, saved to your account history | Yes | The text reaches Google anonymously, as you type and when you search |
| Place pages you open | Yes | Yes | The lookup reaches Google anonymously, under the session cookie above |
| Turn-by-turn routes | Yes, full trip telemetry | Yes | Google is asked for the route between two points, and again during the drive for reroutes and the optional traffic re-check. Your GPS trail as a whole never leaves the phone |
| Saved places, home, work | Stored on their servers | Stored on their servers | Stored only on your phone |
| Ad profile building | Feeds your ads profile | Feeds your ads profile | Nothing to attach it to |
| Works with no Google contact at all | No | No | Yes: "Use Vela without Google" online, and downloaded regions offline |

## The hidden pages

Some of Google's data is only served to a real browser engine. For these Vela loads a
`google.com/maps` page in a hidden, logged-out WebView and reads the result:

- **Reviews:** a place's first reviews, loaded when you scroll to them, and the full-screen
  reviews page when you open it. Settings > Places > "Show reviews" turns reviews off, and
  "Load reviews only when I tap" waits for a button.
- **Photos, as a fallback:** the first photos and each "More photos" page are plain requests.
  The gallery page, which also carries the Menu tab, is loaded only when those come back empty
  or cannot page further.
- **Popular times and missing details:** only when the search reply and a plain follow-up
  request both came back without them.
- **Transit directions**, and a run's stop list when the open transit data has none.
- **Departure boards** where Transitous has no coverage for the stop.
- **A shared place link that names only Google's place id** (`maps?cid=`), opened in Vela: the
  page says where the place is.

Settings > Performance > "Load all photos and reviews" (off by default) makes every place you
open walk its whole gallery and up to 50 reviews, which means more page loads.

Two remote settings take reviews and popular times from Google Search instead: the reviews 20 at
a time from Search's review feed (on), and the week from a hidden `google.com/search` page for
the place (on in canary builds, off in the others). They send the same things as the Maps pages:
the place's name and address or Google's id for it, and the session cookie. Popular times read
that way are kept on the phone for 7 days (1 day for a place with none) and deleted by Android's Clear cache, "Clear history" and
"Clear map cache".

This is the one place Google's own JavaScript runs on your phone. It runs with no login, but
like any browser visit to Google it can set cookies or fingerprint the browser. The page's
logging pings and ad and analytics requests are answered on the phone and never reach Google.
The account bar's background calls go out by default; **Settings > Privacy > "Block Google's
page telemetry"** answers those on the phone too. Nothing Vela shows depends on any of them. If you never open a Google place, transit
directions, or a board outside Transitous's coverage, no hidden page loads.

**You can see the numbers.** Settings > Privacy > "Requests to Google" counts every request
Vela sends to Google, today and over the last week, by purpose, including what the hidden pages
load. It is counted on your phone and sent nowhere. The only Google traffic it cannot see is
map tiles the map draws itself (the traffic layer and some satellite imagery).

## What stays on your phone

Stored locally and never transmitted:

- Saved places, Home and Work, your lists, saved routes, recently viewed places, recent
  searches, parking history
- Settings
- Downloaded regions and areas
- Places you opened while online, kept so they open offline ("Keep viewed places for offline")
- The addresses of spots you dropped a pin on or tapped in the last 30 days (2,000 at most), so
  the same spot is not looked up twice. They are in the app's cache: Android's Clear cache
  deletes them, and so do Settings > Privacy > "Clear history" and Settings > Offline maps >
  "Clear map cache"

Uninstalling the app removes all of it.

**Contacts (off by default).** With Settings > Search > "Search your contacts" on, typing a
contact's name suggests their saved postal addresses, with the contact's photo and the address
label from your address book. The contact list is read and matched on the phone; the
permission is asked when you flip the switch. If you pick a suggestion, the address text is
looked up as if you had typed it: it goes to Google's search, to Photon with "Use Vela without
Google" on, or to the downloaded region's address index offline. The result opens under the
contact's name on this phone only. The name is never sent anywhere.

**Your position.** Vela asks the phone's GPS for its position while the map is open or a
drive runs. The phone's network location, which on many phones finds you from nearby Wi-Fi and
cell towers by asking a server run by the phone's maker or location service, is asked only
until the GPS has a good fix and again when the GPS has had none for 5 seconds (indoors, in a
tunnel). Vela sends your position to no one for this.

**Google's install verifier.** Vela checks whether the phone has Google's developer verifier,
to decide whether to show the "Keep Vela updating" notice. The answer stays on the phone.

**Saving where you park (off by default).** With Settings > Map > "Save where I park" on, the
phone works out where the car was left from the location fixes Vela already gets during a drive
and keeps the spot on the phone, like the P button does. Nothing is sent anywhere. Its option
"Also when the car's Bluetooth disconnects" asks for two more permissions when you turn it on:
Nearby devices, to tell a car's Bluetooth from headphones, and location all the time, so that
when the car's Bluetooth drops with Vela closed, Vela can take one location fix and save the
spot. Vela uses location in the background for nothing else. Turning the option off stops it;
Android's settings take the permissions back.

## No tracking

Vela has no analytics, no advertising, no crash reporting, and no telemetry of its own that
runs without you turning it on. The Google pages Vela loads in hidden WebViews never send their
logging pings or ad requests. Their account bar's background calls go out by default, and
Settings > Privacy can block them. The app
makes network requests only to the services in the table, only when a feature needs them. It is
GPLv3: every request is in
[`core/data/google`](core/src/main/java/app/vela/core/data/google),
[`app/web`](app/src/main/java/app/vela/web) and [`SPEC.md`](SPEC.md).

## Voice search (optional)

The search bar's mic turns speech into a query one of two ways:

- **On your phone.** If you download one of the speech models (Settings > Search; the default
  is Whisper tiny, about 58 MB, in English and Whisper base, about 91 MB, in other languages),
  the mic records into Vela and transcribes on the device. The
  model is downloaded once from Vela's GitHub releases. The audio is never written to disk and
  never leaves the phone. Vela asks for the microphone permission the first time you tap the
  mic.
- **Another voice app.** With an installed voice-input app (FUTO Voice Input, for example),
  the mic hands off through Android's speech-recognition intent. That app records the audio.
  Vela gets the recognized text back and needs no microphone permission for this path.

With neither available, the mic offers to download Vela's own model. Settings > Search turns
the feature off.

## Diagnostics (off by default)

Settings > Diagnostics > "Share diagnostics" keeps a short local log of what the app did:
searches, routes computed, parsing failures, navigation events. It exists so you can export it
and hand it to a developer.

- **Vela uploads nothing.** The log is a small file on your phone. It leaves only when you tap
  "Export debug session" and choose where to send it.
- **It can contain** your search terms, the start and end coordinates of routes, a drive's
  destination name, distance and time, GPS-gap markers, and for the reviews page Google's id
  for the place and how the page loaded. No account, no contacts, no continuous location trail.
- **Turning it off deletes the log.** An export rounds coordinates to about 1 km. "Redact
  places in exports" goes further for a report you mean to post publicly: coordinates round to
  about 10 km, and searches, destinations, links and place names become `[redacted]`.

## Trip recording

Settings > Diagnostics > "Save my trips (for replay)" is a second switch and more revealing than
diagnostics. A new
install asks on its first screens, with "Save my drives on this phone" and "Delete drives after
30 days" both on; installs from before October 23, 2026 keep the setting they had, and their
drives are not deleted until they turn the second switch on under Settings > Diagnostics.

- When on, Vela records the GPS trace of each drive to a file on your phone, so a trip can be
  replayed later to test turn-by-turn, or attached to a bug report.
- With "Delete drives after 30 days" on, a drive is deleted 30 days after it ended, checked at
  every launch and every drive's start.
- This is your exact movement, the most sensitive thing the app stores. Vela never uploads it.
  A trace leaves the phone only when you tap Share on a trip and choose where to send it.
- **Share trims the private ends first, and the dialog always opens on a trim.** At the distance
  you pick (200, 400 or 800 m), it deletes every recorded point that close to the start, the end,
  the recorded destination, and your Home and Work, along with the trip's name, the destination in
  the file header, the spoken directions at either end, and the start of the saved route line.
  Timestamps are rebased to zero. The middle of the drive is kept at full precision, because
  that is where a bug lives. The dialog shows what it removed, and the first remaining
  coordinate, before anything leaves the phone. The untrimmed file is the "0 m" choice, which you
  have to pick, and the copy on your phone is never modified.
- **Several trips at once** (Select trips > Share) go out as one zip, every trip trimmed at one
  distance. A trip too short to keep anything is left out, never sent untrimmed. At "0 m" every
  trip goes untrimmed.
- "Save to phone" writes a trip's full trace to a folder you pick on the phone.
- Recorded trips have Replay, Share, Save to phone, Rename and Delete in Settings > Diagnostics.

There is no traffic-sharing or location-sharing feature. If one is ever added it will need a
server and a new consent screen, and this file will change the day it ships.

*Something inaccurate here? Open an issue.*
