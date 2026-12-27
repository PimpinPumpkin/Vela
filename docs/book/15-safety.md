# 15. Safety notes

## What you see

Every covered place gets a row on its sheet: its level ("Low crime", "Moderate crime", "High crime") or a comparison such as
"Higher than the US average", then the area and the kinds that make up most of it. Where there are too few reports for a level it
reads "Crime reports". Tapping it opens the safety page: a summary, one row per category with its level and the ratio, "Not tracked here" for a category the source
does not publish, the busiest hours when the source records a time of day, the period and the data's name, and a plain
disclaimer. A route card shows the same row for its destination. **Settings > Places > Safety notes** turns it all off.

## Where the data comes from

- **Street level, England, Wales and Northern Ireland.** `data.police.uk`, one request per month for the last 12 months,
  at most three at a time, over a box 450 m either side of the place. The newest published month is read from
  `crime-last-updated`, asked once per session and kept 6 hours.
- **Other point and district sources.** Open city and national datasets, each wired to the area it covers
  (`SafetyProfiles`), several in North America, Europe, Asia-Pacific and Latin America.
- **Europe by region .** Eurostat's police-recorded offences table (`crim_gen_reg`, keyless) answers 31 countries
  by NUTS region: Germany by district (400), Spain, Italy and Portugal by province, Poland, Romania, Sweden, Austria and the
  rest by county or province, years 2021 to 2024. The outlines are bundled (66 KB gzipped, no request to find the region) and
  one small request refreshes the figures. Violence is homicide plus assault, Robbery is robbery, Vehicle is theft of a
  motorized land vehicle; Theft and Pickpocketing stay disabled because the table has only general theft. Each region is read
  against its own country's rate, never against another country's, because countries count offences differently.
  City sources listed first (Zurich, Basel, the Czech, Danish, Finnish, Irish, Norwegian and Polish cities) keep their answer.
- **Eight more countries by area .** Official tables by prefecture, state, municipality or metropolitan area now answer
  Victoria (79 local government areas), Japan (47 prefectures), Taiwan (368 townships), Canada (40 census metropolitan areas), Sweden
  (290 municipalities), Brazil (5,319 municipalities), India (36 states and territories) and Mexico (32 states), about 1.9 billion
  residents in all. Each table is bundled (190 KB gzipped together); a place finds its area by a bundled outline or one keyless lookup
  that is cached, so panning costs nothing. Every kind a table lacks stays off: Japan feeds Violence only, Taiwan feeds Robbery, Vehicle
  and snatch thefts, Brazil feeds Violence and Vehicle. Figures are one year (India is 2022, the newest NCRB release) and are read
  against the same table's own state or national rate. Where a city source exists (Rio, Sao Paulo, the six Mexican cities, Toronto,
  Montreal, Vancouver, Ottawa) it is listed first and keeps its answer. Spain (433 municipalities, the first half of 2026), Malaysia (132 areas) and Costa Rica (84 cantons) joined the same day, then Colombia (1,118 municipalities), Peru (1,769 districts), South Korea (226 districts), Chile (341 comunas), Singapore (30 police centers), the Australian Capital Territory (109 suburbs) and Buenos Aires city (15 comunas). A table with only general theft shows a "Theft" row, never "Pickpocketing". Uruguay (19 departments) and the Northern Territory (25 areas) followed, and a place inside a big park such as Central Park now reads the neighborhood around it. The crime tables bundle 739 KB gzipped in all.
- **Western Australia by police district.** The state's terms allow personal use of its figures, so none is bundled: when a place
  there is opened, the phone reads the police's monthly workbook (3.7 MB) and asks the state's boundary service for the district
  (`WaPoliceSource`). The parsed year stays in memory for a week and the answer on the phone for 30 days. Only the residents of the
  15 districts are in the code, from the Australian Bureau of Statistics (CC BY 4.0).
