# 6. Search

## What you see

Tap the bar and type. From the second character rows appear: first your own (recent searches,
places you opened, saved places, a contact's address if you allowed it), then place suggestions,
then a few plain query rows such as "Starbucks" that run a search when tapped. A typed house
address suggests that house near the map first, even when Google's autocomplete lists only houses
of that number in other towns. Every row except a contact has an arrow that puts its text in the
box without searching, so you can finish a long name or address by hand.

Press Enter and you get a results list with pins on the map. For a kind of place or a chain,
places next to you lead, and a chain's branches near you are the ones the map frames; its
branches in other cities wait further down the list. A name keeps Google's order. A "More
results" row can extend the list, and a typed house address resolves to that house even when the
search itself only knew businesses. An address's card lists the businesses at it under "At this
place", as Google's card does, and a tap opens one. Pan the map while results show and "Search
this area" appears.

Each result is a card: the name, one line of facts (rating, count, distance, price, kind), the
open or closed line, up to three amenity ticks, up to three photos, and buttons that act without
opening the place (Directions, Call, Website, Share, and Menu when there are menu photos). All
of it comes from the one search reply. Nothing is fetched per result, so most cards have one
photo and none has a review line. The distance is from you, however far the map has been moved,
as long as the phone has a live fix. The address shows when the place is unrated, when its name
repeats in the list, or when the card has no photos. Share sends the name, the full address and a
Google Maps link as text, so the address can be pasted into any maps app. An opened list shows
its places on the same cards.

A business that hides its address, one that serves an area, comes from Google with no address, no
country and a point that stands in for nothing (one sat 600 km out at sea). Google's own page shows
it with no pin and no Directions, and so does Vela: it is listed last for its phone, site and
reviews, with no distance and no Save, and it is never a stop, an end or Home.
[SPEC 3.2](../../SPEC.md#32-search-response) has the rule.

Some things you type are commands. "Take me home", "Davis to San Francisco", "nearest pharmacy"
and "what's my ETA" are read as actions first. With no signal the box searches the regions you
downloaded. With Google turned off it searches open data. While a route is up, the chips and the
search field search along it.

With nothing typed, the search page shows Home and Work, the routes and places you pinned, then
your recent searches and places, newest first. Picking a start, a stop or a destination puts
Choose on map above them, and a start also Your location. The Your lists button stays in the bar
while picking: a list opened there shows its places as results, and a tap adds one like any other
pick. Rows for typed text show only while the box holds some. Pins are off by default. The bookmark button's sheet lists everything you saved,
each row with a pin toggle.

## Where the data comes from

| What | Source |
| --- | --- |
| Suggestions while typing | Google's autocomplete, the keyless `/s?tbm=map&gs_ri=maps&suggest=p` request the Google Maps web page sends on each keystroke |
| Results after Enter | Google's map search (`/search?tbm=map`), the same keyless request that opens a place. [Chapter 7](07-talking-to-google.md) covers how it is built and kept current |
| A dropped pin's address | The phone's earlier answers; Google's dropped-pin lookup (`/maps/preview/reveal`); the downloaded address packs; OpenStreetMap's Nominatim |
| Address help | Photon (photon.komoot.io, komoot's keyless OpenStreetMap geocoder), and the on-device address index built from OpenStreetMap house numbers and street centerlines in the region packs |
| Offline results | The downloaded place packs, places archives and address index ([chapter 8](08-offline.md)) |
| Results without Google, or while Google refuses search | Photon, plus Vela's own places data, downloaded or streamed |
| Your own rows | Recent searches and places, saved places, list members and contacts, matched on the phone |

While you type, the text goes to Google's autocomplete on each pause, to Photon when it starts
with a house number, and to Google's search only when the autocomplete does not answer, or
answers a house address with no row that is it near the view. A
contact's address string is sent to the geocoder when you pick the row. The name stays on the
phone.

A long press on the map, a tapped house number, building or unnamed icon, and the "Choose on
map" crosshair are reverse geocodes. With Google on and "Look up dropped pins on Google" on (the
default), the phone sends the point to Google the way Google Maps' own dropped-pin card does,
and the pin takes the street Google names there: "55 New Montgomery St, San Francisco, CA
94105". On a business or landmark that has a street, the pin is still the street, and the
business's name stays out of the address. A landmark with no street keeps its name ("Big Ben",
"London SW1A 2JR, UK"), and water is the water body ("San Francisco Bay"). The arrival side
reads where Google matched the house, when the street starts with one house number and that
house is 5 to 150 m from the point; a range between houses ("501-555 Antioch Dr"), a landmark
without a street and water never do ([SPEC 3.1](../../SPEC.md#reverse-geocoding)). A tapped
house number keeps its own number and takes only the street and town
([SPEC 5.5](../../SPEC.md#55-tap-resolution)).

The phone keeps each answer for 30 days, one per spot about 10 m across, so a second pin there
asks no one. Without Google, or when Google fails, refuses or names nothing, the downloaded
address packs answer next: a mapped house within 60 m ends the search. With none that near, a
point along a street between two of its mapped houses gets a number estimated from them, odd or
even as that side of the street runs, written as a plain address ("1459 W Covell Blvd"). There
is no estimate when the two are over 300 m apart, when another street meets this one between
them, or near a corner. Only then does the point go to OpenStreetMap's Nominatim, whose answer
wins over a pack answer that has the street alone, and over an estimate when it names a house
within 60 m of the point. Offline, the pin takes what the phone has, the street or the estimate
included. The remote settings can space
Nominatim lookups a second or more apart, as its usage policy asks, or switch them off; a spaced
lookup waits its turn and none is dropped ([SPEC 11](../../SPEC.md#community-services)).

## How it is decided

Thresholds not listed here are in [SPEC section 5.6](../../SPEC.md#56-search-and-results).

### While you type

`MapViewModel.onQueryChange` runs on every keystroke:

1. Under two characters everything clears.
2. `localMatches()` matches the text against your own data with no network, so those rows are
   instant.
3. Under `suggestMinChars` characters (2) it stops there. Otherwise it waits
   `suggestDebounceMs` (320 ms), and a newer keystroke cancels the pending one. Both are remote
   dials, clamped to 2 to 5 characters and 150 to 1,500 ms ([chapter 7](07-talking-to-google.md)).
4. If the text looks like an address, two lookups start in parallel: Photon when it starts with
   a house number and a word (`PhotonGeocoder.looksLikeAddress`), and the on-device geocoder
   when it starts with a digit or names a street type (`OfflineAddressStore.looksLikeAddress`).
5. It asks Google's autocomplete (`MapDataSource.suggest`), with the cursor at the end of the
   text as a browser sends it (`SuggestPb`). Google suggests for the text up to the cursor. If
   that returns any row, those are the suggestions and Photon's call is canceled. The autocomplete ranks a street address by its
   words more than by the view, and can list only houses in other towns. So when the text is a
   house address and neither an autocomplete row nor an exact on-device hit is that address
   within `SUGGEST_NEAR_M` (80 km) of the view, the search endpoint is asked once over the
   address window. Up to three of its rows that are the address near the view come next after
   the on-device hits, the best match of the whole street first (`AddressSuggest`).
6. If the autocomplete fails or returns nothing (offline, Google off, a block), the fallback
   runs: the search endpoint, Photon and the on-device geocoder, merged. When Google refused
   the autocomplete or the search, the open search takes the search endpoint's place.

A reply that lands after the text changed is dropped, and a search of any kind (Enter, a pasted
link or coordinate) cancels the autocomplete still out, so it cannot fill the rows of a query
already answered.

#### The autocomplete

The request carries the text, a point and a window height, clamped to 2 to 500 km. The point is
you while you are within 50 km of what the map shows (`SuggestFrom`), since the map stays where the
last place you opened left it, and a chain's branches are listed around the point. It is the middle
of the map when that is farther off, or when you dragged the map there yourself in the last 10
minutes and are not on it. The height is 6 km around you (`suggestAroundKm`),
or the view's when you are in it and it is less: over a taller window Google lists a chain's better
known branches ahead of nearer ones. The switch is `suggestFromYou`. `SUGGEST_SPAN_M` (20 km) is the window before the map has a viewport,
and a typed address gets at least `ADDRESS_SEARCH_SPAN_M` (40 km). The search endpoint ranks by
prominence over the whole window, which answers a bare house number with a ZIP code in another
state. The autocomplete lists nearby houses with that number, mixed with the same number on
streets abroad. For a bare number Vela keeps only the rows within `SUGGEST_NEAR_M` (80 km) of the
bias point when there are any.

The window is not the only bias. When it holds fewer branches of a chain than the four place
rows Google lists, Google fills the rest from around the phone's internet address, ahead of the
nearest branch. Behind a VPN or a far carrier gateway, "olive garden" typed in Davis, which has
none, came back with that far area's branches before Sacramento's. Every place row carries its
location, so `SuggestNearFirst` puts a chain's rows within `suggestNearKm` (80 km) of the point, or
one window height when that is more, ahead of its far ones, the nearest first. Google's own order is
not by distance: "starbucks" from midtown Sacramento listed branches at 22, 19, 1.5 and 0.8 km. A
chain is a name two or more rows carry, with the rows that only add describing words ("Starbucks
Coffee Company" beside "Starbucks") and a row that is the typed name itself ("Bank of America"
beside two "Bank of America Financial Center"), or a branch named for its town ("McDonalds South
Davis"). Its rows trade places among the slots they already
hold. The far ones keep Google's order, rows within 300 m of each other are one site and keep it
too, and a town of that name stays in its slot. Rows of other names do not move, so "san francisco" typed
from Davis keeps the city ahead of a nearer business with those words in its name. When the query
names its place ("starbucks near davis", an address, or "starbucks davis" whose rows are in
Davis) Google's order stands. The switches are `suggestNearFirst` for the whole rule and
`suggestNearest` for the order by distance.

A stadium or an arena can carry a chain's name. "bank of america" typed in Sacramento led with Bank
of America Stadium in North Carolina, and "chase" in Davis with the arena in San Francisco, over the
bank 0.1 km away. Google marks a chain with a row of its own ("Bank of America", "See locations"), so
while the typed text is the start of a marked name, the near rows that carry that name go ahead
of the far ones (`suggestNamesake`). A landmark that is no chain has no such row: "golden gate" and
"stanford" keep Google's order. Type on, "bank of america st", and the stadium is first again.

A suggestion with a location is a place row. One without is a query row ("Starbucks", "cvs
pharmacy hours"), and tapping it runs that text as a search. So is a row Google marks as a
search or a chain (column 3, `kind` 2 or 3) that has no feature id: "Olive Garden" near a town
carries the town's center as its location, and opened as a place it showed a page for the
chain pinned there. Its title is the whole query, "Olive Garden near Sacramento, CA". At most eight place rows and three
query rows show. Exact on-device address hits lead them when they are within `SUGGEST_NEAR_M`
(80 km) of the bias point and no Google row within 120 m carries the same house number;
approximate on-device estimates (interpolated positions, neighbor houses or street centerlines)
are dropped when a Google row is the address itself.

When the view is 50 km or more from you and no suggestion's name starts with what you typed,
`homeSuggestions` sends one more autocomplete request around you and puts up to three matching
rows first. It needs four characters and skips addresses.

Two parsing rules in `SuggestParser`:

- The response is a `{"c":0,"d":"..."}` object, a comment tail, and for the app a second object.
  The first object echoes the request URL, which can contain braces. `SuggestParser.unwrap`
  finds the end of the first object by walking the text and skipping braces inside strings. The
  last closing brace in the body is the wrong one.
- A suggestion is a row of nulls with its content in one column. The parser searches for that
  column (the first array element whose first child is an array starting with a string), so a
  shifted column still parses. The field paths inside it come from calibration.

#### The fallback

- The search endpoint's rows are sorted into two buckets, inside `SUGGEST_NEAR_M` first, with
  Google's order kept within each. Google's top row and an exact name match are never demoted,
  because for a city's name the top row is the city itself.
- Photon is asked for four rows inside a hard box of about 60 km each way around the bias point.
  A soft bias let a famous far "123 Main Street" outrank every nearby one.
- The on-device geocoder is asked for three rows.

Address rows lead, on-device first and then Photon, limited to `SUGGEST_NEAR_M` and
de-duplicated to about 5 m. A Google row hides an address row only when it is within 120 m and
carries the same house number. Hiding on distance alone removed the address whenever a business
shared the block. At most eight rows show, with no query rows.

### Your own rows and contacts

`localMatches()` returns up to six rows: up to three recent searches containing the text, up to
three contacts whose name contains it, then recently viewed places, list places and saved places
matched on name or address. They list above the network's rows, except a recently viewed place
more than 15 km away (`FarHistory.FAR_KM`) when the network's rows hold a branch of the same chain
within 15 km: that one lists below them. A saved place always stays on top. Network rows that repeat one of these are dropped. The match is on
feature id and on name plus location rounded to about 5 m, since saved and recent places carry
no feature id.

Contacts are matched only when Settings > Search > "Search your contacts" is on. It is off by
default and asks for the contacts permission when turned on. Contacts with a postal address are
loaded into memory once (`ContactAddresses`), because a provider query per keystroke stutters. A
contact row shows the person's photo and the address book's label for the address.

The Home and Work chips open a bare place under the chip's own name, with the saved point and
address and nothing of a business that sits there (`openShortcut`, the same as typing "home").
Picked as a stop, an origin or a destination, it reads "Home".

Picking a contact (`openContactAddress`) geocodes the address and opens it under the person's
name, the way Home and Work open. Online it asks Google search and takes, among the top three
hits, one with no rating and no category, so the house wins over a shop at the same address.
Offline, or when that misses, it asks the on-device geocoder. The opened place carries only the
name, the point and the address, so a business at that spot does not lend it a rating or hours.
The address shown is the one saved in the contact, on one line (`contactAddressLine`): for a
house the geocoder often knows only the town and ZIP. A contact that holds only a street line takes the town from the geocoder.
If nothing geocodes, the address runs as a plain search.

A saved pin or address opens as itself and never turns into a listing. Online with Google on,
its address is searched once at its point, and the businesses within
`SAVED_ENRICH_SAME_SPOT_M` (30 m) show under "At this place". A saved business looks up its listing
for photos and reviews. It accepts a hit within `SAVED_ENRICH_SAME_SPOT_M` (30 m), or within
`SAVED_ENRICH_MAX_M` (250 m) when the names agree, and keeps a name you gave it.

A place starred or put in a list from a map label before its listing had loaded, or with no
connection, is kept with the label's name and point only. The next time it is opened online
with Google on, or its label is tapped, it is looked up by that name. A live listing
within `KEPT_LABEL_MAX_M` (250 m) whose name agrees is kept from then on: the star reopens as a
business and each list entry gets the listing's id and address. The name, note and icon you
set stay. A star you renamed is yours and is not looked up.

Saved places and recents appear in suggestions only. Results after Enter are what the providers
returned.

The fill-in arrow (`MapViewModel.fillQuery`) puts the row's primary text in the box: a place's
name, an address's street line, a recent query. It refreshes the suggestions and leaves the
cursor at the end.

### Search on Enter

`search()` biases to the viewport center, or to your position before the map has one. The text
first goes to the intent parser (below). If that declines, `runSearch` checks three shapes
before searching. A pasted Google Maps address, such as a place or a trip planned on a desktop,
opens the way the same link opens from another app. Pasted coordinates drop a pin: two numbers
with decimal points and a comma or spaces between them, optionally followed by a name in
parentheses ("38.5449, -121.7405", "38.5449 -121.7405 (Davis)"). A pasted Google Maps share link
opens the place it points to, imports a shared list as results with a Save offer, or imports a
My Maps custom map.
With Google off, list and custom map imports are refused, and a short link is resolved only
while "Open shared Google Maps links" is on.

Online, one search is up to four requests:

- The window is the viewport height, between `SearchPb.MIN_SPAN_M` (1 km) and 500 km.
- Page one, then pages two and three together when page one came back within two rows of full.
  The page size is the template's `!7i` token, 20 today. Google's keyless ranking favors
  prominence across the whole window, so a small place next to you can rank 21st to 60th for a
  category. A specific name returns a short page and costs nothing extra.
- The nearby pass is one page over a `NEARBY_SPAN_M` (2.5 km) window centered on you. It runs
  when you are within half the window's height of its center and the window is more than 1.5
  times `NEARBY_SPAN_M` tall. A search over another city keeps Google's order.
- "<what> near <place>" (also "in" and "around") is one more request first: the place is looked
  up, and when it is a town, a postal code or an address the search runs over it, at least 20 km
  wide, without the nearby pass. "pizza near sacramento" from Davis lists Sacramento's pizza, as
  Google's site does. "jack in the box" finds a business for "the box" and searches as typed.
- A town typed last with no "near" ("starbucks san francisco", "pizza sacramento") is read off
  page one (`TrailingTown`). Google's page for "starbucks san francisco" over Davis held the 5 Davis
  branches and then 15 in San Francisco, and a chain lists nearest first, so without this the Davis
  ones led. The last one to three words are a town when they are the town in a result's address
  (the part after the street, postal code dropped) and under a quarter of the page's names carry
  them. That second test is what keeps a business named after a town from reading as one: every
  "Burger King" carries "king", every UC Davis listing "davis". A town at the front ("new york
  pizza", "san francisco soup company") is never looked at. The town is then looked up as its
  results' addresses write it ("San Francisco, CA"), and the search runs over it as for "near",
  unless a result in it is within 5 km of you, which means you are in that town already. The Open
  now chip's reworded search and "More results" still ask around the view. When Google answers a
  chain and a far town with the branches near you alone, the autocomplete is asked for the same
  words, and its branch at an address in that town is the evidence (`trailingTownSuggest`). The
  switch is `trailingTown`; the thresholds are dials (SPEC 11.5).

Google corrects most misspellings itself ("starbuks" comes back as Starbucks). Some come back
with no place and only the corrected query at `root[0][0]` ("nepture oyster" read as "neptune
oyster"); Vela then asks once more with Google's spelling, as Google's site does.

Only a kind of place or a chain is put nearest first, with the nearby pass leading
(`SearchKind.keepsGoogleOrder`). A kind of place is a category word or a query whose words are in
more results' categories than names ("pizza", "thai food"); a chain is page one with three or more
results of one name ("starbucks"). Anything else is a name, which keeps Google's order with the
nearby pass after Google's pages: "cafe de flore" from central Paris lists Café de Flore first,
then the nearer Flor de cafe, as Google's site does.

Google pads a chain's list with other places of its kind: "starbucks" from Davis held a café 0.2 km
away, nearer than any Starbucks. `BrandFirst` puts the chain's own branches first, then the rest,
each nearest first, so the top row is the chain. It counts for more than the look of the list, since
"navigate to starbucks" takes the first row. A name a letter off ("starbuks") or with words after it
("starbucks open now") is read as the one three or more results share. The switch is `brandFirst`.

Two steps follow with no request:

- The ambient merge appends places already on the map from the ambient fan-out
  ([chapter 1](01-places.md)) whose category or name matches and which the search missed,
  nearest first, up to 20. Google's order is left alone. Address queries skip it.
- "Hide adult categories" and any refinement in the signed remote transforms filter what Google
  returned.

When the three pages returned at least 40 rows, the list ends in "More results". It fetches the
next three pages of the same request and appends what is new. The row goes away once a pull adds
fewer than five.

If Google answers with nothing, the on-device search runs before "No results" shows. If the
request fails, the same on-device search runs, and only when that is empty too does the message
say offline or failed.

Google sometimes refuses a client it takes for a bot: HTTP 429, or a reply that lands on its
"unusual traffic" page or its consent page ([chapter 7](07-talking-to-google.md)). Vela does not
ask again. The open search answers, as with Google off, then the on-device search, and a card
says Google is not answering searches right now. For the next `searchRefusalHoldS` (60 s) every
search, suggestion and next page goes straight there without asking Google, so typing does not
add to the count that got the phone refused. A refused "More results" keeps its row, adds nothing
and says Google is not answering. An empty answer from Google is not a refusal and still reads "No
results". HTTP 400 is not a refusal either: Vela starts a new Google session and asks once more
([chapter 7](07-talking-to-google.md)). The open search gets 6 s there (`openSearchWaitMs`), as
with Google off, so a slow or dead Photon cannot hold the list for the shared client's 12 s. Vela's own places count
there only around the point searched, a name as a kind of place, and so do the open search's hits for a kind
of place, so a downloaded region or a town across the country does not answer. The car's search
answers a refused or failed search the same way
([chapter 10](10-android-auto.md)). The rules are in
[SPEC 5.6](../../SPEC.md#when-google-refuses-a-search).

"Search this area" (`searchThisArea`) reruns the query over the new viewport and keeps the
results inside the view plus 10% (`AreaNarrow`). When none are inside, the whole answer shows.
The list stays minimized until the new results arrive, so the map does not first fly back to the
old ones, and the map keeps the view you searched: it does not zoom in while the search runs.

The results sheet shows while there are results, no place is open and the search field is closed
(`SearchGates`). A search submitted while picking a stop or an endpoint shows its results the same
way, over the map, with their pins, and tapping a pin picks that place as tapping its row does.
Until a search has results, and while you choose a point on the map, your saved places and the lists
you show on the map keep their pins, and tapping one picks it too;
the search page's gray background goes away with its entry page. After a
search from a view under 2.5 km tall, the camera stays where it is when enough results fall in
the visible part of the map: one for a name, three for a kind of place (`SearchKind`).
Otherwise, when the first result is a country, a state, a city or a postal code, the map goes to
it at that kind's own zoom (`areaZoom`), because Google sends an area with no bounds. Any other
search frames those of its first 12 results that are near the area searched: within 40 km of
you (or of the view's center when you are not in it), or within half the view's height when the
view is larger, and any result within 25 km of one already framed (`ResultsFit`). A chain with a
branch near you is framed there, and its branches in other cities wait in the list. A search
with nothing near, such as a city typed by name, frames the result nearest that point and the
ones around it.

A pin tapped on the map keeps the zoom whatever it is, as in Google Maps, and the map moves only
when the pin would sit under the sheet, the side panel or the search bar, and only as far as it
must (`ResultCamera`). A row tapped in the list flies the map to it at the browse zoom (15.5), or
keeps the zoom when the map is already closer, because its place can be off screen. Settings >
Search > "Zoom in on a tapped result" makes a tapped pin fly the same way. Closing the place, with Back, the X or a
swipe, returns the map to the view the results had before it opened, also after tapping through
several pins, unless you moved the map yourself while it was open.

### Open now

The results list's Open now chip keeps the places that are open: Google's open or closed status,
or the weekly hours when the reply has no status. A place with neither is left out. The chip also
asks Google again with "open now" added to the words (`searchOpenNow`), since late at night most
of a search's 60 or so results are closed. It asks around the point the search was made around,
not wherever framing the results moved the map. The box and the recents keep what was typed. A
saved list, an offline search and Google off only filter. Once on, the chip stays on for that
search: "Search this area" asks the open now words over the new view, and the list still has it
on when it comes back after a place is opened.

Google's open now answer is the open places among its best 60 or so for the window, and those sit
near the window's middle however far out the map is zoomed. Late at night that is a handful of
places within a few kilometers, and sometimes Google sends its plain list instead, mostly closed.
When fewer than 10 of the answer's places pass the filter (`openSpreadFew`), Vela asks the same
words again on a grid around the point searched (`OpenNowSpread`): cells 10 km on a side
(`openSpreadCellKm`, at most a third of the view's longer side), the ones inside the view nearest
first, up to 8 (`openSpreadCells`), three at a time. On "restaurants open now" at Sacramento over a
58 by 26 km view at 2:15 AM, the first answer held 20 places with 1 open, and the 8 cells added 43
open places out to 23 km. A name's list is not spread. SPEC 5.6 has the rules.

Settings > Search > "Open now on by default" (off by default) starts a search for a kind of place
that way. `SearchKind.isKindQuery` reads the words before anything is asked. A category word or
words that only describe a business count ("coffee", "thai food", "pizza near sacramento"). A name
("Olive Garden"), a town, anything with a digit, and words that only name an area or a street
("Union Square", "Park Avenue") do not, so a restaurant typed by name still shows when it is
closed. The search is asked once, as "pizza open now near sacramento", and the list opens with the
chip on. Tapping the chip off shows every result for that search, and it stays off when a place
is opened and closed. "Search this area" keeps the chip on. When nothing is open, the plain
search runs with the chip off and a toast says so. While Google is refusing searches the chip only
filters. SPEC 5.6 has the rules.

Settings > Search > "Include places opening soon" (off by default) makes the chip also keep a
closed place that opens within the next 30 minutes (`OpenSoon`, the `openSoonMin` dial). The status
text says whether a place is open, read through the word tables. The weekly hours say when it opens:
English lines and the lines of Vela's own places parse. Google's hours in another language do not,
so there the time in the status text ("Fermé · Ouvre à 07:00") counts when today's hours line, the
first of the seven Google sends, holds it. A status with a word after its time names another day
("Opens 7 AM Tue") and never counts. A place with no status and no hours is left out, as before.

With it on, the Open now default asks Google's plain words and filters that answer itself, in the
search's order. On "coffee" at Davis, 57 of 60 results carried a status and hours, and at 6:45 AM
38 of the 58 places passed where 28 were open. When fewer than 10 pass (`openSoonFew`; at Davis 11 passed
at 9 PM and 7 at 10:30 PM), Google's open now answer is asked too. Its places inside the view a
"Search this area" kept join the list, and the two are listed nearest first by the distances both
carry from where they were ranked, the town for "pizza near sacramento". Turning the chip off and
on again asks Google's open now answer at most once per search, and its places then follow the
list, which may be a name's in Google's order. Offline and with Google off the default leaves the
chip off: Overture's places carry no hours, so the filter would hide every place known only from
Overture. The chip there still filters by hand.

### Other locations of a business

Google answers a business name with one focused place wherever the map is. It answers a city, a
country, a postal code or a street address the same way, and that answer is shown alone, as on
Google's site: an entry with no category and no rating (`Place.isAreaOrAddress`) gets no related
rows, no other locations and no nearby page. "paris" from Atlanta is the city, without the
bakeries named for it. `SearchParser` adds the branches named in that place's related block
whose names carry the query. With Settings > Search > "Find other locations automatically" on
(the default), the search also asks for "<name> near me" over a `BRANCH_SPAN_M` (30 km) window,
which returns a list with full cards. The window is centered on the focused place when it lies
inside the area searched (half the search span from the point the search ranks from, at least
15 km). That point is you, or the view's center when you are 50 km or more from it or have no
fix (`rankBias`, below). Google can focus a branch hundreds of kilometers away; then the window is
centered on that point, so the list does not move to that city. Same-name rows within 50 m
merge, the list is ordered nearest first from that point (Google's pick first unless a branch
with its exact name is near you, since then it is the one place that was typed), and up to
`BRANCH_FILL_MAX` (3) of the nearest branches without an address are looked up one by one. That
is one to five extra requests. With the setting off, the list ends in "Show other locations" and
the requests run on a tap (`searchBranches`).

### A typed street address

`AddressQuery.parse` recognizes both number-first ("912 Miller Dr") and street-first
("Hauptstraße 42", "W Covell Blvd 1451, Davis") addresses. Street-first needs a street word, such
as Blvd, a -straße ending or Calle, so "Pier 39" stays a name. Persian, Arabic, Hebrew and Greek
street words count too, and Persian and Arabic digits read as their ASCII forms. A result is that
address when the house number and the street's first distinguishing word (not a direction, not
"St" or "Ave") are both whole words of its name or address. A substring test found the digits in
ZIP codes and in neighbors' numbers and took a list of businesses for the address.

When no result within `ADDRESS_SEARCH_SPAN_M` of the view is the address, the search asks the
autocomplete to geocode the text and takes up to three rows that are. The same constant is the
least window an address is searched over, so zooming in to one building does not shrink it. The
on-device geocoder adds up to three hits ahead of those, unless a result within 120 m already is
the address. An on-device estimate (an interpolated position, a neighbor house or a point on the
street) is dropped whenever any other result is the address.

A street and a number with no street word ("Nehruova 51", "Graben 21") could be a name as easily as
an address, and most addresses in Serbia, Croatia and Slovenia are written that way. The results
settle it (`HouseByName`). When one of them is a business with those words in its name ("Motel 6",
"Pier 39"), the text is a name and nothing changes. Otherwise the autocomplete is asked, and up to
three houses of that name within 300 km lead the list, nearest first. Serbian matches in either
alphabet: "Кнеза Милоша 12" is the row Google titles "Kneza Miloša 12".

Rows that are the address come first, ordered by how well they agree with the whole typed street
(`AddressQuery.score` counts the direction and the street type), then by distance. The list is:

```
on-device address hits + address rows + Google's pages (nearby pass first) + ambient extras
```

For an address with businesses at it, Google's reply carries the address and the list its own
card shows under "At this place" (11 at the fixture address 1451 W Covell Blvd, Davis, the
supermarket first). The search shows the first of them as the result. The address's own card,
opened from a results row or a suggestion, lists up to six under the same heading, each a tap
from its card, and asks nothing more for them (`AddressBusinesses`):

- At once, the rows of the search it came from that stand at the address: a business that carries
  the same house number and street within 300 m (a big lot puts the pin far from the address), or
  one with no house number of its own within 60 m. A business next door with its own number is
  left out, however close.
- Then the card's details request, which every address card sends, answers with Google's own
  list. It counts when the reply's address is the card's (the same feature id, or within 60 m),
  and its rows go first.

Dial `addressBusinesses` turns this off ([SPEC 5.6](../../SPEC.md#56-search-and-results)).

### Which point a search is about

- `plausibleBias` discards a point within half a degree of 0,0. That is the map's untouched
  camera on a device that never had a fix, and biasing to it ranks everything toward open ocean.
- `rankBias` picks the point that the order is computed from. It is your position when you are
  within 50 km of the window's center. Otherwise Google ranks from the window center, so
  browsing another city does not reorder around you.
- The distance a card or a place sheet shows is measured again from you whenever the location
  dot is live (`ShownDistance`), as Google's cards are: coffee over a city 100 km away reads
  100 km, not the few hundred meters from the window's center. Every list a search hands to the
  screen goes through it, the "Open now" search and "More results" included, and so does every
  place opened from a card, a map dot or a sheet. Only the number changes. The list keeps the
  order the search ranked it in, and the Distance sort follows the number shown. With the dot
  gray or no fix at all, each place keeps the distance it came with.
- A place opened by tapping the map or from Saved and Recent is looked up around its own point,
  so that lookup's distance is to itself. `fromHere` replaces it with the distance from you, or
  with none when there is no fix.

When the window is 50 km or more from you and no result's name matches the query, `homeNameHits`
searches once around you. Results there that match the name exactly or up to generic words
(`PlaceNames`), are not permanently closed and are within `HOME_NAME_MAX_M` (40 km) of you
replace the far results. A chip's query, an address and anything under four characters never
trigger it, so "coffee" over Tokyo means Tokyo's coffee.

### Query intents

Every submitted query, typed or spoken, first goes through `QueryIntents.parse(text, lang)` in
`core/search`. It is rule-based and runs on the phone.

| Intent | Example | What happens |
| --- | --- | --- |
| Home / Work | "take me home", "go to work" | Directions to the saved shortcut, opened under the shortcut's name. A message when it is unset |
| NavigateTo | "navigate to the library" | Searches the rest, then opens the route chooser on the top hit |
| Route | "Davis to San Francisco" | Directions from one to the other |
| Search | "where is the nearest pharmacy near me" | Strips the filler and searches "pharmacy" |
| Eta | "what's my ETA" | While navigating, speaks and shows the remaining time |

Null means plain search. There are word tables for 16 languages. Estonian, Maltese, Thai and
Persian have none and get only the English table. English is tried as a fallback in each, because
"navigate to" on a French phone is common. Settings > Search lists example phrases
(`VoiceCommandExamples`), and a test parses every one.

The mic turns speech into text with Vela's on-device model when it is installed, or with an
installed voice-input app, and is hidden when neither exists (`VoiceSearch`).

The on-device model writes a street name the way it heard it, so "Kurfürstendamm" can come out
as "Kur fürsten damm" and find nothing useful. When everything said, a house number aside, sounds
like a street within 3 km of the search center, Vela searches that street's name instead, and
the box shows it. A spoken search with no results gets one more try (`VoiceStreetRetry`): the
words that sound like a nearby street are replaced by its name, and the search runs again. "Sound
like" means an equal Kölner Phonetik code (`core/search/SoundsLike`). The street names come from
the map tiles already loaded, from the street tiles around the search center (read while you
speak, so a map zoomed out to the whole town still knows its small streets), and from downloaded
regions. A match needs a code of five digits or more and one clear winner, or nothing is changed.
It runs for app languages written in Latin script; the others get no rewrite. The rules are in
[SPEC section 9.3](../../SPEC.md#93-dictation).

Guards:

- A bare verb ("go", "take me") counts only before home or work, or before an explicit "from A
  to B". "Go karts near me" is a search.
- A bare "X to Y" is a route only when X is not a question word or a verb. "Where to eat" stays
  a search.
- `routeBetween` first searches the whole phrase "A to B". If a listing's name contains it,
  those results show. Otherwise it resolves the origin, then searches the destination around
  it. For each end it prefers an exact name match (the one nearest the other end when several
  share a name), then a result with no rating and no category, then Google's first row. When
  the destination is not found it stops with a message. When the origin is not found the route
  opens from where you are and a message says so.

A fuzzy pass runs after the exact passes miss, for languages written with spaces, because
dictation mishears ("navigat to", "nearst"). It applies per word to the vocabulary only, never
to the place you named:

- an accent-only difference matches at any length;
- one edit is allowed from four letters (five when the whole query must equal the phrase), and
  two from eight;
- a single-word phrase never fuzzes, so "fine dining" is not "find dining";
- a multi-word phrase must match word for word, so "home depot" cannot become "home".

Home and Work phrases take the fuzzy compare in the exact pass too. Without that, "take me to my
ofice" would return as a NavigateTo before the fuzzy pass ran.

### Offline

`runSearch` checks connectivity on each search. Offline it skips Google, which would only wait
for a socket timeout, and searches the downloads.

Places come from two sources, ranked together by `OfflineRank`:

- `OfflinePoiStore.search` reads the area-save index and every installed place pack. It matches
  the whole phrase and, for several words, each word of three letters or more, against name and
  category, and the whole phrase against the address. A typed street address is split into its
  street's own name words only, not its number, type, direction or town, so "Ave" does not match
  every tavern near the view. Category words expand to the
  OpenStreetMap values stored ("gas" is `Fuel`, "coffee" is `Cafe`). A query that is itself a
  category ("Gas station") is not split, because "station" matched every charging station. Names
  compare with accents folded, apostrophes and periods dropped and hyphens as spaces
  (`OfflineRank.fold`), so "mcdonalds" finds "McDonald's" and "cafe" finds "Café". Only Latin
  letters are folded: in other scripts the marks are part of the spelling (the voicing marks on
  kana, Thai and Devanagari vowel signs), and a name is compared as typed. The packs
  store names as OpenStreetMap wrote them and SQLite cannot fold accents, so
  `OfflinePoiStore.nameMatch` does it in the query: a plain name is matched by LIKE, and a name
  with any letter outside ASCII by a GLOB pattern in which each letter is a class of its forms
  (`OfflineRank.glob`: `[eEéÉèÈ...]`, from the Latin-1 and Latin Extended-A and B blocks and the
  Vietnamese vowels). A query holding "ss" is also tried with "ß". The pattern is kept off plain
  names because it costs several times what LIKE does per row. The SQL orders whole-phrase name
  matches first and then the nearest rows before its 400-row cap, so a state pack's thousands of
  cafes cannot push out an exact name or the ones near you.
- `PlacesArchiveSearch` reads the downloaded places archives the map draws (Overture,
  AllThePlaces and OpenStreetMap). It reads the deepest zoom in rings of tiles out from the
  search point until it has 60 matches or reaches `MAX_RINGS` (12 rings of z17 tiles, about
  3 km). Downtown Davis: 144 restaurants in 42 ms.

The ranking puts transit stops last unless the query asks for transit, then rows that hit more
query words, then names in which the query starts a word ("shell" puts Shell ahead of a nearer
Seashell Cafe; Target and Target Optical stay tied), then the nearest. A category query keeps to `OfflineRank.CATEGORY_MAX_M` (100 km)
of the search point, so with no data for the area it answers nothing instead of listing a
downloaded state far away. The same name within 120 m is one place. At most 30 rows return.

Addresses, when the text looks like one, come from `OfflineAddressStore.geocode`, which stops at
the first layer that answers:

1. the exact house number on the street;
2. the position interpolated between the nearest mapped numbers;
3. the mapped houses on the street, nearest first;
4. the nearest point on the street's centerline, which needs no mapped houses.

Street names are normalized on both sides, so "W Covell Blvd" and "West Covell Boulevard" match.

For the first three address hits, places within `OFFLINE_AT_ADDR_M` (40 m) are listed ahead of
the bare house point, since a typed address usually names the business on it. When the text
looked like an address the order is businesses at the address, addresses, places. Otherwise it
is places, then addresses. The first `OFFLINE_ADDR_FILL` (20) place rows that lack an address
get one from the address index, completed with city, state and ZIP from nearby rows.

When nothing matches, the message tells "not in your downloaded area" apart from "download an
area first". While typing offline you get your own rows and on-device address rows. The place
index is read on Enter.

### Without Google

With Settings > Privacy > "Use Vela without Google" on, the data source never calls Google.

- `suggest` returns nothing, so typing always runs the fallback, with Photon answering the
  search part.
- `search` is two Photon calls run together: 20 rows by Photon's own ranking with a soft bias
  toward you, then 10 from the hard box for partial addresses. Photon answers in English, German
  and French. In any other app language the ranked call asks in English, so a landmark is found
  by the name people type.
- `runSearch` also runs `googleFreeLocal`: the place packs plus the places archive. The archive
  is read from the download or, with none there, streamed from the release host by HTTP range
  requests (`PmtilesReader.Archive.http`), up to `MAX_RINGS_STREAMED` (8 rings, about 2 km). In
  a Delaware downtown, "Restaurants" returned 79 matches from 5 requests and 265 KB in under a
  second the first time, and from 3 requests in 84 ms once the directory was cached. Its rows
  keep to `OfflineRank.CATEGORY_MAX_M` (100 km) of the search point, or half the view when that is
  wider, names included, so a downloaded region across the country does not answer.
- A category query is answered by Vela's data alone when it finds anything, and goes to Photon
  only when it finds nothing.
- A name or an address goes to Photon at once, while Vela's own data is read, and the list waits
  for Photon at most `openSearchWaitMs` (6 s) from the start. Read one after the other, the two
  took seconds each, and a dead Photon held the list for the shared client's 12 s.
- Close in, the list leads with Photon's first hit and its other hits named exactly as typed, in
  Photon's order, then Vela's own rows named as typed, then Vela's other rows, then the rest of
  Photon's (`OpenSearchMerge`). Photon weighs fame against distance from you, so "Berlin" typed
  near Munich lists the city first. Vela's own rows match any name or address that holds the
  word, "Air Berlin Technik" or a shop on a Berliner Straße, and when they came first, or
  answered alone because one was near the view, the city was missing. A Photon row that Vela's
  data also has shows as Vela's row, which carries hours and a phone number, in Photon's place.
  The far rows stay in the list and off the map's frame ([SPEC 5.6](../../SPEC.md#without-google)).
- When Photon's first hit is named exactly as typed, is a city, a town, a village, a state, a
  country, an island or another area by its OpenStreetMap tag, and lies farther from the view's
  center than the view is tall or 40 km (`openFarNameKm`), whichever is more, it opens on its own
  (`OpenFarName`), with the list behind it, as Google Maps opens a city typed by name. "Berlin"
  searched near Munich opens Berlin's sheet with the map over Berlin. Listed, the city led the
  rows, but the camera framed the rows near the view and the map stayed on Munich. A chain such
  as "REWE" still lists: Photon's first hit is one of its shops, and Vela has branches near the
  view. A name that one of Vela's own places near the view carries exactly also lists. A
  landmark that is not an area lists close in. `openFarNameAlone` set to 0 lists such a search.
- An area that opens on its own, close in or over a wide view, is framed whole
  (`OpenFarName.frame`). Photon's box for it is fitted in the strip the place sheet leaves under
  the search bar, and the camera aims north of the box's middle by half the bar's height, since
  the sheet's camera inset centers the camera above the strip's middle. Berlin frames at zoom 8.3
  on a 411 by 891 dp screen, the whole city in view. A place with no box, or with a box far wider
  than its kind (a country with overseas parts), takes its kind's zoom: 5 for a country down to
  13.5 for a village ([SPEC 5.6](../../SPEC.md#without-google)).
- `openNameLead` set to 0 puts back the old order: Photon after Vela's data, a name Vela's data
  finds near the view (within the view's height of its center, 3 to 25 km) answered from it
  alone, and Vela's rows first.
- Over a view taller than `GOOGLE_FREE_WIDE_M` (50 km), a name search puts Photon's rows first,
  keeps at most five of Vela's rows that carry every typed word, and opens the top hit when its
  name is exactly what was typed, an area framed whole as above. "Eiffel tower" from a world view
  goes to Paris.
- "More results", the nearby pass, other locations and the ambient merge do nothing.

Photon knows names and addresses, not categories. Categories come from Vela's data.

### Links from other apps

A link that asks for directions opens the route chooser on its destination. `MapLinkParser`
reads four shapes: `maps?saddr=..&daddr=..` (the last of several places is the destination),
`maps/dir/?api=1&destination=..&origin=..&travelmode=..`, `maps/dir/A/B/`, and the
`google.navigation:` intent. A coordinate, with a comma or a space between its numbers, becomes
a pin with its address looked up. A name runs a search and takes the top hit. The link's travel
mode applies to that trip only. A start within 150 m of you, "Current Location" or a blank start
means from here.

A Street View link opens Vela's own Street View at that spot, on the panorama the link names
when it names one, facing the way the link looks. Google's web map, its documented
`map_action=pano` link and the old `layer=c` link are all read. With Google off it opens as a
pin.

A place link that carries only a place id (`maps?cid=`, the form of Vela's own place shares) says
nothing about where the place is. Vela loads it in a hidden page, where Google rewrites it to the
place's own address, and opens that place. With Google's pages off, or no answer in 10 seconds, a
link with a point opens the point.

A link with more than two places opens as a trip with stops, up to ten. That covers a trip
planned in Google Maps on a desktop: copy the address bar, and either open the link on the
phone (from a calendar event, a note, a message) or paste it into Vela's search box. The
desktop link usually carries each place's coordinate, so those places are not looked up by name
and the trip is the one that was planned, in its order. Points dragged onto the route on the
desktop come along too: the route passes through them and a drive treats them as silent stops,
never announced or listed. Editing the stops lets go of them.

A trip link opens all at once. The route chooser comes up straight away with the start, every
stop and the destination listed by the name or address the link carries, each with a spinner
that turns into a check. The destination is looked up first, near you, and then every other
place together, near the destination. Only when all of them have answered is the trip routed,
once. A lookup that has not answered in 8 seconds counts as not found, so one bad name cannot
hold the trip. A stop that finds nothing is left out of the route, and a dialog says which one
("Could not find Woodland, CA. The route skips it.") with "Search for it" and "Skip it". Search
opens the stop search on the link's own words, and the place you pick goes back into the trip
where the link had it. Several missing places are asked about one at a time, a start that finds
nothing last ("Choose a start" or "Start where I am"). The card keeps one line, "1 place not
found", with "Fix" to open the dialog again. A destination that finds nothing has no trip to show, so
the chooser closes and the status says which name failed.

A plain location link (a `geo:` link, a shared place) shows the place. A link that gives a name
at a point searches the name there and opens the result of that exact name within 100 m of the
point, so a chain's other branches stay in the list behind it. When no result is within 50 km of
the point, the point itself opens under the link's name, since the one hit was a namesake far
away. A link that gives the point and its name together (`q=lat,lng(Name)`, what a map pin
share carries, or a Google link whose query is the name and then `lat,lng`, what Share writes for
a place with no Google id) always opens that point, or the place of that name right on it, never a
list of the name's namesakes nearby. Sent to directions, its destination is that point under that
name. A kind of place named at a point ("cafe") lists what is close by. Settings > Navigation >
"Links from other apps" changes that. "Open directions" sends location links to the route
chooser too. "Start navigation" starts the drive for both kinds once a route exists, after the
same checks the Start button makes (precise location, the notification permission). It suits
delivery apps that hand over one stop after another.

A place link opened while the route chooser is up, with that setting left alone, asks whether the
place is a stop on the trip or its new destination. If Vela is waiting for you to pick a stop or a
start, the place is that pick.

Text shared to Vela from another app's share sheet is read the same way: a Google Maps share link
in it imports or opens as if pasted, another map link opens as a link, and anything else, an
address or a name, is searched. A link or share that would open the map inside the sending app's
window is handed to Vela's own window instead.

On Android 12 and up a Google Maps web link reaches Vela only after its address is added on
Vela's Open by default page, because only Google can prove it owns Google's addresses. Settings >
Privacy > Google Maps links shows whether none, some or all of the addresses are Vela's and
opens that page. Android gives each address to one app. Google Maps, or the Google app, keeps
the addresses it is verified for while its own "Open supported links" is on, so the row says to
turn that off first ([SPEC 5.6](../../SPEC.md#56-search-and-results)).

### Shared lists and custom maps

A shared Google Maps list link, pasted into the box or opened from another app, is read with no
account: the link resolves to the list's id, and one request returns the list's title and
places, each with the owner's note ([SPEC 3.5](../../SPEC.md#35-shared-list-import)). A Google My
Maps link (`/maps/d/...?mid=`) fetches the map's KML and its public viewer page. Its pins come
with their colors, icons and up to 12 photos, its lines and areas are drawn on the map, and each
folder is a layer that a Layers chip can hide. A layer that is one line through 2 to 12 points
gets a row that routes through those points as a trip. An import stops at 2,000 places and 500
shapes.

Either one shows as results under the list's title with a Save offer, and nothing is stored until
Save is tapped. Saving the same list or map again refreshes the list it made, keeping the name,
icon and color set on it. Both need Google: with "Use Vela without Google" on they are refused
([SPEC 5.6, Google My Maps](../../SPEC.md#google-my-maps)).

### Search along a route

With a route on screen, the chooser's chips, the place sheet's along-route chips and the in-nav
search field call `searchAlongRoute`:

- A route up to 25 km is one search centered on the route's middle point, with the template's own
  window (about 25 km) and no ranking point. A longer route gets a window every 20 km from the
  start, at most 10, so the search reaches about 200 km ahead. They go three at a time, and a
  remote dial lowers the count if Google starts turning them away. Their results merge by place
  id. One window failing thins the list; all of them failing is a failed search. There is no
  nearby pass, ambient merge, address geocoding or intent parsing.
- `QueryNameFilter` narrows a typed brand or chain ("Shell", "mcdo") to the places whose name
  holds it. "Pizza", "burger" or "gas station" is a kind of place and keeps every result: the
  words are in the list of words that describe a business, or in the category of most results.
  When no name matches, every result stays too. A brand's places carry its name whole ("CVS
  Pharmacy"), so the list narrows only when at least half the matching names are the query
  itself; "boba", "tacos" or "pho" sits inside many different names and keeps every result, and
  those dishes and drinks are on a short list of describing words too. Once a query is a brand,
  only names that hold it as a whole word stay, so "Arco" does not bring "Arcos Tacos" along. A
  chip's query is a kind of place and is never narrowed.
- `RouteCorridor.alongRoute` keeps results within 3 km of the line and sorts them in travel
  order. The distance shown is the distance along the route to the result plus its distance off
  the line.
- `AlongRouteDetour` then prices the places, because a straight-line gap says nothing about the
  road. One request to the open router's `table` service, on the server the remote settings name
  for every open router request, carries the car, up to 30 places and two points on the route for
  each place, 3 km before and 3 km after it. A place's detour is the time from the first point to
  it, plus the time from it to the second point, minus the time between the two points. All three
  come from the same router, so its free-flow speeds cancel. The place is compared with the
  stretch of the route it sits on, since the router's own road to the destination may not be the
  road the route takes. The distance becomes the road distance from the car. The list goes least
  detour first, in whole minutes, then better rated, then nearer. A place the router cannot reach,
  and any past the first 30, follows the priced ones in travel order. A row says "On the way" under 30
  seconds and "+N min" above. The search waits 3 seconds for the router, and that wait ends on
  time even when the router is slow to answer. With no answer the list stays in travel order,
  without the detour.
- During a drive it searches only the route ahead of the car (`RouteCorridor.ahead`, cut at
  `NavState.traveledM`), so places already passed drop out and distances count from the car.
- A pick becomes a stop. While planning, the destination is kept, the pick is added as a stop
  and you return to the chooser. Closing the search returns there too. While navigating, a pick
  from the list becomes the next stop. A tap on the map during a drive does not add one.

It shares one job with the map search, so the two cancel each other and cannot land out of
order. In portrait the in-nav search page fills the screen, so nothing is written to the map
under it until the page closes
([chapter 11](11-drive-chrome.md#a-parked-drive-draws-nothing)). In landscape the page is a
column beside the map.

### Category chips

`ui/QuickCategories` is the one list behind the map's chip row, the along-route rows, the in-nav
search and the car's lists: Restaurants, Coffee, Gas, Groceries, Things to do, Hotels, Bars, EV
charging, Parking, Pharmacy, ATMs, Parks, Hospitals, Banks, Post offices, Campgrounds. The
in-nav search puts Gas and EV charging first (`forDrive`).

Settings > Search > Quick search buttons changes which show and in what order, everywhere at
once: a switch per chip and a handle to drag it up or down, with Reset to default. The choice is
stored by the chip's fixed English key (`QuickChipsPref`), so it survives a language change and an
update that adds a chip, which lands at the end of a saved order and in its own place when only
the switches were changed. On the map the row ends with a More chip that
lists every chip, the switched-off ones included, and a pick runs that search. A chip switched
off still works when its words are typed. Custom chips of the user's own are not built
(ROADMAP.md).

Each chip sends a fixed English query, which Google understands in any locale and the offline
store expands. Only the label is translated. The fuel chip sends "Petrol station" in regions
whose English says petrol. The Groceries chip sends "Grocery store", Google's category name, and
keeps "Groceries" as its stored key: Google ranks the word "Groceries" across the town whatever
the map shows, and a store a block away can be on none of the pages, while "Grocery store" is
ranked around the view. Bars is removed while "Hide adult categories" is on, since that
filter would empty it. A new chip's query must be one the offline store can expand, or the chip
finds nothing offline.

On the map a chip is a typed search (`quickSearch`). On a route it is `searchAlongRoute`.

### Android Auto

The car's search screen (`SearchCarScreen`) splits typing from submitting the way the phone
does:

- While typing, after a 300 ms pause, it asks the autocomplete over a 20 km window around the
  car's last known position. An empty answer runs the full search.
- A submit, or a tap on a query row, runs the full search. Only a submit shows the spinner.
- When Google refuses or fails, or there is no signal, it answers from open map data the way the
  phone does (`CarOpenSearch`: Vela's own places, then the open search for a far name), and a row
  says so. When Google answers with nothing, it reads the downloaded packs: a typed address first,
  then places within 100 km of the car. The car service opens the packs itself, because a session
  started from the car never runs the phone's view model.
- Up to two matching contacts lead when contacts search is on. Six rows show in total. Tapping a
  result previews a route to it.
- The text goes through the query intents above, so "drive to the library" said into the car's
  mic searches "the library" and opens the route preview on the top hit, and "take me home" lists
  Home as the one row and opens its preview when submitted. Route and ETA phrases search as said.

It does not run the full search per keystroke. That is up to four requests per letter, and
canceling a coroutine does not abort an OkHttp call already running, so a typed word queued a
dozen requests behind the per-host connection limit.

Mid-drive the car has no search. Its drive screen keeps the voice button and End, as Google's
car screen does, and a search along the route or a new stop is made on the phone. Off a drive,
the car's Nearby lists run a quick category around the car and sort by distance.
[Chapter 10](10-android-auto.md) covers the rest.

### Checking search against Google

`SearchParityProbeTest` runs each of its cases twice from the same point and the same map window:
Google's own first page in Google's order, and Vela's whole core search
(`GoogleMapsDataSource.search`, with the nearby page, the ranking and other locations). Each case
has expectations set from Google Maps' own site (a far place typed by name, a city that shares
its name with a nearby town, a chain, a category, an address, a misspelling, another script).
It writes `core/build/search-parity.md` with both lists side by side. It runs only with
`-DvelaParity=true` (`-DvelaParityCase=<id>` for one case) and is not part of CI, since Google's
answers move. The map screen's own steps (the geocoded address row, a name match near the user
replacing a far view) are not run.

`SearchSpotCheckTest` checks search from where the user stands. Each case is a fixture view, a
typed query and what a right answer is: a name pattern within a distance of a point, a house
number and street at the house, or a place in a named city. Both of Vela's paths run with the
app's own calls and the window the map screen would send: the autocomplete rows and the Enter
search. A case misses when the wanted place is not in either path's top rows, when the
autocomplete's first place is far from the Enter search's first result, or when either first row
is in another state. The queries cover chains with and without a place name in either order,
kinds of place, a brand, addresses whole and partial, cross streets, landmarks, postal and airport
codes, misspellings, digits, another fixture city named in the query (also as its last words),
names that end in a town's word, a chain with no branch in the window, a far city typed by
name, and short prefixes. With the
autocomplete's cursor held at the fifth character, two of its seven longer queries miss. A case
whose miss is Google's own answer is marked known with the reason, and reports without failing.
A row far from every fixture is printed without its name or distance, since it came from around
the address that asked. Every request waits 5 s after the last, so a run of 49 cases takes about
20 minutes. It runs Mondays in the Google health workflow, before the stable promotion, where a refusal is only a warning
([SPEC 11, Daily health check](../../SPEC.md#daily-health-check)), and locally with
`-DvelaSpot=true`. The map screen's own steps (the on-device address hits, the extra search for a
house address the autocomplete missed) are not run here either.

Two adb dials try the other paths on a phone that is online. `setprop debug.vela.tune.offline 1`
sends every search down the offline path, and the `VelaOffline` log line counts the places and
addresses that answered. `setprop debug.vela.tune.searchRefusalSim` with 1, 2 or 3 answers
Google's search and autocomplete with HTTP 429, the sorry page or the consent wall, and sends
nothing, so the open-data answer and its card can be seen. Clear both afterward.

## Limits

- Photon receives address-shaped typing even when Google answers. Its request starts in
  parallel with the autocomplete and is canceled only afterwards. Fixing it means waiting for
  the autocomplete first, which delays address rows on the fallback path.
- Offline, only the first 20 place rows get an address filled in (`OFFLINE_ADDR_FILL`). Later
  rows read as bare names until opened.
- The on-device search that runs after a failed online search is thinner than the offline path.
  It has no address fill and no "businesses at this address" step.
- Search along a route reaches about 200 km ahead. Farther places come when you search again
  from closer. It has no offline path and no open-data answer: offline, or while Google refuses
  searches, it reports that the search failed.
- With Google off and no download, a category search reads about 2 km of places around the
  search point. Farther places come only from an installed place pack.
- The detour of a place along a route uses the open router's free-flow times, with no traffic.
  A place on a divided road can be priced from the carriageway it is nearest to, which may be the
  far one.
- Intents need a word table. Estonian, Maltese, Thai and Persian get the English table. Chinese
  and Japanese get no fuzzy pass over their own words, only over the English fallback.
- Saved places do not enter the results list, only the suggestions. A search for a saved
  place's name relies on the provider finding it again.
- The official Telegram app checks for the Google Maps package before it opens any location, so
  on a phone without Google Maps it never asks Vela.
