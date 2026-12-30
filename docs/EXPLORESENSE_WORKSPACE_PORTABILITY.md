# ExploreSense workspace portability

First extraction: `libs/workspace/resource_policy` mirrors the pure Java
`ResourceScope` and `ResourceReconciler` rules. Device identity is an opaque
16-byte value; no paths, URLs, network calls, Java or platform services occur
in the kernel. A global scope stores exclusions; a finite scope stores
inclusions. An empty finite scope means removed, not permission to delete.

The set-level merge checks only additive changes from one base. It must not be
used as proof of revision provenance. The future history evaluator must prove
direct SYNC_HERE siblings on the same parent and reject missing histories,
invalid IDs, malformed revisions and unsafe resolution. The reconciliation
function accepts an already evaluated snapshot, returns advisory actions and
blocks incomplete/conflicting/empty histories and unsupported providers.
Physical removal still requires explicit current authorization, ownership
provenance, a local one-shot claim and a provider-side safety recheck. Existing
OUTDATED resources are left alone, matching Java policy.

The original Android implementation remains active. No change to on-disk
formats, sync transport, resource downloads or APK request marker in this
checkpoint. The standalone tests exercise scope limits, additions, exclusions
and the entire 12,288-case reconciliation input table plus boundary cases.
They compare against a direct transcription of the Java decision rules,
not a cross-language serialized revision replay.

Next: common revision graph and resource operation provenance, inventory and
ownership evidence, then note/revision/conflict models, filesystem adapters and
actual Android integration. Keep large download payloads device-local; sync
only resource metadata. Select a shared Markdown parser strategy separately.

## Verification

[Core Check 52762455671](https://github.com/yurandrey/ExploreSense/actions/runs/52762455671): 12311 workspace assertions passed on Linux GCC, Windows MSVC and standalone Linux. All prior core tests and portability checks passed. [Repository Check 52762455464](https://github.com/yurandrey/ExploreSense/actions/runs/52762455464) passed. Local GCC -O3 test of the exact committed source/test blobs also passed. No APK or full engine build.

## Revision graph and canonical envelope

The new portable Revision implements ESR1, including big-endian UUID bytes,
ASCII kind and sorted lowercase SHA-256 parent IDs, canonical tombstones and
bounded payloads (16 MiB, 128 parents). Decode checks exact content ID, strict
field order, lengths and full consumption. The digest is an integrity check,
not a signature. The existing terrain SHA-256 implementation is moved into
the shared portable_hash target; terrain keeps its existing API.

RevisionHistory uses a deterministic iterative topological traversal of at
most 10,000 records. Duplicate deliveries are idempotent, wrong object/kind
are rejected, missing parents block mutation, and every conflict resolution
must name the exact current heads. Unlike a partial ancestry lookup, the new
ownership ancestry predicate rejects the entire incomplete graph. It never
uses wall-clock timestamps. Shared fixed Java/native ESR1 fixtures cover
non-ASCII payloads, a concurrent edit and tombstone, and multi-parent merge.
The tests also exercise byte corruption, canonical parsing and deep histories.

The graph is not yet a complete resource operation evaluator or note
synchronizer. Aggregate replica capacity, file publication, identity binding,
and UI review revalidation remain separate layers. Android remains on Java;
no format changes, APK request, or deletion of original implementations.

## Portability checkpoint — canonical workspace revisions (2026-12-30)

Source [997fffc](https://github.com/yurandrey/ExploreSense/commit/997fffc5e7568d9c447b225783bd4f97a96c1f87) adds `libs/workspace/revision.hpp/.cpp`: immutable ESR1 revisions, canonical big-endian envelope, strict bounded decoder, SHA-256 IDs, idempotent duplicate delivery, deterministic iterative topological ordering, missing ancestor detection, strict causal ancestry and reviewed-head conflict resolution. The incomplete graph cannot authorize editing, resolving or causal ownership. Limits remain 16 MiB per revision payload, 128 parents and 10,000 input revisions; the existing Java replica's independent aggregate 32 MiB cap must still be implemented at the shared replica boundary before integration. No timestamp winner and no automatic deletion based on missing files. The existing native SHA-256 implementation is shared through `libs/portable_hash` with the terrain API retained. Hashes identify content; they are not signatures.

[Core Check 52764996869](https://github.com/yurandrey/ExploreSense/actions/runs/52764996869) passed all three jobs. Native: 1551 terrain + 303 instruments + 678 geodesy + 12311 resource policy + 600 revision assertions = 15443 per execution on GCC/Linux, MSVC/Windows and standalone Linux. Java: 458 JUnit tests (208 + 1 ESR1 fixture + 249). Independently computed fixed ESR1 IDs match Java and C++ for four records including UTF-8 payload, edit, tombstone and multi-parent resolution; both decoders round-trip their own canonical records. Native tests cover corruption of every byte in the fixtures, truncation, noncanonical booleans and parent order, stale conflict heads, missing ancestry and a 10,000-record chain. [Repository Check 52764996798](https://github.com/yurandrey/ExploreSense/actions/runs/52764996798) passed. This is fixed-fixture format parity, not a live cross-device synchronization test. Full engine, Android JNI and physical storage not tested. No APK request or format changes. Next: resource operation payload/causal evaluation, explicit removal provenance, inventory and replica capacity; then note sync and shared Markdown strategy.

