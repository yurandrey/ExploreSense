# ExploreSense V0.5 — approved API architecture (2026-12-30)

All decisions below were approved by the project owner. They supersede the
previous deferral of Sensor API design until V0.8; physical external-device
drivers remain in V0.8. No fourth top-level API is required.

## Boundaries and implementation order

* Core API: typed C++23 commands, queries, immutable state snapshots and
  events, typed errors, capabilities and versioned contracts. UI owns only
  presentation state; core owns route, track, timer, download, sync, settings,
  note and instrument sessions. Long operations have IDs, progress,
  cancellation where safe, terminal results, and bounded resource budgets.
* Platform API: dependency-injected clock (UTC and monotonic with epoch),
  storage, restricted networking, transport, scheduling, permissions,
  notifications, device capabilities, power, graphics and system services.
  Reuse inherited native Platform, Reader/Writer, storage and scheduler
  interfaces via adapters; no unrestricted alternate HTTP route.
* Sensor API: independent typed data-source registration, connection state,
  provenance, calibration, units, clock mapping, quality, freshness and
  explicit unavailable state; transport-independent decoders. Built-in phone
  sources, external USB/serial/BLE/local-network sources, recorded/simulated
  and derived sources all use the same validated ingestion path. Support
  manual/automatic selection, quality-based priority, hysteresis, fallback
  and simultaneous sources. Never mix incompatible frames or datums or
  silently substitute zero. Design and virtual providers now; physical
  external drivers V0.8. Support existing protocols (e.g. NMEA/UBX as
  applicable) and an openly documented compact custom protocol for DIY
  devices. Wire format to be designed, not committed to yet.
* Use explicit units (metres, m/s, radians, Pa, K; WGS84 geographic
  coordinates with angular unit explicit; named height datum; quaternion
  convention/frame; UTC and monotonic intervals). Existing module contracts
  with degrees/Celsius stay at adapters, not silently reinterpreted.
* Source timestamps map into the local clock epoch. Remote clocks and UTC
  are never implicitly treated as local monotonic time. Clock resets,
  disconnects and subscription generations invalidate affected state.
* Android JNI and later native desktop frontends use the same Core API.
  No mandatory local server, HTTP API, IPC or JSON in the production
  in-process path. C ABI only when needed. Do not promise binary ABI
  stability before release. CLI uses the actual production API; JSON is
  appropriate at scenario input/output boundaries, not in hot sensor paths.
* APIs evolve in executable vertical slices, not large unimplemented
  interface inventories. Keep existing Framework, routing/search/storage,
  Drape and bookmark/track implementation. Replace Java duplication only
  after native integration and verified parity. Dependency direction must
  remain acyclic. No new desktop UI during V0.5.

## Resilience, diagnostics and tests

Use centralized logical state and operation coordination, with explicit
thread/ownership/lifetime rules. Bounded queues, backpressure, operation
cancellation, no callbacks under locks, and revalidation before side effects.
Reuse the existing engine scheduling mechanisms when possible. Storage
contracts distinguish atomic publication, durability and provider
capabilities; preserve data on failure, journal incomplete operations and
recover safely. Local automatic recovery history/backup is separate from
sync, with bounded retention and explicit restore; no silent deletion of
corrupt user data. Concrete retention and storage budgets remain to be set.

Local diagnostics in settings: bounded structured events, source status,
performance, errors, crash information and explicitly exported diagnostic
archive; no telemetry or automatic upload. Raw measurement capture and
replay are user-accessible, off by default, local-only, bounded and
explicitly exported. Record timestamp/frame/source metadata, not just values;
capture before filtering with privacy controls. Production builds must not
accidentally enable simulated measurements. Replay and fault injection must
be explicitly isolated from ordinary navigation.

TestPlatform: virtual monotonic/UTC time, separate device storage, shared
workspace, scripted network, source simulation and replay, deterministic
fault injection, reproducible seeds and scenarios; multi-device conflict and
crash/restart tests. Run real algorithms and API paths, not copies. Test
contracts against each adapter, normal/invalid inputs, cancellation, races,
recovery, end-to-end scenarios, regressions, fuzzing, sanitizers (ASan,
UBSan, TSan where applicable), coverage and architecture checks. Every defect
gets a reproducer when feasible. UI, hardware accuracy, real radio/GNSS,
OS lifecycle/permissions/background delivery and actual GPU remain separate
device/adapter acceptance; no claim that headless tests replace those.

Definition of done for each feature: shared implementation where appropriate,
documented API contract, headless behavior where possible, normal/edge/fault
tests, integration tests, actual adapter parity before removing old code.
Measure scenario coverage, not just line or assertion counts.

## Existing engine audit and reuse

Initial targeted source audit: libs/map/framework.hpp exposes GetStorage,
GetSearchAPI, GetBookmarkManager, OnLocationUpdate and Drape lifecycle;
SaveRoute explicitly depends on initialized Drape. libs/platform/platform.hpp
has path/read/storage/network status and RunTask scheduling (including GUI
thread); it is not itself an injectable test platform. Do not pretend every
Framework method can run headlessly. Extract/adapt actual engine dependencies
case by case. terrain/terrain_io_adapters.hpp already abstracts readers and
staging writers, and instruments/instrument_math.hpp has explicit timestamps
and source identities. Use them, with conversions at boundaries. Existing
workspace revision graph and resource policy remain the source of truth;
resource provenance and replica capacity still need porting.

## First implemented slice

libs/exploresense_api contains three interfaces: IClock (first Platform
port), IPressureIngress (first Sensor port), IPressureCore (first Core
port). A concrete PressureRuntime implements both sensor ingestion and
core queries, invokes the existing instruments::VerticalSpeedEstimator,
and never calls UI or operating-system code. The slice supports concurrent
registration of up to 64 sources, explicit selection, source connection
tokens, typed pressure in Pa, optional uncertainty, clock epochs, freshness,
duplicate/out-of-order and future sample rejection, and reset on selection,
disconnect, invalid clock or epoch change. Only selected-source samples
feed the estimator; no historical samples are silently replayed on switching.
No automatic ranking or physical connection implementation yet.

All methods must be serialized by the owning executor. Source tokens are
runtime-instance-local; the owner must stop old callbacks before destroying
the runtime. A clock epoch change revokes all source sessions and clears
measurements. Invalid clock returns unavailable; no work continues until a
valid reading. Caller must explicitly reattach sources. Test source
registration is not a production permission mechanism. Initial interface
version is experimental 0.1. No frozen ABI.

The portable test clock and pressure scenario execute the same runtime as
the first core client. This is a pressure-only vertical slice, not the
complete APIs, task scheduler, CLI scenario engine, recording format, backup,
network simulation or Android integration. Next: broaden contracts
incrementally and add test adapters, then route remaining module migrations
through the approved API boundaries. Keep APK request marker unchanged.

## Task lifecycle slice (experimental API 0.2)

Core exposes ITaskCore (immutable copied snapshots, cancellation, terminal
record acknowledgement). TaskCoordinator is a serialized state machine, not
a worker pool: FIFO admission, bounded retained records, active count and
declared byte reservations, monotonically increasing IDs and progress,
explicit failure codes and terminal states. Defaults are 64 records, two
active jobs and 128 MiB of reservations; these are provisional limits, not
measured process memory or final device budgets. A blocked FIFO head cannot
be overtaken. Queued cancellation is immediate; active cancellation retains
its reservation until acknowledged by the worker. BeginCommit is a
cancellation barrier for irreversible publication. Only a safe executor may
call it, then report actual success/failure; Succeed also supports read-only
work. No cancellation is allowed during commit; recovery after an interrupted
commit belongs to the storage journal. Terminal records count against the
bound until explicitly forgotten. IDs are never reused within an instance;
the owner must revoke old callbacks on destruction. No worker callbacks,
threads, execution, persistence, deadlines or OS alarms are implemented here.
Tests cover each state/action combination, accounting, capacity and overflow.

Pressure freshness now reuses instruments::FreshnessNs(PressurePa) (30 s).
Vertical speed retains the estimator's independent 3 s limit. The previous
3 s pressure cutoff was provisional and inconsistent with the existing
instrument model. Tests include the exact 30-second boundary. Existing
Android behavior is unchanged until integration.

## Virtual event scheduler (experimental API 0.3)

IEventScheduler is a serialized Platform API port for delayed one-shot
callbacks with cancellation, never inline. VirtualScheduler in the portable
test harness implements both IClock and IEventScheduler. It advances
monotonic time explicitly, preserves fractional milliseconds when advancing
UTC, supports wall-clock jumps and clears scheduled events on epoch reset.
Callbacks at equal deadlines run in insertion order. Queue capacity and
per-advance dispatch budget are bounded, so zero-delay self-rescheduling
cannot hang one test step. Nested advance/reset is refused; callbacks may
schedule/cancel other events. Exceptions consume only the running event and
leave pending events available to the test owner. Overflow is rejected.
This is a serialized virtual adapter, not an OS scheduler or worker pool.

The scenario exercises the existing pressure runtime and task coordinator
through the public interfaces: simultaneous timed sensor updates,
cancellation before commit, reservation release, measurement expiry,
epoch reset and stale callback rejection. Real Android/Linux/Windows
adapters, concurrent executor, durable journal, virtual filesystem/network
and generalized scenario CLI are still open. No APK request.

Previous Core Check 52774008484 passed Linux (16,023 native assertions,
including 456 task checks and 124 API checks) and Java; Windows failed to
compile the task test due to optional<unsigned> compared with int at line 70
(C4389 treated as error). The new source corrects the literal to 1000u.
No previous run is restarted here; Windows verification is pending.

## Private atomic record storage (experimental API 0.4)

IRecordStorage is a small serialized Platform port for private metadata
records. It separates read, compare-and-replace, versions scoped to a
single store, and explicit outcomes including UnknownOutcome. A caller
must re-read/reconcile an uncertain publication, not infer failure or
retry unconditionally. No path strings, bulk maps/DEM, deletion, cloud
operations, or multi-record transactions in this first port.

VirtualRecordStorage is a test-only in-memory adapter with bounded record
count, payload and peak staged bytes (old + new), one-shot pre-stage,
post-stage and pre/post-publication uncertainty injection, availability
failure, independent device stores and simulated restart preserving
committed records/version sequence. Defaults are 128 records, 1 MiB per
record and 8 MiB total staged+published payload budget, NOT final
application limits or the workspace replica aggregate limit.
The scenario stores actual canonical workspace::Revision envelopes and
checks hash/bytes/version after each simulated interruption. It is not
yet a production workspace persistence client or physical durability test.
The real private storage adapter must establish durable atomic publication
and persistent version semantics, including OS-specific flush/recovery,
before promising this contract. Large streaming resources and providers
that cannot offer these guarantees require separate contracts.
No automatic deletion or backup has been implemented in this slice.

## Read-only reference networking (experimental API 0.5)

ReferenceGate is a bounded shared C++ capability gate, using a trusted
provider/catalog of exact versioned logical resource identities and sizes.
Reference kinds describe maps, map metadata, terrain, imagery and weather;
the enum is not permission to contact arbitrary providers. Empty catalog
denies every request. It exposes only bounded read ranges (1 MiB per call),
no URLs, headers, uploads, credentials, user data or generic online mode.
Invalid/unknown keys and out-of-bounds requests never reach the transport;
short/oversized or inconsistent responses fail closed. Same-length
corruption needs independent integrity verification by the resource consumer.

The virtual adapter implements immutable fixtures, two independent links,
offline/online state and one-shot interrupted, I/O, short and corrupt reply
faults. The scenario reads chunks, resumes after a failure, compares a
reference SHA-256, verifies independence of two devices, and uses the
existing task lifecycle and virtual scheduler. No actual network traffic.
Fixture limits 256 objects/32 MiB are test budgets only. The synchronous
bounded port is intended for worker execution, not the UI thread.

The existing Java ExploreNetworkPolicy still governs Android HTTP:
map downloads/read-only metadata, generic online features denied, A-GPS
separate. No existing policy is relaxed here; new reference kinds are
contracts, not enabled real endpoints. A production adapter must separately
validate trusted provider catalog/URL construction, endpoint and redirect
policy, HTTPS, range/version semantics, timeout/cancellation and absence of
unnecessary metadata, with packet-level verification. It must not expose
arbitrary URLs through logical keys. Actual bulk staging, integrity manifest
trust, retry/task execution and sync through explicitly selected workspace
providers remain open. No automatic uploads or network-mode switches.

