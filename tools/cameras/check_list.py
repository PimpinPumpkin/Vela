"""Check a built list against the one that ships.   python3 check_list.py out
Stops (exit 1) when a row is broken, an address stands twice, a camera stands in a country that is not in countries_in.txt, or the places are of
another list. Names the countries that lost a tenth or more, which a host rule can do on purpose, and writes OUT/counts.csv: country, before,
moving before, after, moving after."""
import collections, csv, gzip, os, re, sys

from build import SHIPPED, allowed, moving, read_list


def main():
    out = sys.argv[1]
    old = read_list(SHIPPED)[1]
    head, new = read_list(os.path.join(out, "traffic_cameras.bin"))
    bad = []
    if int(head[2]) != len(new):
        bad.append(f"the header says {head[2]} rows, there are {len(new)}")
    broken = [r for r in new if not re.match(r"https?://[^/]", r.url) or not r.source]
    if broken:
        bad.append(f"{len(broken)} broken rows, first {broken[0]}")
    twice = len(new) - len({r.url for r in new})
    if twice:
        bad.append(f"{twice} addresses twice")
    here = allowed()
    outside = [r for r in new if not here(r.country, float(r.lat), float(r.lng))]
    if outside:
        bad.append(f"{len(outside)} cameras of a country that is not in the list, first {outside[0]}")
    with open(os.path.join(out, "camera_places.bin"), "rb") as f:
        places = [l.split("\t") for l in gzip.decompress(f.read()).decode("utf-8").rstrip("\n").split("\n")[1:]]
    if sum(int(p[7]) + int(p[8]) for p in places if p[0] == "c") != len(new):
        bad.append("the places do not count this list")
    before, before_moving = (collections.Counter(r.country for r in rows) for rows in (old, [r for r in old if moving(r.kind)]))
    after, after_moving = (collections.Counter(r.country for r in rows) for rows in (new, [r for r in new if moving(r.kind)]))
    with open(os.path.join(out, "counts.csv"), "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["country", "before", "moving_before", "after", "moving_after"])
        for c in sorted(set(after) | set(before), key=lambda c: (-after[c], c)):
            w.writerow([c, before[c], before_moving[c], after[c], after_moving[c]])
    lost = [f"{c} {before[c]} -> {after[c]}" for c in before if after[c] < before[c] * 0.9]
    print(f"{len(old)} -> {len(new)} cameras, moving pictures {before_moving.total()} -> {after_moving.total()}, {len(after)} countries,",
          f"{sum('~geo' in r.kind for r in new)} play only inside their own")
    print("kinds:", ", ".join(f"{k} {n}" for k, n in collections.Counter(r.kind.split("^")[0] for r in new).most_common()))
    if lost:
        print("a tenth fewer or more:", "; ".join(lost))
    for b in bad:
        print("WRONG:", b)
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
