# ExploreSense — build and verification

## Source checkout

```sh
git clone --branch v0.0-baseline --recurse-submodules https://github.com/yurandrey/ExploreSense.git
cd ExploreSense
```

Android is the current development target. The inherited [build reference](INSTALL.md) describes shared platform/toolchain setup; use ExploreSense source and workflows, not its CoMaps distribution or signing instructions.

## Verification levels

| Level | Purpose |
| --- | --- |
| Lightweight core checks | Pure Java regression tests, UI syntax/resource audits and report inventory. No APK. |
| Authorized Android Check | WebBeta ARM64 (default checkpoint), Lint, Android unit tests and native regressions. |
| Device acceptance | Test a specific APK on a device; record exact source SHA and artifact. |
| Final release | Full acceptance, distribution licence audit, source availability and release review. |

The full Android workflow runs only on an explicit build-request marker change on the designated development branch, or an explicitly authorized manual dispatch. Do not edit the marker merely to rerun checks. Do not restart a failed APK build without approval. Use the actual workflow artifact, not an upstream APK. The application ID, signing configuration and version mechanism are not changed by repository housekeeping.

## Release obligations

Before distribution, verify the [licence audit](EXPLORESENSE_LICENSE_AUDIT.md) and [licence scope](../LICENSES/README.md). Provide corresponding source for the exact distributed binary, applicable build scripts and installation information. Record the pinned submodules/dependencies, source commit, artifact checksums and retained licences. Do not publish private signing keys or credentials. Map and elevation data have separate terms.

[Actions](https://github.com/yurandrey/ExploreSense/actions) · [Acceptance checklist](EXPLORESENSE_V0.4.3_ACCEPTANCE.md)