## Composed TestPlatform and typed scenarios (experimental API 0.6)

TestPlatform owns a shared immutable reference server and up to 16 stable
virtual devices. Each device owns its clock/event queue, record storage,
network link and capability gate, and real pressure runtime/task coordinator.
The script controls each device clock explicitly; there is no automatic
global event ordering or real concurrency. TestDevice::Restart clears
pending scheduled callbacks, revokes pressure sessions via the new clock
epoch, restores virtual durable records, clears one-shot injected faults
and preserves physical link availability. TaskCoordinator::InterruptAll
may only be invoked after all work stopped; it marks unfinished records
Interrupted and releases reservations, preserves terminal diagnostics and
does not reuse IDs. This is a modeled restart, not actual process death or
durable task recovery.

RunScenario accepts a bounded, typed C++ sequence of named actions,
validates setup, stops on first exception, and reports completed step count
and failing step. No rollback or arbitrary executable script input. CLI
multi-device-demo runs the same built-in scenario as the tests: two devices,
real ESR1 revision persistence with unknown publication outcome, pressure
timeline, link loss, interruption/restart, reconciliation and recovery.
JSON is output only; external JSON scenario schema/parser, shared workspace
sync provider, actual resource downloader, general sensor types and real
platform adapters remain open. No APK request.

## Typed Sensor API (experimental API 0.7)

MeasurementValue is a typed variant covering 16 streams: pressure (Pa),
temperature (K), humidity (fraction), illumination (lx), magnetic/true heading
(rad), WGS84 position (rad), altitude with explicit datum and relative
reference, gravity and acceleration (m/s²), angular velocity (rad/s), magnetic
field (T), orientation (unit Hamilton quaternion with explicit frame), speed
and vertical speed (m/s), cumulative step count with counter epoch. Scalar,
vector and position uncertainty have explicit units and optional absence;
quality, calibration and derived flags are separate metadata, not a proof of
accuracy or source authentication. Unavailable is an explicit typed event.
Invalid fields, nonfinite values, invalid frames/datums, undeclared streams,
future/stale/duplicate events and old connection tokens are rejected.
Longitude is canonical [-pi,pi); quaternions must already be normalized.
No implicit datum/frame conversion or source authentication.

The existing PressureRuntime is now the transitional common multi-stream
registry and implements IMeasurementIngress/IMeasurementCore as well as the
existing pressure facade. A source declares its supported streams, defaulting
to pressure; each stream has independent latest-event ordering. The pressure
facade and typed pressure path share the same validation, storage and
estimator; an Unavailable pressure event clears the estimator immediately.
Existing pressure freshness and instrument policies are reused. New
freshness choices (position/speed 5 s, vectors/orientation 1 s, standalone
altitude and cumulative steps 30 s) are provisional; source/consumer
specific policies will be refined before Android integration. No automatic
source ranking or filter fusion. Device-frame gravity is passed to the
existing instruments::FromGravity, returning angles in radians. Other frames
are not silently used as device axes. Sensor quality/provenance is not yet
a fusion or independent-GNSS authorization policy; calibration of barometer
from GNSS requires the existing independent EGM2008 provenance gate.
TestPlatform exposes the same typed API. This is an in-process model, not
a fixed external wire/log format. Record/replay, drivers and remaining
consumer adapters still open; KML track format unchanged. No APK request.

## Per-stream source selection (experimental API 0.8)

Explicit per-quantity policies use stable source IDs; strict manual selects
only its primary unless fallback is enabled. Automatic ranks reported
quality then ordered preferences, keeps equal-ranked incumbent and breaks
initial ties by ID. Manual primary ranks above quality. Unavailable/stale
sources fail over immediately; a strictly better candidate must remain
eligible for the configured observed recovery interval (default 2 s,
0..60 s). Evaluation occurs on accepted updates, disconnect and queries,
not on a background timer. Before replacing an event the previous freshness
is checked to prevent carrying a recovery interval over a stale gap.
Reported uncertainty is not yet a comparable cross-source accuracy score.
Simulated/replayed and derived readings are excluded by default from this
policy; explicit opt-in is required. This is not a permission or trusted
provenance boundary. Policies are in-memory and survive clock epoch changes,
but no selected session survives. Pressure policy drives the existing
estimator with a reset on source changes; no mixing or cached replay.
Legacy manual pressure Select remains strict token-based and clears policy.
No automatic policy is installed by default. No cross-frame fusion or
platform integration. Test covers fallback, recovery delay, quality,
flapping, stale data, reconnect, epoch reset and test-source opt-in.

## Typed capture and isolated replay (experimental API 0.9)

ICaptureCore is exposed through IMeasurementCore. Capture is off by default,
explicitly started with a bounded event count (default 4096, max 16384).
It records accepted input samples before instrument filtering, with original
connection token/source declaration, receipt monotonic/UTC time, sample
timestamp, all typed fields and metadata, plus disconnect events. Invalid
or rejected input is not recorded; this is not a raw transport packet log.
When the bound is reached or local clock resets capture stops and retains
the existing trace. TakeCapture explicitly transfers ownership; no silent
overwrite of a previous trace. No persistence or automatic network activity.
An event stores a copy of the bounded source declaration. No calibration
coefficients or original device tick counter beyond typed metadata yet.

MeasurementReplay owns a separate PressureRuntime, remaps accepted event
times into a new local clock epoch and preserves sample age and input order.
Each replay source has SourceKind::Replay; no live ingress is exposed.
The caller drives the clock to exact NextDeadline values; late delivery,
clock reset, invalid chronology or rejected events fail closed. Same source
IDs and recorded connection lifetimes are reproduced from the first captured
sample; pre-capture history/attachments without samples are not restored.
Recorded UTC is preserved as metadata, not used to change the replay clock.
The isolated runtime uses the same validated ingestion and instrument code;
source selection must explicitly permit replay sources. This is a typed
in-memory format and deterministic 1x replay cursor, not a persistent file
codec or UI recorder. Next: portable bounded serialized format, integrity
verification, local storage/export and replay control. No APK request.

## Portable ESC1 capture envelope (experimental API 0.10)

ESC1 has magic ASCII ESC1, u64 clock epoch, i64 start monotonic ns, i64
start UTC ms, u8 terminal capture state, u32 event count, ordered events,
and 32-byte SHA-256 of the entire preceding envelope. All integers and
IEEE-754 binary64 fields are big-endian; signed times use two's complement.
Current enum tags are zero-based in the order declared in measurement.hpp,
sensor_api.hpp and capture_api.hpp; changing their encoding requires a
new format version. Each event stores u64 session, u8-length ASCII source
ID, source kind u8, u8 stream count and u8 stream tags, i64 receipt ns
and UTC ms, u8 presence of sample. For present samples: i64 measurement ns,
quality/calibration u8, strict derived boolean, kind u8, strict value
presence boolean and type-specific fields in declaration order. Optional
fields have strict u8 presence flags; step counters/reference IDs are u64.
Vector and quaternion frame/datum tags are u8. Sample epoch is the common
header epoch. The shared validator rejects invalid source declarations,
unsupported streams, stale/duplicate events, backward receipt times,
reused closed sessions and overlapping source IDs. Unknown or invalid
enum tags, truncation, extra bytes and checksum mismatch are rejected.
Maximum 16384 events and 8 MiB total encoded bytes. SHA-256 detects
corruption, not hostile re-signing or origin authenticity. No encryption.
No network or automatic save.

SaveCapture/LoadCapture use IRecordStorage versioned atomic replacement;
unknown outcomes require re-reading. Corrupt records are reported, not
removed. The provider may impose smaller limits (virtual default 1 MiB
per record). Tests use actual typed capture, all 16 streams including
unavailable/detach, independent empty-envelope digest fixture, invalid
data and replay, virtual storage interruption/recovery. Real filesystem
durability, streaming/segmentation for long logs, compression, user
export/import UI and real-time playback controller remain open.

## Segmented capture journal (experimental API 0.11)

RotateCapture hands a nonempty current segment to the caller and starts
a new bounded buffer at the same local epoch, without detaching sensors
or resetting instrument filters. Rotation is serialized and allocates the
next buffer before moving the previous one. A full segment retains Limit
(possible lost events before rotation); clock reset ends the capture.
The owner must keep the returned segment until durable publication, rotate
promptly, and stop capture or report a gap on backpressure. No disk I/O in
sensor ingress. No automatic drain/executor or guaranteed lossless recording
at arbitrary sample rates yet.

CaptureJournal stores immutable ESC1 segments under a unique logical
recording ID and ordinal, using version-0 atomic create. Limits are
2048 events, 512 KiB per segment and 4096 slots per journal, subject to
provider quota. The owner explicitly selects a matching capture buffer
limit. Retry the identical ordinal and exact payload; existing identical
bytes are success, different bytes conflict. Unknown outcome is reconciled
by reading; no destructive retries. Append checks preceding slot and
clock chronology; a changed clock epoch requires a new recording ID.
Recover scans one segment at a time and reports the verified contiguous
prefix and first error. This is not a seal/manifest, cannot detect missing
tail or arbitrary out-of-band slot deletion, and does not guarantee
multi-record atomicity or cross-segment replay continuity. The storage
namespace is private to one serialized writer. Real filesystem adapters,
bounded background drain, session manifest, continuous replay across
segments, UI and long-running device tests remain open. No APK request.

## Capture controller and immutable ESJ1 seal (experimental API 0.12)

CaptureController owns exclusive serialized access to a capture core and
journal. Start requires an unused journal, chooses rotation threshold
(default 1024, 1..2047), starts a 2048-event buffer. Pump rotates after
threshold, publishes one segment per call and retains the exact pending
segment on errors/unknown outcomes. The active buffer may continue filling;
Stop immediately takes the final tail even when the previous segment is
blocked. At most two retained segments plus bounded temporary encode/read
memory; overflow, clock reset or forced end at ordinal limit stop capture
and mark it incomplete. No automatic I/O in sensor ingress. Pump is a
blocking serialized worker step, not a thread or real-time scheduling
guarantee; the platform must schedule it and report failures, retain the
controller until drained, and avoid competing direct capture calls.
Uncommitted memory can be lost on process death.

ESJ1 is a 73-byte final manifest: ASCII ESJ1, big-endian u32 count,
strict u8 incomplete flag, SHA-256 of concatenated SHA-256 digests of
each complete canonical ESC1 segment in ordinal order, SHA-256 of preceding
41 bytes. Seal verifies expected contiguous count and absence of an
immediate extra slot, chronology and all segment checksums; Limit and
ClockReset imply incomplete. Atomically create once, exact retry succeeds;
new appends after seal conflict. Inspect distinguishes unsealed prefix,
sealed incomplete, sealed without known loss, invalid or unreadable.
A valid manifest detects missing expected slots and changed segment data;
no authentication or guarantee that sensors supplied every measurement.
No enumeration of arbitrary hidden slots past the first missing record.
No cross-segment replay continuity yet. Real asynchronous worker and
physical storage/OS integration remain open. No APK request.

## Continuous journal replay (experimental API 0.13)

MeasurementReplay accepts either one CaptureLog or a sealed CaptureJournal.
Inspect verifies the ESJ1 digest and returns the exact versions of the
verified segments. The replay cursor reads segments on demand and rejects
any changed record version. One retained decoded segment, at most two
during transition, plus at most 4096 version entries, 64 active sources,
and 65536 closed session IDs (exceeding the latter fails closed).
No whole-log allocation. The initial scan is linear and synchronous; use
a serialized worker, not a UI callback. Store/journal outlive replay.

The original first-segment time origin maps every receipt to the same new
monotonic timeline. Source sessions, selection and actual instrument filter
history persist across normal segment boundaries. Late delivery, backwards
clock, epoch reset, invalid stream or chronology, modified next segment,
and a known possible gap (Limit before another segment) fail closed,
revoking active replay sessions. Completed counts applied events, including
the last event before a failed transition. Unsealed journals are refused.
Sealed incomplete logs require explicit opt-in; a verified incomplete tail
can be replayed, but Incomplete remains true. Completion denotes cursor
exhaustion, not absence of data loss. No live navigation ingress.
No real-time scheduler, pause/seek or speed scaling yet. No APK request.

