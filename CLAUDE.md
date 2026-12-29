# Vela - maintainer notes

Vela Maps (`app.vela`) is a maps and navigation app for Android phones without Google Play
services. The map is open data. The phone asks Google's public web endpoints, with no account
and no key, for search, place details, routes and traffic. There is no Vela server. GPLv3.

This file is the short list of rules and traps for anyone changing the code, human or AI. How
the app works is in [SPEC.md](SPEC.md) (every rule and constant) and [the book](docs/book/README.md)
(each subsystem explained). Until October 2026 this file was a dated log of everything ever
tried; that version is in the git history (`git log -- CLAUDE.md`).

## Rules

### Docs go in the same commit

A change to behavior updates the docs it touches in the same commit:

- `SPEC.md`: the technical reference. Every contract, constant and threshold.
- `docs/book/`: the chapter for that subsystem, with the real numbers.
- `FEATURES.md`: one line per thing the app does.
- `README.md`: only if what the app is, or what reaches Google, changed.
- `ROADMAP.md`: open items only. When something ships or is proven dead, move its entry to
  `docs/ROADMAP-HISTORY.md` with one or two lines on why. Work that is built but has not been
  seen on a phone or a drive stays listed in `ROADMAP.md` ("Built, not yet checked on a drive")
  until it has.
- This file: only for a new rule or trap.

`scripts/check-docs.sh [range]` checks this. A commit that changes `app/src/main/` or
`core/src/main/` must also change `SPEC.md`, `FEATURES.md`, `README.md`, `ROADMAP.md`,
`PRIVACY.md` or a Markdown file under `docs/`. Tests, translations and files a tool writes are not
code to it, and a commit whose subject starts with `Docs:` is skipped. A change no reader of the
docs could notice (a refactor, a log line, a crash fix the docs already describe) says so on a
line of its own in the commit body:

```
Docs: none (refactor)
```

The pre-push hook runs it on the commits being pushed that no branch on GitHub has yet
(`--new-only`, so a branch with canary merged in is not held to canary's older commits), and the
Location guard workflow fails a push that misses. A pull request gets a warning per commit instead. Add the docs before it lands: a docs
commit on the pull request that the squash merge folds in, or the `Docs: none` line in the squash
message. A cherry-picked commit is amended the same way.

A new doc file is not published until it is in `PAGES` in `scripts/build-docs-site.py` and in
the nav in `site/mkdocs.yml`. Run `python3 scripts/build-docs-site.py --strict` before pushing
a docs change.

### The repository explains itself

Someone who opens this repository with no other context has to be able to tell what the app
does, what is open, what was tried and dropped, and what is unverified. Nothing that matters
lives only in a chat, a local branch or one machine.

- Every branch with work on it is pushed to GitHub. A branch whose work has landed is deleted,
  here and there. No local-only branches.
- Two branches on GitHub are triggers and stay: a push to `old-android-smoke` runs the release
  build on Android 8.0 and 9 emulators, and a push to `feed-probe` runs the review feed probe
  from a clean machine (SPEC 15, Other workflows). They hold no commits of their own. Before
  calling any branch, tag or release stale, read what uses it and say what it is.
- A measurement, a decision and its reason go into `SPEC.md`, the book or the roadmap history
  in the commit that acts on them. An idea that was tried and dropped gets its dead-end entry
  with the numbers that killed it.
- Review findings on a pull request are posted on the pull request.

### How the docs are written

- Describe what the code does now. When behavior changes, rewrite the passage. Do not stack a
  dated correction on top of the old text.
- No stories. Not how a bug was found, who reported it, which phone it was seen on, or what
  was tried first. A rule that exists because something broke is one sentence: the rule and
  what it prevents.
- A measurement that justifies a constant stays, as a number, with the fixture it was taken on.
- Short plain sentences. Say a thing once. No summary paragraph that repeats the section.
- No "not X, but Y" framing, no "the honest answer", no "load-bearing", no bold lead-in on
  every bullet, no "(device-verified)".
- No em dashes. US English.
- If a fact is in SPEC, other files link to it and do not restate it.

### Say who is talking

When someone known from another project opens an issue, a pull request or a discussion, or
replies in one (a maintainer of OSM tooling, a data source, another maps app, a well-known
contributor elsewhere), say so when the thread is presented, with the project. It changes how
the reply is written. Nominatim's maintainer has written here (SPEC 15, the Overpass exit).

### No AI attribution

No commit, pull request, issue comment, release note or file carries a `Co-Authored-By` line
for an AI, a "Generated with" line, or anything like it. This overrides whatever the tooling
asks for. `scripts/check-writing.sh [range]` checks commit messages and added English lines for
attribution, British spellings and em dashes (translations may use dashes); the pre-push hook
runs it on the range being pushed. Install the hooks once per clone:

```
bash scripts/install-hooks.sh
```

Issue comments, pull request bodies and release notes are not seen by any check. Read them
before posting.

### US English

Code, comments, docs, commits and the base strings are US English. Exceptions, all data:
`values-en-rGB`; strings that must match a foreign source (OSM tag values such as
`fitness_centre`, the MOTIS field `cancelled`), where a keyword list keeps both spellings;
platform names (`isCancelled`); GitHub's workflow function `cancelled()`; and the name of the
Open Government Licence, which the UK fuel price credit must quote. After a spelling
sweep, grep `.github/workflows` for `cancelled()` before pushing: `canceled()` does not parse
and the workflow fails with zero jobs.

### Location hygiene

Git history is permanent and public. A maps developer's test coordinates, screenshots, sample
addresses and "checked on a drive to X" notes add up to where the developer lives.

- Before a place, address or coordinate goes into the repo, ask whether it was chosen for a
  reason anyone could have. If it is there because it is near the author, replace it.
- Fixtures: Davis and Sacramento, California (box `38.30,-122.00` to `38.90,-121.20`, example
  address `1451 W Covell Blvd, Davis, CA 95616`), San Francisco for a big city, Delaware or
  Kentucky for per-region data, the District of Columbia, and major world cities.
- A number measured in the maintainer's own area identifies it. Measure on a fixture and name
  the fixture.
- Workflow inputs, run names, bake order and release notes are public too. Bake whole
  countries or the whole catalog, never the maintainer's region by itself.
- An assistant that knows where the user is must not write it into code, docs, commits or its
  own notes. Use it while reproducing a bug; write up the mechanism only.
- Screenshots use Settings > Diagnostics > Simulate my location and Simulate driving. Check
  the corners: recents, labels and street names.
- Recorded trips, diagnostics exports and adb dumps hold raw GPS. Never attach them to an
  issue or a commit. The in-app Share on a trip trims the ends (`core/replay/TripScrub`).
- When reading someone's recorded trip, print road names as tags (R1, R2) and never a name or
  a coordinate. A tool's output is a transcript too. The study harness prints instructions both
  after a `|` and inside quotes; mask both.
- A log line never carries a coordinate, typed text or a place name. A page probe logs
  `location.pathname.split('/@')[0]`: Google puts the session's location after `/@`.
- `scripts/check-location.sh` runs in the pre-push hook against a private list at
  `~/.vela-location-terms` and fails the push when a term matches. It never says which. CI
  runs the same test from the `LOCATION_TERMS` secret. After editing the list:
  `gh secret set LOCATION_TERMS < ~/.vela-location-terms`.

### What Vela never does

- No Google Play services, Firebase, Fused location, Play Integrity or any Google SDK.
- No static Google API key. Requests are made the way a logged-out browser makes them.
- No Vela backend, account or telemetry.
- No proprietary assets in the repo (fonts, map data, voices).

## Build

```
./gradlew :app:assembleRelease          # what goes on a phone
./gradlew :app:compileDebugKotlin       # compile check
./gradlew :core:test :app:testDebugUnitTest
```

- Run release builds on a device. A debug build drops frames (14.8% janky against 1.1% on a
  Pixel 4a for the same gestures) and reads as a performance bug.
- Never uninstall Vela from a test phone: it deletes saved places, trips and permission
  grants. Install over it with `adb install -r`, with `-PappVersionCode=` set to the installed
  build's code. A side-by-side test build is `-PappId=app.vela.dev`.
- A fresh clone needs the vendored binaries first (OsmAnd router jars, the Cronet AAR, the
  sherpa-onnx AAR). `docs/BUILDING.md` lists them.
- Toolchain versions are in `gradle/libs.versions.toml` and `gradle.properties`. compileSdk
  37, targetSdk 35, minSdk 26, Java 17. AGP 9 builds Kotlin in: there is no
  `org.jetbrains.kotlin.android` plugin and no `kotlinOptions`.
- Do not take core-ktx 1.19, navigation-compose 2.10 or hilt-navigation-compose 1.4 in
  passing. They pull Compose from 1.7 to 1.10 across the app, which is its own job.
- The Gradle actions (setup and wrapper validation) stay on v5. From v6 their caching is closed
  source under Gradle's terms. Every action in every workflow is pinned to a commit SHA, and a
  new workflow declares `permissions:`.
- `libmaplibre.so` is Vela's own build (`engine/patches`, SPEC 6, The map engine). A change to a patch or
  to `scripts/build-map-engine.sh` raises the number in `vela.mapEngine`; push the branch and wait for
  `map-engine.yml` before CI can build an app with it. A MapLibre upgrade starts with the patches: the
  script stops at one that does not apply.
- Library versions held for the build tools' sake (lint, the plugin classpath, the baseline
  profile module) are at the top and bottom of the root `build.gradle.kts`.

