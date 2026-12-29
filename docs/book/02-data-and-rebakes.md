# 2. Data and rebakes

## What you see

Nothing, when it works. The offline map, the places on it, offline routing and search, speed
limits, stop signs, the camera layer, toll prices and UK fuel prices come from files this
repository builds and hosts as GitHub release assets. They are rebuilt on a schedule. A phone
picks up a new build by streaming it, by patching or replacing a file it downloaded, or by
offering Update on a region in Settings > Offline maps.

While a downloaded region updates, the card shows one of three states:

- a percent, while a small update or a whole file downloads;
- "Writing the places update" (or map update) with no percent, while a small update is written
  into the file and checked. The check reads the whole file, which takes minutes on a slow head
  unit;
- "The small update did not fit. Downloading..." with a percent from 0, when the check fails.

## Where the data comes from

Each dataset has its own release and manifest and is rebuilt without an app update. The files
exist nowhere else, so nothing may delete these releases
([chapter 12](12-releases.md#the-other-releases-are-data-hosting)).

| Dataset | Built from | Release, manifest | Rebuilt (schedule job) | How a phone gets a new build |
| --- | --- | --- | --- | --- |
| Places on the map | Overture Places, AllThePlaces, OpenStreetMap | `places-overlays`, `places-overlay-manifest.json` | A seventh of the catalog daily (`places-slice`), so each region weekly | Streamed. A download is patched or replaced |
| Offline basemap | OpenStreetMap, through planetiler | `basemap-tiles`, `basemap-manifest.json` | 30 days (`basemap-a`, `basemap-b`) | Downloaded only, then patched or replaced |
| World floor, zooms 0 to 7 | Natural Earth, through planetiler | `basemap-tiles`, `basemap-world.pmtiles` | By hand (`world-lowzoom.yml` with `publish: true`) | Once, with the first basemap download |
| Offline routing | OpenStreetMap, through OsmAndMapCreator | `obf-regions`, `obf-manifest.json` | 90 days (`obf-us`, `obf-a`, `obf-b`), staged | Whole file, on Update |
| Place packs (offline search) | OpenStreetMap | `poi-packs`, `poi-pack-manifest.json` | 30 days (`poi-a`, `poi-b`) | Row-level delta or the whole pack |
| Road features (traffic lights, stop signs, crossings, speed humps, speed cameras) | OpenStreetMap | `road-features`, `road-features-manifest.json` | 30 days (`roads-a`, `roads-b`) | The file for the region you are in, again when `updatedAt` changes |
| Station tables, behind the `osmStations` switch ([chapter 9](09-transit.md#stations-from-osm)) | OpenStreetMap | `osm-stations`, `osm-stations-manifest.json` | 30 days, baked by the road features jobs from the same extract (`roads-a`, `roads-b`) | With the region's offline download, and with the switch on for a region whose transit stops you view; again when `updatedAt` changes |
| Grid cells, a region in square pieces (0.5 degrees, larger for a big region) | OpenStreetMap and the region's places archive | `cells-<region>`, with `cells-manifest.json` on `grid-cells` | 30 days (`cells-us`, `cells-a`, `cells-b`) | The whole cell when `rev` is newer |
| Surveillance cameras | DeFlock's camera nodes in OpenStreetMap | `flock-cameras`, `flock-manifest.json` | Its own cron, Mondays 08:17 UTC | At app start when `version` is newer |
| Toll prices | Each toll road's published rate chart, and its lines from OpenStreetMap | `tolls`, `tolls-manifest.json` | Its own cron, Mondays 09:41 UTC (`tolls.yml`), published when it changed | At app start when the manifest has a newer version; a copy ships in the app |
| UK fuel prices | The UK government's Fuel Finder, through matthewgall/fuelfinder-archive | `fuel-gb`, `fuel-gb-manifest.json` | Its own cron, hourly at :23 (`fuel-gb.yml`), published when the source changed | When a UK gas station needs a price, checked again at most every 3 hours |
| Buildings, where OSM has gaps | Microsoft building footprints (ODbL) | `building-overlays`, `building-overlay-manifest.json` | 90 days (`buildings-us`, `buildings-world`, `buildings-chunk`) | Streamed. A saved copy is never refreshed |
| House numbers, where OSM has none | OpenAddresses | `address-overlays`, `address-overlay-manifest.json` | 90 days (`addresses`) | Streamed |
| Speed limits without a routing download | OpenStreetMap `maxspeed` | `maxspeed-overlays`, `maxspeed-overlay-manifest.json` | 90 days (`maxspeed-a`, `maxspeed-b`) | Streamed |
| Map fonts | Google Sans Flex over Roboto over Noto | `map-fonts` (one zip), also unpacked to GitHub Pages | By hand (`scripts/build-map-fonts.sh`) | From Pages online. The zip comes with the first basemap download |

Not in the table:

- Speech models (`asr-models`) and Piper voices (sherpa-onnx's own `tts-models` release) are
  fixed files.
- `tts-runtime`, `obf-runtime`, `obf-tools`, `cronet-runtime` and `map-engine` hold build inputs.
  `cronet-build.yml` adds the newest Chrome for Android stable build to `cronet-runtime` daily at
  06:20 UTC. The app's pin follows a week later ([chapter 12](12-releases.md)).
- `painted-roads` holds one developer test bake of road markings
  (`scripts/bake-painted-roads.sh`), read only behind an adb dial.
- `routing-graphs` holds the retired GraphHopper graphs. Nothing rebuilds it and no current
  build reads it; it stays hosted for old app versions. A current build deletes old graphs at
  first launch (`LegacyGraphs.purge`).

### Catalogs

Regions come from four files in `tools/` that share ids.

| Catalog | Rows | Used by |
| --- | --- | --- |
| `routing-regions.json` | 462 | Everything baked from a Geofabrik extract (each row carries its `pbf_url`) |
| `places-regions.json` | 451 | Places, with its own boxes |
| `overlay-regions.json` | 361, in groups `us`, `world`, `chunk` | Buildings |
| `address-regions.json` | 52 | House numbers |

The routing catalog has every country-level extract Geofabrik publishes, plus sub-areas for the
countries Geofabrik divides (groups such as `germany-sub`) and four parts of Texas that Vela
cuts itself (`texas-sub`). Twelve whole-country and whole-state rows carry `skip_obf: true`.
Their sub-area rows cover them, so the routing, basemap and grid-cell bakes skip them and the
places catalog leaves them out. A workflow matrix holds at most
256 jobs, so the catalog bakes in halves or sets.

Each manifest URL has a Gradle override for local testing (`-PplacesManifestUrl` and the rest,
in `app/build.gradle.kts`). The signed remote settings can move any of them, or every file under
the releases at once, without an app update
([SPEC 11.4](../../SPEC.md#114-the-projects-own-links)).

## How it is decided

### One bake at a time

The bakes have no schedules of their own. They share the repository's 1,000 GitHub API requests
an hour with CI, and overlapping bakes would spend them and fail the app releases and each other
with HTTP 403.
`bake-conductor.yml` runs hourly at :05 (`scripts/bake-conductor.py`) over
`tools/bake-schedule.json`. Each hour it:

1. Settles the run it started last. Failed regions are retried alone, at most `maxRetries` (3)
   times a cycle. A run where only the manifest merge failed is rerun.
2. Publishes the staged routing manifest if it is ready.
3. Starts nothing while a workflow in the schedule is running or queued, or with fewer than
   `reserve` (400) API requests left this hour.
4. Otherwise starts one bake: a pending retry, else the most overdue job. A job is due
   when `everyHours` have passed since its last good run.

The conductor's run never fails. Its record is `state.json` on the `bake-conductor` release.
A bake started by hand is fine; the conductor sees it running and waits. A new bake or cadence
is an edit to the schedule file.

Three small jobs keep crons of their own: the camera dataset and the toll prices weekly, and the
UK fuel prices hourly, because that source changes twice a day. The fuel and toll jobs read what
they last published as a plain download and upload nothing while their source is unchanged, so
most runs spend no API request. The camera job publishes only a full answer: when Overpass gives
none, or one under 90% of the published count, the published file stays
([chapter 3](03-cameras.md#where-the-data-comes-from)).

### The daily seventh of places

The places catalog is sorted by id and cut into seven slices by `index % 7`: 64 or 65 regions
each. Each slice is due six and a half days after its last bake started, so a bake that started
late in the day does not push next week's later. The conductor bakes the slice for today's UTC
weekday first (Monday is 0), then the one that has waited longest. A day it misses, behind
another bake, is caught up at the next free hour instead of waiting a week. OpenStreetMap is
the one source anybody can correct, so a fix there reaches the map within a week. The whole
catalog is not baked daily because every rebake offers the archive again to everyone who
downloaded the region. Each bake reads the newest Overture release and AllThePlaces run.

### Routing goes through staging

The routing bake writes `obf-manifest-staging.json`, which no phone reads. Only the manifest is
staged: each region's file is overwritten in place as it bakes, and the live `obf-manifest.json`
is what offers Update and lists new regions. The conductor copies staging over live once all
three routing jobs finish a clean cycle (every region baked, retries included) and staging passes
four checks: no live region is missing, no `rev` goes backwards, every row's file is on the
release, and at least one region is newer. The replaced manifest is kept as
`obf-manifest-previous.json`; copying it over the live name is the rollback.

A cycle that runs out of retries with regions still failing is not clean, and nothing is
published. It becomes clean when each of those regions has been baked since, for example by a
dispatch of that one region after a fix: the conductor sees a file newer than the cycle's last
attempt.

The bake indexes roads only, from an extract that `osmium tags-filter` has cut to about a third
of its bytes to fit a 16 GB runner. An extract with more than 250 MB of roads (`OBF_SPLIT_MB`)
is cut into strips, indexed strip by strip and joined. The highway-hierarchy shortcuts
([chapter 5](05-routing.md)) go in last; a region where that step fails ships without them.

### How a bake runs

A plan job builds the matrix from a catalog, one job per region bakes and uploads its own file,
and a last job publishes the manifest. The rules that keep a bake from failing:

- A rebake overwrites the same asset names. A new generation is forked only when a file format
  changes.
- Every OSM extract comes through `scripts/fetch-pbf.sh`, which survives a Geofabrik that
  redirects in a circle or to a path that is not there, reads the region's dated files from
  Geofabrik's listings (in the region's own folder, or beside its `-latest` file) when it must,
  and cuts a region out of a bigger extract (below).
- A request with no answer is tried four times, 10, 20 and 40 s apart plus a random few seconds.
  Geofabrik refuses some of GitHub's runners outright, so a refused connection is tried only once
  more and the job fails. The conductor retries the region on another runner
  ([SPEC 7.3](../../SPEC.md#73-freshness)).
- The places bake fails a region whose OpenStreetMap extract will not download, so the release
  keeps its last archive and the conductor retries it. A region is never published without
  OpenStreetMap's businesses.
- Tools are pinned: planetiler 0.10.2 for the basemap; tippecanoe 2.79.0, go-pmtiles 1.31.2 and
  DuckDB 1.5.4 for places.
- The basemap bake does not transliterate names: a street with no English name keeps its local
  name, as in the streamed tiles. Planetiler's own transliteration made Hebrew streets read as
  Turkish (issue #738). Every region archive has been rebaked without it except the whole-Texas
  file, which is no longer rebuilt.
- The places read of Overture is pruned on its `bbox` column. A filter on the geometry reads
  every place on earth: on Kentucky the scan took 504 s that way and 3.7 s on `bbox`.
- A release asset must stay under 2 GiB. A basemap archive that reaches it is rebaked one zoom
  shallower, and the phone uses an archive shallower than `FULL_MAP_ZOOM` (14) only offline.

What a places archive carries is [chapter 1](01-places.md). The other bake rules are in
[SPEC 5.2](../../SPEC.md#52-the-places-bake) and [SPEC 7](../../SPEC.md#7-offline-data).

### A region Geofabrik does not publish

Geofabrik divides some countries and one US state into sub-extracts and leaves the rest whole.
A catalog row can instead be cut from another row's extract:

```
"pbf_url": "cut:<parent id>:tools/region-cuts/<id>.poly"
```

`fetch-pbf.sh` downloads the parent and runs `osmium extract` with the polygon. Every bake
already takes its extract from that script, so a cut bakes like any other region, and its box
in every manifest is the polygon's box. The catalog format and the osmium options are in
[SPEC 7.2](../../SPEC.md#a-region-cut-from-a-bigger-extract).

Four rules for drawing the polygons of a split:

- The outer edge is the parent's own polygon. The parts then hold what the parent holds, and
  no part's box reaches past the parent's.
- Neighbors overlap by a few kilometers, so a trip near a seam routes inside one part.
- Seams follow administrative lines, which keeps a town in one part.
- The places bake reads a region's box, and the phone picks an installed places archive by
  its box. A seam is therefore drawn to keep one part's box off another part's cities, or
  that part's places archive carries them too.

Texas is the first. Whole, it was a download of about 2.1 GB. Its four parts follow county
lines and hold 31% (North Texas, around Dallas-Fort Worth), 26% (East Texas and the Gulf
Coast, around Houston), 31% (Central and South Texas, around Austin and San Antonio) and 14%
(West Texas and the Panhandle) of the state's OpenStreetMap nodes. They are not equal because
no seam cuts a metro area. The whole-state files stay on the releases for the phones that have
them and are no longer rebuilt for routing, the map and places. The boundaries and the
measurements are in [SPEC 7.2](../../SPEC.md#texas-in-four-parts).

A part is listed in the app once the routing manifest carries it, so its place pack, places,
basemap, road features and grid cells are baked first. A part downloaded before its own places
and basemap archives exist would pull the whole state's.

### Grid-cell boundaries

Grid cells cover the region's land. A tile that only touches the region polygon at an edge or a
corner, or lies in a bay of it, is not a cell. A re-bake keeps the cell size the region already
has, so installed cells keep their ids. The clipping and cell-size rules are in
[SPEC 7.6.1](../../SPEC.md#761-grid).

### How a manifest is published

For places, basemap, grid cells and station tables the manifest is derived from the files on the
release (`scripts/repair-places-manifest.sh`, `repair-basemap-manifest.sh`,
`merge-cells-manifest.sh`, `repair-osm-stations-manifest.sh`).
GitHub cancels a job that is pending in a concurrency group when a newer run joins, so a merge
job that folded its own run's entries into the old manifest could be canceled after its archives
were uploaded. The repair keeps the old row for an unchanged archive (the same size, and not
uploaded after the row's `rev`), builds a new row for anything else, and lets the run's own
entries win. Running it twice changes nothing, and the next run repairs a merge that never ran.

The other workflows still replace rows by id in the old manifest, serialized by a concurrency
group. Road features reads the old manifest through `gh_retry` and fails the merge when it
cannot, so a dropped download never publishes one run's rows alone; the others start from an
empty list whenever the download fails.

### Road features

A road-features file is one gzipped list per region of traffic signals, stop signs, level
crossings, speed humps and fixed speed cameras, each a point and a kind
(`scripts/road_features_tsv.py`). A row also carries the orientation of the road its node sits
on, 0 to 179 degrees, which is how the drive tells the stop sign on your road from the one on the
cross street. Only roads a car drives count, because a stop line's node is often shared with a
crosswalk that runs along the main road. A sign on a node where several roads meet takes the
most minor road's orientation. A sign tagged `stop=all`, or one whose minor roads cross, has none
and is judged on distance alone. A signal tagged `traffic_signals=level_crossing` is written as a
crossing: it guards the tracks, not a junction, so it never counts as a light before a turn.
How the drive reads the file is in
[SPEC 4.9](../../SPEC.md#49-road-furniture-cameras-and-alerts).

Each region job of the bake also writes the region's station table from the extract it has
already downloaded ([chapter 9](09-transit.md#stations-from-osm)). A table that fails is a
warning, and the region's road features still publish.

### Toll prices

`tolls.yml` runs `scripts/build-tolls.py` over `tools/tolls/roads.json`, which lists each priced
road with its lines from OpenStreetMap in the direction of traffic. Highway 407 ETR publishes its
rate chart as a web page, and the weekly run reads it. The A-25 and A-30 toll bridges in Quebec
publish theirs as PDFs, so their rates are written into the list by hand, each period with its
source and its last day.

A rate read from a page holds for 60 days (`VOUCH_DAYS`) from the run that read it. A period with
more than 30 days left and unchanged rates is kept as it was, so a quiet week publishes nothing.
A page that answers with something the script cannot read fails the run, since the parser needs
fixing. A page that does not answer ends the run green and the published file stays. Either way
a road whose page stops answering has no price 60 days later, never an old one. How a route is
priced from the file is in [chapter 5](05-routing.md) and
[SPEC 4.3](../../SPEC.md#43-avoids-walking-and-cycling).

### UK fuel prices

Google's keyless search gives US gas stations a price and UK ones none. The UK government's
Fuel Finder publishes every forecourt's prices, but its site refuses connections from outside the
UK, GitHub's runners among them, and its API needs a personal key. `fuel-gb.yml` therefore tries
the site, logs the refusal, and takes the copy matthewgall/fuelfinder-archive republishes on
GitHub. `tools/build-fuel-gb.py` trims it to brand, position, four prices (E10, E5, standard and
premium diesel) and the time of the newest report, about 150 KB gzipped for some 8,100
forecourts, and drops placeholder prices outside 100 to 250 p. A source whose newest price is
more than 3 days old, or that cannot be fetched, ends the run green with a warning and the
published file stays. When the newest published price is over 36 hours old the run opens an
issue on the repository, once, and the next fresh publish closes it: the archive is one
person's project and the only source a GitHub runner can reach.

The phone downloads the file the first time a UK gas station without a price shows up in
results, on a place sheet or in the car's results, and checks the small manifest again at most
every 3 hours. A Google place counts as a UK gas station by the type and country Google's reply
carries, which read the same in every app language; an open-data place, which has neither, by its
category and position. That position test leaves out the Republic of Ireland, which Fuel Finder
does not cover, and keeps Northern Ireland, which it does, so a phone in Dublin never downloads
the file.

A gas station takes the nearest forecourt within 75 m. A forecourt of the place's own brand wins
when it is at most 25 m farther, so a Tesco forecourt beside an Esso goes to the Tesco listing,
while a supermarket shop on another brand's forecourt takes that forecourt. The text reads
"172.9p/E10 · 199.9p/B7"; the map bubble shows the petrol price.

Stations report a price only when it changes, so an old report is often still the price, and the
place sheet says how old it is ("Updated 3 days ago"). A station whose newest report is more
than 21 days old shows nothing, and a file whose newest report is more than 2 days old shows no
prices at all, because then the archive has stopped. The rules and constants are in
[SPEC 5.8](../../SPEC.md#58-uk-fuel-prices).

### Which region a point is in

A region is picked by the polygon its extract was cut with, because a bounding box also covers a
neighbor's land. `scripts/region-polys.py` simplifies the `.poly` file Geofabrik publishes beside
each extract to about 5 km and writes `app/src/main/assets/region_polys.json`. A cut region's
polygon is the file in `tools/region-cuts/`, written as it is.
`RegionPolys.covers` answers from it. For an id with no polygon (the building catalog, or a row
added since the script last ran) the stores fall back to `RegionPolys.boxCovers`. Among covering
regions the smallest box wins. `RegionPolysTest` fails when a catalog id has no polygon, so
rerun the script after adding a row.

A download is offered for the smallest covering region unless a larger covering one is already
on the phone (`RegionPick`). Someone who downloaded a whole state before it was offered in
parts keeps using it and is not asked to download a part.

An extract that crosses the antimeridian reports a box from longitude -180 to 180, which read
literally covers every point in its latitude band. A house-number overlay with such a box would
hide the basemap's own house numbers across the band. `boxCovers` therefore rejects a box 350
degrees wide or more (`WORLD_SPAN`) unless it is also at least 120 degrees tall (`WORLD_BAND`),
which is the world floor. For the `alaska` row `scripts/clamp-bbox.py` also cuts the east edge
to -129.9.

### How your phone picks up a new build

Streamed data (places, buildings, house numbers, speed limits) is read by HTTP range requests
against a fixed URL. A rebake replaces the file there. The reader notices on its next read,
because the file's length changed, and opens the new file before reading on. Tiles the map
already cached from the old file stay until the map's tile cache drops them; Settings > Offline
maps > Clear map cache forces it. The places and basemap stores cache a
manifest for 60 minutes (`MANIFEST_TTL_MS`), so a long-running app still sees a new bake. Between
starts a manifest is kept with the server's ETag (`Manifests`): the map uses the kept copy at once
and asks behind it whether the file changed, and a download or an update check asks first. A new
region is therefore on the map one start after the phone first hears of it.

Downloaded data stays as downloaded until it is updated. That includes the map you see online: a
downloaded basemap archive answers tile requests where it covers them (`LocalBasemapTiles`). Each
store records the installed revision (`revs.json`), and `MapViewModel.refreshRegionUpdates`
compares it with the manifests when Offline maps opens and after any download. A region's row
shows Update when its place pack, its routing file, or a places or basemap archive whose box
center lies inside the region is newer, or when one of those archives never finished
downloading. One tap refreshes the place pack, then places, then the map, then routing.

What counts as newer:

- Places, basemap, routing and grid cells: `rev` is the UTC bake date, `YYYYMMDD`. Two bakes on
  the same day share a `rev`, so the second is never offered to a phone that has the first and
  no patch is built between them.
- Place packs: `rev` counts up by one per bake.
- Road features and station tables: `updatedAt`, compared with the stamp stored beside the file.
  The manifest is read again every 6 hours.
- Cameras: `version`. `FlockCameras.refresh` runs at app start and downloads the dataset when
  it beats both the downloaded copy and the one bundled in the APK ([chapter 3](03-cameras.md)).
- Toll prices: `version`, the same way (`TollFile.refresh`).
- UK fuel prices: the manifest's `fileSha256`, compared with the stored manifest's.

### Patches

A week of OpenStreetMap edits changes little of a region: on Kentucky, 1.3% of the tiles and 3.2%
of the bytes, a 4.4 MB patch against a 183 MB archive. So the places and basemap bakes publish a
patch against the old archive.

- The bake applies the patch to a copy of the published archive and publishes it only if the
  copy has the new archive's fingerprint and the patch is under a third of the archive.
- It then deletes the region's older patches (`scripts/prune-patches.sh`). Only the patch from
  the revision before is ever named in the manifest, and a release holds at most 1,000 files:
  one stale patch per region per bake filled the places release, and new regions could no longer
  upload.
- The phone applies it in place (`PmtilesPatch`). It appends the changed tiles and a rebuilt
  directory, checks the fingerprint, and only then rewrites the header, so an interrupted apply
  leaves the old archive readable.
- A patch applies only when the installed `rev` equals its `fromRev`. Otherwise, or on a
  fingerprint mismatch, the whole file is downloaded over the installed copy, which stays until
  the new one is complete.
- Replaced tiles stay in the file as dead bytes. Past a fifth of the file
  (`DEAD_LIMIT_DIVISOR`) `PmtilesCompact` rewrites the archive without them.
- Place packs have their own delta, a small SQLite file of rows to delete and insert, published
  only when it is under half the pack. `PoiPackStore.applyDelta` checks every table's row count
  against the manifest before committing.

### Automatic updates

Settings > Offline maps > "Update downloaded regions" sets `RegionUpdates.Mode`: "Never on its
own", "On Wi-Fi" (the default, meaning an unmetered network as the system reports it) or "On
Wi-Fi and mobile data". When the mode allows the current connection, the app checks a minute
after start, every 3 hours, and 15 s after a validated network appears. A check that read the
manifests is not repeated for 20 hours (`AUTO_PATCH_EVERY_MS`). Nothing runs during navigation.

The pass takes every installed places archive, basemap archive, place pack and routing file with
a newer bake, and downloads again any grid cell with a newer bake (a cell is a few MB). A file
applies its patch when one starts from the installed revision. A file with no such patch, or
whose patch does not apply, downloads whole over the installed copy, on an unmetered network
only; on "On Wi-Fi and mobile data" over mobile data it waits for the next pass on Wi-Fi. A
failed whole download is tried again after 1, 2, 4 and then 7 days, until a newer bake. A tap
on Update tries the patch first in every mode. Each attempt is logged under `VelaDelta`.

The patch format and thresholds are in [SPEC 7.3](../../SPEC.md#archive-patches). Downloading
and deleting regions is [chapter 8](08-offline.md).

## Limits

- A wrong row in a source dataset lives until the next bake, from a week for places to 90 days
  for routing, buildings, house numbers and speed limits. Fixing it in OpenStreetMap is the
  durable route.
- Overture publishes about monthly. In between, the weekly places rebake refreshes only the
  OpenStreetMap and AllThePlaces parts.
- A routing region that fails all its retries holds back the Update offer for every routing
  region until it is baked. Dispatching the missing regions with `staging: true` makes the
  cycle clean, and the conductor publishes the staged manifest at its next hourly run.
  Otherwise the next cycle is 90 days later.
- Routing files have no patch, so a routing update is always the whole file, and an automatic
  one waits for Wi-Fi. A places or basemap patch exists only from the previous revision, so a
  phone two rebakes behind takes the whole file.
- A building overlay saved with an offline area and the world floor are never refreshed. The
  font zip is replaced only when an app update raises `GlyphPackStore.PACK_VERSION`.
- UK fuel prices depend on one person's archive repository while the government's site refuses
  GitHub's runners. If the archive stops, the runs warn, and two days later the app shows no UK
  prices until it starts again.
- A toll rate lasts 60 days from the last weekly run that read its road's rate page
  (`VOUCH_DAYS` in `scripts/build-tolls.py`). A page that stops answering leaves that road with
  no price after that, never an old one.