- **Scotland by council area .** Police Scotland's open workbook of recorded crime by ward, summed to the 32 council areas for April 2024 to March 2025
  (violence, robbery and vehicle theft), against the Scottish rate, with the ONS mid-2024 residents and the council outlines bundled (139 KB gzipped). Glasgow, Edinburgh and Aberdeen read their
  council; a point within 600 m of an outline edge reads the nearest council. The page words it as "council area level".
- **New Zealand by territorial authority .** NZ Police's victimisations of the 12 months to October 2026 (assault, robbery, vehicle theft, theft from a person), taken from the
  policedata.nz dashboard's own crosstab download, against the national rate, with Stats NZ residents and outlines bundled (116 KB gzipped); Auckland, Wellington City, Christchurch City and the
  rural districts read their authority, with the 600 m edge rule. The dashboard omits victimisations with an unknown area, so the figures are counts of located victimisations. The page words it as
  "territorial authority level".
- **Europe by municipality or district .** Eleven countries now read their statistics office's own table instead of the wide Eurostat region: Finland (308 municipalities, 2025), Norway (340 of 357,
  the yearly average of 2024 and 2025; the 17 smallest are suppressed by Statistics Norway), Denmark (99 municipalities, 2025), Germany (400 districts, 2025), Poland (380 districts, 2025) and Portugal
  (308 municipalities, 2025), 65 to 156 KB gzipped each; the second round added Ireland (564 Garda station areas, 2025, from the CSO and the Garda sub-district outlines), Czechia (6,254 municipalities, 2025, from the
  police crime map, 477 KB gzipped), Belgium (565 communes, 2025, from the Federal Police per-commune reports), Lithuania (60 municipalities, 2025, from the Ministry of the Interior's open data) and Slovenia
  (58 administrative units, 2024, from the police open data; a district level). A place reads the smallest outline that holds it, so a city inside a surrounding district reads as the city, and a point within 600 m of an edge
  reads the nearest unit. Each table keeps only the kinds whose unit rows add up to within 1 percent of the national total, so Germany shows general theft and Portugal no pickpocketing. The kinds differ by
  country and each is read against its own national rate: Norway's violence group includes threats and robbery, Poland counts only fights, beatings and homicide. The page words it as "municipality level"
  or "district level" (Garda stations read "Garda station area level"). Units are named the way English text names them ("Kaunas", "Trakai district", "Bochnia County", "Brussels"), with the official native name kept out of sight, and an Irish station area with no station is joined only to a neighbor in its own county. Not built: Austria, Switzerland, Italy, Slovakia, Hungary and Latvia, because no
  official table of offences by unit below the region exists in a form that can be read.
- **Estonia and South Australia .** Estonia reads the police's daily open-data file of offences (500 m cells,
  pickpocketing, bicycle and vehicle theft, robbery; no violence kind). South Australia reads a bundled per-suburb table built
  from South Australia Police's file and Census 2021 residents, with the suburb found by the Bureau of Statistics' keyless
  ArcGIS lookup.
- **Districts in twelve more countries.** `DistrictLevels` puts a finer bundled table in front of a source that stays, or gives a country its
  first one: India (728 districts, 2022), Mexico (2,469 municipalities, 2025; they also answer the six cities whose live file left its
  address), Argentina (527 departments, 2025), Italy (106 provinces and 108 large municipalities, 2025, pickpocketing on its own), Bogota
  (20 localities, 2025), Bangladesh (8 divisions, 2024), the Philippines (17 regions, 2024), Punjab in Pakistan (34 districts, 2020), the
  Dominican Republic (32 provinces, 2025), Panama (13 provinces, 2025), Indonesia (34 police areas, 2024) and Thailand (23 of 77 provinces,
  2024). Japan reads the municipality: every kind in Fukuoka, Kanagawa and Kyoto prefectures, thefts only in 31 others. Where a country
  publishes no residents by unit they are WorldPop's estimate for 2025 over the outline, and the attribution says "estimated".
