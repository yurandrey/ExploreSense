# V0.1 checkpoint and acceptance

Do not start a build after each change. The next manual Android Check on v0.0-baseline should be arm64-test, at the V0.1 integrated checkpoint. It assembles the ARM64 WebBeta APK and runs targeted JVM tests in the same Gradle invocation. Android Lint remains a separate job. The test job artifacts contain XML results. If a test fails, fix the failure before acceptance; do not mark a feature verified from source inspection alone.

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

## Integrated checkpoint: source checks and remaining validation

- Implemented all seven appearance choices, including red night and light/dark high contrast; the new choices retain the existing light/dark base map styles. Tested source wiring, not GPU rendering.
- Compared the 21 commits after the last successfully built checkpoint (289ecdfaf61271b53ad223576d25c7ae36b7534c) through d64faee540ac414489f91083114cb532f17aceaf: 83 changed files. Checked references for 67 newly added es_* strings in both English and Russian; all found without duplicate additions. Checked the three new es_* resource IDs, all declared. This is a targeted source audit, not a successful lint/build.
- The workflow is manual only. Select arm64-test. It includes the five targeted test classes (coordinate conversion, network policy, QR encoding, QR input validation, and appearance selection). The NDK Vulkan pack generation is integrated in preBuild; neither the generator nor these Gradle tasks have been executed here.
- Candidate is ready for its first integrated test build, not a release. Dependency resolution, compilation, JNI, actual GPU rendering, phone tests, and comprehensive network/privacy verification are outstanding. In red/contrast modes an unsupported scene framebuffer may fall back to ordinary map colors; direct secondary windows and system UI may remain unfiltered. Assess these cases before accepting the themes.
- Keep the installed Test app and its maps/bookmarks for the upgrade test. Do not clear application data merely to test fresh launch; use a separate Android profile or export data first. If a build fails, retain the first error from the failing job; if a phone crash occurs, copy its local report. Avoid starting another build until the failures are understood and grouped fixes are ready.

No full Android build has been started for these changes. Phone and traffic inspection must not be reported as passed until actually performed.

Test all seven appearance choices, including both contrast bases, switching between them and normal modes, persistence after restart, route following and QR export. The new dark contrast mode must not change the ordinary dark palette.

## First integrated build (run 51417821675)

Both Android Lint and ARM64 WebBeta stopped on the same Java compiler error at MapButtonsController.java:229: core_my_position belongs to the SDK resource namespace, not the app namespace. Corrected the reference to app.organicmaps.sdk.R.string.core_my_position (verified the declaration in sdk/src/main/res/values/strings.xml). No other compiler error appeared in either job log. Vulkan shader generation completed, but APK and unit-test artifacts were not produced. Retry with a new manual run on the updated branch; rerunning the failed attempt would use the old commit. No successful rebuild or phone test yet.

## First phone-test follow-up

The ARM64 build 51425935261 succeeded, including lint and targeted unit tests. Phone testing confirmed startup, preserved data, icon, coordinates and QR export/import, ordinary themes and basic screen policy. User reported intermittently stale/missing GNSS fixes, blank map after theme changes, weak light contrast, difficulty locating panel field selection and touch lock, and requested UI simplification. Fixed the inherited inconsistent provider decision time units, released stale provider preference and added throttled recovery for a stalled established subscription, with a fresh cached fix from the currently authorized native provider. Removed theme-change surface callback suppression and redundant forced Activity recreation. These changes are hypotheses/fixes from source inspection, not confirmed root causes of all observed failures. Restricted modes remain GNSS-only; no silent network-based location enabling. No new Android build yet.

## Second phone-test follow-up

User screenshots show the old light contrast transfer clips bright map details. Previous contrast pivot correction is retained pending phone testing. Removed automatic phone and Android Auto themes, migrating prior automatic modes to the last applied/fixed appearance. Volume keys now have independent on/off and multiplicative factor selection (1.10–3.00, default 1.50); crosshair is optional outside ruler/point-selection workflows. Moved phone map attribution to the startup screen, with a five-second visible interval or explicit Continue, plus licence link in About. Car display retains its native attribution. Source: https://osmfoundation.org/wiki/Licence/Attribution_Guidelines (interactive maps). No automatic build.

QR map-center creation now explicitly enters the point chooser: move/zoom the map under the temporarily visible crosshair, confirm with the existing check button, or cancel. Restores the crosshair preference on exit; ruler visibility updates when the router changes, even before a route is built. Added a unit test for migration of old automatic themes to fixed themes. Test execution is pending the next manual workflow run.

