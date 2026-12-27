#!/usr/bin/env python3
# How long a person waits, app against app: films each app doing the same thing on one phone or
# emulator and reads the times off the recording, on the phone's own clock.
#
#   python3 scripts/speed/race.py [-s serial] [-n runs] [-o folder] <step> <app id> [<app id> ...]
#
# Steps: map (cold start to a drawn map), route-cold (a drive opened from a link, app not running),
# route (the same with the app in memory). The apps take turns, and each run of a route step is
# another trip over San Francisco, so no app has the answer already. search and place open a search
# for a kind of place, or a landmark's own page, from a link, with the app in memory. For each run:
#   line   the whole route is drawn (a route step only)
#   sheet  the lower part of the screen looks as it does at the end (the time and the buttons), for
#          a search or a place nine tenths of it (the text) and full the rest (the photos)
#   90, 98 that share of the map looks as it does at the end
#   last   the last visible change of the map
# in ms from the moment the phone was told to open the app. Compile both apps first, as a phone has
# them after a night on the charger: adb shell cmd package compile -m speed -f <app id>. On an
# emulator turn Wi-Fi off first (adb shell svc wifi disable): its virtual Wi-Fi takes half a second
# for every new TCP connection, the mobile path 40 ms. Needs ffmpeg and numpy. A trip asks Google
# once per run; runs are at least 12 s apart.
import argparse, os, struct, subprocess, sys, time
import numpy as np

W, H = 270, 600
TRIPS = [  # Ferry Building, Golden Gate Park, Twin Peaks, the ballpark, the zoo, Coit Tower, SFO, the bridge
    ("37.7955,-122.3937", "37.7694,-122.4862"), ("37.7544,-122.4477", "37.8024,-122.4058"),
    ("37.7786,-122.3893", "37.7331,-122.5030"), ("37.8199,-122.4783", "37.7599,-122.4148"),
    ("37.7694,-122.4862", "37.7786,-122.3893"), ("37.8024,-122.4058", "37.7331,-122.5030"),
    ("37.7599,-122.4148", "37.8199,-122.4783"), ("37.7331,-122.5030", "37.7955,-122.3937"),
    ("37.6213,-122.3790", "37.7955,-122.3937"), ("37.7544,-122.4477", "37.6213,-122.3790"),
]
CENTER = "37.7793,-122.4193"
KINDS = ["coffee", "pizza", "pharmacy", "bookstore", "museum", "bakery", "hardware store", "ramen", "florist", "gym"]
PLACES = ["Ferry Building", "Coit Tower", "Palace of Fine Arts", "Oracle Park", "San Francisco Zoo", "City Lights Booksellers",
          "Exploratorium", "Japanese Tea Garden", "Alamo Square", "Cable Car Museum"]
# The route's color: blue in every maps app, by hue, darker than water and not the pale alternates.
def route_mask(f):
    r, g, b = f[..., 0].astype(int), f[..., 1].astype(int), f[..., 2].astype(int)
    return (b > 170) & (b - r > 110) & (b - g > 80)

def sh(serial, *a, **k):
    return subprocess.run(["adb", "-s", serial, *a], capture_output=True, **k).stdout

