# ExploreSense — offline 3D Earth and terrain (future proposal)

## User direction, 2026-12-31

Provide a Google Earth-like globe, from a view of the whole Earth to close-up
terrain. Prepare and compress a coarse global elevation and satellite dataset
in advance, distribute via GitHub with explicit user consent at initial setup
or on first entry into the mode, and use separate detailed regional data.
Target approximately 500 MB–1 GB for the global download. The ordinary
offline vector map must remain usable without this optional download.

User clarification: derive the global overview textures from the same
Sentinel-2 mosaic as the detailed regional imagery, not a separate NASA
basemap. Preprocess once and host in the public project repository's
Release assets (not Git history); the app downloads those assets directly.
User approved all proposed 3D functions and expects all existing and planned
2D capabilities to work in 3D wherever applicable. User asks whether to
replace distinct 2D mode with a fixed-nadir view of the same renderer.
Recommendation: one renderer long term, with top-down/tilt camera presets;
removal of legacy Drape is conditional on measured functional and runtime
parity and is not yet authorized as an immediate implementation change.

This is a proposal for later development, not a current release requirement,
completed renderer or final data format. Current Qt Quick Android real-map
qualification remains the priority.

## Proposed data and renderer

- Use one shared, platform-neutral C++23 globe/terrain engine and the common
  adaptive QML interface on Android/Linux/Windows if that GUI experiment
  passes. Retain existing 2D Drape during development and qualification,
  with shared data/workspace. Prefer one final globe renderer for both
  overhead navigation and tilted views, rather than two parallel user-facing
  rendering implementations. Do not remove the existing renderer until all
  required layers, offline operation, interactions and performance pass.
- Evaluate a six-face cube-sphere quadtree with hierarchical tiles, screen-space
  geometric error and frustum/horizon culling. It avoids Web Mercator's polar
  limit and supports the whole globe. Handle shared vertices/texture borders,
  face transitions, dateline, polar coverage, and mixed-resolution LOD cracks.
- Keep the base asset independent of all regional downloads. Load only visible
  tiles and required parent levels, bounded asynchronous decode, bounded CPU
  and GPU caches, no full-world mesh or texture resident in memory.
- Derive coarse heights from licensed Copernicus GLO90 (or GLO30 where justified).
  Retain EGM2008 orthometric heights and existing 0.2 m quantization/NoData
  conventions where appropriate; an alternate visual-only quantization would
  need a separately versioned format. Use local detailed ESD4/EGB1 records
  directly or build disposable derived meshes. Do not duplicate full DEM.
- For WGS84 ellipsoid rendering convert H to h=H+N where N is the EGM2008 geoid
  undulation; use double-precision world coordinates and camera-relative GPU
  positions. Vertical exaggeration is display-only (suggest 1x/2x/3x/5x).
  Sea surface may be rendered at H=0; it is not bathymetry. Missing land
  samples are not zero. Copernicus is a DSM, not individual building meshes,
  tree geometry, caves or photogrammetry.
- Separate texture resolution from elevation resolution. Use a single pinned
  EOxCloudless 2025 Sentinel-2 mosaic product with identical color processing, pixel
  registration, ocean mask and coverage for coarse and fine imagery.
  Derive the global pyramid from that mosaic by antialiased downsampling;
  regional imagery selects finer levels of the same pyramid. Crossfade
  valid parent/child imagery and retain parent when children are missing.
  Keep dataset identity in manifests; no silently mixing different years.
  Sentinel-2 coverage is not literally every ocean/polar pixel: use a
  consistent explicitly identified water/no-imagery/polar treatment across
  levels, no fabricated detail. Avoid separate Blue Marble overview.
  Region DEM GLO30 preferred, GLO90
  fallback with explicit provenance. Coarse globe data is visual only: do not
  silently use it for visibility, slope, altitude profiles, route planning,
  or local sunrise/sunset computations. Existing precise analysis stays on
  the actual supported regional DEM and reports gaps.
- Evaluate image tiles with WebP/JPEG or KTX2/Basis GPU-oriented texture storage;
  no commitment to a codec or GPU backend until benchmark. Terrain lossless
  delta/bit-pack plus bounded compression, indexed chunks. Reuse existing
  renderer and data services where feasible rather than forcing current
  planar Mercator Drape to pretend to be a globe. During transition the new
  renderer shares the same map state/points/routes/tracks/layers. In the
  final unified renderer these are the same scene, not copied between modes.

