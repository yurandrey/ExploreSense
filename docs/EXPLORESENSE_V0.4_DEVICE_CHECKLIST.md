# ExploreSense V0.4 — device acceptance in two passes

User approved consolidated ARM64 WebBeta build on 2026-12-26. Indoor positioning is available on the test device. V0.4 stage acceptance uses groups A and B indoors; group C is explicitly deferred to final application acceptance, not waived. Mark any indoor case that cannot be exercised as deferred or untested, never passed by assumption.
Use a test folder and back up existing user data before destructive tests. Do not select real user notes or pending recordings for discard tests.

## A. Indoors, no location fix required

- A01 Startup/update over V0.3; existing maps, notes, favorites, tracks and settings survive. Offline map and UI work.
- A02 Notes in Favorites; create, edit title, rename, assign/unassign, delete linked test note; linked objects and descriptions remain.
- A03 Inclinometer on flat table, on edge, rotated 180 degrees; level and signs consistent.
- A04 Astronomy: solar event labels, drag chart, playback, Polaris numerical information; no Polaris curve.
- A05 Ruler: build, tap map without mutation; insert intermediate point explicitly; other routing modes remain usable.
- A06 Pedometer reset to zero and paused, no counting until explicit start.
- A07 Select each track recording mode, interval, distance, accuracy and measurement mask; close/reopen settings; backup and restore on test data.
- A08 Import docs/test-data/ExploreSense_V0.4_indoor_test.gpx; test stats, all segments, both sensors and explicit rest, original elevation.
- A09 Graph zoom/pan, selected point and map marker in both directions. Check selected point at 60.0101 N, 25 E; no false marker at a missing measurement or across segments.
- A10 Export/import A08 in GPX, KML and KMZ separately; compare points, geometry, property data, stop and stats after reopen.
- A11 Old GPX/KML without timestamps or height; no invented speed or altitude; saved routes and ordinary profile remain usable.
- A12 Switch tracks and non-track place pages; rotate device and reopen; no crash or stale marker.
- A13 Barometer, standard and manually calibrated altitude, vertical speed on stairs if available; missing sensors show unavailable.
- A14 Existing V0.3 essentials: map controls, themes, location controls, navigation, QR, backup and offline startup.

## B. Indoors with available positioning

- B01 Start recording, notification, pause/resume, start/end rest, explicit save; check correct segments.
- B02 Screen off/background, return; recording only while explicitly active.
- B03 Pause and rest while stationary; no new points during pause/rest; no unexpected restart.
- B04 Force-stop during a sacrificial test recording (Android app settings), reopen, explicitly resume or save; pending data retained. Test discard separately.
- B05 Missing/stale position, no accepted fix, permissions revoked; no invented coordinates; controls remain usable.
- B06 All four time/distance modes with actual movement if possible; minimum two points in each retained segment.
- B07 Select pressure/light and other available sensors; record, pause and save, verify actual recorded fields. No mock location accepted by production sampling.
- B08 Check missing altitude and speed; data remains missing, not zero. Test singleton warning with short test recording.

## C. Final application acceptance — deferred outdoor GNSS tests

- C01 Known walking route, all four policies; compare accepted points, geometry, length and speed.
- C02 Pause then move elsewhere, resume; no artificial connecting line or distance; check rest markers.
- C03 Auto barometric reference: independent GNSS MSL + fresh pressure, observe tracking/held/unavailable; only TRACKING archived in new records.
- C04 Walk with screen off; compare timing, accuracy, notification, position after unlock; assess energy use separately.
- C05 Offline GNSS and loss/recovery; no internet requirement beyond platform positioning behavior. Compare with reference if available.

## Indoor fixture — expected values

Synthetic data, not a real journey. Location is only a test coordinate. No GPS required.

| Quantity | Expected |
|---|---:|
| Points / segments | 7 / 2 |
| Edges with valid time | 5 / 5 |
| Length | approx. 33.36 m |
| First-to-last UTC | 140 s |
| Between segments | 90 s |
| Recorded intervals | 50 s |
| Estimated moving / slow | 30 s / 20 s |
| Average timed / moving speed | approx. 2.40 / 4.00 km/h |
| Maximum edge-average speed | approx. 4.00 km/h |
| Explicit rest | 1, 90 s, anchor 60.0002 N, 25 E |
| Original known altitude | 6 points; 0 to 22 m; one missing; ascent 2 m |
| Pressure | 7 samples, 98600 to 100000 Pa |
| Light | 6 samples, 10 to 150 lx; missing at t=20 s |
| Graph time span | 0 to 140 s |

No connecting line between segments. Original altitude does not bridge the missing point at t=20 s. Pressure graph has a break at 30..120 s, light additionally breaks around 20 s. Stationary fixes at t=0/10 and t=130/140 must survive export and import. At a repeated coordinate, map-to-graph may be ambiguous; time graph can distinguish samples.

Fixture XML/point counts, metadata association shape and expected times/distance calculated independently; application import/round-trip and screen tests pending. GPX/KML native regression tests registered in CI; full build and acceptance not yet performed.
