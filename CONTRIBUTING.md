# Contributing to ExploreSense

Use the [ExploreSense issue tracker](https://github.com/yurandrey/ExploreSense/issues) and submit changes against the active development branch. See [current status](docs/EXPLORESENSE_STATUS.md) and [repository documentation](docs/EXPLORESENSE_INDEX.md) before changing architecture or user-facing behavior.

- Keep changes focused, document the reason, preserve existing data and functions.
- Include regression tests and exact verification results. Lightweight tests are not a substitute for Android compilation or device acceptance.
- Do not trigger an Android checkpoint build or restart a failed build without explicit owner approval.
- Never commit credentials, private signing keys, real user data, downloaded map/DEM caches or build outputs.
- Respect the [licence scope](LICENSES/README.md): new project-owned contributions are GPL-3.0-or-later. Preserve upstream copyright and licence notices; identify copied/adapted code and its exact origin. Sign off contributions only if you can truthfully make the [Developer Certificate of Origin](https://developercertificate.org/) declaration.
- Keep network operations explicit and resource-related; no telemetry or unrelated network requests.

Shared coding conventions: [Java](docs/JAVA_STYLE.md), [C++](docs/CPP_STYLE.md). The inherited [CoMaps contribution guide](docs/CONTRIBUTING.md) is a reference for upstream work, not the ExploreSense submission policy.
