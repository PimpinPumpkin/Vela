# 8. Offline

## What you see

Settings > Offline maps has two ways to put data on the phone. **Download an area** puts a
frame over the map. Pan and pinch until it covers what you want, and the card under it shows
the size before anything downloads. A place, a route or a results list left open is hidden while
the frame is up and comes back when it closes. **Entire states & countries** is the catalog. One
tap on a state, province or country downloads everything Vela needs there under one progress
card, and one message says whether the region is ready or only partly there.

With that data and no connection, the map draws streets, names and buildings, businesses show
as pins, search finds places and typed addresses, a dropped pin gets an address, and a route
can be planned and driven with spoken turns and the posted speed limit. A globe with a slash
and a gray "Offline" in the search bar are the only sign. With text left in the bar, its clear
button takes their place, and a round globe under the category chips stands in. Tapping either
globe checks the connection again.

Anything only Google or a live feed can answer is absent, with no error shown: traffic,
reviews, photos, current opening status, transit directions, live departures. A transit stop
shows the last board seen there, with the time it was fetched.

The page runs top to bottom: the area download and its settings, Keep viewed places for
offline, Storage, Downloaded, then the catalog as one alphabetical tree. The tree reads its
hierarchy from the parentheses in the catalog names (`regionTree`), and a parent row
downloads its pieces one after another. A state the routing catalog lists in parts (California,
Texas) is offered as those parts, listed under United States with the other states. Its
whole-state file is listed only on a phone that has it, and that phone is not offered the parts.
Sizes are installed sizes, shown on each row.

## Where the data comes from

