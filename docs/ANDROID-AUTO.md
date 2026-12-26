# Android Auto

Vela ships a full navigation experience for Android Auto (phone projecting to a
car head unit): car-side search, route preview with live-traffic alternates, and
active turn-by-turn with the map drawn onto the car surface. This page covers how
to get it to show up, because sideloaded navigation apps are fussier than most
people expect.

## The short version

Vela is a **navigation template app**. Android Auto hides sideloaded navigation
and point-of-interest apps by default, so you have to turn on the developer
toggle:

1. Open the **Android Auto** settings (Settings, Connected devices, Android Auto;
   or the standalone Android Auto app on older phones).
2. Scroll to the bottom and tap **Version** ten times to unlock **Developer
   settings**.
3. Open the three-dot menu, **Developer settings**, and enable **Unknown
   sources**.
4. Reconnect to the car (or open the head-unit simulator). Vela should now appear
   under **Customize vehicle launcher**.

That is the same step OsmAnd, Organic Maps, and every other sideloaded nav app
needs. On many phones it is not enough on its own: see "Where the real gate is" below. Media apps (music, podcasts) do **not** need it, which is why a sideloaded
music player shows up on Android Auto with no fuss while a nav app does not. See
below.

## Why a sideloaded music app "just works" but a nav app does not

They ride two completely different integrations:

- **Media apps** (a music or podcast player) talk to Android Auto through
  `MediaBrowserService`. That path is old, and it has always accepted any
  installed app with no allowlist and no developer toggle. So a sideloaded music
  player appears on Android Auto the moment it is installed.
- **Navigation apps** like Vela talk to Android Auto through a `CarAppService`
  using the `androidx.car.app` templates. That path is newer and gated: outside
  of an app installed from Google Play, it only surfaces when **Unknown sources**
  is enabled in Android Auto's developer settings.

So "another sideloaded app shows up, why not Vela" is usually comparing a media
app against a nav app. It is not that Vela is misconfigured; it is that the nav
path has an extra gate the media path never had.

## What Vela declares (so you can rule out a config gap)

Vela's manifest carries everything Android Auto requires for a navigation
template app:

- a `CarAppService` (`app/car/VelaCarAppService.kt`), exported, with the
  `androidx.car.app.CarAppService` action and the
  `androidx.car.app.category.NAVIGATION` category
- `res/xml/automotive_app_desc.xml` with `<uses name="template" />`, referenced
  from the `com.google.android.gms.car.application` meta-data
- `androidx.car.app.minCarApiLevel` = 1 (maximally compatible)
- the `androidx.car.app.NAVIGATION_TEMPLATES` and `androidx.car.app.ACCESS_SURFACE`
  permissions
- the `androidx.car.app` + `androidx.car.app:app-projected` libraries

If Android Auto still does not list Vela after enabling Unknown sources, it is not
because one of these is missing.


## Where the real gate is

On a real car the Unknown sources toggle is not the whole story. A car log captured in
September 2026 (a Pixel 9 on GrapheneOS with sandboxed Play, Android Auto 17.4, Unknown sources
on) shows what Android Auto does when the phone connects: it asks the Play Store who owns each
template app, gets `PlayGearheadService app.vela, app owners empty`, and then logs
`CAR.VALIDATOR: Package DENIED; failed all other checks [app.vela]`. CoMaps and Organic Maps
were denied the same way. The check reads Play's own install record, so setting the installer
fields on the phone does not pass it, and Unknown sources did not cover it on that phone.

What has been seen to work, from reports on issue #179 (October to December 2026):

| Car | Phone | How Vela was installed |
|---|---|---|
| Kia Carnival, newest model | Sony Xperia 1 VII | King Installer, Unknown sources on |
| Toyota Yaris hatchback 2020, by cable | Sony Xperia 1 VII | the same |
| Toyota Corolla hatchback 2022 | Sony Xperia 1 VII | the same |
| Skoda Fabia 2017, built-in screen | Samsung Galaxy A16 | King Installer, "Google installer" method, Unknown sources on |
| Renault Zoe, built-in screen | Samsung Galaxy A53, Android 16 | King Installer, "Shizuku" method, Unknown sources on |
| A car with an instrument-cluster display, over AAWireless | not stated | Shizuku, Unknown sources on; needs 0.5.2426 or newer, where the cluster screen is handled |
| A motorcycle aftermarket unit | Sony Xperia 1 VII, Android 16 | King Installer, ADB method, Unknown sources on |
| Honda Civic 2023 | Samsung Galaxy S23 | King Installer |
| An ATOTO aftermarket unit | Pixel 8, Android 17 | King Installer 2.4, "Shizuku" method |
| BMW i5 2026 | Pixel 8, Android 17 | the same |
| Audi A5 2019 | Pixel 9 Pro XL, Android 17 beta | King Installer, "Shizuku" method |

