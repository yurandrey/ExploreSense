# ExploreSense V0.2 — development checkpoint

V0.1 accepted by user on 25 December 2026. Start from tested ARM64 WebBeta commit `f0ce3da593be667c24f900c931ab89fd92cb9ffe`, workflow run 51684403817 (successful on attempt 2). Preserve the tested baseline; no new APK is needed for documentation-only updates.

## Carryover requirements

- Fix visible green downloaded-region fill flicker during zoom. Investigate actual tile generation transitions first (blank frame versus double alpha). Keep polygon alignment, coverage visibility, labels, download/delete refresh and the storage owner-thread startup fix intact. Add a focused regression check before acceptance.
- Add an Advanced settings master switch for debug functions, off by default. Hide optional debug-only entries when disabled. Do not remove normal user-facing functionality, positioning, crash report clipboard access, or explicitly requested network diagnostics. Avoid unnecessary diagnostic work where possible, without changing ordinary functionality.
- Remove GNSS diagnostics from quick access; place it in Positioning settings, with debug visibility as appropriate.
- Remove data panel controls from quick access; retain Interface settings and the existing tap-to-configure behavior of the visible panel. Respect touch lock.
- In the QR quick-access group retain scan only. Remove quick-access creation actions; preserve creation from selected point/bookmark cards. Do not remove unrelated core map actions.

## External-device API gate — deferred until before V0.8

User decision, 25 December 2026: before implementing the full external sensor subsystem, design and review a simple, functional, device-independent API. No measurement consumer may depend on a particular receiver, vendor, model, transport or wire protocol. Define and approve the contract and conformance tests first. The existing NMEA/SPP diagnostic prototype can remain, but no full device-manager/transport expansion or navigation integration until the API contract is agreed. See EXPLORESENSE_SENSOR_API.md.

## Main V0.2 workstream

Continue the agreed sensor and measurement subsystem: internal sensor inventory, magnetic/true heading, pressure/barometric altitude, GNSS/network source and quality, explicit data freshness and missing values; expose useful readings through the configurable panel and appropriate instrument screens. Introduce a shared source-aware measurement model, calibration where appropriate, and lifecycle-safe subscriptions. Avoid creating a parallel location stack or recording data without explicit consent. External sensor API design and full integration are deferred until immediately before V0.8 by user decision; existing Bluetooth SPP diagnostics are retained but not hardware-validated. USB/BLE/LAN and external position integration still pending; do not mark as implemented.

## Acceptance and release discipline

Use unit tests and static checks during implementation, checkpoint builds only by explicit request. Regression-test the moved settings and QR/panel entry points, debug visibility, sensor availability, missing/stale readings, and coverage zoom transitions. Physical satellite reception, external receiver tests and map update checks remain deferred until suitable conditions/equipment/update are available. Privacy constraints unchanged: no telemetry or account upload, only intended map network operations and OS positioning; local-only diagnostics and user-initiated exports.

## First implementation checkpoint

Quick access now has direct QR scanning instead of the creation submenu, no GNSS or panel controls. Point-card QR and panel tap-to-configure remain unchanged. GNSS diagnostics moved to Positioning and coverage diagnostics remain in Map appearance; both are visible only with the new default-off Advanced debug switch. File logging is also gated by that switch at SDK startup and stopped on disabling it. Normal network monitor, crash report clipboard and custom map server remain available. Lightweight diagnostic counters have not yet been gated; that requires separate review of rendering and location dependencies.

Added normal (non-debug) Phone sensors inventory under Positioning for Android default accelerometer, gyroscope, magnetometer, barometer, ambient temperature, humidity and light sensors. Shows availability and reported range/resolution/minimum delay; no active sampling or persistent recording. This is the first internal-sensor step, not the full measurement service. No new external-device implementation before API agreement. Coverage flicker investigation remains pending. Static inspection only; no build requested.

## Internal measurement foundation

