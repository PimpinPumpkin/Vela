#!/bin/bash
# The list that ships + extra/*.tsv -> a new list, its places, the check, then into the app. Half a minute, no camera is asked.
#   ./rebuild.sh                     all of extra/
#   ./rebuild.sh --without a,b       without the sources a and b, and any other option of build.py
# The files in the app are replaced together, and only when check_list.py finds nothing wrong.
set -e
cd "$(dirname "$0")"
APP=../../app/src/main; OUT=out
python3 build.py --out "$OUT" "$@"
python3 build_places.py "$OUT"
python3 check_list.py "$OUT"
cp "$OUT/traffic_cameras.bin" "$OUT/camera_places.bin" "$APP/assets/cameras/"
cp "$OUT/region-hosts.tsv" ../../core/src/main/resources/app/vela/core/data/camera/
python3 http_hosts.py "$OUT/traffic_cameras.bin" "$APP/res/xml/network_security_config.xml"
