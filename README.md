# ExploreSense

Offline-first Android navigator for hiking, outdoor travel and independent field work.

ExploreSense is a fork of [CoMaps](https://codeberg.org/comaps/comaps), itself derived from [Organic Maps](https://github.com/organicmaps/organicmaps). Maps are based on [OpenStreetMap](https://www.openstreetmap.org/).

**Development status:** pre-release V0.5. The primary development branch is [`main`](https://github.com/yurandrey/ExploreSense/tree/main). The previous `v0.0-baseline` branch is retained as a historical checkpoint. Android is the current target; desktop builds are future work.

## Features

- Offline maps, search, walking, cycling and driving navigation.
- Route planning and distance measurement, elevation profiles, bookmarks and track recording.
- Local Markdown notes with links to saved map objects, offline workspace and data exchange.
- Compass, sensor instruments, coordinates, QR utilities and astronomical calculations.
- Offline Copernicus terrain tools: GLO-30/GLO-90 downloads, compressed elevation storage, contours, slope, aspect, hillshade and visibility. **V0.5 integration is still in progress:** calculation cores and storage are implemented, but not all tools are available through the map UI or validated on a device.

The application is designed to work offline after required resources have been downloaded. No telemetry or analytics; crash diagnostics remain local. See the [current development status](docs/EXPLORESENSE_STATUS.md) for precise limitations and remaining work.

## Documentation

| Document | Purpose |
| --- | --- |
| [Build and verification](docs/EXPLORESENSE_BUILD.md) | ExploreSense-specific checkout and release rules |
| [Documentation index](docs/EXPLORESENSE_INDEX.md) | Source structure and technical references |
| [Current status and roadmap](docs/EXPLORESENSE_STATUS.md) | Milestones, verification and outstanding work |
| [Development log](docs/EXPLORESENSE_DEVELOPMENT_STATE.md) | Detailed historical checkpoints |
| [Terrain design](docs/EXPLORESENSE_TERRAIN_PLAN.md) | V0.5 algorithms, storage and data sources |
| [Acceptance checklist](docs/EXPLORESENSE_V0.4.3_ACCEPTANCE.md) | Device verification and deferred tests |
| [Licence assessment](docs/EXPLORESENSE_LICENSE_AUDIT.md) | GPL policy and outstanding distribution audit |

## Source and verification

```sh
git clone --branch main --recurse-submodules https://github.com/yurandrey/ExploreSense.git
cd ExploreSense
```

See the [ExploreSense build guide](docs/EXPLORESENSE_BUILD.md) and [inherited build reference](docs/INSTALL.md) for shared toolchain prerequisites, and [GitHub Actions](https://github.com/yurandrey/ExploreSense/actions) for the ExploreSense-specific workflows and exact build results. The inherited reference still contains CoMaps-specific examples; use this repository and branch instead.

Ordinary development pushes run selected lightweight checks. Android APK builds are owner-authorized control checkpoints. Do not modify the build-request marker or restart a failed APK build without approval. Use the source SHA and artifact from the specific authorized run; upstream CoMaps app-store links and signing fingerprints do not identify ExploreSense builds.

## Licence and acknowledgements

ExploreSense is licensed as a combined program under [GPL-3.0-or-later](LICENSE). Original Apache-2.0 grants and third-party terms remain in effect. See the [licence scope](LICENSES/README.md), [original Apache licence](LICENSES/Apache-2.0.txt), [NOTICE](NOTICE), [third-party and data credits](data/copyright.html) and [distribution audit](docs/EXPLORESENSE_LICENSE_AUDIT.md). The project licence has been adopted; the complete binary distribution audit is still open.

CoMaps, Organic Maps, Maps.ME and all upstream contributors are acknowledged for the inherited code and resources. Third-party components, map data, elevation models and other resources retain their applicable licences and attribution requirements.

## Feedback

See [contribution rules](CONTRIBUTING.md) before submitting code.

Use the [ExploreSense issue tracker](https://github.com/yurandrey/ExploreSense/issues) for bugs and feature requests. Include the version or source SHA, Android version and reproduction steps; redact personal location data and other private information from logs.
