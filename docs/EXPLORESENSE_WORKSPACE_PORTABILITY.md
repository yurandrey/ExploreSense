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
