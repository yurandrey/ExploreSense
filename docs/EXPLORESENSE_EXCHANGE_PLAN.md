# ExploreSense — selective user data exchange (V0.4.3)

Date: 2026-12-26. User requests import/export of built routes, recorded tracks and selected saved points for sharing with other people. Additional features below were proposed under the user's permission to add useful items and explicitly approved by the user on 2026-12-26. This is a scope and design checkpoint; no application implementation in this commit.

## Goals and existing infrastructure

- Manual, offline-first sharing via Android's system share sheet or save-to-file picker; import selected local files or explicitly received Android content URIs (read-only temporary grant, no arbitrary URL retrieval). No own transport, cloud, account, analytics, automatic external navigation handoff or background sharing. Works without a shared workspace.
- Reuse BookmarkManager.prepareCategoriesForSharing/prepareTrackForSharing, BookmarksSharingHelper, SharingUtils, native KML/GPX serializers/importer and existing track metadata extensions; verify which variants produce KML vs KMZ in native code before changing format labels. Do not copy entire category when only specific points are selected, or create temporary visible bookmarks to export.
- RoutingController.getRouteGeometry(), route points and current router, MixedRoutePlan/Draft/Library are existing inputs; audit geometry and current build validity, native route point conventions and mixed-route segment modes before serialization. Existing user data archive is a different full backup operation and must not be used to restore unrelated settings.
- Integrate with stable IDs, revision histories and Markdown attachment handling from V0.4.3; do not introduce a parallel canonical data store.

## Object types and formats

| Object | Standard interchange | ExploreSense-specific fidelity |
|---|---|---|
| Built route (not a recording) | GPX route waypoints plus optional track geometry, KML/KMZ line + markers | Ordered waypoints, per-leg mode, route type, source geometry, labels and applicable portable routing options |
| Recorded track | GPX, KML, KMZ | Multiple segments, UTC timestamps, rest intervals, altitude, measurements and source/quality metadata already recorded by the application; preserve valid missing values |
| Saved mixed itinerary | GPX/KML/KMZ geometry when available; otherwise waypoint-only explicitly labeled | Full MixedRoutePlan and optional valid built geometry |
| Single point / arbitrary selected saved points across folders | GPX waypoints, KML/KMZ placemarks; single point also coordinate text and existing QR | Names, descriptions, icons/styles, optional categories and selected linked notes |
| Whole selected bookmark folder(s) | GPX/KML/KMZ, using inherited category exporter where exact | Preserve folder grouping and selected track/point objects |
| Selected notes | UTF-8 .md; ZIP for selected notes with local attachments | Stable relationships and referenced attachments, without copying unrelated notes |
| Mixed collection | Standard geographic subset GPX/KML where applicable | Versioned ExploreSense exchange ZIP of explicitly selected routes/tracks/points/notes/attachments |

Optional future export of user-created map layers may plug into exchange at V0.6; do not pull future terrain/weather features into V0.4.3. Never include downloadable map tiles, cloud resources, full backup history, device registry, sync intent, hardware calibration, credentials, permissions or app settings in an ordinary exchange package. The share format need not mirror the internal revision encoding. Exact extension/name and manifest schema to be designed and versioned before implementation.

## UX

- Built route menu: Share / Export, choice of route points (rebuildable), fixed geometry (viewable as a line/track, not claimed to be a recorded track) or both; display unavailable geometry if route is not successfully built or has changed. Import preview offers save as itinerary, view exact line on map or reconstruct with local maps, subject to available format. Never overwrite active navigation or automatically start guidance; if recalculated route differs, show distinction.
- Saved track menu: existing share/export, add optional high-fidelity ExploreSense package and privacy selection. Never manufacture timestamps, speeds or sensor values for a planned route.
- Favorites: multi-select points across categories, select all within visible folder, selection count and review; no unrelated tracks or points included by category exporter. Share/export chosen items or create a package. Individual saved route/track/note actions use same exchange pipeline.
- Common import: select file(s), validate and preview object types/counts/names, route/track geometry where practical, destination folder, metadata and unsupported features. Add copies by default, preserve original sender object IDs as optional provenance, assign recipient IDs and remap links within bundle. Repeated import can offer skip exact duplicate or create copy; never overwrite existing item without explicit review. If shared workspace connected, explain whether the chosen destination is private or shared and require explicit choice before publication; recipient never joins sender workspace.
- Standard export formats may lose extra fields; show clear warning and offer richer format. GPX/KML route/track import must distinguish their semantics, preserve segment breaks and actual coordinates; do not promise fidelity unsupported by other apps.
- Privacy selection before export: coordinates and geometry are intentionally shared; optional note text, descriptions, photos/attachments, timestamps, stop/rest records, sensor measurements, personal labels. Permit removing time/measurements while retaining geometry; omit location-bearing photo metadata only if explicit supported sanitization, otherwise warn. No automatic inclusion of linked data outside selection. Preserve original local object unchanged. QR reuse for compact single points and small supported payloads only; large packages via files.

## Implementation and safety

Separate exchange manifest from backup and sync protocol. Use bounded validated staging and file writes with existing verified document helpers where applicable; Android FileProvider temporary read grants for sharing, local-only storage picker for saving, explicit content grant for received files. Parse incoming XML and ZIP defensively: reject unsafe paths, symlinks, duplicate entries, excessive decompressed size/count, external entities, automatic remote references and malformed geometry/nonfinite coordinates. Reuse current UserDataArchive KMZ normalization where compatible without applying its settings restore. No extraction to arbitrary paths, no automatic script or network fetching. Preserve source/target identifiers and reference integrity; invalid or missing linked items remain explicit unresolved references, not guesses. Import validates complete bundle before commit; native and Java persistence may not be atomic together, record and report partial failures with safe retry rather than claim success. Stage files in private cache; clean temporary files after share/import lifecycle, not while recipient is reading. Do not silently include additional data.

## Acceptance

1. Built ordinary and mixed route export/import, compare exact source line and ordered route points/modes; reconstructed geometry may differ and must be labeled. Planned route never becomes a fake recorded track.
2. GPX/KML/KMZ interoperability with existing import/export and external navigator test; track segments, stationary points, missing altitude/time and rest/sensor extensions round-trip where supported.
3. Export arbitrary selected points across categories, including duplicates of display names; no unselected objects or unintended empty categories.
4. Mixed package with notes/attachments and point/route/track links; remap IDs correctly on recipient, preserve existing data, repeated import and collision handling.
5. Privacy filtering strips requested metadata, leaves originals unchanged; no workspace registration, settings, downloadable payloads or unrelated objects leak.
6. Import malformed/oversized ZIP/XML, path traversal and partial writes; reject safely, no network traffic. Test Android picker/share intents, process recreation and grant revocation.
7. Test both private and shared recipient storage, offline device exchange, no active navigation overwritten. Register focused regression tests in existing CI and include indoor acceptance groups before V0.5. Existing outdoor acceptance remains deferred, no build trigger.

## Schedule

V0.4.3 after the current ordinary downloader/resource removal integration, alongside user-data adapters and Markdown migration. Start by auditing existing native selective export primitives and route snapshot API, implement reusable selection/preview and portable exchange codec, then attach UI actions; test in next explicitly authorized build. No source changes in this planning checkpoint.

Approval checkpoint: user explicitly agreed to the additional formats, selectable data, preview, duplicate detection, metadata privacy and offline file exchange, then requested continued development. All remain part of V0.4.3, after resource integration and with user-data/Markdown adapters. No exchange implementation in this checkpoint.
