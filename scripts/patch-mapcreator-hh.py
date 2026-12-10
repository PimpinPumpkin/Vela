#!/usr/bin/env python3
"""Let MapCreator's HH preparation find a long road that starts on the 180th meridian.

`HHRoutingSubGraphCreator.processLongRoads` looks each long road up at the point where its long
segment starts. A point at longitude 180 sits in the last tile column, the lookup returns nothing
there, and the step throws "Not found long road", so the region shipped without HH (New Zealand,
whose extract reaches the meridian). The patched class tries the road's other points before it
throws. No road is skipped, and any other miss still fails as before.

The upstream source is pinned to the commit the pinned MapCreator was built from: compiled with
`javac -g --release 17` it rebuilds every HHRoutingSubGraphCreator class in the release byte for
byte. The edit stays on the throw's line, so the release's inner classes keep matching line numbers.

    scripts/patch-mapcreator-hh.py <mapcreator dir>
"""
from pathlib import Path
import hashlib
import subprocess
import sys
import tempfile
from zipfile import ZipFile
from urllib.request import urlopen

SOURCE = (
    "https://raw.githubusercontent.com/osmandapp/OsmAnd-tools/"
    "5e5b1c05476040ba67e9991566a8e81b955fe433/"
    "java-tools/OsmAndMapCreatorUtilities/src/main/java/net/osmand/router/"
    "HHRoutingSubGraphCreator.java"
)
CLASS = "net/osmand/router/HHRoutingSubGraphCreator.class"
CLASS_SHA256 = "f98a329a501825cff6cd9212be484b00939fde5ea017633632a967587fe999d5"
SOURCE_SHA256 = "6234d0220278e84fc3462eedb0632729fbcf1a0d39f9a03a846a6aa1179c68ff"
OLD = 'throw new IllegalStateException(String.format("Not found long road %d (osm %d)", o.roadId, o.roadId / 64));'
NEW = (
    "for (int i = 0; obj == null && i < o.pointsX.length; i++) { "
    "for (s = ctx.rctx.loadRouteSegment(o.pointsX[i], o.pointsY[i], 0); s != null && obj == null; s = s.getNext()) { "
    "if (s.getRoad().getId() == o.roadId) { obj = s.getRoad(); } } } "
    "if (obj == null) { " + OLD + " } "
    'System.err.printf("Long road (osm %d) found away from its start point%n", o.roadId / 64);'
)


def main(tool_dir: Path) -> None:
    jar = tool_dir / "OsmAndMapCreator.jar"
    if not jar.is_file():
        raise SystemExit("OsmAndMapCreator.jar missing")
    # The class is in the utilities jar. The patched copy goes into the launcher jar, which is
    # first on every bake classpath.
    dependency = tool_dir / "lib/OsmAndMapCreatorUtilities-master-snapshot.jar"
    with ZipFile(dependency) as archive:
        if hashlib.sha256(archive.read(CLASS)).hexdigest() != CLASS_SHA256:
            raise SystemExit("MapCreator HH class does not match the pinned release")
    raw = urlopen(SOURCE, timeout=45).read()
    if hashlib.sha256(raw).hexdigest() != SOURCE_SHA256:
        raise SystemExit("pinned OsmAnd HH source checksum mismatch")
    source = raw.decode()
    if source.count(OLD) != 1:
        raise SystemExit("pinned OsmAnd HH source no longer matches expected guard")
    with tempfile.TemporaryDirectory(prefix="vela-hh-patch-") as temp:
        work = Path(temp)
        java = work / "src/net/osmand/router/HHRoutingSubGraphCreator.java"
        java.parent.mkdir(parents=True)
        java.write_text(source.replace(OLD, NEW))
        classes = work / "classes"
        classes.mkdir()
        subprocess.run(["javac", "-g", "--release", "17", "-cp", str(jar) + ":" + str(tool_dir / "lib/*"),
                        "-d", str(classes), str(java)], check=True)
        subprocess.run(["jar", "uf", str(jar), "-C", str(classes), CLASS], check=True)


if __name__ == "__main__":
    main(Path(sys.argv[1]))