## Playback pacing and bounded reconstruction (experimental API 0.14)

ReplayController separates host monotonic pacing from the isolated event
clock. Speed is integer permille (250..8000) with fractional carry and
checked arithmetic; physical sample timestamps/intervals are never scaled.
Pump applies at most 4096 events per call (default 1024) and retains
playback backlog. Pause/resume/rate changes act at the last processed
playhead and discard unprocessed host-time debt. Host clock reset,
rollback or pacing overflow fails closed. No internal scheduler/thread.

BeginSeek reconstructs a new isolated runtime from the same verified
sealed segment versions, with the original fixed pressure selection policy.
Pump processes history in bounded batches to the requested offset, then
pauses or clamps to the last event if beyond end. No checkpoint/index
acceleration: reconstruction is linear and initial verification may block.
A generation distinguishes snapshots across reconstruction. The pressure
view is a copy at the last processed event, hidden during seek/failure;
it is not a continuous extrapolated freshness snapshot at the playhead.
Selection evaluation at event boundaries is deterministic regardless of
UI polling or playback speed. This first controller exposes pressure
snapshots only; all typed events still use the real isolated ingress.
No live core references, real-time OS scheduler, UI or physical storage
integration. No APK request.

## Shared altitude integration (experimental API 0.15)

PressureRuntime now projects standard-pressure height and the existing
AutomaticAltitudeReference through IPressureCore. The owner must explicitly
attest one physical Position session as independent nonmock GNSS, already
normalized to EGM2008 by a qualified adapter. Source kind/datum alone do
not establish provenance; simulated/replay/derived sources and derived
samples cannot calibrate this live reference. No implicit geoid conversion.
Only qualified accuracy and actual pressure/fix time pairs enter the
existing instrument algorithm. No invented vertical uncertainty; ISA
height is separately labelled, not absolute terrain height. Pressure
source switch, clock reset, revoked/detached position session or explicit
incompatible/unavailable input clears calibration; time expiry/hold
remain the shared algorithm's policy. Existing Android Java service
continues until native geoid/JNI wiring and parity. Manual calibration,
automatic source trust in production and observer integration still open.

V0.5 closure priority: connect existing native terrain/geoid/instruments to
real storage, provider, Android JNI and Drape/map tools, finish required
workspace portability boundaries, verify real datasets and performance,
then functional audit and explicitly authorized Android checkpoint.
Physical external drivers/protocols and further recorder/player UI
enhancements are not prerequisites for initial terrain acceptance.

## Private real file record adapter (V0.5 integration)

The new exploresense_platform target implements IRecordStorage separately
from portable algorithm/API targets. Existing CoMaps FileData/FileWriter
and WriteToTempAndRenameToFile remain unchanged: fflush alone is not
durable, and generic MoveFileX can copy/delete. Do not use the latter as
the atomic publication boundary.

FileRecordStorage operates on one precreated trusted private local
directory (no SAF/cloud/network filesystems, untrusted concurrent writer,
external deletion or relocation). A persistent .owner lock file provides
OS exclusive cooperative ownership (flock on POSIX, exclusive handle on
Windows); no deleting the lock. A reserved .stage file is written with
exclusive create, synced, closed, and renamed within the same directory.
POSIX fsyncs the containing directory after rename and on open; Windows
uses FlushFileBuffers and MoveFileExW with REPLACE_EXISTING/WRITE_THROUGH
and no copy fallback. Windows does not implement POSIX directory fsync;
its durability contract is the OS write-through acknowledgement, not
tested power-loss survival. Parent directory creation/durability and
local filesystem guarantees belong to the caller. A rename/sync error
returns UnknownOutcome and blocks further operations until reopen.

Each record filename is lowercase SHA-256 of exact ASCII key plus .esr,
avoiding Windows case/reserved-name/length collisions; ESRS envelope:
ASCII ESRS, big-endian u64 store version, u8 key length + key, u32 payload
length, payload, SHA-256 over preceding bytes. Key and filename are bound.
Scan verifies all committed files, uniqueness of versions and quota,
reconstructs the global next version, then removes only the abandoned
reserved stage. Corruption fails closed without deleting committed data.
No deletion/listing/multi-record atomicity. Limits default 4096 records,
8 MiB payload and 64 MiB total payload including simultaneous staged
replacement; physical disk overhead/free space are separate. A real
temporary-directory test covers reopen, exclusive ownership, stale CAS,
case distinction, quota, abandoned staging, checksum damage and actual
ESC1/ESJ1 persistence. No Android wiring, real power-cut or network
filesystem validation. Bulk DEM uses existing streaming Reader/Writer
contracts rather than this metadata store.

## Real DEM file adapter (V0.5 integration)

FileTerrainDirectory connects the existing ICopernicusDirectory and
ReaderAdapter to opened bounded local files. The canonical private root
has an exclusive cooperative sibling lock (outside the enumerated dataset);
opened readers retain it even if the directory facade is destroyed.
No legacy Java or other writer may access the same dataset concurrently
until it participates in this lock. Reject noncanonical resource names,
symlinks/nonregular files, hardlinked aliases and unbounded enumeration.
The adapter assumes trusted private local directories and immutable opened
files; it is not a sandbox against hostile filesystem races. One serialized
owner, no SAF, network filesystem, or implicit downloading.

InitializeTerrainDataset, PublishTerrainTile and ImportTerrainTile
explicitly create ESD4/EST4 using the existing kernels. Import takes a
locally acquired immutable TIFF, validates its registration, encodes using
the existing block writer, enforces remaining committed payload quota on
stage writes, flushes/closes, reopens and verifies every block before
publication. Staging is exclusive and bounded; cancellation/invalid input
before publication removes only the owned temporary stage. AlreadyExists
does not assert byte or sample equality. Existing records are never
replaced by these APIs. Windows MoveFileExW omits REPLACE_EXISTING and
uses WRITE_THROUGH. POSIX uses same-directory rename with absence checked
under the cooperative lock, followed by directory fsync; no copy fallback.
Publication errors are UnknownOutcome, retain any remaining stage, require
reopen/reconciliation. Interrupted stages are visible in inventory, not
promoted or silently deleted. Initial manifest creation requires an empty
root; explicit maintenance of abandoned stages is still needed. Payload
quota excludes abandoned stages, TIFF source and filesystem overhead;
physical free space and provider identity validation are acquisition policy
responsibilities. Native TIFF decode still allocates a Float32 grid.

Real-directory tests use synthetic GLO90 samples, actual ESD4/EST4,
random reads, block cache, inventory, lock lifetime, cancellation, invalid
grid/TIFF, interrupted stages and corruption. Actual provider TIFFs,
download transport, JNI/Android integration, physical power-cut tests
and performance benchmarks remain open. No APK request.

## Native DEM acquisition and installed geoid handoff (V0.5)

DownloadCopernicusTile connects ReferenceGate to the real DEM file adapter.
Only a derived 2021 AWS COG resource identity (product and canonical tile
coordinates), exact trusted catalog size and matching release/layout/
attribution are accepted. Verified existing tile is reused without a
request. The caller must obtain and authorize immutable exact sizes from
a trusted provider catalog; the gate does not implement HTTP/HEAD, ETag,
redirect or TLS checks. No arbitrary URL or upload path. Explicit worker,
256 KiB sequential requests, max 128 MiB source, free-space preflight for
source plus bounded output, cooperative cancellation before/after each
request. Download scratch is exclusively owned, flushed, independently
rehashed and imported by the existing TIFF decoder and EST4 verifier.
Failures do not publish partial tiles. Shared incremental SHA-256 reuses
the existing transform; optional trusted digest pin detects corruption,
but an unpinned computed digest does not authenticate a provider.
No automatic retry, resume, real HTTP transport, batch review or Android
wiring. Float32 decode still requires a full tile grid.

OpenInstalledGeoid reads the existing Java-installed ESG1 envelope using
the same native local reader and EGM2008 kernel; preserves existing ZIP
acquisition and archive pin in Java, avoids duplicating ZIP parsing.
No implicit network or replacement. Tests reuse a synthetic polar TIFF
fixture from the existing suite, exercise virtual gated transport and
real files, corrupt/short/interrupted responses, no-fetch installed
reuse, exact source checksum, and a synthetic full-size ESG1 file.
Incremental SHA split tests and existing canonical digest fixtures cover
shared hashing regression. Real provider payloads, HTTP adapter and JNI
remain open. No APK request.

## Android JNI resource sessions (V0.5)

NativeTerrain SDK and NativeCopernicusSurface provide an explicit worker
boundary for existing native offline DEM and geoid algorithms. JNI handles
are nonreused positive IDs, not pointers. A serialized registry permits
four concurrent sessions, bounded 32 MiB DEM sample cache per session;
Java synchronizes each handle and uses explicit idempotent close. Native
exceptions are translated to Java errors without leaking local paths.
Unicode path conversion uses UTF-16, metadata is returned as UTF-16,
and status distinguishes available/no-data/no-tile. No network, implicit
downloads or fallback. Surface implements existing Java TerrainSurface;
spacing wraps checked I/O as UncheckedIOException due to old interface.
Host JVM tests compile the actual JNI source with native kernels,
-Xcheck:jni and existing Java-generated ESD4/EST4 fixtures, plus ESG1,
cross-language parity, lock and handle lifecycle/corruption/limits.

Production catalog and geoid service are NOT switched yet. Native
dataset lease has a sibling lock file; Java catalog enumeration/writers
must be coordinated before use on the same live dataset. Existing Java
acquisition and APIs remain active. JNI compilation in host JVM is not
Android ABI/device verification; no Android Check or APK request.
Real provider HTTPS adapter, unified ownership, app lifecycle wiring and
rendering integration remain open.

## First production native route surface (V0.5)

TerrainCatalog.routeProfile now uses the native Copernicus surface for
production ESD4 (UINT16_BLOCKS). Java still owns route sampling and chart
construction; height and stencil queries use the same portable C++ surface
as the host tests. Existing catalog LOCK and calculating guard encompass
opening, sampling, absence proof and close. Existing Java writers through
TerrainCatalog cannot mutate in this interval; native writers respecting
the dataset lock also cannot. Direct external/legacy store writers outside
the catalog contract remain unsupported. ESD4 failures propagate, never
retry through Java or authorize MWM fallback merely because of errors.
Explicit legacy ESD2/3 remains on the existing Java path.
The native cache is capped at 32 MiB for this route integration.
The catalog recognizes exact regular sibling lease files belonging to
existing datasets as internal metadata; unexpected/orphan entries remain
visible. Host JNI test exercises the production route entry point, parity
with Java, busy lease, cancellation, reentrant mutation guard and
conservative absence proof. Other map tools and production geoid remain
on the previous path. No new network behavior or APK request.

## Production geoid conversion (V0.5.1)

GeoidData now owns one NativeGeoidCache for the existing verified ESG1
resource. The live PhoneMeasurements GNSS conversion already calls
GeoidData.normalize on a storage worker, and now uses the native cubic
EGM2008 interpolation. The Java installer, archive pin, network allowlist,
nonmock GNSS/accuracy/epoch checks and existing Java pressure-reference
estimator are unchanged. Non-WGS84 inputs retain the existing explicit
datum contract; no implicit network or Java fallback for damaged resources.
One handle retained, closed on invalidation, failed read or install; ordinary
file changes detected by canonical path/size/mtime. This is a private
immutable-resource contract, not detection of hostile same-metadata edits.
Thread interruption is checked before/after native load; cannot interrupt
an in-progress JNI file read yet. Host JNI tests compare nonconstant grid
at interior, poles and date line, validate cache lifetime and damage;
additional Android Context test uses isolated app cache. Java parser
retained for installer verification and regression tests.

## Production automatic pressure reference (V0.5.1)

