# 13. Settings and page motion

## What you see

Settings opens over the map as a list of fourteen pages with a search field above it.

- Appearance: the theme, with Material You colors, "AMOLED black for dark" and "Day and night
  while navigating" under it; the map's own light or dark, map look (the Vela look on Liberty,
  or OpenFreeMap's Bright, Positron, Fiord or Black as served), map colors, map buttons (round
  or square); font, interface size, units, clock, language, directions language, Page
  transitions, and the app name ("Call it just Maps").
- Map: traffic, transit lines, bike-share stations, terrain, the layers and parking buttons,
  "Smooth zoom", tilt, "Keep north up", "Turn the map as you drive", 3D buildings, "Fill missing
  buildings", category shortcuts, house numbers, names on the map (English then romanized,
  English then local, local only, or local and English), where the map opens, and "Save where I
  park" ([chapter 1](01-places.md#saved-places-and-lists)).
- Places: "Place icons on the map" (Vela's data, Google's or both; with "Use Vela without Google"
  on, Vela's data alone and the other two grayed), which places the map draws, how far out place
  names show, what a place page loads.
- Navigation: the screen during a drive (kept on, over the lock screen, woken before turns),
  route picker, tolls (a transponder, a warning before a route with tolls), turn arrows,
  road-ahead bar, the written directions on the turn card, the arrow, the road name and the
  route line's thickness, speed limit (and upcoming speed limit changes) and its warnings (over
  the limit, a sharp drop ahead), road numbers first, map keys,
  faster routes taken automatically (the least saving, and whether smaller ones are still
  offered), what a link from another app does, bridge openings, cameras
  ([chapter 3](03-cameras.md)) and FreeFused ([chapter 4](04-navigation.md)).
- Voice: spoken directions, street names, the voice library, speed and volume, and whether the
  voice plays over Bluetooth.