### MapScreen is at two size limits

`MapScreen` is at the JVM's 64 KB method limit and at ART's verifier limit. The debug compile
catches the first ("Method too large"). Nothing at build time catches the second: the release
build compiles, then dies at launch on Android 14 with `VerifyError`, and on Android 16 the
screen silently stops recomposing.

- Add no new call or parameter to `MapScreen`. Put new pieces in a child composable or a
  holder object (`RouteActions`, `SavedActions`, `ShapeActions`, `MapFloaters`, `NavCorner`).
- After any edit to it, build debug and release, install the release build, and read logcat
  for `VerifyError`.

## Releases

- Each channel has its own repository (SPEC 15, Channels): stables here, every nightly in
  `PimpinPumpkin/vela-nightly` (each kept), the one `canary` release in
  `PimpinPumpkin/vela-canary`. Each newly published release is an item in the GitHub feed of
  everyone who stars or follows the repository it is in; an edit or a moved tag is not. So the
  only release made here is the weekly stable. `scripts/app-release.sh` does every publish
  (`--dry-run` prints the writes).
- The release repositories are written with the secret `RELEASE_REPOS_TOKEN` (Contents read and
  write on those two only). Their tags point at their own README commit, so each release's notes
  end with `commit: <sha>`, the commit here; the updater, the nightly cut and the promotion read
  that line. Keep it the last line, keep their releases full releases (not prereleases) and the
  newest nightly marked Latest: the updater reads `releases/latest` there.
- Never make a `v0.*` tag here without a release. Builds from before the move read the newest
  three app tags here on the nightly channel and offer nothing when none has a release. Never
  delete the `canary` release here or the `v0.*` releases still here: older builds read them.
- `canary` is the working branch. Pushing it updates the `canary` release in the canary
  repository in place. The one here stopped with the repository variable `CANARY_IN_MAIN` at
  `false` and stays as it is. The release's tag is also named `canary`, so the bare name is
  ambiguous to git: push with `git push origin HEAD:refs/heads/canary`, and name the local branch
  something else.
- Refresh a release in place, never by deleting and creating it again. GitHub lists releases by
  the UTC date of the tag's commit, then by tag name, so moving the tag is what moves a release up
  the list.
- Two workflows commit to `canary` as `github-actions[bot]`: `baseline-profile.yml` (the startup
  profile, monthly) and `cronet-build.yml` (the Cronet pin, after its 7-day soak). Fetch and
  rebase before pushing canary. A forced push drops their commits.
- `main` builds and tests on push. A daily job (10:30 UTC) cuts a nightly `v0.5.<run>` in the
  nightly repository when main has moved. Mondays 16:00 UTC the newest nightly is published here
  as the stable: same tag name, same files, on the commit its notes name. Do not dispatch CI per
  merge.