PhoneMeasurements uses NativeAutomaticAltitudeReference, a bounded
session-owned JNI adapter to the existing instruments::AutomaticAltitudeReference.
Existing independent nonmock EGM2008 GNSS validation, fix pairing and
subscription/epoch reset stay in the Android owner. No implicit weather
or network, no Java fallback. Lazy native handle creation; clear releases
the handle, including loss of demand or GNSS-session reset. Status is a
typed copied snapshot, with unavailable values represented by NaN/-1/0.
Registry separate from slow DEM/geoid I/O; maximum 16 sessions. Retains
legacy Java estimator as an explicit regression oracle, not the live
implementation. Native algorithm deliberately marks inconsistent windows
provisional (stricter than old Java). Host/ART tests cover parity in
consistent windows, stale/invalid input, hold/expiry, reset and isolation.
Other Java measurement algorithms remain for now; no full Sensor API
runtime integration yet.

## Production Copernicus acquisition handoff (V0.5.1)

The existing Android HTTPS transport and reviewed provider batch remain
authoritative for URL, index, request and response policy. Production
ESD4 provider downloads now hand the already acquired immutable private
TIFF to native ImportTerrainTile through JNI; no second source-file copy,
new network path, or automatic fallback on native failure. The app
catalog monitor spans native import; the native dataset lease prevents
cooperating competing readers/writers. Native importer verifies existing
EST4 before reporting AlreadyExists, refuses interrupted stages, bounds
writes and verifies all output blocks before atomic publication.
Cancellation is synchronous on the calling worker at file reads, staged
writes, flush and immediately before commit. No Java callback during final
rename/sync, no worker thread attachment, no registry mutex during import.
Catalog scan or CPU decode between checkpoints may delay cancellation.
Unknown publication is surfaced as IOException requiring inventory review.
Legacy ESD2/3 and manual import retain their current Java behavior,
including exact duplicate-content conflict comparison. The earlier
portable ReferenceGate range acquisition is still not the live transport.
Host/ART regression tests use the exact production batch with an offline
fixture transport, verify native lease contention, cancellation cleanup,
Java reading native EST4, no automatic selection, and no redundant fetch.
Live provider HTTPS and real datasets remain unverified.

## Real provider qualification (V0.5.1)

Provider Check is separate from hermetic Core Check and Android Emulator
Check. Explicit request marker or manual dispatch runs three isolated
Linux/JVM/JNI jobs: actual GLO30 N46E007 and GLO90 N69E018 from the fixed
Copernicus AWS provider catalog, and the pinned GeographicLib EGM2008
archive. The two DEM cases use the production batch and native import
with a strict host-side HTTPS test transport, verify Java and C++ decode
of the same source, actual stored record integrity, 81 interior samples,
and installed-resource no-fetch behavior. The geoid case uses the
existing archive digest pin and installer, native/Java parity and
reuse. Logs include observed source SHA-256, byte sizes and sample range;
DEM digests are observations, not trusted pins. No external data checked
into Git or retained as artifacts. The provider test transport is not
the Android transport; real Android HTTP still needs its device check.
Provider outages are visible failures, not skipped passes. The host JNI
library now builds before any terrain tests; pure Gradle JVM route
review regression remains Java, production route download exercised by
the shared JNI/ART suite.

### Provider qualification results and geoid redirect correction

Source 26dc924, Provider Check 52833715425: both Copernicus jobs passed.
GLO30 N46E007: 41,776,750 source bytes, SHA-256
426e3d1492d94e4f23d444843f852ff5be675da5c4c14e661b5642006864047d,
14,504,753 EST4 bytes, 81 available compared samples, 476.40..3118.00 m.
GLO90 N69E018: 2,102,555 source bytes, SHA-256
f0da0dd2b4e6d823d32f365f53a140f7ec34b17a52c348ab3ec5faa215543acb,
640,230 EST4 bytes, 81 available compared samples, 0.00..947.20 m.
Sizes are individual fixture results, not global storage estimates.
The geoid case failed on an unapproved SourceForge redirect query before
archive retrieval. Keep strict HTTPS/host/path/port/credential/fragment
checks and the existing archive digest pin; sanitize server redirects to
the constant path and approved host, discard all opaque query data,
retain only viasf=1 or one bounded public use_mirror selector on the
download router. Reject malformed or duplicate mirror selectors. Direct
unknown query requests remain rejected. No redirect to another resource,
no cookie/credential forwarding added, no implicit network. Logs expose
only approved destination host and presence of routing query. Repeat
qualification required; actual offending query was not logged.

## V0.5.2 — projected map raster worker API

MapRasterRequest uses standard XYZ indices (z=0 world, y southward),
side 1..256, z 0..22 and explicit illumination. CalculateMapRasterRows
samples Web Mercator pixel centers with the existing local WGS84
derivative stencil and DEM spacing, not map-pixel spacing. The engine
adapter must explicitly translate its tile key convention. Output
carries independent derivative status; missing/unsupported pixels
are transparent, flat aspect is neutral gray. MapRasterArgb ports the
existing preview palette into the shared kernel (straight ARGB8888).
No filtering or low-zoom aggregation; the first reference implementation
samples each pixel independently, so profiling/optimization is needed
before unrestricted viewport use. No projection/UI/platform dependency.

NativeTerrain.Surface.mapRaster assembles complete immutable Java tiles
in eight-row batches, checks cancellation between JNI calls without
callbacks under the native mutex, never publishes partial output.
TerrainCatalog.mapRaster and TerrainData.mapRaster hold the existing
calculation scope and explicit ESD4 selection; no implicit network or
legacy fallback. Actual Drape texture upload, visible tile scheduling,
dataset/content/settings generations, cache invalidation, opacity and
layer controls are not yet wired. No APK request. Native tests verify
projection, derivative equivalence, row partitioning, transparent missing
tiles, palette and cancellation; host/ART tests exercise the selected
production catalog, pixel-center parity, cancellation and lease release.

### V0.5.2 renderer tile contract and bounded CPU cache

The projected raster host JNI suite passed seven cases on a4f06c7;
portable terrain fixture incorrectly constructed a missing Reading with
zero instead of NaN. Correct the fixture, not the strict production
reading contract. MapTileKey/FromCenteredMapTile now translate the
existing Drape TileKey::GetGlobalRect(false) signed coordinates, north-up
Y and one-based zoom to XYZ. Engine zoom 1 is half-world shifted and
rejected; do not silently use data-max-zoom clipping. MapTileCache is a
single-owner CPU render coordinator: 32 visible maximum, 64 retained
textures maximum (16 MiB logical pixel bytes at 256 squared), one current
value job, visible-priority scheduling, offscreen LRU eviction and
explicit failure retry. Invalidate increments generation even for
same-style content replacement; old tickets cannot publish after
viewport or generation changes. Worker CalculateMapTile returns a
complete straight ARGB8888 image, checks source provenance and
cancellation, processes bounded row windows, no UI/GPU or network.
Consumers may retain immutable shared snapshots outside cache budget.
No background thread or GPU ownership in this target. Renderer adapter
must enforce one physical active worker, bind source/lease to generation,
call Invalidate on every dataset mutation, discard stale uploads and
handle graphics context loss. Actual Drape GPU integration remains open.
Existing MWM isolines manager is retained; generated DEM contours are a
separate source and must not silently mix with precomputed isolines.

### V0.5.2 Drape raster pass

MapTileFrame is a validated bounded single-zoom CPU snapshot with explicit
owner revision, dataset/style generation and opacity. Snapshot includes
only currently visible complete tiles. ProjectedTileBounds converts XYZ
to the exact engine Mercator-degree rect; MapTileRgba explicitly converts
straight ARGB8888 values to RGBA8 bytes independent of machine endianness.
New portable assertions cover geometry, alpha/channel order, complete
image sizes, immutable frame ownership, opacity, duplicate/mixed zoom
rejection and invalidation.

DrapeEngine::SetTerrainRasterFrame sends CPU-only snapshots on the normal
render queue. TerrainRasterRenderer accepts strictly increasing revisions,
reuses unchanged textures within the same generation, clears old textures
on generation change or removal and preserves CPU state across graphics
context recreation. Uses the existing Texturing shader, dp::Texture and
MeshObject abstraction (no direct GL/Vulkan calls). North-up, nearest
filter to avoid blending missing transparent samples, straight alpha.
Draws after base 2D geometry and before user lines, 3D buildings, route,
POI/text and GUI; skips mismatched zoom and offscreen rectangles. Opacity
is applied by the existing shader. The base road/area geometry is already
drawn, so this is a tint over roads, not a fully split base-map pass.
Default is empty/disabled. No producer or UI settings wired yet:
Framework owner still must schedule viewport, data mutation notifications,
coalesced monotonic frames and physical worker cancellation. No automatic
tile upload until explicit frames arrive. Render-side GPU allocation,
texture orientation and shader behavior require full engine/Android tests;
portable checks do not compile Drape. No APK request.

### V0.5.2 visible-area mailbox

SelectMapViewport converts a clipped projected rectangle into a bounded
center-prioritized XYZ tile list at the actual render zoom, without
enumerating all world tiles. Exact edge contacts are excluded; positions
outside world bounds are clipped, not wrapped. Truncation is explicit.
MapViewportTracker assigns revisions only to changed ordered selections.
RequestedTiles keeps a separate non-consuming snapshot under its existing
mutex; the map read manager still drains only the normal geometry keys.
FrontendRenderer updates it from the real screen clip rect before
RenderScene, DrapeEngine exposes a value snapshot for its alive owner.
Initially engine zoom 11..23 only (XYZ 10..22), low zoom clears the
snapshot pending low-zoom aggregation. No DEM I/O on render thread.
The owner still needs a worker, selection/content revision and lifecycle
binding, frame coalescing, and UI controls. Portable viewport tests cover
edges, priority, bounds, truncation and revision behavior; full engine
compilation not verified. No APK request.

### V0.5.2 serial raster worker owner

MapTileDriver wraps MapTileCache with physical ticket acknowledgement,
source revision, style/opacity, coalesced frame revision and stale result
rejection. It never schedules a second physical job until the first is
acknowledged, even after cancellation. Opacity alone reuses images.
Driver remains portable and is tested with controlled interleavings.

Android Framework JNI owner methods run only on main thread and exchange
small value tickets and complete pixel arrays with a serial Java worker;
actual tile calculation goes through TerrainData.renderTile and the
native DEM surface. Android TerrainRasterController binds to MwmActivity
resume/pause/rendering-ready, polls only with a selected layer (250 ms),
uses one queued/active request across activity recreation, cancels stale
tickets, and reconciles viewport/source before completion. TerrainData
cooperative mutators advance an odd/even process-local render revision
before and after mutation, including partial failed downloads. Worker
checks expected selection and revision inside the storage monitor.
No Java mutation bypass or shared native lease across requests; external
writers are still unsupported. Old frames may remain visible until next
poll (at most one scheduled interval in an unblocked UI); not a hard
real-time guarantee. Disabled by default; explicit setLayer API persists
one chosen layer. Layer menu exposes off/hillshade/slope/aspect, English and Russian strings,
selected-source prerequisite, and active-layer indicator. Legends,
adjustable opacity and diagnostics not wired yet. Initial preview 128px, 45% opacity, fixed 315/45 illumination
for performance qualification; not final UI. Raster-only frames request a redraw, not a vector tile reread.
No periodic network. Full Android/graphics compilation and runtime not yet verified.

### V0.5.2 generated contour geometry

MapContourRequest defines a shared power-of-two closed node lattice
(32/64/128/256 cells) at detailed XYZ zoom 10..22. Neighboring tiles at
the same lattice size compute the very same shared boundary coordinates.
MapContourInterval is constant per zoom and source nominal latitude
spacing, not adaptive per local slope: 200 m at z10–11, 100 at z12,
50 at z13, 25 at z14, 20 at z15, 10 at z16+ (20 m floor for coarse
sources such as GLO90). Major contours every five intervals. This is
provisional cartographic policy, not measurement accuracy.

CalculateMapContours samples each node once using the selected EGM2008
surface, then invokes existing triangle extraction, exact endpoint
stitching and metric-spaced label/hachure candidates. Missing cells are
holes, never zero. Hachures optional, detailed zoom z15+, point downhill;
candidates extending outside the tile are omitted. Coordinates retain
+180 at the map edge. No cross-tile label collision, line simplification
or final vector draw pass yet. Exact-level coincident boundary lines may
be emitted on both sides; render ownership/clipping remains necessary.
Resampling may miss relief smaller than the chosen lattice and does not
improve native DEM resolution. Tests cover interval policy, exact
adjacent nodes/crossings, missing and flat terrain, downhill marks,
cancellation and source changes. The existing precomputed CoMaps
isolines remain separate and unchanged. No Android APK request.