## Illustrative size budget (decimal MB, not measured)

Six faces at 8192x8192 RGB texture texels (nominal mean ground spacing 1.13 km);
six faces at 4096x4096 height samples (nominal mean spacing 2.25 km).
Full pyramids add approximately one third to the finest level.
Actual geographic spacing varies with projection and latitude.

| Component | Assumption | Estimate |
|---|---|---:|
| Texture pyramid | 536.9 million texels at 4–8 bits/texel | 268–537 MB |
| Height pyramid | 134.2 million samples at 2–8 bits/sample after compression | 34–134 MB |
| Index, mask and supporting data | provisional allowance | 10–50 MB |
| Total | no regional content | 312–721 MB |

Actual rate-distortion, sea/land entropy, mesh metadata and tile-border
overhead require tests on real data. Finer 16384-square faces give roughly
560 m mean image spacing, four times as many texels. Do not promise a package
size or lossless compression ratio before measurement. Design for optional
smaller preview and separate higher-detail packs only if useful.

## Distribution, rights and offline operation

Use versioned GitHub Release assets, not Git history or expiring Actions
artifacts. Proposed indexed packages (e.g. 64–128 MB chunks, no one-file-per-tile
API calls), version/coverage/datum/source/license/byte count and SHA-256
manifest; validate against trusted release metadata, resume and check each
chunk, atomic activation and sufficient disk budget. Download only after
explicit consent; optional first-launch offer. Vector navigation must work
without this bundle, even with the final unified renderer: use the reference
ellipsoid with OSM vector styling and locally installed regional DEM if
available, no required satellite texture or global relief download. No location transmission for global download, no continuous tile
requests, telemetry or hidden sync. Regional packs follow existing managed
download system and no extra automatic downloads from camera movement.
Keep alternate mirror support as future contingency for GitHub availability.
Do not publish a release or data in this task.

GitHub documents a limit of less than 2 GiB per release file, no stated
total release/bandwidth quota: https://docs.github.com/en/repositories/releasing-projects-on-github/about-releases
(check service terms and operational limits before production).

Copernicus GLO30/GLO90 free license, distinct terms and required
attribution/disclaimer for redistribution and derived products:
https://dataspace.copernicus.eu/explore-data/data-collections/copernicus-contributing-missions/collections-description/COP-DEM
User selected EOxCloudless 2025 as the common global/regional imagery
source and accepts CC BY-NC-SA 4.0 for the noncommercial imagery packs.
Keep GPL-3.0-or-later program code independent and unrestricted by NC.
Exact acquisition product/channel and redistribution terms must be verified
before bulk acquisition or publication. Retain attribution and separate data licenses:
https://cloudless.eox.at/license-non-commercial
https://eox.at/2017/08/sentinel-2-global-cloudless-mosaic
https://cloudless.eox.at/documentation/license
https://cloudless.eox.at/pricing
https://cloudless.eox.at/documentation/product-list
Use a redistribution-authorized bulk source, not an assumed right to mass
harvest public map tiles. Same Sentinel-2 raw source alone does not ensure
matching color or acquisition dates. The selected mosaic year is 2025; exact product, coverage,
access mechanism and redistribution terms remain to be qualified.

### Imagery licensing clarification (2026-12-31)

EOX explicitly lists 2016 imagery as CC BY 4.0 and 2018–2025 public
WM(T)S layers as CC BY-NC-SA 4.0. Copernicus source Sentinel data have
separate free/open terms permitting commercial use, redistribution and
modification with source notices:
https://cds.climate.copernicus.eu/licences/ec-sentinel
https://cloudless.eox.at/license-non-commercial
https://cloudless.eox.at/documentation/faq
https://creativecommons.org/licenses/by-nc-sa/4.0/legalcode

For imagery actually licensed CC BY-NC-SA, noncommercial redistribution
and adaptations (including a reduced-resolution pyramid) are permitted with
attribution, modification notices and the applicable share-alike license.
Do not apply GPL to the imagery. Separately distributed independent program
code remains GPL-3.0-or-later, without a noncommercial restriction on code.
The NC limitation follows the data, including use by downstream forks and
users; free/open-source software alone does not establish that all uses are
noncommercial. EOX FAQ specifically excludes paid/freemium, B2B and internal
government agency uses from its noncommercial access policy; donations and
affiliate arrangements may require review. The EOX commercial license is
not a blanket unrestricted redistribution right.

