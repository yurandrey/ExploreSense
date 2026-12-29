# ExploreSense — GPL migration assessment

Status: preliminary compatibility review, **not a licence change** (2026-12-29). The existing root [LICENSE](../LICENSE) is Apache-2.0. The proposed licence for the combined ExploreSense program and new project-owned contributions is GPL-3.0-or-later, subject to owner approval and completion of the inventory below.

## Legal basis

CoMaps and inherited Organic Maps code use Apache-2.0. Apache-2.0 permits distribution of derivative works under compatible terms subject to its retained obligations. The Apache Software Foundation confirms compatibility with GPL version 3, not GPL version 2 only: https://www.apache.org/licenses/GPL-compatibility.html. CoMaps confirms its licence: https://www.comaps.app/support/can-i-use-the-comaps-source-code-in-my-project-what-s-the-license/.

Retain upstream copyright notices, Apache licence text, NOTICE and relevant attribution, and mark changed files as required. Original Apache-licensed portions retain their original licence; existing grants are not revoked. Do not blanket-relabel third-party files. A GPL-3.0-or-later choice for the combined work does not automatically make every asset or data set GPL.

## Initial inventory

Evidence inspected at source checkpoint c406ee979e38bb7eeb8c9d467cdf5e4c0687eed4: root LICENSE, NOTICE, data/copyright.html, .gitmodules, 3party/CMakeLists.txt, Android version catalog and application Gradle dependencies.

| Area | Evidence / next action |
| --- | --- |
| Core CoMaps/Organic Maps | Apache-2.0; retain notices and original licence text. |
| Native libraries | Existing credits list MIT, BSD, Boost, zlib, Artistic 2.0, FreeType, ICU, Apache and other terms. Verify exact pinned revisions, linked targets and any exceptions. |
| GeographicLib Java and adapted geoid interpolation | Verify exact upstream revision/notice; adapted Egm2008Grid includes MIT notice. Keep it. |
| Android runtime | Resolve full dependency graph for the actual WebBeta/release variant, including AndroidX, Kotlin, microG, Markwon, ZXing, CameraX, charts and jndcrash; review transitive dependencies and bundled native code. |
| Build/test tools | Classify separately from APK runtime. Verify tool and generated-output terms. |
| Map data | OSM ODbL and upstream data attributions; separate terms, not relicensed by GPL. |
| Copernicus / EGM2008 resources | Verify provider-specific distribution, adaptation, attribution and data terms; separate from application code. |
| Other data and assets | Credits include Sonny, Wikipedia, gb-postcode-data (GPLv2 label), fonts (OFL/LGPL and others), icons including Freepik Free License. Trace exact files, actual inclusion, derivative/aggregation status and terms. Freepik and GPLv2-only material need particular review; a credit entry alone does not establish a conflict or even that the material is shipped. |

No complete dependency SBOM, recursive licence scan, binary inventory or legal clearance has been performed. Do not declare the entire distributable GPL-compatible until these checks are resolved.

## Migration checklist

1. Obtain owner approval of the GPL version and scope. Confirm rights to project-owned contributions.
2. Inventory exact source, submodule revisions, resolved Android dependencies, native link graph, fonts/icons and bundled/generated assets for each shipped variant. Record licence, copyright, source and distribution obligations.
3. Resolve incompatible or unclear components by lawful licence choice, replacement or removal, without silently dropping application features.
4. Add verbatim GPLv3 text and scoped licence declaration, retain the original Apache text and NOTICE, existing per-file notices and third-party credits. Add appropriate SPDX identifiers to project-owned files only after review.
5. Update README, package metadata, in-app legal page and release documentation. Keep data/resource terms separate.
6. For distributed GPL binaries, provide corresponding source for the exact build, including required build scripts and applicable installation information. Keep reproducible source links with APK releases; do not publish secrets or signing keys.
7. Verify distribution and test at an explicitly authorized release checkpoint.

This is a technical licensing assessment, not legal certification.
