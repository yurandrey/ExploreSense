# ExploreSense V0.4.3 — acceptance checklist

Status: **redesigned source audit and standalone 207-test gate passed; new WebBeta ARM64 build, expanded 47-app/18-SDK class report gate, native suites, full Lint and repeat one-phone acceptance pending.** The previous build/test passes belong to b4d533ed only. Use disposable test data and a dedicated local SAF tree; never inject errors into real user data. APK build requires explicit user authorization. Record exact APK/source SHA, device/Android version, provider, result and evidence for each group. A skipped group is not a pass. Existing V0.4.2 outdoor acceptance remains deferred to final application acceptance, not waived. Use an emulator or second Android device for synchronization and fault scenarios where the primary device is unsuitable. No external online service is required.

## Current milestone gate: simplified one-phone acceptance (user decision, 2026-12-28)

Use the successful WebBeta ARM64 APK from run 52200573492, source b4d533ed4b13de65ff72a177a8e58ae4fc371418, artifact 18013386557. Full Android Lint was cancelled after stalling in lintAnalyzeFdroidDebug; lintVitalWebBeta passed. Do not describe full Lint as passed. Test on Pixel 9a with disposable data and a dedicated local SAF folder. The following ten smoke-test groups replace the exhaustive device gate for this milestone, not the final acceptance:

| ID | Minimal procedure | Status |
|---|---|---|
| S01 | Upgrade/install, launch, verify existing maps/settings, reopen offline | OK on previous APK |
| S02 | Create folders and notes including duplicate titles, rename/move, restart | OK on previous APK |
| S03 | Four editor modes, formatting, quick headings/lists/tables/links/code, undo/redo | OK on previous APK; live editing UX follow-up |
| S04 | Toggle tasks in lists and tables in preview/read mode; fold callout; reopen and verify tasks | UI issue: ordinary checkbox undiscoverable; follow-up required |
| S05 | Insert local JPEG/PNG, reopen offline, cancel another insertion | OK on previous APK |
| S06 | Note links, backlinks, search/tags, attach to test point/track/route and open targets | Pending |
| S07 | Portable note ZIP export including images; import and repeat, verify content/identity | Pending |
| S08 | Create/connect separate local SAF workspace, save a test note, sync and reopen | Pending |
| S09 | Edit, background/resume, rotate if supported, confirm no text loss | Pending |
| S10 | Map, theme, zoom, compass, instruments, timer, route, track record/pause/resume/save | Pending |

### Device feedback and follow-up (2026-12-28)

User reported that the previously distributed APK generally works, but requested editing formatted text directly as in Obsidian, could not find a checkbox outside tables, and found the interface cumbersome. The submitted checklist explicitly marked S01, S02, S03 and S05 OK on the old APK; the remaining groups were not individually marked, although the user reported the rest was OK. Keep the editor/UI issue open; do not infer exhaustive device results.

Follow-up on a newly authorized APK: (1) default live editable document, tap-to-edit and source delimiters revealed on the active line, source/reading/dual modes via one menu, preservation after switching; (2) fixed compact navigation and scrollable formatting bar, compact folder/note list and overflow actions, including keyboard/rotation and a long note; (3) visible ordinary checkbox command (creates list task), direct taps on rendered list and simple table-cell checkboxes, checked state after reopening, no change from code/literal markers or a stale touch; (4) verify image insertion, note/map links and callouts in their supported modes, undo/redo and normal save. Full reader remains available for complete Markdown rendering and complex callouts/links, while live editor currently renders only conservatively verified constructs. Do not equate this with a complete Obsidian implementation.

All unexercised portions of the original A–E plan below, especially multi-device synchronization, conflict resolution, provider faults, deliberate corruption, storage exhaustion, all-format archive round trips, lifecycle edge cases, large-data stress and outdoor checks, are deferred to final V1.0 acceptance, not waived or marked passed. A smoke-test pass is not equivalent to a full original-group pass. Full Lint remains an unresolved automated check, not a device-test result. Resolve observed crashes, loss of data, wrong-target navigation and blocking regressions before milestone progression. Record each smoke result and any unavailable scenario explicitly. No further build is authorized by this test-plan revision.

## Repeat acceptance after the application-wide UI redesign

The prior S01–S10 results apply only to the old APK. All ten groups must be repeated on the next authorized APK; earlier results are not overwritten or transferred to a new source revision. The following additions are part of those groups, not a reinstatement of the deep multi-device/fault/outdoor gate:

| Group | UI redesign additions (one phone, disposable data) |
|---|---|
| S01 | Map/menu in light and dark, portrait/landscape, enlarged system font; open settings and verify retained values. Reopen offline. |
| S02–S05 | Compact notes navigation; all four modes; quick task button outside tables, list/table taps, wrapped long cells, live links open/edit, Callout full-reader folding, local image and undo/redo; keyboard and rotation. |
| S06–S07 | Save/edit point and track including name, list, color and description; rotate while choosing a color and confirm the pending choice can be saved. Open linked objects and archive round trip. Check old and new stable links. |
| S08 | Local SAF workspace status and device/map lists; page through a sufficiently large disposable inventory if available; cancel removal; old confirmation after refresh must not execute. |
| S09 | Background/resume and screen recreation; verify no text or selection loss. Enable/disable accessibility service if available; source remains reachable. |
| S10 | Search, map downloads, coordinate selection/copy, point QR (camera/image/current position/crosshair), route type and progress, navigation actions and stop, graph zoom/reset, track report (switch selected track or background with graph picker open: old selection must not apply), instruments/astronomy/diagnostics and timer; check map interaction with system bars and keyboard. |

