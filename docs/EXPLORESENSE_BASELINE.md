# ExploreSense — V0.0 baseline

- Upstream CoMaps commit: `deaa5c7973ec4c718c78352ed95870aafdab0d42`.
- Buildable fork baseline: `e7a55fc10d04d75d0733986512346e6ef411a91f`.
- GitHub Actions run [51375881758](https://github.com/yurandrey/ExploreSense/actions/runs/51375881758): Android Lint, WebBeta ARM64, FdroidDebug ARM32 all successful.
- User reported the WebBeta baseline running on the phone without apparent issues; individual features have not been independently verified.
- Keep upstream Java/JNI namespace and map/routing behavior intact. ExploreSense application ID base: `org.exploresense.app`; beta suffix `.test` and debug suffix `.debug` remain.
- Interim builds use the upstream debug signing key for testing only. Do not distribute as production releases.
- Upstream license, copyright and attribution must be preserved.
- Next: verify rebranded APK, integrate approved artwork, configure project-owned signing, then implement new features.