## Follow-up before second integrated build

Phone user confirms car/pedestrian/bicycle routing, ruler and isolines work on run 51425935261. GNSS remains pending indefinitely; voice guidance unverified. No need to repeat these checks on the old APK. Restore original transient map attribution and remove the five-second splash delay/Continue button. Keep ODbL link in About. In GPS-only network modes require fine permission before native GPS registration; guard stale provider callbacks and report counts of received/accepted fixes in GNSS diagnostics, without logging raw coordinates. Do not equate these changes with a confirmed hardware fix. Next manual arm64-test build should exercise GNSS with A-GPS on, downloads-only, open sky; copy diagnostics if no fixes arrive, then compare full and offline modes. Recheck all changed UI and theme behavior, including crosshair, QR chooser, volume zoom and the absence of startup delay. No further build on the old commit.

## Native coverage follow-up

Organic Maps master (7af3aab267f6d413d1dcad3e5ee9209c3adcbe0a) injects synthetic region geometries into the tile pipeline, using registered country names and precomputed triangles. The ExploreSense Android overlay lagged because it polled viewport state every 150 ms. Replaced it with a tile-reader callback following the same native rendering principle, but tessellating CoMaps' existing region outlines with bundled libtess2 rather than importing Organic Maps' binary triangle pack or classifier/style identifiers. Cached region triangulation, clipped per tile; overview z1–9, translucent green fill, no separate Java overlay or polling. Setting invalidates tiles; download/delete uses existing storage-driven invalidation. Verify tile seams, zoom threshold, rotation, pan and memory on device. Native compilation and actual rendering remain untested.

## Build 51450825326 phone feedback and next candidate

The build passed Android Lint and targeted JVM tests. User confirms data panel, lock/unlock by long press and Back, full-access and network-disabled positioning, download warning, contour notice, simplified About and no startup delay. Interface settings crashed reproducibly on a bare percent in ListPreference's formatted summary; replaced with SimpleSummaryProvider. Speedometer max age increased to 30 seconds. Downloads-only positioning delivered 0/0 updates with no GNSS satellite status; added explicit combined positioning consent, GNSS subscription status and per-session native callbacks. No silent network provider in strict offline. Added a unit test for separation from the HTTP policy. Coverage is now a dedicated native render layer using the exact same scene modelView as the map, with cached triangles; it no longer has the old Java border stroke. Validate visibility and tile seams, not just drag latency. Outstanding: new native compilation, interface page and blocked appearance/zoom/crosshair tests, GNSS in restricted modes, map-menu lock, speed hold, coverage switch and voice guidance. Existing successful unchanged features need not be retested.

## Configurable location cadence

Added Settings > Privacy > Location update interval, choices 500, 1000, 2000, 5000 and 10000 ms (default 1000 ms). Applies to location requests in navigation and track recording, persists across launches, and re-registers an active provider only; route simulation and manually disabled location are left alone. Requested frequency is a hint, not a guarantee of GNSS hardware throughput. Diagnostics show the requested period and actual time between the last two accepted fixes using the monotonic timestamps. The UI refreshes independently. Provider selection timeout scales with the requested interval, and the 30 s loss-of-data threshold remains. Google Fused async registration is fenced by per-session callbacks and full-mode checks. JVM tests cover supported values, fallback and longer provider timeouts. Test on a phone at 0.5, 1 and 10 seconds, without resetting any previously successful unrelated tests.

## CI retry after dependency outage

Run 51462092547 failed before compilation in both jobs because Codeberg returned HTTP 504 for comaps/jndcrash or its nested ndcrash repository. Retain the same pinned dependency revisions. Both checkout steps now retry up to four times with bounded parallelism (8 jobs) and exponential backoff; request a fresh ARM64 checkpoint via the build marker. No application source changes in this retry. Compilation and test results are still pending.

## Build 51573695973 phone feedback

All appearance, scaling/volume zoom, touch lock, crosshair, QR and speed hold checks passed. GPS-only modes still return no callbacks on this device (gps registered, GNSS status registration true, GNSS started false); combined location works but the observed cadence is ~10 s. Location interval ListPreference was blocked by the dialog message replacing its choice list; removed the message. Raw GPS now uses the named platform LocationManager requestLocationUpdates overload with zero distance threshold and selected time interval. No automatic enabling of fused in offline mode. Moved the location button to the regular map bottom row in all regular layout variants, retained routing-specific controls and long-press lock. Native coverage is not visible on phone and needs further correction. New fixes are not built or phone-tested.

