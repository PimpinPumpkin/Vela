# Vela FAQ

Short answers to what people ask first. [PRIVACY.md](../PRIVACY.md) has the request-by-request
detail, and [the book](book/README.md) explains each subsystem: what decides which places
show, when the data is rebuilt, how a route is put together.

## Are the shops and restaurants on the map Google's?

Not by default. Settings > Places > "Place icons on the map" has three choices:

- **Vela data** (the default): the businesses on the map come from open data baked into
  Vela's own map files, plus the shops mapped in OpenStreetMap. Panning around asks Google
  nothing, and in a downloaded region it works with no connection.
- **Google**: the map's businesses come from Google, fetched once each time you stop panning.
- **Both**: Vela's data draws the map and one Google request tops it up with whatever it
  lacks. Where the two describe the same shop, Google's pin wins, because its coordinate is
  usually the storefront.

Whichever you pick, **searching** and **tapping a place for its hours, reviews and photos**
still go to Google, unless you are offline in a downloaded region or have turned on "Use Vela
without Google" (below). Settings > Places > "Look up tapped places on Google" turns off the
lookup for places tapped on the map: the sheet then shows what the open data carries (name,
type, address, and often phone and hours).

## What does each part of the app use?

| What you see | Where it comes from | Reaches Google? | Works offline? |
| --- | --- | --- | --- |
| The map itself: roads, buildings, labels, house numbers | OpenStreetMap, served as vector tiles by OpenFreeMap, or from a downloaded region | Never | With a downloaded region |
| Businesses on the map | Vela's baked open data (Overture, AllThePlaces, OpenStreetMap), or Google, or both: your choice | Only in Google or Both mode | Vela data mode, in a downloaded region |
| A place's hours, reviews, photos, phone | Google, when you tap the place | Yes | No; the tile's own name, type and address still show, and often its phone and hours |
| Suggestions while you type | Google's own autocomplete, and a Google search for a typed house address none of its suggestions places near the map; the open Photon geocoder too for text that starts with a house number; your recents, saved places and downloaded regions on the phone | Yes (the typed text), when online | Your own history, and addresses in downloaded regions |
| Search | Google, when you submit it; offline, Vela's own place and address data for the region | Yes when online | Yes, within a downloaded region |
| Dropping a pin, tapping a house number or a building | Google names the spot, as its own dropped-pin card does; the downloaded address packs, then OpenStreetMap's Nominatim, when Google is off or does not answer. A spot looked up in the last 30 days is named from the phone | Yes, that one point, unless Google is off or the phone already knows the spot | A spot looked up before, and addresses in downloaded regions; otherwise the pin drops without a street name |
| Driving routes | Google's own route, so it knows about traffic and closed roads. The turn-by-turn instructions are put on it from OpenStreetMap: the open OSRM router's where its roads match, and the open Valhalla server's for the stretches that differ. If Google does not answer, the OSRM route. Offline, the router on your phone | Yes, the trip's start, end and stops, unless Settings > Privacy "Live traffic only when I tap" is on and you have not tapped Show traffic | Yes, with a downloaded region, without traffic |
| Walking and cycling routes | Open routers on OpenStreetMap data. Google's walk is used only when it is much shorter, with street names from the map | A walk asks Google once for comparison | Yes, with a downloaded region |
| Live traffic and arrival times | Google | Yes | No. You still get a route and an estimate without traffic |
| Reroutes while driving | The same as planning, with a short deadline; the phone's own data when there is no signal | Yes, your current position (as long as Google is on) | Yes |
| Speed limits, traffic lights, stop signs, level crossings | OpenStreetMap, baked per region: the lights, signs and crossings in a small file per region, the limits streamed online and in a downloaded region offline | Never | Lights, signs and crossings once their region's file is on the phone; limits with a downloaded region |
| Surveillance and speed cameras | OpenStreetMap and DeFlock, bundled or baked | Never | Yes |
| Live road alerts (police, accidents, hazards, closures, jams) | Waze (`InsightsServingExternal`), read-only S2 grid tile queries with an automatic guest session and app-generated install ID (no GPS trail or driving telemetry) | Google-owned; off when "Use Vela without Google" or "Live Waze alerts" is off | No |
| Fuel prices on gas stations | US: Google, in the search reply. UK: the government's Fuel Finder data, from a file Vela hosts | US: as part of the search. UK: never | UK: the last file downloaded |
| Transit departures | Transitous, an open GTFS service; the stop's Google page where Transitous has no coverage | Only for that fallback | The last board seen at a stop, marked with its time |
| Transit directions | Google; Transitous' own planner when Google is off, has nothing, or has only a walk | Yes, unless Google is off | No |
| Satellite view (off by default) | Esri World Imagery; Google's imagery for close zoom where Esri's stops short, often at zoom 17 to 19 outside towns | Only those close-ups | No |
| Traffic overlay (off by default) | Google's traffic tiles | Yes, while it is on | No |
| Street View | Google | Yes | No |