### V0.5.2 portable vector contour frame

BuildMapContourFrame combines up to 32 visible contour tiles at one zoom
and one source/interval into projected line segments and label candidates.
The caller supplies tiles from a single immutable content generation:
matching metadata is necessary but does not prove same content. Major,
minor and downhill strokes remain distinct. Identical undirected
segments are deduplicated across tile edges in deterministic key order,
without dropping a boundary where the neighboring tile is missing.
Projection preserves +/-180 separately and validates tile containment.
Frame input caps are 200000 strokes and 50000 labels, not per-tile
multipliers. Exceeding the cap fails the whole frame; no silent omission.
A deterministic projected minimum-anchor-distance filter uses a bounded
spatial grid across tile boundaries. This is not text-box collision
handling, particularly for tilted maps, and does not reserve space against
POI or route labels. Drape must still do final label layout and GPU
batching, bind the frame to source generation and handle failure.
No UI framework change or new APK request.

### Platform-adaptive shared user interface (approved 2026-12-31)

One ExploreSense workflow across Android, Linux and Windows: common
information architecture, action names, state, terminology, icons/style,
settings and data. Adapt panel placement, inputs, screen size and native
system dialogs to the platform. Define shared user-facing commands and
state contracts before selecting UI technology. No final framework choice
or broad redesign now; existing UI can serve as temporary integration
surface. Preserve functionality and familiar sequences across platforms.
 
### V0.5.2 point slope tool

Selected POI, bookmark or arbitrary point presents local slope in degrees
and percent, steepest ascent and descent bearings clockwise from true
north. Not a route gradient or slope in direction of travel. Shared
native derivative kernel computes the existing 3x3 WGS84 stencil and
opposite uphill bearing; no extra map layer or download needed. Flat
terrain has no defined direction; missing stencil nodes remain unknown.
Production ESD4 uses a single bounded native lease, old supported
formats use the explicit legacy derivative path. No fallback on native
error. TerrainData binds calculation to selected dataset and content
revision. Thin Android point-card presenter queues at most one job per
presenter, cancels stale selection, checks revision on completion and
polls only while point card active. Tracks excluded because no unique
point; current-position card uses selected coordinate snapshot, not
a live GNSS slope instrument. Initial English/Russian inline preview
is provisional UI. Bearings rounded to whole degrees (360 displays 0),
slope one decimal. No claim of sub-grid terrain accuracy. Host/ART
regressions check parity, lease contention, missing data and cancellation;
Android service test checks stale revision. Actual card interaction
requires emulator/device qualification. No user APK request.

### Approved terrain extensions (2026-12-31)

User approved combined contours/hachures/hillshade and one of slope/aspect;
automatic/manual contour spacing (5/10/20/25/50/100/200 m); preferential
GLO30 and explicit-provenance GLO90 fallback; preserve CoMaps precomputed
isolines as alternative without duplicate overlays; signed slope along an
arbitrary true azimuth; adjustable vertical exaggeration of elevation
charts without changing data; derived disk cache. Cache design proposed:
on-demand generated raster tiles and contour/hachure geometry, disposable,
local only, not synchronized, bounded configurable 1 GiB default (user approved 2026-12-31),
automatic least-recently-used eviction, content/algorithm/style keys,
separate from permanent DEM/geoid. The disk cache is experimental;
measure performance before deciding whether to retain it. No disk cache
implementation yet. Fallback must not silently mix derivative stencils
or interpolate across source datum/resolution changes; source provenance
and seamless policy require dedicated tests. Shared adaptive UI remains
agreed, final toolkit deferred.

Signed directional slope now uses the common portable C++ projection
of the local uphill gradient onto the requested true-north azimuth.
JNI arithmetic runs without DEM session or terrain mutex. Point card
opens a temporary azimuth slider, updates signed degrees and percent
without rereading terrain, dismisses stale results on point/revision
changes. Flat returns zero; absent data remains NaN. Not a forecast of
slope further along the path. C++ and shared JVM/ART tests extended.

### Live directional slope and cache experiment (2026-12-31)

The point direction dialog now shows the signed local slope along the
phone's current screen-top azimuth and retains independent manual input.
Use the existing foreground PhoneMeasurements TRUE_HEADING_DEG
subscription, not a second compass or direct raw magnetometer. Subscribe
only while the dialog is open, close on dismissal, point/source change,
fragment pause/stop. Update at 100 ms while visible, require a true
heading at most one second old and medium/high compass quality. Missing
true heading or low/unknown quality is shown explicitly. True heading
uses existing local geomagnetic correction and a fresh location; this
tool does not request new location or network by itself. Existing
location freshness and sensor rotation policy remain authoritative.
Hold device roughly horizontal; screen-top azimuth is not pitch or
slope further along the path. C++ arithmetic reuses PointSlope.along
without terrain I/O. Host/ART tests exercise signed bearings, stale,
future, magnetic, flat and missing samples.

Disk cache approved with configurable byte cap, default 1 GiB (not
preallocated), disable/clear controls, local disposable derived data
only, no synchronization, LRU and DEM-content invalidation. Before
committing to the implementation, measure cold-session generation,
repeated generation, memory hits, then experimental disk hit/write
times and actual bytes on the same fixtures and Pixel 9a. Log only
aggregate durations and sizes, not coordinates or user data. Shared
host/ART preview baseline now measures three 128px renders from a
fixed synthetic installed tile including catalog/session open and
pixel copy; validates identical images, no speed assertion. First
vs repeat does not guarantee cold OS cache. Not a real phone/GPU
benchmark; do not conclude disk cache benefit from this alone.
Disk format, persistent content identity and storage adapter remain
to be implemented. No new APK requested in this slice.

### V0.5.2 contour line rendering boundary and manual interval

Manual interval 5/10/20/25/50/100/200 m (0=auto) accepted by
MapContourRequest; a frame requires one interval throughout. Explicit
fine intervals on coarse DEM are a display choice, not increased
accuracy. MapContourFrame validates finite world coordinates, local
segment span, level/kind, label and aggregate budgets. Batches partition
by midpoint projected tile and at most 512 segments, retaining original
indices and a local center to avoid float cancellation. No duplicate
stroke submission; max 128 spatial groups. Portable tests cover manual
interval, mixed rejection, local batching and malformed geometry.

DrapeEngine::SetTerrainContourFrame accepts a separately revised CPU
snapshot (null clears). Frontend clears previous line buckets on
revision change, queues at most one resource-thread build, rejects stale
flushes and requeues the newest snapshot after acknowledgement. Context
epoch rejects old graphics handles; retained CPU frame can rebuild after
FinishTexturesInitialization. The resource thread reuses LineShape and
Batcher with separate minor/major/hachure strokes, initial light/dark
brown palette, 1/2 px widths; renderer uses existing DrapeApiRenderer
implementation but an independent instance, before user lines and
labels, only at matching zoom. No label drawing yet, pending actual
collision layout; hachures presently use the minor stroke style.
Frame producer, user contour mode/interval picker, exclusion of CoMaps
isolines and Android runtime verification remain open. No GPU or
Drape compilation claimed from portable tests. No new APK requested.

### V0.5.2 live generated contour viewport

CalculateMapContourViewport reads one selected immutable ESD4 surface,
validates at most 32 distinct same-zoom XYZ keys, samples 64-cell
lattices initially, checks cancellation between complete tiles and
before/after frame assembly, and rejects aggregate geometry overflow.
No partial frame or implicit fetch. Versioned bounded double packet
preserves projected precision, validates exact integral fields, lengths,
coordinates, levels and kinds in the common encoder/decoder; transient
JNI transport only (up to ~10.7 MiB, not a disk cache). Independent
native contour lease and mutex; non-reentrant cancellation callback
outside the global session registry. Android storage worker uses
selected ID and revision under existing cooperative monitor. The
main-thread owner polls only when enabled, compares canonical visible
tile sets rather than priority order, clears superseded frame, waits
for physical job acknowledgement across lifecycle, and rechecks
selection/content/viewport on completion. Initial whole-viewport
generation (no contour tile reuse yet), one raster and one contour
request may be queued in the same serial executor. Large/dense frames
can fail and remain empty until changed demand. Need performance
qualification, incremental reuse, screen collision/labels and graphics
build. Independent layer picker supports off/auto/manual interval and
hachures; generated vs precomputed isolines mutually exclusive through
the layer menu and restore, raster selection remains independent.
Dark style from Android configuration, provisional. No second
hillshade/color raster combination yet. No APK request.

### V0.5.2 combined raster display and opacity

Two additional render styles (shaded slope, shaded aspect) apply
brightness 0.55 + 0.45 * hillshade to the existing thematic RGB palette.
One derivative stencil produces slope, aspect and lighting, so these
styles need no second DEM pass or second GPU texture. Shadow keeps a
readable minimum brightness; missing data stays transparent. This is
a provisional display-RGB composition, not a physical lighting model.
Explicit layer codes 0..4, portable color validation, existing
generation/cache invalidation on layer changes. Unshaded mode retained.
The Android picker offers off, hillshade, slope, aspect, slope+hillshade,
aspect+hillshade, and independent opacity 10..100% (default 45%).
Opacity changes reuse CPU images through the existing driver; no DEM
recalculation for opacity alone. Contour/hachure selection remains
independent. Final legends and independent lighting strength are not
implemented. Tests cover palette, missing data, equal sample count and
JNI pixel parity. Full graphics qualification still pending.

### V0.5.2 shared palette legend

MapRasterLegend derives exact straight-ARGB samples via MapRasterArgb
(no duplicate color table). Slope samples every 15 degrees, aspect every
45 degrees plus flat, hillshade 0/25/50/75/100 percent relative light.
Shaded variants show lit and shadow endpoints for each value. The
small JNI query does not acquire the terrain session mutex or read
files. The temporary Android layer dialog displays these samples and
updates when the pending layer changes; labels state true downhill
azimuth, relative illumination, missing transparency and pre-opacity
colors. No permanent map overlay legend yet. Shared portable tests
and host/ART packet tests verify exact palette and flat semantics.
 
Drape Compile Check is an independent Linux production CMake target
checkpoint, not a desktop application build, not a graphics execution
test and not Android qualification. The disposable checkout sets local
submodule.jndcrash.update=none (Android-only dependency) before the
normal pinned dependency/bootstrap path. No gitlink changes, substitute
dependency versions, or modification to Android build behavior.

### V0.5.2 solar terrain lighting

MapRasterRequest and MapTileStyle include one exact UTC instant or
kFixedMapLighting. CalculateMapRasterRows reuses the native offline
astronomy::Position per available pixel, evaluating local incidence
against the existing DEM normal. Sun below geometric horizon => zero
direct beam; missing data remains transparent. Zenith azimuth fallback
only when undefined. No cast terrain shadows, refraction, diffuse sky,
clouds, measured lux or irradiance model. Shaded thematic mode retains
its 55% minimum palette brightness at night for readability. Ordinary
fixed lighting remains default. Pure slope/aspect display ignores the
lighting preference in the Android owner. The current-Sun mode uses
one five-minute UTC bucket for all tiles; time changes invalidate the
raster generation, including queued results, not contour geometry.
Selected date/time is persisted as an instant, entered with explicit
UTC offset (ISO offset text, provisional UI); default offset reflects
device zone, not inferred map zone. No automatic location/network.
No persistent cache yet; eventual disk cache must key exact lighting
instant or cache reusable derivatives separately. Time-bucket updates
can briefly clear the raster while rebuilding; measure on device.
Tests cover day/night, geographic variation, missing coverage, local
incidence, date bounds, stale tickets and JNI night/day fixtures.
The native solar timing includes catalog/lease and pixel generation,
not rendering or phone performance. Cast mountain shadows are deferred
to V0.5.3 visibility work and require explicit missing-horizon policy.

### V0.5.2 preferred DEM source and whole-stencil fallback