Native coverage follow-up: return to the same Storage::GetLocalMaps leaf IDs used by the working Android overlay, taking the inventory snapshot on the GUI thread (never access Storage on a tile worker). Refresh snapshot when registering/downloading, remove deleted regions before invalidation, keep native tile transforms. Explicitly enable blending and increase alpha for visible fill. Added local anonymous diagnostic counters for installed regions, matching tiles, triangulation, queued shapes, uploaded render buckets and last rendered groups/zoom, accessible from map appearance settings. These are source-level corrections and diagnostic measures; the actual cause of the invisible layer is not yet demonstrated on the phone.

## Deferred satellite reception and source diagnostics

User tested GPSTest for ten minutes and obtained no usable GNSS solution; multiple devices/receivers currently exhibit the problem. Physical satellite-reception validation is deferred rather than blocking V0.1. Combined and assisted positioning remain allowed. Added optional position-source field in the map data panel and per-provider received/accepted counts, intervals, accuracy and age in the existing diagnostics. Fused fixes are explicitly not classified as satellite fixes. Raw coordinates are not stored by the diagnostic counters. New fields require UI/device validation when possible; no hardware fix claimed.

## Local storage maintenance

Added explicit cache cleanup scheduled for next cold launch before native core initialization; confined to Android cache directory and does not traverse symlinks. Existing private settings/crash reports and map/bookmark/track files outside cache are preserved. Existing bookmark backup is restricted to the system external-storage document provider (local phone/SD), even on previously configured destinations; retention only runs after a successful backup and only matches backup folder names. Full versioned data export and validated restore are not implemented yet. Removed notification of disabled exported navigation provider. All require compilation/device verification; GPS reception checks deferred.

Optional one-shot vibration near a maneuver is default-off, gated by fresh accuracy <=50 m and unique route/step, with a speed-dependent 40–180 m lead. Kept local speed-camera beep. No reliance on a network or speech engine. It requires real navigation validation later; not a substitute for the visual instruction.

External sensor foundation added: transport-neutral NMEA parsing and framing, typed scalar sample model and JVM tests. Bluetooth/USB/LAN connection managers and external-fix integration are not implemented yet; they belong to the subsequent external-device workstream. No satellite hardware tests are required for these parser tests.

## Navigation feedback decision

User rejected vibration guidance after its initial implementation. Removed the preference, implementation, stored preference on upgrade and explicit app manifest vibration permission. Visual navigation retained; the pre-existing local speed-camera warning sound is unchanged. Android notification settings remain system-controlled.

## Portable archive acceptance

Manual local ZIP export/import added; saved nonempty bookmark/track categories and supported settings only. Existing data are not deleted, repeated import can duplicate categories, settings apply on next cold launch; semantic KML import is not all-or-nothing. Check settings-only export, export with several categories/tracks, import on a clean test profile, import into an existing profile, cancellation, malformed ZIP and offline operation. Added JVM tests for bounded nested archive normalization, traversal/empty path rejection, foreign payload and CRC mismatch, registered in the app WebBeta CI task. Periodic backup now deletes its temporary native export after processing and declines export during async bookmark loading. Build and tests not run yet.

## Startup regression fix (24 Dec 2026)

ARM64 checkpoint 1513cee compiled and passed JVM tests but aborted on the user's device in Thread-11: Storage::IsNodeDownloaded <- Framework::RefreshDownloadedAreaIds <- RegisterAllMaps <- LoadMapsAsync. Storage::IsNodeDownloaded uses CHECK_THREAD_CHECKER; the new coverage refresh violated that contract. Refresh now runs in the GUI completion of asynchronous registration, or synchronously only on the storage owner thread. Renderer creation and the visibility toggle no longer read storage; they consume the mutex-protected coverage snapshot maintained at registration/download/delete. Invalidate the map after publishing the startup snapshot. A defensive owner-thread guard prevents this optional overlay from triggering the same abort on accidental off-thread calls. No thread-check removal, map deletion, or user-data reset. Verify cold launch with downloaded maps and with no regional maps, then coverage toggle, theme/renderer recreation and download/delete. Actual device regression test still pending.

## Hotfix phone acceptance and viewport persistence

