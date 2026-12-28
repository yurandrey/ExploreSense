# ExploreSense — application-wide UI redesign

## Scope and user decision (2026-12-28)

The user authorizes redesigning the entire interface, including wording, placement and interaction patterns, to make it simple, understandable and attractive. Preserve all previously agreed functionality. Complete the redesign before the full audit and repeated acceptance. Existing roadmap and deferred final V1.0 acceptance remain in force. No APK request was authorized by this decision.

## Design rules

- Map-first: primary navigation actions immediately visible; secondary functions accessible through clearly named, grouped menus. Keep the configurable map shortcut, crosshair, position, layer selector, track status and data panel.
- Consistent Material palette for both existing light and high-contrast dark modes. No automatic theme or network policy changes.
- Make normal operations visible, group advanced options and explain their actual behavior. Do not silently change preference defaults, storage formats, sensor activation, permissions or routing semantics. Keep destructive operations explicitly confirmed.
- Prefer readable labels, large touch targets, adaptive rows and vertical scrolling. Check portrait, landscape, large fonts, keyboard, accessibility and offline use on device.
- Notes use the existing default live editor revision; retain raw source, complete reader and dual view as additional modes, checklist editing, attachments, links, history, import/export and recovery.

## Implemented broad first pass

Source and CI checkpoint 7ad4a7c5b2570ad205aaa6900e331a1859eb8b96 (47 commits, 37 changed files versus d9a6149). No application build in this pass.

| Surface | Change | Preservation |
|---|---|---|
| Regular map, portrait/landscape | Six possible bottom controls, matching layout in both orientations | Search, route planner, saved places, menu, position, configurable shortcut; weather and instruments moved to menu; navigation/planning-specific controls unchanged |
| Main menu | Grouped field tools, offline data, map actions, application; direct astronomy and notes | Existing download badge, track action, QR, share, lock, settings; no added network or background activation |
| Layers | Full-width vertical switch rows | Existing layer enumeration, state, callbacks, outdoors theme restart, contour notice |
| Settings | Three top-level categories; grouped map appearance, navigation, power and shared workspace | Existing keys, types, functional attributes, fragments and routing intent |
| Live instruments | Orientation, measurements, time, altitude and environment sections; full sensor explanation in help action | All existing sensor readings, quality, calibration and tools |
| Timer, stopwatch, step counter, geodesy | Shared Material buttons and cards, clearer numeric readouts, explicit configure, persistent input labels | Existing calculations, alarm permission/scheduling and service behavior |
| Routing | Three-row point actions, distinguished calculation, mixed leg/result cards | Existing route IDs, callbacks, ordinary/mixed modes, recovery, preview, save and journey |
| Track recording startup | Collapsible optional sensor list with selected count; existing sampling inputs stay visible | Same four sampling modes, seconds/meters/accuracy and all measurement bits |
| Saved places/tracks | Clear screen title, bigger controls, aligned action rows, header constraints | Existing visibility, sort, drag, add, import/export, notes and object actions |

Actual lightweight CI run 52351052678 / job 161918514695 succeeded at exact source checkpoint: 69 original keyed preference entries preserved with original functional attributes across six XML screens; 33 new UI labels present once in EN/RU; source checks for map/menu, routing, layers, saved objects and chart regression; 203 pure Java tests, 39 pure Java classes, 204 workspace/notes string references. The source inventory is not an exhaustive audit of the application's feature set. Android UI compilation, runtime rendering and accessibility are not proven by this check.

## Second pass: search, map management, object cards and map readout

Source checkpoint 6f663e9931c5779c5964280d7e09b0cec9ce6b06 (25 commits, 22 files versus 0faf1b6). Search retains query/back/clear/progress/voice controls, category/history tabs, suggestions, opening hours, addresses, distance, show-on-map, contact-address and download suggestion actions. Results have a full-width title/address and a separate compact metadata row that is hidden when empty; search bar remains visible and the pager takes the actual available height. Map downloader now has a labeled Add maps button below the list rather than an overlaid plus; the existing available-maps callback, download/update/retry/cancel/check actions and their visibility rules are retained, with bottom inset assigned to the lowest visible action. Place preview separates full-width title from QR/share/close/direction/compass actions; all original view IDs are retained, coordinate text wraps more, note and saved-track controls use the existing Material secondary style, and place-page action rows are single accessibility targets. Map information panel retains all 18 existing fields and the existing subscription/configuration logic; uses normal text with bold measurement values and pairs readings only when they fit the configured maximum width. No data formats, calculations, network policy or sensor demand behavior intentionally changed.

