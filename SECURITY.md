# Security

## Reporting a vulnerability

Report vulnerabilities to the ExploreSense repository owner. If GitHub private vulnerability reporting is enabled, use the repository's [Security tab](https://github.com/yurandrey/ExploreSense/security) to submit a private report. Otherwise request a private contact channel from the owner without publishing exploit details, private location data or credentials. Ordinary non-sensitive bugs can be reported in [Issues](https://github.com/yurandrey/ExploreSense/issues).

## Verifying builds

ExploreSense is a pre-release Android project. Verify an APK against the exact artifact and source commit of the authorized [ExploreSense Actions run](https://github.com/yurandrey/ExploreSense/actions). The inherited CoMaps signing fingerprints do not identify ExploreSense. No public release signing fingerprint is asserted here. Debug/test keys must never be treated as trusted release keys.

Do not upload private signing keys, credentials or user data. See [build and verification](docs/EXPLORESENSE_BUILD.md) for release requirements.