- Releases are cut inside `ci.yml` because the version code is `(2000 + run number) * 10`
  plus a chip digit. Another workflow would restart the count.
- Commit subjects are the changelog users read in the app. Write them as plain sentences
  about what changed for the user. Start a docs-only commit with `Docs:`; it is left out, as
  are changes that only touch docs paths. Start work built behind a switch that is off for
  everyone with `Hidden:`; it is left out too, and the commit that turns it on is the one
  users read.
- A stable's notes lead with a short hand-written "What's new" list. The in-app dialog shows
  the release body as it is.
- `release.yml` ("Release now") takes main's head to a nightly or a stable in one manual run
  and is the only by-hand path: it cuts through `ci.yml` and promotes the build it cut, with
  the What's new list as an input. It is the maintainer's to start, or to approve each time.
- Never name a release `v0.5.0` by hand. The updater reads the run number out of the tag.
- Never push `apiNightly` or `apiCanary` in the signed file's `links` while builds without those
  keys are in use. A build rejects the whole bundle over a link name it does not know.
- Contributor pull requests are read in full and tested before they land, and are taken by
  cherry-pick with the author kept.
- A pull request is presented for review in this order: what it does, what was tested and on
  what, what was not tested, the edge cases and known gaps, then the verdict and where the risk
  sits. The diff is re-read before presenting.
- Ready means every check the rigs here can run has been run: the phone, the Desktop Head
  Unit, the mock location provider, the simulated drive, the unit tests. What is left on the
  not-tested list is what needs a real car, another country or another person. An untested
  item that could change the verdict makes the verdict not ready, and the review says what
  would make it ready. A verdict that moves when the list is questioned was wrong when it was
  written.

### The other releases are the download backend

Every tag that does not start with `v0.` is file hosting: voices, speech models, the Cronet
and sherpa builds, the map engine, routing regions, place packs, the places and basemap archives, overlays,
map fonts, road features, cameras, grid cells, UK fuel prices. Those files exist nowhere else.

- Anything that deletes or edits releases selects by the tag pattern `v0.*`. Never by
  "prerelease" or age. A cleanup that did otherwise took four offline features down.
- The repository has hundreds of releases. Page through `gh release list`, or bound it by tag.
- A workflow lists the app's releases here with `scripts/app-releases.sh`. The REST release listing
  returns every asset of every release: a page of 100 is 25 MB and takes 9 s, and a promotion
  failed on HTTP 504.
- A new data release, and each of the `cells-<region>` set, is created on the root commit
  (`CELLS_RELEASE_TARGET`). Made on HEAD, it sorts above the app's releases, and Obtainium reads
  the first hundred.
- The Actions token has 1,000 API requests an hour for the whole repository. GitHub calls in
  a workflow go through `scripts/gh-retry.sh`, and a bake leaves 200 for everything else.
  `RELEASE_REPOS_TOKEN` has its own limit and goes through `gh-retry.sh` too.
- Bakes have no schedules of their own. `bake-conductor.yml` starts one at a time from
  `tools/bake-schedule.json`. A new bake is an entry there. The exceptions are `fuel-gb.yml` (UK
  fuel prices, hourly) and `tolls.yml` (toll prices, weekly), each on its own cron: each fetches
  one small file and spends no API request while its source is unchanged.
- A release holds at most 1,000 assets. A bake that adds a file per run deletes the ones its
  manifest can no longer name (`scripts/prune-patches.sh` for archive patches), or new regions
  stop uploading.
- Every OSM extract download goes through `scripts/fetch-pbf.sh`.
- A manifest is derived from the files on its release (`scripts/repair-*-manifest.sh`), never
  from one run's own output. A pending job in a concurrency group is canceled when a newer
  run joins, after its files are already uploaded.
- Under `set -o pipefail`, `gh api --paginate ... | head -1` dies with exit 141. Use `sed -n 1p`.
- A job that fails for a reason no retry can fix (an upstream source with no data, a build a
  newer push has overtaken) ends green with a `::warning::`. A red run is mailed, retried by the
  conductor and shown as failing on the dashboard, so it is kept for things someone must fix.

### GitHub Pages is one artifact

`fdroid-repo.yml` deploys the landing page (`site/`), the F-Droid repository (`/repo`), the map
fonts (`/fonts`) and the docs site (`/docs`) together. A second Pages workflow would replace
all of it. Never rerun only a failed deploy job; start a fresh run.

The same workflow also publishes the landing page, the press page, the privacy page (built
from `PRIVACY.md` by `scripts/build-site-privacy.py`, so edit the Markdown, never an HTML
copy) and the press kit to
velamaps.org (Cloudflare Pages, project `velamaps`). That is the website only. `/repo`, `/fonts`
and `/docs` live at the GitHub Pages address and must stay there: installed apps fetch their map
fonts from it and every F-Droid client points at it. Do not set a custom domain on the GitHub
Pages site, which would turn that address into a redirect.

### Keys

- App signing: `~/.vela-signing/vela-release.jks`, repo secrets `VELA_KEYSTORE_*`. The
  certificate's SHA-256 is published in the README.
- F-Droid index: `~/.vela-signing/fdroid.p12`.
- Remote settings: `~/.vela-signing/vela-calibration.key`. The public half is pinned in
  `CalibrationStore.PINNED_PUBLIC_KEY`.

None of these is ever committed.

## Remote settings (`calibration.json`)

The request templates, response paths, word tables, fleet defaults and tuning dials are in a
signed file the app fetches at launch (SPEC 11).

- To ship a fix without a release: edit `calibration.json`, raise `version`, run
  `./scripts/sign-calibration.sh`, commit the file and its `.sig` to main.
- `Calibration.DEFAULT.version` stays 1 so that any published file wins.
- A new field in `Calibration` also needs reading in `CalibrationStore.parseBundle`. Grep for
  the field name there. Fields have been added and never parsed.
- A new Google request goes into calibration the day it ships.
- Every link to the project itself (repository, releases, site, this file) comes from
  `VelaLinks` (SPEC 11.4), never a literal, so a moved repository or a renamed account is a
  signed `links` push and a defaults edit, not a hunt through the code.