There is no Vela server in that table, no account and no telemetry of Vela's own. The exact
requests are in [PRIVACY.md](../PRIVACY.md).

## Can I use Vela without Google at all?

Yes. The first run asks, and **Settings > Privacy > "Use Vela without Google"** is the same
switch afterward. It turns off every request to a Google host: places on the map come from Vela's own data, search uses OpenStreetMap and the regions
you have downloaded, routes come from the open routers, and nothing else asks Google (no
Street View, no traffic overlay, no satellite close-ups, no reviews or photos). Download the region you live in under Settings > Offline
maps and the map, search, addresses, routing and navigation all work with no signal too.

What you keep: the map, search by name and address, turn-by-turn navigation with voice, speed
limits, cameras, stop signs and lights, transit departure boards wherever Transitous covers the
stop, saved places and offline routing.

One exception you can turn off: a short Google Maps link someone sends you (`maps.app.goo.gl/...`)
only says where it points when Google's link shortener is asked. Vela asks it once, with no
cookies, then opens the place with the open sources. Switch off **"Open shared Google Maps
links"** under the same setting to refuse those links instead. Shared lists can't open without
Google either way.

What you lose: reviews, photos, Google's opening hours, live traffic and routes that know
about it, live Waze crowd alerts and Evade police (fixed plate cameras and speed cameras still work), Street View, Google's transit directions (the open planner still answers), the
satellite close-ups, and the businesses only Google knows about.

Closing that gap takes servers Vela does not run yet: its own router and geocoder, and a source
of live traffic, which no open dataset has for city streets. Reviews have no open source near
Google's size, and popular times none at all. The roadmap's [Less to Google](../ROADMAP.md#less-to-google) section
says what each piece would take.

The individual switches (Place icons on the map, Look up tapped places, Live traffic
re-checks, the traffic overlay) still exist. This switch sits above them and does not change
them.

## Why is a shop missing, or in the wrong place?

In Vela data mode the businesses come from open datasets, and they are not perfect. Two
things are worth knowing:

- **A shop pinned in the parking lot** usually means the source put it at the middle of the
  property rather than at its door. Vela prefers OpenStreetMap's position when the same shop
  is mapped there, so fixing it in OpenStreetMap fixes it in Vela, and in every other map
  that uses OSM.
- **A missing shop** is a gap in the data. Adding it to OpenStreetMap is the lasting fix.
  Switching to Both fills the gap from Google right away.

## Why does the app talk to Google at all?

A phone with no Google Play Services cannot run Google Maps, and the open datasets fall
short on search, reviews, hours and live traffic. Vela asks Google's public web endpoints
the way a logged-out browser does: no account, no API key, no server in the middle.
[PRIVACY.md](../PRIVACY.md) lists what each request carries.

## What is marked "experiment"?

Settings label experiments as such, and they are off by default. Today that is "Tap places
while driving" (Settings > Navigation), which works but is newer and rougher than the rest.

## Does Vela work on a phone with no Google services?

That is what it is for. It runs on GrapheneOS, CalyxOS, /e/OS and any other de-Googled
Android, with no Play Services and no microG.

## Why can't Vela find me indoors?

Vela asks Android for your position, and on a phone with no network location only GPS
answers. GPS often cannot get a fix indoors. On GrapheneOS, turn on Network location in
Settings > Location > Location services. Vela shows a tip with a button to that page when no
position has come after a few seconds. PSDS, in the same settings, makes the GPS lock faster
outdoors.

## Why is the voice I picked not the one I hear?

Directions are spoken in the directions language, by a voice of that language. That is Vela's
own language unless Settings > Appearance > "Directions language" picks another one. A Spanish
voice with directions in English is kept but not used, and its row in the voice library says
so. Set the language, or the directions language alone, to Spanish and the voice speaks.

## Where do updates come from?

GitHub releases, through Obtainium, the F-Droid repo or a manual APK. There is a weekly
stable channel, published in [PimpinPumpkin/Vela](https://github.com/PimpinPumpkin/Vela/releases),
a nightly one in [PimpinPumpkin/vela-nightly](https://github.com/PimpinPumpkin/vela-nightly/releases),
and a canary channel for testers in
[PimpinPumpkin/vela-canary](https://github.com/PimpinPumpkin/vela-canary/releases). Following or
watching the main repository on GitHub brings the stable only, one release a week.
The in-app updater follows the one you pick under Settings > About > "Update channel". Every
channel is signed with the same key, so switching never needs a reinstall.
Since October 22, 2026 a release carries one APK per chip type beside an all-in-one one;
almost every phone wants `vela-maps-arm64.apk` (about 70 MB instead of about 120). Obtainium, the
F-Droid repo and the in-app updater pick the right file themselves.
