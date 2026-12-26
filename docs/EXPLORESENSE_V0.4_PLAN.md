# ExploreSense V0.4 — track recording and analysis

## Current V0.4.2 checkpoint — segment-aware pause/resume and storage safety (2026-12-26)

V0.3 accepted; V0.4.1 carryovers implemented, pending consolidated build. Source through `c09edb91bb2bfa528fe0e2687e1990a434be558e`. Commits 37aaefd native segment boundaries/geometry/stats; af4c58b live clipped segment renderer; cef437c explicit Android pause/resume/recovery, generation token and foreground gate; 2634393 native sticky storage fault and safe reset; 29c6117 checked category save and UI; fe25fcd confirmed unreadable-file reset and autosave guard; 109edc8 GPX partial altitude, KML/GPX test, pause icon; c09edb9 final edge cleanup and focused verification. See [track audit](EXPLORESENSE_TRACK_RECORDING_AUDIT.md). Pause stops the existing foreground recording service, flushes native points, preserves pending file; explicit resume after pause or process death starts new segment, no synthetic connecting edge/distance/duration/ascent. KML geometry has separate lines/timestamps; singleton segments retained until explicit save, warning and omitted from export (all singleton cannot save). Storage errors latch and block new samples; ordinary open never overwrites unknown/corrupt headers; confirmed discard allows safe atomic replacement. Category save result checked on ordered file queue before raw cleanup, failure retains pending recording. GPX partial altitudes fixed, legacy all-zero convention retained. Actual local Java/JNI-stub harness 28/28 checks (7 accepted samples, 4 segment starts), source blob hashes verified; 20/20 localized keys and 9/9 JNI names, static wiring checks. Four new native regression tests registered, not executed. No new APK/Gradle/Lint/native full build or device tests. Limitations: GUI waits for checked file write; not cross-file atomic/exactly-once or fsync; UTC-based duration within segments can reflect forward wall-clock change; missing-altitude graph gaps and all-zero altitude remain to improve. Next audit/design portable sensor-series identity and measurement recording, altitude source selection and chart/statistics; no V0.5 or external sensors, consolidated build only on user request. Historical notes below superseded where relevant.

## Current V0.4.2 checkpoint — track sampling and recovery (2026-12-26)

V0.3 accepted; V0.4.1 carryovers implemented, pending build. V0.4.2 source through `a122274596eaf94b499e080c6dccade31182a738`. Commits 3246b62 sampling core; b683e68 native preselected sample persistence and flush; 8ae377b Android ingestion and foreground service; 1297278 missing altitude handling; e572e7f settings dialog/archive/discard; a122274 interrupted-session recovery, tests. See [track audit](EXPLORESENSE_TRACK_RECORDING_AUDIT.md). Four sampling modes, defaults 5s/10m/30m, time based on elapsed realtime, distance spherical displacement, UTC strictly ordered, first valid fix and missing speed accepted, invalid/stale/mock fixes rejected. Android stores only selected samples; legacy format readable; no duplicate tracker. Missing altitude excluded from ascent/descent, incomplete profile hidden pending gap-aware graph. New settings archived v3, old settings archives v1/v2 readable. Explicit interrupted recording save/discard/cancel, no silent restart; pause/resume and segment-aware continuation still pending. Local javac 21 exact source/test hashes: 8/8 methods, 42 assertions passed plus expected exceptions, lightweight assertion harness, not full Gradle/JUnit. Static source verification 14/14 localized resource keys, 8/8 JNI names, checked ingress/filter/flush/altitude/backup/recovery/CI. Native targeted map_tests registered alongside routing; not executed. No APK trigger. Storage failure propagation and KML missing-height/segment preservation require further work. Next implement segment-aware pause/resume and robust save/recovery, then sensor measurements, altitude source selection and charts/stats. Do not start V0.5 or external sensors. Full V0.4 acceptance pending.

## Current V0.4 checkpoint — carryover implementation in source (2026-12-26)