- The website carries a copy of the file and its signature (`fdroid-repo.yml` publishes them
  with the site), and the app reads that copy when GitHub does not answer. Keep both files in
  the same commit; the site deploys on a push to either.
- Before pushing a change, run the health probe against it:
  `./gradlew :core:testDebugUnitTest --tests '*GoogleHealthProbeTest' -DvelaLive=true`.
- Read the live file before saying a dial is off. Compiled defaults and fleet values differ.
- `tuningCanary` sets a dial for canary builds alone (version name ending in `-canary`). Try a
  new rule there before it goes in `tuning`.
- A dial that opens the app up for inspection (WebView inspector, network log, reply dumps)
  reads `AppTune.localOn`, which only adb can set.
- A new dial is read through `Calibration.tune` or `AppTune` with its key as a literal, is
  clamped if it sizes or times something, and gets a row in SPEC 11.5. `TuningDialsTest` fails
  without the row.
- A new rule in routing or spoken guidance ships with a dial that turns it off (on by default)
  and its thresholds as dials, so a rule that misbehaves can be switched off or retuned with a
  signed push the same day. The logic itself still needs a release.

## Layout

- `:core` has no UI. It holds everything that talks to Google and the open services, routing,
  navigation, parsing, and the offline stores. `:app` is the Compose interface. MapLibre and
  Android UI types stay out of `:core`.
- `core/data/MapDataSource` is the one seam. `GoogleMapsDataSource` implements it.
- `:app` cannot be read from `:core`. A setting that must act inside `:core` is mirrored into
  a flag there (`NoGoogle`, `LowRamMode`, `LowDataMode`, `CategoryFilter`, `RoutingPrefs`, `RoadNumbers`).
- Settings are process-wide holders (`ui/AppTheme`, `ui/Units`, `ui/PlaceContent.kt` and the
  like), started in `VelaApp`. A holder that is not started there reads its default on every
  launch.
- `MapViewModel` is large. Navigation lives in `NavController`, reached through `NavController.Host`.
- A hidden Google page is a subclass of `web/HiddenWebView`. Never copy the WebView plumbing.
- `NavSession` counts stops only while the engine's route (`_state.route`) is the very object
  in `planRoute`. Replace both together or neither.
- `MapViewModel` and `NavController` properties that an `init` collector touches are declared
  above `init`. `viewModelScope` is `Main.immediate`, so a collector's first pass runs inline,
  before anything declared below exists.

## Traps

### Kotlin and Android

- In a Kotlin raw string, `${'$'}{x}` is not a template. It emits the literal text.
- A `$name` followed by a CJK character parses as one identifier. Write `${name}`.
- In `strings.xml` a raw apostrophe fails the release resource merge, and a raw double quote
  is silently removed. Escape both. A warm Gradle daemon hides this; CI does not.
- Match a placeholder's type to its argument. `%d` given a String crashes.
- Android's regex is ICU. `\p{IsHan}` and an unbalanced `}` throw on a phone and pass every
  JVM test. Use `Character.UnicodeScript` or `\p{Han}`, and `Regex.escape` for literal text.
- A `Regex` that throws in an `object` initializer takes the whole object down for the life of
  the process. Never build a `Regex` inside a per-item loop either.
- A literal `*/` inside a KDoc comment (a wildcard mime type, `del_*/ins_*`) ends the comment.
- `android.location.LocationListener` is implemented as an explicit object with all four
  callbacks. The lambda form crashes on Android 10 and below.
- `Locale("zh-TW")` makes a bogus language. Use `Locale.forLanguageTag`.
- Read the device locale from `Resources.getSystem()`. `Locale.getDefault()` is the in-app
  language once `AppLocale.wrap` has run.
- `createConfigurationContext` takes an override: a `Configuration()` with only the fields to
  change. A full copy holds the window size, density and orientation the Activity was created
  with for its whole life (it handles rotation and picture-in-picture itself), and a context made
  from another configuration context drops the first one's override.
- The 12 or 24 hour clock is a device setting, not the locale. Use `Clock24` / `ClockFormat`.
- `InputStream.readNBytes` is API 33. minSdk is 26.
- An early `return@forEachIndexed` inside a composable lambda can crash the Compose compiler.
- `withTimeoutOrNull` only interrupts at a suspension point. A blocking socket read or the
  offline router's native compute outlives it. Run those on an unstructured scope so the
  deadline can abandon them, and never gate later work on that job's liveness alone.
- In app unit tests `org.json` is a stub and `android.util.Log` throws unless
  `isReturnDefaultValues` is set.
- aapt un-gzips and renames an asset ending in `.gz`. Use a neutral extension.
- `PolylineCodec` handles 5, 6 and 7 decimals. Keep its accumulators 64-bit.
- A "changed since last frame" test against a value that starts as NaN is never true. Test
  `isNaN()` first.
- `File.renameTo` fails across volumes, and the cache folder is always internal. Stage a
  download beside its target, and move the old copy aside before the swap, never delete it.
- A point at a distance along a line is `RouteProjection.pointAt` (a binary search). A scan
  from the start inside a loop over the same line is quadratic on a long route.

### Network

- The shared OkHttp client has a 12 second call timeout. A download through it stops
  mid-body, the error is swallowed, and the file silently never installs. Every large
  download uses a client with `callTimeout(0)`.
- On a Google host `callTimeout(0)` is not unlimited: the Cronet transport bounds it at 30 s.
  A Google reply of megabytes takes a client with a set deadline
  (`GoogleMapsDataSource.largeReplyHttp`).
- Parse a large response from the stream into a small DTO. Reading the body to a string and
  building a JSON tree holds five to ten times the wire size.
- Every request that can reach Google goes through the shared client, which counts it and
  hands it to Cronet. A separate client breaks the count and the browser identity.
- Google requests send the calibrated browser identity (`calibration.current().userAgent`,
  `BrowserHeaders`). OSRM, Valhalla, Nominatim, Photon, Overpass and Transitous get
  `VelaConfig.VELA_UA`, the honest one. Never mix them.
- Never add a Google request value every install sends identically. Derive counters, callback
  names, spans and viewports per session (`RequestShape`, `BrowserViewport`).