Distinguish rights to licensed data from the means of acquisition. Current
EOX FAQ cautions against redistribution of standalone raw source tiles and
applies fair-use rules to the public endpoint, including for the 2016
release. The Creative Commons permissions and any service/access terms must
be evaluated for the specific acquired product. Do not assume permission
for whole-Earth scraping or a public offline Release asset from mere access
to a WMS/WMTS. Confirm authorized bulk acquisition and public redistribution
of the actual overview and regional packs; seek written clarification where
the published terms are ambiguous. Keep imagery in separate optional packs,
with version, credit, license, original source, modifications and attribution
as specified in the EOX attribution placement section below. The user explicitly selected EOxCloudless 2025 and accepted the NC-SA terms
on 2026-12-31. This is a source decision, not authorization to buy a product,
mass-download service tiles, or publish data before acquisition and distribution
rights are confirmed. The noncommercial restriction applies to imagery, not
ExploreSense code. If the chosen acquisition route does not permit planned
public offline packs, seek an authorized route or EOX clarification; do not
silently substitute another release.

Required 2025 credit: EOxCloudless https://cloudless.eox.at by EOX IT Services
GmbH (Contains modified Copernicus Sentinel data 2025). Link provider
https://eox.at and license https://creativecommons.org/licenses/by-nc-sa/4.0/.
Apply the attribution placement policy below; preserve credit in exports,
package metadata and release documentation; record downsampling, reprojection,
compression and other changes. Distribute adapted imagery under CC BY-NC-SA
4.0 without additional restrictions on licensed rights; do not sublicense it
under GPL. Avoid implying provider endorsement. Separate optional imagery
assets from program code and independently licensed elevation data.

## Suggested user functionality

- One scene and camera, overhead (nadir)/free tilt presets, orbit, pan,
  zoom, north reset, fit route and point, independent tilt lock and quick
  return to overhead. Tilt 0 degrees is down along the reference ellipsoid
  normal at the camera target, not the local terrain normal. Keep heading
  independent. Evaluate local orthographic/weak-perspective navigation
  view and perspective globe view in the same renderer, with continuous
  framing. Nadir perspective alone is not a flat projected map: terrain
  introduces displacement and occlusion, and globe curvature changes scale.
  For strict cartographic reading evaluate an optional flattened display
  preset inside the same engine, not a second application or parallel
  geometry/data pipeline; do not silently change analysis heights.
- True height or exaggerated visual relief; textures off, hypsometric colors,
  hillshade, contours, slope/aspect, existing viewshed and solar visibility
  overlays, route/track/point geometry projected onto surface.
- Preserve all existing and planned map functionality, including vector-only
  map, labels, routing/ruler, elevation charts, map grids, points, tracks,
  routes, terrain overlays, astronomy, visibility and offline downloads.
  Maintain screen-readable symbols/labels and hit-testing; compute geographic
  distance/bearing/area from geodetic coordinates, not pixels. Preserve
  selection, camera target, approximate ground scale and local analysis when
  changing camera preset. Top-down mode must stay useful for navigation with
  tilt locked, north-up or heading-up; no forced satellite view.
  Show coverage and actual regional resolution, no false local detail.
- Future regional route-corridor download and shared offline management.

## Core-first development strategy (2026-12-31)

User explicitly approved the core-first strategy on 2026-12-31: complete
all accepted functional capabilities in the shared portable C++23 core,
develop the current 2D Drape renderer only as necessary to validate new
functions and keep the application working, and implement the final unified
3D renderer after the core capability milestone. This is the accepted
development direction, not a waiver of final functional acceptance. Do not
treat full legacy UI/renderer integration as a gate for every new core feature. Finish the current bounded Qt Quick real-map
host experiment to verify actual rendering and lifecycle on Android. Keep
the existing app usable; fix regressions but do not build redundant elaborate
Drape overlays or UI for new features purely for transitional presentation.

- Inventory existing and approved capabilities and distinguish computational,
  platform-service, presentation and rendering responsibilities. Preserve
  existing routing, search, map formats and proven algorithms where practical;
  no rewrite solely for a change of renderer.
- Implement and validate renderer-independent C++23 services and data
  contracts first: geodetic coordinates and explicit height datum, provenance,
  missing coverage, units, cancellation, immutable results and revisions,
  offline datasets, routing/track/point/note models, terrain analysis and
  platform sensor/service interfaces. Avoid exposing Mercator tile coordinates,
  Drape types, OpenGL objects or Qt/Android types as mandatory core API types.
  Legacy adapters may translate to these representations.