Additional lifecycle checks within S09–S10: calculate astronomy moment and both calendar modes, rotate/recreate and verify retained anchors and results without automatic playback; dismiss an unfinished date/time picker by leaving the screen and verify no stale update. Open timer configuration, background/resume and ensure it cannot alter a timer through an old dialog. Select a QR image, background while decoding and verify delivery only on resume; a destroyed scanner may require selecting the image again. Reopen sensor diagnostics and verify fresh readings rather than queued callbacks from a previous subscription. These are smoke checks, not exhaustive lifecycle or concurrency tests.

A02 next checkpoint: require the original 25 app regression classes including AdaptiveActionRowTest, plus every explicitly selected app and SDK test class and concrete JUnit class matched by the selected workspace/routing package filters. The report verifier inventories these from the actual workflow and source tree; no missing, skipped or failed required class report is acceptable. Full Lint remains open. Standalone syntax parse and XML comparison do not replace Android compilation, resource linking or runtime tests. Route QR exchange and inherited transit disablement are explicitly deferred by the user; both remain open roadmap items, not required for this milestone and not counted as passing. Test the existing point QR and supported route types. Do not mark the new device acceptance complete until the actual APK has been tested. Previously deferred deep checks remain deferred.

## A. Compilation and automated regression gates

| ID | Check | Required result | Status |
|---|---|---|---|
| A01 | Standalone Markdown Core Check | Exact checkout; all pure Java tests and EN/RU references pass | Passed: run 52190420428, exact source 8bb49eed903470852db257def877152102bd4aa2, 201 tests / 201 EN-RU references / 5 report-verifier self-checks |
| A02 | Authorized Android Check | Android lint, compilation, Java/Robolectric tests (all workspace test classes, including SAF cursors, all core regression classes and route merge), native build/test jobs pass; required 24 app test classes have nonempty successful XML reports | Partial: run 52200573492, build and test jobs passed; full Lint cancelled, vital WebBeta Lint passed |
| A03 | Native serialization | ExploreSense_KmlMapNoteIdentityRoundTrip and ExploreSense_GpxMapNoteIdentityRoundTrip pass in kml_tests; existing GPX/KML/KMB and track measurement tests pass | Passed: run 52200573492, native job 161421176565 |
| A04 | Install/launch/offline | APK installs on Pixel 9a, starts without crash, usable without network; no unexpected permissions or unrelated network requests | Not run |

## B. Notes and editing

| ID | Procedure | Required result | Status |
|---|---|---|---|
| B01 | Create folders/notes (same title, Unicode, Cyrillic), rename and move, restart | Correct identities and exact text; no duplicates or hidden deletion | Not run |
| B02 | Exercise Read, Source, Inline, Preview; switch modes repeatedly | Same source, correct localized controls, no stale preview | Not run |
| B03 | Bold/italic/strike/code, headings, lists, tables, links and quick insertion | Valid Markdown; preserve selected text, exact insertion and Unicode boundaries | Not run |
| B04 | Click tasks in lists and tables; toggle folded callouts; undo/redo body and title | Only reviewed task changed and persisted; code literal remains literal; no unrelated edits; folding does not rewrite source | Not run |
| B05 | Insert local PNG/JPEG, reopen offline, invalid/oversized image; copy source | Correct relative attachment and preview; invalid file does not corrupt note | Not run |
| B06 | Note links, wiki links, duplicate titles, backlinks, search/tags | Unique stable links work; ambiguous/missing targets reported; code spans not actionable; no relationship graph | Not run |
| B07 | Rotate/recreate editor with saved/dirty text and selection; direct-entry note then back | Correct note, mode and valid selection; no duplicate navigation trail; no data loss on normal save | Not run |
| B08 | Open table/callout/map/note/backlink chooser; background, rotate, change note or mode before completion | Old confirmation cannot insert into replacement editor; old async result cannot reset a newer review | Not run |
| B09 | Choose image, cancel; return after background; rotate during chooser or decode | Cancelled/recreated/stale selection does not insert; accepted live result is inserted once; unreferenced imported bytes may remain | Not run |
| B10 | Open move/delete/folder/restore confirmation then navigate away/background | Stale confirmation cannot modify another editor or folder; current reviewed action succeeds | Not run |
| B11 | Force canonical save failure with disposable catalog or controlled disk limit; recover maximum-size draft (262144 UTF-16 units) | Full verified emergency copy, explicit discard, recover matching baseline or separate copy if baseline changed | Not run |
| B12 | Corrupt emergency record and catalog independently; restart and recover | Valid drafts still listed under inventory bound; corrupt records retained/reported; no overwrite of a changed note | Not run |

