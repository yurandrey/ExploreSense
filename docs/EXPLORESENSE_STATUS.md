# ExploreSense — current development status

Updated 2026-12-29. This is the short project overview; detailed historical checkpoints are retained in [development log](EXPLORESENSE_DEVELOPMENT_STATE.md).

## Current milestone: V0.5 (offline terrain)

| Area | State |
| --- | --- |
| V0.1–V0.3 | Accepted at their respective control checkpoints |
| V0.4.x | Track recording, notes, workspace and redesigned Android UI implemented; repeat device checks and deferred outdoor/final acceptance remain open |
| V0.5 | Terrain algorithms, Copernicus GLO-30/GLO-90 acquisition, compressed UInt16 storage, coverage planning and geoid core implemented; integration in progress |
| V0.6 | Map layers and display integration |
| V0.7 | Offline-capable weather tools |
| V0.8 | External devices and communications; define device-independent sensor API before implementation |
| V0.9 | Stabilization and audit |
| V1.0 | Full acceptance and detailed offline in-app usage guide |

V0.5 remaining: real provider and EGM2008 archive validation, Android geoid download and altitude service, GNSS/barometer integration, observer height floor, Copernicus-only production sources, warned MWM route-altitude fallback, map tools and rendering, performance and actual storage benchmarks. See [terrain design](EXPLORESENSE_TERRAIN_PLAN.md). Route QR exchange and Transit remain deferred, not removed from the roadmap.

## Evidence and open checks

Last verified source: [f241e7b](https://github.com/yurandrey/ExploreSense/commit/f241e7b2f57fa03fa20e2beeef2357d67b983983).
[Lightweight CI run 52597374941](https://github.com/yurandrey/ExploreSense/actions/runs/52597374941): 208 workspace/Markdown + 167 terrain tests passed, 111 Java sources syntax-parsed (not Android type checking). Prior Android Lint issue remains open. This is not a new APK, device acceptance, or native/Android compilation result.

The latest branch head may contain documentation or further changes beyond this tested source. Always check the exact SHA of an artifact or CI run. A skipped device test is not a pass.

## Project rules

- Android first; Linux AppImage and Windows are future work, not supported releases.
- Offline after acquiring needed resources; no telemetry; local crash reports; no unrelated network activity.
- Map and DEM downloads are explicit resource acquisition. Keep attribution and licence information.
- No APK build or restart of a failed APK build without explicit owner authorization.
- Preserve user data, portable interchange formats, source attribution and history.
- Keep existing application functions unless explicitly removed or deferred.

For licensing migration status, see [licence audit](EXPLORESENSE_LICENSE_AUDIT.md). For navigation through technical documents, see [documentation index](EXPLORESENSE_INDEX.md).
