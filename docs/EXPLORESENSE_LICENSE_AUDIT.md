# ExploreSense — GPL migration assessment

Status: owner approved **GPL-3.0-or-later** on 2026-12-29. Root [LICENSE](../LICENSE) now contains GPLv3; [licence scope](../LICENSES/README.md) records the or-later grant and retained third-party terms. The original Apache-2.0 text is in [LICENSES/Apache-2.0.txt](../LICENSES/Apache-2.0.txt). The full distribution inventory is still open.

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

1. **Owner approval obtained.** Confirm rights to any contributions not controlled by the owner.
2. Inventory exact source, submodule revisions, resolved Android dependencies, native link graph, fonts/icons and bundled/generated assets for each shipped variant. Record licence, copyright, source and distribution obligations.
3. Resolve incompatible or unclear components by lawful licence choice, replacement or removal, without silently dropping application features.
4. **Root GPLv3 text and scope added; Apache text and NOTICE preserved.** Add per-file SPDX identifiers to project-owned files only after provenance review.
5. Update README, package metadata, in-app legal page and release documentation. Keep data/resource terms separate.
6. For distributed GPL binaries, provide corresponding source for the exact build, including required build scripts and applicable installation information. Keep reproducible source links with APK releases; do not publish secrets or signing keys.
7. Verify distribution and test at an explicitly authorized release checkpoint.

This is a technical licensing assessment, not legal certification.

## Repository migration evidence (2026-12-29)

The repository policy and full GPLv3 text are now present on main. The original Apache licence and upstream NOTICE were compared byte-for-byte against c406ee979e38bb7eeb8c9d467cdf5e4c0687eed4 by Repository Check; the offline legal page contains the same GPL text and the Android asset resolves to the shared page. Existing upstream credits remain intact. The policy does not certify third-party compatibility.

- [Repository Check 52604990254](https://github.com/yurandrey/ExploreSense/actions/runs/52604990254) inventoried 23 pinned submodules and tracked licence/notice files.
- [Repository Check 52606162632](https://github.com/yurandrey/ExploreSense/actions/runs/52606162632) passed at 643b2e57f23840f3e691b3d4c67a8d0794215b4b. Text provenance search found Freepik in the credits (no specific icon source identified by this search), and gb-postcode-data in the credits, generator/postcode_points_builder.cpp, tools/python/maps_generator/var/etc/map_generator.ini.prod and tools/unix/maps/docker_maps_generator.sh. The generator reads an externally prepared postcode CSV; this is not evidence that GPLv2-only executable code is linked into the Android app. Determine the actual data terms, generated-map obligations and icon provenance before release. Do not remove attribution or navigation/search features based solely on a keyword match.
- The tracked android/app/comaps-debug.keystore is the inherited deliberately shared debug key referenced by the debug signing configuration. Retained to preserve installability of test builds; not a trusted release key. The extension inventory found no other APK/AAB or matching keystore file at this checkpoint, but is not an exhaustive secret scan.
- Inherited desktop packaging/app.comaps.comaps.metainfo.xml and iOS packaging still describe upstream CoMaps. These are dormant platform references, not ExploreSense release metadata. Do not ship those targets until port-specific branding, package IDs, licence metadata and distribution inventory are reviewed.

Release approval remains blocked on the resolved runtime/native dependency and asset inventory (including the identified uncertain terms), exact corresponding source availability, and authorized Android/device acceptance. No APK was built or distributed in this migration.

## Official F-Droid distribution target (2027-01-01)

User asks about inclusion. CoMaps already has an official F-Droid entry https://f-droid.org/packages/app.comaps.fdroid/; ExploreSense has inherited `fdroid` flavor (`org.exploresense.app.fdroid`) and source/GPL policy, but no verified independent F-Droid release build or completed inventory. Review official https://f-droid.org/docs/Inclusion_Policy/, https://f-droid.org/docs/FAQ_-_App_Developers/, https://f-droid.org/docs/Anti-Features/ and https://f-droid.org/docs/Submitting_to_F-Droid_Quick_Start_Guide/. Noncommercial artwork may qualify as NonFreeAssets, but functional EOX satellite data under CC BY-NC-SA needs explicit inclusion review; keep separate optional downloaded data, no claim automatic acceptance, no silent feature removal. Maintain a fully usable offline vector/terrain app without EOX; if necessary agree an alternative data source/flavor. Audit actual resolved F-Droid runtime/native graph (microG FOSS location implementation is not Google proprietary Play Services; verify transitive deps), Qt open-source modules and GPL compatibility, Freepik and postcode assets, local crash code and permissions, inherited CoMaps contacts/listings, app metadata and signing. Build tools/publisher plugins separate from APK; verify independent build without maintainer release secrets, prepare version tags and F-Droid metadata only at authorized release. Pin packaged data and acquire outside offline build phase. No submission or release made.
