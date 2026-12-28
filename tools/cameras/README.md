# Traffic camera list

Builds `app/src/main/assets/cameras/traffic_cameras.bin`, the list behind the Traffic cameras layer
([SPEC 4.9c](../../SPEC.md#49c-traffic-cameras)). Most rows come from a road agency's own published list; four lists made by others add
live streams of road offices, border crossings and views of cities, beaches, airports and railways. No key is needed, and the pictures
are never copied: the app asks the operator's server when someone opens a camera.

```
python3 sources.py run all      # each source's list into extra/, about 15 minutes at one request a second per server
python3 build.py --check        # asks three cameras of every source, leaves out a dead source, writes the list
python3 build_places.py         # the countries, regions and cities of the browse list, after every build.py
```

The list of 2026-12-22 was written with `--without trafikoa,les-trafficvision,les-atcs-bandung,les-atcs-palembang,les-cctv-wonosobo,les-iowa_dot,les-caltrans,les-deldot`:
none of the three asked worked that day. `kytc` answers only inside the United States, so it was kept without a check. A failing source only
loses its own rows. `python3 sources.py run <name>` runs one again. Nothing here runs in CI.

## File

A gzip of tab-separated text. The first line is `#vela-cameras 1 <count> <yyyymmdd>`, then one camera a row:
`lat lng kind refresh source country name url`. `kind` is `s` (a picture), `h` (an HLS playlist) or `p` (a web page with a live view), then
an optional way to the picture: `~mp4` (a clip the agency keeps replacing), `~mjpeg` (an endless stream of pictures), `~b64json` (JSON with
the picture in it), `~jsonpick` (`<listing>#id=<camera>`, a listing that names the picture's current address) or `~jsonurl` (JSON that names
the address: with `h` a stream, the first `.m3u8` in it, else the first `.mp4`; with `s` the last picture), then an optional `~geo` (the camera
plays only inside the row's country, and only a phone there is offered it), then an optional view that is no road: `^city_street`, `^beach_nature`, `^airport`, `^rail` or `^other`. `refresh` is how often the agency says it changes, in seconds.
`TrafficCameraDataset` reads it. `countries.tsv` has the ISO codes the page lists need.

`camera_places.bin` beside it is `#vela-camindex 1 <count> <yyyymmdd>`, then
`level id parent name lat lng zoom live still camera [home]` per row: `c` a country, `r` a region or `t` a city, the place it sits under, the zoom that
shows its pins, how many of its cameras show moving pictures (video, clips, `~mjpeg`) and how many do not, the row of one live camera in it, -1 for none, and
where it has any the `~geo` cameras: `TW:12:340` = 12 live and 340 still ones that play only in Taiwan.
City names and positions are GeoNames' (CC BY 4.0), region outlines Natural Earth's (public domain).

## Sources

The license is the one the agency states for its camera data, where it states one.

| Source | Country | Agency | License |
|---|---|---|---|
| `ab511`, `mb511`, `nb511`, `nl511`, `ns511`, `on511`, `sk511`, `yt511` | Canada | the provinces' and Yukon's 511 sites | none stated |
| `calgary-open` | Canada | City of Calgary | Open Government Licence, City of Calgary |
| `drivebc` | Canada | DriveBC, British Columbia | Open Government Licence, British Columbia |
| `quebec511` | Canada | Quebec 511, Ministry of Transport (short clips) | CC BY 4.0 |
| `toronto-rescu` | Canada | City of Toronto | Open Government Licence, Toronto |
| `ak511`, `az511`, `ctroads`, `drivenc`, `fl511`, `ga511`, `id511`, `la511`, `ne511`, `nvroads`, `pa511`, `udot`, `wi511` | United States | the 511 sites of Alaska, Arizona, Connecticut, North Carolina, Florida, Georgia, Idaho, Louisiana, New England, Nevada, Pennsylvania, Utah and Wisconsin | none stated |
| `algo-al` | United States | Alabama, ALGO Traffic | none stated |
| `austin-tx` | United States | City of Austin | public domain |
| `caltrans` | United States | California, Caltrans CWWP2 | none stated |
| `cars-co`, `cars-mn` | United States | Colorado and Minnesota 511 | none stated |
| `deldot` | United States | Delaware, DelDOT | none stated |
| `il-dot`, `travelmidwest` | United States | Illinois DOT and Travel Midwest | none stated |
| `iowa-dot` | United States | Iowa DOT | none stated |
| `lexington-ky` | United States | Lexington, Kentucky | none stated |
| `mi-midrive` | United States | Michigan DOT, Mi Drive | none stated |
| `modot` | United States | Missouri DOT | none stated |
| `mt511`, `sd511` | United States | Montana and South Dakota 511 | none stated |
| `nddot` | United States | North Dakota DOT | none stated |
| `nmroads` | United States | New Mexico DOT (plain http only) | none stated |
| `seattle-sdot` | United States | Seattle DOT | none stated |
| `tripcheck` | United States | Oregon DOT, TripCheck | none stated |
| `txdot` | United States | Texas DOT | none stated |
| `wsdot` | United States | Washington State DOT | none stated |
| `digitraffic` | Finland | Fintraffic, Digitraffic | CC BY 4.0 |
| `tfl-jamcam` | United Kingdom | Transport for London, JamCams | TfL's open data terms, on the Open Government Licence |
| `autostrade` | Italy | Autostrade per l'Italia | none stated |
| `dgt-es` | Spain | DGT, national access point | none stated |
| `malaga`, `sct-catalunya` | Spain | Malaga and Catalonia's traffic service | none stated |
| `madrid-city` | Spain | City of Madrid | none stated |
| `vigo` | Spain | City of Vigo | ODC-BY |
| `trafikoa` | Spain | Basque Country, Trafikoa (left out: did not answer on 2026-12-22) | CC BY 4.0 |
| `vegagerdin` | Iceland | Icelandic Road Administration | none stated |
| `hk-td` | Hong Kong | Transport Department, data.gov.hk | data.gov.hk terms, free reuse with credit |
| `sg-datagov` | Singapore | Land Transport Authority, data.gov.sg | Singapore's open data terms |
| `nsw-livetraffic` | Australia | Transport for NSW, Live Traffic | none stated |
| `nzta` | New Zealand | NZ Transport Agency | none stated |
| `kytc` | United States | Kentucky Transportation Cabinet and TRIMARC | none stated |

Lists made by others. The addresses in them are the operators' own.

| Source | List | What it adds | License |
|---|---|---|---|
| `les-*` | [Live-Environment-Streams](https://github.com/william-ricchiuti/Live-Environment-Streams) by William Ricchiuti | live streams of road and city offices in Virginia, Maryland, Louisiana, Hawaii, Seattle, Norway, Hesse, Taiwan and Indonesia | CC BY 4.0 |
| `southtyrol-odh` | [Open Data Hub](https://opendatahub.com), South Tyrol | mountain and ski views | CC0 for the open part |
| `atc-borders` | alltrafficcams.com | border crossings in south-east Europe | none stated |
| `worldwatcher` | [worldwatcher.live](https://worldwatcher.live) | live views of cities, beaches, nature, airports and railways, played from YouTube | none stated |
