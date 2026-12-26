# ExploreSense V0.4 — inherited track subsystem audit (initial)

Inspected at source `f2cad90e797a77f30ec49e8693f3e451476d7e6d`. No recorder implementation change yet.

| Existing component | Observed capability and reuse |
| --- | --- |
| MwmActivity recording actions and TrackRecordingService | Explicit foreground recording, existing location service notification and stop/save/discard controls; reuse this service, no parallel recorder or background service. Current service requires precise permission, START_NOT_STICKY, starts native recorder before foreground promotion; failures and revocation need hardening. |
| TrackRecorder.java / TrackRecorder.cpp / Framework::StartTrackRecording, StopTrackRecording, SaveTrackRecordingWithName | Existing JNI/native lifecycle, rendering and bookmark manager save. Preserve one pipeline; add settings and pause separately. |
| GpsTracker / GpsTrack / GpsTrackStorage / GpsTrackCollection | Existing local file-backed GPS data, timestamps, points, statistics, elevation. Enabling after disabled clears track; therefore pause must NOT toggle enabled or discard data. Need inspect actual asynchronous storage/filter reset/flush and recovery semantics before implementing. |
| GpsTrackFilter | Inherited 250 m default horizontal accuracy setting, fixed 10 m spacing, rejection of missing speed/predictor, direction/acceleration/overlapping-accuracy gates, first two points update history without output, duplicate uses return instead of continue (drops later batch), older timestamps modify history. It is not a configurable sampling policy. Debug logs include coordinates; remove location details from recording logs. Replace or refactor filter with explicit sampling policy and tested fix validation; do not silently retain 10 m minimum for time mode. |
| TrackStatistics / existing ChartController and ElevationProfileViewRenderer | Length, duration, ascent/descent, min/max elevation; original graph and marker interactions already reused in V0.3. Extend with moving-time/speed and sensor series, not a second elevation renderer. |

## Next design/implementation order
1. Inspect GpsTrack worker, JNI GPS ingress, BookmarkManager::SaveTrackRecording, KML geometry/timestamps and existing tests. Determine exact persistence/flush guarantees.
2. Implement unit-tested time/distance sampling policy at native accepted-point stage, with validation and reset on session boundaries, no hidden extra decimation. Preserve existing behavior for imported tracks. Define pause/resume state without clearing; decide explicit recovery rather than silently restarting collection after process death. Fix service failure handling and coordinate logging.
3. Add configuration and recording controls to existing UI/service. Use monotonic timing for intervals where available and wall time only for portable timestamps. Do not fabricate unavailable speed or altitude.
4. Design sensor series storage linked to portable saved-track identity, preserving import/export/backup; avoid duplicate position tracks. Reuse shared measurement sources and original chart. Audit altitude calibrations before fusion.

No external sensor subsystem or terrain DEM implementation here. This is initial audit only, not a completed V0.4.2 implementation.

## Sampling policy (source)

Implemented standalone TrackSamplingPolicy with four explicit criteria TIME, DISTANCE, EITHER, BOTH; default 5 s / 10 m / 30 m horizontal accuracy. Distance is spherical displacement from last recorded position, not cumulative path. First valid fix admitted, no speed requirement, time mode records stationary fixes. Reject mock, missing/zero/excessive accuracy, invalid coordinates, stale/future and non-increasing monotonic fixes; UTC ordering checked separately. Maximum fix age 15 s, fixes before explicit session start rejected. Time interval range 1–3600 s, distance 1–10000 m, accuracy 1–250 m. Tests registered for future CI. Integration next; no recorder behavior change in this commit alone.

## Native storage integration

The existing binary record format has a spare source value: EAndroidTrackSample appended to enum, only for local preselected Android recorder fixes. Legacy records retain original source and legacy replay; selected samples bypass legacy 10m/speed/direction filters during live processing and replay. No new storage format. Removed coordinate debug log from legacy filter, fixed duplicate-batch early return and older-timestamp history mutation, reset filter on clear. Native worker now initializes collection without map callback, flush barrier before save/empty/clear/stop, last recorded UTC exposed internally. New native test for selected stationary/no-speed samples and restore with no renderer. No native test execution yet; stream flush is not fsync and storage write failure handling still requires attention.

## Android ingress and service

