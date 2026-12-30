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
| V0.8 | Physical external devices and communications; shared Sensor API foundation already implemented during V0.5 |
| V0.9 | Stabilization and audit |
| V1.0 | Full acceptance and detailed offline in-app usage guide |

V0.5 remaining: verify actual provider and EGM2008 archives; connect shared terrain/geoid/instrument algorithms to real storage/acquisition adapters and Android JNI, complete native workspace portability boundaries, map tools and Drape rendering, parity and functional audit, real-device storage/performance and acceptance. Java geoid/altitude/observer/source policy and route fallback are implemented, not yet validated on the V0.5 phone build. The common API foundation, virtual TestPlatform, typed sensor selection and bounded capture/replay are implemented; further physical external drivers belong to V0.8. See [terrain design](EXPLORESENSE_TERRAIN_PLAN.md) and [platform portability audit](EXPLORESENSE_PORTABILITY_AUDIT.md). Route QR exchange and Transit remain deferred, not removed from the roadmap.

## Evidence and open checks

Last verified source: [dce9dc0](https://github.com/yurandrey/ExploreSense/commit/dce9dc067c762686f195bfdd9caab0a6c4694e65).
[ExploreSense Core Check 52817064805](https://github.com/yurandrey/ExploreSense/actions/runs/52817064805): Linux/Windows/Java passed, 18,804 native assertions per Linux CTest execution, 21 CTest targets. Repository Check 52817064763 passed. No full Android/JNI or desktop compilation or device acceptance is claimed. Prior Android Lint issue remains open.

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