- Timed Google requests are spread with `core/util/Jitter`.
- Never probe Google's review feed from the maintainer's own connection.
- A desk-side tool that asks Google more than a handful of times (line captures, probes, studies)
  waits at least 5 s between requests, or runs from a CI runner. Google throttles the whole public
  address, and a phone on the same network then gets empty searches.
- Any new Overpass query goes through `OverpassEndpoints.run`. Nominatim's maintainer asked
  Vela off public Overpass for bulk work; baked files are the first source.
- A long download runs through `MapViewModel.downloadLaunch`, which outlives the screen and
  holds a foreground service, and it shows a Cancel wherever it shows progress.
- An empty answer from the nearby-places fan-out is a failure, not a result. Never cache it.

### WebViews

- Every WebView calls `WebViewIdentity.apply`. Never set `userAgentString` by hand.
- A script that calls a bridge goes through `JsNames.of`, which swaps in the per-process names.
- A new WebView-built fetcher calls `SessionRotation.consumeCacheClear`.
- Google's tab and button labels embed the place name. Strip it (`STRIP_PLACE_NAME_JS`) before
  testing a label for a word.
- A hidden WebView is 0 by 0 unless given an offscreen viewport, sized in CSS pixels times
  density.
- Pause a hidden WebView when its fetch is done. A loaded Google page keeps a compositor and
  timers running.
- A Compose dialog cannot be made to cover the system bars. A full-screen viewer leaves the
  bars visible and draws a gradient under the status bar.

### The map (MapLibre)

- `maxzoom` on a layer is exclusive.
- `getMetersPerPixelAtLatitude` is meters per dp, not per physical pixel. The scale bar sized
  itself in pixels and its label was too large by the screen's density.
- Past a GeoJSON source's `maxzoom`, every visible tile lays out all of its parent's
  features. A dense source gets maxzoom 16 to 18.
- An 8-digit hex color string is rejected and falls back to opaque black. A layer at opacity
  0 is skipped at render and returns nothing to `queryRenderedFeatures`. An invisible but
  queryable layer is black at opacity 0.004.
- An unstyled `LineLayer` draws black. A new twin layer is colored in every palette function.
- A `fill-pattern` from the style cannot be cleared. Hide the layer and add a flat twin.
- An image added under a name the sprite also has loses to the sprite. Use `vela-` names.
- Draw order and collision order are the same thing: the topmost symbol layer places first.
  A layer that must not evict icons goes below them.
- A label along its line flips to stay upright when its first letter passes its last on screen,
  with no margin, so on a line running up a drive's screen it flips back and forth. A level label
  (`text-rotation-alignment` viewport) cannot flip.
- The draw order is the table in `ui/map/MapLayerOrder.kt`. A new layer goes in a group there
  and is placed by a rule there; `MapLayerOrderTest` fails on a layer in no group or out of order.
- The water names and the one-way arrows draw among the roads. "Under every label" is
  `MapLayerOrder.firstLabel`, the lowest symbol layer at the labels' level; a raw first
  `SymbolLayer` lookup puts a layer among the roads.
- A filter change or a data-driven paint change re-runs placement for the whole layer. Do not
  key either on drive progress.
- The style's own source id changes when a downloaded basemap is mounted. Reach the basemap
  source through `basemapSrc(style)`.
- Liberty's layers that the palette functions do not name keep their light colors in dark
  mode. Name new ones.
- `querySourceFeatures` and `queryRenderedFeatures` block on the render thread. Gate them by
  time and distance, never per frame or per idle event. A busy or capped render thread makes each
  one wait a frame or more: count a time floor from the end of the last query, not its start,
  stop a run of them when one waits long, and never query a hidden map (`OverlayGate`).
- `setMaximumFps` is slept out on the render thread after each frame, and the main thread waits
  on that thread when the map's surface changes (the app coming back, the screen turning on, the
  phone turning). A cap of 1 under Settings froze the app for a second each time. Keep a hidden
  map quiet by writing nothing to it, not with a cap.
- Camera-idle fires after every `moveCamera`, 60 times a second while a ticker follows. A finger
  drag fires none until the finger lifts, so a drag cannot stand in for a followed fix.
- The view model hears the view once a second while the map follows a moving fix. A per-view
  fetch that cancels its request for each new view never lands when the reply takes longer. Ask
  through `ViewFetch`, which leaves a request that is out to land for up to 15 s.
- A SurfaceView's window hole does not follow a Compose resize. Recreate the view.
- An interceptor on MapLibre's HTTP client is installed after `MapLibre.getInstance`.
- MapLibre holds every HTTP request, with no timeout, while its connectivity receiver says there
  is no network, a request an interceptor would answer included. `MapLibre.setConnected(true)`
  lifts the hold and `setConnected(null)` hands it back to the receiver.
- MapLibre cancels every tile request it waits for when the zoom crosses a whole level, and past a
  source's last level it then asks for the same address again. Tile requests go through
  `TileKeeper`, which keeps the download. A new hook goes on its inner client, not in front of it.
- MapLibre asks for a tile again only after an `InterruptedIOException`, a `SocketException` or
  another connection error (`HttpRequestImpl.getFailureType`). An interceptor that throws a plain
  `IOException` leaves a hole in the map.
- A `MapSnapshotter` given a JSON style adds the style builder's sources inside its constructor,
  before its native object exists, and the add throws. Write the source into the JSON.
- The pmtiles path never cold-fetches a tile two or more levels under the camera. A layer
  whose archive stops at z17 arms at z17 and gates visibility by opacity.
- A streamed `pmtiles://https://` source goes through `StreamedPmtiles` (`overlaySource`), never
  straight to MapLibre: since MapLibre 13 its PMTiles cache answers one range with another's
  bytes and the source fails with `incorrect header check`. A `pmtiles://file://` source loads.
- The bundled style JSON is one minified line. Edit it with a script that re-dumps compact.
- Never keep a `Layer` object from `style.layers` past the call that fetched it. Keep the id
  and the style, and look the layer up again on that same style: after a reload the old
  objects point into a style that is gone.
- A coroutine that holds a `Style` across a suspension checks `style.isFullyLoaded` before it
  touches it again. A reload (satellite, the map look, light or dark, all reachable mid-drive from
  the step list) kills the old style before an effect keyed on `styleRef` restarts, and any call
  on it throws.