Android LocationHelper sends normal navigation fix to LocationState unchanged, then offers it to TrackRecorder; only a foreground-service-armed sampling session can feed the dedicated nativeRecordSample JNI. Old LocationState JNI no longer feeds raw points into the tracker. Native source tag is local to recording and preserves actual speed/bearing zero, missing speed/bearing=-1, missing altitude sentinel and actual vertical accuracy when available. Altitude sentinel handling in statistics/profile is a required follow-up before build. Settings are a single validated native Config string; current session snapshots them at start. Restored sessions establish UTC lower bound from native flushed last sample, monotonic interval starts anew; original automatic recovery behavior still present pending explicit recovery/pause UI. Foreground promotion failure stops service rather than continuing hidden recording; no new service. Recording configuration UI and settings archive pending.

## Missing altitude handling

New recorder distinguishes real zero and missing altitude (native geometry invalid sentinel). TrackStatistics ignores missing heights for extrema and adjacent altitude deltas, preserving length/time. No climb/descent is invented across gaps. Inherited continuous live elevation graph is suppressed when any missing altitude is present; saved Track::HasAltitudes already rejects partial profiles. A gap-aware graph is deferred to analysis. Existing default-zero altitude convention for imported tracks is unchanged. Regression test added. Native storage and KML round-trip with missing heights remain unverified.

## Recording settings UI and archive

Before starting a new recording via existing button/menu, user chooses four modes and numeric thresholds, with irrelevant fields disabled and explicit validation. Existing configured values are retained. The session snapshots settings; the general location provider cadence remains independent. SettingsArchive v3 adds validated trackSampling; v1/v2 accepted without changing local sampling setting. Explicit discard stops native recording and clears its file; an early status tap with fewer than two points now offers continue/discard rather than silently stopping. No pause/segment handling or explicit recovery redesign yet. Tests registered for settings round trip and UTC boundary. No APK trigger.

## Explicit interrupted-session recovery, test checkpoint

No automatic recording restart after process death or unexpected foreground service shutdown. Native unfinished flag/file retained; Android sampling is armed only by a successful foreground service start. Recovery dialog offers save/discard/cancel, not resume yet (no connecting false segment). Explicit save/discard stop and clear as appropriate. Recovery UI state uses process-local active/starting flag; paused indicator and segment-aware resume still pending. Native start/clear skips replaying old file when it is being deliberately cleared. New archive v3 validation test; native map_tests added to existing checkpoint CI job with targeted gps track/storage/statistics/elevation filters. Actual standalone OpenJDK 21 check: copied source/test byte-identical to GitHub blob d703925b14574bf06109a1a9dd3ff2327872a3f1 and 794b7df9c95190d5cbb8a0fbd66c5001b3da0ca4, compiled with javac and local minimal JUnit-compatible assertion/annotation harness, executed 8/8 methods, 42 assertions passed plus expected exceptions. This is not Gradle/JUnit Android integration or native execution. Full build remains pending.

## Segment-aware native recording

Appended EAndroidTrackSegmentStart to the existing one-byte source enum (no binary format change). Segment starts bypass legacy filtering and reset the edge contribution in live statistics and elevation distance, without resetting total extrema. Save geometry uses separate native KML lines and corresponding timestamps. Segments with one point remain in unfinished storage/live stats but cannot form a portable track line: KML/GPX parsers discard them; save omits them explicitly, and all-singleton sessions cannot be saved as a track. UI warning and live renderer changes follow. Added native replay/geometry/stats regression including separated segments and singleton-only session; not run.

## Live renderer

Native recording renderer receives segment-start flag. Replaced its single continuous spline with clipped per-edge dotted rendering: spacing maintained within each segment, no interpolation across pause/recovery, stationary duplicate samples no longer collapse a spline's point-index mapping. Missing speed uses unknown-distance color rather than assumed walking speed. Off-screen edges clipped before interpolation. Renderer compile/visual/performance tests pending.

## Pause/resume and recovery UI

Explicit pause stops sampling, flushes native points, stops existing location foreground service, retains native unfinished flag/file and map status control. Background application location guard now uses active/starting session, not unfinished native flag. Resume starts a fresh monotonic policy seeded with last UTC, first accepted fix tagged as segment start. In-process resume retains session settings; after process death the saved Config is reused. Generation token guards stale service starts/destroys; foreground promotion precedes native start, so rejected service starts do not clear old storage. Recovery permits explicit resume/save/discard; no automatic collection. Save warns singletons cannot be exported as track lines; discard separately confirmed. All-singleton or empty session cannot be saved as line. Device/service lifecycle and layout still need validation.

