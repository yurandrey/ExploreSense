# ExploreSense V0.3 — routing and measurement UI refinements

V0.2 functional baseline: device-tested de15343; subsequent Lint log-tag fix 200b60b. See V0.2 acceptance for limitations. No build on stage closure.

## Carryover accepted by user
- Smooth ordinary compass animation between readings. Interpolate angles along shortest circular arc, including 359°↔0°, retarget from current displayed angle, avoid continuous spin or excess latency, stop when readings stale or screen paused. Do not alter raw numerical measurements or heading calculations.
- Target compass: reuse common visual compass scale/style, add distinct target direction arrow/mark, bearing and distance. Retain true-north semantics and existing stale/uncertain/no-position safeguards; do not silently substitute magnetic bearing. Support portrait/landscape, themes and accessibility.
- Add short localized explanations of each sensor's purpose in diagnostic pages: physical and derived Android sensor types, position providers and GNSS signals. Unknown vendor types must be identified as such; no invented capabilities. Keep technical metadata and live graphs.

## Main stage scope (per existing roadmap)
Routing and route planning, ruler integration and route analysis. Preserve original routing modes and already accepted ruler behavior. Review existing implementation before modifying it. Consolidate center-crosshair selection, waypoint editing, per-leg mode, distance and route metrics as applicable; coordinate elevation-dependent features with later DEM stage and track analysis with recording stage. No weather downloader or external sensor adapters in this stage. Design the device-independent external sensor API before V0.8.

## Acceptance
Test only changed or affected functionality plus essential startup and data-preservation smoke checks. Verify smooth compass transitions across north, target arrow alignment, missing-data behavior, and diagnostic descriptions. Keep manual checkpoint builds infrequent; run full configured CI and device tests at the next requested checkpoint. GNSS accuracy and physical reception tests remain deferred until adequate reception is available.


## V0.3 continuation and compass implementation

User confirmed the full remaining roadmap on 25 December 2026 and requested immediate documentation of new decisions/checkpoints for continuity across chats. Work on v0.0-baseline, starting from accepted V0.2 commit 7e7bbc5; main is the upstream baseline, not the development branch. Preserve existing tested features. Additional V0.3 scope: standalone inclinometer, level, step counter, stopwatch/timers, local Sun/Moon astronomy, solar compass, Polaris direction, shadows/calendar; then routing/ruler, mixed legs, waypoint editing, geodetic measurements and route metrics. These are pending, not completed by accepting V0.2. Weather and full external devices remain deferred per roadmap; generic external API review immediately before V0.8. No CI build without explicit request.

Shared CompassRose drawing introduced for live and target compass; 250 ms shortest-arc easing retargets from displayed angle, repeated samples do not restart animation, missing/stale readings clear interpolation. Target screen uses true heading only, existing distance/bearing validity checks unchanged, with a separate target arrow. Adjacent text retains actual measured angle, not interpolated angle. Both portrait and landscape layouts updated; targeted JVM test added to InstrumentMathTest. Source changes are not compiled or phone-tested. Next: localized diagnostic purpose descriptions, then standalone instruments and astronomy. Check both north transitions, invalid/stale heading, target within fix uncertainty, pause/resume, theme and compact landscape/portrait at next checkpoint.

## Diagnostic purpose descriptions

Added a persistent, localized explanation at the top of each diagnostic detail page (English and Russian, English fallback). Standard Android sensor types 1–42 map to documented descriptions of the measured or derived quantity; unknown/vendor types have an explicit neutral fallback. GPS/network/fused/passive and unknown positioning providers have separate descriptions; satellite and raw-GNSS pages explain C/N0, E/A/U, TTFF and DOP. No new permission, sensor subscription, collection or logging. Existing live data, graphs, provider tests and index descriptions retained. Reference: https://developer.android.com/reference/android/hardware/Sensor and https://developer.android.com/reference/android/hardware/SensorEvent . Source-only checkpoint; verify descriptions, vendor fallback, localization, graph and page lifecycle on next APK. First three V0.3 carryover tasks now implemented in source. Next: standalone inclinometer and electronic level, then other approved instruments and astronomy; do not trigger a build yet.

## Compatibility and static review

Minimum Android API remains 21. Avoided direct Double.isFinite API calls in new compass classes. Checked both target-compass layouts, no remaining legacy ArrowView/setAzimuth reference in DirectionFragment, all 45 new diagnostic resource references present in both EN/RU without duplicate keys. No Android compile/Lint or phone verification yet. The dedicated EXPLORESENSE_DEVELOPMENT_STATE.md is the resume point; update it and the stage plan with each new decision and checkpoint.

Standalone local JVM harness compiled the new HeadingAnimation with the repository normalization function and passed 12 assertions (north crossings, retarget, repeated target, clear, nonfinite input, 180-degree tie). This is a focused algorithm check, not execution of the configured Gradle/JUnit suite or Android validation.

## Target compass visual revision (user request, 25 December 2026)

Implemented one prominent center-mounted target arrow on the existing shared rotating rose. North is a secondary N label/tick; the fixed forward indicator is a small muted line, not a second arrow. Target mode is explicit even with missing target data; the ordinary compass retains its previous style. Arrow and scale use the same animated true-heading frame; exact measured heading, target bearing and distance remain in adjacent text. Missing or uncertain direction suppresses the arrow and preserves the existing waiting/status text. Source-only change; check visual contrast, cardinal alignment, stale/no-position behavior and both layouts on the next APK. No build triggered.

## Standalone inclinometer and electronic level

Added separate instrument pages reachable from the existing Live instruments screen in both Settings and the direct map activity. PhoneMeasurements owns one foreground reference-counted gravity vector source, preferring Android gravity sensor, falling back to low-pass filtered accelerometer; no compass/location demand from these pages. A 50 ms requested sampling/refresh interval, 1 s freshness limit, plausibility check (7.8–11.8 m/s²) and no sensor history. These heuristics do not guarantee rest or measurement accuracy. Axes follow display rotation; signed right/top edge inclination and total surface slope derived from the normalized vector, face up/down both horizontal when flat. Electronic bubble has 10° full-scale (saturates outside), inclinometer has two graphical axes; missing data never displays a centered bubble or zero measurement. Text values remain accessible, localized EN/RU. No calibration or persistent recording added. Tests added to InstrumentMathTest for flat, inverted, tilted, vertical, rotations and invalid inputs. Source only; no Android build. Verify stationary reference angles, portrait/landscape, missing and stale readings, motion caveat, Back and pause/resume, both entry paths, no extra location request. Next: step counter and stopwatch/timers.

TiltReading standalone JDK 21 harness passed 17/17 checks, including rotations, flat/inverted surfaces, signed angles, slope, normalized components and invalid inputs. Copied compiled source hash matches the repository blob. Source audit confirms 10/10 localized resource keys in EN/RU, both instrument entries and callbacks, and the inset listener accepts View. Added a session timestamp fence and separate last-event timestamp to PhoneTilt so queued events from a closed subscription and out-of-order events cannot repopulate invalid readings. No Android compile/Lint/device test yet. Next implementation: step counter and stopwatch/timers.

## Final target-compass pointer refinement

The user requested the rotating scale itself indicate north and exactly one arrow indicate the target. Removed the fixed forward index from target mode; ordinary compass is unchanged. No new direction calculations, no additional sensors. Verify rotation and target alignment with the sole target pointer, including missing direction and north crossings. Source-only change.
