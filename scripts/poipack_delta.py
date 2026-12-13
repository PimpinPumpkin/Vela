#!/usr/bin/env python3
"""Build a row-level delta between two place packs.

Usage: poipack_delta.py <old.db> <new.db> <out_delta.db>

The delta is itself a small SQLite file holding, per pack table, the rows to delete (del_*) and the
rows to insert (ins_*). The app applies it inside one transaction and verifies the result against the
manifest's row counts, so an update is a few MB of real OSM churn instead of a full pack re-download.
This only stays small because sids are STABLE hashes of the street name (pack format v2,
poipack_build.py) - with counter sids one new street renumbered millions of rows.

Deletes are stored as full rows: the pack tables have no surrogate keys, so a row's identity IS its
column tuple, and the apply side deletes by matching every column. That deletes every copy of a row,
and the packs hold repeated rows (streetpt repeats a point two ways share), so the diff is taken over
distinct rows with their counts: a row whose count changed is deleted and inserted again as many times
as the new pack holds it. A plain EXCEPT lost the copies and every delta failed the phone's count check.

Before it is kept, the delta is applied to a copy of the old pack the way the phone applies it, and
every table must then hold exactly the new pack's rows. Otherwise no delta file is written and the
script exits 1, so the bake publishes none. Prints the change count; the caller decides whether the
delta is worth publishing (a v1->v2 format jump diffs everything, and a delta bigger than the pack
helps nobody).
"""
import json
import os
import shutil
import sqlite3
import sys
import tempfile

TABLES = {
    "poi": "id, name, lat, lng, category, address, phone, website, hours",
    "streetname": "sid, street, street_norm",
    "addr": "hn, sid, city, lat, lng",
    "streetpt": "sid, lat, lng",
}


def build(old, new, out):
    db = sqlite3.connect(out)
    db.executescript("PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA user_version=2;")
    db.execute("ATTACH ? AS old", (old,))
    db.execute("ATTACH ? AS new", (new,))
    changes = {}
    for table, cols in TABLES.items():
        db.execute(f"CREATE TEMP TABLE o AS SELECT {cols}, COUNT(*) AS n FROM old.{table} GROUP BY {cols}")
        db.execute(f"CREATE TEMP TABLE w AS SELECT {cols}, COUNT(*) AS n FROM new.{table} GROUP BY {cols}")
        db.execute(f"CREATE TABLE del_{table} AS SELECT {cols} FROM (SELECT {cols}, n FROM o EXCEPT SELECT {cols}, n FROM w)")
        db.execute(f"CREATE TEMP TABLE x AS SELECT {cols}, n FROM w EXCEPT SELECT {cols}, n FROM o")
        db.execute(
            f"CREATE TABLE ins_{table} AS WITH RECURSIVE k(i) AS "
            f"(SELECT 1 UNION ALL SELECT i + 1 FROM k WHERE i < (SELECT COALESCE(MAX(n), 0) FROM x)) "
            f"SELECT {cols} FROM x JOIN k ON k.i <= x.n"
        )
        db.execute("DROP TABLE o")
        db.execute("DROP TABLE w")
        db.execute("DROP TABLE x")
        dels = db.execute(f"SELECT COUNT(*) FROM del_{table}").fetchone()[0]
        ins = db.execute(f"SELECT COUNT(*) FROM ins_{table}").fetchone()[0]
        changes[table] = {"del": dels, "ins": ins}
    db.commit()
    db.execute("DETACH old")
    db.execute("DETACH new")
    db.execute("VACUUM")
    db.close()
    return changes


def apply_like_phone(pack, delta):
    """`PoiPackStore.applyDelta`: per table, delete every row that matches a del_ row in every column
    (NULL-safe), then insert the ins_ rows."""
    db = sqlite3.connect(pack)
    db.execute("ATTACH ? AS d", (delta,))
    for table, cols in TABLES.items():
        match = " AND ".join(f"t.{c} IS del.{c}" for c in (c.strip() for c in cols.split(",")))
        db.execute(f"DELETE FROM {table} WHERE rowid IN (SELECT t.rowid FROM {table} t JOIN d.del_{table} del ON {match})")
        db.execute(f"INSERT INTO {table} SELECT {cols} FROM d.ins_{table}")
    db.commit()
    db.execute("DETACH d")
    db.close()


def mismatches(got, want):
    """Tables whose rows, copies counted, differ between the two packs."""
    db = sqlite3.connect(got)
    db.execute("ATTACH ? AS w", (want,))
    bad = []
    for table, cols in TABLES.items():
        a = f"SELECT {cols}, COUNT(*) FROM main.{table} GROUP BY {cols}"
        b = f"SELECT {cols}, COUNT(*) FROM w.{table} GROUP BY {cols}"
        diff = db.execute(f"SELECT COUNT(*) FROM ({a} EXCEPT {b})").fetchone()[0] + \
            db.execute(f"SELECT COUNT(*) FROM ({b} EXCEPT {a})").fetchone()[0]
        if diff:
            bad.append(table)
    db.close()
    return bad


def main():
    old, new, out = sys.argv[1], sys.argv[2], sys.argv[3]
    if os.path.exists(out):
        os.remove(out)
    changes = build(old, new, out)
    with tempfile.TemporaryDirectory(dir=os.path.dirname(os.path.abspath(out))) as tmp:
        trial = os.path.join(tmp, "trial.db")
        shutil.copyfile(old, trial)
        apply_like_phone(trial, out)
        bad = mismatches(trial, new)
    if bad:
        os.remove(out)
        print(json.dumps({"error": "delta does not reproduce the new pack", "tables": bad}))
        sys.exit(1)
    total = sum(c["del"] + c["ins"] for c in changes.values())
    print(json.dumps({"total": total, "changes": changes}))


if __name__ == "__main__":
    main()