None of these phones runs GrapheneOS. A Mitsubishi Mirage 2023 did not connect to Android Auto
at all, with any app; that is the car, not Vela. Some head units take Android Auto over a cable
only. On Android 17 the King Installer method that works is not the same on every phone: if
Android Auto does not list Vela after one, install again with the other ("Shizuku" or "Google
installer").

On Android 17 the install record has two fields that count: the installer and the app that
started the install. `adb install -i com.android.vending` and `pm install -i` set only the
installer, and Android Auto still left Vela out. With root, an install session that the Play
Store's own user id creates and commits records the Play Store in both, and the car listed Vela
(issue #1118):

```
su <play uid> -c "pm install-create -r -i com.android.vending --user 0 -S <apk size in bytes>"
su -c "pm install-write -S <apk size in bytes> <session id> app.apk < /path/to/vela.apk"
su <play uid> -c "pm install-commit <session id>"
```

The Play Store's user id is the `userId` in `dumpsys package com.android.vending`, and
`install-create` prints the session id. Write the APK as root: as the Play Store's user id the
write is refused, and as the shell the session is not yours. An in-app update undoes this, as
it undoes the other routes.

The Desktop Head Unit (Google's car simulator) does not run the ownership check at all: on a
stock phone with no Google account, a plain sideloaded Vela was listed and ran, and the log
shows no ownership lookup. It is useful for trying the car screens, and proves nothing about
whether a car will list Vela.

## If it still does not appear

1. **Check how Vela was installed.** Settings > About shows "Installed by" and the package
   that installed Vela. An installer that records the Play Store is what the workarounds above
   rely on, and an in-app update reinstalls through the system installer and undoes it. When
   the install source is the Play Store, Vela holds the update back and offers the APK as a file
   so you can reinstall it the same way.
2. **Confirm the toggle stuck.** Some phones have more than one Android Auto surface (the
   built-in one under Connected devices and a standalone app). Make sure Unknown sources is on
   for the one your car actually uses, then force stop Android Auto and reconnect.
3. **Let Android Auto rescan.** Force stop Android Auto (and Google Play services on ROMs that
   run it sandboxed), then reopen. A plain phone reboot does not always trigger a fresh scan of
   installed template apps.
4. **Grab a log while connecting.** This is the one step that tells us why. With the phone
   plugged in and USB debugging on, start a log that survives the drive, connect to the car,
   then pull it:

   ```
   adb shell 'nohup logcat -f /data/local/tmp/aa.txt -r 32768 -n 6 &'
   ```

   ```
   adb pull /data/local/tmp/aa.txt
   ```

   Search it for `CAR.VALIDATOR` and `PlayGearheadService`. A reboot stops the capture. Scrub
   any coordinates before attaching it to an issue.

## Gearslip speaks the turns with its own voice

Gearslip, an app that takes Android Auto's place on the phone, cannot play another app's spoken
directions in the car by itself. A Gearslip with the map voice hand-over takes Vela's own voice
from Vela, plays it on the car's directions channel, and keeps its own voice quiet, so you hear
Vela's lines on Vela's timing and Vela's mute works in the car. It works with Vela's own voice
and with a system text-to-speech voice.

With a Gearslip that lacks the hand-over, Gearslip reads each turn aloud itself, and Vela's mute
does not reach that voice. To hear Vela's voice instead, choose "Through Gearslip with Shizuku"
in Gearslip's car audio settings. To silence Gearslip's voice, turn off Sound and voice > Spoken
directions in Gearslip's car settings.

## The "Connected to your car" notification

While a car shows Vela and no drive runs, Vela keeps a quiet "Connected to your car"
notification, on its own silent channel, "Car connection". A drive turns it into the drive's
notification, and the drive's end, or an arrival with the car still connected, turns it back. It
goes away when the car disconnects. The two are one notification, so there is never one of each.

It is what keeps the car map's position moving with the phone locked under a replacement for
Android Auto, such as Gearslip or AARE. Android stops location for an app shown only on the car's
screen once the phone locks, unless the app runs a notification like this one. Google's Android
Auto passes on its own location access, so there the car map keeps its position either way.

If the car connects while the phone is locked, Android 11 and later may not let Vela read the
location until you open Vela on the phone once, unless Vela may use location all the time and its
battery use is unrestricted. After that the car keeps its position with the phone locked. While
location is allowed only while Vela is in use, the notification offers to change it, and the car
screen shows a "Location all the time" row when it cannot find you.

## Settings for the car screen

Settings > Android Auto on the phone holds the switches that change only the car screen, under
"Car screen":

- "Lane guidance on the car screen" (on by default). Off, the car's turn card leaves out the lane
  arrows. The car's own settings have the same switch.
- "Road ahead bar on the car screen" (off by default), whether or not the phone shows the bar.
- "Your speed on the car screen" (off by default), since the car has its own speedometer. It
  shows while "Show speed and speed limit" is on under Settings > Navigation, which turns the
  speed and the limit off on both screens.

"Show the map on the phone too", under "On the phone", keeps the phone's map while the car shows
Vela. Settings that change the phone and the car together, such as the route line, the turn
arrows and the navigation icon, stay on their own pages.

## Why Vela will not bundle the old Android Auto SDK

Some sideloaded car apps (Fermata, and projects built on it) appear on Android
Auto without any of the above, because they bundle `aauto.aar`, Google's
pre-template Android Auto SDK from the projection era. It is worth saying plainly
why Vela does not and will not go that route.

**It is proprietary Google code.** The AAR carries
`com.google.android.apps.auto.sdk` and `com.google.android.gms.car`, partly
obfuscated. It went to early-access partners, was never published and never
open-sourced. Shipping it inside Vela would breach Vela's own GPLv3, not just
Google's terms, and that is not a call one contributor can make for everyone
else.

**There is no newer version to find.** Every circulating copy is stamped January
2019. Google did not supersede that SDK; it removed the entire "draw your own
surface" API and replaced it with the open `androidx.car.app` templates Vela
already uses. The 2019 build is the last one that exists, which is why every
project doing this ships the identical file.

**It is decaying, and the decay is on the car side.** Tested with one phone
across two cars: a 2018 head unit accepts it, a newer one does not. The variable
is the head unit's protocol negotiation, not anything on the phone, so no newer
blob, install trick or app-side change can recover it, and the set of cars where
it works shrinks every model year. Upstream shows the same rot from the other
direction (Fermata disabled full-screen mirroring when Android Auto 17.3 broke
it).

The routes above have the opposite shape: an install that Play records as its own, a
lenient aftermarket unit, or a Play listing all need no proprietary code at all.

## Known rough edge: de-Googled and sandboxed-Play ROMs

Android Auto is part of Google Play services, so it works on a de-Googled ROM only where
sandboxed Google Play is set up and Android Auto is talking to it. There it lists only apps
installed from the Play Store
([GrapheneOS usage guide](https://grapheneos.org/usage#android-auto)), so no sideloaded
navigation app is listed, Vela included: it checks the install source, and `adb install -i` and
King Installer do not get past it.
[Gearslip](https://github.com/twinksoftware/Gearslip), free and open source and made alongside
Vela, can show Vela in the car instead. So can [AARE](https://github.com/prototux/AARE), which
can fetch the certificate that many cars from about 2020 on ask for, and two Gearslip forks,
[Graphene Auto](https://github.com/psychobarge/graphene-auto) and
[myCar](https://github.com/SirioNero/MyCar). All are made by other people. A VW Golf 8 (2023)
with a phone on GrapheneOS worked through myCar, and through Gearslip once the car's CarService
certificate was imported into Gearslip as a .p12 file (issue #179). A listing on Google Play, a head unit running
full Android, or a car running Android natively are the other ways around it.
