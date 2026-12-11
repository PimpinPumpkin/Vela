# Keep Vela updating

Google is adding a check to Android called developer verification. On phones with Google's
verifier, Android refuses to install or update an app whose developer has not registered with
Google, unless you have turned on a setting. Vela is not registered with Google at the moment.
This page shows how to turn the setting on, so that Vela keeps updating however you install it.

## Who it affects

- Most phones sold with Google Play get the check. Vela shows a notice once on a phone that has
  Google's verifier.
- GrapheneOS and LineageOS ship without Google's verifier, so nothing changes there. On such a
  phone, Settings > About > Keep Vela updating is grayed and says there is nothing to do.
- An install from a computer with adb is never checked.

## When it starts

- Today only installs from seven participating app stores in Brazil, Indonesia, Singapore and
  Thailand are checked. Installs from anywhere else are not.
- From January 2027 installs from those stores are checked worldwide. Then, country by country,
  every install source is checked by March 2027.
- Google has moved these dates before.

An app that is already installed keeps running. Its updates are checked like a new install, so
with the setting off an update fails and the old version stays.

## Turn on the setting

You do this once per phone. It takes a few minutes, then a one-day wait. The names of the
screens can differ a little from phone to phone.

1. Turn on Developer options. Open Settings, then About phone, and tap Build number seven
   times. On some phones Build number is under Software information.
2. In Developer options, turn on "Allow apps from unverified developers".
3. Android asks you to confirm that nobody is coaching you through this, such as someone on a
   call. Confirm, then restart the phone.
4. Wait 24 hours. This wait happens only once. Then confirm it is you with your screen lock and
   choose how long the setting stays on: 7 days or indefinitely.
5. From then on, an install or an update of Vela shows a warning about an unverified developer.
   Tap "Install anyway".

Vela can take you part of the way. Settings > About > Keep Vela updating has a button that opens
Developer options, or the About phone page while Developer options is off. No shortcut opens the
setting itself.

## How each way of updating behaves

### Vela's own updater

Vela downloads the update and hands it to Android's installer, which runs the check. With the
setting on, tap "Install anyway" when Android asks. If an update Vela handed over is not
installed the next time Vela opens, Vela says "The update didn't install" and links here. It
cannot tell an update Android blocked from one you canceled.

### Obtainium

Obtainium also hands updates to Android's installer, so the same check applies. Turn the setting
on once, and Obtainium keeps updating Vela, with "Install anyway" on each update.

### F-Droid clients

F-Droid, Droid-ify and the other clients that use [Vela's repository](../FDROID.md) work the same
way: turn the setting on once, then tap "Install anyway" on each update.

### adb

An install from a computer is not checked. With USB debugging on and the phone plugged in,
`adb install -r vela-maps-arm64.apk` updates Vela and keeps its data. Take the file for your
phone from the releases page (most phones want `vela-maps-arm64.apk`, and `vela-maps-all.apk`
runs on any phone). This works without the setting.

## What Vela checks

Vela cannot read whether the setting is on. To decide whether to show the notice, it checks
whether Google's verifier (`com.google.android.verifier`) is on the phone. That check stays on
the phone and nothing is sent anywhere.

The notice shows once. Closed without a choice, it comes back after a week. "Show me how" and
"Don't remind me" end it. This guide stays one tap away in Settings > About > Keep Vela
updating.

## Google's own pages

- [Android developer verification](https://developer.android.com/developer-verification), for
  developers
- [Google's help page](https://support.google.com/android/answer/17065026), for phone users
