# The 3D vehicles

Models of live buses, trams, trains and ferries, drawn by `ui/map/transit3d` ([SPEC 8, Moving vehicles](../../../../../SPEC.md#moving-vehicles)).

Made for Vela, from the usual measures of such vehicles: `bus.bin` (12.2 m), `lrv.bin` (a light rail car, 24 m), `metro.bin` (20.4 m),
`coach.bin` (two decks, 25.9 m), `loco.bin` (21 m), `tram_cab.bin` and `tram_mid.bin` (10.4 and 9 m), `ferry.bin` (34 m). Same license as the app.

By others, under Creative Commons Attribution 4.0 (https://creativecommons.org/licenses/by/4.0/), credited in Settings > About:

| Files | Work and author | Source | Changes |
|---|---|---|---|
| `x_bus.bin`, `x_bus.tex` | "SEPTA XD40 With Bike Rack" by jbbikeco | https://sketchfab.com/3d-models/74874862ac5644f389dcbac53a72c089 | simplified, all markings removed, body made paintable |
| `x_rail.bin`, `x_rail.tex` | "RABe523" by hotdoghans | https://sketchfab.com/3d-models/3f45e0d560614aab98cee987cb7347e9 | simplified, all markings removed, body made paintable |
| `x_metro.bin`, `x_metro.tex` | "New York City Subway car Type-R142" by yarankepang | https://sketchfab.com/3d-models/564c1e5ef96f4fd2b94142313c2921ea | faces nobody sees removed, all markings removed, body made paintable |

A model is "VTR1" or, with a texture, "VTR2": vertex and index counts, a box, a JSON note (length, width, height, the two points that ride on the
track, the gap to the next car), then the vertices (position, normal, material, shade, lamp, and texture place) and 16-bit indices, little endian.
`Transit3dModels.kt` reads it. A texture is "VTX1": ETC2 blocks with every smaller size, read by `Transit3dTexture.kt`; its alpha says where the
line's color goes.