V0.3 remains accepted at APK source `674c4ba637a01fa84e3b73df3ea6c244516b265a`. V0.4 source through `f2cad90e797a77f30ec49e8693f3e451476d7e6d` implements all seven deferred refinements plus the two additional requests: astronomy event labels and intermediate point insertion. Commits: e519d0c (astronomy), 55526f6 (explicit route insertion and ruler tap), 0df578d (Favorites notes button, inclinometer, larger note text), 35340d2 (titles), f2cad90 (confirmed deletion and batch route unlink). Static verification across 120 relevant EN/RU resource references, astronomy solar events and touch, retained Polaris details, note title v1/v2 format and reference detach wiring, Favorites toolbar, 17sp card text, Java/JNI/native insertion declarations and removed ruler tap block, three tilt diagrams — all checked. Two additional note/route regression tests registered, not executed. No new APK/Gradle/Lint/native build or device tests. V0.4.1 implemented in source only. Next V0.4.2 inherited recorder audit and extension; see audit below. Do not trigger frequent builds. Full V0.4 acceptance still pending.

Accepted baseline: V0.3 APK source `674c4ba637a01fa84e3b73df3ea6c244516b265a`, device acceptance 33/33; native 28/28. See EXPLORESENSE_V0.3_ACCEPTANCE.md.

## 0. Carryover: user requests on 2026-12-26 (implement first)

1. Move Notes from the three-line quick-access menu to the star Favorites entry. Integrate with existing Favorites navigation rather than adding a duplicate bottom button; preserve bookmarks and tracks access.
2. Redesign inclinometer for intuitive use (user grants full design freedom). Provide clearly labeled longitudinal/lateral tilt and three-axis orientation relative to gravity/horizontal, with understandable signs and device orientation illustration, numeric values and visual feedback. Preserve the electronic level and do not claim yaw can be measured by gravity alone. Audit existing tilt math and test flat, upright, upside-down, axis tilts and rotation.
3. Astronomy: remove Polaris curve/marker from the graph only, retain its numerical information and other astronomy tools. Replace the time slider with touch selection/drag directly on the graph; keep animation, time controls and seven-day/selected-date calendars.
4. Add editable note titles, with backward-compatible migration of untitled records and preservation of UUIDs, links, folder hierarchy and backup compatibility. Titles and text must refer to one canonical record, not copies.
5. Increase linked note text size moderately in the favorite point card, using scalable theme typography; maintain readability and scrolling for long text.
6. Permit deletion of any note with confirmation, including assigned notes. Proposed implementation: show affected objects in confirmation, remove only note references from all associated saved objects while preserving their descriptions/routes/tracks; delete canonical note after safe unlinking, report failures and avoid silent data loss. No mandatory manual unlink beforehand. Preserve backup compatibility and explicitly test interrupted/failed deletion and missing references.
7. Prevent ordinary map taps from adding points to an already calculated ruler route. Explicit point append/edit actions remain available; audit native and Android routing gesture paths and preserve other route modes, map selection and viewport.

These are V0.4 requirements, not implemented yet. Do not rebuild just for stage closure.

## 1. Audit inherited track subsystem

Before designing new features, inspect existing native and Android recording, saved-track storage and editing, KML/KMZ/GPX handling, statistics, elevation profile, map/graph synchronization, recording lifecycle, permissions, service and backup mechanisms. Record existing capabilities, gaps and reuse decisions. No parallel chart or recorder when inherited implementation can be extended.

## 2. Recording

Extend existing track recording with selectable time interval and distance criteria, explicit start/pause/resume/stop, reliable lifecycle and recovery, valid fix/accuracy checks, time and distance accounting, preservation of existing saved tracks and formats. Define recording behavior and user controls before changing background behavior; no covert collection or unnecessary services. Reuse shared measurement model for available internal sensors; no full external sensor API/adapters now (deferred until before V0.8).

## 3. Measurement series and analysis

Record selected available sensor measurements linked to track timestamps: speed, altitude, vertical speed, pressure and other supported values. Explicit units, source/accuracy and missing-data treatment. Assess altitude source fusion and calibration; distinguish measured/estimated values. Keep monotonic elapsed time separate from UTC timestamps. Extend original graph and statistics rather than duplicate: route length, elapsed/moving time, speed, ascent/descent, selectable sensor graphs, touch zoom/pan, synchronized map marker and graph cursor. Preserve original elevation profile and ordinary track behavior. Decide portable data representation after inherited-format audit; preserve old imports/backups and local-only privacy. Terrain DEM enhancements remain V0.5.