- Define scene-facing contracts early: geographic geometry (points, lines,
  polygons and sampled fields), elevation and imagery tile providers,
  styling and label semantics, viewport/camera state and picking requests.
  Rendering owns projection, tessellation, LOD, GPU resources, visibility
  culling and screen-space placement. Interactive workflows belong to the
  shared GUI/application layer; OS I/O remains in platform adapters.
- Validate core functions via deterministic native Linux/Windows tests,
  portable CLI or diagnostic harness and Android integration checks where
  needed. Use minimal visualization only when it adds evidence. Test real
  data, precision, error/cancellation, resource limits and lifecycle. Core
  completion is not proof of end-user UI/graphics acceptance.
- Do small synthetic geometry/scene contract experiments early to catch
  assumptions that would prevent the future globe, not full parallel
  production renderer development. After the core capability milestone,
  implement the final globe, all required layers and the shared adaptive
  interface. Preserve a working legacy path until verified parity, including
  navigation in overhead view without optional global assets.

## Acceptance sequence (after core capability milestone)

1. Portable geodetic/LOD/tile selection and synthetic seams tests (dateline,
   poles, cube boundaries, gaps, parent fallback, height datum).
2. Global dataset preparation and measured size/quality on real representative
   regions; verify licensing, complete coverage/provenance, integrity and
   corruption handling. Prototype bounded offline global view on Linux.
3. Regional height/texture substitution and route/point layers. Demonstrate
   no duplicate DEM, clear fallback and no unexpected HTTP.
4. Android Pixel 9a and Windows actual rendering, gestures, lifecycle,
   memory and GPU load, thermal/power/frame-time measurements, complete
   legacy Drape feature and cartographic parity for top-down navigation,
   including vector-only without optional global pack. Compare accuracy,
   usability, device performance and offline resource requirements. Only
   after these pass decide whether to retire legacy rendering.
5. Optional consent/download/resume/remove/update and documented offline use.

No choice here supersedes the existing terrain analytic data format, current
build gates, privacy policy or GUI migration decision.

## EOX attribution placement (2026-12-31)

User explicitly requests a uniform clean map on Android, Linux and Windows,
independent of screen size: no persistent EOX map attribution; put the full
2025 credit, source and license links and modification notices in the
offline-accessible Sources and licenses section and imagery-package metadata.
This is the target UI design, not a verified all-platform license exception.

CC BY-NC-SA 4.0 section 3(a)(2) permits reasonable contextual attribution;
section 3(a)(1)(A)(i) includes reasonable attribution requests by the licensor:
https://creativecommons.org/licenses/by-nc-sa/4.0/legalcode
EOX's current FAQ requests map-interface attribution and expressly allows
app information or an on-click popup for compact mobile UI:
https://cloudless.eox.at/documentation/faq
The noncommercial page requests legible attribution near usage:
https://cloudless.eox.at/license-non-commercial
Before shipping the actual imagery with info-only desktop/noncompact UI,
resolve this discrepancy with EOX as part of the already-open acquisition
and distribution qualification. Do not assume permission across all display
sizes or silently treat a desktop banner as the approved final design.
If not resolved, keep noncompact imagery publication gated and revisit the
design with the user. Compact mobile exception remains available. Include
visible credit on generated imagery exports per provider guidance. Other
providers' attribution and acquisition/distribution gates are unchanged.
No implementation or imagery publication in this documentation checkpoint.

## OSM attribution without startup delay (2026-12-31)

User requests the same clean-map objective for the Map data OSM notice,
without artificially delaying application startup. OSMF's adopted interactive
map attribution guideline expressly permits automatic collapse after five
seconds or map interaction, immediate explicit dismissal, and no repeat
on return from background: https://osmfoundation.org/wiki/Licence/Attribution_Guidelines#Interactive_maps

Use readable nonmodal initial map credit (e.g. © OpenStreetMap contributors ·
ODbL) on each actual application startup; start a five-second timer when the
credit is actually visible, or dismiss earlier upon a genuine map interaction
or explicit close. Do not block map gestures, delay initialization, prolong a
splash screen, or count time while the notice is not visible. No redisplay on
routine background/foreground transitions. Keep offline-accessible full
attribution, ODbL information and link https://www.openstreetmap.org/copyright
in the easily located Sources and licenses section and in OSM data metadata.
Preserve appropriate credits in generated exports and other provider notices.
Scope: OSM-derived offline maps, not permission to ignore tile-service terms.
Apply to both the temporary renderer as appropriate and final common renderer.
This is a documented UI requirement, not a code implementation or acceptance.