Added experimental immutable scalar readings with canonical units, source, monotonic timestamp, optional uncertainty and derived flag. This is an internal prototype and does not approve or finalize the external-device API. PhoneMeasurements shares the latest observation per quantity, registers environmental sensors only while subscribed, and acquires the existing orientation sensor independently of location demand. True heading uses Android GeomagneticField with a recent existing location (no additional location request); no true heading without suitable position. Pressure altitude is ISA standard 101325 Pa, not calibrated MSL altitude. No storage or network. Added pure JVM formula/validation tests, not yet run. UI integration follows; no build requested.

## Live internal instruments and map panel

Added Positioning > Live instruments and seven optional fields in the existing map data panel (magnetic/true heading, pressure, standard pressure altitude, ambient temperature, humidity, light). Both share the app-owned internal measurement service. Subscription changes preserve unchanged active sensors and close on pause, hidden panel or view destruction. Default panel field selection remains unchanged; existing backup schema accepts new field IDs via the enum. Heading older than 5 s is withheld; older environmental readings are marked last reading rather than silently treated as fresh (on-change sensors may not emit while steady). Missing or unsupported sensors show a dash. The live screen displays event age. No calibration UI or direction-to-target yet. No external-device additions or build.

Environmental scalar sensor validation does not require the HAL accuracy status, which is not specified for these sensor types; physical range/finite value checks still apply and uncertainty remains unknown. See https://source.android.com/docs/core/interaction/sensors/hal-interface and https://source.android.com/docs/core/interaction/sensors/sensor-types. Compass reports the Android qualitative accuracy status separately (not a degree error bound), and invalid/old orientation is withheld. Static resource/callback checks and numerical reference check completed; no Android build or JVM task run.

## Barometer calibration

Separate calibrated altitude (optional panel field) and standard ISA pressure altitude. User can enter a local QNH reference 800–1150 hPa or derive a reference from known MSL elevation −500…11000 m and a phone pressure observation no older than 5 seconds. Both use the same ISA tropospheric approximation; no implicit GNSS calibration or substitution for GNSS/DEM. Store only local reference and calibration date, no coordinates; keep the weather-dependent calibration out of portable archives, and provide explicit reset. Display reference and date, warn about weather/temperature. No automatic expiry; actual accuracy depends on conditions. Calibration math tests added to existing InstrumentMathTest. Build not requested.

## Compass to a selected point

Reuse the existing full-screen DirectionFragment and add an explicit point-card action even when current position is unavailable (not for tracks or My Position). Display straight-line distance via existing native formatter, true initial great-circle bearing, phone true heading, and relative arrow using the common measurement service. Require location age <=30 s, fresh true heading, and target distance outside horizontal position uncertainty. Undefined/coincident/antipodal directions are withheld. Poll visible screen at 5 Hz, release demand on pause. Spherical bearing and native distance formatting are approximate; compact place-page preview arrow remains upstream behavior. No route changes, no location requests beyond existing provider. Added tests for cardinal directions, antimeridian, uncertainty and undefined coordinates. Build and phone checks pending.

## Coverage zoom and debug panel

Added optional integer draw zoom field, visible and selectable only with debug functions enabled; preserve selection when hidden. The map appearance slider chooses inclusive max coverage draw zoom 1–17 (default 9). Shared atomic native policy is consulted by tile reader, framework coverage callback and renderer. Read coverage using actual tile zoom rather than clipped MWM zoom. Persist setting under ExploreSenseDownloadedAreasMaxZoom and invalidate tiles on changes. Range bounded to data-generation upper scale for performance; no alteration to coverage blending/transition yet. Portable archive retains panel field selection; threshold backup pending. No new build.

Coverage maximum zoom is now included in settings archive v2; v1 imports remain supported and retain the existing coverage threshold. Debug field selection is stored even when hidden, without changing the debug switch. See EXPLORESENSE_WEATHER_PLAN.md for a proposal for offline regional weather and automatic barometer reference; implementation of networking, storage and weather mode is deferred until the relevant stage. No new build.

## Comprehensive diagnostics (requested)