- `setAllGesturesEnabled(true)` turns every gesture on, tilt and rotation included. Apply a
  gesture setting after it.
- Three things move the camera to the fix in the first second of a launch: the first run of the
  recenter branch, the first target fly, and the launch-center effect. A map that opens anywhere
  else starts with all three marked done (`startFramed` in `VelaMapView`).

### Frame rate

- Measure before changing physics. Record the screen and take a Perfetto trace. A hitch at
  the GPS fix rate is main-thread work.
- `dumpsys gfxinfo` cannot see the map, which draws on its own GL thread. Use
  `debug.vela.fps` (read at map creation) and `scripts/map-fps.sh`.
- How long a wait is, app against app: `scripts/speed/race.py` (a cold start to a drawn map, a drive
  opened from a link), read off a film of the screen.
- How even a zoom is: `scripts/jitter/zoom_trace.sh out.pb [app id]` traces scripted pinches over a
  fixture city, and `scripts/jitter/zoom_frames.py out.pb` prints the share of pictures that came on
  the screen's next step, a step late or later, and the render thread's time for each. `scripts/jitter/phone_session.sh`
  compares two test copies in turns with them and removes both after.
- `debug.vela.hide "<prefix or type:symbol>"` hides layers for bisecting.
- Check thread CPU first: `adb shell top -H -b -n 2 -d 5 -p <pid> -o TID,%CPU,CMD`.
  MapLibre's native threads inherit the name of the Java thread that started them.
- Test in a dense city at replay speed, with cool-downs. The 4a throttles after a few minutes
  and every number drops.
- A layer A/B (`debug.vela.hide`) alternates its arms in a balanced order and has a placebo arm
  with some other layer hidden. The first sweep into a zoom level pays for cold tiles, so the
  arm that always goes first looks worse. Compare total frames over identical gestures.
- A `withFrameNanos` loop needs an idle exit, and every write in it is change-gated. A parked
  drive must draw nothing.
- Anything that moves with the drive's camera is a location indicator layer (`DriveArrowLayer`): its
  place is paint, and lands in the camera's own frame. A GeoJSON symbol updated per frame lands late
  at random. A Compose overlay projected from the camera is on another surface and can be a frame
  apart from the map; it is for what the map cannot draw.
- A map source costs CPU on every frame and at every zoom level crossed, empty or not. Make a GeoJSON
  source with `Style.addFedSource` and feed it with `Style.feed`, which take an empty one out of the
  frame; fed any other way it stays out with its data in it. One that holds little gets
  `SPARSE_MAX_ZOOM`. A new source needs a reason not to share one.
- A map drawn less often than the screen refreshes needs `MapDrawGate`. While the camera moves MapLibre
  asks itself for every display frame, however rarely the app moves it.
- A layer painted on every drive step calls `Layer.paintAtOnce` when it is made. Without it each paint
  stacks a 300 ms ease of all the layer's properties on the ones still running.
- Route geometry is never moved per frame. The moving cut is a paint change on a short piece.
- An `alpha` below 1 on a `graphicsLayer` renders offscreen. Use
  `CompositingStrategy.ModulateAlpha`.
- Read fast-moving values in the layout or draw phase. Give composition threshold booleans.
- No blocking IPC or file IO in a composable body. Use `produceState` on `Dispatchers.IO`.
- A new large or native allocation registers a releaser with `MemoryPressure`.
- `AnimatedContent` hashes its target state some eight times for every change. A target that holds
  `MapUiState` or a route is hashed through their own `hashCode`, which reads a few small fields:
  keep it that way.
- Do not unbound the nearby-places fan-out (four parses at a time). Unbounded, it filled the
  heap and stalled every allocation.

### Compose

- A Compose `DropdownMenu` or `AlertDialog` cannot be given focus. Use `VelaMenu` and
  `VelaDialog`.
- Android 8.x gives focus to the first focusable view after `clearFocus` and when the window
  opens, even in touch mode. A field whose focus opens something must be unfocusable until a tap
  arms it there (`SearchBar.armFirst`). Android 9 and up do not do this, so only an API 26 or 27
  emulator with no keyboard or D-pad shows it.
- Every screen opens with something focused (`rememberDpadAutoFocus`), every control has a
  focus ring (`dpadHighlight`), and every gesture has a key path. D-pad code calls the touch
  paths. `docs/dpad.md` has the rest. CI runs `dpad_test_suite/audit_static.sh`.
- D-pad detection counts a touchless device or a physical D-pad only. The virtual input
  device reports a D-pad on every phone.
- `adb shell input text` flips the app into keyboard mode. Type test input by tapping keys.
- A `LaunchedEffect` keyed on a tick fires on first composition too. A sheet that takes a
  tick remembers the value it mounted with.
- `AnimatedContent` keeps every target it is handed under one content key until that key
  leaves. Give it a small key, never `MapUiState`, and hold the snapshots beside it
  (`HeldSnapshots`), or every dismissed route stays in memory.
- A drag list keeps one modifier chain and varies the values. Changing the chain when the
  drag starts kills the gesture.
- An `IconButton` is 48 dp at least, whatever `Modifier.size` says.
- A `pointerInput(Unit)` block keeps the callback it started with. Read one that can change
  through `rememberUpdatedState`, or a dialog that asks a second question runs the first answer.
- Read light or dark with `isAppInDarkTheme()`, and for things drawn on the map
  `isMapDark()`. Never `isSystemInDarkTheme()`.
- Read wallpaper colors with `wallpaperColorsInUse()`, not the switch.
- Chrome and transient surfaces take `MaterialTheme.colorScheme`. Content inside a place or
  results sheet takes `SheetPalette`. On a colored container use that container's own
  on-color.
- Every chip is a stadium pill (`CircleShape`). A confirm button is a filled pill.
- A sheet is a hand-driven `Animatable` read in the layout phase (`sheetDragGestures`,
  `SheetFold`). Do not add another gesture system.
- New content above the place sheet's action row reserves its space from the first frame.
- `LocalConfiguration` is provided by `MainActivity`, which handles rotation itself.
- Icons are `Sym` and `SymOutlined`, generated by `scripts/gen-symbols.py --rewrite`.
- New map chrome goes inside the `!pipUi` gate and gets the landscape column treatment
  (`landscapeColumn`).
