# ExploreSense V0.2 — pre-build acceptance checklist

Baseline accepted V0.1: f0ce3da593be667c24f900c931ab89fd92cb9ffe.
Status: source review only. No V0.2 Android build or device acceptance yet.
Avoid repeating unrelated V0.1 checks unless a changed component affects them.

## Startup and navigation UI
- Install over V0.1, preserve maps, bookmarks, tracks, settings and map viewport.
- Check normal map in portrait and landscape, compact and wide screens with and without optional shortcut. Instruments and weather buttons, search, bookmarks, menu, position button, route planning and visual navigation.
- Weather entry reports development state; no fabricated forecast or network request.
- Quick access contains scan QR, not QR generation, GNSS diagnostics or panel controls. Point-card QR and panel tap-to-configure remain usable.
- Debug master defaults off; optional diagnostics and debug zoom field hidden when off; selected zoom field returns when reenabled. Local network diagnostics remains visible.

## Coverage
- Inclusive max draw zoom defaults to 9, adjustable 1–17; compare with debug zoom.
- Change threshold with map open; check no coverage above it; persists through restart and portable settings archive v2.
- Import older v1 settings archive, preserving existing threshold.
- Slow and rapid pinch/volume zoom through adjacent scales, reverse direction mid-load, pan and rotate while loading. Check neither double-darkening nor blank frame on ordinary zoom transition.
- Empty region, initial load, layer toggling, theme switch and background/foreground recreation.
- Download/delete a region; no retained obsolete coverage. Labels, map geometry and other layers remain correct.
- Fix does not promise atomic same-zoom refresh or complete previously offscreen tiles.

## Instruments and panel
- Positioning > Live instruments: magnetic and true headings, pressure, ISA altitude, manual altitude, automatic altitude, vertical speed, temperature, humidity and light.
- Rotate phone by 90/180 degrees in portrait/landscape; compare magnetic compass with a reference, correct true/magnetic label, no false heading if unavailable.
- Graphical compass and variometer, missing and stationary values, ascent and descent, scale expansion.
- Manual QNH and known-altitude calibration, invalid inputs, date/reference persistence, reset.
- Calibration must not jump vertical speed; absence of sensor shows dash.
- Select new map panel fields, change selections, hide/show panel, lock touches, background/resume. No orphan subscriptions or frozen graphs.
- Target compass from point/bookmark: waiting state without fix, correct true bearing and distance when available, arrow withheld within horizontal uncertainty.
- Automatic correction remains experimental: direct GPS with reported vertical uncertainty and Android 14+ local MSL conversion. Test provisional/held/expiry behavior when GNSS reception becomes available. Do not equate reported uncertainty with achieved ±20 m.

## Diagnostics
- Enable debug, list available Android sensor instances and position sources, open individual pages and return.
- Sensor: metadata, raw channels, real sample count/interval/age, rolling graph, missing/trigger/permission cases.
- Position: observed source fix and status; explicit independent Android provider test starts/stops, releases on exit, does not directly inject diagnostic callbacks into navigation.
- Satellite: sky plot, C/N0, constellation/SVID, frequency if present, E/A/U, TTFF.
- Raw GNSS: NMEA, checksum-validated GSA DOP, raw signal fields; stop callbacks on exit. Unsupported values remain absent.
- Diagnostics remain in RAM only; no file history or network requests by diagnostic layer. Explicit network-provider test may use Android system positioning.
- Physical satellite and external device tests deferred until reception/equipment available. No Google-specific independent Fused test.

## Build gate
Run existing Android Lint, ARM64 WebBeta compilation and configured JVM tests on next explicitly requested checkpoint. InstrumentMathTest covers measurement validation, heading, target bearing, pressure calibration, vertical speed, automatic reference and NMEA parsing. Source-level resource/handler checks are not a substitute for compilation or execution. Do not create CI build-request marker until authorized.

Weather downloader/layers remain later data-stage work; external-sensor API design deferred until before V0.8. No new network clients or external adapters in V0.2.

User interface scale setting removed: old values ignored, old backup formats remain readable; volume-key zoom and touch lock remain independent. Check the direct instruments activity and Back, rotation, and return to map. Check compact-row touch targets.

## First device test, b17410c
User confirmed startup, data/viewport preservation, quick-access/debug changes, all coverage tests including flicker, and all panel fields. Portrait row clipped at edges, live instruments and diagnostic graphs crash at binding. The legacy sensor inventory dialog opens normally. Correct chart root-ID collision by nesting the identified FrameLayout and explicitly setting both preference layouts; guard missing child. Replace capped portrait row with full-width centered horizontal LinearLayout and fit measured available width. Landscape passed; preserve its layout. Add source-level UI resource regression checks to lint workflow. Remaining device tests: instruments, diagnostics and backup threshold. GNSS hardware tests still deferred. No change to coverage rendering.

## Final device acceptance — 2026-12-25
Tested APK: de153434e7fc00f85fe7965fa5dd8bf0bb4384f2, ARM64 WebBeta, run 51805085626, artifact 17856774513. User reports 24/24 final checklist items OK: bottom row 4/4, instruments 9/9, diagnostics 8/8, backup 3/3. Earlier accepted coverage (including zoom flicker), map panel, debug/quick access, startup/data/viewport preservation remain accepted. V0.2 functional stage accepted by user, with nonblocking refinements deferred to V0.3. Physical GNSS/raw signal reception, automatic altitude accuracy target ±20 m, and external hardware remain unverified. CI compilation, configured unit tests and UI source regression check passed on tested APK; Lint flagged two long logging tags. Fixed in 200b60b829945aab56a3bc146d07b5c292fe03de, not rebuilt. Do not claim a green CI result for the final source revision. No separate rebuild requested.

Deferred to V0.3: smoothly animate compass between readings using shortest circular path; match target-compass graphical style to the ordinary compass while retaining target arrow and distance; add concise localized sensor-purpose explanations to each diagnostic page, with neutral fallback for unknown vendor sensors. See EXPLORESENSE_V0.3_PLAN.md.