- **Russia, Kyrgyzstan, Honduras.** Russia reads a bundled table of its 83 regions, all registered crimes, 2022 (the newest open
  figures; the year stands in the row). Kyrgyzstan reads its regions, all registered crimes, 2025. Honduras reads its 298
  municipalities, homicides only, asked from the National Police's statistics form when a place there is opened: one request for the
  whole country covering the last twelve full months, kept for a day, and the municipality is found on the phone. The police figures
  are not in the app; `hn_municipalities.json` holds names, outlines and residents. `tools/crimeworld/build_districts.py` writes the
  three tables.
- **A table that covers one part of crime** (`AreaData.only`: "thefts only", "violent crimes only", "all crimes together") says so in the row
  and never gets a level word: its title is the comparison of that kind with the same kind in the country. A table with old figures (`dated`:
  India 2022, Punjab 2020) names its year in the row.
- **Neighborhood tables.** 37 large North American cities are bundled as one file each (`hoods/<city>.json`): every
  neighborhood, community area, cluster or police beat the city's own open-data portal publishes, with 12 full months of
  counts per kind of crime, residents (2020 Census block groups in the US, the portal's own figures in Canada), jobs (US Census
  LEHD workplace counts) and an outline of at most 150 points. A city's file is read the first time a place falls inside its
  box. For example, Chicago (77 community areas), Seattle (94
  neighborhoods) and Toronto (158 neighborhoods) are typical.
- **Fallback tiers.** Where no finer source answers, a bundled table of published rates answers for the city, and below that
  for the country, against the national rate or the world median. It is refreshed from the network at most once a month.
- No Google request is ever made.

## How it is decided

- **Counting.** Six categories within 300 m over 12 months. A place is scored as its 0.0025 degree grid cell, about 275 m.
- **Level.** Ratio `(count + 3) / (expected + 3)`. 2 or more is higher than usual, 3 or more high, 5 or more very high.
  Each category needs a minimum count first (15 pickpocketing, 15 vehicle, 8 robbery, 30 violence, 10 bike, 5 weapons), scaled
  down when fewer than 12 months have data. "Expected" is the city's typical circle adjusted for how busy the place is
  (buildings, shops, transit stops from one Overpass reading, waited for 8 s at most).
- **Tiers and the row.** A coarse tier (city or country) only raises the sheet's row at high or very high, so one country-wide
  rate does not flag every address in it. Coarse wording names the area, never "here".
- **England and Wales detail.** Each force has its own baseline relative to London's; with no force named there is no answer
  rather than London's rates. A year with no offense of any kind means the API does not serve that area and is no answer.
  Failed months are retried twice; more than two failed months is no answer. A UK answer is stored 14 days, shown at once on a
  reopen and refreshed in the background after 7.
- **Fallback order.** Point, then neighborhood (a live district source, else the bundled neighborhood table), then every other
  source whose box holds the place, then the bundled region tables, then the world table's city, then its country. A place is
  answered at the finest level whose data is built and never at country level while a finer table holds it. A source that has no
  answer for the place (a French source asked about Barcelona, a street feed that is down) hands over to the next profile
  that holds it; a profile of a country-wide source is skipped when the place is in another country (the address country, else
  the outlines), so Barcelona and Milan reach the Spanish municipal table and the Italian region table, and Brussels the Belgian
  region table. A municipality-wide agency source gives way to the bundled neighborhood table, and a live source whose load
  fails is skipped by every cell and map box for 30 minutes. A city row in the bundle is finer than a region row and answers first. The United
  States fallback is worded by what it is: "city level", "county level" or "state level". Each step is logged.

## The label: low, moderate or high

Every place with any figures gets one label on one scale shared by every country, whichever tier answered: the finest bundled
table holding the place decides it (neighborhood, then city, then country), so a place never changes label because a
different source happened to answer.

