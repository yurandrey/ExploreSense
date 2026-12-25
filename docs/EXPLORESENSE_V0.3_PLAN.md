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
