# ExploreSense documentation

## Start here

- [Current status and roadmap](EXPLORESENSE_STATUS.md): concise milestone overview and remaining work.
- [Development log](EXPLORESENSE_DEVELOPMENT_STATE.md): detailed historical checkpoints, exact source and CI evidence. Kept for traceability; not a user manual.
- [Offline terrain design](EXPLORESENSE_TERRAIN_PLAN.md): V0.5 architecture and historical decisions; newer approved decisions supersede older proposals.
- [Platform portability audit](EXPLORESENSE_PORTABILITY_AUDIT.md): shared-core inventory, Android coupling points and Linux/Windows migration plan.
- [V0.4.3 acceptance checklist](EXPLORESENSE_V0.4.3_ACCEPTANCE.md): device tests and deferred final acceptance.
- [Licence migration assessment](EXPLORESENSE_LICENSE_AUDIT.md): adopted GPL policy and outstanding distribution inventory.

## Source and build

The canonical development branch is `main`. The previous `v0.0-baseline` branch is retained as a historical checkpoint; do not use it for new changes. APK builds are explicitly authorized checkpoints only; ordinary source pushes may run lightweight checks.

The inherited upstream documents remain useful for shared architecture and prerequisites but are **not** ExploreSense release instructions. In particular, use the ExploreSense clone URL and active branch, not the CoMaps clone/store links.

- [ExploreSense build and verification](EXPLORESENSE_BUILD.md)
- [ExploreSense contribution rules](../CONTRIBUTING.md)
- [Licence scope](../LICENSES/README.md)
- [Upstream build reference](INSTALL.md)
- [Directory structure](STRUCTURE.md)
- [Upstream contribution reference](CONTRIBUTING.md)
- [Java style](JAVA_STYLE.md)
- [C++ style](CPP_STYLE.md)

## Code layout

- `android/app/`: ExploreSense Android UI, terrain, notes and workspace integration.
- `android/sdk/`: Android SDK and JNI bridge.
- `libs/`: shared native engine.
- `3party/`: third-party libraries; retain their licence files and pinned revisions.
- `data/`: map metadata, styles, resources and legal credits.
- `tools/`: build, generation and standalone verification scripts.
- `.github/workflows/`: verification and explicitly requested APK workflows.
- `docs/`: technical plans, checkpoints and inherited references.

Keep paths stable until build references are audited. Do not delete platform source or historical documentation just because the Android UI is the current target.
