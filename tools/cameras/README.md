# Traffic camera list

Builds `app/src/main/assets/cameras/traffic_cameras.bin`, the list behind the Traffic cameras layer
([SPEC 4.9c](../../SPEC.md#49c-traffic-cameras)). Most rows come from a road agency's own published list; four lists made by others add
live streams of road offices, border crossings and views of cities, beaches, airports and railways. No key is needed, and the pictures
are never copied: the app asks the operator's server when someone opens a camera.

```
./build_all.sh                                  # everything below, about an hour and 25,000 requests
python3 sources.py run all                      # each source's list into extra/; the same for the other three adapter files
python3 sources_europe.py run cz_plzen          # one source again; `list` names them all
python3 verify.py --repoll 60                   # asks three cameras of every source, six before one is called dead: out/verify.csv
./rebuild.sh --without a,b                      # the list that ships + extra/ -> the new list and its places, checked, into the app
```

| File | What it does |
|---|---|
| `sources.py`, `sources_americas_asia_pacific.py`, `sources_europe.py`, `sources_middle_east.py` | One small adapter per source. A failing one only loses its own rows |
| `verify.py` | Asks a sample of every source as the app asks, and writes which work, which are dead and which servers refuse Vela's name. A camera that plays only in its own country is never called dead from elsewhere |
| `build.py` | Merges. The list that ships is the base, so a source nobody runs again keeps its rows; `--replace a,b` takes sources from `extra/` alone, `--fresh` leaves the base out |
| `build_places.py` | The countries, regions and cities of the browse list |
| `check_list.py` | Stops a list with broken rows, an address twice, a camera outside `countries_in.txt` or the places of another list, and names the countries that lost a tenth |
| `http_hosts.py` | Names the servers that have no https in the app's `network_security_config.xml` |
| `host-rules.csv` | What was seen on single servers: dead, a stream where a picture is listed, the same over https, only inside one country (`region-hosts.tsv` in the app) |
| `countries_in.txt` | The countries whose cameras are in the list |

`rebuild.sh` asks no camera and takes half a minute; it needs `numpy` and `shapely`, and once the outlines and cities it keeps in `cache/`. It
replaces the app's files together, and only when the check passes. Nothing here runs in CI.

**One camera or two?** The same address is the same camera. So is a camera of another source within 30 m with a similar name, or within 8 m and of
the same kind, unless both names state a direction and the two differ. A stream or a clip takes the place of a still picture of the same camera,
but one that plays only in its own country never takes a picture everybody can see. Two addresses of one source are two views of one
pole, but a stream or a clip also takes the place of a still picture that its own source had in the list before.

The list of 2026-12-22 was written with `--without trafikoa,les-trafficvision,les-atcs-bandung,les-atcs-palembang,les-cctv-wonosobo,les-iowa_dot`:
none or almost none of the six asked worked that day. `verify.py` found 188 of the other sources working, 12 with one camera in three that did
not answer, and 5 that play only in Taiwan. `kytc` answers only inside the United States, so it was kept without a check.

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

### Added on 2026-12-22

`robots` = the server's robots file asks machines to stay away from the list or the pictures. Vela keeps no copy: a phone asks for one picture
when its owner opens that camera. The adapters read each list once.

| Source | Country | Operator | License or terms |
|---|---|---|---|
| `alertcalifornia` | United States | ALERTCalifornia, UC San Diego (lookout cameras) | **CC BY-NC-ND 4.0: non-commercial, no changes**, credit "ALERTCalifornia, UC San Diego" |
| `hko` | Hong Kong | Hong Kong Observatory, weather photos | **free with credit, non-commercial**; robots |
| `foto-webcam.eu` | Alps | foto-webcam.eu | **imprint: links welcome, content is not to be copied** |
| `gieat` | France | motorway clips of the State's program, on viewsurf.com | none for the clips; **viewsurf.com forbids reuse of its site**; robots |
| `webcamera.pl` | Poland, Slovakia | WebCamera.pl (its own pages, with their player) | its terms do not speak about links |
| `feratel`, `southtyrol-odh` | Alps, Spain | Open Data Hub, South Tyrol | CC0 for the feratel and Dolomiti Superski records, others as listed; robots on feratel's picture server |
| `osm-webcams` | Europe, South Africa | the operators OpenStreetMap names, found by [open-webcam-atlas](https://github.com/jaydenbarnescs-tech/open-webcam-atlas) | ODbL, (c) OpenStreetMap contributors |
| `usgs-river`, `noaa-buoycam` | United States | US Geological Survey, NOAA buoys | public domain |
| `txdot-live`, `msdot`, `ny511`, `cars-in`, `cars-ks`, `cars-ne`, and more rows of `la511`, `nvroads`, `cars-co`, `mt511`, `sd511`, `pe511` | United States, Canada | the road agencies of Texas, Mississippi, New York, Indiana, Kansas, Nebraska and others | none stated |
| `itsvideo.arlingtonva`, `arlingtontx.gov`, `houstontranstar.org`, `info.kingcounty.gov`, `its.kirklandwa.gov`, `gis.redmond.gov`, `maps.cityofloveland.`, `nps.gov` and 13 more with a server's name | United States | cities, counties and parks with a public camera layer on ArcGIS Online, found once and without an adapter | none stated |
| `mlit-river`, `mlit-river2` | Japan | river cameras of the ministry (MLIT) and the prefectures | the government's standard terms, with credit |
| `kr-gits`, `kr-asan`, `kr-yeosu`, `kr-gumi`, `kr-gwangyang`, `kr-jecheon` | South Korea | Gyeonggi province and five cities | none stated |
| `tw-thb`, `tw-freeway`, `tw-wra`, `tw-taipei`, `tw-newtaipei`, `tw-tainan`, `tw-kaohsiung`, `tw-taichung` and 7 counties | Taiwan | Highway Bureau, Freeway Bureau, Water Resources Agency, cities and counties | Taiwan's Open Government Data License |
| `bpjt`, `bandung`, `id-*` | Indonesia | toll road authority, Bandung, Cirebon, Indramayu, Kuningan, Rembang, Temanggung | none stated |
| `qld-flood`, `nsw-maritime` | Australia | QLDTraffic, Transport for NSW | CC BY 4.0 |
| `nz-horizons` | New Zealand | Horizons Regional Council | none stated |
| `cl-dgac` | Chile | civil aviation authority (its own pages) | none stated |
| `dopravniinfo`, `plzen` | Czechia | national traffic information, City of Pilsen | none found |
| `autostrade-video`, `astm-motorways`, `infoviaggiando` | Italy | motorway companies | none found |
| `lombardia-pc` | Italy | the operators listed by Lombardy's civil protection | none stated |
| `arpa-fvg` | Italy and neighbors | ARPA FVG, OSMER | CC BY 4.0 |
| `bison-fute` | France | Bison Fute, the State's road information | none found |
| `essex-highways` | United Kingdom | Essex County Council | none stated |
| `tfl-jamcam` (clips now) | United Kingdom | Transport for London | "Powered by TfL Open Data" |
| `vegvesen`, `vegvesen-video` | Norway | Statens vegvesen | NLOD, with credit |
| `hak` | Croatia | HAK, Croatian Auto Club | none stated; positions from OpenStreetMap (ODbL) |
| `amsbih` | Bosnia and Herzegovina | AMSBIH auto club | none stated |
| `zdw-krakow` | Poland | regional roads of Lesser Poland | none stated |
| `itraffic` | South Africa | SANRAL, i-traffic | none stated |
| `meteogalicia`, `fgc`, `euskadi`, `la-palma` | Spain | Galicia's weather office, Catalonia's railways, Basque Country, La Palma | open data with credit, CC BY 4.0, CC BY 4.0, open data; robots on the lists of the first two |
| `dwd` | Germany | Deutscher Wetterdienst | open data, with credit |
| `oulu`, `oebb`, `geneve-infomob`, `afbn`, `cita-live`, `netmadeira` | Finland, Austria, Switzerland, Luxembourg, Portugal | City of Oulu, OeBB, Geneva, Gotthard road, CITA, netmadeira.com (its frame for other sites) | none stated |
| `kahramanmaras`, `kabaduz`, `uludag`, `ordu`, `afyon`, `nevsehir`, `denizli`, `kayseri`, `erzincan`, `kastamonu`, `resadiye`, `tr-towns`, `enka-istanbul` | Turkey | municipalities, a resort, a company | none stated; robots on ENKA's. In June 2026 the data protection authority told cities to take down live views that show faces or plates, so some of these may go |
| `kyrgyztelecom`, `elcat-kg`, `saima-kg` | Kyrgyzstan | telecom companies' public camera pages | none stated |
| `oi-qaragai`, `amirsoy`, `az-resorts`, `gudauri`, `paralimni-beaches`, `eg-redsea`, `ma-surf`, `kuredu` | Kazakhstan, Uzbekistan, Azerbaijan, Georgia, Cyprus, Egypt, Morocco, Maldives | resorts, beaches and a municipality, on their own pages | none stated |
| `iraq-shrines`, `qom-shrine`, `dagdusheth`, `sa-haramain` | Iraq, Iran, India, Saudi Arabia | shrines' and a temple's public broadcasts; the two mosques as shown by the State's channels, on a contractor's server | none stated; the contractor's terms were not found |

Places in Turkey, Kyrgyzstan and a few resorts have no published position: the camera stands at the named place in OpenStreetMap, up to some
hundred meters off, for junctions in Kahramanmaras up to 2 km. `astm-motorways` and `hak` are placed by kilometer or junction, about 1 km.

Lists made by others. The addresses in them are the operators' own.

| Source | List | What it adds | License |
|---|---|---|---|
| `les-*` | [Live-Environment-Streams](https://github.com/william-ricchiuti/Live-Environment-Streams) by William Ricchiuti | live streams of road and city offices in Virginia, Maryland, Louisiana, Hawaii, Seattle, Norway, Hesse, Taiwan and Indonesia | CC BY 4.0 |
| `southtyrol-odh` | [Open Data Hub](https://opendatahub.com), South Tyrol | mountain and ski views | CC0 for the open part |
| `atc-borders` | alltrafficcams.com | border crossings in south-east Europe | none stated |
| `worldwatcher` | [worldwatcher.live](https://worldwatcher.live) | live views of cities, beaches, nature, airports and railways, played from YouTube | none stated |
