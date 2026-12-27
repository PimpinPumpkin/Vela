#!/usr/bin/env python3
"""Ask every service alert feed the app ships whether it still answers.

    python3 scripts/check-alert-feeds.py            # list the dead ones
    python3 scripts/check-alert-feeds.py --write    # and take them out of the list

The list is core/src/main/resources/app/vela/core/data/transit/alert_feeds.json (SPEC 8, Service alerts). A feed answers when
it returns 200 and a GTFS-Realtime message, whose first byte is 0x0a (the header field), over https with no key.
"""
import concurrent.futures
import json
import os
import re
import sys
import urllib.request

LIST = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                    "core/src/main/resources/app/vela/core/data/transit/alert_feeds.json")
AGENT = "VelaMaps (+https://github.com/PimpinPumpkin/Vela)"


def problem(feed):
    if not feed["u"].startswith("https://") or re.search(r"(api_?key|token)=", feed["u"] + feed["s"], re.I):
        return "not a keyless https address"
    try:
        target = feed["u"]
        if feed.get("cat"):
            with urllib.request.urlopen(urllib.request.Request(target, headers={"User-Agent": AGENT}), timeout=20) as r:
                meta = json.loads(r.read().decode("utf-8"))
            urls = meta.get("urls") or {}
            if urls.get("authentication_type") not in (None, 0):
                return "catalog requires auth"
            target = urls.get("direct_download") or ""
            if not target.startswith("https://"):
                return "catalog missing https direct_download"
        with urllib.request.urlopen(urllib.request.Request(target, headers={"User-Agent": AGENT}), timeout=20) as r:
            return None if r.read(1) == b"\n" else "not a GTFS-Realtime message"
    except Exception as e:  # any failure is a dead feed here
        return str(e)[:80]


def main():
    with open(LIST, encoding="utf-8") as f:
        feeds = json.load(f)
    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        dead = [(f, p) for f, p in zip(feeds, pool.map(problem, feeds)) if p]
    for f, p in dead:
        print(f"{f['id']}\t{f['p']}\t{p}")
    print(f"{len(feeds) - len(dead)} of {len(feeds)} feeds answer")
    if "--write" in sys.argv and dead:
        gone = {f["id"] for f, _ in dead}
        rows = [json.dumps(f, ensure_ascii=False, separators=(",", ":")) for f in feeds if f["id"] not in gone]
        with open(LIST, "w", encoding="utf-8", newline="\n") as f:
            f.write("[\n" + ",\n".join(rows) + "\n]\n")


if __name__ == "__main__":
    main()
