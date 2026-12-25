# ExploreSense — development state and roadmap

Last updated: 2026-12-25.

## Resume here

- Repository: https://github.com/yurandrey/ExploreSense
- Development branch: `v0.0-baseline`. `main` is upstream CoMaps baseline, not the current development branch; do not reset or merge it over development.
- V0.1 accepted: `f0ce3da593be667c24f900c931ab89fd92cb9ffe`.
- V0.2 accepted: device-tested `de153434e7fc00f85fe7965fa5dd8bf0bb4384f2`, run 51805085626, final device checklist 24/24. Lint tag fix `200b60b829945aab56a3bc146d07b5c292fe03de` not rebuilt. Stage closure `7e7bbc5ced1ebb0156734bb438147b4b9b6895bb`.
- Current stage V0.3. Compass animation/common target compass source commit `ddd890eb25c936b94574f7fe2e124b0fcf22d925`; localized diagnostics `6a3bab9edac5d926d6de0b308d2c120f281e32cd`; subsequent compatibility/documentation changes on the same branch. Read actual branch head before writing.
- User confirmed remaining roadmap and requests immediate recording of new decisions and checkpoints to resume development in future chats. Update this document and relevant stage plan/acceptance documents when changing scope or implementing a logical block. Explicitly distinguish source, build and device validation.
- Do not trigger an Android checkpoint build without explicit user request. Group changes into logical commits, run focused static/unit checks where possible, then ARM64 WebBeta + configured tests and Android Lint when requested. Preserve maps, saved data and settings on upgrade.
- Target compass presentation revised in source: one prominent center-mounted target arrow on the common rotating scale, subdued rotating north label/tick and no fixed forward index. Exact heading/bearing and distance stay in adjacent text. Ordinary compass unchanged; missing/uncertain target hides the arrow. Build/device verification pending.
- Standalone inclinometer and electronic level implemented in source (shared foreground gravity vector with filtered accelerometer fallback, display rotation, signed edge inclinations and total slope, visual level bubble). Tests added; Android compile and device validation pending.
- Step counter, stopwatch and three countdown timers implemented in source. Foreground-only explicit step sessions (hardware counter/detector, activity permission only on Start); process-local monotonic clocks, visible timer tone only, no scheduled background alarm or notification. Android validation pending.
- Local astronomy implemented in source: selected coordinates/date/time, Sun/Moon/Polaris geometric directions, solar/lunar crossings and twilight, daylight, approximate lunar phase, shadow and manually aligned solar compass, seven-day astronomical calendar. Standard unobstructed sea-level horizon; approximate ephemeris 1900–2100. No new location subscription/network. Android validation pending.
- Next implementation: routing/ruler and geodesy. Review actual existing route machinery before modifications. See EXPLORESENSE_V0.3_PLAN.md.

## Binding product decisions

Offline-first Android outdoor navigator; no telemetry, analytics, accounts, remote crash uploads, OSM editing/upload, ratings, speech navigation, maneuver vibration, Android Auto or external navigation-content export. Visual routing and local speed-camera beep retained. Map downloads and read-only map metadata permitted by fixed HTTP policy; OS combined positioning and A-GPS allowed; no network-mode or A-GPS toggle. Separate explicit Google fused choice where supported. No unrelated HTTP. Future weather/imagery downloads require purpose-scoped network design, not bypass of map policy. Local diagnostic copy only; debug master defaults off; no hidden recording. Keep QR scan in quick access, point QR generation in point card, panel configuration in Interface and by tap. Independent volume-key zoom and touch lock. Interface scaling removed in V0.2. Preserve licensing/attribution. Existing data remain local; export explicit.

## Roadmap confirmed 2026-12-25