def film(serial, launch, secs, out):
    rec = subprocess.Popen(["adb", "-s", serial, "shell", f"screenrecord --time-limit {secs} --size 540x1200 --bit-rate 12000000 /data/local/tmp/race.mp4"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(1.2)
    up = sh(serial, "shell", f"cat /proc/uptime; {launch} >/dev/null 2>&1").split()[0]
    rec.wait()
    sh(serial, "pull", "/data/local/tmp/race.mp4", out)
    sh(serial, "shell", "rm -f /data/local/tmp/race.mp4")
    return float(up) * 1000

def frames(path):
    raw = open(path, "rb").read()
    i = raw.rfind(b"#VV1NSC0PET1ME!#")
    n = struct.unpack_from("<I", raw, i + 16)[0]
    at = np.array(struct.unpack_from(f"<{n}Q", raw, i + 20)) / 1000  # ms of uptime, one per picture
    pix = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-map", "0:0", "-fps_mode", "passthrough", "-vf", f"scale={W}:{H}:flags=area", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], capture_output=True).stdout
    f = np.frombuffer(pix, np.uint8).reshape(-1, H, W, 3)
    m = min(len(f), len(at))
    return at[:m], f[:m]

def first_for_good(ok, at):
    bad = np.flatnonzero(~ok)
    i = bad[-1] + 1 if len(bad) else 0
    return at[i] if i < len(at) else float("nan")

def read(path, t0, step):
    at, f = frames(path)
    at = at - t0
    end = f[-1]
    diff = (np.abs(f.astype(np.int16) - end.astype(np.int16)).max(axis=3) > 36)
    mp, st = diff[:, 130:370].mean(axis=(1, 2)), diff[:, 440:585].mean(axis=(1, 2))
    r = {}
    if step in ("search", "place"):
        r["sheet"], r["full"] = first_for_good(st < 0.10, at), first_for_good(st < 0.02, at)
    elif step != "map":
        px = np.array([route_mask(x[110:380]).sum() for x in f])
        r["line"] = first_for_good(px > 0.8 * px[-1], at) if px[-1] > 150 else float("nan")
        r["sheet"] = first_for_good(st < 0.02, at)
    r["90"], r["98"] = first_for_good(mp < 0.10, at), first_for_good(mp < 0.02, at)
    r["last"] = first_for_good(mp < 0.002, at)
    return r

def main():
    p = argparse.ArgumentParser()
    p.add_argument("-s", default=os.environ.get("ANDROID_SERIAL", "emulator-5554"))
    p.add_argument("-n", type=int, default=3)
    p.add_argument("-o", default="race-out")
    p.add_argument("--from-trip", type=int, default=0)
    p.add_argument("--secs", type=int, default=10)
    p.add_argument("step", choices=["map", "route", "route-cold", "search", "place"])
    p.add_argument("apps", nargs="+")
    a = p.parse_args()
    os.makedirs(a.o, exist_ok=True)
    got = {x: [] for x in a.apps}
    for k in range(a.n):
        for app in (a.apps if k % 2 == 0 else a.apps[::-1]):
            start = time.time()
            # In memory means used a moment ago: Android lets go of an app's drawing context once
            # another app has been in front, and an emulator takes 2 s to build it again.
            sh(a.s, "shell", f"monkey -p {app} -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 3; input keyevent HOME"
               if a.step in ("route", "search", "place") else f"input keyevent HOME; sleep 0.5; am force-stop {app}")
            time.sleep(1)
            n = k + a.from_trip
            if a.step in ("search", "place"):
                q = KINDS[n % len(KINDS)] if a.step == "search" else PLACES[n % len(PLACES)] + " San Francisco"
                q = q.replace(" ", "+")
                link = f"geo:{CENTER}?q={q}" if a.step == "search" else f"https://www.google.com/maps/search/?api=1&query={q}"
                launch = f"am start -p {app} -a android.intent.action.VIEW -d '{link}'"
            elif a.step == "map":
                launch = f"monkey -p {app} -c android.intent.category.LAUNCHER 1"
            else:
                o, d = TRIPS[n % len(TRIPS)]
                launch = f"am start -p {app} -a android.intent.action.VIEW -d 'https://www.google.com/maps/dir/?api=1&origin={o}&destination={d}&travelmode=driving'"
            out = os.path.join(a.o, f"{a.step}-{app}-{k}.mp4")
            t0 = film(a.s, launch, a.secs, out)
            r = read(out, t0, a.step)
            got[app].append(r)
            print(f"{app:32s} {k}  " + "  ".join(f"{q} {v:5.0f}" for q, v in r.items()), flush=True)
            time.sleep(max(0, 12 - (time.time() - start)))
    print()
    for app in a.apps:
        print(f"{app:32s} median  " + "  ".join(f"{q} {np.nanmedian([r[q] for r in got[app]]):5.0f}" for q in got[app][0]))

main()