## 4. Checkpoint and acceptance

Accumulate changes before requested ARM64 WebBeta CI. Test carryover items plus recording modes, pause/resume, background lifecycle, invalid/stale positions, selected measurements, source changes, graphs and statistics, import/export/backup, old track preservation, startup and essential V0.3 regression. Report actual test results, not inferred coverage. Raw copyable APK URL and copy-only device checklist. Do not begin V0.5 before V0.4 acceptance. Desktop portability remains later; no desktop build now.

## 2026-12-26 additional user requirements and first source change

Add sunrise and sunset time labels directly on astronomy graph; explicit insertion of intermediate waypoints between existing points both during planning and after build. Astronomy chart source now displays Sun/Moon only, existing computed solar horizon crossings in selected timezone with vertical markers and labels, no invented polar-day events. Touch/drag directly selects time and stops playback; ±1h and accessible scroll actions retained. Polaris numeric details and other astronomy tools unchanged. Tests/build pending. Route insertion next.

## Explicit route insertion source checkpoint

Removed inherited Framework::OnTapEvent ruler auto-append branch: ordinary map taps retain normal selection and no longer mutate route. Explicit right-bottom + appends directly for first two points, then offers append at end or insert between numbered existing points (also in center actions). Native InsertDraftPoint uses original RoutePointsLayout ordered intermediate index insertion, validates finite coordinates/duplicates/passed points/state; Java validates unchanged snapshot before edit. Built uniform route recalculates without viewport fit; mixed draft invalidates old preview and retains unaffected leg assignments on reconcile, newly split legs require explicit mode selection as before. Editing while a native calculation is actively running or following navigation is blocked; cancel/wait before editing. No APK trigger. Native/JNI/phone tests pending.

## Favorites and inclinometer source checkpoint

Notes now opened by dedicated notebook icon in existing Favorites screen toolbar (star still opens bookmarks/tracks directly); removed Notes from three-line menu. Linked text in favorite card increased to 17sp. Inclinometer replaces generic circular axes with directed phone-edge side profiles against a horizontal line, positive end dot, labeled transverse/longitudinal tilt and screen-normal arrow, numerical angles plus surface slope and face-up/down/vertical indicator. Existing TiltReading rotation-aware gravity math and electronic level preserved. Device/UI review pending; no build.

## Note title source checkpoint

Optional editable title (200 UTF-16 code units), canonical same UUID, title+text atomic compare-and-update, list and attachment picker show title with fallback to text preview, linked point shows title and text. Catalog version 2 when titles exist, v1 remains readable and emitted for untitled-only data, no UUID migration or link change. Move/rename/merge preserve title; conflict comparison includes title. New regression test registered, not executed. Deletion policy still pending. No APK trigger.

## Confirmed deletion source checkpoint

Any note can be selected for deletion; confirmation lists current linked objects when available. On confirm, detachAll uses inherited bookmark/track update APIs, verifies changed descriptions, clears all matching route refs in one atomic library update, rechecks no remaining links, then deletes canonical note. No linked objects or original descriptions are deleted. If scan or unlink fails, retain note and report possible partial unlink; retry safe and idempotent. The native object store and catalog are separate persistence systems, not a single atomic transaction. Added mixed route batch-unlink regression test. Route card shows live title and 17sp text. No build trigger; native/Android integration remains to verify.

## Initial recorder audit

See [inherited track subsystem audit](EXPLORESENSE_TRACK_RECORDING_AUDIT.md). Existing local recorder and foreground service will be extended, not duplicated. Actual new recording policy still pending.

## Additional user requirements (2026-12-26)

- Reset pedometer to zero and pause immediately; stop existing foreground service, ignore late events, explicit start required. Source implemented with regression test.
- Explicit track rest stop: record position when available, start/end and separate accumulated rest duration; no movement geometry across stop, ordinary pause is distinct. Persist and restore, include in saved track analysis. Implementation in progress.

## Recording and measurement source checkpoint (2026-12-26)