- Android Auto: "Car screen", the switches that change only the car screen (lane guidance, the
  road ahead bar, your speed), and "Show the map on the phone too"
  ([chapter 10](10-android-auto.md)). A setting that changes the phone and the car together stays
  on its own page. With the readiness check turned on, on a test phone, its setup steps come first
  ([chapter 10](10-android-auto.md#the-install-gate)).
- Search: voice search, on-device speech engines, contact search, "Open now on by default",
  "Include places opening soon", whether a tapped result pin zooms in
  ([chapter 6](06-search.md)), and Quick search buttons, a
  page of its own under Search for which category chips show and in what order.
- Saved places: export and import of places and lists, saved routes, parking history.
- Offline maps: area and region downloads, automatic updates, storage
  ([chapter 8](08-offline.md)).
- Privacy: "Use Vela without Google", every switch for what Google is used for in one list, the
  Google session, the request counter, Google Maps links, Clear history
  ([chapter 7](07-talking-to-google.md)).
- Performance: what loads ahead of time, how the map is drawn.
- Diagnostics: diagnostics export, saved trips, a location test, the gyroscope-turned arrow, the
  location and driving simulators.
- Settings backup: one file with Vela's settings, and optionally your places, to move to another
  phone.
- About: version, update channel and checks ([chapter 12](12-releases.md)), map data credits,
  support, the project on GitHub.

Typing in the search field replaces the list with up to ten matching rows. Tapping one opens
its page, scrolls to the row and tints it for a moment.

Back from a page returns to the list, then to the map. A back swipe previews the page
underneath until you release or cancel. Sheets on the map follow a back swipe down with the
finger. Settings > Appearance > Page transitions turns the motion off and leaves Back working.

On a keypad phone every page opens with its Back button focused, and returning to the list
focuses the row you came from.

Assigned map keys repeat zoom, pan and rotation while held
([SPEC 10.3](../../SPEC.md#103-d-pad-operation)).

## Where the data comes from

Nothing here uses the network. Most settings are stored in the `vela_settings` preference file,
which Android backup includes. The motion switch is `PageTransitions`, key `page_transitions`,
on by default. The search index is compiled into the app and matches labels in the app's
language.

## How it is decided

### Pages and Back

`SettingsScreen` hosts a Navigation Compose `NavHost` drawn over the map, and the host owns the
back gesture. The start destination is `MAP_ROUTE` (`main/map`), which is empty and
transparent. `MapScreen` stays composed under it, so the camera is where you left it. Once a
page has slid in, the map counts as hidden: nothing is written to it until the page leaves, so it
draws next to nothing
([chapter 11](11-drive-chrome.md#a-parked-drive-draws-nothing)). The list
is the hub, `settings/hub`, and each page is `settings/<section>` from the `SettingsSection`
enum. Navigation matches routes without regard to case, so the map and the Map page have
different paths.

Opening a page pops back to the hub first, so the stack is never deeper than map, hub, page.
Voice opened from Offline maps replaces Offline, and the map's no-voice notice pushes the hub
before Voice. Back from Voice reaches the hub either way. The one exception is Quick search
buttons, which is pushed on top of Search, so Back from it returns to Search. Its rows are the
category chips, each with a switch and a handle: drag to reorder, or with keys move a focused row
with Up and Down and flip it with OK. "Reset to default" undoes both and is dimmed while nothing is
changed.

### Search

`SEARCH_INDEX` in `ui/settings/SettingsHub.kt` maps each row label to its page, and a new row
is added to it by hand. A query is a case-insensitive substring match on those labels. The
chosen label travels with the destination entry, and the row built with that label
(`Modifier.settingsAnchor`) scrolls into view.

### Settings backup

Export writes one JSON file through the system save dialog: the settings files and the custom
font, each value with its type. "Include places" (on by default) adds Home and Work, saved
routes, search history, the parking spot and its history, and the view the map opens on. What
belongs to one phone stays out: timestamps, crash counters, the simulators, the Google session,
permission prompts, the Android Auto card's answer and where downloads are stored. Saved places,
lists, recorded trips and the last position are not in it. Places and lists have their own
export on the Saved places page.

Import asks first, then makes every setting the file covers match it: a setting at its default
is not written to the file, so import removes that key from the phone. A file from a newer
version is refused, and so is a file over 17 MB, room for the settings and a custom font of up to
12 MB written as text. A font that cannot be put in place leaves the old one and changes nothing.
The app then restarts, since the settings are read once at launch.
[SPEC 10.4](../../SPEC.md#104-settings) has the format and the full list of skipped keys.

### Light and dark

Settings > Appearance has three choices that decide light or dark.

- The theme: follow the system, Light, Dark, AMOLED black, or "Day and night", which is light
  from sunrise to sunset at your location.
- Map: "Same as the app", Light, Dark, AMOLED black, or "Day and night". The last puts the map
  on the sun whatever the theme is, so the app can stay dark while the map is light by day.
- "Day and night while navigating" puts both the app and the map on the sun during a drive or
  in driving mode, whatever the two choices above say. Its switch is hidden when the theme is
  "Day and night" and the map follows the app or is on "Day and night" too, since it would
  change nothing.
- "AMOLED black for dark" turns the dark that comes on by itself true black instead of dark
  gray: the system's dark, either "Day and night", and a night drive. A map on "Same as the app"
  is black whenever the app is. Dark and AMOLED black picked by hand stay as picked. The switch
  is hidden when nothing turns dark by itself, and on the AMOLED black theme, which is black
  every time.

The sun is worked out once a minute from your last position, rounded to about a kilometer.
Without a position from the last day, or without location permission, the app counts 7 pm to
7 am as night. The car screen takes the theme and ignores the map choice
([chapter 10](10-android-auto.md#theme)). [SPEC 6.2](../../SPEC.md#62-palettes) has the rules in
order.

### Where the map opens

Settings > Map > "Where the map opens" has five choices: "Where I am" (the default), "Where I
left the map", "Home", "A place I choose" and "Driving mode". Home is listed only while a Home
is saved. "Use the current map view" saves the middle of the map and its zoom, as the map sits
under Settings, and picks "A place I choose".

"Where I am" opens on the last known position and follows the phone. With location off or
denied it opens where the map was left, and moves to the first fix if one arrives. "Where I
left the map", "Home" and "A place I choose" open on their view and stay there until the locate
button is tapped or a drive starts. "Driving mode" opens as "Where I am" does, in the drive's
layout with no route ([chapter 11](11-drive-chrome.md#driving-mode)), for a mounted phone or
tablet. A link from another app, a shared place and a pinned trip open on their own place
whatever the choice.

The view the map was left on is saved when Vela leaves the screen. It is kept with the last
known position, outside Android backup. The choice and the picked view are in `vela_settings`.
[SPEC 4.7](../../SPEC.md#where-the-map-opens) has the rules.

### Language

Settings > Appearance > Language follows the phone, or picks one of 22 languages for Vela alone.
A new pick takes effect at once. The screen is drawn again in it, and everything Vela writes away
from the screen switches at the same moment: status lines, the drive's notification and its
buttons, spoken alerts and the car screen. A drive keeps running through the change. Turns already
planned keep the language they were made in until the next route.

Android hands Vela's screen, its services and the car screen each their own context, and only the
screen's is re-created. So all the others read one set of resources in Vela's language
(`AppLocale.appResources`), and a change replaces it. The car screen is in Vela's language too,
whatever the head unit's is. [SPEC 9.4](../../SPEC.md#94-interface-language) has the rules.

### Motion

A Settings page slides in over 250 ms while the page under it moves a quarter of the width the
other way. Back reverses it, and a right-to-left language mirrors it.

Map sheets go through `SheetTransition`, 250 ms up and 200 ms down. It keeps a snapshot of the
outgoing sheet until the slide ends, because the state that sheet showed is already cleared.
Each kind of sheet has one stable key (`BottomOverlay`), so place details that arrive late do
not replay the entrance. The animation is handed that key and nothing else, and one snapshot per
key is held beside it (`HeldSnapshots`) until the sheet has gone. Handed the whole screen state,
it kept every state it ever saw, and with them every route that had been dismissed. A canceled
back swipe returns the sheet and changes nothing.

The place page is the exception: it stays composed under the trip planner for the same place
(`KeptPage`), unseen and untouchable, so Back only has to place and draw it. It comes back at the
height, scroll position and tab it was left at, and costs its memory while the planner is up. A
drive takes it down after 6 s.

In the expanded route chooser the turn list is filled a row a frame after its first screenful, so
pulling a long route up does not stall on it.

The step list keeps its own animation, shared with the navigation bar. When browsing and
navigation swap, the top controls fade and slide (`NavigationChromeTransition`). The map and
the guidance session stay live.

`PageTransitions` switches all of this off. It does not affect dragging a sheet by hand, the map
camera or the photo viewer.
[SPEC 10.4](../../SPEC.md#page-transitions-and-predictive-back) has every duration and
exception.

### Keypad focus

Every page is built on `SettingsScaffold`. On a phone with no touchscreen, or with a physical
D-pad, it requests focus on Back every 50 ms while nothing is focused and no key has been
pressed, because the window can take focus away just after the page opens.

Down from Back goes to the page's first control and Up from it returns to Back. Both are wired
by hand, because Compose's own directional search clears focus at the edge of the top bar. Left
and Right with no target are swallowed for the same reason.

A page asks for focus only once its entry is RESUMED (`LocalSettingsPageActive`), so a page
sliding in does not take focus from the one being left. [docs/dpad.md](../dpad.md) covers the
rest of keypad operation.

## Limits

- A saved map view keeps its center and zoom. A map left turned or tilted opens north-up and
  flat.
- The search finds only the row labels listed in `SEARCH_INDEX`, which is kept by hand. A row
  inside a collapsed section, such as Voice speed, is not listed.
- Android 13 and 14 show the back preview only with the system's predictive back developer
  option on.
- When Settings is the first thing in a session to take focus, focus requests do nothing until
  a key is pressed. That first press lands on Back.
- Open search, picking an area or a point on the map, transit guidance, the alternates list, a
  minimized route picker, and the place sheet and step list during a drive handle Back
  themselves and do not follow the swipe. Back during a drive asks before ending it.