ReadPreferredHeight and CalculatePreferredDerivatives use explicitly
ordered immutable EGM2008 fine/coarse surfaces. Prefer complete fine
data, retry only on NoData/NoTile, carry actual source, spacing and fine
failure reason. Never mix products inside a derivative stencil; coarse
gets its own native spacing and nine independent samples. Unsupported
geometry, datum mismatch, cancellation, source change or storage error
are not fallback reasons. Both unavailable stays unknown. This is not
a seamless mixed surface: inter-product elevation offsets can still
exist at transitions. Generic profile, contour and visibility policies
need explicit treatment rather than implementing a naive composite
IElevationSurface.

Android point tool is first integration: if the selected dataset is one
of the reserved AWS download IDs and both ESD4 products are installed,
prefer GLO30 regardless of which official ID is selected; keep custom
datasets explicit and do not guess among imports. Pair uses two short
native immutable leases under existing serialization, 4 MiB each. Both
manifests are checked; a damaged/busy installed source fails rather
than hiding the error. Selected ID/revision binding and cancellation
remain under storage monitor. Card shows nominal product and indicates
coarse fallback on a successful calculation. Both absent stays unknown.
No downloads. Native preferred height policy not yet wired to Android
height readout; raster/contour/profile/visibility still use their
single-source paths. Future source picker must make manual vs automatic
choice and source provenance consistent throughout UI. Host fixture
tests cover whole stencil, both missing, incompatible datum, no
fallback on error, real two-product lease, cancellation, and provenance.

### V0.5.2 preferred raster resolution

CalculatePreferredMapRasterRows chooses an entire derivative stencil
per pixel, using the existing preferred derivative policy and the same
fixed/solar lighting conversion as single-source rasters. Source enum
Unavailable/Primary/Fallback accompanies each pixel. No coarse reads
when fine is complete; no zero fill, cross-product gradient or masked
read errors. Mixed tiles may still show genuine differences in
resolution or product elevations at boundaries; no blending claimed.

The JNI row bridge now also returns provenance bytes; MapRaster.info()
describes the primary candidate, fallbackInfo() the optional coarse
candidate and infoAt()/sourceAt() the actual pixel. Two bounded
16 MiB sessions stay open for one tile, cancellation between eight-row
windows. Both use the same registry serialization; no callback inside
the lock. TerrainCatalog shares officialPair validation between raster
and point tools. Existing revision invalidation covers mutations to
either dataset. Explicit custom imports retain single-source behavior.
The current Drape upload consumes only ARGB; provenance is retained in
the calculation result, not exposed as a map coverage overlay or
persistent cache yet. Point-card source remains explicit. Tests cover
mixed boundary, read counts, unavailable provenance, solar parity,
error/cancellation and real installed coarse fallback. Profiles,
contours and visibility remain single-source until their distinct
continuity policies are implemented.

### V0.5.2 preferred DEM contours

Preferred contour cells choose four fine heights or four coarse heights
on the same closed XYZ lattice. No interpolation between products.
Coarse nodes are sampled only if adjacent to an incomplete fine cell,
once per node. A cell filter prevents extracting coarse contours in
fine-complete cells. Extract and stitch each source separately; no
snapping at resolution transitions. A single interval throughout the
pair uses the coarse automatic floor, or explicit manual setting.
Per-tile metadata retains the fallback source and number of coarse
cells; aggregate projected frame does not yet expose these counts.
At a mixed or incomplete tile, hachures are conservatively omitted
until source-aware clipping is available. Real product offsets can
cause contours to terminate or not align at resolution boundaries;
never manufacture joining contour lines. Same-source adjacent tiles
retain exact shared lattice. A fully available coarse-only tile
produces the same geometry as direct coarse calculation. The native
viewport bridge retains two 16 MiB leases, same cancellation boundary
between tiles; officialPair validation shared with point/raster tools.
No network or disk-cache changes. Tests include different-height
constant surfaces, partial coverage, coarse parity and both missing.

### V0.5.2 portable preferred elevation profile

CalculatePreferredProfile reuses the bounded horizontal geometry plan
and preferred height selection. Each available sample retains its
actual primary/fallback source; both missing stays unavailable. Fine
NoData plus coarse NoTile remains NoData (not evidence of absent DEM).
A profile may have complete sample coverage but discontinuous sources.
Statistics count fallback samples, adjacent source transitions and
excluded transition distance; only same-source adjacent available
samples contribute to ascent/descent and known interval distance.
Absolute heights and min/max remain unmodified. No interpolation
across a missing sample or source transition, no synthetic offset.
A coarse-only result can be continuous. If no comparable intervals
exist, ascent/descent remain undefined. Tests cover mixed offsets,
real within-source elevation changes, coarse parity and absent/error
cases. Java route graph still uses its existing single-source path;
bridge, split chart runs and dual-inventory absence proof are next.

### V0.5.2 Android preferred route profile bridge

The official ESD4 pair uses CalculatePreferredProfile through one
bounded JNI request with independent native leases, max 16 MiB each,
cancellation checkpoints per sampled position and absence check.
The transient versioned numeric packet contains original coordinates,
height/status/source and C++ statistics. The conservative sampled
absence proof examines BOTH native inventories while both leases
are retained; nearby installed tiles or voids block MWM fallback.
Java obtains source metadata from validated catalog under cooperative
monitor, decodes the packet, keeps existing single-source paths and
does not recompute mixed statistics. Shared route sampling step is
30 m for the official pair, still limited to 20000 samples; longer
routes may need a future explicit adaptive sampling policy. Complete
sample coverage with source transitions uses incomplete state and
separate known chart runs; no segment across a different source.
Coarse-only is continuous. Existing chart uses ochre for coarse,
theme color for primary, status reports counts, excluded intervals
and comparable distance fraction. Profile display rechecks DEM
revision before first delivery. Final colors and vertical scaling
remain provisional; no Android runtime qualification yet.

### V0.5.2 profile presentation scale

A user-controlled vertical display scale (75/100/150/200/300% of
the default plotting area) changes the viewport height independently
of underlying data, horizontal zoom, height labels and statistics.
It is relative to the default auto-fitted chart, not an absolute
vertical exaggeration ratio to physical horizontal distance.
The pure presentation contract ProfileDisplayScale is independent
of Android and checks pixel bounds/rounding; future platform views
should implement the same user-facing factors. The Android shared
profile renderer resizes its existing chart container, subtracting
fixed vertical decorations before scaling. The full data range and
separate source runs remain; a tall chart can scroll in the existing
container. Available on route DEM/MWM, saved elevation and altitude
measurement charts, hidden for non-altitude measurements. Reset
zoom restores the normal size and horizontal fit; closing/reusing
the renderer for non-altitude resets the view-local choice. No
persistent preference, no recalculation or new network/storage
requests. Tests cover pure height scaling and invalid/overflow
dimensions. Actual touch/scroll, marker position, view resizing and
horizontal zoom retention depend on the Android chart library and
remain subject to emulator/device checks.

### V0.5.2 major contour labels

The existing projected/thinned major contour anchors now build numeric
metre labels using Drape's StaticLabel glyph shaping and texture atlas.
One independent bucket per label, maximum 128 candidates per frame,
light/dark text and contrasting outline. Font size 12 scaled by existing
visual scale. Render-thread collision pass uses actual shaped glyph
bounds projected to the current 2D screen, plus padding. Existing
visible map and search overlay-tree handles are obstacles, never
displaced. Deterministic greedy acceptance rejects offscreen or
overlapping labels; excessive or invalid blocker inventory suppresses
labels. No file reads or new glyph allocation in the render pass.
Labels suppressed while overlay trees need update or in perspective.
Geometry and label resources share existing revision/context epoch
and clear/rebuild path. Labels are horizontal for readability (tangent
alignment deferred); not all map features are represented by overlay
handles, so route strokes, some marks and screen GUI can still overlap.
No claim of full collision avoidance or GPU validation. Portable
screen placement tests exercise priorities, overlap, bounds and limits.
Static UI audit updated to match renamed chart field and require
vertical-scale reset. Run production Drape compile checkpoint again.

### V0.5.2 experimental disposable disk cache storage

FileTerrainCache is a dedicated private directory adapter for derived
data only. Default 1 GiB, adjustable 0..16 GiB (provisional upper
bound), 65536 records, 16 MiB per payload, quota counts envelope and
staged bytes but not filesystem allocation overhead. Logical LRU age
is persisted in canonical filenames; touches rename entries, no wall
clock. SHA-256 binds generation/key/payload; invalid record => miss
and removal. On open discard abandoned stage and obsolete generations;
reject unexpected entries/aliases before deleting anything. One
cooperative owner, serialized operations. No fsync guarantee required:
cache is reconstructible, never stores source DEM. Storage errors
disable that cache instance. The caller must put its directory outside
workspace sync, compute the generation from current immutable sources,
and fall back to calculation on any failure. CopernicusCatalog now
exposes stable inventory identity (manifest and ordered record
key/size/index hashes, no full sample-block verification). Intended
next step: combine ordered source identities and versioned style/
geometry keys, integrate with native tile worker, add settings and
measure real hit/miss costs. Not yet connected to Android or Drape.

### V0.5.2 experimental render-only raster cache integration

The Android raster worker now calls one native cachedRaster request,
keeping immutable ESD4 lease(s) from validated inventory to completion.
The generation hashes ordered content identities and ESR1 algorithm
domain; key hashes XYZ/side/layer/fixed lighting/UTC instant, canonical
big-endian fields. Opacity is excluded. Bump ESR1 whenever the math,
palette, sampling or format changes. Store only straight ARGB bytes,
not analytical heights, statuses or provenance. The analytical
MapRaster API remains uncached. Transparent entirely missing images
are not persisted. One cache owner retains the LRU inventory between
jobs; changing generation/root opens a new owner and discards stale
records. Failure of cache I/O falls back to original computation.
Native callbacks run outside the session registry, at eight-row
boundaries and before return. Uses dedicated app-private getCacheDir
subdirectory outside sync, default 1 GiB. Limit and clear APIs exist,
but user settings not connected yet. Every job still validates source
inventory (including cache hits); index identity does not verify all
compressed samples, so latent block damage not reflected in the index
may remain undetected by cached rendering until verification. No
persistent contour cache. New real JNI timing/bit parity test includes
miss+write and three hits, source publication, style/time, zero limit,
explicit clear and unavailable cache directory. No speed threshold;
measure Android actual behavior before deciding to retain the cache.

### V0.5.2 experimental cache controls and first measurement

Terrain data management has local-only cache quota (integer MiB,
0..16384, default 1024) and explicit disk clear. Changes use the serial
storage worker, no source DEM mutation/revision or sync/network.
A live native inventory trims by LRU immediately. If no inventory is
open, reducing the quota clears old disposable entries instead of
guessing their generation; increasing it preserves the files. A zero
quota does not create a directory, and settings clear existing records.
Errors are reported instead of pretending maintenance succeeded.
Android can independently reclaim its cache directory. A clear does not
purge the currently visible in-memory textures. First host measurement
at 079bef6: ordinary 30.323/30.069/30.324 ms, miss+write 31.350 ms,
hits 1.040/0.742/0.623 ms (one small synthetic dataset, likely warm OS
file cache; not physical flash or phone benchmark). Keep experimental
until device qualification. Fixed Android instrumentation call to use
analytical API for status and render-only API for colors, added isolated
local quota test. 17 mandatory Android instrumentation cases.

## Portable user workspace layout (2027-01-01)

Owner requests ExploreSense/sync and ExploreSense/local to allow copying large resources offline between devices. Define common layout via WorkspaceLayout; sync/{bookmarks,routes,tracks,notes,settings,resources,revisions}, local/{maps,dem,imagery,world}. `sync/resources` represents desired resource identities and sync policy, not physical installed inventory or binaries. Revision graph remains authoritative; categorized files must not become a second divergent store. `local` holds committed transferable data and matching provenance/manifest, never device-specific secrets, caches or staging files. EGM2008 remains package asset. Only sync subtree eligible for cloud provider; local can be copied explicitly offline. Do not automatically delete, overwrite or redownload a resource merely because local inventory differs: inspect manifests/content, resolve conflicts via established resource policy and distinguish installed from desired. Quiesce writers and readers or export a consistent snapshot before external copying; imports validate entire resource identity, compatibility and integrity before publication, rebuild local catalog/cache, preserve existing data on conflict. Android selected folder uses persisted SAF tree permissions (URI, not assumed path); provider-specific positional access, rename and durability must be qualified. If unsupported, explicit staged import/export to private native storage, not silent duplicate of all resources. Desktop uses native canonical chosen filesystem parent. No all-files permission assumption or sync credentials in shared folders. Current API creates/validates real directory skeleton on a trusted filesystem; it does not migrate existing data, activate sync, grant permissions or implement Android SAF. Directory collision/alias fails closed; initialization may leave newly created empty directories on failure, never deletes existing content. Existing Android paths remain in use pending adapters and controlled migration.