Pedometer reset pauses and stops counting. Rest stops are a separate recording state, retained in saved track properties and shown in the track card; GPX rest metadata supported. Selected sensor recording (12 optional fields, default none) uses the existing foreground recorder and stores only fresh readings attached to accepted points. GPX measurement property round-trip and association validation now implemented in source; native tests added but not executed. Next: use the validator for saved-track analysis, then extend the inherited charts/statistics and altitude fusion. V0.4 is not accepted. No APK trigger.

Saved-track measurement statistics source implemented in existing track card; validated aggregates and source/quality labels EN/RU. No new recorder or chart implementation. Next: sensor graph data and gaps in inherited chart controller, map synchronization, altitude source fusion. Full Android/native tests pending.

Sensor graph data and source UI implemented with inherited controller; separate line datasets for gaps, source/derivation changes, heading wrap and recording segments. Exact recorded-point chart-to-map and nearest valid interval map-to-chart. Pending device testing and performance, gap-aware original elevation profile and altitude fusion, expanded time statistics. No APK trigger.

Graph checkpoint: source through 0a66a91 includes gap-aware selection in both directions, millisecond marker times, source/derivation changes and heading wrap. Isolated graph tests passed; full integration pending. Next audit existing altitude fusion and extend recording analysis; original elevation gap handling and expanded time statistics remain. No APK trigger.

## Elevation and analysis checkpoint

Source 946a50b: gap-aware original geometry profile; selectable recorded altitude fields by distance/time; existing automatic GNSS-MSL barometer estimator reused, new automatic records TRACKING-only; distinct vertical datums, no replacement of geometry. Explicit zero GPX and new Android all-zero profiles preserved, legacy unmarked all-zero ambiguous. Extended saved-track statistics use valid stored UTC intervals and 0.5 m/s movement heuristic; explicit rest independent. Isolated C++ 46 checks and Java 6 methods/28 assertions passed. Full build/native integration/device acceptance pending; no APK trigger. Review integrated source before consolidated build when requested.

## Integration and device acceptance

Source 149d413: graph geographic coordinate contract, stationary GPX, KML association validation and Parcelable fixes. Indoor fixture and staged device checklist prepared; see EXPLORESENSE_V0.4_DEVICE_CHECKLIST.md. No full build or device acceptance yet. No V0.5.

## Acceptance scope decision (2026-12-26)

User confirms indoor positioning is available. Perform A/B indoor device checks for V0.4, defer all C outdoor checks to final application acceptance. No assumed passes. Consolidated ARM64 WebBeta build explicitly requested; CI and indoor acceptance still pending.

## Approved Markdown expansion (2026-12-26)

User approved Obsidian-inspired Markdown notes and both private and shared file storage modes; see [Markdown and portable workspace plan](EXPLORESENSE_MARKDOWN_WORKSPACE_PLAN.md). Exact implementation placement remains to be agreed; no change to current V0.4 acceptance status or later roadmap. General portable workspace for all meaningful app data is a design proposal. Build remains held.

## Workspace resource inventory decision (2026-12-26)

User requires metadata-only synchronization for remotely downloadable resources; automatic reconciliation and download from original approved sources on each device. No downloaded payloads in shared sync folder. See EXPLORESENSE_MARKDOWN_WORKSPACE_PLAN.md. Remaining implementation milestone and deletion policy to agree; V0.4 build held.

## Workspace download scope refinement (2026-12-26)

User approves global/all-device and current-device-only download scope instead of local deletion as a synchronization mode. Synchronize metadata of device-only resources too, list device names and offer explicit promotion to global; no auto-download elsewhere before promotion. Details in EXPLORESENSE_MARKDOWN_WORKSPACE_PLAN.md. Actual deletion/demotion policy remains open; no APK trigger.

## Workspace resource action refinement (2026-12-26)

Two buttons approved: Synchronize globally and Synchronize on this device only, adding current device to existing membership. See EXPLORESENSE_MARKDOWN_WORKSPACE_PLAN.md. No source changes or build trigger.

## Approved V0.4.3 scope (2026-12-26)

