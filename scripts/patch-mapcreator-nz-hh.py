#!/usr/bin/env python3
"""Work around OsmAnd HH prep aborting on a dateline long-road lookup in NZ.

The base road graph is unchanged. HH preparation skips the unresolved road.
Route correctness must be checked against the unmodified graph.
The upstream source is pinned because its ABI must match our MapCreator release.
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
NEW = 'System.err.printf("Skipping missing HH long road %d%n", o.roadId); continue;'


def main(tool_dir: Path) -> None:
    jar = tool_dir / "OsmAndMapCreator.jar"
    if not jar.is_file():
        raise SystemExit("OsmAndMapCreator.jar missing")
    # The implementation is in the utilities dependency, not the launcher JAR.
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
        subprocess.run(["javac", "--release", "17", "-cp", str(jar) + ":" + str(tool_dir / "lib/*"),
                        "-d", str(classes), str(java)], check=True)
        subprocess.run(["jar", "uf", str(jar), "-C", str(classes),
                        CLASS], check=True)


if __name__ == "__main__":
    main(Path(sys.argv[1]))