## Offline DEM record transfer (2027-01-01)

Portable native CopyTerrainRecord moves no ownership: it copies one already encoded EST4 record between distinct trusted quiescent filesystem dataset roots under both nonblocking cooperative leases. Exact ESD4 manifest binding (including quota) required, explicit matching destination initialization via existing API, no source deletion, no network/re-encoding, 32 KiB streaming stage, full block verification before atomic publication, destination quota checked. Existing equal index/size requires both payloads verified; different or corrupt data is a conflict, never overwritten. Interrupted imports block transfer. Tests include a second WorkspaceLayout local/dem root, identity/height equality, repeat, missing, same root, manifest and record conflict, cancellation and corruption. A single-record operation, not a whole-package transaction or Android SAF implementation. Different quota/manifest needs explicit future migration, not silent rebinding. Physical free space is enforced by actual writes, failure leaves no published partial tile. App registration, transfer UI and external writer quiescence still pending.

## Selective portable resource packages — supersedes public workspace layout (2027-01-01)

Owner replaces the proposed externally transferable ExploreSense/sync and ExploreSense/local directory scheme with explicit selective resource archive export/import. App-managed storage remains private/managed; existing automatic synchronization of user records and desired resource metadata stays unchanged, large binaries never automatically synchronized. WorkspaceLayout and CopyTerrainRecord remain internal/test utilities, not a required public directory or migration target. Use existing CoMaps country tree and stable leaf CountryId (not localized names or transient RegionId array indices), display the same localized region names and hierarchy. Expand groups, deduplicate leaf IDs including disputed/multi-parent entries; version the boundary catalog. Actual packed polygons are available through CountryInfoReader::LoadRegionsFromDisk/GetRegionTriangles. Build a qualified region-to-tile intersection adapter with seam splitting and multi-part polygons, avoiding bbox-only selection and center-only selection; use complete containment/intersection (existing rectangle query must be checked for small disconnected polygons contained in a rectangle), no implicit global data. Vector maps use leaf file identity, DEM and imagery retain native tile layouts and whole intersecting tiles, shared across regions with no duplication. Optional explicit DEM analytic halo, separate GLO30/GLO90 and imagery detail, optional global overview. No implicit downloading missing resources. Show installed counts, omitted/missing and total before export. Proposed .espack ZIP64, store already compressed content, stream with bounded memory, canonical versioned manifest with selected leaf IDs, names, boundary version, resource logical identities/coordinates, version, licence/provenance, lengths and SHA-256; no absolute paths/credentials/cache/settings/user data in resource archive. Import must fail closed on invalid paths, duplicate entries, zip bombs, unsupported versions, corrupted payload, insufficient space, conflicting versions; preserve existing data, skip verified identical entries, explicit conflict resolution, stage and verify before publish, register committed resources and invalidate affected caches; no network or sync actions implied by import. Atomic publication per resource, resumable/cancellable multi-resource transfer with explicit partial status rather than claiming archive-wide transaction. Android use SAF file create/open (not whole-directory permissions); desktop native file picker. Direct source snapshot/leases, no archive-sized extra persistent staging where seekable/streaming provider supports; actual provider and writer qualification pending. First implementation PlanDemArchive selects and deduplicates installed records from resolved leaf memberships, optional halo, exact logical payload sizes, explicit missing lists and catalog identity. No actual ZIP or polygon adapter yet.

## Regional polygon selection adapter (2027-01-01)

Add portable RegionPolygonTiles operating on actual CoMaps packed outer paths in their native Mercator plane. Scan each overlapping latitude band: mark every cell intersected by an edge, and fill paired center scanline crossings to include fully contained tiles. Union of parts, deterministic deduplication, conservative closed contacts, bounded vertices/work and cancellation. Do not approximate a curved Mercator boundary with straight geographic chords, unwrap long edges or invent holes not represented by packed outer paths. Input must be catalog-native seam geometry; split parts retain +/-180 separately. Only Mercator-represented latitudes selected, no implicit coverage beyond caps. Storage ResolveResourceRegions expands selected groups via Storage tree, deduplicates leaf IDs, loads original CountryInfoReader polygons and creates DemArchiveRegion memberships. Missing geometry fails instead of silently using bounding boxes. Map version is not a boundary content pin; final archive must bind packed polygons separately. Pure geometry tests cover islands, concavity, fully enclosed cells, seam parts, polar cap, invalid input and cancel. Core tests pending; actual storage adapter full native compilation and real region fixture not yet verified. No ZIP writer or UI yet.

## ESPM1 resource package manifest and import preflight (2027-01-01)

Implement portable canonical binary ESPM1 manifest (manifest.espm) inside planned ZIP64 .espack: exact boundary digest, map catalog version, sorted stable region IDs and UTF-8 names, sorted unique logical resource identities (kind/provider/key; no multiple versions of same identity), version, license, attribution, uint64 byte lengths, SHA-256, sorted unique region memberships. Explicit global overview only has no memberships. Generated numeric payload entry names never use region or provider strings as paths. Bound to 65536 regions, 262144 resources, 1M memberships, 64 MiB manifest and 16 TiB logical payload; larger selections require multiple archives. Strict version/digest/UTF-8/order/count/size validation, exact stored regular entry inventory, no extras or duplicates. Import preflight identifies new/verify-existing/conflict and logical new bytes; no actual installation, conflict replacement, source authenticity, disk reservation or ZIP parsing. ZIP parser still must check offsets, central/local agreement, encryption, flags, CRC and streaming SHA-256, safe publication, resource-specific validation and licences. No arbitrary user data or network. Tests include >4 GiB resource, roundtrip, malformed manifest/entry inventory and conflict. Binary encoding is an implementation decision for bounded deterministic parsing; no requirement for JSON. Core CI pending.

## Streaming resource ZIP64 profile (2027-01-01)

16921a7 Core 53142245144 passed Linux/Windows/Java. Add portable ResourceZip/WriteResourceZip: canonical ZIP64 stored entries, signed 64-bit descriptors, fixed header fields, manifest first, numeric payload entries in canonical order, strict footer and central/local header agreement, contiguous nonoverlapping data and exact end of file. No general ZIP extraction, compression, encryption, comments, arbitrary entries or multi-disk. Writer streams 64 KiB payload chunks with CRC32 and SHA-256, only returns success if pinned resource digests match. Reader validates structure and manifest before exposing metadata; CopyVerified/VerifyAll check payload CRC and SHA-256 with bounded streaming. Callbacks require immutable read leases and staged destination; failed/cancelled partial output must be discarded by caller. Manifest and bounded metadata held in memory; no payload-sized allocation. Actual >4 GiB I/O, independent ZIP compatibility, platform publication and resource-specific validation/import integration remain open. Tests for roundtrip, mutation, corruption, truncation, flags, name, cancellation and bounded chunks. No APK or UI.

Independent ZIP interoperability CTest invokes the actual C++ writer and reads the resulting fixture using Python standard-library zipfile, verifies exact stored entries, CRC, SHA-256 manifest, payload bytes and ZIP64 footer offsets. Enabled when Python3 interpreter is available. Actual large (>4 GiB) payload transfer remains unmeasured.

## Native resource archive file adapters (2027-01-01)

1cfa865 Core 53143541206 passed all jobs; independent Python ZIP64 test confirmed on Linux. Add ExportResourceArchiveFile/OpenResourceArchiveFile using existing native exclusive staging, flush, full readback and strict ZIP reader; no overwrite, POSIX atomic hard link then unlink, Windows no-replace write-through move. Requires trusted canonical filesystem path, immutable source/serialized reader, hard-link-capable POSIX filesystem; FAT/exFAT or SAF publication not yet supported. UnknownOutcome requires reconciliation, never delete final file. ImportTerrainArchiveRecord consumes a single selected encoded Copernicus EST4 tile, canonical logical record name and exact corresponding dataset.esd metadata, existing initialized matching dataset under cooperative lock, verify ZIP payload, staged full digest and native record blocks, quota, no overwrite and verified identical skip. Metadata convention provider Copernicus, record key TileKey::RecordName, metadata key dataset.esd and matching version. No implicit dataset initialization, quota rebinding, bulk operation, automatic import catalog refresh or arbitrary path extraction. Source manifest/export selection binding and adapters for MWM/imagery, SAF and removable filesystem support pending. Tests use actual encoded DEM, actual .espack file, reopen/import/skip/conflicts/failure/cancellation. Extra full readback doubles archive I/O but bounded memory; performance and >4 GiB physical transfer not yet measured. CI pending.

## Regional DEM archive assembly and batch import (2027-01-01)

Native ExportSelectedDemArchive binds a reviewed catalog identity to a fresh cooperative lease, resolves already-selected leaf tile memberships and optional halo, retains actual per-region membership and deduplicates installed records. One product per call; exact ESD4 binding encoded as version, trusted caller supplies license/attribution and boundary identity. Verifies native blocks and full digest, writes through existing staged ZIP64 file adapter with bounded open readers. Missing files reported in returned plan, no network. ImportSelectedDemArchive accepts strictly increasing explicit tile indices of one product in an already initialized exact matching dataset, validates metadata, all selected archive digests, existing record conflicts and aggregate quota before first publication under one destination lease. Individual native-format checks precede each publication; no archive-wide atomicity. Return completed/verified indices and partial/cancelled/uncertain state if later operation stops. Preflight failure throws without writes. Real fixture tests for actual regional export, shared membership, stale identity and batch invalid-selection/repeat. Multi-product export, new dataset initialization, map/imagery adapters, SAF/exFAT and UI still open. Full archive readbacks and repeated metadata verification cost I/O; performance pending. Fix direct C++ source list in Java CI after b610a65 native Linux/Windows passed but java-core link failed due missing resource_package.cpp/resource_zip.cpp. New checks pending.

## Multi-resolution DEM archives (2027-01-01)

Refactor selected DEM export into preparation under source leases and a common publication pass. ExportCombinedDemArchive accepts explicitly selected GLO30/GLO90 slots, checks product and reviewed identity, holds both immutable leases through publication, shares the canonical region table, sorts resource identities, streams each resource from its own source. Same coordinate at different resolutions remains two distinct entries, metadata per product. Import uses existing product-specific batch API on the same archive; no cross-product transactional guarantee. A selected product with no installed records currently fails the export rather than silently dropping it. Tests cover two resolutions, separate destinations, exact catalog identity and invalid slots. ESD4 binding includes budget; different-budget import must not ignore this digest. Future solution: explicit verified envelope rebinding or separate local quota in a new format, including Java parity; not yet implemented. Fix GCC test temporary region vector warning and separate exact identity from 0.1 m quantized height tolerance at half-step (234.5 m). CI pending.

## Transfer across local DEM quotas (2027-01-01)

Keep installed ESD4/EST4 format unchanged, including exact manifest checksum and local quota binding; do not require a format migration. Native archive import now parses verified source ESD4 (bounded 4096 bytes), requires same product/layout/release/attribution, checks source record length and destination aggregate quota separately, then replaces only the 32-byte EST4 manifest binding after checking original tile/magic/binding. Archive CRC/SHA is on original bytes; stage readback reverses the binding virtually and compares original SHA, then validates all native blocks with destination manifest. Existing local files are checked the same way, so verified repeat across quotas is idempotent. Batch reads metadata once, preserves preflight and partial publication. No height recompression, local quota override, silent repair or model-version conversion. Tests cover two-record cross-quota import, repeat, invalid source binding and existing incompatible model. This changes native .espack import only; raw CopyTerrainRecord and Android UI remain separate work. CI pending.

## Regional vector map archive adapters (2027-01-01)