- **Country.** Homicide is the one crime counted the same way everywhere, so a country sits at (its homicide rate / the
  median country's)^0.5. The square root narrows the far wider spread homicide has between countries. Assault, robbery,
  burglary and vehicle-theft counts are never compared across countries, because each police service defines them its own
  way (a Norwegian count of violence is not a Mexican one).
- **City.** The city's own homicides against its national rate, square-rooted the same way, from the agency's official
  total (FBI Crime Data Explorer in the US) or the table's own count.
- **Neighborhood.** Each kind of crime against the city's own rate: violence and robbery weigh 3, break-ins and pickpocketing
  and snatch theft 2, vehicle crime 1 (the row is titled "Pickpocketing", never the police category name); weapon possession (it follows police activity) and bike theft (it follows where bikes
  are parked) are shown but never weighted, and sexual offenses and flagged domestic incidents are not counted. A unit is
  measured per resident, per resident plus a third of a person per job where jobs are at least twice the residents (city
  centers and business districts), or per square km where almost nobody lives. Five events of shrinkage keep a unit with two
  robberies from reading as six times anything.
- **Bands.** The product of the three is below 1.0 for low, 2.0 or more for high, moderate between. Japan, Switzerland,
  Norway, Iceland and Canada read low as countries; the United States moderate; Mexico, Brazil and South Africa high. Inside
  Chicago the West Side reads high and the far northwest low; in Seattle Pioneer Square reads high and Matthews Beach low;
  in Toronto Moss Park reads moderate and Lawrence Park North low.
- **What the row says.** The label, then the one or two kinds that make up most of the weighted crime ("Mostly violent crime
  and robberies"; every kind has one short noun: pickpocketing, car crime, robberies, violent crime, bike theft, weapons crime,
  break-ins, theft, all crime); a low area where one kind still stands out on its own says which.

## Requests

Every live request passes `SafetyFetcher`: a 25 second limit, a pause per host after three failures in a row, and `openDataUrls`
from the remote settings, which can move or stop any address here without a release (SPEC 11, Community services). The place is
rounded to the center of its grid cell before anything is asked. No source needs an account, a captcha or a
key of its own. The FBI's service (24 US cities with no neighborhood table or police feed) is asked with `DEMO_KEY`, the public trial key
of api.data.gov: 10 requests an hour per address, three for a city, whose answer is kept, so past the limit the bundled FBI table for 2025
stands in. A 503 is asked once more. Queensland answers from the city and country tables. Low data mode asks for nothing live.

**A feed that is being refilled.** Some feeds empty and refill their table every day (Edmonton showed 56 of a place's 560 crimes for ten
minutes). A point answer with under 60 % of the crimes last kept for the same place is not taken: the older one stays, for an hour at a
time and at most 3 days beyond its 30. A place without an older answer is judged by the city's count, asked in the background, and kept
for an hour until that is whole. A city opened for the first time during a refill has nothing to compare with.

**A new year.** Kansas City and Washington DC open a table each January. `YearTables` finds it by name in the portal's own list, asked at
most once a day while it is missing; until then the known tables answer. France's commune column (`CODGEO_<year>`) falls back to last
year's edition, and South Africa's year table to the year before.

**A period that ends early.** Boston has placed no report on the map since 2026-10-28. Its twelve months, and the city's, end on the last
day with positions, and the page says so: "from Nov 2025 to Oct 27, 2026".

## Limits

- Police-recorded counts are reports, not risk; places people visit but few live in score high on per-resident sources, which
  is why district sources are adjusted for activity and the bundled tables count jobs in city centers.
- Canadian tables have no jobs figures, so a Canadian downtown is still measured per resident.
- Tokyo reads its block (cho-chome): 2025 recorded crimes from the Metropolitan Police Department file over 2020 census residents of the same block, against the Tokyo rate (5,086 blocks; license: government standard terms for the census boundaries, the police file is public). Rio de Janeiro reads its police precinct (41 precincts of the capital): the newest 12 months of the Instituto de Seguranca Publica file (Nov 2025 to Oct 2026 when baked) over the institute's precinct residents, against the state rate. A block or precinct with under 200 residents shows counts only. A place outside the table gets the ward row (Tokyo) or the capital row (Rio) as before. Hong Kong stays at territory level: the Police Force publishes district figures only for six police regions, with no residents and no outline.
- Sao Paulo reads its police district (93 districts of the capital): the newest 12 months (Nov 2025 to Oct 2026 when baked) of the state Public Security Secretariat's occurrence records, counted per district of jurisdiction, over IBGE Censo 2022 residents, against the state rate; district outlines are the city's GeoSampa layer. A place outside the capital keeps the municipality row.
- Sydney reads its suburb (899 suburbs of Greater Sydney): the newest 12 months (Jul 2025 to Jun 2026 when baked) of the NSW Bureau of Crime Statistics and Research suburb table over Census 2021 residents, against the New South Wales rate (licenses: CC BY 4.0 for the crime table, the ABS outlines and the census counts). A place in New South Wales outside Greater Sydney keeps the local government area row.
- Buenos Aires reads its barrio (the 48 barrios): the 2025 city crime records (BA Data, CC BY) summed per barrio over the 2022 census residents of the city statistics office (IDECBA, private households), against the city rate. A place outside the barrios keeps the comuna row. A district, suburb or barrio under 200 residents shows counts only.
- A Canadian place reads the finest of five levels: its city's neighborhood table, the census metropolitan area (Statistics Canada, 2025), a municipal police service outside every metropolitan area (159 services), the province or territory (13), and only then the country figure. The page says which: "Police service: Brandon", "Province: Saskatchewan". Police services without a published outline (rural detachments) and services that publish no figure for 2025 fall to the province.
- Area names are always in Latin letters: Seoul's districts read "Songpa-gu, Seoul", Taiwan's townships in Chunghwa Post's English, and Tokyo's blocks in plain Hepburn ("Taito", "Kasugacho", no long-vowel letters); the native name stays in the table and is never shown.
- A category a source does not record is never shown as zero.
- Data lags one to three months and is monthly.

See SPEC 5.10.

## The US fallback and the zoomed-out layer (2026-12-01)

**A close view with no police feed.** A US city that publishes no incident data (Davis is the fixture) used to draw nothing
at zoom 12. It now draws the city, county or state the view center is in, tinted by its own level, with a pill that says what
is shown: "Davis: Low · city data, 2025". The figures come from the FBI's "Offenses Known to Law Enforcement" tables for
2025, bundled as `us_agencies.tsv` (8,684 city agencies, 2,540 county sheriffs, 50 state rows; 300 KB gzipped). The figure is tinted over a circle at once and over the
city's or county's own boundary when Nominatim has it (`UsOutlineSource`, asked once per place). A point resolves to the city whose circle holds it, else the county's sheriff, else the
state. The label is the one the place sheet shows for the same place, because both read the same row through the same
classifier. Chips: Violence and Theft work (theft is larceny-theft); Car break-ins stays off, because the table has motor
vehicle theft and no theft-from-vehicle count. Limits: a county sheriff's figure covers the unincorporated area and the cities
that contract with it, and its resident count is an estimate; a state figure is the sum of its city agencies; Florida and
North Dakota use 2024 where the 2025 tables are thin; 286 of the 8,970 city agencies did not match a Census place by name and
are missing (the large consolidated cities among them already have their own bundled rows).

**The zoomed-out layer.** Levels are pale yellow, orange and deep purple (light to dark), so they read apart in a color-blind
simulation as well as in hue; fills are light with a thin border of the same hue. Land that has only country figures is tinted
faintly with a dashed border and named "Country data" in the legend, so unshaded never reads as safe. City circles are sized
by residents and drawn over the municipality fills, which fade below zoom 7. While the layer is on, its chips take the place of
the category chips under the search bar.

**Page content by tier (`SafetyPageModels`, `core/safety/SafetyPageModel.kt`).** The row and the page read one model built from the
classified assessment, so they cannot disagree. A figure's scope is what the numbers cover: point (the 300 m circle), neighborhood
(a bundled table's unit), city, borough, commune, municipality, region, or country. A place sheet shows the finest figures it has
(a point source's own counts when the classification came from a coarser tier); a city, region or country SHEET shows that whole
area's own figures (`SafetyAssessment.wholeScope`, set by `SafetyArea.apply`).
- Point and neighborhood: per-category counts and the period, as before.
- City, region and borough: per-category rate per 100,000 (and the count where the source has it), headed "City: Paris" or
  "Region: Ile-de-France", with the year, a caption "These figures cover the whole city of X, not this spot", and one sentence
  saying the level compares the area's rates with the national rates for the same crimes. A table that names its own level in its tier label ("district level", "county level", "state level", "council area level", "territorial authority level") is headed and captioned with that noun, "District: Lilongwe" and "the whole district of Lilongwe", never "City".
- Country: the homicide rate per 100,000 with its year (the level's own basis), then the offence rates the table carries, shown
  outside the level because they are not comparable across countries; one sentence says how the level was derived ("The homicide rate in X, 0.7 per 100,000, is below the world median of 5.9, so the level reads Low"). Never an empty page.
- One level: the headline is the classification's label. A category is elevated when its own level is above the headline and it
  has at least 5 reports; a low row names it ("vehicle crime elevated") instead of "few reports of any kind", and the page's
  parking note shows only when vehicle crime is in that list.
- Source and period belong to the figures shown: `sourceName` and `sourcePeriod` (UNODC homicide statistics for a country row
  with no offence counts; "UNODC and Eurostat" only for a country Eurostat covers; "UNODC and national police statistics"
  otherwise; a city row's or table's own agency name). The period phrase is "in 2024" for a year, "from Nov 2025 to Oct 2026" for
  a month range, and "in the past 12 months" only when the source gives no label on a point or neighborhood tier.
- Names: `AdminNames.display` maps World Bank style names ("Egypt, Arab Rep." to "Egypt") and police beat codes ("Beat 6B" to
  "<city> police beat 6B").
- Comparison lines (`SafetyPageModels.comparisonText`): a city, region or neighborhood row's second line compares its rate with the reference the level already uses ("About the US average", "Half the US average", "3 times the US average"; the city average for a neighborhood, the world median for a country's homicide rate). Ratio bands: under 0.15 far below, to 0.29 a quarter, 0.42 a third, 0.6 half, 0.85 below, 1.2 about, 1.7 above, 2.5 twice, then N times. A kind with no reference keeps its count line. A point (300 m circle) figure never shows a comparison: a whole city's average is another area basis and its reference arrives late, so a circle shows counts only. Tapping a row opens its exact numbers ("1,789 per 100,000 in 2025 · 1,202 reports · US average 1,147"), one row at a time; the footnote reads "<Area> · <period> · tap a row for the numbers". Rates are never capped ("over 50" is gone).
- Headline rule: when the figures come from the assessment (a circle), the headline is never below the highest included category level the page lists. A low row says "few reports of any kind" only when the page lists few (a counted figure with no level and 20 or more reports removes the phrase).
- Source names (`SourceNames.display`): a raw dataset or layer id (an underscore token, a parenthesized id) never reaches the screen; "crim_gen_reg" reads "regional crime statistics". A test scans every bundled source's name.
- Level rule: a row with a comparison shows the level of its own ratio (`levelForRatio`: under 0.85 Low, 0.85 up to 1.7 Moderate, 1.7 and above High); a row with no reference keeps the classifier's level, except a neighborhood's kind that is not compared (bike theft, weapons, a kind too rare in the city) and any kind with a rate of zero: they show their count and no level. The headline is the highest level among the rows counted in the level, never lower; rows under "Not counted in the level" do not raise it. A page with no level on any counted row has no headline level: the sheet row reads "Crime reports" in neutral ink and its second line names the kinds ("Zurich · violent crime 3,546 reports in 2025").
- A circle's page is headed "Around this spot" with the city as a smaller second line. A park or a neighborhood sheet asks the city's neighborhood table first (`SafetyArea.prefersHood`, `SafetyRepository.assess(..., preferHood = true)`); a park outside every table unit falls back to the point source.
- Footnote and names: a page whose rows carry comparisons says "Levels compare each rate with <reference>: below 0.85 times is Low, up to 1.7 times is Moderate, above that is High."; a country page keeps its world-median sentence. A parenthesized internal note such as "(personal use)" is stripped from a source name. A point source that runs to the start of a month labels its span with the last full month ("Jul 2026 to Nov 2026").
- Absolute headline (a district never reads "High crime" only because it is high for its own area): the headline word is the classifier's absolute level (country factor included), except on a country page whose one row is that level. When a district's rows read higher than that level, the sheet title is a neutral comparison, the highest row's own sentence ("Twice the US average", or "Higher than most of <city>" for a circle), with no level word and never the red of "High crime": its shield and words take one of four looks by the ratio, cut where the wording changes (`RelativeBand`: under 0.85 green, 0.85 to under 1.2 the plain gray, 1.2 to under 2.5 amber, 2.5 and up a deeper orange of at least 4.5 to 1 on the card), so a row reads higher or lower at a glance (a unit inside a city, such as a neighborhood, suburb, barrio or block, whose top ratio is 10 or more shows counts only and the neutral look, `UNIT_RATIO_CAP`: its reports over few residents are a daytime-population artifact, and the page says so); the page rows keep their comparison words. A ratio built on fewer events than the kind's notice minimum (`SafetyCategory.minCount`, 15 for a kind without one) is not a level: the row shows its count, and a page whose rows are all counts-only reads "Crime reports" with "few reports of any kind" when every count is under 15. The code has no visitor-adjusted population (only the US jobs table behind a neighborhood's daytime basis), so a business district's per-resident rate is read only against its absolute level.
- England and Wales: a London-area point answers from the street-level source (12 of 12 months, newest published month 2026-09
  when checked 2026-12-01; the next month returns an empty list). The 2021 country page seen on a build was the page reading the
  country classification's year and empty category list instead of the point counts.
- Africa below country level: Nigeria by state (2017, NBS), Tanzania by region (2025, NBS and Police Force), Zimbabwe by province (fourth quarter 2025, ZIMSTAT), Kenya by county (2021, National Police
  Service) and Rwanda by province (2024, Rwanda Investigation Bureau via NISR) read their own unit instead of the country figure; residents are from each country's census or projection, outlines are
  geoBoundaries (CC BY 4.0, CC BY 3.0 IGO or public domain by country), and a source block whose cells do not add up to the report's own total is left out. South Africa keeps its police precincts. These are
  police-recorded offences and reporting varies by country, so a row compares a unit only with its own country's average.
- Uganda by district (2025, 129 districts whose police stations carry the district's name, Jinja from the three stations of its KIIRA region) and Ghana by region (January to 21 May 2018, a partial year, from the police CID presentation, residents from the Statistical Service's own 2021 census) join the same list. Kampala, Wakiso and Mukono are one metropolitan unit shown as "Kampala" (metropolitan police area level): the report's three Kampala Metropolitan policing regions summed, over the outlines of the three districts every one of their divisions lies in; Kasese, Arua and Buikwe read the country row.
- A table of totals only, with no offence kinds, now has a row: Malawi by district (2023, Malawi Police Service, 28 districts, the cities counted in their districts). The page shows one line, "All crime", compared with the Malawian average in the usual words ("Above the Malawian average") and the usual Low, Moderate and High bands; the row's second line reads "<district> · all reported offenses". The total is never shown as theft or violence, and no kind is invented. Zambia, Namibia and Botswana publish no usable official table by region or district, so they read their country row.