## C. Portable map objects and archives

| ID | Procedure | Required result | Status |
|---|---|---|---|
| C01 | Attach a note to bookmark, track, itinerary; open note and list assignments; rename/move object | UUID/association retained; correct target, no numeric native ID serialized | Not run |
| C02 | Export and import linked bookmarks/tracks in GPX, KML, KMZ and native binary backup; reopen | Description and UUID survive app-produced round trip; verify exact association after restart; KMZ packaging separately | Not run |
| C03 | Duplicate a UUID across two native objects, import malformed/reordered terminal markers; edit ordinary description | Ambiguous identity rejected; no automatic reassignment; reserved suffix edit rejected before category move | Not run |
| C04 | Import route archive with identical content and distinct UUIDs; import same archive twice; conflicting UUID | Distinct objects kept, retry idempotent, deterministic conflict copy, edited copy not overwritten | Not run |
| C05 | Open map link while map is loading; background during route lookup or confirmation; send second link; rotate | Only current request can navigate; route confirmation cancelled on pause; unconsumed request can restore; no automatic navigation session | Not run |
| C06 | Open external attachment NotePicker and background/rotate or change reviewed note preview | Old picker dismissed and callback invalidated; no attachment to obsolete target | Not run |
| C07 | Delete note linked to multiple object types; simulate missing/corrupt inventory or failed unlink | Objects retained; note not deleted on incomplete unlink; retry safe; no guess based on name | Not run |
| C08 | Import Markdown tree and portable ZIP with attachments, review and confirm, repeat; cancel/background during scan | Exact reviewed content, no overwrite of conflict, stale review rejected; no new mutation without confirmation | Not run |
| C09 | ZIP invalid member paths, corrupted or oversized attachments, duplicate UUID/path; export/readback | Fail closed before authoritative catalog change; valid portable export includes referenced images and folders | Not run |

## D. Shared workspace, two devices and failures

| ID | Procedure | Required result | Status |
|---|---|---|---|
| D01 | Create/connect local SAF workspace, change/revoke permission, select wrong folder; reopen | Exact workspace identity; no automatic initialization of nonempty folder; permission revocation fails safely | Not run |
| D02 | Provider loading/error/late loading/duplicate IDs, stage URI reused, unexpected name/type or directory alias | No write authorized by incomplete/ambiguous inventory; prior documents not truncated | Not run |
| D03 | Create and publish note revisions on device A, pull on B, edit independently, resolve conflict | Additive history, correct UUID, no timestamp winner or silent content overwrite | Not run |
| D04 | Tombstone/delete note with attached objects; revoke registration, change binding mid-scan | No deletion on missing files; reviewed valid deletion only; native objects retained; stale binding rejected | Not run |
| D05 | Editable Markdown vault observe/create/edit/move/delete; stage and backup interruptions at each phase | No replacement of original before verified stage; recover only reviewed intent/phase; partial artifact retained | Not run |
| D06 | Sync local and shared images, revoke reference or device between transfers; corrupt image | Digest checks; no new unauthorized transfer after recheck; failed batch cursor not advanced | Not run |
| D07 | Fault-inject partial local/shared write and real controlled storage exhaustion; revoke provider access during rename | Previous revisions remain readable; no corrupt canonical local stage; shared failed publication retry from private history | Not run |
| D08 | Interrupted advisory availability report and missing map resources; two devices with different coverage | Advisory unknown on corrupt/missing report; no resource deletion authority from availability | Not run |
| D09 | Large catalog/attachments and repeated failed stage writes; reopen and observe responsiveness | Limits enforced; no silent truncation/deletion; report residual stages and performance | Not run |
| D10 | Open editor while automatic sync runs; background/recreate, switch workspace | No sync overwrite of open note; stale callbacks do not mutate a different binding; resume with fresh review | Not run |

## E. Regression of earlier accepted functions

| ID | Procedure | Required result | Status |
|---|---|---|---|
| E01 | Offline map display, downloads, theme switching and map controls | Existing behavior retained; no regression on previously accepted flows | Not run |
| E02 | Compass, GNSS, barometer, timer/pedometer and route/ruler | Existing indoor functionality and settings remain usable | Not run |
| E03 | Track record/pause/resume/save, measurements, GPX/KML round trip; process death | Segments preserved, no bridge across pause, no hidden restart or unapproved data collection | Not run |
| E04 | Prior outdoor acceptance groups | Deferred to final acceptance per user decision; record as deferred, not passed | Deferred |

Acceptance: for the current milestone apply the S01–S10 gate above; retain the exhaustive A–E plan for final acceptance. Resolve build failures, observed regressions, data-loss or wrong-object navigation before proceeding to V0.5. Do not mark native or Android behavior as verified from the standalone Java suite. If a hardware/provider scenario cannot be reproduced, record it as unverified. Confirm build authorization separately. V1.0 must still include the detailed offline in-app usage guide.