- A panel or sheet that covers the map puts `Modifier.coversMap()` on its outermost element, or
  the map keys' crosshair draws over it and the select key taps the map under it (SPEC 10.3). A
  page that covers all of it also calls `CoversWholeMap()`, or the map keeps drawing a drive at 60
  frames a second under it; add it to `FullPagesHideMapTest`.
- Drive chrome that can cover the arrow's column reports its edge to `NavChromeEdges`, or the
  camera frames the arrow and the road ahead under it (SPEC 4.7, Framing).
- Snapshot state is made on the main thread. A holder object first touched by a worker makes
  its state there, and a recomposition already under way that reads it throws `Reading a state
  that was created after the snapshot was taken`. A value a worker publishes goes in a
  `StateFlow`, read with `collectAsState`.

### Android Auto

- Every `Maneuver` sent to the car has an icon. The host draws no turn card for one without.
- When a new car `Surface` arrives, release the old one. It holds the buffer queue's connection.
- A row image that has colors is `Row.IMAGE_TYPE_SMALL`. The host tints `IMAGE_TYPE_ICON`.
- Only `VelaCarSession` pushes the drive screen.
- The host can call a template's listeners after its screen is gone: the route list's selection
  listener fires once the drive screen has replaced the preview. A listener that changes the
  shared map renderer checks that its screen is started.
- `updateTrip()` goes out at most once a second. The host drops faster ones.
- `MapSnapshot.pixelForLatLng` answers for a point behind a tilted camera with its mirror image.
  Anything drawn on the car map goes through `project` or `pathOf`, which leave such points out.
- The car paints its loaded style again at each day and night switch. A property a palette sets
  for one theme only is a property `PaletteBaseline` reads back, or the other theme keeps its
  value.

### Data and bakes

- A rule in `tools/build-places-region.sh` that relates rows to rows needs an equality to
  hash on. An OR of tests or a correlated subquery does not finish on a state.
- The script's DuckDB block is an unquoted heredoc. A backtick in a SQL comment runs as a
  shell command.
- Never edit a bake script while a bake is running. Bash reads it as it goes.
- Prune a cloud parquet read on its `bbox` column. A test on computed coordinates reads the
  world.
- DuckDB, tippecanoe, go-pmtiles and planetiler are pinned. Move a pin only after a local bake.
- A new rule names the old Overture category. `tools/overture-taxonomy-map.csv` maps the new
  names back.
- `PlaceNames` is the one same-business rule, shared by the app and the bake.
  `tools/place-generic-words.txt` is generated from it; a test keeps them equal.
- Check a bake wave by counting file dates on the release, not by the run's color.
- A region is chosen by its real boundary (`RegionPolys`), not its bounding box. After adding
  a catalog row run `scripts/region-polys.py`.
- A catalog `pbf_url` can be `cut:<parent id>:<polygon file>`, a region cut from another row's
  extract (SPEC 7.2). Only `scripts/fetch-pbf.sh` reads it. Never download or take apart a
  `pbf_url` anywhere else.
- A US state offered in parts goes in `US_SPLIT_STATES` (`OfflineSettings.kt`). Without it the
  parts list as a parent of their own beside the countries, and the old whole-state row stays
  beside them.
- A new part is listed in the app as soon as the routing manifest has it. Bake its place pack,
  places, basemap, road features and cells first, or its download pulls the parent's archives.
- A store of downloaded data takes its folder from `StorageLocation.root` on each access and
  adds it to `StorageLocation.FOLDERS`.
- A new preference file or user data file is not backed up until it is in both
  `res/xml/backup_rules.xml` and `data_extraction_rules.xml`.
- The settings backup file (`core/data/SettingsBackup`) carries every key of the preference files
  in `SETTINGS_FILES`. A new key that holds a place goes in `PLACE_KEYS` (it then follows the
  "Include places" switch), and one that is machine state (a timestamp, a counter, a session or
  simulator mark) goes in `SKIP`, or it ends up in a file people hand to each other. A new
  preference file goes in `SETTINGS_FILES` or `PLACE_FILES`, or it is not backed up.
- A change to a stored format reads the old key once and writes a new key. An older build
  then still finds its own data.
- A list or saved place is matched with `ListPlace.matches` (id or Google feature id), never
  by id alone.
- A new line kind in `TripLog` needs a decision in `TripScrub` on whether it is safe to share.

### Languages

- English strings go in `values/strings.xml`. Translations come from Weblate, whose pull
  requests merge themselves after a check. After one merges, merge `origin/main` into the
  working branch before the next push.
- A string for a feature still behind a switch is not `translatable="false"`. That flag is
  for the app name and the map credits.
- A count that can be 1 is a `<plurals>` with the right categories per language.
- Text made away from the screen reads `AppLocale.appResources`, which a language change replaces.
  A service's own context is in the phone's language and the car context in the head unit's: a
  new Service overrides `getResources` with it, and car text goes through `CarContext.appString`.
  `AppTextLanguageTest` checks both.
- Names, addresses and reviews are data and are never translated.
- Text that decides something (open or closed, transit categories, review page labels) is
  matched against per-language word tables that calibration can replace. When a language
  misbehaves, capture the real text before guessing a word.
- The open or closed state is parsed from the status text. The numeric codes beside it are
  styling.
- Accents are folded off Latin letters only (`OfflineRank.fold`). Decomposing every script and
  dropping the marks takes the voicing marks off kana, splits Hangul and drops Thai, Devanagari
  and Arabic vowel signs, and text folded that way no longer matches a stored name.

## Testing on a phone

- Fake the location with Settings > Diagnostics > Simulate my location. Tap the switch, not
  the row. Put it back on Davis afterward.
- A drive with no GPS: Simulate driving. Turn both off for real use.
- A moving test without the simulator: add `gps` and `network` test providers before turning
  location on, feed fixes once a second, and turn location off before removing them.
- Another app language: `adb shell cmd locale set-app-locales app.vela --user 0 --locales ja`.
- Large fonts: `adb shell settings put system font_scale 1.3`.
- A fixed time of day for transit and opening hours: `setprop debug.vela.tune.demoClock 720`
  (minutes after midnight). Clear it afterward.