Native ExportSelectedMapArchive builds current-version regional MWM package from explicit leaf table and trusted installed descriptors, excludes unrelated, bundled world/diff and stale maps, reports absent/stale leaves. ImportMapArchiveFile checks explicit trusted region/version/size and independent catalog validation callback, archive SHA/CRC, staged readback, no replacement and verified repeat. CoMaps Storage adapter ResolveMapArchiveSelection uses registered current on-disk leaves and current countries catalog size/SHA1, localized names; DescribeMapArchiveDestination builds trusted validator independent of archive. SHA1 is inherited catalog integrity, not a signature; fix >4GiB narrowing of remaining bytes in SHA1 reader. No storage reservation, live registration or map update callback yet; caller must own quiescent lease, target path and lifecycle. Native tests use synthetic map bytes with independent validator; actual MWM fixture and full storage build required. One map-only export path at this step, combined map/DEM/imagery and SAF remain pending. No APK.

## Mixed regional map and terrain archives (2027-01-01)

2806541 Core and Repository checks passed. Refactor native map/DEM preparation and one publication router; ExportRegionalArchive accepts explicit optional map selection and optional GLO30/GLO90 reviewed sources. Canonical shared region table, distinct resource kinds, immutable DEM leases across output; map reservation is still caller responsibility. Selected but uninstalled/stale map leaves and empty DEM products appear in missing results without blocking other installed resources. Interrupted DEM stage or stale identity still fails closed, completely empty output rejected. No intermediate archives, no network. Mixed package imports use existing typed map and DEM APIs; no automatic registration or all-resource transaction. Tests exercise synthetic independently verified map plus real encoded DEM records, shared metadata, import subset and missing/empty selections. Actual MWM and packed boundaries still require native storage integration check, SAF/imagery pending.

## CoMaps archive registration checkpoint (2027-01-01)

Add Storage::ImportRegionalMapArchive as synchronous owner-thread integration checkpoint, not a GUI action. Refuse uninitialized storage, unknown/world leaves, active/pending downloads, catalog update and diff application, stale/aliased/bundled map conflicts. Resolve target only through trusted current Storage catalog/version directory; use verified native archive publication. After verified commit, adopt an unregistered final file, register with existing Storage inventory and invoke the established Framework callback (routing/search caches, coverage and Drape invalidation); repeat verified registered imports do not register twice. Explicit manual import revokes workspace deletion ownership, no downloader invocation, no deletion of obsolete maps. Unknown publication or registration failure retains final file and reports reconciliation; existing startup scan may adopt it. No archive-wide transaction. Added native Storage test with synthetic independently pinned map, inventory/callback/idempotence/unknown checks, and actual packed Latvia boundary test. Tests require actual storage test target; current dedicated CI compiles library only. Before GUI connection split heavy I/O into worker verification and owner-thread publication under enforced reservation with lifecycle/cancellation; current synchronous API is only for integration/headless verification. Actual MWM engine registration and native runtime tests not yet verified.

## Split worker map preparation and owner publication (2027-01-01)

Native StageMapArchiveFile creates a move-only RAII PreparedMapArchive capability for a new destination; verifies original ZIP bytes, staged digest and independent provider validator, never publishes on worker. PublishPreparedMapArchive consumes it, rechecks canonical path, region/version/size and independent catalog checksum pin, stage presence/size, cancellation, and atomically publishes without replacing a late occupant. No payload reread on owner thread; private stage must be immutable and external mutation excluded. Storage DescribeNewRegionalMapImport captures trusted descriptor on owner, CommitNewRegionalMapImport revalidates idle/current catalog and absent registered destination, then publishes and uses common registration callback. Existing-map verification/recovery stays synchronous for now. No UI scheduler, root lifetime reservation or actual async job dispatch yet; caller must coordinate storage migration, cancellation and ownership. Tests for stale pin, cancelled commit, late conflict, successful publication and cleanup. CI pending.

## Bounded owner-poll executor for new map imports (2027-01-01)

Add RegionalMapImportTask, implementing ITaskCore with an instance of the existing TaskCoordinator (one running worker, 64 retained records, configurable staging byte budget). Owner obtains trusted new-map descriptor, starts std::async worker with immutable descriptor/archive/stop token only, polls ready future without waiting, transitions to Committing before final Storage callback. Cancellation requests stop and holds reservation until worker has ended and prepared stage is destroyed; destructor requests stop and joins, never commits on teardown. No detached callbacks or worker Storage references. Coarse TaskError Io for preparation/commit failures including reconciliation; no detailed progress yet. Caller owns exclusive archive use and storage-root migration exclusion while Busy, must destroy before Storage; not integrated into GUI, central application-wide coordinator or existing-file path yet. Focused offline test drives actual executor, cancellation, reservation, duplicate admission and successful owner registration. Native CI pending.

## Safe no-replace publication on removable filesystems (2027-01-01)

Linux/Android native file publication first attempts renameat2(RENAME_NOREPLACE) via syscall when available. Existing target is never replaced; only unsupported-operation errors fall back to existing hard-link publication. Other potentially ambiguous errors retain stage and report UnknownOutcome. Successful publication still syncs destination directory. Windows write-through move unchanged. Added dedicated native storage CI test on an actual loop-mounted exFAT image, with network namespace disabled, explicit filesystem and test execution gates. This is not yet a passed exFAT result; FAT32 limits, non-supporting kernels/filesystems, Android SAF/document providers, and real >4 GiB transfer remain unqualified. No fallback to ordinary replacing rename.

## Seekable document descriptor interchange (2027-01-01)

89d6348 Core Linux/Windows/Java, native CoMaps registration/worker/exFAT and repository passed. Add exact ResourceZipSize (metadata only, including all container overhead). POSIX OpenResourceArchiveDescriptor duplicates borrowed fd CLOEXEC, requires seekable regular known-size resource, uses bounded pread preserving caller offset and independent lifetime. WriteResourceArchiveDescriptor only accepts exclusively owned freshly created empty read/write seekable document (reject append/nonempty), positional writes, fsync and full structural/hash readback; no truncation. No atomic provider publication claim: on failure caller must discard its own new partial document; no arbitrary deletion by native code. Provider must guarantee immutable input and exclusive output; pipe/unknown-size unsupported, no automatic whole-archive copy. Actual Android ParcelFileDescriptor/JNI and SAF picker/cleanup still pending; Windows native path unchanged. Tests cover exact >4GiB preflight, descriptor lifetime/position, import, refusal to overwrite and cancellation. New Core pending.

Android bridge now supports read-only document preview and explicit full verification through a user-selected content URI, via ContentResolver.openFileDescriptor and native borrowed descriptor. Cancellation checkpoint is synchronous and must not outlive JNI call; checked on bounded pread calls, no registry lock, no retained JNI reference. Local FileProvider fixture in ART is not a qualification of arbitrary SAF/cloud providers. Document selection UI, typed resource import and direct selected export to URI, provider cleanup and cancellation of blocking provider operations remain open.

## Direct mixed regional document export and precommit cancellation (2027-01-01)

cc9c5a6 Core Linux/Windows/Java, native Storage/exFAT, Repository and Android 20 mandatory ART cases passed. Refactor regional export to a common sink under both source leases; POSIX ExportRegionalArchiveDescriptor uses existing mixed map/GLO30/GLO90 planner and new empty descriptor writer without intermediate archive. Publication status means fully verified bytes, not atomic provider transaction. Add optional synchronous cooperative checkpoint to single-record native DEM archive import (source reads already support callback, stage writes/flush/readback and last check before commit); no callback after final publication begins. Tests compare direct descriptor mixed export to filesystem export manifest and size; Android bridge and document ownership/cleanup still separate. CI pending.

## Android selected DEM document import (2027-01-01)

Preview includes SHA-256 of canonical complete manifest; selected tile import reopens content URI, compares pin, finds exact Copernicus product/coordinate and uses native verified one-record import into explicitly selected initialized ESD4 managed dataset. TerrainData increments render mutation revision even on errors/uncertain publication; TerrainCatalog serializes and checks format, native lease and quota apply. Java cancellation checkpoint on descriptor reads and native stage/verify/last prepublication check, never after irreversible commit. No persistent document grant, network, automatic resource selection or replacement. Single tile API, not full SAF selection UI or batch orchestration; provider blocking I/O cannot be forcibly interrupted. Tests pending.

## Android selected DEM batch bridge (2027-01-01)

One product per explicitly selected managed destination. Sorted canonical resource indices and reviewed manifest SHA-256 pin, one seekable document descriptor, whole-selection preflight under native destination lease. Cooperative checkpoints on descriptor reads, preflight existing records, stage and before publication. Partial terminal result contains exact published/verified prefix and stopped index; Java validates result partition, render epoch advances even on partial outcome. No cancellation after final publication. Callback must not reenter, block or throw; callback exception becomes failed native operation (partial result retained). Provider close errors or VM failure still require inventory reconciliation. UI listing, automatic new datasets, multi-product orchestration and actual Android regression pending.

## Regional archive import selection (2027-01-01)

Portable metadata-only SelectRegionalPackageResources resolves explicitly selected canonical archive region indices and map/GLO30/GLO90 flags to separate sorted record lists plus required product metadata. Shared tiles counted once, exact selected payload bytes including metadata, absent region/product pairs distinguished from coverage guarantees. Validate supported providers and metadata version/membership, never infer paths, select overview/imagery, or start downloads. UI must bind indices to the reviewed manifest SHA-256 and independently validate current map catalog and DEM model before publication. No claim of complete geographic coverage or payload integrity from this selection. Tests pending.

## Pinned Android regional archive review (2027-01-01)

Read-only document adapters list canonical archive region IDs/names using bounded standard UTF-8 transport and select explicit region/product sets using the shared native planner. Both reopen the descriptor and verify the previously reviewed manifest digest; Java immutable results carry the pin and canonical resource indices, exact payload bytes and absent pairs. No device catalog trust or installation implied. Cancellation checked on descriptor reads and before/after bounded native planning; blocking provider I/O remains outside control. Extended ART batch fixture pending next emulator checkpoint.

## Reviewed descriptor map preparation (2027-01-01)

One shared native reviewed-manifest opener for descriptor consumers; worker-only StageMapArchiveDescriptor delegates to the existing independently validated split map import. The returned capability owns only the staged map, not source descriptor or checkpoint. Cancellation before publication cleans private stage, including after synchronous trusted catalog validation. Owner must revalidate current catalog and destination, commit and register; no Java map lifecycle binding yet. Tests pending.

## Cooperative document export boundary (2027-01-01)

The regional descriptor export opens and validates the exclusive empty output before expensive source preparation and rechecks emptiness before writing. Optional synchronous checkpoint is threaded through native source readers and output write/flush/readback; no callback retained after the operation. Independent map validator, provider calls and bounded CPU-only planning are not forcibly interruptible. Cancellation can leave even a full-length but unqualified document; caller owns cleanup. No overwrite, automatic deletion or atomic SAF commit implied. Tests pending.

## Descriptor-backed regional map task (2027-01-01)

Extend the existing owner-polled single-worker task rather than introducing a second JNI-owned executor. Owner duplicates a selected read descriptor and captures trusted destination, reviewed manifest pin and index; worker opens, verifies and stages, releases source before returning prepared capability. No archive parsing on owner, no worker access to Storage. Existing byte reservation and cancellation acknowledgement survive until stage destruction; owner revalidates and commits. Caller still excludes storage-root migration/external writes, and Android lifecycle binding remains pending. Tests pending.

## Android owner storage move exclusion (2027-01-01)

Android Framework owns the regional map task and destroys it before its native Storage. Storage owner serializes move lease admission with import admission; settings retains lease across background move and final owner directory/config switch, not just native directory setter. Direct directory switch refuses active import. Failed move no longer changes configured root; legacy move algorithm itself remains nontransactional and requires separate audit. No map task JNI start exposed in this checkpoint. Android runtime qualification pending.

## Android map task bridge (2027-01-01)

SDK main Handler polls the Framework-owned native task only while active, independent of Activity lifetime. Worker opens selected content descriptor, main admission duplicates it and captures pin/index, caller closes original. Native worker owns no JNI references. Status is process-local, cancellation only before commit, terminal record must be forgotten explicitly. A failure during commit is not a rollback guarantee. Trusted map bytes checked against free space; no physical allocation guarantee. Android integration test and UI pending.
