# External sensors

Approved: external GNSS and other sensors, via Bluetooth (Classic SPP and BLE), USB serial and explicitly selected LAN/TCP/UDP sources. The app must not silently scan, connect, upload or request additional permissions before a user chooses the feature. Physical satellite reception validation is deferred; development and decoder tests continue without GNSS hardware.

## Implemented foundation

- Transport-independent NMEA 0183 GGA/RMC/GST decoder and bounded stream framing. Checksums are mandatory; invalid, estimated/manual/simulated fixes are not considered valid GNSS positions. GGA altitude above mean sea level and ellipsoid altitude are separate, and GST error standard deviations are retained separately. HDOP is dimensionless, not a metre accuracy. Missing measurements are NaN, not false zeros.
- Scalar external sample model: source, quantity, value, uncertainty (optional), local monotonic receipt time. No automatic storage, no network behavior.
- JVM tests for standard NMEA examples, invalid fixes, accuracy fields, fragmentation and resynchronization.
- Reference: https://gpsd.gitlab.io/gpsd/NMEA.html (GGA, RMC, GST sentence formats).

## Next integration

A single device manager and explicit source-selection UI should own device connections. Implement Bluetooth Classic SPP and USB CDC/serial first; BLE environmental sensing with standardized characteristics and vendor-specific GNSS UART service profiles follows. LAN TCP/UDP are user-configured connections, not general HTTP. Add transport lifecycle, permission checks, bounded queues, disconnect and reconnection behavior; no automatic pairing. Device-specific transport support must be verified before claiming hardware compatibility.

Build an epoch assembler matching GGA/RMC/GST from the same receiver and GNSS time, checking timestamp, staleness and uncertainty before introducing external position into LocationHelper. Do not mix samples from different receivers or treat a recent RMC speed as belonging to a different GGA epoch. Preserve MSL/ellipsoid differences. An external device must be a selected source; native location can remain an explicitly configured fallback, with source shown in the UI. No automatic route/track use of unvalidated input. Replay synthetic/test streams only in tests or explicit diagnostic mode, never silently as a location fix.

Other sensors: pressure, temperature, humidity, wind, magnetic/true heading, elevation, distance, battery and further measurement types. Integrate with shared data panel and later track/sensor logging. Store only data required by explicitly enabled recording. Support optional source-specific calibration and uncertainty.

Full user-data archive/restore remains planned: versioned format, explicit local destination, no cached files, no OAuth tokens, no diagnostic logs by default, preserve bookmarks/tracks/settings, validate before restore, no silent overwrite.

## Epoch assembler

Implemented per-session NmeaEpochAssembler for exact millisecond UTC epochs, with a 750 ms assembly deadline, midnight wrap, duplicate/out-of-order rejection and disconnect reset. Contradictory validity or positions differing by more than 15 m suppress the entire assembled epoch. Missing GGA/RMC/GST measurements remain NaN. No automatic fallback or Android Location injection yet. Leap-second epochs are withheld, and a long-disconnected receiver must start a new session. Tests cover same-epoch joining, isolation, invalid fixes, midnight and disconnect.

## First physical transport: Bluetooth Classic SPP diagnostic

Settings > External devices opens a receive-only connection to an explicitly chosen device already bonded in Android. Uses secure RFCOMM SPP service UUID, no discovery, automatic pairing, device persistence, writes or automatic reconnect. Android 12+ connection permission requested only after pressing Connect. A worker thread reads bounded chunks and the session retains only the latest assembled fix and counters. The connection is closed on leaving the screen; it cannot yet drive map location, recording or navigation. Android API reference: https://developer.android.com/reference/android/bluetooth/BluetoothSocket. USB, BLE and local network transport remain pending. Hardware and compilation not yet verified.

## Mandatory design gate (V0.2)

Before developing the full external sensor subsystem, design a simple and functional device-independent API and agree its contract with the user. Measurement consumers must not depend on device models, transport or vendor packet formats. Existing SPP/NMEA diagnostics are a prototype only. Future transport and protocol adapters implement the common API; do not extend the prototype into the full subsystem before this design gate. See EXPLORESENSE_SENSOR_API.md.
