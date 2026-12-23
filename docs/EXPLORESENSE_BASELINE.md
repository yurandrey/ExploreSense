# ExploreSense — V0.0 baseline

- Upstream CoMaps commit: `deaa5c7973ec4c718c78352ed95870aafdab0d42`.
- Buildable fork baseline: `e7a55fc10d04d75d0733986512346e6ef411a91f`.
- GitHub Actions run [51375881758](https://github.com/yurandrey/ExploreSense/actions/runs/51375881758): Android Lint, WebBeta ARM64, FdroidDebug ARM32 all successful.
- User reported the WebBeta baseline running on the phone without apparent issues; individual features have not been independently verified.
- Keep upstream Java/JNI namespace and map/routing behavior intact. ExploreSense application ID base: `org.exploresense.app`; beta suffix `.test` and debug suffix `.debug` remain.
- Interim builds use the upstream debug signing key for testing only. Do not distribute as production releases.
- Upstream license, copyright and attribution must be preserved.
- Next: verify rebranded APK, integrate approved artwork, configure project-owned signing, then implement new features.

## Checkpoint V0.0 / first UI adjustment

- V0.0.4 rebranded build run 51381812837: both architectures and lint passed.
- V0.0.5: approved source SVG stored at docs/branding/ExploreSense.svg; adaptive, legacy, splash, About and monochrome Android resources updated. Android runtime rendering remains to be tested.
- V0.0.6: manual build profiles and private release signing support; no private key has been provisioned.
- Initial V0.1 adjustment: About shortcut and duplicate map-menu entry removed; the existing Settings > About screen remains. Legacy help shortcut preference falls back to disabled; other configurable buttons and explicit help commands retained.
- About screen identifies ExploreSense and credits upstream CoMaps and Organic Maps. Upstream community/support links and licenses retained. Further review of localized text, service endpoints and store assets is pending.
- Next checkpoint: arm64-test, lint, install alongside the earlier Test APK and inspect launcher, splash, settings, About, map and routing. Do not mark the baseline accepted before the checks pass.

## Integrated V0.1 candidate

The working branch contains the requested V0.1 interface and location-tool additions, including independent A-GPS, screen timeout override, speedometer, configurable map data panel, QR export/import and seven appearance choices. Manual ARM64 WebBeta build and targeted tests are the next checkpoint. No post-baseline full Android build has yet run. See docs/EXPLORESENSE_V0.1_ACCEPTANCE.md for source checks, known limitations and the phone acceptance procedure. Keep V0.1 marked unverified until the build and acceptance tests actually pass.

## Explicit checkpoint request

Android Check remains manually dispatchable. For repository integrations without a workflow-dispatch action, a change to .github/exploresense-build-request.txt on v0.0-baseline explicitly requests one ARM64 WebBeta checkpoint. Ordinary development commits do not match the push path filter. Only change that marker when a build is requested or approved. Other manual build_scope selections remain available through workflow_dispatch.
