# ExploreSense V0.2 — development checkpoint

V0.1 accepted by user on 25 December 2026. Start from tested ARM64 WebBeta commit `f0ce3da593be667c24f900c931ab89fd92cb9ffe`, workflow run 51684403817 (successful on attempt 2). Preserve the tested baseline; no new APK is needed for documentation-only updates.

## Carryover requirements

- Fix visible green downloaded-region fill flicker during zoom. Investigate actual tile generation transitions first (blank frame versus double alpha). Keep polygon alignment, coverage visibility, labels, download/delete refresh and the storage owner-thread startup fix intact. Add a focused regression check before acceptance.
- Add an Advanced settings master switch for debug functions, off by default. Hide optional debug-only entries when disabled. Do not remove normal user-facing functionality, positioning, crash report clipboard access, or explicitly requested network diagnostics. Avoid unnecessary diagnostic work where possible, without changing ordinary functionality.
- Remove GNSS diagnostics from quick access; place it in Positioning settings, with debug visibility as appropriate.
- Remove data panel controls from quick access; retain Interface settings and the existing tap-to-configure behavior of the visible panel. Respect touch lock.
- In the QR quick-access group retain scan only. Remove quick-access creation actions; preserve creation from selected point/bookmark cards. Do not remove unrelated core map actions.

## Mandatory external-device API gate

User decision, 25 December 2026: before implementing the full external sensor subsystem, design and review a simple, functional, device-independent API. No measurement consumer may depend on a particular receiver, vendor, model, transport or wire protocol. Define and approve the contract and conformance tests first. The existing NMEA/SPP diagnostic prototype can remain, but no full device-manager/transport expansion or navigation integration until the API contract is agreed. See EXPLORESENSE_SENSOR_API.md.

## Main V0.2 workstream

Continue the agreed sensor and measurement subsystem: internal sensor inventory, magnetic/true heading, pressure/barometric altitude, GNSS/network source and quality, explicit data freshness and missing values; expose useful readings through the configurable panel and appropriate instrument screens. Introduce a shared source-aware measurement model, calibration where appropriate, and lifecycle-safe subscriptions. Avoid creating a parallel location stack or recording data without explicit consent. Continue external sensor groundwork and integration incrementally; Bluetooth SPP diagnostics already implemented but not hardware-validated. USB/BLE/LAN and external position integration still pending; do not mark as implemented.

## Acceptance and release discipline

Use unit tests and static checks during implementation, checkpoint builds only by explicit request. Regression-test the moved settings and QR/panel entry points, debug visibility, sensor availability, missing/stale readings, and coverage zoom transitions. Physical satellite reception, external receiver tests and map update checks remain deferred until suitable conditions/equipment/update are available. Privacy constraints unchanged: no telemetry or account upload, only intended map network operations and OS positioning; local-only diagnostics and user-initiated exports.
