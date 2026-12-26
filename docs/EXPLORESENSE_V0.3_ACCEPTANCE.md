# ExploreSense V0.3 — acceptance

Date: 2026-12-26. User explicitly proposes closing stage 3 and moving new refinements to stage 4. Accepted checkpoint: `674c4ba637a01fa84e3b73df3ea6c244516b265a` (WebBeta ARM64). Working branch: `v0.0-baseline`. CI run [51865821150](https://github.com/yurandrey/ExploreSense/actions/runs/51865821150), attempt 1, all three jobs SUCCESS; native 28/28, configured app/SDK Java tests passed, Lint passed with existing warnings/baseline exception, UI source checks passed. APK artifact [17880298330](https://github.com/yurandrey/ExploreSense/actions/runs/51865821150/artifacts/17880298330), 94,105,533 bytes.

## Device acceptance — user report, 33/33 passed

### General (3/3)
- Launch and previous data preservation.
- Uniform bottom button shape.
- New locations of settings, notes, astronomy and speedometer.

### Instruments (7/7)
- Smooth ordinary compass.
- Both target arrows agree.
- Three-axis inclinometer and electronic level.
- Reset active step counter.
- Tap timer readout to configure.
- Background step counting and timers.
- Astronomy visualization, animation, calendar.

### Notes (7/7)
- Create/edit.
- Nested folders and move notes.
- Assign note to favorite point and route.
- Edit the same text from notes and object card.
- Show assigned objects in note.
- Unlink and protection against deletion of linked notes (user now requests changed deletion policy in V0.4).
- Long notes.

### Routing (12/12)
- Separate route construction button.
- Sequential point append via bottom-right button.
- Edit intermediate points.
- All four modes.
- Preserve viewport on mode changes.
- Mixed route calculation.
- Removal of former fixed point-count cap.
- Walking connectors for gaps >10 m.
- Original CoMaps elevation chart and touch gestures.
- Step transitions.
- Rerouting on deviation.
- Save and restore after restart.

### Backup (4/4)
- Manual ZIP creation/restore.
- Notes, folders and object references preserved.
- Automatic backups.
- Legacy archive compatibility.

These are user-reported device results, not independently repeated hardware measurements. User additionally requests seven changes for V0.4 (see plan). They do not block V0.3 acceptance. No source changes and no rebuild on stage closure. Retain the accepted source commit as regression baseline.