Debug-only Positioning > Measurement diagnostics added: all static Android sensors (including multiple instances of a type), raw vectors, vendor/type, range/resolution/power/min interval/reporting mode, actual event count/rate/age and Android status. Subscribe only to one selected continuous/on-change sensor while resumed; show unsupported trigger or permission cases without requesting new permissions. Existing GNSS callback now retains a detailed status only during the screen, including constellation, SVID, C/N0, azimuth/elevation, frequency when available and E/A/U flags, plus TTFF. Provider fixes are captured before filtering only while this screen is visible, one latest copy per provider, cleared on exit. Includes horizontal/vertical accuracy and MSL altitude on supported Android versions. Lists OS providers but does not independently request each or infer fused source. Future: sky plot, C/N0 bars, short in-memory graphs, raw GNSS/NMEA/DOP when available, explicit per-provider test sessions, external source diagnostics after generic sensor API approval. No logging or networking added. Build not run.

User approved full Ventusky-inspired weather scope and requests automatic altitude correction from positioning, with desired absolute MSL error ±20 m. See weather plan. Added pure Java AltitudeReferenceFilter prototype and two tests in InstrumentMathTest; no automatic calibration activation until independent MSL provenance and pressure pairing are implemented and tested. Weather networking and graphical layers remain pending. No new build.

## Per-source diagnostic pages and weather shortcut

Measurement diagnostics is now an index, with a separate page for each listed positioning provider, a satellite-signal page, and one page per physical/virtual Android sensor instance. Opening a sensor subscribes only to that sensor; leaving stops it. Provider pages show received samples from that provider, not an independently activated provider; report waiting state, actual interval/counts, accuracy, age, coordinates, speed and course, altitude reference where available. Root does not collect detailed fixes. Sensor index and identity are checked on fragment restoration. External diagnostics will be integrated after API agreement. Weather shortcut in normal map bottom row in portrait and landscape opens an explicit development placeholder. See weather plan for revised relaxed reference estimator. No build.

## Vertical speed

Added barometric vertical speed in the live instruments and optional panel fields. Fit an altitude slope by least squares over up to 8 seconds of pressure events, minimum 3 samples spanning 2 seconds; reset on gaps over 3 seconds, show missing when stale. Use standard-pressure altitude so manual calibration changes cannot create artificial climb. No recording; bounded in-memory samples only while the field is subscribed. Weather drift and sensor noise remain limitations. Added pure-Java tests for irregular sampling, stationary, descent and stale/gap behavior. User clarified that external API design is deferred until the transition to V0.8; internal measurement work is not the final external API. No new build.

## Diagnostic plots

Satellite page now includes azimuth/elevation sky plot and C/N0 bars (strongest 16 signals, full text list remains). Filled markers indicate used in fix, outlines otherwise. Plot withheld if status older than 10 s. Sensor pages show independent raw channel plots, first four channels, last 60 s, at most 601 samples and 10 Hz; all raw values remain in text. Time spacing uses monotonic timestamps, gaps are not interpolated, buffers clear on pause. Per-source pages unchanged. No disk recording or network. No build.

## Experimental automatic altitude integration

External API design explicitly deferred until before V0.8. Added separate automatic corrected altitude field; manual and ISA altitude unchanged. While the field or live instrument screen is subscribed, use only accepted AndroidNativeProvider GPS fixes with altitude, reported vertical uncertainty <=30 m and no mock flag. Android API 34+ converts a private Location copy to MSL using local AltitudeConverter on the serial storage worker when necessary; no extra positioning requests or network. Fused or network fixes are excluded because independence from barometer is unknown; GPS HAL independence cannot be proven solely from provider label. Pair pressure with fix before async conversion, reject stale samples and late callbacks after subscription ends. Robust reference estimator from prior stage; max reference change 5 Pa/s after first estimate. Provisional state, held reference after 30 s, expiry after 10 min. No correction persistence, no manual overwrite, no claimed ±20 m guarantee. Android <14 and devices without usable direct GPS show missing; offline geoid for older devices and weather correction remain pending. Two pure Java tests added. Android build and real GNSS test pending. See https://developer.android.com/reference/android/location/altitude/AltitudeConverter .
