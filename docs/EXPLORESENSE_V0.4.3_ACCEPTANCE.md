# ExploreSense V0.4.3 — acceptance checklist

Status: **prepared; standalone Java gate passed, Android/native/device acceptance not executed**. Use disposable test data and a dedicated local SAF tree; never inject errors into real user data. APK build requires explicit user authorization. Record exact APK/source SHA, device/Android version, provider, result and evidence for each group. A skipped group is not a pass. Existing V0.4.2 outdoor acceptance remains deferred to final application acceptance, not waived. Use an emulator or second Android device for synchronization and fault scenarios where the primary device is unsuitable. No external online service is required.

## A. Compilation and automated regression gates

| ID | Check | Required result | Status |
|---|---|---|---|
| A01 | Standalone Markdown Core Check | Exact checkout; all pure Java tests and EN/RU references pass | Passed: run 52190420428, exact source 8bb49eed903470852db257def877152102bd4aa2, 201 tests / 201 EN-RU references / 5 report-verifier self-checks |
| A02 | Authorized Android Check | Android lint, compilation, Java/Robolectric tests (all workspace test classes, including SAF cursors, all core regression classes and route merge), native build/test jobs pass; required 24 app test classes have nonempty successful XML reports | Not run |
| A03 | Native serialization | ExploreSense_KmlMapNoteIdentityRoundTrip and ExploreSense_GpxMapNoteIdentityRoundTrip pass in kml_tests; existing GPX/KML/KMB and track measurement tests pass | Not run |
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

Acceptance: resolve build failures, regressions, data-loss or wrong-object navigation before proceeding to V0.5. Do not mark native or Android behavior as verified from the standalone Java suite. If a hardware/provider scenario cannot be reproduced, record it as unverified. Confirm build authorization separately. V1.0 must still include the detailed offline in-app usage guide.