- Any tuning dial (SPEC 11.5 lists them): `setprop debug.vela.tune.<key> <n>`.
- Drive Vela or make it speak mid-drive from adb or another agent, over wireless debugging too: `setprop debug.vela.tune.devCommands 1`, then `scripts/dev-command.sh help` (SPEC 14.2, Developer commands). Clear the property afterward. `scripts/devtools-mcp.py` gives an agent the same commands, the dials, Gearslip's debug commands and the car screen as MCP tools.
- A route without the map matcher (tile names, the nudged line): `setprop debug.vela.tune.noMatch 1`,
  then restart the app. `VelaDirections` logs how each stretch was named and the meters nudged.
- Low-memory path: `setprop debug.vela.lowram true`.
- A trip between two points without moving the simulated location: open
  `https://www.google.com/maps/dir/?api=1&origin=..&destination=..` as a view intent. Pass
  the whole `am start` command to `adb shell` as one quoted string, or the shell cuts the link
  at `&`, drops `-p app.vela`, and another maps app opens it.
- A simulated drive's fixes skip the live fix handler (`replaying`). Anything that should run
  per fix in a demo is also called from `NavController`'s replay collector, through `Host`.
- Two-finger gestures cannot be injected with `input`: use `scripts/touch/two-finger.sh`. Its
  `[repeat] [cycles]` arguments play a zoom sweep out and back in one process. A held back
  swipe can, with `input motionevent`. `setprop debug.vela.fps true` logs the camera
  zoom once a second (`VelaFps`), which is how to tell whether a pinch zoomed.
- Log tags worth knowing: `VelaDirections`, `VelaSteps`, `VelaCapture` and `VelaSpeak` (set to
  DEBUG; `VelaSpeak` prints every spoken line and every line prepared ahead (`prepare:`), names
  included, so only on a test phone), `VelaTiles` (set to DEBUG: every tile download with its level,
  size and time), `VelaTraffic` (set to DEBUG: every traffic tile made, with its level and times), `VelaNet` (set to
  DEBUG: every request's time and where it went, no address), `VelaTap`, `VelaSearch`, `VelaTransit`, `VelaDelta`,
  `VelaUpdate`, `VelaWeb`, `VelaSession`,
  `VelaFps`, `VelaCar`, `VelaSim`, `VelaPassAlert`, `VelaStart` (the start picture: read, and why it went), `VelaDot` (`setprop debug.vela.tune.dotLog 1`),
  `VelaCookies` (`setprop debug.vela.tune.cookieLog 1`: each Google request's cookies by count,
  bytes and name, never a value),
  `VelaNavTrace` (`setprop debug.vela.tune.navTraceLog 1`: the arrow's progress and headings per
  frame, for `scripts/mockdrive/lagcheck.py`).
- The Android Auto desktop head unit shows Vela's car screens but skips the car's install
  check. Book chapter 10 has the setup. Its console sends taps only; a pan or a pinch is injected
  on Android Auto's display on the phone (`input -d`, `VELA_DISPLAY` for `two-finger.sh`).
- Restore whatever a test changed on the phone.

Checks to run before trusting a routing change: `core/nav/StepAudit`, then
`NamingStudyTest.replayCapturedLines` (`-DvelaStudy=1`), then a few real trips on a phone with
the step list read by hand. A change to naming from the tiles (`LineNamer`, `RoadNameTiles`)
also runs `NamingStudyTest.tileStepCensus -DvelaCensus=<file>` before and after and diffs the two
files: every step of the captured lines, both modes. `-DvelaOne=<file name>` adds each bend's
inputs. A line with a `<name>.exits` beside it also has Google's exits from its reply. Probe tests that need a region file take `-DvelaObf=<folder>`.
`RoadCenterTest.deskLine` (`-DvelaNudge=<file>`) nudges a captured line and writes it out for
drawing.
`WorldDrivesTest -DvelaWorld=1` drives the lines outside the US (`google_lines/world`) through
the whole route building and a simulated drive and checks the country rules (SPEC 4.2, Checking a
trip). It asks the FOSSGIS servers one request a second; faster, they refuse the machine.
`DriveReplayTest -DvelaDrives=<folder> -DvelaDrivesOut=<folder>` (both outside the repo) replays every recorded drive against the accepted masked summaries (SPEC 4.10).

Reading a shared trip (`SPEC.md` 4.10 has the line kinds): each route block's `RD` line says
what made the steps (`source=`, `named=KofN`, then `Route.made`), the `M` lines carry each step's
lanes, lights and stop signs (`MU` lines update them), the `K` notes say what the drive decided
and what was on screen, `S` lines are what the voice said (or, marked `(muted)`, would have said)
and `C` lines what the turn cards showed. `C` lines name streets: print them masked.
`N` lines are what the nav engine was handed and `RC` lines every route a router answered, with
a `route answers` note per fetch; both hold positions, so read them through masked tools only.
To try a rerouting change on a recorded wrong turn, replay the trip on a phone with
`adb shell setprop debug.vela.tune.replayLive 1` (re-drive, SPEC 4.10).
To see how a route in it would be named now, save its `RP` line as the only `.txt` in a folder
and run
`NamingStudyTest.replayCapturedLines -DvelaStudy=1 -DvelaOne=1 -DvelaLines=<folder>`.

## Where things are written down

| File | Holds |
| --- | --- |
| `README.md` | What Vela is, what reaches Google, install |
| `FEATURES.md` | What the app does, one line each |
| `SPEC.md` | The technical reference |
| `docs/book/` | Each subsystem explained |
| `ROADMAP.md`, `docs/ROADMAP-HISTORY.md` | What is open; what shipped or was dropped, and why |
| `PRIVACY.md` | What each service receives |
| `docs/FAQ.md` | The first questions people ask |
| `docs/BUILDING.md` | Building from source |
| `docs/TRANSLATING.md` | Languages and how to translate |
| `docs/dpad.md` | Operation without a touchscreen |
| `docs/ANDROID-AUTO.md` | Android Auto for users |
| `CONTRIBUTING.md`, `SECURITY.md`, `FDROID.md` | As named |