## Release responsiveness and lifecycle requirements (2026-12-31)

User confirms isolated Qt Quick/Drape diagnostic APK works on Pixel 9a but initial map formation and rebuilding on foreground return are too slow for release; earlier direct GPU prototypes were also insufficient. Carry this finding into final unified globe architecture from the start, not merely late optimization. Diagnostic CPU readback (10Hz, 1280px cap) is not a release rendering path.

- Preserve camera, selection, visible dataset/LOD and bounded reusable CPU-side geometry and decoded data across ordinary background/foreground transitions. Retain GPU resources when OS/context lifetime permits; release under memory pressure and rebuild only invalid resources. No rendering/polling in background unless needed for an independently approved service; no wake lock solely to preserve cache. Process death and actual device/context loss are distinct recovery cases, never assume resources survive.
- Prioritize first meaningful, interactive map frame with installed local data; parent LOD and visible tiles first, progressive refinement and asynchronous IO/decoding/meshing, cancellation of obsolete work, bounded memory. Never wait for all regional detail, network, cache warmup or attribution timeout to unlock map. Do not present stale camera or dataset content as an updated map.
- Use GPU-native rendering and explicit resource ownership/synchronization; no synchronous full-frame GPU-to-CPU-to-GPU copies in production steady-state path. Avoid blocking GUI thread on map preparation; budget uploads per frame. Keep cache local, disposable and bounded, no telemetry or extra background network.
- Proposed engineering targets (not measured or user-approved numerical thresholds): Pixel 9a offline release build, first usable map frame within 2 s cold start, warm resume within 250 ms if scene/context retained, input-to-visible response within 50 ms, target 60 fps during interaction (16.7 ms nominal frame budget). Measure p50/p95/p99 and missed frames, CPU/GPU/memory/thermal/power; evaluate 2D overhead and tilted camera, regional 30 m DEM with vector and imagery overlays, cold/warm caches, ordinary resume vs context loss vs process restart, repeated lifecycle cycles and low-memory eviction. Establish realistic release thresholds using device measurements, not Linux software GL or diagnostic prototype timings. Correctness and resource safety remain mandatory. Add local timing instrumentation without transmitting diagnostics.

## Downloaded elevation coverage layer (2027-01-01)

User requests highlight of installed 30 m and 90 m elevation regions analogous to downloaded vector regions. Shared DemCoverageField exposes geographic inventory footprints and both-product presence. Proposed green GLO30 and blue GLO90, overlap uses GLO30 color and details retain both, transparent uninstalled; accessible legend and distinct optional layer. Show on both overhead and tilted camera, with no forced imagery layer. Refresh on committed local dataset changes, use generation checks and do not retain obsolete coverage. Inventory footprint is not a guarantee of valid samples or complete analysis halo; global visual-only overview is excluded. Final renderer owns color/opacity/geometry and screen-scale aggregation. No transitional Drape UI needed.

## Sightline obstacle display and built-in geoid (2027-01-01)

User approves explaining blocked sightlines by highlighting actual sampled interfering DSM portions on map and profile, including first and strongest obstruction, separate unknown gaps and blocked-with-gaps state. Geographic core returns runs, distance/index metadata and single-point markers; renderer may draw highlighting along sightline, but must not imply a measured 2D building/tree polygon or exact obstruction extent beyond sampling. Final scene layer and interaction pending. User proposes bundling the global EGM2008 5-minute model in application packages, not separate runtime download. Use verified immutable resource with source notices, lazy access and no duplicate persistent copy where possible. No change to DEM source or height datum. Qualify actual archive, license and package integrity before shipping.

## Regional resource interchange (2027-01-01)

Resource transfer is selective archive export/import rather than externally exposed workspace tree. Common CoMaps hierarchy and versioned leaf region boundaries choose native vector/DEM/imagery tiles; whole tiles intersecting selected regions are deduplicated across selections. Global overview is explicit optional selection; no embedded geoid, cache or unrelated resources. Independent data licenses/provenance stay with package. Detailed architecture in EXPLORESENSE_API_ARCHITECTURE.md; polygon mapping and archive implementation remain open.