Lightweight CI run 52353616788 / job 161927305869 passed at the exact source checkpoint: 203 Java tests, 39 pure Java classes, 69 preserved keyed preference entries, 35 localized UI labels and 204 notes/workspace string references. Source check now also covers search view IDs/actions, pager and fixed toolbar, map-download action hierarchy/callbacks, place view IDs, coordinate/QR/compass actions, saved-track buttons, and the 18-field map panel inventory. This is not Android compilation or proof of rendering/touch/inset behavior. Check place preview height, long labels, landscape, search keyboard, map download bottom actions with each visibility combination, and map panel width on device. No APK request.

## Third pass: object editing, track reports and elevation graphs

Source checkpoint 356bdd5ba89a4d4c3a62c87b4a5ad121fd52e68b (15 commits, 15 files versus a86b2af). Bookmark/track editor now has a labeled Save action in the toolbar, a scrollable keyboard-aware form, full-width list selector, a labeled color selector, and multiline description. Existing name clear, save, category move and note metadata protection callbacks retained. Fixed track color picker comparison against the pending color instead of the original persisted color, so selecting the original color after trying another works; guard against a missing track during editor initialization.

Track profile shows the graph selector beside the graph, two rows of ascent/descent/maximum/minimum statistics instead of four narrow columns, and explicit zoom reset via fitScreen without recalculating samples or explicitly clearing selected point. Chart grid color uses the current theme's axis color. Existing source/measurement graphs, distance/time axis selection, chart touch, point and location callbacks remain. Hide stale track controls when selection becomes a non-track, check active track and resumed fragment when choosing a graph. Detailed statistics use scrollable tonal cards for geometry, recorded and estimated time, speeds, and explicit rests. Measurement report has a card for every recorded field, retaining sample counts, range/mean for non-cyclic fields, source and quality flags, and help on interpretation. No native algorithms, thresholds, units, storage formats or sensor collection changed.

Lightweight CI run 52355341125 / job 161933226638 completed successfully at exact source checkpoint: 203 pure Java tests, 39 pure Java production classes, 69 preserved keyed preference entries, 40 localized UI labels and 204 notes/workspace string references. UI source checks now cover object editor stable IDs and handlers, note metadata preservation, elevation statistics and chart callbacks, graph types and analysis/measurement report fields. These checks do not compile Android UI or establish visual usability. Verify keyboard and long descriptions, saving/moving/choosing colors including reverting to the original, profile height and zoom reset, current-position marker, all available graph types, report scrolling and both themes on device. No APK request.

## Remaining redesign before full audit

Continue with astronomy and remaining instrument/diagnostic screens, QR exchange and coordinate dialogs, shared workspace dynamic rows, notes complex live rendering and visual consistency, remaining place detail layouts, navigation guidance and landscape/tablet layouts. Recheck object editors and track reports/graphs during full audit. Recheck search, downloader, object cards and map information panel in the later full audit. Keep placeholder weather functionality accurate until the weather milestone. No need to invent future features during UI-only work.

Then conduct full source/functional preservation audit against the approved roadmap and the last working APK b4d533ed, compile an explicitly authorized WebBeta ARM64 checkpoint, run native/Android and standalone regressions, resolve the previously stalled full Lint check, and repeat device acceptance. Include light/dark, portrait/landscape, fonts, touch/keyboard, permissions, offline, storage/sync, routing/track, notes/archives and regressions; previously deferred multi-device/fault/outdoor deep tests remain for V1.0 unless the user changes that decision. Do not mark unexecuted tests passed. V1.0 offline in-app usage guide remains mandatory.