## Recording storage errors

Native storage no longer truncates unreadable or unknown-version files during open. Reset uses existing safe temp-file+rename helper instead of truncating an existing file in place. Sticky storage error stops later appends/ingress; samples already queued remain available in memory, and failed reset does not clear the collection. Native start refuses failed clear. Recovery of decoded blocks retained on read failure. Added tests for unknown header preservation and inaccessible path. UI exposure and checked bookmark save follow. This is not fsync/power-loss durability; corrupted-header file cannot yet be cleared through normal open/reset, deliberately preserved rather than silently overwritten.

## Checked final save and error UI

Native storage-error latch exposed through JNI. Service stops on detected failure, no new samples accepted; UI blocks resume on storage failure, offers best-effort save of retained memory or explicit discard. Failed discard leaves pending state and reports error. BookmarkManager now checks category write using the same ordered file task queue (GUI waits for result; potential latency on slow storage, needs device testing), raw track cleared only after reported success. Failure rolls back new in-memory track and retains pending recording; not a cross-file atomic transaction, crash between successful category write and raw cleanup can still leave duplicate recovery. Unknown-version/corrupt-header files are preserved, normal discard cannot open them; explicit repair workflow deferred. No fsync claim. Full native/Android builds and fault injection pending.

Explicit confirmed discard can now atomically replace an unreadable header; ordinary start/recovery still refuses to overwrite it. During checked save, bookmark autosave notifications are suspended until success or rollback, avoiding an unchecked earlier write of the newly created track. Ordered file queue verification remains synchronous on GUI, not yet latency-tested.

## Export and suspended-state polish

GPX writer scans all points for altitude availability and emits <ele> only for individually known heights, preserving known zero in partial profiles and avoiding invalid sentinel as altitude. Legacy all-zero-only tracks remain treated as default/no altitude in GPX; KML already emits missing coordinate height without a third component. Added registered map test round-tripping 2 segments, timestamp arrays, known zero and missing altitude through real KML and GPX serializers. UI uses pause glyph for suspended pending session and exposes confirmed discard after an unsuccessful new start. Tests registered, not executed.

## Focused verification and remaining limitations

Local OpenJDK/GCC test compiled byte-identical GitHub blobs TrackRecorder.java `4d6e1ceb88be4f116af80db641f96e4ddd15aab4` and TrackSamplingPolicy.java `d703925b14574bf06109a1a9dd3ff2327872a3f1` against minimal Android/Config stubs and a JNI counter/health stub. Actual 28/28 assertions passed: idle/start gate, pause, segment-start flag, retained policy, stale generation, UTC boundary, interrupted stop/recovery, storage-failure gate, new session. 7 accepted points, 4 segment starts. No actual Android service or native storage exercised by this harness. Static check 20/20 localized keys, 9/9 Java/JNI method names, generation/foreground/segment/render/atomic reset/checked save/GPX wiring. Native regressions registered (segment replay and gap stats, I/O failure memory retention, KML/GPX round trip, header preservation/confirmed reset), not executed. No APK, no native build or Lint. Native reset now avoids redundant second replacement after explicit unreadable-header reset; live renderer clears cached handles when all points removed. Duration within each segment still uses existing UTC timestamps (can be affected by forward wall-clock change); monotonic elapsed metadata, durable session identity/exactly-once recovery, fsync, and all-zero altitude semantics remain follow-up. Next sensor-series design and implementation after auditing existing shared measurements and track identity, then charts/stats; include full native/Android/device checks at consolidated checkpoint.

## Explicit rest stops (native core)

Append rest start/end source values to existing recording stream. Metadata events do not enter point IDs, geometry, distance, profile, or movement time; a rest forces a segment boundary and rejects fixes inside open rest. Anchor is the last accepted recorded point (with its timestamp), absent if no point exists. End stores elapsed duration separately, including estimated/unknown flags; recover open stop on replay. Save versioned rest metadata in track properties (native KML/KMZ and backup path); GPX extension and presentation pending. Regression test added, not run.
