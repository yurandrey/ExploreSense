# ExploreSense — current development status

Updated 2026-12-30. This is the short project overview; detailed historical checkpoints are retained in [development log](EXPLORESENSE_DEVELOPMENT_STATE.md).

## Current milestone: V0.5 (offline terrain)

| Area | State |
| --- | --- |
| V0.1–V0.3 | Accepted at their respective control checkpoints |
| V0.4.x | Track recording, notes, workspace and redesigned Android UI implemented; repeat device checks and deferred outdoor/final acceptance remain open |
| V0.5 | Terrain algorithms, Copernicus GLO-30/GLO-90 acquisition, compressed UInt16 storage, coverage planning and geoid core implemented; integration and native portability extraction in progress |
| Portability | Shared C++ terrain/DEM storage/catalog/coverage/import, EGM2008, astronomy, instruments, timers/steps and unified WGS84 geodesics; upstream MWM isolines and UTM/MGRS retained; workspace, production adapters and Android integration open |
| V0.6 | Map layers and display integration |
| V0.7 | Offline-capable weather tools |
| V0.8 | External devices and communications; define device-independent sensor API before implementation |
| V0.9 | Stabilization and audit |
| V1.0 | Full acceptance and detailed offline in-app usage guide |

V0.5 remaining: real provider and EGM2008 archive validation, Android geoid download and altitude service, GNSS/barometer integration, observer height floor, Copernicus-only production sources, warned MWM route-altitude fallback, map tools and rendering, performance and actual storage benchmarks. Port terrain algorithms from Java to the shared C++ kernel before the functional version audit. See [terrain design](EXPLORESENSE_TERRAIN_PLAN.md) and [platform portability audit](EXPLORESENSE_PORTABILITY_AUDIT.md). Route QR exchange and Transit remain deferred, not removed from the roadmap.

## Evidence and open checks

Last verified source: [6f791e7a](https://github.com/yurandrey/ExploreSense/commit/6f791e7a7809fe7416dd48f3e3568e9c08f17c8b).
[ExploreSense Core Check 52751364394](https://github.com/yurandrey/ExploreSense/actions/runs/52751364394): 457 JUnit tests; 1551 terrain/astronomy + 303 instrument + 678 geodesy assertions (2532 total) on Linux/Windows and standalone Linux, plus exhaustive height-codec probes. Portability audit passed. No full Android/JNI or desktop compilation or device acceptance is claimed. Prior Android Lint issue remains open.

The latest branch head may contain documentation or further changes beyond this tested source. Always check the exact SHA of an artifact or CI run. A skipped device test is not a pass.

## Repository and licensing

Canonical development branch: `main`. The old `v0.0-baseline` branch is preserved at 717d8565e0cbec44b64ee4e7ef4b82b4bf7cc227 as the pre-migration checkpoint. GPL-3.0-or-later policy adopted; original Apache grants and third-party terms retained. [Repository Check 52606162632](https://github.com/yurandrey/ExploreSense/actions/runs/52606162632) passed on main, including licence/notice preservation, local documentation links and checkpoint workflow gating. Full binary distribution licence audit remains open.

## Project rules

- Android first; Linux AppImage and Windows are future work, not supported releases.
- Offline after acquiring needed resources; no telemetry; local crash reports; no unrelated network activity.
- Map and DEM downloads are explicit resource acquisition. Keep attribution and licence information.
- No APK build or restart of a failed APK build without explicit owner authorization.
- Internal pre-release backward compatibility is optional; change formats where justified. Preserve useful user data, portable interchange formats, source attribution and history.
- Keep existing application functions unless explicitly removed or deferred.

For licensing migration status, see [licence audit](EXPLORESENSE_LICENSE_AUDIT.md). For navigation through technical documents, see [documentation index](EXPLORESENSE_INDEX.md).
