# ExploreSense portability audit — 2026-12-30

## Portability checkpoint — compressed DEM blocks and EGB1 random access (2026-12-30)

`5c55155b` adds EGB1 block framing and bounded zlib compression/decompression to the shared C++23 terrain target. The original UInt16 codes, big-endian raw format and row-reset modular delta prediction remain unchanged. The existing production engine ZLIB::ZLIB dependency is reused; the isolated Windows CI harness installs zlib through runner-provided vcpkg (no new app runtime download or dependency family). Raw fallback bounds every block to 1 + 2 * rows * columns bytes. Decoding enforces one complete zlib stream, exact output length and consumed input; a fixed buffer with one extra byte rejects overexpansion. Cancellation is checked before and after the bounded operation. Java and native tests read the same fixed RFC1950 stream; different zlib versions need not emit byte-identical compressed streams. [Core Check 52724031250](https://github.com/yurandrey/ExploreSense/actions/runs/52724031250) passed 762 assertions on Linux and Windows, 455 JUnit tests; [Repository Check 52724031112](https://github.com/yurandrey/ExploreSense/actions/runs/52724031112) passed.

`0d6e952c` adds the platform-neutral `HeightBlockFile` reader and a small SHA-256 implementation of the standard FIPS 180-4 algorithm for existing EGB1 checksums. No cross-platform SHA-256 utility was found in the repository (existing SHA-1 and Monocypher algorithms are not compatible replacements). The new implementation has independent known-answer fixtures for empty, short, padding-boundary and 32 KiB inputs. It is not a security certification, signature or dataset authentication mechanism. The reader owns an injected immutable exact positional I/O resource via `IHeightBlockReader`; it verifies the header/index digest and all offsets at open, and checks each block digest before decoding. It supports nonzero base offsets, partial edge blocks, cancellation and full verification. Size arithmetic is bounded by the existing 3601-side limit. Opening loads only metadata and index, not all heights. Independent fixed EGB1 bytes are decoded by Java and C++; tests also cover locally corrupt blocks, rehashed malformed lengths, trailing bytes, truncation and changed size.

Verified source [0d6e952c](https://github.com/yurandrey/ExploreSense/commit/0d6e952ca0e8e832764478e974f70704b582e37d): [Core Check 52724784117](https://github.com/yurandrey/ExploreSense/actions/runs/52724784117) passed all three jobs. 791 native assertions on GCC and MSVC and the Linux standalone runner; 65535 code round trips and 100000 quantization probes per native execution. Java: 208 workspace/Markdown + 248 terrain/track tests (456 total). MWM decoder 13 checks + 100 round trips, projection 11, track height 25; portability/IEEE and UI source audits passed.

Remaining: native streaming EGB1 staging writer, outer Copernicus provenance envelope, file adapter and bounded cache/catalog, geoid and astronomy port, cross-language numerical parity and Android integration. Reuse existing `libs/coding/Reader`/FileReader and FileWriter via adapters rather than introducing a second platform filesystem abstraction. The inherited Reader is not thread safe and FileReader assumes immutable files; an adapter must own the resource and serialize access or use independent readers, and must not silently reopen a replaced file. No production file adapter or native publication has been implemented in this checkpoint. Android continues to use Java storage. No full Android/JNI or desktop application build, real-provider/device validation or APK request was performed; the APK build marker is unchanged.

## Portability checkpoint — reuse of upstream isolines and canonical DEM payload (2026-12-30)

The owner asked whether CoMaps already implements contours. Repository inspection confirmed the existing upstream pipeline: `tools/topography_generator/marching_squares/marching_squares.hpp` and `ContoursBuilder` generate and merge lines in a map-generation job; `generator/isolines_generator.cpp` turns those lines into classified MWM features; `generator/isolines_section_builder.cpp` stores availability/height range/step metadata; `libs/map/isolines_manager.cpp` controls the existing Drape isolines layer. These paths remain unchanged.

Reuse decision: keep the native MWM isolines for ordinary map display when the user selects that source. Their generation does not establish equivalence to the selected Copernicus release, datum, spacing or locally installed DEM, and MWM metadata alone must not be used as evidence of DEM coverage. The offline dynamic contour option retains the already tested ExploreSense triangle model and oriented segments, allowing custom intervals and downhill marks. The upstream builder joins endpoints by a geographic epsilon and finalizes contours as rows are scanned; it lacks the required exact-gap, branch and disputed-downhill semantics and is not a drop-in replacement. Do not copy the full generator into Android. Reuse Drape for rendering; investigate a transient native geometry provider (existing UserLineMark/LineShape plumbing), not persisted user tracks/bookmarks or a second map renderer. No renderer adapter has been implemented yet. When integrating, avoid drawing both sources over each other by default and distinguish coverage/provenance.

`4f141038` ports exact stitching and metric-spaced label/hachure candidates to C++, including closed loops, duplicate conflicts, branch termination, separate elevation levels, exact projection seam handling, cancellation and work budgets. `d11e12ed` corrects a test assumption about the ordering of open versus closed paths; the initial check 52721627203 failed on that assertion, and [Core Check 52721701602](https://github.com/yurandrey/ExploreSense/actions/runs/52721701602) subsequently passed 718 checks on both systems. Actual label collision, clipping and styling remain renderer responsibilities. Invalid infinite contour samples and cells spanning more than 180 degrees are rejected.

`c3dd3d0c` moves the canonical UInt16 DEM payload codec into the portable terrain target. The scale remains 0.2 m, code 5000 is real zero, 65535 is missing, range -1000 to 12106.8 m. Big-endian raw words and row-reset modular difference words match the existing Java EGB1 payload; no disk-format change. Both implementations have fixed byte golden vectors, including wraparound, missing values and the row boundary. The native codec performs exact-size and dimension checks, cancellation, all 65535 finite-code round trips and 100000 quantization probes. It does NOT yet implement zlib framing, EGB1 index/hash verification, native file publication or Copernicus ingestion. Reuse the repository's existing ZLIB dependency with a bounded exact-output/consumed-input contract for the next step; do not allow decompression to exceed declared block dimensions. No new runtime network path or dependency has been added.

Verified source [c3dd3d0c](https://github.com/yurandrey/ExploreSense/commit/c3dd3d0c5bd6e502ca6a8ccb65be7d571c734d3a): [Core Check 52722513415](https://github.com/yurandrey/ExploreSense/actions/runs/52722513415) passed all three jobs. 742 native checks on Linux and Windows plus the standalone Linux runner; 65535 finite-code round trips and 100000 quantization probes in each native execution. Java: 208 workspace/Markdown + 247 terrain/track tests (455 total); portability/IEEE audit passed. These are isolated native and JVM tests, not full Java/C++ numerical parity, full Android/JNI or desktop builds. Android continues to use the Java implementation. APK request marker unchanged; no APK or device acceptance.

Next: bounded zlib block framing and shared EGB1 index/hash validation; DEM catalog/source adapters; geoid and solar/astronomy core; connect native terrain to Android after parity checks; native renderer integration before functional audit. Preserve MWM isolines and all current functionality.

Audit baseline: `d9a468aa911b463d45e18ed6cd8388c0ca730467` on canonical `main`. Scope: repository build/platform selection, existing shared native APIs, ExploreSense terrain, track, workspace, astronomy, sensors and UI source placement. This is an architectural source audit, not a full line-by-line security audit or a claim that Linux/Windows desktop builds have already passed.

## Portability checkpoint — raster, contours, Linux and Windows (2026-12-30)

Verified source: [97f86cb4](https://github.com/yurandrey/ExploreSense/commit/97f86cb4f393538f841fc694caebf1a99b385c83). The owner authorized applying the prepared visibility warning fix to main and repeating Core Check; commit 1f692ab6 passed 219 native checks. Subsequent commits 0ab997e6, d519391e and 97f86cb4 add the rolling-row raster, standalone CMake verification on both target operating systems, and contour extraction/downhill marks respectively.

The shared C++23 terrain target now includes geometry, datum-aware grids, surface contracts, derivatives, profile, visibility/viewshed/horizon, raster and contour extraction. Raster windows share the same nine-node evaluator with point derivatives; three rolling rows reduce a 256×256 window to 66,564 height requests instead of 589,824 independent requests. Missing, unsupported geometry, and real black hillshade remain distinct. Variable native spacing requires window subdivision. Regular-node contours retain fractional source elevations, preserve positive 180° at closed tile edges, canonicalize shared triangle-edge crossings, deduplicate exact ridges and omit ambiguous downhill marks. Bounds, sample/segment budgets, cancellation, and source changes are checked; no network or renderer dependency is introduced.

The native CMake harness builds the production terrain target's source list without Android SDK, Qt or map dependencies. MSVC uses /fp:precise, GCC/Clang use -fno-fast-math, and unity compilation is explicitly disabled for this target to prevent private-helper collisions. Core Check now runs the same native test executable on ubuntu-latest and windows-latest with warnings treated as errors. It is not a full desktop or Android build.

[Core Check 52659164825](https://github.com/yurandrey/ExploreSense/actions/runs/52659164825): 681 native assertions passed on GNU 15.2.0 and MSVC 19.52.37032.0; the existing Linux standalone runner also passed all 681. Java: 208 workspace/Markdown + 246 terrain/track tests. MWM decoder: 13 assertions + 100 round trips; route edge projection: 11; track height provenance: 25. Architecture and IEEE build audit passed. [Repository Check 52658710792](https://github.com/yurandrey/ExploreSense/actions/runs/52658710792) passed on the preceding CMake checkpoint.

Remaining: contour stitching and label/mark placement; native DEM decoding/storage/catalog and acquisition boundaries; astronomy and other domain modules; Java/C++ golden-vector parity and Android integration. The native terrain target is not yet called by Android. No APK, device acceptance, full Android/JNI compilation or full desktop build was requested or performed. The Android build-request marker is unchanged.

## Executive result

The project does not need a second navigation engine. The inherited CoMaps/Organic Maps C++ core already has CMake platform selection for Linux, macOS, Windows, Android and iOS, plus shared geometry, routing, map rendering, KML, track storage and platform services. Linux and macOS native CI workflows exist. Windows is recognized by the build and has a Qt-backed platform implementation. The standalone shared terrain target now has Windows and Linux CI; full desktop CI remains open.

The main portability debt is in the new ExploreSense functionality: important domain algorithms and data models are located in `android/app` or `android/sdk`, even when their source has no Android imports. That makes them reusable only through the Android/Java build at present, not by the future C++ desktop application. The correct direction is to move domain logic into native C++ libraries and leave Android/Qt code as thin adapters and presentation.

The shared terrain target now includes geographic geometry, datum-aware grids, surface contracts, derivatives, profile, visibility, viewshed, horizon, raster and contour extraction. It has no Android, JNI, Qt, storage or network dependency. The verified standalone suite runs 681 assertions on Linux and Windows. It remains a parity pilot: Android continues to use the existing Java implementation until the remaining terrain kernel is migrated and wired through JNI.

## Existing reusable foundation

- Root CMake uses C++23 and recognizes `PLATFORM_LINUX`, `PLATFORM_MAC`, `PLATFORM_WIN`, `PLATFORM_ANDROID` and `PLATFORM_IPHONE`.
- `libs/platform` already selects platform implementations: Android, Linux, Windows/Qt, macOS and iOS. It provides application directories, file operations, temporary storage, settings storage, thread pools, HTTP, network policy, locale, secure storage and battery tracking.
- `platform::HttpClient`, `platform::Platform`, `settings::StringStorage` and the existing location service should be reused rather than introducing a competing generic platform framework.
- The common C++ map engine already includes `libs/geometry`, `libs/routing`, `libs/drape`, `libs/map`, `libs/kml` and `libs/storage`. `GpsTrack`, `GpsTracker`, `TrackStatistics` and the KML serializer are native and already usable outside Android.
- Desktop location has an existing Qt `location::LocationService`; Android location acquisition currently comes through Java/SDK services. The shared `location::GpsInfo` is a useful boundary, but some track-event source enum values still carry Android-specific names and need a compatibility-preserving cleanup.

## Feature-by-feature findings

| Feature | Current source placement | Portability finding | Target boundary |
|---|---|---|---|
| DEM geometry, grid interpolation, slope, aspect, hillshade, profile, contours, horizon and viewshed | Mostly pure Java under `android/app/.../terrain` | Many algorithms have no Android imports, but they are not reusable by the C++ desktop engine | `libs/terrain` C++ algorithms; Java/JNI adapter only |
| DEM codecs, HGT/Copernicus readers, catalog and managed store | Java `File`, streams and random-access APIs | JDK-only but Android-module-bound; filesystem and byte format logic are mixed | C++ codecs/store core; storage adapter using `platform` and explicit Android SAF adapter |
| DEM selection, download, app settings and worker scheduling | `TerrainData` uses Android `Context`, `SharedPreferences`, `Uri` and executor APIs | Direct Android coupling | Keep in Android adapter; desktop adapter uses platform storage/network/thread APIs |
| Track geometry, KML/GPX measurement validation and track analysis | Existing C++ `libs/map` and `libs/kml` | Strong portable base already exists | Extend existing native track/KML libraries; avoid a parallel track engine |
| Track acquisition, Android location and sensor collection | Java foreground service plus JNI recorder bridge | Platform-bound by design; the acquisition service must remain platform-specific | Normalize observations into a source-neutral native track input |
| Track sampling, rest-stop, measurement graph and presentation calculations | Several pure-Java classes in `android/sdk` | Logic can be separated; current placement still ties it to the Android SDK build | Move deterministic policies/statistics to native track core; keep UI formatting in adapters |
| Notes, revision graph, three-way synchronization and conflict rules | Many pure-Java classes in `android/app/.../workspace` | Core data and sync rules are platform-independent in concept but implemented in Java | New native workspace core with stable codec and golden vectors |
| Markdown rendering, tasks, callouts, links and search | Java CommonMark/Markwon integration | Parser/rendering dependency is currently Java-side; not directly reusable by a C++ UI | Shared Markdown AST/parser and domain transforms; Android Markwon and desktop renderer are presentation adapters |
| Astronomy and solar-event calculations | Pure-Java calculation classes plus Android views | Calculations can be native; chart and calendar presentation remains platform-specific | Native measurements/astronomy core |
| Step counting and phone sensors | Android `SensorManager`, foreground service and notifications; pure-JDK `StepSession` | Hardware access and lifecycle are Android-specific; the current session counter is already independent of Android but still Java-only | Native session/filtering logic plus platform sensor/background adapters |
| Weather | Android placeholder dialog only; forecast engine and network integration are not implemented yet | No platform-neutral forecast model exists yet | Shared forecast model/calculations in V0.7; platform HTTP and UI adapters |
| Compass, map overlays and terrain rendering | Android views alongside existing native map renderer | Widgets are platform UI; map-scale overlays belong in shared map rendering | Keep widget views native to each UI; put map projection/render rules in `drape`/native map layer |

The existing Java terrain suite is valuable as a behavioural oracle: it already covers grid interpolation, derivatives, profile sampling, contours, raster, visibility, viewshed, horizon, Copernicus data, geoid and route profiles. Keep it running while the C++ implementations are introduced; do not remove it merely because a native port exists.

## Architecture target

1. **Domain/core libraries:** deterministic calculations and data models in `libs`, built by the root CMake project. Core code must not include Android, JNI, Qt, Win32, UIKit or UI headers. Use the existing `base` and `geometry` libraries where appropriate.
2. **Platform services:** reuse `libs/platform` for directories, local files, settings, HTTP, threads, secure storage and desktop location. Add a narrow adapter only for a capability that the existing API genuinely lacks.
3. **Android adapters:** keep permissions, `LocationManager`/sensor APIs, foreground services, notifications, SAF document URIs and Android lifecycle in `android/app` or `android/sdk`. Convert platform events into source-neutral core records at the boundary.
4. **Desktop adapters:** use existing Qt/Windows/Linux platform implementations and the same core APIs. No desktop UI is being started in this portability phase.
5. **Presentation:** Android Views/Compose/Markwon and the future Qt UI may differ. They must consume the same core results and must not reimplement calculations or persistence rules.
6. **Verification:** compile portable targets with Linux and Windows toolchains, use shared golden vectors for persisted formats and numerical results, and run platform-specific adapter tests separately.

Do not create a second global `Platform` abstraction. The existing `libs/platform` is the integration point. Core algorithms should not depend on it; I/O and device adapters may.

## Migration order

### P0 — terrain kernel

The first C++ geometry slice is in place. Next migrate `TerrainGrid`, `TerrainSurface`, `TerrainDerivatives` and `TerrainProfile`, then contour extraction/stitching, raster derivatives, visibility, horizon, viewshed and solar-event calculations. Preserve the Java suite as a parity oracle and keep all current source/datum/coverage distinctions. After the core API stabilizes, add a narrow JNI adapter and replace the Java numerical implementation without changing the user-visible workflow.

Then migrate HGT/Copernicus/EGM2008 codecs and the catalog/store. Use portable C++ streams and the existing platform storage layer. Keep Android SAF and download-provider code as adapters; never pass `Context`, `Uri` or Android file handles into the core.

### P1 — track and measurements

Extend `libs/map`/`libs/kml` with source-neutral track samples, measurement channels, sampling policy, rest events, statistics and profile selection. Preserve existing GPX/KML formats and field IDs with cross-language golden vectors. Keep GPS, barometer, magnetometer and step-sensor acquisition in platform adapters. The separate device-independent external-sensor API remains deferred until immediately before V0.8, as already agreed.

### P1 — workspace and notes

Port the portable note envelope, revision records, history graph, replica snapshot, three-way sync, deletion proof and conflict resolution into a native workspace library. Keep the existing immutable revision formats and Markdown files byte-compatible. Reuse the repository's minizip infrastructure for archives. The Android SAF vault and desktop filesystem vault become different storage adapters. Decide on a C++ Markdown parser before moving CommonMark-dependent transforms; do not silently change Markdown rendering or task semantics.

### P2 — astronomy, weather and instruments

Move solar/astronomy calculations, route-profile calculations and deterministic instrument/session logic into core libraries. Keep chart widgets, permission prompts, sensor discovery, background scheduling and notifications in platform UI/adapters. Reuse existing native sunrise/sunset and geometry facilities where they already satisfy the required accuracy.

### P3 — platform verification

Standalone terrain compilation and the same portable-core tests now pass on Linux and Windows. Extend this verification to each new native domain module, then build the full desktop application only at its separately authorized milestone. Linux AppImage and Windows packaging remain future work.

## Build and numerical correctness risks

- Root `CMakeLists.txt` adds `-ffast-math` globally for non-MSVC compilers. ExploreSense terrain uses NaN for unavailable samples and explicit finite checks; fast-math can invalidate those assumptions. The new `terrain` target explicitly uses `-fno-fast-math`. Audit other existing targets that depend on IEEE NaN/infinity semantics before moving more terrain code.
- The shared terrain target passes Windows MSVC as well as Linux GCC. This does not verify the inherited platform adapters or full desktop application.
- The Java-only pure algorithms are not automatically portable to a native desktop build. Keeping them in a separate Java package/module would isolate Android APIs but would not meet the project's C++ engine direction; the intended long-term destination is shared C++.
- File formats and sync rules are compatibility boundaries. Every port must preserve exact codecs, datum labels, missing-data semantics, cancellation, ordering and deletion/conflict safety. Add golden vectors before replacing a Java implementation.

## Current pilot verification

See the verified portability checkpoint above for current Linux/Windows and standalone test evidence. The native terrain library is not yet called by Android; no Android/JNI compilation, full desktop build or device test is claimed. No APK request was made and the dedicated Android build-request marker was not changed.

## IEEE floating-point build audit (2026-12-30)

The root build adds `-ffast-math` globally for non-MSVC compilers. A direct GCC experiment with an actual quiet NaN confirmed that `std::isfinite(NaN)` evaluates as true and `std::isnan(NaN)` as false under `-O3 -ffast-math`; the same test behaves correctly with `-fno-fast-math`. This is not merely theoretical because ExploreSense KML measurement validation, track collection and JNI track recording use NaN/finite checks to distinguish unavailable data from real zero values and invalid timestamps.

Targeted CMake source options now disable fast-math for KML/GPX measurement serialization, native track collection/metadata handling and the Android JNI track recorder. KML regression tests also compile without fast-math. The new `libs/terrain` target already disables it. The rest of the inherited engine keeps its existing optimization policy; do not remove global fast-math wholesale without a separate performance and correctness review.

A static portability check now guards these source-level overrides and rejects Android/JNI/Qt/platform includes in the portable terrain kernel. The standalone C++ test runner executes the same audit. This protects future additions from accidentally putting platform APIs or unsafe floating-point assumptions into shared numerical code.
