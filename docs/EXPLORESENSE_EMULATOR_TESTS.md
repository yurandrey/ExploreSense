# ExploreSense — Android emulator verification

Approved 2026-12-30: core-first development with vertical platform
integration and automated Android instrumentation at integration checkpoints.
Do not wait for all features before validating the real app boundary.

## Independent verification levels

- Core Check on ordinary changes: native Linux/Windows, Java and host JVM JNI.
- Android Emulator Check on a dedicated integration request marker or manual
  dispatch. Build actual WebDebug x86_64 and test APKs in CI, boot a fresh
  Android API 35 emulator with KVM and software graphics, run instrumentation
  in the real application process. Only logs and test reports are retained.
  No release secrets, no user-installable APK artifact, no map downloads.
- Android Check: explicit ARM64 checkpoint gate remains; on 2026-12-31
  user authorized the assistant to initiate necessary builds and justified
  retries without individual approval. Pixel 9a acceptance stays separate.

The separate emulator request marker is `.github/exploresense-emulator-request.txt`.
Use it at significant integration checkpoints and for justified emulator
regressions, not on every small commit. This does not authorize distribution
builds or changes to `.github/exploresense-build-request.txt`.

## Initial required tests

Reuse the host JNI suite on Android ART (four tests: ESD4/EST4 parity,
production route surface and lease, ESG1/handle limits, native geoid cache). Shared test-only
TIFF fixture generates deterministic values without provider traffic.
The application route test exercises the actual application Context, private directory,
ContentResolver file import, persisted selection, TerrainData route/profile
path, cancellation, verification and no-selection behavior. Run offline
with airplane mode enabled after boot. A separate application geoid-service test covers missing/ready/damaged and WGS84 normalization.
A native pressure-reference session test adds quality transitions, expiry and handle lifecycle.
A production-download handoff test exercises fixture transport, cancellation and native publication.
A projected map raster test checks native tile generation, transparency and cancellation.
A selected-point slope test includes arbitrary signed direction calculations.
Verify all ten test names in fresh
JUnit XML; missing/skipped/failing required tests are errors. No test-only
code in production source sets. Test files remain only in the wiped CI AVD.

Local equivalent: on an isolated Linux machine with Android SDK, JDK 21,
KVM and build prerequisites, assemble with `-Px86_64 -PdisableHWAsan -Pnjobs=2
:app:assembleWebDebug :app:assembleWebDebugAndroidTest` then run
`tools/unix/run_exploresense_emulator.sh` with a dedicated RUNNER_TEMP.
Do not point this script at a physical phone.

## V0.5 control points

| Checkpoint | Scope |
| --- | --- |
| V0.5.1 | DEM acquisition/storage, geoid, altitude and route profile |
| V0.5.2 | Contours, hachures, hillshade, slope and aspect map layers |
| V0.5.3 | Line of sight, viewshed and terrain-aware astronomy |
| V0.5 Final | Integration, workspace portability, performance, regression and acceptance |

Build/checkpoints are functional boundaries, not guaranteed build counts.
Extend instrumentation with app startup/map rendering, settings and lifecycle,
download cancel/recovery, permissions, synthetic location, notes/track flows
as the corresponding functionality is integrated. Real GNSS, physical
sensors, battery consumption, touch/display fidelity and outdoor accuracy
remain device tests. API 35 x86_64 alone does not establish ARM64,
minimum-API, GPU or physical-device compatibility. First run not yet verified.

First run 52828492565 failed before instrumentation: CMake could not find
protobuf/src/google/protobuf/arena.cc, despite the pinned upstream tree
containing it; transient Codeberg 504 errors also occurred. The emulator
workflow now force-checks out pinned submodules on the disposable runner,
verifies each HEAD, restores the tracked protobuf worktree and checks
arena.cc before the build. Exact cause of missing worktree file not yet
established; retry is not proof of repair. No dependency pin changes.

Second run 52831204223 stopped at recursive jndcrash/ndcrash checkout
(HTTP 504 and HTTP/2 stream errors). Upstream GitHub jndcrash did not
expose the exact pinned CoMaps commit; do not substitute it. New
preflight checks this tree first using HTTP/1.1, bounded attempts and
pin verification before cloning remaining dependencies. This reduces
failure cost; does not guarantee Codeberg availability. No app crash
handler disabled and no pinned dependencies changed.

## Recovery of last boot failure (2027-01-01)

Run 52888662990 completed the actual application and instrumentation APK builds, SDK image installation, AVD creation and KVM check, then stopped before boot/ART at `timeout 240 adb wait-for-device` with exit 127 / executable not found. Use explicit SDK platform-tools/adb, verify executable and version, expose SDK PATH to Gradle, start server before emulator and use bounded property probes plus explicit binary in cleanup. Retry justified by this concrete fix, not evidence of Android acceptance. Required report checker currently requires 18 real tests (supersedes earlier ten-case description). No user ARM64 APK or release requested.

## Zero-test report diagnosed (2027-01-01)

53120404562 successfully booted, installed APKs and ran connected Gradle task; downloaded report artifact 18393928519 contains testsuites tests=0 and logcat fatal ClassNotFoundException for androidx.test.runner.AndroidJUnitRunner at ActivityThread.initInstrumentation. Add explicit androidTestImplementation androidx.test:runner:1.7.0 compatible with ext:junit 1.3.0; retain all 18 required cases and fail explicitly on empty reports. Retry via marker. Actual resolution not yet confirmed.

## First real ART results and next repair (2027-01-01)

53123621698 runner dependency resolved startup: artifact 18396540327 XML has 15 NativeTerrainBridgeTest cases, 14 passed and nativeGeoidCachePreservesDatumAndInvalidates failed on the noncanonical temporary fixture path. Canonicalize its test directory rather than weakening resource alias checks. Three AndroidTerrainIntegrationTest cases absent; explicitly add androidTest Java directory and select the terrain package rather than comma-delimited classes. These are targeted discovery repairs, cause of absent class not fully proven. Keep existing required 18-case gate; no Android acceptance yet.

## Packaged real geoid checkpoint (2027-01-01)

Previous 53126311557 passed all 18 required ART cases. For next emulator checkpoint explicitly acquire pinned geoid on host, stage immutable resource and metadata outside source tree, pass the same Gradle property to both assemble and connected tests. Audit actual WebDebug APK(s) for exactly one stored geoid asset of exact length/hash and preserved provenance/sidecars. New mandatory bundledGeoidService runs in airplane mode using actual APK range, checks independent upstream node reference values within 0.5 m (cubic fit), share lifetime, no extra disk copy and no runtime install transfer. Existing private fallback test uses separate test APK AssetManager to exercise genuinely absent bundled resource; strict 19-case report gate. No user-distributable APK. CI still pending.