User confirmed successful cold launch, preservation of maps/data, forced-stop restart, visible downloaded-region overlay, smooth pan/rotation/zoom, visibility switch, theme switching and coverage refresh after download/delete on 2bbb975. Mark those checks passed. New regression: a restart opens the whole world instead of the previous view. Exact failing lifecycle path is not yet demonstrated; the existing save depended on the process background callback and restore rejected any bounding rectangle outside the world. Added Android map-level save before pause/stop/detach and a 2 s checkpoint while resumed, with unchanged serialized values skipped. Native code does not save before a rendered viewport exists or during active routing, validates finite center/angle/size, accepts a world-edge/rotated viewport whose center lies inside the world, and preserves rotation in the model view even if the bounding rectangle is unchanged. No new location collection, no network behavior, no coverage change. Test cold restart after moving/zooming, after rotation, after background/force stop and at overview/detail zoom. Build and phone test pending.

## Device checklist after startup hotfix

User confirmed successful launch, preserved maps/settings/bookmarks/tracks, new map download, offline maps, network monitor counters/reset/copy, removal of network mode/A-GPS toggles and OSM profile/edit/reviews, speech/vibration/Android Auto settings, visual routing, lower position button and touch lock, fused positioning, all five GPS interval options and persistence, source label and per-provider diagnostics, all eight coverage checks, and opening external device settings/requesting Bluetooth permission/listing paired devices. No hardware available for SPP connection; GNSS radio validation and map update remain deferred. Backup and cache were not found in the UI (existing root translated as "Хранилище данных"); untested, not marked failed. User requests clickable data panel (map currently receives its taps). Made panel a clickable, focusable view invoking existing field-selection dialog; no map interaction should be dispatched through its bounds, and touch lock remains respected. Needs phone verification.

## Settings discoverability reorganization

The previously combined Data Management page was labeled 'Хранилище данных' in Russian; backups and cache were not discoverable during testing. Split into explicit top-level 'Карты и хранилище' (map path, auto download, cache) and 'Резервное копирование и восстановление' (ZIP, JSON, periodic KMZ). Positioning gets its own screen (interval and Google provider, where available), separate from network diagnostics/history. Reordered root pages and grouped appearance/controls/panel settings; removed outdated descriptions referring to voice instructions and night-only themes. Existing preference keys and callback implementations preserved; no reset, new permission or network policy change. Russian and English titles; other languages fall back to English for new resources. Recheck all moved preferences and back navigation after build. Mobile-data setting retained under screen/power for now, with existing semantics; deeper cleanup of legacy policy/settings deferred.

## Touch lock interaction revision

No persistent shield/button. Keep the existing long-press position button to lock. Activity intercepts new touch streams while locked, checks the visible bounds of the real position button, and unlocks after a continuous single-finger 2000 ms hold. Short taps or touches elsewhere show a rate-limited transient hint. Moving outside the button, adding a finger or cancellation aborts the hold; the unlocking gesture is swallowed through release. Original lock long press cannot unlock itself. Existing Back and activity-pause escape behavior retained; physical volume-key zoom unchanged. Four JVM gesture tests registered in CI; actual touch dispatch/geometry and lifecycle need phone verification.

## Phone acceptance of checkpoint 10b6c7b

User confirmed map center/zoom/rotation persistence including force stop; all nine touch-lock checks; all four panel checks; all four settings checks; cache cleanup and retained data; ordinary KMZ backup. JSON/ZIP exports reportedly produce zero-byte files with a local-storage warning despite selecting local storage; treat export/import acceptance as unresolved even though individual checklist entries were marked OK. Physical external devices and GNSS are still deferred. Touch unlock threshold changed to 1000 ms, boundary tests adjusted, transient locked/unlocked messages added only on actual user state changes, lifecycle unlock remains silent. Clarified deferred settings restore and temporary cache descriptions. No build yet.

## Backup destination and empty-file regression

The previous provider allowlist accepted only Android ExternalStorageDocuments; the system DownloadsDocuments provider is also a local SAF destination. Accept these two exact authorities, not arbitrary content providers. Folder backups check for a tree ID; Downloads folder label does not interpret opaque download IDs as volume paths. Stage and validate JSON/ZIP before opening ACTION_CREATE_DOCUMENT, then write on the storage worker, close and read back with SHA-256 and exact length checks. A successful export is reported only after readback. Periodic KMZ uses the same verified writer. No deletion of a selected destination on failure (it might be an existing file); a failed destination may still be empty or partial, explicitly warn. Cancel deletes the staged private file; restore a prepared file reference across activity recreation. The exact URI returned by the user's phone and reason for zero-length outputs are not yet observed; this addresses identified source-level failure paths. Recheck both document providers and actual file contents on device.
