# ExploreSense Qt Quick — device qualification

This is an experiment, not a release or replacement of the existing
ExploreSense Android application. Do not count a compile or a synthetic
GPU test as a real map acceptance.

## A. Android isolated fixture (first APK)

CI artifact: exploresense-quicktest-arm64-ci. Install only after the
Android build job and final APK audit succeed. The package is
org.exploresense.quickprototype, separate from the existing app. Verify
the checksum in SHA256SUMS.txt. The APK uses a CI debug signing key;
a later build from a different runner may require removing only this
test app, not ExploreSense. It requests no Android permissions and
contains no map engine, map data or user workspace.

Run on Pixel 9a (record OS build, display density, battery saver and
orientation; no personal coordinates needed).

| ID | Action | Pass condition |
|---|---|---|
| A01 | Install and open in airplane mode | Window opens, no permission dialogs or map download |
| A02 | Observe the fixture | Top left red, top right green, bottom left blue, bottom right yellow |
| A03 | Drag the fixture | White marker follows input; the panel is not dragged |
| A04 | Zoom out and in using buttons, then pinch | Marker size changes within the fixture's small bounded range; no freeze |
| A05 | Rotate using button and two-finger gesture | Fixture marker changes horizontally (not actual map rotation); no uncontrolled jump |
| A06 | Type Cyrillic and Latin in both fields | IME opens, edits and caret work; app remains usable |
| A07 | Rotate phone portrait/landscape | Same controls adapt; no clipped controls, scroll panel works |
| A08 | Recreate producer from panel five times | Start count rises; all four colors return correctly; frame count advances |
| A09 | Home for 30 seconds, return, repeat three times | App resumes, correct texture and input return |
| A10 | Screen off/on, return | Correct texture and responsive UI; no black screen or crash |
| A11 | Reopen after removing from recents | App restarts normally; no persisted fixture notes |
| A12 | Compare installed app names/settings | Existing ExploreSense data and configuration unaffected |

If a check fails, record ID, exact actions, status and frame/start counters.
A12 must not include deleting any production data. Optional developer-only
ADB diagnostics (local, no upload):

    adb shell dumpsys meminfo org.exploresense.quickprototype
    adb shell pidof org.exploresense.quickprototype
    adb logcat -d -s Qt QtNative AndroidRuntime

The fixture's CPU/GPU usage cannot be used as a navigation power estimate.
It draws synthetic frames, intentionally uses glFinish, and does not run
Drape's map worker threads. The GPU-copy counter counts actual transfers, not display refreshes.
In the idle-copy build it should stabilize while the fixture is stationary
and increase after input or producer recreation. The polling timer still runs.

## B. Real Drape on Linux (separate gate)

Build opt-in root target per qt/quick_prototype/README.md. Use a complete
local CoMaps-compatible resource directory from the matching revision,
including world/coasts, styles, symbols, fonts and other map resources.
Do not silently use an incomplete/stale resource bundle. Run offline
(e.g. network namespace with no uplink), with isolated scratch settings.

    exploresense_quick_prototype --drape /absolute/path/to/data

Confirm rendered world/coasts, actual map movement, zoom and rotation,
GUI composition and resizing with visible landmarks. Recreate producer,
minimize/restore and close with no hang. Record any crash or error, not
just a screenshot. This adapter is not yet privacy-qualified for networked
use. The desktop compile gate alone does not certify these checks.

## C. Windows and Android actual map (later)

Same shared QML file, real native adapter and matching data. Verify map
pixels and input, DPI, graphics resource recovery, suspend/resume and
IME. Compare performance against existing Android Drape with identical
map, viewport, zoom, screen brightness and offline state. Measure stable
idle and moving-map CPU, RSS/PSS, frame pacing, thermal status and energy
over repeated controlled trials. Document raw measurements, not estimates.

Migration requires successful B and C plus feature parity, portable
Platform/Sensor integration, license/privacy/deployment qualification.
