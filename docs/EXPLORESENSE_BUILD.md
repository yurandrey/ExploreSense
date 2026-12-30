# ExploreSense — build and verification

## Source checkout

```sh
git clone --branch main --recurse-submodules https://github.com/yurandrey/ExploreSense.git
cd ExploreSense
```

Android is the current development target. The inherited [build reference](INSTALL.md) describes shared platform/toolchain setup; use ExploreSense source and workflows, not its CoMaps distribution or signing instructions.

## Verification levels

| Level | Purpose |
| --- | --- |
| Lightweight core checks | Pure Java regression tests, UI syntax/resource audits and report inventory. No APK. |
| Android Emulator Check | Separate x86_64 WebDebug instrumentation on API 35; logs and reports only. See [emulator verification](EXPLORESENSE_EMULATOR_TESTS.md). |
| Android Check (checkpoint) | WebBeta ARM64 (default checkpoint), Lint, Android unit tests and native regressions. |
| Device acceptance | Test a specific APK on a device; record exact source SHA and artifact. |
| Final release | Full acceptance, distribution licence audit, source availability and release review. |

The separate emulator workflow uses its own request marker; it does not change the device APK request marker. The full Android workflow remains gated by an explicit build-request marker change on `main` or manual dispatch. On 2026-12-31 the user authorized the development assistant to initiate necessary application builds and justified retries independently, without a separate approval each time. Use meaningful integration checkpoints, not every ordinary commit; diagnose failures before retry. This is not authorization to publish a release or change signing. Use the actual workflow artifact, not an upstream APK. The application ID, signing configuration and version mechanism are not changed by repository housekeeping.

## Release obligations

Before distribution, verify the [licence audit](EXPLORESENSE_LICENSE_AUDIT.md) and [licence scope](../LICENSES/README.md). Provide corresponding source for the exact distributed binary, applicable build scripts and installation information. Record the pinned submodules/dependencies, source commit, artifact checksums and retained licences. Do not publish private signing keys or credentials. Map and elevation data have separate terms.

[Actions](https://github.com/yurandrey/ExploreSense/actions) · [Acceptance checklist](EXPLORESENSE_V0.4.3_ACCEPTANCE.md)
