# The detailed cars

Both are under Creative Commons Attribution 4.0 (https://creativecommons.org/licenses/by/4.0/) and credited in
Settings > About.

| File | Author | Source | Changes |
|---|---|---|---|
| `hatchback.bin` | oakar258 | https://sketchfab.com/3d-models/13cc3ffc69964894a2bc94154aed687f | recolored, interior removed, lamps split by side; 17,924 triangles |
| `coupe.bin` | David_Holiday | https://sketchfab.com/3d-models/80626a4a26f94101942b707dc73d42d8 | recolored, interior, badges and wheel lettering removed, scaled to 4.71 m; 45,844 triangles |

Neither has a maker's name, a badge or a texture. The format is read by `ui/map/car/CarModel.kt`: "VCAR", then
version, vertex count, index count and part count (32-bit, little endian), the parts (material, first index,
index count), the vertices (three floats in meters, three signed bytes of normal, one byte for the wheel) and the
16-bit indices.
