#!/bin/bash
# Everything again: every adapter, then verify.py, then rebuild.sh without the sources it found dead. About an hour and 25,000 requests.
set -e
cd "$(dirname "$0")"
for a in sources.py sources_americas_asia_pacific.py sources_europe.py sources_middle_east.py; do python3 "$a" run all; done
python3 verify.py --repoll 60
DEAD=$(python3 -c 'import csv; print(",".join(r["source"] for r in csv.DictReader(open("out/verify.csv", encoding="utf-8")) if r["status"] == "DEAD"))')
./rebuild.sh --without "$DEAD"
