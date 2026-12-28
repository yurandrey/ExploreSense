# ExploreSense V0.5 — offline terrain

User direction (2026-12-29): after a brief look at the redesigned V0.4.3 APK, no other major objections were reported; correct inconsistent icon colors and slow note editing, check the fixes and proceed to V0.5. This is permission to move development forward, not evidence that the ten-group device acceptance was executed. Remaining acceptance and measured UI performance checks must be retained for later checkpoints/final acceptance. Route QR exchange and Transit remain deferred. No APK request.

## First implementation

TerrainGrid is an immutable regular geographic DEM grid, with WGS84 horizontal coordinates, north-to-south rows, west-to-east columns, signed integer metre samples and explicit vertical-datum metadata. Both grid boundaries contain sample nodes. Bilinear interpolation rejects missing nodes with positive weight and never returns zero as a substitute for missing terrain. Negative elevations and actual zero elevations remain valid. Bounds and array dimensions are validated, grid input is copied, and a single grid cannot wrap across the antimeridian. The initial storage limit is 3601 samples per side, not a requirement for every future provider. Standalone terrain tests are independent of Android and are included in the future authorized WebBeta report gate.

Existing MWM AltitudeLoaderBase returns altitude arrays for a feature ID and its point count; it is not an arbitrary geographic DEM query. Preserve existing route and track altitude products, but do not use road-feature altitude or GNSS/barometric heights as a fabricated raster terrain source.

## Ordered implementation

1. Select and document one or more real DEM sources, licenses, coverage, spatial/vertical reference, acquisition method and data quality; decide portable tile formats, version/provenance, missing-data policy and disk/memory bounds.
2. Implement bounded local tile reader, exact tile indexing including negative coordinates and dateline, cache and regional coverage manager. Initially use synthetic fixtures and local data; no implicit network acquisition. Keep DEM independent from ordinary vector maps and distinguish ellipsoidal altitude from orthometric height.
3. Arbitrary point elevations and terrain profiles with explicit coverage gaps and source metadata, geographic distance and sampling policy. Integrate with map tools and existing graphs without changing recorded tracks.
4. Enhanced contours and downhill hachures, hillshade, slope and aspect from the same DEM; consistent physical units, latitude-dependent sample spacing, no-data masks and bounded renderer/cache work.
5. Point-to-point visibility and viewshed with explicit observer/target heights, distance/curvature assumptions and unknown state if intervening data is absent. Start with analytic tests and bounded offline calculations; don't label unknown as hidden/visible.
6. Terrain-aware sunrise/sunset: use the terrain horizon and existing astronomy calculations, document assumptions, sampling resolution, missing data and limitations; preserve ordinary astronomical result as a distinct output.
7. Regional DEM data management and device/field checks, including memory, interruption, offline operation, boundaries, vertical datum and comparison with independently known terrain. Review public-source conditions before any downloader implementation.

No DEM dataset, tile reader, rendered layer, arbitrary profile, viewshed or terrain-aware astronomy is delivered by the first grid class alone. V0.6 imagery/weather later milestones and pre-V0.8 sensor API decision remain unchanged.