Every file is baked by this repository and hosted on GitHub releases
([chapter 2](02-data-and-rebakes.md)). [SPEC 7](../../SPEC.md#7-offline-data) lists every
manifest, rule and constant.

| Piece | On the phone | Format | Delaware |
| --- | --- | --- | --- |
| Routing | `obf/<id>.obf` | OsmAnd `.obf`, served raw | 8 MB |
| Place pack | `poipacks/<id>.db` | SQLite, zipped for the download | 23 MB (11 MB zipped) |
| Places archive | `places/<id>.pmtiles` | PMTiles of the open places layer | 45 MB |
| Basemap | `basemap/<id>.pmtiles` | PMTiles, OpenMapTiles schema | 21 MB |
| World floor | `basemap/world.pmtiles` | PMTiles, z0 to z7, no roads | about 11 MB, once |
| Glyph pack | `glyphs/` | the `map-fonts` zip, unpacked | about 200 MB on disk, once |

The folders sit under the storage root, internal or the SD card. Northern California, the
region that holds Davis and the Bay Area, installs at about 1.2 GB: routing 141 MB, the place
pack 401 MB, places and basemap archives 643 MB. In a large region the basemap is the largest
piece.

Road features (traffic lights, stop signs, crossings, speed humps, speed cameras) are one
small file per region in `files/roadfeatures`. The app fetches the file for the region it is
in the first time the map or a route needs it, while online. No download button does.

## How it is decided

### What a region download pulls

`MapViewModel.downloadRoutingGraph` runs the pieces in order under one card:

1. The routing file.
2. The place pack. A piece of a split country or state uses its parent's pack
   (`RegionPacks.packFor`). A shared parent pack over `AUTO_PARENT_MAX_MB` (600 MB zipped) is
   left for the row's Get places button, which names the parent and its size first.
3. The places archives, when Include places with downloads is on (the default).
4. The basemap archives, then the glyph pack and the world floor if they are missing.

Each piece runs under a foreground service, so a download outlives the screen and a swiped-away
task, and its card always has a Cancel. A file lands beside the installed copy, is checked (the
PMTiles or SQLite header, an obf over 1 KB) and only then replaces it, so a failed update keeps
the old file ([SPEC 7.4](../../SPEC.md#74-download-discipline)).

One message ends the download: `mapvm_region_ready` when every piece arrived,
`mapvm_region_incomplete` when one failed, which tells the user to tap Update. Nothing says
"ready" before the map is in, so nobody turns Wi-Fi off with places drawn on a gray map. A
piece the catalog has nothing published for counts as complete. A catalog that could not be
read counts as failed. The download reads the pack, places and basemap catalogs through
`manifestOrNull`, which gets 30 seconds and a second try and ignores the miss the map's own
lookups remember for 10 minutes; the empty list those lookups answer meanwhile would read as
nothing published and announce the region ready with no map.

The places and basemap catalogs are cut differently from the routing catalog. `archivesFor`
takes the archive with the region's own id, else every archive whose box center lies inside
the region, else the smallest archive covering the region's center. The same-id rule comes
first because the center rule alone also pulls parent and neighbor archives.

### What a picked area pulls

`downloadPickedArea` saves the framed box with MapLibre's own tile download, into MapLibre's
database, from two zoom levels out from the framing zoom through 14, the vector tiles' last.
The area has street detail whatever zoom it was framed at.

The size on the card is the tile count times the region's tile density, measured from its
basemap archive, else `AREA_TILE_KB` (110). Over `AREA_MAX_TILES` (60,000, about half of a
large US state) the card says to zoom in or take the whole region.

Tiles alone give a map with no routing or search. The card offers one of two additions:

- The region's grid cells the frame touches. This is the default where cells are baked.
- The whole region: the download above plus the region's building overlay
  (`overlays/<id>.pmtiles`). The card gives the region the size the routing offer and the
  Offline maps list give it, and the overlay's size apart ("plus about 662 MB of building
  outlines") while the overlay is not on the phone.

Where no place pack covers the area, the whole-region choice fetches places and addresses
from OpenStreetMap live, padded by `GEOCODE_PAD_DEG` (0.09 degrees, about 10 km each way).

### Grid cells

Cells are square tiles of one global grid, 0.5 degrees unless the region needs larger ones to
fit one release, clipped to the region. A tile that only touches the region at an edge or a
corner is not a cell. A re-bake keeps the region's cell size, so installed cells keep their ids
and keep updating. Each is a zip of its routing file, its place pack and its slice of the
region's places tiles ([SPEC 7.6](../../SPEC.md#76-grid-cell-downloads)). `CellStore` installs
the parts under the cell's id into the stores a region download fills, so routing, search and
the places layer read them with no code of their own.

Cells download one after another under the region card, and a cancel keeps the ones already
down. Downloaded lists them as one row per region. Downloading the whole region afterwards
removes its cells, or search would list each place twice. An update pulls the zip again.

Delaware is 10 cells and 48 MB installed, against 76 MB for the region's routing file, place
pack and places archive. Four trips across cell edges route within 2% of the distance over the
region file (`ObfCellsProbeTest`). Northern California is 150 cells; the largest is an 85 MB
download, 138 MB installed.

### Which region a point is in

A region's box is a rectangle and the region is not, so a neighbor's box often covers a point
its data does not reach. Vela ships the real boundary of every catalog region
(`assets/region_polys.json`, Geofabrik's polygons simplified to about 5 km, 350 KB).
`RoutingRegion.covers` asks `RegionPolys` first and uses the box only for a region with no
polygon. Among covering regions the smallest box wins.

Files already on the phone are indexed by box. That is why the router and the basemap pick
below run a second test against the data itself.

### Offline, or only Google off

```
offlineNow = the latched offline flag || no network by either test
googleOff  = offlineNow || Settings > Privacy > "Use Vela without Google"
```

Two tests say whether there is a network. Android's is a default network with internet
capability. Vela's own is `NetHealth`: an HTTP response in the last `FRESH_MS` (15 s) with no
unreachable host since. When Android reports no network, the flag latches only if, 3 seconds
later and once Vela's own traffic has gone stale, both tests still say no, so a Wi-Fi to
cellular handoff does not flash the indicator. The flag clears at once when the network
returns or any request gets a response. Tapping the globe asks Android to test the network again
and sends one HEAD request to the host of the remote settings file, never to Google.

The basemap pick is stricter: a network that never validated, such as a car Wi-Fi with no
data, also counts as offline.

A dead link is a third case: the phone reports a network, but Vela's own requests fail and
nothing answers, as behind a firewall that drops its packets. `NetHealth.linkDown` says so when a
request has failed to reach its host and nothing has answered since, for up to two minutes. A
failure counts when the host had no address, refused or timed out, or when the request failed
after 5 seconds, which is how a dropped packet ends. The offline flag does not latch on it. With
a region downloaded, a search answers from the downloaded places once the link has been dead for
2.5 seconds of its wait for Google, including a search started before the first failure, and a
route over a downloaded region is the on-device one when the open router has not answered in 2.5
seconds.
If anything answers during that wait, the link is back and both wait for the network as usual.

Google off still uses the network for everything that is not Google: streamed tiles, the
open routers and geocoder, Transitous boards. Offline uses nothing.

### Tiles while the map zooms

The map engine asks for the tiles of one zoom level at a time. When a pinch crosses into the next
level it cancels what has not arrived and asks for the next set, and past the last level of the
data it asks for the very same tiles again. On a slow connection a quick pinch could throw away
every download it started and begin the last one only when the fingers were still.

`TileKeeper` sits between the engine and the network. It lets up to 10 dropped downloads finish (3
with Low data mode), joins a repeated request to the one already under way, and holds a tile that
came too late for up to a minute in case it is asked for again. With 250 ms added to every reply,
the map was complete 0.4 s after a pinch, and 1.1 s without it (medians over 15 and 8 cities).

### Traffic as lines

Google sends its traffic as pictures, one per square of the map, with the bands already drawn at one
thickness. A map that stretches those pictures shows the bands swelling through a pinch and then
jumping to a thinner drawing a square at a time.

`TrafficTiles` answers the map engine from inside the phone. For each square it fetches Google's
four pictures one level closer and the map's own road tile, reads the color beside every road off
the pictures, and hands the engine the roads themselves, cut where the color changes. The engine
draws them like any other line, so their width follows the fingers and their place never moves.

- The squares of one level arrive together, up to 0.4 s after the first is ready, and the streets
  that level adds fade in over a quarter of a second.
- From zoom 15 in, nothing more is asked for: the same lines are drawn wider.
- Closures, crashes and roadwork are signs from zoom 9.
- Any square needs both Google and a road tile. With a downloaded region the road tile comes from
  the phone.
- A road OpenStreetMap lacks, or draws more than about 5 m from where Google does, can miss its
  color. Two carriageways too close to tell apart in the picture share one.

The rules and numbers are in [SPEC 6.3](../../SPEC.md#traffic-lines).

### The map with no signal

Online, the style always streams. `LocalBasemapTiles`, an interceptor in MapLibre's HTTP
client, answers a basemap tile request from a downloaded region file when the tile's corners,
padded by `EDGE_PAD_DEG` (0.05 degrees), lie inside that region's boundary and the file is a
full-depth bake (`FULL_MAP_ZOOM`, 14). The style never changes, so nothing reloads at the edge
of the data and no data is spent inside it.

The map and traffic layer can request dozens of tiles together during a pinch. They share
a [compact directory index](../../SPEC.md#reading-pmtiles-directories) so a large download
only needs one directory read for the whole group.

When streaming cannot work, `BasemapTileStore.installedFor` picks one archive to mount as the
map's source:

- Candidates are the installed archives whose box holds the view's center or a corner,
  smallest first. The pick asks each file whether its tile carries the road layer
  (`PmtilesReader.hasRoads` at `COVERAGE_PROBE_Z`, 12), because every archive has water and
  land cover tiles across its whole box.
- An archive is mounted, and the mounted one kept, while its roads reach the center tile, one
  of the eight around it, or a corner of the screen. One corner is enough, so a downloaded state
  stays drawn when another corner sits over a lake. A region that none of those points reach but
  that is on screen (it fills the top of the screen while the center is past its edge, or sits
  whole inside a wide view) is found by the tile in the middle of the part of its box on screen.
- The mounted one gives way when the center tile has none of its roads and another downloaded
  region's roads are there, so the region centered on screen is drawn while part of the view is
  still over the one the map came from.
- With another downloaded region on screen beside it (up to three in all), the map draws them
  together instead: the style's source points at the address `LocalBasemapTiles` answers from
  the files, as the car's does (below). A tile inside one region's boundary comes from that file;
  a tile across a border is read from every region whose file bounds meet it and joined into one
  tile (`MvtMerge`), so both sides draw. MapLibre holds requests to that address while it thinks
  there is no network, so `EngineOnline` tells it it is connected while the phone or the car
  draws from the files. Dial `offlineJoinRegions`.
- Where nothing qualifies and the camera is zoomed out under `offlineCachedStreetsZoom` (8),
  the world floor draws coastlines, borders and place names.
- From zoom 8 in, the map keeps its streamed source instead (`BasemapPick.CACHED`), and
  MapLibre's own tile cache draws what was seen online: the streets just looked at stay, and a
  street never seen shows only what a coarser cached tile holds there, often nothing. Under 8
  the world floor draws its deepest tiles, and a session at street zoom leaves few cached tiles
  that far out. This needs the glyph pack and the look's streamed style on the phone; without
  them, or with the `offlineCachedStreets` dial at 0, the world floor draws at every zoom.
- A swap reloads the whole style, crossing zoom 8 away from the regions included, so swaps are
  at least `BASEMAP_SWAP_COOLDOWN_MS` (2 s) apart.

Labels need the glyph pack on the phone, because a labeled tile never completes while a
remote font host fails to answer, so the streamed map held offline takes its fonts from the pack
too. The sprite is copied out of the APK for the same reason. The pack has a version, and a
phone holding an older one replaces it once on an unmetered network
([SPEC 7.5](../../SPEC.md#75-offline-basemap-rules)).

The car screen makes the same pick but cannot mount the file. It keeps the style's own tile
source and points it at an address that `LocalBasemapTiles` answers from the files: the region
whose boundary holds the tile, else the picked file, else the world floor, else an empty tile.
Inside the downloaded regions' boundaries that draws a neighbor too. That address never reaches
the engine's cache of streamed tiles, so away from the regions from zoom 8 in the car keeps the
streamed source instead, as the phone does, and the streets seen online draw on the car too. A
snapshot waits for every tile and fails whole on one that fails, so while the car's snapshots
draw the cache the tile hook answers a tile the cache lacks with an empty one. If the snapshots
still stop drawing, the car goes back to the world floor until the internet returns.
[Chapter 10](10-android-auto.md) has the rest.

The places layer (`PmtilesRegionStore.sourcesFor`) mounts every installed archive whose box
touches the view, nearest first, at most `MAX_MOUNTED` (8), minus any nested inside another,
which would draw the overlap twice.

A drive that starts with signal also saves the map along its route
(`OfflineMaps.saveRouteStrip`): the streamed tiles under the line at zooms 11 to 14, for the
first 150 km, and again for a new route at most once a minute. Only the newest strip is kept,
and it is not listed with the saved areas. Offline on that drive, while the view is within
600 m of the strip, the map keeps the streamed tiles, and so the strip, over a shallow
downloaded basemap (one baked a zoom short of 14), which draws no streets that close. Nothing
is saved on a metered network with Data Saver on. Settings > Offline maps > Save the map along
the route (on by default) turns it off and deletes the strip.

### Routing with no signal

Online the on-phone router is a fallback, and [chapter 5](05-routing.md) gives the order.
With no connection it is the only router. `ObfRouteEngine` runs OsmAnd's router over the
installed `.obf` files.

- A trip may cross files. Every installed file whose box meets the trip's padded box goes to
  the router together. Both ends must fall inside an installed box and within
  `ENDPOINT_SNAP_M` (2 km) of a road in the data, or there is no offline route.
- Avoid tolls, highways and ferries are applied from road attributes at calculation time.
  Walking and cycling use the same file.
- Region files carry OsmAnd's highway hierarchy for car and bicycle. With it, 148 km across
  Delaware takes 0.7 s and 71 MB on a Pixel 4a. Without it the plain search runs inside
  `MEMORY_MB` (256) and fails somewhere between 60 and 150 km on a dense network.
- One route, no alternates, no traffic. The arrival time is free-flow.

A drive on Google's route that leaves it with no signal is rerouted on the phone back onto that
route, to its first step about 3 km (`REJOIN_AHEAD_M`) past where the car left it, and keeps
Google's steps from there (`RouteRejoin`). When nothing can be planned the banner says "No
signal" and where the route is ([chapter 11](11-drive-chrome.md)).

The same files answer the posted speed limit under the puck (`currentRoadLimit`), from the
nearest road within `LIMIT_SNAP_M` (25 m). A derestricted or untagged road reads as blank.

### Searching with no signal

With no connection a typed query never goes to Google. It reads three things on the phone,
and [chapter 6](06-search.md) has the matching and ranking rules:

- The installed place packs, plus the small index an area save filled where no pack existed:
  place names and categories (`OfflinePoiStore`).
- The downloaded places archives, the ones the map draws, read in rings of tiles around the
  search point out to `MAX_RINGS` (12, about 3 km) (`PlacesArchiveSearch`).
- For a name and a number with no street word ("Кнеза Милоша 12"), only the houses with that number
  on the street of exactly that name within 60 km (`OfflineAddressStore.lookup`), ahead of the
  places unless one of them has that very name. A street typed in Serbian Latin is also tried in Cyrillic.
- For text that looks like an address, `OfflineAddressStore.geocode`, in four layers: the
  exact house number on the street, a position interpolated between the nearest mapped
  numbers, any mapped house on the street, then the nearest point on the street's centerline.
  Every street word has to be in the street's name, so the words are tried as typed and then
  with the last ones dropped (`streetWordTries`), and anything after a comma is left out. A
  town, a state, a ZIP or a half-typed last word ("Covell Bl") still finds the street.
- A pack's street id (`sid`) is a 63-bit hash of the normalized name, so the app reads it as a
  Long. Read as an Int it matches no address or centerline row.

The same readers answer online when Google is off or has refused a search. Where no archive is
downloaded at the search point, the archive the map streams there is read over HTTP range
requests: one index fetch, cached, then a batch of tiles per ring, out to `MAX_RINGS_STREAMED`
(8 rings, about 2 km), since every ring costs data. A kind of place is kept near the search
point, so a downloaded region across the country does not answer
([SPEC 5.6, When Google refuses a search](../../SPEC.md#when-google-refuses-a-search)).

A pack is one SQLite file per region. Street names are stored once and the millions of
address and centerline rows point at them by number, so a whole-state pack answers as fast as
a small one.

OpenStreetMap tags few businesses with an address, so an offline row borrows one: the nearest
mapped house within `REV_ADDR_M` (60 m), else the nearest street within `REV_STREET_M`
(150 m). The city, state and ZIP come from the neighbors: `localityNear` takes the most common
answer among the nearest `LOCALITY_VOTERS` (7) pack places within about 650 m. It only
completes a bare street line, or extends a bare place name the answer starts with ("Davis"
becomes "Davis, CA 95616"), so it never swaps one town for another.

### Tapping a place with no signal

A pin from the open places layer carries its category, address, phone, website and hours in
the tile, and the sheet shows them. A pin tapped before, online, also opens the Google
listing it resolved to then (500 links in `open_place_links.json`). The links are dropped on
a new app build and when a region's archive is updated, because a rebake can move the rows.

With Keep viewed places for offline on (the default), a place opened online is saved with what
was loaded for it (`PlaceCache`, 400 places for 30 days), and offline the sheet fills from
that copy. Nothing is saved while Use Vela without Google is on. Viewed Street View panoramas
are kept the same way, up to 150 MB.

A dropped pin, a tapped house number or a building takes its address from the phone's earlier
lookups (`PinAddressCache`, 30 days), else the downloaded address packs: a mapped house within
60 m, else a number estimated between two mapped houses on the street, else the street alone
([chapter 6](06-search.md#where-the-data-comes-from)).

A transit stop shows the last board fetched there (`TransitBoardCache`, the newest 48 stops)
with its fetch time. Stop icons come from the last 24 areas viewed online
(`TransitStopCache`). [Chapter 9](09-transit.md) has the details.

### Storage, the SD card and deleting

The Storage row "Saved areas & map cache" counts MapLibre's database, the building overlays,
the basemap archives, the glyph pack and the road features. "Offline places" counts the place
packs and the places archives.

MapLibre keeps saved areas and the browsing cache in one SQLite file, and deleting rows does
not shrink it. Every saved-area delete and every Clear map cache ends by packing the database
(`OfflineMaps.packDatabase`).

With an SD card mounted, the page offers to store downloads on it (`StorageLocation`). The
move waits while a download, an update or a drive runs, and needs the data's size plus 64 MB
free on the target. It carries the folders in `FOLDERS` and MapLibre's database, checks each
file's length, and deletes the source only when every file has copied. Voices, speech models, road features and
caches stay internal. With the card chosen and missing, the app uses internal storage and the
page says so. A settings backup leaves the storage choice out, so importing one never points
the stores at a volume that does not hold the files.

Deleting a region removes its routing file, its cells, its places and basemap archives, and
its place pack unless another installed piece shares it. Delete all offline data removes
every saved area and installed file, the building overlays, the road features, the UK fuel price
file and the glyph pack. It then sweeps the store folders for anything left, such as an archive
whose id left the catalog, clears the browsing, place and Street View caches and packs the
database. Voices and speech models stay.

### Updates and patches

Every manifest row carries a revision, and the phone records the revision each file came
from. Opening Offline maps compares them (`refreshRegionUpdates`) and puts Update on a region
whose routing, places or map is behind. A piece that never arrived counts too, so Update
finishes a download that was cut short. One tap (`updateRegion`) refreshes the place pack,
the places archives, the basemap archives, then the routing file.

The place pack takes a row-level delta when the manifest has one from exactly the installed
revision, applied in one transaction and checked against the manifest's row counts before it
commits. The bake diffs rows with their counts, since a pack repeats some rows, and publishes a
delta only after applying it to a copy of the old pack the way the phone does. A places or
basemap archive takes a patch on the same condition (`PmtilesPatch`). Anything else, and the
routing file always, is downloaded whole beside the installed file and replaces it only when
complete. A replaced routing file is reopened at the next route or limit lookup.

A rebaked archive changes little. Kentucky over seven days moved 1.3% of its tiles, and the
patch was 4.4 MB against a 183 MB archive. The patch is applied in place, with the header
written last, so an interrupted apply leaves the old archive intact. A fingerprint over every
tile must then equal that of a fresh download, or the region is downloaded whole. The tiles a
patch replaced stay behind as dead bytes. Past a fifth of the file `PmtilesCompact` rewrites
the archive without them, with no network. MapLibre keeps an archive's directory in memory by
its path, so a whole download or a compaction goes under a new file name and the map mounts it
as a new source. A patched file keeps its name, and the map shows the old revision of it until
the app restarts. [SPEC 7.3](../../SPEC.md#archive-patches) has the format.

Update downloaded regions sets what happens unasked: Never on its own, On Wi-Fi (the
default), or On Wi-Fi and mobile data, where "Wi-Fi" means a network the system calls
unmetered. An Android phone's hotspot tells the devices on it that it is metered, so a car stereo
on one never updated on "On Wi-Fi". "Include metered Wi-Fi", under that choice, counts any Wi-Fi.
On an automatic setting `maybeAutoPatch` runs a minute after start, every 3 hours by
the clock (a car stereo's sleep does not stop it), when a working network appears, when Wi-Fi joins
while a whole file waits, 30 seconds after a drive ends and when the setting changes, at most once in 20 hours, and
skips a drive in progress. It brings every installed places archive, basemap archive, place pack
and routing file with a newer bake up to date, fetches any places or basemap archive a region
should have and lacks, and pulls newer grid cells. A routing file installed before revisions
were recorded counts as older than any bake. A file takes its patch when one fits.
Otherwise it downloads whole, the same way Update does, on any network the setting allows,
except a metered one under Data Saver or a satellite link, where the file waits for a later pass. A bake publishes no patch over a third of the archive,
which a rebake after a change to the bake script usually is. A whole download needs 1.3 times
the file's size free, shows the download card with its Cancel, and after a failure is tried
again a day later, then 2, 4 and at most 7 days apart until a newer bake comes out. Under the
same heading, "Update all" with the count does every region that has an update, one after
another, the same as each row's own Update button. A row with an update shows what its Update
downloads, the patch's size when one fits the installed file and the whole file's otherwise, and
"Update all" shows the total. Each installed region's row ends with the date of its newest
installed bake, across the routing file, the place pack and the places and basemap archives, so
an update to any one of them moves it, by a patch or a whole download. The places archives are
rebaked weekly and the routing files every 90 days, so the date is usually the places bake. A
pack's revision is a counter, so the app keeps the pack's bake date beside it
([SPEC 7.3](../../SPEC.md#73-freshness)).

The places and basemap catalogs are cached for an hour (`MANIFEST_TTL_MS`), so a process that
lives for days still sees a new revision. An update check asks the server, which answers "not
changed" in place of a list the phone already has. The routing catalog is also written to disk on
every fetch (`RegionCatalog`), so installed regions still list with no signal.

## Limits

- Transit directions need Google's page or the Transitous planner, so there are none
  offline.
- The highway hierarchy is not used for a trip across two region files, a trip over grid
  cells, a walk, a file downloaded before it was baked, or a region where the bake could not
  add it (18 of the 447 routing files baked in October 2026, Mexico, Poland and Turkey among
  them). Those use the plain search, which fails on long routes. Updating the region fixes the
  fourth case.
- Offline steps have no lane diagram. Lane guidance comes from the online router.
- Road features need an online visit, so a region never looked at or driven in while online
  has no traffic lights or stop signs. The list that maps a point to its file is held in
  memory only, so an app started with no connection draws none even with the file on the
  phone. Bundling the file with the region download would fix both.
- Address interpolation takes the nearest house numbers on any street of that name in the
  pack, so where several towns share a street name the estimate can land in the wrong town.
- A dropped pin's estimated number needs the street's own centerline within 250 m, under the
  name its houses carry. The packs hold no OSM interpolation lines, so a block mapped only by
  one gets no estimate unless its two end houses qualify.
- A borrowed city and ZIP is a vote. A place just across a town or ZIP line from most of its
  neighbors can be given theirs.
- The Storage rows do not count the small place and address indexes an area save fills where
  no pack exists, and Delete all offline data leaves them.
- Deleting a region leaves its building overlay and road features. Only Delete all offline
  data removes those.
- House numbers from the address overlay are streamed only, so they are missing offline.
- Offline search reads the places archive only out to about 3 km. Past that only the OSM place
  pack answers, and OSM lacks whole chains. A per-region name index baked beside the archive
  would reach the whole region.
- The UK fuel price file is not part of a region download. Offline it is whatever the phone
  last fetched, and prices stop showing two days after that.
- A phone that has never fetched the catalog shows an empty catalog offline.
- Away from the downloaded regions the offline map has only what MapLibre cached online: 50 MB,
  least recently used out first, and only tiles of OpenFreeMap's snapshot the phone saw last.
  On the car's snapshots a tile the cache lacks is blank, with no coarser tile in its place.
