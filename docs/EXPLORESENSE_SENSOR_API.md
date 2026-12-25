# ExploreSense sensor API — initial design proposal

Status: deferred draft, not a released API or implemented subsystem. Per user decision, resume design immediately before V0.8, not during V0.2. The approved device-independent contract remains mandatory before full external-device development.

## Goals

One measurement interface for internal and external sources, independent of physical device and transport. A barometer, GNSS receiver or meteorological station can be replaced without modifying the map, instrument screen, recorder or navigation consumer. Keep the public interface small. Device-specific code belongs in adapters only.

## Layers

1. Transport: Bluetooth Classic, BLE, USB, TCP/UDP, Android sensors. Owns permissions, connection, cancellation, timeouts and byte transfer. No map or instrument logic.
2. Protocol adapter: NMEA, standard BLE characteristics, vendor formats or a future documented ExploreSense wire protocol. Converts input to the common measurement contract. No UI dependency.
3. Measurement service: source registry, latest valid sample, subscriptions, freshness, explicit source selection, calibration and source state.
4. Consumers: panel, instrument screens, navigation and optional recording. Use the same API regardless of adapter.

## Candidate minimum interface

Illustrative signatures, not finalized Java or a wire format:

- listSources(): available and configured sources with opaque local ID, human-readable label, capabilities and state.
- connect(sourceId), disconnect(sourceId): explicit user-requested lifecycle, cancellable asynchronous operations. Internal sensors can be activated by subscription.
- latest(sourceId, quantity): immutable reading or an explicit missing state.
- subscribe(sourceId, quantities, requestedInterval, listener): returns a closeable subscription; bounded latest-value delivery, not an unbounded queue. Requested intervals are hints, not guarantees.
- selectSource(quantity, sourceId): explicit per-measurement source policy; no hidden switch to an external receiver.

Adapters publish observations and state through an internal sink. UI code does not invoke device commands. Optional configuration/capabilities may be introduced separately, not required for every device.

## Measurements

Each observation includes a source ID, quantity and unit (canonical SI where applicable; degrees for headings and geographic coordinates), monotonic receipt time, optional source measurement time and uncertainty, validity and provenance. Missing values are not zero. Distinguish invalid, unavailable, stale and disconnected. Maintain coherent GNSS fixes as a single record (latitude/longitude, optional ellipsoid/MSL altitude, speed/course, accuracy, satellite count and fix quality); do not merge unrelated epochs or sources. HDOP is not accuracy in metres. Magnetic heading, true heading and course over ground are separate quantities. Preserve raw readings where calibration is applied. Source IDs must not expose MAC addresses or other device identifiers to consumers.

Freshness, coordinate validity and calibration belong to the common service and quantity-specific policy, not arbitrary vendor strings. Keep timestamps in local monotonic time for age; UTC may be supplied separately, never used as a substitute for receipt age. Explicitly signal capabilities that the source lacks.

## Privacy and reliability

No automatic external scanning or connection, cloud account, device telemetry, remote discovery or upload. No recording unless explicitly selected. Read-only data path by default; future commands require their own documented capabilities and user authorization. Bound frame lengths, queues, input rates and cached data. Close subscriptions and transports deterministically, distinguish reconnect sessions, reject stale or malformed input, and keep a configured fallback policy explicit. Preserve existing native positioning until external GNSS passes its validation gate.

## Approval / conformance gate

Before full implementation: finalize the data types, source lifecycle, unit/validity rules, error and cancellation semantics, subscription threading and source-selection policy. Demonstrate equivalent consumer behavior with two synthetic adapters using different transports or formats, including missing fields, stale samples, reconnect, out-of-order data and unsubscribe. Agree whether a public interoperable wire protocol is required in addition to the application API. Existing standard protocols should remain usable through adapters; no custom hardware or mandatory proprietary protocol.

The proposed common API is an internal application contract; external interoperability and any on-device JSON/binary protocol remain design questions, not established requirements. Full external-device development remains gated on agreement.