User approved shared workspace, Markdown notes in both storage modes, metadata-only resource synchronization and manual conflict resolution preserving both versions, before V0.5. Resource removal: current device only (global exclusion or remove membership), all devices, or retain exact selected devices; no unintended auto-redownload. See EXPLORESENSE_MARKDOWN_WORKSPACE_PLAN.md. Earlier open scope decisions superseded. Current build held; documentation only.

## V0.4.3 core checkpoint (2026-12-26)

Source 10d449f: pure-Java resource scope, immutable revision envelope/history, private revision storage and six regression tests. Local exact-source javac and lightweight harness: 6/6 methods, 32 assertions plus expected exceptions. Not connected to live app, no SAF, no migration, no Android build. See workspace plan for limits/next steps. Existing V0.4.1/2 CI and device acceptance pending; build held.

## V0.4.3 SAF and replica checkpoint (2026-12-26)

Source c7322a9 adds local SAF revision backend, private per-workspace device identity, cached known revision reconciliation and bounded validated union. 6/6 isolated replica tests, 20 assertions plus expected errors, exact source hashes checked. Android SAF/identity and full integration untested. Workspace root binding, registration, resource operation codec, data migration and Markdown remain. Build held.

## V0.4.3 binding and operation checkpoint (2026-12-26)

Source 5bb5452: explicit SAF workspace root creation/open and UUID/cache isolation, device registry/name history, canonical resource intent and conflict-safe direct additive merge. Actual exact-source Java compile, ResourceIntentTest 5/5 (20 assertions plus 7 rejection paths), standalone manifest/scope 16/16 checks. Android SAF and extended registration tests pending; no live data adapters or physical resource actions. Existing build hold unchanged.

## V0.4.3 resource inventory/map adapter checkpoint (2026-12-26)

Source 655aaaa: resource inventory and reconciliation decision model, existing downloader adapter, native validated leaf/registered-map checks, explicit removal-authorization gate. 11/11 isolated Java tests, 54 assertions, exact source hashes checked. Android/JNI compilation and actual downloads untested; no production caller, no physical deletion, no existing UI changes. Build held. See workspace plan for remaining integration.

## V0.4.3 workspace settings checkpoint (2026-12-26)

Source 3e9b84c: settings subsection, persistent private selection, explicit create/connect/reselect/disconnect, device registry/name, resource display and both synchronization actions, explicit foreground download reconciliation and existing-map adoption. Static checks: 11 preference keys, 41 EN/RU string references, fragment and JNI wiring. Two Robolectric tests registered, not run; Android/native build and actual device validation pending. No user-data migration, automatic background sync or physical removal. Build held.

## Selective object exchange added to V0.4.3 (2026-12-26)

User requests importing/exporting built routes, recorded tracks and selected saved points for person-to-person exchange. Add interoperable GPX/KML/KMZ and versioned ExploreSense exchange package with explicit selection and privacy preview; extend existing sharing/import mechanisms, not full backup restore or new network service. Additional scope and tests in EXPLORESENSE_EXCHANGE_PLAN.md. Implementation in V0.4.3 alongside user-data migration; no build trigger.

## Scoped manual downloader checkpoint (2026-12-26)

Source f944a18: normal manual downloader and on-map button now offer global/current-device scope when a workspace is active, with leaf expansion (512 map temporary bound), metadata-first publication and fresh catalogue/scope checks before inherited enqueue. Existing automatic/retry/update paths unchanged. Explicit removal provenance from operation graph added, physical deletion disabled pending ledger and UI. Exact-source Java verification: 7/7 methods, 28 assertions plus 3 expected rejection paths; Android/JNI/native build untested. User approved all exchange additions, plan retained in V0.4.3. Build held.

## Reviewed resource removal checkpoint (2026-12-26)

Source adc32d2: all three scope choices in shared-storage resource menu, confirmed metadata publication, fresh local review, private one-shot command ledger and native guarded single-map deletion. 9/9 isolated tests, 40 assertions plus expected errors, exact new blob hashes checked. Physical removal requires separate confirmation on each device, no automatic replay or active-transfer cancellation; ordinary downloader removal remains inherited. Android/native build and actual deletion not tested. No APK trigger.

## Ordinary downloader removal and foreground reconciliation (2026-12-26)