- V0.1 accepted: base maps/search/routing, appearance, coordinates, QR points, screen policy, touch lock, volume zoom, panel, speedometer, viewport, coverage, backup/cache, privacy cleanup.
- V0.2 accepted: coverage flicker and zoom threshold, debug/quick access, shared internal measurements, compass/target, barometer/manual and experimental automatic altitude, variometer, environmental readings, sensor/provider/GNSS diagnostics and plots. Existing SPP diagnostic prototype only; weather button placeholder.
- V0.3 in progress: animate compass, shared target compass, localized sensor-purpose descriptions (source implemented, awaiting build/device checks); inclinometer, electronic level, step counter, stopwatch, timers; local Sun/Moon (rise/set, twilight, position, lunar phases/illumination), solar compass, Polaris direction, shadow calculation, astronomy calendar; consolidate ruler and route planning, center-crosshair selection, mixed per-leg routing, waypoint editing, geodetic measurements, route metrics, elevation profile zoom. Preserve all existing route modes.
- V0.4: track recording by time/distance/interval, selected sensor recording, speed/altitude/vertical speed/pressure and sensor graphs, track-graph synchronization, height-source fusion, statistics and trip analysis.
- V0.5: DEM, enhanced contours/bergstrichs, hillshade, slope, aspect, point-to-point visibility, arbitrary terrain profile, viewshed, terrain-aware sunrise/sunset.
- V0.6: EOX Sentinel-2 and offline imagery, layer switching, coordinate grids, configurable map styles, object filters and POI highlighting.
- V0.7: regional offline weather (1–7 days, default 7), layers, point/route forecasts, time slider/animation, warnings, cached-weather barometer correction, trip projects and data download/update manager. Full Ventusky-inspired approved scope in EXPLORESENSE_WEATHER_PLAN.md, including surface and upper-air fields, snow, soil, UV/radiation, marine, radar/satellite observations, model comparison and uncertainty; check licenses, limits and available sources.
- V0.8: design and approve simple functional device-independent sensor API immediately before this stage, then generic source/device manager, Bluetooth SPP/BLE, USB serial, configured LAN TCP/UDP, GNSS and environmental/external measurement devices, explicit source selection, navigation/track integration, LoRa and agreed data exchange, QR routes. No API design or transport expansion in earlier stages; existing diagnostic prototype may remain.
- V0.9: performance, battery, memory, graphics and background tasks, Android compatibility, network capture, long field tests, bug fixes.
- V1.0: final regression and privacy validation, documentation, release signing and stable release.

## Deferred verification / limitations

- Actual autonomous satellite reception, raw GNSS, accuracy of automatic MSL altitude (desired ±20 m, not guaranteed), older Android offline geoid conversion, physical SPP/external receiver, map update, real network capture.
- V0.2 final source not rebuilt after Lint tag fix; V0.3 source not built. Do not equate implementation with device acceptance.
- V0.3 compass: check north crossings in both directions, retarget while animating, true/magnetic mode change, stale and missing measurements, target direction uncertainty, pause/resume, portrait/landscape fit and theme contrast.
- Diagnostics: check each localized description, unknown vendor fallback, unchanged data/graphs, no added subscriptions.
- Relevant stage plans and acceptance documents in docs/. Earlier acceptance docs contain superseded intermediate decisions; latest decisions in this file and stage docs take precedence.

## Resume and integration reliability

- 2026-12-25: GitHub connector read and repository permissions verified (pull/push/admin). Direct terminal clone failed on DNS resolution; this does not establish a connector outage. Use the connected GitHub integration for repository reads and writes; verify branch HEAD and each resulting commit. Never infer write failure from an unrelated network path.
- At the start of a new development chat, read this file, the active stage plan, and actual `v0.0-baseline` HEAD. Treat the repository as authoritative for code and acceptance; conversational memory is supplementary. Record new requirements even if implementation is blocked, clearly marking them pending. Do not claim changes/builds/tests without observed results.

## V0.3 tilt source checkpoint

- TiltReading local JDK 21 harness passed 17/17 assertions; SHA of the compiled copied source matched the committed blob d5660b04ffd16f081ca97f9853c9756737e852c9. Checked all 10 new EN/RU resource keys (exactly once each) and both preference keys/callbacks. Added a per-subscription monotonic timestamp fence to reject late or out-of-order sensor events. Android lifecycle, rendering, accuracy, Lint and full Gradle tests remain unverified. No build triggered.

## Latest target-compass decision

User clarified: rotate the complete scale with true heading; north is indicated only by the rotating scale, and the sole arrow points at the target. Removed the fixed forward tick in target mode. Ordinary compass unchanged. Implemented in source, pending Android/device validation. User requests implementing as many coherent pending tasks as practical per turn, committing directly rather than stopping at patch proposals. Keep checkpoint builds explicit only.
