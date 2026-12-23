# V0.1 checkpoint and acceptance

Do not start a build after each change. The next manual Android Check on v0.0-baseline should be arm64-test, only when the outstanding appearance modes are ready and preflight is complete. It assembles the ARM64 WebBeta APK and runs targeted JVM tests in the same Gradle invocation. Android Lint remains a separate job. The test job artifacts contain XML results. If a test fails, fix the failure before acceptance; do not mark a feature verified from source inspection alone.

## Phone checklist (Pixel 9a, test APK)

| Area | Acceptance test |
|---|---|
| Installation | Upgrade existing Test APK without losing bookmarks or maps. Separately test a fresh installation; record first-launch crash if any. |
| Launcher | Fixed cream background, no visually excessive bottom gap, readable at standard launcher masks. |
| Baseline | Offline map rendering, search, walking/cycling/car route, bookmarks, map download, location, Android Back; compare against last successful build. |
| Crash handling | On a controlled test failure, local report opens and copies to clipboard; restart clears pending report; no mail or upload action. |
| Network policy | In strict offline mode, normal map use works with stored maps; new/retry downloads blocked. Downloads mode permits map data only. Full mode permits explicit OSM functions. Change policy during a download, check cancellation and resumption. Inspect actual traffic including startup and idle. |
| A-GPS | Independent toggle in all three modes; GPS works with network absent or assistance disabled. OS-level assistance is not controlled by app setting. |
| Coordinates | DD/DDM/DMS/UTM/MGRS/OLC, approximate SK-42 and Gauss-Kruger; correct formatting, one-tap copy and persistence. Boundary cases and invalid formats show unavailable. |
| QR export | Separate point-card QR button visible without expanding card, includes bookmark, POI, arbitrary point, and fresh current position; hidden for tracks. Compare coordinates after scanning with another device. Main QR menu offers scan/current point/map centre. |
| QR import | Camera allow/deny and rotation, image selection without camera permission, read valid point and confirm, reject non-location QR, cancel, background/foreground transitions. Verify nothing is sent and camera closes. |
| Glove | Larger controls in portrait and landscape, physical volume zoom on map only, no hidden ordinary controls; touch lock and hold/Back unlock. |
| Screen | With keep-screen-on enabled, wait longer than OS timeout in map and dialogs/settings. Disabled respects timeout even navigating. Manual power button still locks. |
| Panel | Toggle from map menu and settings, select fields, verify units, missing/zero values, stale fixes, no extra location requests. |
| Speedometer | Verify real speed, zero, no fix, stale fix, permission handling, uncertainty and imperial units. |
| Privacy | New profile search history off, explicit enable/disable, disable clears. Check cloud backup exclusions and local diagnostic handling. |
| Themes | Light/dark/automatic unchanged; red night and both light/dark contrast modes to be verified, including map symbols, dynamic position, routing, UI and transitions. |

## Outstanding before requesting a build

- Implement red night and high contrast appearance, retaining existing themes and map styles.
- Complete targeted source audit for Android integration, native/JNI and resources. Verify dependency compatibility and network behavior; runtime tests necessarily follow build.
- Confirm new GitHub workflow invokes the intended JVM test tasks; the targeted test selection has not been run yet.

No full Android build has been started for these changes. Phone and traffic inspection must not be reported as passed until actually performed.

Test all seven appearance choices, including both contrast bases, switching between them and normal modes, persistence after restart, route following and QR export. The new dark contrast mode must not change the ordinary dark palette.