Source 3eec57c: three removal scopes available in ordinary downloader including leaf batches, exact reviewed-head validation, foreground periodic desired-map reconciliation on main map activity; connected location autodownload no longer bypasses desired scope. 12/12 isolated Java tests, 49 assertions; new exact hashes and static hooks/localization checked. Physical removal still separately confirmed in shared storage, cancellation/route paths and auto-delete pending. No Android/native build or APK trigger.

## Location autodownload removal and local pause checkpoint (2026-12-26)

User requests permanent removal of map downloads by location. Source bc2679c removes active location-autodownload branch, settings switch and deferred request, keeps manual/route/shared inventory downloads; old backup field accepted and ignored, new false. Persistent local download pause prevents normal workspace scans restarting cancelled map, explicit resume action and generation checks. Exact Java tests 3/3, 10 assertions plus two expected errors, hashes checked; Android persistence/integration untested. Auto physical removal and remote availability pending. Build held.

## Advisory availability and revision indexing (2026-12-26)

Source c0294f2: coarse per-device availability reports with timestamp, checksum and unknown/stale handling; settings dialog, foreground publication, immutable object/kind indexes, deterministic additive merge on foreground scan. Exact pure Java regression 14/14, 59 assertions, 17 matching blobs; index-specific new CI test not run locally, Android integration untested. No automatic physical deletion, no build trigger.

## Non-expiring availability and bounded automatic removal (2026-12-26)

Source e344a8e removes age-based report expiry, keeps observation time and last verified state. Process-local owned map download and causally later explicit removal wired into foreground scanner with exact native file registration check, one-shot ledger and active binding epoch. Other maps still require local confirmation; not durable across restart. Actual Java regression 17/17, 77 assertions, five changed source blobs verified; native/Android behavior not compiled/tested. No build trigger.

## Durable local provenance evidence and route downloader integration (2026-12-26)

Source 55fbea5: explicit route map scope and cancellation, no first-run location map offer, persistent connection epoch, native local file provenance records and physical identity recheck. 26/26 actual standalone Linux C++ checks (also sanitizer run), 17/17 existing Java tests and 77 assertions, exact blob hashes matched. Native automatic removal still requires current-process live registration; persisted evidence alone does not restore authority. Android/native integration and v2 binding Robolectric test not run. No APK trigger.

## Initial note publication (2026-12-26)

Source ad5f6ad: stable UUID, logical folder/title and exact UTF-8 Markdown revision payload, read-only snapshot of current NotesStore, reviewed initial publication of new UUIDs only through shared revision store; identical skipped, divergent/deleted preserved. 21/21 isolated Java regression methods, 95 assertions; changed blob hashes verified, Android integration not run. No reverse sync, real .md files, attachments or other user data migration yet. Automatic deletion restoration remains disabled pending safety validation. No APK trigger.

## Reviewed two-way note synchronization (2026-12-26)

Source 4d1451e: manual reviewed bidirectional note synchronization via last acknowledged revision and private per-workspace/device baseline. Publish/import one-sided live changes, preserve both conflicting versions, no implicit deletion. Atomic compare/apply on current NotesStore, verify remote heads and baseline. 25/25 isolated Java tests, 113 assertions, three new blob hashes verified. Android regression added but unrun, no full build or APK trigger. Full conflict resolution and real .md storage pending.

## Automatic foreground synchronization (2026-12-26)

User requires automatic synchronization of all supported data after workspace connection. Source 02f7cfa: automatic live notes via existing foreground scanner across initialized screens, automatic retries of missing known immutable history, no routine confirmation, status and conflict review only. Conservative note view guard defers until close. 13/13 standalone Java recovery assertions with four matching exact source blobs, 70 EN/RU references checked. Android tests added but unrun. Explicit note deletion, conflict resolution, real Markdown files, remaining data adapters and restart-safe map deletion pending. No APK trigger.

## Reviewed note conflict resolution (2026-12-26)

Source 60ce637: view local/shared versions, choose one, edit merged body or preserve all live versions as distinct notes, stable original UUID and immutable history, causal convergence for incorporated parent versions. 29/29 isolated Java tests, 133 assertions, 27 matching blobs, 84 EN/RU references checked. Explicit deletion propagation remains pending safe link handling; Android integration untested. No APK trigger.
